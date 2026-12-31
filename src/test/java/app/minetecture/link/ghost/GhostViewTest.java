package app.minetecture.link.ghost;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GhostViewTest {

    @BeforeEach
    void reset() {
        GhostView.reset();
    }

    @Test
    void showsEverythingAtFirst() {
        assertTrue(GhostView.showsLayer(1, 2, 3));
        assertEquals("All layers", GhostView.describe());
    }

    @Test
    void pageUpFromAllShowsTheLayerYouStandOnThenMoves() {
        GhostView.moveLayer(1, 64);
        assertTrue(GhostView.showsLayer(0, 64, 0));
        assertFalse(GhostView.showsLayer(0, 65, 0));
        GhostView.moveLayer(1, 64);
        assertTrue(GhostView.showsLayer(0, 65, 0));
        assertFalse(GhostView.showsLayer(0, 64, 0));
        assertEquals("Layer Y 65 only", GhostView.describe());
    }

    @Test
    void belowAndAboveAlongX() {
        GhostView.nextAxis(10); // Y to Z
        GhostView.nextAxis(10); // Z to X
        assertEquals(GhostView.Axis.X, GhostView.axis());
        GhostView.nextMode(10); // ALL to ONLY
        GhostView.nextMode(10); // ONLY to BELOW
        assertTrue(GhostView.showsLayer(10, 0, 0));
        assertTrue(GhostView.showsLayer(9, 99, 0));
        assertFalse(GhostView.showsLayer(11, 0, 0));
        GhostView.nextMode(10); // BELOW to ABOVE
        assertTrue(GhostView.showsLayer(11, 0, 0));
        assertFalse(GhostView.showsLayer(9, 0, 0));
    }

    @Test
    void hidesBlockTypesWhateverTheirState() {
        int before = GhostView.version();
        GhostView.toggleBlock("minecraft:oak_stairs[facing=east]");
        assertNotEquals(before, GhostView.version());
        assertTrue(GhostView.blockHidden("minecraft:oak_stairs[facing=north]"));
        assertTrue(GhostView.blockHidden("oak_stairs"));
        assertFalse(GhostView.blockHidden("minecraft:stone"));
        GhostView.toggleBlock("oak_stairs");
        assertFalse(GhostView.blockHidden("minecraft:oak_stairs"));
    }

    @Test
    void hidesRegionsAndAPinResetsEverything() {
        GhostView.toggleRegion("Roof");
        GhostView.toggleVisible();
        assertTrue(GhostView.regionHidden("Roof"));
        assertFalse(GhostView.visible());
        GhostView.reset();
        assertFalse(GhostView.regionHidden("Roof"));
        assertTrue(GhostView.visible());
    }
}
