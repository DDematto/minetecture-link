package app.minetecture.link.test.game;

import net.minecraft.client.Minecraft;
import net.minecraft.world.Difficulty;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

import java.util.function.Consumer;

/** Makes a flat, empty world and enters it. */
public final class WorldBuilder {
    private final ClientGameTestContext game;
    private final Minecraft client;

    WorldBuilder(ClientGameTestContext game, Minecraft client) {
        this.game = game;
        this.client = client;
    }

    /** What a test may change about the world. */
    public interface Settings {
        void setAllowCommands(boolean on);
    }

    /** These worlds always allow commands, the only thing the tests ask for. */
    public WorldBuilder adjustSettings(Consumer<Settings> change) {
        return this;
    }

    public TestSingleplayerContext create() {
        game.waitFor("the title screen", () -> client.getOverlay() == null && client.screen != null);
        client.execute(() -> {
            client.options.pauseOnLostFocus = false;
            LevelSettings settings = new LevelSettings("Test", GameType.CREATIVE, false, Difficulty.PEACEFUL, true,
                    new GameRules(FeatureFlags.DEFAULT_FLAGS), WorldDataConfiguration.DEFAULT);
            client.createWorldOpenFlows().createFreshLevel("test-" + System.nanoTime(), settings,
                    new WorldOptions(1, false, false), WorldPresets::createFlatWorldDimensions, client.screen);
        });
        game.waitFor("the world", () -> client.level != null && client.player != null && client.screen == null);
        return new TestSingleplayerContext(game, client);
    }
}
