package com.stellezetex.worldinstability;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class InstabilityConfigTest {
	@Test
	void limitsAreFlooredPercentagesOfOriginalBlocksWhenMinimumIsDisabled() {
		// 0.25% break quota, 1% placement quota, minimum disabled.
		InstabilityConfig config = new InstabilityConfig(25, 100, 0);

		assertEquals(0, config.breakLimitFor(0));
		assertEquals(0, config.breakLimitFor(399));
		assertEquals(1, config.breakLimitFor(400));
		assertEquals(100, config.breakLimitFor(40_000));

		assertEquals(0, config.placeLimitFor(99));
		assertEquals(1, config.placeLimitFor(100));
		assertEquals(500, config.placeLimitFor(50_000));
	}

	@Test
	void minimumLimitRaisesSmallQuotasForBothCounters() {
		assertEquals(15, InstabilityConfig.DEFAULT_MINIMUM_LIMIT);
		InstabilityConfig config = new InstabilityConfig(25, 25, InstabilityConfig.DEFAULT_MINIMUM_LIMIT);

		// Small chunks get the minimum 15 for both quotas.
		assertEquals(15, config.breakLimitFor(0));
		assertEquals(15, config.breakLimitFor(399));
		assertEquals(15, config.breakLimitFor(400)); // percentage 1 -> raised to 15
		assertEquals(15, config.breakLimitFor(5_999)); // percentage 14 -> raised to 15
		assertEquals(15, config.breakLimitFor(6_000)); // percentage 15 -> same as minimum
		assertEquals(16, config.breakLimitFor(6_400)); // percentage 16 -> above minimum
		assertEquals(62, config.breakLimitFor(25_129)); // percentage 62 -> above minimum

		assertEquals(15, config.placeLimitFor(0));
		assertEquals(15, config.placeLimitFor(99));
		assertEquals(15, config.placeLimitFor(100));
		assertEquals(15, config.placeLimitFor(5_999));
		assertEquals(16, config.placeLimitFor(6_400));

		// A custom minimum applies to both quotas.
		InstabilityConfig customMinimum = new InstabilityConfig(25, 100, 20);
		assertEquals(20, customMinimum.breakLimitFor(399));
		assertEquals(20, customMinimum.placeLimitFor(99));
		assertEquals(100, customMinimum.breakLimitFor(40_000));
	}

	@Test
	void fullPercentCoversEveryOriginalBlockWithoutOverflow() {
		InstabilityConfig config = new InstabilityConfig(10_000, 10_000, InstabilityConfig.DEFAULT_MINIMUM_LIMIT);

		assertEquals(12_345, config.breakLimitFor(12_345));
		assertEquals(Integer.MAX_VALUE, config.breakLimitFor(Integer.MAX_VALUE));

		InstabilityConfig hugeMinimum = new InstabilityConfig(25, 25, Integer.MAX_VALUE);
		assertEquals(Integer.MAX_VALUE, hugeMinimum.breakLimitFor(0));
		assertEquals(Integer.MAX_VALUE, hugeMinimum.breakLimitFor(400));
	}

	@Test
	void minimumLimitParsingAcceptsNonNegativeIntegersAndFallsBackOnInvalidValues() {
		assertEquals(15, parseMinimumLimit(null));
		assertEquals(15, parseMinimumLimit(""));
		assertEquals(15, parseMinimumLimit("   "));
		assertEquals(0, parseMinimumLimit("0"));
		assertEquals(20, parseMinimumLimit("20"));
		assertEquals(25, parseMinimumLimit(" 25 "));
		assertEquals(15, parseMinimumLimit("-1"));
		assertEquals(15, parseMinimumLimit("15.5"));
		assertEquals(15, parseMinimumLimit("not-a-number"));
		assertEquals(15, parseMinimumLimit("2147483648"));
	}

	@Test
	void percentFormattingStripsTrailingZeros() {
		assertEquals("0.25", InstabilityConfig.formatPercent(25));
		assertEquals("1", InstabilityConfig.formatPercent(100));
		assertEquals("2.5", InstabilityConfig.formatPercent(250));
		assertEquals("0.01", InstabilityConfig.formatPercent(1));
		assertEquals("100", InstabilityConfig.formatPercent(10_000));
	}

	private static int parseMinimumLimit(String raw) {
		Properties properties = new Properties();
		if (raw != null) {
			properties.setProperty("minimum-limit", raw);
		}
		return InstabilityConfig.parseMinimumLimit(properties, LoggerFactory.getLogger(InstabilityConfigTest.class));
	}
}
