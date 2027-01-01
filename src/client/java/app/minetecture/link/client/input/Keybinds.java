package app.minetecture.link.client.input;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.client.move.BuildMove;
import app.minetecture.link.client.screen.MinetectureScreen;
import app.minetecture.link.client.screen.WorldUpdate;
import app.minetecture.link.client.select.Selection;
import app.minetecture.link.ghost.GhostView;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.ghost.ShownBuilds;
import app.minetecture.link.schematic.SchematicRegion;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.Optional;

/**
 * The mod's keybinds. They live in Minecraft's own Controls screen under
 * "Minetecture", so players can rebind them there.
 *
 * <p>Default keys:
 * <ul>
 *   <li>K: open the Minetecture menu</li>
 *   <li>H: show or hide ghosts</li>
 *   <li>Page Up and Page Down: move the shown layer up or down one block (not in All, which the settings change)</li>
 *   <li>Home: all layers, one layer, layers below, layers above</li>
 *   <li>End: count layers along X, Y or Z</li>
 *   <li>Left and right arrow: turn the build being moved</li>
 *   <li>Enter: finish: name and upload the selected area, update a build from it, or end moving a build</li>
 * </ul>
 *
 * <p>Names shown in Controls come from assets/minetecture-link/lang/en_us.json.
 */
public final class Keybinds {
    private static KeyMapping openMenu;
    private static KeyMapping toggleGhosts;
    private static KeyMapping layerUp;
    private static KeyMapping layerDown;
    private static KeyMapping layerMode;
    private static KeyMapping layerAxis;
    private static KeyMapping uploadSelection;
    private static KeyMapping turnLeft;
    private static KeyMapping turnRight;

    private Keybinds() {
    }

    public static void register() {
        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MinetectureLink.MOD_ID, "main"));

        openMenu = key("open_menu", InputConstants.KEY_K, category);
        toggleGhosts = key("toggle_ghosts", InputConstants.KEY_H, category);
        layerUp = key("layer_up", InputConstants.KEY_PAGEUP, category);
        layerDown = key("layer_down", InputConstants.KEY_PAGEDOWN, category);
        layerMode = key("layer_mode", InputConstants.KEY_HOME, category);
        layerAxis = key("layer_axis", InputConstants.KEY_END, category);
        uploadSelection = key("upload_selection", InputConstants.KEY_RETURN, category);
        turnLeft = key("turn_left", InputConstants.KEY_LEFT, category);
        turnRight = key("turn_right", InputConstants.KEY_RIGHT, category);

        ClientTickEvents.END_CLIENT_TICK.register(Keybinds::tick);
    }

    private static KeyMapping key(String name, int defaultKey, KeyMapping.Category category) {
        return KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.minetecture-link." + name, InputConstants.Type.KEYBOARD, defaultKey, category));
    }

    /** The build the layer was last kept inside, so walking to another build moves the layer into it. */
    private static ShownBuild layerBuild;

    private static void tick(Minecraft client) {
        if (client.player != null && GhostView.mode() != GhostView.LayerMode.ALL) {
            ShownBuild nearest = nearestBuild().orElse(null);
            if (nearest != layerBuild) {
                layerBuild = nearest;
                keepLayerInBuild();
            }
        }
        while (openMenu.consumeClick()) {
            if (client.player == null) continue;
            client.gui.setScreen(new MinetectureScreen(client.gui.screen()));
        }
        while (uploadSelection.consumeClick()) {
            if (BuildMove.finish(client)) continue;
            if (client.player == null || !Selection.active()) continue;
            client.gui.setScreen(new MinetectureScreen(null,
                    WorldUpdate.active() ? MinetectureScreen.View.UPDATE : MinetectureScreen.View.UPLOAD));
        }
        while (turnLeft.consumeClick()) BuildMove.turn(-1);
        while (turnRight.consumeClick()) BuildMove.turn(1);
        while (toggleGhosts.consumeClick()) {
            if (client.player == null || ShownBuilds.current().isEmpty()) continue;
            GhostView.toggleVisible();
            say(client);
        }
        while (layerUp.consumeClick()) {
            if (client.player == null || ShownBuilds.current().isEmpty()) continue;
            stepLayer(client, 1);
            say(client);
        }
        while (layerDown.consumeClick()) {
            if (client.player == null || ShownBuilds.current().isEmpty()) continue;
            stepLayer(client, -1);
            say(client);
        }
        while (layerMode.consumeClick()) {
            if (client.player == null || ShownBuilds.current().isEmpty()) continue;
            nextLayerMode(client);
            say(client);
        }
        while (layerAxis.consumeClick()) {
            if (client.player == null || ShownBuilds.current().isEmpty()) continue;
            nextLayerAxis(client);
            say(client);
        }
    }

    /** Moves the shown layer by some blocks, as Page Up and Page Down do. */
    public static void stepLayer(Minecraft client, int steps) {
        if (client.player == null) return;
        GhostView.moveLayer(steps, playerLayer(client));
        keepLayerInBuild();
    }

    /** All layers, one layer, layers below, layers above, as Home does. */
    public static void nextLayerMode(Minecraft client) {
        if (client.player == null) return;
        GhostView.nextMode(playerLayer(client));
        keepLayerInBuild();
    }

    /** Counts layers along the next axis, as End does, starting where the player stands. */
    public static void nextLayerAxis(Minecraft client) {
        if (client.player == null) return;
        BlockPos at = client.player.blockPosition();
        GhostView.nextAxis(switch (GhostView.axis()) {
            case X -> at.getY(); // Y comes next.
            case Y -> at.getZ();
            case Z -> at.getX();
        });
        keepLayerInBuild();
    }

    /** Keeps the layer inside the build, so a step never lands on an empty view. */
    private static void keepLayerInBuild() {
        nearestBuild().ifPresent(shown -> {
            int[] range = buildRange(shown, GhostView.axis());
            GhostView.clampLayer(range[0], range[1]);
        });
    }

    /**
     * The shown build nearest the player, so layers step through the build you are
     * working on rather than the box around every shown build.
     */
    public static Optional<ShownBuild> nearestBuild() {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) return ShownBuilds.current();
        BlockPos at = client.player.blockPosition();
        ShownBuild best = null;
        long bestDistance = Long.MAX_VALUE;
        for (ShownBuilds.Placed placed : ShownBuilds.placed()) {
            if (!placed.on()) continue;
            long distance = 0;
            for (GhostView.Axis axis : GhostView.Axis.values()) {
                int[] range = buildRange(placed.build(), axis);
                int p = switch (axis) {
                    case X -> at.getX();
                    case Y -> at.getY();
                    case Z -> at.getZ();
                };
                long gap = p < range[0] ? range[0] - p : p > range[1] ? p - range[1] : 0;
                distance += gap * gap;
            }
            if (distance < bestDistance) {
                bestDistance = distance;
                best = placed.build();
            }
        }
        return best == null ? ShownBuilds.current() : Optional.of(best);
    }

    /** The lowest and highest world coordinate the build covers along an axis. */
    public static int[] buildRange(ShownBuild shown, GhostView.Axis axis) {
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (SchematicRegion region : shown.schematic().regions()) {
            int pin, offset, size;
            switch (axis) {
                case X -> { pin = shown.pinX(); offset = region.x(); size = region.sizeX(); }
                case Y -> { pin = shown.pinY(); offset = region.y(); size = region.sizeY(); }
                default -> { pin = shown.pinZ(); offset = region.z(); size = region.sizeZ(); }
            }
            int low = pin + offset + Math.min(0, size + 1);
            min = Math.min(min, low);
            max = Math.max(max, low + Math.abs(size) - 1);
        }
        return min > max ? new int[] {0, 0} : new int[] {min, max};
    }

    /** Where the player stands, counted along the current layer axis. */
    private static int playerLayer(Minecraft client) {
        BlockPos at = client.player.blockPosition();
        return switch (GhostView.axis()) {
            case X -> at.getX();
            case Y -> at.getY();
            case Z -> at.getZ();
        };
    }

    private static void say(Minecraft client) {
        client.player.sendOverlayMessage(Component.literal(GhostView.describe()));
    }
}
