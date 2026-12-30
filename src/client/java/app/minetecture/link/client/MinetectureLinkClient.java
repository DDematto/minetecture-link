package app.minetecture.link.client;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.client.command.MinetectureCommands;
import app.minetecture.link.client.input.Keybinds;
import net.fabricmc.api.ClientModInitializer;
import app.minetecture.link.client.render.GhostRenderer;

/**
 * Where the mod starts. Fabric calls {@link #onInitializeClient()} once, while
 * the game is loading, because fabric.mod.json lists this class under the
 * "client" entrypoint.
 *
 * <p>Keep this method short: it only asks each part of the mod to register
 * itself. The work lives in the packages next to this class.
 */
public class MinetectureLinkClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        MinetectureLink.LOGGER.info("Minetecture Link is loading");

        // Debug Command Register
        MinetectureCommands.register();

        Keybinds.register();
        // Ghost blocks drawn in the world.
        GhostRenderer.register();
        // TODO (Phase 2): register the HUD status line (see hud).
    }
}
