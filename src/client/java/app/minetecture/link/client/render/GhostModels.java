package app.minetecture.link.client.render;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3fc;

import java.util.ArrayList;
import java.util.List;

/**
 * Writes a block's real model, with its textures, for textured ghosts. The same
 * quads Minecraft draws for the block, at a ghost's position and see-through.
 */
final class GhostModels {

    private final BlockStateModelSet models;
    private final BlockColors colors;
    private final RandomSource random = RandomSource.create();
    private final List<BlockStateModelPart> parts = new ArrayList<>();

    GhostModels(Minecraft client) {
        this.models = client.getModelManager().getBlockStateModelSet();
        this.colors = client.getBlockColors();
    }

    /**
     * Writes the model's quads for the sides in {@code faces}, plus the quads that
     * belong to no side (the inside of stairs, fences, torches).
     *
     * @param tint  AARRGGBB multiplied into every corner: the ghost's see-through and status color
     * @return the number of quads written; 0 when the block has no model of its own
     *         (chests, signs and beds are drawn another way), so the caller draws a box
     */
    int write(VertexConsumer out, BlockState state, BlockPos pos, float x, float y, float z, int faces, int tint) {
        random.setSeed(state.getSeed(pos));
        parts.clear();
        models.get(state).collectParts(random, parts);
        int written = 0;
        for (BlockStateModelPart part : parts) {
            for (Direction side : Direction.values()) {
                if ((faces & GhostRenderer.bitOf(side)) == 0) continue;
                for (BakedQuad quad : part.getQuads(side)) {
                    quad(out, state, quad, x, y, z, tint);
                    written++;
                }
            }
            for (BakedQuad quad : part.getQuads(null)) {
                quad(out, state, quad, x, y, z, tint);
                written++;
            }
        }
        return written;
    }

    private void quad(VertexConsumer out, BlockState state, BakedQuad quad, float x, float y, float z, int tint) {
        int color = tint;
        if (quad.materialInfo().isTinted()) {
            // Grass, leaves and water take a color from the game; use the plain one, not the biome's.
            BlockTintSource source = colors.getTintSource(state, quad.materialInfo().tintIndex());
            if (source != null) color = multiply(tint, source.color(state));
        }
        for (int i = 0; i < 4; i++) {
            Vector3fc p = quad.position(i);
            long uv = quad.packedUV(i);
            out.addVertex(x + p.x(), y + p.y(), z + p.z())
                    .setUv(UVPair.unpackU(uv), UVPair.unpackV(uv))
                    .setColor(color);
        }
    }

    /** Multiplies two AARRGGBB colors channel by channel; the second one's alpha is ignored. */
    private static int multiply(int a, int rgb) {
        int r = ((a >> 16) & 0xFF) * ((rgb >> 16) & 0xFF) / 255;
        int g = ((a >> 8) & 0xFF) * ((rgb >> 8) & 0xFF) / 255;
        int b = (a & 0xFF) * (rgb & 0xFF) / 255;
        return (a & 0xFF000000) | (r << 16) | (g << 8) | b;
    }
}
