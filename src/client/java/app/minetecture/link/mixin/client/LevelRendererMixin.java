package app.minetecture.link.mixin.client;

import app.minetecture.link.client.render.GhostRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Draws the ghosts when the Improved Transparency setting is on. Fabric API has no event between
 * the end of see-through blocks and the labels that show through walls.
 */
@Mixin(LevelRenderer.class)
public class LevelRendererMixin {

    /** Runs every frame, right after see-through blocks, whether or not anything has an outline. */
    @Inject(method = "executeOutline", at = @At("HEAD"))
    private void drawGhosts(CallbackInfo ci) {
        GhostRenderer.beforeLabels();
    }
}
