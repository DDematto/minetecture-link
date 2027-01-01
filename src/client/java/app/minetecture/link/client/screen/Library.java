package app.minetecture.link.client.screen;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.api.MinetectureApi;
import app.minetecture.link.api.MinetectureApi.BuildSummary;
import app.minetecture.link.api.MinetectureApi.Downloaded;
import app.minetecture.link.auth.TokenStore;
import app.minetecture.link.client.paste.CreativePaste;
import app.minetecture.link.client.move.BuildTurn;
import app.minetecture.link.client.pins.PinStore;
import app.minetecture.link.client.render.BuildMarkers;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.ghost.ShownBuilds.Placed;
import app.minetecture.link.schematic.LitematicaReader;
import app.minetecture.link.schematic.Turned;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Every build the player can place: their builds on the website, and the
 * .litematic files in the game's {@code schematics} folder (the one Litematica
 * uses). The website is asked when the menu opens and when {@link ActivityWatch}
 * says a build may have changed.
 *
 * <p>Game thread only.
 */
final class Library {

    /** Folders deeper than this, and lists longer than this, are left out. */
    private static final int MAX_DEPTH = 4;
    private static final int MAX_FILES = 500;

    private static List<BuildSummary> builds;
    private static boolean loading;
    private static String problem;
    private static List<Path> files;
    private static final Set<String> BUSY = new HashSet<>();
    private static int version;

    private Library() {
    }

    /** Goes up by one whenever the lists or a download change. */
    static int version() {
        return version;
    }

    /** The site's builds, or an empty list before they come back or when not linked. */
    static List<BuildSummary> builds() {
        if (TokenStore.isLinked() && builds == null && !loading && problem == null) refresh(); // Once; forget() tries again.
        return TokenStore.isLinked() && builds != null ? builds : List.of();
    }

    static boolean loading() {
        return loading;
    }

    static String problem() {
        return problem;
    }

    /** One of the player's site builds by id, if the list has it. */
    static BuildSummary build(String id) {
        if (id == null) return null;
        for (BuildSummary b : builds()) if (b.id().equals(id)) return b;
        return null;
    }

    static boolean busy(String key) {
        return BUSY.contains(key);
    }

    static boolean anyBusy() {
        return !BUSY.isEmpty();
    }

    /** Forgets the site's list, after unlinking, linking, or an upload. */
    static void forget() {
        builds = null;
        problem = null;
        version++;
    }

    private static long refreshedAt;

    /** Asks the site again when the list is older than {@code ms}, as when the menu opens. */
    static void refreshIfOlder(long ms) {
        if (!loading && System.currentTimeMillis() - refreshedAt > ms) refresh();
    }

    /** Asks the site again and reads the folder again. */
    static void refresh() {
        refreshedAt = System.currentTimeMillis();
        files = null;
        FAILED.clear();
        BuildPreviews.retryFailed();
        BuildMarkers.retryFailed();
        version++;
        if (!TokenStore.isLinked()) return;
        loading = true;
        problem = null;
        TokenStore.accessToken()
                .thenCompose(token -> token
                        .map(MinetectureApi::builds)
                        .orElseGet(() -> CompletableFuture.failedFuture(new MinetectureApi.SignedOutException())))
                .whenComplete((list, error) -> Minecraft.getInstance().execute(() -> {
                    loading = false;
                    if (error != null && !TokenStore.isLinked()) {
                        builds = List.of(); // Unlinked on the site.
                        BuildPreviews.clear();
                    }
                    else if (error != null) problem = messageOf(error);
                    else {
                        builds = list;
                        updatePinned();
                    }
                    version++;
                }));
    }

    /**
     * What each build shows now, as "versionId:rev": the saved version, and the count of
     * runs an agent made on it since. Both together name exactly one state of the build.
     */
    private static final Map<String, String> SHOWN = new HashMap<>();
    /** The state each build last failed to load, so a bad one isn't fetched over and over. */
    private static final Map<String, String> FAILED = new HashMap<>();

    /** Brings the builds placed in this world up to date with the last list the site gave. */
    static void updatePinned() {
        if (builds == null) return;
        for (BuildSummary b : builds) {
            sync(b.id(), b.versionId(), b.copyRev());
            BuildMarkers.sync(b.id(), b.markersRev());
        }
    }

    /** Fetches a placed and shown site build again when the site has it in another state than shown here. */
    static void sync(String id, String versionId, int copyRev) {
        Placed placed = placedSite(id);
        // A paste works from the build as it was when it started, so it finishes first.
        if (placed == null || !placed.on() || CreativePaste.running()) return;
        String now = versionId + ":" + copyRev;
        String shown = shownVersion(id);
        if (now.equals(shown) || now.equals(FAILED.get(id)) || !BUSY.add(id)) return;
        fetch(id, shown).whenComplete((got, error) -> Minecraft.getInstance().execute(() -> {
            if (error != null) {
                BUSY.remove(id);
                MinetectureLink.LOGGER.warn("Couldn't update {}: {}", id, messageOf(error));
                FAILED.put(id, now);
                return;
            }
            if (got.schematic() == null) {
                BUSY.remove(id);
                SHOWN.put(id, got.version());
                return;
            }
            BuildTurn.turned(got.schematic(), () -> turnsOf(id), turned -> {
                BUSY.remove(id);
                if (turned == null || CreativePaste.running()) return; // Started meanwhile: the next check tries again.
                SHOWN.put(id, got.version());
                // Where it stands now: it may have been moved or removed while this loaded.
                Placed at = placedSite(id);
                if (at == null) return;
                PinStore.update(fileOf(id), id, turned, at.build().pinX(), at.build().pinY(), at.build().pinZ());
                version++;
            });
        }));
    }

    private static int turnsOf(String id) {
        Placed placed = placedSite(id);
        return placed == null ? 0 : placed.turns();
    }

    static Placed placedSite(String id) {
        for (Placed p : ShownBuilds.placed()) if (id.equals(p.siteId())) return p;
        return null;
    }

    /** Which state of a site build is shown here, as "versionId:rev", or null when not known. */
    static String shownVersion(String id) {
        return SHOWN.computeIfAbsent(id, BuildCache::versionOf);
    }

    static Path fileOf(String id) {
        return TokenStore.folder().resolve("builds").resolve(safeName(id) + ".litematic");
    }

    /** Asks the site for a build, unless it is still as {@code known} says, and remembers what is on disk. */
    private static CompletableFuture<Downloaded> fetch(String id, String known) {
        Path file = fileOf(id);
        return CompletableFuture.completedFuture(null)
                .thenCompose(ignored -> TokenStore.accessToken()) // A throw here still reaches whenComplete.
                .thenCompose(token -> token
                        .map(t -> MinetectureApi.downloadBuild(t, id, known, file))
                        .orElseGet(() -> CompletableFuture.failedFuture(new MinetectureApi.SignedOutException())))
                .thenApply(got -> {
                    if (got.schematic() != null) BuildCache.remember(id, got.version());
                    return got;
                });
    }

    static Path folder() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("schematics");
    }

    /** The .litematic files in the schematics folder, newest first. */
    static List<Path> files() {
        if (files != null) return files;
        Path folder = folder();
        List<Path> found = new ArrayList<>();
        try {
            Files.createDirectories(folder);
            try (Stream<Path> walk = Files.walk(folder, MAX_DEPTH)) {
                walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                                && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".litematic"))
                        .limit(MAX_FILES)
                        .forEach(found::add);
            }
        } catch (IOException | RuntimeException e) {
            MinetectureLink.LOGGER.warn("Couldn't list {}", folder, e);
        }
        found.sort(Comparator.comparingLong(Library::modified).reversed());
        files = found;
        return files;
    }

    /** A file's name to show: relative to the folder, forward slashes, no extension, no § codes. */
    static String fileName(Path file) {
        String name = folder().relativize(file).toString().replace('\\', '/');
        if (name.toLowerCase(Locale.ROOT).endsWith(".litematic")) name = name.substring(0, name.length() - 10);
        return MinetectureApi.plain(name);
    }

    private static long modified(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    /**
     * Downloads a site build if it changed, reads it, and places it with its corner
     * at {@code at}. {@code done} gets null on success or a message.
     */
    static void placeSite(String id, BlockPos at, Consumer<String> done) {
        if (!BUSY.add(id)) return; // One download per build.
        version++;
        ClientLevel level = Minecraft.getInstance().level;
        Path file = fileOf(id);
        fetch(id, Files.isRegularFile(file) ? BuildCache.versionOf(id) : null)
                .thenApply(got -> {
                    if (got.schematic() != null) return got;
                    try {
                        return new Downloaded(got.version(), LitematicaReader.read(file)); // Still the newest: from disk.
                    } catch (IOException | RuntimeException e) {
                        BuildCache.forget(id); // Fetched whole next time.
                        throw new MinetectureApi.ApiException("Couldn't read the saved copy. Try again to download it.");
                    }
                })
                .whenComplete((got, error) -> Minecraft.getInstance().execute(() -> {
                    BUSY.remove(id);
                    version++;
                    if (error != null) {
                        MinetectureLink.LOGGER.warn("Couldn't place {}", id, error);
                        done.accept(messageOf(error));
                        return;
                    }
                    if (Minecraft.getInstance().level != level) return; // Meant for the world it was asked in.
                    SHOWN.put(id, got.version());
                    PinStore.update(file, id, Turned.of(got.schematic(), 0), at.getX(), at.getY(), at.getZ());
                    BuildSummary listed = build(id);
                    if (listed != null) BuildMarkers.sync(id, listed.markersRev());
                    done.accept(null);
                }));
    }

    /** Reads a file in the background and places it with its corner at {@code at}. */
    static void placeFile(Path file, BlockPos at, Consumer<String> done) {
        String key = file.toString();
        if (!BUSY.add(key)) return;
        version++;
        ClientLevel level = Minecraft.getInstance().level;
        CompletableFuture.supplyAsync(() -> {
            try {
                return LitematicaReader.read(file);
            } catch (IOException e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        }).whenComplete((schematic, error) -> Minecraft.getInstance().execute(() -> {
            BUSY.remove(key);
            version++;
            if (error != null) {
                MinetectureLink.LOGGER.warn("Couldn't read {}", file, error);
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                done.accept("Couldn't read that file: " + cause.getMessage());
                return;
            }
            if (Minecraft.getInstance().level != level) return; // Meant for the world it was asked in.
            PinStore.place(file, null, new ShownBuild(schematic, at.getX(), at.getY(), at.getZ()));
            done.accept(null);
        }));
    }

    static String messageOf(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && !(cause instanceof MinetectureApi.ApiException)) cause = cause.getCause();
        if (!(cause instanceof MinetectureApi.ApiException)) {
            return "Couldn't reach Minetecture. Check your connection and try again.";
        }
        String message = cause.getMessage();
        // A bare error code from the site, like server_error, means nothing to a player.
        if (message == null || message.matches("[a-z_]+")) return "The website had a problem. Try again in a minute.";
        return message;
    }

    /** Build ids come from the site; keep only safe file-name characters anyway. */
    private static String safeName(String id) {
        return id.replaceAll("[^A-Za-z0-9_-]", "_");
    }
}
