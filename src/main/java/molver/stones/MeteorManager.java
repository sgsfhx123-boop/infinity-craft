package molver.stones;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Server-side meteors (no custom entity): a fireball with a flame/smoke trail
 * falls diagonally from the sky and explodes when it reaches the ground.
 */
public final class MeteorManager {
    private static final double SPEED = 2.0;      // blocks per tick
    private static final double START_HEIGHT = 70; // blocks above the target
    private static final double START_OFFSET_X = 25;
    private static final double START_OFFSET_Z = 15;

    private static final class Meteor {
        final ServerLevel level;
        Vec3 pos;
        final Vec3 velocity;
        final float power;

        Meteor(ServerLevel level, Vec3 pos, Vec3 velocity, float power) {
            this.level = level;
            this.pos = pos;
            this.velocity = velocity;
            this.power = power;
        }
    }

    private static final List<Meteor> METEORS = new ArrayList<>();

    private MeteorManager() {}

    public static void spawn(ServerLevel level, Vec3 target, float power) {
        Vec3 start = target.add(START_OFFSET_X, START_HEIGHT, START_OFFSET_Z);
        Vec3 velocity = target.subtract(start).normalize().scale(SPEED);
        METEORS.add(new Meteor(level, start, velocity, power));
    }

    /** Call once per server tick. */
    public static void tick() {
        Iterator<Meteor> it = METEORS.iterator();
        while (it.hasNext()) {
            Meteor m = it.next();
            ServerLevel level = m.level;
            Vec3 next = m.pos.add(m.velocity);

            // Trail: sample points along this tick's movement
            for (int i = 0; i < 4; i++) {
                Vec3 p = m.pos.add(m.velocity.scale(i / 4.0));
                level.sendParticles(ParticleTypes.FLAME, p.x, p.y, p.z, 6, 0.5, 0.5, 0.5, 0.02);
                level.sendParticles(ParticleTypes.LARGE_SMOKE, p.x, p.y, p.z, 2, 0.6, 0.6, 0.6, 0.01);
            }
            // Glowing core
            level.sendParticles(ParticleTypes.LAVA, next.x, next.y, next.z, 4, 0.8, 0.8, 0.8, 0.0);
            level.sendParticles(ParticleTypes.FLAME, next.x, next.y, next.z, 25, 1.0, 1.0, 1.0, 0.03);

            int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(next.x), (int) Math.floor(next.z));
            if (next.y <= ground) {
                level.explode(null, next.x, ground, next.z, m.power, true, Level.ExplosionInteraction.TNT);
                level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, next.x, ground + 1, next.z, 1, 0, 0, 0, 0);
                it.remove();
            } else {
                m.pos = next;
            }
        }
    }
}
