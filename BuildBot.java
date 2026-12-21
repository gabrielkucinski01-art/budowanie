package pl.buildbot;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;
import org.lwjgl.glfw.GLFW;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;

public class BuildBot {

    // ---- USTAWIENIA ----
    static final int EAT_BELOW = 14;        // jedz gdy głód <= 14
    static final double REACH = 4.0;        // zasięg stawiania (w blokach)
    static final int PLACE_DELAY = 6;       // ticków między blokami (+0..4 losowo) - lekko wolniej niż wcześniej
    static final float ROT_YAW = 14f;       // max obrót w poziomie na tick
    static final float ROT_PITCH = 9f;      // max obrót w pionie na tick
    static final float ROT_EASE = 0.28f;    // jak mocno zwalniamy przy zbliżaniu się do celu
    static final float ROT_INERTIA = 0.5f;  // bezwładność ruchu głowy (0..1, mniej = płynniej)
    static final int AIM_SETTLE = 2;        // ile ticków głowa ma być "ustabilizowana" przed kliknięciem
    static final long MAX_VOLUME = 200000;  // max liczba pól w obszarze

    static final Set<Item> BAD_FOOD = Set.of(
            Items.ROTTEN_FLESH, Items.SPIDER_EYE, Items.PUFFERFISH, Items.POISONOUS_POTATO,
            Items.CHICKEN, Items.SUSPICIOUS_STEW, Items.CHORUS_FRUIT,
            Items.GOLDEN_APPLE, Items.ENCHANTED_GOLDEN_APPLE);

    static final Random rnd = new Random();
    static KeyBinding guiKey;

    static final BlockPos[] points = new BlockPos[4];
    static Item block = Items.COBBLESTONE;
    static boolean sneak = true;
    static boolean running = false;

    // statystyki
    static long runTicks = 0;
    static int placed = 0;
    static int remaining = -1;

    static BlockPos target, pending, playerBlocked;
    static int tickCounter, cooldown, alignTicks, targetTicks, idleFind;
    static final Map<BlockPos, Integer> blacklist = new HashMap<>();

    static boolean eating, warnedFood;
    static float yawDev, pitchDev;
    static float yawVel, pitchVel;
    static Aim aim;
    static int aimMisses, aimedTicks;

    /** Wybrany punkt celowania: blok-oparcie, ściana i dokładny punkt na ścianie. */
    static final class Aim {
        final BlockPos target, support;
        final Direction face;
        final Vec3d point;
        Aim(BlockPos target, BlockPos support, Direction face, Vec3d point) {
            this.target = target; this.support = support; this.face = face; this.point = point;
        }
    }

    public static void init() {
        guiKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.buildbot.gui", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_C,
                "key.categories.misc"));
        ClientTickEvents.END_CLIENT_TICK.register(BuildBot::tick);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> register(dispatcher));
    }

    // ================= KOMENDY =================

    static void register(CommandDispatcher<FabricClientCommandSource> d) {
        d.register(ClientCommandManager.literal("set")
                .then(ClientCommandManager.argument("nr", IntegerArgumentType.integer(1, 4)).executes(c -> {
                    int nr = IntegerArgumentType.getInteger(c, "nr");
                    points[nr - 1] = cellPos();
                    msg("Punkt " + nr + ": " + points[nr - 1].toShortString() + " (" + pointCount() + "/4)");
                    return 1;
                })));

        d.register(ClientCommandManager.literal("build")
                .then(ClientCommandManager.literal("start").executes(c -> { begin(); return 1; }))
                .then(ClientCommandManager.literal("stop").executes(c -> { stop("BuildBot STOP"); return 1; }))
                .then(ClientCommandManager.literal("status").executes(c -> {
                    msg("Blok: " + block.getName().getString() + ", punkty: " + pointCount() + "/4, postawiono: " + placed);
                    return 1;
                })));
    }

    /** Pole, w którym pojawiłby się blok, gdybyś postawił go tam, gdzie patrzysz. */
    static BlockPos cellPos() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.crosshairTarget instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            return bhr.getBlockPos().offset(bhr.getSide()).toImmutable();
        }
        return mc.player.getBlockPos().toImmutable();
    }

    static int pointCount() {
        int n = 0;
        for (BlockPos q : points) if (q != null) n++;
        return n;
    }

    static int[] bounds() {
        int x1 = Integer.MAX_VALUE, y1 = Integer.MAX_VALUE, z1 = Integer.MAX_VALUE;
        int x2 = Integer.MIN_VALUE, y2 = Integer.MIN_VALUE, z2 = Integer.MIN_VALUE;
        for (BlockPos q : points) {
            if (q == null) continue;
            x1 = Math.min(x1, q.getX()); y1 = Math.min(y1, q.getY()); z1 = Math.min(z1, q.getZ());
            x2 = Math.max(x2, q.getX()); y2 = Math.max(y2, q.getY()); z2 = Math.max(z2, q.getZ());
        }
        return new int[]{x1, y1, z1, x2, y2, z2};
    }

    static long volume() {
        int[] b = bounds();
        return (long) (b[3] - b[0] + 1) * (b[4] - b[1] + 1) * (b[5] - b[2] + 1);
    }

    static void msg(String s) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null) mc.player.sendMessage(Text.literal("[BuildBot] " + s), false);
    }

    // ================= WYBÓR BLOKU =================

    static void pickFromSlot(int idx) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return;
        ItemStack st = mc.player.getInventory().getStack(idx);
        if (st.getItem() instanceof BlockItem) {
            block = st.getItem();
            msg("Wybrany blok: " + block.getName().getString());
        } else {
            msg("To nie jest blok.");
        }
    }

    static void setBlockById(String text) {
        Identifier id = Identifier.tryParse(text.trim().toLowerCase().replace(' ', '_'));
        if (id == null || !Registries.ITEM.containsId(id)) {
            msg("Nie ma takiego bloku: " + text);
            return;
        }
        Item it = Registries.ITEM.get(id);
        if (!(it instanceof BlockItem)) {
            msg("To nie jest blok.");
            return;
        }
        block = it;
        msg("Wybrany blok: " + block.getName().getString());
    }

    static void refreshRemaining() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || pointCount() < 2 || volume() > MAX_VOLUME) { remaining = -1; return; }
        int[] b = bounds();
        int n = 0;
        for (int x = b[0]; x <= b[3]; x++)
            for (int y = b[1]; y <= b[4]; y++)
                for (int z = b[2]; z <= b[5]; z++)
                    if (mc.world.getBlockState(new BlockPos(x, y, z)).isReplaceable()) n++;
        remaining = n;
    }

    static void resetStats() {
        runTicks = 0;
        placed = 0;
    }

    // ================= START / STOP =================

    static void begin() {
        if (pointCount() < 2) {
            msg("Najpierw zaznacz teren: /set 1, /set 2, /set 3, /set 4 (min. 2 punkty).");
            return;
        }
        if (volume() > MAX_VOLUME) {
            msg("Obszar jest za duży (max " + MAX_VOLUME + " pól).");
            return;
        }
        running = true;
        target = null;
        pending = null;
        eating = false;
        warnedFood = false;
        cooldown = 0;
        idleFind = 0;
        aim = null;
        aimMisses = 0;
        aimedTicks = 0;
        yawVel = 0;
        pitchVel = 0;
        blacklist.clear();
        msg("BuildBot START (" + block.getName().getString() + ")");
    }

    static void stop(String why) {
        running = false;
        target = null;
        eating = false;
        MinecraftClient mc = MinecraftClient.getInstance();
        releaseKeys(mc);
        setSneak(mc, false);
        if (why != null) msg(why);
    }

    // ================= GŁÓWNA PĘTLA =================

    static void tick(MinecraftClient mc) {
        while (guiKey.wasPressed()) {
            if (mc.currentScreen == null && mc.player != null) mc.setScreen(new BuildScreen());
        }
        if (!running) return;
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.world == null || mc.interactionManager == null) {
            running = false;
            return;
        }
        if (p.isDead()) { stop("Zginąłeś - BuildBot zatrzymany."); return; }
        tickCounter++;
        if (cooldown > 0) cooldown--;

        if (mc.currentScreen != null) { releaseKeys(mc); return; } // pauza przy otwartym oknie
        runTicks++;

        setSneak(mc, sneak);
        if (handleEating(mc, p)) return;
        build(mc, p);
    }

    // ================= BUDOWANIE =================

    static void build(MinecraftClient mc, ClientPlayerEntity p) {
        World w = mc.world;

        // zaliczamy blok dopiero gdy serwer go potwierdził (brak cofnięcia)
        if (cooldown == 0 && pending != null) {
            if (!w.getBlockState(pending).isReplaceable()) placed++;
            else blacklist.put(pending, tickCounter + 100);
            pending = null;
        }

        if (!p.getAbilities().creativeMode && countBlock(p) == 0) {
            stop("Skończyły się bloki: " + block.getName().getString());
            return;
        }

        if (target != null && !isCandidate(w, target, p)) target = null;
        if (target == null) {
            if (tickCounter % 3 != 0) return;
            target = findTarget(w, p);
            targetTicks = 0;
            alignTicks = 0;
            if (target == null) {
                if (playerBlocked != null) { stepAway(mc, p, playerBlocked); idleFind = 0; return; }
                releaseKeys(mc);
                refreshRemaining();
                if (remaining == 0) { stop("Gotowe! Postawiono " + placed + " bloków."); return; }
                if (++idleFind > 30) {
                    stop("Nie mogę postawić pozostałych " + remaining + " bloków (brak oparcia lub przeszkoda).");
                }
                return;
            }
            idleFind = 0;
        }

        // punkt celowania wybieramy tylko taki, do którego jest czysta linia widzenia
        // (nigdy "przez" inny blok) i który jest w zasięgu
        if (aim == null || !aim.target.equals(target) || !aimOk(w, p, aim.support, aim.face, aim.point) || aimMisses > 8) {
            aim = pickAim(w, p, target);
            aimMisses = 0;
            aimedTicks = 0;
        }
        if (aim == null) {
            double dist = p.getEyePos().distanceTo(Vec3d.ofCenter(target));
            if (dist > REACH - 0.3) {
                walkTo(mc, p, Vec3d.ofCenter(target));
                targetTicks++;
            } else {
                releaseKeys(mc);   // blisko, ale nic nie widać - nie pchamy się w ścianę
                targetTicks += 5;
            }
            if (targetTicks > 200) {
                blacklist.put(target, tickCounter + 600);
                target = null;
            }
            return;
        }
        releaseKeys(mc);

        if (!equipBlock(mc, p)) return;
        smoothLook(mc, p, aim.point);
        float tol = Math.max(1.2f, gcd(mc) * 2.5f);
        if (yawDev > tol || pitchDev > tol) { aimedTicks = 0; return; }
        if (++aimedTicks < AIM_SETTLE) return;
        if (cooldown > 0) return;

        // stawiamy WYŁĄCZNIE w to, na co naprawdę wskazuje celownik po obrocie
        HitResult hr = p.raycast(REACH, 1.0f, false);
        if (!(hr instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK
                || !hit.getBlockPos().equals(aim.support) || hit.getSide() != aim.face
                || !hit.getBlockPos().offset(hit.getSide()).equals(target)) {
            aimMisses++;
            return;
        }

        ActionResult r = mc.interactionManager.interactBlock(p, Hand.MAIN_HAND, hit);
        if (r.isAccepted()) p.swingHand(Hand.MAIN_HAND);
        pending = target;
        cooldown = PLACE_DELAY + rnd.nextInt(5);
        aimedTicks = 0;
    }

    /** Wybiera ścianę sąsiedniego bloku i losowy punkt na niej, do którego widać drogę bez przeszkód. */
    static Aim pickAim(World w, ClientPlayerEntity p, BlockPos target) {
        Direction[] order = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};
        for (Direction d : order) {
            BlockPos n = target.offset(d);
            if (w.getBlockState(n).isReplaceable()) continue;
            Direction face = d.getOpposite();
            for (int i = 0; i < 8; i++) {
                Vec3d pt = facePoint(n, face, i < 3 ? 0.12 : 0.3);
                if (aimOk(w, p, n, face, pt)) return new Aim(target, n.toImmutable(), face, pt);
            }
        }
        return null;
    }

    /** Losowy punkt na ścianie bloku (nie zawsze idealny środek - jak u prawdziwego gracza). */
    static Vec3d facePoint(BlockPos n, Direction face, double spread) {
        double u = (rnd.nextDouble() * 2 - 1) * spread, v = (rnd.nextDouble() * 2 - 1) * spread;
        double x = n.getX() + 0.5 + face.getOffsetX() * 0.5;
        double y = n.getY() + 0.5 + face.getOffsetY() * 0.5;
        double z = n.getZ() + 0.5 + face.getOffsetZ() * 0.5;
        switch (face.getAxis()) {
            case X -> { y += u; z += v; }
            case Y -> { x += u; z += v; }
            case Z -> { x += u; y += v; }
        }
        return new Vec3d(x, y, z);
    }

    /** Czy z oczu gracza do punktu na ścianie bloku n jest czysta linia i czy w ogóle trafimy w tę ścianę. */
    static boolean aimOk(World w, ClientPlayerEntity p, BlockPos n, Direction face, Vec3d pt) {
        Vec3d eye = p.getEyePos();
        if (eye.distanceTo(pt) > REACH - 0.15) return false;
        Vec3d dir = pt.subtract(eye).normalize();
        // gracz musi stać po zewnętrznej stronie ściany
        if (dir.x * face.getOffsetX() + dir.y * face.getOffsetY() + dir.z * face.getOffsetZ() >= -0.05) return false;
        BlockHitResult r = w.raycast(new RaycastContext(eye, pt.add(dir.multiply(0.2)),
                RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, p));
        return r.getType() == HitResult.Type.BLOCK && r.getBlockPos().equals(n) && r.getSide() == face;
    }

    /** Pole nadaje się do postawienia: wolne, ma oparcie i nie stoi w nim gracz. */
    static boolean isCandidate(World w, BlockPos q, ClientPlayerEntity p) {
        if (!w.getBlockState(q).isReplaceable()) return false;
        if (supportDir(w, q) == null) return false;
        return !new Box(q).intersects(p.getBoundingBox());
    }

    /** Kierunek (od pola) do sąsiedniego pełnego bloku, o który można się oprzeć. */
    static Direction supportDir(World w, BlockPos q) {
        Direction[] order = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};
        for (Direction d : order) {
            BlockState s = w.getBlockState(q.offset(d));
            if (!s.isReplaceable()) return d;
        }
        return null;
    }

    /** Warstwami od dołu; w warstwie najbliższe pole. */
    static BlockPos findTarget(World w, ClientPlayerEntity p) {
        playerBlocked = null;
        int[] b = bounds();
        for (int y = b[1]; y <= b[4]; y++) {
            BlockPos best = null;
            double bd = Double.MAX_VALUE;
            for (int x = b[0]; x <= b[3]; x++) {
                for (int z = b[2]; z <= b[5]; z++) {
                    BlockPos q = new BlockPos(x, y, z);
                    Integer ban = blacklist.get(q);
                    if (ban != null && ban > tickCounter) continue;
                    if (!w.getBlockState(q).isReplaceable()) continue;
                    if (supportDir(w, q) == null) continue;
                    if (new Box(q).intersects(p.getBoundingBox())) { playerBlocked = q; continue; }
                    double dx = x + 0.5 - p.getX(), dy = y - p.getY(), dz = z + 0.5 - p.getZ();
                    double d = dx * dx + dy * dy + dz * dz;
                    if (d < bd) { bd = d; best = q; }
                }
            }
            if (best != null) return best;
        }
        return null;
    }

    static void stepAway(MinecraftClient mc, ClientPlayerEntity p, BlockPos cell) {
        Vec3d c = Vec3d.ofCenter(cell);
        double dx = p.getX() - c.x, dz = p.getZ() - c.z;
        if (Math.abs(dx) < 0.01 && Math.abs(dz) < 0.01) dx = 1;
        walkTo(mc, p, new Vec3d(p.getX() + dx * 3, p.getEyeY(), p.getZ() + dz * 3));
    }

    // ================= EKWIPUNEK =================

    static int countBlock(ClientPlayerEntity p) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = p.getInventory().getStack(i);
            if (st.isOf(block)) n += st.getCount();
        }
        return n;
    }

    static boolean equipBlock(MinecraftClient mc, ClientPlayerEntity p) {
        if (p.getMainHandStack().isOf(block)) return true;
        for (int i = 0; i < 36; i++) {
            if (p.getInventory().getStack(i).isOf(block)) {
                p.getInventory().selectedSlot = toHotbar(mc, p, i);
                return p.getMainHandStack().isOf(block);
            }
        }
        if (p.getAbilities().creativeMode) {
            mc.interactionManager.clickCreativeStack(new ItemStack(block, 64), 36 + 8);
            p.getInventory().selectedSlot = 8;
            cooldown = Math.max(cooldown, 4);
            return p.getMainHandStack().isOf(block);
        }
        return false;
    }

    /** Zwraca numer slotu paska szybkiego; w razie potrzeby podmienia ze slotem 9 (indeks 8). */
    static int toHotbar(MinecraftClient mc, ClientPlayerEntity p, int invIndex) {
        if (invIndex < 9) return invIndex;
        mc.interactionManager.clickSlot(p.playerScreenHandler.syncId, invIndex, 8, SlotActionType.SWAP, p);
        cooldown = Math.max(cooldown, 5);
        return 8;
    }

    // ================= JEDZENIE =================

    static boolean handleEating(MinecraftClient mc, ClientPlayerEntity p) {
        int food = p.getHungerManager().getFoodLevel();
        if (!eating) {
            if (food > EAT_BELOW) return false;
            if (findFood(p) < 0) {
                if (!warnedFood) { warnedFood = true; msg("Brak jedzenia w ekwipunku!"); }
                return false;
            }
            eating = true;
        }
        if (food >= 20) {
            eating = false;
            mc.options.useKey.setPressed(false);
            return false;
        }
        if (!p.isUsingItem()) {
            int slot = findFood(p);
            if (slot < 0) { eating = false; mc.options.useKey.setPressed(false); return false; }
            p.getInventory().selectedSlot = toHotbar(mc, p, slot);
        }
        mc.options.forwardKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.useKey.setPressed(true);
        warnedFood = false;
        return true;
    }

    static int findFood(ClientPlayerEntity p) {
        for (int i = 0; i < 36; i++) {
            ItemStack st = p.getInventory().getStack(i);
            if (!st.isEmpty() && st.contains(DataComponentTypes.FOOD) && !BAD_FOOD.contains(st.getItem())) return i;
        }
        return -1;
    }

    // ================= RUCH =================

    static void walkTo(MinecraftClient mc, ClientPlayerEntity p, Vec3d t) {
        smoothLook(mc, p, t);
        mc.options.forwardKey.setPressed(yawDev < 40);
        mc.options.jumpKey.setPressed(p.horizontalCollision && p.isOnGround());
    }

    static void releaseKeys(MinecraftClient mc) {
        if (mc == null || mc.options == null) return;
        mc.options.forwardKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.useKey.setPressed(false);
    }

    /** Ustawia skradanie (shift); działa też przy włączonym w grze "przełączaniu" skradania. */
    static void setSneak(MinecraftClient mc, boolean want) {
        if (mc == null || mc.options == null) return;
        KeyBinding k = mc.options.sneakKey;
        if (k.isPressed() != want) {
            k.setPressed(want);
            if (k.isPressed() != want) k.setPressed(true);
        }
    }

    /** Ile stopni daje jedno "oczko" myszy przy aktualnej czułości (jak w vanilla). */
    static float gcd(MinecraftClient mc) {
        double sens = mc.options.getMouseSensitivity().getValue() * 0.6 + 0.2;
        return (float) (sens * sens * sens * 8.0 * 0.15);
    }

    static float snap(float delta, float g) {
        return Math.round(delta / g) * g;
    }

    /** Docelowa prędkość obrotu: proporcjonalna do odległości, zwalnia przy celu. */
    static float easeStep(float d, float max) {
        float a = Math.abs(d);
        if (a < 0.05f) return 0f;
        float s = Math.min(max, a * ROT_EASE + (a > 0.3f ? 0.35f : 0f));
        return Math.copySign(s, d);
    }

    /**
     * Naturalny obrót głowy: przyspieszanie i zwalnianie (bezwładność), delikatne drżenie ręki,
     * brak przeskoków i obrót w "oczkach" myszy zgodnych z czułością.
     * Odchyłki zapisuje w yawDev / pitchDev.
     */
    static void smoothLook(MinecraftClient mc, ClientPlayerEntity p, Vec3d t) {
        Vec3d eye = p.getEyePos();
        double dx = t.x - eye.x, dy = t.y - eye.y, dz = t.z - eye.z;
        double h = Math.sqrt(dx * dx + dz * dz);
        float ty = (float) (MathHelper.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float tp = (float) -(MathHelper.atan2(dy, h) * 180.0 / Math.PI);
        float dYaw = MathHelper.wrapDegrees(ty - p.getYaw());
        float dPitch = tp - p.getPitch();

        yawVel += (easeStep(dYaw, ROT_YAW) - yawVel) * ROT_INERTIA;
        pitchVel += (easeStep(dPitch, ROT_PITCH) - pitchVel) * ROT_INERTIA;

        float sy = yawVel, sp = pitchVel;
        if (Math.abs(dYaw) > 1f) sy += (float) (rnd.nextGaussian() * 0.10);
        if (Math.abs(dPitch) > 1f) sp += (float) (rnd.nextGaussian() * 0.07);

        // nie przeskakuj celu i nie kręć w złą stronę
        if (sy * dYaw < 0) sy = 0;
        if (sp * dPitch < 0) sp = 0;
        if (Math.abs(sy) > Math.abs(dYaw)) sy = dYaw;
        if (Math.abs(sp) > Math.abs(dPitch)) sp = dPitch;

        float g = gcd(mc);
        sy = snap(sy, g);
        sp = snap(sp, g);

        p.setYaw(p.getYaw() + sy);
        p.setPitch(MathHelper.clamp(p.getPitch() + sp, -90f, 90f));
        yawDev = Math.abs(MathHelper.wrapDegrees(ty - p.getYaw()));
        pitchDev = Math.abs(tp - p.getPitch());
    }
}
