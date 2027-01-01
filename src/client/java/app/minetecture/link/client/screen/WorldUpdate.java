package app.minetecture.link.client.screen;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.api.MinetectureApi;
import app.minetecture.link.auth.TokenStore;
import app.minetecture.link.client.render.BuildComparison;
import app.minetecture.link.client.select.Selection;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.ghost.ShownBuilds.Placed;
import app.minetecture.link.schematic.LitematicaEditor;
import app.minetecture.link.schematic.SchematicRegion;
import app.minetecture.link.schematic.Turned;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Updating a build on the website from the world it is placed in: compares the two a few
 * milliseconds each tick, lets the player pick which differences to send, and saves the
 * result as the build's next version.
 *
 * <p>Nothing on the website is lost by it. Blocks that are only there stay unless the player
 * says otherwise, twice. The site refuses the save when the build changed there since it was
 * compared. The build as it was, with an agent's changes that weren't saved yet, is kept on
 * this computer, so {@link #undo} can put it back. The area is a {@link Selection} around the build, so
 * it grows the same way a new schematic's does. Game thread only.
 */
public final class WorldUpdate {

    private static final long NANOS_PER_TICK = 4_000_000;
    /** Most differences of one kind, so a build in the wrong place can't fill the memory. */
    private static final int MAX_DIFFERENCES = 8_000_000;

    /** What the player can choose to send. */
    enum Kind {
        /** In the world, where the build is empty or doesn't reach yet. */
        ADDED,
        /** Another block, or the same one turned or set another way. */
        CHANGED,
        /** In the build, but empty in the world. */
        MISSING
    }

    /** The placed build being updated, or null. */
    private static String placedId;
    private static final boolean[] SEND = new boolean[Kind.values().length];
    private static Scan scan;
    private static boolean saving;
    private static int version;

    private WorldUpdate() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(WorldUpdate::tick);
    }

    public static boolean active() {
        return placedId != null && Selection.updating();
    }

    /** Goes up when a comparison starts or ends, so the menu lays itself out again. */
    static int version() {
        return version;
    }

    static String placedId() {
        return placedId;
    }

    static boolean saving() {
        return saving;
    }

    /** Starts updating a placed website build, or returns why it can't. */
    static Component start(Placed placed) {
        if (placed.build().schematic().regions().size() != 1) return text("several_parts");
        // A hidden build isn't kept up to date, so show it and catch up.
        if (!placed.on()) ShownBuilds.setOn(placed.id(), true);
        Library.updatePinned();
        placedId = placed.id();
        SEND[Kind.ADDED.ordinal()] = true;
        SEND[Kind.CHANGED.ordinal()] = false;
        SEND[Kind.MISSING.ordinal()] = false;
        BlockPos low = lowOf(placed.build());
        Selection.startAround(low, highOf(placed.build(), low));
        scan = null;
        version++;
        return null;
    }

    /** Compares the area with the world, unless that is already done or going on. */
    static void compare() {
        Placed placed = placedId == null ? null : ShownBuilds.get(placedId).orElse(null);
        ClientLevel level = Minecraft.getInstance().level;
        if (scan != null || !active() || placed == null || level == null || Selection.problem() != null) return;
        scan = new Scan(level, placed, Library.shownVersion(placed.siteId()));
        version++;
    }

    /** Throws the comparison away: the world may change while the menu is closed. */
    static void forgetComparison() {
        if (scan == null) return;
        scan = null;
        version++;
    }

    static boolean compared() {
        return scan != null && scan.done();
    }

    /** How far the comparison is, 0 to 100. */
    static int percent() {
        return scan == null ? 0 : (int) (100L * scan.next / scan.volume);
    }

    static int count(Kind kind) {
        return scan == null ? 0 : scan.cells[kind.ordinal()].size();
    }

    /** Blocks that couldn't be compared, because their chunk isn't loaded. */
    static long unloaded() {
        return scan == null ? 0 : scan.unloaded;
    }

    static boolean sends(Kind kind) {
        return SEND[kind.ordinal()];
    }

    static void toggle(Kind kind) {
        SEND[kind.ordinal()] ^= true;
        version++;
    }

    /** True when saving would change something: chosen blocks, or a bigger area. */
    static boolean canSave() {
        if (saving || !active() || !compared() || scan.tooMany || Selection.problem() != null) return false;
        boolean any = scan.grew();
        for (Kind kind : Kind.values()) any |= sends(kind) && count(kind) > 0;
        return any;
    }

    /** How many of the website's blocks saving now would delete or replace. */
    static int takesAway() {
        int taken = 0;
        if (sends(Kind.CHANGED)) taken += count(Kind.CHANGED);
        if (sends(Kind.MISSING)) taken += count(Kind.MISSING);
        return taken;
    }

    /** Why the finished comparison can't be used, or null. */
    static Component problem() {
        Component area = Selection.problem();
        if (area != null) return area;
        return scan != null && scan.tooMany ? text("too_many") : null;
    }

    private static void tick(Minecraft client) {
        if (placedId == null) return;
        Placed placed = ShownBuilds.get(placedId).orElse(null);
        if (placed == null || client.level == null || !Selection.updating()) {
            if (placed == null && Selection.updating()) Selection.stop(); // Taken out of the world.
            placedId = null;
            scan = null;
            version++;
            return;
        }
        BlockPos low = lowOf(placed.build());
        Selection.keep(low, highOf(placed.build(), low));
        if (scan == null) return;
        // The build changed on the site or moved here, or the area grew: compare again.
        if (scan.build != placed.build() || scan.level != client.level || !scan.fits()) {
            scan = null;
            compare();
            return;
        }
        if (!scan.done()) {
            scan.read();
            if (scan.done()) version++;
        }
    }

    /**
     * Saves the chosen differences as the build's next version. {@code done} runs on the
     * game thread with what happened, and whether it worked.
     */
    static void save(SaveListener done) {
        if (!canSave()) return;
        Placed placed = ShownBuilds.get(placedId).orElse(null);
        if (placed == null) return;
        String siteId = placed.siteId(), updating = placedId;
        Scan from = scan;
        if (from.base == null) {
            Library.refresh(); // Not known which version this is: load it, then compare with that.
            done.saved(text("not_ready"), false);
            return;
        }
        LitematicaEditor.Edit edit = from.edit();
        Path source = Library.fileOf(siteId);
        saving = true;
        version++;
        CompletableFuture.supplyAsync(() -> {
                    try {
                        Path file = Files.createTempFile(source.toAbsolutePath().getParent(), "update-", ".part");
                        try {
                            LitematicaEditor.apply(source, file, from.source, edit);
                            // Kept now: once saved, the next version may replace it at any moment.
                            Files.copy(source, beforeOf(siteId, true), StandardCopyOption.REPLACE_EXISTING);
                        } catch (IOException | RuntimeException e) {
                            Files.deleteIfExists(file);
                            throw e;
                        }
                        return file;
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                })
                .thenCompose(file -> TokenStore.accessToken()
                        .thenCompose(token -> token
                                .map(t -> MinetectureApi.saveVersion(t, siteId, from.base, file))
                                .orElseGet(() -> CompletableFuture.failedFuture(new MinetectureApi.SignedOutException())))
                        .thenApply(number -> {
                            keepBefore(siteId);
                            return number;
                        })
                        .whenComplete((number, error) -> {
                            try {
                                Files.deleteIfExists(file);
                            } catch (IOException e) {
                                MinetectureLink.LOGGER.warn("Couldn't remove {}", file, e);
                            }
                        }))
                .whenComplete((number, error) -> Minecraft.getInstance().execute(() -> {
                    saving = false;
                    version++;
                    if (error == null) {
                        BuildCache.remember(undoKey(siteId), number + ":" + from.base.substring(from.base.lastIndexOf(':') + 1));
                        if (updating.equals(placedId)) Selection.stop();
                        Library.refresh(); // Brings the new version here, so the ghosts match it.
                        done.saved(text("saved", number), true);
                        return;
                    }
                    MinetectureLink.LOGGER.warn("Couldn't update {} on the site", siteId, error);
                    if (caused(error, MinetectureApi.ChangedException.class) || caused(error, LitematicaEditor.StaleException.class)) {
                        scan = null; // Compared again with what the site has now.
                        Library.refresh();
                        done.saved(text("changed_there"), false);
                    } else if (caused(error, UncheckedIOException.class)) {
                        done.saved(text("write_failed"), false);
                    } else {
                        done.saved(Component.literal(Library.messageOf(error)), false);
                    }
                }));
    }

    private static String undoKey(String siteId) {
        return "undo-" + siteId;
    }

    /** The build as it was before the last update from here, or before the one being saved. */
    private static Path beforeOf(String siteId, boolean saving) {
        return Library.fileOf((saving ? "saving-" : "before-") + siteId);
    }

    /** The save worked, so undo goes back to the build it started from. */
    private static void keepBefore(String siteId) {
        try {
            Files.move(beforeOf(siteId, true), beforeOf(siteId, false), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            MinetectureLink.LOGGER.warn("Couldn't keep {} for undo", siteId, e);
            try {
                Files.deleteIfExists(beforeOf(siteId, false)); // An older one would undo too much.
            } catch (IOException again) {
                MinetectureLink.LOGGER.warn("Couldn't remove {}", beforeOf(siteId, false), again);
            }
        }
    }

    /** True while the website's build is still exactly what the last update from here made it. */
    static boolean canUndo(String siteId) {
        MinetectureApi.BuildSummary build = Library.build(siteId);
        return build != null && !saving && (build.versionNumber() + ":" + build.copyRev()).equals(BuildCache.versionOf(undoKey(siteId)))
                && Files.isRegularFile(beforeOf(siteId, false));
    }

    /** Puts the website's build back as it was before the last update, as a new version. */
    static void undo(String siteId, SaveListener done) {
        MinetectureApi.BuildSummary build = Library.build(siteId);
        if (!canUndo(siteId)) return;
        saving = true;
        version++;
        CompletableFuture.completedFuture(null)
                .thenCompose(ignored -> TokenStore.accessToken())
                .thenCompose(token -> token
                        .map(t -> MinetectureApi.saveVersion(t, siteId, build.versionId() + ":" + build.copyRev(), beforeOf(siteId, false)))
                        .orElseGet(() -> CompletableFuture.failedFuture(new MinetectureApi.SignedOutException())))
                .whenComplete((number, error) -> Minecraft.getInstance().execute(() -> {
                    saving = false;
                    version++;
                    if (error == null) BuildCache.forget(undoKey(siteId));
                    else MinetectureLink.LOGGER.warn("Couldn't undo the update of {}", siteId, error);
                    Library.refresh();
                    if (error == null) done.saved(text("undone", number), true);
                    else if (caused(error, MinetectureApi.ChangedException.class)) done.saved(text("undo_changed"), false);
                    else done.saved(Component.literal(Library.messageOf(error)), false);
                }));
    }

    /** Told how a save went. */
    @FunctionalInterface
    interface SaveListener {
        void saved(Component message, boolean worked);
    }

    private static boolean caused(Throwable error, Class<? extends Throwable> by) {
        for (Throwable e = error; e != null; e = e.getCause()) if (by.isInstance(e)) return true;
        return false;
    }

    private static Component text(String key, Object... args) {
        return Component.translatable("message.minetecture-link.update." + key, args);
    }

    /** The world position of the low corner of a one-region build. */
    private static BlockPos lowOf(ShownBuild build) {
        SchematicRegion r = build.schematic().regions().getFirst();
        return new BlockPos(build.pinX() + r.x() + Math.min(0, r.sizeX() + 1),
                build.pinY() + r.y() + Math.min(0, r.sizeY() + 1), build.pinZ() + r.z() + Math.min(0, r.sizeZ() + 1));
    }

    private static BlockPos highOf(ShownBuild build, BlockPos low) {
        SchematicRegion r = build.schematic().regions().getFirst();
        return low.offset(Math.abs(r.sizeX()) - 1, Math.abs(r.sizeY()) - 1, Math.abs(r.sizeZ()) - 1);
    }

    /** One comparison of the area with the world. */
    private static final class Scan {
        final ClientLevel level;
        final ShownBuild build;
        /** The state of the site build this was compared with, as "versionId:rev", or null. */
        final String base;
        final SchematicRegion region;
        /** The same region as the website has it, not turned, and how far the build is turned here. */
        final SchematicRegion source;
        final int turns;
        final BlockState[] palette;
        final BlockPos min;
        final int sx, sy, sz, growX, growY, growZ, oldX, oldY, oldZ, volume;
        /** What each block state is called in the edit: a palette index, or -1 - i for added.get(i). */
        final Map<BlockState, Integer> values = new HashMap<>();
        final List<String> added = new ArrayList<>();
        final IntArrayList[] cells = new IntArrayList[Kind.values().length];
        final IntArrayList[] becomes = new IntArrayList[Kind.values().length];
        int next;
        long unloaded;
        boolean tooMany;

        Scan(ClientLevel level, Placed placed, String base) {
            this.level = level;
            build = placed.build();
            source = placed.turned().source().regions().getFirst();
            turns = placed.turns();
            this.base = base;
            region = build.schematic().regions().getFirst();
            palette = BuildComparison.palettesOf(build).getFirst();
            for (int i = 0; i < palette.length; i++) if (palette[i] != null) values.putIfAbsent(palette[i], i);
            min = Selection.min();
            sx = Selection.sizeX();
            sy = Selection.sizeY();
            sz = Selection.sizeZ();
            volume = sx * sy * sz; // Selection.problem() keeps this well inside an int.
            BlockPos low = lowOf(build);
            growX = low.getX() - min.getX();
            growY = low.getY() - min.getY();
            growZ = low.getZ() - min.getZ();
            oldX = Math.abs(region.sizeX());
            oldY = Math.abs(region.sizeY());
            oldZ = Math.abs(region.sizeZ());
            Arrays.setAll(cells, i -> new IntArrayList());
            Arrays.setAll(becomes, i -> new IntArrayList());
        }

        boolean done() {
            return tooMany || next >= volume;
        }

        boolean grew() {
            return sx != oldX || sy != oldY || sz != oldZ;
        }

        /** True while the area is still the one being compared. */
        boolean fits() {
            return Selection.min().equals(min) && Selection.sizeX() == sx && Selection.sizeY() == sy && Selection.sizeZ() == sz;
        }

        /** Compares blocks until the tick's time is up. */
        void read() {
            long start = System.nanoTime();
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            while (!done() && System.nanoTime() - start < NANOS_PER_TICK) {
                int y = next / (sx * sz), z = next / sx % sz;
                boolean loaded = false;
                for (int x = 0; x < sx; x++, next++) {
                    pos.set(min.getX() + x, min.getY() + y, min.getZ() + z);
                    if (x == 0 || (pos.getX() & 15) == 0) loaded = level.isLoaded(pos);
                    if (loaded) compare(pos, x - growX, y - growY, z - growZ);
                    else unloaded++;
                }
            }
        }

        private void compare(BlockPos pos, int x, int y, int z) {
            BlockState here = level.getBlockState(pos);
            if (here.is(Blocks.VOID_AIR)) return; // Above or below the world.
            BlockState there = Blocks.AIR.defaultBlockState();
            if (x >= 0 && y >= 0 && z >= 0 && x < oldX && y < oldY && z < oldZ) {
                int index = region.paletteIndexAt(x, y, z);
                if (index < palette.length) there = palette[index];
                // A block this game doesn't know, or "leave what's there": not ours to change.
                if (there == null || there.is(Blocks.STRUCTURE_VOID)) return;
            }
            if (BuildComparison.same(there, here) || (here.isAir() && there.isAir())) return;
            Kind kind = there.isAir() ? Kind.ADDED : here.isAir() ? Kind.MISSING : Kind.CHANGED;
            BlockState to = here.isAir() ? Blocks.AIR.defaultBlockState() : here;
            IntArrayList list = cells[kind.ordinal()];
            if (list.size() >= MAX_DIFFERENCES) {
                tooMany = true;
                return;
            }
            Integer value = values.get(to);
            if (value == null) {
                added.add(BlockStateParser.serialize(to.rotate(Turned.rotation(-turns))));
                value = -added.size();
                values.put(to, value);
            }
            list.add(next);
            becomes[kind.ordinal()].add(value.intValue());
        }

        LitematicaEditor.Edit edit() {
            IntArrayList all = new IntArrayList(), to = new IntArrayList();
            for (Kind kind : Kind.values()) {
                if (!sends(kind)) continue;
                all.addAll(cells[kind.ordinal()]);
                to.addAll(becomes[kind.ordinal()]);
            }
            // The website's build isn't turned, so the edit is turned back.
            int wide = (turns & 1) == 0 ? sx : sz, deep = (turns & 1) == 0 ? sz : sx;
            int farX = sx - growX - oldX, farZ = sz - growZ - oldZ;
            int[] at = all.toIntArray();
            if (turns != 0) {
                for (int i = 0; i < at.length; i++) {
                    int x = at[i] % sx, z = at[i] / sx % sz, y = at[i] / (sx * sz);
                    int u = turns == 1 ? z : turns == 2 ? sx - 1 - x : sz - 1 - z;
                    int w = turns == 1 ? sx - 1 - x : turns == 2 ? sz - 1 - z : x;
                    at[i] = (y * deep + w) * wide + u;
                }
            }
            int lowX = switch (turns) { case 1 -> growZ; case 2 -> farX; case 3 -> farZ; default -> growX; };
            int lowZ = switch (turns) { case 1 -> farX; case 2 -> farZ; case 3 -> growX; default -> growZ; };
            return new LitematicaEditor.Edit(lowX, growY, lowZ, wide, sy, deep, List.copyOf(added), at, to.toIntArray());
        }
    }
}
