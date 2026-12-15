package molver.stones;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.particle.v1.ParticleProviderRegistry;

public class StonesClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        for (Stone s : Stone.values()) {
            ParticleProviderRegistry.getInstance().register(s.particle,
                sprites -> new GlowParticle.Provider(sprites, s));
        }
    }
}
