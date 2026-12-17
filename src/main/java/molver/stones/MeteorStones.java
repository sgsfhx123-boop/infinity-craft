package molver.stones;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.Command;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Stone event using the meteors of "Oh My, Meteors!":
 *   1) a few decoy meteors fall and hit the ground (they contain nothing),
 *   2) a few seconds after the last decoy is launched, one meteor falls ALONE carrying a stone,
 *   3) when it lands the stone comes out of the crater.
 * Each event releases one of the five stones (never the same twice). Normal meteors of the
 * other mod never drop stones.
 *
 * Config: config/stones.json      State (per world): stones_state.json in the world folder.
 */
public final class MeteorStones {
    private static final String METEOR_NAMESPACE = "ohmymeteors";
    private static final String METEOR_PATH = "meteor_projectile";
    private static final int DROP_DELAY_TICKS = 20;

    public static class Config {
        public boolean autoEvent = true;
        public int firstEventMinutes = 3;     // first event, after the world starts
        public int intervalMinutes = 4320;    // time between events (4320 = 3 days)
        public int decoyMeteors = 6;          // meteors that fall BEFORE the stone meteor
        public int decoySpacingSeconds = 8;   // gap between decoy meteors
        public boolean useOriginalMeteors = true; // true = meteors exactly like the Oh My, Meteors! mod (its own distance config)
        public int landMinDistance = 5;       // used only when useOriginalMeteors = false
        public int landMaxDistance = 20;      // used only when useOriginalMeteors = false (blocks from the player)
        public double farChance = 0.3;        // chance (0-1) that the STONE meteor falls far away from every player
        public int farMinDistance = 150;      // distance range (blocks) from the chosen player when it falls far
        public int farMaxDistance = 400;
        public int titleSeconds = 8;          // how long the coordinates stay in the middle of the screen
        public int stoneDelaySeconds = 10;    // seconds after the LAST decoy is launched
        public boolean waitForDecoysToLand = false; // true = count the delay from the moment the last decoy lands
    }

    private static class State {
        int droppedMask = 0; // bit = Stone.ordinal()
        long timerTicks = -1;
    }

    private enum Role { DECOY, STONE }
    private enum Phase { IDLE, DECOYS, WAIT_LAND, COUNTDOWN, STONE_FALLING }

    private static final class Tracked {
        final Role role;
        Vec3 lastPos;
        Tracked(Role role, Vec3 pos) { this.role = role; this.lastPos = pos; }
    }

    private record PendingDrop(ServerLevel level, double x, double z, Stone stone, int[] ticksLeft) {}

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Map<Entity, Tracked> tracked = new HashMap<>();
    private static final List<PendingDrop> pending = new ArrayList<>();

    private static Config config = new Config();
    private static State state = new State();
    private static Path stateFile;

    private static Phase phase = Phase.IDLE;
    private static Role pendingRole = null; // role given to the meteor being spawned right now
    private static int decoysToSpawn = 0;
    private static int spawnCooldown = 0;
    private static int phaseTicks = 0;
    private static int countdownTicks = 0;
    private static Stone currentStone = null;
    private static UUID stoneTarget = null;
    private static boolean stoneFar = false;
    private static double farTx, farTz;
    private static ServerLevel forcedLevel = null;
    private static final List<int[]> forced = new ArrayList<>();
    private static int saveCounter = 0;

    private MeteorStones() {}

    // ------------------------------------------------------------------ setup

    public static void init() {
        loadConfig();

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            stateFile = server.getWorldPath(LevelResource.ROOT).resolve("stones_state.json");
            state = new State();
            try {
                if (Files.exists(stateFile)) {
                    State s = GSON.fromJson(Files.readString(stateFile), State.class);
                    if (s != null) state = s;
                }
            } catch (Exception e) {
                System.err.println("[stones] could not read state: " + e);
            }
            if (state.timerTicks < 0) state.timerTicks = config.firstEventMinutes * 1200L;
            tracked.clear();
            pending.clear();
            phase = Phase.IDLE;
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> { releaseForced(); saveState(); });

        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (pendingRole == null) return;
            var key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
            if (key.getNamespace().equals(METEOR_NAMESPACE) && key.getPath().equals(METEOR_PATH)) {
                tracked.put(entity, new Tracked(pendingRole, entity.position()));
            }
        });
    }

    private static void loadConfig() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("stones.json");
        try {
            if (Files.exists(file)) {
                Config c = GSON.fromJson(Files.readString(file), Config.class);
                if (c != null) config = c;
            }
            Files.writeString(file, GSON.toJson(config)); // writes defaults / adds new options
        } catch (Exception e) {
            System.err.println("[stones] could not read config/stones.json, using defaults: " + e);
        }
        config.decoyMeteors = Math.max(0, Math.min(20, config.decoyMeteors));
        config.decoySpacingSeconds = Math.max(1, config.decoySpacingSeconds);
        config.landMinDistance = Math.max(0, config.landMinDistance);
        config.landMaxDistance = Math.max(config.landMinDistance, config.landMaxDistance);
        config.farChance = Math.max(0.0, Math.min(1.0, config.farChance));
        config.farMinDistance = Math.max(30, config.farMinDistance);
        config.farMaxDistance = Math.max(config.farMinDistance, config.farMaxDistance);
        config.titleSeconds = Math.max(1, Math.min(60, config.titleSeconds));
        config.stoneDelaySeconds = Math.max(0, config.stoneDelaySeconds);
        config.intervalMinutes = Math.max(1, config.intervalMinutes);
        config.firstEventMinutes = Math.max(0, config.firstEventMinutes);
    }

    private static void saveState() {
        if (stateFile == null) return;
        try {
            Files.writeString(stateFile, GSON.toJson(state));
        } catch (Exception e) {
            System.err.println("[stones] could not save state: " + e);
        }
    }

    private static boolean ommLoaded() {
        return FabricLoader.getInstance().isModLoaded(METEOR_NAMESPACE);
    }

    private static int stonesLeft() {
        return Stone.values().length - Integer.bitCount(state.droppedMask);
    }

    // ------------------------------------------------------------------ event control

    private static List<ServerPlayer> overworldPlayers(MinecraftServer server) {
        return new ArrayList<>(server.overworld().players());
    }

    private static boolean startEvent(MinecraftServer server) {
        if (phase != Phase.IDLE || stonesLeft() <= 0 || !ommLoaded()) return false;
        List<ServerPlayer> players = overworldPlayers(server);
        if (players.isEmpty()) return false;

        // the stone meteor falls near one random player; decoys fall near EVERY player
        ServerPlayer chosen = players.get(server.overworld().getRandom().nextInt(players.size()));
        stoneTarget = chosen.getUUID();

        // sometimes the stone meteor falls FAR from every player; the landing area is kept loaded
        stoneFar = server.overworld().getRandom().nextDouble() < config.farChance;
        if (stoneFar) {
            double angle = server.overworld().getRandom().nextDouble() * Math.PI * 2;
            double dist = config.farMinDistance
                + server.overworld().getRandom().nextDouble() * (config.farMaxDistance - config.farMinDistance);
            farTx = chosen.getX() + Math.cos(angle) * dist;
            farTz = chosen.getZ() + Math.sin(angle) * dist;
            forceChunks(server.overworld(), farTx, farTz);
        }

        List<Stone> remaining = new ArrayList<>();
        for (Stone s : Stone.values()) if ((state.droppedMask & (1 << s.ordinal())) == 0) remaining.add(s);
        currentStone = remaining.get(server.overworld().getRandom().nextInt(remaining.size()));

        decoysToSpawn = config.decoyMeteors;
        spawnCooldown = 0;
        phase = Phase.DECOYS;
        phaseTicks = 0;
        broadcast(server, "Meteors are falling from the sky...", ChatFormatting.GOLD);
        if (decoysToSpawn == 0) beginCountdown();
        return true;
    }

    private static void beginCountdown() {
        phase = Phase.COUNTDOWN;
        countdownTicks = config.stoneDelaySeconds * 20;
    }

    /** Spawns one meteor landing 5-20 blocks (config) away from this player. */
    private static boolean spawnMeteorAt(ServerPlayer target, Role role) {
        pendingRole = role;
        try {
            if (config.useOriginalMeteors) {
                return OmmBridge.spawnOriginalMeteor((ServerLevel) target.level(), target);
            }
            return OmmBridge.spawnMeteorNear((ServerLevel) target.level(), target,
                config.landMinDistance, config.landMaxDistance);
        } catch (Throwable t) {
            System.err.println("[stones] could not spawn meteor: " + t);
            return false;
        } finally {
            pendingRole = null;
        }
    }

    private static boolean spawnStoneMeteor(MinecraftServer server) {
        if (stoneFar) {
            ServerLevel level = server.overworld();
            pendingRole = Role.STONE;
            try {
                double ty = level.getHeight(Heightmap.Types.MOTION_BLOCKING,
                    (int) Math.floor(farTx), (int) Math.floor(farTz));
                return OmmBridge.spawnMeteorToward(level, new Vec3(farTx, ty, farTz));
            } catch (Throwable t) {
                System.err.println("[stones] could not spawn far meteor: " + t);
                return false;
            } finally {
                pendingRole = null;
            }
        }
        ServerPlayer target = stoneTarget == null ? null : server.getPlayerList().getPlayer(stoneTarget);
        if (target == null || target.level() != server.overworld()) {
            List<ServerPlayer> players = overworldPlayers(server);
            if (players.isEmpty()) return false;
            target = players.get(server.overworld().getRandom().nextInt(players.size()));
        }
        return spawnMeteorAt(target, Role.STONE);
    }

    private static void abortEvent(MinecraftServer server) {
        phase = Phase.IDLE;
        tracked.values().removeIf(t -> t.role == Role.DECOY);
        releaseForced();
        state.timerTicks = 1200; // try again in a minute
    }

    // ------------------------------------------------------------------ tick

    /** Call once per server tick. */
    public static void tick(MinecraftServer server) {
        if (stateFile == null) return;

        // ---- watch the meteors we spawned
        int decoysAlive = 0;
        Iterator<Map.Entry<Entity, Tracked>> it = tracked.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Entity, Tracked> e = it.next();
            Entity meteor = e.getKey();
            Tracked t = e.getValue();
            if (meteor.isRemoved()) {
                Entity.RemovalReason reason = meteor.getRemovalReason();
                boolean landed = reason != null && reason.shouldDestroy();
                it.remove();
                if (t.role == Role.STONE) {
                    if (landed && meteor.level() instanceof ServerLevel level && currentStone != null) {
                        pending.add(new PendingDrop(level, t.lastPos.x, t.lastPos.z, currentStone,
                            new int[]{DROP_DELAY_TICKS}));
                        state.droppedMask |= 1 << currentStone.ordinal();
                        state.timerTicks = config.intervalMinutes * 1200L;
                        phase = Phase.IDLE;
                        saveState();
                    } else {
                        abortEvent(server);
                    }
                }
            } else {
                t.lastPos = meteor.position();
                if (t.role == Role.DECOY) decoysAlive++;
            }
        }

        // ---- event phases
        switch (phase) {
            case IDLE -> {
                if (config.autoEvent && stonesLeft() > 0 && ommLoaded()
                    && !server.overworld().players().isEmpty()) {
                    if (--state.timerTicks <= 0) {
                        if (!startEvent(server)) state.timerTicks = 1200;
                    }
                }
            }
            case DECOYS -> {
                if (--spawnCooldown <= 0) {
                    int launched = 0;
                    for (ServerPlayer p : overworldPlayers(server)) {
                        if (spawnMeteorAt(p, Role.DECOY)) launched++;
                    }
                    if (launched == 0) { abortEvent(server); break; }
                    decoysToSpawn--;
                    spawnCooldown = config.decoySpacingSeconds * 20;
                    if (decoysToSpawn <= 0) {
                        if (config.waitForDecoysToLand) { phase = Phase.WAIT_LAND; phaseTicks = 0; }
                        else beginCountdown();
                    }
                }
            }
            case WAIT_LAND -> {
                phaseTicks++;
                if (decoysAlive == 0 || phaseTicks > 6000) beginCountdown(); // 6000 ticks = 5 min safety
            }
            case COUNTDOWN -> {
                if (--countdownTicks <= 0) {
                    if (spawnStoneMeteor(server)) {
                        phase = Phase.STONE_FALLING;
                        phaseTicks = 0;
                        broadcast(server, "A meteor is falling alone... it carries something.", ChatFormatting.LIGHT_PURPLE);
                    } else {
                        abortEvent(server);
                    }
                }
            }
            case STONE_FALLING -> {
                if (++phaseTicks > 12000) abortEvent(server); // 10 min safety
            }
        }

        // ---- drops after impact
        Iterator<PendingDrop> pit = pending.iterator();
        while (pit.hasNext()) {
            PendingDrop d = pit.next();
            if (--d.ticksLeft()[0] <= 0) {
                pit.remove();
                dropStone(d.level(), d.x(), d.z(), d.stone());
            }
        }

        if (++saveCounter >= 1200) { saveCounter = 0; saveState(); }
    }

    private static void dropStone(ServerLevel level, double x, double z, Stone stone) {
        double y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(x), (int) Math.floor(z)) + 1.0;
        ItemEntity item = new ItemEntity(level, x, y, z, new ItemStack(stone.item, 1));
        item.setDeltaMovement(
            (level.getRandom().nextDouble() - 0.5) * 0.3, 0.35, (level.getRandom().nextDouble() - 0.5) * 0.3);
        item.setInvulnerable(true);   // survives fire/lava/explosions of the impact
        item.setUnlimitedLifetime();  // never despawns
        item.setGlowingTag(true);     // easy to spot
        level.addFreshEntity(item);

        showTitle(level.getServer(), (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        releaseForced();
        if (stonesLeft() == 0) {
            broadcast(level.getServer(), "All five stones have appeared!", ChatFormatting.LIGHT_PURPLE);
        }
    }

    // ------------------------------------------------------------------ coordinates on screen + chunk loading

    /** Big text in the middle of every player's screen; it fades out by itself. */
    private static void showTitle(MinecraftServer server, int x, int y, int z) {
        int stay = config.titleSeconds * 20;
        runCommand(server, "title @a times 10 " + stay + " 20");
        runCommand(server, "title @a subtitle {\"text\":\"A stone has fallen!\",\"color\":\"light_purple\"}");
        runCommand(server, "title @a title {\"text\":\"X: " + x + "   Y: " + y + "   Z: " + z
            + "\",\"color\":\"gold\",\"bold\":true}");
    }

    private static void runCommand(MinecraftServer server, String command) {
        server.getCommands().performPrefixedCommand(
            server.createCommandSourceStack().withSuppressedOutput(), command);
    }

    private static void forceChunks(ServerLevel level, double x, double z) {
        releaseForced();
        int cx = ((int) Math.floor(x)) >> 4, cz = ((int) Math.floor(z)) >> 4;
        forcedLevel = level;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                level.setChunkForced(cx + dx, cz + dz, true);
                forced.add(new int[]{cx + dx, cz + dz});
            }
        }
    }

    private static void releaseForced() {
        if (forcedLevel != null) {
            for (int[] c : forced) forcedLevel.setChunkForced(c[0], c[1], false);
        }
        forced.clear();
        forcedLevel = null;
    }

    private static void broadcast(MinecraftServer server, String text, ChatFormatting color) {
        server.getPlayerList().broadcastSystemMessage(Component.literal(text).withStyle(color), false);
    }

    // ------------------------------------------------------------------ commands

    public static int cmdEvent(CommandSourceStack src) {
        if (!ommLoaded()) {
            src.sendFailure(Component.literal("Install the mod \"Oh My, Meteors!\" first."));
            return 0;
        }
        if (stonesLeft() <= 0) {
            src.sendFailure(Component.literal("All five stones already appeared. Use /stones reset."));
            return 0;
        }
        if (!startEvent(src.getServer())) {
            src.sendFailure(Component.literal("Could not start: an event is already running or nobody is in the Overworld."));
            return 0;
        }
        return Command.SINGLE_SUCCESS;
    }

    public static int cmdReset(CommandSourceStack src) {
        state.droppedMask = 0;
        state.timerTicks = config.firstEventMinutes * 1200L;
        phase = Phase.IDLE;
        tracked.clear();
        saveState();
        src.sendSuccess(() -> Component.literal("Stone event reset: all five stones can fall again."), false);
        return Command.SINGLE_SUCCESS;
    }

    public static int cmdStatus(CommandSourceStack src) {
        long minutes = Math.max(0, state.timerTicks) / 1200;
        String msg = "Stones that already fell: " + Integer.bitCount(state.droppedMask) + "/5"
            + (stonesLeft() > 0 ? " | next event in about " + minutes + " min" : "")
            + " | phase: " + phase;
        src.sendSuccess(() -> Component.literal(msg), false);
        return Command.SINGLE_SUCCESS;
    }
}
