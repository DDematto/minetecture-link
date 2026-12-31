package app.minetecture.link.client.select;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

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

    private static boolean active;
    private static BlockPos first;
    private static BlockPos second;
    private static int version;

    private Selection() {
    }

    public static boolean active() {
        return active;
    }

    public static void start() {
        active = true;
        version++;
    }

    public static void stop() {
        active = false;
        first = null;
        second = null;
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
        net.minecraft.client.multiplayer.ClientLevel level = Minecraft.getInstance().level;
        if (level != null && (level.isOutsideBuildHeight(first.getY()) || level.isOutsideBuildHeight(second.getY()))) {
            return Component.translatable("message.minetecture-link.select.outside", level.getMinY(), level.getMaxY());
        }
        if (sizeX() > MAX_SIDE || sizeY() > MAX_SIDE || sizeZ() > MAX_SIDE) {
            return Component.translatable("message.minetecture-link.select.too_wide", MAX_SIDE);
        }
        if ((long) sizeX() * sizeY() * sizeZ() > MAX_VOLUME) {
            return Component.translatable("message.minetecture-link.select.too_big", MAX_VOLUME);
        }
        return null;
    }

    /**
     * A click while selecting. Sets a corner on the block looked at.
     *
     * @return true when the click was used, so Minecraft must not break or place
     */
    public static boolean onClick(Minecraft client, boolean firstCorner) {
        if (!active || client.player == null || client.gui.screen() != null) return false;
        HitResult hit = client.hitResult;
        if (hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK) {
            if (firstCorner) first = block.getBlockPos();
            else second = block.getBlockPos();
            version++;
            client.player.sendOverlayMessage(status());
        }
        return true; // Selecting: never break or place, even when looking at the sky.
    }

    /** The hint shown on the action bar. */
    public static Component status() {
        if (!complete()) return Component.translatable("message.minetecture-link.select.hint");
        Component problem = problem();
        return problem != null ? problem
                : Component.translatable("message.minetecture-link.select.size", sizeX(), sizeY(), sizeZ());
    }
}
