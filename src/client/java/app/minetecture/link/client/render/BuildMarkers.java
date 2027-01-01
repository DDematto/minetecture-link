package app.minetecture.link.client.render;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.api.MinetectureApi;
import app.minetecture.link.api.MinetectureApi.Marker;
import app.minetecture.link.api.MinetectureApi.Markers;
import app.minetecture.link.auth.TokenStore;
import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.Turned;
import app.minetecture.link.settings.Settings;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * The website's markers on placed builds: the outline of each named place, and its
 * name floating over it. Asked for only when the site says a build's markers changed.
 * Drawn with Minecraft's own debug shapes, which it collects each tick. Game thread only.
 */
public final class BuildMarkers {

    /** The website's marker colors, in the order markers were made. */
    private static final int[] COLORS = {0xFFF6B93B, 0xFF4AA3F0, 0xFFF26B4F, 0xFFB583F2,
            0xFF5BD67A, 0xFFF2D04A, 0xFF3FD8E8, 0xFFFF7EB6};
    /** Markers further away than this aren't drawn. */
    private static final double REACH = 192;
    /** Most lines drawn at once, so a build full of long outlines can't slow the game. */
    private static final int MAX_LINES = 3000;
    private static final float WIDTH = 2.5f;

    private static final Map<String, Markers> HAVE = new HashMap<>();
    private static final Set<String> BUSY = new HashSet<>();
    /** The state that last failed to load for a build, so it isn't asked for over and over. */
    private static final Map<String, String> FAILED = new HashMap<>();
    private static int lines;

    private BuildMarkers() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(BuildMarkers::draw);
    }

    /** Fetches a placed build's markers when the site has them in another state than here. */
    public static void sync(String id, String rev) {
        if (rev == null || !Settings.showMarkers() || !shown(id)) return;
        if (rev.equals("0")) {
            HAVE.remove(id);
            return;
        }
        Markers had = HAVE.get(id);
        if ((had != null && rev.equals(had.rev())) || rev.equals(FAILED.get(id)) || !BUSY.add(id)) return;
        CompletableFuture.completedFuture(null)
                .thenCompose(ignored -> TokenStore.accessToken())
                .thenCompose(token -> token.map(t -> MinetectureApi.markers(t, id))
                        .orElseGet(() -> CompletableFuture.failedFuture(new MinetectureApi.SignedOutException())))
                .whenComplete((got, error) -> Minecraft.getInstance().execute(() -> {
                    BUSY.remove(id);
                    if (error != null) {
                        MinetectureLink.LOGGER.debug("Couldn't read markers", error);
                        FAILED.put(id, rev);
                    } else if (TokenStore.isLinked()) {
                        HAVE.put(id, got);
                    }
                }));
    }

    /** Forgets every marker, when the player unlinks. */
    public static void forget() {
        HAVE.clear();
        FAILED.clear();
    }

    /** Tries builds again whose markers couldn't be read. */
    public static void retryFailed() {
        FAILED.clear();
    }

    private static boolean shown(String id) {
        for (ShownBuilds.Placed p : ShownBuilds.placed()) if (id.equals(p.siteId()) && p.on()) return true;
        return false;
    }

    private static void draw(Minecraft client) {
        if (HAVE.isEmpty() || client.level == null || client.player == null
                || !Settings.showMarkers() || !GhostView.visible()) return;
        Vec3 eye = client.player.getEyePosition();
        lines = 0;
        for (ShownBuilds.Placed p : ShownBuilds.placed()) {
            Markers markers = p.on() && p.siteId() != null ? HAVE.get(p.siteId()) : null;
            if (markers == null) continue;
            for (int i = 0; i < markers.list().size() && lines < MAX_LINES; i++) {
                draw(markers.list().get(i), p.build(), p.turns(), COLORS[i % COLORS.length], eye);
            }
        }
    }

    private static void draw(Marker marker, ShownBuild build, int turns, int color, Vec3 eye) {
        int[] b = marker.box();
        if (b == null) return; // About the whole build: nowhere to point at.
        Vec3 low = at(b[0], b[2], build, turns, build.pinY() + b[1]), high = at(b[3], b[5], build, turns, build.pinY() + b[4] + 1);
        AABB box = new AABB(Math.min(low.x, high.x) - 0.5, low.y, Math.min(low.z, high.z) - 0.5,
                Math.max(low.x, high.x) + 0.5, high.y, Math.max(low.z, high.z) + 0.5)
                .inflate(0.03); // Just outside the blocks, so lines don't sink into them.
        if (box.distanceToSqr(eye) > REACH * REACH) return;
        Vec3 label = new Vec3((box.minX + box.maxX) / 2, box.maxY, (box.minZ + box.maxZ) / 2);
        if (marker.points().size() < 2) {
            Gizmos.cuboid(box, GizmoStyle.stroke(color, WIDTH));
            lines += 12;
        } else if (marker.width() > 0) {
            label = path(marker, build, turns, box.maxY, color);
        } else {
            outline(marker, build, turns, box.minY, box.maxY, color);
        }
        // Bigger with distance, so a name stays readable from across the build.
        Vec3 at = label.add(0, 0.7, 0);
        float scale = (float) Math.max(0.35, Math.min(3, at.distanceTo(eye) * 0.022));
        Gizmos.billboardText(marker.name(), at, TextGizmo.Style.forColorAndCentered(color).withScale(scale)).setAlwaysOnTop();
    }

    /** Both edges of a path, on top of it. Answers the middle of the path, for its name. */
    private static Vec3 path(Marker marker, ShownBuild build, int turns, double y, int color) {
        List<int[]> points = marker.points();
        double half = marker.width() / 2.0;
        Vec3 middle = at(points.get(0), build, turns, y);
        for (int i = 1; i < points.size(); i++) {
            Vec3 a = at(points.get(i - 1), build, turns, y), b = at(points.get(i), build, turns, y);
            Vec3 along = b.subtract(a);
            if (along.lengthSqr() < 1e-6) continue;
            along = along.normalize().scale(half);
            Vec3 side = new Vec3(-along.z, 0, along.x);
            // Each piece as its own rectangle, half a width longer at both ends, as the site fills it.
            Vec3 from = a.subtract(along), to = b.add(along);
            line(from.add(side), to.add(side), color);
            line(from.subtract(side), to.subtract(side), color);
            line(from.add(side), from.subtract(side), color);
            line(to.add(side), to.subtract(side), color);
            if (i == (points.size() + 1) / 2) middle = a.add(b).scale(0.5);
        }
        return middle;
    }

    /** A closed outline at the marker's floor and top, with a post at each corner. */
    private static void outline(Marker marker, ShownBuild build, int turns, double floor, double top, int color) {
        List<int[]> points = marker.points();
        for (int i = 0; i < points.size(); i++) {
            int[] a = points.get(i), b = points.get((i + 1) % points.size());
            line(at(a, build, turns, floor), at(b, build, turns, floor), color);
            line(at(a, build, turns, top), at(b, build, turns, top), color);
            line(at(a, build, turns, floor), at(a, build, turns, top), color);
        }
    }

    private static Vec3 at(int[] point, ShownBuild build, int turns, double y) {
        return at(point[0], point[1], build, turns, y);
    }

    /** The middle of the block at x, z of the build, turned as the build is. */
    private static Vec3 at(int x, int z, ShownBuild build, int turns, double y) {
        return new Vec3(build.pinX() + Turned.x(turns, x, z) + 0.5, y, build.pinZ() + Turned.z(turns, x, z) + 0.5);
    }

    private static void line(Vec3 a, Vec3 b, int color) {
        Gizmos.line(a, b, color, WIDTH);
        lines++;
    }
}
