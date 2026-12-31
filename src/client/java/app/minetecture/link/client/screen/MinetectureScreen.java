package app.minetecture.link.client.screen;

import app.minetecture.link.api.MinetectureApi;
import app.minetecture.link.auth.TokenStore;
import app.minetecture.link.client.paste.CreativePaste;
import app.minetecture.link.client.render.GhostRenderer;
import app.minetecture.link.client.select.Selection;
import app.minetecture.link.client.select.UploadScreen;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.settings.Settings;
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
    private static final int BUTTON_WIDTH = 240;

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
        int half = BUTTON_WIDTH / 2 - 2;
        int right = x + BUTTON_WIDTH / 2 + 2;
        int y = top();
        if (TokenStore.isLinked() && playerName == null && !askedName) askName();
        boolean pinned = ShownBuilds.current().isPresent();

        // Row 1: where builds come from. Your builds needs a linked account.
        Button yourBuilds = Button.builder(
                        Component.translatable("screen.minetecture-link.menu.your_builds"),
                        button -> this.minecraft.gui.setScreen(new BuildsScreen(this)))
                .bounds(x, y, half, BUTTON_HEIGHT)
                .build();
        if (!TokenStore.isLinked()) {
            yourBuilds.active = false;
            yourBuilds.setTooltip(Tooltip.create(Component.translatable("screen.minetecture-link.menu.sign_in_first")));
        }
        this.addRenderableWidget(yourBuilds);
        this.addRenderableWidget(Button.builder(
                        Component.translatable("screen.minetecture-link.menu.local_files"),
                        button -> this.minecraft.gui.setScreen(new LocalFilesScreen(this)))
                .bounds(right, y, half, BUTTON_HEIGHT)
                .build());

        // Row 2: the pinned build. Materials and hiding, and moving it into place.
        Button materials = Button.builder(
                        Component.translatable("screen.minetecture-link.menu.materials"),
                        button -> this.minecraft.gui.setScreen(new MaterialsScreen(this)))
                .bounds(x, y + ROW_SPACING, half, BUTTON_HEIGHT)
                .build();
        Button move = Button.builder(
                        Component.translatable("screen.minetecture-link.menu.move"),
                        button -> this.minecraft.gui.setScreen(new MovePinScreen(this)))
                .bounds(right, y + ROW_SPACING, half, BUTTON_HEIGHT)
                .build();
        for (Button needsPin : new Button[] {materials, move}) {
            if (!pinned) {
                needsPin.active = false;
                needsPin.setTooltip(Tooltip.create(Component.translatable("screen.minetecture-link.menu.pin_first")));
            }
            this.addRenderableWidget(needsPin);
        }

        // Row 3: easy place (a setting, not a key) and textured ghosts.
        Button easyPlace = Button.builder(easyPlaceLabel(), button -> {
                    Settings.setEasyPlace(!Settings.easyPlace());
                    button.setMessage(easyPlaceLabel());
                })
                .bounds(x, y + ROW_SPACING * 2, half, BUTTON_HEIGHT)
                .build();
        easyPlace.setTooltip(Tooltip.create(Component.translatable("screen.minetecture-link.menu.easy_place_tip")));
        this.addRenderableWidget(easyPlace);
        this.addRenderableWidget(Button.builder(texturedLabel(), button -> {
                    Settings.setTexturedGhosts(!Settings.texturedGhosts());
                    GhostRenderer.redraw();
                    button.setMessage(texturedLabel());
                })
                .bounds(right, y + ROW_SPACING * 2, half, BUTTON_HEIGHT)
                .build());

        // Row 4: how solid ghosts look, and how far detailed ghosts reach. Both show at once.
        this.addRenderableWidget(new OpacitySlider(x, y + ROW_SPACING * 3, half, BUTTON_HEIGHT));
        this.addRenderableWidget(new DetailRangeSlider(right, y + ROW_SPACING * 3, half, BUTTON_HEIGHT));

        // Row 5: creative paste, with /fill, so it needs creative and permission for /fill.
        Button paste = Button.builder(Component.translatable(CreativePaste.running()
                                ? "screen.minetecture-link.menu.stop_paste"
                                : "screen.minetecture-link.menu.paste"),
                        button -> {
                            if (CreativePaste.running()) {
                                CreativePaste.stop();
                            } else {
                                ShownBuilds.current().ifPresent(CreativePaste::start);
                            }
                            this.onClose();
                        })
                .bounds(x, y + ROW_SPACING * 4, half, BUTTON_HEIGHT)
                .build();
        // Select an area to upload; while selecting, the same button uploads it.
        Button select = Button.builder(Component.translatable(Selection.active()
                                ? (Selection.complete() ? "screen.minetecture-link.menu.upload_area" : "screen.minetecture-link.menu.stop_selecting")
                                : "screen.minetecture-link.menu.select_area"),
                        button -> {
                            if (!Selection.active()) {
                                Selection.start();
                                this.onClose();
                                if (this.minecraft.player != null) this.minecraft.player.sendOverlayMessage(Selection.status());
                            } else if (Selection.complete()) {
                                this.minecraft.gui.setScreen(new UploadScreen(this));
                            } else {
                                Selection.stop();
                                this.rebuildWidgets();
                            }
                        })
                .bounds(right, y + ROW_SPACING * 4, half, BUTTON_HEIGHT)
                .build();
        select.setTooltip(Tooltip.create(Component.translatable("screen.minetecture-link.menu.select_tip")));
        if (!TokenStore.isLinked() && !Selection.active()) {
            select.active = false;
            select.setTooltip(Tooltip.create(Component.translatable("screen.minetecture-link.menu.sign_in_first")));
        }
        this.addRenderableWidget(select);
        paste.setTooltip(Tooltip.create(Component.translatable("screen.minetecture-link.menu.paste_tip")));
        paste.active = CreativePaste.running() || (pinned && CreativePaste.allowed(this.minecraft.player));
        this.addRenderableWidget(paste);

        // Row 6: link, or unlink when this computer is already linked.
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
                .bounds(x, y + ROW_SPACING * 5, BUTTON_WIDTH, BUTTON_HEIGHT)
                .build());

        this.addRenderableWidget(Button.builder(
                        Component.translatable("gui.done"),
                        button -> this.onClose())
                .bounds(x, y + ROW_SPACING * 6 + 8, BUTTON_WIDTH, BUTTON_HEIGHT)
                .build());
    }

    private static Component texturedLabel() {
        return Component.translatable(Settings.texturedGhosts()
                ? "screen.minetecture-link.menu.textured_on"
                : "screen.minetecture-link.menu.textured_off");
    }

    private static Component easyPlaceLabel() {
        return Component.translatable(Settings.easyPlace()
                ? "screen.minetecture-link.menu.easy_place_on"
                : "screen.minetecture-link.menu.easy_place_off");
    }

    /**
     * Forgets the link on this computer, and tells the site to forget the tokens
     * too so they stop working at once. Unlinks here even when the site can't be
     * reached.
     */
    /** The player's name on the site, asked once per game. Game thread only. */
    private static String playerName;
    private static boolean askedName;

    private int top() {
        return Math.max(46, this.height / 2 - 86);
    }

    private void askName() {
        askedName = true;
        TokenStore.accessToken()
                .thenCompose(token -> token.map(MinetectureApi::me)
                        .orElseGet(() -> java.util.concurrent.CompletableFuture.failedFuture(
                                new MinetectureApi.SignedOutException())))
                .whenComplete((me, error) -> this.minecraft.execute(() -> {
                    if (error == null) playerName = me.name();
                    else askedName = false; // Try again next time the menu opens.
                }));
    }

    private static void unlink() {
        playerName = null;
        askedName = false;
        BuildPreviews.clear();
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
        int y = top();
        graphics.centeredText(this.font, this.title, this.width / 2, y - 30, 0xFFFFFFFF);
        // "Hi, Devin" and what is pinned, so the menu says who and what at a glance.
        String pinnedName = ShownBuilds.current().map(s -> MinetectureApi.plain(s.schematic().name())).orElse(null);
        Component greeting = !TokenStore.isLinked()
                ? Component.translatable("screen.minetecture-link.menu.not_linked")
                : playerName == null || playerName.isBlank()
                ? Component.translatable("screen.minetecture-link.menu.linked")
                : Component.translatable("screen.minetecture-link.menu.hi", this.font.plainSubstrByWidth(playerName, 140));
        if (pinnedName != null) {
            greeting = Component.translatable("screen.minetecture-link.menu.greeting_pinned", greeting,
                    this.font.plainSubstrByWidth(pinnedName, 120));
        }
        graphics.centeredText(this.font, greeting, this.width / 2, y - 16, 0xFFA0A0A0);
    }

    /**
     * Goes back to the screen we came from instead of straight to the game.
     * Screen's own version always closes to the game.
     */
    @Override
    public void onClose() {
        Settings.saveNow(); // The opacity slider only saves here.
        this.minecraft.gui.setScreen(this.parent);
    }
}
