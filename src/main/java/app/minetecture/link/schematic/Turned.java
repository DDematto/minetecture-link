package app.minetecture.link.schematic;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Rotation;

import java.util.ArrayList;
import java.util.List;

/**
 * A build turned to the right by quarter turns, seen from above, around its own corner (0, 0, 0).
 *
 * <p>The build itself never changes: {@link #shown} is a turned copy to draw, place and compare,
 * and {@link #source} is what the file and the website have.
 *
 * @param source the build as it was read
 * @param turns  0 to 3 quarter turns
 * @param shown  the turned copy, or {@code source} itself when it isn't turned
 */
public record Turned(Schematic source, int turns, Schematic shown) {

    /** Turns a build. Copies every block of it, so a big one doesn't belong on the game thread. */
    public static Turned of(Schematic source, int turns) {
        int t = turns & 3;
        if (t == 0) return new Turned(source, 0, source);
        List<SchematicRegion> regions = new ArrayList<>();
        for (SchematicRegion r : source.regions()) regions.add(turn(r, t));
        return new Turned(source, t, new Schematic(source.name(), regions));
    }

    /** Where x ends up after the turns, for a place counted from the build's corner. */
    public static double x(int turns, double x, double z) {
        return switch (turns & 3) {
            case 1 -> -z;
            case 2 -> -x;
            case 3 -> z;
            default -> x;
        };
    }

    /** Where z ends up after the turns. */
    public static double z(int turns, double x, double z) {
        return switch (turns & 3) {
            case 1 -> x;
            case 2 -> -z;
            case 3 -> -x;
            default -> z;
        };
    }

    /** The turns as Minecraft names them, for turning a block the same way. */
    public static Rotation rotation(int turns) {
        return switch (turns & 3) {
            case 1 -> Rotation.CLOCKWISE_90;
            case 2 -> Rotation.CLOCKWISE_180;
            case 3 -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
    }

    private static SchematicRegion turn(SchematicRegion r, int t) {
        int sx = Math.abs(r.sizeX()), sy = Math.abs(r.sizeY()), sz = Math.abs(r.sizeZ());
        int lowX = r.x() + Math.min(0, r.sizeX() + 1), lowY = r.y() + Math.min(0, r.sizeY() + 1), lowZ = r.z() + Math.min(0, r.sizeZ() + 1);
        int highX = lowX + sx - 1, highZ = lowZ + sz - 1;
        int x = (int) Math.min(x(t, lowX, lowZ), x(t, highX, highZ));
        int z = (int) Math.min(z(t, lowX, lowZ), z(t, highX, highZ));
        int width = t == 2 ? sx : sz, depth = t == 2 ? sz : sx;

        // The palette keeps its order, so a block has the same index in both.
        List<String> palette = new ArrayList<>(r.palette().size());
        for (String state : r.palette()) palette.add(turn(state, t));
        long[] states = new long[r.blockStates().length];
        int bits = r.bitsPerBlock();
        for (int y = 0; y < sy; y++) {
            for (int oldZ = 0; oldZ < sz; oldZ++) {
                if (r.isFirstEntry(0, y, oldZ, sx)) continue; // All zeros already.
                for (int oldX = 0; oldX < sx; oldX++) {
                    long value = r.paletteIndexAt(oldX, y, oldZ);
                    if (value == 0) continue;
                    int newX = t == 1 ? sz - 1 - oldZ : t == 2 ? sx - 1 - oldX : oldZ;
                    int newZ = t == 1 ? oldX : t == 2 ? sz - 1 - oldZ : sx - 1 - oldX;
                    long at = (((long) y * depth + newZ) * width + newX) * bits;
                    int first = (int) (at >>> 6), offset = (int) (at & 63);
                    states[first] |= value << offset;
                    if (offset + bits > 64) states[first + 1] |= value >>> (64 - offset);
                }
            }
        }
        return new SchematicRegion(r.name(), x, lowY, z, width, sy, depth, List.copyOf(palette), states);
    }

    private static String turn(String state, int t) {
        try {
            return BlockStateParser.serialize(BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, state, false)
                    .blockState().rotate(rotation(t)));
        } catch (CommandSyntaxException e) {
            return state; // A block this game doesn't know stays as it is.
        }
    }
}
