package app.minetecture.link.client.screen;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;

/** A flat button: a soft box with an optional icon and a label, instead of Minecraft's stone button. */
final class FlatButton extends Button {

    enum Style {
        /** A soft gray box. */
        PLAIN,
        /** The green main action. */
        ACCENT,
        /** Red text, for removing. */
        DANGER,
        /** Just the icon; a box shows on hover. */
        ICON,
        /** An icon on a dark chip, over a picture. */
        CHIP,
        /** One part of a row of choices; green when chosen. */
        SEGMENT,
        /** A tab: text, underlined in green when chosen. */
        TAB,
        /** Text on the left, as in a list. */
        ROW,
        /** Text on the left and an on/off switch on the right. */
        SWITCH
    }

    private final Ui.Icon icon;
    private final Style style;
    private final BooleanSupplier chosen;

    FlatButton(int x, int y, int w, int h, Component label, Ui.Icon icon, Style style, BooleanSupplier chosen, OnPress onPress) {
        super(x, y, w, h, label, onPress, DEFAULT_NARRATION);
        this.icon = icon;
        this.style = style;
        this.chosen = chosen == null ? () -> false : chosen;
    }

    @Override
    public void extractContents(GuiGraphicsExtractor graphics) {
        Font font = Minecraft.getInstance().font;
        boolean hot = this.active && this.isHovered();
        boolean on = chosen.getAsBoolean();
        int x = getX(), y = getY(), w = getWidth(), h = getHeight();
        int box = switch (style) {
            case ACCENT -> hot ? Ui.ACCENT_HOVER : Ui.ACCENT;
            case SEGMENT -> on ? (hot ? Ui.ACCENT_HOVER : Ui.ACCENT) : hot ? Ui.BUTTON_HOVER : Ui.BUTTON;
            case ICON, TAB, ROW, SWITCH -> hot ? Ui.BUTTON_HOVER : 0;
            case CHIP -> hot ? 0xE0000000 : Ui.CHIP;
            default -> hot ? Ui.BUTTON_HOVER : Ui.BUTTON;
        };
        if (!this.active && style != Style.ICON && style != Style.TAB) box = 0x0CFFFFFF;
        if (box != 0) graphics.fill(x, y, x + w, y + h, box);

        int color = !this.active ? Ui.DIM
                : style == Style.ACCENT || (style == Style.SEGMENT && on) ? Ui.ON_ACCENT
                : style == Style.DANGER ? Ui.RED
                : style == Style.TAB ? (on ? Ui.TEXT : Ui.MUTED)
                : Ui.TEXT;
        String text = getMessage().getString();
        int textY = y + (h - 8) / 2;
        if (style == Style.ROW || style == Style.SWITCH) {
            int room = w - 6 - (style == Style.SWITCH ? 22 : 0);
            graphics.text(font, font.plainSubstrByWidth(text, room), x + 3, textY, color, false);
            if (style == Style.SWITCH) {
                int sx = x + w - 20, sy = y + (h - 8) / 2;
                graphics.fill(sx, sy, sx + 16, sy + 8, on ? Ui.ACCENT : Ui.TRACK);
                int knob = on ? sx + 9 : sx + 1;
                graphics.fill(knob, sy + 1, knob + 6, sy + 7, 0xFFFFFFFF);
            }
            return;
        }
        int textW = text.isEmpty() ? 0 : Math.min(font.width(text), w - 4 - (icon != null ? 12 : 0));
        int total = (icon != null ? 8 : 0) + (icon != null && textW > 0 ? 4 : 0) + textW;
        int left = x + (w - total) / 2;
        if (icon != null) {
            Ui.icon(graphics, icon, left, y + (h - 8) / 2);
            left += 12;
        }
        if (textW > 0) graphics.text(font, font.plainSubstrByWidth(text, textW), left, textY, color, false);
        if (style == Style.TAB && on) graphics.fill(x, y + h - 2, x + w, y + h, Ui.GREEN);
    }
}
