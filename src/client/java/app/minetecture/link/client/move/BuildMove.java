package app.minetecture.link.client.move;

import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.SchematicRegion;
import app.minetecture.link.schematic.Turned;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Move mode for a placed build, the same as adjusting an area you save: walk
 * around freely and use the mouse wheel to push the build one block the way you
 * look. Right click puts it on the block you point at, and keeps following while
 * held. The arrow keys turn it. Enter finishes, as it does for an area; left click
 * puts it back the way it was.
 */
public final class BuildMove {

    private static String id;
    /** Where the build was before moving, for left click. */
    private static BlockPos from;
    private static Turned fromTurned;

    private BuildMove() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(BuildMove::tick);
    }

    public static boolean active() {
        return id != null || heldAfter;
    }

    /** Starts move mode for a placed build. */
    public static void start(String placedId) {
        Minecraft client = Minecraft.getInstance();
        ShownBuilds.Placed placed = ShownBuilds.get(placedId).orElse(null);
        if (placed == null || client.player == null) return;
        ShownBuild build = placed.build();
        id = placedId;
        level = client.level;
        from = new BlockPos(build.pinX(), build.pinY(), build.pinZ());
        fromTurned = placed.turned();
        say(client);
    }

    /** The click that ended move mode is still held: vanilla must not break or place with it. */
    private static boolean heldAfter;

    private static void tick(Minecraft client) {
        if (heldAfter && !client.options.keyAttack.isDown() && !client.options.keyUse.isDown()) heldAfter = false;
        if (id == null) return;
        if (client.player == null || client.level != level || ShownBuilds.get(id).isEmpty()) {
            id = null; // Left the world, or the build was removed.
            return;
        }
        if (client.player.isDeadOrDying() || client.gui.screen() != null) {
            // A menu, chat or the death screen ends move mode where the build is now.
            id = null;
            return;
        }
        if (client.player.tickCount % 40 == 0) say(client);
    }

    private static ClientLevel level;

    /** Mouse wheel while moving: one block the way you look most. True when used. */
    public static boolean onScroll(Minecraft client, double amount) {
        if (id == null || client.gui.screen() != null || client.player == null || amount == 0) return false;
        ShownBuild build = ShownBuilds.get(id).map(ShownBuilds.Placed::build).orElse(null);
        if (build == null) return false;
        int sign = amount > 0 ? 1 : -1;
        Vec3 look = client.player.getViewVector(1f);
        double ax = Math.abs(look.x), ay = Math.abs(look.y), az = Math.abs(look.z);
        int dx = 0, dy = 0, dz = 0;
        if (ay >= ax && ay >= az) dy = look.y > 0 ? sign : -sign;
        else if (ax >= az) dx = look.x > 0 ? sign : -sign;
        else dz = look.z > 0 ? sign : -sign;
        ShownBuilds.moveTo(id, build.pinX() + dx, build.pinY() + dy, build.pinZ() + dz);
        return true;
    }

    /** An arrow key: a quarter turn to the right (1) or the left (-1). */
    public static void turn(int quarters) {
        if (id != null) BuildTurn.by(id, quarters);
    }

    /** Enter: the build stays where it is now. True when a move was going on. */
    public static boolean finish(Minecraft client) {
        if (id == null) return false;
        id = null;
        if (client.player != null) client.player.sendOverlayMessage(Component.translatable("message.minetecture-link.move.placed"));
        return true;
    }

    /** A click while moving: right puts the build where you point, left puts it back and ends. True when used. */
    public static boolean onClick(Minecraft client, boolean left) {
        if (heldAfter && client.gui.screen() == null) return true;
        if (id == null || client.gui.screen() != null || client.player == null) return false;
        if (!left) {
            putWhereAimed(client);
            return true;
        }
        putBack();
        client.player.sendOverlayMessage(Component.translatable("message.minetecture-link.move.cancelled"));
        id = null;
        heldAfter = true;
        return true;
    }

    private static void putBack() {
        BuildTurn.cancel(id);
        ShownBuilds.Placed now = ShownBuilds.get(id).orElse(null);
        if (now == null) return;
        if (now.turned().source() == fromTurned.source()) {
            ShownBuilds.turnTo(id, fromTurned, from.getX(), from.getY(), from.getZ());
            return;
        }
        // The website sent a newer version meanwhile: turn that back.
        String moved = id;
        BlockPos to = from;
        int turns = fromTurned.turns();
        BuildTurn.turned(now.turned().source(), () -> turns, turned -> {
            if (turned != null) ShownBuilds.turnTo(moved, turned, to.getX(), to.getY(), to.getZ());
        });
    }

    /** How far right click looks for a block to put the build on. */
    private static final double AIM_REACH = 160;

    /**
     * Right click on a block: the build's footprint is centered on that spot, its
     * bottom on the face you clicked. Aiming at sky leaves it where scrolling put it.
     */
    private static void putWhereAimed(Minecraft client) {
        ShownBuild build = ShownBuilds.get(id).map(ShownBuilds.Placed::build).orElse(null);
        if (build == null || client.level == null) return;
        HitResult hit = client.player.pick(AIM_REACH, 1f, false);
        if (!(hit instanceof BlockHitResult block)
                || hit.getType() != HitResult.Type.BLOCK) return;
        BlockPos at = block.getBlockPos().relative(block.getDirection());
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (SchematicRegion r : build.schematic().regions()) {
            int x0 = r.x() + Math.min(0, r.sizeX() + 1), y0 = r.y() + Math.min(0, r.sizeY() + 1), z0 = r.z() + Math.min(0, r.sizeZ() + 1);
            minX = Math.min(minX, x0);
            minY = Math.min(minY, y0);
            minZ = Math.min(minZ, z0);
            maxX = Math.max(maxX, x0 + Math.abs(r.sizeX()) - 1);
            maxY = Math.max(maxY, y0 + Math.abs(r.sizeY()) - 1);
            maxZ = Math.max(maxZ, z0 + Math.abs(r.sizeZ()) - 1);
        }
        if (minX == Integer.MAX_VALUE) return;
        // Centered on the spot and standing on its floor; against the side or underside you click, just touching it.
        int pinX = at.getX() - (minX + maxX) / 2, pinY = at.getY() - minY, pinZ = at.getZ() - (minZ + maxZ) / 2;
        switch (block.getDirection()) {
            case DOWN -> pinY = at.getY() - maxY;
            case EAST -> pinX = at.getX() - minX;
            case WEST -> pinX = at.getX() - maxX;
            case SOUTH -> pinZ = at.getZ() - minZ;
            case NORTH -> pinZ = at.getZ() - maxZ;
            case UP -> { }
        }
        if (pinX == build.pinX() && pinY == build.pinY() && pinZ == build.pinZ()) return;
        ShownBuilds.moveTo(id, pinX, pinY, pinZ);
    }

    private static void say(Minecraft client) {
        if (client.player != null) client.player.sendOverlayMessage(Component.translatable("message.minetecture-link.move.active"));
    }
}
