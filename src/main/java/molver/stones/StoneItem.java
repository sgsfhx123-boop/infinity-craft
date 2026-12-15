package molver.stones;

import net.minecraft.world.item.Item;

/** A stone item (max stack 1, bold coloured name are set in the item properties). */
public class StoneItem extends Item {
    private final Stone stone;

    public StoneItem(Properties properties, Stone stone) {
        super(properties);
        this.stone = stone;
    }

    public Stone getStone() {
        return stone;
    }
}
