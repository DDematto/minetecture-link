package app.minetecture.link.schematic;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class TurnedTest {

    @BeforeAll
    static void start() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** Two regions of random blocks, one with negative sizes, as Litematica can save them. */
    private static Schematic build() {
        List<String> palette = List.of("minecraft:air", "minecraft:stone", "minecraft:oak_log[axis=x]",
                "minecraft:oak_stairs[facing=east,half=top,shape=inner_left,waterlogged=false]", "somemod:machine[facing=east]");
        return new Schematic("Test", List.of(region("A", 2, -1, 5, 7, 3, 4, palette), region("B", -3, 4, 1, -5, 2, -6, palette)));
    }

    private static SchematicRegion region(String name, int x, int y, int z, int sx, int sy, int sz, List<String> palette) {
        Random random = new Random(name.hashCode());
        int[] blocks = new int[Math.abs(sx * sy * sz)];
        for (int i = 0; i < blocks.length; i++) blocks[i] = random.nextInt(palette.size());
        return new SchematicRegion(name, x, y, z, sx, sy, sz, palette, LitematicaWriter.pack(blocks, palette.size()));
    }

    /** Each region's palette indexes by place, turned by Minecraft's own rule for structures. */
    private static Map<BlockPos, Integer> cells(Schematic build, int turns) {
        Map<BlockPos, Integer> cells = new HashMap<>();
        for (SchematicRegion r : build.regions()) {
            for (int y = 0; y < Math.abs(r.sizeY()); y++) for (int z = 0; z < Math.abs(r.sizeZ()); z++) for (int x = 0; x < Math.abs(r.sizeX()); x++) {
                BlockPos at = new BlockPos(r.x() + Math.min(0, r.sizeX() + 1) + x, r.y() + Math.min(0, r.sizeY() + 1) + y, r.z() + Math.min(0, r.sizeZ() + 1) + z);
                cells.put(StructureTemplate.transform(at, Mirror.NONE, Turned.rotation(turns), BlockPos.ZERO), r.paletteIndexAt(x, y, z));
            }
        }
        return cells;
    }

    @Test
    void everyBlockGoesWhereMinecraftPutsIt() {
        Schematic build = build();
        for (int turns = 0; turns < 4; turns++) assertEquals(cells(build, turns), cells(Turned.of(build, turns).shown(), 0));
    }

    @Test
    void blocksTurnTooAndUnknownOnesStay() {
        assertEquals(List.of("minecraft:air", "minecraft:stone", "minecraft:oak_log[axis=z]",
                        "minecraft:oak_stairs[facing=south,half=top,shape=inner_left,waterlogged=false]", "somemod:machine[facing=east]"),
                Turned.of(build(), 1).shown().regions().getFirst().palette());
    }

    @Test
    void theBuildItselfIsNeverChanged() {
        Schematic build = build();
        assertSame(build, Turned.of(build, 4).shown());
        assertSame(build, Turned.of(build, 3).source());
        assertEquals(cells(build(), 0), cells(build, 0));
    }
}
