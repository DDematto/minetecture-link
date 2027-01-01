package app.minetecture.link.gametest;

import app.minetecture.link.api.MinetectureApi;
import app.minetecture.link.auth.TokenStore;
import app.minetecture.link.client.move.BuildMove;
import app.minetecture.link.client.paste.CreativePaste;
import app.minetecture.link.client.render.GhostInfo;
import app.minetecture.link.client.render.GhostRenderer;
import app.minetecture.link.client.screen.MinetectureScreen;
import app.minetecture.link.client.select.Selection;
import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.Schematic;
import app.minetecture.link.settings.Settings;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static app.minetecture.link.gametest.Gt.*;

/**
 * The mod's checks in a real game: ghosts, easy place, paste, layers, moving, selecting
 * and uploading, Update website, markers, agent changes and staying quiet when idle.
 *
 * <p>Offline only. The website is a stand-in on 127.0.0.1 that this test starts itself,
 * the token is a dummy, and the game runs with its own folder (see build.gradle), so no
 * real account or file of the player is ever touched. Every check runs, and the test
 * fails at the end when any did, listing each.
 */
public class MinetectureGameTest implements FabricClientGameTest {

    static final String DUMMY_TOKEN = "gametest-dummy-token";

    private StandInSite site;
    private Path home;
    private TestServerContext s;
    private BlockPos feet;
    private final List<String> passed = new ArrayList<>();
    private final List<String> failed = new ArrayList<>();
    private int checks;

    private interface Check {
        String run(ClientGameTestContext c) throws Exception;
    }

    private static void say(String line) {
        System.out.println("[Minetecture game test] " + line);
    }

    @Override
    public void runTest(ClientGameTestContext c) {
        String own = System.getProperty("minetecture.gametest.home");
        expect(own != null, "Run the game tests with gradlew runClientGameTest: it gives the game a folder of its own.");
        home = Path.of(own).toAbsolutePath().normalize();
        try (StandInSite stand = new StandInSite()) {
            site = stand;
            System.setProperty("minetecture.site", stand.address());
            expect(MinetectureApi.site().equals(stand.address()), "The mod doesn't use the stand-in site: " + MinetectureApi.site());
            Path folder = TokenStore.folder().toAbsolutePath().normalize();
            expect(folder.startsWith(home), "The mod's folder " + folder + " isn't inside the test's own folder " + home
                    + ", so no token is written there. Run the tests with gradlew runClientGameTest.");
            TokenStore.save(new MinetectureApi.Tokens(DUMMY_TOKEN, null, 4102444800L));

            c.runOnClient(mc -> {
                mc.options.renderDistance().set(5);
                mc.options.simulationDistance().set(5);
                mc.options.menuBackgroundBlurriness().set(0); // Slow without a graphics card.
                mc.getWindow().setWindowed(1280, 720);
                mc.options.guiScale().set(3);
                mc.resizeGui();
                Settings.setEasyPlace(false);
                Settings.setShowMarkers(true);
                Settings.setPasteClears(true);
            });
            try (TestSingleplayerContext world = c.worldBuilder().adjustSettings(st -> st.setAllowCommands(true)).create()) {
                s = world.getServer();
                for (String cmd : new String[] {"time set noon", "gamerule advance_time false", "gamerule spawn_mobs false",
                        "gamerule block_drops false", "weather clear"}) s.runCommand(cmd);
                fly(c, s);
                c.waitTicks(20);
                feet = c.computeOnClient(mc -> mc.player.blockPosition());
                // Commands need their chunks loaded, and a slow machine loads them late.
                run(s, "forceload add %d %d %d %d", feet.getX() - 48, feet.getZ() - 48, feet.getX() + 72, feet.getZ() + 48);
                for (int k = 0; k < 1200 && !s.computeOnServer(this::allLoaded); k++) c.waitTick();

                check(c, "ghosts show, and clear as blocks are placed and broken", this::ghostsShowAndClear);
                check(c, "overlapping builds: a block beats air, the newer build wins, colors follow at once", this::overlap);
                check(c, "layers and hiding with the keys", this::layers);
                check(c, "move a build: right click, Enter, left click puts it back", this::move);
                check(c, "creative paste, with and without clearing", this::paste);
                check(c, "easy place puts each block down in the build's state", this::easyPlaceStates);
                check(c, "signs, banners and heads in all sixteen turns", this::standingTurns);
                check(c, "easy place aims at a ghost's own shape and places supports first", this::easyPlaceSupports);
                check(c, "own blocks beside ghosts with easy place on", this::ownBlocks);
                check(c, "every block state has ghost faces", this::ghostFaces);
                check(c, "looking at a ghost says what belongs there", this::ghostNames);
                check(c, "no requests while idle", this::idle);
                check(c, "markers from the website", this::markers);
                check(c, "live agent changes update the placed build", this::liveAgent);
                check(c, "Update website: second press, undo, labels fit", this::updateWebsite);
                check(c, "select an area, resize it and upload it", this::selectUpload);
                check(c, "rotate a build: keys, paste, markers, Update website, saved pins", this::rotate);
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        say(passed.size() + " passed, " + failed.size() + " failed");
        for (String f : failed) say("FAILED " + f);
        if (!failed.isEmpty()) throw new AssertionError(failed.size() + " game test check(s) failed:\n  " + String.join("\n  ", failed));
    }

    private boolean allLoaded(net.minecraft.server.MinecraftServer server) {
        for (int x = -48; x <= 72; x += 8) for (int z = -48; z <= 48; z += 8) if (!server.overworld().isLoaded(feet.offset(x, 0, z))) return false;
        return true;
    }

    private void check(ClientGameTestContext c, String name, Check check) {
        // GAMETEST_PART=2/3 plays the second third of the checks, so several games can share the work.
        String part = System.getenv("GAMETEST_PART");
        int number = checks++;
        if (part != null && number % Integer.parseInt(part.split("/")[1]) != Integer.parseInt(part.split("/")[0]) - 1) return;
        long t0 = System.currentTimeMillis();
        try {
            String detail = check.run(c);
            passed.add(name);
            say("PASS " + name + " (" + (System.currentTimeMillis() - t0) / 1000 + " s)" + (detail == null ? "" : ": " + detail));
        } catch (Throwable t) {
            failed.add(name + ": " + t.getMessage());
            say("FAIL " + name + ": " + t);
            t.printStackTrace(System.out);
        } finally {
            c.runOnClient(mc -> {
                mc.gui.setScreen(null);
                if (BuildMove.active()) BuildMove.finish(mc);
                Selection.stop();
                if (CreativePaste.running()) CreativePaste.stop();
                Settings.setEasyPlace(false);
                Settings.setPasteClears(true);
                GhostView.reset();
            });
            clearPins(c);
            fly(c, s);
        }
    }

    // ----------------------------------------------------------------- places in the world

    private Path dir() {
        return home.resolve("test-builds");
    }

    /** Empties a box down to the ground, and lays a stone floor under it. */
    private void clear(int x0, int z0, int x1, int z1) {
        int y = feet.getY();
        run(s, "fill %d %d %d %d %d %d air", x0, y, z0, x1, y + 6, z1);
        run(s, "fill %d %d %d %d %d %d stone", x0, y - 1, z0, x1, y - 1, z1);
    }

    private Schematic build(String name, int sx, int sy, int sz, Map<List<Integer>, String> cells) {
        return read(dir(), name.replaceAll("\\W", ""), litematic(dir(), name, sx, sy, sz, cells));
    }

    /** Waits until a build's ghost count changes from {@code from}; answers the ticks it took, or -1. */
    private static int ticksUntilChange(ClientGameTestContext c, String id, int from) {
        for (int k = 1; k <= 60; k++) {
            c.waitTick();
            if (quads(c, id) != from) return k;
        }
        return -1;
    }

    // ----------------------------------------------------------------- 1. ghosts

    private String ghostsShowAndClear(ClientGameTestContext c) {
        int x = feet.getX() + 6, y = feet.getY(), z = feet.getZ() + 6;
        clear(x - 1, z - 1, x + 4, z + 4);
        Map<List<Integer>, String> cells = new HashMap<>();
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) cells.put(at(i, 0, j), "stone_bricks");
        cells.put(at(0, 1, 0), "oak_planks");
        cells.put(at(2, 1, 2), "oak_planks");
        cells.put(at(1, 1, 1), "glass");
        String id = place(c, build("Show and clear", 3, 2, 3, cells), x, y, z);
        int shown = firstQuads(c, id);
        expect(shown > 0, "a new build shows no ghosts (" + shown + " quads)");
        run(s, "fill %d %d %d %d %d %d stone_bricks", x, y, z, x + 2, y, z + 2);
        run(s, "setblock %d %d %d oak_planks", x, y + 1, z);
        run(s, "setblock %d %d %d oak_planks", x + 2, y + 1, z + 2);
        run(s, "setblock %d %d %d glass", x + 1, y + 1, z + 1);
        settle(c);
        int done = quads(c, id);
        expect(done == 0, "ghosts stay after every block was placed (" + done + " quads)");
        run(s, "setblock %d %d %d air", x + 1, y, z + 1);
        int broke = ticksUntilChange(c, id, 0);
        expect(broke > 0, "breaking a block brings no ghost back");
        run(s, "setblock %d %d %d stone_bricks", x + 1, y, z + 1);
        settle(c);
        expect(quads(c, id) == 0, "ghosts stay after the broken block was put back");
        run(s, "setblock %d %d %d dirt", x, y, z);
        int wrong = ticksUntilChange(c, id, 0);
        settle(c);
        expect(wrong > 0 && quads(c, id) > 0, "a wrong block shows no ghost");
        return shown + " quads at first, 0 when built, back " + broke + " tick(s) after a break";
    }

    // ----------------------------------------------------------------- 2. overlapping builds

    private String overlap(ClientGameTestContext c) {
        int x = feet.getX() - 16, y = feet.getY(), z = feet.getZ() + 4;
        clear(x - 1, z - 1, x + 8, z + 8);
        Map<List<Integer>, String> room = new HashMap<>();
        for (int i = 0; i < 7; i++) for (int j = 0; j < 7; j++) room.put(at(i, 0, j), "stone");
        for (int h = 1; h <= 3; h++) for (int i = 0; i < 7; i++) {
            room.put(at(0, h, i), "stone_bricks");
            room.put(at(6, h, i), "stone_bricks");
            room.put(at(i, h, 0), "stone_bricks");
            room.put(at(i, h, 6), "stone_bricks");
        }
        Map<List<Integer>, String> small = new HashMap<>();
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) small.put(at(i, 0, j), "oak_planks");
        small.put(at(1, 1, 1), "glass");
        Schematic big = build("Overlap room", 7, 4, 7, room), inside = build("Overlap inside", 3, 2, 3, small);
        String bigId = place(c, big, x, y, z);
        int base = quads(c, bigId);
        // The small build's blocks are in the world, inside the room's empty space.
        run(s, "fill %d %d %d %d %d %d oak_planks", x + 2, y + 1, z + 2, x + 4, y + 1, z + 4);
        run(s, "setblock %d %d %d glass", x + 3, y + 2, z + 3);
        settle(c);
        int red = quads(c, bigId);
        expect(red > base, "the room doesn't call blocks in its empty space extra (" + red + " vs " + base + ")");
        String smallId = place(c, inside, x + 2, y + 1, z + 2);
        expect(quads(c, smallId) == 0, "the finished small build still shows ghosts");
        expect(quads(c, bigId) == base, "with the small build shown, the room still marks its blocks red (" + quads(c, bigId) + " vs " + base + ")");
        List<String> timing = new ArrayList<>();
        c.runOnClient(mc -> ShownBuilds.setOn(smallId, false));
        timing.add("hide " + ticksUntilChange(c, bigId, base));
        settle(c);
        expect(quads(c, bigId) == red, "hiding the small build doesn't bring the room's red back");
        c.runOnClient(mc -> ShownBuilds.setOn(smallId, true));
        timing.add("show " + ticksUntilChange(c, bigId, red));
        settle(c);
        expect(quads(c, bigId) == base, "showing the small build again leaves red in the room");
        c.runOnClient(mc -> ShownBuilds.moveTo(smallId, x + 3, y + 1, z + 2));
        timing.add("move " + ticksUntilChange(c, bigId, base));
        settle(c);
        expect(quads(c, bigId) > base && quads(c, smallId) > 0, "moving the small build away doesn't show red in the room and ghosts in it");
        c.runOnClient(mc -> ShownBuilds.moveTo(smallId, x + 2, y + 1, z + 2));
        settle(c);
        expect(quads(c, bigId) == base && quads(c, smallId) == 0, "moving it back doesn't clear them");
        c.runOnClient(mc -> ShownBuilds.remove(smallId));
        timing.add("remove " + ticksUntilChange(c, bigId, base));
        settle(c);
        expect(quads(c, bigId) == red, "removing the small build doesn't bring the room's red back");
        // The other order: the room is the newer build. A block still beats air.
        clearPins(c);
        String smallFirst = place(c, inside, x + 2, y + 1, z + 2);
        String bigLater = place(c, big, x, y, z);
        expect(quads(c, bigLater) == base, "with the room newer, its empty space marks the small build's blocks red");
        expect(quads(c, smallFirst) == 0, "with the room newer, the small build shows ghosts");
        for (String t : timing) expect(!t.endsWith(" -1"), "colors didn't follow: " + timing);
        return "ticks until the room's colors changed: " + timing;
    }

    // ----------------------------------------------------------------- 3. layers

    private String layers(ClientGameTestContext c) {
        int x = feet.getX() + 6, y = feet.getY(), z = feet.getZ() - 10;
        clear(x - 1, z - 1, x + 4, z + 4);
        Map<List<Integer>, String> cells = new HashMap<>();
        for (int h = 0; h < 4; h++) for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) cells.put(at(i, h, j), "oak_planks");
        String id = place(c, build("Layers", 3, 4, 3, cells), x, y, z);
        int all = firstQuads(c, id);
        c.runOnClient(mc -> mc.mouseHandler.grabMouse());
        KeyMapping toggle = (KeyMapping) get(KEYBINDS, null, "toggleGhosts"), mode = (KeyMapping) get(KEYBINDS, null, "layerMode"),
                up = (KeyMapping) get(KEYBINDS, null, "layerUp"), down = (KeyMapping) get(KEYBINDS, null, "layerDown");
        c.getInput().pressKey(toggle);
        c.waitTicks(3);
        expect(!c.computeOnClient(mc -> GhostView.visible()), "the hide key doesn't hide the ghosts");
        c.getInput().pressKey(toggle);
        c.waitTicks(3);
        expect(c.computeOnClient(mc -> GhostView.visible()), "the hide key doesn't show them again");
        c.getInput().pressKey(mode);
        settle(c);
        int one = quads(c, id), l1 = c.computeOnClient(mc -> GhostView.layer());
        String m1 = c.computeOnClient(mc -> GhostView.describe());
        expect(one > 0 && one < all, "layer mode doesn't show fewer ghosts (" + one + " of " + all + "), " + m1);
        c.getInput().pressKey(up);
        c.waitTicks(2);
        c.getInput().pressKey(up);
        c.waitTicks(3);
        int l2 = c.computeOnClient(mc -> GhostView.layer());
        c.getInput().pressKey(down);
        c.waitTicks(3);
        int l3 = c.computeOnClient(mc -> GhostView.layer());
        expect(l2 == l1 + 2 && l3 == l1 + 1, "layer keys: " + l1 + ", up twice " + l2 + ", down once " + l3);
        int at = l3;
        expect(c.computeOnClient(mc -> GhostView.showsLayer(x, at, z) && !GhostView.showsLayer(x, at + 1, z)),
                "layer " + at + " isn't the only one shown");
        c.runOnClient(mc -> GhostView.showAllLayers());
        settle(c);
        expect(quads(c, id) == all, "all layers again doesn't show every ghost");
        return "all " + all + " quads, one layer " + one + " (" + m1 + "), layers " + l1 + " -> " + l2 + " -> " + l3;
    }

    // ----------------------------------------------------------------- 4. move

    private String move(ClientGameTestContext c) {
        int x = feet.getX() - 10, y = feet.getY(), z = feet.getZ() - 12;
        clear(x - 6, z - 6, x + 8, z + 8);
        Map<List<Integer>, String> cells = new HashMap<>();
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) cells.put(at(i, 0, j), "oak_planks");
        String id = place(c, build("Move", 3, 1, 3, cells), x, y, z);
        BlockPos target = new BlockPos(x + 5, y + 2, z + 5);
        run(s, "setblock %d %d %d diamond_block", target.getX(), target.getY(), target.getZ());
        c.waitTicks(3);
        c.runOnClient(mc -> BuildMove.start(id));
        aim(c, s, new Vec3(target.getX() + 0.5, target.getY() + 6, target.getZ() + 0.8), Vec3.atCenterOf(target).add(0, 0.5, 0));
        c.runOnClient(mc -> mc.mouseHandler.grabMouse());
        c.getInput().pressKey(o -> o.keyUse);
        c.waitTicks(3);
        ShownBuild moved = shown(c, id);
        expect(moved.pinY() == target.getY() + 1 && moved.pinX() == target.getX() - 1 && moved.pinZ() == target.getZ() - 1,
                "right click on top of a block puts the build at " + moved.pinX() + "," + moved.pinY() + "," + moved.pinZ()
                        + ", not centered on top of " + target.toShortString());
        expect(c.computeOnClient(mc -> BuildMove.active()), "right click ended move mode");
        c.getInput().pressKey((KeyMapping) get(KEYBINDS, null, "uploadSelection"));
        c.waitTicks(3);
        expect(!c.computeOnClient(mc -> BuildMove.active()), "Enter doesn't end move mode");
        ShownBuild kept = shown(c, id);
        expect(kept.pinX() == moved.pinX() && kept.pinY() == moved.pinY(), "Enter didn't keep the build where it was");
        // Left click puts it back where it started and ends.
        c.runOnClient(mc -> BuildMove.start(id));
        aim(c, s, new Vec3(x + 0.5, y + 6, z + 0.8), new Vec3(x - 3.5, y - 0.5, z - 3.5));
        c.getInput().pressKey(o -> o.keyUse);
        c.waitTicks(3);
        ShownBuild away = shown(c, id);
        expect(away.pinX() != kept.pinX() || away.pinZ() != kept.pinZ(), "a second right click didn't move it");
        c.getInput().pressKey(o -> o.keyAttack);
        c.waitTicks(3);
        ShownBuild back = shown(c, id);
        expect(back.pinX() == kept.pinX() && back.pinY() == kept.pinY() && back.pinZ() == kept.pinZ() && !c.computeOnClient(mc -> BuildMove.active()),
                "left click didn't put it back and end (" + back.pinX() + "," + back.pinY() + "," + back.pinZ() + ")");
        expect(block(s, target.above()).isAir(), "a click while moving placed a block");
        return "on top at " + moved.pinX() + "," + moved.pinY() + "," + moved.pinZ() + "; Enter kept it; left click put it back";
    }

    // ----------------------------------------------------------------- 5. paste

    private String paste(ClientGameTestContext c) {
        List<String> out = new ArrayList<>();
        for (boolean clears : new boolean[] {false, true}) {
            int x = feet.getX() + 14, y = feet.getY(), z = feet.getZ() + (clears ? 8 : 0);
            clear(x - 1, z - 1, x + 4, z + 4);
            Map<List<Integer>, String> cells = new HashMap<>();
            for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) cells.put(at(i, 0, j), "stone_bricks");
            cells.put(at(0, 1, 0), "oak_log[axis=x]");
            cells.put(at(2, 1, 2), "oak_stairs[facing=east]");
            // A block of the player's where the build has air.
            run(s, "setblock %d %d %d dirt", x + 1, y + 1, z + 1);
            String id = place(c, build("Paste", 3, 2, 3, cells), x, y, z);
            c.runOnClient(mc -> {
                Settings.setPasteClears(clears);
                CreativePaste.start(ShownBuilds.get(id).get().build());
            });
            int k = 0;
            while (k < 400 && c.computeOnClient(mc -> CreativePaste.running())) {
                c.waitTick();
                k++;
            }
            expect(k < 400, "the paste didn't finish in 20 s");
            inStep(c, s, new BlockPos(x - 1, y - 1, z - 1), new BlockPos(x + 3, y + 3, z + 3));
            settle(c);
            expect(text(block(s, new BlockPos(x, y + 1, z))).equals("oak_log[axis=x]"), "pasted log is " + text(block(s, new BlockPos(x, y + 1, z))));
            expect(text(block(s, new BlockPos(x + 2, y + 1, z + 2))).startsWith("oak_stairs[facing=east"), "pasted stairs are " + text(block(s, new BlockPos(x + 2, y + 1, z + 2))));
            String dirt = text(block(s, new BlockPos(x + 1, y + 1, z + 1)));
            expect(clears ? dirt.equals("air") : dirt.equals("dirt"), (clears ? "with" : "without") + " clearing, the player's block is now " + dirt);
            if (!clears) {
                expect(quads(c, id) > 0, "the player's block kept in the build's empty space isn't marked");
                run(s, "setblock %d %d %d air", x + 1, y + 1, z + 1);
                settle(c);
            }
            expect(quads(c, id) == 0, "ghosts stay after the paste (" + quads(c, id) + " quads)");
            out.add((clears ? "clearing" : "keeping") + ": " + k + " ticks, the player's block " + dirt);
        }
        return String.join("; ", out);
    }

    // ----------------------------------------------------------------- 6. easy place

    /** A block for easy place to put down: where it goes, the support it needs in the world, and where to look from. */
    private record Spot(String want, String support, int[] supportAt, String upper) {
    }

    private String easyPlaceStates(ClientGameTestContext c) {
        // Each one stands 3 blocks from the next, on coarse dirt (grass turns to dirt under blocks, and grass spreads onto dirt), with what it needs beside it already in the world.
        List<Spot> spots = List.of(
                new Spot("stone", null, null, null),
                new Spot("oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=false]", null, null, null),
                new Spot("oak_stairs[facing=north,half=top,shape=straight,waterlogged=false]", "stone", new int[] {1, 1, 0}, null),
                new Spot("oak_slab[type=top,waterlogged=false]", "stone", new int[] {1, 1, 0}, null),
                new Spot("oak_slab[type=bottom,waterlogged=false]", null, null, null),
                new Spot("oak_log[axis=x]", "stone", new int[] {1, 1, 0}, null),
                new Spot("oak_log[axis=z]", "stone", new int[] {0, 1, -1}, null),
                new Spot("chest[facing=west,type=single,waterlogged=false]", null, null, null),
                new Spot("furnace[facing=south,lit=false]", null, null, null),
                new Spot("observer[facing=up,powered=false]", null, null, null),
                new Spot("oak_trapdoor[facing=east,half=top,open=false,powered=false,waterlogged=false]", "stone", new int[] {-1, 1, 0}, null),
                new Spot("oak_door[facing=west,half=lower,hinge=left,open=false,powered=false]", null, null,
                        "oak_door[facing=west,half=upper,hinge=left,open=false,powered=false]"),
                new Spot("red_bed[facing=south,occupied=false,part=foot]", null, null, null),
                new Spot("oak_fence[east=false,north=false,south=false,waterlogged=false,west=false]", null, null, null),
                new Spot("glass_pane[east=false,north=false,south=false,waterlogged=false,west=false]", null, null, null),
                new Spot("torch", null, null, null),
                new Spot("wall_torch[facing=east]", "stone", new int[] {-1, 1, 0}, null),
                new Spot("ladder[facing=south,waterlogged=false]", "stone", new int[] {0, 1, -1}, null),
                new Spot("lantern[hanging=false,waterlogged=false]", null, null, null),
                new Spot("white_carpet", null, null, null),
                new Spot("oak_button[face=floor,facing=east,powered=false]", null, null, null),
                new Spot("lever[face=wall,facing=south,powered=false]", "stone", new int[] {0, 1, -1}, null),
                new Spot("repeater[delay=1,facing=west,locked=false,powered=false]", null, null, null),
                new Spot("hopper[enabled=true,facing=down]", null, null, null),
                new Spot("tall_grass[half=lower]", null, null, "tall_grass[half=upper]"),
                new Spot("anvil[facing=north]", null, null, null),
                // Standing or wall: the held item picks which block goes down, so both kinds of each.
                new Spot("oak_wall_sign[facing=east,waterlogged=false]", "stone", new int[] {-1, 1, 0}, null),
                new Spot("oak_sign[rotation=4,waterlogged=false]", null, null, null),
                new Spot("white_wall_banner[facing=east]", "stone", new int[] {-1, 1, 0}, null),
                new Spot("white_banner[rotation=4]", null, null, null),
                new Spot("skeleton_wall_skull[facing=east,powered=false]", "stone", new int[] {-1, 1, 0}, null),
                new Spot("skeleton_skull[powered=false,rotation=4]", null, null, null),
                new Spot("dead_tube_coral_wall_fan[facing=east,waterlogged=false]", "stone", new int[] {-1, 1, 0}, null),
                new Spot("dead_tube_coral_fan[waterlogged=false]", null, null, null));
        int x = feet.getX() - 40, y = feet.getY(), z = feet.getZ() - 30;
        int n = spots.size();
        run(s, "fill %d %d %d %d %d %d air", x - 2, y, z - 3, x + n * 3 + 1, y + 4, z + 3);
        run(s, "fill %d %d %d %d %d %d coarse_dirt", x - 2, y - 1, z - 3, x + n * 3 + 1, y - 1, z + 3);
        Map<List<Integer>, String> cells = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            Spot sp = spots.get(i);
            cells.put(at(i * 3 + 1, 1, 2), sp.want());
            if (sp.upper() != null) cells.put(at(i * 3 + 1, 2, 2), sp.upper());
            if (sp.want().startsWith("red_bed")) cells.put(at(i * 3 + 1, 1, 3), "red_bed[facing=south,occupied=false,part=head]");
            if (sp.support() != null) {
                cells.put(at(i * 3 + 1 + sp.supportAt()[0], sp.supportAt()[1], 2 + sp.supportAt()[2]), sp.support());
                run(s, "setblock %d %d %d %s", x + i * 3 + sp.supportAt()[0], y - 1 + sp.supportAt()[1], z + sp.supportAt()[2], sp.support());
            }
        }
        // Region from y-1 so the floor is part of the build too.
        for (int i = 0; i < n * 3; i++) for (int j = 0; j < 5; j++) cells.putIfAbsent(at(i, 0, j), "coarse_dirt");
        String id = place(c, build("Easy place states", n * 3, 3, 5, cells), x - 1, y - 1, z - 2);
        c.runOnClient(mc -> {
            Settings.setEasyPlace(true);
            mc.mouseHandler.grabMouse();
        });
        // Near the first one, and only then start: a slow machine gets these chunks late.
        aim(c, s, new Vec3(x + 0.5, y + 3.4, z + 0.9), new Vec3(x + 0.5, y + 0.3, z + 0.5));
        settle(c);
        List<String> wrong = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Spot sp = spots.get(i);
            BlockPos cell = new BlockPos(x + i * 3, y, z);
            // Look down from above, at the ghost's middle (through the top half of tall ones); easy place picks the facing itself.
            aim(c, s, new Vec3(cell.getX() + 0.5, y + 3.4, cell.getZ() + 0.9), Vec3.atCenterOf(cell).add(0, -0.2, 0));
            String chosen = clickFor(c, cell, sp.want());
            useOnce(c);
            if (sp.upper() != null || sp.want().startsWith("red_bed")) c.waitTicks(2);
            c.runOnClient(mc -> mc.gui.setScreen(null)); // A sign opens its text screen.
            for (int k = 0; k < 60 && block(s, cell).isAir(); k++) c.waitTick(); // A server that fell behind places it late.
            String is = text(block(s, cell));
            if (!is.equals(text(state(sp.want())))) wrong.add(sp.want() + " is " + is + " (click " + chosen + ")");
            if (sp.upper() != null && !text(block(s, cell.above())).equals(text(state(sp.upper())))) {
                wrong.add(sp.upper() + " is " + text(block(s, cell.above())));
            }
            waitMs(c, 350); // A new click each time, not a held one.
        }
        settle(c);
        int left = quads(c, id);
        expect(wrong.isEmpty(), "placed in the wrong state: " + wrong);
        if (left != 0) {
            Class<?> bc = k("app.minetecture.link.client.render.BuildComparison");
            int none = (int) get(bc, null, "NO_GHOST");
            List<String> still = new ArrayList<>();
            for (var e : cells.entrySet()) {
                BlockPos at = new BlockPos(x - 1 + e.getKey().get(0), y - 1 + e.getKey().get(1), z - 2 + e.getKey().get(2));
                BlockState want = state(e.getValue()), is = block(s, at);
                BlockState seen = c.computeOnClient(mc -> mc.level.getBlockState(at));
                int color = (int) call(bc, null, "colorFor", new Class<?>[] {BlockState.class, BlockState.class}, want, seen);
                if (color != none || !text(seen).equals(text(is))) {
                    still.add(e.getValue() + " at " + at.toShortString() + " is " + text(is) + ", client sees " + text(seen));
                }
            }
            expect(false, "every block is right, but " + left + " ghost quads stay; cells still marked: " + still);
        }
        return n + " blocks, each in the build's state, no ghosts left";
    }

    /** The click easy place would make for a ghost: the face and point clicked, and the look it sends. */
    private static String clickFor(ClientGameTestContext c, BlockPos target, String want) {
        return c.computeOnClient(mc -> {
            BlockState wanted = state(want);
            Object click = call(k("app.minetecture.link.client.render.EasyPlace"), null, "bestClick",
                    new Class<?>[] {net.minecraft.client.player.LocalPlayer.class, net.minecraft.client.multiplayer.ClientLevel.class,
                            BlockPos.class, BlockState.class, net.minecraft.world.item.ItemStack.class},
                    mc.player, mc.level, target, wanted, new net.minecraft.world.item.ItemStack(wanted.getBlock().asItem()));
            if (click == null) return "none";
            var hit = (net.minecraft.world.phys.BlockHitResult) call(click.getClass(), click, "hit", new Class<?>[0]);
            Vec3 at = hit.getLocation();
            return String.format(java.util.Locale.ROOT, "%s face of %s at %.2f,%.2f,%.2f, yaw %s pitch %s", hit.getDirection(),
                    hit.getBlockPos().toShortString(), at.x, at.y, at.z, call(click.getClass(), click, "yaw", new Class<?>[0]),
                    call(click.getClass(), click, "pitch", new Class<?>[0]));
        });
    }

    /** Standing signs, banners and heads have 16 turns; easy place tries 4 looks. Measured, not asserted. */
    private String standingTurns(ClientGameTestContext c) {
        int x = feet.getX() - 40, y = feet.getY(), z = feet.getZ() + 8;
        run(s, "fill %d %d %d %d %d %d air", x - 2, y, z - 2, x + 50, y + 3, z + 2);
        run(s, "fill %d %d %d %d %d %d stone", x - 2, y - 1, z - 2, x + 50, y - 1, z + 2);
        Map<List<Integer>, String> cells = new LinkedHashMap<>();
        for (int r = 0; r < 16; r++) cells.put(at(r * 3 + 1, 0, 1), turned(r));
        String id = place(c, build("Sign turns", 48, 1, 3, cells), x - 1, y, z - 1);
        c.runOnClient(mc -> {
            Settings.setEasyPlace(true);
            mc.mouseHandler.grabMouse();
        });
        // Near the first one, and only then start: a slow machine gets these chunks late.
        aim(c, s, new Vec3(x + 0.5, y + 3.4, z + 0.9), new Vec3(x + 0.5, y + 0.3, z + 0.5));
        settle(c);
        List<Integer> right = new ArrayList<>();
        List<String> wrongTurns = new ArrayList<>();
        for (int r = 0; r < 16; r++) {
            BlockPos cell = new BlockPos(x + r * 3, y, z);
            aim(c, s, new Vec3(cell.getX() + 0.5, y + 3.4, cell.getZ() + 0.9), Vec3.atCenterOf(cell).add(0, -0.2, 0));
            useOnce(c);
            c.runOnClient(mc -> mc.gui.setScreen(null));
            // A server that fell behind places it late.
            for (int k = 0; k < 60 && block(s, cell).isAir(); k++) c.waitTick();
            if (text(block(s, cell)).equals(text(state(turned(r))))) right.add(r);
            else wrongTurns.add(r + " is " + text(block(s, cell)));
            waitMs(c, 350);
        }
        settle(c);
        expect(wrongTurns.isEmpty(), "turned wrong: " + wrongTurns + ", right: " + right);
        expect(quads(c, id) == 0, "ghost quads left: " + quads(c, id));
        return "all " + right.size() + " right";
    }

    /** A sign, a banner or a head with one of the sixteen turns. */
    private static String turned(int turn) {
        return switch (turn % 3) {
            case 0 -> "oak_sign[rotation=" + turn + ",waterlogged=false]";
            case 1 -> "white_banner[rotation=" + turn + "]";
            default -> "skeleton_skull[powered=false,rotation=" + turn + "]";
        };
    }

    private String easyPlaceSupports(ClientGameTestContext c) {
        // A door over a missing plank: aiming through the door's space places the plank first, then the door by its top half.
        int x = feet.getX() - 40, y = feet.getY(), z = feet.getZ() + 20;
        clear(x - 3, z - 4, x + 3, z + 3);
        Map<List<Integer>, String> cells = new HashMap<>();
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) cells.put(at(i, 0, j), "stone");
        cells.put(at(1, 1, 1), "oak_planks");
        cells.put(at(1, 2, 1), "oak_door[facing=south,half=lower,hinge=left,open=false,powered=false]");
        cells.put(at(1, 3, 1), "oak_door[facing=south,half=upper,hinge=left,open=false,powered=false]");
        String id = place(c, build("Door support", 3, 4, 3, cells), x - 1, y - 1, z - 1);
        c.runOnClient(mc -> {
            Settings.setEasyPlace(true);
            mc.mouseHandler.grabMouse();
        });
        settle(c);
        BlockPos plank = new BlockPos(x, y, z), door = plank.above();
        aim(c, s, new Vec3(x + 0.5, y + 1.62 + 1, z - 2.5), new Vec3(x + 0.5, y + 0.95, z + 0.3));
        useOnce(c);
        expect(text(block(s, plank)).equals("oak_planks") && block(s, door).isAir(),
                "aiming at the missing plank through the door's space placed " + text(block(s, plank)) + " / " + text(block(s, door)));
        waitMs(c, 350);
        aim(c, s, new Vec3(x + 0.5, y + 1.62 + 1, z - 2.5), new Vec3(x + 0.5, y + 2.5, z + 0.5));
        // A long press: the door it places stays closed.
        c.getInput().holdKey(o -> o.keyUse);
        c.waitTicks(15);
        c.getInput().releaseKey(o -> o.keyUse);
        waitMs(c, 250);
        c.waitTicks(3);
        expect(text(block(s, door)).equals("oak_door[facing=south,half=lower,hinge=left,open=false,powered=false]")
                        && text(block(s, door.above())).startsWith("oak_door[facing=south,half=upper,hinge=left"),
                "the door by its top half is " + text(block(s, door)) + " / " + text(block(s, door.above())));
        run(s, "fill %d %d %d %d %d %d stone", x - 1, y - 1, z - 1, x + 1, y - 1, z + 1);
        settle(c);
        expect(quads(c, id) == 0, "ghosts stay after the door (" + quads(c, id) + " quads)");
        return "plank first, then the door by its top half";
    }

    private String ghostNames(ClientGameTestContext c) {
        // From west to east: missing, another block, turned the wrong way, nothing goes here, right.
        int x = feet.getX() - 20, y = feet.getY(), z = feet.getZ() + 20;
        clear(x - 2, z - 6, x + 12, z + 3);
        Map<List<Integer>, String> cells = new HashMap<>();
        cells.put(at(0, 0, 0), "oak_planks");
        cells.put(at(2, 0, 0), "mossy_cobblestone");
        cells.put(at(4, 0, 0), "stone_brick_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]");
        cells.put(at(8, 0, 0), "stone");
        place(c, build("Names", 9, 1, 1, cells), x, y, z);
        run(s, "setblock %d %d %d stripped_spruce_wood", x + 2, y, z);
        run(s, "setblock %d %d %d stone_brick_stairs[facing=east]", x + 4, y, z);
        run(s, "setblock %d %d %d cobblestone", x + 6, y, z);
        run(s, "setblock %d %d %d stone", x + 8, y, z);
        settle(c);
        String[] wants = {"Oak Planks", "Should be Mossy Cobblestone", "Should be Stone Brick Stairs  facing north", "Nothing goes here", "null"};
        for (int i = 0; i < wants.length; i++) {
            int at = x + 2 * i;
            aim(c, s, new Vec3(at + 0.5, y + 1.62, z - 2.5), new Vec3(at + 0.5, y + 0.4, z + 0.4));
            String says = c.computeOnClient(mc -> String.valueOf(GhostInfo.textInView(mc)));
            expect(says.equals(wants[i]), "looking at spot " + i + " says \"" + says + "\", not \"" + wants[i] + "\"");
        }
        return "missing, another block, turned, nothing goes here, right";
    }

    private static long easyPlaceTicks(ClientGameTestContext c) {
        return c.computeOnClient(mc -> (long) get(k("app.minetecture.link.client.render.EasyPlace"), null, "ticks"));
    }

    private String ownBlocks(ClientGameTestContext c) {
        int x = feet.getX() - 4, y = feet.getY(), z = feet.getZ() - 26;
        clear(x - 4, z - 4, x + 10, z + 8);
        // A finished stone floor with a row of five missing planks along its south edge.
        Map<List<Integer>, String> cells = new HashMap<>();
        for (int i = 0; i < 7; i++) for (int j = 0; j < 5; j++) cells.put(at(i, 0, j), "stone");
        for (int i = 1; i <= 5; i++) cells.put(at(i, 1, 4), "oak_planks");
        String id = place(c, build("Own blocks", 7, 2, 5, cells), x, y - 1, z);
        c.runOnClient(mc -> {
            Settings.setEasyPlace(true);
            mc.mouseHandler.grabMouse();
        });
        settle(c);
        Vec3 eye = new Vec3(x + 3.5, y + 2.6, z + 1.5), floor = new Vec3(x + 3.5, y, z + 2.5),
                beside = new Vec3(x - 0.5, y, z + 1.5);
        BlockPos onFloorA = new BlockPos(x, y, z), onFloorB = new BlockPos(x + 6, y + 1, z + 4);
        java.util.function.IntSupplier extra = () -> solid(s, new BlockPos(x - 3, y, z - 3), new BlockPos(x + 9, y + 2, z + 3));
        aim(c, s, eye, floor);
        // Easy place one ghost, then fast clicks on the finished floor: nothing of the player's goes down.
        turn(c, new Vec3(x + 1.5, y + 0.5, z + 4.5));
        c.waitTick();
        c.getInput().pressKey(o -> o.keyUse);
        c.waitTick();
        turn(c, floor);
        long slowest = 0, last = easyPlaceTicks(c);
        for (int k = 0; k < 5; k++) {
            c.waitTicks(2);
            c.getInput().pressKey(o -> o.keyUse);
            long now = easyPlaceTicks(c);
            slowest = Math.max(slowest, now - last);
            last = now;
        }
        c.waitTicks(3);
        expect(text(block(s, new BlockPos(x + 1, y, z + 4))).equals("oak_planks"), "the ghost wasn't placed");
        int afterFast = extra.getAsInt();
        // On a slow machine the game plays many ticks between two clicks, and then they aren't fast.
        boolean fast = slowest < 5;
        expect(afterFast == 0 || !fast, "fast clicks after easy place added " + afterFast + " block(s) on the floor");
        if (afterFast > 0) run(s, "fill %d %d %d %d %d %d air", x - 3, y, z - 3, x + 9, y + 2, z + 3);
        // A new click after a pause places normally, on the build and beside it.
        c.waitTicks(12);
        c.getInput().pressKey(o -> o.keyUse);
        c.waitTicks(3);
        int afterPause = extra.getAsInt();
        expect(afterPause == 1, "a new click 0.6 s later placed " + afterPause + " block(s), not 1");
        run(s, "fill %d %d %d %d %d %d air", x - 3, y, z - 3, x + 9, y + 2, z + 3);
        c.waitTicks(12);
        aim(c, s, new Vec3(x + 1.5, y + 2.6, z + 1.5), beside);
        c.waitTick();
        c.getInput().pressKey(o -> o.keyUse);
        c.waitTicks(3);
        int besideCount = extra.getAsInt();
        expect(besideCount == 1, "a click beside the build placed " + besideCount + " block(s), not 1");
        run(s, "fill %d %d %d %d %d %d air", x - 3, y, z - 3, x + 9, y + 2, z + 3);
        // Held from a ghost along the row: only ghosts, nothing stray.
        aim(c, s, eye, floor);
        c.waitTicks(12);
        turn(c, new Vec3(x + 2.5, y + 0.5, z + 4.5));
        c.waitTick();
        c.getInput().holdKey(o -> o.keyUse);
        for (int k = 0; k < 40; k++) {
            double along = Math.min(5.5, 2.5 + k * 0.15);
            turn(c, k < 25 ? new Vec3(x + along, y + 0.5, z + 4.5) : floor.add((k - 25) * 0.2, 0, 0));
            c.waitTick();
        }
        c.getInput().releaseKey(o -> o.keyUse);
        c.waitTicks(3);
        int row = 0;
        for (int i = 1; i <= 5; i++) if (text(block(s, new BlockPos(x + i, y, z + 4))).equals("oak_planks")) row++;
        int stray = extra.getAsInt();
        expect(stray == 0, "holding the button from a ghost added " + stray + " stray block(s)");
        expect(row == 5, "holding the button along the row placed " + row + " of 5");
        settle(c);
        expect(quads(c, id) == 0, "ghosts stay after the row (" + quads(c, id) + " quads)");
        return "fast clicks 0 extra, new click 1, beside 1, held row 5/5 with 0 stray";
    }

    // ----------------------------------------------------------------- 7. ghost faces

    private String ghostFaces(ClientGameTestContext c) {
        List<String> found = c.computeOnClient(mc -> GhostRenderer.checkEveryBlock());
        String summary = found.getFirst();
        say("ghost faces: " + summary);
        for (int i = 3; i < Math.min(found.size(), 23); i++) say("  " + found.get(i));
        expect(summary.matches(".* 0 wrong"), summary + "; first: " + (found.size() > 3 ? found.get(3) : ""));
        return summary;
    }

    // ----------------------------------------------------------------- 8. the website

    /** A website build of 7 x 4 x 7: a stone floor, plank walls on two sides and a chest. */
    private byte[] siteBuild(String name) {
        Map<List<Integer>, String> cells = new HashMap<>();
        for (int i = 0; i < 7; i++) for (int j = 0; j < 7; j++) cells.put(at(i, 0, j), "stone");
        for (int h = 1; h <= 2; h++) for (int i = 0; i < 7; i++) {
            cells.put(at(0, h, i), "oak_planks");
            cells.put(at(6, h, i), "oak_planks");
        }
        cells.put(at(3, 1, 3), "chest[facing=south]");
        return litematic(dir(), name, 7, 4, 7, cells);
    }

    private void refreshLibrary(ClientGameTestContext c) {
        c.runOnClient(mc -> call(LIBRARY, "refresh"));
        for (int k = 0; k < 100 && c.computeOnClient(mc -> (boolean) call(LIBRARY, "loading")); k++) c.waitTick();
        c.waitTicks(5);
    }

    private String placeSite(ClientGameTestContext c, String siteId, BlockPos at) {
        String[] result = {"waiting"};
        c.runOnClient(mc -> call(LIBRARY, null, "placeSite", new Class<?>[] {String.class, BlockPos.class, Consumer.class},
                siteId, at, (Consumer<String>) e -> result[0] = String.valueOf(e)));
        for (int k = 0; k < 200 && result[0].equals("waiting"); k++) c.waitTick();
        expect(result[0].equals("null"), "placing website build " + siteId + ": " + result[0]);
        settle(c);
        return placedSite(c, siteId);
    }

    private String idle(ClientGameTestContext c) {
        site.removeAll();
        site.put("w1", "Website test", siteBuild("Website test"), 7, 4, 7);
        refreshLibrary(c);
        // Nothing of the website's placed and the menu closed.
        site.clearLog();
        waitMs(c, 12_000);
        List<String> none = site.log().stream().map(r -> r.method() + " " + r.path()).toList();
        expect(none.isEmpty(), "with no website build placed, the mod asked " + none);
        // A website build placed, nobody working on it.
        int x = feet.getX() + 20, y = feet.getY(), z = feet.getZ() - 20;
        clear(x - 1, z - 1, x + 8, z + 8);
        placeSite(c, "w1", new BlockPos(x, y, z));
        waitMs(c, 4_000);
        site.clearLog();
        waitMs(c, 15_000);
        List<String> placed = site.log().stream().map(r -> r.method() + " " + r.path()).toList();
        expect(placed.isEmpty(), "with a website build placed and no agent working, the mod asked " + placed);
        return "no requests in 12 s with nothing placed, none in 15 s with a website build placed";
    }

    private String markers(ClientGameTestContext c) {
        site.removeAll();
        site.put("w1", "Website test", siteBuild("Website test"), 7, 4, 7);
        JsonArray list = JsonParser.parseString("[{\"name\":\"Hall\",\"box\":[0,0,0,6,3,6]},"
                + "{\"name\":\"Path\",\"shape\":{\"kind\":\"path\",\"width\":2,\"points\":[[0,3],[6,3]]}}]").getAsJsonArray();
        site.markers("w1", "m1", list);
        refreshLibrary(c);
        int x = feet.getX() + 20, y = feet.getY(), z = feet.getZ() - 20;
        clear(x - 1, z - 1, x + 8, z + 8);
        site.clearLog();
        placeSite(c, "w1", new BlockPos(x, y, z));
        refreshLibrary(c);
        c.waitTicks(20);
        Object have = c.computeOnClient(mc -> ((Map<?, ?>) get(MARKERS, null, "HAVE")).get("w1"));
        expect(have instanceof MinetectureApi.Markers m && m.list().size() == 2 && m.rev().equals("m1"), "markers read: " + have);
        aim(c, s, new Vec3(x + 3.5, y + 8, z - 6), new Vec3(x + 3.5, y, z + 3.5));
        c.waitTicks(5);
        int lines = c.computeOnClient(mc -> (int) get(MARKERS, null, "lines"));
        expect(lines > 0, "the markers draw no lines");
        long asked = site.requests("/markers").size();
        refreshLibrary(c);
        expect(site.requests("/markers").size() == asked, "the markers were asked again though they didn't change");
        // Changed on the site: asked again; none left: gone.
        site.markers("w1", "m2", JsonParser.parseString("[{\"name\":\"Hall\",\"box\":[0,0,0,6,3,6]}]").getAsJsonArray());
        refreshLibrary(c);
        c.waitTicks(10);
        Object now = c.computeOnClient(mc -> ((Map<?, ?>) get(MARKERS, null, "HAVE")).get("w1"));
        expect(now instanceof MinetectureApi.Markers m && m.list().size() == 1, "changed markers read: " + now);
        site.markers("w1", "0", new JsonArray());
        refreshLibrary(c);
        c.waitTicks(10);
        expect(c.computeOnClient(mc -> ((Map<?, ?>) get(MARKERS, null, "HAVE")).get("w1")) == null, "markers stay after the site removed them");
        return "2 markers drawn with " + lines + " lines, asked again only when changed, gone when removed";
    }

    // ----------------------------------------------------------------- 9. Update website

    private Schematic savedFile(byte[] body, String name) {
        return read(dir(), name, body);
    }

    private String status(ClientGameTestContext c) {
        return c.computeOnClient(mc -> mc.gui.screen() instanceof MinetectureScreen sc ? String.valueOf(get(MinetectureScreen.class, sc, "status")) : "");
    }

    private String waitSaved(ClientGameTestContext c) {
        for (int k = 0; k < 400; k++) {
            c.waitTick();
            if (!c.computeOnClient(mc -> (boolean) call(WORLD_UPDATE, "saving")) && !status(c).isEmpty()
                    && !status(c).equals(net.minecraft.network.chat.Component.translatable("message.minetecture-link.upload.saving").getString())) break;
        }
        return status(c);
    }

    private void openUpdate(ClientGameTestContext c, String placedId) {
        Object refused = c.computeOnClient(mc -> call(WORLD_UPDATE, null, "start", new Class<?>[] {ShownBuilds.Placed.class}, ShownBuilds.get(placedId).get()));
        expect(refused == null, "Update website refused: " + refused);
        c.runOnClient(mc -> mc.gui.setScreen(new MinetectureScreen(null, MinetectureScreen.View.UPDATE)));
        c.runOnClient(mc -> {
            call(WORLD_UPDATE, "forgetComparison");
            call(WORLD_UPDATE, "compare");
        });
        for (int k = 0; k < 200 && !c.computeOnClient(mc -> (boolean) call(WORLD_UPDATE, "compared")); k++) c.waitTick();
        c.waitTicks(3);
    }

    private int count(ClientGameTestContext c, String kind) {
        return c.computeOnClient(mc -> (int) call(WORLD_UPDATE, null, "count", new Class<?>[] {KIND}, kind(kind)));
    }

    private boolean sends(ClientGameTestContext c, String kind) {
        return c.computeOnClient(mc -> (boolean) call(WORLD_UPDATE, null, "sends", new Class<?>[] {KIND}, kind(kind)));
    }

    private void pressSave(ClientGameTestContext c) {
        c.runOnClient(mc -> call(MinetectureScreen.class, mc.gui.screen(), "saveUpdate", new Class<?>[0]));
        c.waitTicks(3);
    }

    private boolean canUndo(ClientGameTestContext c) {
        return c.computeOnClient(mc -> (boolean) call(WORLD_UPDATE, null, "canUndo", new Class<?>[] {String.class}, "w1"));
    }

    /** Opens the build's own view in the menu. */
    private void openBuildView(ClientGameTestContext c, String placedId) {
        c.runOnClient(mc -> mc.gui.setScreen(new MinetectureScreen(null)));
        c.waitTicks(5);
        c.runOnClient(mc -> {
            var sc = mc.gui.screen();
            Class<?> card = k("app.minetecture.link.client.screen.MinetectureScreen$Card");
            Object open = call(card, null, "placed", new Class<?>[] {ShownBuilds.Placed.class}, ShownBuilds.get(placedId).get());
            put(MinetectureScreen.class, sc, "open", open);
            call(MinetectureScreen.class, sc, "show", new Class<?>[] {MinetectureScreen.View.class}, MinetectureScreen.View.BUILD);
        });
        c.waitTicks(3);
    }

    private AbstractWidget button(ClientGameTestContext c, String label) {
        return c.computeOnClient(mc -> {
            for (var ch : mc.gui.screen().children()) if (ch instanceof AbstractWidget w && w.getMessage().getString().equals(label)) return w;
            return null;
        });
    }

    private void click(ClientGameTestContext c, AbstractWidget w) {
        c.runOnClient(mc -> w.onClick(new MouseButtonEvent(w.getX() + 2, w.getY() + 2, new MouseButtonInfo(0, 0)), false));
    }

    private String updateWebsite(ClientGameTestContext c) {
        site.removeAll();
        byte[] v1 = siteBuild("Website test");
        site.put("w1", "Website test", v1, 7, 4, 7);
        refreshLibrary(c);
        int x = feet.getX() + 20, y = feet.getY(), z = feet.getZ() + 20;
        clear(x - 1, z - 1, x + 8, z + 8);
        // Placed one block low, not pasted: the floor sits in the ground and the player built two bricks inside.
        String pid = placeSite(c, "w1", new BlockPos(x, y - 1, z));
        run(s, "setblock %d %d %d bricks", x + 2, y, z + 2);
        run(s, "setblock %d %d %d bricks", x + 4, y, z + 4);
        aim(c, s, new Vec3(x - 3, y + 4, z - 3), new Vec3(x + 3, y, z + 3));
        Map<String, Integer> before = blockCounts(savedFile(v1, "w1-v1"));
        List<String> out = new ArrayList<>();

        // a. Default switches: only new blocks are sent, and the save keeps every block of the website's.
        openUpdate(c, pid);
        expect(sends(c, "ADDED") && !sends(c, "CHANGED") && !sends(c, "MISSING"), "the default switches aren't add only");
        expect(count(c, "ADDED") >= 2 && count(c, "MISSING") > 0, "counts: added " + count(c, "ADDED") + ", missing " + count(c, "MISSING"));
        List<String> clipped = c.computeOnClient(Gt::clippedLabels), misplaced = c.computeOnClient(mc -> misplaced(mc, MinetectureScreen.class));
        expect(clipped.isEmpty() && misplaced.isEmpty(), "Update website panel at 1280x720, GUI scale 3: " + clipped + " " + misplaced);
        site.clearLog();
        pressSave(c);
        String saved = waitSaved(c);
        List<StandInSite.Request> posts = site.requests("/versions");
        expect(posts.size() == 1, "one press of Save sent " + posts.size() + " save(s): " + saved);
        Map<String, Integer> v2 = blockCounts(savedFile(posts.getFirst().body(), "w1-v2"));
        for (var e : before.entrySet()) {
            expect(v2.getOrDefault(e.getKey(), 0) >= e.getValue(), "the default save lost " + e.getKey() + ": " + v2 + " vs " + before);
        }
        expect(v2.getOrDefault("bricks", 0) == 2, "the default save doesn't add the two bricks: " + v2);
        out.add("default save kept every block and added 2 bricks (" + saved + ")");
        c.runOnClient(mc -> mc.gui.setScreen(null));
        refreshLibrary(c);

        // b. Undo update in the build's view puts the website's blocks back.
        expect(canUndo(c), "no undo after a save");
        openBuildView(c, pid);
        List<String> buildClipped = c.computeOnClient(Gt::clippedLabels);
        AbstractWidget undo = button(c, net.minecraft.network.chat.Component.translatable("screen.minetecture-link.menu.undo_update").getString());
        expect(undo != null, "the build's view has no Undo update button");
        site.clearLog();
        click(c, undo);
        String undone = waitSaved(c);
        List<StandInSite.Request> undoPosts = site.requests("/versions");
        expect(undoPosts.size() == 1, "Undo update sent " + undoPosts.size() + " save(s): " + undone);
        expect("v2".equals(undoPosts.getFirst().baseVersion()), "Undo update was based on " + undoPosts.getFirst().baseVersion() + ", not v2");
        Map<String, Integer> v3 = blockCounts(savedFile(undoPosts.getFirst().body(), "w1-v3"));
        expect(v3.equals(before), "Undo update doesn't restore the same blocks: " + v3 + " vs " + before);
        refreshLibrary(c);
        expect(!canUndo(c), "undo is still offered after undoing");
        out.add("undo restored the same blocks (" + undone + ")");

        // c. Both switches on: the first press asks, the second saves; undo restores it.
        openUpdate(c, pid);
        c.runOnClient(mc -> {
            call(WORLD_UPDATE, null, "toggle", new Class<?>[] {KIND}, kind("CHANGED"));
            call(WORLD_UPDATE, null, "toggle", new Class<?>[] {KIND}, kind("MISSING"));
            call(net.minecraft.client.gui.screens.Screen.class, mc.gui.screen(), "rebuildWidgets", new Class<?>[0]);
        });
        c.waitTicks(3);
        int takes = c.computeOnClient(mc -> (int) call(WORLD_UPDATE, "takesAway"));
        expect(takes > 0, "both switches on, but nothing is taken away");
        site.clearLog();
        pressSave(c);
        String asks = status(c);
        expect(site.requests("/versions").isEmpty(), "the first press saved without asking");
        String yes = net.minecraft.network.chat.Component.translatable("screen.minetecture-link.update.save_sure").getString();
        expect(button(c, yes) != null || c.computeOnClient(mc -> mc.gui.screen().children().stream()
                .anyMatch(ch -> ch instanceof AbstractWidget w && w.getMessage().getString().startsWith("Yes"))), "no second button after the first press: " + asks);
        List<String> askClipped = c.computeOnClient(Gt::clippedLabels);
        pressSave(c);
        String second = waitSaved(c);
        expect(site.requests("/versions").size() == 1, "the second press didn't save once: " + second);
        c.runOnClient(mc -> mc.gui.setScreen(null));
        refreshLibrary(c);
        expect(canUndo(c), "no undo after the second save");
        openBuildView(c, pid);
        site.clearLog();
        click(c, button(c, net.minecraft.network.chat.Component.translatable("screen.minetecture-link.menu.undo_update").getString()));
        waitSaved(c);
        List<StandInSite.Request> undo2 = site.requests("/versions");
        expect(undo2.size() == 1 && blockCounts(savedFile(undo2.getFirst().body(), "w1-v5")).equals(before),
                "undoing the delete-and-replace save doesn't restore the blocks");
        out.add("both switches asked first (" + asks + "), then saved; undo restored it");

        // d. Undo goes away once the website moves on.
        c.runOnClient(mc -> mc.gui.setScreen(null));
        refreshLibrary(c);
        openUpdate(c, pid);
        pressSave(c);
        waitSaved(c);
        c.runOnClient(mc -> mc.gui.setScreen(null));
        refreshLibrary(c);
        boolean u0 = canUndo(c);
        site.build("w1").copyRev++;
        refreshLibrary(c);
        boolean u1 = canUndo(c);
        site.build("w1").copyRev--;
        refreshLibrary(c);
        boolean u2 = canUndo(c);
        site.build("w1").versionNumber++;
        refreshLibrary(c);
        boolean u3 = canUndo(c);
        expect(u0 && !u1 && u2 && !u3, "undo offered: after a save " + u0 + ", copy count +1 " + u1 + ", copy count back " + u2 + ", version +1 " + u3);
        out.add("undo gone once the copy count or version moves on");
        expect(buildClipped.isEmpty() && askClipped.isEmpty(), "labels cut off at 1280x720, GUI scale 3: build view " + buildClipped + ", update panel " + askClipped);
        return String.join("; ", out);
    }

    // ----------------------------------------------------------------- rotating

    private String rotate(ClientGameTestContext c) {
        site.removeAll();
        Map<List<Integer>, String> cells = new LinkedHashMap<>();
        for (int i = 0; i < 5; i++) for (int j = 0; j < 4; j++) cells.put(at(i, 0, j), "stone");
        cells.put(at(0, 1, 0), "oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=false]");
        cells.put(at(1, 1, 0), "oak_log[axis=x]");
        cells.put(at(2, 1, 0), "oak_door[facing=north,half=lower,hinge=right,open=false,powered=false]");
        cells.put(at(2, 2, 0), "oak_door[facing=north,half=upper,hinge=right,open=false,powered=false]");
        cells.put(at(3, 1, 0), "rail[shape=north_south,waterlogged=false]");
        cells.put(at(4, 1, 0), "repeater[delay=2,facing=east,locked=false,powered=false]");
        cells.put(at(0, 1, 2), "hopper[enabled=true,facing=west]");
        cells.put(at(4, 1, 2), "oak_sign[rotation=3,waterlogged=false]");
        cells.put(at(2, 1, 3), "chest[facing=south,type=single,waterlogged=false]");
        Rotation[] named = {Rotation.NONE, Rotation.CLOCKWISE_90, Rotation.CLOCKWISE_180, Rotation.COUNTERCLOCKWISE_90};
        int x = feet.getX() + 30, y = feet.getY(), z = feet.getZ() - 20;
        KeyMapping right = (KeyMapping) get(KEYBINDS, null, "turnRight"), left = (KeyMapping) get(KEYBINDS, null, "turnLeft");
        for (int t = 1; t <= 3; t++) {
            String siteId = "t" + t;
            ShownBuilds.Placed[] now = new ShownBuilds.Placed[1];
            site.put(siteId, "Turn test " + t, litematic(dir(), "Turn test " + t, 5, 3, 4, cells), 5, 3, 4);
            refreshLibrary(c);
            clear(x - 8, z - 8, x + 12, z + 12);
            String id = placeSite(c, siteId, new BlockPos(x, y, z));
            ShownBuild was = shown(c, id);

            // The arrow keys turn it in move mode only, and four turns bring it back.
            c.getInput().pressKey(right);
            c.waitTicks(3);
            expect(shown(c, id).equals(was), "an arrow key turned a build that isn't being moved");
            aim(c, s, new Vec3(x + 2, y + 6, z - 6), new Vec3(x + 2, y, z + 2));
            c.runOnClient(mc -> BuildMove.start(id));
            for (int k = 0; k < 4; k++) c.getInput().pressKey(right);
            waitTurned(c, id, 0);
            ShownBuild around = shown(c, id);
            expect(around.pinX() == x && around.pinZ() == z, "four turns moved the build to " + around.pinX() + "," + around.pinZ());
            for (int k = 0; k < (t == 3 ? 1 : t); k++) c.getInput().pressKey(t == 3 ? left : right);
            waitTurned(c, id, t);
            c.runOnClient(mc -> {
                now[0] = ShownBuilds.get(id).get();
                BuildMove.finish(mc);
            });
            ShownBuild build = now[0].build();
            BlockPos pin = new BlockPos(build.pinX(), build.pinY(), build.pinZ());
            Rotation by = named[t];

            // Left click after more turns puts it back the way it was.
            c.runOnClient(mc -> {
                mc.mouseHandler.grabMouse();
                BuildMove.start(id);
            });
            c.getInput().pressKey(right);
            waitTurned(c, id, (t + 1) & 3);
            c.getInput().pressKey(o -> o.keyAttack);
            c.waitTicks(3);
            ShownBuild back = shown(c, id);
            expect(back.pinX() == pin.getX() && back.pinZ() == pin.getZ() && back.schematic() == build.schematic(), "left click didn't undo a turn");

            // Pasted, every block stands where Minecraft's own structure rotation puts it, turned the same way.
            settle(c);
            c.runOnClient(mc -> CreativePaste.start(ShownBuilds.get(id).get().build()));
            for (int k = 0; k < 400 && c.computeOnClient(mc -> CreativePaste.running()); k++) c.waitTick();
            inStep(c, s, pin.offset(-8, 0, -8), pin.offset(8, 4, 8));
            settle(c);
            List<String> wrong = new ArrayList<>();
            for (var cell : cells.entrySet()) {
                BlockPos from = new BlockPos(cell.getKey().get(0), cell.getKey().get(1), cell.getKey().get(2));
                BlockPos to = pin.offset(StructureTemplate.transform(from, Mirror.NONE, by, BlockPos.ZERO));
                String want = text(state(cell.getValue()).rotate(by)), is = text(block(s, to));
                if (!want.equals(is)) wrong.add(want + " is " + is);
            }
            expect(wrong.isEmpty(), "turned " + t + ": " + wrong);
            expect(quads(c, id) == 0, "turned " + t + ": ghosts stay after the paste");

            // A marker on a corner follows.
            int turns = t;
            Vec3 mark = c.computeOnClient(mc -> (Vec3) call(k("app.minetecture.link.client.render.BuildMarkers"), null, "at",
                    new Class<?>[] {int.class, int.class, ShownBuild.class, int.class, double.class}, 4, 2, build, turns, 0.0));
            BlockPos markAt = pin.offset(StructureTemplate.transform(new BlockPos(4, 0, 2), Mirror.NONE, by, BlockPos.ZERO));
            expect(mark.x == markAt.getX() + 0.5 && mark.z == markAt.getZ() + 0.5, "a marker at " + mark + " isn't at " + markAt);

            // Update website with a bigger area: the website's build gets the new blocks turned back, and keeps the rest.
            BlockPos inside = pin.offset(StructureTemplate.transform(new BlockPos(3, 2, 2), Mirror.NONE, by, BlockPos.ZERO));
            run(s, "setblock %d %d %d bricks", inside.getX(), inside.getY(), inside.getZ());
            int[] bx = c.computeOnClient(mc -> app.minetecture.link.client.input.Keybinds.buildRange(build, GhostView.Axis.X));
            int[] bz = c.computeOnClient(mc -> app.minetecture.link.client.input.Keybinds.buildRange(build, GhostView.Axis.Z));
            BlockPos outside = new BlockPos(bx[1] + 2, y, bz[0] - 1);
            run(s, "setblock %d %d %d oak_stairs[facing=north]", outside.getX(), outside.getY(), outside.getZ());
            c.waitTicks(3);
            c.runOnClient(mc -> {
                expect(call(WORLD_UPDATE, null, "start", new Class<?>[] {ShownBuilds.Placed.class}, ShownBuilds.get(id).get()) == null, "update refused");
                mc.player.setXRot(0);
                mc.player.setYRot(-90); // East, then north.
                Selection.onScroll(mc, 1);
                Selection.onScroll(mc, 1);
                mc.player.setYRot(180);
                Selection.onScroll(mc, 1);
                mc.gui.setScreen(new MinetectureScreen(null, MinetectureScreen.View.UPDATE));
                call(WORLD_UPDATE, "compare");
            });
            for (int k = 0; k < 200 && !c.computeOnClient(mc -> (boolean) call(WORLD_UPDATE, "compared")); k++) c.waitTick();
            c.waitTicks(3);
            expect(count(c, "ADDED") == 2 && count(c, "CHANGED") == 0 && count(c, "MISSING") == 0, "turned " + t + ", to send: added "
                    + count(c, "ADDED") + ", changed " + count(c, "CHANGED") + ", missing " + count(c, "MISSING"));
            site.clearLog();
            pressSave(c);
            String saved = waitSaved(c);
            List<StandInSite.Request> posts = site.requests("/versions");
            expect(posts.size() == 1, "turned " + t + ": " + posts.size() + " saves: " + saved);
            Map<List<Integer>, String> want = new HashMap<>();
            cells.forEach((cell, block) -> want.put(cell, text(state(block))));
            want.put(at(3, 2, 2), "bricks");
            Rotation undo = named[(4 - t) & 3];
            BlockPos out = StructureTemplate.transform(outside.subtract(pin), Mirror.NONE, undo, BlockPos.ZERO);
            want.put(at(out.getX(), out.getY(), out.getZ()), text(state("oak_stairs[facing=north]").rotate(undo)));
            Map<List<Integer>, String> got = new HashMap<>();
            var region = savedFile(posts.getFirst().body(), siteId + "-v2").regions().getFirst();
            for (int i = 0; i < region.sizeX(); i++) for (int h = 0; h < region.sizeY(); h++) for (int j = 0; j < region.sizeZ(); j++) {
                String block = region.blockAt(i, h, j);
                if (!block.equals("minecraft:air")) got.put(at(region.x() + i, region.y() + h, region.z() + j), text(state(block)));
            }
            expect(got.equals(want), "turned " + t + ", the website got " + got + ", not " + want);
            c.runOnClient(mc -> mc.gui.setScreen(null));
            refreshLibrary(c);
            settle(c);
            // The website's new version comes back turned the same way, and fits the world.
            expect(c.computeOnClient(mc -> ShownBuilds.get(id).get().turns()) == turns && quads(c, id) == 0,
                    "turned " + t + ": after saving, " + quads(c, id) + " ghost quads");

            // Saved with the world and read back.
            Class<?> pins = k("app.minetecture.link.client.pins.PinStore");
            c.runOnClient(mc -> {
                call(pins, "flush");
                ShownBuilds.clear();
                call(pins, null, "restore", new Class<?>[] {net.minecraft.client.Minecraft.class, String.class}, mc, get(pins, null, "lastKey"));
            });
            for (int k = 0; k < 100 && c.computeOnClient(mc -> ShownBuilds.placed().isEmpty()); k++) c.waitTick();
            ShownBuilds.Placed read = c.computeOnClient(mc -> ShownBuilds.placed().getFirst());
            expect(read.turns() == t && read.build().pinX() == pin.getX() && read.build().pinZ() == pin.getZ(), "read back as " + read.turns() + " turns");
            settle(c);
            expect(quads(c, read.id()) == 0, "read back, " + quads(c, read.id()) + " ghost quads");
            clearPins(c);
        }
        return "1, 2 and 3 turns: placed as Minecraft turns a structure, sent back unturned, read back";
    }

    private static void waitTurned(ClientGameTestContext c, String id, int turns) {
        for (int k = 0; k < 100 && c.computeOnClient(mc -> ShownBuilds.get(id).get().turns()) != turns; k++) c.waitTick();
        c.waitTicks(3);
        int is = c.computeOnClient(mc -> ShownBuilds.get(id).get().turns());
        expect(is == turns, "the build is turned " + is + " times, not " + turns);
    }

    // ----------------------------------------------------------------- 10. agent changes

    private String liveAgent(ClientGameTestContext c) {
        site.removeAll();
        site.put("w1", "Website test", siteBuild("Website test"), 7, 4, 7);
        refreshLibrary(c);
        int x = feet.getX() + 20, y = feet.getY(), z = feet.getZ() - 20;
        clear(x - 1, z - 1, x + 10, z + 10);
        String pid = placeSite(c, "w1", new BlockPos(x, y, z));
        // An agent works on it: each run makes the copy one wider.
        Map<List<Integer>, String> cells = new HashMap<>();
        for (int i = 0; i < 9; i++) for (int j = 0; j < 7; j++) cells.put(at(i, 0, j), "stone");
        cells.put(at(8, 1, 3), "glass");
        StandInSite.Build b = site.build("w1");
        b.file = litematic(dir(), "Website test agent", 9, 4, 7, cells);
        b.copyRev = 1;
        site.activity("w1", "working");
        // The mod asks again only when the menu opens or the game gets focus back, and not within 3 s of the last ask.
        waitMs(c, 3_500);
        site.clearLog();
        c.runOnClient(mc -> call(ACTIVITY, "refresh"));
        String size = null;
        for (int k = 0; k < 300; k++) {
            c.waitTick();
            size = c.computeOnClient(mc -> ShownBuilds.get(pid).map(p -> size(p.build().schematic())).orElse("gone"));
            if (size.equals("9x4x7")) break;
        }
        expect("9x4x7".equals(size), "the placed build didn't follow the agent's run: " + size);
        ShownBuild now = shown(c, pid);
        expect(now.pinX() == x && now.pinY() == y && now.pinZ() == z, "the build moved when it was updated");
        long copies = site.requests("/copy").size();
        // Nothing changes: no new copy is fetched.
        waitMs(c, 8_000);
        long again = site.requests("/copy").stream().filter(r -> r.status() == 200).count();
        expect(again == 1, "an unchanged build was fetched again: " + site.requests("/copy").stream().map(r -> r.path() + " " + r.status()).toList());
        expect(!site.requests("/activity").isEmpty(), "the activity wasn't asked while an agent works");
        // The agent stops: after the next answer, the mod asks only every 30 s, not every 10 s.
        site.activity("w1", null);
        long asks = site.requests("/activity").size();
        for (int k = 0; k < 300 && site.requests("/activity").size() == asks; k++) c.waitTick();
        expect(site.requests("/activity").size() > asks, "the activity wasn't asked again within 15 s while an agent works");
        waitMs(c, 1_000);
        site.clearLog();
        waitMs(c, 14_000);
        List<String> after = site.log().stream().map(r -> r.method() + " " + r.path()).toList();
        expect(after.isEmpty(), "within 14 s after the agent stopped, the mod asked " + after);
        return "the copy followed the run in place (" + copies + " copy request(s)); asks slowed down once the agent stopped";
    }

    // ----------------------------------------------------------------- 11. select, resize, upload

    private String selectUpload(ClientGameTestContext c) {
        site.removeAll();
        int x = feet.getX() - 20, y = feet.getY(), z = feet.getZ() - 4;
        clear(x - 3, z - 3, x + 6, z + 6);
        run(s, "fill %d %d %d %d %d %d oak_planks", x, y, z, x + 2, y + 1, z + 2);
        run(s, "setblock %d %d %d glass", x + 1, y + 2, z + 1);
        c.waitTicks(3);
        c.runOnClient(mc -> {
            Selection.start();
            mc.mouseHandler.grabMouse();
        });
        // Left click sets the first corner, right click the second, on the blocks themselves.
        aim(c, s, new Vec3(x + 0.5, y + 5, z - 2.5), new Vec3(x + 0.5, y + 0.5, z));
        c.getInput().pressKey(o -> o.keyAttack);
        c.waitTicks(3);
        aim(c, s, new Vec3(x + 2.5, y + 5, z - 2.5), new Vec3(x + 2.5, y + 2, z + 2.5));
        c.getInput().pressKey(o -> o.keyUse);
        c.waitTicks(3);
        expect(c.computeOnClient(mc -> Selection.complete()), "corners not set: " + c.computeOnClient(mc -> Selection.first() + " " + Selection.second()));
        String first = c.computeOnClient(mc -> Selection.sizeX() + "x" + Selection.sizeY() + "x" + Selection.sizeZ());
        expect(first.equals("3x2x3"), "the corners make " + first + ", not 3x2x3");
        expect(block(s, new BlockPos(x, y + 2, z)).isAir() && solid(s, new BlockPos(x - 3, y, z - 3), new BlockPos(x + 6, y + 3, z + 6)) == 19,
                "clicks while selecting broke or placed blocks");
        // Look up and scroll: the top grows by one.
        aim(c, s, new Vec3(x + 1.5, y + 1, z - 1.5), new Vec3(x + 1.5, y + 9, z - 1.2));
        c.getInput().scroll(1);
        c.waitTicks(3);
        String grown = c.computeOnClient(mc -> Selection.sizeX() + "x" + Selection.sizeY() + "x" + Selection.sizeZ());
        expect(grown.equals("3x3x3"), "scrolling up made the area " + grown + ", not 3x3x3");
        // Enter opens the upload view; upload it.
        c.getInput().pressKey((KeyMapping) get(KEYBINDS, null, "uploadSelection"));
        c.waitTicks(5);
        expect(c.computeOnClient(mc -> mc.gui.screen() instanceof MinetectureScreen sc
                && get(MinetectureScreen.class, sc, "view") == MinetectureScreen.View.UPLOAD), "Enter didn't open the upload view");
        List<String> clipped = c.computeOnClient(Gt::clippedLabels);
        site.clearLog();
        c.runOnClient(mc -> call(MinetectureScreen.class, mc.gui.screen(), "upload", new Class<?>[] {String.class}, "Game test house"));
        for (int k = 0; k < 200; k++) {
            c.waitTick();
            if (!c.computeOnClient(mc -> mc.gui.screen() instanceof MinetectureScreen sc && (boolean) get(MinetectureScreen.class, sc, "uploading"))) break;
        }
        c.waitTicks(20);
        List<StandInSite.Request> ups = site.log().stream().filter(r -> r.method().equals("POST") && r.path().equals("/api/mod/builds")).toList();
        expect(ups.size() == 1, "the upload sent " + ups.size() + " build(s); status " + status(c));
        Schematic up = savedFile(ups.getFirst().body(), "uploaded");
        expect(size(up).equals("3x3x3"), "the uploaded build is " + size(up) + ", not the selected 3x3x3");
        Map<String, Integer> blocks = blockCounts(up);
        expect(blocks.getOrDefault("oak_planks", 0) == 18 && blocks.getOrDefault("glass", 0) == 1, "the uploaded blocks are " + blocks);
        String pinned = placedSite(c, "up1");
        expect(pinned != null, "the uploaded build isn't pinned where it was taken");
        ShownBuild at = shown(c, pinned);
        expect(at.pinX() == x && at.pinY() == y && at.pinZ() == z, "the uploaded build is pinned at " + at.pinX() + "," + at.pinY() + "," + at.pinZ());
        expect(clipped.isEmpty(), "labels cut off in the upload view: " + clipped);
        return "3x2x3 from two clicks, 3x3x3 after a scroll, uploaded as \"Game test house\" and pinned in place";
    }
}
