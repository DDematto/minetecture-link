package app.minetecture.link.client.screen;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.network.chat.Component;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/**
 * A flat slider over whole numbers: the name on the left, the value on the right,
 * and a thin track below. Each new number is passed on at once.
 */
final class FlatSlider extends AbstractSliderButton {

    static final int HEIGHT = 18;

    private final String name;
    private final int min;
    private final int max;
    private final int step;
    private final IntFunction<String> valueText;
    private final IntConsumer onChange;
    private int last;

    FlatSlider(int x, int y, int width, String name, int min, int max, int step, int value,
               IntFunction<String> valueText, IntConsumer onChange) {
        super(x, y, width, HEIGHT, Component.literal(name),
                max <= min ? 0 : (Math.max(min, Math.min(max, value)) - min) / (double) (max - min));
        this.name = name;
        this.min = min;
        this.max = Math.max(min, max);
        this.step = Math.max(1, step);
        this.valueText = valueText;
        this.onChange = onChange;
        this.last = number();
    }

    int number() {
        int steps = (max - min) / step;
        return steps <= 0 ? min : min + (int) Math.round(this.value * steps) * step;
    }

    @Override
    protected void updateMessage() {
        setMessage(Component.literal(name + ": " + valueText.apply(number())));
    }

    @Override
    protected void applyValue() {
        int now = number();
        if (now == last) return;
        last = now;
        onChange.accept(now);
    }

    @Override
    public void extractWidgetRenderState(GuiGraphicsExtractor graphics) {
        Font font = Minecraft.getInstance().font;
        int x = getX(), y = getY(), w = getWidth();
        graphics.text(font, name, x, y + 1, this.active ? Ui.TEXT : Ui.DIM, false);
        String value = valueText.apply(number());
        graphics.text(font, value, x + w - font.width(value), y + 1, this.active ? Ui.MUTED : Ui.DIM, false);
        int track = y + 13;
        graphics.fill(x, track, x + w, track + 2, Ui.TRACK);
        int knob = x + (int) Math.round(this.value * (w - 4));
        if (this.active) graphics.fill(x, track, knob + 2, track + 2, Ui.GREEN);
        int knobColor = !this.active ? Ui.DIM : this.isHovered() || this.isFocused() ? 0xFFFFFFFF : 0xFFD8DCE0;
        graphics.fill(knob, track - 3, knob + 4, track + 5, knobColor);
    }
}
