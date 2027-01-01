package app.minetecture.link.mixin.client;

import app.minetecture.link.client.render.GhostRenderer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tells the ghosts when a block in the world changes, the same moment Minecraft
 * marks its own chunk section for redrawing, so only that section is compared again.
 */
@Mixin(ClientLevel.class)
public class ClientLevelMixin {

    @Inject(method = "sendBlockUpdated", at = @At("HEAD"))
    private void minetecture$blockChanged(BlockPos pos, BlockState oldState, BlockState newState, int flags, CallbackInfo ci) {
        if (oldState != newState) GhostRenderer.blockChanged(pos);
    }
}
