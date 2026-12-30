package app.minetecture.link.client.input;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.client.screen.MinetectureScreen;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

/**
 * The mod's keybinds. They live in Minecraft's own Controls screen under
 * "Minetecture", so players can rebind them there.
 *
 * <p>Default keys:
 * <ul>
 *   <li>K: open the Minetecture menu</li>
 *   <li>(planned) H: show or hide ghosts, U: upload selection, ...</li>
 * </ul>
 *
 * <p>Names shown in Controls come from assets/minetecture-link/lang/en_us.json.
 */
public final class Keybinds {
    private static KeyMapping openMenu;

    public static void register() {
        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MinetectureLink.MOD_ID, "main"));

        openMenu = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.minetecture-link.open_menu", InputConstants.Type.KEYBOARD, InputConstants.KEY_K, category));

        ClientTickEvents.END_CLIENT_TICK.register((client) -> {
            while (openMenu.consumeClick()) {
                if (client.player == null) continue;

                client.gui.setScreen(new MinetectureScreen(client.gui.screen()));
            }
        });

    }

}
