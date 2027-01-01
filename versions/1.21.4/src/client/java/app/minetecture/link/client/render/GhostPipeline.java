package app.minetecture.link.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.CompiledShaderProgram;
import net.minecraft.client.renderer.ShaderProgram;

/** Which shader to draw with and how, like Minecraft's RenderPipeline since 1.21.5. */
record GhostPipeline(ShaderProgram program, boolean cull, boolean color, boolean depthWrite, float bias) {

    /** Sets the drawing state and answers the shader, or null when it couldn't be loaded. */
    CompiledShaderProgram use() {
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(515); // Nearer or the same.
        RenderSystem.depthMask(depthWrite);
        if (cull) RenderSystem.enableCull();
        else RenderSystem.disableCull();
        RenderSystem.colorMask(color, color, color, color);
        if (color) {
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
        } else {
            RenderSystem.disableBlend();
        }
        if (bias == 0) {
            RenderSystem.disablePolygonOffset();
        } else {
            RenderSystem.polygonOffset(bias, bias);
            RenderSystem.enablePolygonOffset();
        }
        return RenderSystem.setShader(program);
    }

    /** Puts back what Minecraft expects to find. */
    static void done() {
        RenderSystem.disablePolygonOffset();
        RenderSystem.polygonOffset(0, 0);
        RenderSystem.colorMask(true, true, true, true);
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
        RenderSystem.defaultBlendFunc();
    }

    static final class Builder {
        private final ShaderProgram program;
        private boolean cull = true;
        private boolean color = true;
        private boolean depthWrite = true;
        private float bias;

        Builder(ShaderProgram program) {
            this.program = program;
        }

        Builder withCull(boolean on) {
            cull = on;
            return this;
        }

        Builder withColorWrite(boolean on) {
            color = on;
            return this;
        }

        Builder withDepthWrite(boolean on) {
            depthWrite = on;
            return this;
        }

        Builder withDepthBias(float amount) {
            bias = amount;
            return this;
        }

        GhostPipeline build() {
            return new GhostPipeline(program, cull, color, depthWrite, bias);
        }
    }
}
