package com.stellezetex.worldinstability;

import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;

/**
 * Server configuration. Limits are percentages of the original block count of a chunk, with a
 * shared minimum quota, and are shared by every player in that dimension/chunk.
 *
 * <p>Percentages are stored as basis points (1% = 100 basis points) so that quota checks use
 * exact integer arithmetic.</p>
 */
public record InstabilityConfig(int breakBasisPoints, int placeBasisPoints, int minimumLimit) {
	/** 0.25% of the original block count, close to the previous fixed 64-block default. */
	public static final int DEFAULT_BREAK_BASIS_POINTS = 25;
	public static final int DEFAULT_PLACE_BASIS_POINTS = 25;
	/** Both quotas never go below this value, regardless of how small the percentage limit is. */
	public static final int DEFAULT_MINIMUM_LIMIT = 15;

	private static final String FILE_NAME = "world-instability.properties";
	private static final String BREAK_PERCENT_KEY = "break-limit-percent";
	private static final String PLACE_PERCENT_KEY = "place-limit-percent";
	private static final String MINIMUM_LIMIT_KEY = "minimum-limit";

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
			writeDefaultFile(configDir, configPath, properties, logger);
		}

		int breakBasisPoints = parseBasisPoints(properties, BREAK_PERCENT_KEY, DEFAULT_BREAK_BASIS_POINTS, logger);
		int placeBasisPoints = parseBasisPoints(properties, PLACE_PERCENT_KEY, DEFAULT_PLACE_BASIS_POINTS, logger);
		int minimumLimit = parseMinimumLimit(properties, logger);
		return new InstabilityConfig(breakBasisPoints, placeBasisPoints, minimumLimit);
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

	private static void writeDefaultFile(Path configDir, Path configPath, Properties properties, Logger logger) {
		StringBuilder text = new StringBuilder();
		text.append("# World Instability server configuration\n");
		text.append("# Counts are shared by all players, separately for each dimension and chunk.\n");
		text.append("# For a chunk, the limit is max(minimum-limit, floor(originalBlockCount * percent / 100)).\n");
		text.append("# originalBlockCount is counted when chunk generation completes: every block\n");
		text.append("# position in the chunk except air and unbreakable blocks (negative destroy speed).\n");
		text.append("# Baseline counts are stored with the world and do not change when blocks are edited.\n");
		text.append("# Reaching a limit blocks new direct breaks/placements in that chunk.\n");
		text.append("# Values are percentages between 0.01 and 100, with at most two decimal places.\n");
		text.append("# minimum-limit is a non-negative integer applied to both break and placement quotas.\n");
		text.append("# Set it to 0 to disable the minimum.\n");
		text.append(BREAK_PERCENT_KEY).append('=').append(properties.getProperty(BREAK_PERCENT_KEY)).append('\n');
		text.append(PLACE_PERCENT_KEY).append('=').append(properties.getProperty(PLACE_PERCENT_KEY)).append('\n');
		text.append(MINIMUM_LIMIT_KEY).append('=').append(properties.getProperty(MINIMUM_LIMIT_KEY)).append('\n');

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

	/**
	 * Maximum number of outstanding natural-break records allowed in a chunk with the given
	 * original block count. The percentage part is floored, then the configured minimum is
	 * applied: {@code max(minimumLimit, floor(originalBlockCount * basisPoints / 10000))}.
	 */
	public int breakLimitFor(int originalBlockCount) {
		return limitFor(originalBlockCount, this.breakBasisPoints, this.minimumLimit);
	}

	public int placeLimitFor(int originalBlockCount) {
		return limitFor(originalBlockCount, this.placeBasisPoints, this.minimumLimit);
	}

	static int limitFor(int originalBlockCount, int basisPoints, int minimumLimit) {
		long percentageLimit = originalBlockCount <= 0 || basisPoints <= 0
				? 0L
				: (long) originalBlockCount * basisPoints / 10_000L;
		long limit = Math.max(percentageLimit, Math.max(0, minimumLimit));
		return (int) Math.min(Integer.MAX_VALUE, limit);
	}

	public static String formatPercent(int basisPoints) {
		return BigDecimal.valueOf(basisPoints, 2).stripTrailingZeros().toPlainString();
	}
}
