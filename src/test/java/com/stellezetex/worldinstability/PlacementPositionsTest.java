package com.stellezetex.worldinstability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DoubleHighBlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PlacementPositionsTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static BlockItem blockItem(Item item) {
		return assertInstanceOf(BlockItem.class, item);
	}

	@Test
	void ordinaryBlockFillsOnlyClickedPosition() {
		BlockPos pos = new BlockPos(5, 64, 5);
		List<BlockPos> targets = InstabilityManager.placementPositions(
				blockItem(Items.STONE), pos, Blocks.STONE.defaultBlockState());
		assertEquals(List.of(pos), targets);
	}

	@Test
	void doorFillsClickedPositionAndCellAbove() {
		BlockPos pos = new BlockPos(5, 64, 5);
		List<BlockPos> targets = InstabilityManager.placementPositions(
				blockItem(Items.OAK_DOOR), pos, Blocks.OAK_DOOR.defaultBlockState());
		assertEquals(List.of(pos, pos.above()), targets);
	}

	@Test
	void tallFlowerAndSmallDripleafFillTwoCells() {
		BlockPos pos = new BlockPos(5, 64, 5);

		assertInstanceOf(DoubleHighBlockItem.class, Items.SUNFLOWER);
		assertEquals(List.of(pos, pos.above()), InstabilityManager.placementPositions(
				blockItem(Items.SUNFLOWER), pos, Blocks.SUNFLOWER.defaultBlockState()));
		assertEquals(List.of(pos, pos.above()), InstabilityManager.placementPositions(
				blockItem(Items.SMALL_DRIPLEAF), pos, Blocks.SMALL_DRIPLEAF.defaultBlockState()));
	}

	@Test
	void bedFillsClickedPositionAndFacingCell() {
		BlockPos pos = new BlockPos(5, 64, 5);
		BlockState northBed = Blocks.RED_BED.defaultBlockState();
		assertEquals(List.of(pos, pos.north()), InstabilityManager.placementPositions(
				blockItem(Items.RED_BED), pos, northBed));

		BlockState eastBed = northBed.setValue(HorizontalDirectionalBlock.FACING, Direction.EAST);
		assertEquals(List.of(pos, pos.east()), InstabilityManager.placementPositions(
				blockItem(Items.RED_BED), pos, eastBed));
	}

	@Test
	void pitcherPlantItemPlacesOnlyLowerCropInitially() {
		BlockPos pos = new BlockPos(5, 64, 5);
		// PITCHER_POD is a normal BlockItem; the upper half is only created later by growth.
		BlockItem item = blockItem(Items.PITCHER_POD);
		assertEquals(List.of(pos), InstabilityManager.placementPositions(
				item, pos, Blocks.PITCHER_CROP.defaultBlockState()));
	}
}