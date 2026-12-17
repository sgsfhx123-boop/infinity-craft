package molver.stones;

import me.emafire003.dev.ohmymeteors.OhMyMeteors;
import me.emafire003.dev.ohmymeteors.entities.MeteorProjectileEntity;
import me.emafire003.dev.ohmymeteors.util.MeteorUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/** Only loaded when "Oh My, Meteors!" is installed. */
final class OmmBridge {
    private OmmBridge() {}

    /** The mod's own natural meteor near the player, exactly as Oh My, Meteors! does it. */
    static boolean spawnOriginalMeteor(ServerLevel level, ServerPlayer player) {
        MeteorUtils.spawnMeteor(level, player, false);
        return true;
    }

    /**
     * Drops one meteor that lands between minDist and maxDist blocks away from the player,
     * falling diagonally from the sky. Size and speed come from the Oh My, Meteors! config.
     */
    static boolean spawnMeteorNear(ServerLevel level, ServerPlayer player, int minDist, int maxDist) {
        var spawning = OhMyMeteors.CONFIG.meteorSpawning;
        RandomSource r = level.getRandom();

        // landing point: random direction, distance in [minDist, maxDist] from the player
        double angle = r.nextDouble() * Math.PI * 2;
        double dist = minDist + r.nextDouble() * (maxDist - minDist);
        double tx = player.getX() + Math.cos(angle) * dist;
        double tz = player.getZ() + Math.sin(angle) * dist;
        double ty = level.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(tx), (int) Math.floor(tz));
        return spawnMeteorToward(level, new Vec3(tx, ty, tz));
    }

    /** Drops one meteor that lands exactly on {@code target}, falling diagonally from the sky. */
    static boolean spawnMeteorToward(ServerLevel level, Vec3 target) {
        var spawning = OhMyMeteors.CONFIG.meteorSpawning;
        RandomSource r = level.getRandom();
        double tx = target.x, ty = target.y, tz = target.z;

        MeteorProjectileEntity meteor = MeteorUtils.getDownwardsMeteor(
            target, level,
            spawning.min_meteor_spawn_distance, spawning.max_meteor_spawn_distance,
            spawning.meteor_spawn_height,
            spawning.natural_meteor_min_size, spawning.natural_meteor_max_size,
            false);
        if (meteor == null) return false;

        // keep the mod's own speed, but aim straight at our landing point
        double speed = meteor.getDeltaMovement().length();
        if (speed < 0.1) speed = 1.5;
        double offAngle = r.nextDouble() * Math.PI * 2;
        // start at most 40 blocks sideways, so everything stays inside the chunks we keep loaded
        double off = Math.min(40, Math.max(10, spawning.min_meteor_spawn_distance
            + r.nextDouble() * Math.max(0, spawning.max_meteor_spawn_distance - spawning.min_meteor_spawn_distance)));
        Vec3 start = new Vec3(tx + Math.cos(offAngle) * off, ty + spawning.meteor_spawn_height, tz + Math.sin(offAngle) * off);
        meteor.setPos(start.x, start.y, start.z);
        meteor.setDeltaMovement(target.subtract(start).normalize().scale(speed));

        return level.addFreshEntity(meteor);
    }
}
