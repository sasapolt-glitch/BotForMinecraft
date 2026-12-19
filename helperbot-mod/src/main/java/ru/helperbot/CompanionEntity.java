package ru.helperbot;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.ai.goal.LookAroundGoal;
import net.minecraft.entity.ai.goal.LookAtEntityGoal;
import net.minecraft.entity.ai.goal.SwimGoal;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.ai.pathing.PathNode;
import net.minecraft.entity.attribute.DefaultAttributeContainer;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.PathAwareEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.ItemScatterer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Бот-помощник. "Мозг" — простой планировщик задач:
 * IDLE / FOLLOW / GOTO / MINE / BUILD. Если не хватает материалов для дома — сам решает сначала нарубить дерево.
 */
public class CompanionEntity extends PathAwareEntity {

    enum Task { IDLE, FOLLOW, GOTO, MINE, BUILD }

    enum Res {
        WOOD("дерево", Items.IRON_AXE, s -> s.isIn(BlockTags.LOGS)),
        STONE("камень", Items.IRON_PICKAXE, s -> s.isOf(Blocks.STONE) || s.isOf(Blocks.COBBLESTONE)
                || s.isOf(Blocks.ANDESITE) || s.isOf(Blocks.DIORITE) || s.isOf(Blocks.GRANITE) || s.isOf(Blocks.DEEPSLATE)),
        COAL("уголь", Items.IRON_PICKAXE, s -> s.isOf(Blocks.COAL_ORE) || s.isOf(Blocks.DEEPSLATE_COAL_ORE)),
        IRON("железо", Items.IRON_PICKAXE, s -> s.isOf(Blocks.IRON_ORE) || s.isOf(Blocks.DEEPSLATE_IRON_ORE)),
        DIAMOND("алмазы", Items.IRON_PICKAXE, s -> s.isOf(Blocks.DIAMOND_ORE) || s.isOf(Blocks.DEEPSLATE_DIAMOND_ORE)),
        SAND("песок", Items.IRON_SHOVEL, s -> s.isOf(Blocks.SAND)),
        DIRT("землю", Items.IRON_SHOVEL, s -> s.isOf(Blocks.DIRT) || s.isOf(Blocks.GRASS_BLOCK));

        final String title;
        final Item tool;
        final Predicate<BlockState> test;

        Res(String title, Item tool, Predicate<BlockState> test) {
            this.title = title;
            this.tool = tool;
            this.test = test;
        }
    }

    // ---------- заготовленные фразы ----------
    private static final String[] BIRTH = {
            "Я родился! Привет, мир кубов! Я твой бот-помощник. Скажи «бот помоги» — расскажу, что умею.",
            "Ух ты, я появился на свет! Теперь я твой верный помощник. Командуй!"};
    private static final String[] GREET = {"Привет! Чем займёмся?", "О, привет! Готов работать.", "Здарова! Что делаем?"};
    private static final String[] HOW = {"Отлично! Кубы, руда, красота.", "Бот не жалуется. Давай что-нибудь построим?"};
    private static final String[] THANKS = {"Обращайся!", "Всегда пожалуйста!", "Это моя работа :)"};
    private static final String[] PRAISE = {"Стараюсь!", "Приятно слышать!", "Я могу ещё лучше."};
    private static final String[] WHO = {"Я бот-помощник. Копаю, строю, хожу куда скажешь."};
    private static final String[] ACK = {"Понял!", "Есть, босс!", "Уже бегу!", "Принято."};
    private static final String[] DONE = {"Готово!", "Сделано, командир.", "Закончил!"};
    private static final String[] ARRIVED = {"Я на месте.", "Пришёл!", "Дошёл. Что дальше?"};
    private static final String[] IDLE_TALK = {
            "Скучно... может, построим что-нибудь?", "Интересно, тут есть алмазы?",
            "Если что, я умею рубить, копать и строить.", "Я бы съел яблоко. Хотя я бот.", "Хорошая погодка для стройки!"};
    private static final String[] NIGHT = {"Скоро ночь, мобы вылезут. Может, построим дом?", "Темнеет... держись рядом."};
    private static final String[] HURT = {"Ай!", "Больно же!", "Эй, не бей меня!"};

    // ---------- состояние ----------
    private UUID ownerId;
    private final SimpleInventory inv = new SimpleInventory(36);
    private Task task = Task.IDLE;
    private String thought = "жду приказов";
    private long lastSay, lastHurtSay;
    private boolean nightSaid;
    private int idleFar;

    private BlockPos target;     // GOTO
    private BlockPos lastWand;   // последняя точка, на которую ткнули палкой
    private int navFails;
    private double lastDist = Double.MAX_VALUE;

    private Res res;
    private int goal, mined;
    private BlockPos digPos;
    private int digTicks, digNeed, digMoveTries, exploreTries;
    private boolean buildAfterMining;
    private final Set<BlockPos> bad = new HashSet<>();

    // ---------- «обучение»: то, что бот запомнил ----------
    private final Map<String, BlockPos> places = new LinkedHashMap<>();   // имя -> место
    private final Map<String, String> phrases = new LinkedHashMap<>();   // фраза -> ответ
    private final Map<Res, List<BlockPos>> spots = new EnumMap<>(Res.class); // где сам находил ресурсы
    private BlockPos heading;                                              // идёт на запомненное место

    private List<BlockPos> plan = new ArrayList<>();
    private int planIdx, buildFails;
    private BlockPos buildOrigin;

    public CompanionEntity(EntityType<? extends PathAwareEntity> type, World world) {
        super(type, world);
        setPersistent();
        setCustomNameVisible(true);
        setCustomName(Text.literal("Бот"));
    }

    public static DefaultAttributeContainer.Builder createAttributes() {
        return MobEntity.createMobAttributes()
                .add(EntityAttributes.MAX_HEALTH, 30.0)
                .add(EntityAttributes.MOVEMENT_SPEED, 0.3)
                .add(EntityAttributes.FOLLOW_RANGE, 48.0)
                .add(EntityAttributes.ATTACK_DAMAGE, 2.0);
    }

    @Override
    protected void initGoals() {
        goalSelector.add(0, new SwimGoal(this));
        goalSelector.add(8, new LookAtEntityGoal(this, PlayerEntity.class, 8f));
        goalSelector.add(9, new LookAroundGoal(this));
    }

    // ---------- владелец ----------
    public void setOwner(UUID id) { this.ownerId = id; }
    public boolean belongsTo(PlayerEntity p) { return p.getUuid().equals(ownerId); }

    @Override
    public void writeCustomDataToNbt(NbtCompound nbt) {
        super.writeCustomDataToNbt(nbt);
        if (ownerId != null) nbt.putString("HelperOwner", ownerId.toString());
        NbtCompound pl = new NbtCompound();
        places.forEach((k, v) -> pl.putLong(k, v.asLong()));
        nbt.put("HelperPlaces", pl);
        NbtCompound ph = new NbtCompound();
        phrases.forEach((k, v) -> ph.putString(k, v));
        nbt.put("HelperPhrases", ph);
        NbtCompound sp = new NbtCompound();
        spots.forEach((r, l) -> sp.putLongArray(r.name(), l.stream().mapToLong(BlockPos::asLong).toArray()));
        nbt.put("HelperSpots", sp);
    }

    @Override
    public void readCustomDataFromNbt(NbtCompound nbt) {
        super.readCustomDataFromNbt(nbt);
        if (nbt.contains("HelperOwner")) {
            try { ownerId = UUID.fromString(nbt.getString("HelperOwner")); } catch (IllegalArgumentException ignored) { }
        }
        places.clear();
        phrases.clear();
        spots.clear();
        NbtCompound pl = nbt.getCompound("HelperPlaces");
        for (String k : pl.getKeys()) places.put(k, BlockPos.fromLong(pl.getLong(k)));
        NbtCompound ph = nbt.getCompound("HelperPhrases");
        for (String k : ph.getKeys()) phrases.put(k, ph.getString(k));
        NbtCompound sp = nbt.getCompound("HelperSpots");
        for (Res r : Res.values()) {
            long[] arr = sp.getLongArray(r.name());
            if (arr.length == 0) continue;
            List<BlockPos> l = new ArrayList<>();
            for (long v : arr) l.add(BlockPos.fromLong(v));
            spots.put(r, l);
        }
    }

    // ---------- речь ----------
    private String pick(String[] a) { return a[random.nextInt(a.length)]; }

    public void say(String msg) {
        MinecraftServer s = getServer();
        if (s == null) return;
        s.getPlayerManager().broadcast(prefix().append(Text.literal(" " + msg)), false);
        lastSay = age;
    }

    private MutableText prefix() {
        return Text.literal("<").append(Text.literal("Бот").formatted(Formatting.AQUA)).append(Text.literal(">"));
    }

    public void sayBirth() { say(pick(BIRTH)); }

    // ---------- команды ----------
    public void commandGoto(BlockPos pos, boolean fromWand) {
        stopWork();
        task = Task.GOTO;
        target = pos;
        navFails = 0;
        lastDist = Double.MAX_VALUE;
        if (fromWand) {
            lastWand = pos;
            say(pick(ACK));
        }
    }

    private void commandFollow() {
        stopWork();
        task = Task.FOLLOW;
        say(pick(ACK) + " Иду за тобой.");
    }

    private void stopWork() {
        getNavigation().stop();
        clearDig();
        heading = null;
        task = Task.IDLE;
        buildAfterMining = false;
    }

    private void startMine(Res r, int n, boolean thenBuild) {
        stopWork();
        task = Task.MINE;
        res = r;
        goal = n;
        mined = 0;
        bad.clear();
        exploreTries = 0;
        buildAfterMining = thenBuild;
        setTool(r.tool);
    }

    private void setTool(Item item) {
        if (!getEquippedStack(EquipmentSlot.MAINHAND).isOf(item)) {
            equipStack(EquipmentSlot.MAINHAND, new ItemStack(item));
        }
    }

    private void startBuild(BlockPos origin) {
        buildOrigin = origin;
        plan = makeHousePlan(origin);
        planIdx = 0;
        buildFails = 0;
        int need = plan.size();
        int have = planks() + 4 * logs();
        if (have < need) {
            int logsNeed = (int) Math.ceil((need - have) / 4.0);
            say("Для дома нужно ~" + need + " досок. Сначала нарублю ещё " + logsNeed + " брёвен.");
            startMine(Res.WOOD, logsNeed, true);
            return;
        }
        craftPlanks(need);
        stopWork();
        task = Task.BUILD;
        setTool(Items.IRON_AXE);
        say(pick(ACK) + " Строю дом.");
    }

    // ---------- чат ----------
    private static final Pattern WORD_BOT = Pattern.compile("(?<![а-яёa-z])бот(?![а-яёa-z])");
    private static final Pattern NUMBER = Pattern.compile("(\\d+)");

    private static boolean has(String t, String... keys) {
        for (String k : keys) if (t.contains(k)) return true;
        return false;
    }

    public void onOwnerChat(ServerPlayerEntity owner, String raw) {
        String t = raw.toLowerCase(Locale.ROOT).trim();
        if (!WORD_BOT.matcher(t).find()) return; // реагируем, только если обратились к боту

        // --- обучение: бот запоминает фразы и места ---
        String r0 = raw.trim();
        int ki = t.indexOf("запомни:");
        if (ki >= 0) {
            String[] parts = r0.substring(ki + "запомни:".length()).trim().split("\\s*(->|=)\\s*", 2);
            if (parts.length == 2 && !parts[0].isBlank() && !parts[1].isBlank()) {
                phrases.put(parts[0].toLowerCase(Locale.ROOT).trim(), parts[1].trim());
                say("Запомнил! Услышу «" + parts[0].trim() + "» — отвечу так.");
            } else {
                say("Формат: бот запомни: фраза = мой ответ");
            }
            return;
        }
        if (has(t, "запомни место", "запомни это место")) {
            String name = t.substring(t.indexOf("место") + 5).replaceFirst("^\\s*(как|:)?\\s*", "").trim();
            if (name.isEmpty()) { say("Как назвать это место? Скажи: бот запомни место дом"); return; }
            BlockPos here = lastWand != null ? lastWand : owner.getBlockPos();
            places.put(name, here);
            say("Запомнил место «" + name + "». Скажи «бот иди на " + name + "», и я приду.");
            return;
        }
        if (has(t, "забудь")) {
            places.clear();
            phrases.clear();
            spots.clear();
            say("Всё забыл. Начинаю с чистого листа.");
            return;
        }
        if (has(t, "что ты знаешь", "что запомнил", "чему научился")) {
            int n = spots.values().stream().mapToInt(List::size).sum();
            say("Места: " + (places.isEmpty() ? "нет" : String.join(", ", places.keySet()))
                    + ". Выученных фраз: " + phrases.size() + ". Запомненных мест с ресурсами: " + n + ".");
            return;
        }
        for (Map.Entry<String, String> e : phrases.entrySet()) {
            if (t.contains(e.getKey())) { say(e.getValue()); return; }
        }
        if (has(t, "иди", "ступай", "отправляйся", "беги", "вернись", "пошли")) {
            for (Map.Entry<String, BlockPos> e : places.entrySet()) {
                if (t.contains(e.getKey())) {
                    commandGoto(e.getValue(), false);
                    say(pick(ACK) + " Иду: " + e.getKey() + ".");
                    return;
                }
            }
        }

        if (has(t, "привет", "здаров", "здравств", "хай")) { say(pick(GREET)); return; }
        if (has(t, "как дела", "как ты", "как жизнь")) { say(pick(HOW)); return; }
        if (has(t, "спасиб", "благодар")) { say(pick(THANKS)); return; }
        if (has(t, "молодец", "красав", "умница", "круто")) { say(pick(PRAISE)); return; }
        if (has(t, "как тебя зовут", "ты кто", "кто ты")) { say(pick(WHO)); return; }
        if (has(t, "стоп", "стой", "хватит", "отмена")) { stopWork(); say("Остановился."); return; }

        if (has(t, "построй", "строй", "постро")) {
            BlockPos origin = lastWand != null ? lastWand
                    : owner.getBlockPos().offset(owner.getHorizontalFacing(), 4);
            lastWand = null;
            startBuild(origin);
            return;
        }
        if (has(t, "добуд", "накопай", "копай", "руби", "нарубай", "собери", "принеси", "добыч")) {
            Res r = parseRes(t);
            if (r == null) { say("Что добывать? Могу: дерево, камень, уголь, железо, алмазы, песок, землю."); return; }
            Matcher m = NUMBER.matcher(t);
            int n = m.find() ? MathHelper.clamp(Integer.parseInt(m.group(1)), 1, 128) : 16;
            startMine(r, n, false);
            say(pick(ACK) + " Добуду " + r.title + " ×" + n + ".");
            return;
        }
        if (has(t, "за мной", "следуй", "иди за")) { commandFollow(); return; }
        if (has(t, "сюда", "ко мне", "подойди")) { commandGoto(owner.getBlockPos(), true); return; }
        if (has(t, "отдай", "дай ")) { giveAll(owner); return; }
        if (has(t, "инвентар", "что у тебя", "рюкзак")) { reportInventory(); return; }
        if (has(t, "что делаешь", "статус", "чем занят")) { say("Сейчас: " + thought + "."); return; }
        if (has(t, "помоги", "помощь", "что умеешь", "команды")) {
            say("Пиши «бот ...»: иди сюда · за мной · стоп · добудь дерево/камень/уголь/железо/алмазы/песок/землю [число] · "
                    + "построй дом · отдай · что у тебя · что делаешь · запомни место <имя> · иди на <имя> · "
                    + "запомни: фраза = ответ · что ты знаешь · забудь. Палкой тыкай в землю — пойду туда.");
            return;
        }
        say("Не понял. Скажи «бот помоги» — расскажу, что умею.");
    }

    private Res parseRes(String t) {
        if (has(t, "дерев", "древес", "брев", "дуб", "дров")) return Res.WOOD;
        if (has(t, "камн", "булыж")) return Res.STONE;
        if (has(t, "угол")) return Res.COAL;
        if (has(t, "желез", "руд")) return Res.IRON;
        if (has(t, "алмаз")) return Res.DIAMOND;
        if (has(t, "песок", "песк")) return Res.SAND;
        if (has(t, "земл")) return Res.DIRT;
        return null;
    }

    private void giveAll(ServerPlayerEntity owner) {
        if (!(getWorld() instanceof ServerWorld sw)) return;
        boolean any = false;
        for (int i = 0; i < inv.size(); i++) {
            ItemStack s = inv.getStack(i);
            if (!s.isEmpty()) {
                ItemScatterer.spawn(sw, owner.getX(), owner.getY() + 0.5, owner.getZ(), s.copy());
                any = true;
            }
        }
        inv.clear();
        say(any ? "Держи всё, что накопил!" : "У меня пусто.");
    }

    private void reportInventory() {
        MinecraftServer s = getServer();
        if (s == null) return;
        MutableText msg = prefix().append(Text.literal(" У меня: "));
        boolean any = false;
        for (int i = 0; i < inv.size(); i++) {
            ItemStack st = inv.getStack(i);
            if (st.isEmpty()) continue;
            if (any) msg.append(Text.literal(", "));
            msg.append(Text.literal(st.getCount() + "× ")).append(st.getName());
            any = true;
        }
        if (!any) msg.append(Text.literal("пусто"));
        s.getPlayerManager().broadcast(msg, false);
        lastSay = age;
    }

    // ---------- главный цикл ----------
    @Override
    public void tick() {
        super.tick();
        if (!(getWorld() instanceof ServerWorld sw)) return;

        ServerPlayerEntity owner = ownerId == null ? null : sw.getServer().getPlayerManager().getPlayer(ownerId);
        if (owner != null && owner.getWorld() != sw) owner = null;

        switch (task) {
            case FOLLOW -> tickFollow(owner);
            case GOTO -> tickGoto();
            case MINE -> tickMine(sw);
            case BUILD -> tickBuild(sw);
            default -> tickIdle(owner);
        }

        if (age % 20 == 0) {
            String t = thought.length() > 30 ? thought.substring(0, 30) : thought;
            setCustomName(Text.literal("Бот · " + t));
            ambient(sw);
        }
        if (owner != null) showThoughts(sw, owner);
    }

    private void tickIdle(ServerPlayerEntity owner) {
        thought = "жду приказов";
        if (owner != null && squaredDistanceTo(owner) > 32 * 32) {
            if (++idleFar > 300) { // 15 секунд один — сам решает догнать
                idleFar = 0;
                task = Task.FOLLOW;
                say("Эй, подожди меня! Иду к тебе.");
            }
        } else {
            idleFar = 0;
        }
    }

    private void tickFollow(ServerPlayerEntity owner) {
        thought = "иду за тобой";
        if (owner == null) return;
        double d = squaredDistanceTo(owner);
        if (d > 24 * 24) {
            getNavigation().stop();
            refreshPositionAfterTeleport(owner.getX() + 1, owner.getY(), owner.getZ() + 1);
        } else if (d > 16) {
            if (age % 10 == 0) getNavigation().startMovingTo(owner, 1.2);
        } else {
            getNavigation().stop();
        }
    }

    private void tickGoto() {
        Vec3d c = Vec3d.ofBottomCenter(target);
        double dx = getX() - c.x, dz = getZ() - c.z;
        double dist = Math.sqrt(dx * dx + dz * dz);
        thought = "иду к точке, осталось " + (int) dist + " бл.";
        if (dist < 3.0 && Math.abs(getY() - c.y) < 4) {
            getNavigation().stop();
            task = Task.IDLE;
            say(pick(ARRIVED));
            return;
        }
        if (age % 10 == 0 && getNavigation().isIdle()) {
            if (dist < lastDist - 1.0) navFails = 0; else navFails++;
            lastDist = dist;
            if (navFails > 6 || !getNavigation().startMovingTo(c.x, c.y, c.z, 1.2)) {
                if (++navFails > 6) {
                    task = Task.IDLE;
                    say("Не смог дойти — туда не пройти.");
                }
            }
        }
    }

    // ---------- добыча ----------
    private void tickMine(ServerWorld sw) {
        if (mined >= goal) { finishMine(); return; }
        thought = "добываю " + res.title + " " + mined + "/" + goal;

        if (digPos != null) {
            BlockState st = sw.getBlockState(digPos);
            if (!res.test.test(st)) { clearDig(); return; }

            if (getEyePos().squaredDistanceTo(Vec3d.ofCenter(digPos)) > 20) {
                if (age % 10 == 0 && getNavigation().isIdle()) {
                    if (++digMoveTries > 3
                            || !getNavigation().startMovingTo(digPos.getX() + 0.5, digPos.getY(), digPos.getZ() + 0.5, 1.2)) {
                        bad.add(digPos);
                        clearDig();
                    }
                }
                return;
            }
            getNavigation().stop();
            getLookControl().lookAt(Vec3d.ofCenter(digPos));
            digTicks++;
            if (digTicks % 5 == 0) swingHand(Hand.MAIN_HAND);
            sw.setBlockBreakingInfo(getId(), digPos, Math.min(9, (int) (10f * digTicks / digNeed)));
            if (digTicks >= digNeed) breakDig(sw);
            return;
        }

        if (age % 10 != 0) return;
        BlockPos p = findNearest(sw);
        if (p != null) {
            digPos = p;
            digTicks = 0;
            digMoveTries = 0;
            exploreTries = 0;
            float hardness = sw.getBlockState(p).getHardness(sw, p);
            digNeed = Math.max(8, (int) (hardness * 25));
            thought = "вижу цель, иду копать";
            return;
        }
        // Ничего не нашёл рядом — сам решает пойти искать дальше.
        if (getNavigation().isIdle()) {
            if (heading != null) { // дошёл, а ресурса уже нет — «выучил», что место пустое
                List<BlockPos> l = spots.get(res);
                if (l != null) l.remove(heading);
                heading = null;
            }
            List<BlockPos> remembered = spots.get(res);
            if (remembered != null && !remembered.isEmpty()) {
                heading = remembered.get(0);
                say("Помню, где брал " + res.title + ". Иду туда.");
                getNavigation().startMovingTo(heading.getX() + 0.5, heading.getY(), heading.getZ() + 0.5, 1.2);
                thought = "иду на запомненное место";
                return;
            }
            if (++exploreTries > 6) {
                say("Не нашёл поблизости: " + res.title + ". Добыл " + mined + ".");
                task = Task.IDLE;
                buildAfterMining = false;
                return;
            }
            double ang = random.nextDouble() * Math.PI * 2;
            double dist = 14 + random.nextInt(8);
            int x = MathHelper.floor(getX() + Math.cos(ang) * dist);
            int z = MathHelper.floor(getZ() + Math.sin(ang) * dist);
            if (sw.isChunkLoaded(x >> 4, z >> 4)) {
                int y = sw.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z);
                getNavigation().startMovingTo(x + 0.5, y, z + 0.5, 1.2);
            }
        }
        thought = "ищу, где тут " + res.title;
    }

    private BlockPos findNearest(ServerWorld sw) {
        BlockPos o = getBlockPos();
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.iterate(o.add(-16, -6, -16), o.add(16, 8, 16))) {
            BlockState s = sw.getBlockState(p);
            if (!res.test.test(s) || bad.contains(p)) continue;
            double d = o.getSquaredDistance(p);
            if (d >= bestD) continue;
            boolean exposed = false;
            for (Direction dir : Direction.values()) {
                BlockState n = sw.getBlockState(p.offset(dir));
                if (n.isAir() || n.isReplaceable()) { exposed = true; break; }
            }
            if (!exposed) continue;
            bestD = d;
            best = p.toImmutable();
        }
        return best;
    }

    private void breakDig(ServerWorld sw) {
        BlockState st = sw.getBlockState(digPos);
        BlockEntity be = sw.getBlockEntity(digPos);
        List<ItemStack> drops = Block.getDroppedStacks(st, sw, digPos, be, this, ItemStack.EMPTY);
        sw.setBlockBreakingInfo(getId(), digPos, -1);
        sw.breakBlock(digPos, false, this);
        for (ItemStack s : drops) {
            ItemStack rest = inv.addStack(s);
            if (!rest.isEmpty()) ItemScatterer.spawn(sw, getX(), getY() + 0.5, getZ(), rest);
        }
        mined++;
        // опыт: запоминаем, где нашёл ресурс (до 5 мест на каждый вид)
        BlockPos found = digPos.toImmutable();
        List<BlockPos> known = spots.computeIfAbsent(res, k -> new ArrayList<>());
        known.removeIf(x -> x.getSquaredDistance(found) < 100);
        known.add(0, found);
        while (known.size() > 5) known.remove(known.size() - 1);
        if (res == Res.DIAMOND) say("АЛМАЗ! Ура!");
        digPos = null;
        digTicks = 0;
    }

    private void clearDig() {
        if (digPos != null) getWorld().setBlockBreakingInfo(getId(), digPos, -1);
        digPos = null;
        digTicks = 0;
        digMoveTries = 0;
    }

    private void finishMine() {
        getNavigation().stop();
        say(pick(DONE) + " Добыл " + res.title + " ×" + mined + ".");
        if (buildAfterMining) {
            buildAfterMining = false;
            startBuild(buildOrigin);
        } else {
            task = Task.IDLE;
        }
    }

    // ---------- строительство ----------
    /** Дом 5×5, стены в 3 блока, 3 окна, проём-дверь, плоская крыша. Вход — со стороны z-минус. */
    private List<BlockPos> makeHousePlan(BlockPos o) {
        List<BlockPos> l = new ArrayList<>();
        for (int y = 0; y < 3; y++) {
            for (int x = 0; x < 5; x++) {
                for (int z = 0; z < 5; z++) {
                    boolean wall = x == 0 || x == 4 || z == 0 || z == 4;
                    if (!wall) continue;
                    boolean door = x == 2 && z == 0 && y < 2;
                    boolean window = y == 1 && (((x == 0 || x == 4) && z == 2) || (x == 2 && z == 4));
                    if (door || window) continue;
                    l.add(o.add(x, y, z));
                }
            }
        }
        for (int x = 0; x < 5; x++) for (int z = 0; z < 5; z++) l.add(o.add(x, 3, z));
        return l;
    }

    private void tickBuild(ServerWorld sw) {
        if (planIdx >= plan.size()) {
            say(pick(DONE) + " Дом построен!");
            task = Task.IDLE;
            return;
        }
        thought = "строю дом " + planIdx + "/" + plan.size();
        BlockPos stand = buildOrigin.add(2, 0, -2);
        if (getBlockPos().getSquaredDistance(stand) > 6) {
            if (age % 10 == 0 && getNavigation().isIdle()) {
                if (++buildFails > 4) {
                    refreshPositionAfterTeleport(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5);
                } else {
                    getNavigation().startMovingTo(stand.getX() + 0.5, stand.getY(), stand.getZ() + 0.5, 1.2);
                }
            }
            return;
        }
        getNavigation().stop();
        if (age % 4 != 0) return;

        BlockPos p = plan.get(planIdx);
        BlockState cur = sw.getBlockState(p);
        getLookControl().lookAt(Vec3d.ofCenter(p));
        if (cur.isAir() || cur.isReplaceable()) {
            Block b = takeBuildBlock();
            if (b == null) {
                say("Материалы кончились. Принеси досок или скажи «бот добудь дерево».");
                task = Task.IDLE;
                return;
            }
            sw.setBlockState(p, b.getDefaultState());
            sw.playSound(null, p, SoundEvents.BLOCK_WOOD_PLACE, SoundCategory.BLOCKS, 1f, 1f);
            swingHand(Hand.MAIN_HAND);
        }
        planIdx++;
    }

    private int planks() {
        int n = 0;
        for (int i = 0; i < inv.size(); i++) if (inv.getStack(i).isIn(ItemTags.PLANKS)) n += inv.getStack(i).getCount();
        return n;
    }

    private int logs() {
        int n = 0;
        for (int i = 0; i < inv.size(); i++) if (inv.getStack(i).isIn(ItemTags.LOGS)) n += inv.getStack(i).getCount();
        return n;
    }

    private void craftPlanks(int needPlanks) {
        while (planks() < needPlanks) {
            boolean found = false;
            for (int i = 0; i < inv.size(); i++) {
                ItemStack s = inv.getStack(i);
                if (s.isIn(ItemTags.LOGS)) {
                    s.decrement(1);
                    if (s.isEmpty()) inv.setStack(i, ItemStack.EMPTY);
                    inv.addStack(new ItemStack(Items.OAK_PLANKS, 4));
                    found = true;
                    break;
                }
            }
            if (!found) return;
        }
    }

    private Block takeBuildBlock() {
        for (int i = 0; i < inv.size(); i++) {
            ItemStack s = inv.getStack(i);
            if (s.isIn(ItemTags.PLANKS) && s.getItem() instanceof BlockItem bi) {
                s.decrement(1);
                if (s.isEmpty()) inv.setStack(i, ItemStack.EMPTY);
                return bi.getBlock();
            }
        }
        return null;
    }

    // ---------- «мысли» бота: показываем владельцу, когда у него в руке палка ----------
    private void showThoughts(ServerWorld sw, ServerPlayerEntity owner) {
        boolean stick = owner.getMainHandStack().isOf(Items.STICK) || owner.getOffHandStack().isOf(Items.STICK);
        if (!stick) return;
        if (age % 10 == 0) owner.sendMessage(Text.literal("Бот думает: " + thought), true);
        if (age % 4 != 0) return;

        Path path = getNavigation().getCurrentPath();
        if (path != null) {
            int end = Math.min(path.getLength(), path.getCurrentNodeIndex() + 60);
            for (int i = path.getCurrentNodeIndex(); i < end; i++) {
                PathNode n = path.getNode(i);
                sw.spawnParticles(owner, ParticleTypes.END_ROD, true, n.x + 0.5, n.y + 0.2, n.z + 0.5, 1, 0, 0, 0, 0);
            }
        }
        if (task == Task.GOTO && target != null) column(sw, owner, target);
        if (task == Task.BUILD && buildOrigin != null) column(sw, owner, buildOrigin);
        if (digPos != null) {
            sw.spawnParticles(owner, ParticleTypes.CRIT, true, digPos.getX() + 0.5, digPos.getY() + 0.5, digPos.getZ() + 0.5, 6, 0.3, 0.3, 0.3, 0);
        }
    }

    private void column(ServerWorld sw, ServerPlayerEntity owner, BlockPos p) {
        for (int i = 0; i < 6; i++) {
            sw.spawnParticles(owner, ParticleTypes.HAPPY_VILLAGER, true, p.getX() + 0.5, p.getY() + i * 0.4, p.getZ() + 0.5, 1, 0, 0, 0, 0);
        }
    }

    // ---------- «живость» ----------
    private void ambient(ServerWorld sw) {
        long tod = sw.getTimeOfDay() % 24000L;
        if (tod > 13000 && tod < 13300 && !nightSaid) { nightSaid = true; say(pick(NIGHT)); }
        if (tod < 1000) nightSaid = false;
        if (task == Task.IDLE && age - lastSay > 2400 && random.nextInt(10) == 0) say(pick(IDLE_TALK));
    }

    @Override
    public boolean damage(ServerWorld world, DamageSource source, float amount) {
        boolean r = super.damage(world, source, amount);
        if (r && age - lastHurtSay > 60) {
            lastHurtSay = age;
            say(pick(HURT));
        }
        return r;
    }

    @Override
    public void onDeath(DamageSource source) {
        if (getWorld() instanceof ServerWorld sw) {
            for (int i = 0; i < inv.size(); i++) {
                if (!inv.getStack(i).isEmpty()) ItemScatterer.spawn(sw, getX(), getY(), getZ(), inv.getStack(i).copy());
            }
            say("Вот и всё... Передай, что я был хорошим ботом.");
        }
        super.onDeath(source);
    }
}
