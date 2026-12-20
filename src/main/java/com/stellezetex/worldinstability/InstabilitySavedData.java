package com.stellezetex.worldinstability;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * World-level, server-authoritative state for World Instability.
 *
 * <p>All records are keyed by dimension and chunk coordinates, so every player on the
 * server contributes to and is limited by the same per-chunk counters. Each chunk also stores
 * its original block count (the denominator of the percentage limits); that baseline is
 * captured at generation completion and is intentionally preserved by reset commands.</p>
 */
public final class InstabilitySavedData extends SavedData {
	public static final String DATA_ID = "world-instability";

	private static final Codec<OriginalCountEntry> ORIGINAL_COUNT_CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Identifier.CODEC.fieldOf("dimension").forGetter(OriginalCountEntry::dimension),
			Codec.INT.fieldOf("chunkX").forGetter(OriginalCountEntry::chunkX),
			Codec.INT.fieldOf("chunkZ").forGetter(OriginalCountEntry::chunkZ),
			Codec.INT.fieldOf("originalBlockCount").forGetter(OriginalCountEntry::originalBlockCount)
	).apply(instance, OriginalCountEntry::new));

	private static final Codec<BreakRecord> BREAK_CODEC = RecordCodecBuilder.create(instance -> instance.group(
			BlockPos.CODEC.fieldOf("pos").forGetter(BreakRecord::pos),
			Identifier.CODEC.fieldOf("block").forGetter(BreakRecord::block)
	).apply(instance, BreakRecord::new));

	private static final Codec<PlacementRecord> PLACEMENT_CODEC = RecordCodecBuilder.create(instance -> instance.group(
			BlockPos.CODEC.fieldOf("pos").forGetter(PlacementRecord::pos),
			Identifier.CODEC.fieldOf("block").forGetter(PlacementRecord::block)
	).apply(instance, PlacementRecord::new));

	private static final Codec<ChunkEntry> CHUNK_CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Identifier.CODEC.fieldOf("dimension").forGetter(ChunkEntry::dimension),
			Codec.INT.fieldOf("chunkX").forGetter(ChunkEntry::chunkX),
			Codec.INT.fieldOf("chunkZ").forGetter(ChunkEntry::chunkZ),
			BREAK_CODEC.listOf().optionalFieldOf("breaks", List.of()).forGetter(ChunkEntry::breaks),
			PLACEMENT_CODEC.listOf().optionalFieldOf("placements", List.of()).forGetter(ChunkEntry::placements)
	).apply(instance, ChunkEntry::new));

	private static final Codec<InstabilitySavedData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			ORIGINAL_COUNT_CODEC.listOf().optionalFieldOf("originalCounts", List.of())
					.forGetter(InstabilitySavedData::toOriginalCountEntries),
			CHUNK_CODEC.listOf().optionalFieldOf("chunks", List.of())
					.forGetter(InstabilitySavedData::toChunkEntries)
	).apply(instance, InstabilitySavedData::fromStoredData));

	/*
	 * SavedDataType requires a vanilla DataFixTypes constant. Our custom data has no
	 * vanilla fixers; the value is not consulted when the stored DataVersion is current.
	 */
	public static final SavedDataType<InstabilitySavedData> TYPE = new SavedDataType<>(
			DATA_ID,
			InstabilitySavedData::new,
			CODEC,
			DataFixTypes.SAVED_DATA_STOPWATCHES
	);

	/** Original block count per chunk (not loaded = no entry yet). */
	private final Map<ChunkKey, Integer> originalBlockCounts = new LinkedHashMap<>();
	/** Outstanding quota records per chunk. */
	private final Map<ChunkKey, ChunkLedger> chunks = new LinkedHashMap<>();

	public InstabilitySavedData() {
	}

	private static InstabilitySavedData fromStoredData(List<OriginalCountEntry> originalCounts,
			List<ChunkEntry> entries) {
		InstabilitySavedData data = new InstabilitySavedData();

		for (OriginalCountEntry entry : originalCounts) {
			if (entry.originalBlockCount() >= 0) {
				data.originalBlockCounts.put(
						new ChunkKey(entry.dimension(), entry.chunkX(), entry.chunkZ()),
						entry.originalBlockCount()
				);
			}
		}

		for (ChunkEntry entry : entries) {
			ChunkLedger ledger = data.getOrCreateLedger(new ChunkKey(entry.dimension(), entry.chunkX(), entry.chunkZ()));
			ledger.breaks.addAll(entry.breaks());
			ledger.placements.addAll(entry.placements());
		}

		data.chunks.values().removeIf(ChunkLedger::isEmpty);
		return data;
	}

	private List<OriginalCountEntry> toOriginalCountEntries() {
		List<OriginalCountEntry> entries = new ArrayList<>();

		for (Map.Entry<ChunkKey, Integer> entry : this.originalBlockCounts.entrySet()) {
			ChunkKey key = entry.getKey();
			entries.add(new OriginalCountEntry(key.dimension(), key.chunkX(), key.chunkZ(), entry.getValue()));
		}

		return entries;
	}

	private List<ChunkEntry> toChunkEntries() {
		List<ChunkEntry> entries = new ArrayList<>();

		for (Map.Entry<ChunkKey, ChunkLedger> entry : this.chunks.entrySet()) {
			ChunkKey key = entry.getKey();
			ChunkLedger ledger = entry.getValue();
			if (ledger.isEmpty()) {
				continue;
			}

			entries.add(new ChunkEntry(
					key.dimension(),
					key.chunkX(),
					key.chunkZ(),
					List.copyOf(ledger.breaks),
					List.copyOf(ledger.placements)
			));
		}

		return entries;
	}

	/**
	 * @return the stored original block count for the chunk, or {@code null} if it has not been
	 *         captured yet (for example a chunk from a world created before this mod was added)
	 */
	public Integer getOriginalBlockCount(ChunkKey key) {
		return this.originalBlockCounts.get(key);
	}

	public void setOriginalBlockCount(ChunkKey key, int originalBlockCount) {
		if (originalBlockCount < 0) {
			throw new IllegalArgumentException("originalBlockCount must not be negative");
		}

		Integer previous = this.originalBlockCounts.put(key, originalBlockCount);
		if (previous == null || previous != originalBlockCount) {
			this.setDirty();
		}
	}

	public ChunkLedger getLedger(ChunkKey key) {
		return this.chunks.get(key);
	}

	public ChunkLedger getOrCreateLedger(ChunkKey key) {
		return this.chunks.computeIfAbsent(key, ignored -> new ChunkLedger());
	}

	public void cleanupIfEmpty(ChunkKey key) {
		ChunkLedger ledger = this.chunks.get(key);
		if (ledger != null && ledger.isEmpty()) {
			this.chunks.remove(key);
		}
	}

	/**
	 * Read-only live view used by the manager for periodic reconciliation.
	 */
	public Map<ChunkKey, ChunkLedger> chunks() {
		return Collections.unmodifiableMap(this.chunks);
	}

	/**
	 * Clears the quota records of one chunk. Its original-block baseline is kept because it
	 * describes the generated chunk, not the quota state.
	 */
	public void clearChunk(ChunkKey key) {
		if (this.chunks.remove(key) != null) {
			this.setDirty();
		}
	}

	/**
	 * Clears every quota record. Original-block baselines are intentionally kept so limits
	 * remain comparable after an operator reset.
	 */
	public int clearAll() {
		int count = this.chunks.size();
		if (count > 0) {
			this.chunks.clear();
			this.setDirty();
		}
		return count;
	}

	public record ChunkKey(Identifier dimension, int chunkX, int chunkZ) {
	}

	public record BreakRecord(BlockPos pos, Identifier block) {
	}

	public record PlacementRecord(BlockPos pos, Identifier block) {
	}

	private record OriginalCountEntry(Identifier dimension, int chunkX, int chunkZ, int originalBlockCount) {
	}

	private record ChunkEntry(Identifier dimension, int chunkX, int chunkZ, List<BreakRecord> breaks,
			List<PlacementRecord> placements) {
	}

	/**
	 * Mutable per-chunk ledger. A chunk has two shared counters, both derived from
	 * outstanding records:
	 * <ul>
	 *     <li>breaks: natural blocks broken by a player and not yet restored</li>
	 *     <li>placements: player-placed non-natural blocks not yet reclaimed</li>
	 * </ul>
	 */
	public static final class ChunkLedger {
		private final List<BreakRecord> breaks = new ArrayList<>();
		private final List<PlacementRecord> placements = new ArrayList<>();

		public int breakCount() {
			return this.breaks.size();
		}

		public int placementCount() {
			return this.placements.size();
		}

		public boolean isEmpty() {
			return this.breaks.isEmpty() && this.placements.isEmpty();
		}

		public boolean hasBreakAt(BlockPos pos, Identifier block) {
			for (BreakRecord record : this.breaks) {
				if (record.pos().equals(pos) && record.block().equals(block)) {
					return true;
				}
			}
			return false;
		}

		public int clearBreaksAt(BlockPos pos, Identifier block) {
			int before = this.breaks.size();
			this.breaks.removeIf(record -> record.pos().equals(pos) && record.block().equals(block));
			return before - this.breaks.size();
		}

		public PlacementRecord placementAt(BlockPos pos) {
			for (PlacementRecord record : this.placements) {
				if (record.pos().equals(pos)) {
					return record;
				}
			}
			return null;
		}

		public boolean hasPlacementAt(BlockPos pos, Identifier block) {
			PlacementRecord record = this.placementAt(pos);
			return record != null && record.block().equals(block);
		}

		public boolean removePlacementAt(BlockPos pos) {
			return this.placements.removeIf(record -> record.pos().equals(pos));
		}

		public void addBreak(BlockPos pos, Identifier block) {
			this.breaks.add(new BreakRecord(pos.immutable(), block));
		}

		/**
		 * Adds a placement record, replacing an earlier active record at the same position
		 * (for example placing a second slab in the same block cell).
		 */
		public void putPlacement(BlockPos pos, Identifier block) {
			this.removePlacementAt(pos);
			this.placements.add(new PlacementRecord(pos.immutable(), block));
		}

		public void removePlacement(PlacementRecord record) {
			this.placements.remove(record);
		}

		public List<BreakRecord> breakRecords() {
			return this.breaks;
		}

		public List<PlacementRecord> placementRecords() {
			return this.placements;
		}
	}
}