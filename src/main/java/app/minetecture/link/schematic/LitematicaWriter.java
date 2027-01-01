package app.minetecture.link.schematic;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * Writes a one-region .litematic, the format Litematica and the Minetecture
 * website read: gzipped NBT, version 6, the palette's indexes packed tightly
 * into longs in y, z, x order.
 */
public final class LitematicaWriter {

    private LitematicaWriter() {
    }

    /**
     * @param palette block states as text, such as {@code minecraft:oak_stairs[facing=east]};
     *                entry 0 must be air
     * @param blocks  one palette index per block, in y, then z, then x order
     */
    public static void write(Path file, String name, String author, int dataVersion,
                             int sizeX, int sizeY, int sizeZ, List<String> palette, int[] blocks)
            throws IOException {
        long volume = (long) sizeX * sizeY * sizeZ;
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0 || blocks.length != volume) {
            throw new IllegalArgumentException("Size and blocks don't match");
        }
        if (palette.isEmpty() || !SchematicRegion.isAir(palette.getFirst())) {
            throw new IllegalArgumentException("Palette entry 0 must be air");
        }

        long[] packed = pack(blocks, palette.size());
        long totalBlocks = 0;
        for (int block : blocks) if (block != 0) totalBlocks++;

        ListTag paletteTag = new ListTag();
        for (String entry : palette) paletteTag.add(stateTag(entry));

        CompoundTag region = new CompoundTag();
        region.put("Position", xyz(0, 0, 0));
        region.put("Size", xyz(sizeX, sizeY, sizeZ));
        region.put("BlockStatePalette", paletteTag);
        region.putLongArray("BlockStates", packed);
        region.put("Entities", new ListTag());
        region.put("TileEntities", new ListTag());
        region.put("PendingBlockTicks", new ListTag());
        region.put("PendingFluidTicks", new ListTag());
        CompoundTag regions = new CompoundTag();
        regions.put(name, region);

        long now = System.currentTimeMillis();
        CompoundTag metadata = new CompoundTag();
        metadata.putString("Name", name);
        metadata.putString("Author", author);
        metadata.putString("Description", "");
        metadata.putInt("RegionCount", 1);
        metadata.putLong("TotalBlocks", totalBlocks);
        metadata.putLong("TotalVolume", volume);
        metadata.put("EnclosingSize", xyz(sizeX, sizeY, sizeZ));
        metadata.putLong("TimeCreated", now);
        metadata.putLong("TimeModified", now);

        CompoundTag root = new CompoundTag();
        root.putInt("MinecraftDataVersion", dataVersion);
        root.putInt("Version", 6);
        root.put("Metadata", metadata);
        root.put("Regions", regions);

        // Write next to the target, then move it into place, so a crash never leaves half a file.
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path partial = Files.createTempFile(file.toAbsolutePath().getParent(), "writing-", ".part");
        try {
            NbtIo.writeCompressed(root, partial);
            Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    /** Palette indexes packed one after another, with as few bits each as the palette needs. */
    static long[] pack(int[] blocks, int paletteSize) {
        int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(paletteSize - 1));
        long[] packed = new long[(int) (((long) blocks.length * bits + 63) / 64)];
        for (int i = 0; i < blocks.length; i++) {
            long value = blocks[i];
            long startBit = (long) i * bits;
            int first = (int) (startBit >>> 6);
            int offset = (int) (startBit & 63);
            packed[first] |= value << offset;
            if (offset + bits > 64) packed[first + 1] |= value >>> (64 - offset);
        }
        return packed;
    }

    /** {@code minecraft:oak_log[axis=x]} as {Name: "minecraft:oak_log", Properties: {axis: "x"}}. */
    static CompoundTag stateTag(String state) {
        CompoundTag tag = new CompoundTag();
        int bracket = state.indexOf('[');
        tag.putString("Name", bracket < 0 ? state : state.substring(0, bracket));
        if (bracket >= 0 && state.endsWith("]")) {
            CompoundTag properties = new CompoundTag();
            for (String pair : state.substring(bracket + 1, state.length() - 1).split(",")) {
                int equals = pair.indexOf('=');
                if (equals > 0) properties.putString(pair.substring(0, equals), pair.substring(equals + 1));
            }
            if (!properties.isEmpty()) tag.put("Properties", properties);
        }
        return tag;
    }

    static CompoundTag xyz(int x, int y, int z) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("x", x);
        tag.putInt("y", y);
        tag.putInt("z", z);
        return tag;
    }
}
