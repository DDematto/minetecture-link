package app.minetecture.link.mixin.client;

import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** What an item would place for a click. A torch, sign or banner picks its standing or wall block here. */
@Mixin(BlockItem.class)
public interface BlockItemInvoker {

    @Invoker("getPlacementState")
    BlockState minetecture$placementState(BlockPlaceContext context);
}
