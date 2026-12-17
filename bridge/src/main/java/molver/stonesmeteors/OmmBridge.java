package molver.stonesmeteors;

import me.emafire003.dev.ohmymeteors.OhMyMeteors;
import me.emafire003.dev.ohmymeteors.entities.MeteorProjectileEntity;
import me.emafire003.dev.ohmymeteors.util.MeteorUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

/** Thin wrapper around the Oh My, Meteors! API. */
final class OmmBridge {
    private OmmBridge() {}

    /** A natural meteor near the player, exactly as Oh My, Meteors! does it (used for decoys). */
    static void spawnOriginalMeteor(ServerLevel level, ServerPlayer player) {
        MeteorUtils.spawnMeteor(level, player, false);
    }

    /**
     * A meteor that falls diagonally from the sky and lands exactly on {@code target}.
     * Size and speed come from the Oh My, Meteors! config.
     */
    static boolean spawnAimedMeteor(ServerLevel level, Vec3 target) {
        var spawning = OhMyMeteors.CONFIG.meteorSpawning;
        RandomSource r = level.getRandom();

        MeteorProjectileEntity meteor = MeteorUtils.getDownwardsMeteor(
            target, level,
            spawning.min_meteor_spawn_distance, spawning.max_meteor_spawn_distance,
            spawning.meteor_spawn_height,
            spawning.natural_meteor_min_size, spawning.natural_meteor_max_size,
            false);
        if (meteor == null) return false;

        double speed = meteor.getDeltaMovement().length();
        if (speed < 0.1) speed = 1.5;
        double offAngle = r.nextDouble() * Math.PI * 2;
        double off = Math.max(10, spawning.min_meteor_spawn_distance
            + r.nextDouble() * Math.max(0, spawning.max_meteor_spawn_distance - spawning.min_meteor_spawn_distance));
        Vec3 start = new Vec3(target.x + Math.cos(offAngle) * off,
            target.y + spawning.meteor_spawn_height,
            target.z + Math.sin(offAngle) * off);
        meteor.setPos(start.x, start.y, start.z);
        meteor.setDeltaMovement(target.subtract(start).normalize().scale(speed));
        return level.addFreshEntity(meteor);
    }
}
