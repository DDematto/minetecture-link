package app.minetecture.link.ghost;

import app.minetecture.link.schematic.Schematic;
import app.minetecture.link.schematic.SchematicRegion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShownBuildsTest {

    private static Schematic build(String name) {
        SchematicRegion region = new SchematicRegion("Main", 0, 0, 0, 2, 2, 2,
                List.of("minecraft:air", "minecraft:stone"), new long[] {0xFFL});
        return new Schematic(name, List.of(region));
    }

    @BeforeEach
    void clear() {
        ShownBuilds.clear();
    }

    @Test
    void oneShownBuildIsShownAsItIs() {
        ShownBuild hut = new ShownBuild(build("Hut"), 10, 64, 10);
        ShownBuilds.place(hut, "hut.litematic", null);
        assertEquals(hut, ShownBuilds.current().orElseThrow());
    }

    @Test
    void severalShownBuildsAreJoinedWhereEachSits() {
        String hut = ShownBuilds.place(new ShownBuild(build("Hut"), 10, 64, 10), "hut.litematic", null);
        ShownBuilds.place(new ShownBuild(build("Tower"), 110, 70, -40), "tower.litematic", null);
        ShownBuild joined = ShownBuilds.current().orElseThrow();
        // Measured from the newest build's corner; the hut's region sits 100 west, 6 down, 50 south of it.
        assertEquals(110, joined.pinX());
        assertEquals(2, joined.schematic().regions().size());
        SchematicRegion hutRegion = joined.schematic().regions().get(1);
        assertEquals(-100, hutRegion.x());
        assertEquals(-6, hutRegion.y());
        assertEquals(50, hutRegion.z());
        assertTrue(hutRegion.name().startsWith(hut + "/"));

        ShownBuilds.setOn(hut, false);
        assertEquals("Tower", ShownBuilds.current().orElseThrow().schematic().name());
    }

    @Test
    void theSameFilePlacedAgainReplacesTheOldOne() {
        ShownBuilds.place(new ShownBuild(build("Hut"), 0, 64, 0), "hut.litematic", null);
        ShownBuilds.place(new ShownBuild(build("Hut"), 5, 64, 5), "hut.litematic", null);
        assertEquals(1, ShownBuilds.placed().size());
        assertEquals(5, ShownBuilds.placed().getFirst().build().pinX());
    }

    @Test
    void nothingShownWhenEveryBuildIsOff() {
        String id = ShownBuilds.place(new ShownBuild(build("Hut"), 0, 64, 0), "hut.litematic", null);
        ShownBuilds.setOn(id, false);
        assertFalse(ShownBuilds.current().isPresent());
        assertEquals(1, ShownBuilds.placed().size());
    }
}
