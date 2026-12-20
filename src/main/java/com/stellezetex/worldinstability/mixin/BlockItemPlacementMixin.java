package com.stellezetex.worldinstability.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.stellezetex.worldinstability.InstabilityManager;
import com.stellezetex.worldinstability.WorldInstability;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Guards direct server-side BlockItem placements before {@code BlockItem.placeBlock} writes to
 * the world. If a placement is denied, the original placeBlock call is skipped entirely.
 *
 * <p>The hook is performed at the placeBlock call (after updatePlacementContext and
 * getPlacementState), so the target position and the actual block state are already final.</p>
 */
@Mixin(BlockItem.class)
public abstract class BlockItemPlacementMixin {
	@WrapOperation(
			method = "place",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/item/BlockItem;placeBlock(Lnet/minecraft/world/item/context/BlockPlaceContext;Lnet/minecraft/world/level/block/state/BlockState;)Z"
			)
	)
	private boolean worldinstability$guardAndRecordPlacement(BlockItem item, BlockPlaceContext context,
			BlockState state, Operation<Boolean> original) {
		if (!(context.getLevel() instanceof ServerLevel level) || !(context.getPlayer() instanceof ServerPlayer player)) {
			return original.call(item, context, state);
		}

		InstabilityManager manager = WorldInstability.getManager();
		if (manager == null) {
			return original.call(item, context, state);
		}

		InstabilityManager.PlacementPlan plan = manager.planPlacement(level, player, item, context, state);
		if (plan == null) {
			return false;
		}

		boolean placed = original.call(item, context, state);
		if (placed) {
			manager.commitPlacement(level, plan);
		}
		return placed;
	}
}