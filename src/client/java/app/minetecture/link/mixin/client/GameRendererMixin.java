package app.minetecture.link.mixin.client;

import app.minetecture.link.client.render.GhostRenderer;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Draws the ghosts once a shader pack has finished the level, and frees their graphics memory when
 * Minecraft's own renderer closes. Fabric API has no event for either, so they need a mixin.
 */
@Mixin(GameRenderer.class)
public class GameRendererMixin {

    /** After the level, with any shader pack's last step done, and before the hand. */
    @Inject(method = "renderLevel", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/renderer/LevelRenderer;render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;"
                    + "ZLnet/minecraft/client/renderer/state/level/CameraRenderState;"
                    + "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Z)V"))
    private void drawGhosts(CallbackInfo ci) {
        GhostRenderer.afterLevel();
    }

    /** Runs at the end of {@code GameRenderer.close()}, once, while the game shuts down. */
    @Inject(method = "close", at = @At("RETURN"))
    private void closeGhostRenderer(CallbackInfo ci) {
        GhostRenderer.close();
    }
}