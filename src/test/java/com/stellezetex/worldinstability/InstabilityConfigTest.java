package com.stellezetex.worldinstability;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class InstabilityConfigTest {
	@Test
	void limitsAreFlooredPercentagesOfOriginalBlocks() {
		// 0.25% break quota, 1% placement quota.
		InstabilityConfig config = new InstabilityConfig(25, 100);

		assertEquals(0, config.breakLimitFor(0));
		assertEquals(0, config.breakLimitFor(399));
		assertEquals(1, config.breakLimitFor(400));
		assertEquals(100, config.breakLimitFor(40_000));

		assertEquals(0, config.placeLimitFor(99));
		assertEquals(1, config.placeLimitFor(100));
		assertEquals(500, config.placeLimitFor(50_000));
	}

	@Test
	void fullPercentCoversEveryOriginalBlockWithoutOverflow() {
		InstabilityConfig config = new InstabilityConfig(10_000, 10_000);

		assertEquals(12_345, config.breakLimitFor(12_345));
		assertEquals(Integer.MAX_VALUE, config.breakLimitFor(Integer.MAX_VALUE));
	}

	@Test
	void percentFormattingStripsTrailingZeros() {
		assertEquals("0.25", InstabilityConfig.formatPercent(25));
		assertEquals("1", InstabilityConfig.formatPercent(100));
		assertEquals("2.5", InstabilityConfig.formatPercent(250));
		assertEquals("0.01", InstabilityConfig.formatPercent(1));
		assertEquals("100", InstabilityConfig.formatPercent(10_000));
	}
}