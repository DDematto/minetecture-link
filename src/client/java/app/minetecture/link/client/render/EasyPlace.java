package app.minetecture.link.client.render;

import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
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
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Easy place: with the setting on, right click places the pinned build's block
 * at the first ghost you look at, taking the item from your inventory.
 *
 * <p>Only what a player could do by hand: it picks the hotbar slot (or swaps the
 * item in from the inventory), turns to face the way the block needs, and clicks
 * the face of a block next to the ghost. The server checks every click as usual.
 *
 * <p>Called from MinecraftMixin at the start of every right click, which repeats
 * every 4 ticks while the button is held, like normal placing.
 */
public final class EasyPlace {

    /** Yaws that face south, west, north and east, and pitches level, down and up. */
    private static final float[] YAWS = {0f, 90f, 180f, -90f};
    private static final float[] PITCHES = {0f, 90f, -90f};
    /** Where on a side face to click: low half or high half (slabs and stairs read this). */
    private static final double[] HEIGHTS = {0.25, 0.75};

    private static ShownBuild palettesFor;
    private static List<BlockState[]> palettes = List.of();

    private EasyPlace() {
    }

    /**
     * @return true when easy place handled this click, so normal placing must not
     * run; false to let Minecraft place as usual (easy place off, or no ghost in view)
     */
    public static boolean onUse(Minecraft client) {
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

        // Walk along the view, and stop at the first ghost that needs a block, or at a wall.
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getViewVector(1f);
        double range = player.blockInteractionRange();
        BlockPos target = null;
        BlockState wanted = null;
        BlockPos last = null;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (double t = 0; t <= range; t += 0.05) {
            at.set(eye.x + look.x * t, eye.y + look.y * t, eye.z + look.z * t);
            if (at.equals(last)) continue;
            last = at.immutable();
            BlockState actual = level.getBlockState(last);
            BlockState want = wantedAt(shown, last);
            if (want != null && placeable(want) && needsPlacing(want, actual)) {
                target = last;
                wanted = want;
                break;
            }
            if (!actual.isAir() && !actual.canBeReplaced()) {
                return false; // A real block is in the way: let Minecraft use it as normal.
            }
        }
        if (target == null) return false;

        Item item = wanted.getBlock().asItem();
        if (!(item instanceof BlockItem)) return false;
        if (!selectItem(client, player, item)) {
            player.sendOverlayMessage(Component.translatable("message.minetecture-link.easy_place.missing",
                    wanted.getBlock().getName()));
            return true; // Don't place whatever is in hand instead.
        }

        Click click = bestClick(player, level, target, wanted, player.getMainHandItem());
        if (click == null) {
            player.sendOverlayMessage(Component.translatable("message.minetecture-link.easy_place.no_support"));
            return true;
        }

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

    /** The build's block at a world position, or null when outside the build or hidden. */
    private static BlockState wantedAt(ShownBuild shown, BlockPos pos) {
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
            if (index >= palette.length || palette[index] == null) return null;
            if (GhostView.blockHidden(region.palette().get(index))) return null;
            return palette[index];
        }
        return null;
    }

    /** Leaves out what one click can't place: air, liquids, and the top half of doors and beds. */
    private static boolean placeable(BlockState wanted) {
        if (wanted.isAir() || wanted.getBlock() instanceof LiquidBlock) return false;
        if (wanted.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && wanted.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) return false;
        return !(wanted.hasProperty(BlockStateProperties.BED_PART)
                && wanted.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD);
    }

    /** Same rule as the blue ghosts: empty, or only water or grass in the way. */
    private static boolean needsPlacing(BlockState wanted, BlockState actual) {
        return actual.isAir() || (actual.canBeReplaced() && !actual.is(wanted.getBlock()));
    }

    /** Puts the item in the main hand. False when the player has none (outside creative). */
    private static boolean selectItem(Minecraft client, LocalPlayer player, Item item) {
        Inventory inventory = player.getInventory();
        if (inventory.getSelectedItem().getItem() == item) return true;
        for (int slot = 0; slot < 9; slot++) {
            if (inventory.getItem(slot).getItem() == item) {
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
            ItemStack stack = new ItemStack(item);
            inventory.setItem(inventory.getSelectedSlot(), stack);
            client.gameMode.handleCreativeModeItemAdd(stack, 36 + inventory.getSelectedSlot());
            return true;
        }
        return false;
    }

    private record Click(BlockHitResult hit, float yaw, float pitch) {
    }

    /**
     * Tries clicking each solid neighbor's face, high and low, while facing each way,
     * and keeps the click Minecraft would turn into the wanted state, or the closest.
     */
    private static Click bestClick(LocalPlayer player, ClientLevel level, BlockPos target, BlockState wanted,
                                   ItemStack stack) {
        float yaw = player.getYRot();
        float pitch = player.getXRot();
        Click best = null;
        int bestScore = -1;
        try {
            for (Direction toNeighbor : Direction.values()) {
                BlockPos neighbor = target.relative(toNeighbor);
                BlockState support = level.getBlockState(neighbor);
                if (support.isAir() || support.canBeReplaced()) {
                    continue;
                }
                for (double height : toNeighbor.getAxis() == Direction.Axis.Y ? new double[] {0.5} : HEIGHTS) {
                    Vec3 point = new Vec3(
                            target.getX() + 0.5 + toNeighbor.getStepX() * 0.5,
                            toNeighbor.getAxis() == Direction.Axis.Y
                                    ? target.getY() + 0.5 + toNeighbor.getStepY() * 0.5
                                    : target.getY() + height,
                            target.getZ() + 0.5 + toNeighbor.getStepZ() * 0.5);
                    BlockHitResult hit = new BlockHitResult(point, toNeighbor.getOpposite(), neighbor, false);
                    for (float tryYaw : YAWS) {
                        for (float tryPitch : PITCHES) {
                            player.setYRot(tryYaw);
                            player.setXRot(tryPitch);
                            BlockPlaceContext context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, hit);
                            if (!context.getClickedPos().equals(target)) continue;
                            BlockState placed = wanted.getBlock().getStateForPlacement(context);
                            int score = score(placed, wanted);
                            if (score > bestScore) {
                                bestScore = score;
                                best = new Click(hit, tryYaw, tryPitch);
                                if (placed == wanted) return best;
                            }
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
    }
}
