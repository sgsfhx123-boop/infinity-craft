package molver.stones;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Integration with "Oh My, Meteors!" (ohmymeteors): when one of its meteors hits the
 * ground, the stones come out of it. No compile-time dependency: the meteor entity is
 * recognised by its registry id (ohmymeteors:meteor_projectile).
 *
 * Config: config/stones.json
 *   stonesPerMeteor : how many stones each meteor contains (1-5, 5 = all five)
 *   dropChance      : chance (0.0-1.0) that a meteor contains stones
 */
public final class MeteorStones {
    private static final String METEOR_NAMESPACE = "ohmymeteors";
    private static final String METEOR_PATH = "meteor_projectile";
    private static final int DROP_DELAY_TICKS = 20; // wait for the crater/structure to be placed

    public static class Config {
        public int stonesPerMeteor = 1;
        public double dropChance = 1.0;
    }

    private static final Map<Entity, Vec3> tracked = new HashMap<>();
    private static final List<PendingDrop> pending = new ArrayList<>();
    private static Config config = new Config();

    private record PendingDrop(ServerLevel level, double x, double z, int[] ticksLeft) {}

    private MeteorStones() {}

    public static void init() {
        loadConfig();
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            var key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
            if (key.getNamespace().equals(METEOR_NAMESPACE) && key.getPath().equals(METEOR_PATH)) {
                tracked.put(entity, entity.position());
            }
        });
    }

    private static void loadConfig() {
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        Path file = FabricLoader.getInstance().getConfigDir().resolve("stones.json");
        try {
            if (Files.exists(file)) {
                Config c = gson.fromJson(Files.readString(file), Config.class);
                if (c != null) config = c;
            } else {
                Files.writeString(file, gson.toJson(config));
            }
        } catch (Exception e) {
            System.err.println("[stones] could not read config/stones.json, using defaults: " + e);
        }
        config.stonesPerMeteor = Math.max(1, Math.min(5, config.stonesPerMeteor));
        config.dropChance = Math.max(0.0, Math.min(1.0, config.dropChance));
    }

    /** Call once per server tick. */
    public static void tick() {
        // 1) watch meteors; when one is destroyed (not just unloaded) it has hit the ground
        Iterator<Map.Entry<Entity, Vec3>> it = tracked.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Entity, Vec3> e = it.next();
            Entity meteor = e.getKey();
            if (meteor.isRemoved()) {
                Entity.RemovalReason reason = meteor.getRemovalReason();
                if (reason != null && reason.shouldDestroy() && meteor.level() instanceof ServerLevel level) {
                    Vec3 p = e.getValue();
                    pending.add(new PendingDrop(level, p.x, p.z, new int[]{DROP_DELAY_TICKS}));
                }
                it.remove();
            } else {
                e.setValue(meteor.position());
            }
        }

        // 2) after a short delay, make the stones come out of the impact point
        Iterator<PendingDrop> pit = pending.iterator();
        while (pit.hasNext()) {
            PendingDrop d = pit.next();
            if (--d.ticksLeft()[0] <= 0) {
                pit.remove();
                dropStones(d.level(), d.x(), d.z());
            }
        }
    }

    private static void dropStones(ServerLevel level, double x, double z) {
        if (level.getRandom().nextDouble() > config.dropChance) return;

        List<Stone> all = new ArrayList<>(List.of(Stone.values()));
        Collections.shuffle(all);
        List<Stone> chosen = all.subList(0, config.stonesPerMeteor);

        double y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(x), (int) Math.floor(z)) + 1.0;
        for (Stone s : chosen) {
            ItemEntity item = new ItemEntity(level, x, y, z, new ItemStack(s.item, 1));
            item.setDeltaMovement(
                (level.getRandom().nextDouble() - 0.5) * 0.3,
                0.35,
                (level.getRandom().nextDouble() - 0.5) * 0.3);
            item.setInvulnerable(true);   // survives fire/lava/explosions of the impact
            item.setUnlimitedLifetime();  // never despawns
            item.setGlowingTag(true);     // easy to spot
            level.addFreshEntity(item);
        }

        level.getServer().getPlayerList().broadcastSystemMessage(
            Component.literal("A meteor crashed at " + (int) x + ", " + (int) y + ", " + (int) z
                + " and released " + chosen.size() + (chosen.size() == 1 ? " stone!" : " stones!"))
                .withStyle(ChatFormatting.LIGHT_PURPLE), false);
    }
}
