package app.minetecture.link.client.input;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.client.screen.MinetectureScreen;
import app.minetecture.link.client.select.Selection;
import app.minetecture.link.client.select.UploadScreen;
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

/**
 * The mod's keybinds. They live in Minecraft's own Controls screen under
 * "Minetecture", so players can rebind them there.
 *
 * <p>Default keys:
 * <ul>
 *   <li>K: open the Minetecture menu</li>
 *   <li>H: show or hide ghosts</li>
 *   <li>Page Up and Page Down: move the shown layer up or down one block</li>
 *   <li>Home: all layers, one layer, layers below, layers above</li>
 *   <li>End: count layers along X, Y or Z</li>
 *   <li>Enter: upload the selected area, while selecting</li>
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

        ClientTickEvents.END_CLIENT_TICK.register(Keybinds::tick);
    }

    private static KeyMapping key(String name, int defaultKey, KeyMapping.Category category) {
        return KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.minetecture-link." + name, InputConstants.Type.KEYBOARD, defaultKey, category));
    }

    private static void tick(Minecraft client) {
        while (openMenu.consumeClick()) {
            if (client.player == null) continue;
            client.gui.setScreen(new MinetectureScreen(client.gui.screen()));
        }
        while (uploadSelection.consumeClick()) {
            if (client.player == null || !Selection.active()) continue;
            client.gui.setScreen(new UploadScreen(null));
        }
        while (toggleGhosts.consumeClick()) {
            if (client.player == null || ShownBuilds.current().isEmpty()) continue;
            GhostView.toggleVisible();
            say(client);
        }
        while (layerUp.consumeClick()) {
            if (client.player == null || ShownBuilds.current().isEmpty()) continue;
            GhostView.moveLayer(1, playerLayer(client));
            say(client);
        }
        while (layerDown.consumeClick()) {
            if (client.player == null || ShownBuilds.current().isEmpty()) continue;
            GhostView.moveLayer(-1, playerLayer(client));
            say(client);
        }
        while (layerMode.consumeClick()) {
            if (client.player == null || ShownBuilds.current().isEmpty()) continue;
            GhostView.nextMode(playerLayer(client));
            say(client);
        }
        while (layerAxis.consumeClick()) {
            if (client.player == null || ShownBuilds.current().isEmpty()) continue;
            BlockPos at = client.player.blockPosition();
            GhostView.nextAxis(switch (GhostView.axis()) {
                case X -> at.getY(); // Y comes next.
                case Y -> at.getZ();
                case Z -> at.getX();
            });
            say(client);
        }
    }

    /** The lowest and highest world coordinate the build covers along an axis. */
    private static int[] buildRange(ShownBuild shown, GhostView.Axis axis) {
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
        // Keep the layer inside the build, so a step never lands on an empty view.
        ShownBuilds.current().ifPresent(shown -> {
            int[] range = buildRange(shown, GhostView.axis());
            GhostView.clampLayer(range[0], range[1]);
        });
        client.player.sendOverlayMessage(Component.literal(GhostView.describe()));
    }
}
