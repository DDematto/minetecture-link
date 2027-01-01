package app.minetecture.link.test.game;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;

/** The world a test plays in. */
public final class TestSingleplayerContext implements AutoCloseable {
    private final ClientGameTestContext game;
    private final TestServerContext server;

    TestSingleplayerContext(ClientGameTestContext game, Minecraft client) {
        this.game = game;
        server = new TestServerContext(client.getSingleplayerServer());
    }

    public TestServerContext getServer() {
        return server;
    }

    /** Leaves the world, which saves it and stops its server. */
    @Override
    public void close() {
        game.runOnClient(client -> {
            client.level.disconnect();
            client.disconnect(new TitleScreen());
        });
    }
}
