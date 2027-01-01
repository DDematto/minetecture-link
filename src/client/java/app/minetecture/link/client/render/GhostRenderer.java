package app.minetecture.link.client.render;

import app.minetecture.link.client.select.Selection;
import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.mixin.client.RenderPassAccessor;
import app.minetecture.link.settings.Settings;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelTranslucentRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Draws ghost blocks: see-through boxes that show where a build's blocks go.
 *
 * <p>The detailed ghosts near you come from {@link GhostSections}, which compares
 * and meshes each 16-block section of a build only when it may have changed. The
 * far view ({@link FarView}) draws every section that isn't detailed.
 *
 * <p>Minecraft splits each frame in two. "Extraction" collects what to draw and may
 * read the world. "Drawing" sends that to the graphics card and must not touch the
 * world. This class follows the same split, in three steps per frame:
 * <ol>
 *   <li>{@link #extract}: pick the near sections and copy the world around the changed ones</li>
 *   <li>{@link #prepare}: upload the sections that workers finished meshing</li>
 *   <li>{@link #draw}: draw what is uploaded</li>
 * </ol>
 *
 * <p>Ghosts are drawn with the level, right after water and stained glass. Two things replace
 * how the level draws those, and then the ghosts get a render pass of their own a little later:
 * <ul>
 *   <li>The Improved Transparency setting: once see-through things are done. Not later, because
 *       Minecraft wipes the level's depth before it draws labels that show through walls.</li>
 *   <li>A shader pack: once the pack has finished its picture, or it would paint over them.</li>
 * </ul>
 *
 * <p>The builds come from {@link ShownBuilds}.
 *
 * <p>Based on Fabric's guide: <a href="https://docs.fabricmc.net/develop/rendering/world">Rendering in the World</a>
 */
public final class GhostRenderer {

    private static final float DEPTH_BIAS = 1f; // Reversed depth: positive pulls the ghost toward the camera.
    /** The color pass: tested against depth, writes none, so equal depths from the first pass pass. */
    private static final DepthStencilState COLOR_DEPTH = new DepthStencilState(
            DepthStencilState.DEFAULT.depthTest(), false, DEPTH_BIAS, DEPTH_BIAS);

    /** Textured ghosts: the blocks' own look from the block atlas, see-through. */
    private static final RenderPipeline TEXTURED_PIPELINE = GhostShaders.builder("pipeline/ghost_textured", true, false)
            .withCull(false)
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withDepthStencilState(Optional.of(COLOR_DEPTH))
            .build();

    /** Flat colored ghosts: see-through, both sides of every face, hidden behind real blocks. */
    private static final RenderPipeline GHOST_PIPELINE = GhostShaders.builder("pipeline/ghost_box", false, false)
            .withCull(false)
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withDepthStencilState(Optional.of(COLOR_DEPTH))
            .build();

    /**
     * Ghosts are drawn twice. First only into the depth buffer, then in color where
     * they are the nearest thing. So a ghost hides the ghosts behind it, and real
     * blocks hide ghosts, which makes depth easy to read. The small bias pulls ghosts
     * forward, so a ghost on a wrong block still shows over that block's faces.
     */
    private static RenderPipeline depthOnly(boolean textured, String name) {
        return GhostShaders.builder(name, textured, false)
                .withCull(false)
                .withPrimitiveTopology(PrimitiveTopology.QUADS)
                .withColorTargetState(new ColorTargetState(Optional.empty(), 0)) // Writes no color.
                .withDepthStencilState(Optional.of(new DepthStencilState(
                        DepthStencilState.DEFAULT.depthTest(), true, DEPTH_BIAS, DEPTH_BIAS)))
                .build();
    }

    private static final RenderPipeline TEXTURED_DEPTH = depthOnly(true, "pipeline/ghost_textured_depth");
    private static final RenderPipeline GHOST_DEPTH = depthOnly(false, "pipeline/ghost_box_depth");

    // Plain boxes look heavier than textures at the same opacity, so they get a bit less.
    private static final float BOX_OPACITY = 0.8f;

    // One bit per side of a box. GhostBox.faces adds up the sides to draw,
    // so UP | NORTH means "only the top and north faces".
    static final int SOUTH = 1;      // +z
    static final int NORTH = 1 << 1; // -z
    static final int WEST = 1 << 2;  // -x
    static final int EAST = 1 << 3;  // +x
    static final int UP = 1 << 4;    // +y
    static final int DOWN = 1 << 5;  // -y

    /** The selection outline, rebuilt when {@link Selection#version()} changes. */
    private static GpuBuffer selectionVertices;
    private static int selectionIndexCount;
    private static int selectionVersion = -1;
    private static BlockPos selectionOrigin;

    private GhostRenderer() {
        // Holder for static methods only.
    }

    /**
     * One ghost block, 1 x 1 x 1, at a world block position.
     *
     * @param x     world x of the box's lowest corner
     * @param y     world y of the box's lowest corner
     * @param z     world z of the box's lowest corner
     * @param faces the sides to draw, as bits ({@link #SOUTH}, {@link #NORTH} and so on)
     * @param color the color to draw it in, as AARRGGBB
     */
    record GhostBox(int x, int y, int z, int faces, int color, BlockState state) {
    }

    /** The bit for one side of a box. */
    static int bitOf(Direction side) {
        return switch (side) {
            case SOUTH -> SOUTH;
            case NORTH -> NORTH;
            case WEST -> WEST;
            case EAST -> EAST;
            case UP -> UP;
            case DOWN -> DOWN;
        };
    }

    /**
     * What textured ghosts are drawn with: white, and the status in the alpha channel. The
     * ghost shader reads it there and washes the texture with the status's color, blue for
     * missing, orange for a wrong state.
     */
    static int textureTint(int boxColor) {
        return boxColor == BuildComparison.PLACE_COLOR ? 0xFFFFFFFF : 0x55FFFFFF;
    }

    /** The color of a box that only shows its edges: the ghost shader leaves out the rest. */
    static int edgeOnly(int boxColor) {
        return (boxColor & 0xFFFFFF) | 0x02000000;
    }

    /**
     * Called once from MinetectureLinkClient while the game starts: compare and pick
     * sections while the world may be read, upload before drawing, draw after
     * see-through terrain.
     */
    public static void register() {
        LevelExtractionEvents.END_EXTRACTION.register(context -> extract());
        LevelRenderEvents.BEFORE_RENDER_PASS.register(context -> prepare());
        LevelRenderEvents.AFTER_TRANSLUCENT_TERRAIN.register(GhostRenderer::afterTranslucentTerrain);
        // A chunk sent again, with no unload first, replaces its blocks without block updates.
        ClientChunkEvents.CHUNK_LOAD.register(
                (level, chunk) -> GhostSections.chunkLoaded(chunk.getPos().getMinBlockX(), chunk.getPos().getMinBlockZ()));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            EasyPlace.tick(client);
            if (client.level == null && !GhostSections.parts().isEmpty()) {
                // Left the world. prepare() doesn't run without one, so free the memory here.
                GhostSections.clear();
                FarView.clear();
                EasyPlace.forget();
            }
        });
    }

    /** When ghosts that couldn't be drawn with the level are drawn instead. */
    private enum Later { NO, BEFORE_LABELS, AFTER_SHADERS }

    private static Later later = Later.NO;
    /** The view the level was drawn with, kept for {@link #drawLater}. */
    private static Vec3 drawnCamera;
    private static Matrix4f drawnModelView;
    private static GpuBufferSlice drawnProjection;

    /** See {@link GhostSections#checkEveryBlock}. */
    public static List<String> checkEveryBlock() {
        return GhostSections.checkEveryBlock(Minecraft.getInstance());
    }

    /** A block changed in the world (see ClientLevelMixin): its section is compared again. */
    public static void blockChanged(BlockPos pos) {
        GhostSections.blockChanged(pos);
    }

    /** The placed builds last given to the far view, so it is told only about changes. */
    private static int farVersion = -1;
    private static int farViewVersion = -1;

    private static void extract() {
        Minecraft client = Minecraft.getInstance();
        if (client.level == null || client.player == null) return;
        GhostSections.update(client);
        if (ShownBuilds.version() != farVersion || GhostView.version() != farViewVersion) {
            farVersion = ShownBuilds.version();
            farViewVersion = GhostView.version();
            FarView.update(shownParts()); // Rebuilds only builds that are new or whose hidden blocks or layers changed.
        }
    }

    private static void prepare() {
        prepareSelection();
        FarView.prepare();
        GhostSections.upload();
    }

    /** Each shown build on its own, by its id, with its own corner. */
    private static Map<String, ShownBuild> shownParts() {
        Map<String, ShownBuild> parts = new LinkedHashMap<>();
        for (ShownBuilds.Placed placed : ShownBuilds.placed()) {
            if (placed.on()) parts.put(placed.id(), placed.build());
        }
        return parts;
    }

    /** Draws the selection box and the ghosts with the level, or notes the view to draw them later. */
    private static void afterTranslucentTerrain(LevelTranslucentRenderContext context) {
        RenderPass pass = context.renderPass();
        Vec3 camera = context.levelState().cameraRenderState.pos;
        // A shader pack swaps Minecraft's render pass for its own and closes this one.
        boolean closed = pass instanceof RenderPassAccessor accessor && accessor.minetecture$isClosed();
        if (context.oitStage() == null && !closed) {
            later = Later.NO;
            drawSelection(pass, camera);
            drawGhosts(pass, camera);
            return;
        }
        later = closed ? Later.AFTER_SHADERS : Later.BEFORE_LABELS;
        // A shader pack may have changed both, and Minecraft puts the matrix back before drawLater().
        drawnCamera = camera;
        drawnModelView = RenderSystem.getModelViewMatrixCopy();
        drawnProjection = RenderSystem.getProjectionMatrixBuffer();
    }

    /** Improved Transparency is done, and labels are next. Called by LevelRendererMixin. */
    public static void beforeLabels() {
        if (later == Later.BEFORE_LABELS) drawLater();
    }

    /** The level is done, with any shader pack's last step, and the hand is next. Called by GameRendererMixin. */
    public static void afterLevel() {
        if (later == Later.AFTER_SHADERS) drawLater();
    }

    /** Draws the selection box and the ghosts in a render pass of their own. */
    private static void drawLater() {
        later = Later.NO;
        Vec3 camera = drawnCamera;
        RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        if (selectionVertices == null && !(GhostView.visible() && ShownBuilds.current().isPresent())) return;
        RenderSystem.backupProjectionMatrix();
        RenderSystem.setProjectionMatrix(drawnProjection, ProjectionType.PERSPECTIVE);
        RenderSystem.getModelViewStack().pushMatrix().set(drawnModelView);
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "Minetecture ghosts", RenderPassLayouts.COLOR_DEPTH, target.getColorTextureView(), Optional.empty(),
                target.getDepthTextureView(), OptionalDouble.empty())) {
            drawSelection(pass, camera);
            drawGhosts(pass, camera);
        } finally {
            RenderSystem.getModelViewStack().popMatrix();
            RenderSystem.restoreProjectionMatrix();
        }
    }

    /** First the detailed sections (depth, then color), then the far view, which their depth hides. */
    private static void drawGhosts(RenderPass pass, Vec3 camera) {
        if (!GhostView.visible()) return;
        float opacity = (float) Settings.ghostOpacity();
        if (opacity <= 0.002f) return;
        RenderSystem.AutoStorageIndexBuffer quadIndices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        TextureHandle atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
        pass.pushDebugGroup(() -> "Minetecture ghosts");
        for (GhostSections.Part part : GhostSections.parts().values()) {
            BlockPos pin = new BlockPos(part.pinX(), part.pinY(), part.pinZ());
            GpuBufferSlice plainTransform = GhostShaders.transform(pin, camera, opacity * BOX_OPACITY);
            GpuBufferSlice texturedTransform = GhostShaders.transform(pin, camera, opacity);
            for (boolean depthPass : new boolean[] {true, false}) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(depthPass ? TEXTURED_DEPTH : TEXTURED_PIPELINE, pass.activeSubpass()));
                GhostShaders.bind(pass);
                pass.setUniform("DynamicTransforms", texturedTransform);
                pass.setUniform("Sampler0", atlas.textureView(), atlas.sampler());
                for (GhostSections.Section s : part.sections.values()) {
                    if (s.textured == null) continue;
                    pass.setVertexBuffer(0, s.textured.slice());
                    // getBuffer() first: growing past 65,535 corners changes type() to 32-bit indices.
                    GpuBuffer indices = quadIndices.getBuffer(s.texturedCount);
                    pass.setIndexBuffer(indices, quadIndices.type());
                    pass.drawIndexed(s.texturedCount, 1, 0, 0, 0);
                }
                pass.setPipeline(RenderSystem.getCompiledPipeline(depthPass ? GHOST_DEPTH : GHOST_PIPELINE, pass.activeSubpass()));
                GhostShaders.bind(pass);
                pass.setUniform("DynamicTransforms", plainTransform);
                for (GhostSections.Section s : part.sections.values()) {
                    if (s.plain == null) continue;
                    pass.setVertexBuffer(0, s.plain.slice());
                    GpuBuffer indices = quadIndices.getBuffer(s.plainCount);
                    pass.setIndexBuffer(indices, quadIndices.type());
                    pass.drawIndexed(s.plainCount, 1, 0, 0, 0);
                }
            }
        }
        pass.popDebugGroup();
        // The far view last: the detailed ghosts' depth hides the far shell behind them.
        FarView.drawAll(pass, camera, opacity, GhostSections::drawnNear);
    }

    /** Uploads the selection outline when it changed: see-through faces and solid edges. */
    private static void prepareSelection() {
        if (Selection.version() == selectionVersion) return;
        selectionVersion = Selection.version();
        if (selectionVertices != null) {
            selectionVertices.close();
            selectionVertices = null;
        }
        selectionIndexCount = 0;
        if (!Selection.active() || (Selection.first() == null && Selection.second() == null)) return;
        BlockPos a = Selection.first() != null ? Selection.first() : Selection.second();
        BlockPos b = Selection.second() != null ? Selection.second() : Selection.first();
        BlockPos min = new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()));
        float sx = Math.abs(a.getX() - b.getX()) + 1, sy = Math.abs(a.getY() - b.getY()) + 1, sz = Math.abs(a.getZ() - b.getZ()) + 1;
        selectionOrigin = min;
        try (ByteBufferBuilder bytes = new ByteBufferBuilder(16 * 1024)) {
            BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_COLOR);
            float e = 0.02f; // Just outside the blocks, so the faces never flicker against them.
            cuboid(builder, -e, -e, -e, sx + e, sy + e, sz + e, 0x3010B981);
            float t = 0.06f;
            float[][] edges = {
                    {-t, -t, -t, sx + t, t, t}, {-t, sy - t, -t, sx + t, sy + t, t},
                    {-t, -t, sz - t, sx + t, t, sz + t}, {-t, sy - t, sz - t, sx + t, sy + t, sz + t},
                    {-t, -t, -t, t, sy + t, t}, {sx - t, -t, -t, sx + t, sy + t, t},
                    {-t, -t, sz - t, t, sy + t, sz + t}, {sx - t, -t, sz - t, sx + t, sy + t, sz + t},
                    {-t, -t, -t, t, t, sz + t}, {sx - t, -t, -t, sx + t, t, sz + t},
                    {-t, sy - t, -t, t, sy + t, sz + t}, {sx - t, sy - t, -t, sx + t, sy + t, sz + t}};
            for (float[] edge : edges) {
                cuboid(builder, edge[0], edge[1], edge[2], edge[3], edge[4], edge[5], 0xFF10B981);
            }
            try (MeshData mesh = builder.build()) {
                if (mesh == null) return;
                selectionVertices = RenderSystem.getDevice().createBuffer(
                        () -> "Minetecture selection", GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
                selectionIndexCount = mesh.drawState().indexCount();
            }
        }
    }

    /** Writes all six faces of a box from (x0, y0, z0) to (x1, y1, z1). */
    private static void cuboid(VertexConsumer v, float x0, float y0, float z0, float x1, float y1, float z1, int c) {
        v.addVertex(x0, y0, z1).setColor(c); v.addVertex(x1, y0, z1).setColor(c);
        v.addVertex(x1, y1, z1).setColor(c); v.addVertex(x0, y1, z1).setColor(c);
        v.addVertex(x1, y0, z0).setColor(c); v.addVertex(x0, y0, z0).setColor(c);
        v.addVertex(x0, y1, z0).setColor(c); v.addVertex(x1, y1, z0).setColor(c);
        v.addVertex(x0, y0, z0).setColor(c); v.addVertex(x0, y0, z1).setColor(c);
        v.addVertex(x0, y1, z1).setColor(c); v.addVertex(x0, y1, z0).setColor(c);
        v.addVertex(x1, y0, z1).setColor(c); v.addVertex(x1, y0, z0).setColor(c);
        v.addVertex(x1, y1, z0).setColor(c); v.addVertex(x1, y1, z1).setColor(c);
        v.addVertex(x0, y1, z1).setColor(c); v.addVertex(x1, y1, z1).setColor(c);
        v.addVertex(x1, y1, z0).setColor(c); v.addVertex(x0, y1, z0).setColor(c);
        v.addVertex(x0, y0, z0).setColor(c); v.addVertex(x1, y0, z0).setColor(c);
        v.addVertex(x1, y0, z1).setColor(c); v.addVertex(x0, y0, z1).setColor(c);
    }

    /**
     * Writes the visible faces of one 1 x 1 x 1 box, with 4 corners each.
     *
     * @param minX  lowest corner's x, relative to the mesh's origin (same for minY and minZ)
     * @param faces the sides to write; a side whose bit isn't set is skipped
     * @param color the color of every face, as AARRGGBB
     */
    static void addBox(VertexConsumer vertices, float minX, float minY, float minZ, int faces, int color) {
        float maxX = minX + 1;
        float maxY = minY + 1;
        float maxZ = minZ + 1;

        // South face (+z)
        if ((faces & SOUTH) != 0) {
            vertices.addVertex(minX, minY, maxZ).setColor(color);
            vertices.addVertex(maxX, minY, maxZ).setColor(color);
            vertices.addVertex(maxX, maxY, maxZ).setColor(color);
            vertices.addVertex(minX, maxY, maxZ).setColor(color);
        }

        // North face (-z)
        if ((faces & NORTH) != 0) {
            vertices.addVertex(maxX, minY, minZ).setColor(color);
            vertices.addVertex(minX, minY, minZ).setColor(color);
            vertices.addVertex(minX, maxY, minZ).setColor(color);
            vertices.addVertex(maxX, maxY, minZ).setColor(color);
        }

        // West face (-x)
        if ((faces & WEST) != 0) {
            vertices.addVertex(minX, minY, minZ).setColor(color);
            vertices.addVertex(minX, minY, maxZ).setColor(color);
            vertices.addVertex(minX, maxY, maxZ).setColor(color);
            vertices.addVertex(minX, maxY, minZ).setColor(color);
        }

        // East face (+x)
        if ((faces & EAST) != 0) {
            vertices.addVertex(maxX, minY, maxZ).setColor(color);
            vertices.addVertex(maxX, minY, minZ).setColor(color);
            vertices.addVertex(maxX, maxY, minZ).setColor(color);
            vertices.addVertex(maxX, maxY, maxZ).setColor(color);
        }

        // Top face (+y)
        if ((faces & UP) != 0) {
            vertices.addVertex(minX, maxY, maxZ).setColor(color);
            vertices.addVertex(maxX, maxY, maxZ).setColor(color);
            vertices.addVertex(maxX, maxY, minZ).setColor(color);
            vertices.addVertex(minX, maxY, minZ).setColor(color);
        }

        // Bottom face (-y)
        if ((faces & DOWN) != 0) {
            vertices.addVertex(minX, minY, minZ).setColor(color);
            vertices.addVertex(maxX, minY, minZ).setColor(color);
            vertices.addVertex(maxX, minY, maxZ).setColor(color);
            vertices.addVertex(minX, minY, maxZ).setColor(color);
        }
    }

    /** Draws the selection outline at full strength: it is a tool, not a ghost. */
    private static void drawSelection(RenderPass pass, Vec3 camera) {
        if (selectionVertices == null || selectionOrigin == null) return;
        GpuBufferSlice transforms = GhostShaders.transform(selectionOrigin, camera, 1f);
        RenderSystem.AutoStorageIndexBuffer quadIndices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        pass.pushDebugGroup(() -> "Minetecture selection");
        pass.setPipeline(RenderSystem.getCompiledPipeline(GHOST_PIPELINE, pass.activeSubpass()));
        GhostShaders.bind(pass);
        pass.setUniform("DynamicTransforms", transforms);
        pass.setVertexBuffer(0, selectionVertices.slice());
        GpuBuffer indices = quadIndices.getBuffer(selectionIndexCount);
        pass.setIndexBuffer(indices, quadIndices.type());
        pass.drawIndexed(selectionIndexCount, 1, 0, 0, 0);
        pass.popDebugGroup();
    }

    /** Frees the graphics memory. Called by GameRendererMixin when the game shuts down. */
    public static void close() {
        if (selectionVertices != null) {
            selectionVertices.close();
            selectionVertices = null;
        }
        GhostSections.clear();
        FarView.clear();
    }
}
