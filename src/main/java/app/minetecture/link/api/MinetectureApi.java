package app.minetecture.link.api;

import app.minetecture.link.MinetectureLink;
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
    public static final String SCOPES = "mod:read mod:upload mod:pins offline_access";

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
            if (answer.status() == 401) throw new SignedOutException();
            if (answer.status() != 200) throw new ApiException(answer.errorText());
            return new Me(plain(answer.json().get("name").getAsString()));
        });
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
    public static CompletableFuture<java.util.Optional<byte[]>> preview(String accessToken, String buildId) {
        String path = "/api/mod/builds/" + URLEncoder.encode(buildId, StandardCharsets.UTF_8) + "/preview";
        return HTTP.sendAsync(authorizedGet(accessToken, path), HttpResponse.BodyHandlers.ofInputStream())
                .thenApply(response -> {
                    try (InputStream in = response.body()) {
                        int status = response.statusCode();
                        if (status == 401) throw new SignedOutException();
                        if (status != 200) return java.util.Optional.<byte[]>empty();
                        byte[] bytes = in.readNBytes(MAX_PREVIEW_BYTES + 1);
                        if (bytes.length > MAX_PREVIEW_BYTES || bytes.length < 8 || bytes[1] != 'P' || bytes[2] != 'N') {
                            return java.util.Optional.<byte[]>empty(); // Too large, or not a PNG.
                        }
                        return java.util.Optional.of(bytes);
                    } catch (IOException e) {
                        throw new ApiException("Couldn't read the build's picture.");
                    }
                });
    }

    /** The player's own builds, newest first. */
    public static CompletableFuture<List<BuildSummary>> builds(String accessToken) {
        return send(authorizedGet(accessToken, "/api/mod/builds")).thenApply(answer -> {
            if (answer.status() == 401) throw new SignedOutException();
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
                            build.get("byteSize").getAsLong()));
                }
                return builds;
            } catch (RuntimeException e) {
                if (e instanceof ApiException api) throw api;
                throw new ApiException("The website sent a build list the mod can't read.");
            }
        });
    }

    /**
     * Saves a build's .litematic file to {@code target}. When {@code knownVersion}
     * is still the build's current version the site sends nothing and the file
     * on disk is kept. Answers the version that is now on disk.
     */
    public static CompletableFuture<String> downloadBuild(String accessToken, String buildId,
                                                          String knownVersion, Path target) {
        String path = "/api/mod/builds/" + URLEncoder.encode(buildId, StandardCharsets.UTF_8) + "/file"
                + (knownVersion == null ? "" : "?known=" + URLEncoder.encode(knownVersion, StandardCharsets.UTF_8));
        return HTTP.sendAsync(authorizedGet(accessToken, path), HttpResponse.BodyHandlers.ofInputStream())
                .thenApply(response -> {
                    try (InputStream in = response.body()) {
                        int status = response.statusCode();
                        if (status == 204 && knownVersion != null) return knownVersion;
                        if (status == 401) throw new SignedOutException();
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
                            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                        } finally {
                            Files.deleteIfExists(partial);
                        }
                        return response.headers().firstValue("X-Version-Id").orElse("");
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
                    .header("X-File-Name", URLEncoder.encode(fileName, StandardCharsets.UTF_8))
                    .POST(HttpRequest.BodyPublishers.ofFile(file))
                    .build();
        } catch (IOException e) {
            return CompletableFuture.failedFuture(new ApiException("Couldn't read the saved area."));
        }
        return send(request).thenApply(answer -> {
            if (answer.status() == 401) throw new SignedOutException();
            if (answer.status() == 403) throw new ApiException("Link your account again to allow uploads.");
            if (answer.status() != 201) throw new ApiException(answer.errorText());
            return answer.json().getAsJsonObject("build").get("id").getAsString();
        });
    }

    private static HttpRequest authorizedGet(String accessToken, String path) {
        return HttpRequest.newBuilder(URI.create(site() + path))
                .timeout(Duration.ofSeconds(30))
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
                if (json.has(key) && json.get(key).isJsonPrimitive()) return json.get(key).getAsString();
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

    /** A build in the player's list. */
    public record BuildSummary(String id, String name, String versionId, int versionNumber,
                               int sizeX, int sizeY, int sizeZ, long byteSize) {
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

    /** The token isn't accepted any more: the player has to link again. */
    public static final class SignedOutException extends ApiException {
        public SignedOutException() {
            super("Signed out. Link your account again.");
        }
    }
}
