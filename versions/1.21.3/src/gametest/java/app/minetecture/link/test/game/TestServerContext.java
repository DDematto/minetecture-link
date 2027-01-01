package app.minetecture.link.test.game;

import net.minecraft.server.MinecraftServer;

import java.util.function.Consumer;
import java.util.function.Function;

/** The server of the world a test plays in. */
public final class TestServerContext {
    private final MinecraftServer server;

    TestServerContext(MinecraftServer server) {
        this.server = server;
    }

    public void runCommand(String command) {
        runOnServer(server -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command));
    }

    public void runOnServer(Consumer<MinecraftServer> action) {
        server.submit(() -> action.accept(server)).join();
    }

    public <T> T computeOnServer(Function<MinecraftServer, T> question) {
        return server.submit(() -> question.apply(server)).join();
    }
}
