package app.minetecture.link.client.render;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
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

    /** False once a resource reload has replaced the game's models. */
    boolean current(Minecraft client) {
        return models == client.getModelManager().getBlockStateModelSet();
    }

    /**
     * Writes the model's quads for the sides in {@code faces}, plus the quads that
     * belong to no side (the inside of stairs, fences, torches).
     *
     * @param tint  AARRGGBB multiplied into every corner: the ghost's see-through and status color
     * @return the number of quads the block has, written or not; 0 when there is nothing to go by,
     *         so the caller draws a box
     */
    int write(VertexConsumer out, BlockState state, BlockPos pos, float x, float y, float z, int faces, int tint) {
        random.setSeed(state.getSeed(pos));
        parts.clear();
        models.get(state).collectParts(random, parts);
        int quads = 0;
        for (BlockStateModelPart part : parts) {
            for (Direction side : Direction.values()) {
                quads += part.getQuads(side).size();
                if ((faces & GhostRenderer.bitOf(side)) == 0) continue;
                for (BakedQuad quad : part.getQuads(side)) {
                    quad(out, state, quad, x, y, z, tint);
                }
            }
            for (BakedQuad quad : part.getQuads(null)) {
                quad(out, state, quad, x, y, z, tint);
                quads++;
            }
        }
        if (quads > 0) return quads;
        return state.getBlock() instanceof LiquidBlock ? fluid(out, state, x, y, z, faces, tint)
                : shape(out, state, x, y, z, faces, tint);
    }

    /**
     * Chests, signs, beds and heads have no block model (the game draws them another way), so
     * write their outline, the one you see when you look at them, in their particle texture.
     */
    private int shape(VertexConsumer out, BlockState state, float x, float y, float z, int faces, int tint) {
        TextureAtlasSprite sprite = models.getParticleMaterial(state).sprite();
        if (sprite == null) return 0;
        int quads = 0;
        for (AABB box : state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) {
            for (Direction side : Direction.values()) {
                quads++;
                double edge = side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? box.max(side.getAxis()) : 1 - box.min(side.getAxis());
                if (edge > 0.999 && (faces & GhostRenderer.bitOf(side)) == 0) continue; // Against the block beside it.
                for (float[] c : corners(side)) {
                    float px = (float) (c[0] == 0 ? box.minX : box.maxX), py = (float) (c[1] == 0 ? box.minY : box.maxY),
                            pz = (float) (c[2] == 0 ? box.minZ : box.maxZ);
                    float u = side.getAxis() == Direction.Axis.X ? pz : px;
                    float v = side.getAxis() == Direction.Axis.Y ? pz : 1 - py;
                    out.addVertex(x + px, y + py, z + pz)
                            .setUv(sprite.getU0() + (sprite.getU1() - sprite.getU0()) * Math.max(0, Math.min(1, u)),
                                    sprite.getV0() + (sprite.getV1() - sprite.getV0()) * Math.max(0, Math.min(1, v)))
                            .setColor(tint);
                }
            }
        }
        return quads;
    }

    /**
     * How many quads Minecraft itself draws for a block with {@code beside} on all six sides,
     * or -1 when the block has no model. For the test that checks every block.
     */
    int expected(BlockState state, BlockState beside) {
        random.setSeed(state.getSeed(BlockPos.ZERO));
        parts.clear();
        models.get(state).collectParts(random, parts);
        int all = 0, drawn = 0;
        for (BlockStateModelPart part : parts) {
            for (Direction side : Direction.values()) {
                int n = part.getQuads(side).size();
                all += n;
                if (Block.shouldRenderFace(state, beside, side)) drawn += n;
            }
            all += part.getQuads(null).size();
            drawn += part.getQuads(null).size();
        }
        return all == 0 ? -1 : drawn;
    }

    /** Plain water's color; the game tints water by biome, which a ghost doesn't need. */
    private static final int WATER = 0x3F76E4;

    /**
     * Water and lava have no block model (the game draws fluids another way), so
     * write a full cube with the fluid's still texture, its particle texture.
     */
    private int fluid(VertexConsumer out, BlockState state, float x, float y, float z, int faces, int tint) {
        TextureAtlasSprite sprite = models.getParticleMaterial(state).sprite();
        if (sprite == null) return 0;
        int color = state.getFluidState().is(FluidTags.WATER) ? multiply(tint, WATER) : tint;
        float u0 = sprite.getU0(), u1 = sprite.getU1(), v0 = sprite.getV0(), v1 = sprite.getV1();
        int written = 0;
        for (Direction side : Direction.values()) {
            if ((faces & GhostRenderer.bitOf(side)) == 0) continue;
            float[][] c = corners(side);
            float[][] uv = {{u0, v1}, {u1, v1}, {u1, v0}, {u0, v0}};
            for (int i = 0; i < 4; i++) {
                out.addVertex(x + c[i][0], y + c[i][1], z + c[i][2]).setUv(uv[i][0], uv[i][1]).setColor(color);
            }
            written++;
        }
        return written;
    }

    /** The four corners of a unit cube's side, counterclockwise seen from outside. */
    private static float[][] corners(Direction side) {
        return switch (side) {
            case DOWN -> new float[][] {{0, 0, 1}, {0, 0, 0}, {1, 0, 0}, {1, 0, 1}};
            case UP -> new float[][] {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}};
            case NORTH -> new float[][] {{1, 0, 0}, {0, 0, 0}, {0, 1, 0}, {1, 1, 0}};
            case SOUTH -> new float[][] {{0, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0, 1, 1}};
            case WEST -> new float[][] {{0, 0, 0}, {0, 0, 1}, {0, 1, 1}, {0, 1, 0}};
            case EAST -> new float[][] {{1, 0, 1}, {1, 0, 0}, {1, 1, 0}, {1, 1, 1}};
        };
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
