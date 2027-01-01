package app.minetecture.link.auth;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.api.MinetectureApi;
import app.minetecture.link.api.MinetectureApi.Tokens;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Keeps the access and refresh tokens in the per-computer Minetecture folder,
 * so every modpack on this computer shares one link.
 *
 * <p>One small JSON file per site ({@code link-minetecture.app.json}). On macOS
 * and Linux only the player's own account can read it. A lock file stops two
 * open games from refreshing at the same moment and undoing each other.
 */
public final class TokenStore {

    /** Refresh this long before the access token runs out, so a request never races it. */
    private static final long REFRESH_EARLY_SECONDS = 120;

    /** The tokens file is tiny; anything bigger isn't ours. */
    private static final long MAX_FILE_BYTES = 16 * 1024;

    private TokenStore() {
    }

    /** {@code %APPDATA%\Minetecture}, {@code ~/Library/Application Support/Minetecture} or {@code ~/.config/minetecture}. */
    public static Path folder() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        Path home = Path.of(System.getProperty("user.home"));
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            return (appData != null ? Path.of(appData) : home.resolve("AppData").resolve("Roaming"))
                    .resolve("Minetecture");
        }
        if (os.contains("mac")) {
            return home.resolve("Library").resolve("Application Support").resolve("Minetecture");
        }
        String config = System.getenv("XDG_CONFIG_HOME");
        return (config != null && !config.isBlank() ? Path.of(config) : home.resolve(".config"))
                .resolve("minetecture");
    }

    private static Path file() {
        String host = URI.create(MinetectureApi.site()).getHost().replaceAll("[^A-Za-z0-9.-]", "_");
        return folder().resolve("link-" + host + ".json");
    }

    private static boolean linked;
    private static long linkedCheckedAt;

    /**
     * Whether this computer is linked to an account. The menu asks many times a frame,
     * so the file is looked at once a second: another open game may link or unlink too.
     */
    public static synchronized boolean isLinked() {
        long now = System.currentTimeMillis();
        if (linkedCheckedAt == 0 || Math.abs(now - linkedCheckedAt) > 1000) {
            linked = load().isPresent();
            linkedCheckedAt = now;
        }
        return linked;
    }

    /** The saved tokens, if there are any and they can be read. */
    public static synchronized Optional<Tokens> load() {
        Path file = file();
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > MAX_FILE_BYTES) return Optional.empty();
            JsonObject json = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            return Optional.of(new Tokens(
                    json.get("accessToken").getAsString(),
                    json.has("refreshToken") ? json.get("refreshToken").getAsString() : null,
                    json.get("expiresAt").getAsLong()));
        } catch (IOException | RuntimeException e) {
            MinetectureLink.LOGGER.warn("Couldn't read the saved Minetecture link; link again to fix it");
            return Optional.empty();
        }
    }

    /** Saves new tokens, replacing the old ones in one step. */
    public static synchronized void save(Tokens tokens) throws IOException {
        linkedCheckedAt = 0;
        Path folder = folder();
        Files.createDirectories(folder);
        JsonObject json = new JsonObject();
        json.addProperty("accessToken", tokens.accessToken());
        if (tokens.refreshToken() != null) json.addProperty("refreshToken", tokens.refreshToken());
        json.addProperty("expiresAt", tokens.expiresAtEpochSeconds());
        Path temp = Files.createTempFile(folder, "link-", ".tmp");
        try {
            ownerOnly(temp);
            Files.writeString(temp, json.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(temp, file(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** Forgets the link on this computer. */
    public static synchronized void clear() {
        linkedCheckedAt = 0;
        try {
            Files.deleteIfExists(file());
        } catch (IOException e) {
            MinetectureLink.LOGGER.warn("Couldn't delete the saved Minetecture link", e);
        }
    }

    /** Forgets the link if {@code accessToken} is the saved one; another game may have linked again since. */
    public static synchronized void forgetIfCurrent(String accessToken) {
        Optional<Tokens> saved = load();
        if (saved.isPresent() && saved.get().accessToken().equals(accessToken)) clear();
    }

    /**
     * An access token that is good for at least two more minutes, refreshing it
     * first when needed. Empty when the computer isn't linked, or the site no
     * longer accepts the refresh token (the link was removed on the site). Fails
     * when the site can't be reached, which is not the same as signed out.
     *
     * <p>Opening the menu asks for several things at once. They all wait for the
     * same refresh: the lock file only works between games, not inside one.
     */
    public static synchronized CompletableFuture<Optional<String>> accessToken() {
        Optional<Tokens> saved = load();
        if (saved.isEmpty()) return CompletableFuture.completedFuture(Optional.empty());
        long now = System.currentTimeMillis() / 1000;
        if (saved.get().expiresAtEpochSeconds() - REFRESH_EARLY_SECONDS > now) {
            return CompletableFuture.completedFuture(Optional.of(saved.get().accessToken()));
        }
        if (refreshing == null || refreshing.isDone()) refreshing = CompletableFuture.supplyAsync(TokenStore::refreshLocked);
        return refreshing;
    }

    /** The refresh now on its way, if any. */
    private static CompletableFuture<Optional<String>> refreshing;

    /** Refreshes under the lock file; another game may have refreshed while we waited for it. */
    private static Optional<String> refreshLocked() {
        try {
            Files.createDirectories(folder());
            try (FileChannel channel = FileChannel.open(folder().resolve("link.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignored = channel.lock()) {
                Optional<Tokens> saved = load();
                if (saved.isEmpty()) return Optional.empty();
                long now = System.currentTimeMillis() / 1000;
                if (saved.get().expiresAtEpochSeconds() - REFRESH_EARLY_SECONDS > now) {
                    return Optional.of(saved.get().accessToken());
                }
                if (saved.get().refreshToken() == null) {
                    clear();
                    return Optional.empty();
                }
                MinetectureApi.TokenAnswer answer = MinetectureApi.refresh(saved.get().refreshToken()).join();
                if (answer.tokens() == null) {
                    // invalid_grant: revoked or run out. Anything else may pass, so keep the link.
                    if (!"invalid_grant".equals(answer.error())) {
                        throw new MinetectureApi.ApiException("The website had a problem. Try again in a minute.");
                    }
                    clear();
                    return Optional.empty();
                }
                Tokens next = answer.tokens().refreshToken() != null ? answer.tokens()
                        : new Tokens(answer.tokens().accessToken(), saved.get().refreshToken(),
                        answer.tokens().expiresAtEpochSeconds());
                save(next);
                return Optional.of(next.accessToken());
            }
        } catch (IOException | RuntimeException e) {
            // Offline, or the site is down: keep the link and try again next time.
            MinetectureLink.LOGGER.warn("Couldn't refresh the Minetecture link: {}", e.getMessage());
            if (e instanceof MinetectureApi.ApiException api) throw api;
            throw new MinetectureApi.ApiException("Couldn't reach Minetecture. Check your connection and try again.");
        }
    }

    private static void ownerOnly(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException e) {
            // Windows: the file is already inside the player's own AppData folder.
        }
    }
}
