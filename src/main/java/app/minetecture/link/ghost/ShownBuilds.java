package app.minetecture.link.ghost;

import java.util.Optional;

/**
 * Which build is shown right now.
 *
 * <p>For now there is at most one, set by {@code /mt pin} and kept only in
 * memory. Later this becomes the list from the Your builds menu, saved per world.
 *
 * <p>Only touch this from the game's main thread.
 */
public final class ShownBuilds {

    private static ShownBuild current;

    private ShownBuilds() {
        // Static holder only.
    }

    /** The shown build, if there is one. */
    public static Optional<ShownBuild> current() {
        return Optional.ofNullable(current);
    }

    /** Shows this build, replacing any other. */
    public static void show(ShownBuild build) {
        current = build;
        GhostView.reset();
    }

    /** Moves the shown build to a new corner, keeping what is hidden and the layer settings. */
    public static void moveTo(int x, int y, int z) {
        if (current != null) current = new ShownBuild(current.schematic(), x, y, z);
    }

    /** Hides the shown build. */
    public static void clear() {
        current = null;
    }
}
