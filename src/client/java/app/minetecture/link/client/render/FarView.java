package app.minetecture.link.client.render;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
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
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
 */
final class FarView {

    static final int TILE = 16;
    /** Largest number of merged faces kept, about 38 MB on the graphics card. */
    private static final int MAX_QUADS = 600_000;
    private static final int VERTEX_BYTES = DefaultVertexFormat.POSITION_COLOR.getVertexSize();
    /** How far inside a block each face sits. */
    private static final float INSET = 0.05f;

    /** Like the ghost boxes, but hidden behind blocks: depth test on, depth not written. */
    private static final RenderPipeline PIPELINE = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath(MinetectureLink.MOD_ID, "pipeline/ghost_far"))
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withVertexShader("core/position_color")
            .withFragmentShader("core/position_color")
            .withCull(true) // Only the faces turned toward you: a solid look, half the drawing.
            .withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR)
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withDepthStencilState(Optional.of(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false)))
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

    private static volatile int generation;
    private static Schematic builtFor;
    private static long builtFilter;
    private static final java.util.concurrent.atomic.AtomicReference<Built> PENDING = new java.util.concurrent.atomic.AtomicReference<>();

    private static GpuBuffer vertices;
    /** Per tile: x, y, z (in tiles from the pin), first vertex, vertex count. */
    private static int[] tiles = new int[0];

    private FarView() {
    }

    /** The lowest pin-relative block of the near tiles around {@code p}, along one axis. */
    static int nearLow(int p, int range) {
        return Math.floorDiv(p - range, TILE) * TILE;
    }

    /** The highest pin-relative block of the near tiles around {@code p}, along one axis. */
    static int nearHigh(int p, int range) {
        return Math.floorDiv(p + range, TILE) * TILE + TILE - 1;
    }

    /**
     * Starts building the shell when the pinned build or its hidden blocks changed.
     * Moving the pin keeps the shell: it is stored relative to the pin.
     */
    static void update(ShownBuild shown, List<BlockState[]> palettes) {
        if (shown == null) {
            if (builtFor != null) clear();
            return;
        }
        long filter = filterOf(shown.schematic());
        if (shown.schematic() == builtFor && filter == builtFilter) return;
        builtFor = shown.schematic();
        builtFilter = filter;
        int mine = ++generation;
        Schematic schematic = shown.schematic();
        boolean[][] hidden = hiddenOf(schematic);
        CompletableFuture.runAsync(() -> {
            // Too many faces for a huge build: try again with 2- and then 4-block cells.
            Built built = null;
            for (int scale = 1; scale <= 4; scale *= 2) {
                built = build(mine, schematic, palettes, hidden, scale);
                if (built == null || built.quads() < MAX_QUADS || scale == 4) break;
                close(built);
            }
            if (built == null) return;
            Built old = PENDING.getAndSet(built);
            if (old != null) close(old);
        }, WORKER).exceptionally(error -> {
            MinetectureLink.LOGGER.warn("Couldn't build the far view", error);
            return null;
        });
    }

    /** Forgets the shell and frees its graphics memory. */
    static void clear() {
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
    static void prepare() {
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
     * Draws every tile outside the near tiles around {@code near}, a pin-relative block.
     * Consecutive tiles are drawn together, so this is a few dozen draw calls at most.
     */
    static void draw(RenderPass pass, Vec3 camera, BlockPos pin, BlockPos near, int range, float alpha) {
        if (vertices == null || tiles.length == 0 || near == null) return;
        int lowX = Math.floorDiv(nearLow(near.getX(), range), TILE), highX = Math.floorDiv(nearHigh(near.getX(), range), TILE);
        int lowY = Math.floorDiv(nearLow(near.getY(), range), TILE), highY = Math.floorDiv(nearHigh(near.getY(), range), TILE);
        int lowZ = Math.floorDiv(nearLow(near.getZ(), range), TILE), highZ = Math.floorDiv(nearHigh(near.getZ(), range), TILE);

        Matrix4f modelView = RenderSystem.getModelViewMatrixCopy().translate(
                (float) (pin.getX() - camera.x), (float) (pin.getY() - camera.y), (float) (pin.getZ() - camera.z));
        GpuBufferSlice transforms = RenderSystem.getDynamicUniforms().writeTransform(
                modelView, new Vector4f(1f, 1f, 1f, alpha), new Vector3f(), new Matrix4f());
        RenderSystem.AutoStorageIndexBuffer quadIndices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);

        pass.pushDebugGroup(() -> "Minetecture far view");
        pass.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE, pass.activeSubpass()));
        RenderSystem.bindDefaultUniforms(pass);
        pass.setUniform("DynamicTransforms", transforms);
        int runStart = -1, runCount = 0;
        for (int i = 0; i <= tiles.length; i += 5) {
            boolean skip = i == tiles.length
                    || (tiles[i] >= lowX && tiles[i] <= highX && tiles[i + 1] >= lowY && tiles[i + 1] <= highY
                    && tiles[i + 2] >= lowZ && tiles[i + 2] <= highZ);
            if (!skip) {
                if (runStart < 0) runStart = tiles[i + 3];
                runCount += tiles[i + 4];
            }
            if ((skip || i + 5 >= tiles.length) && runCount > 0) {
                pass.setVertexBuffer(0, vertices.slice((long) runStart * VERTEX_BYTES, (long) runCount * VERTEX_BYTES));
                int indexCount = runCount / 4 * 6;
                // getBuffer() first: growing past 65,535 corners changes type() to 32-bit indices.
                GpuBuffer indices = quadIndices.getBuffer(indexCount);
                pass.setIndexBuffer(indices, quadIndices.type());
                pass.drawIndexed(indexCount, 1, 0, 0, 0);
                runStart = -1;
                runCount = 0;
            }
            if (skip) {
                runStart = -1;
                runCount = 0;
            }
        }
        pass.popDebugGroup();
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
            if (!state.getFluidState().isEmpty() && state.getBlock() instanceof net.minecraft.world.level.block.LiquidBlock) {
                col = 0x4060E0;
            }
            colors[i] = col | 0xFF000000;
        }
        return colors;
    }

    // Shading per side, so the shell reads as a solid shape: up, down, north, south, west, east.
    private static final float[] SHADE = {1f, 0.55f, 0.8f, 0.8f, 0.65f, 0.65f};

    private static Built build(int mine, Schematic schematic, List<BlockState[]> palettes, boolean[][] hidden, int scale) {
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
            if (generation != mine) {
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
                        quad(out, d, positive, scale, ox, oy, oz, layer - 1, u, v, w, h, shade(color, SHADE[side]));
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

    private static int shade(int argb, float f) {
        int r = (int) (((argb >> 16) & 0xFF) * f), g = (int) (((argb >> 8) & 0xFF) * f), b = (int) ((argb & 0xFF) * f);
        return 0xFF000000 | r << 16 | g << 8 | b;
    }
}
