package ru.helperbot;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/**
 * A*-планировщик пути в духе Baritone.
 * Умеет: ходьба, диагонали, прыжок на 1 блок, спуск (падение до 3 блоков), столб вверх (прыжок + блок под ноги),
 * копание вниз, а также ПРОЛОМ блоков на пути и ПОСТРОЙКУ моста/ступеньки — всё это с ценой в «тиках».
 * Лава и вода обходятся стороной. Незагруженные чанки считаются стеной.
 */
final class BotPathfinder {

    enum Kind { TRAVERSE, DIAGONAL, ASCEND, DESCEND, PILLAR, DIG_DOWN, PARKOUR }

    record Step(Kind kind, BlockPos from, BlockPos to) { }

    record Result(List<Step> steps, boolean complete) { }

    /** Цель: когда считать путь законченным и как оценивать оставшееся расстояние. */
    static final class Goal {
        final Predicate<BlockPos> test;
        final ToDoubleFunction<BlockPos> h;
        final BlockPos avoid;   // эту клетку не занимаем (например, добываемый блок)

        Goal(Predicate<BlockPos> test, ToDoubleFunction<BlockPos> h, BlockPos avoid) {
            this.test = test;
            this.h = h;
            this.avoid = avoid;
        }

        static double octile(double dx, double dz) {
            dx = Math.abs(dx);
            dz = Math.abs(dz);
            return (Math.max(dx, dz) + 0.41 * Math.min(dx, dz)) * WALK;
        }

        static double vertical(double dy) {
            return dy > 0 ? dy * 9 : -dy * 5;
        }

        /** Встать точно в клетку. */
        static Goal exact(BlockPos t) {
            return new Goal(p -> p.equals(t),
                    p -> octile(t.getX() - p.getX(), t.getZ() - p.getZ()) + vertical(t.getY() - p.getY()), null);
        }

        /** Подойти на r блоков по горизонтали (и ±1 по высоте). */
        static Goal near(BlockPos t, double r) {
            return new Goal(p -> Math.hypot(p.getX() - t.getX(), p.getZ() - t.getZ()) <= r && Math.abs(p.getY() - t.getY()) <= 1,
                    p -> {
                        double hd = Math.hypot(p.getX() - t.getX(), p.getZ() - t.getZ());
                        return Math.max(0, hd - r) * WALK + vertical(Math.max(0, Math.abs(t.getY() - p.getY()) - 1) * Math.signum(t.getY() - p.getY()));
                    }, null);
        }

        /** Встать так, чтобы блок t оказался в пределах досягаемости. */
        static Goal reach(BlockPos t, double reach2) {
            return new Goal(p -> {
                double dx = p.getX() + 0.5 - (t.getX() + 0.5), dy = p.getY() + 1.62 - (t.getY() + 0.5), dz = p.getZ() + 0.5 - (t.getZ() + 0.5);
                return dx * dx + dy * dy + dz * dz <= reach2;
            }, p -> {
                double hd = Math.hypot(p.getX() - t.getX(), p.getZ() - t.getZ());
                double dy = t.getY() - p.getY();
                return Math.max(0, hd - 2) * WALK + vertical(dy > 0 ? Math.max(0, dy - 2) : dy < 0 ? Math.min(0, dy + 2) : 0);
            }, t);
        }

        /** Спуститься (или подняться) до высоты y. */
        static Goal yLevel(int y) {
            return new Goal(p -> p.getY() <= y, p -> Math.max(0, p.getY() - y) * 8.0, null);
        }

        /** Дойти до столбца (x, z) на любой высоте. */
        static Goal xz(BlockPos t, double r) {
            return new Goal(p -> Math.hypot(p.getX() - t.getX(), p.getZ() - t.getZ()) <= r,
                    p -> Math.max(0, Math.hypot(p.getX() - t.getX(), p.getZ() - t.getZ()) - r) * WALK, null);
        }
    }

    // ---- цены в тиках ----
    static final double WALK = 4.6;
    private static final double DIAG = 6.5, ASCEND = 7.5, PLACE = 22, PILLAR = 16, DIG_DOWN = 6;
    private static final double INF = 1e9;
    private static final double COEF = 1.25;
    private static final Direction[] HOR = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    private final ServerWorld sw;
    private final CompanionEntity bot;
    private final Set<BlockPos> blocked;
    private final boolean haveBlocks;
    private final Map<Long, BlockState> states = new HashMap<>();
    private final Map<Long, Double> passCache = new HashMap<>();
    private final Map<Long, Double> supCache = new HashMap<>();
    private BlockPos avoid;

    private BotPathfinder(ServerWorld sw, CompanionEntity bot, Set<BlockPos> blocked) {
        this.sw = sw;
        this.bot = bot;
        this.blocked = blocked;
        this.haveBlocks = bot.placeableCount() > 0;
    }

    static Result find(ServerWorld sw, CompanionEntity bot, BlockPos start, Goal goal, Set<BlockPos> blocked,
                       int maxNodes, long nanos) {
        BotPathfinder pf = new BotPathfinder(sw, bot, blocked);
        pf.avoid = goal.avoid;
        return pf.run(start, goal, maxNodes, nanos);
    }

    // ---------------- A* ----------------
    private static final class Node {
        final BlockPos pos;
        double g = INF, f;
        Node parent;
        Kind kind;
        boolean closed;

        Node(BlockPos pos) { this.pos = pos; }
    }

    private record Entry(Node n, double f) { }

    private record Cand(BlockPos to, double cost, Kind kind) { }

    private Result run(BlockPos start, Goal goal, int maxNodes, long nanos) {
        long t0 = System.nanoTime();
        Map<Long, Node> nodes = new HashMap<>();
        PriorityQueue<Entry> open = new PriorityQueue<>((a, b) -> Double.compare(a.f(), b.f()));
        Node s = new Node(start);
        s.g = 0;
        double startH = goal.h.applyAsDouble(start);
        s.f = startH * COEF;
        nodes.put(start.asLong(), s);
        open.add(new Entry(s, s.f));
        Node best = s;
        double bestH = startH;
        int expanded = 0;
        List<Cand> cands = new ArrayList<>(32);
        while (!open.isEmpty()) {
            Entry e = open.poll();
            Node n = e.n();
            if (n.closed || e.f() != n.f) continue;
            n.closed = true;
            if (goal.test.test(n.pos)) return new Result(path(n), true);
            double hh = goal.h.applyAsDouble(n.pos);
            if (hh < bestH) { bestH = hh; best = n; }
            if (++expanded > maxNodes || ((expanded & 63) == 0 && System.nanoTime() - t0 > nanos)) break;
            cands.clear();
            expand(n.pos, cands);
            for (Cand c : cands) {
                long key = c.to().asLong();
                Node m = nodes.get(key);
                if (m == null) { m = new Node(c.to()); nodes.put(key, m); }
                if (m.closed) continue;
                double ng = n.g + c.cost();
                if (ng < m.g) {
                    m.g = ng;
                    m.parent = n;
                    m.kind = c.kind();
                    m.f = ng + goal.h.applyAsDouble(c.to()) * COEF;
                    open.add(new Entry(m, m.f));
                }
            }
        }
        // как у Baritone: если полный путь не нашли — идём по лучшему частичному, а потом планируем снова
        if (best != s && bestH < startH - 5) return new Result(path(best), false);
        return null;
    }

    private List<Step> path(Node end) {
        List<Step> steps = new ArrayList<>();
        for (Node n = end; n.parent != null; n = n.parent) steps.add(new Step(n.kind, n.parent.pos, n.pos));
        Collections.reverse(steps);
        return steps;
    }

    // ---------------- мир ----------------
    private BlockState st(BlockPos p) {
        long k = p.asLong();
        BlockState s = states.get(k);
        if (s == null) {
            s = sw.isChunkLoaded(p.getX() >> 4, p.getZ() >> 4) ? sw.getBlockState(p) : Blocks.BEDROCK.getDefaultState();
            states.put(k, s);
        }
        return s;
    }

    private boolean isFree(BlockPos p) {
        BlockState s = st(p);
        return s.getCollisionShape(sw, p).isEmpty() && s.getFluidState().isEmpty();
    }

    private boolean solidDry(BlockPos p) {
        BlockState s = st(p);
        return !s.getCollisionShape(sw, p).isEmpty() && s.getFluidState().isEmpty();
    }

    private boolean lavaNear(BlockPos p) {
        for (Direction d : Direction.values()) {
            if (st(p.offset(d)).getFluidState().isIn(FluidTags.LAVA)) return true;
        }
        return false;
    }

    /** Цена того, чтобы эта клетка стала проходимой: 0 — свободна, иначе время на пролом, INF — нельзя. */
    private double pass(BlockPos p) {
        long k = p.asLong();
        Double cached = passCache.get(k);
        if (cached != null) return cached;
        BlockState s = st(p);
        double r;
        if (p.equals(avoid) || blocked.contains(p)) r = INF;
        else if (!s.getFluidState().isEmpty()) r = INF;
        else if (s.getCollisionShape(sw, p).isEmpty()) r = 0;
        else if (s.getHardness(sw, p) < 0 || s.hasBlockEntity() || lavaNear(p)) r = INF;
        else r = bot.digTime(sw, p, s) + 3;
        passCache.put(k, r);
        return r;
    }

    /** Цена опоры в клетке p: 0 — уже твёрдая, иначе придётся поставить блок. */
    private double support(BlockPos p) {
        long k = p.asLong();
        Double cached = supCache.get(k);
        if (cached != null) return cached;
        BlockState s = st(p);
        double r;
        if (!s.getCollisionShape(sw, p).isEmpty()) r = 0;
        else if (s.getFluidState().isIn(FluidTags.LAVA)) r = INF;
        else if (p.equals(avoid)) r = INF;
        else r = PLACE + (haveBlocks ? 0 : 25);
        supCache.put(k, r);
        return r;
    }

    private static double fall(int k) { return k * 3.0 + (k >= 2 ? 5 : 0); }

    private void expand(BlockPos p, List<Cand> out) {
        if (p.getY() < sw.getBottomY() + 2) return;
        for (Direction d : HOR) {
            BlockPos t = p.offset(d);

            // 1) обычный шаг (с проломом преград и постройкой моста при необходимости)
            double c0 = pass(t) + pass(t.up());
            if (c0 < INF) {
                double sup = support(t.down());
                if (sup < INF) out.add(new Cand(t, WALK + c0 + sup, Kind.TRAVERSE));

                // 3) спуск: шагаем в пустоту и падаем до 3 блоков
                BlockPos cur = t.down();
                for (int k = 1; k <= 3; k++, cur = cur.down()) {
                    if (!isFree(cur)) break;
                    if (solidDry(cur.down())) {
                        out.add(new Cand(cur, WALK + c0 + fall(k), Kind.DESCEND));
                        break;
                    }
                }
            }

            // 2) прыжок на блок выше (опора — клетка t; если её нет — ставим блок)
            BlockPos ta = t.up();
            double ca = pass(p.up(2)) + pass(ta) + pass(ta.up());
            if (ca < INF) {
                double sup = support(t);
                if (sup < INF) out.add(new Cand(ta, ASCEND + ca + sup, Kind.ASCEND));
            }
        }
        // диагонали (только по свободному)
        for (int i = 0; i < 4; i++) {
            BlockPos a = p.offset(HOR[i]);
            BlockPos b = p.offset(HOR[(i + 1) % 4]);
            BlockPos t = a.offset(HOR[(i + 1) % 4]);
            if (isFree(a) && isFree(a.up()) && isFree(b) && isFree(b.up()) && isFree(t) && isFree(t.up()) && solidDry(t.down())) {
                out.add(new Cand(t, DIAG, Kind.DIAGONAL));
            }
        }
        // 4) столб вверх: прыжок + блок под ноги
        double cp = pass(p.up(2)) + pass(p.up(3));
        if (cp < INF && solidDry(p.down())) {
            out.add(new Cand(p.up(), PILLAR + cp + (haveBlocks ? 0 : 25), Kind.PILLAR));
        }
        // 5) копаем вниз: ломаем блок под ногами и спускаемся в яму
        BlockPos dn = p.down();
        double cd = pass(dn);
        if (cd > 0 && cd < INF) {
            double sup = support(dn.down());
            if (sup < INF) out.add(new Cand(dn, DIG_DOWN + cd + sup + fall(1), Kind.DIG_DOWN));
        }
        // 6) паркур: прыжок через пропасть со спринтом
        parkour(p, out);
    }

    private boolean gapSafe(BlockPos c) {
        for (int k = 1; k <= 8; k++) {
            BlockPos b = c.down(k);
            BlockState s = st(b);
            if (s.getFluidState().isIn(FluidTags.LAVA)) return false;
            if (!s.getCollisionShape(sw, b).isEmpty()) return true;
        }
        return false;
    }

    /** Прыжки: на тот же уровень (пропасть до 3), на блок выше (до 2) и вниз (до 4). */
    private void parkour(BlockPos p, List<Cand> out) {
        if (pass(p.up(2)) != 0) return;
        for (Direction d : HOR) {
            if (pass(p.offset(d).up(2)) != 0) continue;
            for (int dy = -1; dy <= 1; dy++) {
                int maxN = dy == 0 ? 4 : dy == 1 ? 3 : 5;
                for (int n = 2; n <= maxN; n++) {
                    boolean ok = true;
                    for (int i = 1; i < n && ok; i++) {
                        BlockPos c = p.offset(d, i);
                        if (!isFree(c) || !isFree(c.up()) || solidDry(c.down()) || !gapSafe(c)) ok = false;
                        if (dy == 1 && !isFree(c.up(2))) ok = false;
                    }
                    if (!ok) continue;
                    BlockPos l = p.offset(d, n).add(0, dy, 0);
                    if (isFree(l) && isFree(l.up()) && solidDry(l.down())) {
                        out.add(new Cand(l, 8 + 3.6 * n + (dy == 1 ? 3 : 0), Kind.PARKOUR));
                    }
                }
            }
        }
    }
}
