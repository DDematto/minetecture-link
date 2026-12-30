package app.minetecture.link.schematic;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@link LitematicaReader} and {@link SchematicRegion}.
 *
 * <p>Each test builds a small .litematic file in a temporary folder, reads it
 * back and checks the result, so no real schematic files are needed.
 */
class LitematicaReaderTest {

    /** A fresh empty folder for each test; JUnit deletes it afterwards. */
    @TempDir
    Path tempDir;

    @Test
    void readsNameRegionAndPalette() throws IOException {
        List<Map<String, String>> palette = List.of(
                Map.of("Name", "minecraft:air"),
                Map.of("Name", "minecraft:stone"),
                Map.of("Name", "minecraft:oak_log", "axis", "y"));
        int[] blocks = {0, 1, 2, 1, 0, 2};   // a 3 x 2 x 1 region
        Path file = write("Test House", "Main", 4, 5, 6, 3, 2, 1, palette, blocks);

        Schematic schematic = LitematicaReader.read(file);

        assertEquals("Test House", schematic.name());
        assertEquals(1, schematic.regions().size());
        SchematicRegion region = schematic.regions().getFirst();
        assertEquals("Main", region.name());
        assertEquals(4, region.x());
        assertEquals(5, region.y());
        assertEquals(6, region.z());
        assertEquals(List.of("minecraft:air", "minecraft:stone", "minecraft:oak_log[axis=y]"), region.palette());
        assertEquals(2, region.bitsPerBlock(), "three palette entries still use the 2-bit minimum");
    }

    @Test
    void readsEveryBlockIncludingOnesSplitAcrossTwoLongs() throws IOException {
        // Five palette entries need 3 bits each. 64 isn't a multiple of 3, so
        // block 21 (bits 63 to 65) starts in the first long and ends in the second.
        List<Map<String, String>> palette = List.of(
                Map.of("Name", "minecraft:air"),
                Map.of("Name", "minecraft:stone"),
                Map.of("Name", "minecraft:dirt"),
                Map.of("Name", "minecraft:oak_planks"),
                Map.of("Name", "minecraft:glass"));
        int sizeX = 5, sizeY = 1, sizeZ = 6;
        int[] blocks = new int[sizeX * sizeY * sizeZ];
        for (int i = 0; i < blocks.length; i++) {
            blocks[i] = (i * 7 + 3) % palette.size();
        }
        Path file = write("Split", "Main", 0, 0, 0, sizeX, sizeY, sizeZ, palette, blocks);

        SchematicRegion region = LitematicaReader.read(file).regions().getFirst();

        assertEquals(3, region.bitsPerBlock());
        for (int z = 0; z < sizeZ; z++) {
            for (int x = 0; x < sizeX; x++) {
                int index = z * sizeX + x;
                assertEquals(blocks[index], region.paletteIndexAt(x, 0, z), "block at x=" + x + ", z=" + z);
            }
        }
    }

    @Test
    void negativeSizesCountAsTheirLength() throws IOException {
        List<Map<String, String>> palette = List.of(Map.of("Name", "minecraft:air"), Map.of("Name", "minecraft:stone"));
        Path file = write("Negative", "Main", 0, 0, 0, -2, 1, -2, palette, new int[]{1, 0, 0, 1});

        SchematicRegion region = LitematicaReader.read(file).regions().getFirst();

        assertEquals(4, region.volume());
        assertEquals("minecraft:stone", region.blockAt(1, 0, 1));
    }

    @Test
    void rejectsARegionLargerThan512() throws IOException {
        Path file = write("Huge", "Main", 0, 0, 0, 513, 1, 1,
                List.of(Map.of("Name", "minecraft:air")), new int[0]);

        IOException error = assertThrows(IOException.class, () -> LitematicaReader.read(file));
        assertTrue(error.getMessage().contains("larger than"));
    }

    @Test
    void rejectsBlockDataThatIsTooShort() throws IOException {
        List<Map<String, String>> palette = List.of(Map.of("Name", "minecraft:air"), Map.of("Name", "minecraft:stone"));
        // 100 x 1 x 1 blocks at 2 bits need 4 longs; write none.
        Path file = write("Short", "Main", 0, 0, 0, 100, 1, 1, palette, new int[0]);

        IOException error = assertThrows(IOException.class, () -> LitematicaReader.read(file));
        assertTrue(error.getMessage().contains("incomplete block data"));
    }

    @Test
    void rejectsAnEmptyPalette() throws IOException {
        Path file = write("Empty", "Main", 0, 0, 0, 1, 1, 1, List.of(), new int[0]);

        assertThrows(IOException.class, () -> LitematicaReader.read(file));
    }

    @Test
    void knowsAllThreeKindsOfAir() {
        assertTrue(SchematicRegion.isAir("minecraft:air"));
        assertTrue(SchematicRegion.isAir("cave_air"));
        assertTrue(SchematicRegion.isAir("minecraft:void_air"));
        assertFalse(SchematicRegion.isAir("minecraft:stone"));
    }

    // ---------- helpers ----------

    /**
     * Writes a one-region .litematic file the way Litematica does.
     *
     * @param palette each entry's "Name", plus any other keys as block properties
     * @param blocks  palette indexes in Litematica's order (y, then z, then x)
     */
    private Path write(String name, String regionName, int x, int y, int z, int sizeX, int sizeY, int sizeZ,
                       List<Map<String, String>> palette, int[] blocks) throws IOException {
        ListTag paletteTag = new ListTag();
        for (Map<String, String> entry : palette) {
            CompoundTag block = new CompoundTag();
            CompoundTag properties = new CompoundTag();
            entry.forEach((key, value) -> {
                if (key.equals("Name")) {
                    block.putString("Name", value);
                } else {
                    properties.putString(key, value);
                }
            });
            if (!properties.isEmpty()) {
                block.put("Properties", properties);
            }
            paletteTag.add(block);
        }

        int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(palette.size(), 1) - 1));

        CompoundTag region = new CompoundTag();
        region.put("Position", vector(x, y, z));
        region.put("Size", vector(sizeX, sizeY, sizeZ));
        region.put("BlockStatePalette", paletteTag);
        region.putLongArray("BlockStates", pack(blocks, bits));

        CompoundTag regions = new CompoundTag();
        regions.put(regionName, region);

        CompoundTag metadata = new CompoundTag();
        metadata.putString("Name", name);

        CompoundTag root = new CompoundTag();
        root.put("Metadata", metadata);
        root.put("Regions", regions);

        Path file = tempDir.resolve(name.replace(' ', '_') + ".litematic");
        NbtIo.writeCompressed(root, file);
        return file;
    }

    private static CompoundTag vector(int x, int y, int z) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("x", x);
        tag.putInt("y", y);
        tag.putInt("z", z);
        return tag;
    }

    /** Packs values tightly, bits per value, with no padding: the same layout Litematica writes. */
    private static long[] pack(int[] values, int bits) {
        long[] packed = new long[(int) (((long) values.length * bits + 63) / 64)];
        for (int i = 0; i < values.length; i++) {
            long startBit = (long) i * bits;
            int first = (int) (startBit >>> 6);
            int offset = (int) (startBit & 63);
            packed[first] |= (long) values[i] << offset;
            if (offset + bits > 64) {
                packed[first + 1] |= (long) values[i] >>> (64 - offset);
            }
        }
        return packed;
    }
}
