package app.minetecture.link.client.render;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;

/**
 * Notes what to draw, then draws it all in one render pass. Up to Minecraft 26.1 nothing may be
 * written to the graphics card while a pass is open, and working out the draws can grow the
 * shared index buffer. Its methods are named like RenderPass's.
 */
final class DrawList {

    private final List<Consumer<RenderPass>> steps = new ArrayList<>();
    private int mostIndices;

    void setPipeline(RenderPipeline pipeline) {
        steps.add(pass -> pass.setPipeline(pipeline));
    }

    /** Nothing to do: Minecraft fills in the matrices and the fog itself. */
    void bindDefaults() {
    }

    void setTransform(GhostShaders.Transform transform) {
        float distance = Minecraft.getInstance().gameRenderer.getRenderDistance();
        steps.add(pass -> {
            pass.setUniform("GhostOffset", transform.x(), transform.y(), transform.z());
            pass.setUniform("GhostData", transform.alpha(), distance, 0f, 0f);
        });
    }

    void bindTexture(String name, GpuTexture texture) {
        steps.add(pass -> pass.bindSampler(name, texture));
    }

    void setVertexBuffer(int slot, GpuBuffer vertices) {
        steps.add(pass -> pass.setVertexBuffer(slot, vertices));
    }

    /** Draws quads, with Minecraft's shared index buffer: six indices for every four corners. */
    void drawQuads(int firstVertex, int indexCount) {
        int firstIndex = firstVertex / 4 * 6;
        mostIndices = Math.max(mostIndices, firstIndex + indexCount);
        steps.add(pass -> pass.drawIndexed(firstIndex, indexCount));
    }

    void drawTo(RenderTarget target) {
        if (mostIndices == 0) return;
        RenderSystem.AutoStorageIndexBuffer quadIndices = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS);
        // Grown once, for the longest draw: growing replaces the buffer, and can change type().
        GpuBuffer indices = quadIndices.getBuffer(mostIndices);
        try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                target.getColorTexture(), OptionalInt.empty(), target.getDepthTexture(), OptionalDouble.empty())) {
            pass.setIndexBuffer(indices, quadIndices.type());
            for (Consumer<RenderPass> step : steps) step.accept(pass);
        }
    }
}
