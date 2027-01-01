package app.minetecture.link.schematic;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads Litematica {@code .litematic} files into {@link Schematic}s.
 *
 * <p>The file is untrusted: the NBT reader refuses anything that unpacks past
 * 64 MB or nests deeper than 512 levels, and each region is checked against
 * the 512-block size limit before its data is used.
 *
 * <p>Block data stays packed here; see {@link SchematicRegion#blockStates()}.
 */
public final class LitematicaReader {

    /** Largest file read, before unpacking. The same limit as the website's. */
    private static final long MAX_FILE_BYTES = 32L * 1024 * 1024;
    /** Most memory the NBT reader may use while unpacking one file. */
    private static final long MAX_UNPACKED_BYTES = 64L * 1024 * 1024;

    /**
     * Deepest nesting of NBT tags we accept.
     */
    private static final int MAX_DEPTH = 512;

    /**
     * Largest region side we accept, the same limit as the website.
     */
    private static final int MAX_AXIS = 512;

    /** Most regions in one file. Real builds have a few; drawing looks at every one. */
    private static final int MAX_REGIONS = 1024;

    /** Furthest a region may sit from the build's corner, so adding it to a world position never overflows. */
    private static final int MAX_OFFSET = 1_000_000;

    private LitematicaReader() {
        // Static helper only.
    }

    /**
     * Reads one {@code .litematic} file.
     *
     * @param file the file to read
     * @return the schematic's name and regions
     * @throws IOException if the file can't be read, isn't a valid litematic,
     *                     or is larger than the limits above
     */
    public static Schematic read(Path file) throws IOException {
        if (Files.size(file) > MAX_FILE_BYTES) {
            throw new IOException("the file is larger than 32 MB");
        }
        CompoundTag root = NbtIo.readCompressed(
                file,
                new NbtAccounter(MAX_UNPACKED_BYTES, MAX_DEPTH)
        );

        String name = root.getCompoundOrEmpty("Metadata")
                .getStringOr("Name", "Unnamed")
                .replaceAll("§.?", ""); // Formatting codes would scramble or color the name.

        CompoundTag regionsTag = root.getCompoundOrEmpty("Regions");
        List<SchematicRegion> regions = new ArrayList<>();
        if (regionsTag.keySet().size() > MAX_REGIONS) {
            throw new IOException("the file has more than " + MAX_REGIONS + " regions");
        }

        for (String regionName : regionsTag.keySet()) {
            CompoundTag r = regionsTag.getCompoundOrEmpty(regionName);

            CompoundTag pos = r.getCompoundOrEmpty("Position");
            CompoundTag size = r.getCompoundOrEmpty("Size");

            int sx = size.getIntOr("x", 0);
            int sy = size.getIntOr("y", 0);
            int sz = size.getIntOr("z", 0);

            if (Math.abs((long) sx) > MAX_AXIS
                    || Math.abs((long) sy) > MAX_AXIS
                    || Math.abs((long) sz) > MAX_AXIS) {
                throw new IOException("Region " + regionName + " is larger than " + MAX_AXIS + " blocks");
            }

            if (Math.abs((long) pos.getIntOr("x", 0)) > MAX_OFFSET
                    || Math.abs((long) pos.getIntOr("y", 0)) > MAX_OFFSET
                    || Math.abs((long) pos.getIntOr("z", 0)) > MAX_OFFSET) {
                throw new IOException("Region " + regionName + " is too far from the build's corner");
            }

            // Read block state palette
            List<String> palette = new ArrayList<>();

            var paletteTag = r.getListOrEmpty("BlockStatePalette");

            for (int i = 0; i < paletteTag.size(); i++) {
                CompoundTag entry = paletteTag.getCompoundOrEmpty(i);

                String blockName = entry.getStringOr("Name", "minecraft:air");

                CompoundTag properties = entry.getCompoundOrEmpty("Properties");

                if (!properties.isEmpty()) {
                    List<String> propertyEntries = new ArrayList<>();

                    for (String key : properties.keySet()) {
                        String value = properties.getStringOr(key, "");
                        propertyEntries.add(key + "=" + value);
                    }

                    blockName += "[" + String.join(",", propertyEntries) + "]";
                }

                palette.add(blockName);
            }

            long[] states = r.getLongArray("BlockStates")
                    .orElse(new long[0]);

            if (palette.isEmpty()) {
                throw new IOException("Region " + regionName + " has an empty palette");
            }

            SchematicRegion region = new SchematicRegion(
                    regionName,
                    pos.getIntOr("x", 0),
                    pos.getIntOr("y", 0),
                    pos.getIntOr("z", 0),
                    sx, sy, sz,
                    palette,
                    states
            );

            // The file must hold enough data for every block, or reading a block
            // near the end would run past the array.
            long requiredLongs = (region.volume() * region.bitsPerBlock() + 63) / 64;
            if (states.length < requiredLongs) {
                throw new IOException("Region " + regionName + " has incomplete block data: expected at least "
                        + requiredLongs + " longs, got " + states.length);
            }

            regions.add(region);
        }

        return new Schematic(name, regions);
    }
}
