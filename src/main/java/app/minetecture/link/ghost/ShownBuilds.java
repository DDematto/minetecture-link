package app.minetecture.link.ghost;

import app.minetecture.link.schematic.Schematic;
import app.minetecture.link.schematic.SchematicRegion;
import app.minetecture.link.schematic.Turned;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * The builds placed in the current world, each shown or hidden on its own.
 *
 * <p>{@link #current()} is everything shown, as one build: one placed build as it
 * is, or several joined into one schematic whose regions sit where each build's
 * do. The renderer, easy place and the layer keys work on that, so they handle any
 * number of builds the same way. Nothing is copied: the joined regions share
 * their blocks with the builds they come from.
 *
 * <p>Only touch this from the game's main thread.
 */
public final class ShownBuilds {

    /** Most builds placed in one world at once. */
    public static final int MAX_PLACED = 64;

    /**
     * One build placed in the world.
     *
     * @param id      a name for it that stays the same while it's placed
     * @param build   its blocks and corner, turned the way it stands in the world
     * @param turned  the same blocks, with the build as the file or the website has it
     * @param on      whether its ghosts show
     * @param file    the .litematic it was read from, or null
     * @param siteId  its id on the website, or null for a local file
     */
    public record Placed(String id, ShownBuild build, Turned turned, boolean on, String file, String siteId) {
        /** Quarter turns to the right, 0 to 3. */
        public int turns() {
            return turned.turns();
        }

        public String name() {
            return build.schematic().name();
        }
    }

    private static final List<Placed> placed = new ArrayList<>();
    private static ShownBuild current;
    private static int version;
    private static int nextId;

    private ShownBuilds() {
    }

    /** Everything shown, as one build, if anything is. */
    public static Optional<ShownBuild> current() {
        return Optional.ofNullable(current);
    }

    /** The placed builds, newest first. */
    public static List<Placed> placed() {
        return List.copyOf(placed);
    }

    public static Optional<Placed> get(String id) {
        return placed.stream().filter(p -> p.id().equals(id)).findFirst();
    }

    /** Goes up by one on every change. */
    public static int version() {
        return version;
    }

    /** True while this exact build is placed and shown. */
    public static boolean shows(ShownBuild build) {
        return placed.stream().anyMatch(p -> p.on() && p.build() == build);
    }

    /**
     * Places a build, shown, and returns its id. The same file or site build
     * placed again replaces the old one, so a build is in a world once.
     */
    public static String place(ShownBuild build, String file, String siteId) {
        return place(Turned.of(build.schematic(), 0), build.pinX(), build.pinY(), build.pinZ(), file, siteId);
    }

    /** The same for a build that may be turned. */
    public static String place(Turned turned, int x, int y, int z, String file, String siteId) {
        placed.removeIf(p -> (siteId != null && siteId.equals(p.siteId())) || (siteId == null && file != null && file.equals(p.file())));
        while (placed.size() >= MAX_PLACED) placed.removeLast();
        String id = "b" + (++nextId);
        if (placed.isEmpty()) GhostView.reset();
        placed.addFirst(new Placed(id, new ShownBuild(turned.shown(), x, y, z), turned, true, file, siteId));
        changed();
        return id;
    }

    /**
     * A newer version of a placed site build at the given corner, keeping its id,
     * whether it is shown, and the layer and hidden settings. Places it when it
     * isn't in the world yet.
     */
    public static String update(Turned turned, int x, int y, int z, String file, String siteId) {
        for (Placed p : placed) {
            if (siteId != null && siteId.equals(p.siteId())) {
                replace(p.id(), old -> new Placed(old.id(), new ShownBuild(turned.shown(), x, y, z), turned, old.on(), file, old.siteId()));
                return p.id();
            }
        }
        return place(turned, x, y, z, file, siteId);
    }

    /** Places a build read some other way (a command), as the only one. */
    public static void show(ShownBuild build) {
        placed.clear();
        place(build, null, null);
    }

    public static void setOn(String id, boolean on) {
        replace(id, p -> new Placed(p.id(), p.build(), p.turned(), on, p.file(), p.siteId()));
    }

    /** Moves a build to a new corner, keeping what is hidden and the layer settings. */
    public static void moveTo(String id, int x, int y, int z) {
        replace(id, p -> new Placed(p.id(), new ShownBuild(p.build().schematic(), x, y, z), p.turned(), p.on(), p.file(), p.siteId()));
    }

    /** Shows a build turned another way, with its corner at x, y, z. */
    public static void turnTo(String id, Turned turned, int x, int y, int z) {
        replace(id, p -> new Placed(p.id(), new ShownBuild(turned.shown(), x, y, z), turned, p.on(), p.file(), p.siteId()));
    }

    public static void remove(String id) {
        if (placed.removeIf(p -> p.id().equals(id))) changed();
    }

    /** Takes every build out, for example when leaving a world. */
    public static void clear() {
        if (placed.isEmpty() && current == null) return;
        placed.clear();
        changed();
    }

    private static void replace(String id, UnaryOperator<Placed> change) {
        for (int i = 0; i < placed.size(); i++) {
            if (placed.get(i).id().equals(id)) {
                placed.set(i, change.apply(placed.get(i)));
                changed();
                return;
            }
        }
    }

    private static void changed() {
        version++;
        List<Placed> on = placed.stream().filter(Placed::on).toList();
        if (on.isEmpty()) {
            current = null;
        } else if (on.size() == 1) {
            current = on.getFirst().build();
        } else {
            // Joined, measured from the first build's corner.
            ShownBuild base = on.getFirst().build();
            List<SchematicRegion> regions = new ArrayList<>();
            for (Placed p : on) {
                ShownBuild b = p.build();
                int dx = b.pinX() - base.pinX(), dy = b.pinY() - base.pinY(), dz = b.pinZ() - base.pinZ();
                for (SchematicRegion r : b.schematic().regions()) {
                    regions.add(new SchematicRegion(p.id() + "/" + r.name(), r.x() + dx, r.y() + dy, r.z() + dz,
                            r.sizeX(), r.sizeY(), r.sizeZ(), r.palette(), r.blockStates()));
                }
            }
            current = new ShownBuild(new Schematic("Shown builds", regions), base.pinX(), base.pinY(), base.pinZ());
        }
    }
}
