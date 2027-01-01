package app.minetecture.link.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * A stand-in for the website's mod API, on 127.0.0.1 only, run inside the test game.
 * It answers with what the test put in it, keeps every saved file in memory, and logs
 * every request, so a test can check what the mod sent and when. No real account,
 * no tokens other than the test's dummy one, nothing leaves this computer.
 */
final class StandInSite implements AutoCloseable {

    /** One build on the stand-in account. Its file is what {@code /copy} sends. */
    static final class Build {
        final String id;
        String name;
        int versionNumber = 1;
        int copyRev;
        String markersRev;
        byte[] file;
        int sizeX, sizeY, sizeZ;

        Build(String id, String name, byte[] file, int sizeX, int sizeY, int sizeZ) {
            this.id = id;
            this.name = name;
            this.file = file;
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
        }

        String versionId() {
            return "v" + versionNumber;
        }
    }

    /** A request as the site saw it. {@code body} is kept for uploads and saves. */
    record Request(long at, String method, String path, int status, String baseVersion, String baseCopyRev, byte[] body) {
    }

    private final HttpServer server;
    private final Map<String, Build> builds = new LinkedHashMap<>();
    /** Builds an agent works on, as the activity answer lists them: id to "working" or "needs_you". */
    private final Map<String, String> activity = new LinkedHashMap<>();
    /** Markers JSON (the "markers" array) per build. */
    private final Map<String, JsonArray> markers = new LinkedHashMap<>();
    private final List<Request> log = new ArrayList<>();
    private int uploads;

    StandInSite() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "stand-in site");
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/", this::handle);
        server.start();
    }

    /** The site's address, for the {@code minetecture.site} property. */
    String address() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    // ----------------------------------------------------------------- what the test sets

    synchronized Build put(String id, String name, byte[] file, int sizeX, int sizeY, int sizeZ) {
        Build b = new Build(id, name, file, sizeX, sizeY, sizeZ);
        builds.put(id, b);
        return b;
    }

    synchronized Build build(String id) {
        return builds.get(id);
    }

    synchronized void removeAll() {
        builds.clear();
        activity.clear();
        markers.clear();
    }

    /** Lists a build as worked on ("working"), waiting ("needs_you"), or not at all (null). */
    synchronized void activity(String id, String state) {
        if (state == null) activity.remove(id);
        else activity.put(id, state);
    }

    synchronized void markers(String id, String rev, JsonArray list) {
        Build b = builds.get(id);
        if (b != null) b.markersRev = rev;
        markers.put(id, list);
    }

    synchronized void clearLog() {
        log.clear();
    }

    synchronized List<Request> log() {
        return new ArrayList<>(log);
    }

    synchronized List<Request> requests(String pathPart) {
        return log.stream().filter(r -> r.path().contains(pathPart)).toList();
    }

    // ----------------------------------------------------------------- answering

    private void handle(HttpExchange ex) throws IOException {
        try (ex) {
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getRawPath();
            String query = ex.getRequestURI().getRawQuery();
            byte[] body = method.equals("POST") ? readAll(ex.getRequestBody()) : null;
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            int status;
            synchronized (this) {
                if (auth == null || !auth.equals("Bearer " + MinetectureGameTest.DUMMY_TOKEN)) {
                    status = answer(ex, 401, json("error", "unauthorized"));
                } else {
                    status = route(ex, method, path, query, body);
                }
                log.add(new Request(System.currentTimeMillis(), method, path + (query == null ? "" : "?" + query), status,
                        ex.getRequestHeaders().getFirst("X-Base-Version"), ex.getRequestHeaders().getFirst("X-Base-Copy-Rev"), body));
            }
        }
    }

    private int route(HttpExchange ex, String method, String path, String query, byte[] body) throws IOException {
        String[] parts = path.split("/");
        if (path.equals("/api/mod/me")) return answer(ex, 200, json("name", "Test player"));
        if (path.equals("/api/mod/builds") && method.equals("GET")) {
            JsonArray list = new JsonArray();
            for (Build b : builds.values()) list.add(summary(b, true));
            JsonObject o = new JsonObject();
            o.add("builds", list);
            return answer(ex, 200, o.toString());
        }
        if (path.equals("/api/mod/builds") && method.equals("POST")) {
            String name = URLDecoder.decode(String.valueOf(ex.getRequestHeaders().getFirst("X-File-Name")), StandardCharsets.UTF_8);
            String id = "up" + (++uploads);
            builds.put(id, new Build(id, name, body, 1, 1, 1));
            JsonObject build = new JsonObject();
            build.addProperty("id", id);
            build.addProperty("name", name);
            JsonObject o = new JsonObject();
            o.add("build", build);
            return answer(ex, 201, o.toString());
        }
        if (path.equals("/api/mod/activity")) {
            JsonArray list = new JsonArray();
            for (var e : activity.entrySet()) {
                Build b = builds.get(e.getKey());
                if (b == null) continue;
                JsonObject a = summary(b, false);
                a.addProperty("state", e.getValue());
                list.add(a);
            }
            JsonObject o = new JsonObject();
            o.add("builds", list);
            return answer(ex, 200, o.toString());
        }
        if (parts.length == 6 && path.startsWith("/api/mod/builds/")) {
            Build b = builds.get(URLDecoder.decode(parts[4], StandardCharsets.UTF_8));
            if (b == null) return answer(ex, 404, json("error", "not_found"));
            switch (parts[5]) {
                case "copy" -> {
                    String known = query != null && query.startsWith("known=")
                            ? URLDecoder.decode(query.substring(6), StandardCharsets.UTF_8) : null;
                    String now = b.versionId() + ":" + b.copyRev;
                    if (now.equals(known)) return answer(ex, 204, "");
                    ex.getResponseHeaders().add("X-Version-Id", b.versionId());
                    ex.getResponseHeaders().add("X-Copy-Rev", String.valueOf(b.copyRev));
                    return answer(ex, 200, b.file, "application/octet-stream");
                }
                case "markers" -> {
                    JsonObject o = new JsonObject();
                    o.addProperty("markersRev", b.markersRev == null ? "0" : b.markersRev);
                    o.add("markers", markers.getOrDefault(b.id, new JsonArray()));
                    return answer(ex, 200, o.toString());
                }
                case "versions" -> {
                    if (!method.equals("POST")) return answer(ex, 405, json("error", "method"));
                    b.versionNumber++;
                    b.copyRev = 0;
                    b.file = body;
                    JsonObject build = new JsonObject();
                    build.addProperty("id", b.id);
                    build.addProperty("versionNumber", b.versionNumber);
                    JsonObject o = new JsonObject();
                    o.add("build", build);
                    return answer(ex, 201, o.toString());
                }
                case "preview" -> {
                    return answer(ex, 404, json("error", "not_found"));
                }
                default -> {
                    return answer(ex, 404, json("error", "not_found"));
                }
            }
        }
        return answer(ex, 404, json("error", "not_found"));
    }

    private static JsonObject summary(Build b, boolean full) {
        JsonObject o = new JsonObject();
        o.addProperty("id", b.id);
        o.addProperty("name", b.name);
        o.addProperty("versionId", b.versionId());
        o.addProperty("copyRev", b.copyRev);
        if (b.markersRev != null) o.addProperty("markersRev", b.markersRev);
        if (full) {
            o.addProperty("versionNumber", b.versionNumber);
            JsonArray size = new JsonArray();
            size.add(b.sizeX);
            size.add(b.sizeY);
            size.add(b.sizeZ);
            o.add("size", size);
            o.addProperty("byteSize", b.file == null ? 0 : b.file.length);
        }
        return o;
    }

    private static String json(String key, String value) {
        JsonObject o = new JsonObject();
        o.addProperty(key, value);
        return o.toString();
    }

    private static int answer(HttpExchange ex, int status, String body) throws IOException {
        return answer(ex, status, body.getBytes(StandardCharsets.UTF_8), "application/json");
    }

    private static int answer(HttpExchange ex, int status, byte[] body, String type) throws IOException {
        ex.getResponseHeaders().add("Content-Type", type);
        if (status == 204) {
            ex.sendResponseHeaders(204, -1);
            return status;
        }
        ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
        return status;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        return in.readAllBytes();
    }
}
