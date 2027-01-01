package app.minetecture.link.client.render;

import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.mixin.client.BlockItemInvoker;
import app.minetecture.link.schematic.SchematicRegion;
import app.minetecture.link.settings.Settings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;

/**
 * Easy place: with the setting on, right click places the pinned build's block
 * at the first ghost you look at, taking the item from your inventory. It aims at each
 * ghost's own shape, as the game aims at blocks, so you can reach past a thin door or fence.
 *
 * <p>Only what a player could do by hand: it picks the hotbar slot (or swaps the
 * item in from the inventory), turns to face the way the block needs, and clicks
 * the face of a block next to the ghost. The server checks every click as usual.
 *
 * <p>Called from MinecraftMixin at the start of every right click, which repeats
 * while the button is held (see {@link #delay}).
 */
public final class EasyPlace {

    /** Yaws that face south, west, north and east, and pitches level, down and up. */
    private static final float[] YAWS = {0f, 90f, 180f, -90f};
    private static final float[] PITCHES = {0f, 90f, -90f};
    /** Where on a side face to click: low half or high half (slabs and stairs read this). */
    private static final double[] HEIGHTS = {0.25, 0.75};

    private static ShownBuild palettesFor;
    private static List<BlockState[]> palettes = List.of();

    /** The last ghost clicked and when, so one the server refuses isn't clicked every tick. */
    private static BlockPos lastTarget;
    private static long lastClickAt;
    private static final long RETRY_MS = 500;
    /** Easy place has placed a block since the button went down. */
    private static boolean sweeping;
    /** Client ticks so far, and the one until which fast separate clicks still count as one sweep. */
    private static long ticks;
    private static long sweepUntil;
    private static final int SWEEP_TICKS = 6;

    private EasyPlace() {
    }

    /**
     * Ticks until the next click while the button is held. In your own world every tick,
     * so sweeping the cursor over ghosts fills them as it goes. On someone else's server
     * the normal pace, as anti-cheat plugins look for faster clicks, unless the player
     * turned on unsafe easy place.
     */
    public static int delay(Minecraft client) {
        return client.getSingleplayerServer() != null || Settings.easyPlaceUnsafe() ? 1 : 4;
    }

    /**
     * @return true when easy place handled this click, so normal placing must not
     * run; false to let Minecraft place as usual (easy place off, or no ghost in view)
     */
    public static boolean onUse(Minecraft client) {
        return placeGhost(client) || wouldMissTheBuild(client);
    }

    /** Called each tick: letting go of the button ends the sweep. */
    static void tick(Minecraft client) {
        ticks++;
        if (!client.options.keyUse.isDown()) sweeping = false;
    }

    /**
     * True when, in the middle of a sweep, Minecraft would now put the held block somewhere
     * the build doesn't want it, such as on top of a block easy place just put down. A new
     * click after a short pause places as usual, so players can add blocks of their own.
     */
    private static boolean wouldMissTheBuild(Minecraft client) {
        LocalPlayer player = client.player;
        ClientLevel level = client.level;
        if (!sweeping && ticks >= sweepUntil) return false;
        if (!Settings.easyPlace() || !GhostView.visible() || player == null || level == null || player.isSpectator()
                || !(client.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return false;
        // A door or a chest opens on a new click, not while the click that placed it is still held.
        if (!player.isShiftKeyDown() && opens(level, hit.getBlockPos())) return sweeping;
        ShownBuild shown = ShownBuilds.current().orElse(null);
        ItemStack held = player.getMainHandItem();
        if (shown == null || !(held.getItem() instanceof BlockItem item)) return false;
        BlockPos at = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, held, hit).getClickedPos();
        BlockState want = wantedAt(shown, at);
        // The build wants this block here, such as the second half of a double slab.
        if (want != null && want.is(item.getBlock()) && !BuildComparison.same(want, level.getBlockState(at))) return false;
        sweepUntil = ticks + SWEEP_TICKS;
        return true;
    }

    /** True when right click uses this block, so a held block isn't placed against it. */
    private static boolean opens(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        Block block = state.getBlock();
        return block instanceof DoorBlock || block instanceof TrapDoorBlock || block instanceof FenceGateBlock
                || block instanceof ButtonBlock || block instanceof LeverBlock || block instanceof BedBlock
                || block instanceof EnderChestBlock || state.getMenuProvider(level, pos) != null;
    }

    /** Places the first ghost in view. False when there is none before a real block. */
    private static boolean placeGhost(Minecraft client) {
        if (!Settings.easyPlace() || !GhostView.visible()) return false;
        ShownBuild shown = ShownBuilds.current().orElse(null);
        LocalPlayer player = client.player;
        ClientLevel level = client.level;
        if (shown == null || player == null || level == null || client.gameMode == null || player.isSpectator()) {
            return false;
        }
        if (palettesFor != shown) {
            palettes = BuildComparison.palettesOf(shown);
            palettesFor = shown;
        }

        List<BlockPos> ghosts = ghostsInView(level, player, shown, player.blockInteractionRange(),
                (want, actual) -> placeable(want) && needsPlacing(want, actual));
        if (ghosts.isEmpty()) return false;
        // The first that can stand now: a door still waiting for its floor doesn't stop the floor.
        BlockPos target = ghosts.getFirst();
        for (BlockPos ghost : ghosts) {
            if (canGoNow(level, ghost, wantedAt(shown, ghost))) {
                target = ghost;
                break;
            }
        }
        BlockState wanted = wantedAt(shown, target);
        long now = System.currentTimeMillis();
        if (target.equals(lastTarget) && now - lastClickAt < RETRY_MS) return true; // Refused a moment ago.

        Item item = wanted.getBlock().asItem();
        if (!selectItem(client, player, item)) {
            player.sendOverlayMessage(player.hasInfiniteMaterials()
                    ? Component.translatable("message.minetecture-link.easy_place.full")
                    : Component.translatable("message.minetecture-link.easy_place.missing", wanted.getBlock().getName()));
            return true; // Don't place whatever is in hand instead.
        }

        Click click = bestClick(player, level, target, wanted, player.getMainHandItem());
        if (click == null) {
            player.sendOverlayMessage(Component.translatable("message.minetecture-link.easy_place.no_support"));
            return true;
        }

        lastTarget = target;
        lastClickAt = now;
        sweeping = true;
        sweepUntil = ticks + SWEEP_TICKS;

        float yaw = player.getYRot();
        float pitch = player.getXRot();
        boolean turn = click.yaw() != yaw || click.pitch() != pitch;
        if (turn) {
            // Face the way the block needs. The server reads this when it places the block.
            player.connection.send(new ServerboundMovePlayerPacket.Rot(
                    click.yaw(), click.pitch(), player.onGround(), player.horizontalCollision));
        }
        player.setYRot(click.yaw());
        player.setXRot(click.pitch());
        // Click while sneaking, like a player placing against a chest or a cake: the
        // block clicked on is then never used (opened, eaten, toggled).
        boolean wasSneaking = player.isShiftKeyDown();
        Input keys = player.input.keyPresses;
        if (!wasSneaking) {
            player.connection.send(new ServerboundPlayerInputPacket(new Input(keys.forward(), keys.backward(),
                    keys.left(), keys.right(), keys.jump(), true, keys.sprint())));
            player.setShiftKeyDown(true);
        }
        try {
            client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, click.hit());
        } finally {
            if (!wasSneaking) {
                player.setShiftKeyDown(false);
                player.connection.send(new ServerboundPlayerInputPacket(keys));
            }
            player.setYRot(yaw);
            player.setXRot(pitch);
            if (turn) {
                player.connection.send(new ServerboundMovePlayerPacket.Rot(
                        yaw, pitch, player.onGround(), player.horizontalCollision));
            }
        }
        return true;
    }

    /** The build's block at a world position, or null when it has none there or it's hidden. */
    private static BlockState wantedAt(ShownBuild shown, BlockPos pos) {
        BlockState wanted = planAt(shown, palettes, pos);
        return wanted == null || wanted.isAir() ? null : wanted;
    }

    /** What the build plans at a world position: a block, air where it wants nothing, or null outside it or when hidden. */
    private static BlockState planAt(ShownBuild shown, List<BlockState[]> palettes, BlockPos pos) {
        BlockState air = null;
        if (!GhostView.showsLayer(pos.getX(), pos.getY(), pos.getZ())) return null;
        List<SchematicRegion> regions = shown.schematic().regions();
        for (int r = 0; r < regions.size(); r++) {
            SchematicRegion region = regions.get(r);
            int x = pos.getX() - (shown.pinX() + region.x() + Math.min(0, region.sizeX() + 1));
            int y = pos.getY() - (shown.pinY() + region.y() + Math.min(0, region.sizeY() + 1));
            int z = pos.getZ() - (shown.pinZ() + region.z() + Math.min(0, region.sizeZ() + 1));
            if (x < 0 || y < 0 || z < 0 || x >= Math.abs(region.sizeX()) || y >= Math.abs(region.sizeY())
                    || z >= Math.abs(region.sizeZ()) || GhostView.regionHidden(region.name())) {
                continue;
            }
            int index = region.paletteIndexAt(x, y, z);
            BlockState[] palette = palettes.get(r);
            if (index >= palette.length || palette[index] == null || palette[index].is(Blocks.STRUCTURE_VOID)) continue;
            if (palette[index].isAir()) { // Another region may have a block here.
                air = palette[index];
                continue;
            }
            if (GhostView.blockHidden(region.palette().get(index))) continue;
            return palette[index];
        }
        return air;
    }

    /** Leaves out what one click can't place: air, liquids, and the top half of doors and beds. */
    private static boolean placeable(BlockState wanted) {
        if (wanted.isAir() || wanted.getBlock() instanceof LiquidBlock
                || !(wanted.getBlock().asItem() instanceof BlockItem)) return false;
        if (wanted.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && wanted.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) return false;
        return !(wanted.hasProperty(BlockStateProperties.BED_PART)
                && wanted.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD);
    }

    /** True when the block could stand there now, with something beside it to place it against. */
    private static boolean canGoNow(ClientLevel level, BlockPos pos, BlockState wanted) {
        if (!wanted.canSurvive(level, pos)) return false;
        if (Settings.easyPlaceUnsafe()) return true;
        for (Direction side : Direction.values()) {
            BlockState beside = level.getBlockState(pos.relative(side));
            if (!beside.isAir() && !beside.canBeReplaced()) return true;
        }
        return false;
    }

    /**
     * The ghosts along the player's view that {@code pick} accepts (given the wanted and the real
     * block), up to the first real block in the way. The ones whose own shape the view hits come
     * first, nearest first, then the ones it only passes beside, as with a torch or a carpet, so
     * those are still easy to hit when nothing else is there.
     */
    private static List<BlockPos> ghostsInView(ClientLevel level, LocalPlayer player, ShownBuild shown, double range,
                                               BiPredicate<BlockState, BlockState> pick) {
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getViewVector(1f);
        List<BlockPos> hit = new ArrayList<>(), passed = new ArrayList<>();
        BlockPos last = null;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (double t = 0; t <= range; t += 0.05) {
            at.set(eye.x + look.x * t, eye.y + look.y * t, eye.z + look.z * t);
            if (at.equals(last)) continue;
            last = at.immutable();
            BlockState actual = level.getBlockState(last);
            BlockState want = wantedAt(shown, last);
            if (want != null) {
                boolean aimed = hits(level, last, want, eye, look, range);
                // The top half of a door or a tall plant comes with its bottom half.
                boolean top = want.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                        && want.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER;
                BlockPos ghost = top ? last.below() : last;
                BlockState wanted = top ? wantedAt(shown, ghost) : want;
                if (wanted != null && !hit.contains(ghost) && pick.test(wanted, top ? level.getBlockState(ghost) : actual)) {
                    if (aimed) hit.add(ghost);
                    else if (!passed.contains(ghost)) passed.add(ghost);
                }
            }
            if (!actual.isAir() && !actual.canBeReplaced() && hits(level, last, actual, eye, look, range)) break;
        }
        passed.removeAll(hit);
        hit.addAll(passed);
        return hit;
    }

    /** Whether the view hits this block's outline, so the thin parts of doors, fences and plants let it pass beside them. */
    private static boolean hits(ClientLevel level, BlockPos pos, BlockState state, Vec3 eye, Vec3 look, double range) {
        VoxelShape shape = state.getShape(level, pos);
        return !shape.isEmpty() && shape.clip(eye, eye.add(look.scale(range + 1)), pos) != null;
    }

    /**
     * The block the first ghost along the player's view wants, or null when the view
     * reaches a correct block, a wall or nothing first. For naming the ghost you look at, or saying what is wrong there.
     */
    public static Ghost ghostInView(Minecraft client) {
        if (!GhostView.visible()) return null;
        ShownBuild shown = ShownBuilds.current().orElse(null);
        LocalPlayer player = client.player;
        ClientLevel level = client.level;
        if (shown == null || player == null || level == null) return null;
        if (palettesFor != shown) {
            palettes = BuildComparison.palettesOf(shown);
            palettesFor = shown;
        }
        List<BlockPos> ghosts = ghostsInView(level, player, shown, player.blockInteractionRange() + 3,
                (want, actual) -> BuildComparison.colorFor(want, actual) != BuildComparison.NO_GHOST);
        if (!ghosts.isEmpty()) {
            BlockPos pos = ghosts.getFirst();
            return new Ghost(wantedAt(shown, pos), level.getBlockState(pos));
        }
        // No ghost before the first real block. That block itself may be one that shouldn't be there.
        if (!(player.pick(player.blockInteractionRange() + 3, 1f, false) instanceof BlockHitResult hit)
                || hit.getType() != HitResult.Type.BLOCK) return null;
        BlockState actual = level.getBlockState(hit.getBlockPos()), wanted = null;
        for (ShownBuilds.Placed placed : ShownBuilds.placed()) { // A block beats another build's air.
            if (!placed.on()) continue;
            BlockState plan = planAt(placed.build(), BuildComparison.palettesOf(placed.build()), hit.getBlockPos());
            if (plan != null && (wanted == null || wanted.isAir())) wanted = plan;
        }
        return wanted == null || !wanted.isAir() || BuildComparison.colorFor(wanted, actual) == BuildComparison.NO_GHOST
                ? null : new Ghost(wanted, actual);
    }

    /** What the build wants somewhere, and what is there now. */
    public record Ghost(BlockState wanted, BlockState actual) {
    }

    /** Same rule as the blue ghosts: empty, or only water or grass in the way. */
    private static boolean needsPlacing(BlockState wanted, BlockState actual) {
        return actual.isAir() || (actual.canBeReplaced() && !actual.is(wanted.getBlock()));
    }

    /** In creative, the block easy place put in each hotbar slot, and when it was last used there. */
    private static final Item[] BROUGHT = new Item[9];
    private static final long[] USED = new long[9];

    /**
     * The hotbar slot for a new block in creative: an empty one, or the one whose block easy
     * place brought itself and used longest ago. -1 when every slot holds the player's own items.
     */
    private static int slotToFill(Inventory inventory) {
        int oldest = -1;
        for (int i = 0; i < 9; i++) {
            int slot = (inventory.getSelectedSlot() + i) % 9;
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) return slot;
            if (BROUGHT[slot] == stack.getItem() && (oldest < 0 || USED[slot] < USED[oldest])) oldest = slot;
        }
        return oldest;
    }

    /** Puts the item in the main hand. False when the player has none, or creative has no room for it. */
    private static boolean selectItem(Minecraft client, LocalPlayer player, Item item) {
        Inventory inventory = player.getInventory();
        if (inventory.getSelectedItem().getItem() == item) return true;
        for (int slot = 0; slot < 9; slot++) {
            if (inventory.getItem(slot).getItem() == item) {
                USED[slot] = System.nanoTime();
                inventory.setSelectedSlot(slot);
                return true;
            }
        }
        for (int slot = 9; slot < 36; slot++) {
            if (inventory.getItem(slot).getItem() == item) {
                // The same as pressing a number key over that slot in the inventory screen.
                client.gameMode.handleContainerInput(player.inventoryMenu.containerId, slot,
                        inventory.getSelectedSlot(), ContainerInput.SWAP, player);
                return true;
            }
        }
        if (player.hasInfiniteMaterials()) {
            int slot = slotToFill(inventory);
            if (slot < 0) {
                // Every slot holds something of the player's: move the held item aside, if there's room.
                slot = inventory.getSelectedSlot();
                int free = inventory.getFreeSlot();
                if (free < 0) return false;
                ItemStack had = inventory.getItem(slot);
                inventory.setItem(free, had);
                client.gameMode.handleCreativeModeItemAdd(had, free < 9 ? 36 + free : free);
            }
            inventory.setSelectedSlot(slot);
            BROUGHT[slot] = item;
            USED[slot] = System.nanoTime();
            ItemStack stack = new ItemStack(item);
            inventory.setItem(slot, stack);
            client.gameMode.handleCreativeModeItemAdd(stack, 36 + slot);
            return true;
        }
        return false;
    }

    private record Click(BlockHitResult hit, float yaw, float pitch) {
    }

    /** The straight turns, or for standing signs, banners and heads the one of sixteen that the build wants. */
    private static float[] yaws(BlockState wanted) {
        if (!wanted.hasProperty(BlockStateProperties.ROTATION_16)) return YAWS;
        float turn = wanted.getValue(BlockStateProperties.ROTATION_16) * 22.5f;
        // Heads turn with the player, signs and banners face them.
        return new float[] {Mth.wrapDegrees(turn), Mth.wrapDegrees(turn + 180f)};
    }

    /** A point on the {@code side} face of {@code target}, at {@code height} up it for a side face. */
    private static Vec3 facePoint(BlockPos target, Direction side, double height) {
        return new Vec3(
                target.getX() + 0.5 + side.getStepX() * 0.5,
                side.getAxis() == Direction.Axis.Y ? target.getY() + 0.5 + side.getStepY() * 0.5 : target.getY() + height,
                target.getZ() + 0.5 + side.getStepZ() * 0.5);
    }

    /**
     * Tries clicking each solid neighbor's face, high and low, while facing each way,
     * and keeps the click Minecraft would turn into the wanted state, or the closest.
     */
    private static Click bestClick(LocalPlayer player, ClientLevel level, BlockPos target, BlockState wanted,
                                   ItemStack stack) {
        float yaw = player.getYRot();
        float pitch = player.getXRot();
        float[] yaws = yaws(wanted);
        Click best = null;
        int bestScore = -1;
        // Clicks on each solid neighbor's face, high and low.
        List<BlockHitResult> hits = new ArrayList<>();
        for (Direction toNeighbor : Direction.values()) {
            BlockPos neighbor = target.relative(toNeighbor);
            BlockState support = level.getBlockState(neighbor);
            if (support.isAir() || support.canBeReplaced()) continue;
            for (double height : toNeighbor.getAxis() == Direction.Axis.Y ? new double[] {0.5} : HEIGHTS) {
                hits.add(new BlockHitResult(facePoint(target, toNeighbor, height), toNeighbor.getOpposite(), neighbor, false));
            }
        }
        // Unsafe easy place: also click the empty spot itself, so a block can go in mid-air.
        // A normal player can't do this, so anti-cheat plugins may flag it.
        if (Settings.easyPlaceUnsafe()) {
            for (Direction face : Direction.values()) {
                for (double height : face.getAxis() == Direction.Axis.Y ? new double[] {0.5} : HEIGHTS) {
                    hits.add(new BlockHitResult(facePoint(target, face, height), face, target, false));
                }
            }
        }
        try {
            for (BlockHitResult hit : hits) {
                for (float tryYaw : yaws) {
                    for (float tryPitch : PITCHES) {
                        player.setYRot(tryYaw);
                        player.setXRot(tryPitch);
                        BlockPlaceContext context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, hit);
                        if (!context.getClickedPos().equals(target)) continue;
                        BlockState placed = stack.getItem() instanceof BlockItem
                                ? ((BlockItemInvoker) stack.getItem()).minetecture$placementState(context)
                                : wanted.getBlock().getStateForPlacement(context);
                        int score = score(placed, wanted);
                        if (score > bestScore) {
                            bestScore = score;
                            best = new Click(hit, tryYaw, tryPitch);
                            if (placed == wanted) return best;
                        }
                    }
                }
            }
        } finally {
            player.setYRot(yaw);
            player.setXRot(pitch);
        }
        return best;
    }

    /** How many of the wanted state's properties a placed state gets right; -1 for the wrong block. */
    private static int score(BlockState placed, BlockState wanted) {
        if (placed == null || !placed.is(wanted.getBlock())) return -1;
        int score = 0;
        for (Property<?> property : wanted.getProperties()) {
            if (placed.getValue(property).equals(wanted.getValue(property))) score++;
        }
        return score;
    }

    /** Forgets the cached palettes, when the build is unpinned or the world is left. */
    static void forget() {
        palettesFor = null;
        palettes = List.of();
        lastTarget = null;
    }
}
