package app.minetecture.link.client.screen;

import app.minetecture.link.auth.TokenStore;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Which version of each build is saved on this computer, so a build is only
 * downloaded again when it changed on the site. One small file next to the
 * downloads: {@code builds/versions.properties}.
 */
final class BuildCache {

    private BuildCache() {
    }

    private static Path file() {
        return TokenStore.folder().resolve("builds").resolve("versions.properties");
    }

    static synchronized String versionOf(String buildId) {
        return load().getProperty(buildId);
    }

    static synchronized void remember(String buildId, String versionId) {
        if (versionId == null || versionId.isEmpty()) return;
        Properties versions = load();
        versions.setProperty(buildId, versionId);
        try {
            Files.createDirectories(file().getParent());
            try (OutputStream out = Files.newOutputStream(file())) {
                versions.store(out, "Minetecture build versions on this computer");
            }
        } catch (IOException e) {
            // Only costs a download next time.
        }
    }

    static synchronized void forget(String buildId) {
        Properties versions = load();
        if (versions.remove(buildId) == null) return;
        try (OutputStream out = Files.newOutputStream(file())) {
            versions.store(out, "Minetecture build versions on this computer");
        } catch (IOException e) {
            // Only costs a download next time.
        }
    }

    private static Properties load() {
        Properties versions = new Properties();
        if (Files.isRegularFile(file())) {
            try (InputStream in = Files.newInputStream(file())) {
                versions.load(in);
            } catch (IOException e) {
                // Start fresh.
            }
        }
        return versions;
    }
}
