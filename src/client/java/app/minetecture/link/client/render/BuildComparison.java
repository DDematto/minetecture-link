package app.minetecture.link.client.render;

import app.minetecture.link.MinetectureLink;
import app.minetecture.link.ghost.ShownBuild;
import app.minetecture.link.schematic.SchematicRegion;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** What one block of a build needs, compared with the world, and the color that says so. */
public final class BuildComparison {

    // Ghost colors, as AARRGGBB. They are solid here: the opacity slider makes them see-through.
    static final int PLACE_COLOR = 0xFF80C8FF;       // blue: nothing here yet
    static final int WRONG_STATE_COLOR = 0xFFFFA040; // orange: right block, wrong state
    static final int REPLACE_COLOR = 0xFFB060FF;     // purple: a block goes here, but not this one
    static final int REMOVE_COLOR = 0xFFFF4040;      // red: nothing goes here

    /** Used instead of a color when the world is already right, so nothing is drawn. */
    static final int NO_GHOST = 0;

    /** Each palette read, for as long as its build is in use, so moving or joining builds is free. */
    private static final Map<List<String>, BlockState[]> PALETTES = new WeakHashMap<>();

    private BuildComparison() {
    }

    /**
     * Every region's palette as Minecraft's own block states instead of text.
     *
     * <p>Block states can be compared with ==. Text can't: a file may list the same
     * properties in another order, which would make a correct block look wrong.
     */
    public static List<BlockState[]> palettesOf(ShownBuild shown) {
        List<BlockState[]> palettes = new ArrayList<>();
        synchronized (PALETTES) {
            for (SchematicRegion region : shown.schematic().regions()) {
                palettes.add(PALETTES.computeIfAbsent(region.palette(), BuildComparison::parse));
            }
        }
        return palettes;
    }

    private static BlockState[] parse(List<String> palette) {
        BlockState[] states = new BlockState[palette.size()];
        for (int i = 0; i < states.length; i++) {
            try {
                states[i] = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, palette.get(i), false).blockState();
            } catch (CommandSyntaxException e) {
                // This game doesn't know the block, for example one from another mod.
                // It stays null, which colorFor() handles.
                MinetectureLink.LOGGER.warn("Unknown block in a build: {}", palette.get(i));
            }
        }
        return states;
    }

    /**
     * Properties the game changes on its own: leaves count their distance to a log, plants grow,
     * wires and plates carry power. A player can't choose them, so they never make a block wrong.
     */
    private static final Set<String> CHANGES_ITSELF = Set.of("persistent", "distance", "age", "stage", "power", "powered",
            "triggered", "tilt", "sculk_sensor_phase", "shrieking", "vault_state", "trial_spawner_state", "moisture");

    /** Whether the world's block is what the build wants, as far as a player can choose. */
    public static boolean same(BlockState wanted, BlockState actual) {
        if (wanted == actual) return true;
        if (!actual.is(wanted.getBlock())) return false;
        for (Property<?> property : wanted.getProperties()) {
            if (!wanted.getValue(property).equals(actual.getValue(property))
                    && !CHANGES_ITSELF.contains(property.getName())) return false;
        }
        return true;
    }

    /**
     * What still needs doing at one spot, as a ghost color.
     *
     * @param wanted the build's block, or null when this game doesn't know it
     * @param actual the block in the world now
     * @return the color, or {@link #NO_GHOST} when the spot is already right
     */
    static int colorFor(BlockState wanted, BlockState actual) {
        // A chunk that hasn't arrived yet reads as void air: unknown, so no ghost until it does.
        if (actual.is(Blocks.VOID_AIR)) return NO_GHOST;
        if (wanted == null) {
            // The right block can't be placed in this game, so accept any stand-in.
            return actual.isAir() ? PLACE_COLOR : NO_GHOST;
        }
        if (wanted.is(Blocks.STRUCTURE_VOID)) return NO_GHOST; // "Leave what's there alone."
        if (wanted.isAir()) {
            // Water, lava, grass, flowers and snow don't count as in the way. Without this,
            // dredging a river or clearing a meadow would fill the screen with red.
            return actual.isAir() || actual.canBeReplaced() ? NO_GHOST : REMOVE_COLOR;
        }
        if (same(wanted, actual)) {
            return NO_GHOST;
        }
        if (actual.isAir() || (actual.canBeReplaced() && !actual.is(wanted.getBlock()))) {
            return PLACE_COLOR; // Placing here just replaces the water or grass.
        }
        return actual.is(wanted.getBlock()) ? WRONG_STATE_COLOR : REPLACE_COLOR;
    }
}
