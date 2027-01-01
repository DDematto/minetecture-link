package app.minetecture.link.client;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.client.command.MinetectureCommands;
import app.minetecture.link.client.input.Keybinds;
import app.minetecture.link.client.move.BuildMove;
import app.minetecture.link.client.paste.CreativePaste;
import app.minetecture.link.client.pins.PinStore;
import app.minetecture.link.client.render.BuildMarkers;
import app.minetecture.link.client.render.GhostInfo;
import app.minetecture.link.client.render.GhostRenderer;
import app.minetecture.link.client.screen.ActivityWatch;
import app.minetecture.link.client.screen.WorldUpdate;
import app.minetecture.link.client.select.AreaCapture;
import app.minetecture.link.settings.Settings;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;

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

        // Commands for testing, in a development copy of the game only.
        MinetectureCommands.register();

        Keybinds.register();
        // Ghost blocks drawn in the world.
        GhostRenderer.register();
        GhostInfo.register();
        BuildMarkers.register();
        // Creative paste with /fill, from the menu.
        CreativePaste.register();
        BuildMove.register();
        // Pins come back per world after a restart.
        PinStore.register();
        // Reading a selected area for upload, a little each tick.
        AreaCapture.register();
        WorldUpdate.register();
        ActivityWatch.register();
        // Settings changed in an open menu are kept if the game quits.
        ClientLifecycleEvents.CLIENT_STOPPING
                .register(client -> {
                    Settings.saveNow();
                    PinStore.flush();
                });
    }
}
