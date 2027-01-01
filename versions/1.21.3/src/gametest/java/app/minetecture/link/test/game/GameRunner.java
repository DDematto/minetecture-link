package app.minetecture.link.test.game;

import app.minetecture.link.gametest.MinetectureGameTest;
import app.minetecture.link.test.SmokeTest;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;

import java.util.List;

/** Plays the tests on their own thread once the game has started, then closes the game. */
public final class GameRunner implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(client -> ClientGameTestContext.ticked());
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            Thread thread = new Thread(() -> play(client), "Game test");
            thread.setDaemon(true);
            thread.start();
        });
    }

    private static void play(Minecraft client) {
        try {
            ClientGameTestContext game = new ClientGameTestContext(client);
            for (FabricClientGameTest test : List.of(new SmokeTest(), new MinetectureGameTest())) test.runTest(game);
            client.execute(client::stop);
        } catch (Throwable e) {
            e.printStackTrace();
            Runtime.getRuntime().halt(1);
        }
    }
}
