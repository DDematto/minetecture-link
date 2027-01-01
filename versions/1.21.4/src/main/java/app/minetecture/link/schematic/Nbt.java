package app.minetecture.link.schematic;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

/** Reads NBT with something to fall back on, which the tags do themselves since Minecraft 1.21.5. */
final class Nbt {

    private Nbt() {
    }

    static int getIntOr(CompoundTag tag, String name, int other) {
        return tag.contains(name, Tag.TAG_ANY_NUMERIC) ? tag.getInt(name) : other;
    }

    static String getStringOr(CompoundTag tag, String name, String other) {
        return tag.contains(name, Tag.TAG_STRING) ? tag.getString(name) : other;
    }

    static CompoundTag getCompoundOrEmpty(CompoundTag tag, String name) {
        return tag.get(name) instanceof CompoundTag inside ? inside : new CompoundTag();
    }

    static ListTag getListOrEmpty(CompoundTag tag, String name) {
        return tag.get(name) instanceof ListTag inside ? inside : new ListTag();
    }

    static CompoundTag getCompoundOrEmpty(ListTag list, int index) {
        return index >= 0 && index < list.size() && list.get(index) instanceof CompoundTag inside ? inside : new CompoundTag();
    }

    static double getDoubleOr(ListTag list, int index, double other) {
        return index >= 0 && index < list.size() && list.getElementType() == Tag.TAG_DOUBLE ? list.getDouble(index) : other;
    }
}
