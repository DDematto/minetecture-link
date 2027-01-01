package app.minetecture.link.client;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

/** Messages to the player. Up to Minecraft 1.21.11 both kinds were one method with a flag. */
public final class Say {

    private Say() {
    }

    public static void overlay(LocalPlayer player, Component message) {
        player.displayClientMessage(message, true);
    }

    public static void chat(LocalPlayer player, Component message) {
        player.displayClientMessage(message, false);
    }
}
