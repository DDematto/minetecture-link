package app.minetecture.link.client.command;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.client.pins.PinStore;
import app.minetecture.link.client.render.GhostRenderer;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.LitematicaReader;
import app.minetecture.link.schematic.Schematic;
import app.minetecture.link.schematic.SchematicRegion;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The {@code /mt} client commands, only in a development copy of the game.
 *
 * <p>Client commands run on the player's own game, so they work on any server,
 * even one without this mod. They are built with Brigadier, Minecraft's command
 * library: {@code literal("mt").then(literal("test"))} means "/mt test", and
 * {@code executes(...)} is the code that runs.
 *
 * <p>Commands so far:
 * <ul>
 *   <li>{@code /mt test}: development only. Reads {@code run/minetecture/test.litematic}
 *       and reports what it found.</li>
 *   <li>{@code /mt pin}: development only. Shows the test file as ghosts, with its
 *       corner at your feet.</li>
 *   <li>{@code /mt blocks}: checks the ghost of every block in the game against the real
 *       block's faces and writes {@code run/minetecture/blocks.txt}.</li>
 *   <li>{@code /mt unpin}: hides it again.</li>
 * </ul>
 */
public final class MinetectureCommands {

    /** The dev game runs inside the project's run/ folder, so this is run/minetecture/test.litematic. */
    private static final Path TEST_FILE = Path.of("minetecture", "test.litematic");

    private MinetectureCommands() {
        // Holder for static methods only.
    }

    /** Called once from MinetectureLinkClient while the game starts. */
    public static void register() {
        // For testing the mod itself. Players do everything from the menu.
        if (!FabricLoader.getInstance().isDevelopmentEnvironment()) return;
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) ->
                dispatcher.register(ClientCommands.literal("mt")
                        .then(ClientCommands.literal("test")
                                .executes(MinetectureCommands::runTest))
                        .then(ClientCommands.literal("pin")
                                .executes(MinetectureCommands::runPin))
                        .then(ClientCommands.literal("blocks")
                                .executes(MinetectureCommands::runBlocks))
                        .then(ClientCommands.literal("unpin")
                                .executes(MinetectureCommands::runUnpin))));
    }

    /**
     * /mt test: reads the test schematic and prints its name, regions, block count
     * and how many different block states it uses.
     *
     * @return 1 when it worked, 0 when it didn't (Brigadier's convention)
     */
    private static int runTest(CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();

        if (!Files.isRegularFile(TEST_FILE)) {
            source.sendError(Component.literal("No test file. Put one at run/minetecture/test.litematic"));
            return 0;
        }

        Schematic schematic;
        try {
            schematic = LitematicaReader.read(TEST_FILE);
        } catch (IOException e) {
            // A bad file must never crash the game: report it and stop.
            MinetectureLink.LOGGER.warn("Could not read {}", TEST_FILE, e);
            source.sendError(Component.literal("Could not read the test file: " + e.getMessage()));
            return 0;
        }

        long volume = 0;
        Set<String> blockTypes = new HashSet<>();
        for (SchematicRegion region : schematic.regions()) {
            volume += region.volume();
            blockTypes.addAll(region.palette());
            if (region.volume() == 0) {
                source.sendFeedback(Component.literal("  " + region.name() + " is empty"));
                continue;
            }

            int sx = Math.abs(region.sizeX()), sy = Math.abs(region.sizeY()), sz = Math.abs(region.sizeZ());
            String centre = region.blockAt(sx / 2, sy / 2, sz / 2);

            source.sendFeedback(Component.literal(String.format(
                    "  %s at (%d, %d, %d), size %d x %d x %d, %d states, %d bits per block",
                    region.name(), region.x(), region.y(), region.z(),
                    region.sizeX(), region.sizeY(), region.sizeZ(),
                    region.palette().size(), region.bitsPerBlock())));
            source.sendFeedback(Component.literal("  Centre block: " + centre));
            source.sendFeedback(Component.literal("  Most common block: " + mostCommonBlock(region)));
        }

        source.sendFeedback(Component.literal(String.format(
                "Loaded %s: %d region(s), %,d blocks of space, %d block states",
                schematic.name(), schematic.regions().size(), volume, blockTypes.size())));
        return 1;
    }

    /** /mt pin: shows the test file as ghosts with its corner at the player's feet. */
    private static int runPin(CommandContext<FabricClientCommandSource> context) {
        FabricClientCommandSource source = context.getSource();
        Schematic schematic;
        try {
            schematic = LitematicaReader.read(TEST_FILE);
        } catch (IOException e) {
            MinetectureLink.LOGGER.warn("Could not read {}", TEST_FILE, e);
            source.sendError(Component.literal("Could not read the test file: " + e.getMessage()));
            return 0;
        }

        BlockPos feet = source.getPlayer().blockPosition();
        ShownBuild shown = new ShownBuild(schematic, feet.getX(), feet.getY(), feet.getZ());
        PinStore.place(TEST_FILE, null, shown);
        source.sendFeedback(Component.literal(String.format(
                "Showing %s with its corner at %d, %d, %d", schematic.name(), feet.getX(), feet.getY(), feet.getZ())));
        return 1;
    }

    /** /mt blocks: checks every block's ghost, and writes what it found to a file. */
    private static int runBlocks(CommandContext<FabricClientCommandSource> context) {
        List<String> found = GhostRenderer.checkEveryBlock();
        Path file = Path.of("minetecture", "blocks.txt");
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, found);
        } catch (IOException e) {
            context.getSource().sendError(Component.literal("Couldn't write " + file + ": " + e.getMessage()));
            return 0;
        }
        context.getSource().sendFeedback(Component.literal(found.getFirst() + ". See " + file));
        return 1;
    }

    /** /mt unpin: hides the shown build. */
    private static int runUnpin(CommandContext<FabricClientCommandSource> context) {
        ShownBuilds.clear();
        context.getSource().sendFeedback(Component.literal("Ghosts hidden"));
        return 1;
    }

    /**
     * The most common block in a region that isn't air, with its count.
     * Counts by palette index in a plain array, which is far faster than a map
     * when a region holds millions of blocks.
     */
    private static String mostCommonBlock(SchematicRegion region) {
        int[] counts = new int[region.palette().size()];
        int sx = Math.abs(region.sizeX()), sy = Math.abs(region.sizeY()), sz = Math.abs(region.sizeZ());
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    int index = region.paletteIndexAt(x, y, z);
                    if (index < counts.length) {
                        counts[index]++;
                    }
                }
            }
        }

        int best = -1;
        for (int i = 0; i < counts.length; i++) {
            if (!SchematicRegion.isAir(region.palette().get(i)) && (best < 0 || counts[i] > counts[best])) {
                best = i;
            }
        }
        return best < 0 ? "none (all air)" : String.format("%s (%,d)", region.palette().get(best), counts[best]);
    }
}
