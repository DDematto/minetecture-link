package app.minetecture.link.client.screen;

import app.minetecture.link.api.MinetectureApi.DeviceCode;
import app.minetecture.link.auth.DeviceLogin;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.net.URI;

/**
 * Links this computer to a Minetecture account with a short code.
 *
 * <p>The player opens the link page in their browser (Minecraft asks first, as it
 * does for every link), signs in there and approves the code shown here. This
 * screen never asks for a password. {@link DeviceLogin} does the waiting off the
 * game thread; this screen only reads its state each frame.
 */
public class LinkScreen extends Screen {

    private static final int BUTTON_WIDTH = 200;
    private static final int BUTTON_HEIGHT = 20;

    private static final int WHITE = 0xFFFFFFFF;
    private static final int GRAY = 0xFFA0A0A0;
    private static final int GREEN = 0xFF55FF55;
    private static final int RED = 0xFFFF5555;

    private final Screen parent;
    private DeviceLogin login;

    private Button openPage;
    private Button done;

    public LinkScreen(Screen parent) {
        super(Component.translatable("screen.minetecture-link.link.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        // init() runs again on resize: keep the sign-in that is already going.
        if (login == null) login = DeviceLogin.start();

        int x = (this.width - BUTTON_WIDTH) / 2;
        int y = this.height / 2 + 30;

        openPage = this.addRenderableWidget(Button.builder(
                        Component.translatable("screen.minetecture-link.link.open_page"),
                        button -> {
                            DeviceCode code = login.code();
                            if (code != null) {
                                ConfirmLinkScreen.confirmLink(this, URI.create(code.verificationUriComplete()))
                                        .onPress(button);
                            }
                        })
                .bounds(x, y, BUTTON_WIDTH, BUTTON_HEIGHT)
                .build());

        done = this.addRenderableWidget(Button.builder(
                        Component.translatable("gui.cancel"),
                        button -> this.onClose())
                .bounds(x, y + 24, BUTTON_WIDTH, BUTTON_HEIGHT)
                .build());
        updateButtons();
    }

    @Override
    public void tick() {
        updateButtons();
    }

    private void updateButtons() {
        DeviceLogin.State state = login.state();
        openPage.active = state == DeviceLogin.State.WAITING;
        boolean finished = state != DeviceLogin.State.ASKING && state != DeviceLogin.State.WAITING;
        done.setMessage(Component.translatable(finished ? "gui.done" : "gui.cancel"));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        int center = this.width / 2;
        int top = this.height / 2 - 60;
        graphics.centeredText(this.font, this.title, center, top, WHITE);

        DeviceCode code = login.code();
        switch (login.state()) {
            case ASKING -> graphics.centeredText(this.font,
                    Component.translatable("screen.minetecture-link.link.asking"), center, top + 30, GRAY);
            case WAITING -> {
                graphics.centeredText(this.font,
                        Component.translatable("screen.minetecture-link.link.step", code.verificationUri()),
                        center, top + 18, GRAY);
                graphics.centeredText(this.font, Component.literal(code.shownCode()), center, top + 38, WHITE);
                graphics.centeredText(this.font,
                        Component.translatable("screen.minetecture-link.link.waiting"), center, top + 58, GRAY);
            }
            case LINKED -> graphics.centeredText(this.font,
                    Component.translatable("screen.minetecture-link.link.linked"), center, top + 30, GREEN);
            case DENIED -> graphics.centeredText(this.font,
                    Component.translatable("screen.minetecture-link.link.denied"), center, top + 30, RED);
            case EXPIRED -> graphics.centeredText(this.font,
                    Component.translatable("screen.minetecture-link.link.expired"), center, top + 30, RED);
            case FAILED -> graphics.centeredText(this.font,
                    Component.literal(login.message()), center, top + 30, RED);
            case CANCELLED -> { }
        }
    }

    @Override
    public void onClose() {
        login.cancel();
        this.minecraft.gui.setScreen(this.parent);
    }
}
