package com.stellezetex.worldinstability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Properties;

import com.stellezetex.worldinstability.InstabilityConfig.LimitFormula;
import com.stellezetex.worldinstability.InstabilityConfig.LogCurve;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

class InstabilityConfigTest {
	private static final Logger LOGGER = LoggerFactory.getLogger(InstabilityConfigTest.class);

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
	void logFormulaUsesTheConfiguredCurveForBothQuotas() {
		// Break and placement percentages differ, but log mode ignores both and uses one shared curve.
		InstabilityConfig config = new InstabilityConfig(25, 100, 0).withLogCurve(10.0, 15.0, 0.0);
		assertTrue(config.usesLogFormula());

		assertEquals(0, config.breakLimitFor(0));
		assertEquals(4, config.breakLimitFor(1)); // 15 * log10(2) = 4.515 -> 4
		assertEquals(30, config.breakLimitFor(99)); // 15 * log10(100) = 30
		assertEquals(45, config.breakLimitFor(999)); // 15 * log10(1000) = 45
		assertEquals(60, config.breakLimitFor(9_999)); // 15 * log10(10000) = 60
		assertEquals(65, config.breakLimitFor(25_095));
		assertEquals(90, config.breakLimitFor(1_000_000));
		assertEquals(139, config.breakLimitFor(Integer.MAX_VALUE));

		assertEquals(65, config.placeLimitFor(25_095));
		assertEquals(30, config.placeLimitFor(99));
	}

	@Test
	void logFormulaStillAppliesMinimumLimit() {
		InstabilityConfig config = new InstabilityConfig(25, 25, 15).withLogCurve(10.0, 15.0, 0.0);

		assertEquals(15, config.breakLimitFor(0)); // 15 * log10(1) = 0 -> minimum 15
		assertEquals(15, config.breakLimitFor(1)); // 4.515 -> minimum 15
		assertEquals(15, config.breakLimitFor(10)); // 15.62 -> 15
		assertEquals(16, config.breakLimitFor(11)); // 16.18 -> 16
		assertEquals(30, config.breakLimitFor(99));
		assertEquals(15, config.placeLimitFor(0));
		assertEquals(30, config.placeLimitFor(99));
	}

	@Test
	void logFormulaSupportsCustomBaseScaleAndOffset() {
		InstabilityConfig binary = new InstabilityConfig(25, 25, 0).withLogCurve(2.0, 10.0, 0.0);
		assertEquals(10, binary.breakLimitFor(1)); // 10 * log2(2)
		assertEquals(20, binary.breakLimitFor(3)); // 10 * log2(4)
		assertEquals(40, binary.breakLimitFor(15)); // 10 * log2(16)

		InstabilityConfig positiveOffset = new InstabilityConfig(25, 25, 0).withLogCurve(10.0, 15.0, 2.5);
		assertEquals(2, positiveOffset.breakLimitFor(0)); // floor(2.5)
		assertEquals(32, positiveOffset.breakLimitFor(99)); // floor(30 + 2.5)

		InstabilityConfig negativeOffset = new InstabilityConfig(25, 25, 0).withLogCurve(10.0, 15.0, -5.0);
		assertEquals(0, negativeOffset.breakLimitFor(0)); // negative result clamped to 0
		assertEquals(25, negativeOffset.breakLimitFor(99)); // 30 - 5
	}

	@Test
	void logFormulaClampsVeryLargeResultsToIntegerMax() {
		InstabilityConfig hugeScale = new InstabilityConfig(25, 25, 0).withLogCurve(10.0, 1.0e12, 0.0);
		assertEquals(Integer.MAX_VALUE, hugeScale.breakLimitFor(99));

		InstabilityConfig hugeOffset = new InstabilityConfig(25, 25, 0).withLogCurve(10.0, 15.0, 1.0e20);
		assertEquals(Integer.MAX_VALUE, hugeOffset.breakLimitFor(0));
	}

	@Test
	void limitRuleSummaryDescribesTheActiveFormulaOnly() {
		InstabilityConfig percent = new InstabilityConfig(25, 100, 15);
		assertFalse(percent.usesLogFormula());
		assertEquals("破坏上限 0.25%，放置上限 1%", percent.limitRuleSummary());

		InstabilityConfig log = percent.withLogCurve(10.0, 15.0, 0.0);
		assertTrue(log.usesLogFormula());
		assertEquals("上限按对数曲线计算", log.limitRuleSummary());
	}

	@Test
	void limitFormulaParsingDefaultsToPercentAndAcceptsLog() {
		assertEquals(LimitFormula.PERCENT, parseFormula(null));
		assertEquals(LimitFormula.PERCENT, parseFormula(""));
		assertEquals(LimitFormula.PERCENT, parseFormula("   "));
		assertEquals(LimitFormula.PERCENT, parseFormula("percent"));
		assertEquals(LimitFormula.PERCENT, parseFormula(" PERCENT "));
		assertEquals(LimitFormula.LOG, parseFormula("log"));
		assertEquals(LimitFormula.LOG, parseFormula(" LOG "));
		assertEquals(LimitFormula.PERCENT, parseFormula("quadratic"));
	}

	@Test
	void logCurveParsingUsesDefaultsAndValidatesRanges() {
		LogCurve defaults = parseCurve(null, null, null);
		assertEquals(10.0, defaults.base());
		assertEquals(15.0, defaults.scale());
		assertEquals(0.0, defaults.offset());

		LogCurve custom = parseCurve("2", "10.5", "-3.25");
		assertEquals(2.0, custom.base());
		assertEquals(10.5, custom.scale());
		assertEquals(-3.25, custom.offset());

		// Out-of-range base and scale fall back individually; the valid scale is preserved.
		LogCurve invalidBase = parseCurve("1", "10", "0");
		assertEquals(10.0, invalidBase.base());
		assertEquals(10.0, invalidBase.scale());
		assertEquals(0.0, invalidBase.offset());

		LogCurve invalidValues = parseCurve("0", "-2", "NaN");
		assertEquals(10.0, invalidValues.base());
		assertEquals(15.0, invalidValues.scale());
		assertEquals(0.0, invalidValues.offset());

		LogCurve nonFinite = parseCurve("Infinity", "Infinity", "abc");
		assertEquals(10.0, nonFinite.base());
		assertEquals(15.0, nonFinite.scale());
		assertEquals(0.0, nonFinite.offset());

		LogCurve whitespace = parseCurve(" 2 ", " 10 ", " -2 ");
		assertEquals(2.0, whitespace.base());
		assertEquals(10.0, whitespace.scale());
		assertEquals(-2.0, whitespace.offset());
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
		return InstabilityConfig.parseMinimumLimit(properties, LOGGER);
	}

	private static LimitFormula parseFormula(String raw) {
		Properties properties = new Properties();
		if (raw != null) {
			properties.setProperty("limit-formula", raw);
		}
		return InstabilityConfig.parseLimitFormula(properties, LOGGER);
	}

	private static LogCurve parseCurve(String base, String scale, String offset) {
		Properties properties = new Properties();
		if (base != null) {
			properties.setProperty("log-base", base);
		}
		if (scale != null) {
			properties.setProperty("log-scale", scale);
		}
		if (offset != null) {
			properties.setProperty("log-offset", offset);
		}
		return InstabilityConfig.parseLogCurve(properties, LOGGER);
	}
}