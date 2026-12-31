package app.minetecture.link.client.screen;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.Materials;
import app.minetecture.link.schematic.SchematicRegion;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The pinned build's material list, and what to hide. Click a block type to hide
 * or show its ghosts; the Regions tab does the same for whole regions.
 */
public class MaterialsScreen extends Screen {

    private static final int WIDTH = 300;
    private static final int BUTTON_HEIGHT = 20;
    private static final int ROW_SPACING = 22;
    private static final int PER_PAGE = 7;

    /** The list for the build it was counted for, so reopening the screen is instant. */
    private static ShownBuild countedFor;
    private static List<ItemLine> counted;

    /** One line of the list: an item, how many the build needs, and the block types it places. */
    private record ItemLine(Item item, long count, java.util.Set<String> blocks) {
    }

    private final Screen parent;
    private boolean showRegions;
    private int page;

    public MaterialsScreen(Screen parent) {
        super(Component.translatable("screen.minetecture-link.materials.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        ShownBuild shown = ShownBuilds.current().orElse(null);
        int x = (this.width - WIDTH) / 2;
        int top = 40;

        if (shown != null && countedFor != shown) {
            countedFor = shown;
            counted = null;
            // Counting reads every block, which takes a moment on a big build.
            CompletableFuture.supplyAsync(() -> Materials.of(shown.schematic()))
                    .whenComplete((lines, error) -> this.minecraft.execute(() -> {
                        if (countedFor != shown) return;
                        if (error != null) {
                            MinetectureLink.LOGGER.warn("Couldn't count the build's blocks", error);
                            counted = List.of();
                        } else {
                            counted = itemsOf(lines);
                        }
                        // Rebuild whichever materials screen is open now, which may be a new one.
                        if (this.minecraft.gui.screen() instanceof MaterialsScreen open) open.rebuildWidgets();
                    }));
        }

        int rows = 0;
        if (shown != null && showRegions) {
            List<SchematicRegion> regions = shown.schematic().regions();
            rows = regions.size();
            for (int i = page * PER_PAGE; i < Math.min(rows, (page + 1) * PER_PAGE); i++) {
                String name = regions.get(i).name();
                boolean hidden = GhostView.regionHidden(name);
                this.addRenderableWidget(Button.builder(
                                Component.translatable(hidden
                                        ? "screen.minetecture-link.materials.hidden_row"
                                        : "screen.minetecture-link.materials.shown_row", name),
                                b -> {
                                    GhostView.toggleRegion(name);
                                    this.rebuildWidgets();
                                })
                        .bounds(x, top + (i - page * PER_PAGE) * ROW_SPACING, WIDTH, BUTTON_HEIGHT).build());
            }
        } else if (counted != null) {
            rows = counted.size();
            for (int i = page * PER_PAGE; i < Math.min(rows, (page + 1) * PER_PAGE); i++) {
                ItemLine line = counted.get(i);
                Component name = line.item().getName(new ItemStack(line.item()));
                long have = carried(line.item());
                boolean hidden = line.blocks().stream().allMatch(GhostView::blockHidden);
                Component label = Component.translatable(hidden
                                ? "screen.minetecture-link.materials.hidden_line"
                                : "screen.minetecture-link.materials.line",
                        name, line.count(), have);
                this.addRenderableWidget(Button.builder(label, b -> {
                            for (String block : line.blocks()) {
                                if (GhostView.blockHidden(block) == hidden) GhostView.toggleBlock(block);
                            }
                            this.rebuildWidgets();
                        })
                        .bounds(x, top + (i - page * PER_PAGE) * ROW_SPACING, WIDTH, BUTTON_HEIGHT).build());
            }
        }

        int bottom = this.height - 28;
        int finalRows = rows;
        Button previous = this.addRenderableWidget(Button.builder(Component.literal("<"), b -> {
            page--;
            this.rebuildWidgets();
        }).bounds(x, bottom - 24, 20, BUTTON_HEIGHT).build());
        previous.active = page > 0;
        Button next = this.addRenderableWidget(Button.builder(Component.literal(">"), b -> {
            page++;
            this.rebuildWidgets();
        }).bounds(x + WIDTH - 20, bottom - 24, 20, BUTTON_HEIGHT).build());
        next.active = (page + 1) * PER_PAGE < finalRows;

        int third = (WIDTH - 8) / 3;
        this.addRenderableWidget(Button.builder(Component.translatable(showRegions
                                ? "screen.minetecture-link.materials.blocks_tab"
                                : "screen.minetecture-link.materials.regions_tab"),
                        b -> {
                            showRegions = !showRegions;
                            page = 0;
                            this.rebuildWidgets();
                        })
                .bounds(x, bottom, third, BUTTON_HEIGHT).build()).active = shown != null;
        this.addRenderableWidget(Button.builder(Component.translatable("screen.minetecture-link.materials.show_all"),
                        b -> {
                            GhostView.reset();
                            this.rebuildWidgets();
                        })
                .bounds(x + third + 4, bottom, third, BUTTON_HEIGHT).build()).active = shown != null;
        this.addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> this.onClose())
                .bounds(x + 2 * (third + 4), bottom, third, BUTTON_HEIGHT).build());
    }

    /**
     * Turns block states into the items a player needs: a door's top half and a
     * bed's head need none, a double slab needs two, and water or fire aren't items.
     */
    private static List<ItemLine> itemsOf(List<Materials.Line> lines) {
        java.util.Map<Item, long[]> counts = new java.util.LinkedHashMap<>();
        java.util.Map<Item, java.util.Set<String>> blocks = new java.util.HashMap<>();
        for (Materials.Line line : lines) {
            BlockState state;
            try {
                state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, line.block(), false).blockState();
            } catch (CommandSyntaxException e) {
                continue; // Unknown to this game.
            }
            Item item = state.getBlock().asItem();
            if (item == Items.AIR) continue;
            long per = 1;
            if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                    && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) per = 0;
            if (state.hasProperty(BlockStateProperties.BED_PART)
                    && state.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD) per = 0;
            if (state.hasProperty(BlockStateProperties.SLAB_TYPE)
                    && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE) per = 2;
            counts.computeIfAbsent(item, k -> new long[1])[0] += per * line.count();
            blocks.computeIfAbsent(item, k -> new java.util.HashSet<>()).add(GhostView.blockId(line.block()));
        }
        List<ItemLine> items = new java.util.ArrayList<>();
        counts.forEach((item, count) -> {
            if (count[0] > 0) items.add(new ItemLine(item, count[0], blocks.get(item)));
        });
        items.sort(java.util.Comparator.comparingLong(ItemLine::count).reversed());
        return items;
    }

    /** How many of this item the player carries. */
    private long carried(Item item) {
        if (this.minecraft.player == null || item == Items.AIR) return 0;
        long total = 0;
        for (ItemStack stack : this.minecraft.player.getInventory().getNonEquipmentItems()) {
            if (!stack.isEmpty() && stack.getItem() == item) total += stack.getCount();
        }
        ItemStack offhand = this.minecraft.player.getOffhandItem();
        if (offhand.getItem() == item) total += offhand.getCount();
        return total;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        graphics.centeredText(this.font, this.title, this.width / 2, 12, 0xFFFFFFFF);
        ShownBuild shown = ShownBuilds.current().orElse(null);
        Component status = shown == null
                ? Component.translatable("screen.minetecture-link.materials.nothing_pinned")
                : counted == null && !showRegions
                ? Component.translatable("screen.minetecture-link.materials.counting")
                : Component.translatable("screen.minetecture-link.materials.hint", shown.schematic().name());
        graphics.centeredText(this.font, status, this.width / 2, 26, 0xFFA0A0A0);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
