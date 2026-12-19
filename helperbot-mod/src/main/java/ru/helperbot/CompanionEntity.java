package ru.helperbot;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.PillarBlock;
import net.minecraft.block.StairsBlock;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.ai.goal.SwimGoal;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.ai.pathing.PathNode;
import net.minecraft.entity.ai.pathing.PathNodeType;
import net.minecraft.entity.attribute.DefaultAttributeContainer;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.PathAwareEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.SimpleInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.FluidTags;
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
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Бот-помощник v2.
 *
 * Мозг: задача (Task) -> "думаю" (планирую путь) -> иду по найденному пути ИЛИ, если пути нет / застрял,
 * сам прокладываю дорогу: ломаю преграды, ставлю мостики, строю лесенки вверх и вниз.
 * Учится: помнит места ресурсов, опасные/недоступные точки, неудачные направления поиска, растёт в уровне.
 */
public class CompanionEntity extends PathAwareEntity {

    enum Task { IDLE, FOLLOW, GOTO, MINE, BUILD }

    // =====================================================================
    //  Что можно добывать
    // =====================================================================
    static final class Res {
        final String key, title;
        final Predicate<BlockState> test;

        Res(String key, String title, Predicate<BlockState> test) {
            this.key = key;
            this.title = title;
            this.test = test;
        }

        static final Res WOOD = new Res("wood", "дерево", s -> s.isIn(BlockTags.LOGS));
        static final Res STONE = new Res("stone", "камень",
                s -> s.isOf(Blocks.STONE) || s.isOf(Blocks.COBBLESTONE) || s.isOf(Blocks.DEEPSLATE));
        static final Res COAL = new Res("coal", "уголь", s -> s.isIn(BlockTags.COAL_ORES));
        static final Res IRON = new Res("iron", "железо", s -> s.isIn(BlockTags.IRON_ORES));
        static final Res GOLD = new Res("gold", "золото", s -> s.isIn(BlockTags.GOLD_ORES));
        static final Res COPPER = new Res("copper", "медь", s -> s.isIn(BlockTags.COPPER_ORES));
        static final Res DIAMOND = new Res("diamond", "алмазы", s -> s.isIn(BlockTags.DIAMOND_ORES));
        static final Res EMERALD = new Res("emerald", "изумруды", s -> s.isIn(BlockTags.EMERALD_ORES));
        static final Res LAPIS = new Res("lapis", "лазурит", s -> s.isIn(BlockTags.LAPIS_ORES));
        static final Res REDSTONE = new Res("redstone", "редстоун", s -> s.isIn(BlockTags.REDSTONE_ORES));
        static final Res QUARTZ = new Res("quartz", "кварц", s -> s.isOf(Blocks.NETHER_QUARTZ_ORE));
        static final Res DEBRIS = new Res("debris", "древние обломки", s -> s.isOf(Blocks.ANCIENT_DEBRIS));
        static final Res SAND = new Res("sand", "песок", s -> s.isOf(Blocks.SAND) || s.isOf(Blocks.RED_SAND));
        static final Res GRAVEL = new Res("gravel", "гравий", s -> s.isOf(Blocks.GRAVEL));
        static final Res CLAY = new Res("clay", "глину", s -> s.isOf(Blocks.CLAY));
        static final Res DIRT = new Res("dirt", "землю", s -> s.isIn(BlockTags.DIRT));
        static final Res SNOW = new Res("snow", "снег", s -> s.isOf(Blocks.SNOW_BLOCK) || s.isOf(Blocks.SNOW));
        static final Res SANDSTONE = new Res("sandstone", "песчаник", s -> s.isOf(Blocks.SANDSTONE) || s.isOf(Blocks.RED_SANDSTONE));
        static final Res OBSIDIAN = new Res("obsidian", "обсидиан", s -> s.isOf(Blocks.OBSIDIAN));
        static final Res PUMPKIN = new Res("pumpkin", "тыквы", s -> s.isOf(Blocks.PUMPKIN));
        static final Res MELON = new Res("melon", "арбузы", s -> s.isOf(Blocks.MELON));
        static final Res LEAVES = new Res("leaves", "листву", s -> s.isIn(BlockTags.LEAVES));
        static final Res ANY_ORE = new Res("ore", "руду",
                s -> s.isIn(BlockTags.COAL_ORES) || s.isIn(BlockTags.IRON_ORES) || s.isIn(BlockTags.COPPER_ORES)
                        || s.isIn(BlockTags.GOLD_ORES) || s.isIn(BlockTags.DIAMOND_ORES) || s.isIn(BlockTags.EMERALD_ORES)
                        || s.isIn(BlockTags.LAPIS_ORES) || s.isIn(BlockTags.REDSTONE_ORES));
        /** Блоки, которые бот ставит под ноги и в мосты. */
        static final Res BUILDING = new Res("building", "стройматериалы",
                s -> s.isIn(BlockTags.DIRT) || s.isOf(Blocks.STONE) || s.isOf(Blocks.COBBLESTONE) || s.isOf(Blocks.DEEPSLATE));
    }

    private record Alias(String[] keys, Res res) { }

    private static final List<Alias> ALIASES = List.of(
            new Alias(new String[]{"дерев", "древес", "брев", "дуб", "дров", "берез", "берёз", "ёлк", "елк", "сосн"}, Res.WOOD),
            new Alias(new String[]{"камн", "булыж"}, Res.STONE),
            new Alias(new String[]{"угол", "угл"}, Res.COAL),
            new Alias(new String[]{"желез"}, Res.IRON),
            new Alias(new String[]{"золот"}, Res.GOLD),
            new Alias(new String[]{"медь", "меди", "медн"}, Res.COPPER),
            new Alias(new String[]{"алмаз"}, Res.DIAMOND),
            new Alias(new String[]{"изумруд"}, Res.EMERALD),
            new Alias(new String[]{"лазурит"}, Res.LAPIS),
            new Alias(new String[]{"редстоун", "красную пыль", "красной пыл"}, Res.REDSTONE),
            new Alias(new String[]{"кварц"}, Res.QUARTZ),
            new Alias(new String[]{"незерит", "обломк"}, Res.DEBRIS),
            new Alias(new String[]{"песчаник"}, Res.SANDSTONE),
            new Alias(new String[]{"песок", "песк"}, Res.SAND),
            new Alias(new String[]{"гравий", "гравия"}, Res.GRAVEL),
            new Alias(new String[]{"глин"}, Res.CLAY),
            new Alias(new String[]{"земл", "грязь", "грунт"}, Res.DIRT),
            new Alias(new String[]{"снег"}, Res.SNOW),
            new Alias(new String[]{"обсидиан"}, Res.OBSIDIAN),
            new Alias(new String[]{"тыкв"}, Res.PUMPKIN),
            new Alias(new String[]{"арбуз"}, Res.MELON),
            new Alias(new String[]{"листв", "листья"}, Res.LEAVES),
            new Alias(new String[]{"блок", "строймат"}, Res.BUILDING),
            new Alias(new String[]{"руд"}, Res.ANY_ORE));

    // =====================================================================
    //  Константы
    // =====================================================================
    private static final double REACH2 = 3.4 * 3.4;        // дальность ломания блоков
    private static final double BUILD_REACH2 = 9.5 * 9.5;   // «волшебная» дальность стройки
    private static final double INF = 1e9;
    private static final Direction[] HOR = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    private static final int M_NONE = 0, M_THINK = 1, M_WALK = 2, M_TUNNEL = 3;

    private static final Predicate<ItemStack> LOGS_P = s -> s.isIn(ItemTags.LOGS);
    private static final Predicate<ItemStack> PLANKS_P = s -> s.isIn(ItemTags.PLANKS);
    private static final Predicate<ItemStack> COBBLE_P = s -> s.isOf(Items.COBBLESTONE) || s.isOf(Items.COBBLED_DEEPSLATE);

    // =====================================================================
    //  Фразы
    // =====================================================================
    private static final String[] BIRTH = {
            "Я родился! Привет, мир кубов! Я твой бот-помощник. Скажи «бот помоги» — расскажу, что умею.",
            "Ух ты, я появился на свет! Теперь я твой верный помощник. Командуй!"};
    private static final String[] GREET = {"Привет! Чем займёмся?", "О, привет! Готов работать.", "Здарова! Что делаем?"};
    private static final String[] HOW = {"Отлично! Кубы, руда, красота.", "Бот не жалуется. Давай что-нибудь построим?"};
    private static final String[] THANKS = {"Обращайся!", "Всегда пожалуйста!", "Это моя работа :)"};
    private static final String[] PRAISE = {"Стараюсь!", "Приятно слышать!", "Я могу ещё лучше."};
    private static final String[] WHO = {"Я бот-помощник. Копаю, строю, хожу куда скажешь и учусь на ошибках."};
    private static final String[] ACK = {"Понял!", "Есть, босс!", "Уже бегу!", "Принято."};
    private static final String[] DONE = {"Готово!", "Сделано, командир.", "Закончил!"};
    private static final String[] ARRIVED = {"Я на месте.", "Пришёл!", "Дошёл. Что дальше?"};
    private static final String[] IDLE_TALK = {
            "Скучно... может, построим что-нибудь?", "Интересно, тут есть алмазы?",
            "Если что, я умею рубить, копать и строить.", "Я бы съел яблоко. Хотя я бот.", "Хорошая погодка для стройки!"};
    private static final String[] NIGHT = {"Скоро ночь, мобы вылезут. Может, построим дом?", "Темнеет... держись рядом."};
    private static final String[] HURT = {"Ай!", "Больно же!", "Эй, не бей меня!"};

    // =====================================================================
    //  Состояние
    // =====================================================================
    private UUID ownerId;
    private Vec3d ownerPos;
    private final SimpleInventory inv = new SimpleInventory(36);
    private Task task = Task.IDLE;
    private String thought = "жду приказов";
    private long lastSay, lastHurtSay;
    private boolean nightSaid;
    private int idleFar, waterTicks;

    // GOTO
    private BlockPos target;
    private BlockPos lastWand;

    // умное движение
    private int mvMode = M_NONE, mvNext, mvThink, mvReplans, mvSteps, stuckCount;
    private BlockPos mvGoal;
    private Path mvPath;
    private Vec3d lastSample = Vec3d.ZERO;
    private boolean saidStuck, moveFailed, needBlocks, gathering;

    // низкоуровневые действия
    private enum ActType { BREAK, PLACE, MOVE }
    private record Act(ActType type, BlockPos pos) { }
    private final ArrayDeque<Act> acts = new ArrayDeque<>();
    private int actTicks, digTicks, digNeed;
    private BlockPos curDig;

    // добыча
    private Res res;
    private int goal, mined;
    private BlockPos mineTarget, mineStand;
    private Runnable afterMine;
    private boolean exploring;
    private BlockPos exploreGoal;
    private int exploreBucket, exploreTries;

    // стройка
    private enum Mat { COBBLE, LOG, LOG_X, PLANK, STAIR, WINDOW, DOOR }

    private static final class Place {
        final BlockPos pos;
        final Mat mat;
        final Direction dir;
        final boolean optional;
        int standIdx;
        BlockPos stand;

        Place(BlockPos pos, Mat mat, Direction dir, boolean optional) {
            this.pos = pos;
            this.mat = mat;
            this.dir = dir;
            this.optional = optional;
        }
    }

    private List<Place> plan = new ArrayList<>();
    private int planIdx, buildFails, matLoops, noMat, resLogs, resCobble, needPlanks;

    // ---- обучение / память (сохраняется в мире) ----
    private final Map<String, BlockPos> places = new LinkedHashMap<>();
    private final Map<String, String> phrases = new LinkedHashMap<>();
    private final Map<String, List<BlockPos>> spots = new HashMap<>();
    private final Set<BlockPos> badSpots = new HashSet<>();
    private final Map<String, Integer> lessons = new HashMap<>();
    private final float[] dirScore = {1, 1, 1, 1, 1, 1, 1, 1};
    private int xp;

    public CompanionEntity(EntityType<? extends PathAwareEntity> type, World world) {
        super(type, world);
        setPersistent();
        setCustomNameVisible(true);
        setCustomName(Text.literal("Бот"));
        setPathfindingPenalty(PathNodeType.WATER, -1.0f);        // воду не любит — в море не лезет
        setPathfindingPenalty(PathNodeType.WATER_BORDER, 6.0f);
    }

    public static DefaultAttributeContainer.Builder createAttributes() {
        return MobEntity.createMobAttributes()
                .add(EntityAttributes.MAX_HEALTH, 30.0)
                .add(EntityAttributes.MOVEMENT_SPEED, 0.3)
                .add(EntityAttributes.FOLLOW_RANGE, 64.0)
                .add(EntityAttributes.ATTACK_DAMAGE, 2.0);
    }

    @Override
    protected void initGoals() {
        // Только плавание. Взгляд (и «мотание головой») бот теперь контролирует сам.
        goalSelector.add(0, new SwimGoal(this));
    }

    // =====================================================================
    //  Владелец и сохранение
    // =====================================================================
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
        spots.forEach((k, l) -> sp.putLongArray(k, l.stream().mapToLong(BlockPos::asLong).toArray()));
        nbt.put("HelperSpots", sp);
        nbt.putLongArray("HelperBad", badSpots.stream().limit(300).mapToLong(BlockPos::asLong).toArray());
        NbtCompound ls = new NbtCompound();
        lessons.forEach((k, v) -> ls.putInt(k, v));
        nbt.put("HelperLessons", ls);
        NbtCompound ds = new NbtCompound();
        for (int i = 0; i < 8; i++) ds.putFloat("d" + i, dirScore[i]);
        nbt.put("HelperDirs", ds);
        nbt.putInt("HelperXp", xp);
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
        badSpots.clear();
        lessons.clear();
        NbtCompound pl = nbt.getCompound("HelperPlaces");
        for (String k : pl.getKeys()) places.put(k, BlockPos.fromLong(pl.getLong(k)));
        NbtCompound ph = nbt.getCompound("HelperPhrases");
        for (String k : ph.getKeys()) phrases.put(k, ph.getString(k));
        NbtCompound sp = nbt.getCompound("HelperSpots");
        for (String k : sp.getKeys()) {
            List<BlockPos> l = new ArrayList<>();
            for (long v : sp.getLongArray(k)) l.add(BlockPos.fromLong(v));
            if (!l.isEmpty()) spots.put(k, l);
        }
        for (long v : nbt.getLongArray("HelperBad")) badSpots.add(BlockPos.fromLong(v));
        NbtCompound ls = nbt.getCompound("HelperLessons");
        for (String k : ls.getKeys()) lessons.put(k, ls.getInt(k));
        NbtCompound ds = nbt.getCompound("HelperDirs");
        for (int i = 0; i < 8; i++) if (ds.contains("d" + i)) dirScore[i] = ds.getFloat("d" + i);
        xp = nbt.getInt("HelperXp");
    }

    private void bump(String lesson) { lessons.merge(lesson, 1, Integer::sum); }

    private int level() { return Math.min(12, 1 + xp / 30); }

    private void gainXp(int n) {
        int before = level();
        xp += n;
        if (level() > before) say("Я стал умнее! Уровень " + level() + " — теперь работаю быстрее.");
    }

    // =====================================================================
    //  Речь
    // =====================================================================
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

    // =====================================================================
    //  Команды
    // =====================================================================
    public void commandGoto(BlockPos pos, boolean fromWand) {
        stopWork();
        task = Task.GOTO;
        target = pos;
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
        acts.clear();
        clearDig();
        resetMove();
        task = Task.IDLE;
        mineTarget = null;
        mineStand = null;
        afterMine = null;
        exploring = false;
        gathering = false;
        needBlocks = false;
        moveFailed = false;
    }

    private void startMine(Res r, int n, Runnable then) {
        stopWork();
        task = Task.MINE;
        res = r;
        goal = n;
        mined = 0;
        exploreTries = 0;
        afterMine = then;
    }

    private void setTool(Item item) {
        if (!getEquippedStack(EquipmentSlot.MAINHAND).isOf(item)) {
            equipStack(EquipmentSlot.MAINHAND, new ItemStack(item));
        }
    }

    private void setToolFor(BlockState st) {
        Item tool = Items.AIR;
        if (st.isIn(BlockTags.AXE_MINEABLE)) tool = Items.IRON_AXE;
        else if (st.isIn(BlockTags.SHOVEL_MINEABLE)) tool = Items.IRON_SHOVEL;
        else if (st.isIn(BlockTags.PICKAXE_MINEABLE)) tool = Items.IRON_PICKAXE;
        setTool(tool);
    }

    // =====================================================================
    //  Чат
    // =====================================================================
    private static final Pattern WORD_BOT = Pattern.compile("(?<![а-яёa-z])бот(?![а-яёa-z])");
    private static final Pattern NUMBER = Pattern.compile("(\\d+)");

    private static boolean has(String t, String... keys) {
        for (String k : keys) if (t.contains(k)) return true;
        return false;
    }

    public void onOwnerChat(ServerPlayerEntity owner, String raw) {
        String t = raw.toLowerCase(Locale.ROOT).trim();
        if (!WORD_BOT.matcher(t).find()) return;

        // --- обучение ---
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
            badSpots.clear();
            lessons.clear();
            say("Всё забыл. Начинаю с чистого листа (уровень остался).");
            return;
        }
        if (has(t, "что ты знаешь", "что запомнил", "чему научился")) {
            int n = spots.values().stream().mapToInt(List::size).sum();
            int l = lessons.values().stream().mapToInt(Integer::intValue).sum();
            say("Уровень " + level() + " (опыт " + xp + "). Места: " + (places.isEmpty() ? "нет" : String.join(", ", places.keySet()))
                    + ". Фраз: " + phrases.size() + ". Мест с ресурсами: " + n + ". Опасных точек: " + badSpots.size()
                    + ". Уроков из ошибок: " + l + ".");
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

        // --- обычные фразы ---
        if (has(t, "привет", "здаров", "здравств", "хай")) { say(pick(GREET)); return; }
        if (has(t, "как дела", "как ты", "как жизнь")) { say(pick(HOW)); return; }
        if (has(t, "спасиб", "благодар")) { say(pick(THANKS)); return; }
        if (has(t, "молодец", "красав", "умница", "круто")) { say(pick(PRAISE)); return; }
        if (has(t, "как тебя зовут", "ты кто", "кто ты")) { say(pick(WHO)); return; }
        if (has(t, "стоп", "стой", "хватит", "отмена")) { stopWork(); say("Остановился."); return; }

        // --- работа ---
        if (has(t, "построй", "строй", "постро")) {
            BlockPos origin;
            if (lastWand != null) {
                origin = lastWand.add(-3, 0, -3);
            } else {
                BlockPos c = owner.getBlockPos().offset(owner.getHorizontalFacing(), 8);
                origin = c.add(-3, 0, -3);
            }
            lastWand = null;
            startBuild(origin);
            return;
        }
        if (has(t, "добуд", "накопай", "копай", "руби", "нарубай", "собери", "принеси", "добыч", "найди")) {
            Res r = parseRes(t);
            if (r == null) { say("Не понял, что добывать. Скажи: дерево, камень, уголь, железо, золото, алмазы, песок, руду... или название блока."); return; }
            Matcher m = NUMBER.matcher(t);
            int n = m.find() ? MathHelper.clamp(Integer.parseInt(m.group(1)), 1, 256) : 16;
            startMine(r, n, null);
            say(pick(ACK) + " Добуду " + r.title + " ×" + n + ".");
            return;
        }
        if (has(t, "за мной", "следуй", "иди за")) { commandFollow(); return; }
        if (has(t, "сюда", "ко мне", "подойди")) { commandGoto(owner.getBlockPos(), true); return; }
        if (has(t, "отдай", "дай ")) { giveAll(owner); return; }
        if (has(t, "инвентар", "что у тебя", "рюкзак")) { reportInventory(); return; }
        if (has(t, "что делаешь", "статус", "чем занят")) { say("Сейчас: " + thought + "."); return; }
        if (has(t, "помоги", "помощь", "что умеешь", "команды")) {
            say("Пиши «бот ...»: иди сюда · за мной · стоп · добудь <что угодно> [число] · построй дом · отдай · что у тебя · "
                    + "запомни место <имя> · иди на <имя> · запомни: фраза = ответ · что ты знаешь · забудь. "
                    + "Палкой тыкай в землю (даже на дерево!) — пойду туда.");
            return;
        }
        say("Не понял. Скажи «бот помоги» — расскажу, что умею.");
    }

    private Res parseRes(String t) {
        for (Alias a : ALIASES) {
            for (String k : a.keys()) if (t.contains(k)) return a.res();
        }
        Res best = null;
        int bl = 0;
        for (Block b : Registries.BLOCK) {
            String id = Registries.BLOCK.getId(b).getPath();
            if (id.length() >= 4 && id.length() > bl && (t.contains(id) || t.contains(id.replace('_', ' ')))) {
                best = new Res("id:" + id, id.replace('_', ' '), s -> s.isOf(b));
                bl = id.length();
            }
        }
        return best;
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

    // =====================================================================
    //  Главный цикл
    // =====================================================================
    @Override
    public void tick() {
        super.tick();
        if (!(getWorld() instanceof ServerWorld sw)) return;

        ServerPlayerEntity owner = ownerId == null ? null : sw.getServer().getPlayerManager().getPlayer(ownerId);
        if (owner != null && owner.getWorld() != sw) owner = null;
        ownerPos = owner != null ? owner.getPos() : null;

        if (age % 20 == 0) {
            Vec3d p = getPos();
            if (mvMode == M_WALK && !getNavigation().isIdle() && p.squaredDistanceTo(lastSample) < 0.09) stuckCount++;
            else stuckCount = 0;
            lastSample = p;
        }

        tickWater(sw, owner);

        if (task != Task.MINE && task != Task.BUILD && task != Task.GOTO) acts.clear();

        if (!tickActs(sw)) {
            if (needBlocks) {
                needBlocks = false;
                gatherThenResume();
            } else {
                switch (task) {
                    case FOLLOW -> tickFollow(owner);
                    case GOTO -> tickGoto(sw);
                    case MINE -> tickMine(sw);
                    case BUILD -> tickBuild(sw);
                    default -> tickIdle(owner);
                }
            }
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
        if (owner != null) {
            if (squaredDistanceTo(owner) < 64) getLookControl().lookAt(owner, 30f, 30f);
            if (squaredDistanceTo(owner) > 32 * 32) {
                if (++idleFar > 300) {
                    idleFar = 0;
                    task = Task.FOLLOW;
                    say("Эй, подожди меня! Иду к тебе.");
                }
            } else {
                idleFar = 0;
            }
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

    private void tickGoto(ServerWorld sw) {
        if (moveFailed) {
            moveFailed = false;
            bump("goto_fail");
            say("Не получилось добраться: слишком сложно. Попробуй ткнуть палкой ближе.");
            stopWork();
            return;
        }
        BlockPos t = target;
        boolean arrived = moveTowards(sw, t,
                () -> hdist(t) < 1.6 && Math.abs(getY() - t.getY()) < 1.7, "к точке");
        if (arrived) {
            task = Task.IDLE;
            mvMode = M_NONE;
            say(pick(ARRIVED));
        }
    }

    private double hdist(BlockPos p) {
        return Math.hypot(getX() - (p.getX() + 0.5), getZ() - (p.getZ() + 0.5));
    }

    // =====================================================================
    //  Вода
    // =====================================================================
    private void tickWater(ServerWorld sw, ServerPlayerEntity owner) {
        if (!isTouchingWater()) { waterTicks = 0; return; }
        if (++waterTicks < 30 || age % 20 != 0) return;
        BlockPos o = getBlockPos();
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos c : BlockPos.iterate(o.add(-10, -3, -10), o.add(10, 3, 10))) {
            if (!standable(sw, c)) continue;
            double d = c.getSquaredDistance(getPos());
            if (d < bd) { bd = d; best = c.toImmutable(); }
        }
        if (best != null) {
            getNavigation().startMovingTo(best.getX() + 0.5, best.getY(), best.getZ() + 0.5, 1.3);
            thought = "выбираюсь из воды";
            bump("water");
        } else if (owner != null) {
            getNavigation().startMovingTo(owner, 1.3);
        }
    }

    // =====================================================================
    //  Умное перемещение: думаю -> иду / прокладываю путь
    // =====================================================================
    private void resetMove() {
        mvMode = M_NONE;
        mvGoal = null;
        mvPath = null;
        mvReplans = 0;
        mvSteps = 0;
        stuckCount = 0;
        saidStuck = false;
        getNavigation().stop();
    }

    private boolean pathWet(ServerWorld sw, Path p) {
        for (int i = 0; i < p.getLength(); i++) {
            PathNode n = p.getNode(i);
            BlockPos b = new BlockPos(n.x, n.y, n.z);
            if (sw.getFluidState(b).isIn(FluidTags.WATER) || sw.getFluidState(b.down()).isIn(FluidTags.WATER)) return true;
        }
        return false;
    }

    /** true — дошёл. Иначе продолжает двигаться (или ставит moveFailed). */
    private boolean moveTowards(ServerWorld sw, BlockPos goalCell, BooleanSupplier arrived, String what) {
        if (arrived.getAsBoolean()) {
            getNavigation().stop();
            mvMode = M_NONE;
            mvGoal = null;
            return true;
        }
        if (mvGoal == null || !mvGoal.equals(goalCell)) {
            resetMove();
            mvGoal = goalCell;
        }
        Vec3d g = Vec3d.ofBottomCenter(goalCell);
        switch (mvMode) {
            case M_NONE -> {
                Path p = getNavigation().findPathTo(goalCell, 0);
                boolean walk = p != null && p.reachesTarget() && p.getLength() < 160 && !pathWet(sw, p);
                if (!walk) bump("unreachable");
                mvPath = walk ? p : null;
                mvNext = walk ? M_WALK : M_TUNNEL;
                mvMode = M_THINK;
                mvThink = 16;
                thought = "думаю, как добраться: " + what;
            }
            case M_THINK -> {
                getNavigation().stop();
                getLookControl().lookAt(g.x, g.y + 1, g.z);
                if (--mvThink <= 0) {
                    mvMode = mvNext;
                    if (mvMode == M_WALK) {
                        if (mvPath != null && getNavigation().startMovingAlong(mvPath, 1.2)) {
                            thought = "иду: " + what;
                        } else {
                            mvMode = M_TUNNEL;
                        }
                    }
                    if (mvMode == M_TUNNEL) {
                        thought = "прокладываю путь: " + what;
                        if (!saidStuck) { saidStuck = true; say("Пешком не пройти — буду строить путь сам."); }
                    }
                }
            }
            case M_WALK -> {
                thought = "иду: " + what;
                if (getNavigation().isIdle()) {
                    if (++mvReplans > 3) {
                        bump("walkfail");
                        mvMode = M_TUNNEL;
                    } else {
                        mvMode = M_NONE;
                    }
                } else if (stuckCount >= 3) {
                    getNavigation().stop();
                    stuckCount = 0;
                    bump("stuck");
                    mvMode = M_TUNNEL;
                    if (!saidStuck) { saidStuck = true; say("Застрял! Начинаю строить путь."); }
                }
            }
            case M_TUNNEL -> {
                thought = "строю путь: " + what;
                if (!isOnGround() && !isTouchingWater()) return false;
                if (++mvSteps > 140) {
                    moveFailed = true;
                    return false;
                }
                if (mvSteps % 5 == 0) {
                    Path p = getNavigation().findPathTo(goalCell, 0);
                    if (p != null && p.reachesTarget() && !pathWet(sw, p)) {
                        mvPath = p;
                        mvMode = M_WALK;
                        mvReplans = 0;
                        getNavigation().startMovingAlong(p, 1.2);
                        return false;
                    }
                }
                stepToward(sw, goalCell);
            }
            default -> mvMode = M_NONE;
        }
        return false;
    }

    // =====================================================================
    //  Прокладывание пути: ломаем преграды, мостим, строим лесенки
    // =====================================================================
    private void stepToward(ServerWorld sw, BlockPos goalCell) {
        BlockPos feet = getBlockPos();
        int dy = goalCell.getY() - feet.getY();
        int vy = dy >= 2 ? 1 : (dy <= -2 ? -1 : 0);
        int[] options = vy != 0 ? new int[]{vy, 0} : new int[]{0};
        List<Act> best = null;
        for (int vv : options) {
            double bestCost = INF;
            for (Direction dir : HOR) {
                List<Act> out = new ArrayList<>();
                double cost = stepActs(sw, feet, dir, vv, out);
                if (cost >= INF) continue;
                BlockPos t = feet.offset(dir).add(0, vv, 0);
                cost += Math.hypot(t.getX() - goalCell.getX(), t.getZ() - goalCell.getZ()) * 0.6;
                if (cost < bestCost) { bestCost = cost; best = out; }
            }
            if (best != null) break;
        }
        if (best == null) {
            moveFailed = true;
            bump("nostep");
            return;
        }
        acts.addAll(best);
    }

    private double stepActs(ServerWorld sw, BlockPos feet, Direction dir, int vy, List<Act> out) {
        BlockPos b = feet.offset(dir);
        BlockPos t = b.add(0, vy, 0);
        List<BlockPos> clear = new ArrayList<>();
        if (vy == 1) clear.add(feet.up(2));
        if (vy == -1) clear.add(b.up());
        clear.add(t.up());
        clear.add(t);

        double cost = 0.1;
        for (BlockPos c : clear) {
            BlockState s = sw.getBlockState(c);
            if (!s.getFluidState().isEmpty()) return INF;          // сквозь воду/лаву не лезем
            if (!s.getCollisionShape(sw, c).isEmpty()) {
                if (!canBreak(sw, c) || dangerous(sw, c) || badSpots.contains(c)) return INF;
                cost += 3;
                out.add(new Act(ActType.BREAK, c.toImmutable()));
            }
        }
        BlockPos support = vy == 1 ? b : t.down();
        BlockState ss = sw.getBlockState(support);
        if (ss.getCollisionShape(sw, support).isEmpty()) {
            if (ss.getFluidState().isIn(FluidTags.LAVA)) return INF;
            cost += 1.5;
            out.add(new Act(ActType.PLACE, support.toImmutable()));
        }
        out.add(new Act(ActType.MOVE, t.toImmutable()));
        return cost;
    }

    // =====================================================================
    //  Исполнитель действий
    // =====================================================================
    private boolean tickActs(ServerWorld sw) {
        Act a = acts.peekFirst();
        if (a == null) { actTicks = 0; return false; }
        if (++actTicks > 500) {
            failActs("действие затянулось");
            return false;
        }
        boolean done = switch (a.type()) {
            case BREAK -> doBreak(sw, a.pos());
            case PLACE -> doPlace(sw, a.pos());
            case MOVE -> doMove(a.pos());
        };
        if (done && acts.peekFirst() == a) {
            acts.pollFirst();
            actTicks = 0;
        }
        return !acts.isEmpty();
    }

    private void failActs(String why) {
        acts.clear();
        clearDig();
        moveFailed = true;
        actTicks = 0;
        bump("act:" + why);
    }

    private void clearDig() {
        if (curDig != null) getWorld().setBlockBreakingInfo(getId(), curDig, -1);
        curDig = null;
        digTicks = 0;
    }

    private boolean free(ServerWorld sw, BlockPos p) {
        BlockState s = sw.getBlockState(p);
        return s.getCollisionShape(sw, p).isEmpty() && s.getFluidState().isEmpty();
    }

    private boolean solid(ServerWorld sw, BlockPos p) {
        return !sw.getBlockState(p).getCollisionShape(sw, p).isEmpty();
    }

    private boolean standable(ServerWorld sw, BlockPos c) {
        return free(sw, c) && free(sw, c.up()) && solid(sw, c.down()) && sw.getFluidState(c.down()).isEmpty();
    }

    private boolean dangerous(ServerWorld sw, BlockPos p) {
        for (Direction d : Direction.values()) {
            if (sw.getFluidState(p.offset(d)).isIn(FluidTags.LAVA)) return true;
        }
        return false;
    }

    private boolean touchesWater(ServerWorld sw, BlockPos p) {
        for (Direction d : Direction.values()) {
            if (sw.getFluidState(p.offset(d)).isIn(FluidTags.WATER)) return true;
        }
        return false;
    }

    private boolean exposed(ServerWorld sw, BlockPos p) {
        for (Direction d : Direction.values()) {
            if (free(sw, p.offset(d))) return true;
        }
        return false;
    }

    private boolean canBreak(ServerWorld sw, BlockPos p) {
        BlockState s = sw.getBlockState(p);
        if (s.isAir()) return false;
        if (s.getHardness(sw, p) < 0) return false;
        if (sw.getBlockEntity(p) != null) return false;   // сундуки, печки и т.п. не трогаем
        return true;
    }

    private int digTime(ServerWorld sw, BlockPos p, BlockState st) {
        float h = st.getHardness(sw, p);
        int base = (int) Math.max(6, Math.min(160, h * 22));
        return Math.max(4, (int) (base / (1.0 + 0.1 * (level() - 1))));
    }

    private boolean doBreak(ServerWorld sw, BlockPos pos) {
        BlockState st = sw.getBlockState(pos);
        boolean isTarget = res != null && mineTarget != null && pos.equals(mineTarget);
        if (st.isAir()) return true;
        if (!isTarget && st.getCollisionShape(sw, pos).isEmpty()) return true;
        if (!canBreak(sw, pos)) { failActs("нельзя сломать"); return false; }
        if (dangerous(sw, pos)) {
            badSpots.add(pos.toImmutable());
            bump("lava");
            failActs("рядом лава");
            return false;
        }
        Vec3d eye = getEyePos();
        Vec3d c = Vec3d.ofCenter(pos);
        if (eye.squaredDistanceTo(c) > REACH2 + 1.0) {
            getLookControl().lookAt(c);
            if (age % 10 == 0) getNavigation().startMovingTo(c.x, c.y, c.z, 1.1);
            return false;
        }
        BlockHitResult hit = sw.raycast(new RaycastContext(eye, c, RaycastContext.ShapeType.OUTLINE,
                RaycastContext.FluidHandling.NONE, this));
        if (hit.getType() == HitResult.Type.BLOCK && !hit.getBlockPos().equals(pos)) {
            BlockPos blocker = hit.getBlockPos();
            if (canBreak(sw, blocker) && !dangerous(sw, blocker)) {
                acts.addFirst(new Act(ActType.BREAK, blocker.toImmutable()));
                return false;
            }
            failActs("путь закрыт");
            return false;
        }
        getNavigation().stop();
        if (!pos.equals(curDig)) {
            curDig = pos.toImmutable();
            digTicks = 0;
            digNeed = digTime(sw, pos, st);
            setToolFor(st);
        }
        getLookControl().lookAt(c);
        digTicks++;
        if (digTicks % 5 == 0) swingHand(Hand.MAIN_HAND);
        sw.setBlockBreakingInfo(getId(), pos, Math.min(9, 10 * digTicks / digNeed));
        if (digTicks >= digNeed) {
            harvest(sw, pos, st);
            curDig = null;
            digTicks = 0;
            return true;
        }
        return false;
    }

    private void harvest(ServerWorld sw, BlockPos pos, BlockState st) {
        BlockEntity be = sw.getBlockEntity(pos);
        List<ItemStack> drops = Block.getDroppedStacks(st, sw, pos, be, this, ItemStack.EMPTY);
        sw.setBlockBreakingInfo(getId(), pos, -1);
        sw.breakBlock(pos, false, this);
        for (ItemStack s : drops) {
            ItemStack rest = inv.addStack(s);
            if (!rest.isEmpty()) ItemScatterer.spawn(sw, getX(), getY() + 0.5, getZ(), rest);
        }
        if (res != null && mineTarget != null && pos.equals(mineTarget)) onTargetMined(pos);
    }

    private boolean doPlace(ServerWorld sw, BlockPos pos) {
        BlockState cur = sw.getBlockState(pos);
        if (!cur.getCollisionShape(sw, pos).isEmpty()) return true;
        if (cur.getFluidState().isIn(FluidTags.LAVA)) { failActs("лава"); return false; }
        Vec3d c = Vec3d.ofCenter(pos);
        if (getEyePos().squaredDistanceTo(c) > 20) {
            if (age % 10 == 0) getNavigation().startMovingTo(c.x, c.y, c.z, 1.1);
            return false;
        }
        Block b = takePlaceable();
        if (b == null) {
            acts.clear();
            needBlocks = true;
            return false;
        }
        getLookControl().lookAt(c);
        sw.setBlockState(pos, b.getDefaultState());
        sw.playSound(null, pos, SoundEvents.BLOCK_STONE_PLACE, SoundCategory.BLOCKS, 1f, 1f);
        swingHand(Hand.MAIN_HAND);
        return true;
    }

    private boolean doMove(BlockPos pos) {
        if (actTicks > 100) { failActs("не дошёл"); return false; }
        getNavigation().stop();
        Vec3d c = Vec3d.ofBottomCenter(pos);
        double dx = getX() - c.x, dz = getZ() - c.z;
        double hd = dx * dx + dz * dz;
        if (hd < 0.2 && Math.abs(getY() - c.y) < 1.2) return true;
        getMoveControl().moveTo(c.x, c.y, c.z, 1.0);
        if (c.y > getY() + 0.5 && isOnGround() && hd < 2.5) getJumpControl().setActive();
        return false;
    }

    private static final Block[] PLACEABLES = {
            Blocks.DIRT, Blocks.COARSE_DIRT, Blocks.COBBLESTONE, Blocks.STONE, Blocks.DEEPSLATE, Blocks.COBBLED_DEEPSLATE,
            Blocks.ANDESITE, Blocks.DIORITE, Blocks.GRANITE, Blocks.NETHERRACK, Blocks.OAK_PLANKS};

    private Block takePlaceable() {
        for (Block b : PLACEABLES) {
            Item it = b.asItem();
            for (int i = 0; i < inv.size(); i++) {
                ItemStack s = inv.getStack(i);
                if (!s.isEmpty() && s.isOf(it)) {
                    s.decrement(1);
                    if (s.isEmpty()) inv.setStack(i, ItemStack.EMPTY);
                    return b;
                }
            }
        }
        return null;
    }

    /** Не хватило блоков для моста/лесенки — собираем землю и возвращаемся к задаче. */
    private void gatherThenResume() {
        if (gathering) {
            moveFailed = true;
            return;
        }
        Runnable resume;
        switch (task) {
            case GOTO -> {
                BlockPos t = target;
                resume = () -> commandGoto(t, false);
            }
            case MINE -> {
                Res r = res;
                int rem = Math.max(1, goal - mined);
                Runnable after = afterMine;
                resume = () -> startMine(r, rem, after);
            }
            case BUILD -> resume = () -> task = Task.BUILD;
            default -> resume = null;
        }
        Runnable fin = resume;
        say("Не хватает блоков для пути. Соберу немного земли и камня.");
        startMine(Res.BUILDING, 16, () -> {
            gathering = false;
            if (fin != null) fin.run();
        });
        gathering = true;
    }

    // =====================================================================
    //  Добыча
    // =====================================================================
    private void tickMine(ServerWorld sw) {
        if (moveFailed) {
            if (exploring && mineTarget == null) { runExplore(sw); return; }
            moveFailed = false;
            failTarget();
            return;
        }
        if (mined >= goal) { finishMine(); return; }
        thought = "добываю " + res.title + " " + mined + "/" + goal;

        if (mineTarget == null) {
            if (exploring) { runExplore(sw); return; }
            if (age % 20 != 0) return;
            BlockPos t = findTarget(sw);
            if (t != null) setMineTarget(t);
            else startExplore(sw);
            return;
        }

        BlockState st = sw.getBlockState(mineTarget);
        if (!res.test.test(st)) {
            mineTarget = null;
            mineStand = null;
            resetMove();
            return;
        }
        if (getEyePos().squaredDistanceTo(Vec3d.ofCenter(mineTarget)) <= REACH2) {
            getNavigation().stop();
            mvMode = M_NONE;
            mvGoal = null;
            acts.add(new Act(ActType.BREAK, mineTarget));
            return;
        }
        BlockPos goalCell = mineStand != null ? mineStand : mineTarget;
        BlockPos tg = mineTarget;
        moveTowards(sw, goalCell, () -> getEyePos().squaredDistanceTo(Vec3d.ofCenter(tg)) <= REACH2, res.title);
    }

    private void setMineTarget(BlockPos t) {
        mineTarget = t;
        mineStand = standNear((ServerWorld) getWorld(), t);
        resetMove();
        thought = "нашёл " + res.title + ", иду";
    }

    private void failTarget() {
        if (mineTarget != null) {
            badSpots.add(mineTarget);              // запомнили ошибку: сюда больше не лезем
            bump("fail:" + res.key);
        }
        mineTarget = null;
        mineStand = null;
        resetMove();
    }

    private void onTargetMined(BlockPos pos) {
        mined++;
        gainXp(1);
        List<BlockPos> l = spots.computeIfAbsent(res.key, k -> new ArrayList<>());
        BlockPos f = pos.toImmutable();
        l.removeIf(x -> x.getSquaredDistance(f) < 100);
        l.add(0, f);
        while (l.size() > 5) l.remove(l.size() - 1);
        if (res.key.equals("diamond")) say("АЛМАЗ! Ура!");
    }

    private void finishMine() {
        getNavigation().stop();
        say(pick(DONE) + " Добыл " + res.title + " ×" + mined + ".");
        Runnable next = afterMine;
        task = Task.IDLE;
        afterMine = null;
        if (next != null) next.run();
    }

    private void giveUpMine(String msg) {
        say(msg + " Добыл " + mined + ".");
        task = Task.IDLE;
        mineTarget = null;
        exploring = false;
        afterMine = null;
        gathering = false;
        resetMove();
    }

    private BlockPos standNear(ServerWorld sw, BlockPos t) {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        Vec3d tc = Vec3d.ofCenter(t);
        for (BlockPos c : BlockPos.iterate(t.add(-2, -3, -2), t.add(2, 1, 2))) {
            if (!standable(sw, c)) continue;
            if (new Vec3d(c.getX() + 0.5, c.getY() + 1.62, c.getZ() + 0.5).squaredDistanceTo(tc) > REACH2 - 0.3) continue;
            double d = c.getSquaredDistance(getPos());
            if (d < bd) { bd = d; best = c.toImmutable(); }
        }
        return best;
    }

    private BlockPos findTarget(ServerWorld sw) {
        BlockPos o = getBlockPos();
        int[][] stages = {{20, 12, 12}, {36, 20, 16}, {48, 28, 20}};
        for (int[] s : stages) {
            BlockPos b = scan(sw, o, s[0], s[1], s[2]);
            if (b != null) return b;
        }
        return null;
    }

    private BlockPos scan(ServerWorld sw, BlockPos o, int r, int down, int up) {
        int minY = Math.max(sw.getBottomY(), o.getY() - down);
        int maxY = o.getY() + up;
        double bestC = Double.MAX_VALUE;
        BlockPos best = null;
        BlockPos.Mutable m = new BlockPos.Mutable();
        for (int cx = (o.getX() - r) >> 4; cx <= (o.getX() + r) >> 4; cx++) {
            for (int cz = (o.getZ() - r) >> 4; cz <= (o.getZ() + r) >> 4; cz++) {
                if (!sw.isChunkLoaded(cx, cz)) continue;
                int x0 = Math.max(cx << 4, o.getX() - r), x1 = Math.min((cx << 4) + 15, o.getX() + r);
                int z0 = Math.max(cz << 4, o.getZ() - r), z1 = Math.min((cz << 4) + 15, o.getZ() + r);
                for (int x = x0; x <= x1; x++) {
                    for (int z = z0; z <= z1; z++) {
                        for (int y = minY; y <= maxY; y++) {
                            m.set(x, y, z);
                            BlockState s = sw.getBlockState(m);
                            if (!res.test.test(s)) continue;
                            double c = Math.hypot(x - o.getX(), z - o.getZ()) + 1.5 * Math.abs(y - o.getY());
                            if (c >= bestC) continue;
                            if (badSpots.contains(m)) continue;
                            if (touchesWater(sw, m) || dangerous(sw, m)) continue;
                            if (!exposed(sw, m)) c += 6;
                            if (c >= bestC) continue;
                            bestC = c;
                            best = m.toImmutable();
                        }
                    }
                }
            }
        }
        return best;
    }

    private void startExplore(ServerWorld sw) {
        List<BlockPos> known = spots.get(res.key);
        if (known != null && !known.isEmpty()) {
            exploreGoal = known.get(0);
            exploreBucket = -1;
            exploring = true;
            resetMove();
            say("Помню, где брал " + res.title + ". Иду туда.");
            return;
        }
        if (++exploreTries > 8) {
            giveUpMine("Не нашёл поблизости: " + res.title + ".");
            return;
        }
        for (int tries = 0; tries < 12; tries++) {
            float total = 0;
            for (float f : dirScore) total += f;
            float pick = random.nextFloat() * total;
            int b = 0;
            for (; b < 7; b++) {
                pick -= dirScore[b];
                if (pick <= 0) break;
            }
            double ang = (b + random.nextDouble()) * Math.PI / 4;
            double dist = 22 + random.nextInt(14);
            int x = MathHelper.floor(getX() + Math.cos(ang) * dist);
            int z = MathHelper.floor(getZ() + Math.sin(ang) * dist);
            if (ownerPos != null && Math.hypot(x - ownerPos.x, z - ownerPos.z) > 64) continue;   // дальше мир не «тикает»
            if (!sw.isChunkLoaded(x >> 4, z >> 4)) continue;
            int y = sw.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z);
            if (!sw.getFluidState(new BlockPos(x, y - 1, z)).isEmpty()) continue;                 // не в море
            exploreGoal = new BlockPos(x, y, z);
            exploreBucket = b;
            exploring = true;
            resetMove();
            thought = "иду искать: " + res.title;
            return;
        }
        giveUpMine("Не могу придумать, куда идти за " + res.title + ".");
    }

    private void runExplore(ServerWorld sw) {
        if (moveFailed) {
            moveFailed = false;
            if (exploreBucket >= 0) dirScore[exploreBucket] = Math.max(0.1f, dirScore[exploreBucket] * 0.4f);
            bump("explore_fail");
            exploring = false;
            resetMove();
            return;
        }
        if (age % 30 == 0) {
            BlockPos t = findTarget(sw);
            if (t != null) {
                if (exploreBucket >= 0) dirScore[exploreBucket] = Math.min(3f, dirScore[exploreBucket] * 1.4f);
                exploring = false;
                setMineTarget(t);
                return;
            }
        }
        BlockPos g = exploreGoal;
        boolean arrived = moveTowards(sw, g, () -> hdist(g) < 3.5, "поиск: " + res.title);
        if (arrived) {
            if (exploreBucket >= 0) {
                dirScore[exploreBucket] = Math.max(0.1f, dirScore[exploreBucket] * 0.5f);   // там пусто — запомнил
            } else {
                List<BlockPos> l = spots.get(res.key);
                if (l != null) l.remove(exploreGoal);                                       // старое место иссякло
            }
            exploring = false;
        }
    }

    // =====================================================================
    //  Стройка красивого дома 7x7: фундамент, брёвна-колонны, окна, дверь, крыльцо, двускатная крыша
    // =====================================================================
    private void startBuild(BlockPos origin) {
        if (!(getWorld() instanceof ServerWorld sw)) return;
        plan = makeHousePlan(sw, origin);
        planIdx = 0;
        matLoops = 0;
        noMat = 0;
        buildFails = 0;
        continueBuild();
    }

    private static int roofY(int z) { return 4 + Math.min(z, 6 - z); }

    private static boolean isWindow(int x, int z) {
        if (z == 0) return x == 1 || x == 5;
        if (z == 6) return x == 1 || x == 3 || x == 5;
        if (x == 0 || x == 6) return z == 2 || z == 4;
        return false;
    }

    private List<Place> makeHousePlan(ServerWorld sw, BlockPos o) {
        List<Place> l = new ArrayList<>();
        // фундамент (булыжник) и пол (доски)
        for (int x = 0; x <= 6; x++) {
            for (int z = 0; z <= 6; z++) {
                boolean corner = (x == 0 || x == 6) && (z == 0 || z == 6);
                boolean ring = x == 0 || x == 6 || z == 0 || z == 6;
                if (corner) continue;
                l.add(new Place(o.add(x, 0, z), ring ? Mat.COBBLE : Mat.PLANK, null, false));
            }
        }
        // колонны-брёвна по углам
        for (int cx = 0; cx <= 6; cx += 6) {
            for (int cz = 0; cz <= 6; cz += 6) {
                for (int y = 0; y <= 3; y++) l.add(new Place(o.add(cx, y, cz), Mat.LOG, null, false));
            }
        }
        // стены с окнами и дверью (дверь на севере)
        for (int y = 1; y <= 3; y++) {
            for (int x = 0; x <= 6; x++) {
                for (int z = 0; z <= 6; z++) {
                    boolean ring = x == 0 || x == 6 || z == 0 || z == 6;
                    boolean corner = (x == 0 || x == 6) && (z == 0 || z == 6);
                    if (!ring || corner) continue;
                    if (x == 3 && z == 0 && y <= 2) {
                        if (y == 1) l.add(new Place(o.add(x, y, z), Mat.DOOR, Direction.NORTH, false));
                        continue;
                    }
                    boolean window = y == 2 && isWindow(x, z);
                    l.add(new Place(o.add(x, y, z), window ? Mat.WINDOW : Mat.PLANK, null, false));
                }
            }
        }
        // крыльцо
        for (int x = 2; x <= 4; x++) l.add(new Place(o.add(x, 0, -1), Mat.COBBLE, null, false));
        // фронтоны
        for (int ex = 0; ex <= 6; ex += 6) {
            for (int z = 1; z <= 5; z++) {
                for (int y = 4; y < roofY(z); y++) l.add(new Place(o.add(ex, y, z), Mat.PLANK, null, false));
            }
        }
        // крыша: ступеньки + коньковая балка
        for (int z = 0; z <= 6; z++) {
            for (int x = -1; x <= 7; x++) {
                if (z == 3) l.add(new Place(o.add(x, roofY(z), z), Mat.LOG_X, null, false));
                else l.add(new Place(o.add(x, roofY(z), z), Mat.STAIR, z < 3 ? Direction.SOUTH : Direction.NORTH, false));
            }
        }
        // «юбка» фундамента на неровной земле (только если останется булыжник)
        for (int x = 0; x <= 6; x++) {
            for (int z = 0; z <= 6; z++) {
                if (!(x == 0 || x == 6 || z == 0 || z == 6)) continue;
                for (int y = -1; y >= -2; y--) l.add(new Place(o.add(x, y, z), Mat.COBBLE, null, true));
            }
        }
        // привязываем к точкам, откуда бот строит (север, восток, юг, запад)
        BlockPos[] stands = {standAt(sw, o, 3, -3), standAt(sw, o, 9, 3), standAt(sw, o, 3, 9), standAt(sw, o, -3, 3)};
        int[][] sxz = {{3, -3}, {9, 3}, {3, 9}, {-3, 3}};
        for (Place p : l) {
            int bx = p.pos.getX() - o.getX(), bz = p.pos.getZ() - o.getZ();
            int bi = 0;
            double bd = Double.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                double d = Math.pow(bx - sxz[i][0], 2) + Math.pow(bz - sxz[i][1], 2);
                if (d < bd) { bd = d; bi = i; }
            }
            p.standIdx = bi;
            p.stand = stands[bi];
        }
        l.sort(Comparator.comparingInt((Place p) -> p.standIdx).thenComparingInt(p -> p.pos.getY()));
        return l;
    }

    private BlockPos standAt(ServerWorld sw, BlockPos o, int dx, int dz) {
        int x = o.getX() + dx, z = o.getZ() + dz;
        int y = o.getY();
        if (sw.isChunkLoaded(x >> 4, z >> 4)) y = sw.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z);
        return new BlockPos(x, y, z);
    }

    private void computeNeeds() {
        resLogs = 0;
        resCobble = 0;
        needPlanks = 0;
        for (int i = planIdx; i < plan.size(); i++) {
            Place p = plan.get(i);
            if (p.optional) continue;
            switch (p.mat) {
                case COBBLE -> resCobble++;
                case LOG, LOG_X -> resLogs++;
                case PLANK, STAIR, WINDOW -> needPlanks++;
                case DOOR -> needPlanks += 2;
            }
        }
    }

    private void continueBuild() {
        computeNeeds();
        int logsHave = count(LOGS_P), planksHave = count(PLANKS_P), cobbleHave = count(COBBLE_P);
        int wood = resLogs + (int) Math.ceil(Math.max(0, needPlanks - planksHave) / 4.0);
        int shortLogs = Math.max(0, wood - logsHave);
        int shortCobble = Math.max(0, resCobble - cobbleHave);
        if ((shortLogs > 0 || shortCobble > 0) && ++matLoops > 8) {
            say("Не получается набрать материалы для дома.");
            stopWork();
            return;
        }
        if (shortLogs > 0) {
            say("Для дома нужно ещё ~" + shortLogs + " брёвен. Иду рубить.");
            startMine(Res.WOOD, shortLogs, this::continueBuild);
            return;
        }
        if (shortCobble > 0) {
            say("Нужно ещё ~" + shortCobble + " камня для фундамента. Иду добывать.");
            startMine(Res.STONE, shortCobble, this::continueBuild);
            return;
        }
        stopWork();
        task = Task.BUILD;
        setTool(Items.IRON_AXE);
        say(pick(ACK) + " Материалов хватает — строю дом!");
    }

    private void tickBuild(ServerWorld sw) {
        if (moveFailed) {
            moveFailed = false;
            if (++buildFails >= 2 && planIdx < plan.size()) {
                BlockPos s = plan.get(planIdx).stand;
                refreshPositionAfterTeleport(s.getX() + 0.5, s.getY(), s.getZ() + 0.5);
                buildFails = 0;
                say("Не мог дойти — «телепортировался» к стройке.");
            }
            resetMove();
            return;
        }
        int guard = 0;
        while (planIdx < plan.size() && guard++ < 60 && shouldSkip(sw, plan.get(planIdx))) {
            account(plan.get(planIdx));
            planIdx++;
        }
        if (planIdx >= plan.size()) { finishBuild(); return; }

        Place pl = plan.get(planIdx);
        thought = "строю дом " + planIdx + "/" + plan.size();
        BlockPos stand = pl.stand;
        boolean near = hdist(stand) <= 2.5 && Math.abs(getY() - stand.getY()) < 2.5;
        if (!near) {
            moveTowards(sw, stand, () -> hdist(stand) <= 2.5 && Math.abs(getY() - stand.getY()) < 2.5, "к стройке");
            return;
        }
        getNavigation().stop();
        mvMode = M_NONE;
        mvGoal = null;
        getLookControl().lookAt(Vec3d.ofCenter(pl.pos));
        if (age % 3 != 0) return;
        if (!placePart(sw, pl)) {
            if (++noMat > 5) {
                say("Материалы не набираются. Остановился.");
                stopWork();
                return;
            }
            say("Материалы кончились — пополню запасы.");
            continueBuild();
            return;
        }
        noMat = 0;
        account(pl);
        planIdx++;
    }

    private boolean shouldSkip(ServerWorld sw, Place pl) {
        BlockState cur = sw.getBlockState(pl.pos);
        boolean freeCell = cur.isAir() || cur.isReplaceable();
        if (!freeCell) return true;
        return pl.optional && count(COBBLE_P) <= resCobble;
    }

    private void account(Place pl) {
        if (pl.optional) return;
        switch (pl.mat) {
            case COBBLE -> resCobble = Math.max(0, resCobble - 1);
            case LOG, LOG_X -> resLogs = Math.max(0, resLogs - 1);
            default -> { }
        }
    }

    private void finishBuild() {
        say(pick(DONE) + " Дом готов — заходи! Дверь на севере.");
        gainXp(10);
        task = Task.IDLE;
        plan = new ArrayList<>();
    }

    private boolean placePart(ServerWorld sw, Place pl) {
        BlockState st = null;
        switch (pl.mat) {
            case COBBLE -> {
                if (take(COBBLE_P, 1)) st = Blocks.COBBLESTONE.getDefaultState();
            }
            case LOG, LOG_X -> {
                Block b = takeLogBlock();
                if (b != null) {
                    st = b.getDefaultState();
                    if (pl.mat == Mat.LOG_X && st.contains(PillarBlock.AXIS)) st = st.with(PillarBlock.AXIS, Direction.Axis.X);
                }
            }
            case PLANK -> {
                if (takePlank(1)) st = Blocks.OAK_PLANKS.getDefaultState();
            }
            case STAIR -> {
                if (takePlank(1)) st = Blocks.OAK_STAIRS.getDefaultState().with(StairsBlock.FACING, pl.dir);
            }
            case WINDOW -> {
                if (take(s -> s.isOf(Items.GLASS) || s.isIn(ItemTags.SAND), 1)) st = Blocks.GLASS_PANE.getDefaultState();
                else if (takePlank(1)) st = Blocks.OAK_FENCE.getDefaultState();
            }
            case DOOR -> {
                if (takePlank(2)) {
                    st = Blocks.OAK_DOOR.getDefaultState().with(DoorBlock.FACING, pl.dir).with(DoorBlock.HALF, DoubleBlockHalf.LOWER);
                }
            }
        }
        if (st == null) return false;
        sw.setBlockState(pl.pos, st);
        if (pl.mat == Mat.DOOR) {
            sw.setBlockState(pl.pos.up(), st.with(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        }
        sw.playSound(null, pl.pos, SoundEvents.BLOCK_WOOD_PLACE, SoundCategory.BLOCKS, 1f, 1f);
        swingHand(Hand.MAIN_HAND);
        return true;
    }

    // ---- инвентарь ----
    private int count(Predicate<ItemStack> p) {
        int n = 0;
        for (int i = 0; i < inv.size(); i++) {
            ItemStack s = inv.getStack(i);
            if (!s.isEmpty() && p.test(s)) n += s.getCount();
        }
        return n;
    }

    private boolean take(Predicate<ItemStack> p, int n) {
        if (count(p) < n) return false;
        int left = n;
        for (int i = 0; i < inv.size() && left > 0; i++) {
            ItemStack s = inv.getStack(i);
            if (s.isEmpty() || !p.test(s)) continue;
            int k = Math.min(left, s.getCount());
            s.decrement(k);
            left -= k;
            if (s.isEmpty()) inv.setStack(i, ItemStack.EMPTY);
        }
        return true;
    }

    private boolean takePlank(int n) {
        while (count(PLANKS_P) < n) {
            if (count(LOGS_P) <= resLogs) return false;     // бревна для колонн не трогаем
            if (!take(LOGS_P, 1)) return false;
            ItemStack rest = inv.addStack(new ItemStack(Items.OAK_PLANKS, 4));
            if (!rest.isEmpty()) return false;
        }
        return take(PLANKS_P, n);
    }

    private Block takeLogBlock() {
        for (int i = 0; i < inv.size(); i++) {
            ItemStack s = inv.getStack(i);
            if (!s.isEmpty() && s.isIn(ItemTags.LOGS) && s.getItem() instanceof net.minecraft.item.BlockItem bi) {
                s.decrement(1);
                if (s.isEmpty()) inv.setStack(i, ItemStack.EMPTY);
                return bi.getBlock();
            }
        }
        return null;
    }

    // =====================================================================
    //  «Мысли» бота: показываем, когда у владельца в руке палка
    // =====================================================================
    private void showThoughts(ServerWorld sw, ServerPlayerEntity owner) {
        boolean stick = owner.getMainHandStack().isOf(Items.STICK) || owner.getOffHandStack().isOf(Items.STICK);
        if (!stick) return;
        if (age % 10 == 0) owner.sendMessage(Text.literal("Бот думает: " + thought), true);
        if (age % 4 != 0) return;

        Path path = (mvMode == M_THINK && mvPath != null) ? mvPath : getNavigation().getCurrentPath();
        if (path != null) {
            int from = mvMode == M_THINK ? 0 : path.getCurrentNodeIndex();
            int end = Math.min(path.getLength(), from + 60);
            for (int i = from; i < end; i++) {
                PathNode n = path.getNode(i);
                sw.spawnParticles(ParticleTypes.END_ROD, n.x + 0.5, n.y + 0.2, n.z + 0.5, 1, 0, 0, 0, 0);
            }
        }
        if (mvMode == M_TUNNEL) {
            for (Act a : acts) {
                BlockPos p = a.pos();
                sw.spawnParticles(a.type() == ActType.BREAK ? ParticleTypes.CRIT : ParticleTypes.HAPPY_VILLAGER,
                        p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5, 2, 0.2, 0.2, 0.2, 0);
            }
        }
        if (task == Task.GOTO && target != null) column(sw, target);
        if (task == Task.BUILD && !plan.isEmpty() && planIdx < plan.size()) column(sw, plan.get(planIdx).pos);
        if (task == Task.MINE && mineTarget != null) {
            sw.spawnParticles(ParticleTypes.CRIT, mineTarget.getX() + 0.5, mineTarget.getY() + 0.5, mineTarget.getZ() + 0.5, 6, 0.3, 0.3, 0.3, 0);
        }
    }

    private void column(ServerWorld sw, BlockPos p) {
        for (int i = 0; i < 6; i++) {
            sw.spawnParticles(ParticleTypes.HAPPY_VILLAGER, p.getX() + 0.5, p.getY() + i * 0.4, p.getZ() + 0.5, 1, 0, 0, 0, 0);
        }
    }

    // =====================================================================
    //  «Живость»
    // =====================================================================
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
