package app.minetecture.link.ghost;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * What part of the pinned build to show: everything, one layer, or the layers
 * below or above it, along X, Y or Z; and which regions and block types are hidden.
 *
 * <p>Only touch this from the game's main thread. Every change adds one to
 * {@link #version()}, so the renderer knows to compare again straight away.
 */
public final class GhostView {

    /** Which layers show. */
    public enum LayerMode {
        ALL, ONLY, BELOW, ABOVE;

        LayerMode next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    /** The direction layers are counted in. Y is floors; X and Z are slices. */
    public enum Axis {
        X, Y, Z;

        Axis next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }

    private static boolean visible = true;
    private static LayerMode mode = LayerMode.ALL;
    private static Axis axis = Axis.Y;
    /** The chosen layer, as a world coordinate along {@link #axis}. */
    private static int layer;
    private static final Set<String> hiddenRegions = new HashSet<>();
    private static final Set<String> hiddenBlocks = new HashSet<>();
    private static int version;

    private GhostView() {
    }

    public static int version() {
        return version;
    }

    public static boolean visible() {
        return visible;
    }

    public static LayerMode mode() {
        return mode;
    }

    public static Axis axis() {
        return axis;
    }

    public static int layer() {
        return layer;
    }

    public static void toggleVisible() {
        visible = !visible;
        version++;
    }

    public static void setVisible(boolean value) {
        if (visible != value) {
            visible = value;
            version++;
        }
    }

    /** Next layer mode. Leaving ALL starts at {@code start}, usually where the player stands. */
    public static void nextMode(int start) {
        if (mode == LayerMode.ALL) layer = start;
        mode = mode.next();
        version++;
    }

    /** Next axis. The layer moves to {@code start} along the new axis. */
    public static void nextAxis(int startOnNewAxis) {
        axis = axis.next();
        layer = startOnNewAxis;
        version++;
    }

    /**
     * Moves the layer by {@code steps}. In ALL mode this first switches to ONLY,
     * at {@code start}, so Page Up and Page Down work without picking a mode.
     */
    public static void moveLayer(int steps, int start) {
        if (mode == LayerMode.ALL) return; // Leaving All is chosen in the settings, not by a key.
        layer += steps;
        version++;
    }

    /** Shows one layer, at a world coordinate along the axis. Leaving ALL picks ONLY. */
    public static void setLayer(int value) {
        if (mode == LayerMode.ALL) mode = LayerMode.ONLY;
        if (layer != value) layer = value;
        version++;
    }

    public static void showAllLayers() {
        if (mode != LayerMode.ALL) {
            mode = LayerMode.ALL;
            version++;
        }
    }

    /**
     * The smallest and largest coordinate along {@code axis} that the layer settings
     * show, within {@code from} to {@code to}. Empty when from > to in the answer.
     */
    public static int[] layerRange(Axis along, int from, int to) {
        if (mode == LayerMode.ALL || along != axis) return new int[] {from, to};
        return switch (mode) {
            case ALL -> new int[] {from, to};
            case ONLY -> new int[] {Math.max(from, layer), Math.min(to, layer)};
            case BELOW -> new int[] {from, Math.min(to, layer)};
            case ABOVE -> new int[] {Math.max(from, layer), to};
        };
    }

    /** Keeps the layer inside the build: from and to are its lowest and highest coordinate on the axis. */
    public static void clampLayer(int from, int to) {
        int clamped = Math.max(from, Math.min(to, layer));
        if (clamped != layer) {
            layer = clamped;
            version++;
        }
    }

    /** True when the layer settings show the block at this world position. */
    public static boolean showsLayer(int x, int y, int z) {
        if (mode == LayerMode.ALL) return true;
        int at = switch (axis) {
            case X -> x;
            case Y -> y;
            case Z -> z;
        };
        return switch (mode) {
            case ALL -> true;
            case ONLY -> at == layer;
            case BELOW -> at <= layer;
            case ABOVE -> at >= layer;
        };
    }

    public static boolean regionHidden(String name) {
        return hiddenRegions.contains(name);
    }

    public static void toggleRegion(String name) {
        if (!hiddenRegions.remove(name)) hiddenRegions.add(name);
        version++;
    }

    /** True when this block type is hidden. Takes an id with or without states. */
    public static boolean blockHidden(String block) {
        return !hiddenBlocks.isEmpty() && hiddenBlocks.contains(blockId(block));
    }

    public static void toggleBlock(String block) {
        String id = blockId(block);
        if (!hiddenBlocks.remove(id)) hiddenBlocks.add(id);
        version++;
    }

    /** Shows every region and block type again, and all layers. A new pin calls this. */
    public static void reset() {
        hiddenRegions.clear();
        hiddenBlocks.clear();
        mode = LayerMode.ALL;
        axis = Axis.Y;
        layer = 0;
        visible = true;
        version++;
    }

    /** {@code minecraft:oak_stairs[facing=east]} becomes {@code minecraft:oak_stairs}. */
    public static String blockId(String block) {
        int bracket = block.indexOf('[');
        String id = (bracket < 0 ? block : block.substring(0, bracket)).toLowerCase(Locale.ROOT);
        return id.indexOf(':') < 0 ? "minecraft:" + id : id;
    }

    /** A short description for the action bar, such as "Layer Y 64 and below". */
    public static String describe() {
        if (!visible) return "Ghosts hidden";
        return switch (mode) {
            case ALL -> "All layers";
            case ONLY -> "Layer " + axis + " " + layer + " only";
            case BELOW -> "Layer " + axis + " " + layer + " and below";
            case ABOVE -> "Layer " + axis + " " + layer + " and above";
        };
    }
}
