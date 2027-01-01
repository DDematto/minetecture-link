package app.minetecture.link.schematic;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/**
 * Changes blocks in a one-region .litematic and can make its box bigger, and leaves
 * everything else in the file alone: sign text, chest contents, entities and any
 * fields the mod doesn't know.
 *
 * <p>Every block keeps its place counted from the build's corner. When the box grows
 * past its low side, the region's Position goes down by as much, so a build pinned in
 * a world, and the website's markers, still fit.
 */
public final class LitematicaEditor {

    /** Most memory one file may unpack to, the same as {@link LitematicaReader}'s. */
    private static final long MAX_UNPACKED_BYTES = 64L * 1024 * 1024;
    private static final int MAX_DEPTH = 512;

    private LitematicaEditor() {
    }

    /**
     * The new box and what changes in it.
     *
     * @param growX  how far the low side moves out; 0 when it stays. See also growY, growZ
     * @param sizeX  the new box's size, all of it. See also sizeY, sizeZ
     * @param added  block states the file's palette may not have yet
     * @param cells  the changed blocks, as indexes into the new box in y, then z, then x order
     * @param values what each one becomes: an index into the file's palette, or -1 - i for
     *               {@code added.get(i)}
     */
    public record Edit(int growX, int growY, int growZ, int sizeX, int sizeY, int sizeZ,
                       List<String> added, int[] cells, int[] values) {
    }

    /**
     * Writes {@code source} with the edit applied to {@code target}.
     *
     * @param expected the region the edit was worked out from; when the file holds other
     *                 blocks now, nothing is written
     * @throws StaleException when the file isn't the one the edit was made for
     */
    public static void apply(Path source, Path target, SchematicRegion expected, Edit edit) throws IOException {
        CompoundTag root = NbtIo.readCompressed(source, new NbtAccounter(MAX_UNPACKED_BYTES, MAX_DEPTH));
        CompoundTag regions = root.getCompoundOrEmpty("Regions");
        if (regions.keySet().size() != 1) throw new StaleException();
        CompoundTag region = regions.getCompoundOrEmpty(regions.keySet().iterator().next());
        ListTag palette = region.getListOrEmpty("BlockStatePalette");
        long[] states = region.getLongArray("BlockStates").orElse(new long[0]);
        CompoundTag size = region.getCompoundOrEmpty("Size"), position = region.getCompoundOrEmpty("Position");
        if (palette.size() != expected.palette().size() || !Arrays.equals(states, expected.blockStates())
                || size.getIntOr("x", 0) != expected.sizeX() || size.getIntOr("y", 0) != expected.sizeY()
                || size.getIntOr("z", 0) != expected.sizeZ()) {
            throw new StaleException();
        }

        int oldX = Math.abs(expected.sizeX()), oldY = Math.abs(expected.sizeY()), oldZ = Math.abs(expected.sizeZ());
        long volume = (long) edit.sizeX() * edit.sizeY() * edit.sizeZ();
        if (edit.growX() < 0 || edit.growY() < 0 || edit.growZ() < 0 || volume > Integer.MAX_VALUE
                || edit.growX() + oldX > edit.sizeX() || edit.growY() + oldY > edit.sizeY() || edit.growZ() + oldZ > edit.sizeZ()) {
            throw new IOException("The new box doesn't hold the build");
        }

        int first = palette.size();
        for (String state : edit.added()) palette.add(LitematicaWriter.stateTag(state));
        int air = -1;
        for (int i = 0; i < palette.size() && air < 0; i++) {
            if (SchematicRegion.isAir(palette.getCompoundOrEmpty(i).getStringOr("Name", ""))) air = i;
        }
        if (air < 0) {
            air = palette.size();
            palette.add(LitematicaWriter.stateTag("minecraft:air"));
        }

        int[] blocks = new int[(int) volume];
        if (air != 0) Arrays.fill(blocks, air);
        for (int y = 0; y < oldY; y++) {
            for (int z = 0; z < oldZ; z++) {
                int at = cell(edit, edit.growX(), y + edit.growY(), z + edit.growZ());
                for (int x = 0; x < oldX; x++) blocks[at + x] = expected.paletteIndexAt(x, y, z);
            }
        }
        for (int i = 0; i < edit.cells().length; i++) {
            int value = edit.values()[i];
            blocks[edit.cells()[i]] = value >= 0 ? value : first - 1 - value;
        }

        // What a chest holds or a sign says belongs to that block: it goes when the block does.
        ListTag kept = new ListTag();
        ListTag tiles = region.getListOrEmpty("TileEntities");
        for (int i = 0; i < tiles.size(); i++) {
            CompoundTag tile = tiles.getCompoundOrEmpty(i);
            int x = tile.getIntOr("x", 0), y = tile.getIntOr("y", 0), z = tile.getIntOr("z", 0);
            if (x >= 0 && y >= 0 && z >= 0 && x < oldX && y < oldY && z < oldZ) {
                int now = blocks[cell(edit, x + edit.growX(), y + edit.growY(), z + edit.growZ())];
                if (!nameAt(palette, expected.paletteIndexAt(x, y, z)).equals(nameAt(palette, now))) continue;
            }
            shift(tile, edit);
            kept.add(tile);
        }
        region.put("TileEntities", kept);
        for (String ticks : new String[] {"PendingBlockTicks", "PendingFluidTicks"}) {
            ListTag list = region.getListOrEmpty(ticks);
            for (int i = 0; i < list.size(); i++) shift(list.getCompoundOrEmpty(i), edit);
        }

        // Entities are counted from Position, which sits on the high side when a size is negative.
        // An axis that doesn't grow keeps its Position and Size as they are.
        int[] moved = new int[3];
        String[] axes = {"x", "y", "z"};
        int[] olds = {expected.sizeX(), expected.sizeY(), expected.sizeZ()};
        int[] news = {edit.sizeX(), edit.sizeY(), edit.sizeZ()};
        int[] grows = {edit.growX(), edit.growY(), edit.growZ()};
        for (int a = 0; a < 3; a++) {
            if (news[a] == Math.abs(olds[a])) continue;
            int was = position.getIntOr(axes[a], 0);
            int now = was + Math.min(0, olds[a] + 1) - grows[a];
            position.putInt(axes[a], now);
            size.putInt(axes[a], news[a]);
            moved[a] = was - now;
        }
        ListTag entities = region.getListOrEmpty("Entities");
        for (int i = 0; i < entities.size(); i++) {
            CompoundTag entity = entities.getCompoundOrEmpty(i);
            ListTag at = entity.getListOrEmpty("Pos");
            if (at.size() != 3) continue;
            ListTag next = new ListTag();
            for (int a = 0; a < 3; a++) next.add(DoubleTag.valueOf(at.getDoubleOr(a, 0) + moved[a]));
            entity.put("Pos", next);
        }

        region.putLongArray("BlockStates", LitematicaWriter.pack(blocks, palette.size()));
        CompoundTag metadata = root.getCompoundOrEmpty("Metadata");
        boolean[] airs = new boolean[palette.size()];
        for (int i = 0; i < airs.length; i++) airs[i] = SchematicRegion.isAir(nameAt(palette, i));
        long total = 0;
        for (int block : blocks) if (block >= airs.length || !airs[block]) total++;
        metadata.putLong("TotalBlocks", total);
        metadata.putLong("TotalVolume", volume);
        metadata.put("EnclosingSize", LitematicaWriter.xyz(edit.sizeX(), edit.sizeY(), edit.sizeZ()));
        metadata.putLong("TimeModified", System.currentTimeMillis());

        Files.createDirectories(target.toAbsolutePath().getParent());
        NbtIo.writeCompressed(root, target);
    }

    private static int cell(Edit edit, int x, int y, int z) {
        return (y * edit.sizeZ() + z) * edit.sizeX() + x;
    }

    private static String nameAt(ListTag palette, int index) {
        return index < palette.size() ? palette.getCompoundOrEmpty(index).getStringOr("Name", "") : "minecraft:air";
    }

    private static void shift(CompoundTag at, Edit edit) {
        if (edit.growX() != 0) at.putInt("x", at.getIntOr("x", 0) + edit.growX());
        if (edit.growY() != 0) at.putInt("y", at.getIntOr("y", 0) + edit.growY());
        if (edit.growZ() != 0) at.putInt("z", at.getIntOr("z", 0) + edit.growZ());
    }

    /** The file isn't the one the edit was made for: the build changed meanwhile. */
    public static final class StaleException extends IOException {
        public StaleException() {
            super("The build changed meanwhile");
        }
    }
}
