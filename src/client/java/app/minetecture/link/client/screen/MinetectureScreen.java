package app.minetecture.link.client.screen;

import app.minetecture.link.api.MinetectureApi;
import app.minetecture.link.api.MinetectureApi.BuildSummary;
import app.minetecture.link.api.MinetectureApi.DeviceCode;
import app.minetecture.link.auth.DeviceLogin;
import app.minetecture.link.auth.TokenStore;
import app.minetecture.link.client.input.Keybinds;
import app.minetecture.link.client.move.BuildMove;
import app.minetecture.link.client.move.BuildTurn;
import app.minetecture.link.client.paste.CreativePaste;
import app.minetecture.link.client.select.AreaCapture;
import app.minetecture.link.client.select.Selection;
import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.ghost.ShownBuilds.Placed;
import app.minetecture.link.schematic.Schematic;
import app.minetecture.link.settings.Settings;
import com.mojang.blaze3d.Blaze3D;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * The Minetecture menu, opened with the "Open Minetecture menu" key (K by default).
 *
 * <p>A small flat panel at the side of the screen, over the world with no blur, so
 * the holograms can be seen changing. It opens on a grid of build cards: the builds
 * placed in this world, each with an eye to show or hide it and a bin to remove it,
 * or every build from the website and the schematics folder. Click a card for that
 * build's four actions. The icons at the top open the website and the settings.
 *
 * <p>Every piece of text comes from {@code assets/minetecture-link/lang/en_us.json}.
 */
public class MinetectureScreen extends Screen {

    /** What the panel shows. */
    public enum View { LIST, BUILD, MATERIALS, SETTINGS, LINK, UPLOAD, UPDATE }

    private static final String KEY = "screen.minetecture-link.";
    private static final int PAD = 7;
    private static final int GAP = 4;
    private static final int CARD_H = 54;
    private static final int HEADER = 20;

    /** Kept while the game runs, so the menu opens as it was left. */
    private static boolean allBuilds;
    private static String search = "";
    private static String playerName;
    private static boolean askedName;
    private static String typedName = "";

    private final Screen parent;
    private View view;
    /** Where Back goes from the link view. */
    private View beforeLink = View.LIST;
    /** The card opened in the build view. */
    private Card open;
    private Object drawnState;
    private String status = "";
    private boolean statusIsError;
    private DeviceLogin login;
    private boolean uploading;
    private boolean uploaded;
    private int scroll;
    private int statusY;
    private int materialsFirst;

    // Panel and grid, in GUI pixels.
    private int px, py, pw, ph;
    private int gridTop, gridBottom;
    private EditBox searchBox;
    private boolean searchFocused;
    private final List<Card> cards = new ArrayList<>();

    /** One card: the upload card, a build placed here, a site build, or a file. */
    private record Card(String placedId, BuildSummary site, Path file, boolean upload) {
        static Card placed(Placed p) {
            return new Card(p.id(), null, null, false);
        }
    }

    public MinetectureScreen(Screen parent) {
        this(parent, null);
    }

    /** @param start the view to open on, or null for the build grid */
    public MinetectureScreen(Screen parent, View start) {
        super(Component.translatable(KEY + "menu.title"));
        ActivityWatch.refresh();
        this.parent = parent;
        this.view = start != null ? start : View.LIST;
        if (Library.problem() != null) Library.forget(); // Try the site again each time the menu opens.
    }

    private static Component t(String key, Object... args) {
        return Component.translatable(KEY + key, args);
    }

    // ---------------------------------------------------------------- layout

    @Override
    protected void init() {
        if (TokenStore.isLinked() && playerName == null && !askedName) askName();
        pw = Math.min(190, this.width - 12);
        px = 6;
        py = 6;
        ph = Math.min(this.height - 49, 240); // Leaves the hotbar, hearts, armor and hunger in sight.
        searchBox = null;
        if (view == View.BUILD && (open == null || (open.placedId() != null && ShownBuilds.get(open.placedId()).isEmpty()))) {
            view = View.LIST;
        }
        if (view == View.MATERIALS && schematicOf(open) == null) view = View.LIST;
        if (view == View.LINK && login == null && TokenStore.isLinked()) view = beforeLink;
        if (view == View.UPLOAD && WorldUpdate.active()) view = View.UPDATE; // The area belongs to that build.
        if (view == View.UPDATE) {
            if (open == null && WorldUpdate.placedId() != null) open = new Card(WorldUpdate.placedId(), null, null, false);
            if (!WorldUpdate.active()) view = placedOf(open) != null ? View.BUILD : View.LIST;
            else WorldUpdate.compare();
        }

        // Header: back (except on the grid), then website, settings and close at the right.
        if (view != View.LIST) {
            add(icon(Ui.Icon.BACK, px + 3, py + 3, null, b -> back()));
        }
        int ix = px + pw - 17;
        add(icon(Ui.Icon.CLOSE, ix, py + 3, Component.translatable("gui.done"), b -> this.onClose()));
        add(icon(Ui.Icon.GEAR, ix - 16, py + 3, t("menu.settings"),
                b -> show(view == View.SETTINGS ? View.LIST : View.SETTINGS)));
        add(icon(Ui.Icon.GLOBE, ix - 32, py + 3, t("menu.website"),
                b -> openLink(MinetectureApi.site() + "/schematics?utm_source=minecraft-mod&utm_medium=mod&utm_campaign=website", b)));

        int x = px + PAD, w = pw - 2 * PAD, y = py + HEADER + 6;
        statusY = py + ph - 12;
        switch (view) {
            case LIST -> initList(x, y, w);
            case BUILD -> initBuild(x, y, w);
            case MATERIALS -> initMaterials(x, y, w);
            case SETTINGS -> initSettings(x, y, w);
            case LINK -> initLink(x, y, w);
            case UPLOAD -> initUpload(x, y, w);
            case UPDATE -> initUpdate(x, y, w);
        }
        drawnState = state();
    }

    private void back() {
        switch (view) {
            case MATERIALS -> show(View.BUILD);
            case LINK -> {
                if (login != null) login.cancel();
                login = null;
                show(beforeLink);
            }
            case UPDATE -> cancelUpdate();
            default -> show(View.LIST);
        }
    }

    private void initList(int x, int y, int w) {
        Component here = t(this.minecraft.getSingleplayerServer() != null ? "menu.tab_world" : "menu.tab_server");
        int worldW = this.font.width(here) + 4;
        int allW = this.font.width(t("menu.tab_all")) + 4;
        add(new FlatButton(x, y, worldW, 13, here, null, FlatButton.Style.TAB, () -> !allBuilds, b -> {
            allBuilds = false;
            scroll = 0;
            this.rebuildWidgets();
        }));
        add(new FlatButton(x + worldW + 6, y, allW, 13, t("menu.tab_all"), null, FlatButton.Style.TAB, () -> allBuilds, b -> {
            allBuilds = true;
            scroll = 0;
            this.rebuildWidgets();
        }));
        // Search on a row of its own, under the tabs.
        searchBox = new EditBox(this.font, x + 13, y + 20, w - 15, 10, t("menu.search"));
        searchBox.setBordered(false);
        searchBox.setMaxLength(64);
        searchBox.setHint(t("menu.search_hint"));
        searchBox.setValue(search);
        searchBox.setResponder(value -> {
            if (value.equals(search)) return;
            search = value;
            scroll = 0;
            this.rebuildWidgets(); // New cards; the search box keeps its focus below.
        });
        add(searchBox);
        if (!search.isEmpty() || searchFocused) {
            this.setFocused(searchBox);
            searchBox.setFocused(true);
        }

        gridTop = y + 36;
        gridBottom = py + ph - PAD;
        if (allBuilds) {
            add(new FlatButton(x, py + ph - PAD - 14, w, 14, t("menu.open_folder"), Ui.Icon.FOLDER,
                    FlatButton.Style.PLAIN, null, b -> openFolder()));
            gridBottom = py + ph - PAD - 18;
            if (!TokenStore.isLinked()) {
                add(new FlatButton(x + w - 40, gridTop + 8, 34, 14, t("menu.link_short"), null,
                        FlatButton.Style.ACCENT, null, b -> startLink()));
                gridTop += 34;
            }
        }
        fillCards();
        // Each card is a real button, so Minecraft hands it clicks like any other.
        int cw = cardWidth();
        for (int i = 0; i < cards.size(); i++) {
            int cy = gridTop + (i / 2) * (CARD_H + GAP) - scroll;
            if (cy + CARD_H <= gridTop || cy >= gridBottom) continue;
            add(new CardButton(cards.get(i), x + (i % 2) * (cw + GAP), cy, cw));
        }
    }

    /** One card in the grid, drawn by the screen and clipped to the grid. */
    private final class CardButton extends Button {
        private final Card card;

        CardButton(Card card, int x, int y, int w) {
            super(x, y, w, CARD_H, Component.literal(nameOf(card)), b -> { }, DEFAULT_NARRATION);
            this.card = card;
        }

        @Override
        public boolean isMouseOver(double mx, double my) {
            return my >= gridTop && my < gridBottom && super.isMouseOver(mx, my);
        }

        @Override
        public void onPress(InputWithModifiers input) {
            clickCard(card, getX(), getY(), getWidth(), mouseX(), mouseY());
        }

        @Override
        public void extractContents(GuiGraphicsExtractor graphics) {
            graphics.enableScissor(px + 1, gridTop, px + pw - 1, gridBottom);
            drawCard(graphics, card, getX(), getY(), getWidth(), this.isHovered(), mouseX(), mouseY());
            graphics.disableScissor();
        }
    }

    /** The cards for the filter and search, in order. */
    private void fillCards() {
        cards.clear();
        String q = search.trim().toLowerCase(Locale.ROOT);
        if (!allBuilds) {
            if (q.isEmpty()) cards.add(new Card(null, null, null, true));
            for (Placed p : ShownBuilds.placed()) {
                if (matches(nameOf(Card.placed(p)), q)) cards.add(Card.placed(p));
            }
        } else {
            for (BuildSummary b : Library.builds()) if (matches(b.name(), q)) cards.add(new Card(null, b, null, false));
            for (Path f : Library.files()) if (matches(Library.fileName(f), q)) cards.add(new Card(null, null, f, false));
        }
        scroll = Math.max(0, Math.min(scroll, maxScroll()));
    }

    private static boolean matches(String name, String q) {
        return q.isEmpty() || name.toLowerCase(Locale.ROOT).contains(q);
    }

    private int cardWidth() {
        return (pw - 2 * PAD - GAP) / 2;
    }

    private int maxScroll() {
        int rows = (cards.size() + 1) / 2;
        return Math.max(0, rows * (CARD_H + GAP) - GAP - (gridBottom - gridTop));
    }

    private void initBuild(int x, int y, int w) {
        Placed placed = placedOf(open);
        int half = (w - GAP) / 2;
        int bottom = py + ph - PAD;
        if (placed == null) {
            // Not in this world yet: one button.
            Button place = add(new FlatButton(x, bottom - 16, w, 16, t("menu.place_here"), Ui.Icon.DOWN,
                    FlatButton.Style.ACCENT, null, b -> placeOpen()));
            place.active = !Library.busy(open.site() != null ? open.site().id() : String.valueOf(open.file()));
            statusY = bottom - 30;
            return;
        }
        int rowY = bottom - 12 - 16; // Leaves a line for the nudge hint.
        boolean paste = CreativePaste.running() || CreativePaste.allowed(this.minecraft.player);
        if (paste) {
            // Clearing can't be undone, so a paste that clears asks once more on the button itself.
            String label = CreativePaste.running() ? "menu.stop_paste"
                    : confirmPaste ? "menu.paste_confirm" : "menu.paste";
            add(new FlatButton(x, rowY, w, 16, t(label), null,
                    confirmPaste ? FlatButton.Style.DANGER : FlatButton.Style.PLAIN, null, b -> {
                if (CreativePaste.running()) {
                    CreativePaste.stop();
                } else if (Settings.pasteClears() && !confirmPaste) {
                    confirmPaste = true;
                    this.rebuildWidgets();
                } else {
                    confirmPaste = false;
                    CreativePaste.start(placed.build());
                    this.onClose();
                }
            })).setTooltip(Tooltip.create(t(confirmPaste ? "menu.paste_confirm_tip" : "menu.paste_tip")));
            rowY -= 19;
        }
        add(new FlatButton(x, rowY, half, 16, t("menu.materials"), Ui.Icon.LIST, FlatButton.Style.PLAIN, null, b -> {
            materialsFirst = 0;
            show(View.MATERIALS);
        }));
        add(new FlatButton(x + half + GAP, rowY, w - half - GAP, 16, t("menu.remove"), Ui.Icon.BIN,
                FlatButton.Style.DANGER, null, b -> {
            ShownBuilds.remove(placed.id());
            show(View.LIST);
        })).setTooltip(Tooltip.create(t("menu.remove_tip")));
        rowY -= 19;
        int third = (w - 2 * GAP) / 3;
        add(new FlatButton(x, rowY, third, 16, t(placed.on() ? "menu.shown" : "menu.hidden"),
                placed.on() ? Ui.Icon.EYE : Ui.Icon.EYE_OFF, FlatButton.Style.PLAIN, null,
                b -> toggleShown(placed)));
        add(new FlatButton(x + third + GAP, rowY, third, 16, t("menu.turn"), null, FlatButton.Style.PLAIN, null,
                b -> BuildTurn.by(placed.id(), 1))).setTooltip(Tooltip.create(t("menu.turn_tip")));
        add(new FlatButton(x + 2 * (third + GAP), rowY, w - 2 * (third + GAP), 16, t("menu.move"), Ui.Icon.DOWN,
                FlatButton.Style.PLAIN, null, b -> {
            if (this.minecraft.player == null) return;
            BuildMove.start(placed.id());
            this.minecraft.gui.setScreen(null); // Walk around it and adjust with the wheel.
        })).setTooltip(Tooltip.create(t("menu.move_tip")));
        if (canUpdate(placed)) {
            rowY -= 19;
            boolean undo = WorldUpdate.canUndo(placed.siteId());
            if (undo) {
                add(new FlatButton(x + half + GAP, rowY, w - half - GAP, 16, t("menu.undo_update"), null,
                        FlatButton.Style.PLAIN, null, b -> WorldUpdate.undo(placed.siteId(), this::saved)))
                        .setTooltip(Tooltip.create(t("menu.undo_update_tip")));
            }
            add(new FlatButton(x, rowY, undo ? half : w, 16, t("menu.update"), undo ? null : Ui.Icon.GLOBE, FlatButton.Style.PLAIN, null, b -> {
                Component refused = WorldUpdate.start(placed);
                if (refused == null) {
                    show(View.UPDATE);
                } else {
                    status = refused.getString();
                    statusIsError = true;
                }
            })).setTooltip(Tooltip.create(t("menu.update_tip")));
        }
        statusY = bottom - 9;
        String siteId = placed.siteId();
        if (siteId != null) {
            add(new FlatButton(x + w - 16, y + 3, 13, 13, Component.empty(), Ui.Icon.EXTERNAL, FlatButton.Style.CHIP,
                    null, b -> openLink(MinetectureApi.site() + "/schematics/" + siteId
                            + "?utm_source=minecraft-mod&utm_medium=mod&utm_campaign=build", b)))
                    .setTooltip(Tooltip.create(t("menu.open_on_site")));
        }
    }

    /** Only the player's own builds on the website can be updated from the world. */
    private static boolean canUpdate(Placed placed) {
        return TokenStore.isLinked() && Library.build(placed.siteId()) != null;
    }

    /** The top of the build view's buttons, for drawing the picture above them. */
    private int buildButtonsTop() {
        int bottom = py + ph - PAD;
        Placed placed = placedOf(open);
        if (placed == null) return bottom - 16 - 14;
        boolean paste = CreativePaste.running() || CreativePaste.allowed(this.minecraft.player);
        return bottom - 12 - 16 - 19 - (paste ? 19 : 0) - (canUpdate(placed) ? 19 : 0);
    }

    private void initMaterials(int x, int y, int w) {
        add(new FlatButton(x + w - 50, y - 1, 50, 13, t("materials.show_all"), null, FlatButton.Style.PLAIN, null,
                b -> GhostView.reset()));
        List<MaterialList.Line> lines = MaterialList.of(schematicOf(open));
        if (lines == null) return;
        int top = y + 16;
        int perPage = Math.max(1, (py + ph - PAD - top) / ROW_H);
        List<MaterialList.Line> sorted = new ArrayList<>(lines);
        // What still needs the most first; what's carried or placed already comes last.
        sorted.sort(Comparator.comparingLong((MaterialList.Line l) -> Math.max(0, left(l) - MaterialList.carried(l.item()))).reversed());
        materialsFirst = Math.max(0, Math.min(materialsFirst, Math.max(0, sorted.size() - perPage)));
        for (int i = materialsFirst; i < Math.min(sorted.size(), materialsFirst + perPage); i++) {
            MaterialList.Line line = sorted.get(i);
            Component name = line.item().getName(new ItemStack(line.item()));
            MaterialRow row = add(new MaterialRow(x, top + (i - materialsFirst) * ROW_H, w, line, name));
            row.setTooltip(Tooltip.create(t("materials.line", name, line.count(),
                    MaterialList.placed(line.item()), MaterialList.carried(line.item()))));
        }
    }

    private static final int ROW_H = 20;

    /** How many of a material still have to be placed. */
    private static long left(MaterialList.Line line) {
        return Math.max(0, line.count() - MaterialList.placed(line.item()));
    }

    /** 2,928,350 as "2.9M" and 12,400 as "12.4K", so totals fit beside Show all. */
    private static String compact(long n) {
        if (n >= 1_000_000) return String.format(Locale.ROOT, "%.1fM", n / 1_000_000.0);
        if (n >= 10_000) return String.format(Locale.ROOT, "%.1fK", n / 1_000.0);
        return String.format(Locale.ROOT, "%,d", n);
    }

    /** "3 stacks + 12", the way you would gather it. */
    private static String stacks(long count, int stackSize) {
        if (stackSize <= 1 || count < stackSize) return Long.toString(count);
        long full = count / stackSize, rest = count % stackSize;
        String text = full + (full == 1 ? " stack" : " stacks");
        return rest == 0 ? text : text + " + " + rest;
    }

    /**
     * One material: the item's icon, its name, carried out of still to place, how many
     * stacks to gather, and a bar that fills as you gather and place it. Click to hide
     * or show those blocks in the ghosts.
     */
    private final class MaterialRow extends Button {
        private final MaterialList.Line line;
        private final Component name;

        MaterialRow(int x, int y, int w, MaterialList.Line line, Component name) {
            super(x, y, w, ROW_H - 1, name, b -> { }, DEFAULT_NARRATION);
            this.line = line;
            this.name = name;
        }

        @Override
        public void onPress(InputWithModifiers input) {
            boolean hidden = line.blocks().stream().allMatch(GhostView::blockHidden);
            for (String block : line.blocks()) {
                if (GhostView.blockHidden(block) == hidden) GhostView.toggleBlock(block);
            }
        }

        @Override
        public void extractContents(GuiGraphicsExtractor graphics) {
            int x = getX(), y = getY(), w = getWidth();
            boolean hidden = line.blocks().stream().allMatch(GhostView::blockHidden);
            long have = MaterialList.carried(line.item()), need = left(line);
            boolean done = have >= need;
            if (isHovered() || isFocused()) graphics.fill(x, y, x + w, y + ROW_H - 1, Ui.BUTTON_HOVER);
            ItemStack stack = new ItemStack(line.item());
            graphics.item(stack, x + 1, y + 1);
            if (hidden) graphics.fill(x + 1, y + 1, x + 17, y + 17, 0xA00B0C0E);
            int textX = x + 21;
            String count = need == 0 ? Long.toString(line.count()) : have + " / " + need;
            int countW = MinetectureScreen.this.font.width(count);
            int color = hidden ? Ui.DIM : Ui.TEXT;
            graphics.text(MinetectureScreen.this.font,
                    MinetectureScreen.this.font.plainSubstrByWidth(name.getString(), w - 26 - countW), textX, y + 1, color, false);
            graphics.text(MinetectureScreen.this.font, count, x + w - 3 - countW, y + 1, done ? Ui.GREEN : color, false);
            String sub = hidden ? t("materials.hidden").getString()
                    : need == 0 ? t("materials.all_placed").getString()
                    : done ? t("materials.enough").getString()
                    : t("materials.still_need", stacks(need - have, stack.getMaxStackSize())).getString();
            graphics.text(MinetectureScreen.this.font,
                    MinetectureScreen.this.font.plainSubstrByWidth(sub, w - 24), textX, y + 10, Ui.MUTED, false);
            // Progress toward what the build needs: placed and carried.
            long got = Math.min(line.count(), line.count() - need + have);
            int barW = w - 21 - 3;
            int filled = (int) (barW * got / Math.max(1, line.count()));
            graphics.fill(textX, y + ROW_H - 2, textX + barW, y + ROW_H - 1, Ui.TRACK);
            if (filled > 0) graphics.fill(textX, y + ROW_H - 2, textX + filled, y + ROW_H - 1, done ? Ui.GREEN : 0xFF3F7A64);
        }
    }

    private void initSettings(int x, int y, int w) {
        // Account first: who is linked, and Link or Unlink.
        if (TokenStore.isLinked()) {
            add(new FlatButton(x + w - 44, y - 2, 44, 14, t("settings.unlink"), null, FlatButton.Style.PLAIN, null, b -> {
                unlink();
                this.rebuildWidgets();
            })).setTooltip(Tooltip.create(t("account.linked_2")));
        } else {
            add(new FlatButton(x + w - 44, y - 2, 44, 14, t("settings.link"), null, FlatButton.Style.ACCENT, null,
                    b -> startLink())).setTooltip(Tooltip.create(t("account.how_2")));
        }
        int rowY = y + 20 + 10; // Under the GHOSTS label.
        add(new FlatSlider(x, rowY, w, t("settings.opacity").getString(), 10, 100, 5,
                (int) Math.round(Settings.ghostOpacity() * 100), n -> n + "%", n -> Settings.setGhostOpacity(n / 100.0)));
        rowY += 22 + 10; // Under the LAYERS label.

        // Layers: which ones, then along which axis, then where.
        GhostView.LayerMode[] modes = {GhostView.LayerMode.ALL, GhostView.LayerMode.BELOW, GhostView.LayerMode.ABOVE, GhostView.LayerMode.ONLY};
        int axisW = 36;
        int segW = (w - axisW - GAP) / modes.length;
        for (int i = 0; i < modes.length; i++) {
            GhostView.LayerMode mode = modes[i];
            add(new FlatButton(x + i * segW, rowY, i == modes.length - 1 ? w - axisW - GAP - i * segW : segW, 14,
                    t("settings.mode." + mode.name().toLowerCase(Locale.ROOT)), null, FlatButton.Style.SEGMENT,
                    () -> GhostView.mode() == mode, b -> {
                for (int n = 0; n < GhostView.LayerMode.values().length && GhostView.mode() != mode; n++) {
                    Keybinds.nextLayerMode(this.minecraft);
                }
                this.rebuildWidgets();
            }));
        }
        GhostView.Axis[] axes = GhostView.Axis.values();
        int axisX = x + w - axisW;
        for (int i = 0; i < axes.length; i++) {
            GhostView.Axis axis = axes[i];
            add(new FlatButton(axisX + i * 12, rowY, 12, 14, Component.literal(axis.name()), null, FlatButton.Style.SEGMENT,
                    () -> GhostView.axis() == axis, b -> {
                for (int n = 0; n < axes.length && GhostView.axis() != axis; n++) Keybinds.nextLayerAxis(this.minecraft);
                this.rebuildWidgets();
            }));
        }
        rowY += 17;
        ShownBuild shown = Keybinds.nearestBuild().orElse(null);
        int[] range = shown == null ? new int[] {GhostView.layer(), GhostView.layer()} : Keybinds.buildRange(shown, GhostView.axis());
        FlatSlider layer = add(new FlatSlider(x, rowY, w, t("settings.layer").getString(), range[0], range[1], 1,
                GhostView.layer(),
                n -> GhostView.mode() == GhostView.LayerMode.ALL ? t("settings.layer_all").getString() : GhostView.axis().name() + " " + n,
                n -> {
                    boolean wasAll = GhostView.mode() == GhostView.LayerMode.ALL;
                    GhostView.setLayer(n);
                    if (wasAll) this.rebuildWidgets(); // The row above now says One.
                }));
        layer.active = shown != null;
        rowY += 21;
        // The switches sit closer together when the panel is too short for all of them.
        boolean canPaste = CreativePaste.allowed(this.minecraft.player);
        int more = 2 + (Settings.easyPlace() ? 1 : 0) + (canPaste ? 1 : 0);
        int step = Math.clamp((py + ph - 4 - rowY) / (more + 1), 9, 15), h = step - 1;
        add(new FlatButton(x - 3, rowY, w + 6, h, t("settings.easy_place"), null, FlatButton.Style.SWITCH,
                Settings::easyPlace, b -> {
            Settings.setEasyPlace(!Settings.easyPlace());
            this.rebuildWidgets(); // Shows or hides the unsafe switch.
        })).setTooltip(Tooltip.create(t("menu.easy_place_tip")));
        if (Settings.easyPlace()) {
            rowY += step;
            add(new FlatButton(x - 3, rowY, w + 6, h, t("settings.easy_place_unsafe"), null, FlatButton.Style.SWITCH,
                    Settings::easyPlaceUnsafe, b -> Settings.setEasyPlaceUnsafe(!Settings.easyPlaceUnsafe())))
                    .setTooltip(Tooltip.create(t("settings.easy_place_unsafe_tip")));
        }
        rowY += step;
        add(new FlatButton(x - 3, rowY, w + 6, h, t("settings.ghost_info"), null, FlatButton.Style.SWITCH,
                Settings::ghostInfo, b -> Settings.setGhostInfo(!Settings.ghostInfo())))
                .setTooltip(Tooltip.create(t("settings.ghost_info_tip")));
        rowY += step;
        add(new FlatButton(x - 3, rowY, w + 6, h, t("settings.markers"), null, FlatButton.Style.SWITCH,
                Settings::showMarkers, b -> {
            Settings.setShowMarkers(!Settings.showMarkers());
            Library.updatePinned(); // They aren't fetched while off.
        })).setTooltip(Tooltip.create(t("settings.markers_tip")));
        if (canPaste) {
            rowY += step;
            add(new FlatButton(x - 3, rowY, w + 6, h, t("settings.paste_clears"), null, FlatButton.Style.SWITCH,
                    Settings::pasteClears, b -> Settings.setPasteClears(!Settings.pasteClears())))
                    .setTooltip(Tooltip.create(t("settings.paste_clears_tip")));
        }
    }

    private void initLink(int x, int y, int w) {
        if (login == null) return;
        DeviceLogin.State state = login.state();
        int mid = px + pw / 2;
        if (state == DeviceLogin.State.ASKING || state == DeviceLogin.State.WAITING) {
            Button page = add(new FlatButton(mid - 55, y + 56, 110, 16, t("link.open_page"), Ui.Icon.EXTERNAL,
                    FlatButton.Style.ACCENT, null, b -> {
                DeviceCode code = login.code();
                if (code != null) openLink(code.verificationUriComplete(), b);
            }));
            page.active = state == DeviceLogin.State.WAITING;
            add(new FlatButton(mid - 30, py + ph - PAD - 14, 60, 14, Component.translatable("gui.cancel"), null,
                    FlatButton.Style.ICON, null, b -> back()));
        } else {
            add(new FlatButton(mid - 45, y + 56, 90, 16, t("link.try_again"), null, FlatButton.Style.ACCENT, null,
                    b -> {
                login = DeviceLogin.start();
                this.rebuildWidgets();
            }));
        }
    }

    private void initUpload(int x, int y, int w) {
        if (!Selection.active()) return;
        int rowY = y + 30;
        EditBox name = new EditBox(this.font, x, rowY, w, 16, t("upload.name"));
        name.setMaxLength(64);
        name.setValue(typedName.isEmpty() ? "My build" : typedName);
        name.setResponder(value -> typedName = value);
        add(name);
        if (Selection.complete()) this.setInitialFocus(name);
        rowY += 20;
        int half = (w - GAP) / 2;
        Button upload = add(new FlatButton(x, rowY, half, 16, t("upload.button"), null, FlatButton.Style.ACCENT, null,
                b -> upload(name.getValue())));
        upload.active = !uploading && Selection.problem() == null && TokenStore.isLinked();
        add(new FlatButton(x + half + GAP, rowY, w - half - GAP, 16, t("menu.stop_selecting"), null,
                FlatButton.Style.PLAIN, null, b -> {
            Selection.stop();
            show(View.LIST);
        })).active = !uploading;
    }

    /** Which differences between the world and the website's build to send. */
    private void initUpdate(int x, int y, int w) {
        int rowY = y + 42;
        for (WorldUpdate.Kind kind : WorldUpdate.Kind.values()) {
            String key = "update." + kind.name().toLowerCase(Locale.ROOT);
            Component label = WorldUpdate.compared()
                    ? t(key + "_count", String.format(Locale.ROOT, "%,d", WorldUpdate.count(kind))) : t(key);
            add(new FlatButton(x - 3, rowY, w + 6, 14, label, null, FlatButton.Style.SWITCH,
                    () -> WorldUpdate.sends(kind), b -> {
                        confirmTake = -1;
                        status = "";
                        WorldUpdate.toggle(kind);
                    }))
                    .setTooltip(Tooltip.create(t(key + "_tip")));
            rowY += 15;
        }
        int bottom = py + ph - PAD, half = (w - GAP) / 2;
        boolean sure = confirmTake >= 0 && confirmTake == WorldUpdate.takesAway();
        add(new FlatButton(x, bottom - 16, half, 16, t(sure ? "update.save_sure" : "update.save"), null,
                sure ? FlatButton.Style.DANGER : FlatButton.Style.ACCENT, null,
                b -> saveUpdate())).active = WorldUpdate.canSave() && TokenStore.isLinked();
        add(new FlatButton(x + half + GAP, bottom - 16, w - half - GAP, 16, Component.translatable("gui.cancel"), null,
                FlatButton.Style.PLAIN, null, b -> cancelUpdate())).active = !WorldUpdate.saving();
        statusY = bottom - 28;
    }

    // ---------------------------------------------------------------- actions

    private void cancelUpdate() {
        Selection.stop();
        show(placedOf(open) != null ? View.BUILD : View.LIST);
    }

    /** How many website blocks the player was just asked about, or -1. */
    private int confirmTake = -1;

    private void saveUpdate() {
        int taken = WorldUpdate.takesAway();
        if (taken > 0 && taken != confirmTake) {
            confirmTake = taken; // Asked once more: these blocks may be what an agent built.
            status = t("update.takes_away", String.format(Locale.ROOT, "%,d", taken)).getString();
            statusIsError = true;
            this.rebuildWidgets();
            return;
        }
        confirmTake = -1;
        status = Component.translatable("message.minetecture-link.upload.saving").getString();
        statusIsError = false;
        WorldUpdate.save(this::saved);
    }

    private void saved(Component message, boolean worked) {
        status = message.getString();
        statusIsError = !worked;
        if (this.minecraft.gui.screen() == this) this.rebuildWidgets();
        else if (this.minecraft.player != null) this.minecraft.player.sendSystemMessage(message);
    }

    private void show(View next) {
        view = next;
        confirmPaste = false;
        confirmTake = -1;
        status = "";
        this.rebuildWidgets();
    }

    private void startLink() {
        beforeLink = view == View.LINK ? beforeLink : view;
        login = DeviceLogin.start();
        show(View.LINK);
    }

    private void openFolder() {
        try {
            Path folder = Library.folder();
            Files.createDirectories(folder);
            Blaze3D.openPath(folder);
        } catch (Exception e) {
            status = e.getMessage() == null ? "Couldn't open the folder." : e.getMessage();
            statusIsError = true;
        }
    }

    private void openCard(Card card) {
        if (card.upload()) {
            if (Selection.active()) {
                show(View.UPLOAD);
            } else if (TokenStore.isLinked()) {
                uploaded = false;
                Selection.start();
                this.onClose();
                if (this.minecraft.player != null) this.minecraft.player.sendOverlayMessage(Selection.status());
            } else {
                startLink();
            }
            return;
        }
        open = card;
        show(View.BUILD);
    }

    /**
     * Moves the opened build, or the selected area while saving one, by one block
     * (eight with Shift) from the arrow and page keys. The same keys do the same
     * thing for both.
     */
    private boolean nudge(KeyEvent event) {
        if (this.minecraft.player == null) return false;
        Placed placed = view == View.BUILD ? placedOf(open) : null;
        boolean area = view == View.UPLOAD && Selection.complete();
        if (placed == null && !area) return false;
        boolean typing = this.getFocused() instanceof EditBox;
        int step = event.hasShiftDown() ? 8 : 1;
        int dx = 0, dy = 0, dz = 0;
        Direction facing = this.minecraft.player.getDirection();
        switch (event.key()) {
            case InputConstants.KEY_UP -> { dx = facing.getStepX(); dz = facing.getStepZ(); } // Away from you.
            case InputConstants.KEY_DOWN -> { dx = -facing.getStepX(); dz = -facing.getStepZ(); } // Toward you.
            case InputConstants.KEY_LEFT -> {
                if (typing) return false; // Moves the cursor in the name instead.
                dx = facing.getStepZ(); dz = -facing.getStepX();
            }
            case InputConstants.KEY_RIGHT -> {
                if (typing) return false;
                dx = -facing.getStepZ(); dz = facing.getStepX();
            }
            case InputConstants.KEY_PAGEUP -> dy = 1;
            case InputConstants.KEY_PAGEDOWN -> dy = -1;
            default -> { return false; }
        }
        if (area) {
            Selection.moveBy(dx * step, dy * step, dz * step);
            return true;
        }
        ShownBuild build = placed.build();
        ShownBuilds.moveTo(placed.id(), build.pinX() + dx * step, build.pinY() + dy * step, build.pinZ() + dz * step);
        return true;
    }

    /** Moves the opened build one block the way you look most: forward, back, up or down. */
    private void pushAlongView(int sign) {
        Placed placed = placedOf(open);
        if (placed == null || this.minecraft.player == null) return;
        Vec3 look = this.minecraft.player.getViewVector(1f);
        double ax = Math.abs(look.x), ay = Math.abs(look.y), az = Math.abs(look.z);
        int dx = 0, dy = 0, dz = 0;
        if (ay >= ax && ay >= az) dy = look.y > 0 ? sign : -sign;
        else if (ax >= az) dx = look.x > 0 ? sign : -sign;
        else dz = look.z > 0 ? sign : -sign;
        ShownBuild build = placed.build();
        ShownBuilds.moveTo(placed.id(), build.pinX() + dx, build.pinY() + dy, build.pinZ() + dz);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if ((view == View.BUILD || view == View.UPLOAD) && nudge(event)) return true;
        return super.keyPressed(event);
    }

    /** Places the opened card's build at the player's feet. */
    private void placeOpen() {
        if (this.minecraft.player == null || open == null) return;
        BlockPos at = this.minecraft.player.blockPosition();
        status = t("files.reading").getString();
        statusIsError = false;
        Card card = open;
        Consumer<String> done = problem -> {
            if (problem != null) {
                status = problem;
                statusIsError = true;
                return;
            }
            // Open the placed build, so its buttons are right there.
            ShownBuilds.placed().stream().filter(p -> card.site() != null ? card.site().id().equals(p.siteId())
                    : card.file().toAbsolutePath().toString().equals(p.file())).findFirst().ifPresent(p -> {
                if (this.minecraft.gui.screen() == this && open == card) {
                    open = Card.placed(p);
                    allBuilds = false;
                    status = "";
                    this.rebuildWidgets();
                }
            });
        };
        if (card.site() != null) Library.placeSite(card.site().id(), at, done);
        else if (card.file() != null) Library.placeFile(card.file(), at, done);
    }

    private void upload(String typed) {
        String chosen = typed.trim().isEmpty() ? "My build" : typed.trim();
        uploading = true;
        status = Component.translatable("message.minetecture-link.upload.reading", 0).getString();
        statusIsError = false;
        Component refused = AreaCapture.start(chosen, message -> status = message.getString(), problem -> {
            uploading = false;
            boolean ok = problem == null || (problem.getContents() instanceof TranslatableContents tc
                    && tc.getKey().equals("message.minetecture-link.upload.done_partial"));
            Component said = problem == null ? Component.translatable("message.minetecture-link.upload.done", chosen) : problem;
            if (ok) {
                uploaded = true;
                typedName = "";
                Selection.stop();
                Library.forget(); // The new build is in the list next time.
                AreaCapture.Uploaded u = AreaCapture.takeUploaded();
                if (u != null && u.level() == this.minecraft.level) {
                    // Pin it right where it was taken, so it shows under This world at once.
                    Library.placeSite(u.id(), u.min(), error -> {
                        if (error != null) status = error;
                        if (this.minecraft.gui.screen() == this) this.rebuildWidgets();
                    });
                }
                view = View.LIST;
                allBuilds = false;
            }
            status = said.getString();
            statusIsError = !ok;
            if (this.minecraft.gui.screen() != this && this.minecraft.player != null) {
                this.minecraft.player.sendSystemMessage(said);
            }
        });
        if (refused != null) {
            uploading = false;
            status = refused.getString();
            statusIsError = true;
        }
        this.rebuildWidgets();
    }

    private void openLink(String url, Button button) {
        ConfirmLinkScreen.confirmLink(this, URI.create(url)).onPress(button);
    }

    private void askName() {
        askedName = true;
        TokenStore.accessToken()
                .thenCompose(token -> token.map(MinetectureApi::me)
                        .orElseGet(() -> CompletableFuture.failedFuture(
                                new MinetectureApi.SignedOutException())))
                .whenComplete((me, error) -> this.minecraft.execute(() -> {
                    if (error == null) playerName = me.name();
                    else askedName = false; // Try again next time the menu opens.
                }));
    }

    /**
     * Forgets the link on this computer, and tells the site to forget the tokens
     * too so they stop working at once. Unlinks here even when the site can't be reached.
     */
    private static void unlink() {
        playerName = null;
        askedName = false;
        BuildPreviews.clear();
        Library.forget();
        ActivityWatch.forget();
        TokenStore.load().ifPresent(tokens -> {
            if (tokens.refreshToken() != null) MinetectureApi.revoke(tokens.refreshToken());
            MinetectureApi.revoke(tokens.accessToken());
        });
        TokenStore.clear();
    }

    // ---------------------------------------------------------------- mouse

    private static void toggleShown(Placed placed) {
        ShownBuilds.setOn(placed.id(), !placed.on());
        Library.updatePinned(); // A hidden build isn't kept up to date, so catch up when it shows again.
    }

    private void clickCard(Card card, int cx, int cy, int cw, double mx, double my) {
        Placed placed = placedOf(card);
        if (placed != null && mx < cx + 16 && my < cy + 14) {
            toggleShown(placed); // The eye.
        } else if (placed != null && mx >= cx + cw - 16 && my < cy + 14) {
            ShownBuilds.remove(placed.id()); // The bin.
        } else if (activityOf(card) != null && onActivity(cx, cy, cw, mx, my, placed != null)) {
            openBuildPage(activityOf(card).id()); // The agent chip: review on the site.
        } else {
            openCard(card);
        }
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        if (view == View.LIST && mx >= px && mx < px + pw) {
            int next = Math.max(0, Math.min(maxScroll(), scroll - (int) Math.round(sy * 20)));
            if (next != scroll) {
                scroll = next;
                searchFocused = searchBox != null && searchBox.isFocused();
                this.rebuildWidgets();
            }
            return true;
        }
        if (view == View.BUILD && (mx < px || mx >= px + pw || my >= py + ph) && sy != 0) {
            pushAlongView(sy > 0 ? 1 : -1); // Scroll over the world: push the build the way you look.
            return true;
        }
        if (view == View.MATERIALS) {
            materialsFirst = Math.max(0, materialsFirst - (int) Math.signum(sy) * 3);
            this.rebuildWidgets();
            return true;
        }
        return super.mouseScrolled(mx, my, sx, sy);
    }

    // ---------------------------------------------------------------- drawing

    /** No blur and no dimming: just the panel, so the world and its holograms stay in view. */
    @Override
    public void extractBackground(GuiGraphicsExtractor graphics) {
        graphics.fill(px, py, px + pw, py + ph, Ui.PANEL);
        graphics.outline(px, py, pw, ph, Ui.LINE);
        graphics.fill(px + 1, py + HEADER, px + pw - 1, py + HEADER + 1, Ui.LINE);
        if (searchBox != null) {
            int x = searchBox.getX() - 13, y = searchBox.getY() - 3;
            graphics.fill(x, y, px + pw - PAD, y + 14, Ui.BUTTON);
            Ui.icon(graphics, Ui.Icon.SEARCH, x + 2, y + 3);
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        int x = px + PAD, w = pw - 2 * PAD;
        if (view == View.LIST) Ui.logo(graphics, px + 5, py + 4); // The Minetecture mark, 12 by 12.
        int titleX = view == View.LIST ? px + 21 : px + 19;
        String title = fit(headerTitle(), pw - 56 - (titleX - px));
        graphics.text(this.font, title, titleX, py + 6, Ui.TEXT, false);
        switch (view) {
            case LIST -> drawList(graphics, x, w);
            case BUILD -> drawBuild(graphics, x, w);
            case MATERIALS -> drawMaterials(graphics, x, w);
            case SETTINGS -> drawSettings(graphics, x, w);
            case LINK -> drawLink(graphics, x, w);
            case UPLOAD -> drawUpload(graphics, x, w);
            case UPDATE -> drawUpdate(graphics, x, w);
        }
        if (!status.isEmpty()) {
            drawWrapped(graphics, status, x, statusY, w, statusIsError ? Ui.RED : Ui.MUTED, true);
        }
    }

    private String headerTitle() {
        return switch (view) {
            case LIST -> TokenStore.isLinked() && playerName != null && !playerName.isBlank()
                    ? t("menu.hi", playerName).getString() : this.title.getString();
            case BUILD -> nameOf(open);
            case MATERIALS -> t("materials.title").getString();
            case SETTINGS -> t("menu.settings").getString();
            case LINK -> t("link.title").getString();
            case UPLOAD -> t("upload.title").getString();
            case UPDATE -> t("menu.update").getString();
        };
    }

    private void drawList(GuiGraphicsExtractor graphics, int x, int w) {
        if (allBuilds && !TokenStore.isLinked()) {
            int top = gridTop - 34;
            graphics.fill(x, top, x + w, top + 30, Ui.ACCENT_SOFT);
            graphics.text(this.font, t("menu.link_banner"), x + 5, top + 6, Ui.TEXT, false);
            graphics.text(this.font, this.font.plainSubstrByWidth(t("menu.link_banner_sub").getString(), w - 50),
                    x + 5, top + 17, Ui.MUTED, false);
        }
        if (maxScroll() > 0) {
            int track = gridBottom - gridTop;
            int bar = Math.max(12, track * track / (track + maxScroll()));
            int at = gridTop + (track - bar) * scroll / maxScroll();
            graphics.fill(px + pw - 4, at, px + pw - 2, at + bar, 0x80FFFFFF);
        }
        if (!status.isEmpty()) return;
        boolean empty = cards.isEmpty() || (cards.size() == 1 && cards.getFirst().upload());
        if (!empty) return;
        // Nothing to list: say why in the empty grid.
        int noteY = cards.isEmpty() ? gridTop + 4 : gridTop + CARD_H + GAP + 4;
        String note = !allBuilds ? t("menu.world_empty").getString()
                : Library.loading() ? t("builds.loading").getString()
                : Library.problem() != null ? Library.problem()
                : !search.isBlank() ? t("menu.no_match").getString()
                : t(TokenStore.isLinked() ? "builds.nothing_yet" : "builds.nothing_yet_files", "schematics").getString();
        if (!note.isEmpty()) drawWrapped(graphics, note, x, Math.min(noteY, gridBottom - 30), w, Ui.MUTED, false);
    }

    private void drawCard(GuiGraphicsExtractor graphics, Card card, int x, int y, int w, boolean hover, double mx, double my) {
        if (card.upload()) {
            Ui.dashed(graphics, x, y, w, CARD_H, hover ? 0xFFFFFFFF : 0x50FFFFFF);
            Ui.icon(graphics, Ui.Icon.PLUS, x + w / 2 - 4, y + 15);
            String label = t(WorldUpdate.active() ? "menu.update" : Selection.active() ? "menu.upload_card_ready" : "menu.upload_card").getString();
            List<String> lines = wrap(label, w - 6); // Two lines when the card is narrow.
            for (int i = 0; i < Math.min(2, lines.size()); i++) {
                graphics.centeredText(this.font, lines.get(i), x + w / 2, y + 30 + i * 10, Ui.MUTED);
            }
            return;
        }
        Placed placed = placedOf(card);
        BuildSummary site = card.site() != null ? card.site() : placed != null ? Library.build(placed.siteId()) : null;
        drawPicture(graphics, site, x, y, w, CARD_H, 22);
        if (placed != null && !placed.on()) graphics.fill(x, y, x + w, y + CARD_H, 0x99000000);
        graphics.fill(x, y + CARD_H - 22, x + w, y + CARD_H, 0xA0000000);
        String name = nameOf(card);
        String sub = placed != null ? distance(placed.build())
                : card.site() != null ? card.site().sizeX() + "×" + card.site().sizeY() + "×" + card.site().sizeZ()
                : t("menu.file_tag").getString();
        graphics.text(this.font, fit(name, w - 6), x + 3, y + CARD_H - 20, Ui.TEXT, false);
        graphics.text(this.font, this.font.plainSubstrByWidth(sub, w - 6), x + 3, y + CARD_H - 10, Ui.MUTED, false);
        if (placed != null) {
            boolean onEye = hover && mx < x + 16 && my < y + 14;
            graphics.fill(x + 2, y + 2, x + 14, y + 12, onEye ? 0xE0000000 : Ui.CHIP);
            Ui.icon(graphics, placed.on() ? Ui.Icon.EYE : Ui.Icon.EYE_OFF, x + 4, y + 3);
            if (hover) {
                boolean onBin = mx >= x + w - 16 && my < y + 14;
                graphics.fill(x + w - 14, y + 2, x + w - 2, y + 12, onBin ? 0xE0000000 : Ui.CHIP);
                Ui.icon(graphics, Ui.Icon.BIN, x + w - 12, y + 3);
            }
        }
        MinetectureApi.Activity activity = activityOf(card);
        if (activity != null) {
            int ax = activityX(x, w, placed != null);
            boolean onChip = hover && onActivity(x, y, w, mx, my, placed != null);
            int color = activity.needsYou() ? 0xFF38BDF8 : 0xFF10B981;
            graphics.fill(ax, y + 2, ax + 12, y + 12, onChip ? 0xE0000000 : Ui.CHIP);
            // A dot that breathes while the agent works, steady when it waits on you.
            int alpha = activity.needsYou() ? 0xFF
                    : 0x80 + (int) (0x7F * (0.5 + 0.5 * Math.sin(System.currentTimeMillis() / 300.0)));
            graphics.fill(ax + 4, y + 5, ax + 8, y + 9, (alpha << 24) | (color & 0xFFFFFF));
            if (onChip) {
                graphics.setTooltipForNextFrame(this.font, List.<Component>of(
                        t(activity.needsYou() ? "menu.agent_needs_you" : "menu.agent_working"),
                        Component.translatable(KEY + "menu.agent_open").withStyle(ChatFormatting.GRAY)),
                        Optional.empty(), (int) mx, (int) my);
            }
        }
        if (hover) graphics.outline(x, y, w, CARD_H, 0xFFFFFFFF);
    }

    /** What an agent is doing on this card's site build, or null. */
    private MinetectureApi.Activity activityOf(Card card) {
        Placed placed = placedOf(card);
        String id = card.site() != null ? card.site().id() : placed != null ? placed.siteId() : null;
        return ActivityWatch.of(id);
    }

    /** The agent chip sits left of the bin on placed cards, in the corner otherwise. */
    private static int activityX(int x, int w, boolean placed) {
        return placed ? x + w - 28 : x + w - 14;
    }

    private static boolean onActivity(int x, int y, int w, double mx, double my, boolean placed) {
        int ax = activityX(x, w, placed);
        return mx >= ax && mx < ax + 12 && my >= y + 2 && my < y + 12;
    }

    private void openBuildPage(String id) {
        String url = MinetectureApi.site() + "/schematics/" + id
                + "?utm_source=minecraft-mod&utm_medium=mod&utm_campaign=agent";
        ConfirmLinkScreen.confirmLinkNow(this, URI.create(url));
    }

    /**
     * The build's picture from the website, or a plain tile with a ghost box when there is none.
     *
     * @param covered how much of the bottom the caller draws text over, kept clear of the ghost box
     */
    private void drawPicture(GuiGraphicsExtractor graphics, BuildSummary site, int x, int y, int w, int h, int covered) {
        BuildPreviews.Picture picture = site == null ? null : BuildPreviews.of(site);
        if (picture != null && picture.texture() != null) {
            float scale = Math.max(w / (float) picture.width(), h / (float) picture.height()); // Fill, cropped.
            float u = Math.min(1f, w / (picture.width() * scale)), v = Math.min(1f, h / (picture.height() * scale));
            float u0 = (1f - u) / 2f, v0 = (1f - v) / 2f;
            graphics.blit(picture.texture(), x, y, x + w, y + h, u0, u0 + u, v0, v0 + v);
            return;
        }
        // No picture yet: a blueprint tile, a dot grid with the build's outline as a ghost box.
        graphics.fill(x, y, x + w, y + h, 0xFF101A17);
        for (int gy = y + 4; gy < y + h; gy += 8) {
            for (int gx = x + 4; gx < x + w; gx += 8) graphics.fill(gx, gy, gx + 1, gy + 1, 0x2A10B981);
        }
        int sx = site != null ? site.sizeX() : 1, sy = site != null ? site.sizeY() : 1, sz = site != null ? site.sizeZ() : 1;
        int free = Math.max(8, h - covered);
        isoBox(graphics, sx, sy, sz, x + w / 2f, y + free / 2f, w * 0.6f, free * 0.72f);
    }

    /**
     * A small grass block in the build's own proportions, seen from above at an
     * angle, centered on (cx, cy) and scaled to fit maxW by maxH. The same picture
     * the website shows for a build without one.
     */
    private static void isoBox(GuiGraphicsExtractor graphics, int sizeX, int sizeY, int sizeZ,
                               float cx, float cy, float maxW, float maxH) {
        float a = Math.max(1, sizeX), b = Math.max(1, sizeY), c = Math.max(1, sizeZ);
        // Keep very flat or very tall builds readable.
        float longest = Math.max(a, c);
        b = Math.max(longest * 0.08f, Math.min(b, longest * 1.6f));
        final float cos = 0.866f;
        float width = (a + c) * cos, height = (a + c) * 0.5f + b;
        float k = Math.min(maxW / width, maxH / height);
        // Corners in screen space, with the top's back corner at the top.
        float ox = cx + (c - a) * cos * k / 2f, oy = cy - height * k / 2f;
        float[] back = {ox, oy};
        float[] right = {ox + a * cos * k, oy + a * 0.5f * k};
        float[] left = {ox - c * cos * k, oy + c * 0.5f * k};
        float[] front = {ox + (a - c) * cos * k, oy + (a + c) * 0.5f * k};
        float drop = b * k;
        // Ghost-green faces, lit like the ghosts in the world: top brightest.
        fillQuad(graphics, back, right, front, left, 0xC010B981);
        fillQuad(graphics, left, front, down(front, drop), down(left, drop), 0x900C8A61);
        fillQuad(graphics, front, right, down(right, drop), down(front, drop), 0x70096B4B);
        float strip = Math.min(drop, Math.max(1f, 1f * k));
        fillQuad(graphics, left, front, down(front, strip), down(left, strip), 0xE034D399);
        fillQuad(graphics, front, right, down(right, strip), down(front, strip), 0xD02FBF8A);
    }

    private static float[] down(float[] p, float d) {
        return new float[] {p[0], p[1] + d};
    }

    /** Fills a convex four-sided shape one pixel column at a time. */
    private static void fillQuad(GuiGraphicsExtractor graphics, float[] p0, float[] p1, float[] p2, float[] p3, int color) {
        float[][] p = {p0, p1, p2, p3};
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
        for (float[] q : p) {
            minX = Math.min(minX, q[0]);
            maxX = Math.max(maxX, q[0]);
        }
        for (int col = Math.round(minX); col < Math.round(maxX); col++) {
            float xs = col + 0.5f, top = Float.MAX_VALUE, bottom = -Float.MAX_VALUE;
            for (int i = 0; i < 4; i++) {
                float[] e0 = p[i], e1 = p[(i + 1) % 4];
                float lo = Math.min(e0[0], e1[0]), hi = Math.max(e0[0], e1[0]);
                if (xs < lo || xs > hi || hi - lo < 1e-4f) continue;
                float y = e0[1] + (e1[1] - e0[1]) * (xs - e0[0]) / (e1[0] - e0[0]);
                top = Math.min(top, y);
                bottom = Math.max(bottom, y);
            }
            if (bottom > top) graphics.fill(col, Math.round(top), col + 1, Math.round(bottom), color);
        }
    }

    private String distance(ShownBuild build) {
        if (this.minecraft.player == null) return "";
        BlockPos at = this.minecraft.player.blockPosition();
        double d = Math.sqrt(at.distSqr(new BlockPos(build.pinX(), build.pinY(), build.pinZ())));
        return d >= 1000
                ? t("menu.away_km", String.format(Locale.ROOT, "%.1f", d / 1000)).getString()
                : t("menu.away_m", Math.round(d)).getString();
    }

    /** True after a first click on Paste while clearing is on: the next click pastes. */
    private boolean confirmPaste;

    private void drawBuild(GuiGraphicsExtractor graphics, int x, int w) {
        Placed placed = placedOf(open);
        BuildSummary site = open.site() != null ? open.site() : placed != null ? Library.build(placed.siteId()) : null;
        int top = py + HEADER + 6;
        int metaY = buildButtonsTop() - 13 - (status.isEmpty() || placed != null ? 0 : 12);
        if (metaY - 4 - top > 16) drawPicture(graphics, site, x, top, w, metaY - 4 - top, 0);
        String meta = placed != null
                ? sizeOf(placed.build()) + " · " + distance(placed.build())
                : site != null ? t("builds.details", site.sizeX(), site.sizeY(), site.sizeZ(), site.versionNumber()).getString()
                : t("builds.file_details").getString();
        graphics.text(this.font, this.font.plainSubstrByWidth(meta, w), x, metaY, Ui.MUTED, false);
        if (placed != null && status.isEmpty()) {
            graphics.text(this.font, this.font.plainSubstrByWidth(t("menu.nudge").getString(), w), x, py + ph - PAD - 8, Ui.DIM, false);
        }
    }

    private static String sizeOf(ShownBuild build) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (var r : build.schematic().regions()) {
            int x0 = r.x() + Math.min(0, r.sizeX() + 1), y0 = r.y() + Math.min(0, r.sizeY() + 1), z0 = r.z() + Math.min(0, r.sizeZ() + 1);
            minX = Math.min(minX, x0);
            minY = Math.min(minY, y0);
            minZ = Math.min(minZ, z0);
            maxX = Math.max(maxX, x0 + Math.abs(r.sizeX()));
            maxY = Math.max(maxY, y0 + Math.abs(r.sizeY()));
            maxZ = Math.max(maxZ, z0 + Math.abs(r.sizeZ()));
        }
        return minX > maxX ? "" : (maxX - minX) + "×" + (maxY - minY) + "×" + (maxZ - minZ);
    }

    private void drawMaterials(GuiGraphicsExtractor graphics, int x, int w) {
        List<MaterialList.Line> lines = MaterialList.of(schematicOf(open));
        String note;
        if (lines == null) {
            note = t("materials.counting").getString();
        } else {
            long total = 0, missing = 0;
            for (MaterialList.Line line : lines) {
                total += line.count();
                missing += Math.max(0, left(line) - MaterialList.carried(line.item()));
            }
            note = t("materials.summary", compact(total), compact(missing)).getString();
        }
        graphics.text(this.font, this.font.plainSubstrByWidth(note, w - 56), x, py + HEADER + 8, Ui.MUTED, false);
    }

    private void drawSettings(GuiGraphicsExtractor graphics, int x, int w) {
        int y = py + HEADER + 6;
        String who = !TokenStore.isLinked() ? t("settings.not_linked").getString()
                : playerName == null || playerName.isBlank() ? t("settings.linked").getString()
                : t("settings.linked_as", playerName).getString();
        graphics.text(this.font, this.font.plainSubstrByWidth(who, w - 50), x, y + 1, Ui.TEXT, false);
        graphics.fill(x, y + 15, x + w, y + 16, Ui.LINE);
        graphics.text(this.font, t("settings.ghosts"), x, y + 20, Ui.DIM, false);
        graphics.text(this.font, t("settings.layers"), x, y + 20 + 10 + 22, Ui.DIM, false);
    }

    private void drawLink(GuiGraphicsExtractor graphics, int x, int w) {
        if (login == null) return;
        int mid = px + pw / 2;
        int y = py + HEADER + 10;
        DeviceLogin.State state = login.state(); // First: the code is set before the state turns WAITING.
        DeviceCode code = login.code();
        switch (state) {
            case ASKING -> graphics.centeredText(this.font, t("link.asking"), mid, y + 20, Ui.MUTED);
            case WAITING -> {
                graphics.centeredText(this.font, t("link.enter"), mid, y, Ui.MUTED);
                graphics.fill(mid - 50, y + 14, mid + 50, y + 36, Ui.BUTTON);
                graphics.centeredText(this.font, Component.literal(code.shownCode()), mid, y + 21, Ui.TEXT);
                graphics.centeredText(this.font, t("link.waiting"), mid, y + 72, Ui.DIM);
            }
            case DENIED -> centeredWrapped(graphics, t("link.denied").getString(), mid, y + 14, w, Ui.RED);
            case EXPIRED -> centeredWrapped(graphics, t("link.expired_try").getString(), mid, y + 14, w, Ui.RED);
            case FAILED -> centeredWrapped(graphics, login.message(), mid, y + 14, w, Ui.RED);
            default -> { }
        }
    }

    private void drawUpload(GuiGraphicsExtractor graphics, int x, int w) {
        int y = py + HEADER + 8;
        if (!Selection.active()) {
            if (uploaded) return; // The status line says it went up.
            drawWrapped(graphics, t("upload.how").getString(), x, y, w, Ui.MUTED, false);
            return;
        }
        String first = Selection.complete()
                ? t("upload.size", Selection.sizeX(), Selection.sizeY(), Selection.sizeZ()).getString()
                : t("menu.corners_first").getString();
        drawWrapped(graphics, first, x, y, w, Ui.TEXT, false);
        Component problem = Selection.complete() ? Selection.problem() : null;
        if (problem != null) drawWrapped(graphics, problem.getString(), x, y + 11, w, Ui.RED, false);
        else if (!TokenStore.isLinked()) drawWrapped(graphics, t("menu.sign_in_first").getString(), x, y + 11, w, Ui.RED, false);
    }

    private void drawUpdate(GuiGraphicsExtractor graphics, int x, int w) {
        if (!Selection.updating()) return;
        int y = py + HEADER + 8;
        graphics.text(this.font, this.font.plainSubstrByWidth(t("update.area", Selection.sizeX(), Selection.sizeY(),
                Selection.sizeZ()).getString(), w), x, y, Ui.TEXT, false);
        Component problem = WorldUpdate.problem();
        boolean compared = WorldUpdate.compared();
        drawWrapped(graphics, (problem != null ? problem : compared ? t("update.grow")
                : t("update.comparing", WorldUpdate.percent())).getString(), x, y + 11, w, problem != null ? Ui.RED : Ui.MUTED, false);
        if (compared && WorldUpdate.unloaded() > 0 && status.isEmpty()) {
            drawWrapped(graphics, t("update.unloaded", String.format(Locale.ROOT, "%,d", WorldUpdate.unloaded())).getString(),
                    x, statusY, w, Ui.MUTED, true);
        }
    }

    /** Text broken into lines that fit the panel. Upward from y when {@code fromBottom}. */
    private void drawWrapped(GuiGraphicsExtractor graphics, String text, int x, int y, int w, int color, boolean fromBottom) {
        List<String> lines = wrap(text, w);
        int start = fromBottom ? y - (lines.size() - 1) * 10 : y;
        for (int i = 0; i < lines.size(); i++) {
            graphics.text(this.font, this.font.plainSubstrByWidth(lines.get(i), w), x, start + i * 10, color, false);
        }
    }

    private void centeredWrapped(GuiGraphicsExtractor graphics, String text, int mid, int y, int w, int color) {
        List<String> lines = wrap(text, w);
        for (int i = 0; i < lines.size(); i++) graphics.centeredText(this.font, lines.get(i), mid, y + i * 10, color);
    }

    /** The text, cut with "..." when it is wider than w. */
    private String fit(String text, int w) {
        return this.font.width(text) <= w ? text
                : this.font.plainSubstrByWidth(text, w - this.font.width("...")).stripTrailing() + "...";
    }

    private List<String> wrap(String text, int w) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            String next = line.isEmpty() ? word : line + " " + word;
            if (this.font.width(next) > w && !line.isEmpty()) {
                lines.add(line.toString());
                line = new StringBuilder(word);
            } else {
                line = new StringBuilder(next);
            }
        }
        if (!line.isEmpty()) lines.add(line.toString());
        return lines.size() > 3 ? lines.subList(0, 3) : lines;
    }

    // ---------------------------------------------------------------- updates

    /** What the panel shows. When it changes, the panel lays itself out again. */
    private Object state() {
        return List.of(view, ShownBuilds.version(), Library.version(), TokenStore.isLinked(),
                login == null ? "" : login.state().name(), Selection.active(), Selection.version(), uploading,
                CreativePaste.running(), CreativePaste.allowed(this.minecraft.player), WorldUpdate.version(),
                view == View.MATERIALS ? GhostView.version() : 0,
                view == View.MATERIALS ? MaterialList.placedVersion() : 0,
                view == View.MATERIALS && MaterialList.of(schematicOf(open)) != null);
    }

    @Override
    public void tick() {
        if (login != null && login.state() == DeviceLogin.State.LINKED) {
            login = null;
            playerName = null;
            askedName = false;
            Library.forget();
            allBuilds = true;
            if (view == View.LINK) {
                view = View.LIST;
                status = "";
            }
        }
        Placed counted = view == View.MATERIALS ? placedOf(open) : null;
        if (counted != null) MaterialList.tick(counted.build());
        if (!state().equals(drawnState)) this.rebuildWidgets();
    }

    // ---------------------------------------------------------------- helpers

    private double mouseX() {
        return this.minecraft.mouseHandler.getScaledXPos(this.minecraft.getWindow());
    }

    private double mouseY() {
        return this.minecraft.mouseHandler.getScaledYPos(this.minecraft.getWindow());
    }

    private static Placed placedOf(Card card) {
        return card == null || card.placedId() == null ? null : ShownBuilds.get(card.placedId()).orElse(null);
    }

    private static String nameOf(Card card) {
        if (card == null) return "";
        Placed placed = placedOf(card);
        if (placed != null) {
            // The website's name when it's known, so a build is called the same in both tabs.
            BuildSummary site = Library.build(placed.siteId());
            return site != null ? site.name() : MinetectureApi.plain(placed.name());
        }
        if (card.site() != null) return card.site().name();
        return card.file() != null ? Library.fileName(card.file()) : "";
    }

    private static Schematic schematicOf(Card card) {
        Placed placed = placedOf(card);
        return placed == null ? null : placed.build().schematic();
    }

    private <T extends AbstractWidget> T add(T widget) {
        return this.addRenderableWidget(widget);
    }

    private static FlatButton icon(Ui.Icon icon, int x, int y, Component tip, Button.OnPress onPress) {
        FlatButton button = new FlatButton(x, y, 14, 14, Component.empty(), icon, FlatButton.Style.ICON, null, onPress);
        if (tip != null) button.setTooltip(Tooltip.create(tip));
        return button;
    }

    /** The game keeps running behind the panel, so holograms and uploads can be watched. */
    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        Settings.saveNow(); // The sliders only save here.
        if (login != null) login.cancel();
        WorldUpdate.forgetComparison(); // Compared again next time: blocks change while you play.
        this.minecraft.gui.setScreen(this.parent);
        if (view == View.UPDATE && Selection.updating() && this.minecraft.player != null) {
            this.minecraft.player.sendOverlayMessage(Selection.status()); // How to make the area bigger.
        }
    }
}
