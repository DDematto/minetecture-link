package app.minetecture.link.schematic;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * How many of each block type a build uses, for the material list.
 *
 * <p>Counts each block state on its own line, so the game can tell which item it
 * needs: a door's top half needs no item, a double slab needs two. Air isn't counted.
 */
public final class Materials {

    /** One line of the list. {@code block} is a block state such as {@code minecraft:oak_stairs[facing=east]}. */
    public record Line(String block, long count) {
    }

    private Materials() {
    }

    /** Every block type in the build, most used first. Reads every block, so call it off the game thread. */
    public static List<Line> of(Schematic schematic) {
        Map<String, Long> totals = new HashMap<>();
        for (SchematicRegion region : schematic.regions()) {
            long[] perIndex = new long[region.palette().size()];
            int sx = Math.abs(region.sizeX()), sy = Math.abs(region.sizeY()), sz = Math.abs(region.sizeZ());
            for (int y = 0; y < sy; y++) {
                for (int z = 0; z < sz; z++) {
                    for (int x = 0; x < sx; x++) {
                        int index = region.paletteIndexAt(x, y, z);
                        if (index < perIndex.length) perIndex[index]++; // Past the end: damaged, skip.
                    }
                }
            }
            for (int i = 0; i < perIndex.length; i++) {
                String block = region.palette().get(i);
                if (perIndex[i] == 0 || SchematicRegion.isAir(block)) continue;
                totals.merge(block, perIndex[i], Long::sum);
            }
        }
        List<Line> lines = new ArrayList<>(totals.size());
        totals.forEach((block, count) -> lines.add(new Line(block, count)));
        lines.sort(Comparator.comparingLong(Line::count).reversed().thenComparing(Line::block));
        return lines;
    }
}
