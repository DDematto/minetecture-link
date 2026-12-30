package app.minetecture.link.mixin.client;

import app.minetecture.link.client.render.GhostRenderer;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Frees the ghost renderer's graphics memory when Minecraft's own renderer closes.
 * Fabric API has no event for this, so it needs a mixin.
 */
@Mixin(GameRenderer.class)
public class GameRendererMixin {

    /** Runs at the end of {@code GameRenderer.close()}, once, while the game shuts down. */
    @Inject(method = "close", at = @At("RETURN"))
    private void closeGhostRenderer(CallbackInfo ci) {
        GhostRenderer.close();
    }
}