package app.minetecture.link.client.render;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.client.render.GhostRenderer.GhostBox;
import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.SchematicRegion;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The detailed ghosts, cut into 16 x 16 x 16 sections of each placed build, the
 * same tiles {@link FarView} uses.
 *
 * <p>Each section is compared with the world on its own, only when something in it
 * may have changed: a block changed there, its chunk arrived, the shown layers or
 * hidden blocks changed, or the build moved. The render thread only copies the
 * world's blocks there, the way Minecraft does for its own chunks; a worker thread
 * compares them and writes the mesh, which is uploaded a few sections per frame. A
 * section keeps drawing its old mesh until the new one is uploaded, so nothing
 * blanks while it updates.
 *
 * <p>A section is "near" (textured, compared with the world) when its chunks are
 * loaded and it is within reach of the player; otherwise the far view draws it.
 * Each section decides that by itself, so there is no near window that jumps.
 */
final class GhostSections {

    static final int SIZE = FarView.TILE;
    /** Time spent copying the world for sections per frame, on the render thread. */
    private static final long COPY_NANOS = 1_500_000;
    /** Time spent uploading finished sections per frame. */
    private static final long UPLOAD_NANOS = 1_500_000;
    /** Sections being compared and meshed at once, so a burst of changes can't queue up without end. */
    private static final int MAX_IN_FLIGHT = 48;
    /** Extra blocks before a near section is let go, so standing on an edge doesn't flicker. */
    private static final int LET_GO = 24;

    private static final ExecutorService WORKERS = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "Minetecture ghosts");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });
    /** Each worker's model reader, made again when a resource pack change loads new models. */
    private static final ThreadLocal<GhostModels> MODELS = new ThreadLocal<>();
    /** The models the sections were meshed with. */
    private static BlockStateModelSet modelSet;

    /** One placed build's sections. */
    static final class Part {
        final String id;
        ShownBuild build;
        List<BlockState[]> palettes;
        boolean[][] hidden;
        /** Every section the build's regions touch, by packed tile coordinates. */
        final Map<Long, Section> sections = new LinkedHashMap<>();
        /** Its place among the shown builds, 0 for the newest. */
        int order;

        Part(String id) {
            this.id = id;
        }

        int pinX() {
            return build.pinX();
        }

        int pinY() {
            return build.pinY();
        }

        int pinZ() {
            return build.pinZ();
        }
    }

    /** One 16-block section of a build. Its mesh's corners are relative to the build's pin. */
    static final class Section {
        final int tx, ty, tz;
        /** Something in it may have changed since it was last compared. */
        volatile boolean dirty = true;
        /** Compared and uploaded at least once while near: the far view leaves it out. */
        boolean ready;
        /** In reach and loaded: compared and drawn textured. */
        boolean near;
        /** A worker has it. A change meanwhile waits for that result, so one section is never queued twice. */
        volatile boolean working;
        int uploaded;
        GpuBuffer textured, plain;
        int texturedCount, plainCount;

        Section(int tx, int ty, int tz) {
            this.tx = tx;
            this.ty = ty;
            this.tz = tz;
        }

        void free() {
            if (textured != null) textured.close();
            if (plain != null) plain.close();
            textured = plain = null;
            texturedCount = plainCount = 0;
            ready = near = false;
        }
    }

    /** A meshed section, waiting to be uploaded on the render thread. */
    private record Meshed(Part part, Section section, int generation,
                          ByteBufferBuilder texturedBytes, MeshData textured,
                          ByteBufferBuilder plainBytes, MeshData plain) {
        void close() {
            if (textured != null) textured.close();
            if (plain != null) plain.close();
            texturedBytes.close();
            plainBytes.close();
        }
    }

    private static final Map<String, Part> PARTS = new LinkedHashMap<>();
    private static final ConcurrentLinkedQueue<Meshed> DONE = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger IN_FLIGHT = new AtomicInteger();
    private static ClientLevel level;
    private static int viewVersion = -1;
    private static int generation;

    private GhostSections() {
    }

    static long key(int tx, int ty, int tz) {
        return ((long) (tx & 0x1FFFFF) << 42) | ((long) (ty & 0x1FFFFF) << 21) | (tz & 0x1FFFFF);
    }

    static Map<String, Part> parts() {
        return PARTS;
    }

    /** True when the section at pin-relative tile (tx, ty, tz) of build {@code id} is drawn detailed. */
    static boolean drawnNear(String id, int tx, int ty, int tz) {
        Part part = PARTS.get(id);
        if (part == null) return false;
        Section section = part.sections.get(key(tx, ty, tz));
        return section != null && section.ready;
    }

    /** A block changed in the world: compare its section again, and its neighbors when it is on an edge. */
    static void blockChanged(BlockPos pos) {
        for (Part part : PARTS.values()) {
            int lx = pos.getX() - part.pinX(), ly = pos.getY() - part.pinY(), lz = pos.getZ() - part.pinZ();
            int tx = Math.floorDiv(lx, SIZE), ty = Math.floorDiv(ly, SIZE), tz = Math.floorDiv(lz, SIZE);
            int mx = Math.floorMod(lx, SIZE), my = Math.floorMod(ly, SIZE), mz = Math.floorMod(lz, SIZE);
            dirty(part, tx, ty, tz);
            if (mx == 0) dirty(part, tx - 1, ty, tz);
            if (mx == SIZE - 1) dirty(part, tx + 1, ty, tz);
            if (my == 0) dirty(part, tx, ty - 1, tz);
            if (my == SIZE - 1) dirty(part, tx, ty + 1, tz);
            if (mz == 0) dirty(part, tx, ty, tz - 1);
            if (mz == SIZE - 1) dirty(part, tx, ty, tz + 1);
        }
    }

    /** A chunk arrived, maybe again: compare every section that touches it. */
    static void chunkLoaded(int minX, int minZ) {
        for (Part part : PARTS.values()) {
            for (Section s : part.sections.values()) {
                int x0 = part.pinX() + s.tx * SIZE, z0 = part.pinZ() + s.tz * SIZE;
                if (x0 <= minX + 15 && x0 + SIZE - 1 >= minX && z0 <= minZ + 15 && z0 + SIZE - 1 >= minZ) {
                    s.dirty = true;
                    marked = true;
                }
            }
        }
    }

    private static void dirty(Part part, int tx, int ty, int tz) {
        Section section = part.sections.get(key(tx, ty, tz));
        if (section != null && !section.dirty) { // Already waiting: nothing new to say.
            section.dirty = true;
            if (section.near) candidates.add(new Object[] {0L, part, section}); // Compared next frame.
        }
    }

    /**
     * Keeps the parts in step with the placed builds, picks which sections are near,
     * and compares a few dirty near sections, nearest first. Render thread, during
     * extraction, when reading the world is allowed.
     */
    static void update(Minecraft client) {
        if (client.level != level) {
            clear();
            level = client.level;
        }
        if (level == null || client.player == null) return;
        syncParts();
        if (client.getModelManager().getBlockStateModelSet() != modelSet) {
            // Resource packs were loaded again: textures sit elsewhere in the atlas now.
            modelSet = client.getModelManager().getBlockStateModelSet();
            for (Part part : PARTS.values()) for (Section s : part.sections.values()) s.dirty = true;
            marked = true;
        }
        if (GhostView.version() != viewVersion) {
            viewVersion = GhostView.version();
            for (Part part : PARTS.values()) {
                part.hidden = hiddenOf(part.build);
                for (Section s : part.sections.values()) s.dirty = true;
            }
            marked = true;
        }
        if (!GhostView.visible()) return;

        // Detailed ghosts reach as far as Minecraft draws the world, up to 96 blocks.
        // One layer is cheap, so in layer mode they reach much further.
        int renderBlocks = client.options.getEffectiveRenderDistance() * 16;
        int reach = GhostView.mode() == GhostView.LayerMode.ALL ? Math.min(renderBlocks, 96) : Math.min(renderBlocks, 192);
        BlockPos at = client.player.blockPosition();

        // Looking at every section is cheap but not free on a huge build: do it when
        // the player moved a few blocks, something was marked, or every half second.
        boolean moved = scannedAt == null || scannedAt.distManhattan(at) >= 4 || reach != scannedReach;
        // Block changes add their own sections and don't need this. Chunks arriving do, so
        // it runs at most every 8 frames then.
        ++framesSinceScan;
        if (!moved && (marked ? framesSinceScan < 8 : framesSinceScan < 30)) {
            compareSome();
            return;
        }
        scannedAt = at;
        scannedReach = reach;
        marked = false;
        framesSinceScan = 0;
        candidates.clear();
        List<Object[]> wanted = candidates;
        for (Part part : PARTS.values()) {
            for (Section s : part.sections.values()) {
                int cx = part.pinX() + s.tx * SIZE + SIZE / 2, cy = part.pinY() + s.ty * SIZE + SIZE / 2, cz = part.pinZ() + s.tz * SIZE + SIZE / 2;
                long dx = cx - at.getX(), dy = cy - at.getY(), dz = cz - at.getZ();
                long distSq = dx * dx + dy * dy + dz * dz;
                int limit = s.near ? reach + LET_GO : reach;
                boolean near = distSq <= (long) limit * limit && loaded(part, s);
                if (!near) {
                    if (s.near || s.ready) {
                        s.free();
                        s.dirty = true;
                    }
                    s.near = false;
                    continue;
                }
                s.near = true;
                if (s.dirty) wanted.add(new Object[] {distSq, part, s});
            }
        }
        wanted.sort((a, b) -> Long.compare((long) a[0], (long) b[0]));
        compareSome();
    }

    /** Near sections waiting to be compared: the last scan's, nearest first, then ones a block changed in since. */
    private static final List<Object[]> candidates = new ArrayList<>();
    private static BlockPos scannedAt;
    private static int scannedReach, framesSinceScan;
    /** A section was marked dirty since the last scan. */
    private static volatile boolean marked = true;

    /** Compares the nearest dirty sections until the frame's budget is spent. */
    private static void compareSome() {
        long start = System.nanoTime();
        int done = 0;
        List<Object[]> busy = new ArrayList<>();
        while (done < candidates.size() && IN_FLIGHT.get() < MAX_IN_FLIGHT && System.nanoTime() - start < COPY_NANOS) {
            Object[] w = candidates.get(done++);
            Part part = (Part) w[1];
            Section s = (Section) w[2];
            if (PARTS.get(part.id) != part || !s.near || !s.dirty) continue;
            if (s.working) busy.add(w); // Once its result is in.
            else compare(part, s);
        }
        candidates.subList(0, done).clear();
        candidates.addAll(busy);
    }

    /** True when every chunk the section touches is loaded, and some of it is inside the world's height. */
    private static boolean loaded(Part part, Section s) {
        int x0 = part.pinX() + s.tx * SIZE, z0 = part.pinZ() + s.tz * SIZE, y0 = part.pinY() + s.ty * SIZE;
        // Nothing can be placed above or below the world, so the far view keeps showing those parts.
        if (y0 + SIZE - 1 < level.getMinY() || y0 > level.getMaxY()) return false;
        int y = Math.max(y0, level.getMinY()); // isLoaded is false below the world.
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        return level.isLoaded(pos.set(x0, y, z0)) && level.isLoaded(pos.set(x0 + SIZE - 1, y, z0))
                && level.isLoaded(pos.set(x0, y, z0 + SIZE - 1)) && level.isLoaded(pos.set(x0 + SIZE - 1, y, z0 + SIZE - 1));
    }

    private static int partsVersion = -1;

    private static void syncParts() {
        if (ShownBuilds.version() == partsVersion) return;
        partsVersion = ShownBuilds.version();
        marked = true;
        Map<String, ShownBuild> shown = new LinkedHashMap<>();
        for (ShownBuilds.Placed placed : ShownBuilds.placed()) {
            if (placed.on()) shown.put(placed.id(), placed.build());
        }
        // Where builds came, went or changed. What other builds want there may look different now.
        List<int[]> touched = new ArrayList<>();
        PARTS.entrySet().removeIf(e -> {
            if (shown.containsKey(e.getKey())) return false;
            touched.add(boxOf(e.getValue().build));
            for (Section s : e.getValue().sections.values()) s.free();
            return true;
        });
        int order = 0;
        for (Map.Entry<String, ShownBuild> e : shown.entrySet()) {
            Part part = PARTS.get(e.getKey());
            ShownBuild build = e.getValue();
            int place = order++;
            if (part != null) part.order = place;
            if (part != null && part.build == build) continue;
            if (part != null) touched.add(boxOf(part.build));
            touched.add(boxOf(build));
            if (part != null && part.build.schematic() == build.schematic()) {
                // Moved: the meshes are relative to the pin, so they move with it. Compare again.
                part.build = build;
                for (Section s : part.sections.values()) s.dirty = true;
                continue;
            }
            // New, or a newer version of the build. Sections it still has keep their old mesh
            // until the new one is ready, so a build an agent works on doesn't blink.
            if (part == null) part = new Part(e.getKey());
            part.order = place;
            Set<Long> keys = new HashSet<>();
            part.build = build;
            part.palettes = BuildComparison.palettesOf(build);
            part.hidden = hiddenOf(build);
            for (SchematicRegion r : build.schematic().regions()) {
                int x0 = r.x() + Math.min(0, r.sizeX() + 1), y0 = r.y() + Math.min(0, r.sizeY() + 1), z0 = r.z() + Math.min(0, r.sizeZ() + 1);
                for (int tx = Math.floorDiv(x0, SIZE); tx <= Math.floorDiv(x0 + Math.abs(r.sizeX()) - 1, SIZE); tx++) {
                    for (int ty = Math.floorDiv(y0, SIZE); ty <= Math.floorDiv(y0 + Math.abs(r.sizeY()) - 1, SIZE); ty++) {
                        for (int tz = Math.floorDiv(z0, SIZE); tz <= Math.floorDiv(z0 + Math.abs(r.sizeZ()) - 1, SIZE); tz++) {
                            long key = key(tx, ty, tz);
                            if (!keys.add(key)) continue;
                            Section had = part.sections.get(key);
                            if (had != null) had.dirty = true;
                            else part.sections.put(key, new Section(tx, ty, tz));
                        }
                    }
                }
            }
            part.sections.entrySet().removeIf(old -> {
                if (keys.contains(old.getKey())) return false;
                old.getValue().free();
                return true;
            });
            PARTS.put(e.getKey(), part);
        }
        if (touched.isEmpty()) return;
        for (Part part : PARTS.values()) {
            for (Section s : part.sections.values()) {
                if (s.dirty) continue;
                int x = part.pinX() + s.tx * SIZE, y = part.pinY() + s.ty * SIZE, z = part.pinZ() + s.tz * SIZE;
                for (int[] box : touched) {
                    if (meets(box, x - 1, y - 1, z - 1, x + SIZE, y + SIZE, z + SIZE)) {
                        s.dirty = true;
                        break;
                    }
                }
            }
        }
    }

    /** The world box around all of a build's regions: low x, y, z, then high x, y, z. */
    private static int[] boxOf(ShownBuild build) {
        int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (SchematicRegion r : build.schematic().regions()) {
            int[] low = {build.pinX() + r.x() + Math.min(0, r.sizeX() + 1), build.pinY() + r.y() + Math.min(0, r.sizeY() + 1),
                    build.pinZ() + r.z() + Math.min(0, r.sizeZ() + 1)};
            int[] size = {Math.abs(r.sizeX()), Math.abs(r.sizeY()), Math.abs(r.sizeZ())};
            for (int a = 0; a < 3; a++) {
                box[a] = Math.min(box[a], low[a]);
                box[a + 3] = Math.max(box[a + 3], low[a] + size[a] - 1);
            }
        }
        return box;
    }

    private static boolean meets(int[] box, int x0, int y0, int z0, int x1, int y1, int z1) {
        return box[0] <= x1 && box[3] >= x0 && box[1] <= y1 && box[4] >= y0 && box[2] <= z1 && box[5] >= z0;
    }

    /** Another shown build that reaches into a section. {@code first}: it is newer, so its blocks win. */
    private record Other(ShownBuild build, List<BlockState[]> palettes, boolean first) {
    }

    private static final byte THEIRS = 1, THEIRS_FIRST = 2;

    /**
     * Marks where other shown builds want a block, in the 18-block cube with its low corner at
     * (lx, ly, lz), or null when none do. Without it, one build would call another's blocks extra.
     */
    private static byte[] marksOf(List<Other> others, int lx, int ly, int lz) {
        if (others.isEmpty()) return null;
        int n = SIZE + 2;
        byte[] marks = new byte[n * n * n];
        for (Other other : others) {
            List<SchematicRegion> regions = other.build().schematic().regions();
            for (int r = 0; r < regions.size(); r++) {
                SchematicRegion region = regions.get(r);
                BlockState[] palette = other.palettes().get(r);
                int cx = other.build().pinX() + region.x() + Math.min(0, region.sizeX() + 1);
                int cy = other.build().pinY() + region.y() + Math.min(0, region.sizeY() + 1);
                int cz = other.build().pinZ() + region.z() + Math.min(0, region.sizeZ() + 1);
                int toX = Math.min(lx + n, cx + Math.abs(region.sizeX())), toY = Math.min(ly + n, cy + Math.abs(region.sizeY()));
                int toZ = Math.min(lz + n, cz + Math.abs(region.sizeZ()));
                for (int y = Math.max(ly, cy); y < toY; y++) {
                    for (int z = Math.max(lz, cz); z < toZ; z++) {
                        for (int x = Math.max(lx, cx); x < toX; x++) {
                            int index = region.paletteIndexAt(x - cx, y - cy, z - cz);
                            if (index >= palette.length) continue;
                            BlockState want = palette[index];
                            if (want != null && (want.isAir() || want.is(Blocks.STRUCTURE_VOID))) continue;
                            marks[((y - ly) * n + (z - lz)) * n + (x - lx)] |= other.first() ? THEIRS | THEIRS_FIRST : THEIRS;
                        }
                    }
                }
            }
        }
        return marks;
    }

    private static boolean[][] hiddenOf(ShownBuild build) {
        List<SchematicRegion> regions = build.schematic().regions();
        boolean[][] hidden = new boolean[regions.size()][];
        for (int r = 0; r < hidden.length; r++) {
            SchematicRegion region = regions.get(r);
            hidden[r] = new boolean[region.palette().size()];
            boolean all = GhostView.regionHidden(region.name());
            for (int i = 0; i < hidden[r].length; i++) hidden[r][i] = all || GhostView.blockHidden(region.palette().get(i));
        }
        return hidden;
    }

    /** The world's blocks in and just around one section, copied so a worker can read them. */
    private static final class WorldCopy {
        private static final BlockState AIR = Blocks.AIR.defaultBlockState();
        private static final BlockState UNKNOWN = Blocks.VOID_AIR.defaultBlockState();
        private final int cx, cy, cz, nx, nz;
        private final List<PalettedContainer<BlockState>> sections = new ArrayList<>();
        private final List<Boolean> known = new ArrayList<>();

        /** Copies the chunk sections that touch the 18-block cube with its low corner at (x, y, z). Render thread. */
        WorldCopy(ClientLevel level, int x, int y, int z) {
            int last = SIZE + 1;
            cx = x >> 4;
            cy = y >> 4;
            cz = z >> 4;
            nx = ((x + last) >> 4) - cx + 1;
            nz = ((z + last) >> 4) - cz + 1;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int sy = cy; sy <= (y + last) >> 4; sy++) {
                for (int sz = cz; sz < cz + nz; sz++) {
                    for (int sx = cx; sx < cx + nx; sx++) {
                        PalettedContainer<BlockState> copy = null;
                        int index = level.getSectionIndexFromSectionY(sy);
                        boolean there = index >= 0 && index < level.getSectionsCount()
                                && level.isLoaded(pos.set(sx << 4, level.getMinY(), sz << 4));
                        if (there) {
                            LevelChunk chunk = level.getChunk(sx, sz);
                            LevelChunkSection section = chunk.getSection(index);
                            if (!section.hasOnlyAir()) copy = section.getStates().copy();
                        }
                        sections.add(copy);
                        known.add(there);
                    }
                }
            }
        }

        BlockState at(int x, int y, int z) {
            int i = (((y >> 4) - cy) * nz + (z >> 4) - cz) * nx + (x >> 4) - cx;
            if (!known.get(i)) return UNKNOWN; // Not loaded, or above or below the world.
            PalettedContainer<BlockState> section = sections.get(i);
            return section == null ? AIR : section.get(x & 15, y & 15, z & 15);
        }
    }

    /** Copies the world around one section and hands it to a worker to compare and mesh. Render thread. */
    private static void compare(Part part, Section s) {
        s.dirty = false;
        s.working = true;
        int mine = ++generation;
        int ox = part.pinX() + s.tx * SIZE, oy = part.pinY() + s.ty * SIZE, oz = part.pinZ() + s.tz * SIZE;
        WorldCopy world = new WorldCopy(level, ox - 1, oy - 1, oz - 1);
        // Everything that can change is read here; the worker only sees these.
        ShownBuild build = part.build;
        List<BlockState[]> palettes = part.palettes;
        boolean[][] hidden = part.hidden;
        int[] xs = GhostView.layerRange(GhostView.Axis.X, ox - 1, ox + SIZE);
        int[] ys = GhostView.layerRange(GhostView.Axis.Y, oy - 1, oy + SIZE);
        int[] zs = GhostView.layerRange(GhostView.Axis.Z, oz - 1, oz + SIZE);
        List<Other> others = new ArrayList<>();
        for (Part other : PARTS.values()) {
            if (other != part && meets(boxOf(other.build), ox - 1, oy - 1, oz - 1, ox + SIZE, oy + SIZE, oz + SIZE)) {
                others.add(new Other(other.build, other.palettes, other.order < part.order));
            }
        }
        IN_FLIGHT.incrementAndGet();
        WORKERS.execute(() -> {
            try {
                List<GhostBox> boxes = boxesOf(build, palettes, hidden, marksOf(others, ox - 1, oy - 1, oz - 1),
                        world, ox, oy, oz, xs, ys, zs);
                DONE.add(mesh(part, s, mine, boxes, build.pinX(), build.pinY(), build.pinZ()));
            } catch (RuntimeException error) {
                // Not tried again until something in it changes: it would fail the same way every time.
                MinetectureLink.LOGGER.warn("Couldn't mesh a ghost section", error);
                s.working = false;
            } finally {
                IN_FLIGHT.decrementAndGet();
            }
        });
    }

    /**
     * Compares one section with the world and lists its ghosts. Reads an 18-block cube,
     * one block past each side, so faces between sections are culled the same way as
     * inside one. Worker thread.
     */
    private static List<GhostBox> boxesOf(ShownBuild build, List<BlockState[]> palettes, boolean[][] hiddenBlocks,
                                          byte[] others, WorldCopy world, int ox, int oy, int oz, int[] xs, int[] ys, int[] zs) {
        int n = SIZE + 2;
        int[] colors = new int[n * n * n];
        BlockState[] wanted = new BlockState[n * n * n];
        List<SchematicRegion> regions = build.schematic().regions();
        // Regions can overlap. A block beats another region's air, and the earlier region wins.
        boolean[] taken = regions.size() > 1 ? new boolean[n * n * n] : null;
        for (int r = 0; r < regions.size(); r++) {
            SchematicRegion region = regions.get(r);
            BlockState[] palette = palettes.get(r);
            boolean[] hidden = hiddenBlocks[r];
            int cx = build.pinX() + region.x() + Math.min(0, region.sizeX() + 1);
            int cy = build.pinY() + region.y() + Math.min(0, region.sizeY() + 1);
            int cz = build.pinZ() + region.z() + Math.min(0, region.sizeZ() + 1);
            int fromX = Math.max(xs[0], cx), toX = Math.min(xs[1], cx + Math.abs(region.sizeX()) - 1);
            int fromY = Math.max(ys[0], cy), toY = Math.min(ys[1], cy + Math.abs(region.sizeY()) - 1);
            int fromZ = Math.max(zs[0], cz), toZ = Math.min(zs[1], cz + Math.abs(region.sizeZ()) - 1);
            for (int y = fromY; y <= toY; y++) {
                for (int z = fromZ; z <= toZ; z++) {
                    for (int x = fromX; x <= toX; x++) {
                        int cell = ((y - oy + 1) * n + (z - oz + 1)) * n + (x - ox + 1);
                        if (taken != null && taken[cell]) continue;
                        int index = region.paletteIndexAt(x - cx, y - cy, z - cz);
                        // An index past the palette's end means a damaged file: treat it as air.
                        BlockState want = index < palette.length ? palette[index] : WorldCopy.AIR;
                        if (taken != null && (want == null || !want.isAir())) {
                            taken[cell] = true;
                            colors[cell] = BuildComparison.NO_GHOST; // Not the red an earlier region's air gave it.
                        }
                        if (index < hidden.length && hidden[index]) continue;
                        // Builds can overlap too, and the same rule holds: a block beats air, and the newer build wins.
                        if (others != null && (others[cell] & (want != null && want.isAir() ? THEIRS : THEIRS_FIRST)) != 0) continue;
                        int color = BuildComparison.colorFor(want, world.at(x, y, z));
                        colors[cell] = color;
                        // Red and purple only mark the block that is there: the wanted one's texture over it
                        // would look as if it were there already.
                        wanted[cell] = color == BuildComparison.REMOVE_COLOR || color == BuildComparison.REPLACE_COLOR ? null : want;
                    }
                }
            }
        }
        List<GhostBox> boxes = new ArrayList<>();
        for (int y = 0; y < SIZE; y++) {
            for (int z = 0; z < SIZE; z++) {
                for (int x = 0; x < SIZE; x++) {
                    int i = ((y + 1) * n + (z + 1)) * n + (x + 1);
                    int color = colors[i];
                    if (color == BuildComparison.NO_GHOST) continue;
                    int faces = facesOf(colors, wanted, i, n);
                    if (faces == 0) continue;
                    boxes.add(new GhostBox(ox + x, oy + y, oz + z, faces, color, wanted[i]));
                }
            }
        }
        return boxes;
    }

    /** The sides of the ghost at {@code i} to draw, in a cube of {@code n} blocks a side. */
    private static int facesOf(int[] colors, BlockState[] wanted, int i, int n) {
        int faces = 0;
        if (!covered(colors, wanted, i, i + n, Direction.SOUTH)) faces |= GhostRenderer.SOUTH;
        if (!covered(colors, wanted, i, i - n, Direction.NORTH)) faces |= GhostRenderer.NORTH;
        if (!covered(colors, wanted, i, i - 1, Direction.WEST)) faces |= GhostRenderer.WEST;
        if (!covered(colors, wanted, i, i + 1, Direction.EAST)) faces |= GhostRenderer.EAST;
        if (!covered(colors, wanted, i, i + n * n, Direction.UP)) faces |= GhostRenderer.UP;
        if (!covered(colors, wanted, i, i - n * n, Direction.DOWN)) faces |= GhostRenderer.DOWN;
        return faces;
    }

    /**
     * Meshes every state of every block in the game as a ghost, alone and with several kinds of
     * ghost on all six sides, and counts the quads against what Minecraft draws for the real
     * block there. Nothing is listed by hand, so blocks from updates and other mods are covered.
     * For {@code /mt blocks}, in a development copy only.
     *
     * @return one line per finding, the summary first
     */
    static List<String> checkEveryBlock(Minecraft client) {
        GhostModels models = new GhostModels(client);
        BlockState[] around = {Blocks.AIR.defaultBlockState(), null, Blocks.STONE.defaultBlockState(),
                Blocks.GLASS.defaultBlockState(), Blocks.OAK_FENCE.defaultBlockState(), Blocks.OAK_STAIRS.defaultBlockState()};
        List<String> wrong = new ArrayList<>();
        Set<Block> byShape = new LinkedHashSet<>();
        Set<BlockState> asBox = new LinkedHashSet<>();
        int states = 0, checks = 0;
        try (ByteBufferBuilder bytes = new ByteBufferBuilder(64 * 1024)) {
            for (Block block : BuiltInRegistries.BLOCK) {
                for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                    if (state.isAir()) continue;
                    states++;
                    for (BlockState other : around) {
                        BlockState beside = other == null ? state : other;
                        int[] colors = new int[27];
                        BlockState[] wanted = new BlockState[27];
                        for (int side : new int[] {4, 10, 12, 14, 16, 22}) {
                            if (beside.isAir()) continue;
                            colors[side] = BuildComparison.PLACE_COLOR;
                            wanted[side] = beside;
                        }
                        colors[13] = BuildComparison.PLACE_COLOR;
                        wanted[13] = state;
                        int faces = facesOf(colors, wanted, 13, 3);
                        BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
                        int has = models.write(builder, state, BlockPos.ZERO, 0, 0, 0, faces, -1);
                        int drawn;
                        try (MeshData mesh = builder.build()) {
                            drawn = mesh == null ? 0 : mesh.drawState().vertexCount() / 4;
                        }
                        checks++;
                        int expected = models.expected(state, beside);
                        if (has == 0) asBox.add(state);
                        else if (expected < 0) byShape.add(block);
                        else if (drawn != expected) {
                            wrong.add(state + " beside " + beside + ": " + drawn + " quads, Minecraft draws " + expected);
                        }
                    }
                }
            }
        }
        List<String> out = new ArrayList<>();
        out.add(states + " block states, " + checks + " checks, " + wrong.size() + " wrong");
        out.add("Drawn from their outline, having no block model: " + byShape);
        out.add("States with nothing to draw, shown as a plain box: " + asBox);
        out.addAll(wrong);
        return out;
    }

    /**
     * True when the ghost at {@code j} hides this side of the one at {@code i}: it has the
     * same color, and Minecraft would leave the side out too. Glass, fences and stairs
     * don't cover the block beside them. A side that touches a finished block always stays,
     * or the last few missing blocks inside a wall would never show.
     */
    private static boolean covered(int[] colors, BlockState[] wanted, int i, int j, Direction side) {
        if (colors[i] != colors[j]) return false;
        return wanted[i] == null || wanted[j] == null || !Block.shouldRenderFace(wanted[i], wanted[j], side);
    }

    /** Writes a section's textured blocks and plain boxes, relative to the build's pin. Worker thread. */
    private static Meshed mesh(Part part, Section s, int mine, List<GhostBox> boxes, int pinX, int pinY, int pinZ) {
        GhostModels models = MODELS.get();
        if (models == null || !models.current(Minecraft.getInstance())) {
            models = new GhostModels(Minecraft.getInstance());
            MODELS.set(models);
        }
        int faces = 0;
        for (GhostBox box : boxes) faces += Integer.bitCount(box.faces());
        ByteBufferBuilder texturedBytes = new ByteBufferBuilder(Math.max(256, faces * 4 * DefaultVertexFormat.POSITION_TEX_COLOR.getVertexSize()));
        ByteBufferBuilder plainBytes = new ByteBufferBuilder(256);
        try {
            return write(part, s, mine, boxes, pinX, pinY, pinZ, models, texturedBytes, plainBytes);
        } catch (RuntimeException e) {
            texturedBytes.close();
            plainBytes.close();
            throw e;
        }
    }

    private static Meshed write(Part part, Section s, int mine, List<GhostBox> boxes, int pinX, int pinY, int pinZ,
                                GhostModels models, ByteBufferBuilder texturedBytes, ByteBufferBuilder plainBytes) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        BufferBuilder textured = new BufferBuilder(texturedBytes, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        BufferBuilder plain = new BufferBuilder(plainBytes, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (GhostBox box : boxes) {
            float x = box.x() - pinX, y = box.y() - pinY, z = box.z() - pinZ;
            int written = box.state() == null ? 0 : models.write(textured, box.state(),
                    pos.set(box.x(), box.y(), box.z()), x, y, z, box.faces(), GhostRenderer.textureTint(box.color()));
            if (written == 0) GhostRenderer.addBox(plain, x, y, z, box.faces(), box.color());
            else if (box.color() == BuildComparison.WRONG_STATE_COLOR) {
                // The ghost mostly hides inside the real block, a turned stair for one, so mark the block too.
                GhostRenderer.addBox(plain, x, y, z, box.faces(), GhostRenderer.edgeOnly(box.color()));
            }
        }
        return new Meshed(part, s, mine, texturedBytes, textured.build(), plainBytes, plain.build());
    }

    /** Uploads finished sections for a little time each frame. Render thread. */
    static void upload() {
        long start = System.nanoTime();
        Meshed done;
        while (System.nanoTime() - start < UPLOAD_NANOS && (done = DONE.poll()) != null) {
            try {
                Section s = done.section();
                s.working = false;
                // A section that was let go, a removed build, or an older result than the one drawn.
                if (PARTS.get(done.part().id) != done.part() || !s.near || done.generation() <= s.uploaded) continue;
                if (s.textured != null) s.textured.close();
                if (s.plain != null) s.plain.close();
                s.textured = s.plain = null;
                s.texturedCount = s.plainCount = 0;
                if (done.textured() != null) {
                    s.textured = RenderSystem.getDevice().createBuffer(
                            () -> "Minetecture ghost section", GpuBuffer.USAGE_VERTEX, done.textured().vertexBuffer());
                    s.texturedCount = done.textured().drawState().indexCount();
                }
                if (done.plain() != null) {
                    s.plain = RenderSystem.getDevice().createBuffer(
                            () -> "Minetecture ghost section boxes", GpuBuffer.USAGE_VERTEX, done.plain().vertexBuffer());
                    s.plainCount = done.plain().drawState().indexCount();
                }
                s.uploaded = done.generation();
                s.ready = true;
            } finally {
                done.close();
            }
        }
    }

    /** Frees every section. Render thread. */
    static void clear() {
        for (Part part : PARTS.values()) {
            for (Section s : part.sections.values()) s.free();
        }
        PARTS.clear();
        candidates.clear();
        partsVersion = -1;
        marked = true;
        Meshed done;
        while ((done = DONE.poll()) != null) done.close();
        viewVersion = -1;
    }

    /** All near sections are in step with the world, as far as we know. For tests and the status line. */
    static boolean settled() {
        if (IN_FLIGHT.get() > 0 || !DONE.isEmpty()) return false;
        for (Part part : PARTS.values()) {
            for (Section s : part.sections.values()) if (s.near && s.dirty) return false;
        }
        return true;
    }

    static int readyCount() {
        int count = 0;
        for (Part part : PARTS.values()) for (Section s : part.sections.values()) if (s.ready) count++;
        return count;
    }
}
