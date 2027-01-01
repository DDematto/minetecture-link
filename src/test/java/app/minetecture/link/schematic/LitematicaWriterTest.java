package app.minetecture.link.schematic;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LitematicaWriterTest {

    @TempDir
    Path tempDir;

    @Test
    void writesWhatTheReaderReadsBack() throws IOException {
        // 17 entries need 5 bits, so some blocks spill across two longs.
        List<String> palette = new ArrayList<>(List.of("minecraft:air", "minecraft:oak_log[axis=x]"));
        for (int i = 0; i < 15; i++) palette.add("minecraft:stone_slab[type=top,waterlogged=" + (i % 2 == 0) + "]");
        int sx = 5, sy = 4, sz = 3;
        int[] blocks = new int[sx * sy * sz];
        for (int i = 0; i < blocks.length; i++) blocks[i] = (i * 7) % palette.size();

        Path file = tempDir.resolve("out.litematic");
        LitematicaWriter.write(file, "Gate", "player", 4000, sx, sy, sz, palette, blocks);
        Schematic read = LitematicaReader.read(file);

        assertEquals("Gate", read.name());
        SchematicRegion region = read.regions().getFirst();
        assertEquals(sx, region.sizeX());
        assertEquals(sy, region.sizeY());
        assertEquals(sz, region.sizeZ());
        int i = 0;
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    assertEquals(blocks[i++], region.paletteIndexAt(x, y, z));
                }
            }
        }
        assertEquals("minecraft:oak_log[axis=x]", region.palette().get(1));
    }
}
