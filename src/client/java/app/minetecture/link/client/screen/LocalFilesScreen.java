package app.minetecture.link.client.screen;

import app.minetecture.link.MinetectureLink;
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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * Schematic files on this computer: every .litematic in the game's
 * {@code schematics} folder (the same one Litematica uses), newest first. Click
 * one to pin it where you stand.
 */
public class LocalFilesScreen extends Screen {

    private static final int WIDTH = 300;
    private static final int BUTTON_HEIGHT = 20;
    private static final int ROW_SPACING = 22;
    private static final int MAX_PER_PAGE = 7;
    /** Folders deeper than this, and lists longer than this, are left out. */
    private static final int MAX_DEPTH = 4;
    private static final int MAX_FILES = 500;

    private final Screen parent;
    private final Path folder;
    private List<Path> files;
    private int page;
    private int perPage = MAX_PER_PAGE;
    private String status = "";
    private boolean loading;

    public LocalFilesScreen(Screen parent) {
        super(Component.translatable("screen.minetecture-link.files.title"));
        this.parent = parent;
        this.folder = net.minecraft.client.Minecraft.getInstance().gameDirectory.toPath().resolve("schematics");
    }

    @Override
    protected void init() {
        if (files == null) files = list();
        int x = (this.width - WIDTH) / 2;
        int top = 40;
        int bottom = this.height - 28;
        // As many rows as fit above the page buttons, so small windows don't overlap.
        perPage = Math.max(1, Math.min(MAX_PER_PAGE, (bottom - 24 - top) / ROW_SPACING));
        page = Math.min(page, Math.max(0, (files.size() - 1) / perPage));
        for (int i = page * perPage; i < Math.min(files.size(), (page + 1) * perPage); i++) {
            Path file = files.get(i);
            String name = folder.relativize(file).toString();
            Button button = this.addRenderableWidget(Button.builder(Component.literal(name), b -> pin(file))
                    .bounds(x, top + (i - page * perPage) * ROW_SPACING, WIDTH, BUTTON_HEIGHT).build());
            button.active = !loading;
        }

        Button previous = this.addRenderableWidget(Button.builder(Component.literal("<"), b -> {
            page--;
            this.rebuildWidgets();
        }).bounds(x, bottom - 24, 20, BUTTON_HEIGHT).build());
        previous.active = page > 0;
        Button next = this.addRenderableWidget(Button.builder(Component.literal(">"), b -> {
            page++;
            this.rebuildWidgets();
        }).bounds(x + WIDTH - 20, bottom - 24, 20, BUTTON_HEIGHT).build());
        next.active = (page + 1) * perPage < files.size();

        int half = (WIDTH - 4) / 2;
        this.addRenderableWidget(Button.builder(Component.translatable("screen.minetecture-link.builds.refresh"), b -> {
            files = null;
            page = 0;
            this.rebuildWidgets();
        }).bounds(x, bottom, half, BUTTON_HEIGHT).build());
        this.addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> this.onClose())
                .bounds(x + half + 4, bottom, half, BUTTON_HEIGHT).build());
    }

    private List<Path> list() {
        try {
            Files.createDirectories(folder);
        } catch (IOException e) {
            return List.of();
        }
        List<Path> found = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(folder, MAX_DEPTH)) {
            walk.filter(p -> Files.isRegularFile(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                            && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".litematic"))
                    .limit(MAX_FILES)
                    .forEach(found::add);
        } catch (IOException | RuntimeException e) {
            MinetectureLink.LOGGER.warn("Couldn't list {}", folder, e);
        }
        found.sort(Comparator.comparingLong(LocalFilesScreen::modified).reversed());
        return found;
    }

    private static long modified(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    /** Reads the file in the background, then pins it with its corner at the player's feet. */
    private void pin(Path file) {
        if (this.minecraft.player == null) return;
        BlockPos at = this.minecraft.player.blockPosition();
        loading = true;
        status = Component.translatable("screen.minetecture-link.files.reading").getString();
        this.rebuildWidgets();
        CompletableFuture.supplyAsync(() -> {
            try {
                return LitematicaReader.read(file);
            } catch (IOException e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        }).whenComplete((schematic, error) -> this.minecraft.execute(() -> {
            loading = false;
            if (error != null) {
                MinetectureLink.LOGGER.warn("Couldn't read {}", file, error);
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                status = Component.translatable("screen.minetecture-link.files.unreadable", cause.getMessage()).getString();
                if (this.minecraft.gui.screen() == this) this.rebuildWidgets();
                return;
            }
            ShownBuild shown = new ShownBuild(schematic, at.getX(), at.getY(), at.getZ());
            ShownBuilds.show(shown);
            PinStore.pinned(file, shown);
            if (this.minecraft.gui.screen() == this) this.onClose();
        }));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        graphics.centeredText(this.font, this.title, this.width / 2, 12, 0xFFFFFFFF);
        Component line = !status.isEmpty() ? Component.literal(status)
                : files != null && files.isEmpty()
                ? Component.translatable("screen.minetecture-link.files.empty", folder.toString())
                : Component.translatable("screen.minetecture-link.files.hint");
        graphics.centeredText(this.font, line, this.width / 2, 26, 0xFFA0A0A0);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
