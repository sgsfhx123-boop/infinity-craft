package molver.stones;

import me.emafire003.dev.ohmymeteors.util.MeteorUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** Only loaded when "Oh My, Meteors!" is installed. */
final class OmmBridge {
    private OmmBridge() {}

    /** Drops one natural meteor near the player, exactly like the mod's own random meteors. */
    static void spawnMeteor(ServerLevel level, ServerPlayer player) {
        MeteorUtils.spawnMeteor(level, player, false);
    }
}
