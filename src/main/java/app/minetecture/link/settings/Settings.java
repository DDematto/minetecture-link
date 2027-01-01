package app.minetecture.link.settings;

import app.minetecture.link.MinetectureLink;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * The player's settings, saved as {@code config/minetecture-link.json}.
 *
 * <p>Only touch this from the game's main thread.
 */
public final class Settings {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** What is saved. New fields keep their default when an older file lacks them. */
    private static final class Values {
        boolean easyPlace = false;
        boolean ghostInfo = true;
        boolean easyPlaceUnsafe = false;
        boolean pasteClears = true;
        boolean showMarkers = true;
        double ghostOpacity = 0.5;
    }

    private static Values values;

    private Settings() {
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("minetecture-link.json");
    }

    private static Values values() {
        if (values == null) {
            values = new Values();
            Path file = file();
            if (Files.isRegularFile(file)) {
                try {
                    if (Files.size(file) >= 64 * 1024) throw new IOException("larger than 64 KB");
                    Values read = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), Values.class);
                    if (read != null) values = read;
                } catch (IOException | JsonParseException e) {
                    // Keep the player's file: the next save would otherwise overwrite it.
                    MinetectureLink.LOGGER.warn("Couldn't read {}, using defaults. Kept it as {}.bak", file,
                            file.getFileName(), e);
                    try {
                        Files.copy(file, file.resolveSibling(file.getFileName() + ".bak"),
                                StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException ignored) {
                        // Nothing more to do.
                    }
                }
            }
        }
        return values;
    }

    private static void save() {
        try {
            Files.createDirectories(file().getParent());
            Files.writeString(file(), GSON.toJson(values()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            MinetectureLink.LOGGER.warn("Couldn't save {}", file());
        }
    }

    /** Hold right click to place the pinned build's blocks where their ghosts are. */
    public static boolean easyPlace() {
        return values().easyPlace;
    }

    /**
     * Whether easy place may also put blocks in mid-air, with nothing to click on.
     * A normal player can't, so anti-cheat plugins may flag it. Off by default.
     */
    public static boolean easyPlaceUnsafe() {
        return values().easyPlaceUnsafe;
    }

    public static void setEasyPlaceUnsafe(boolean on) {
        values().easyPlaceUnsafe = on;
        save();
    }

    /**
     * Whether a paste also clears blocks that are in the way: where the build has
     * air, the world gets air. On by default, so a paste looks like the build.
     */
    public static boolean pasteClears() {
        return values().pasteClears;
    }

    public static void setPasteClears(boolean on) {
        values().pasteClears = on;
        save();
    }

    /** Whether the markers made on the website show on placed builds. */
    public static boolean showMarkers() {
        return values().showMarkers;
    }

    public static void setShowMarkers(boolean on) {
        values().showMarkers = on;
        save();
    }

    /** Whether looking at a ghost names its block and states above the hotbar. */
    public static boolean ghostInfo() {
        return values().ghostInfo;
    }

    public static void setGhostInfo(boolean on) {
        values().ghostInfo = on;
        save();
    }

    public static void setEasyPlace(boolean on) {
        values().easyPlace = on;
        save();
    }

    /** How solid ghosts look, from 0.1 (faint) to 1 (solid). */
    public static double ghostOpacity() {
        double value = values().ghostOpacity;
        return Double.isFinite(value) ? Math.max(0.1, Math.min(1, value)) : 0.5;
    }

    /** Sets the opacity now; it is saved with {@link #saveNow()}, so dragging a slider doesn't write the file each step. */
    public static void setGhostOpacity(double value) {
        values().ghostOpacity = Math.max(0.1, Math.min(1, value));
    }

    public static void saveNow() {
        save();
    }

}
