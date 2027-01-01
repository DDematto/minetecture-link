package app.minetecture.link.client.screen;

import app.minetecture.link.MinetectureLink;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/** The menu's colors (the website's: near-black, off-white and emerald) and icons, in one place. */
final class Ui {

    static final int PANEL = 0xEE0B0C0E;
    static final int LINE = 0x1AFFFFFF;
    static final int BUTTON = 0x17FFFFFF;
    static final int BUTTON_HOVER = 0x30FFFFFF;
    static final int ACCENT = 0xFF10B981;
    static final int ACCENT_HOVER = 0xFF34D399;
    static final int ACCENT_SOFT = 0x2610B981;
    static final int CHIP = 0xB0000000;
    /** Text on the green buttons, as on the website. */
    static final int ON_ACCENT = 0xFF0A0A0A;
    static final int TEXT = 0xFFE7E7EA;
    static final int MUTED = 0xFF9AA0A6;
    static final int DIM = 0xFF6B7177;
    static final int RED = 0xFFFF8A80;
    static final int GREEN = 0xFF10B981;
    static final int TRACK = 0x24FFFFFF;

    /** The 8 by 8 icons in {@code textures/gui/icons.png}, in order. */
    enum Icon { CLOSE, GEAR, GLOBE, BACK, EYE, EYE_OFF, BIN, FOLDER, EXTERNAL, PLUS, LIST, DOWN, SEARCH }

    private static final Identifier ICONS = Identifier.fromNamespaceAndPath(MinetectureLink.MOD_ID, "textures/gui/icons.png");

    private Ui() {
    }

    static void icon(GuiGraphicsExtractor graphics, Icon icon, int x, int y) {
        float u0 = icon.ordinal() / 16f;
        graphics.blit(ICONS, x, y, x + 8, y + 8, u0, u0 + 1 / 16f, 0f, 1f);
    }

    private static final Identifier LOGO = Identifier.fromNamespaceAndPath(MinetectureLink.MOD_ID, "textures/gui/logo.png");

    /** The Minetecture mark (the emerald cube with its door and spark), 12 by 12. */
    static void logo(GuiGraphicsExtractor graphics, int x, int y) {
        graphics.blit(LOGO, x, y, x + 12, y + 12, 0f, 1f, 0f, 1f);
    }

    /** A 1-pixel dashed outline. */
    static void dashed(GuiGraphicsExtractor graphics, int x, int y, int w, int h, int color) {
        for (int i = 0; i < w; i += 4) {
            graphics.fill(x + i, y, Math.min(x + i + 2, x + w), y + 1, color);
            graphics.fill(x + i, y + h - 1, Math.min(x + i + 2, x + w), y + h, color);
        }
        for (int i = 0; i < h; i += 4) {
            graphics.fill(x, y + i, x + 1, Math.min(y + i + 2, y + h), color);
            graphics.fill(x + w - 1, y + i, x + w, Math.min(y + i + 2, y + h), color);
        }
    }
}
