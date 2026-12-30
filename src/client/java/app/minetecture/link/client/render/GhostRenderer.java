package app.minetecture.link.client.render;

import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.MinetectureLink;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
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
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderType;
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
 * world. This class follows the same split, in four steps per frame:
 * <ol>
 *   <li>{@link #extract}: decide which boxes to show</li>
 *   <li>{@link #prepare}: turn the boxes into corner points and upload them</li>
 *   <li>{@link #draw}: draw the uploaded points</li>
 *   <li>{@link #endFrame}: let the buffer reuse its memory</li>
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

    /**
     * Holds the corner points on their way to the graphics card. Freed in {@link #close()}.
     */
    private static final StagedVertexBuffer GHOST_BUFFER =
            new StagedVertexBuffer(() -> "Minetecture ghost boxes", RenderType.SMALL_BUFFER_SIZE);

    // Extra settings the shader expects. These values mean "change nothing".
    private static final Vector4f NO_TINT = new Vector4f(1f, 1f, 1f, 1f);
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

    /**
     * What to draw. Kept between frames, replaced in {@link #extract} after each comparison.
     */
    private static List<GhostBox> boxesThisFrame = List.of();

    /**
     * This frame's uploaded boxes, or null when there is nothing to draw.
     */
    private static StagedVertexBuffer.Draw ghostDraw;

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
    record GhostBox(int x, int y, int z, int faces, int color) {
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
        if (client.level == null) {
            forgetBuild(); // Left the world: don't keep it in memory.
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
        }

        if (comparison == null && ticksSinceCheck >= CHECK_EVERY_TICKS) {
            comparison = new BuildComparison(shown, pinnedPalettes, client.level, client.player.blockPosition());
        }

        // Do a little of the comparison each frame. The old boxes stay until it is finished.
        if (comparison != null && comparison.run(COMPARE_NANOS_PER_FRAME)) {
            boxesThisFrame = comparison.boxes();
            comparison = null;
            ticksSinceCheck = 0;
        }
    }

    /**
     * Clears everything we know about the pinned build, so no ghosts are drawn.
     */
    private static void forgetBuild() {
        lastShown = null;
        lastLevel = null;
        pinnedPalettes = List.of();
        comparison = null;
        boxesThisFrame = List.of();
    }

    /**
     * Step 2: writes every box's corners into the buffer and uploads it.
     */
    private static void prepare(LevelTerrainRenderContext context) {
        ghostDraw = null;
        if (boxesThisFrame.isEmpty()) {
            return;
        }

        // The sorting makes see-through faces draw from far to near, so they blend correctly.
        StagedVertexBuffer.Draw newDraw = GHOST_BUFFER.appendDraw(
                DefaultVertexFormat.POSITION_COLOR,
                PrimitiveTopology.QUADS,
                RenderSystem.getProjectionType().vertexSorting());
        VertexConsumer vertices = GHOST_BUFFER.getVertexBuilder(newDraw);

        // The camera is always at 0, 0, 0 when drawing, so positions are relative to it.
        // Subtract as doubles first: floats lose precision far from the world's centre,
        // which would make boxes shake.
        Vec3 camera = context.levelState().cameraRenderState.pos;
        for (GhostBox box : boxesThisFrame) {
            addBox(vertices,
                    (float) (box.x() - camera.x),
                    (float) (box.y() - camera.y),
                    (float) (box.z() - camera.z),
                    box.faces(), box.color());
        }

        GHOST_BUFFER.upload();
        ghostDraw = newDraw;
    }

    /**
     * Writes the visible faces of one 1 x 1 x 1 box, with 4 corners each.
     *
     * @param minX  lowest corner's x, relative to the camera (same for minY and minZ)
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

        if (ghostDraw == null) {
            return;
        }

        // Where our boxes ended up in the graphics card's memory.
        StagedVertexBuffer.ExecuteInfo info = GHOST_BUFFER.getExecuteInfo(ghostDraw);
        if (info == null) {
            return;
        }

        // The view matrix turns the boxes to match where the player is looking.
        GpuBufferSlice transforms = RenderSystem.getDynamicUniforms().writeTransform(
                RenderSystem.getModelViewMatrixCopy(), NO_TINT, NO_OFFSET, NO_TEXTURE_CHANGE);

        // The pass belongs to Minecraft: draw into it, but never close it.
        RenderPass pass = context.renderPass();
        pass.pushDebugGroup(() -> "Minetecture ghosts");
        pass.setPipeline(RenderSystem.getCompiledPipeline(GHOST_PIPELINE, pass.activeSubpass()));
        RenderSystem.bindDefaultUniforms(pass);
        pass.setUniform("DynamicTransforms", transforms);
        pass.setVertexBuffer(0, info.vertexBuffer().slice());
        pass.setIndexBuffer(info.indexBuffer(), info.indexType());
        pass.drawIndexed(info.indexCount(), 1, info.firstIndex(), info.baseVertex(), 0);
        pass.popDebugGroup();
    }

    /**
     * Step 4: the frame is done, so the buffer can reuse its memory for the next one.
     */
    private static void endFrame() {
        ghostDraw = null;
        GHOST_BUFFER.endFrame();
    }

    /**
     * Frees the graphics memory. Called by GameRendererMixin when the game shuts down.
     */
    public static void close() {
        GHOST_BUFFER.close();
    }
}