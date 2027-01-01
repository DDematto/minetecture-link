package app.minetecture.link.client.screen;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.client.render.BuildComparison;
import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.schematic.Materials;
import app.minetecture.link.schematic.Schematic;
import app.minetecture.link.schematic.SchematicRegion;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.SlabType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * A build's material list, counted once off the game thread and kept for the last build
 * asked for, and how much of it already stands in the world.
 */
final class MaterialList {

    /** One line: an item, how many the build needs, and the block types it places. */
    record Line(Item item, long count, Set<String> blocks) {
    }

    private static Schematic countedFor;
    private static List<Line> counted;

    private MaterialList() {
    }

    /** The list, or null while it's being counted. Game thread only. */
    static List<Line> of(Schematic schematic) {
        if (countedFor != schematic) {
            countedFor = schematic;
            counted = null;
            CompletableFuture.supplyAsync(() -> Materials.of(schematic))
                    .whenComplete((lines, error) -> Minecraft.getInstance().execute(() -> {
                        if (countedFor != schematic) return;
                        if (error != null) {
                            MinetectureLink.LOGGER.warn("Couldn't count the build's blocks", error);
                            counted = List.of();
                        } else {
                            counted = itemsOf(lines);
                        }
                    }));
        }
        return counted;
    }

    /**
     * Turns block states into the items a player needs: a door's top half and a
     * bed's head need none, a double slab needs two, and water or fire aren't items.
     */
    private static List<Line> itemsOf(List<Materials.Line> lines) {
        Map<Item, long[]> counts = new LinkedHashMap<>();
        Map<Item, Set<String>> blocks = new HashMap<>();
        for (Materials.Line line : lines) {
            BlockState state;
            try {
                state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, line.block(), false).blockState();
            } catch (CommandSyntaxException e) {
                continue; // Unknown to this game.
            }
            Item item = state.getBlock().asItem();
            if (item == Items.AIR) continue;
            counts.computeIfAbsent(item, k -> new long[1])[0] += (long) itemsFor(state) * line.count();
            blocks.computeIfAbsent(item, k -> new HashSet<>()).add(GhostView.blockId(line.block()));
        }
        List<Line> items = new ArrayList<>();
        counts.forEach((item, count) -> {
            if (count[0] > 0) items.add(new Line(item, count[0], blocks.get(item)));
        });
        items.sort(Comparator.comparingLong(Line::count).reversed());
        return items;
    }

    /** How many items one block takes: none for a door's top half or a bed's head, two for a double slab. */
    private static int itemsFor(BlockState state) {
        if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) return 0;
        if (state.hasProperty(BlockStateProperties.BED_PART)
                && state.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD) return 0;
        if (state.hasProperty(BlockStateProperties.SLAB_TYPE)
                && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE) return 2;
        return 1;
    }

    /** Time spent per tick on counting what already stands, and the pause before counting again. */
    private static final long NANOS_PER_TICK = 2_000_000;
    private static final long AGAIN_AFTER_MS = 3_000;

    private static Scan scan;
    private static ShownBuild standingFor;
    private static Map<Item, long[]> standing = Map.of();
    private static int standingVersion;
    private static long scannedAt;

    /** How many of this item the build already has in the world, as of the last count. */
    static long placed(Item item) {
        long[] n = standing.get(item);
        return n == null ? 0 : n[0];
    }

    /** Goes up when {@link #placed} has new numbers. */
    static int placedVersion() {
        return standingVersion;
    }

    /** Counts what stands in the world, a little each tick while the list is open. */
    static void tick(ShownBuild build) {
        ClientLevel level = Minecraft.getInstance().level;
        if (build == null || level == null) return;
        if (standingFor != build) { // Another build, or it moved.
            standingFor = build;
            standing = Map.of();
            standingVersion++;
            scan = new Scan(build, level);
        } else if (scan == null && System.currentTimeMillis() - scannedAt > AGAIN_AFTER_MS) {
            scan = new Scan(build, level);
        }
        if (scan == null || !scan.step()) return;
        boolean same = scan.found.size() == standing.size()
                && scan.found.entrySet().stream().allMatch(e -> placed(e.getKey()) == e.getValue()[0]);
        if (!same) {
            standing = scan.found;
            standingVersion++;
        }
        scan = null;
        scannedAt = System.currentTimeMillis();
    }

    /**
     * One count of the build's blocks that are in the world. The right block in the wrong
     * state counts, because its item is already used. Chunks that aren't loaded read as empty.
     */
    private static final class Scan {
        private final ShownBuild build;
        private final ClientLevel level;
        private final List<BlockState[]> palettes;
        private final Map<Item, long[]> found = new HashMap<>();
        private int region, row;

        Scan(ShownBuild build, ClientLevel level) {
            this.build = build;
            this.level = level;
            this.palettes = BuildComparison.palettesOf(build);
        }

        /** Counts rows until the tick's time is up. True when done. */
        boolean step() {
            long start = System.nanoTime();
            List<SchematicRegion> regions = build.schematic().regions();
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            while (region < regions.size()) {
                SchematicRegion r = regions.get(region);
                BlockState[] palette = palettes.get(region);
                int sx = Math.abs(r.sizeX()), sy = Math.abs(r.sizeY()), sz = Math.abs(r.sizeZ());
                int x0 = build.pinX() + r.x() + Math.min(0, r.sizeX() + 1);
                int y0 = build.pinY() + r.y() + Math.min(0, r.sizeY() + 1);
                int z0 = build.pinZ() + r.z() + Math.min(0, r.sizeZ() + 1);
                for (; row < sy * sz; row++) {
                    if (System.nanoTime() - start > NANOS_PER_TICK) return false;
                    int y = row / sz, z = row % sz;
                    for (int x = 0; x < sx; x++) {
                        int index = r.paletteIndexAt(x, y, z);
                        BlockState want = index < palette.length ? palette[index] : null;
                        if (want == null || want.isAir()) continue;
                        BlockState there = level.getBlockState(pos.set(x0 + x, y0 + y, z0 + z));
                        if (!there.is(want.getBlock())) continue;
                        int n = Math.min(itemsFor(want), itemsFor(there));
                        if (n > 0) found.computeIfAbsent(want.getBlock().asItem(), k -> new long[1])[0] += n;
                    }
                }
                region++;
                row = 0;
            }
            return true;
        }
    }

    /** How many of this item the player carries. */
    static long carried(Item item) {
        var player = Minecraft.getInstance().player;
        if (player == null || item == Items.AIR) return 0;
        long total = 0;
        for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
            if (!stack.isEmpty() && stack.getItem() == item) total += stack.getCount();
        }
        ItemStack offhand = player.getOffhandItem();
        if (offhand.getItem() == item) total += offhand.getCount();
        return total;
    }
}
