package app.minetecture.link.client.render;

import app.minetecture.link.MinetectureLink;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.renderer.ShaderProgram;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

/** The shader that every ghost is drawn with, and the data it reads. */
final class GhostShaders {

    private GhostShaders() {
    }

    /**
     * A pipeline builder with the ghost shader.
     *
     * @param textured blocks' textures from the atlas, or flat colors
     * @param far      the far view: past the render distance, so only short fog applies
     */
    static GhostPipeline.Builder builder(String name, boolean textured, boolean far) {
        ShaderDefines.Builder defines = ShaderDefines.builder();
        if (textured) defines.define("TEXTURED");
        if (far) defines.define("FAR_VIEW");
        return new GhostPipeline.Builder(new ShaderProgram(
                ResourceLocation.fromNamespaceAndPath(MinetectureLink.MOD_ID, textured ? "core/ghost_textured" : "core/ghost"),
                textured ? DefaultVertexFormat.POSITION_TEX_COLOR : DefaultVertexFormat.POSITION_COLOR, defines.build()));
    }

    /**
     * The transform for corners measured from {@code origin}: the offset to the camera is given
     * to the shader, so it knows each corner's distance for fog.
     */
    static Transform transform(BlockPos origin, Vec3 camera, float alpha) {
        return new Transform(
                (float) (origin.getX() - camera.x),
                (float) (origin.getY() - camera.y),
                (float) (origin.getZ() - camera.z), alpha);
    }

    /** Where a mesh's corners are counted from, seen from the camera, and how solid it looks. */
    record Transform(float x, float y, float z, float alpha) {
    }
}
