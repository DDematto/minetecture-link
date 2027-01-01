package app.minetecture.link.test;

import app.minetecture.link.api.MinetectureApi.Marker;
import app.minetecture.link.api.MinetectureApi.Markers;
import app.minetecture.link.client.render.BuildMarkers;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.Schematic;
import app.minetecture.link.schematic.SchematicRegion;
import app.minetecture.link.settings.Settings;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The basics on every Minecraft version: ghosts show, easy place works, and the menu opens. */
public final class SmokeTest implements FabricClientGameTest {

    @Override
    public void runTest(ClientGameTestContext game) {
        String part = System.getenv("GAMETEST_PART"); // See MinetectureGameTest: one game plays this.
        if (part != null && !part.startsWith("1/")) return;
        game.runOnClient(client -> client.options.menuBackgroundBlurriness().set(0)); // Slow without a graphics card.
        try (TestSingleplayerContext world = game.worldBuilder().create()) {
            game.waitTicks(40);
            BlockPos feet = game.computeOnClient(client -> client.player.blockPosition());
            BlockPos corner = feet.offset(-3, 0, 4);
            world.getServer().runCommand("gamemode creative @a");
            world.getServer().runCommand("time set day");
            world.getServer().runCommand("tp @a " + (feet.getX() + 0.5) + " " + feet.getY() + " " + (feet.getZ() + 0.5) + " 0 12");
            // One wrong block (purple) and one that should be air (red).
            world.getServer().runCommand("setblock " + (corner.getX() + 1) + " " + corner.getY() + " " + corner.getZ() + " diamond_block");
            world.getServer().runCommand("setblock " + (corner.getX() + 3) + " " + (corner.getY() + 1) + " " + corner.getZ() + " gold_block");
            game.runOnClient(client -> {
                Settings.setEasyPlace(true);
                ShownBuilds.place(new ShownBuild(wall(), corner.getX(), corner.getY(), corner.getZ()), null, "smoke");
                showMarker("smoke", new Marker("Front door", new int[] {4, 0, 0, 5, 1, 0}, 0, List.of()));
            });
            game.waitTicks(40);
            Path ghosts = game.takeScreenshot("ghosts");
            // The gold block, straight ahead and a little up, should be air: red over it, so less green.
            int seen = colorAt(ghosts, 0.5, 0.37);
            if ((seen >> 8 & 0xFF) > 0.75 * (seen >> 16 & 0xFF)) {
                throw new AssertionError("The block that should be air isn't red: " + Integer.toHexString(seen));
            }

            // Easy place the first block: look at it and right click.
            BlockPos first = corner;
            world.getServer().runCommand("tp @a " + (first.getX() + 0.5) + " " + first.getY() + " " + (first.getZ() - 2.5) + " 0 20");
            game.waitTicks(10);
            game.getInput().pressKey(options -> options.keyUse);
            game.waitTicks(10);
            boolean placed = game.computeOnClient(client -> client.level.getBlockState(first).is(Blocks.STONE_BRICKS));
            boolean onServer = world.getServer().computeOnServer(server -> server.overworld().getBlockState(first).is(Blocks.STONE_BRICKS));
            game.takeScreenshot("easy-place");
            if (!placed || !onServer) throw new AssertionError("Easy place didn't put the block down: client " + placed + ", server " + onServer);

            game.getInput().pressKey(InputConstants.KEY_K);
            game.waitTicks(20);
            game.takeScreenshot("menu");
        }
    }

    /** Gives a build a marker, as if the site had sent it. */
    @SuppressWarnings("unchecked")
    private static void showMarker(String site, Marker marker) {
        try {
            Field have = BuildMarkers.class.getDeclaredField("HAVE");
            have.setAccessible(true);
            ((Map<String, Markers>) have.get(null)).put(site, new Markers("1", List.of(marker)));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** A pixel's color, from where it is across and down the picture, 0 to 1. */
    private static int colorAt(Path picture, double across, double down) {
        try {
            BufferedImage image = ImageIO.read(picture.toFile());
            return image.getRGB((int) (image.getWidth() * across), (int) (image.getHeight() * down));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A row of blocks with awkward shapes, two high. */
    private static Schematic wall() {
        List<String> palette = new ArrayList<>(List.of("minecraft:air", "minecraft:stone_bricks", "minecraft:glass",
                "minecraft:oak_stairs[facing=south,half=bottom,shape=straight,waterlogged=false]",
                "minecraft:oak_door[facing=south,half=lower,hinge=left,open=false,powered=false]",
                "minecraft:oak_door[facing=south,half=upper,hinge=left,open=false,powered=false]",
                "minecraft:oak_fence[east=false,north=false,south=false,waterlogged=false,west=false]",
                "minecraft:lantern[hanging=false,waterlogged=false]", "minecraft:short_grass", "minecraft:oak_leaves[distance=7,persistent=false,waterlogged=false]"));
        int[][] rows = {{1, 1, 3, 1, 4, 6, 7, 8}, {2, 2, 1, 0, 5, 2, 9, 9}};
        int width = 8, height = 2;
        SchematicRegion empty = new SchematicRegion("wall", 0, 0, 0, width, height, 1, palette, new long[2]);
        int bits = empty.bitsPerBlock();
        long[] packed = new long[(width * height * bits + 63) / 64];
        for (int i = 0; i < width * height; i++) {
            long value = rows[i / width][i % width];
            int bit = i * bits;
            packed[bit / 64] |= value << (bit % 64);
            if (bit % 64 + bits > 64) packed[bit / 64 + 1] |= value >>> (64 - bit % 64);
        }
        return new Schematic("Smoke wall", List.of(new SchematicRegion("wall", 0, 0, 0, width, height, 1, palette, packed)));
    }
}
