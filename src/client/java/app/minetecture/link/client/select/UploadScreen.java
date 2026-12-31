package app.minetecture.link.client.select;

import app.minetecture.link.auth.TokenStore;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Names the selected area and uploads it to the player's Minetecture account as a new build. */
public class UploadScreen extends Screen {

    private static final int WIDTH = 240;
    private final Screen parent;
    private EditBox name;
    private String typed = "";
    private Component status = Component.empty();
    private boolean busy;
    private boolean finished;

    public UploadScreen(Screen parent) {
        super(Component.translatable("screen.minetecture-link.upload.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int x = (this.width - WIDTH) / 2;
        int y = this.height / 2 - 30;
        name = new EditBox(this.font, x, y, WIDTH, 20, Component.translatable("screen.minetecture-link.upload.name"));
        name.setMaxLength(64);
        name.setValue(typed.isEmpty() ? "My build" : typed);
        name.setResponder(value -> typed = value);
        this.addRenderableWidget(name);
        this.setInitialFocus(name);

        Component problem = Selection.problem();
        if (status.getString().isEmpty() && problem != null) status = problem;
        if (status.getString().isEmpty() && !TokenStore.isLinked()) {
            status = Component.translatable("screen.minetecture-link.menu.sign_in_first");
        }

        int half = (WIDTH - 4) / 2;
        Button upload = this.addRenderableWidget(Button.builder(
                        Component.translatable("screen.minetecture-link.upload.button"), b -> upload())
                .bounds(x, y + 30, half, 20).build());
        upload.active = !busy && !finished && problem == null && TokenStore.isLinked();
        this.addRenderableWidget(Button.builder(Component.translatable(finished ? "gui.done" : "gui.cancel"),
                        b -> this.onClose())
                .bounds(x + half + 4, y + 30, half, 20).build());
        if (!finished) {
            this.addRenderableWidget(Button.builder(Component.translatable("screen.minetecture-link.menu.stop_selecting"),
                            b -> {
                                Selection.stop();
                                this.onClose();
                            })
                    .bounds(x, y + 54, WIDTH, 20).build()).active = !busy;
        }
    }

    private void upload() {
        String chosen = name.getValue().trim().isEmpty() ? "My build" : name.getValue().trim();
        busy = true;
        status = Component.translatable("message.minetecture-link.upload.reading", 0);
        this.rebuildWidgets();
        Component refused = AreaCapture.start(chosen, message -> status = message, problem -> {
            busy = false;
            if (problem == null || problem.getString().startsWith("Uploaded")) {
                finished = true;
                Selection.stop();
                status = problem == null
                        ? Component.translatable("message.minetecture-link.upload.done", chosen)
                        : problem;
            } else {
                status = problem;
            }
            if (this.minecraft.gui.screen() == this) this.rebuildWidgets();
            else if (this.minecraft.player != null) this.minecraft.player.sendSystemMessage(status);
        });
        if (refused != null) {
            busy = false;
            status = refused;
            this.rebuildWidgets();
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        graphics.centeredText(this.font, this.title, this.width / 2, this.height / 2 - 70, 0xFFFFFFFF);
        if (Selection.complete()) {
            graphics.centeredText(this.font, Component.translatable("message.minetecture-link.select.size",
                    Selection.sizeX(), Selection.sizeY(), Selection.sizeZ()), this.width / 2, this.height / 2 - 52, 0xFFA0A0A0);
        }
        graphics.centeredText(this.font, status, this.width / 2, this.height / 2 + 62, 0xFFA0A0A0);
    }

    @Override
    public boolean isPauseScreen() {
        return false; // Reading the area runs on game ticks.
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
