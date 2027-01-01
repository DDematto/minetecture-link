package app.minetecture.link.client.pins;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.auth.TokenStore;
import app.minetecture.link.client.screen.ActivityWatch;
import app.minetecture.link.client.select.Selection;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.LitematicaReader;
import app.minetecture.link.schematic.Turned;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Remembers the builds placed in each world and dimension, so they come back after
 * a restart. Saved on this computer in {@code pins.json}, next to the account link.
 *
 * <p>A world is a singleplayer save's folder name, or a server's address, plus the
 * dimension. Leaving a world hides its builds; coming back shows them again.
 */
public final class PinStore {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_FILE_BYTES = 1024 * 1024;

    /** One saved build, turned to the right {@code turns} quarter turns. {@code file} is the .litematic on this computer; {@code site} its id on the website. */
    private record Pin(String file, String site, String name, int x, int y, int z, int turns, boolean on) {
    }

    private static ClientLevel lastLevel;
    private static String lastKey;
    private static int savedVersion = -1;
    /** The world whose builds are being read back, so an empty list isn't saved over them, or null. */
    private static ClientLevel restoring;
    /**
     * This world's saved builds that couldn't be read now, for example because a file
     * was moved away for a moment. Kept in pins.json, so their place isn't lost.
     */
    private static List<Pin> unread = List.of();

    private PinStore() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(PinStore::tick);
    }

    /** Places a build read from a file, where the player chose, and remembers it for this world. */
    public static String place(Path file, String siteId, ShownBuild shown) {
        return ShownBuilds.place(shown, file.toAbsolutePath().toString(), siteId);
    }

    /** A newer version of a placed site build, swapped in with the same id and settings. */
    public static String update(Path file, String siteId, Turned turned, int x, int y, int z) {
        return ShownBuilds.update(turned, x, y, z, file.toAbsolutePath().toString(), siteId);
    }

    private static void tick(Minecraft client) {
        if (client.level != lastLevel) {
            // A new world or dimension: save what changed, then the old builds don't belong here.
            flush();
            lastLevel = client.level;
            restoring = null; // A read still on its way for the old world is dropped when it ends.
            unread = List.of();
            ShownBuilds.clear();
            if (Selection.active()) {
                Selection.stop(); // Corners belong to the old world.
            }
            lastKey = keyOf(client);
            savedVersion = ShownBuilds.version();
            if (lastKey != null) restore(client, lastKey);
            return;
        }
        // Anything placed, moved, shown, hidden or removed: save this world's list once
        // it has been still for a second, so moving a build block by block writes once.
        if (lastKey != null && restoring == null && ShownBuilds.version() != savedVersion) {
            if (ShownBuilds.version() != seenVersion) {
                seenVersion = ShownBuilds.version();
                quietTicks = 0;
            } else if (++quietTicks >= 20) {
                saveNow();
            }
        }
    }

    private static int seenVersion = -1, quietTicks;

    /** Saves a change still waiting for its quiet second, for example when the game closes. */
    public static void flush() {
        if (lastKey != null && restoring == null && ShownBuilds.version() != savedVersion) saveNow();
    }

    private static void saveNow() {
        savedVersion = ShownBuilds.version();
        List<Pin> list = new ArrayList<>();
        for (ShownBuilds.Placed p : ShownBuilds.placed()) {
            if (p.file() == null) continue; // From a command: nothing to read back.
            list.add(new Pin(p.file(), p.siteId(), p.name(), p.build().pinX(), p.build().pinY(), p.build().pinZ(), p.turns(), p.on()));
        }
        for (Pin pin : unread) {
            boolean placedAgain = list.stream().anyMatch(p -> pin.site() != null ? pin.site().equals(p.site()) : pin.file().equals(p.file()));
            if (!placedAgain && list.size() < ShownBuilds.MAX_PLACED) list.add(pin);
        }
        Map<String, List<Pin>> pins = load();
        if (list.isEmpty()) pins.remove(lastKey);
        else pins.put(lastKey, list);
        save(pins);
    }

    private static void restore(Minecraft client, String key) {
        List<Pin> list = load().get(key);
        if (list == null || list.isEmpty()) return;
        ClientLevel level = client.level;
        restoring = level;
        CompletableFuture.supplyAsync(() -> {
            List<Turned> read = new ArrayList<>();
            for (Pin pin : list) read.add(readPin(pin));
            return read;
        }).whenComplete((read, error) -> client.execute(() -> {
            if (restoring != level) return; // Left that world meanwhile.
            restoring = null;
            if (error != null) {
                MinetectureLink.LOGGER.warn("Couldn't bring back this world's builds", error);
                unread = list;
                return;
            }
            List<Pin> missing = new ArrayList<>();
            // Oldest first, so the newest ends up first again.
            for (int i = list.size() - 1; i >= 0; i--) {
                Pin pin = list.get(i);
                if (read.get(i) == null) {
                    // A local file that was deleted is gone for good; anything else may come back.
                    if (pin.site() != null || exists(pin.file())) missing.add(pin);
                    continue;
                }
                String id = ShownBuilds.place(read.get(i), pin.x(), pin.y(), pin.z(), pin.file(), pin.site());
                if (!pin.on()) ShownBuilds.setOn(id, false);
            }
            unread = missing;
            if (list.stream().anyMatch(p -> p.site() != null)) {
                ActivityWatch.refresh(); // They may have changed on the site since.
            }
        }));
    }

    private static boolean exists(String file) {
        try {
            return Files.exists(Path.of(file));
        } catch (RuntimeException e) {
            return false; // Not a path on this computer.
        }
    }

    private static Turned readPin(Pin pin) {
        Path file;
        try {
            file = Path.of(pin.file());
        } catch (RuntimeException e) {
            return null; // Not a path on this computer.
        }
        if (!Files.isRegularFile(file)) return null;
        try {
            return Turned.of(LitematicaReader.read(file), pin.turns());
        } catch (IOException | RuntimeException e) {
            MinetectureLink.LOGGER.warn("Couldn't read the saved build {}", file, e);
            return null;
        }
    }

    /** sp:folder|minecraft:overworld, or mp:address|minecraft:the_nether. Null outside a world. */
    private static String keyOf(Minecraft client) {
        if (client.level == null) return null;
        String world;
        if (client.getSingleplayerServer() != null) {
            world = "sp:" + client.getSingleplayerServer().getWorldPath(LevelResource.ROOT)
                    .toAbsolutePath().normalize().getFileName();
        } else {
            ServerData server = client.getCurrentServer();
            if (server == null) return null;
            world = "mp:" + server.ip.toLowerCase(Locale.ROOT);
        }
        return world + "|" + client.level.dimension().identifier();
    }

    private static Path file() {
        return TokenStore.folder().resolve("pins.json");
    }

    /** Every world's builds. An older file with one build per world is read too. */
    private static Map<String, List<Pin>> load() {
        Path file = file();
        Map<String, List<Pin>> valid = new HashMap<>();
        if (!Files.isRegularFile(file)) return valid;
        try {
            if (Files.size(file) > MAX_FILE_BYTES) throw new IOException("larger than 1 MB");
            JsonElement root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            if (!root.isJsonObject()) return valid;
            for (Map.Entry<String, JsonElement> world : root.getAsJsonObject().entrySet()) {
                List<Pin> list = new ArrayList<>();
                JsonElement value = world.getValue();
                if (value.isJsonObject()) {
                    addPin(list, value.getAsJsonObject()); // The old format: one build.
                } else if (value.isJsonArray()) {
                    for (JsonElement e : value.getAsJsonArray()) {
                        if (e.isJsonObject() && list.size() < ShownBuilds.MAX_PLACED) addPin(list, e.getAsJsonObject());
                    }
                }
                if (!list.isEmpty()) valid.put(world.getKey(), list);
            }
            return valid;
        } catch (IOException | RuntimeException e) {
            // Keep the broken file: the next save would otherwise lose every world's builds.
            MinetectureLink.LOGGER.warn("Couldn't read {}; kept it as pins.json.bak", file, e);
            try {
                Files.copy(file, file.resolveSibling("pins.json.bak"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // Nothing more to do.
            }
            return new HashMap<>();
        }
    }

    private static void addPin(List<Pin> list, JsonObject o) {
        Pin pin = GSON.fromJson(o, Pin.class);
        if (pin == null || pin.file() == null || pin.file().isEmpty()) return;
        boolean on = !o.has("on") || pin.on(); // Old files have no "on": shown.
        list.add(new Pin(pin.file(), pin.site(), pin.name(), pin.x(), pin.y(), pin.z(), pin.turns() & 3, on));
    }

    private static void save(Map<String, List<Pin>> pins) {
        try {
            Files.createDirectories(file().getParent());
            // Written beside the file and then moved over it, so a crash never leaves half a file.
            Path temp = Files.createTempFile(file().getParent(), "pins-", ".tmp");
            try {
                Files.writeString(temp, GSON.toJson(pins), StandardCharsets.UTF_8);
                Files.move(temp, file(), StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            MinetectureLink.LOGGER.warn("Couldn't save pins");
        }
    }
}
