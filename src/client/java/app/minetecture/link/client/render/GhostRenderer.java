package app.minetecture.link.client.render;

import app.minetecture.link.client.paste.CreativePaste;
import app.minetecture.link.client.select.Selection;
import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.settings.Settings;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.core.Direction;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.MinetectureLink;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelTerrainRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelTranslucentRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.List;
import java.util.Optional;

/**
 * Draws ghost blocks: see-through boxes that show where a build's blocks go.
 *
 * <p>Minecraft splits each frame in two. "Extraction" collects what to draw and may
 * read the world. "Drawing" sends that to the graphics card and must not touch the
 * world. This class follows the same split, in three steps per frame:
 * <ol>
 *   <li>{@link #extract}: compare the build with the world, a little each frame</li>
 *   <li>{@link #prepare}: when a comparison finished with different boxes, upload them once</li>
 *   <li>{@link #draw}: draw what is uploaded</li>
 * </ol>
 *
 * <p>The boxes come from {@link ShownBuilds}, the build pinned with {@code /mt pin}.
 *
 * <p>Based on Fabric's guide: <a href="https://docs.fabricmc.net/develop/rendering/world">Rendering in the World</a>
 */
public final class GhostRenderer {

    /**
     * How long to wait between two comparisons with the world. 10 ticks is half a second.
     */
    private static final int CHECK_EVERY_TICKS = 10;

    /**
     * Longest time to spend comparing in one frame, in nanoseconds. This is 2 milliseconds.
     */
    private static final long COMPARE_NANOS_PER_FRAME = 2_000_000;

    /**
     * The graphics card settings for ghosts: flat color, see-through, visible through walls.
     */
    /** The same as {@link #GHOST_PIPELINE}, but with the blocks' textures from the block atlas. */
    private static final RenderPipeline TEXTURED_PIPELINE = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath(MinetectureLink.MOD_ID, "pipeline/ghost_textured"))
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withVertexShader("core/position_tex_color")
            .withFragmentShader("core/position_tex_color")
            .withCull(false)
            .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withDepthStencilState(Optional.empty())
            .build();

    private static final RenderPipeline GHOST_PIPELINE = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath(MinetectureLink.MOD_ID, "pipeline/ghost_box"))
            // The data the shaders read: the camera's projection, and the values set in draw().
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            // Minecraft's own shaders for plain colored shapes with no texture.
            .withVertexShader("core/position_color")
            .withFragmentShader("core/position_color")
            // Draw both sides of every face, so the box also shows from inside.
            .withCull(false)
            // Each corner is a position plus a color, and every 4 corners make one face.
            .withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR)
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            // Mix with what is already on screen instead of covering it.
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            // No depth test: this is what makes ghosts show through walls.
            .withDepthStencilState(Optional.empty())
            .build();

    // Plain boxes look heavier than textures at the same opacity, so they get a bit less.
    private static final float BOX_OPACITY = 0.8f;

    // Extra settings the shader expects. These values mean "change nothing".
    /** The far view is a big solid shape, so it is drawn fainter than the ghosts. */
    private static final float FAR_OPACITY = 0.6f;
    private static final Vector3f NO_OFFSET = new Vector3f();
    private static final Matrix4f NO_TEXTURE_CHANGE = new Matrix4f();

    // One bit per side of a box. GhostBox.faces adds up the sides to draw,
    // so UP | NORTH means "only the top and north faces".
    static final int SOUTH = 1;      // +z
    static final int NORTH = 1 << 1; // -z
    static final int WEST = 1 << 2;  // -x
    static final int EAST = 1 << 3;  // +x
    static final int UP = 1 << 4;    // +y
    static final int DOWN = 1 << 5;  // -y

    /**
     * The build and world we last compared, or null when nothing is pinned.
     */
    private static ShownBuild lastShown;
    private static ClientLevel lastLevel;

    /**
     * Each region's palette as real block states, in the same order as the build's regions.
     */
    private static List<BlockState[]> pinnedPalettes = List.of();

    /**
     * The comparison being worked on, or null while waiting for the next one.
     */
    private static BuildComparison comparison;

    /**
     * Game ticks since the last comparison finished.
     */
    private static int ticksSinceCheck;

    /** {@link GhostView#version()} when the current comparison started. */
    private static int lastViewVersion = -1;

    /**
     * Boxes from a finished comparison, waiting for {@link #prepare} to upload them.
     * Null when there is nothing new.
     */
    private static List<GhostBox> pendingBoxes;

    /** The boxes now on the graphics card, so an unchanged comparison isn't uploaded again. */
    private static List<GhostBox> uploadedBoxes;

    /** The uploaded corners, or null when there is nothing to draw. Freed in {@link #closeMesh()}. */
    private static GpuBuffer meshVertices;

    /** How many indices {@link #meshVertices} needs: 6 per face. */
    private static int meshIndexCount;

    /** The uploaded textured blocks, or null when there are none. Freed in {@link #closeMesh()}. */
    private static GpuBuffer texturedVertices;
    private static int texturedIndexCount;

    /** The selection outline, rebuilt when {@link Selection#version()} changes. */
    private static GpuBuffer selectionVertices;
    private static int selectionIndexCount;
    private static int selectionVersion = -1;
    private static BlockPos selectionOrigin;

    /** Where the player was for the uploaded boxes: the far view leaves out the tiles near it. */
    private static BlockPos pendingNear;
    private static BlockPos drawnNear;
    private static int pendingRange, drawnRange;
    /** The detail range of the last comparison started, so a slider change compares again at once. */
    private static int lastRange;

    /** The world position the uploaded corners are measured from. */
    private static BlockPos meshOrigin;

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
     * The color textured ghosts are drawn with, from a box's status color: the block's
     * own look, see-through, washed with the status color when it isn't simply missing.
     */
    private static int textureTint(int boxColor) {
        if (boxColor == BuildComparison.PLACE_COLOR) return 0xFFFFFFFF; // Missing: the block as it will look.
        int r = (255 + ((boxColor >> 16) & 0xFF)) / 2;
        int g = (255 + ((boxColor >> 8) & 0xFF)) / 2;
        int b = (255 + (boxColor & 0xFF)) / 2;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /**
     * Called once from MinetectureLinkClient while the game starts.
     */
    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(GhostRenderer::tick);
        LevelExtractionEvents.END_EXTRACTION.register(GhostRenderer::extract);
        LevelRenderEvents.BEFORE_RENDER_PASS.register(GhostRenderer::prepare);
        LevelRenderEvents.AFTER_TRANSLUCENT_TERRAIN.register(GhostRenderer::draw);
        LevelRenderEvents.AFTER_RENDER_PASS.register(_ -> endFrame());
    }

    /**
     * Called 20 times a second, also on the title screen.
     */
    private static void tick(Minecraft client) {
        ticksSinceCheck++;
        if (client.level == null && lastShown != null) {
            // Left the world: don't keep it in memory. prepare() doesn't run without a
            // world, so free the graphics memory here. Ticks run on the Render thread too.
            forgetBuild();
            pendingBoxes = null;
            uploadedBoxes = null;
            closeMesh();
            FarView.clear();
        }
    }

    /**
     * Step 1: decides which boxes to show, by comparing the pinned build with the world.
     */
    private static void extract(LevelExtractionContext context) {
        ShownBuild shown = ShownBuilds.current().orElse(null);
        Minecraft client = Minecraft.getInstance();
        if (shown == null || client.level == null || client.player == null) {
            forgetBuild();
            return;
        }

        // Start over after a new pin or a change of world, for example going to the Nether.
        // Each /mt pin makes a new ShownBuild, so comparing with != is enough.
        if (shown != lastShown || client.level != lastLevel) {
            forgetBuild();
            lastShown = shown;
            lastLevel = client.level;
            pinnedPalettes = BuildComparison.palettesOf(shown);
            ticksSinceCheck = CHECK_EVERY_TICKS; // Don't wait for the first comparison.
            FarView.update(shown, pinnedPalettes);
        }

        // Hidden with the toggle key: draw nothing and stop comparing.
        if (!GhostView.visible()) {
            if (meshVertices != null && pendingBoxes == null) pendingBoxes = List.of();
            comparison = null;
            lastViewVersion = GhostView.version();
            return;
        }

        // A new layer or a hidden block type: compare again now instead of waiting.
        if (GhostView.version() != lastViewVersion) {
            lastViewVersion = GhostView.version();
            FarView.update(shown, pinnedPalettes); // Rebuilds only if hidden blocks changed.
            comparison = null;
            ticksSinceCheck = CHECK_EVERY_TICKS;
        }

        if (Settings.detailRange() != lastRange) {
            lastRange = Settings.detailRange();
            comparison = null;
            ticksSinceCheck = CHECK_EVERY_TICKS;
        }

        // While a paste changes thousands of blocks, compare less often: each new
        // result is uploaded, and textured uploads take several milliseconds.
        int every = CreativePaste.running() ? CHECK_EVERY_TICKS * 4 : CHECK_EVERY_TICKS;
        if (comparison == null && ticksSinceCheck >= every) {
            comparison = new BuildComparison(shown, pinnedPalettes, client.level, client.player.blockPosition());
        }

        // Do a little of the comparison each frame. The old boxes stay until it is finished.
        if (comparison != null && comparison.run(COMPARE_NANOS_PER_FRAME)) {
            pendingBoxes = comparison.boxes();
            pendingNear = comparison.player();
            pendingRange = comparison.range();
            comparison = null;
            ticksSinceCheck = 0;
        }
    }

    /**
     * Clears everything we know about the pinned build, so no ghosts are drawn.
     */
    private static void forgetBuild() {
        EasyPlace.forget();
        if (ShownBuilds.current().isEmpty()) FarView.clear(); // A moved pin keeps its far view.
        drawnNear = null; // Until the next comparison, so near and far never overlap.
        pendingNear = null;
        lastShown = null;
        lastLevel = null;
        pinnedPalettes = List.of();
        comparison = null;
        pendingBoxes = List.of(); // Uploads nothing, which clears what is drawn.
    }

    /**
     * Step 2: when a comparison has finished, writes its boxes' corners once and
     * uploads them. Every other frame there is nothing to do: the corners are stored
     * relative to {@link #meshOrigin}, not the camera, so they stay valid as you move.
     */
    private static void prepare(LevelTerrainRenderContext context) {
        prepareSelection();
        FarView.prepare();
        List<GhostBox> boxes = pendingBoxes;
        if (boxes == null) {
            return;
        }
        pendingBoxes = null;
        drawnNear = pendingNear;
        drawnRange = pendingRange;
        if (boxes.equals(uploadedBoxes)) {
            return; // Nothing changed since the last comparison.
        }
        closeMesh();
        uploadedBoxes = boxes;
        if (boxes.isEmpty()) {
            return;
        }

        // Any box will do as the origin; corners near it keep their float precision.
        GhostBox first = boxes.getFirst();
        meshOrigin = new BlockPos(first.x(), first.y(), first.z());
        int faces = 0;
        for (GhostBox box : boxes) {
            faces += Integer.bitCount(box.faces());
        }

        // Textured blocks first. A block with no model of its own (a chest, a sign), and
        // the red "should be empty" ghosts, become plain boxes instead.
        List<GhostBox> plain = boxes;
        if (Settings.texturedGhosts()) {
            plain = new java.util.ArrayList<>();
            GhostModels models = new GhostModels(Minecraft.getInstance());
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            // Grows if stairs and fences need more than 4 corners a side.
            int size = faces * 4 * DefaultVertexFormat.POSITION_TEX_COLOR.getVertexSize();
            try (ByteBufferBuilder bytes = new ByteBufferBuilder(size)) {
                BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
                for (GhostBox box : boxes) {
                    int written = box.state() == null ? 0 : models.write(builder, box.state(),
                            pos.set(box.x(), box.y(), box.z()), box.x() - first.x(), box.y() - first.y(),
                            box.z() - first.z(), box.faces(), textureTint(box.color()));
                    if (written == 0) plain.add(box);
                }
                try (MeshData mesh = builder.build()) {
                    if (mesh != null) {
                        texturedVertices = RenderSystem.getDevice().createBuffer(
                                () -> "Minetecture textured ghosts", GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
                        texturedIndexCount = mesh.drawState().indexCount();
                    }
                }
            }
            faces = 0;
            for (GhostBox box : plain) {
                faces += Integer.bitCount(box.faces());
            }
        }
        if (plain.isEmpty()) {
            return;
        }

        int size = faces * 4 * DefaultVertexFormat.POSITION_COLOR.getVertexSize();
        try (ByteBufferBuilder bytes = new ByteBufferBuilder(size)) {
            BufferBuilder builder = new BufferBuilder(bytes, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_COLOR);
            for (GhostBox box : plain) {
                addBox(builder, box.x() - first.x(), box.y() - first.y(), box.z() - first.z(),
                        box.faces(), box.color());
            }
            try (MeshData mesh = builder.build()) {
                if (mesh == null) {
                    return; // No faces at all.
                }
                meshVertices = RenderSystem.getDevice().createBuffer(
                        () -> "Minetecture ghost boxes", GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
                meshIndexCount = mesh.drawState().indexCount();
            }
        }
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
            cuboid(builder, -e, -e, -e, sx + e, sy + e, sz + e, 0x40FFE060);
            float t = 0.06f;
            float[][] edges = {
                    {-t, -t, -t, sx + t, t, t}, {-t, sy - t, -t, sx + t, sy + t, t},
                    {-t, -t, sz - t, sx + t, t, sz + t}, {-t, sy - t, sz - t, sx + t, sy + t, sz + t},
                    {-t, -t, -t, t, sy + t, t}, {sx - t, -t, -t, sx + t, sy + t, t},
                    {-t, -t, sz - t, t, sy + t, sz + t}, {sx - t, -t, sz - t, sx + t, sy + t, sz + t},
                    {-t, -t, -t, t, t, sz + t}, {sx - t, -t, -t, sx + t, t, sz + t},
                    {-t, sy - t, -t, t, sy + t, sz + t}, {sx - t, sy - t, -t, sx + t, sy + t, sz + t}};
            for (float[] edge : edges) {
                cuboid(builder, edge[0], edge[1], edge[2], edge[3], edge[4], edge[5], 0xFFFFD040);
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

    /** Uploads the current boxes again, for example after switching textured ghosts on or off. */
    public static void redraw() {
        if (uploadedBoxes != null && pendingBoxes == null) pendingBoxes = uploadedBoxes;
        uploadedBoxes = null;
    }

    /** Frees the uploaded boxes, if there are any. */
    private static void closeMesh() {
        if (meshVertices != null) {
            meshVertices.close();
            meshVertices = null;
        }
        meshIndexCount = 0;
        if (texturedVertices != null) {
            texturedVertices.close();
            texturedVertices = null;
        }
        texturedIndexCount = 0;
        meshOrigin = null;
    }

    /**
     * Writes the visible faces of one 1 x 1 x 1 box, with 4 corners each.
     *
     * @param minX  lowest corner's x, relative to the mesh's origin (same for minY and minZ)
     * @param faces the sides to write; a side whose bit isn't set is skipped
     * @param color the color of every face, as AARRGGBB
     */
    private static void addBox(VertexConsumer vertices, float minX, float minY, float minZ, int faces, int color) {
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

    /**
     * Step 3: draws the uploaded boxes, right after water and stained glass.
     */
    private static void draw(LevelTranslucentRenderContext context) {
        // With the "Improved Transparency" video setting on, Minecraft draws see-through
        // things in several stages that our pipeline doesn't support. Ghosts are hidden then.
        if (context.oitStage() != null) {
            return;
        }

        drawSelection(context);
        drawFar(context);
        if ((meshVertices == null && texturedVertices == null) || meshOrigin == null) {
            return;
        }

        // Move the boxes from their origin to where they are relative to the camera.
        // Subtract as doubles first: floats lose precision far from the world's center.
        Vec3 camera = context.levelState().cameraRenderState.pos;
        Matrix4f modelView = RenderSystem.getModelViewMatrixCopy().translate(
                (float) (meshOrigin.getX() - camera.x),
                (float) (meshOrigin.getY() - camera.y),
                (float) (meshOrigin.getZ() - camera.z));
        // The opacity slider scales every ghost's see-through amount, without uploading again.
        float opacity = (float) Settings.ghostOpacity();
        GpuBufferSlice transforms = RenderSystem.getDynamicUniforms().writeTransform(
                modelView, new Vector4f(1f, 1f, 1f, opacity * BOX_OPACITY), NO_OFFSET, NO_TEXTURE_CHANGE);
        GpuBufferSlice texturedTransforms = RenderSystem.getDynamicUniforms().writeTransform(
                modelView, new Vector4f(1f, 1f, 1f, opacity), NO_OFFSET, NO_TEXTURE_CHANGE);

        // Quads are drawn as two triangles each; Minecraft keeps a shared index buffer for that.
        RenderSystem.AutoStorageIndexBuffer quadIndices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);

        // The pass belongs to Minecraft: draw into it, but never close it.
        RenderPass pass = context.renderPass();
        pass.pushDebugGroup(() -> "Minetecture ghosts");
        if (texturedVertices != null) {
            TextureHandle atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
            pass.setPipeline(RenderSystem.getCompiledPipeline(TEXTURED_PIPELINE, pass.activeSubpass()));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", texturedTransforms);
            pass.setUniform("Sampler0", atlas.textureView(), atlas.sampler());
            pass.setVertexBuffer(0, texturedVertices.slice());
            // getBuffer() first: growing past 65,535 corners changes type() to 32-bit indices.
            GpuBuffer indices = quadIndices.getBuffer(texturedIndexCount);
            pass.setIndexBuffer(indices, quadIndices.type());
            pass.drawIndexed(texturedIndexCount, 1, 0, 0, 0);
        }
        if (meshVertices != null) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(GHOST_PIPELINE, pass.activeSubpass()));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", transforms);
            pass.setVertexBuffer(0, meshVertices.slice());
            GpuBuffer indices = quadIndices.getBuffer(meshIndexCount);
            pass.setIndexBuffer(indices, quadIndices.type());
            pass.drawIndexed(meshIndexCount, 1, 0, 0, 0);
        }
        pass.popDebugGroup();
    }

    /** Draws the far view of the pinned build, when every layer is shown. */
    private static void drawFar(LevelTranslucentRenderContext context) {
        ShownBuild shown = lastShown;
        if (shown == null || drawnNear == null || !GhostView.visible() || GhostView.mode() != GhostView.LayerMode.ALL) {
            return;
        }
        BlockPos pin = new BlockPos(shown.pinX(), shown.pinY(), shown.pinZ());
        FarView.draw(context.renderPass(), context.levelState().cameraRenderState.pos, pin,
                drawnNear.subtract(pin), drawnRange, (float) Settings.ghostOpacity() * FAR_OPACITY);
    }

    /** Draws the selection outline at full strength: it is a tool, not a ghost. */
    private static void drawSelection(LevelTranslucentRenderContext context) {
        if (selectionVertices == null || selectionOrigin == null) return;
        Vec3 camera = context.levelState().cameraRenderState.pos;
        Matrix4f modelView = RenderSystem.getModelViewMatrixCopy().translate(
                (float) (selectionOrigin.getX() - camera.x),
                (float) (selectionOrigin.getY() - camera.y),
                (float) (selectionOrigin.getZ() - camera.z));
        GpuBufferSlice transforms = RenderSystem.getDynamicUniforms().writeTransform(
                modelView, new Vector4f(1f, 1f, 1f, 1f), NO_OFFSET, NO_TEXTURE_CHANGE);
        RenderSystem.AutoStorageIndexBuffer quadIndices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        RenderPass pass = context.renderPass();
        pass.pushDebugGroup(() -> "Minetecture selection");
        pass.setPipeline(RenderSystem.getCompiledPipeline(GHOST_PIPELINE, pass.activeSubpass()));
        RenderSystem.bindDefaultUniforms(pass);
        pass.setUniform("DynamicTransforms", transforms);
        pass.setVertexBuffer(0, selectionVertices.slice());
        GpuBuffer indices = quadIndices.getBuffer(selectionIndexCount);
        pass.setIndexBuffer(indices, quadIndices.type());
        pass.drawIndexed(selectionIndexCount, 1, 0, 0, 0);
        pass.popDebugGroup();
    }

    /**
     * After the frame. Nothing to do: the uploaded boxes stay until they change.
     */
    private static void endFrame() {
        // Nothing to free: the uploaded boxes are kept until the next comparison.
    }

    /**
     * Frees the graphics memory. Called by GameRendererMixin when the game shuts down.
     */
    public static void close() {
        if (selectionVertices != null) {
            selectionVertices.close();
            selectionVertices = null;
        }
        uploadedBoxes = null;
        closeMesh();
        FarView.clear();
    }
}