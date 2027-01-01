package app.minetecture.link.mixin.client;

import app.minetecture.link.client.move.BuildMove;
import app.minetecture.link.client.select.Selection;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * While carrying a build, the mouse wheel moves the build; while selecting an area,
 * it stretches or moves the box. The hotbar stays as it is then.
 */
@Mixin(MouseHandler.class)
public class MouseHandlerMixin {

    @Shadow
    @Final
    private Minecraft minecraft;

    /** Small scroll amounts added up, so a trackpad moves one block per notch's worth, not per event. */
    private double minetecture$scrolled;

    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void minetecture$scroll(long window, double xOffset, double yOffset, CallbackInfo ci) {
        boolean ours = this.minecraft.gui.screen() == null
                && (BuildMove.active() || Selection.complete());
        if (!ours) {
            minetecture$scrolled = 0;
            return;
        }
        ci.cancel();
        minetecture$scrolled += yOffset;
        while (Math.abs(minetecture$scrolled) >= 1 - 1e-6) {
            double step = Math.signum(minetecture$scrolled);
            minetecture$scrolled -= step;
            if (!BuildMove.onScroll(this.minecraft, step)) {
                Selection.onScroll(this.minecraft, step);
            }
        }
    }
}
