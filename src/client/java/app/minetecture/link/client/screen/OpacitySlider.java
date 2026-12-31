package app.minetecture.link.client.screen;

import app.minetecture.link.settings.Settings;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.network.chat.Component;

/** How solid ghosts look, from 10% to 100%. Changes show at once; saved when the menu closes. */
final class OpacitySlider extends AbstractSliderButton {

    OpacitySlider(int x, int y, int width, int height) {
        super(x, y, width, height, Component.empty(), (Settings.ghostOpacity() - 0.1) / 0.9);
        updateMessage();
    }

    private double opacity() {
        return 0.1 + this.value * 0.9;
    }

    @Override
    protected void updateMessage() {
        setMessage(Component.translatable("screen.minetecture-link.menu.opacity",
                Math.round(opacity() * 100)));
    }

    @Override
    protected void applyValue() {
        Settings.setGhostOpacity(opacity());
    }
}
