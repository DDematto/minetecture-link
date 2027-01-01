package app.minetecture.link.test.game;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Options;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Method;
import java.util.function.Function;

/** Presses keys and turns the mouse wheel. */
public final class TestInput {
    private final ClientGameTestContext game;
    private final Minecraft client;

    TestInput(ClientGameTestContext game, Minecraft client) {
        this.game = game;
        this.client = client;
    }

    public void pressKey(int key) {
        press(InputConstants.Type.KEYSYM.getOrCreate(key));
    }

    public void pressKey(KeyMapping key) {
        press(KeyBindingHelper.getBoundKeyOf(key));
    }

    public void pressKey(Function<Options, KeyMapping> which) {
        pressKey(which.apply(client.options));
    }

    public void holdKey(Function<Options, KeyMapping> which) {
        InputConstants.Key key = KeyBindingHelper.getBoundKeyOf(which.apply(client.options));
        game.runOnClient(client -> send(key, GLFW.GLFW_PRESS));
    }

    public void releaseKey(Function<Options, KeyMapping> which) {
        InputConstants.Key key = KeyBindingHelper.getBoundKeyOf(which.apply(client.options));
        game.runOnClient(client -> send(key, GLFW.GLFW_RELEASE));
    }

    public void scroll(double amount) {
        game.runOnClient(client -> {
            try {
                Method scroll = MouseHandler.class.getDeclaredMethod("onScroll", long.class, double.class, double.class);
                scroll.setAccessible(true);
                scroll.invoke(client.mouseHandler, client.getWindow().getWindow(), 0.0, amount);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        });
    }

    private void press(InputConstants.Key key) {
        // In one go: a slow machine plays several ticks at once, which would make it a long press.
        game.runOnClient(client -> {
            send(key, GLFW.GLFW_PRESS);
            send(key, GLFW.GLFW_RELEASE);
        });
        game.waitTicks(1);
    }

    private void send(InputConstants.Key key, int action) {
        if (key.getType() == InputConstants.Type.KEYSYM) {
            client.keyboardHandler.keyPress(client.getWindow().getWindow(), key.getValue(), 0, action, 0);
        } else {
            KeyMapping.set(key, action == GLFW.GLFW_PRESS);
            if (action == GLFW.GLFW_PRESS) KeyMapping.click(key);
        }
    }
}
