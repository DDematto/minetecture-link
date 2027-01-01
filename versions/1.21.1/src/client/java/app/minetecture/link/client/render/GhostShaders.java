package app.minetecture.link.client.render;

import app.minetecture.link.MinetectureLink;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

/** The shader that every ghost is drawn with, and the data it reads. */
final class GhostShaders {

    // Minecraft loads these with its own shaders, and again after a resource reload.
    private static ShaderInstance plain;
    private static ShaderInstance textured;
    private static ShaderInstance far;

    private GhostShaders() {
    }

    static void register() {
        CoreShaderRegistrationCallback.EVENT.register(shaders -> {
            shaders.register(id("ghost"), DefaultVertexFormat.POSITION_COLOR, shader -> plain = shader);
            shaders.register(id("ghost_textured"), DefaultVertexFormat.POSITION_TEX_COLOR, shader -> textured = shader);
            shaders.register(id("ghost_far"), DefaultVertexFormat.POSITION_COLOR, shader -> far = shader);
        });
    }

    private static ResourceLocation id(String name) {
        return ResourceLocation.fromNamespaceAndPath(MinetectureLink.MOD_ID, name);
    }

    /**
     * A pipeline builder with the ghost shader.
     *
     * @param withTextures blocks' textures from the atlas, or flat colors
     * @param farView      the far view: past the render distance, so only short fog applies
     */
    static GhostPipeline.Builder builder(String name, boolean withTextures, boolean farView) {
        return new GhostPipeline.Builder(() -> withTextures ? textured : farView ? far : plain);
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
