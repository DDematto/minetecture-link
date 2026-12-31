package app.minetecture.link.client.paste;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.SchematicRegion;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Creative paste: places the pinned build with {@code /fill} commands, the same
 * commands a player with permission could type. Only works in creative mode with
 * permission to use {@code /fill}; the server checks that for every command.
 *
 * <p>Places the build's blocks only. Air in the build is left alone, so pasting
 * never removes anything, and blocks already right are skipped. Runs a little
 * each tick, bottom layer first, and joins a row of the same block into one
 * command. Chunks that aren't loaded are skipped and counted; paste again there.
 *
 * <p>Block contents (chest items, sign text) aren't pasted.
 */
public final class CreativePaste {

    /** Commands sent per tick. A server lets operators send commands without a limit. */
    private static final int COMMANDS_PER_TICK = 40;
    /** Most time spent looking for work per tick, in nanoseconds (2 ms). */
    private static final long NANOS_PER_TICK = 2_000_000;
    /** What a block may look like in a command: an id and states, nothing more. */
    private static final java.util.regex.Pattern SAFE_BLOCK =
            java.util.regex.Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+(\\[[a-z0-9_]+=[a-z0-9_]+(,[a-z0-9_]+=[a-z0-9_]+)*])?");

    /** The longest command a client may send. */
    private static final int MAX_COMMAND = 256;

    private static Job job;
    /** Keep hiding /fill answers until this time, for the ones that arrive after the end. */
    private static long quietUntil;

    private CreativePaste() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(CreativePaste::tick);
        // Each /fill answers in chat. Hide those answers while a paste runs.
        ClientReceiveMessageEvents.ALLOW_GAME.register((message, overlay) ->
                (job == null && System.currentTimeMillis() > quietUntil) || !isFillAnswer(message));
    }

    /** True when the player may paste: creative mode and permission for /fill. */
    public static boolean allowed(LocalPlayer player) {
        return player != null && player.isCreative()
                && player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }

    public static boolean running() {
        return job != null;
    }

    public static void start(ShownBuild shown) {
        Minecraft client = Minecraft.getInstance();
        if (!allowed(client.player) || client.level == null) return;
        job = new Job(shown, client.level);
        client.player.sendOverlayMessage(Component.translatable("message.minetecture-link.paste.started"));
    }

    public static void stop() {
        Minecraft client = Minecraft.getInstance();
        if (job != null && client.player != null) {
            client.player.sendSystemMessage(job.summary(true));
        }
        job = null;
        quietUntil = System.currentTimeMillis() + 3000;
    }

    private static void tick(Minecraft client) {
        if (job == null) return;
        if (client.level != job.level || !allowed(client.player) || client.getConnection() == null) {
            job = null; // Left the world, or lost creative or permission.
            return;
        }
        if (ShownBuilds.current().orElse(null) != job.shown) {
            stop(); // Unpinned, or another build pinned.
            return;
        }
        if (job.step(client)) {
            client.player.sendSystemMessage(job.summary(false));
            quietUntil = System.currentTimeMillis() + 3000; // Answers still on their way.
            job = null;
        } else if (client.player.tickCount % 20 == 0) {
            client.player.sendOverlayMessage(Component.translatable("message.minetecture-link.paste.progress",
                    job.placed));
        }
    }

    private static boolean isFillAnswer(Component message) {
        if (!(message.getContents() instanceof TranslatableContents contents)) return false;
        String key = contents.getKey();
        return key.startsWith("commands.fill.") || key.startsWith("commands.setblock.");
    }

    /** One paste, worked through region by region, layer by layer, row by row. */
    private static final class Job {
        final ShownBuild shown;
        final ClientLevel level;
        long placed;
        long skippedUnloaded;
        long skippedUnknown;
        int region;
        int y, z, x;
        BlockState[] palette;
        boolean[] usable;
        /** Each palette entry as Minecraft writes it back: id and states only. */
        String[] commandBlocks;
        int cornerX, cornerY, cornerZ;

        Job(ShownBuild shown, ClientLevel level) {
            this.shown = shown;
            this.level = level;
            startRegion();
        }

        private SchematicRegion current() {
            return region < shown.schematic().regions().size() ? shown.schematic().regions().get(region) : null;
        }

        private void startRegion() {
            x = y = z = 0;
            SchematicRegion r = current();
            if (r == null) return;
            cornerX = shown.pinX() + r.x() + Math.min(0, r.sizeX() + 1);
            cornerY = shown.pinY() + r.y() + Math.min(0, r.sizeY() + 1);
            cornerZ = shown.pinZ() + r.z() + Math.min(0, r.sizeZ() + 1);
            palette = new BlockState[r.palette().size()];
            commandBlocks = new String[palette.length];
            usable = new boolean[palette.length];
            for (int i = 0; i < palette.length; i++) {
                String text = r.palette().get(i);
                try {
                    palette[i] = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, text, false).blockState();
                    // The command is written from the parsed state, never from the file's text:
                    // text can carry block data or extra words that would run as part of it.
                    commandBlocks[i] = BlockStateParser.serialize(palette[i]);
                    usable[i] = !palette[i].isAir() && !GhostView.blockHidden(text)
                            && SAFE_BLOCK.matcher(commandBlocks[i]).matches()
                            && commandBlocks[i].length() + 64 < MAX_COMMAND;
                } catch (CommandSyntaxException e) {
                    usable[i] = false;
                }
            }
        }

        /** Sends up to a tick's worth of commands. True when the whole build is done. */
        boolean step(Minecraft client) {
            long start = System.nanoTime();
            int sent = 0;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            while (sent < COMMANDS_PER_TICK && System.nanoTime() - start < NANOS_PER_TICK) {
                SchematicRegion r = current();
                if (r == null) return true;
                int sx = Math.abs(r.sizeX()), sy = Math.abs(r.sizeY()), sz = Math.abs(r.sizeZ());
                if (y >= sy || GhostView.regionHidden(r.name())) {
                    region++;
                    startRegion();
                    continue;
                }
                int index = r.paletteIndexAt(x, y, z);
                int wx = cornerX + x, wy = cornerY + y, wz = cornerZ + z;
                pos.set(wx, wy, wz);
                boolean shown = GhostView.showsLayer(wx, wy, wz);
                if (index < usable.length && usable[index] && shown) {
                    if (!level.isLoaded(pos)) {
                        skippedUnloaded++;
                        advance(sx, sz, 1);
                        continue;
                    }
                    if (level.getBlockState(pos) == palette[index]) {
                        advance(sx, sz, 1);
                        continue;
                    }
                    // Join the rest of the row while it is the same block and still needs placing.
                    int run = 1;
                    while (x + run < sx && r.paletteIndexAt(x + run, y, z) == index
                            && GhostView.showsLayer(wx + run, wy, wz)
                            && level.isLoaded(pos.set(wx + run, wy, wz))
                            && level.getBlockState(pos) != palette[index]) {
                        run++;
                    }
                    String block = commandBlocks[index];
                    String command = run == 1
                            ? "setblock " + wx + " " + wy + " " + wz + " " + block
                            : "fill " + wx + " " + wy + " " + wz + " " + (wx + run - 1) + " " + wy + " " + wz + " " + block;
                    client.getConnection().sendCommand(command);
                    sent++;
                    placed += run;
                    advance(sx, sz, run);
                } else {
                    if (index >= usable.length || (palette[index] == null && shown)) skippedUnknown++;
                    advance(sx, sz, 1);
                }
            }
            return current() == null;
        }

        private void advance(int sx, int sz, int by) {
            x += by;
            if (x >= sx) {
                x = 0;
                z++;
                if (z >= sz) {
                    z = 0;
                    y++;
                }
            }
        }

        Component summary(boolean stopped) {
            if (skippedUnloaded > 0 || skippedUnknown > 0) {
                MinetectureLink.LOGGER.info("Paste skipped {} unloaded and {} unknown blocks", skippedUnloaded, skippedUnknown);
            }
            return Component.translatable(stopped
                            ? "message.minetecture-link.paste.stopped"
                            : "message.minetecture-link.paste.done",
                    placed, skippedUnloaded, skippedUnknown);
        }
    }
}
