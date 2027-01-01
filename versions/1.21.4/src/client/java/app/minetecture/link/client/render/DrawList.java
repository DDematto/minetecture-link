package app.minetecture.link.client.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.CompiledShaderProgram;

/** Notes what to draw, then draws it all onto one target. */
final class DrawList {

    private final List<Runnable> steps = new ArrayList<>();
    private GhostPipeline pipeline;
    private GhostShaders.Transform transform;
    private VertexBuffer vertices;
    /** The shader in use, or null until the next draw sets it up. */
    private CompiledShaderProgram shader;

    /** Puts a mesh on the graphics card, and closes it. */
    static VertexBuffer upload(MeshData mesh) {
        VertexBuffer buffer = new VertexBuffer(com.mojang.blaze3d.buffers.BufferUsage.STATIC_WRITE);
        buffer.bind();
        buffer.upload(mesh);
        VertexBuffer.unbind();
        return buffer;
    }

    void setPipeline(GhostPipeline next) {
        steps.add(() -> {
            pipeline = next;
            clearShader();
        });
    }

    void setTransform(GhostShaders.Transform next) {
        steps.add(() -> {
            transform = next;
            clearShader();
        });
    }

    void bindTexture(String name, int texture) {
        steps.add(() -> RenderSystem.setShaderTexture(0, texture));
    }

    void setVertexBuffer(int slot, VertexBuffer next) {
        steps.add(() -> vertices = next);
    }

    /** Draws quads, with Minecraft's shared index buffer: six indices for every four corners. */
    void drawQuads(int firstVertex, int indexCount) {
        steps.add(() -> {
            if (shader == null && !useShader()) return;
            vertices.bind();
            VertexFormat.IndexType type = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS).type();
            GlStateManager._drawElements(VertexFormat.Mode.QUADS.asGLMode, indexCount, type.asGLType,
                    (long) firstVertex / 4 * 6 * type.bytes);
        });
    }

    private boolean useShader() {
        shader = pipeline.use();
        if (shader == null) return false;
        shader.setDefaultUniforms(VertexFormat.Mode.QUADS, RenderSystem.getModelViewMatrix(),
                RenderSystem.getProjectionMatrix(), Minecraft.getInstance().getWindow());
        shader.safeGetUniform("GhostOffset").set(transform.x(), transform.y(), transform.z());
        shader.safeGetUniform("GhostData").set(transform.alpha(), Minecraft.getInstance().gameRenderer.getRenderDistance(), 0f, 0f);
        shader.apply();
        return true;
    }

    private void clearShader() {
        if (shader != null) shader.clear();
        shader = null;
    }

    void drawTo(RenderTarget target) {
        if (steps.isEmpty()) return;
        target.bindWrite(false);
        try {
            for (Runnable step : steps) step.run();
        } finally {
            clearShader();
            VertexBuffer.unbind();
            GhostPipeline.done();
        }
    }
}
