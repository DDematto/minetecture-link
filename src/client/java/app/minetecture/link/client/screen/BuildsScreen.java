package app.minetecture.link.client.screen;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.api.MinetectureApi;
import app.minetecture.link.api.MinetectureApi.BuildSummary;
import app.minetecture.link.auth.TokenStore;
import app.minetecture.link.client.pins.PinStore;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.LitematicaReader;
import app.minetecture.link.schematic.Schematic;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The player's builds from the website. Picking one downloads it (only when it
 * changed since the last download) and pins it where the player stands.
 *
 * <p>Asks the site once when opened, and again with Refresh. Nothing polls.
 */
public class BuildsScreen extends Screen {

    private static final int BUTTON_WIDTH = 260;
    private static final int BUTTON_HEIGHT = 20;
    private static final int ROW_SPACING = 22;
    private static final int MAX_PER_PAGE = 6;
    private static final int PANEL_WIDTH = 150;

    private static final int GRAY = 0xFFA0A0A0;
    private static final int RED = 0xFFFF5555;

    /** Builds being downloaded, across every copy of this screen. Game thread only. */
    private static final java.util.Set<String> DOWNLOADING = new java.util.HashSet<>();

    private final Screen parent;

    /** The list, once it has come back. Read and written on the game thread only. */
    private List<BuildSummary> builds;
    private String status = "";
    private boolean statusIsError;
    private int page;
    private boolean busy;
    private int perPage = MAX_PER_PAGE;
    private int panelWidth, panelX, panelTop, panelBottom;
    /** The list's buttons and their builds, for the picture of the one pointed at. */
    private final List<java.util.Map.Entry<Button, BuildSummary>> rows = new java.util.ArrayList<>();
    private BuildSummary featured;

    public BuildsScreen(Screen parent) {
        super(Component.translatable("screen.minetecture-link.builds.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        if (builds == null && !busy) refresh();

        // A picture panel beside the list when the window is wide enough.
        panelWidth = this.width >= 380 ? PANEL_WIDTH : 0;
        int listWidth = Math.min(BUTTON_WIDTH, this.width - 20 - (panelWidth > 0 ? panelWidth + 8 : 0));
        int total = listWidth + (panelWidth > 0 ? panelWidth + 8 : 0);
        int x = (this.width - total) / 2;
        panelX = x + listWidth + 8;
        int top = 48;
        int bottom = this.height - 28;
        panelTop = top;
        panelBottom = bottom - 28;
        perPage = Math.max(1, Math.min(MAX_PER_PAGE, (bottom - 24 - top) / ROW_SPACING));
        rows.clear();
        if (builds != null) {
            page = Math.min(page, Math.max(0, (builds.size() - 1) / perPage));
            int first = page * perPage;
            for (int i = first; i < Math.min(builds.size(), first + perPage); i++) {
                BuildSummary build = builds.get(i);
                String label = panelWidth > 0 ? build.name()
                        : build.name() + "  (" + build.sizeX() + "×" + build.sizeY() + "×" + build.sizeZ() + ")";
                Button button = this.addRenderableWidget(Button.builder(Component.literal(label), b -> pin(build))
                        .bounds(x, top + (i - first) * ROW_SPACING, listWidth, BUTTON_HEIGHT)
                        .build());
                button.active = !busy;
                rows.add(java.util.Map.entry(button, build));
            }
        }

        int width = total;
        int third = (width - 8) / 3;
        Button previous = this.addRenderableWidget(Button.builder(Component.literal("<"), b -> {
            page--;
            this.rebuildWidgets();
        }).bounds(x, bottom - 24, 20, BUTTON_HEIGHT).build());
        previous.active = page > 0;
        Button next = this.addRenderableWidget(Button.builder(Component.literal(">"), b -> {
            page++;
            this.rebuildWidgets();
        }).bounds(x + width - 20, bottom - 24, 20, BUTTON_HEIGHT).build());
        next.active = builds != null && (page + 1) * perPage < builds.size();

        Button refresh = this.addRenderableWidget(Button.builder(
                        Component.translatable("screen.minetecture-link.builds.refresh"), b -> refresh())
                .bounds(x, bottom, third, BUTTON_HEIGHT).build());
        refresh.active = !busy;
        this.addRenderableWidget(Button.builder(
                        Component.translatable("screen.minetecture-link.builds.unpin"), b -> {
                            ShownBuilds.clear();
                            setStatus(Component.translatable("screen.minetecture-link.builds.unpinned").getString(), false);
                        })
                .bounds(x + third + 4, bottom, third, BUTTON_HEIGHT).build());
        this.addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> this.onClose())
                .bounds(x + 2 * (third + 4), bottom, width - 2 * (third + 4), BUTTON_HEIGHT).build());
    }

    private void refresh() {
        busy = true;
        setStatus(Component.translatable("screen.minetecture-link.builds.loading").getString(), false);
        TokenStore.accessToken()
                .thenCompose(token -> token
                        .map(MinetectureApi::builds)
                        .orElseGet(() -> CompletableFuture.failedFuture(new MinetectureApi.SignedOutException())))
                .whenComplete((list, error) -> this.minecraft.execute(() -> {
                    busy = false;
                    if (error != null) {
                        setStatus(messageOf(error), true);
                    } else {
                        builds = list;
                        page = 0;
                        setStatus(list.isEmpty()
                                ? Component.translatable("screen.minetecture-link.builds.empty").getString()
                                : "", false);
                    }
                    this.rebuildWidgets();
                }));
        this.rebuildWidgets();
    }

    /** Downloads the build if it changed, reads it, and pins it at the player's feet. */
    private void pin(BuildSummary build) {
        if (this.minecraft.player == null || !DOWNLOADING.add(build.id())) return; // One download per build.
        BlockPos at = this.minecraft.player.blockPosition();
        busy = true;
        setStatus(Component.translatable("screen.minetecture-link.builds.downloading", build.name()).getString(), false);
        this.rebuildWidgets();

        Path file = TokenStore.folder().resolve("builds").resolve(safeName(build.id()) + ".litematic");
        String cachedVersion = BuildCache.versionOf(build.id());
        boolean haveFile = java.nio.file.Files.isRegularFile(file);
        CompletableFuture.completedFuture(null)
                .thenCompose(ignored -> TokenStore.accessToken()) // A throw here still reaches whenComplete.
                .thenCompose(token -> token
                        .map(t -> MinetectureApi.downloadBuild(t, build.id(), haveFile ? cachedVersion : null, file))
                        .orElseGet(() -> CompletableFuture.failedFuture(new MinetectureApi.SignedOutException())))
                .thenApply(version -> {
                    try {
                        Schematic read = LitematicaReader.read(file); // Off the game thread: big files take a moment.
                        BuildCache.remember(build.id(), version); // Only once it reads, so a bad file is fetched again.
                        return read;
                    } catch (java.io.IOException | RuntimeException e) {
                        BuildCache.forget(build.id());
                        throw new MinetectureApi.ApiException("Couldn't read the build: " + e.getMessage());
                    }
                })
                .whenComplete((schematic, error) -> this.minecraft.execute(() -> {
                    busy = false;
                    DOWNLOADING.remove(build.id());
                    if (error != null) {
                        MinetectureLink.LOGGER.warn("Couldn't pin {}", build.id(), error);
                        setStatus(messageOf(error), true);
                        this.rebuildWidgets();
                        return;
                    }
                    show(schematic, at, file);
                    if (this.minecraft.gui.screen() == this) this.onClose(); // Unless the player moved on.
                }));
    }

    private static void show(Schematic schematic, BlockPos at, Path file) {
        ShownBuild shown = new ShownBuild(schematic, at.getX(), at.getY(), at.getZ());
        ShownBuilds.show(shown);
        PinStore.pinned(file, shown);
    }

    private void setStatus(String text, boolean error) {
        status = text;
        statusIsError = error;
    }

    private static String messageOf(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && !(cause instanceof MinetectureApi.ApiException)) cause = cause.getCause();
        return cause instanceof MinetectureApi.ApiException
                ? cause.getMessage()
                : "Couldn't reach Minetecture. Check your connection and try again.";
    }

    /** Build ids come from the site; keep only safe file-name characters anyway. */
    private static String safeName(String id) {
        return id.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        graphics.centeredText(this.font, this.title, this.width / 2, 16, 0xFFFFFFFF);
        if (!status.isEmpty()) {
            graphics.centeredText(this.font, Component.literal(status), this.width / 2, 32,
                    statusIsError ? RED : GRAY);
        }
        if (panelWidth > 0) drawPanel(graphics);
    }

    /** The picture and details of the build pointed at, or the first one on the page. */
    private void drawPanel(GuiGraphicsExtractor graphics) {
        for (java.util.Map.Entry<Button, BuildSummary> row : rows) {
            if (row.getKey().isHovered() || row.getKey().isFocused()) featured = row.getValue();
        }
        if (featured == null || rows.stream().noneMatch(r -> r.getValue() == featured)) {
            featured = rows.isEmpty() ? null : rows.getFirst().getValue();
        }
        int x0 = panelX, y0 = panelTop, x1 = panelX + panelWidth, y1 = panelBottom;
        if (y1 - y0 < 40) return;
        graphics.fill(x0, y0, x1, y1, 0xA0000000);
        graphics.outline(x0, y0, panelWidth, y1 - y0, 0xFF505050);
        if (featured == null) return;

        // The picture, as large as fits above three lines of text, keeping its shape.
        int textHeight = 3 * 11 + 6;
        int boxW = panelWidth - 8, boxH = Math.max(0, y1 - y0 - 8 - textHeight);
        BuildPreviews.Picture picture = BuildPreviews.of(featured);
        if (picture.texture() != null && boxH > 16) {
            float scale = Math.min(boxW / (float) picture.width(), boxH / (float) picture.height());
            int w = Math.max(1, Math.round(picture.width() * scale)), h = Math.max(1, Math.round(picture.height() * scale));
            int px = x0 + 4 + (boxW - w) / 2, py = y0 + 4 + (boxH - h) / 2;
            graphics.blit(picture.texture(), px, py, px + w, py + h, 0f, 1f, 0f, 1f);
        } else if (boxH > 16) {
            Component note = Component.translatable(picture.loading()
                    ? "screen.minetecture-link.builds.picture_loading"
                    : "screen.minetecture-link.builds.no_picture");
            graphics.centeredText(this.font, note, x0 + panelWidth / 2, y0 + 4 + boxH / 2 - 4, GRAY);
        }
        int ty = y1 - textHeight + 2;
        String name = this.font.plainSubstrByWidth(featured.name(), boxW);
        graphics.text(this.font, name, x0 + 4, ty, 0xFFFFFFFF);
        graphics.text(this.font, Component.translatable("screen.minetecture-link.builds.details",
                featured.sizeX(), featured.sizeY(), featured.sizeZ(), featured.versionNumber()), x0 + 4, ty + 11, GRAY);
        graphics.text(this.font, Component.translatable("screen.minetecture-link.builds.click_to_pin"),
                x0 + 4, ty + 22, GRAY);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
