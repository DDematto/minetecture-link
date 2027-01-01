package app.minetecture.link.client.render;

import app.minetecture.link.client.move.BuildMove;
import app.minetecture.link.client.select.Selection;
import app.minetecture.link.settings.Settings;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * Names the ghost block you look at, with its states (facing, half and so on),
 * above the hotbar. Can be turned off in the menu's settings.
 */
public final class GhostInfo {

    private static EasyPlace.Ghost shown;
    private static int ticks;

    private GhostInfo() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(GhostInfo::tick);
    }

    private static void tick(Minecraft client) {
        if (!Settings.ghostInfo() || client.player == null || client.gui.screen() != null
                || BuildMove.active() || Selection.active()) { // Their hints use the same spot.
            shown = null;
            return;
        }
        ticks++;
        if (ticks % 2 != 0) return; // Ten times a second is plenty.
        EasyPlace.Ghost ghost = EasyPlace.ghostInView(client);
        if (ghost == null) {
            shown = null;
            return;
        }
        // Again now and then while you keep looking, as the hotbar text fades.
        if (ghost.equals(shown) && ticks % 40 != 0) return;
        shown = ghost;
        client.player.sendOverlayMessage(text(ghost));
    }

    /** What looking at the nearest ghost says, or null when there is none in view. */
    public static String textInView(Minecraft client) {
        EasyPlace.Ghost ghost = EasyPlace.ghostInView(client);
        return ghost == null ? null : text(ghost).getString();
    }

    private static Component text(EasyPlace.Ghost ghost) {
        if (ghost.wanted().isAir()) return Component.translatable("message.minetecture-link.should_be_empty");
        Component name = describe(ghost.wanted(), ghost.actual());
        // Something else is there: its own look stays, so say what the build wants instead.
        boolean missing = BuildComparison.colorFor(ghost.wanted(), ghost.actual()) == BuildComparison.PLACE_COLOR;
        return missing ? name : Component.translatable("message.minetecture-link.should_be", name);
    }

    /** A block's name and states. When the right block is there but set wrong, only the states that differ. */
    static Component describe(BlockState state, BlockState actual) {
        boolean turned = actual.is(state.getBlock());
        MutableComponent text = state.getBlock().getName().copy();
        StringBuilder states = new StringBuilder();
        for (Property<?> property : state.getProperties()) {
            if (turned ? state.getValue(property).equals(actual.getValue(property))
                    : property.getName().equals("waterlogged") || valueOf(state, property).equals("false")) continue;
            if (property.getName().equals("level") && state.getBlock() instanceof LiquidBlock) continue;
            if (!states.isEmpty()) states.append(", ");
            states.append(property.getName()).append(' ').append(valueOf(state, property));
        }
        if (!states.isEmpty()) text.append(Component.literal("  " + states).withStyle(ChatFormatting.GRAY));
        return text;
    }

    private static <T extends Comparable<T>> String valueOf(BlockState state, Property<T> property) {
        return property.getName(state.getValue(property));
    }
}
