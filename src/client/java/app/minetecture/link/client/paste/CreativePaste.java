package app.minetecture.link.client.paste;

import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.SchematicRegion;
import app.minetecture.link.settings.Settings;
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
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Creative paste: places the pinned build with {@code /fill} commands, the same
 * commands a player with permission could type. Only works in creative mode with
 * permission to use {@code /fill}; the server checks that for every command.
 *
 * <p>Places the build's blocks. Where the build has air, the world gets air too
 * when {@link app.minetecture.link.settings.Settings#pasteClears()} is on (the
 * default), so blocks in the way are removed; with it off, air is left alone.
 * Blocks already right are skipped, and empty parts of the build over empty world at once. Entities are never touched. Runs a little
 * each tick, one chunk at a time from the nearest, bottom layer first, with
 * {@code strict} so nothing falls or flows. Chunks that aren't loaded wait, and are
 * pasted when the player comes near.
 *
 * <p>Block contents (chest items, sign text) aren't pasted.
 */
public final class CreativePaste {

    /**
     * Commands sent per tick on someone else's server. Slow on purpose: servers log
     * every command, and may kick players who send too many.
     */
    private static final int COMMANDS_PER_TICK_ON_SERVERS = 8;
    /** Commands per tick to start with in singleplayer. */
    private static final int COMMANDS_PER_TICK = 48;
    /** The most per tick in singleplayer, where the mod can see the server keep up. */
    private static final int MAX_COMMANDS_PER_TICK = 256;
    /** Most time spent looking for work per tick, in nanoseconds (3 ms). */
    private static final long NANOS_PER_TICK = 3_000_000;
    /** What a block may look like in a command: an id and states, nothing more. */
    private static final Pattern SAFE_BLOCK =
            Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+(\\[[a-z0-9_]+=[a-z0-9_]+(,[a-z0-9_]+=[a-z0-9_]+)*])?");

    /** Layers planned together, so a solid wall or floor is one box: 16 x 8 x 16 at most. */
    private static final int SLAB = 8;

    /** The longest command a client may send. */
    private static final int MAX_COMMAND = 256;

    private static Job job;
    /** Hide /fill answers until this time: a little after the last command sent, so the player's own show again. */
    private static long quietUntil;
    private static final long QUIET_MS = 3000;

    private CreativePaste() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(CreativePaste::tick);
        // Each /fill answers in chat. Hide those answers while commands go out.
        ClientReceiveMessageEvents.ALLOW_GAME.register((message, overlay) ->
                System.currentTimeMillis() > quietUntil || !isFillAnswer(message));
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
    }

    private static void tick(Minecraft client) {
        if (job == null) return;
        if (client.level != job.level || !allowed(client.player) || client.getConnection() == null) {
            job = null; // Left the world, or lost creative or permission.
            return;
        }
        if (!ShownBuilds.shows(job.shown)) {
            stop(); // Removed, hidden or moved.
            return;
        }
        if (job.step(client)) {
            client.player.sendSystemMessage(job.summary(false));
            job = null;
        } else if (client.player.tickCount % 20 == 0) {
            client.player.sendOverlayMessage(job.catchingUp && job.queue.isEmpty() && !job.fromWaiting
                    ? Component.translatable("message.minetecture-link.paste.waiting", job.placed, job.waitingChunks())
                    : Component.translatable("message.minetecture-link.paste.progress", job.placed));
        }
    }

    private static boolean isFillAnswer(Component message) {
        if (!(message.getContents() instanceof TranslatableContents contents)) return false;
        // "Failed" only says the blocks were already there. Anything else, like missing permission, still shows.
        return switch (contents.getKey()) {
            case "commands.fill.success", "commands.fill.failed", "commands.setblock.success", "commands.setblock.failed" -> true;
            default -> false;
        };
    }

    /**
     * One paste, worked through region by region and chunk by chunk, nearest chunk
     * first. Inside a chunk it goes up 8 layers at a time, and joins the same block
     * into boxes, so one command places up to 2,048 blocks. Every command
     * uses {@code strict}: no block updates, so sand and gravel stay where they are
     * put, water doesn't flow, and the server does far less work.
     */
    private static final class Job {
        final ShownBuild shown;
        final ClientLevel level;
        long placed;
        long skippedOutside;
        long skippedUnknown;
        int region;
        BlockState[] palette;
        boolean[] usable;
        /** Each palette entry as Minecraft writes it back: id and states only. */
        String[] commandBlocks;
        int cornerX, cornerY, cornerZ;
        /** Whether air in the build clears the world there, read when the paste starts. */
        final boolean clears = Settings.pasteClears();
        /** Per region, which palette entries are a real block and not air. Only with more than one region. */
        final boolean[][] solid;
        /** The current region's chunks as {x0, z0} pairs in region cells, nearest first. */
        int[] chunks = new int[0];
        int chunk, layer;
        /** Chunks that weren't loaded when their turn came, as {region, x0, z0}. Pasted when they load. */
        final ArrayDeque<int[]> waiting = new ArrayDeque<>();
        /** The first pass is over; only waiting chunks are left. */
        boolean catchingUp;
        /** The chunk being pasted now came from {@link #waiting}. */
        boolean fromWaiting;
        int waitCheck;
        /** The last look found a loaded chunk, so look again at once. */
        boolean foundLast = true;
        final ArrayDeque<String> queue = new ArrayDeque<>();
        final ArrayDeque<Integer> queueBlocks = new ArrayDeque<>();
        /** One slab of a chunk: 16 x SLAB x 16 cells, the palette entry to place or -1. */
        final int[] grid = new int[16 * 16 * SLAB];

        Job(ShownBuild shown, ClientLevel level) {
            this.shown = shown;
            this.level = level;
            List<SchematicRegion> regions = shown.schematic().regions();
            solid = new boolean[regions.size()][];
            for (int r = 0; r < solid.length; r++) {
                solid[r] = new boolean[regions.get(r).palette().size()];
                for (int i = 0; i < solid[r].length; i++) {
                    solid[r][i] = !SchematicRegion.isAir(GhostView.blockId(regions.get(r).palette().get(i)));
                }
            }
            startRegion();
        }

        private SchematicRegion current() {
            return region < shown.schematic().regions().size() ? shown.schematic().regions().get(region) : null;
        }

        private void startRegion() {
            chunk = layer = 0;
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
                    // Structure void in a build means "leave what's there alone".
                    usable[i] = (clears || !palette[i].isAir()) && !GhostView.blockHidden(text)
                            && !palette[i].is(Blocks.STRUCTURE_VOID)
                            && SAFE_BLOCK.matcher(commandBlocks[i]).matches()
                            && commandBlocks[i].length() + 80 < MAX_COMMAND;
                } catch (CommandSyntaxException e) {
                    usable[i] = false;
                }
            }
            chunks = chunksOf(r);
        }

        /** The region's world chunks, as their low corner in region cells, nearest the player first. */
        private int[] chunksOf(SchematicRegion r) {
            int sx = Math.abs(r.sizeX()), sz = Math.abs(r.sizeZ());
            int firstX = Math.floorDiv(cornerX, 16) * 16 - cornerX, firstZ = Math.floorDiv(cornerZ, 16) * 16 - cornerZ;
            List<int[]> list = new ArrayList<>();
            for (int cx = firstX; cx < sx; cx += 16) {
                for (int cz = firstZ; cz < sz; cz += 16) list.add(new int[] {cx, cz});
            }
            LocalPlayer player = Minecraft.getInstance().player;
            double px = player == null ? 0 : player.getX() - cornerX, pz = player == null ? 0 : player.getZ() - cornerZ;
            list.sort(Comparator.comparingDouble(c -> {
                double dx = c[0] + 8 - px, dz = c[1] + 8 - pz;
                return dx * dx + dz * dz;
            }));
            int[] out = new int[list.size() * 2];
            for (int i = 0; i < list.size(); i++) {
                out[i * 2] = list.get(i)[0];
                out[i * 2 + 1] = list.get(i)[1];
            }
            return out;
        }

        /** Commands per tick now: grows while our own world's server keeps up, shrinks when it lags. */
        private int pace = COMMANDS_PER_TICK;

        private int commandsThisTick(Minecraft client) {
            MinecraftServer server = client.getSingleplayerServer();
            if (server == null) return COMMANDS_PER_TICK_ON_SERVERS;
            double mspt = server.getAverageTickTimeNanos() / 1_000_000.0;
            if (mspt < 25) pace = Math.min(MAX_COMMANDS_PER_TICK, pace + 8);
            else if (mspt > 40) pace = Math.max(16, pace / 2);
            return pace;
        }

        /** Sends up to a tick's worth of commands. True when the whole build is done. */
        boolean step(Minecraft client) {
            long start = System.nanoTime();
            int sent = 0, blocks = 0;
            int commands = commandsThisTick(client);
            while (sent < commands && blocks < commands * 256) {
                if (queue.isEmpty()) {
                    if (System.nanoTime() - start > NANOS_PER_TICK) break;
                    if (!planNext()) {
                        if (waiting.isEmpty()) return true;
                        catchingUp = true;
                        if (!resumeLoaded()) break; // Nothing loaded yet: wait for the player to come near.
                    }
                    continue; // One slab of one chunk per call, so the time check runs often.
                }
                if (!level.isLoaded(queuedAt)) {
                    // The chunk unloaded before its commands went out: they'd fail on the
                    // server, so drop them and paste the whole chunk again once it loads.
                    queue.clear();
                    queueBlocks.clear();
                    waiting.add(new int[] {region, chunks[chunk * 2], chunks[chunk * 2 + 1]});
                    chunk++;
                    layer = 0;
                    continue;
                }
                client.getConnection().sendCommand(queue.poll());
                quietUntil = System.currentTimeMillis() + QUIET_MS;
                int n = queueBlocks.poll();
                placed += n;
                blocks += n;
                sent++;
            }
            return false;
        }

        /** Starts on a waiting chunk that has loaded since. False when none has, checked twice a second. */
        private boolean resumeLoaded() {
            // Straight on while chunks keep turning up loaded; twice a second once none are.
            if (!foundLast && ++waitCheck % 10 != 0) return false;
            foundLast = false;
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            int tries = Math.min(waiting.size(), 256);
            for (int i = 0; i < tries; i++) {
                int[] w = waiting.poll();
                SchematicRegion r = w[0] < shown.schematic().regions().size() ? shown.schematic().regions().get(w[0]) : null;
                if (r == null || GhostView.regionHidden(r.name())) continue;
                int cx = shown.pinX() + r.x() + Math.min(0, r.sizeX() + 1) + Math.max(0, w[1]);
                int cz = shown.pinZ() + r.z() + Math.min(0, r.sizeZ() + 1) + Math.max(0, w[2]);
                if (!level.isLoaded(pos.set(cx, level.getMinY(), cz))) {
                    waiting.add(w);
                    continue;
                }
                region = w[0];
                startRegion();
                chunks = new int[] {w[1], w[2]};
                fromWaiting = true;
                foundLast = true;
                return true;
            }
            return false;
        }

        /** Chunks still waiting to load. */
        int waitingChunks() {
            return waiting.size();
        }

        /** Plans the commands for the next slab of the current chunk, maybe none. False when nothing is left. */
        private boolean planNext() {
            while (true) {
                SchematicRegion r = current();
                if (r == null) return false;
                int sy = Math.abs(r.sizeY());
                if (chunk * 2 >= chunks.length || GhostView.regionHidden(r.name())) {
                    if (fromWaiting) {
                        fromWaiting = false;
                        region = Integer.MAX_VALUE; // Back to waiting; resumeLoaded picks the region again.
                        return false;
                    }
                    region++;
                    startRegion();
                    continue;
                }
                if (layer >= sy) {
                    chunk++;
                    layer = 0;
                    continue;
                }
                if (layer == 0 && !level.isLoaded(new BlockPos(cornerX + Math.max(0, chunks[chunk * 2]), level.getMinY(),
                        cornerZ + Math.max(0, chunks[chunk * 2 + 1])))) {
                    // Not loaded: keep it for later instead of skipping it.
                    waiting.add(new int[] {region, chunks[chunk * 2], chunks[chunk * 2 + 1]});
                    chunk++;
                    continue;
                }
                if (!planSlab(r, chunks[chunk * 2], layer, chunks[chunk * 2 + 1])) {
                    // It unloaded partway: start it again when it loads. Blocks already right are skipped then.
                    waiting.add(new int[] {region, chunks[chunk * 2], chunks[chunk * 2 + 1]});
                    chunk++;
                    layer = 0;
                    continue;
                }
                layer += SLAB;
                return true; // Maybe nothing to do on this layer; step() checks the time and asks again.
            }
        }

        /** A block of the chunk whose commands are queued, to check it is still loaded before each send. */
        final BlockPos.MutableBlockPos queuedAt = new BlockPos.MutableBlockPos();

        /** False when the chunk isn't loaded now; nothing is planned then. */
        private boolean planSlab(SchematicRegion r, int x0, int y0, int z0) {
            int sx = Math.abs(r.sizeX()), sy = Math.abs(r.sizeY()), sz = Math.abs(r.sizeZ());
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            if (!level.isLoaded(pos.set(cornerX + Math.max(0, x0), level.getMinY(), cornerZ + Math.max(0, z0)))) return false;
            queuedAt.set(pos);
            if (airOnly(r, x0, y0, z0) && (!clears || worldEmpty(cornerX + x0, cornerY + y0, cornerZ + z0))) return true;
            for (int dy = 0; dy < SLAB; dy++) {
                int y = y0 + dy, wy = cornerY + y;
                for (int dz = 0; dz < 16; dz++) {
                    for (int dx = 0; dx < 16; dx++) {
                        int x = x0 + dx, z = z0 + dz, cell = (dy * 16 + dz) * 16 + dx;
                        grid[cell] = -1;
                        if (y >= sy || x < 0 || z < 0 || x >= sx || z >= sz) continue;
                        int index = r.paletteIndexAt(x, y, z);
                        int wx = cornerX + x, wz = cornerZ + z;
                        if (index >= usable.length) {
                            skippedUnknown++;
                            continue;
                        }
                        if (!usable[index] || !GhostView.showsLayer(wx, wy, wz)) {
                            if (palette[index] == null) skippedUnknown++;
                            continue;
                        }
                        if (level.isOutsideBuildHeight(wy)) {
                            if (!palette[index].isAir()) skippedOutside++;
                            continue;
                        }
                        BlockState there = level.getBlockState(pos.set(wx, wy, wz));
                        if (there == palette[index] || (palette[index].isAir() && there.isAir())) continue; // Already right.
                        if (solid.length > 1 && taken(wx, wy, wz, palette[index].isAir())) continue;
                        grid[cell] = index;
                    }
                }
            }
            // Join equal cells into boxes: run along x, grow along z while every row
            // matches, then up while every layer matches. One command per box.
            for (int dy = 0; dy < SLAB; dy++) {
                for (int dz = 0; dz < 16; dz++) {
                    for (int dx = 0; dx < 16; dx++) {
                        int index = grid[(dy * 16 + dz) * 16 + dx];
                        if (index < 0) continue;
                        int w = 1;
                        while (dx + w < 16 && grid[(dy * 16 + dz) * 16 + dx + w] == index) w++;
                        int d = 1;
                        while (dz + d < 16 && same(dy, dz + d, dx, w, 1, index)) d++;
                        int h = 1;
                        while (dy + h < SLAB && same(dy + h, dz, dx, w, d, index)) h++;
                        for (int k = 0; k < h; k++) {
                            for (int j = 0; j < d; j++) {
                                for (int i = 0; i < w; i++) grid[((dy + k) * 16 + dz + j) * 16 + dx + i] = -1;
                            }
                        }
                        int wx = cornerX + x0 + dx, wy = cornerY + y0 + dy, wz = cornerZ + z0 + dz;
                        String block = commandBlocks[index];
                        queue.add(w * d * h == 1
                                ? "setblock " + wx + " " + wy + " " + wz + " " + block + " strict"
                                : "fill " + wx + " " + wy + " " + wz + " " + (wx + w - 1) + " " + (wy + h - 1) + " "
                                        + (wz + d - 1) + " " + block + " strict");
                        queueBlocks.add(w * d * h);
                    }
                }
            }
            return true;
        }

        /** True when the build has nothing but air in this slab. */
        private boolean airOnly(SchematicRegion r, int x0, int y0, int z0) {
            if (palette.length == 0 || palette[0] == null || !palette[0].isAir()) return false;
            int sx = Math.abs(r.sizeX()), sy = Math.abs(r.sizeY()), sz = Math.abs(r.sizeZ());
            int from = Math.max(0, x0), length = Math.min(sx, x0 + 16) - from;
            for (int y = y0; y < Math.min(sy, y0 + SLAB); y++) {
                for (int z = Math.max(0, z0); z < Math.min(sz, z0 + 16); z++) {
                    if (!r.isFirstEntry(from, y, z, length)) return false;
                }
            }
            return true;
        }

        /** True when the loaded chunk at (wx, wz) has only air in the slab's layers. */
        private boolean worldEmpty(int wx, int wy, int wz) {
            LevelChunk column = level.getChunk(wx >> 4, wz >> 4);
            for (int sy = wy >> 4; sy <= (wy + SLAB - 1) >> 4; sy++) {
                int index = level.getSectionIndexFromSectionY(sy);
                if (index >= 0 && index < level.getSectionsCount() && !column.getSection(index).hasOnlyAir()) return false;
            }
            return true;
        }

        /**
         * Whether another region of the build decides this spot. Regions can overlap: a
         * block beats another region's air, and the earlier region wins between two
         * blocks, the same as the ghosts show.
         */
        private boolean taken(int wx, int wy, int wz, boolean air) {
            List<SchematicRegion> regions = shown.schematic().regions();
            for (int o = 0; o < (air ? regions.size() : region); o++) {
                if (o == region) continue;
                SchematicRegion r = regions.get(o);
                int x = wx - shown.pinX() - r.x() - Math.min(0, r.sizeX() + 1);
                int y = wy - shown.pinY() - r.y() - Math.min(0, r.sizeY() + 1);
                int z = wz - shown.pinZ() - r.z() - Math.min(0, r.sizeZ() + 1);
                if (x < 0 || y < 0 || z < 0 || x >= Math.abs(r.sizeX()) || y >= Math.abs(r.sizeY()) || z >= Math.abs(r.sizeZ())) continue;
                int index = r.paletteIndexAt(x, y, z);
                if (index < solid[o].length && solid[o][index]) return true;
            }
            return false;
        }

        /** True when the w x d rectangle at (dx, dz) on slab layer dy is all {@code index}. */
        private boolean same(int dy, int dz, int dx, int w, int d, int index) {
            for (int j = 0; j < d; j++) {
                for (int i = 0; i < w; i++) {
                    if (grid[(dy * 16 + dz + j) * 16 + dx + i] != index) return false;
                }
            }
            return true;
        }

        Component summary(boolean stopped) {
            MutableComponent text = Component.translatable(stopped
                    ? "message.minetecture-link.paste.stopped"
                    : "message.minetecture-link.paste.done", placed);
            if (skippedOutside > 0 || skippedUnknown > 0) {
                text.append(Component.translatable("message.minetecture-link.paste.skipped", skippedOutside, skippedUnknown));
            }
            return text;
        }
    }
}
