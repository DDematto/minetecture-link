package app.minetecture.link.client.pins;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.auth.TokenStore;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.LitematicaReader;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Remembers the pinned build for each world and dimension, so it comes back after
 * a restart. Saved on this computer in {@code pins.json}, next to the account link.
 *
 * <p>A world is a singleplayer save's folder name, or a server's address, plus the
 * dimension. Leaving a world hides its pin; coming back shows it again.
 */
public final class PinStore {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_FILE_BYTES = 1024 * 1024;

    /** One saved pin. {@code file} is the .litematic on this computer. */
    private record Pin(String file, String name, int x, int y, int z) {
    }

    private static ClientLevel lastLevel;
    private static ShownBuild lastShown;
    private static String lastKey;

    private PinStore() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(PinStore::tick);
    }

    /** Call right after {@link ShownBuilds#show}, with the file the build was read from. */
    public static void pinned(Path file, ShownBuild shown) {
        Minecraft client = Minecraft.getInstance();
        String key = keyOf(client);
        if (key == null) return;
        lastShown = shown;
        Map<String, Pin> pins = load();
        pins.put(key, new Pin(file.toAbsolutePath().toString(), shown.schematic().name(),
                shown.pinX(), shown.pinY(), shown.pinZ()));
        save(pins);
    }

    /** Call after {@link ShownBuilds#moveTo}: saves the new corner for this world. */
    public static void moved(ShownBuild shown) {
        Minecraft client = Minecraft.getInstance();
        String key = keyOf(client);
        if (key == null) return;
        lastShown = shown;
        Map<String, Pin> pins = load();
        Pin pin = pins.get(key);
        if (pin == null) return;
        pins.put(key, new Pin(pin.file(), pin.name(), shown.pinX(), shown.pinY(), shown.pinZ()));
        save(pins);
    }

    private static void tick(Minecraft client) {
        if (client.level != lastLevel) {
            // A new world or dimension: the old pin doesn't belong here.
            lastLevel = client.level;
            ShownBuilds.clear();
            if (app.minetecture.link.client.select.Selection.active()) {
                app.minetecture.link.client.select.Selection.stop(); // Corners belong to the old world.
            }
            lastShown = null;
            lastKey = keyOf(client);
            if (lastKey != null) restore(client, lastKey);
            return;
        }
        // Unpinned (from the menu or /mt unpin): forget this world's pin.
        ShownBuild now = ShownBuilds.current().orElse(null);
        if (lastShown != null && now == null && lastKey != null) {
            Map<String, Pin> pins = load();
            if (pins.remove(lastKey) != null) save(pins);
        }
        lastShown = now;
    }

    private static void restore(Minecraft client, String key) {
        Pin pin = load().get(key);
        if (pin == null) return;
        ClientLevel level = client.level;
        CompletableFuture.supplyAsync(() -> {
            Path file;
            try {
                file = Path.of(pin.file());
            } catch (RuntimeException e) {
                return null; // Not a path on this computer.
            }
            if (!Files.isRegularFile(file)) return null; // Deleted since.
            try {
                return LitematicaReader.read(file);
            } catch (IOException | RuntimeException e) {
                MinetectureLink.LOGGER.warn("Couldn't read the saved pin {}", file, e);
                return null;
            }
        }).thenAccept(schematic -> client.execute(() -> {
            if (schematic == null) {
                // The file is gone or broken: stop trying it on every join.
                Map<String, Pin> pins = load();
                if (pins.remove(key) != null) save(pins);
                return;
            }
            if (client.level != level || ShownBuilds.current().isPresent()) return;
            ShownBuild shown = new ShownBuild(schematic, pin.x(), pin.y(), pin.z());
            ShownBuilds.show(shown);
            lastShown = shown;
        }));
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

    private static Map<String, Pin> load() {
        Path file = file();
        if (!Files.isRegularFile(file)) return new HashMap<>();
        try {
            if (Files.size(file) > MAX_FILE_BYTES) throw new IOException("larger than 1 MB");
            Map<String, Pin> pins = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8),
                    new TypeToken<Map<String, Pin>>() { }.getType());
            Map<String, Pin> valid = new HashMap<>();
            if (pins != null) {
                pins.forEach((key, pin) -> {
                    if (key != null && pin != null && pin.file() != null && !pin.file().isEmpty()) valid.put(key, pin);
                });
            }
            return valid;
        } catch (IOException | RuntimeException e) {
            // Keep the broken file: the next save would otherwise lose every world's pin.
            MinetectureLink.LOGGER.warn("Couldn't read {}; kept it as pins.json.bak", file, e);
            try {
                Files.copy(file, file.resolveSibling("pins.json.bak"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // Nothing more to do.
            }
            return new HashMap<>();
        }
    }

    private static void save(Map<String, Pin> pins) {
        try {
            Files.createDirectories(file().getParent());
            Files.writeString(file(), GSON.toJson(pins), StandardCharsets.UTF_8);
        } catch (IOException e) {
            MinetectureLink.LOGGER.warn("Couldn't save pins");
        }
    }
}
