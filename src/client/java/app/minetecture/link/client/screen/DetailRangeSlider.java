package app.minetecture.link.client.screen;

import app.minetecture.link.settings.Settings;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.network.chat.Component;

/** How far detailed ghosts reach, from 32 to 128 blocks in steps of 16. Beyond it, the far view. */
final class DetailRangeSlider extends AbstractSliderButton {

    DetailRangeSlider(int x, int y, int width, int height) {
        super(x, y, width, height, Component.empty(), (Settings.detailRange() - 32) / 96.0);
        updateMessage();
    }

    private int blocks() {
        return 32 + (int) Math.round(this.value * 6) * 16;
    }

    @Override
    protected void updateMessage() {
        setMessage(Component.translatable("screen.minetecture-link.menu.detail_range", blocks()));
    }

    @Override
    protected void applyValue() {
        Settings.setDetailRange(blocks());
    }
}
