package com.stellezetex.worldinstability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import com.stellezetex.worldinstability.InstabilityManager.RecordKind;
import com.stellezetex.worldinstability.InstabilityManager.VisualRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

class InstabilityRecordsPageTest {
	private static final Identifier STONE = Identifier.fromNamespaceAndPath("minecraft", "stone");

	private static VisualRecord pending(int x, int y, int z) {
		return new VisualRecord(RecordKind.PENDING_BREAK, new BlockPos(x, y, z), STONE);
	}

	private static VisualRecord placed(int x, int y, int z) {
		return new VisualRecord(RecordKind.PLAYER_PLACED, new BlockPos(x, y, z), STONE);
	}

	@Test
	void firstPageIsTheTenNearestAndNextPageIsTheNextTen() {
		// Trigger point is the center of block (0, 64, 0); record at (2i, 64, 0) has center
		// distance 2i from it, so ascending x is ascending distance.
		Vec3 origin = new Vec3(0.5, 64.5, 0.5);
		List<VisualRecord> records = new ArrayList<>();
		for (int i = 14; i >= 0; i--) {
			records.add(pending(i * 2, 64, 0));
		}

		List<VisualRecord> first = InstabilityManager.pageOfNearest(records, origin, 1);
		assertEquals(10, first.size());
		for (int i = 0; i < 10; i++) {
			assertEquals(i * 2, first.get(i).pos().getX());
		}

		List<VisualRecord> second = InstabilityManager.pageOfNearest(records, origin, 2);
		assertEquals(5, second.size());
		for (int i = 0; i < 5; i++) {
			assertEquals(20 + i * 2, second.get(i).pos().getX());
		}

		assertTrue(InstabilityManager.pageOfNearest(records, origin, 3).isEmpty());
		assertTrue(InstabilityManager.pageOfNearest(records, origin, 0).isEmpty());
		assertTrue(InstabilityManager.pageOfNearest(records, origin, -1).isEmpty());
		assertTrue(InstabilityManager.pageOfNearest(records, origin, Integer.MAX_VALUE).isEmpty());
	}

	@Test
	void distanceTakesPrecedenceOverKindAndKindBreaksTies() {
		Vec3 origin = new Vec3(0.5, 64.5, 0.5);
		// Everything is at the trigger point's block center, so distance ties. Pending breaks
		// sort before placements; identical entries retain their input order.
		List<VisualRecord> records = List.of(
				placed(0, 64, 0),
				pending(0, 64, 0),
				placed(0, 64, 0),
				pending(0, 64, 0)
		);

		List<VisualRecord> sorted = InstabilityManager.pageOfNearest(records, origin, 1);
		assertEquals(4, sorted.size());
		assertEquals(RecordKind.PENDING_BREAK, sorted.get(0).kind());
		assertEquals(RecordKind.PENDING_BREAK, sorted.get(1).kind());
		assertEquals(RecordKind.PLAYER_PLACED, sorted.get(2).kind());
		assertEquals(RecordKind.PLAYER_PLACED, sorted.get(3).kind());

		// A block closer to the origin always wins even if it is a placement.
		List<VisualRecord> mixed = List.of(pending(4, 64, 0), placed(0, 64, 0));
		List<VisualRecord> mixedSorted = InstabilityManager.pageOfNearest(mixed, origin, 1);
		assertEquals(RecordKind.PLAYER_PLACED, mixedSorted.get(0).kind());
		assertEquals(0, mixedSorted.get(0).pos().getX());
	}

	@Test
	void pageCountRoundsUpAndEmptyInputIsHandled() {
		assertEquals(0, InstabilityManager.pageCount(0));
		assertEquals(0, InstabilityManager.pageCount(-1));
		assertEquals(1, InstabilityManager.pageCount(1));
		assertEquals(1, InstabilityManager.pageCount(10));
		assertEquals(2, InstabilityManager.pageCount(11));
		assertEquals(2, InstabilityManager.pageCount(20));
		assertEquals(3, InstabilityManager.pageCount(21));
		assertTrue(InstabilityManager.pageOfNearest(List.of(), new Vec3(0, 0, 0), 1).isEmpty());
	}
}