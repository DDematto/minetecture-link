package app.minetecture.link.schematic;

import java.util.List;
import java.util.Set;

/**
 * One region of a schematic: a box of blocks at a fixed position inside the build.
 *
 * <p>Blocks stay packed the way Litematica stores them: each block is a palette
 * index of {@link #bitsPerBlock()} bits, written one after another into
 * {@code blockStates} with no padding, so one block's bits can be split across
 * two longs. Keeping them packed keeps a 512 x 512 x 512 build small in memory.
 *
 * <p>Note: a record compares arrays by identity, so two regions with equal
 * block data are still not {@code equals}. That's fine; we never compare them.
 *
 * @param name        the region's name in the file
 * @param x           where the region's corner sits inside the build (Position)
 * @param y           see x
 * @param z           see x
 * @param sizeX       the region's size; negative values give its direction, as Litematica stores it
 * @param sizeY       see sizeX
 * @param sizeZ       see sizeX
 * @param palette     every block state used, e.g. "minecraft:oak_stairs[facing=east,half=bottom]"
 * @param blockStates the packed palette indexes
 */
public record SchematicRegion(
        String name,
        int x, int y, int z,
        int sizeX, int sizeY, int sizeZ,
        List<String> palette,
        long[] blockStates) {

    /** The three kinds of air Minecraft has. All mean "no block here". */
    private static final Set<String> AIR = Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air");

    /** True for any kind of air, with or without the "minecraft:" part. */
    public static boolean isAir(String block) {
        return AIR.contains(block) || AIR.contains("minecraft:" + block);
    }

    /** Bits per block: enough to count the palette, never fewer than 2. */
    public int bitsPerBlock() {
        return Math.max(2, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
    }

    /** Number of block positions in the region (width x height x depth). */
    public long volume() {
        return (long) Math.abs(sizeX) * Math.abs(sizeY) * Math.abs(sizeZ);
    }

    /**
     * The palette index of the block at x, y, z, counted from the region's
     * corner (0 <= x < |sizeX|, and the same for y and z).
     *
     * <p>The result can be past the end of the palette in a damaged file;
     * {@link #blockAt} handles that.
     */
    public int paletteIndexAt(int x, int y, int z) {
        int sx = Math.abs(sizeX), sz = Math.abs(sizeZ);
        long index = (long) y * sx * sz + (long) z * sx + x;   // Litematica's order: y, then z, then x
        int bits = bitsPerBlock();
        long startBit = index * bits;
        int first = (int) (startBit >>> 6);                   // which long (divide by 64)
        int offset = (int) (startBit & 63);                   // which bit inside it
        long mask = (1L << bits) - 1;
        long value = blockStates[first] >>> offset;
        if (offset + bits > 64) {                              // this block's bits spill into the next long
            value |= blockStates[first + 1] << (64 - offset);
        }
        return (int) (value & mask);
    }

    /**
     * True when {@code length} blocks along x, starting at x, y, z, are all the palette's
     * first entry, which Litematica keeps for air. Looks at whole longs, so an empty part
     * of a build costs almost nothing to check.
     */
    public boolean isFirstEntry(int x, int y, int z, int length) {
        long bits = bitsPerBlock();
        long from = ((long) y * Math.abs(sizeX) * Math.abs(sizeZ) + (long) z * Math.abs(sizeX) + x) * bits;
        long last = from + length * bits - 1;
        for (int i = (int) (from >>> 6); i <= (int) (last >>> 6); i++) {
            long value = blockStates[i];
            if (i == (int) (from >>> 6)) value &= -1L << (from & 63);
            if (i == (int) (last >>> 6)) value &= -1L >>> (63 - (last & 63));
            if (value != 0) return false;
        }
        return true;
    }

    /**
     * The block at x, y, z as a block state string. An index past the end of
     * the palette (only possible in a damaged file) reads as air.
     */
    public String blockAt(int x, int y, int z) {
        int index = paletteIndexAt(x, y, z);
        return index < palette.size() ? palette.get(index) : "minecraft:air";
    }
}
