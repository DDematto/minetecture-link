package app.minetecture.link.api;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.auth.TokenStore;
import app.minetecture.link.schematic.LitematicaReader;
import app.minetecture.link.schematic.Schematic;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.concurrent.CompletableFuture;

/**
 * Sends every request the mod makes to the Minetecture website.
 *
 * <p>Every method returns a {@link CompletableFuture}, so the game never waits
 * on the network. Rules this class keeps:
 * <ul>
 *   <li>Only HTTPS, only the Minetecture site (plain HTTP only for localhost,
 *       when testing against a local copy of the site).</li>
 *   <li>A response's size is checked before it is read into memory.</li>
 *   <li>Tokens are never logged.</li>
 * </ul>
 */
public final class MinetectureApi {

    /** The mod's OAuth client on the website. It has no secret: anyone can read a mod's code. */
    public static final String CLIENT_ID = "minetecture-link";

    /** What the mod asks to be allowed to do. The website shows this list on /link. */
    public static final String SCOPES = "mod:read mod:upload offline_access";

    /** The site used when nothing else is set. */
    private static final String DEFAULT_SITE = "https://minetecture.app";

    /** Largest JSON answer read. Anything bigger is refused before it fills memory. */
    private static final int MAX_JSON_BYTES = 256 * 1024;

    /** Largest build file downloaded. The reader checks the unpacked size again. */
    private static final long MAX_BUILD_BYTES = 32L * 1024 * 1024;

    private static final String DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code";

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private MinetectureApi() {
    }

    /**
     * The site to talk to: {@code https://minetecture.app}, or the value of the
     * {@code minetecture.site} Java property for testing against staging, for
     * example {@code -Dminetecture.site=https://staging.minetecture.app}.
     */
    public static String site() {
        String set = System.getProperty("minetecture.site", DEFAULT_SITE).trim();
        while (set.endsWith("/")) set = set.substring(0, set.length() - 1);
        URI uri = URI.create(set);
        boolean local = "localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost());
        if (!"https".equals(uri.getScheme()) && !(local && "http".equals(uri.getScheme()))) {
            MinetectureLink.LOGGER.warn("Ignoring minetecture.site {}: it must be https", set);
            return DEFAULT_SITE;
        }
        return set;
    }

    /** The mod API's address, which every token is issued for. */
    public static String resource() {
        return site() + "/api/mod";
    }

    // ----- Sign-in ---------------------------------------------------------

    /** Asks for a new sign-in code (step 1 of the device sign-in). */
    public static CompletableFuture<DeviceCode> requestDeviceCode() {
        return postForm("/api/auth/device/code", Map.of(
                "client_id", CLIENT_ID,
                "scope", SCOPES,
                "resource", resource()))
                .thenApply(answer -> {
                    if (answer.status() != 200) throw new ApiException(answer.errorText());
                    JsonObject json = answer.json();
                    return new DeviceCode(
                            json.get("device_code").getAsString(),
                            json.get("user_code").getAsString(),
                            json.get("verification_uri").getAsString(),
                            json.get("verification_uri_complete").getAsString(),
                            json.has("interval") ? json.get("interval").getAsInt() : 5,
                            json.get("expires_in").getAsInt());
                });
    }

    /** Checks once whether the player has answered on /link yet (step 2, repeated). */
    public static CompletableFuture<TokenAnswer> checkDeviceCode(String deviceCode) {
        return postForm("/api/auth/oauth2/token", Map.of(
                "grant_type", DEVICE_GRANT,
                "device_code", deviceCode,
                "client_id", CLIENT_ID,
                "resource", resource()))
                .thenApply(MinetectureApi::tokenAnswer);
    }

    /** Swaps a refresh token for a new access token. */
    public static CompletableFuture<TokenAnswer> refresh(String refreshToken) {
        return postForm("/api/auth/oauth2/token", Map.of(
                "grant_type", "refresh_token",
                "refresh_token", refreshToken,
                "client_id", CLIENT_ID,
                "resource", resource()))
                .thenApply(MinetectureApi::tokenAnswer);
    }

    /** Tells the site to forget a token, when the player unlinks. */
    public static CompletableFuture<Void> revoke(String token) {
        return postForm("/api/auth/oauth2/revoke", Map.of(
                "token", token,
                "client_id", CLIENT_ID))
                .thenApply(answer -> null);
    }

    // ----- Mod API ---------------------------------------------------------

    /** Who the mod is signed in as. */
    public static CompletableFuture<Me> me(String accessToken) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(site() + "/api/mod/me"))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + accessToken)
                .header("Accept", "application/json")
                .GET()
                .build();
        return send(request).thenApply(answer -> {
            if (answer.status() == 401) throw signedOut(accessToken);
            if (answer.status() != 200) throw new ApiException(answer.errorText());
            return new Me(plain(answer.json().get("name").getAsString()));
        });
    }

    /**
     * The site no longer takes this token, for example because the link was removed
     * in the website's settings. Forgets the link when it is still the saved one,
     * so the menu shows "Link account" instead of an error.
     */
    private static SignedOutException signedOut(String accessToken) {
        TokenStore.forgetIfCurrent(accessToken);
        return new SignedOutException();
    }

    /** Text from the site without Minecraft's § formatting codes, which would scramble or color it. */
    public static String plain(String text) {
        return text.replaceAll("§.?", "");
    }

    /** Largest build picture read. The site's are a few hundred KB. */
    private static final int MAX_PREVIEW_BYTES = 4 * 1024 * 1024;

    /**
     * The site's picture of one of the player's builds, as PNG bytes, or empty
     * when the build has none.
     */
    public static CompletableFuture<Optional<byte[]>> preview(String accessToken, String buildId) {
        String path = "/api/mod/builds/" + URLEncoder.encode(buildId, StandardCharsets.UTF_8) + "/preview";
        return HTTP.sendAsync(authorizedGet(accessToken, path), HttpResponse.BodyHandlers.ofInputStream())
                .thenApply(response -> {
                    try (InputStream in = response.body()) {
                        int status = response.statusCode();
                        if (status == 401) throw signedOut(accessToken);
                        if (status != 200) return Optional.<byte[]>empty();
                        byte[] bytes = in.readNBytes(MAX_PREVIEW_BYTES + 1);
                        if (bytes.length > MAX_PREVIEW_BYTES || bytes.length < 24 || bytes[1] != 'P' || bytes[2] != 'N') {
                            return Optional.<byte[]>empty(); // Too large, or not a PNG.
                        }
                        return Optional.of(bytes);
                    } catch (IOException e) {
                        throw new ApiException("Couldn't read the build's picture.");
                    }
                });
    }

    /** The player's own builds, newest first. */
    public static CompletableFuture<List<BuildSummary>> builds(String accessToken) {
        return send(authorizedGet(accessToken, "/api/mod/builds")).thenApply(answer -> {
            if (answer.status() == 401) throw signedOut(accessToken);
            if (answer.status() != 200) throw new ApiException(answer.errorText());
            try {
                JsonArray list = answer.json().getAsJsonArray("builds");
                List<BuildSummary> builds = new ArrayList<>(list.size());
                for (JsonElement element : list) {
                    JsonObject build = element.getAsJsonObject();
                    JsonArray size = build.getAsJsonArray("size");
                    builds.add(new BuildSummary(
                            build.get("id").getAsString(),
                            plain(build.get("name").getAsString()),
                            build.get("versionId").getAsString(),
                            build.get("versionNumber").getAsInt(),
                            size.get(0).getAsInt(), size.get(1).getAsInt(), size.get(2).getAsInt(),
                            build.get("byteSize").getAsLong(),
                            build.has("copyRev") && !build.get("copyRev").isJsonNull() ? build.get("copyRev").getAsInt() : 0,
                            markersRev(build)));
                }
                return builds;
            } catch (RuntimeException e) {
                if (e instanceof ApiException api) throw api;
                throw new ApiException("The website sent a build list the mod can't read.");
            }
        });
    }

    /**
     * A downloaded build: "versionId:rev", which names exactly what the site had, and
     * the blocks read from it, or null blocks when the site had nothing newer.
     */
    public record Downloaded(String version, Schematic schematic) {
    }

    /**
     * Saves a build to {@code target} as the site has it now, with the runs an agent
     * hasn't saved yet. {@code known} is the version an earlier answer gave; when
     * nothing is newer the site sends nothing and the file on disk is kept.
     *
     * <p>The file on disk is only replaced once the new one has been read, so a bad
     * download never costs the good copy a placed build comes from.
     */
    public static CompletableFuture<Downloaded> downloadBuild(String accessToken, String buildId, String known, Path target) {
        String path = "/api/mod/builds/" + URLEncoder.encode(buildId, StandardCharsets.UTF_8) + "/copy"
                + (known == null ? "" : "?known=" + URLEncoder.encode(known, StandardCharsets.UTF_8));
        // A huge build with unsaved runs is put together on the site first, which takes a while.
        return HTTP.sendAsync(authorizedGet(accessToken, path, 90), HttpResponse.BodyHandlers.ofInputStream())
                .thenApply(response -> {
                    try (InputStream in = response.body()) {
                        int status = response.statusCode();
                        if (status == 204 && known != null) return new Downloaded(known, null);
                        if (status == 401) throw signedOut(accessToken);
                        if (status == 404) throw new ApiException("That build isn't on your account any more.");
                        if (status != 200) throw new ApiException("The website answered " + status + ".");
                        long declared = response.headers().firstValueAsLong("Content-Length").orElse(-1);
                        if (declared > MAX_BUILD_BYTES) throw new ApiException("That build is too large to download.");

                        Files.createDirectories(target.getParent());
                        Path partial = Files.createTempFile(target.getParent(), "download-", ".part");
                        try {
                            long total = 0;
                            byte[] buffer = new byte[64 * 1024];
                            try (var out = Files.newOutputStream(partial)) {
                                for (int read; (read = in.read(buffer)) != -1; ) {
                                    total += read;
                                    if (total > MAX_BUILD_BYTES) {
                                        throw new ApiException("That build is too large to download.");
                                    }
                                    out.write(buffer, 0, read);
                                }
                            }
                            Schematic schematic;
                            try {
                                schematic = LitematicaReader.read(partial);
                            } catch (IOException | RuntimeException e) {
                                throw new ApiException("Couldn't read the build: " + e.getMessage());
                            }
                            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                            return new Downloaded(response.headers().firstValue("X-Version-Id").orElse("") + ":"
                                    + response.headers().firstValue("X-Copy-Rev").orElse("0"), schematic);
                        } finally {
                            Files.deleteIfExists(partial);
                        }
                    } catch (IOException e) {
                        throw new ApiException("Couldn't save the build: " + e.getMessage());
                    }
                });
    }

    /** Uploads a .litematic as a new build on the player's account. Answers the new build's id. */
    public static CompletableFuture<String> uploadBuild(String accessToken, String fileName, Path file) {
        HttpRequest request;
        try {
            if (Files.size(file) > MAX_BUILD_BYTES) {
                return CompletableFuture.failedFuture(new ApiException("That area is too large to upload."));
            }
            request = HttpRequest.newBuilder(URI.create(site() + "/api/mod/builds"))
                    .timeout(Duration.ofSeconds(120))
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/octet-stream")
                    .header("X-File-Name", URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20"))
                    .POST(HttpRequest.BodyPublishers.ofFile(file))
                    .build();
        } catch (IOException e) {
            return CompletableFuture.failedFuture(new ApiException("Couldn't read the saved area."));
        }
        return send(request).thenApply(answer -> {
            if (answer.status() == 401) throw signedOut(accessToken);
            if (answer.status() == 403) throw new ApiException("Link your account again to allow uploads.");
            if (answer.status() != 201) throw new ApiException(answer.errorText());
            return answer.json().getAsJsonObject("build").get("id").getAsString();
        });
    }

    /**
     * Saves a build the player updated from their world as its next version.
     *
     * @param base "versionId:rev", the state the player started from
     * @return the new version's number
     * @throws ChangedException (in the future) when the build changed on the site since
     */
    public static CompletableFuture<Integer> saveVersion(String accessToken, String buildId, String base, Path file) {
        int colon = base.lastIndexOf(':');
        HttpRequest request;
        try {
            if (Files.size(file) > MAX_BUILD_BYTES) {
                return CompletableFuture.failedFuture(new ApiException("That build is too large to upload."));
            }
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(site() + "/api/mod/builds/"
                            + URLEncoder.encode(buildId, StandardCharsets.UTF_8) + "/versions"))
                    .timeout(Duration.ofSeconds(120))
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/octet-stream")
                    .header("X-Base-Version", colon < 0 ? base : base.substring(0, colon))
                    .POST(HttpRequest.BodyPublishers.ofFile(file));
            if (colon >= 0) builder.header("X-Base-Copy-Rev", base.substring(colon + 1));
            request = builder.build();
        } catch (IOException | IllegalArgumentException e) {
            return CompletableFuture.failedFuture(new ApiException("Couldn't read the updated build."));
        }
        return send(request).thenApply(answer -> {
            if (answer.status() == 401) throw signedOut(accessToken);
            if (answer.status() == 403) throw new ApiException("Link your account again to allow uploads.");
            if (answer.status() == 409) throw new ChangedException();
            if (answer.status() != 201) throw new ApiException(answer.errorText());
            return answer.json().getAsJsonObject("build").get("versionNumber").getAsInt();
        });
    }

    /** Most markers read for one build, the same as the site keeps. */
    private static final int MAX_MARKERS = 200;
    /** Most points in a marker's path or outline, the same as the site's. */
    private static final int MAX_POINTS = 64;
    /** Furthest a marker may sit from the build's corner. */
    private static final int MAX_COORD = 1_000_000;

    /** The markers on one of the player's builds. */
    public static CompletableFuture<Markers> markers(String accessToken, String buildId) {
        String path = "/api/mod/builds/" + URLEncoder.encode(buildId, StandardCharsets.UTF_8) + "/markers";
        return send(authorizedGet(accessToken, path)).thenApply(answer -> {
            if (answer.status() == 401) throw signedOut(accessToken);
            if (answer.status() != 200) throw new ApiException(answer.errorText());
            try {
                JsonArray list = answer.json().getAsJsonArray("markers");
                List<Marker> out = new ArrayList<>();
                for (int i = 0; i < Math.min(list.size(), MAX_MARKERS); i++) out.add(marker(list.get(i).getAsJsonObject()));
                return new Markers(markersRev(answer.json()), out);
            } catch (RuntimeException e) {
                throw new ApiException("The website sent markers the mod can't read.");
            }
        });
    }

    private static Marker marker(JsonObject json) {
        String name = plain(json.get("name").getAsString()).replaceAll("\\p{Cntrl}", " ");
        if (name.length() > 60) name = name.substring(0, 60);
        int[] box = null;
        if (json.has("box") && json.get("box").isJsonArray()) {
            box = new int[6];
            for (int i = 0; i < 6; i++) box[i] = coord(json.getAsJsonArray("box").get(i));
        }
        if (!json.has("shape") || !json.get("shape").isJsonObject()) return new Marker(name, box, 0, List.of());
        JsonObject shape = json.getAsJsonObject("shape");
        JsonArray points = shape.getAsJsonArray("points");
        List<int[]> read = new ArrayList<>();
        for (int i = 0; i < Math.min(points.size(), MAX_POINTS); i++) {
            JsonArray p = points.get(i).getAsJsonArray();
            read.add(new int[] {coord(p.get(0)), coord(p.get(1))});
        }
        int width = "path".equals(shape.get("kind").getAsString())
                ? Math.max(1, Math.min(64, shape.get("width").getAsInt())) : 0;
        return new Marker(name, box, width, read);
    }

    private static int coord(JsonElement element) {
        return Math.max(-MAX_COORD, Math.min(MAX_COORD, element.getAsInt()));
    }

    /** The site's markersRev, or null from a site that doesn't send one. */
    private static String markersRev(JsonObject json) {
        return json.has("markersRev") && !json.get("markersRev").isJsonNull() ? json.get("markersRev").getAsString() : null;
    }

    private static HttpRequest authorizedGet(String accessToken, String path) {
        return authorizedGet(accessToken, path, 30);
    }

    private static HttpRequest authorizedGet(String accessToken, String path, int seconds) {
        return HttpRequest.newBuilder(URI.create(site() + path))
                .timeout(Duration.ofSeconds(seconds))
                .header("Authorization", "Bearer " + accessToken)
                .header("Accept", "application/json, application/octet-stream")
                .GET()
                .build();
    }

    // ----- Plumbing --------------------------------------------------------

    private static TokenAnswer tokenAnswer(Answer answer) {
        JsonObject json = answer.jsonOrEmpty();
        if (answer.status() == 200) {
            long now = System.currentTimeMillis() / 1000;
            return TokenAnswer.ok(new Tokens(
                    json.get("access_token").getAsString(),
                    json.has("refresh_token") ? json.get("refresh_token").getAsString() : null,
                    now + json.get("expires_in").getAsLong()));
        }
        String error = json.has("error") ? json.get("error").getAsString() : "";
        return TokenAnswer.error(error, answer.errorText());
    }

    private static CompletableFuture<Answer> postForm(String path, Map<String, String> fields) {
        StringJoiner body = new StringJoiner("&");
        fields.forEach((key, value) -> body.add(
                URLEncoder.encode(key, StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(value, StandardCharsets.UTF_8)));
        HttpRequest request = HttpRequest.newBuilder(URI.create(site() + path))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        return send(request);
    }

    private static CompletableFuture<Answer> send(HttpRequest request) {
        return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                .thenApply(response -> {
                    try (InputStream in = response.body()) {
                        byte[] bytes = in.readNBytes(MAX_JSON_BYTES + 1);
                        if (bytes.length > MAX_JSON_BYTES) {
                            throw new ApiException("The website's answer was too large.");
                        }
                        return new Answer(response.statusCode(), new String(bytes, StandardCharsets.UTF_8));
                    } catch (IOException e) {
                        throw new ApiException("Couldn't read the website's answer.");
                    }
                });
    }

    /** A status code and the text that came with it. */
    private record Answer(int status, String body) {
        JsonObject json() {
            try {
                return JsonParser.parseString(body).getAsJsonObject();
            } catch (JsonParseException | IllegalStateException e) {
                throw new ApiException("The website sent something the mod can't read.");
            }
        }

        JsonObject jsonOrEmpty() {
            try {
                return JsonParser.parseString(body).getAsJsonObject();
            } catch (JsonParseException | IllegalStateException e) {
                return new JsonObject();
            }
        }

        /** The site's own message when it sent one, otherwise the status code. */
        String errorText() {
            JsonObject json = jsonOrEmpty();
            for (String key : new String[] {"error_description", "error", "message"}) {
                if (json.has(key) && json.get(key).isJsonPrimitive()) return plain(json.get(key).getAsString());
            }
            return "The website answered " + status + ".";
        }
    }

    /** The code the player types on /link, and how long the mod may wait for it. */
    public record DeviceCode(String deviceCode, String userCode, String verificationUri,
                             String verificationUriComplete, int intervalSeconds, int expiresInSeconds) {
        /** The code as the player reads it: ABCD-2345. */
        public String shownCode() {
            return userCode.length() == 8 ? userCode.substring(0, 4) + "-" + userCode.substring(4) : userCode;
        }
    }

    /** An access token, the refresh token that renews it, and when the access token runs out. */
    public record Tokens(String accessToken, String refreshToken, long expiresAtEpochSeconds) {
        @Override
        public String toString() {
            return "Tokens[hidden]";
        }
    }

    /** What the token endpoint said: tokens, or an OAuth error code such as authorization_pending. */
    public record TokenAnswer(Tokens tokens, String error, String message) {
        static TokenAnswer ok(Tokens tokens) {
            return new TokenAnswer(tokens, null, null);
        }

        static TokenAnswer error(String error, String message) {
            return new TokenAnswer(null, error, message);
        }
    }

    /**
     * A build in the player's list. {@code copyRev} goes up with every run an agent keeps or
     * undoes, and {@code markersRev} changes with the build's markers: "0" when it has none.
     */
    public record BuildSummary(String id, String name, String versionId, int versionNumber,
                               int sizeX, int sizeY, int sizeZ, long byteSize, int copyRev, String markersRev) {
    }

    /** A build an agent is working on, or that waits on the player. */
    public record Activity(String id, String name, boolean needsYou, String versionId, int copyRev,
                           String markersRev) {
    }

    /**
     * The builds an agent is busy with right now, or that wait on the player.
     * See ActivityWatch for when it is asked.
     */
    public static CompletableFuture<List<Activity>> activity(String accessToken) {
        return send(authorizedGet(accessToken, "/api/mod/activity")).thenApply(answer -> {
            if (answer.status() == 401) throw signedOut(accessToken);
            if (answer.status() != 200) throw new ApiException(answer.errorText());
            try {
                JsonArray list = answer.json().getAsJsonArray("builds");
                List<Activity> out = new ArrayList<>();
                for (int i = 0; i < Math.min(list.size(), 50); i++) {
                    JsonObject b = list.get(i).getAsJsonObject();
                    out.add(new Activity(b.get("id").getAsString(), plain(b.get("name").getAsString()),
                            "needs_you".equals(b.get("state").getAsString()),
                            b.has("versionId") && !b.get("versionId").isJsonNull() ? b.get("versionId").getAsString() : "",
                            b.has("copyRev") && !b.get("copyRev").isJsonNull() ? b.get("copyRev").getAsInt() : 0,
                            markersRev(b)));
                }
                return out;
            } catch (RuntimeException e) {
                throw new ApiException("The website sent activity the mod can't read.");
            }
        });
    }

    /**
     * A named place on a build, made on the website.
     *
     * @param box    {x0, y0, z0, x1, y1, z1}, both corners included, counted from the
     *               build's corner like its regions, or null when it is about the whole build
     * @param width  how wide its path is, or 0 when it is an outline or a plain box
     * @param points a path's or outline's {x, z} points, empty for a plain box
     */
    public record Marker(String name, int[] box, int width, List<int[]> points) {
    }

    /** A build's markers and the value that names this state of them. */
    public record Markers(String rev, List<Marker> list) {
    }

    /** The signed-in player. */
    public record Me(String name) {
    }

    /** A request that failed, with a message fit to show the player. */
    public static class ApiException extends RuntimeException {
        public ApiException(String message) {
            super(message);
        }
    }

    /** The build changed on the site since the player got it, so nothing was saved. */
    public static final class ChangedException extends ApiException {
        public ChangedException() {
            super("The build changed on the website.");
        }
    }

    /** The token isn't accepted any more: the player has to link again. */
    public static final class SignedOutException extends ApiException {
        public SignedOutException() {
            super("Signed out. Link your account again.");
        }
    }
}
