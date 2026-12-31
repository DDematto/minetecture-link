package app.minetecture.link.schematic;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MaterialsTest {

    /** Packs palette indexes the way Litematica does, 2 bits each. */
    private static long[] pack(int... indexes) {
        long[] longs = new long[(indexes.length * 2 + 63) / 64];
        for (int i = 0; i < indexes.length; i++) {
            longs[(i * 2) >>> 6] |= (long) indexes[i] << ((i * 2) & 63);
        }
        return longs;
    }

    @Test
    void countsEachStateAndSkipsAir() {
        SchematicRegion a = new SchematicRegion("A", 0, 0, 0, 3, 2, 1,
                List.of("minecraft:air", "minecraft:oak_stairs[facing=east]", "minecraft:oak_stairs[facing=north]"),
                pack(0, 1, 2, 1, 0, 2));
        SchematicRegion b = new SchematicRegion("B", 5, 0, 0, 2, 1, 1,
                List.of("minecraft:stone", "minecraft:oak_stairs[facing=east]"),
                pack(0, 1));
        List<Materials.Line> lines = Materials.of(new Schematic("Test", List.of(a, b)));
        assertEquals(List.of(
                new Materials.Line("minecraft:oak_stairs[facing=east]", 3),
                new Materials.Line("minecraft:oak_stairs[facing=north]", 2),
                new Materials.Line("minecraft:stone", 1)), lines);
    }
}
