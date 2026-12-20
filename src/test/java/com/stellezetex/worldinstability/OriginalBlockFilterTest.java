package com.stellezetex.worldinstability;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class OriginalBlockFilterTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static boolean counted(net.minecraft.world.level.block.state.BlockState state) {
		// BlockStateBase#getDestroySpeed ignores its getter/position arguments.
		return InstabilityManager.isCountedOriginalBlock(state, null, BlockPos.ZERO);
	}

	@Test
	void airIsExcluded() {
		assertFalse(counted(Blocks.AIR.defaultBlockState()));
		assertFalse(counted(Blocks.CAVE_AIR.defaultBlockState()));
		assertFalse(counted(Blocks.VOID_AIR.defaultBlockState()));
	}

	@Test
	void unbreakableBlocksAreExcluded() {
		assertFalse(counted(Blocks.BEDROCK.defaultBlockState()));
		assertFalse(counted(Blocks.BARRIER.defaultBlockState()));
		assertFalse(counted(Blocks.COMMAND_BLOCK.defaultBlockState()));
		assertFalse(counted(Blocks.STRUCTURE_BLOCK.defaultBlockState()));
		assertFalse(counted(Blocks.END_PORTAL_FRAME.defaultBlockState()));
	}

	@Test
	void breakableBlocksFluidsAndPlantsAreCounted() {
		assertTrue(counted(Blocks.STONE.defaultBlockState()));
		assertTrue(counted(Blocks.DIRT.defaultBlockState()));
		assertTrue(counted(Blocks.OAK_LEAVES.defaultBlockState()));
		assertTrue(counted(Blocks.OAK_SAPLING.defaultBlockState()));
		assertTrue(counted(Blocks.WATER.defaultBlockState()));
		assertTrue(counted(Blocks.LAVA.defaultBlockState()));
	}
}