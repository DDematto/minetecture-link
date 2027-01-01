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

import java.io.IOException;
import java.nio.file.Files;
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

    /** The last upload that worked: its build id, and where it was taken, so the menu can place it there. */
    public record Uploaded(String id, ClientLevel level, BlockPos min) {
    }

    private static Uploaded last;

    /** Takes the last finished upload, once. */
    public static Uploaded takeUploaded() {
        Uploaded u = last;
        last = null;
        return u;
    }

    /**
     * Starts reading the selection, or returns why it can't start. {@code done} gets
     * null when it finished, or the reason it didn't; it runs on the game thread.
     */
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
            // Letters and digits of any language, so a name in Japanese or with accents stays readable.
            String safe = name.replaceAll("[^\\p{L}\\p{M}\\p{N} _-]", "").trim();
            if (safe.codePointCount(0, safe.length()) > 60) safe = safe.substring(0, safe.offsetByCodePoints(0, 60)).trim();
            if (safe.isEmpty()) safe = "Selection";
            // Windows keeps these names for devices, with any extension.
            if (safe.matches("(?i)con|prn|aux|nul|com[0-9]|lpt[0-9]")) safe += "_";
            Path folder = client.gameDirectory.toPath().resolve("schematics");
            Path chosen = folder.resolve(safe + ".litematic");
            for (int n = 2; Files.exists(chosen) && n < 1000; n++) {
                chosen = folder.resolve(safe + " " + n + ".litematic"); // Never over a file that's there.
            }
            int dataVersion = SharedConstants.getCurrentVersion().dataVersion().version();
            progress.accept(Component.translatable("message.minetecture-link.upload.saving"));
            Path file = chosen;
            String fileName = file.getFileName().toString();
            // The site names the build after this, so just what the player typed.
            // Sent percent-encoded, so any letters survive; only the local file name is cleaned.
            String typed = name.replaceAll("[\\p{Cntrl}/\\\\]", "").trim();
            if (typed.codePointCount(0, typed.length()) > 64) typed = typed.substring(0, typed.offsetByCodePoints(0, 64)).trim();
            String siteName = (typed.matches("[. ]*") ? safe : typed) + ".litematic";
            long skipped = unloaded;
            boolean[] saved = {false};
            CompletableFuture.runAsync(() -> {
                        try {
                            LitematicaWriter.write(file, name, "", dataVersion, sx, sy, sz, palette, blocks);
                            saved[0] = true;
                        } catch (IOException | RuntimeException e) {
                            throw new MinetectureApi.ApiException(e.getMessage());
                        }
                    })
                    .thenCompose(ignored -> TokenStore.accessToken())
                    .thenCompose(token -> token
                            .map(t -> MinetectureApi.uploadBuild(t, siteName, file))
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
                        last = new Uploaded(id, level, min);
                        done.accept(skipped > 0
                                ? Component.translatable("message.minetecture-link.upload.done_partial", name, skipped)
                                : null);
                    }));
        }
    }
}
