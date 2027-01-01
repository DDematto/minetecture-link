package app.minetecture.link.mixin.client;

import app.minetecture.link.client.move.BuildMove;
import app.minetecture.link.client.render.EasyPlace;
import app.minetecture.link.client.select.Selection;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Lets the mod take a click before Minecraft breaks or places a block: area
 * selection takes both buttons, and easy place takes right click. Fabric's use
 * events fire only once Minecraft has picked the block under the crosshair, and
 * easy place aims at ghosts, which aren't blocks.
 */
@Mixin(Minecraft.class)
public class MinecraftMixin {

    @Shadow
    private int rightClickDelay;

    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void minetecture$use(CallbackInfo ci) {
        Minecraft client = (Minecraft) (Object) this;
        if (BuildMove.onClick(client, false)
                || Selection.onClick(client, false)) {
            this.rightClickDelay = 4; // The same pace as holding right click normally.
            ci.cancel();
        } else if (EasyPlace.onUse(client)) {
            this.rightClickDelay = EasyPlace.delay(client);
            ci.cancel();
        }
    }

    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void minetecture$attack(CallbackInfoReturnable<Boolean> cir) {
        if (BuildMove.onClick((Minecraft) (Object) this, true)
                || Selection.onClick((Minecraft) (Object) this, true)) cir.setReturnValue(false);
    }

    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void minetecture$keepAttacking(boolean held, CallbackInfo ci) {
        if (Selection.active() || BuildMove.active()) {
            ci.cancel(); // Holding left click while selecting or moving breaks nothing.
        }
    }
}
