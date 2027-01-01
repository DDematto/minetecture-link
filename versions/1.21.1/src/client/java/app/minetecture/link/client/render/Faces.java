package app.minetecture.link.client.render;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

/** Asks Minecraft whether a block's side shows beside another block. It wants a world to look in. */
final class Faces {

    private static final BlockPos BESIDE = new BlockPos(0, 1, 0);

    private Faces() {
    }

    static boolean shown(BlockState state, BlockState beside, Direction side) {
        return Block.shouldRenderFace(state, new Pair(state, beside), BlockPos.ZERO, side, BESIDE);
    }

    /** A world of two blocks. */
    private record Pair(BlockState state, BlockState beside) implements BlockGetter {

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            return null;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            return pos.equals(BESIDE) ? beside : state;
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            return getBlockState(pos).getFluidState();
        }

        @Override
        public int getHeight() {
            return 16;
        }

        @Override
        public int getMinBuildHeight() {
            return 0;
        }
    }
}
