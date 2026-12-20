package com.stellezetex.worldinstability;

import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;

/**
 * Server configuration. Quotas are calculated from the original block count of a chunk using
 * either a percentage formula or a logarithmic curve, with a shared minimum quota, and are
 * shared by every player in that dimension/chunk.
 *
 * <p>Percentages are stored as basis points (1% = 100 basis points) so that quota checks use
 * exact integer arithmetic.</p>
 */
public record InstabilityConfig(int breakBasisPoints, int placeBasisPoints, int minimumLimit,
		LimitFormula formula, LogCurve logCurve) {
	/** 0.25% of the original block count, close to the previous fixed 64-block default. */
	public static final int DEFAULT_BREAK_BASIS_POINTS = 25;
	public static final int DEFAULT_PLACE_BASIS_POINTS = 25;
	/** Both quotas never go below this value, regardless of which formula is used. */
	public static final int DEFAULT_MINIMUM_LIMIT = 15;
	public static final double DEFAULT_LOG_BASE = 10.0;
	public static final double DEFAULT_LOG_SCALE = 15.0;
	public static final double DEFAULT_LOG_OFFSET = 0.0;

	/** Guards floor() against tiny floating point errors at exact integer boundaries. */
	private static final double LOG_FLOOR_EPSILON = 1.0e-9;

	private static final String FILE_NAME = "world-instability.properties";
	private static final String BREAK_PERCENT_KEY = "break-limit-percent";
	private static final String PLACE_PERCENT_KEY = "place-limit-percent";
	private static final String MINIMUM_LIMIT_KEY = "minimum-limit";
	private static final String LIMIT_FORMULA_KEY = "limit-formula";
	private static final String LOG_BASE_KEY = "log-base";
	private static final String LOG_SCALE_KEY = "log-scale";
	private static final String LOG_OFFSET_KEY = "log-offset";

	public InstabilityConfig(int breakBasisPoints, int placeBasisPoints, int minimumLimit) {
		this(breakBasisPoints, placeBasisPoints, minimumLimit, LimitFormula.PERCENT, LogCurve.DEFAULT);
	}

	public enum LimitFormula {
		PERCENT,
		LOG
	}

	public record LogCurve(double base, double scale, double offset) {
		public static final LogCurve DEFAULT = new LogCurve(
				InstabilityConfig.DEFAULT_LOG_BASE,
				InstabilityConfig.DEFAULT_LOG_SCALE,
				InstabilityConfig.DEFAULT_LOG_OFFSET
		);
	}

	public static InstabilityConfig load(Logger logger) {
		Path configDir = FabricLoader.getInstance().getConfigDir();
		Path configPath = configDir.resolve(FILE_NAME);
		Properties properties = new Properties();

		if (Files.isRegularFile(configPath)) {
			try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
				properties.load(reader);
			} catch (IOException | IllegalArgumentException e) {
				logger.warn("Could not read {}; using default limits.", configPath, e);
			}
		} else {
			properties.setProperty(BREAK_PERCENT_KEY, formatPercent(DEFAULT_BREAK_BASIS_POINTS));
			properties.setProperty(PLACE_PERCENT_KEY, formatPercent(DEFAULT_PLACE_BASIS_POINTS));
			properties.setProperty(MINIMUM_LIMIT_KEY, Integer.toString(DEFAULT_MINIMUM_LIMIT));
			properties.setProperty(LIMIT_FORMULA_KEY, "percent");
			properties.setProperty(LOG_BASE_KEY, formatNumber(DEFAULT_LOG_BASE));
			properties.setProperty(LOG_SCALE_KEY, formatNumber(DEFAULT_LOG_SCALE));
			properties.setProperty(LOG_OFFSET_KEY, formatNumber(DEFAULT_LOG_OFFSET));
			writeDefaultFile(configDir, configPath, properties, logger);
		}

		int breakBasisPoints = parseBasisPoints(properties, BREAK_PERCENT_KEY, DEFAULT_BREAK_BASIS_POINTS, logger);
		int placeBasisPoints = parseBasisPoints(properties, PLACE_PERCENT_KEY, DEFAULT_PLACE_BASIS_POINTS, logger);
		int minimumLimit = parseMinimumLimit(properties, logger);
		LimitFormula formula = parseLimitFormula(properties, logger);
		LogCurve logCurve = formula == LimitFormula.LOG ? parseLogCurve(properties, logger) : LogCurve.DEFAULT;
		return new InstabilityConfig(breakBasisPoints, placeBasisPoints, minimumLimit, formula, logCurve);
	}

	public InstabilityConfig withLogCurve(double base, double scale, double offset) {
		return new InstabilityConfig(this.breakBasisPoints, this.placeBasisPoints, this.minimumLimit,
				LimitFormula.LOG, new LogCurve(base, scale, offset));
	}

	private static int parseBasisPoints(Properties properties, String key, int fallback, Logger logger) {
		String raw = properties.getProperty(key);
		if (raw == null || raw.isBlank()) {
			return fallback;
		}

		try {
			double percent = Double.parseDouble(raw.trim());
			if (!Double.isFinite(percent) || percent <= 0.0 || percent > 100.0) {
				logger.warn("Config value {}={} must be greater than 0 and at most 100; using {}%.",
						key, raw, formatPercent(fallback));
				return fallback;
			}

			int basisPoints = (int) Math.round(percent * 100.0);
			if (basisPoints < 1) {
				logger.warn("Config value {}={} is below the minimum of 0.01%; using {}%.",
						key, raw, formatPercent(fallback));
				return fallback;
			}
			return basisPoints;
		} catch (NumberFormatException e) {
			logger.warn("Config value {}={} is not a number; using {}%.", key, raw, formatPercent(fallback));
			return fallback;
		}
	}

	static int parseMinimumLimit(Properties properties, Logger logger) {
		String raw = properties.getProperty(MINIMUM_LIMIT_KEY);
		if (raw == null || raw.isBlank()) {
			return DEFAULT_MINIMUM_LIMIT;
		}

		try {
			int value = Integer.parseInt(raw.trim());
			if (value < 0) {
				logger.warn("Config value {}={} must be a non-negative integer; using {}.",
						MINIMUM_LIMIT_KEY, raw, DEFAULT_MINIMUM_LIMIT);
				return DEFAULT_MINIMUM_LIMIT;
			}
			return value;
		} catch (NumberFormatException e) {
			logger.warn("Config value {}={} is not an integer; using {}.",
					MINIMUM_LIMIT_KEY, raw, DEFAULT_MINIMUM_LIMIT);
			return DEFAULT_MINIMUM_LIMIT;
		}
	}

	static LimitFormula parseLimitFormula(Properties properties, Logger logger) {
		String raw = properties.getProperty(LIMIT_FORMULA_KEY);
		if (raw == null || raw.isBlank()) {
			return LimitFormula.PERCENT;
		}

		String value = raw.trim().toLowerCase(Locale.ROOT);
		return switch (value) {
			case "percent" -> LimitFormula.PERCENT;
			case "log" -> LimitFormula.LOG;
			default -> {
				logger.warn("Config value {}={} must be 'percent' or 'log'; using percent.",
						LIMIT_FORMULA_KEY, raw);
				yield LimitFormula.PERCENT;
			}
		};
	}

	static LogCurve parseLogCurve(Properties properties, Logger logger) {
		double base = parseLogParameter(properties, LOG_BASE_KEY, DEFAULT_LOG_BASE, logger);
		if (base <= 1.0) {
			logger.warn("Config value {}={} must be greater than 1; using {}.",
					LOG_BASE_KEY, formatNumber(base), formatNumber(DEFAULT_LOG_BASE));
			base = DEFAULT_LOG_BASE;
		}

		double scale = parseLogParameter(properties, LOG_SCALE_KEY, DEFAULT_LOG_SCALE, logger);
		if (scale < 0.0) {
			logger.warn("Config value {}={} must be non-negative; using {}.",
					LOG_SCALE_KEY, formatNumber(scale), formatNumber(DEFAULT_LOG_SCALE));
			scale = DEFAULT_LOG_SCALE;
		}

		double offset = parseLogParameter(properties, LOG_OFFSET_KEY, DEFAULT_LOG_OFFSET, logger);
		return new LogCurve(base, scale, offset);
	}

	private static double parseLogParameter(Properties properties, String key, double fallback, Logger logger) {
		String raw = properties.getProperty(key);
		if (raw == null || raw.isBlank()) {
			return fallback;
		}

		try {
			double value = Double.parseDouble(raw.trim());
			if (!Double.isFinite(value)) {
				logger.warn("Config value {}={} must be a finite number; using {}.",
						key, raw, formatNumber(fallback));
				return fallback;
			}
			return value;
		} catch (NumberFormatException e) {
			logger.warn("Config value {}={} is not a number; using {}.", key, raw, formatNumber(fallback));
			return fallback;
		}
	}

	private static void writeDefaultFile(Path configDir, Path configPath, Properties properties, Logger logger) {
		StringBuilder text = new StringBuilder();
		text.append("# World Instability server configuration\n");
		text.append("# Counts are shared by all players, separately for each dimension and chunk.\n");
		text.append("# originalBlockCount is counted when chunk generation completes: every block\n");
		text.append("# position in the chunk except air and unbreakable blocks (negative destroy speed).\n");
		text.append("# Baseline counts are stored with the world and do not change when blocks are edited.\n");
		text.append("# Reaching a limit blocks new direct breaks/placements in that chunk.\n");
		text.append("# After editing this file, run /worldinstability reload as an operator to apply it.\n");
		text.append("# percent formula: limit = max(minimum-limit, floor(originalBlockCount * percent / 100)).\n");
		text.append("# log formula:     limit = max(minimum-limit, floor(log-scale * log_base(1 + originalBlockCount) + log-offset)).\n");
		text.append("# break-limit-percent / place-limit-percent are percentages between 0.01 and 100 (at most two decimals).\n");
		text.append("# They are only used when limit-formula=percent; log formula uses the same curve for both quotas.\n");
		text.append("# minimum-limit is a non-negative integer applied to both quotas in both modes; 0 disables it.\n");
		text.append("# limit-formula is 'percent' (default) or 'log'.\n");
		text.append("# log-base must be > 1; log-scale must be >= 0; log-offset may be negative. All three are decimals.\n");
		text.append(BREAK_PERCENT_KEY).append('=').append(properties.getProperty(BREAK_PERCENT_KEY)).append('\n');
		text.append(PLACE_PERCENT_KEY).append('=').append(properties.getProperty(PLACE_PERCENT_KEY)).append('\n');
		text.append(MINIMUM_LIMIT_KEY).append('=').append(properties.getProperty(MINIMUM_LIMIT_KEY)).append('\n');
		text.append(LIMIT_FORMULA_KEY).append('=').append(properties.getProperty(LIMIT_FORMULA_KEY)).append('\n');
		text.append(LOG_BASE_KEY).append('=').append(properties.getProperty(LOG_BASE_KEY)).append('\n');
		text.append(LOG_SCALE_KEY).append('=').append(properties.getProperty(LOG_SCALE_KEY)).append('\n');
		text.append(LOG_OFFSET_KEY).append('=').append(properties.getProperty(LOG_OFFSET_KEY)).append('\n');

		try {
			Files.createDirectories(configDir);
			Files.writeString(configPath, text.toString(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			logger.warn("Could not write default config file {}; using defaults for this run.", configPath, e);
		}
	}

	public double breakPercent() {
		return this.breakBasisPoints / 100.0;
	}

	public double placePercent() {
		return this.placeBasisPoints / 100.0;
	}

	public boolean usesLogFormula() {
		return this.formula == LimitFormula.LOG;
	}

	/**
	 * Short formula description for status/list output. Deliberately does not include parameter
	 * values or the minimum; those are configuration details, not game HUD information.
	 */
	public String limitRuleSummary() {
		if (this.usesLogFormula()) {
			return "上限按对数曲线计算";
		}
		return "破坏上限 " + formatPercent(this.breakBasisPoints) + "%，放置上限 "
				+ formatPercent(this.placeBasisPoints) + "%";
	}

	/**
	 * Maximum number of outstanding natural-break records allowed in a chunk with the given
	 * original block count. In percent mode the percentage part is floored, then the configured
	 * minimum is applied; in log mode the configured logarithmic curve is used instead.
	 */
	public int breakLimitFor(int originalBlockCount) {
		return this.effectiveLimitFor(originalBlockCount, this.breakBasisPoints);
	}

	public int placeLimitFor(int originalBlockCount) {
		return this.effectiveLimitFor(originalBlockCount, this.placeBasisPoints);
	}

	private int effectiveLimitFor(int originalBlockCount, int basisPoints) {
		if (this.usesLogFormula()) {
			return logarithmicLimitFor(originalBlockCount, this.minimumLimit, this.logCurve);
		}
		return limitFor(originalBlockCount, basisPoints, this.minimumLimit);
	}

	/**
	 * Percent formula: {@code max(minimumLimit, floor(originalBlockCount * basisPoints / 10000))}.
	 */
	static int limitFor(int originalBlockCount, int basisPoints, int minimumLimit) {
		long percentageLimit = originalBlockCount <= 0 || basisPoints <= 0
				? 0L
				: (long) originalBlockCount * basisPoints / 10_000L;
		long limit = Math.max(percentageLimit, Math.max(0, minimumLimit));
		return (int) Math.min(Integer.MAX_VALUE, limit);
	}

	/**
	 * Logarithmic formula: {@code max(minimumLimit, floor(scale * log_base(1 + originalBlockCount) + offset))}.
	 */
	static int logarithmicLimitFor(int originalBlockCount, int minimumLimit, LogCurve curve) {
		double logarithm = Math.log1p(Math.max(0, originalBlockCount)) / Math.log(curve.base());
		double value = Math.floor(curve.scale() * logarithm + curve.offset() + LOG_FLOOR_EPSILON);
		if (Double.isNaN(value)) {
			value = 0.0;
		}
		long limit = (long) Math.max(value, (double) Math.max(0, minimumLimit));
		return (int) Math.min(Integer.MAX_VALUE, limit);
	}

	public static String formatPercent(int basisPoints) {
		return BigDecimal.valueOf(basisPoints, 2).stripTrailingZeros().toPlainString();
	}

	private static String formatNumber(double value) {
		return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
	}
}