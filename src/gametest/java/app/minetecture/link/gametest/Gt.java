package app.minetecture.link.gametest;

import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.LitematicaReader;
import app.minetecture.link.schematic.LitematicaWriter;
import app.minetecture.link.schematic.Schematic;
import app.minetecture.link.schematic.SchematicRegion;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Small helpers for the game tests: reflection into the mod, test builds, aiming and counting. */
final class Gt {

    private Gt() {
    }

    static final Class<?> GHOST_SECTIONS = k("app.minetecture.link.client.render.GhostSections");
    static final Class<?> LIBRARY = k("app.minetecture.link.client.screen.Library");
    static final Class<?> WORLD_UPDATE = k("app.minetecture.link.client.screen.WorldUpdate");
    static final Class<?> KIND = k("app.minetecture.link.client.screen.WorldUpdate$Kind");
    static final Class<?> KEYBINDS = k("app.minetecture.link.client.input.Keybinds");
    static final Class<?> ACTIVITY = k("app.minetecture.link.client.screen.ActivityWatch");
    static final Class<?> MARKERS = k("app.minetecture.link.client.render.BuildMarkers");

    // ----------------------------------------------------------------- checks

    static void expect(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    // ----------------------------------------------------------------- reflection

    static Class<?> k(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    static Object get(Class<?> owner, Object target, String name) {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(owner.getSimpleName() + "." + name, e);
        }
    }

    static void put(Class<?> owner, Object target, String name, Object value) {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(owner.getSimpleName() + "." + name, e);
        }
    }

    static Object call(Class<?> owner, Object target, String name, Class<?>[] types, Object... args) {
        try {
            Method m = owner.getDeclaredMethod(name, types);
            m.setAccessible(true);
            return m.invoke(target, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw new IllegalStateException(owner.getSimpleName() + "." + name + " threw", e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(owner.getSimpleName() + "." + name, e);
        }
    }

    static Object call(Class<?> owner, String name) {
        return call(owner, null, name, new Class<?>[0]);
    }

    static Object kind(String name) {
        for (Object k : KIND.getEnumConstants()) if (k.toString().equals(name)) return k;
        throw new IllegalArgumentException(name);
    }

    // ----------------------------------------------------------------- blocks and builds

    static BlockState state(String text) {
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, text, false).blockState();
        } catch (Exception e) {
            throw new IllegalArgumentException(text, e);
        }
    }

    static String text(BlockState state) {
        return BlockStateParser.serialize(state).replace("minecraft:", "");
    }

    static List<Integer> at(int x, int y, int z) {
        return List.of(x, y, z);
    }

    /** A one-region .litematic of the given size from (x, y, z) to block text; the rest is air. */
    static byte[] litematic(Path folder, String name, int sx, int sy, int sz, Map<List<Integer>, String> cells) {
        List<String> palette = new ArrayList<>(List.of("minecraft:air"));
        int[] blocks = new int[sx * sy * sz];
        for (var e : cells.entrySet()) {
            String s = BlockStateParser.serialize(state(e.getValue()));
            int i = palette.indexOf(s);
            if (i < 0) {
                palette.add(s);
                i = palette.size() - 1;
            }
            List<Integer> p = e.getKey();
            blocks[(p.get(1) * sz + p.get(2)) * sx + p.get(0)] = i;
        }
        try {
            Files.createDirectories(folder);
            Path file = folder.resolve(name.replaceAll("\\W", "") + ".litematic");
            LitematicaWriter.write(file, name, "Game test", SharedConstants.getCurrentVersion().dataVersion().version(),
                    sx, sy, sz, palette, blocks);
            return Files.readAllBytes(file);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static Schematic read(Path folder, String name, byte[] file) {
        try {
            Files.createDirectories(folder);
            Path p = folder.resolve(name + ".litematic");
            Files.write(p, file);
            return LitematicaReader.read(p);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** How many of each block a build has, without air. */
    static Map<String, Integer> blockCounts(Schematic schematic) {
        Map<String, Integer> out = new TreeMap<>();
        for (SchematicRegion r : schematic.regions()) {
            for (int x = 0; x < Math.abs(r.sizeX()); x++)
                for (int y = 0; y < Math.abs(r.sizeY()); y++)
                    for (int z = 0; z < Math.abs(r.sizeZ()); z++) {
                        String block = r.blockAt(x, y, z);
                        if (!SchematicRegion.isAir(block)) out.merge(block.replace("minecraft:", ""), 1, Integer::sum);
                    }
        }
        return out;
    }

    static String size(Schematic schematic) {
        SchematicRegion r = schematic.regions().getFirst();
        return Math.abs(r.sizeX()) + "x" + Math.abs(r.sizeY()) + "x" + Math.abs(r.sizeZ());
    }

    // ----------------------------------------------------------------- ghosts

    /** Ghost quads a placed build has in its meshes now: 0 when nothing is left to place, -1 when not drawn. */
    @SuppressWarnings("unchecked")
    /** The quads of a build that was just placed: waits a moment for the first, as a slow machine starts on them late. */
    static int firstQuads(ClientGameTestContext c, String placedId) {
        int n = quads(c, placedId);
        for (int k = 0; k < 60 && n <= 0; k++) {
            c.waitTick();
            n = quads(c, placedId);
        }
        settle(c);
        return quads(c, placedId);
    }

    static int quads(ClientGameTestContext c, String placedId) {
        return c.computeOnClient(mc -> {
            Map<String, Object> parts = (Map<String, Object>) get(GHOST_SECTIONS, null, "PARTS");
            Object part = parts.get(placedId);
            if (part == null) return -1;
            Map<Long, Object> sections = (Map<Long, Object>) get(part.getClass(), part, "sections");
            int n = 0;
            for (Object s : sections.values()) {
                n += (int) get(s.getClass(), s, "texturedCount") + (int) get(s.getClass(), s, "plainCount");
            }
            return n;
        });
    }

    static boolean settled(ClientGameTestContext c) {
        return c.computeOnClient(mc -> (boolean) call(GHOST_SECTIONS, "settled"));
    }

    /** Waits until every ghost section is meshed and uploaded. */
    static void settle(ClientGameTestContext c) {
        // A slow machine plays several ticks for each frame, and ghosts only start on a frame.
        waitMs(c, 250);
        c.waitTicks(3);
        for (int k = 0; k < 400 && !settled(c); k++) c.waitTick();
        c.waitTicks(2);
    }

    static String place(ClientGameTestContext c, Schematic schematic, int x, int y, int z) {
        String id = c.computeOnClient(mc -> ShownBuilds.place(new ShownBuild(schematic, x, y, z), null, null));
        settle(c);
        return id;
    }

    static void clearPins(ClientGameTestContext c) {
        c.runOnClient(mc -> {
            for (var p : new ArrayList<>(ShownBuilds.placed())) ShownBuilds.remove(p.id());
        });
        c.waitTicks(3);
    }

    static ShownBuild shown(ClientGameTestContext c, String placedId) {
        return c.computeOnClient(mc -> ShownBuilds.get(placedId).map(ShownBuilds.Placed::build).orElse(null));
    }

    static String placedSite(ClientGameTestContext c, String siteId) {
        return c.computeOnClient(mc -> ShownBuilds.placed().stream().filter(p -> siteId.equals(p.siteId()))
                .findFirst().map(ShownBuilds.Placed::id).orElse(null));
    }

    // ----------------------------------------------------------------- the world and the player

    static void run(TestServerContext s, String format, Object... args) {
        s.runCommand(String.format(Locale.ROOT, format, args));
    }

    static BlockState block(TestServerContext s, BlockPos pos) {
        return s.computeOnServer(sv -> sv.overworld().getBlockState(pos));
    }

    /** Blocks that aren't air in a box, counted on the server. */
    static int solid(TestServerContext s, BlockPos a, BlockPos b) {
        return s.computeOnServer(sv -> {
            int n = 0;
            for (BlockPos p : BlockPos.betweenClosed(a, b)) if (!sv.overworld().getBlockState(p).isAir()) n++;
            return n;
        });
    }

    /** Puts the player's eye at {@code eye}, looking at {@code target}, on both sides. */
    static void aim(ClientGameTestContext c, TestServerContext s, Vec3 eye, Vec3 target) {
        Vec3 d = target.subtract(eye);
        float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
        run(s, "tp @a %.4f %.4f %.4f %.3f %.3f", eye.x, eye.y - 1.62, eye.z, yaw, pitch);
        c.waitTicks(2);
        c.runOnClient(mc -> {
            mc.player.snapTo(eye.x, eye.y - mc.player.getEyeHeight(), eye.z, yaw, pitch);
            mc.player.setDeltaMovement(0, 0, 0);
            if (mc.player.getAbilities().mayfly) { // Stay there, not fall into the block to place.
                mc.player.getAbilities().flying = true;
                mc.player.onUpdateAbilities();
            }
        });
        c.waitTicks(2);
        // Until the client confirms the teleport, the server ignores clicks.
        for (int k = 0; k < 100 && s.computeOnServer(Gt::teleporting); k++) c.waitTick();
        BlockPos at = BlockPos.containing(target);
        if (inStep(c, s, at.offset(-1, -1, -1), at.offset(1, 1, 1)) > 0) settle(c);
    }

    /** Waits until the client's blocks in a box are the server's, and says how many ticks that took: a slow machine gets chunks late. */
    static int inStep(ClientGameTestContext c, TestServerContext s, BlockPos from, BlockPos to) {
        for (int k = 0; k < 600; k++) {
            List<BlockState> server = s.computeOnServer(sv -> blocks(sv.overworld(), from, to));
            if (c.computeOnClient(mc -> blocks(mc.level, from, to)).equals(server)) return k;
            c.waitTick();
        }
        throw new AssertionError("the client never got the blocks near " + from.toShortString());
    }

    private static List<BlockState> blocks(net.minecraft.world.level.Level level, BlockPos from, BlockPos to) {
        List<BlockState> out = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(from, to)) out.add(level.getBlockState(p));
        return out;
    }

    private static boolean teleporting(MinecraftServer server) {
        try {
            var field = ServerGamePacketListenerImpl.class.getDeclaredField("awaitingPositionFromClient");
            field.setAccessible(true);
            for (var player : server.getPlayerList().getPlayers()) if (field.get(player.connection) != null) return true;
            return false;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** Turns the player's head only, as a player turning the mouse. */
    static void turn(ClientGameTestContext c, Vec3 target) {
        c.runOnClient(mc -> {
            Vec3 d = target.subtract(mc.player.getEyePosition());
            mc.player.setYRot((float) Math.toDegrees(Math.atan2(-d.x, d.z)));
            mc.player.setXRot((float) -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z))));
        });
    }

    static void fly(ClientGameTestContext c, TestServerContext s) {
        s.runCommand("gamemode creative @a");
        c.runOnClient(mc -> {
            mc.player.getAbilities().flying = true;
            mc.player.onUpdateAbilities();
        });
        s.runOnServer(sv -> {
            var p = sv.getPlayerList().getPlayers().getFirst();
            p.getAbilities().flying = true;
            p.onUpdateAbilities();
        });
    }

    /** One right click, as a player makes it. */
    static void useOnce(ClientGameTestContext c) {
        c.getInput().pressKey(o -> o.keyUse);
        waitMs(c, 250);
        c.waitTicks(3);
    }

    static void waitMs(ClientGameTestContext c, long ms) {
        long until = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < until) c.waitTick();
    }

    // ----------------------------------------------------------------- the menu

    /** Each widget of the open screen whose label doesn't fit, as "label (needs a of b px)". */
    static List<String> clippedLabels(Minecraft mc) {
        List<String> out = new ArrayList<>();
        var font = mc.font;
        for (var child : mc.gui.screen().children()) {
            if (!(child instanceof AbstractWidget w)) continue;
            String label = w.getMessage().getString();
            if (label.isEmpty()) continue;
            int room;
            try {
                Object style = get(w.getClass(), w, "style");
                Object icon = get(w.getClass(), w, "icon");
                String st = String.valueOf(style);
                room = st.equals("ROW") ? w.getWidth() - 6 : st.equals("SWITCH") ? w.getWidth() - 28
                        : w.getWidth() - 4 - (icon != null ? 12 : 0);
            } catch (IllegalStateException e) {
                room = w.getWidth() - 8; // A vanilla widget.
            }
            if (font.width(label) > room) out.add(label + " (needs " + font.width(label) + " of " + room + " px)");
        }
        return out;
    }

    /** Widgets outside the panel or on top of each other. */
    static List<String> misplaced(Minecraft mc, Class<?> screenClass) {
        var sc = mc.gui.screen();
        int px = (int) get(screenClass, sc, "px"), py = (int) get(screenClass, sc, "py"),
                pw = (int) get(screenClass, sc, "pw"), ph = (int) get(screenClass, sc, "ph");
        List<AbstractWidget> ws = new ArrayList<>();
        for (var ch : sc.children()) if (ch instanceof AbstractWidget w) ws.add(w);
        List<String> out = new ArrayList<>();
        for (AbstractWidget a : ws) {
            if (a.getX() < px || a.getY() < py || a.getX() + a.getWidth() > px + pw || a.getY() + a.getHeight() > py + ph) {
                out.add(a.getMessage().getString() + " outside the panel");
            }
            for (AbstractWidget b : ws) {
                if (a != b && ws.indexOf(a) < ws.indexOf(b) && a.getX() < b.getX() + b.getWidth() && b.getX() < a.getX() + a.getWidth()
                        && a.getY() < b.getY() + b.getHeight() && b.getY() < a.getY() + a.getHeight()) {
                    out.add(a.getMessage().getString() + " overlaps " + b.getMessage().getString());
                }
            }
        }
        return out;
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }
}
