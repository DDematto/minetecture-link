package app.minetecture.link.client.render;

import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.SchematicRegion;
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
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelTerrainRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelTranslucentRenderContext;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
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
     * Light blue at 40% opacity, as AARRGGBB: 66 is the opacity, 80C8FF the color.
     */
    private static final int GHOST_COLOR = 0x6680C8FF;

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

    /**
     * Most boxes we draw at once, so a huge build can't freeze the game.
     */
    private static final int MAX_BOXES = 200_000;

    // One bit per side of a box. GhostBox.faces adds up the sides to draw,
    // so UP | NORTH means "only the top and north faces".
    private static final int SOUTH = 1;      // +z
    private static final int NORTH = 1 << 1; // -z
    private static final int WEST = 1 << 2;  // -x
    private static final int EAST = 1 << 3;  // +x
    private static final int UP = 1 << 4;    // +y
    private static final int DOWN = 1 << 5;  // -y

    /**
     * The build {@link #pinnedBoxes} was made from, or null when nothing is pinned.
     */
    private static ShownBuild lastShown;

    /**
     * The pinned build's boxes. Kept between frames and only rebuilt when the pin changes.
     */
    private static List<GhostBox> pinnedBoxes = List.of();

    /**
     * What to draw this frame. Replaced in {@link #extract}, read in {@link #prepare}.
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
     * @param x world x of the box's lowest corner
     * @param y world y of the box's lowest corner
     * @param z world z of the box's lowest corner
     * @param faces the sides to draw, as bits ({@link #SOUTH}, {@link #NORTH} and so on)
     */
    private record GhostBox(int x, int y, int z, int faces) {
    }

    /**
     * Called once from MinetectureLinkClient while the game starts.
     */
    public static void register() {
        LevelExtractionEvents.END_EXTRACTION.register(GhostRenderer::extract);
        LevelRenderEvents.BEFORE_RENDER_PASS.register(GhostRenderer::prepare);
        LevelRenderEvents.AFTER_TRANSLUCENT_TERRAIN.register(GhostRenderer::draw);
        LevelRenderEvents.AFTER_RENDER_PASS.register(_ -> endFrame());
    }

    /**
     * Step 1: decides which boxes to show, from the pinned build.
     */
    private static void extract(LevelExtractionContext context) {
        ShownBuild shown = ShownBuilds.current().orElse(null);

        // Reading every block is slow, so only do it when the pin has changed.
        // Each /mt pin makes a new ShownBuild, so comparing with != is enough.
        if (shown != lastShown) {
            lastShown = shown;
            pinnedBoxes = shown == null ? List.of() : boxesOf(shown);
        }
        boxesThisFrame = pinnedBoxes;
    }

    /**
     * The blocks of a pinned build that have at least one visible side, as world
     * positions, up to {@link #MAX_BOXES}. Blocks buried on all six sides are left out.
     */
    private static List<GhostBox> boxesOf(ShownBuild shown) {
        List<GhostBox> boxes = new ArrayList<>();
        for (SchematicRegion region : shown.schematic().regions()) {
            // The region's lowest corner. A negative size means the region grows
            // toward minus from its position, so its lowest corner is further back.
            int minX = region.x() + Math.min(0, region.sizeX() + 1);
            int minY = region.y() + Math.min(0, region.sizeY() + 1);
            int minZ = region.z() + Math.min(0, region.sizeZ() + 1);

            // Bottom layer first, so the limit cuts off the top of a big build.
            for (int y = 0; y < Math.abs(region.sizeY()); y++) {
                for (int z = 0; z < Math.abs(region.sizeZ()); z++) {
                    for (int x = 0; x < Math.abs(region.sizeX()); x++) {
                        if (SchematicRegion.isAir(region.blockAt(x, y, z))) {
                            continue;
                        }
                        int faces = visibleFaces(region, x, y, z);
                        if (faces == 0) {
                            continue; // Buried: every neighbor hides it.
                        }
                        boxes.add(new GhostBox(
                                shown.pinX() + minX + x,
                                shown.pinY() + minY + y,
                                shown.pinZ() + minZ + z,
                                faces));
                        if (boxes.size() >= MAX_BOXES) {
                            return List.copyOf(boxes);
                        }
                    }
                }
            }
        }
        return List.copyOf(boxes);
    }

    /**
     * The sides of the block at x, y, z that touch air, as bits. 0 means it is fully buried.
     */
    private static int visibleFaces(SchematicRegion region, int x, int y, int z) {
        int faces = 0;
        if (isAirAt(region, x, y, z + 1)) faces |= SOUTH;
        if (isAirAt(region, x, y, z - 1)) faces |= NORTH;
        if (isAirAt(region, x - 1, y, z)) faces |= WEST;
        if (isAirAt(region, x + 1, y, z)) faces |= EAST;
        if (isAirAt(region, x, y + 1, z)) faces |= UP;
        if (isAirAt(region, x, y - 1, z)) faces |= DOWN;
        return faces;
    }

    /**
     * True when there is no block at x, y, z, counted from the region's lowest corner.
     * Anywhere outside the region counts as air, so the build's outer sides are drawn.
     */
    private static boolean isAirAt(SchematicRegion region, int x, int y, int z) {
        if (x < 0 || x >= Math.abs(region.sizeX())
                || y < 0 || y >= Math.abs(region.sizeY())
                || z < 0 || z >= Math.abs(region.sizeZ())) {
            return true;
        }
        return SchematicRegion.isAir(region.blockAt(x, y, z));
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
                    box.faces());
        }

        GHOST_BUFFER.upload();
        ghostDraw = newDraw;
    }

    /**
     * Writes the visible faces of one 1 x 1 x 1 box, with 4 corners each.
     *
     * @param minX  lowest corner's x, relative to the camera (same for minY and minZ)
     * @param faces the sides to write; a side whose bit isn't set is skipped
     */
    private static void addBox(VertexConsumer vertices, float minX, float minY, float minZ, int faces) {
        float maxX = minX + 1;
        float maxY = minY + 1;
        float maxZ = minZ + 1;

        // South face (+z)
        if ((faces & SOUTH) != 0) {
            vertices.addVertex(minX, minY, maxZ).setColor(GHOST_COLOR);
            vertices.addVertex(maxX, minY, maxZ).setColor(GHOST_COLOR);
            vertices.addVertex(maxX, maxY, maxZ).setColor(GHOST_COLOR);
            vertices.addVertex(minX, maxY, maxZ).setColor(GHOST_COLOR);
        }

        // North face (-z)
        if ((faces & NORTH) != 0) {
            vertices.addVertex(maxX, minY, minZ).setColor(GHOST_COLOR);
            vertices.addVertex(minX, minY, minZ).setColor(GHOST_COLOR);
            vertices.addVertex(minX, maxY, minZ).setColor(GHOST_COLOR);
            vertices.addVertex(maxX, maxY, minZ).setColor(GHOST_COLOR);
        }

        // West face (-x)
        if ((faces & WEST) != 0) {
            vertices.addVertex(minX, minY, minZ).setColor(GHOST_COLOR);
            vertices.addVertex(minX, minY, maxZ).setColor(GHOST_COLOR);
            vertices.addVertex(minX, maxY, maxZ).setColor(GHOST_COLOR);
            vertices.addVertex(minX, maxY, minZ).setColor(GHOST_COLOR);
        }

        // East face (+x)
        if ((faces & EAST) != 0) {
            vertices.addVertex(maxX, minY, maxZ).setColor(GHOST_COLOR);
            vertices.addVertex(maxX, minY, minZ).setColor(GHOST_COLOR);
            vertices.addVertex(maxX, maxY, minZ).setColor(GHOST_COLOR);
            vertices.addVertex(maxX, maxY, maxZ).setColor(GHOST_COLOR);
        }

        // Top face (+y)
        if ((faces & UP) != 0) {
            vertices.addVertex(minX, maxY, maxZ).setColor(GHOST_COLOR);
            vertices.addVertex(maxX, maxY, maxZ).setColor(GHOST_COLOR);
            vertices.addVertex(maxX, maxY, minZ).setColor(GHOST_COLOR);
            vertices.addVertex(minX, maxY, minZ).setColor(GHOST_COLOR);
        }

        // Bottom face (-y)
        if ((faces & DOWN) != 0) {
            vertices.addVertex(minX, minY, minZ).setColor(GHOST_COLOR);
            vertices.addVertex(maxX, minY, minZ).setColor(GHOST_COLOR);
            vertices.addVertex(maxX, minY, maxZ).setColor(GHOST_COLOR);
            vertices.addVertex(minX, minY, maxZ).setColor(GHOST_COLOR);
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