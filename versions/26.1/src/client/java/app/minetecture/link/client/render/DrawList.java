package app.minetecture.link.client.render;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.function.Consumer;

/**
 * Notes what to draw, then draws it all in one render pass. Up to Minecraft 26.1 nothing may be
 * written to the graphics card while a pass is open, and working out the draws writes transforms
 * and can grow the shared index buffer. Its methods are named like RenderPass's.
 */
final class DrawList {

    private final List<Consumer<RenderPass>> steps = new ArrayList<>();
    private int mostIndices;

    void setPipeline(RenderPipeline pipeline) {
        steps.add(pass -> pass.setPipeline(pipeline));
    }

    /** Minecraft's default data, and the fog in case the defaults leave it out. */
    void bindDefaults() {
        steps.add(pass -> {
            RenderSystem.bindDefaultUniforms(pass);
            GpuBufferSlice fog = RenderSystem.getShaderFog();
            if (fog != null) pass.setUniform("Fog", fog);
        });
    }

    void setUniform(String name, GpuBufferSlice data) {
        steps.add(pass -> pass.setUniform(name, data));
    }

    void bindTexture(String name, GpuTextureView texture, GpuSampler sampler) {
        steps.add(pass -> pass.bindTexture(name, texture, sampler));
    }

    void setVertexBuffer(int slot, GpuBuffer vertices) {
        steps.add(pass -> pass.setVertexBuffer(slot, vertices));
    }

    /** Draws quads, with Minecraft's shared index buffer. */
    void drawQuads(int firstVertex, int indexCount) {
        mostIndices = Math.max(mostIndices, indexCount);
        steps.add(pass -> pass.drawIndexed(firstVertex, 0, indexCount, 1));
    }

    void drawTo(RenderTarget target) {
        if (mostIndices == 0) return;
        RenderSystem.AutoStorageIndexBuffer quadIndices = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
        // Grown once, for the longest draw: growing replaces the buffer, and can change type().
        GpuBuffer indices = quadIndices.getBuffer(mostIndices);
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "Minetecture ghosts", target.getColorTextureView(), OptionalInt.empty(),
                target.getDepthTextureView(), OptionalDouble.empty())) {
            pass.setIndexBuffer(indices, quadIndices.type());
            for (Consumer<RenderPass> step : steps) step.accept(pass);
        }
    }
}
