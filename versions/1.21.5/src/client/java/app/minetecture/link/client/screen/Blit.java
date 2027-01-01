package app.minetecture.link.client.screen;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/** Draws part of a picture, given as fractions of it, between two corners. */
final class Blit {

    /** Minecraft counted parts in pixels, so pretend that every picture is this big. */
    private static final int SIZE = 4096;

    private Blit() {
    }

    static void blit(GuiGraphics graphics, ResourceLocation picture, int x0, int y0, int x1, int y1,
                     float u0, float u1, float v0, float v1) {
        graphics.blit(RenderType::guiTextured, picture, x0, y0, u0 * SIZE, v0 * SIZE, x1 - x0, y1 - y0,
                Math.round((u1 - u0) * SIZE), Math.round((v1 - v0) * SIZE), SIZE, SIZE);
    }
}
