package app.minetecture.link.client.render;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.Schematic;
import app.minetecture.link.schematic.SchematicRegion;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The far view: the parts of a pinned build beyond the detailed ghosts, drawn as a
 * simple shell in each block's map color.
 *
 * <p>Only the build's outer faces are kept, and neighboring faces of the same color
 * are merged into one quad. The shell is built once per pin on a background thread
 * and stays on the graphics card, so a frame only issues a few draw calls. It is not
 * compared with the world, which can't be read where chunks aren't loaded. Its faces
 * sit slightly inside each block, so blocks already placed hide it.
 *
 * <p>The shell is cut into 16-block tiles, counted from the pin. Tiles near the
 * player are skipped, because the detailed ghosts cover exactly those tiles.
 *
 * <p>While only some layers are shown, each build gets a second, smaller shell of just
 * those layers. The full one is kept, so showing every layer again is instant.
 */
final class FarView {

    static final int TILE = 16;
    /** Largest number of merged faces kept, about 38 MB on the graphics card. */
    private static final int MAX_QUADS = 600_000;
    private static final int VERTEX_BYTES = DefaultVertexFormat.POSITION_COLOR.getVertexSize();
    /** How far inside a block each face sits. */
    private static final float INSET = 0.05f;

    /** Like the ghost boxes, but hidden behind blocks: depth test on, depth not written. */
    private static final RenderPipeline PIPELINE = GhostShaders.builder("pipeline/ghost_far", false, true)
            .withCull(true) // Only the faces turned toward you: a solid look, half the drawing.
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withDepthStencilState(Optional.of(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false)))
            .build();

    /**
     * Drawn first with no color, only depth, so the colored pass shows just the
     * nearest face of the shell and not the shell's faces behind it.
     */
    private static final RenderPipeline DEPTH_PIPELINE = GhostShaders.builder("pipeline/ghost_far_depth", false, true)
            .withCull(true)
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withColorTargetState(new ColorTargetState(Optional.empty(), 0))
            .withDepthStencilState(Optional.of(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), true)))
            .build();

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "Minetecture far view");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    /** A finished shell, waiting to be uploaded. Its mesh is closed after the upload. */
    private record Built(int generation, ByteBufferBuilder bytes, MeshData mesh, int[] tiles, int quads) {
    }

    private FarView() {
    }

    /** The layers to show along one axis, counted from the build's pin. */
    private record Layers(GhostView.Axis axis, int from, int to) {

        /** What the layer settings show of a build at its pin, or null for every layer. */
        static Layers of(ShownBuild build) {
            if (GhostView.mode() == GhostView.LayerMode.ALL) return null;
            GhostView.Axis axis = GhostView.axis();
            int pin = switch (axis) {
                case X -> build.pinX();
                case Y -> build.pinY();
                case Z -> build.pinZ();
            };
            int[] range = GhostView.layerRange(axis, pin - 100_000, pin + 100_000);
            return new Layers(axis, range[0] - pin, range[1] - pin);
        }

        /** True when any of the box from (x, y, z), {@code size} blocks along each side, shows. */
        boolean shows(int x, int y, int z, int size) {
            int at = switch (axis) {
                case X -> x;
                case Y -> y;
                case Z -> z;
            };
            return at <= to && at + size > from;
        }
    }

    /** One build's shell, kept per schematic so turning another build on or off doesn't touch it. */
    private static final class Shell {
        private volatile int generation;
        private Schematic builtFor;
        private long builtFilter;
        private Layers builtLayers;
        private final AtomicReference<Built> PENDING = new AtomicReference<>();

        private GpuBuffer vertices;
        /** Per tile: x, y, z (in tiles from the pin), first vertex, vertex count. */
        private int[] tiles = new int[0];


        /** The build's palettes as block states, read once per shell. */
        private List<BlockState[]> knownPalettes;

        /**
         * Starts building the shell when the build, its hidden blocks or the layers changed.
         * Moving the build keeps the shell: it is stored relative to the corner.
         */
        void update(ShownBuild shown, List<BlockState[]> given, Layers layers) {
            if (given != null) knownPalettes = given;
            List<BlockState[]> palettes = knownPalettes;
            if (shown == null) {
                if (builtFor != null) clear();
                return;
            }
            long filter = filterOf(shown.schematic());
            if (shown.schematic() == builtFor && filter == builtFilter && Objects.equals(layers, builtLayers)) return;
            builtFor = shown.schematic();
            builtFilter = filter;
            builtLayers = layers;
            int mine = ++generation;
            Schematic schematic = shown.schematic();
            boolean[][] hidden = hiddenOf(schematic);
            // Many layers at once are a big shell. While Page Up is held, wait for a pause
            // instead of building and uploading one for every step. One layer is quick.
            Executor worker = layers == null || layers.from() == layers.to() ? WORKER
                    : CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS, WORKER);
            CompletableFuture.runAsync(() -> {
                if (generation != mine) return; // Asked for something newer already.
                // Too many faces for a huge build: try again with 2- and then 4-block cells.
                Built built = null;
                for (int scale = 1; scale <= 4; scale *= 2) {
                    built = build(this, mine, schematic, palettes, hidden, layers, scale);
                    if (built == null || built.quads() < MAX_QUADS || scale == 4) break;
                    close(built);
                }
                if (built == null) return;
                Built old = PENDING.getAndSet(built);
                if (old != null) close(old);
                if (generation != mine) { // Cleared meanwhile, so nothing will pick it up.
                    Built late = PENDING.getAndSet(null);
                    if (late != null) close(late);
                }
            }, worker).exceptionally(error -> {
                MinetectureLink.LOGGER.warn("Couldn't build the far view", error);
                return null;
            });
        }

        /** Forgets the shell and frees its graphics memory. */
        void clear() {
            generation++;
            builtFor = null;
            Built old = PENDING.getAndSet(null);
            if (old != null) close(old);
            if (vertices != null) {
                vertices.close();
                vertices = null;
            }
            tiles = new int[0];
        }

        /** Uploads a finished shell. Runs on the render thread. */
        void prepare() {
            Built built = PENDING.getAndSet(null);
            if (built == null) return;
            if (built.generation() != generation) {
                close(built);
                return;
            }
            if (vertices != null) {
                vertices.close();
                vertices = null;
            }
            tiles = built.tiles();
            if (built.mesh() != null) {
                vertices = RenderSystem.getDevice().createBuffer(
                        () -> "Minetecture far view", GpuBuffer.USAGE_VERTEX, built.mesh().vertexBuffer());
            }
            close(built);
        }


        /**
         * Draws the tiles that {@code near} doesn't claim: the detailed ghosts draw
         * those. Consecutive tiles are drawn together, so this is a few dozen draw
         * calls at most.
         */
        void draw(RenderPass pass, Vec3 camera, BlockPos pin, String id, NearTiles near, float alpha) {
            if (vertices == null || tiles.length == 0 || alpha <= 0.002f) return;
            GpuBufferSlice transforms = GhostShaders.transform(pin, camera, alpha);
            RenderSystem.AutoStorageIndexBuffer quadIndices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);

            pass.pushDebugGroup(() -> "Minetecture far view");
            for (RenderPipeline pipeline : new RenderPipeline[] {DEPTH_PIPELINE, PIPELINE}) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()));
            GhostShaders.bind(pass);
            pass.setUniform("DynamicTransforms", transforms);
            int runStart = -1, runCount = 0;
            for (int i = 0; i <= tiles.length; i += 5) {
                boolean out = i == tiles.length || near.drawnNear(id, tiles[i], tiles[i + 1], tiles[i + 2]);
                if (!out) {
                    if (runStart < 0) runStart = tiles[i + 3];
                    runCount += tiles[i + 4];
                }
                if ((out || i + 5 >= tiles.length) && runCount > 0) {
                    pass.setVertexBuffer(0, vertices.slice((long) runStart * VERTEX_BYTES, (long) runCount * VERTEX_BYTES));
                    int indexCount = runCount / 4 * 6;
                    // getBuffer() first: growing past 65,535 corners changes type() to 32-bit indices.
                    GpuBuffer indices = quadIndices.getBuffer(indexCount);
                    pass.setIndexBuffer(indices, quadIndices.type());
                    pass.drawIndexed(indexCount, 1, 0, 0, 0);
                    runStart = -1;
                    runCount = 0;
                }
                if (out) {
                    runStart = -1;
                    runCount = 0;
                }
            }
            }
            pass.popDebugGroup();
        }

    }

    /** The shells of the shown builds, by placed build id. Used on the render thread only. */
    private static final Map<String, Shell> SHELLS = new HashMap<>();
    /** The same for the shown layers only. Empty while every layer is shown. */
    private static final Map<String, Shell> LAYER_SHELLS = new HashMap<>();
    /** Each shown build's corner, by placed build id, for drawing. */
    private static final Map<String, BlockPos> PINS = new HashMap<>();

    /**
     * Keeps one shell per shown build: new builds get theirs built in the background,
     * builds no longer shown are freed, and a build whose hidden blocks changed is
     * built again. Moving a build keeps its shell: shells are stored relative to the corner.
     */
    static void update(Map<String, ShownBuild> shown) {
        PINS.clear();
        for (Map.Entry<String, ShownBuild> part : shown.entrySet()) {
            ShownBuild build = part.getValue();
            PINS.put(part.getKey(), new BlockPos(build.pinX(), build.pinY(), build.pinZ()));
            Shell shell = SHELLS.computeIfAbsent(part.getKey(), id -> new Shell());
            shell.update(build, shell.builtFor == build.schematic() ? null : BuildComparison.palettesOf(build), null);
            Layers layers = Layers.of(build);
            if (layers != null) {
                LAYER_SHELLS.computeIfAbsent(part.getKey(), id -> new Shell()).update(build, shell.knownPalettes, layers);
            }
        }
        boolean all = GhostView.mode() == GhostView.LayerMode.ALL;
        LAYER_SHELLS.entrySet().removeIf(e -> {
            if (!all && shown.containsKey(e.getKey())) return false;
            e.getValue().clear();
            return true;
        });
        // A hidden build keeps its shell, so showing it again is instant. Only removed builds are freed.
        Set<String> placed = new HashSet<>();
        for (ShownBuilds.Placed p : ShownBuilds.placed()) placed.add(p.id());
        SHELLS.entrySet().removeIf(e -> {
            if (shown.containsKey(e.getKey()) || placed.contains(e.getKey())) return false;
            e.getValue().clear();
            return true;
        });
    }

    /** Forgets every shell and frees its graphics memory. */
    static void clear() {
        for (Shell shell : SHELLS.values()) shell.clear();
        for (Shell shell : LAYER_SHELLS.values()) shell.clear();
        SHELLS.clear();
        LAYER_SHELLS.clear();
        PINS.clear();
    }

    /** Uploads finished shells. Runs on the render thread. */
    static void prepare() {
        for (Shell shell : SHELLS.values()) shell.prepare();
        for (Shell shell : LAYER_SHELLS.values()) shell.prepare();
    }

    /** Which tiles of a build the detailed ghosts draw, in tiles from its pin. */
    interface NearTiles {
        boolean drawnNear(String id, int tx, int ty, int tz);
    }

    /** Draws every shell, leaving out the tiles that the detailed ghosts draw. */
    static void drawAll(RenderPass pass, Vec3 camera, float alpha, NearTiles near) {
        Map<String, Shell> shells = GhostView.mode() == GhostView.LayerMode.ALL ? SHELLS : LAYER_SHELLS;
        for (Map.Entry<String, Shell> e : shells.entrySet()) {
            BlockPos pin = PINS.get(e.getKey());
            if (pin == null) continue;
            e.getValue().draw(pass, camera, pin, e.getKey(), near, alpha);
        }
    }

    private static void close(Built built) {
        if (built.mesh() != null) built.mesh().close();
        built.bytes().close();
    }

    private static boolean[][] hiddenOf(Schematic schematic) {
        boolean[][] hidden = new boolean[schematic.regions().size()][];
        for (int r = 0; r < hidden.length; r++) {
            SchematicRegion region = schematic.regions().get(r);
            hidden[r] = new boolean[region.palette().size()];
            boolean all = GhostView.regionHidden(region.name());
            for (int i = 0; i < hidden[r].length; i++) {
                hidden[r][i] = all || GhostView.blockHidden(region.palette().get(i));
            }
        }
        return hidden;
    }

    private static long filterOf(Schematic schematic) {
        long hash = 1;
        for (boolean[] region : hiddenOf(schematic)) hash = hash * 31 + Arrays.hashCode(region);
        return hash;
    }

    /** The map color of each palette entry, 0 for nothing to draw. */
    private static int[] colorsOf(BlockState[] palette, boolean[] hidden) {
        int[] colors = new int[palette.length];
        for (int i = 0; i < palette.length; i++) {
            BlockState state = palette[i];
            if (state == null || state.isAir() || hidden[i]) continue;
            int col;
            try {
                col = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
            } catch (RuntimeException e) {
                col = 0;
            }
            if (col == 0) col = 0xA8C8DC; // Glass and others with no map color: pale blue.
            if (!state.getFluidState().isEmpty() && state.getBlock() instanceof LiquidBlock) {
                col = 0x4060E0;
            }
            colors[i] = col | 0xFF000000;
        }
        return colors;
    }

    private static Built build(Shell owner, int mine, Schematic schematic, List<BlockState[]> palettes, boolean[][] hidden, Layers layers, int scale) {
        record Tile(int x, int y, int z, int region) {
        }
        List<Tile> order = new ArrayList<>();
        List<int[]> corners = new ArrayList<>();
        List<int[]> colorTables = new ArrayList<>();
        for (int r = 0; r < schematic.regions().size(); r++) {
            SchematicRegion region = schematic.regions().get(r);
            // Pin-relative lowest corner: a negative size grows toward minus.
            int cx = region.x() + Math.min(0, region.sizeX() + 1);
            int cy = region.y() + Math.min(0, region.sizeY() + 1);
            int cz = region.z() + Math.min(0, region.sizeZ() + 1);
            corners.add(new int[]{cx, cy, cz});
            colorTables.add(colorsOf(palettes.get(r), hidden[r]));
            for (int tx = Math.floorDiv(cx, TILE); tx <= Math.floorDiv(cx + Math.abs(region.sizeX()) - 1, TILE); tx++) {
                for (int ty = Math.floorDiv(cy, TILE); ty <= Math.floorDiv(cy + Math.abs(region.sizeY()) - 1, TILE); ty++) {
                    for (int tz = Math.floorDiv(cz, TILE); tz <= Math.floorDiv(cz + Math.abs(region.sizeZ()) - 1, TILE); tz++) {
                        if (layers != null && !layers.shows(tx * TILE, ty * TILE, tz * TILE, TILE)) continue;
                        order.add(new Tile(tx, ty, tz, r));
                    }
                }
            }
        }
        // x, then z, then y: the near tiles then split the list into the fewest runs.
        order.sort(Comparator.comparingInt(Tile::x).thenComparingInt(Tile::z).thenComparingInt(Tile::y));

        int quadsGuess = Math.min(MAX_QUADS, 65_536);
        ByteBufferBuilder bytes = new ByteBufferBuilder(quadsGuess * 4 * VERTEX_BYTES);
        BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_COLOR);
        int[] tileTable = new int[order.size() * 5];
        int written = 0, quads = 0;
        int n = TILE / scale;
        int p = n + 2;
        int[] cells = new int[p * p * p];
        int[] mask = new int[n * n];
        boolean full = false;
        int at = 0;
        for (Tile tile : order) {
            if (owner.generation != mine) {
                bytes.close();
                return null;
            }
            SchematicRegion region = schematic.regions().get(tile.region());
            int[] corner = corners.get(tile.region());
            int[] colors = colorTables.get(tile.region());
            int sx = Math.abs(region.sizeX()), sy = Math.abs(region.sizeY()), sz = Math.abs(region.sizeZ());
            int ox = tile.x() * TILE, oy = tile.y() * TILE, oz = tile.z() * TILE;
            // The tile's colors, with a one-block border from its neighbors.
            boolean any = false;
            for (int y = 0; y < p; y++) {
                for (int z = 0; z < p; z++) {
                    for (int x = 0; x < p; x++) {
                        // A cell of scale^3 blocks takes the first block found in it.
                        int bx = ox + (x - 1) * scale - corner[0], by = oy + (y - 1) * scale - corner[1];
                        int bz = oz + (z - 1) * scale - corner[2];
                        int color = 0;
                        search:
                        for (int dy = scale - 1; dy >= 0; dy--) { // From the top: roofs win over floors.
                            for (int dz = 0; dz < scale; dz++) {
                                for (int dx = 0; dx < scale; dx++) {
                                    int lx = bx + dx, ly = by + dy, lz = bz + dz;
                                    if (lx < 0 || ly < 0 || lz < 0 || lx >= sx || ly >= sy || lz >= sz) continue;
                                    if (layers != null && !layers.shows(lx + corner[0], ly + corner[1], lz + corner[2], 1)) continue;
                                    int index = region.paletteIndexAt(lx, ly, lz);
                                    if (index >= 0 && index < colors.length && colors[index] != 0) {
                                        color = colors[index];
                                        break search;
                                    }
                                }
                            }
                        }
                        cells[(y * p + z) * p + x] = color;
                        if (color != 0 && x > 0 && y > 0 && z > 0 && x <= n && y <= n && z <= n) any = true;
                    }
                }
            }
            int first = written;
            if (any && !full) {
                int before = quads;
                quads += mesh(builder, cells, mask, n, scale, ox, oy, oz, MAX_QUADS - quads);
                written += (quads - before) * 4;
                if (quads >= MAX_QUADS) {
                    full = true;
                    if (scale == 4) MinetectureLink.LOGGER.warn("Far view of {} stopped at {} faces", schematic.name(), MAX_QUADS);
                }
            }
            tileTable[at] = tile.x();
            tileTable[at + 1] = tile.y();
            tileTable[at + 2] = tile.z();
            tileTable[at + 3] = first;
            tileTable[at + 4] = written - first;
            at += 5;
        }
        MeshData mesh = builder.build();
        return new Built(mine, bytes, mesh, tileTable, quads);
    }

    /**
     * Writes the merged outer faces of one tile. {@code cells} is (TILE + 2)^3 colors
     * with a border; a face is outer when the cell beside it is empty.
     *
     * @return the number of quads written
     */
    private static int mesh(BufferBuilder out, int[] cells, int[] mask, int n, int scale, int ox, int oy, int oz, int room) {
        int p = n + 2;
        int quads = 0;
        // d: 0 = y, 1 = z, 2 = x. For each side, u and v are the other two axes.
        for (int side = 0; side < 6 && quads < room; side++) {
            int d = side / 2;          // up/down -> y, north/south -> z, west/east -> x
            boolean positive = side == 0 || side == 3 || side == 5; // up, south, east
            for (int layer = 1; layer <= n && quads < room; layer++) {
                for (int v = 0; v < n; v++) {
                    for (int u = 0; u < n; u++) {
                        int[] c = coords(d, layer, u + 1, v + 1);
                        int here = cells[(c[1] * p + c[2]) * p + c[0]];
                        int color = 0;
                        if (here != 0) {
                            int step = positive ? 1 : -1;
                            int nx = c[0] + (d == 2 ? step : 0), ny = c[1] + (d == 0 ? step : 0), nz = c[2] + (d == 1 ? step : 0);
                            if (cells[(ny * p + nz) * p + nx] == 0) color = here;
                        }
                        mask[v * n + u] = color;
                    }
                }
                // Greedy merge: grow each face right, then down, while the color matches.
                for (int v = 0; v < n && quads < room; v++) {
                    for (int u = 0; u < n && quads < room; ) {
                        int color = mask[v * n + u];
                        if (color == 0) {
                            u++;
                            continue;
                        }
                        int w = 1;
                        while (u + w < n && mask[v * n + u + w] == color) w++;
                        int h = 1;
                        grow:
                        while (v + h < n) {
                            for (int k = 0; k < w; k++) {
                                if (mask[(v + h) * n + u + k] != color) break grow;
                            }
                            h++;
                        }
                        for (int dv = 0; dv < h; dv++) {
                            Arrays.fill(mask, (v + dv) * n + u, (v + dv) * n + u + w, 0);
                        }
                        quad(out, d, positive, scale, ox, oy, oz, layer - 1, u, v, w, h, color); // The ghost shader shades each face.
                        quads++;
                        u += w;
                    }
                }
            }
        }
        return quads;
    }

    /** Cell coordinates (x, y, z) in the bordered tile for axis d at a layer and (u, v). */
    private static int[] coords(int d, int layer, int u, int v) {
        return switch (d) {
            case 0 -> new int[]{u, layer, v};  // y layer: u = x, v = z
            case 1 -> new int[]{u, v, layer};  // z layer: u = x, v = y
            default -> new int[]{layer, v, u}; // x layer: u = z, v = y
        };
    }

    private static void quad(BufferBuilder out, int d, boolean positive, int scale, int ox, int oy, int oz,
                             int layer, int u, int v, int w, int h, int color) {
        float plane = positive ? (layer + 1) * scale - INSET : layer * scale + INSET;
        float u0 = u * scale, u1 = (u + w) * scale, v0 = v * scale, v1 = (v + h) * scale;
        float[][] corners = new float[4][];
        float[][] uv = {{u0, v0}, {u1, v0}, {u1, v1}, {u0, v1}};
        for (int i = 0; i < 4; i++) {
            float a = uv[i][0], b = uv[i][1];
            corners[i] = switch (d) {
                case 0 -> new float[]{ox + a, oy + plane, oz + b};
                case 1 -> new float[]{ox + a, oy + b, oz + plane};
                default -> new float[]{ox + plane, oy + b, oz + a};
            };
        }
        // Counter-clockwise seen from outside, so culling keeps the outer side. The order
        // above faces -y, +z and -x; the other three sides go the other way round.
        boolean reverse = (d == 0 && positive) || (d == 1 && !positive) || (d == 2 && positive);
        for (int i = 0; i < 4; i++) {
            float[] corner = corners[reverse ? 3 - i : i];
            out.addVertex(corner[0], corner[1], corner[2]).setColor(color);
        }
    }
}
