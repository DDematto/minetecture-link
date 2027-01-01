package app.minetecture.link.client.select;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Selecting an area to upload. Turned on from the menu; while on, left click
 * sets the first corner and right click the second, on the block you look at.
 * Those clicks never break or place anything. Game thread only.
 */
public final class Selection {

    /** Largest area along any side, the same as the website accepts. */
    public static final int MAX_SIDE = 512;
    /** Most blocks in one area, air included. */
    public static final long MAX_VOLUME = 8_000_000;
    /** The same for a build being updated, which may have been made bigger on the website. */
    private static final long MAX_UPDATE_VOLUME = 32_000_000;

    private static boolean active;
    private static BlockPos first;
    private static BlockPos second;
    /** While updating a build: its own box, which the area always holds. Null for a new area. */
    private static BlockPos keepMin;
    private static BlockPos keepMax;
    private static int version;

    private Selection() {
    }

    public static boolean active() {
        return active;
    }

    public static void start() {
        stop();
        active = true;
        version++;
    }

    /** Starts with the box of a placed build, to update it from the world. It only grows from there. */
    public static void startAround(BlockPos min, BlockPos max) {
        active = true;
        first = keepMin = min;
        second = keepMax = max;
        version++;
    }

    /** True while the area is around a build that is being updated. */
    public static boolean updating() {
        return active && keepMin != null;
    }

    /** Tells where the build being updated is now. When it moved, the area starts over around it. */
    public static void keep(BlockPos min, BlockPos max) {
        if (!updating() || (min.equals(keepMin) && max.equals(keepMax))) return;
        boolean moved = !min.equals(keepMin);
        keepMin = min;
        keepMax = max;
        if (moved) {
            first = min;
            second = max;
        } else {
            grow(max);
        }
        version++;
    }

    /** Makes the area big enough to hold a block. */
    private static void grow(BlockPos to) {
        BlockPos min = min(), max = max();
        first = new BlockPos(Math.min(min.getX(), to.getX()), Math.min(min.getY(), to.getY()), Math.min(min.getZ(), to.getZ()));
        second = new BlockPos(Math.max(max.getX(), to.getX()), Math.max(max.getY(), to.getY()), Math.max(max.getZ(), to.getZ()));
    }

    public static void stop() {
        active = false;
        first = null;
        second = null;
        keepMin = null;
        keepMax = null;
        version++;
    }

    /** Changes whenever a corner moves or selecting starts or stops, so the outline is redrawn. */
    public static int version() {
        return version;
    }

    public static BlockPos first() {
        return first;
    }

    public static BlockPos second() {
        return second;
    }

    public static boolean complete() {
        return first != null && second != null;
    }

    public static BlockPos min() {
        return new BlockPos(Math.min(first.getX(), second.getX()), Math.min(first.getY(), second.getY()),
                Math.min(first.getZ(), second.getZ()));
    }

    public static BlockPos max() {
        return new BlockPos(Math.max(first.getX(), second.getX()), Math.max(first.getY(), second.getY()),
                Math.max(first.getZ(), second.getZ()));
    }

    public static int sizeX() {
        return Math.abs(first.getX() - second.getX()) + 1;
    }

    public static int sizeY() {
        return Math.abs(first.getY() - second.getY()) + 1;
    }

    public static int sizeZ() {
        return Math.abs(first.getZ() - second.getZ()) + 1;
    }

    /** Null when the area is fine, or why it can't be uploaded. */
    public static Component problem() {
        if (!complete()) return Component.translatable("message.minetecture-link.select.need_corners");
        ClientLevel level = Minecraft.getInstance().level;
        // A build may reach past the world's height, so only a new area has to stay inside it.
        if (!updating() && level != null && (level.isOutsideBuildHeight(first.getY()) || level.isOutsideBuildHeight(second.getY()))) {
            return Component.translatable("message.minetecture-link.select.outside", level.getMinY(), level.getMaxY());
        }
        if (sizeX() > MAX_SIDE || sizeY() > MAX_SIDE || sizeZ() > MAX_SIDE) {
            return Component.translatable("message.minetecture-link.select.too_wide", MAX_SIDE);
        }
        long most = updating() ? MAX_UPDATE_VOLUME : MAX_VOLUME;
        if ((long) sizeX() * sizeY() * sizeZ() > most) {
            return Component.translatable("message.minetecture-link.select.too_big", most);
        }
        return null;
    }

    /** How far a click looks for the corner block. */
    private static final double CORNER_REACH = 160;

    /**
     * A click while selecting. Sets a corner on the block looked at.
     *
     * @return true when the click was used, so Minecraft must not break or place
     */
    public static boolean onClick(Minecraft client, boolean firstCorner) {
        if (!active || client.player == null || client.gui.screen() != null) return false;
        // Corners can be set far past normal reach, so a big area can be taken from one spot.
        HitResult hit = client.player.pick(CORNER_REACH, 1f, false);
        if (hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK) {
            if (updating()) grow(block.getBlockPos());
            else if (firstCorner) first = block.getBlockPos();
            else second = block.getBlockPos();
            version++;
            client.player.sendOverlayMessage(status());
        }
        return true; // Selecting: never break or place, even when looking at the sky.
    }

    /**
     * The mouse wheel while selecting, once both corners are set. Scrolling moves
     * the side of the box you look toward out (wheel up) or in (wheel down), one
     * block at a time; with Ctrl held it moves the whole box the way you look. The box
     * around a build being updated stays with the build and never gets smaller than it.
     *
     * @return true when the scroll was used, so the hotbar doesn't change
     */
    public static boolean onScroll(Minecraft client, double amount) {
        if (!active || !complete() || client.player == null || client.gui.screen() != null || amount == 0) return false;
        int sign = amount > 0 ? 1 : -1;
        Vec3 look = client.player.getViewVector(1f);
        double ax = Math.abs(look.x), ay = Math.abs(look.y), az = Math.abs(look.z);
        int axis = ay >= ax && ay >= az ? 1 : ax >= az ? 0 : 2;
        boolean positive = (axis == 0 ? look.x : axis == 1 ? look.y : look.z) > 0;
        int step = positive ? sign : -sign;
        int dx = axis == 0 ? step : 0, dy = axis == 1 ? step : 0, dz = axis == 2 ? step : 0;
        if (client.hasControlDown() && !updating()) {
            first = first.offset(dx, dy, dz);
            second = second.offset(dx, dy, dz);
        } else {
            // The side toward your look: the corner with the larger value when looking toward +, else the smaller.
            int f = coord(first, axis), sc = coord(second, axis);
            boolean moveFirst = positive ? f >= sc : f <= sc;
            BlockPos moved = (moveFirst ? first : second).offset(dx, dy, dz);
            BlockPos other = moveFirst ? second : first;
            if (positive ? coord(moved, axis) < coord(other, axis) : coord(moved, axis) > coord(other, axis)) {
                return true; // Already one block thick on that side.
            }
            if (updating() && (positive ? coord(moved, axis) < coord(keepMax, axis) : coord(moved, axis) > coord(keepMin, axis))) {
                return true; // The build's own side.
            }
            if (moveFirst) first = moved;
            else second = moved;
        }
        version++;
        client.player.sendOverlayMessage(status());
        return true;
    }

    /** Moves the whole selected box, as the arrow and page keys do in the menu. */
    public static void moveBy(int dx, int dy, int dz) {
        if (!complete() || updating()) return;
        first = first.offset(dx, dy, dz);
        second = second.offset(dx, dy, dz);
        version++;
    }

    private static int coord(BlockPos pos, int axis) {
        return axis == 0 ? pos.getX() : axis == 1 ? pos.getY() : pos.getZ();
    }

    /** The hint shown on the action bar. */
    public static Component status() {
        if (!complete()) return Component.translatable("message.minetecture-link.select.hint");
        Component problem = problem();
        return problem != null ? problem
                : Component.translatable(updating() ? "message.minetecture-link.select.update"
                        : "message.minetecture-link.select.size", sizeX(), sizeY(), sizeZ());
    }
}
