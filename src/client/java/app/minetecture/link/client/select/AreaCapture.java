package app.minetecture.link.client.select;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.api.MinetectureApi;
import app.minetecture.link.auth.TokenStore;
import app.minetecture.link.schematic.LitematicaWriter;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Reads the selected area's blocks, a few milliseconds each tick so a big area
 * doesn't freeze the game, saves it as a .litematic in the schematics folder,
 * and uploads it as a new build.
 */
public final class AreaCapture {

    private static final long NANOS_PER_TICK = 4_000_000;

    private static Job job;

    private AreaCapture() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(AreaCapture::tick);
    }

    public static boolean running() {
        return job != null;
    }

    /**
     * Starts reading the selection. {@code done} gets null when it finished, or the
     * reason it didn't; it runs on the game thread.
     */
    /** Starts the capture, or returns why it can't start. */
    public static Component start(String name, Consumer<Component> progress, Consumer<Component> done) {
        Minecraft client = Minecraft.getInstance();
        if (job != null) return Component.translatable("message.minetecture-link.upload.busy");
        if (client.level == null) return Component.translatable("message.minetecture-link.upload.left_world");
        if (Selection.problem() != null) return Selection.problem();
        BlockPos min = Selection.min(), max = Selection.max();
        for (int cx = min.getX() >> 4; cx <= max.getX() >> 4; cx++) {
            for (int cz = min.getZ() >> 4; cz <= max.getZ() >> 4; cz++) {
                // hasChunk is true for chunks the client never received, so look at a block.
                if (!client.level.isLoaded(new BlockPos(cx << 4, min.getY(), cz << 4))) {
                    return Component.translatable("message.minetecture-link.upload.unloaded");
                }
            }
        }
        job = new Job(client.level, Selection.min(), Selection.sizeX(), Selection.sizeY(), Selection.sizeZ(),
                name, progress, done);
        return null;
    }

    private static void tick(Minecraft client) {
        if (job == null) return;
        if (client.level != job.level) {
            Job stopped = job;
            job = null;
            stopped.done.accept(Component.translatable("message.minetecture-link.upload.left_world"));
            return;
        }
        if (job.read()) {
            Job finished = job;
            job = null;
            finished.saveAndUpload(client);
        } else if (client.player != null && client.player.tickCount % 10 == 0) {
            job.progress.accept(Component.translatable("message.minetecture-link.upload.reading",
                    job.next * 100 / job.blocks.length));
        }
    }

    private static final class Job {
        final ClientLevel level;
        final BlockPos min;
        final int sx, sy, sz;
        final String name;
        final Consumer<Component> progress;
        final Consumer<Component> done;
        final int[] blocks;
        final Map<BlockState, Integer> indexes = new HashMap<>();
        final List<String> palette = new ArrayList<>();
        int next;
        long unloaded;

        Job(ClientLevel level, BlockPos min, int sx, int sy, int sz, String name,
            Consumer<Component> progress, Consumer<Component> done) {
            this.level = level;
            this.min = min;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.name = name;
            this.progress = progress;
            this.done = done;
            this.blocks = new int[sx * sy * sz];
            indexes.put(Blocks.AIR.defaultBlockState(), 0);
            palette.add("minecraft:air");
        }

        /** Reads blocks until the tick's time is up. True when every block is read. */
        boolean read() {
            long start = System.nanoTime();
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            while (next < blocks.length && System.nanoTime() - start < NANOS_PER_TICK) {
                for (int n = 0; n < 1024 && next < blocks.length; n++, next++) {
                    int x = next % sx, z = (next / sx) % sz, y = next / (sx * sz); // y, then z, then x
                    pos.set(min.getX() + x, min.getY() + y, min.getZ() + z);
                    if (!level.isLoaded(pos)) {
                        unloaded++;
                        continue; // Stays air.
                    }
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir()) continue;
                    Integer index = indexes.get(state);
                    if (index == null) {
                        index = palette.size();
                        indexes.put(state, index);
                        palette.add(BlockStateParser.serialize(state));
                    }
                    blocks[next] = index;
                }
            }
            return next >= blocks.length;
        }

        void saveAndUpload(Minecraft client) {
            String author = client.player == null ? "" : client.player.getName().getString();
            String safe = name.replaceAll("[^A-Za-z0-9 _-]", "").trim();
            if (safe.length() > 64) safe = safe.substring(0, 64).trim();
            if (safe.isEmpty()) safe = "Selection";
            Path folder = client.gameDirectory.toPath().resolve("schematics");
            String stem = safe + "-" + System.currentTimeMillis() / 1000;
            Path chosen = folder.resolve(stem + ".litematic");
            for (int n = 2; java.nio.file.Files.exists(chosen) && n < 1000; n++) {
                chosen = folder.resolve(stem + "-" + n + ".litematic"); // Same name in the same second.
            }
            int dataVersion = SharedConstants.getCurrentVersion().dataVersion().version();
            progress.accept(Component.translatable("message.minetecture-link.upload.saving"));
            Path file = chosen;
            String fileName = file.getFileName().toString();
            long skipped = unloaded;
            boolean[] saved = {false};
            CompletableFuture.runAsync(() -> {
                        try {
                            LitematicaWriter.write(file, name, author, dataVersion, sx, sy, sz, palette, blocks);
                            saved[0] = true;
                        } catch (java.io.IOException | RuntimeException e) {
                            throw new MinetectureApi.ApiException(e.getMessage());
                        }
                    })
                    .thenCompose(ignored -> TokenStore.accessToken())
                    .thenCompose(token -> token
                            .map(t -> MinetectureApi.uploadBuild(t, fileName, file))
                            .orElseGet(() -> CompletableFuture.failedFuture(new MinetectureApi.SignedOutException())))
                    .whenComplete((id, error) -> client.execute(() -> {
                        if (error != null) {
                            MinetectureLink.LOGGER.warn("Upload failed", error);
                            Throwable cause = error;
                            while (cause.getCause() != null && !(cause instanceof MinetectureApi.ApiException)) {
                                cause = cause.getCause();
                            }
                            if (!saved[0]) {
                                done.accept(Component.translatable("message.minetecture-link.upload.save_failed",
                                        cause.getMessage()));
                                return;
                            }
                            done.accept(Component.translatable("message.minetecture-link.upload.failed",
                                    cause instanceof MinetectureApi.ApiException ? cause.getMessage()
                                            : "Couldn't reach Minetecture.", fileName));
                            return;
                        }
                        done.accept(skipped > 0
                                ? Component.translatable("message.minetecture-link.upload.done_partial", name, skipped)
                                : null);
                    }));
        }
    }
}
