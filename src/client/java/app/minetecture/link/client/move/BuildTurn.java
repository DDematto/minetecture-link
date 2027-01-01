package app.minetecture.link.client.move;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.ghost.ShownBuilds.Placed;
import app.minetecture.link.schematic.Schematic;
import app.minetecture.link.schematic.SchematicRegion;
import app.minetecture.link.schematic.Turned;
import net.minecraft.client.Minecraft;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * Turns placed builds by quarter turns, around the block in their middle, so four turns
 * bring a build back to where it was. The turned copy is made in the background, as a big
 * build takes a moment. Game thread only.
 */
public final class BuildTurn {

    /** The turns each build is on its way to, so pressing the key twice quickly turns it twice. */
    private static final Map<String, Integer> GOING = new HashMap<>();

    private BuildTurn() {
    }

    /** Turns a placed build by some quarter turns: 1 to the right, -1 to the left. */
    public static void by(String id, int quarters) {
        Placed placed = ShownBuilds.get(id).orElse(null);
        if (placed == null) return;
        Integer going = GOING.get(id);
        GOING.put(id, ((going == null ? placed.turns() : going) + quarters) & 3);
        if (going == null) make(id);
    }

    /** Forgets a turn that isn't done yet. */
    static void cancel(String id) {
        if (GOING.containsKey(id)) ShownBuilds.get(id).ifPresent(p -> GOING.put(id, p.turns()));
    }

    private static void make(String id) {
        Placed placed = ShownBuilds.get(id).orElse(null);
        if (placed == null) {
            GOING.remove(id);
            return;
        }
        Schematic source = placed.turned().source();
        turned(source, () -> GOING.getOrDefault(id, 0), turned -> {
            Placed now = ShownBuilds.get(id).orElse(null);
            if (turned != null && now != null && now.turned().source() != source) {
                make(id); // The website sent a newer version meanwhile.
                return;
            }
            GOING.remove(id);
            if (turned == null || now == null || turned.turns() == now.turns()) return;
            int[] middle = middleOf(source);
            int x = now.build().pinX() + turnedX(now.turns(), middle) - turnedX(turned.turns(), middle);
            int z = now.build().pinZ() + turnedZ(now.turns(), middle) - turnedZ(turned.turns(), middle);
            ShownBuilds.turnTo(id, turned, x, now.build().pinY(), z);
        });
    }

    /**
     * Turns a build in the background and hands it over on the game thread, turned as
     * {@code turns} says by then. A build that isn't turned comes back at once; null when it failed.
     */
    public static void turned(Schematic source, IntSupplier turns, Consumer<Turned> done) {
        int t = turns.getAsInt();
        if (t == 0) {
            done.accept(Turned.of(source, 0));
            return;
        }
        CompletableFuture.supplyAsync(() -> Turned.of(source, t)).whenComplete((turned, error) -> Minecraft.getInstance().execute(() -> {
            if (error != null) {
                MinetectureLink.LOGGER.warn("Couldn't turn a build", error);
                done.accept(null);
            } else if (turns.getAsInt() != t) {
                turned(source, turns, done);
            } else {
                done.accept(turned);
            }
        }));
    }

    /** The block in the middle of a build, counted from its corner: x and z. */
    private static int[] middleOf(Schematic build) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (SchematicRegion r : build.regions()) {
            int x = r.x() + Math.min(0, r.sizeX() + 1), z = r.z() + Math.min(0, r.sizeZ() + 1);
            minX = Math.min(minX, x);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x + Math.abs(r.sizeX()) - 1);
            maxZ = Math.max(maxZ, z + Math.abs(r.sizeZ()) - 1);
        }
        return minX > maxX ? new int[2] : new int[] {Math.floorDiv(minX + maxX, 2), Math.floorDiv(minZ + maxZ, 2)};
    }

    private static int turnedX(int turns, int[] at) {
        return (int) Turned.x(turns, at[0], at[1]);
    }

    private static int turnedZ(int turns, int[] at) {
        return (int) Turned.z(turns, at[0], at[1]);
    }
}
