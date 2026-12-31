package app.minetecture.link.client.screen;

import app.minetecture.link.client.pins.PinStore;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/**
 * Nudges the pinned build into place: one block at a time along X, Y or Z
 * (ten with Shift), or straight to where the player stands.
 */
public class MovePinScreen extends Screen {

    private static final int BUTTON_HEIGHT = 20;
    private final Screen parent;

    public MovePinScreen(Screen parent) {
        super(Component.translatable("screen.minetecture-link.move.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int center = this.width / 2;
        int y = this.height / 2 - 40;
        String[] axes = {"X", "Y", "Z"};
        for (int a = 0; a < 3; a++) {
            int axis = a;
            int rowY = y + a * 24;
            this.addRenderableWidget(Button.builder(Component.literal(axes[a] + " -"), b -> move(axis, -1))
                    .bounds(center - 104, rowY, 60, BUTTON_HEIGHT).build());
            this.addRenderableWidget(Button.builder(Component.literal(axes[a] + " +"), b -> move(axis, 1))
                    .bounds(center + 44, rowY, 60, BUTTON_HEIGHT).build());
        }
        this.addRenderableWidget(Button.builder(Component.translatable("screen.minetecture-link.move.here"), b -> {
            if (this.minecraft.player == null) return;
            BlockPos at = this.minecraft.player.blockPosition();
            moveTo(at.getX(), at.getY(), at.getZ());
        }).bounds(center - 104, y + 80, 100, BUTTON_HEIGHT).build());
        this.addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> this.onClose())
                .bounds(center + 4, y + 80, 100, BUTTON_HEIGHT).build());
    }

    private void move(int axis, int sign) {
        ShownBuild shown = ShownBuilds.current().orElse(null);
        if (shown == null) return;
        int step = sign * (this.minecraft.hasShiftDown() ? 10 : 1);
        moveTo(shown.pinX() + (axis == 0 ? step : 0), shown.pinY() + (axis == 1 ? step : 0),
                shown.pinZ() + (axis == 2 ? step : 0));
    }

    private void moveTo(int x, int y, int z) {
        ShownBuilds.moveTo(x, y, z);
        ShownBuilds.current().ifPresent(PinStore::moved);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        graphics.centeredText(this.font, this.title, this.width / 2, this.height / 2 - 70, 0xFFFFFFFF);
        ShownBuild shown = ShownBuilds.current().orElse(null);
        Component where = shown == null
                ? Component.translatable("screen.minetecture-link.materials.nothing_pinned")
                : Component.translatable("screen.minetecture-link.move.corner", shown.pinX(), shown.pinY(), shown.pinZ());
        graphics.centeredText(this.font, where, this.width / 2, this.height / 2 - 56, 0xFFA0A0A0);
        String[] axes = {"X", "Y", "Z"};
        if (shown != null) {
            int[] values = {shown.pinX(), shown.pinY(), shown.pinZ()};
            for (int a = 0; a < 3; a++) {
                graphics.centeredText(this.font, Component.literal(axes[a] + " " + values[a]),
                        this.width / 2, this.height / 2 - 40 + a * 24 + 6, 0xFFFFFFFF);
            }
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false; // So the ghosts can be seen moving behind the menu.
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
