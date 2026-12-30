package app.minetecture.link.client.screen;

import app.minetecture.link.api.MinetectureApi;
import app.minetecture.link.auth.TokenStore;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The main Minetecture menu, opened with the "Open Minetecture menu" key (K by default).
 *
 * <p>For now it only shows the layout: the title, the buttons that later features
 * will turn on, and Done. Every piece of text comes from
 * {@code assets/minetecture-link/lang/en_us.json}, so it can be translated.
 */
public class MinetectureScreen extends Screen {

    /** Width of every button in this menu, in GUI pixels. */
    private static final int BUTTON_WIDTH = 200;

    /** Minecraft's standard button height. Other heights stretch the texture. */
    private static final int BUTTON_HEIGHT = 20;

    /** Space between one button's top and the next one's. */
    private static final int ROW_SPACING = 24;

    /** The screen that was open before this one (null when opened from the world). */
    private final Screen parent;

    /**
     * @param parent the screen to go back to when this menu closes, or null to
     *               go back to the game
     */
    public MinetectureScreen(Screen parent) {
        super(Component.translatable("screen.minetecture-link.menu.title"));
        this.parent = parent;
    }

    /**
     * Builds the buttons. Minecraft calls this after the screen knows its size,
     * and again whenever the window is resized, so all positions are worked out
     * from {@code width} and {@code height} here.
     */
    @Override
    protected void init() {
        int x = (this.width - BUTTON_WIDTH) / 2;
        int y = this.height / 4 + 24;

        // Turned on in Phase 2, when builds come from the website.
        Button yourBuilds = Button.builder(
                        Component.translatable("screen.minetecture-link.menu.your_builds"),
                        button -> { })
                .bounds(x, y, BUTTON_WIDTH, BUTTON_HEIGHT)
                .tooltip(Tooltip.create(Component.translatable("screen.minetecture-link.menu.coming_soon")))
                .build();
        yourBuilds.active = false;
        this.addRenderableWidget(yourBuilds);

        // Link, or unlink when this computer is already linked.
        boolean linked = TokenStore.isLinked();
        this.addRenderableWidget(Button.builder(
                        Component.translatable(linked
                                ? "screen.minetecture-link.menu.unlink_account"
                                : "screen.minetecture-link.menu.link_account"),
                        button -> {
                            if (linked) {
                                unlink();
                                this.rebuildWidgets();
                            } else {
                                this.minecraft.gui.setScreen(new LinkScreen(this));
                            }
                        })
                .bounds(x, y + ROW_SPACING, BUTTON_WIDTH, BUTTON_HEIGHT)
                .build());

        this.addRenderableWidget(Button.builder(
                        Component.translatable("gui.done"),
                        button -> this.onClose())
                .bounds(x, y + ROW_SPACING * 3, BUTTON_WIDTH, BUTTON_HEIGHT)
                .build());
    }

    /**
     * Forgets the link on this computer, and tells the site to forget the tokens
     * too so they stop working at once. Unlinks here even when the site can't be
     * reached.
     */
    private static void unlink() {
        TokenStore.load().ifPresent(tokens -> {
            if (tokens.refreshToken() != null) MinetectureApi.revoke(tokens.refreshToken());
            MinetectureApi.revoke(tokens.accessToken());
        });
        TokenStore.clear();
    }

    /** Draws the background and buttons (through super), then the title on top. */
    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        graphics.centeredText(this.font, this.title, this.width / 2, this.height / 4, 0xFFFFFFFF);
    }

    /**
     * Goes back to the screen we came from instead of straight to the game.
     * Screen's own version always closes to the game.
     */
    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
