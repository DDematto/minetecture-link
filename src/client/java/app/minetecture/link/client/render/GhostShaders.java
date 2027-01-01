package app.minetecture.link.client.render;

import app.minetecture.link.MinetectureLink;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * The mod's own ghost shaders, in {@code assets/minetecture-link/shaders/core/ghost.*}.
 * They are vanilla's flat and textured shaders plus fog, so ghosts fade like the real
 * blocks around them: underwater, in lava, with blindness and at the render distance.
 */
final class GhostShaders {

    private static final Identifier SHADER = Identifier.fromNamespaceAndPath(MinetectureLink.MOD_ID, "core/ghost");
    private static final Matrix4f NO_TEXTURE_CHANGE = new Matrix4f();

    private GhostShaders() {
    }

    /**
     * A pipeline builder with the ghost shader and the data it reads.
     *
     * @param textured blocks' textures from the atlas, or flat colors
     * @param far      the far view: past the render distance, so only short fog applies
     */
    static RenderPipeline.Builder builder(String name, boolean textured, boolean far) {
        RenderPipeline.Builder builder = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath(MinetectureLink.MOD_ID, name))
                .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.FOG)
                .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                .withVertexShader(SHADER)
                .withFragmentShader(SHADER);
        if (textured) {
            builder = builder.withShaderDefine("TEXTURED")
                    .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                    .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR);
        } else {
            builder = builder.withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR);
        }
        if (far) builder = builder.withShaderDefine("FAR_VIEW");
        return builder;
    }

    /**
     * The transform for corners measured from {@code origin}: the offset to the camera
     * goes in ModelOffset, so the shader knows each corner's distance for fog.
     */
    static GpuBufferSlice transform(BlockPos origin, Vec3 camera, float alpha) {
        Vector3f offset = new Vector3f(
                (float) (origin.getX() - camera.x),
                (float) (origin.getY() - camera.y),
                (float) (origin.getZ() - camera.z));
        return RenderSystem.getDynamicUniforms().writeTransform(
                RenderSystem.getModelViewMatrixCopy(), new Vector4f(1f, 1f, 1f, alpha), offset, NO_TEXTURE_CHANGE);
    }

    /** Binds Minecraft's default data, and the fog in case the defaults leave it out. */
    static void bind(RenderPass pass) {
        RenderSystem.bindDefaultUniforms(pass);
        GpuBufferSlice fog = RenderSystem.getShaderFog();
        if (fog != null) pass.setUniform("Fog", fog);
    }
}
