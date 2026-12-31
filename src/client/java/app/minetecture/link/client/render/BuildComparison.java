package app.minetecture.link.client.render;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.client.render.GhostRenderer.GhostBox;
import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.schematic.SchematicRegion;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Compares a pinned build with the world once, and lists the ghosts to draw.
 *
 * <p>A big build has over a million blocks, too many to compare in one frame. So this
 * works from the bottom layer up, a little per frame: call {@link #run} every frame until
 * it returns true, then read {@link #boxes}.
 */
final class BuildComparison {

    // Ghost colors, as AARRGGBB. They are solid here: the opacity slider makes them see-through.
    static final int PLACE_COLOR = 0xFF80C8FF;       // blue: nothing here yet
    static final int REPLACE_COLOR = 0xFFB060FF;     // purple: a different block is here
    static final int WRONG_STATE_COLOR = 0xFFFFA040; // orange: right block, wrong state
    static final int REMOVE_COLOR = 0xFFFF4040;      // red: should be empty

    /** Used instead of a color when the world is already right, so nothing is drawn. */
    private static final int NO_GHOST = 0;

    /** Most boxes we draw at once, so a huge build can't freeze the game. */
    private static final int MAX_BOXES = 200_000;

    private final ShownBuild shown;
    private final List<BlockState[]> palettes;
    private final ClientLevel level;
    private final BlockPos player;
    private final int range;

    /** The ghosts found so far. */
    private final List<GhostBox> boxes = new ArrayList<>();
    private boolean done;

    // The region being compared. The from and to values are the part of it near the
    // player, counted from the region's lowest corner.
    private int nextRegion;
    private SchematicRegion region;
    private BlockState[] palette;
    /** Palette entries whose block type is hidden in {@link GhostView}. */
    private boolean[] hidden;
    private int cornerX, cornerY, cornerZ;
    private int fromX, fromZ, toX, toZ;
    private int y, toY;

    // Ghost colors of three layers: the one being turned into boxes, and its neighbors.
    // Each has an empty edge one block wide, so looking past the side is always safe.
    private int rowLength;
    private int[] below, here, above;

    /**
     * @param palettes the build's palettes, from {@link #palettesOf}
     * @param player   where the player is; only blocks near here are compared
     */
    BuildComparison(ShownBuild shown, List<BlockState[]> palettes, ClientLevel level, BlockPos player) {
        this.shown = shown;
        this.palettes = palettes;
        this.level = level;
        this.player = player;
        this.range = app.minetecture.link.settings.Settings.detailRange();
    }

    /**
     * Turns every region's palette from text into Minecraft's own block states. Slow, so
     * only do it once per pin.
     *
     * <p>Block states can be compared with ==. Text can't: a file may list the same
     * properties in another order, which would make a correct block look wrong.
     */
    static List<BlockState[]> palettesOf(ShownBuild shown) {
        List<BlockState[]> palettes = new ArrayList<>();
        for (SchematicRegion region : shown.schematic().regions()) {
            BlockState[] states = new BlockState[region.palette().size()];
            for (int i = 0; i < states.length; i++) {
                String text = region.palette().get(i);
                try {
                    states[i] = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, text, false).blockState();
                } catch (CommandSyntaxException e) {
                    // This game doesn't know the block, for example one from another mod.
                    // It stays null, which colorFor() handles.
                    MinetectureLink.LOGGER.warn("Unknown block in {}: {}", shown.schematic().name(), text);
                }
            }
            palettes.add(states);
        }
        return palettes;
    }

    /**
     * Compares layers until the time is up or everything is done.
     *
     * @param maxNanos how long to work, in nanoseconds; the last layer may go slightly over
     * @return true when the whole build has been compared
     */
    boolean run(long maxNanos) {
        long start = System.nanoTime();
        while (!done && System.nanoTime() - start < maxNanos) {
            if (region != null && y <= toY) {
                finishLayer();
            } else if (nextRegion < palettes.size()) {
                startRegion(nextRegion++);
            } else {
                done = true;
            }
        }
        return done;
    }

    /** The detail range this comparison used, in blocks. */
    int range() {
        return range;
    }

    /** Where the player was when this comparison started. */
    BlockPos player() {
        return player;
    }

    /** The ghosts to draw. Only complete once {@link #run} has returned true. */
    List<GhostBox> boxes() {
        return boxes;
    }

    /** Works out which part of a region is near the player, and compares its lowest layer. */
    private void startRegion(int index) {
        region = shown.schematic().regions().get(index);
        palette = palettes.get(index);
        if (GhostView.regionHidden(region.name())) {
            region = null; // run() moves on to the next region.
            return;
        }
        hidden = new boolean[palette.length];
        for (int i = 0; i < hidden.length; i++) {
            hidden[i] = GhostView.blockHidden(region.palette().get(i));
        }

        // World position of the region's lowest corner. A negative size means the region
        // grows toward minus from its position, so its lowest corner is further back.
        cornerX = shown.pinX() + region.x() + Math.min(0, region.sizeX() + 1);
        cornerY = shown.pinY() + region.y() + Math.min(0, region.sizeY() + 1);
        cornerZ = shown.pinZ() + region.z() + Math.min(0, region.sizeZ() + 1);

        // The near tiles around the player, the same ones the far view leaves out.
        int px = player.getX() - shown.pinX(), py = player.getY() - shown.pinY(), pz = player.getZ() - shown.pinZ();
        fromX = Math.max(0, shown.pinX() + FarView.nearLow(px, range) - cornerX);
        fromZ = Math.max(0, shown.pinZ() + FarView.nearLow(pz, range) - cornerZ);
        y = Math.max(0, shown.pinY() + FarView.nearLow(py, range) - cornerY);
        toX = Math.min(Math.abs(region.sizeX()) - 1, shown.pinX() + FarView.nearHigh(px, range) - cornerX);
        toZ = Math.min(Math.abs(region.sizeZ()) - 1, shown.pinZ() + FarView.nearHigh(pz, range) - cornerZ);
        toY = Math.min(Math.abs(region.sizeY()) - 1, shown.pinY() + FarView.nearHigh(py, range) - cornerY);

        // Only the layers shown: stepping one layer at a time then costs almost nothing.
        int[] xs = GhostView.layerRange(GhostView.Axis.X, cornerX + fromX, cornerX + toX);
        int[] ys = GhostView.layerRange(GhostView.Axis.Y, cornerY + y, cornerY + toY);
        int[] zs = GhostView.layerRange(GhostView.Axis.Z, cornerZ + fromZ, cornerZ + toZ);
        fromX = xs[0] - cornerX;
        toX = xs[1] - cornerX;
        y = ys[0] - cornerY;
        toY = ys[1] - cornerY;
        fromZ = zs[0] - cornerZ;
        toZ = zs[1] - cornerZ;

        if (fromX > toX || fromZ > toZ || y > toY) {
            region = null; // Too far away: run() moves on to the next region.
            return;
        }

        rowLength = toX - fromX + 3; // + 1 because toX counts too, + 2 for the empty edge
        int layerSize = rowLength * (toZ - fromZ + 3);
        below = new int[layerSize];
        here = new int[layerSize];
        above = new int[layerSize];
        compareLayer(y, above);
    }

    /** Turns layer y into boxes, then moves up one layer. */
    private void finishLayer() {
        // Move the three layers up by one, and reuse the oldest for the new top one.
        int[] oldest = below;
        below = here;
        here = above;
        above = oldest;
        if (y < toY) {
            compareLayer(y + 1, above);
        } else {
            Arrays.fill(above, NO_GHOST);
        }
        addBoxes();
        y++;
    }

    /** Fills colors with the ghost color of every block in one layer. */
    private void compareLayer(int layerY, int[] colors) {
        // One position object, moved along, instead of a new one for every block.
        BlockPos.MutableBlockPos worldPos = new BlockPos.MutableBlockPos();
        for (int z = fromZ; z <= toZ; z++) {
            for (int x = fromX; x <= toX; x++) {
                // An index past the palette's end means a damaged file: treat it as air.
                int index = region.paletteIndexAt(x, layerY, z);
                BlockState wanted = index < palette.length ? palette[index] : Blocks.AIR.defaultBlockState();
                worldPos.set(cornerX + x, cornerY + layerY, cornerZ + z);
                if ((index < hidden.length && hidden[index])
                        || !GhostView.showsLayer(worldPos.getX(), worldPos.getY(), worldPos.getZ())) {
                    colors[indexOf(x, z)] = NO_GHOST;
                    continue;
                }
                colors[indexOf(x, z)] = colorFor(wanted, level.getBlockState(worldPos));
            }
        }
    }

    /** Adds a box for every ghost in the middle layer that has a visible side. */
    private void addBoxes() {
        for (int z = fromZ; z <= toZ; z++) {
            for (int x = fromX; x <= toX; x++) {
                int i = indexOf(x, z);
                int color = here[i];
                if (color == NO_GHOST) {
                    continue;
                }

                // Skip a side only when the ghost next to it has the same color. A side
                // that touches a finished block must stay, or the last few missing blocks
                // inside a wall would never show.
                int faces = 0;
                if (here[i + rowLength] != color) faces |= GhostRenderer.SOUTH;
                if (here[i - rowLength] != color) faces |= GhostRenderer.NORTH;
                if (here[i - 1] != color) faces |= GhostRenderer.WEST;
                if (here[i + 1] != color) faces |= GhostRenderer.EAST;
                if (above[i] != color) faces |= GhostRenderer.UP;
                if (below[i] != color) faces |= GhostRenderer.DOWN;
                if (faces == 0) {
                    continue; // Surrounded by ghosts of the same color.
                }

                // The build's block, for textured ghosts. Red boxes have none: air is wanted there.
                BlockState wanted = null;
                if (color != REMOVE_COLOR) {
                    int index = region.paletteIndexAt(x, y, z);
                    wanted = index < palette.length ? palette[index] : null;
                }
                boxes.add(new GhostBox(cornerX + x, cornerY + y, cornerZ + z, faces, color, wanted));
                if (boxes.size() >= MAX_BOXES) {
                    done = true; // Layers go bottom to top, so this cuts off the top.
                    return;
                }
            }
        }
    }

    /** Where the block at x, z is stored in a layer. The + 1s skip the empty edge. */
    private int indexOf(int x, int z) {
        return (z - fromZ + 1) * rowLength + (x - fromX + 1);
    }

    /**
     * What still needs doing at one spot, as a ghost color.
     *
     * @param wanted the build's block, or null when this game doesn't know it
     * @param actual the block in the world now
     * @return the color, or {@link #NO_GHOST} when the spot is already right
     */
    private static int colorFor(BlockState wanted, BlockState actual) {
        if (wanted == null) {
            // The right block can't be placed in this game, so accept any stand-in.
            return actual.isAir() ? PLACE_COLOR : NO_GHOST;
        }
        if (wanted.isAir()) {
            // Water, lava, grass, flowers and snow don't count as in the way. Without this,
            // dredging a river or clearing a meadow would fill the screen with red.
            return actual.isAir() || actual.canBeReplaced() ? NO_GHOST : REMOVE_COLOR;
        }
        if (actual == wanted) {
            return NO_GHOST;
        }
        if (actual.isAir() || (actual.canBeReplaced() && !actual.is(wanted.getBlock()))) {
            return PLACE_COLOR; // Placing here just replaces the water or grass.
        }
        return actual.is(wanted.getBlock()) ? WRONG_STATE_COLOR : REPLACE_COLOR;
    }
}
