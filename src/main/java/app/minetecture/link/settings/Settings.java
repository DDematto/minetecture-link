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
        boolean texturedGhosts = true;
        double ghostOpacity = 0.5;
        int detailRange = 64;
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
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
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

    /** How far from you ghosts are compared with the world, in blocks. The far view covers the rest. */
    public static int detailRange() {
        return Math.max(32, Math.min(128, values().detailRange));
    }

    /** Sets the range now; saved with {@link #saveNow()}. */
    public static void setDetailRange(int blocks) {
        values().detailRange = Math.max(32, Math.min(128, blocks));
    }

    public static void saveNow() {
        save();
    }

    /** Draw ghosts with the blocks' real textures, instead of plain colored boxes. */
    public static boolean texturedGhosts() {
        return values().texturedGhosts;
    }

    public static void setTexturedGhosts(boolean on) {
        values().texturedGhosts = on;
        save();
    }
}
