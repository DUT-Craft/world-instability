package com.stellezetex.worldinstability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.stellezetex.worldinstability.InstabilitySavedData.ChunkKey;
import com.stellezetex.worldinstability.InstabilitySavedData.ChunkLedger;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

class InstabilitySavedDataTest {
	private static final Identifier OVERWORLD = Identifier.fromNamespaceAndPath("minecraft", "overworld");
	private static final Identifier NETHER = Identifier.fromNamespaceAndPath("minecraft", "the_nether");
	private static final Identifier DIRT = Identifier.fromNamespaceAndPath("minecraft", "dirt");
	private static final Identifier STONE = Identifier.fromNamespaceAndPath("minecraft", "stone");
	private static final Identifier OAK_LOG = Identifier.fromNamespaceAndPath("minecraft", "oak_log");

	private static ChunkKey chunk(Identifier dimension, int x, int z) {
		return new ChunkKey(dimension, x, z);
	}

	@Test
	void countsAreIsolatedPerChunkAndDimension() {
		InstabilitySavedData data = new InstabilitySavedData();
		ChunkKey overworldOrigin = chunk(OVERWORLD, 0, 0);
		ChunkKey overworldEast = chunk(OVERWORLD, 1, 0);
		ChunkKey netherOrigin = chunk(NETHER, 0, 0);

		data.getOrCreateLedger(overworldOrigin).addBreak(new BlockPos(1, 64, 1), DIRT);
		data.getOrCreateLedger(overworldOrigin).addBreak(new BlockPos(2, 64, 1), DIRT);
		data.getOrCreateLedger(overworldEast).addBreak(new BlockPos(17, 64, 1), STONE);
		data.getOrCreateLedger(netherOrigin).putPlacement(new BlockPos(1, 64, 1), OAK_LOG);

		assertEquals(2, data.getLedger(overworldOrigin).breakCount());
		assertEquals(0, data.getLedger(overworldOrigin).placementCount());
		assertEquals(1, data.getLedger(overworldEast).breakCount());
		assertEquals(0, data.getLedger(overworldEast).placementCount());
		assertEquals(0, data.getLedger(netherOrigin).breakCount());
		assertEquals(1, data.getLedger(netherOrigin).placementCount());
	}

	@Test
	void onlyMatchingTypeAtSamePositionClearsBreakRecord() {
		InstabilitySavedData data = new InstabilitySavedData();
		ChunkKey key = chunk(OVERWORLD, 0, 0);
		ChunkLedger ledger = data.getOrCreateLedger(key);
		BlockPos pos = new BlockPos(5, 70, 5);

		ledger.addBreak(pos, DIRT);

		assertTrue(ledger.hasBreakAt(pos, DIRT));
		assertFalse(ledger.hasBreakAt(pos, STONE));
		assertFalse(ledger.hasBreakAt(pos.above(), DIRT));
		assertFalse(ledger.hasBreakAt(pos.east(), DIRT));

		// Wrong block types and nearby positions must not reduce the count.
		assertEquals(0, ledger.clearBreaksAt(pos, STONE));
		assertEquals(0, ledger.clearBreaksAt(pos.east(), DIRT));
		assertEquals(1, ledger.breakCount());

		assertEquals(1, ledger.clearBreaksAt(pos, DIRT));
		assertEquals(0, ledger.breakCount());
		assertFalse(ledger.hasBreakAt(pos, DIRT));
		assertTrue(ledger.isEmpty());
	}

	@Test
	void restorationClearsAllMatchingRecordsAtThatPosition() {
		InstabilitySavedData data = new InstabilitySavedData();
		ChunkLedger ledger = data.getOrCreateLedger(chunk(OVERWORLD, 0, 0));
		BlockPos pos = new BlockPos(1, 2, 3);

		ledger.addBreak(pos, DIRT);
		ledger.addBreak(pos, DIRT);
		ledger.addBreak(pos, STONE);

		assertEquals(2, ledger.clearBreaksAt(pos, DIRT));
		assertEquals(1, ledger.breakCount());
		assertTrue(ledger.hasBreakAt(pos, STONE));
	}

	@Test
	void placementRecordsAreUniquePerPositionAndNeverTouchBreakCount() {
		InstabilitySavedData data = new InstabilitySavedData();
		ChunkLedger ledger = data.getOrCreateLedger(chunk(OVERWORLD, 0, 0));
		BlockPos pos = new BlockPos(3, 64, 3);

		ledger.addBreak(pos, DIRT);
		ledger.putPlacement(pos, STONE);
		assertEquals(1, ledger.placementCount());
		assertEquals(1, ledger.breakCount());
		assertTrue(ledger.hasPlacementAt(pos, STONE));

		// A second placement in the same cell replaces the active record rather than
		// adding a second one.
		ledger.putPlacement(pos, OAK_LOG);
		assertEquals(1, ledger.placementCount());
		assertFalse(ledger.hasPlacementAt(pos, STONE));
		assertTrue(ledger.hasPlacementAt(pos, OAK_LOG));

		// The original natural-break debt survives a wrong-type placement.
		assertTrue(ledger.hasBreakAt(pos, DIRT));

		assertTrue(ledger.removePlacementAt(pos));
		assertEquals(0, ledger.placementCount());
		assertEquals(1, ledger.breakCount());
		assertNull(ledger.placementAt(pos));
	}

	@Test
	void placementRecordsAtDifferentPositionsAreIndependent() {
		InstabilitySavedData data = new InstabilitySavedData();
		ChunkLedger ledger = data.getOrCreateLedger(chunk(OVERWORLD, 0, 0));

		ledger.putPlacement(new BlockPos(1, 64, 1), STONE);
		ledger.putPlacement(new BlockPos(2, 64, 1), STONE);
		ledger.putPlacement(new BlockPos(1, 64, 2), OAK_LOG);

		assertEquals(3, ledger.placementCount());
		assertTrue(ledger.removePlacementAt(new BlockPos(2, 64, 1)));
		assertFalse(ledger.removePlacementAt(new BlockPos(9, 9, 9)));
		assertEquals(2, ledger.placementCount());
		assertTrue(ledger.hasPlacementAt(new BlockPos(1, 64, 1), STONE));
		assertFalse(ledger.hasPlacementAt(new BlockPos(2, 64, 1), STONE));
	}

	@Test
	void clearChunkAndClearAllOnlyRemoveTheRequestedRecords() {
		InstabilitySavedData data = new InstabilitySavedData();
		ChunkKey first = chunk(OVERWORLD, 0, 0);
		ChunkKey second = chunk(OVERWORLD, 1, 0);
		ChunkKey third = chunk(NETHER, 0, 0);

		data.getOrCreateLedger(first).addBreak(new BlockPos(1, 64, 1), DIRT);
		data.getOrCreateLedger(second).putPlacement(new BlockPos(17, 64, 1), STONE);
		data.getOrCreateLedger(third).addBreak(new BlockPos(1, 64, 1), OAK_LOG);

		data.clearChunk(first);
		assertNull(data.getLedger(first));
		assertNotNull(data.getLedger(second));
		assertNotNull(data.getLedger(third));

		assertEquals(2, data.clearAll());
		assertTrue(data.chunks().isEmpty());
		assertEquals(0, data.clearAll());
		data.cleanupIfEmpty(second);
		assertNull(data.getLedger(second));
	}

	@Test
	void codecRoundTripPreservesKeysAndRecords() {
		InstabilitySavedData original = new InstabilitySavedData();
		ChunkKey overworld = chunk(OVERWORLD, -3, 12);
		ChunkKey nether = chunk(NETHER, 0, 0);
		BlockPos dirtPos = new BlockPos(-33, 64, 200);
		BlockPos logPos = new BlockPos(7, 90, -14);

		ChunkLedger first = original.getOrCreateLedger(overworld);
		first.addBreak(dirtPos, DIRT);
		first.addBreak(dirtPos, DIRT);
		first.putPlacement(logPos, OAK_LOG);
		original.getOrCreateLedger(nether).putPlacement(new BlockPos(1, 128, 1), STONE);
		ChunkKey baselineOnly = chunk(OVERWORLD, 4, 4);
		original.setOriginalBlockCount(overworld, 43_210);
		original.setOriginalBlockCount(baselineOnly, 0);
		original.setDirty();

		Tag encoded = InstabilitySavedData.TYPE.codec().encodeStart(NbtOps.INSTANCE, original).getOrThrow();
		InstabilitySavedData decoded = InstabilitySavedData.TYPE.codec().parse(NbtOps.INSTANCE, encoded).getOrThrow();

		assertEquals(2, decoded.chunks().size());
		ChunkLedger decodedOverworld = decoded.getLedger(overworld);
		assertNotNull(decodedOverworld);
		assertEquals(2, decodedOverworld.breakCount());
		assertTrue(decodedOverworld.hasBreakAt(dirtPos, DIRT));
		assertEquals(1, decodedOverworld.placementCount());
		assertTrue(decodedOverworld.hasPlacementAt(logPos, OAK_LOG));
		ChunkLedger decodedNether = decoded.getLedger(nether);
		assertNotNull(decodedNether);
		assertEquals(0, decodedNether.breakCount());
		assertEquals(1, decodedNether.placementCount());
		assertTrue(decodedNether.hasPlacementAt(new BlockPos(1, 128, 1), STONE));
		assertEquals(Integer.valueOf(43_210), decoded.getOriginalBlockCount(overworld));
		assertEquals(Integer.valueOf(0), decoded.getOriginalBlockCount(baselineOnly));
		assertNull(decoded.getOriginalBlockCount(nether));
	}

	@Test
	void originalBaselinesSurviveChunkResetAndClearAll() {
		InstabilitySavedData data = new InstabilitySavedData();
		ChunkKey withLedger = chunk(OVERWORLD, 0, 0);
		ChunkKey baselineOnly = chunk(OVERWORLD, 8, -3);

		assertFalse(data.isDirty());
		data.setOriginalBlockCount(withLedger, 12_345);
		data.setOriginalBlockCount(baselineOnly, 777);
		assertTrue(data.isDirty());
		data.getOrCreateLedger(withLedger).addBreak(new BlockPos(1, 64, 1), DIRT);

		data.clearChunk(withLedger);
		assertNull(data.getLedger(withLedger));
		assertEquals(Integer.valueOf(12_345), data.getOriginalBlockCount(withLedger));
		assertEquals(Integer.valueOf(777), data.getOriginalBlockCount(baselineOnly));

		data.getOrCreateLedger(withLedger).putPlacement(new BlockPos(2, 64, 2), STONE);
		assertEquals(1, data.clearAll());
		assertTrue(data.chunks().isEmpty());
		assertEquals(Integer.valueOf(12_345), data.getOriginalBlockCount(withLedger));
		assertEquals(Integer.valueOf(777), data.getOriginalBlockCount(baselineOnly));
	}

	@Test
	void codecHandlesEmptyAndUnknownBlockIdentifiers() {
		InstabilitySavedData empty = new InstabilitySavedData();
		Tag encodedEmpty = InstabilitySavedData.TYPE.codec().encodeStart(NbtOps.INSTANCE, empty).getOrThrow();
		InstabilitySavedData decodedEmpty = InstabilitySavedData.TYPE.codec().parse(NbtOps.INSTANCE, encodedEmpty).getOrThrow();
		assertTrue(decodedEmpty.chunks().isEmpty());

		// Unknown identifiers must remain loadable so removing a mod or switching block
		// registries never breaks the whole saved data file. Reconciliation drops them later.
		InstabilitySavedData unknown = new InstabilitySavedData();
		Identifier removedBlock = Identifier.fromNamespaceAndPath("removed_mod", "removed_block");
		unknown.getOrCreateLedger(chunk(OVERWORLD, 0, 0)).putPlacement(new BlockPos(1, 64, 1), removedBlock);
		Tag encodedUnknown = InstabilitySavedData.TYPE.codec().encodeStart(NbtOps.INSTANCE, unknown).getOrThrow();
		InstabilitySavedData decodedUnknown = InstabilitySavedData.TYPE.codec().parse(NbtOps.INSTANCE, encodedUnknown).getOrThrow();
		assertTrue(decodedUnknown.getLedger(chunk(OVERWORLD, 0, 0)).hasPlacementAt(new BlockPos(1, 64, 1), removedBlock));
	}
}
