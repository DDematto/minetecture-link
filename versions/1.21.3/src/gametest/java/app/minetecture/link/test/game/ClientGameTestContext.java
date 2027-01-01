package app.minetecture.link.test.game;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/** What a test does in the game: wait, look and take pictures. */
public final class ClientGameTestContext {
    private static final Object TICK = new Object();
    private static long ticks;
    private final Minecraft client;
    private final TestInput input;

    ClientGameTestContext(Minecraft client) {
        this.client = client;
        input = new TestInput(this, client);
    }

    static void ticked() {
        synchronized (TICK) {
            ticks++;
            TICK.notifyAll();
        }
    }

    /** Waits for the client and the server in turn: on a slow machine the client alone runs ahead. */
    public void waitTicks(int count) {
        for (int i = 0; i < count; i++) {
            waitForClient();
            waitForServer();
        }
    }

    private void waitForClient() {
        synchronized (TICK) {
            long until = ticks + 1;
            while (ticks < until) {
                try {
                    TICK.wait();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
    }

    /** One server tick, or a moment when the game is paused. */
    private void waitForServer() {
        MinecraftServer server = client.getSingleplayerServer();
        if (server == null || !server.isReady()) return;
        int before = server.getTickCount();
        for (int i = 0; i < 50 && server.getTickCount() == before; i++) LockSupport.parkNanos(5_000_000);
    }

    public void waitTick() {
        waitTicks(1);
    }

    void waitFor(String what, BooleanSupplier done) {
        for (int i = 0; i < 1200; i++) {
            if (computeOnClient(client -> done.getAsBoolean())) return;
            waitTicks(1);
        }
        throw new AssertionError("Waited too long for " + what);
    }

    public void runOnClient(Consumer<Minecraft> action) {
        client.submit(() -> action.accept(client)).join();
    }

    public <T> T computeOnClient(Function<Minecraft, T> question) {
        return client.submit(() -> question.apply(client)).join();
    }

    public WorldBuilder worldBuilder() {
        return new WorldBuilder(this, client);
    }

    public TestInput getInput() {
        return input;
    }

    public Path takeScreenshot(String name) {
        waitTicks(2);
        return computeOnClient(client -> {
            Path file = client.gameDirectory.toPath().resolve("screenshots").resolve(name + ".png");
            try (NativeImage picture = Screenshot.takeScreenshot(client.getMainRenderTarget())) {
                Files.createDirectories(file.getParent());
                picture.writeToFile(file);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return file;
        });
    }
}
