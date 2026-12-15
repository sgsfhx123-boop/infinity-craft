package molver.stones;

import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.world.item.Item;

/**
 * The five stones. Declaration order = PRIORITY order of the original add-on
 * (red, yellow, black, green, blue).
 * Credit: by Sajjad (Molver) - TikTok: @molveramk
 */
public enum Stone {
    RED("red", ChatFormatting.RED, 1.0f, 0.08f, 0.08f),
    YELLOW("yellow", ChatFormatting.YELLOW, 1.0f, 0.82f, 0.08f),
    BLACK("black", ChatFormatting.DARK_GRAY, 0.28f, 0.28f, 0.32f),
    GREEN("green", ChatFormatting.GREEN, 0.08f, 1.0f, 0.22f),
    BLUE("blue", ChatFormatting.BLUE, 0.08f, 0.42f, 1.0f);

    public final String key;
    public final ChatFormatting color;
    public final float r, g, b;

    // Filled in during registration
    public Item item;
    public SimpleParticleType particle;

    Stone(String key, ChatFormatting color, float r, float g, float b) {
        this.key = key;
        this.color = color;
        this.r = r;
        this.g = g;
        this.b = b;
    }
}
