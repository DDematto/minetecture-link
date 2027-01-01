package app.minetecture.link.mixin.client;

import com.mojang.renderpearl.frontend.FrontendRenderPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Tells whether a render pass was already closed, which Minecraft keeps to itself. */
@Mixin(FrontendRenderPass.class)
public interface RenderPassAccessor {

    @Accessor("isClosed")
    boolean minetecture$isClosed();
}
