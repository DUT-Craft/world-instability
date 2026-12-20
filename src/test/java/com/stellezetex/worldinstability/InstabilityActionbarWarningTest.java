package com.stellezetex.worldinstability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.stellezetex.worldinstability.InstabilityManager.ActionbarWarning;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

class InstabilityActionbarWarningTest {
	@Test
	void thresholdIsStrictlyAboveEightyPercentOfLimit() {
		// 80% exactly is not "超过 80%"; the next integer does trigger.
		assertFalse(InstabilityManager.exceedsActionbarWarningThreshold(49, 62));
		assertTrue(InstabilityManager.exceedsActionbarWarningThreshold(50, 62));
		assertFalse(InstabilityManager.exceedsActionbarWarningThreshold(8, 10));
		assertTrue(InstabilityManager.exceedsActionbarWarningThreshold(9, 10));
		assertFalse(InstabilityManager.exceedsActionbarWarningThreshold(4, 5));
		assertTrue(InstabilityManager.exceedsActionbarWarningThreshold(5, 5));

		// A zero limit (for example a chunk with too few original blocks) never warns.
		assertFalse(InstabilityManager.exceedsActionbarWarningThreshold(0, 0));
		assertFalse(InstabilityManager.exceedsActionbarWarningThreshold(1, 0));
		assertTrue(InstabilityManager.exceedsActionbarWarningThreshold(1, 1));
	}

	@Test
	void eitherCounterAloneActivatesTheWarning() {
		ActionbarWarning breakHot = new ActionbarWarning(50, 62, 12, 62);
		assertTrue(breakHot.active());
		assertTrue(breakHot.breakWarning());
		assertFalse(breakHot.placementWarning());

		ActionbarWarning placementHot = new ActionbarWarning(12, 62, 50, 62);
		assertTrue(placementHot.active());
		assertFalse(placementHot.breakWarning());
		assertTrue(placementHot.placementWarning());

		ActionbarWarning bothHot = new ActionbarWarning(50, 62, 50, 62);
		assertTrue(bothHot.active());
		assertTrue(bothHot.breakWarning());
		assertTrue(bothHot.placementWarning());

		ActionbarWarning safe = new ActionbarWarning(49, 62, 49, 62);
		assertFalse(safe.active());
		assertFalse(safe.breakWarning());
		assertFalse(safe.placementWarning());
	}

	@Test
	void warningComponentShowsBothCountsAndLimits() {
		Component message = InstabilityManager.actionbarWarningComponent(new ActionbarWarning(50, 62, 12, 62));
		assertEquals("⚠ 区块额度告急  破坏 50/62  ·  放置 12/62", message.getString());

		Component placementHot = InstabilityManager.actionbarWarningComponent(
				new ActionbarWarning(12, 62, 50, 62));
		assertEquals("⚠ 区块额度告急  破坏 12/62  ·  放置 50/62", placementHot.getString());
	}
}