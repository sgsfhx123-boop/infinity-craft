package molver.stones;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.util.RandomSource;

/** Tinted, full-bright, short-lived glow (0.24s ~ 5 ticks, small, no motion). */
public class GlowParticle extends SingleQuadParticle {
    GlowParticle(ClientLevel level, double x, double y, double z, TextureAtlasSprite sprite,
                 float r, float g, float b) {
        super(level, x, y, z, sprite);
        this.rCol = r;
        this.gCol = g;
        this.bCol = b;
        this.alpha = 1.0f;
        this.quadSize = 0.06f;
        this.lifetime = 5;
        this.gravity = 0.0f;
        this.hasPhysics = false;
        this.xd = 0.0;
        this.yd = 0.0;
        this.zd = 0.0;
    }

    @Override
    public SingleQuadParticle.Layer getLayer() {
        return SingleQuadParticle.Layer.TRANSLUCENT;
    }

    @Override
    public int getLightCoords(float partialTick) {
        return 15728880; // full bright
    }

    public static class Provider implements ParticleProvider<SimpleParticleType> {
        private final SpriteSet sprites;
        private final float r, g, b;

        public Provider(SpriteSet sprites, Stone stone) {
            this.sprites = sprites;
            this.r = stone.r;
            this.g = stone.g;
            this.b = stone.b;
        }

        @Override
        public Particle createParticle(SimpleParticleType options, ClientLevel level,
                                       double x, double y, double z,
                                       double xd, double yd, double zd, RandomSource random) {
            return new GlowParticle(level, x, y, z, sprites.first(), r, g, b);
        }
    }
}
