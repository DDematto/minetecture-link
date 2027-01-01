package app.minetecture.link.schematic;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LitematicaEditorTest {

    private static final String SIGN = "minecraft:oak_sign[rotation=0]", CHEST = "minecraft:chest[facing=east]";

    @TempDir
    Path tempDir;
    private Path source, target;

    /** A 2 x 2 x 2 build: stone, a sign at (1, 0, 0), a chest at (0, 1, 1), and one entity. */
    @BeforeEach
    void write() throws IOException {
        source = tempDir.resolve("in.litematic");
        target = tempDir.resolve("out.litematic");
        LitematicaWriter.write(source, "Hut", "", 4000, 2, 2, 2,
                List.of("minecraft:air", "minecraft:stone", SIGN, CHEST), new int[] {1, 2, 1, 1, 0, 0, 3, 0});
        CompoundTag root = NbtIo.readCompressed(source, NbtAccounter.unlimitedHeap());
        CompoundTag region = region(root);
        ListTag tiles = new ListTag();
        tiles.add(tile(1, 0, 0, "sign"));
        tiles.add(tile(0, 1, 1, "chest"));
        region.put("TileEntities", tiles);
        ListTag pos = new ListTag();
        for (double d : new double[] {0.5, 1.25, 1.5}) pos.add(DoubleTag.valueOf(d));
        CompoundTag entity = new CompoundTag();
        entity.put("Pos", pos);
        ListTag entities = new ListTag();
        entities.add(entity);
        region.put("Entities", entities);
        root.putString("Kept", "yes");
        NbtIo.writeCompressed(root, source);
    }

    @Test
    void growsPastTheLowCornerAndKeepsEverythingInPlace() throws IOException {
        SchematicRegion before = LitematicaReader.read(source).regions().getFirst();
        // One block west and two north, one up: 3 x 3 x 4. A new block in the new corner, and stone where the sign was.
        int sign = (0 * 4 + 2) * 3 + 2;
        LitematicaEditor.apply(source, target, before, new LitematicaEditor.Edit(1, 0, 2, 3, 3, 4,
                List.of("minecraft:oak_log[axis=x]"), new int[] {0, sign}, new int[] {-1, 1}));

        SchematicRegion after = LitematicaReader.read(target).regions().getFirst();
        assertEquals(List.of(-1, 0, -2, 3, 3, 4),
                List.of(after.x(), after.y(), after.z(), after.sizeX(), after.sizeY(), after.sizeZ()));
        assertEquals("minecraft:oak_log[axis=x]", after.blockAt(0, 0, 0));
        assertEquals("minecraft:stone", after.blockAt(2, 0, 2));
        assertEquals("minecraft:air", after.blockAt(0, 2, 3));
        for (int y = 0; y < 2; y++) {
            for (int z = 0; z < 2; z++) {
                for (int x = 0; x < 2; x++) {
                    if (x == 1 && y == 0 && z == 0) continue; // The sign, changed above.
                    assertEquals(before.blockAt(x, y, z), after.blockAt(x + 1, y, z + 2));
                }
            }
        }

        CompoundTag root = NbtIo.readCompressed(target, NbtAccounter.unlimitedHeap());
        ListTag tiles = region(root).getListOrEmpty("TileEntities");
        assertEquals(1, tiles.size()); // The sign's text went with the sign.
        CompoundTag chest = tiles.getCompoundOrEmpty(0);
        assertEquals(List.of("chest", 1, 1, 3), List.of(chest.getStringOr("id", ""),
                chest.getIntOr("x", -1), chest.getIntOr("y", -1), chest.getIntOr("z", -1)));
        ListTag pos = region(root).getListOrEmpty("Entities").getCompoundOrEmpty(0).getListOrEmpty("Pos");
        assertEquals(List.of(1.5, 1.25, 3.5), List.of(pos.getDoubleOr(0, 0), pos.getDoubleOr(1, 0), pos.getDoubleOr(2, 0)));
        assertEquals("yes", root.getStringOr("Kept", ""));
        assertEquals(6, root.getCompoundOrEmpty("Metadata").getLongOr("TotalBlocks", 0));
    }

    @Test
    void refusesAFileThatChangedSince() throws IOException {
        SchematicRegion before = LitematicaReader.read(source).regions().getFirst();
        LitematicaWriter.write(source, "Hut", "", 4000, 2, 2, 2,
                List.of("minecraft:air", "minecraft:stone", SIGN, CHEST), new int[] {1, 2, 1, 1, 1, 0, 3, 0});
        assertThrows(LitematicaEditor.StaleException.class, () -> LitematicaEditor.apply(source, target, before,
                new LitematicaEditor.Edit(0, 0, 0, 2, 2, 2, List.of(), new int[] {0}, new int[] {0})));
        assertFalse(Files.exists(target));
    }

    @Test
    void findsEmptyRows() throws IOException {
        SchematicRegion region = LitematicaReader.read(source).regions().getFirst();
        assertEquals(List.of(false, false, true, false, true), List.of(region.isFirstEntry(0, 0, 0, 2),
                region.isFirstEntry(1, 0, 1, 1), region.isFirstEntry(0, 1, 0, 2), region.isFirstEntry(0, 1, 1, 2),
                region.isFirstEntry(1, 1, 1, 1)));
    }

    private static CompoundTag region(CompoundTag root) {
        return root.getCompoundOrEmpty("Regions").getCompoundOrEmpty("Hut");
    }

    private static CompoundTag tile(int x, int y, int z, String id) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("x", x);
        tag.putInt("y", y);
        tag.putInt("z", z);
        tag.putString("id", id);
        return tag;
    }
}
