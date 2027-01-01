package app.minetecture.link.client.screen;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.api.MinetectureApi;
import app.minetecture.link.api.MinetectureApi.BuildSummary;
import app.minetecture.link.auth.TokenStore;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.Base64TextureProvider2d;
import net.minecraft.resources.Identifier;

import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Pictures of the player's builds, from the site, for the Your builds list.
 * Each is asked for once per build version, when the player first points at the
 * build, and kept until the game closes or the player unlinks. Game thread only.
 */
final class BuildPreviews {

    /** A picture: its texture, or null while it loads or when the build has none. */
    record Picture(String versionId, Identifier texture, int width, int height, boolean loading) {
    }

    private static final Map<String, Picture> PICTURES = new HashMap<>();
    private static int next;

    private BuildPreviews() {
    }

    /** The build's picture, asking the site for it the first time. */
    static Picture of(BuildSummary build) {
        Picture known = PICTURES.get(build.id());
        if (known != null && known.versionId().equals(build.versionId())) return known;
        if (known != null && known.texture() != null) Minecraft.getInstance().getTextureManager().release(known.texture());
        Picture loading = new Picture(build.versionId(), null, 0, 0, true);
        PICTURES.put(build.id(), loading);
        TokenStore.accessToken()
                .thenCompose(token -> token
                        .map(t -> MinetectureApi.preview(t, build.id()))
                        .orElseGet(() -> CompletableFuture.completedFuture(Optional.empty())))
                .whenComplete((png, error) -> Minecraft.getInstance().execute(() -> {
                    if (PICTURES.get(build.id()) != loading) return; // Asked again since, or unlinked.
                    Picture done = new Picture(build.versionId(), null, 0, 0, false);
                    if (error != null) {
                        MinetectureLink.LOGGER.debug("No picture for {}", build.id(), error);
                        FAILED.add(build.id());
                    } else if (png.isPresent()) {
                        done = upload(build, png.get());
                    }
                    PICTURES.put(build.id(), done);
                }));
        return loading;
    }

    /** Builds whose picture couldn't be fetched, for example offline. */
    private static final Set<String> FAILED = new HashSet<>();

    /** Forgets pictures that failed, so they are asked for again. */
    static void retryFailed() {
        PICTURES.keySet().removeAll(FAILED);
        FAILED.clear();
    }

    private static Picture upload(BuildSummary build, byte[] png) {
        // The size is in the PNG header: bytes 16 to 23 of the IHDR chunk.
        int width = ((png[16] & 0xFF) << 24) | ((png[17] & 0xFF) << 16) | ((png[18] & 0xFF) << 8) | (png[19] & 0xFF);
        int height = ((png[20] & 0xFF) << 24) | ((png[21] & 0xFF) << 16) | ((png[22] & 0xFF) << 8) | (png[23] & 0xFF);
        if (width <= 0 || height <= 0 || width > 4096 || height > 4096) {
            return new Picture(build.versionId(), null, 0, 0, false);
        }
        Identifier texture = Identifier.fromNamespaceAndPath(MinetectureLink.MOD_ID, "build_preview/" + next++);
        try {
            Minecraft.getInstance().getTextureManager().registerProvider(texture,
                    new Base64TextureProvider2d(Base64.getEncoder().encodeToString(png)));
            return new Picture(build.versionId(), texture, width, height, false);
        } catch (RuntimeException e) {
            MinetectureLink.LOGGER.warn("Couldn't show the picture of {}", build.id(), e);
            return new Picture(build.versionId(), null, 0, 0, false);
        }
    }

    /** Frees every picture, for example when the player unlinks. */
    static void clear() {
        for (Picture picture : PICTURES.values()) {
            if (picture.texture() != null) Minecraft.getInstance().getTextureManager().release(picture.texture());
        }
        PICTURES.clear();
    }
}
