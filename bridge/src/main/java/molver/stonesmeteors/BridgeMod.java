package molver.stonesmeteors;

/*
 * Infinity Stones: Meteors  (add-on)
 * Links "Oh My, Meteors!" with "Infinity Stones".
 *
 *  1) decoy meteors (empty) fall near EVERY player, one wave every few seconds,
 *  2) a few seconds after the last wave, ONE meteor carrying a stone falls alone,
 *     usually near a random player, SOMETIMES far away from every player,
 *  3) when it is launched its coordinates appear in the middle of the screen (title)
 *     and fade away,
 *  4) when it lands, the stone comes out through the Infinity Stones pack
 *     (function stones:drop_random).
 *
 * Config: config/infinity_stones_meteors.json
 */

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.tree.CommandNode;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class BridgeMod implements ModInitializer {
    private static final String METEOR_NAMESPACE = "ohmymeteors";
    private static final String METEOR_PATH = "meteor_projectile";

    public static class Config {
        public int decoyMeteors = 6;          // number of waves of decoy meteors
        public int meteorsPerPlayerPerWave = 3; // meteors that fall on EACH player in every wave
        public int decoySpacingSeconds = 8;   // gap between waves
        public int stoneDelaySeconds = 10;    // seconds after the LAST wave until the stone meteor
        public int nearMinDistance = 5;       // normal case: lands 5-20 blocks from a random player
        public int nearMaxDistance = 20;
        public double farChance = 0.3;        // chance that the stone falls FAR from every player
        public int farMinDistance = 150;      // far case: lands 150-300 blocks from a random player
        public int farMaxDistance = 300;
        public int titleSeconds = 6;          // how long the coordinates stay in the middle of the screen
    }

    private enum Role { DECOY, STONE }
    private enum Phase { IDLE, DECOYS, COUNTDOWN, FAR_LOADING, STONE_FALLING }

    private static final class Tracked {
        final Role role;
        Vec3 lastPos;
        Tracked(Role role, Vec3 pos) { this.role = role; this.lastPos = pos; }
    }

    private static final class Pending {
        final int[] ticks;
        final Runnable action;
        Pending(int ticks, Runnable action) { this.ticks = new int[]{ticks}; this.action = action; }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Map<Entity, Tracked> tracked = new HashMap<>();
    private static final List<Pending> pending = new ArrayList<>();

    private static Config config = new Config();
    private static Phase phase = Phase.IDLE;
    private static Role pendingRole = null;
    private static int decoysToSpawn = 0;
    private static int cooldown = 0;
    private static int phaseTicks = 0;

    // stone meteor target
    private static boolean farCase = false;
    private static double targetX, targetZ, targetY;
    private static ServerLevel targetLevel;
    private static boolean forceloaded = false;
    private static int modeCheck = 0;

    @Override
    public void onInitialize() {
        loadConfig();

        // "/stonesbridge start" is run by the Infinity Stones pack (mode 2) when an event is due.
        CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> {
            dispatcher.register(Commands.literal("stonesbridge")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(Commands.literal("start").executes(ctx -> cmdStart(ctx.getSource()))));

            // /stones : gives you all five stones (same as /function stones:give_all)
            dispatcher.register(Commands.literal("stones")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .executes(ctx -> {
                    CommandSourceStack src = ctx.getSource();
                    src.getServer().getCommands().performPrefixedCommand(src, "function stones:give_all");
                    return Command.SINGLE_SUCCESS;
                }));
        });

        // "!stones" in chat (operators only), like the original add-on
        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register((message, sender, params) -> {
            if (!message.signedContent().trim().equalsIgnoreCase("!stones")) return true;
            MinecraftServer server = sender.level().getServer();
            CommandNode<CommandSourceStack> node =
                server.getCommands().getDispatcher().getRoot().getChild("stones");
            if (node != null && node.canUse(sender.createCommandSourceStack())) {
                server.getCommands().performPrefixedCommand(sender.createCommandSourceStack(), "function stones:give_all");
            } else {
                sender.sendSystemMessage(
                    Component.literal("You need Operator permission to use !stones.").withStyle(ChatFormatting.RED));
            }
            return false; // hide the chat message
        });

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            tracked.clear();
            pending.clear();
            phase = Phase.IDLE;
            forceloaded = false;
            setExternalMode(server);
        });

        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (pendingRole == null) return;
            var key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
            if (key.getNamespace().equals(METEOR_NAMESPACE) && key.getPath().equals(METEOR_PATH)) {
                tracked.put(entity, new Tracked(pendingRole, entity.position()));
            }
        });

        ServerTickEvents.END_SERVER_TICK.register(BridgeMod::tick);
    }

    // ------------------------------------------------------------------ config / helpers

    private static void loadConfig() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("infinity_stones_meteors.json");
        try {
            if (Files.exists(file)) {
                Config c = GSON.fromJson(Files.readString(file), Config.class);
                if (c != null) config = c;
            }
            Files.writeString(file, GSON.toJson(config));
        } catch (Exception e) {
            System.err.println("[stones-meteors] config problem, using defaults: " + e);
        }
        config.decoyMeteors = Math.max(0, Math.min(30, config.decoyMeteors));
        config.decoySpacingSeconds = Math.max(1, config.decoySpacingSeconds);
        config.meteorsPerPlayerPerWave = Math.max(1, Math.min(10, config.meteorsPerPlayerPerWave));
        config.stoneDelaySeconds = Math.max(0, config.stoneDelaySeconds);
        config.nearMinDistance = Math.max(0, config.nearMinDistance);
        config.nearMaxDistance = Math.max(config.nearMinDistance, config.nearMaxDistance);
        config.farChance = Math.max(0.0, Math.min(1.0, config.farChance));
        config.farMinDistance = Math.max(config.nearMaxDistance, config.farMinDistance);
        config.farMaxDistance = Math.max(config.farMinDistance, config.farMaxDistance);
        config.titleSeconds = Math.max(1, config.titleSeconds);
    }

    private static void run(MinecraftServer server, String command) {
        server.getCommands().performPrefixedCommand(
            server.createCommandSourceStack().withSuppressedOutput(), command);
    }

    private static void broadcast(MinecraftServer server, String text, ChatFormatting color) {
        server.getPlayerList().broadcastSystemMessage(Component.literal(text).withStyle(color), false);
    }

    /** Tell the Infinity Stones pack that the meteors are handled by this add-on (mode 2). */
    private static void setExternalMode(MinecraftServer server) {
        run(server, "execute if score #mode stones_t matches 0 run scoreboard players set #mode stones_t 2");
    }

    private static List<ServerPlayer> overworldPlayers(MinecraftServer server) {
        return new ArrayList<>(server.overworld().players());
    }

    // ------------------------------------------------------------------ event

    private static int cmdStart(CommandSourceStack src) {
        MinecraftServer server = src.getServer();
        if (phase != Phase.IDLE) {
            src.sendFailure(Component.literal("A meteor event is already running."));
            return 0;
        }
        if (overworldPlayers(server).isEmpty()) {
            src.sendFailure(Component.literal("Nobody is in the Overworld."));
            return 0;
        }
        decoysToSpawn = config.decoyMeteors;
        cooldown = 0;
        phase = Phase.DECOYS;
        phaseTicks = 0;
        broadcast(server, "☄ نيازك تسقط من السماء...", ChatFormatting.GOLD);
        if (decoysToSpawn == 0) beginCountdown();
        return Command.SINGLE_SUCCESS;
    }

    private static void beginCountdown() {
        phase = Phase.COUNTDOWN;
        phaseTicks = config.stoneDelaySeconds * 20;
    }

    private static boolean spawnDecoy(ServerPlayer player) {
        pendingRole = Role.DECOY;
        try {
            OmmBridge.spawnOriginalMeteor((ServerLevel) player.level(), player);
            return true;
        } catch (Throwable t) {
            System.err.println("[stones-meteors] could not spawn decoy: " + t);
            return false;
        } finally {
            pendingRole = null;
        }
    }

    /** Decide where the stone meteor will land (near a random player, or far away). */
    private static boolean chooseStoneTarget(MinecraftServer server) {
        List<ServerPlayer> players = overworldPlayers(server);
        if (players.isEmpty()) return false;
        ServerLevel level = server.overworld();
        ServerPlayer p = players.get(level.getRandom().nextInt(players.size()));
        farCase = level.getRandom().nextDouble() < config.farChance;
        int min = farCase ? config.farMinDistance : config.nearMinDistance;
        int max = farCase ? config.farMaxDistance : config.nearMaxDistance;
        double angle = level.getRandom().nextDouble() * Math.PI * 2;
        double dist = min + level.getRandom().nextDouble() * (max - min);
        targetX = p.getX() + Math.cos(angle) * dist;
        targetZ = p.getZ() + Math.sin(angle) * dist;
        targetLevel = level;
        return true;
    }

    private static String forceloadArea(boolean add) {
        int x1 = (int) Math.floor(targetX) - 64, x2 = (int) Math.floor(targetX) + 64;
        int z1 = (int) Math.floor(targetZ) - 64, z2 = (int) Math.floor(targetZ) + 64;
        return "execute in minecraft:overworld run forceload " + (add ? "add " : "remove ")
            + x1 + " " + z1 + " " + x2 + " " + z2;
    }

    private static boolean launchStoneMeteor(MinecraftServer server) {
        ServerLevel level = targetLevel;
        targetY = level.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(targetX), (int) Math.floor(targetZ));
        Vec3 target = new Vec3(targetX, targetY, targetZ);
        pendingRole = Role.STONE;
        boolean ok;
        try {
            ok = OmmBridge.spawnAimedMeteor(level, target);
        } catch (Throwable t) {
            System.err.println("[stones-meteors] could not spawn the stone meteor: " + t);
            ok = false;
        } finally {
            pendingRole = null;
        }
        if (!ok) return false;

        // coordinates in the middle of the screen, then they fade away
        int stay = config.titleSeconds * 20;
        String coords = String.format(Locale.ROOT, "X: %d   Y: %d   Z: %d",
            (int) Math.floor(targetX), (int) targetY, (int) Math.floor(targetZ));
        run(server, "title @a times 10 " + stay + " 20");
        run(server, "title @a subtitle {\"text\":\"" + coords + "\",\"color\":\"yellow\"}");
        run(server, "title @a title {\"text\":\"☄ نيزك الحجر\",\"color\":\"gold\"}");
        return true;
    }

    private static void abortEvent(MinecraftServer server) {
        phase = Phase.IDLE;
        tracked.values().removeIf(t -> t.role == Role.DECOY);
        if (forceloaded) {
            run(server, forceloadArea(false));
            forceloaded = false;
        }
    }

    // ------------------------------------------------------------------ tick

    private static void tick(MinecraftServer server) {
        // keep the pack in external mode (only if it was still in its own meteor mode)
        if (++modeCheck >= 1200) { modeCheck = 0; setExternalMode(server); }

        // ---- watch the meteors we launched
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
                    if (landed) {
                        final double lx = t.lastPos.x, lz = t.lastPos.z, ly = targetY;
                        // wait a second for the meteor's own crater, then let the stone come out
                        pending.add(new Pending(20, () -> {
                            run(server, String.format(Locale.ROOT,
                                "execute in minecraft:overworld positioned %.2f %.2f %.2f run function stones:drop_random",
                                lx, ly, lz));
                        }));
                        if (forceloaded) {
                            pending.add(new Pending(300, () -> {
                                run(server, forceloadArea(false));
                                forceloaded = false;
                            }));
                        }
                        phase = Phase.IDLE;
                    } else {
                        abortEvent(server);
                    }
                }
            } else {
                t.lastPos = meteor.position();
            }
        }

        // ---- event phases
        switch (phase) {
            case IDLE -> { }
            case DECOYS -> {
                if (--cooldown <= 0) {
                    int launched = 0;
                    for (ServerPlayer p : overworldPlayers(server)) {
                        for (int i = 0; i < config.meteorsPerPlayerPerWave; i++) if (spawnDecoy(p)) launched++;
                    }
                    if (launched == 0) { abortEvent(server); break; }
                    decoysToSpawn--;
                    cooldown = config.decoySpacingSeconds * 20;
                    if (decoysToSpawn <= 0) beginCountdown();
                }
            }
            case COUNTDOWN -> {
                if (--phaseTicks <= 0) {
                    if (!chooseStoneTarget(server)) { abortEvent(server); break; }
                    if (farCase) {
                        // load the far-away area first so the meteor can fall there
                        run(server, forceloadArea(true));
                        forceloaded = true;
                        phase = Phase.FAR_LOADING;
                        phaseTicks = 100; // 5 seconds
                    } else {
                        if (launchStoneMeteor(server)) { phase = Phase.STONE_FALLING; phaseTicks = 0; }
                        else abortEvent(server);
                    }
                }
            }
            case FAR_LOADING -> {
                if (--phaseTicks <= 0) {
                    if (launchStoneMeteor(server)) { phase = Phase.STONE_FALLING; phaseTicks = 0; }
                    else abortEvent(server);
                }
            }
            case STONE_FALLING -> {
                if (++phaseTicks > 12000) abortEvent(server); // 10 minutes safety
            }
        }

        // ---- delayed actions
        Iterator<Pending> pit = pending.iterator();
        while (pit.hasNext()) {
            Pending d = pit.next();
            if (--d.ticks[0] <= 0) {
                pit.remove();
                d.action.run();
            }
        }
    }
}
