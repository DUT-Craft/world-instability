package com.stellezetex.worldinstability;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.stellezetex.worldinstability.InstabilitySavedData.BreakRecord;
import com.stellezetex.worldinstability.InstabilitySavedData.ChunkKey;
import com.stellezetex.worldinstability.InstabilitySavedData.ChunkLedger;
import com.stellezetex.worldinstability.InstabilitySavedData.PlacementRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DoubleHighBlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Enforces the two shared, per-chunk quotas and owns the interactions with the server world.
 *
 * <p>Counters are derived from active records: a break record exists until the original block
 * type is placed back at the same position; a placement record exists until the block is
 * removed or transformed away (or the block is broken by a player).</p>
 */
public final class InstabilityManager {
	public static final int PAGE_SIZE = 10;

	private static final int RECONCILE_INTERVAL_TICKS = 20;
	private static final int NOTICE_COOLDOWN_TICKS = 20;
	private static final int ACTIONBAR_REFRESH_TICKS = 10;
	private static final int ACTIONBAR_WARNING_PERCENT = 80;

	private final MinecraftServer server;
	private volatile InstabilityConfig config;
	private final InstabilitySavedData data;
	private final MarkerManager markers;
	private final Map<UUID, Long> lastNoticeTicks = new HashMap<>();
	private final Map<UUID, ActionbarWarningState> actionbarStates = new HashMap<>();
	private int ticksSinceReconcile;

	public InstabilityManager(MinecraftServer server, InstabilityConfig config) {
		this.server = server;
		this.config = config;
		this.data = server.overworld().getDataStorage().computeIfAbsent(InstabilitySavedData.TYPE);
		this.markers = new MarkerManager(server);
	}

	public InstabilityConfig config() {
		return this.config;
	}

	/**
	 * Re-reads the configuration file and swaps the live config in place. All quota
	 * calculations, displays, and actionbar warnings use the new values from the next call
	 * onwards; records and baselines are left untouched.
	 */
	public InstabilityConfig reloadConfig(Logger logger) {
		InstabilityConfig reloaded = InstabilityConfig.load(logger);
		this.config = reloaded;
		logger.info("World Instability configuration reloaded.");
		return reloaded;
	}

	/**
	 * Called once per server tick. Reconciles loaded tracked positions about once per second so
	 * blocks removed by TNT, mobs, pistons, etc. stop occupying the placement quota.
	 */
	public void tick() {
		this.markers.tick();
		if (++this.ticksSinceReconcile >= RECONCILE_INTERVAL_TICKS) {
			this.ticksSinceReconcile = 0;
			this.reconcileAllLoaded();
		}
		this.updateActionbarWarnings();
	}

	/**
	 * @return true if the direct break should be cancelled
	 */
	public boolean shouldCancelBreak(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState state) {
		ChunkKey key = chunkKey(level, pos);
		this.reconcileChunk(level, key);
		// Ensure the denominator is captured before the block is removed, even if this is the
		// first quota event in the chunk and no ledger entry exists yet.
		int breakLimit = this.breakLimit(level, key);

		ChunkLedger ledger = this.data.getLedger(key);
		if (ledger == null || state.isAir()) {
			return false;
		}

		Identifier blockId = blockId(state.getBlock());
		// Breaking a recorded player-placed block is a remedial action: it is allowed even when
		// the shared break quota is full, and it never increases the break counter.
		if (ledger.hasPlacementAt(pos, blockId)) {
			return false;
		}

		if (ledger.breakCount() >= breakLimit) {
			this.notifyDenied(player, "此区块的破坏额度已满（" + ledger.breakCount() + "/" + breakLimit
					+ "）：请先将原方块填回原位。");
			return true;
		}
		return false;
	}

	/**
	 * Records a block break that already happened. A direct break of a recorded player-placed
	 * block consumes that placement record instead of creating a natural-break record.
	 */
	public void onBlockBroken(ServerLevel level, BlockPos pos, BlockState state) {
		ChunkKey key = chunkKey(level, pos);
		ChunkLedger ledger = this.data.getOrCreateLedger(key);
		Identifier brokenBlock = blockId(state.getBlock());

		PlacementRecord record = ledger.placementAt(pos);
		if (record != null && record.block().equals(brokenBlock)) {
			ledger.removePlacement(record);
		} else {
			ledger.addBreak(pos, brokenBlock);
		}
		this.data.setDirty();

		// Reconcile after the world changed: for example, breaking one half of a door removes
		// the other placed half too, releasing that placement record as well.
		this.reconcileChunk(level, key);
		this.data.cleanupIfEmpty(key);
	}

	/**
	 * Checks a direct BlockItem placement before it mutates the world.
	 *
	 * @return the plan to commit after {@code BlockItem.placeBlock} returns true, or null if
	 *         the placement must be denied
	 */
	public PlacementPlan planPlacement(ServerLevel level, ServerPlayer player, BlockItem item,
			BlockPlaceContext context, BlockState state) {
		List<BlockPos> targetPositions = placementPositions(item, context.getClickedPos(), state);
		Identifier placedBlock = blockId(state.getBlock());
		List<PlannedBlock> planned = new ArrayList<>();
		Map<ChunkKey, Integer> addedByChunk = new LinkedHashMap<>();

		for (BlockPos pos : targetPositions) {
			ChunkKey key = chunkKey(level, pos);
			this.ensureBaseline(level, key);
			this.reconcileChunk(level, key);

			ChunkLedger ledger = this.data.getLedger(key);
			boolean repair = ledger != null && ledger.hasBreakAt(pos, placedBlock);
			planned.add(new PlannedBlock(pos, placedBlock, repair));
			if (!repair) {
				addedByChunk.merge(key, 1, Integer::sum);
			}
		}

		for (Map.Entry<ChunkKey, Integer> entry : addedByChunk.entrySet()) {
			ChunkLedger ledger = this.data.getLedger(entry.getKey());
			int current = ledger == null ? 0 : ledger.placementCount();
			int added = entry.getValue();
			int limit = this.placeLimit(level, entry.getKey());

			if (current + added > limit) {
				this.resync(level, player, targetPositions);
				this.notifyDenied(player, "此区块的放置额度不足（当前 " + current + "/" + limit
						+ "，本次放置需要 " + added + "）：请先破坏玩家放置的方块。");
				return null;
			}
		}

		return new PlacementPlan(List.copyOf(planned));
	}

	/**
	 * Commits ledger changes after the actual block placement succeeded.
	 */
	public void commitPlacement(ServerLevel level, PlacementPlan plan) {
		boolean changed = false;

		for (PlannedBlock planned : plan.blocks()) {
			ChunkKey key = chunkKey(level, planned.pos());
			ChunkLedger ledger = this.data.getOrCreateLedger(key);
			int removedBreaks = ledger.clearBreaksAt(planned.pos(), planned.block());
			boolean repair = planned.repair() || removedBreaks > 0;

			if (repair) {
				// A valid restoration is not recorded as a new placement. If a player-placed
				// replaceable block occupied the cell, it has been replaced too; release it.
				if (ledger.removePlacementAt(planned.pos())) {
					changed = true;
				}
			} else {
				PlacementRecord existing = ledger.placementAt(planned.pos());
				if (existing == null || !existing.block().equals(planned.block())) {
					ledger.putPlacement(planned.pos(), planned.block());
					changed = true;
				}
			}

			if (removedBreaks > 0) {
				changed = true;
			}
			this.data.cleanupIfEmpty(key);
		}

		if (changed) {
			this.data.setDirty();
		}
	}

	public ChunkStatus status(ServerLevel level, BlockPos pos) {
		ChunkKey key = chunkKey(level, pos);
		this.reconcileChunk(level, key);
		int originalBlockCount = this.ensureBaseline(level, key);
		ChunkLedger ledger = this.data.getLedger(key);
		return new ChunkStatus(
				key,
				originalBlockCount,
				ledger == null ? 0 : ledger.breakCount(),
				ledger == null ? 0 : ledger.placementCount(),
				this.config.breakLimitFor(originalBlockCount),
				this.config.placeLimitFor(originalBlockCount)
		);
	}

	/**
	 * All outstanding quota records of the chunk containing {@code pos}. The returned list is
	 * unsorted so callers can sort by their own trigger point.
	 */
	public List<VisualRecord> chunkRecords(ServerLevel level, BlockPos pos) {
		ChunkKey key = chunkKey(level, pos);
		this.reconcileChunk(level, key);
		ChunkLedger ledger = this.data.getLedger(key);
		if (ledger == null) {
			return List.of();
		}

		List<VisualRecord> records = new ArrayList<>();
		for (BreakRecord record : ledger.breakRecords()) {
			records.add(new VisualRecord(RecordKind.PENDING_BREAK, record.pos(), record.block()));
		}
		for (PlacementRecord record : ledger.placementRecords()) {
			records.add(new VisualRecord(RecordKind.PLAYER_PLACED, record.pos(), record.block()));
		}
		return records;
	}

	/**
	 * Replaces the current glow markers with markers for the given records.
	 *
	 * @return the number of marker entities spawned
	 */
	public int showMarkers(ServerLevel level, List<VisualRecord> records) {
		return this.markers.show(level, records);
	}

	public void clearMarkers() {
		this.markers.clear();
	}

	/**
	 * Returns the requested page (10 entries) of records sorted by distance to {@code origin}.
	 * Page 1 is the nearest ten records. Ties are deterministic: pending breaks first, then by
	 * coordinates and block id.
	 */
	public static List<VisualRecord> pageOfNearest(List<VisualRecord> records, Vec3 origin, int page) {
		if (records.isEmpty() || page < 1) {
			return List.of();
		}

		long fromLong = (long) (page - 1) * PAGE_SIZE;
		if (fromLong >= records.size()) {
			return List.of();
		}

		List<VisualRecord> sorted = new ArrayList<>(records);
		sorted.sort(Comparator
				.comparingDouble((VisualRecord record) -> Vec3.atCenterOf(record.pos()).distanceToSqr(origin))
				.thenComparingInt(record -> record.kind().ordinal())
				.thenComparingInt(record -> record.pos().getX())
				.thenComparingInt(record -> record.pos().getY())
				.thenComparingInt(record -> record.pos().getZ())
				.thenComparing(record -> record.block().toString()));

		int from = (int) fromLong;
		int to = Math.min(from + PAGE_SIZE, sorted.size());
		return List.copyOf(sorted.subList(from, to));
	}

	public static int pageCount(int totalRecords) {
		if (totalRecords <= 0) {
			return 0;
		}
		return (totalRecords + PAGE_SIZE - 1) / PAGE_SIZE;
	}

	/**
	 * Captures the original-block baseline for a chunk that has just finished generating or
	 * has been loaded, unless a baseline is already stored. Fabric's CHUNK_LOAD and
	 * CHUNK_GENERATE events both call this; the first call wins.
	 */
	public void onChunkAvailable(ServerLevel level, LevelChunk chunk) {
		ChunkKey key = new ChunkKey(level.dimension().identifier(), chunk.getPos().x, chunk.getPos().z);
		this.ensureBaseline(level, chunk, key);
	}

	/**
	 * Clears all outstanding records of the chunk containing {@code pos}.
	 *
	 * @return true if there was anything to clear
	 */
	public boolean resetChunk(ServerLevel level, BlockPos pos) {
		this.markers.clear();
		ChunkKey key = chunkKey(level, pos);
		boolean existed = this.data.getLedger(key) != null;
		this.data.clearChunk(key);
		return existed;
	}

	/**
	 * Clears every outstanding record in the world data.
	 *
	 * @return the number of chunks that had records
	 */
	public int resetAll() {
		this.markers.clear();
		int cleared = this.data.clearAll();
		this.lastNoticeTicks.clear();
		return cleared;
	}

	private void reconcileAllLoaded() {
		if (this.data.chunks().isEmpty()) {
			return;
		}

		for (ServerLevel level : this.server.getAllLevels()) {
			Identifier dimension = level.dimension().identifier();
			List<ChunkKey> keys = new ArrayList<>();
			for (ChunkKey key : this.data.chunks().keySet()) {
				if (key.dimension().equals(dimension)) {
					keys.add(key);
				}
			}
			for (ChunkKey key : keys) {
				this.reconcileChunk(level, key);
			}
		}
	}

	/**
	 * Drops placement records whose block no longer exists with the recorded block type.
	 * This is how non-player removals (TNT, endermen, pistons, growth replacing the block, ...)
	 * release the shared placement quota without creating any player break count.
	 */
	private boolean reconcileChunk(ServerLevel level, ChunkKey key) {
		ChunkLedger ledger = this.data.getLedger(key);
		if (ledger == null) {
			return false;
		}

		boolean changed = false;
		Iterator<PlacementRecord> iterator = ledger.placementRecords().iterator();
		while (iterator.hasNext()) {
			PlacementRecord record = iterator.next();
			if (!level.isLoaded(record.pos())) {
				continue;
			}

			Identifier currentBlock = blockId(level.getBlockState(record.pos()).getBlock());
			if (!record.block().equals(currentBlock)) {
				iterator.remove();
				changed = true;
			}
		}

		if (changed) {
			this.data.setDirty();
			this.data.cleanupIfEmpty(key);
		}
		return changed;
	}

	private int breakLimit(ServerLevel level, ChunkKey key) {
		return this.config.breakLimitFor(this.ensureBaseline(level, key));
	}

	private int placeLimit(ServerLevel level, ChunkKey key) {
		return this.config.placeLimitFor(this.ensureBaseline(level, key));
	}

	/**
	 * Returns the stored baseline for the chunk, counting it now if it is missing. This lazy
	 * path covers chunks that were generated before the mod (or before its manager) existed.
	 */
	private int ensureBaseline(ServerLevel level, ChunkKey key) {
		Integer cached = this.data.getOriginalBlockCount(key);
		if (cached != null) {
			return cached;
		}

		LevelChunk chunk = level.getChunk(key.chunkX(), key.chunkZ());
		return this.ensureBaseline(level, chunk, key);
	}

	private int ensureBaseline(ServerLevel level, LevelChunk chunk, ChunkKey key) {
		Integer cached = this.data.getOriginalBlockCount(key);
		if (cached != null) {
			return cached;
		}

		int count = countOriginalBlocks(level, chunk);
		this.data.setOriginalBlockCount(key, count);
		return count;
	}

	/**
	 * Counts the original-block baseline for a chunk: every block position except air and
	 * unbreakable blocks. "Unbreakable" follows Minecraft's negative destroy-speed convention
	 * (bedrock, barriers, command blocks, portal frames, ...). Fluids and plants are counted.
	 */
	static int countOriginalBlocks(ServerLevel level, LevelChunk chunk) {
		LevelChunkSection[] sections = chunk.getSections();
		int minSectionY = chunk.getMinY() >> 4;
		int minX = chunk.getPos().getMinBlockX();
		int minZ = chunk.getPos().getMinBlockZ();
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		int count = 0;

		for (int index = 0; index < sections.length; index++) {
			LevelChunkSection section = sections[index];
			if (section == null || section.hasOnlyAir()) {
				continue;
			}

			int baseY = (minSectionY + index) << 4;
			for (int localY = 0; localY < 16; localY++) {
				for (int localZ = 0; localZ < 16; localZ++) {
					for (int localX = 0; localX < 16; localX++) {
						BlockState state = section.getBlockState(localX, localY, localZ);
						cursor.set(minX + localX, baseY + localY, minZ + localZ);
						if (!isCountedOriginalBlock(state, chunk, cursor)) {
							continue;
						}
						count++;
					}
				}
			}
		}
		return count;
	}

	/**
	 * Whether a block state contributes to the original-block denominator: everything except
	 * air and blocks with negative destroy speed (unbreakable blocks such as bedrock). Note
	 * that this uses the destroy-speed property, so fluids and plants are counted.
	 */
	static boolean isCountedOriginalBlock(BlockState state, BlockGetter level, BlockPos pos) {
		return !state.isAir() && state.getDestroySpeed(level, pos) >= 0.0F;
	}

	/**
	 * Positions that a single BlockItem placement can fill. Most items fill one cell; a
	 * {@link DoubleHighBlockItem} also fills the cell above, and a bed fills its head cell one
	 * block in the facing direction.
	 */
	static List<BlockPos> placementPositions(BlockItem item, BlockPos clickedPos, BlockState state) {
		LinkedHashSet<BlockPos> positions = new LinkedHashSet<>();
		BlockPos primary = clickedPos.immutable();
		positions.add(primary);

		if (item instanceof DoubleHighBlockItem) {
			positions.add(primary.above().immutable());
		} else if (state.getBlock() instanceof BedBlock) {
			positions.add(primary.relative(state.getValue(HorizontalDirectionalBlock.FACING)).immutable());
		}

		return new ArrayList<>(positions);
	}

	private void resync(ServerLevel level, ServerPlayer player, List<BlockPos> positions) {
		for (BlockPos pos : positions) {
			player.connection.send(new ClientboundBlockUpdatePacket(level, pos));
		}
	}

	/**
	 * Refreshes the persistent quota-warning actionbar for players standing in a chunk whose
	 * break or placement count is strictly above 80% of the respective limit. The actionbar is
	 * resent every half second so it stays visible; it is cleared as soon as the player leaves
	 * such a chunk or the count drops back to the safe range.
	 */
	private void updateActionbarWarnings() {
		if (this.data.chunks().isEmpty() && this.actionbarStates.isEmpty()) {
			return;
		}

		long now = this.server.getTickCount();
		Set<UUID> online = new HashSet<>();
		for (ServerPlayer player : this.server.getPlayerList().getPlayers()) {
			UUID playerId = player.getUUID();
			online.add(playerId);
			ActionbarWarning warning = this.actionbarWarningFor(player);
			ActionbarWarningState previous = this.actionbarStates.get(playerId);

			if (warning == null) {
				if (previous != null) {
					this.actionbarStates.remove(playerId);
					player.sendSystemMessage(Component.empty(), true);
				}
				continue;
			}

			boolean changed = previous == null || !previous.warning().equals(warning);
			boolean due = previous == null || now - previous.lastSentTick() >= ACTIONBAR_REFRESH_TICKS;
			if (!changed && !due) {
				continue;
			}
			if (this.isDenialNoticeActive(player)) {
				// The quota-denied notice explains the blocked action and includes the counts
				// too; let it stay on the actionbar for its cooldown before resuming the warning.
				continue;
			}

			player.sendSystemMessage(actionbarWarningComponent(warning), true);
			this.actionbarStates.put(playerId, new ActionbarWarningState(warning, now));
		}
		this.actionbarStates.keySet().removeIf(playerId -> !online.contains(playerId));
	}

	private ActionbarWarning actionbarWarningFor(ServerPlayer player) {
		ServerLevel level = player.level();
		ChunkKey key = chunkKey(level, player.blockPosition());
		ChunkLedger ledger = this.data.getLedger(key);
		if (ledger == null) {
			return null;
		}

		int originalBlockCount = this.ensureBaseline(level, key);
		ActionbarWarning warning = new ActionbarWarning(
				ledger.breakCount(), this.config.breakLimitFor(originalBlockCount),
				ledger.placementCount(), this.config.placeLimitFor(originalBlockCount)
		);
		return warning.active() ? warning : null;
	}

	private boolean isDenialNoticeActive(ServerPlayer player) {
		Long last = this.lastNoticeTicks.get(player.getUUID());
		return last != null && this.server.getTickCount() - last < NOTICE_COOLDOWN_TICKS;
	}

	static boolean exceedsActionbarWarningThreshold(int count, int limit) {
		return limit > 0 && (long) count * 100L > (long) limit * ACTIONBAR_WARNING_PERCENT;
	}

	static Component actionbarWarningComponent(ActionbarWarning warning) {
		MutableComponent message = Component.literal("⚠ 区块额度告急  ").withStyle(ChatFormatting.GOLD);
		message.append(Component.literal("破坏 ")
				.withStyle(warning.breakWarning() ? ChatFormatting.RED : ChatFormatting.GOLD));
		message.append(Component.literal(warning.breakCount() + "/" + warning.breakLimit())
				.withStyle(warning.breakWarning() ? ChatFormatting.RED : ChatFormatting.GRAY));
		message.append(Component.literal("  ·  ").withStyle(ChatFormatting.DARK_GRAY));
		message.append(Component.literal("放置 ")
				.withStyle(warning.placementWarning() ? ChatFormatting.RED : ChatFormatting.GOLD));
		message.append(Component.literal(warning.placementCount() + "/" + warning.placementLimit())
				.withStyle(warning.placementWarning() ? ChatFormatting.RED : ChatFormatting.GRAY));
		return message;
	}

	private void notifyDenied(ServerPlayer player, String message) {
		long now = this.server.getTickCount();
		Long last = this.lastNoticeTicks.get(player.getUUID());
		if (last != null && now - last < NOTICE_COOLDOWN_TICKS) {
			return;
		}

		this.lastNoticeTicks.put(player.getUUID(), now);
		player.sendSystemMessage(Component.literal(message), true);
	}

	private static ChunkKey chunkKey(ServerLevel level, BlockPos pos) {
		return new ChunkKey(level.dimension().identifier(), pos.getX() >> 4, pos.getZ() >> 4);
	}

	private static Identifier blockId(Block block) {
		return BuiltInRegistries.BLOCK.getKey(block);
	}

	public record PlannedBlock(BlockPos pos, Identifier block, boolean repair) {
	}

	public record PlacementPlan(List<PlannedBlock> blocks) {
	}

	public record ChunkStatus(ChunkKey key, int originalBlockCount, int breakCount, int placementCount,
			int breakLimit, int placeLimit) {
		public boolean breaksBlocked() {
			return this.breakCount >= this.breakLimit;
		}

		public boolean placementsBlocked() {
			return this.placementCount >= this.placeLimit;
		}
	}

	public enum RecordKind {
		PENDING_BREAK,
		PLAYER_PLACED
	}

	public record VisualRecord(RecordKind kind, BlockPos pos, Identifier block) {
	}

	record ActionbarWarning(int breakCount, int breakLimit, int placementCount, int placementLimit) {
		boolean breakWarning() {
			return exceedsActionbarWarningThreshold(this.breakCount, this.breakLimit);
		}

		boolean placementWarning() {
			return exceedsActionbarWarningThreshold(this.placementCount, this.placementLimit);
		}

		boolean active() {
			return this.breakWarning() || this.placementWarning();
		}
	}

	private record ActionbarWarningState(ActionbarWarning warning, long lastSentTick) {
	}
}
