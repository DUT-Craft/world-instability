package com.stellezetex.worldinstability;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import com.mojang.math.Transformation;
import com.stellezetex.worldinstability.InstabilityManager.RecordKind;
import com.stellezetex.worldinstability.InstabilityManager.VisualRecord;
import com.stellezetex.worldinstability.mixin.BlockDisplayAccessor;
import com.stellezetex.worldinstability.mixin.DisplayAccessor;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Short-lived, server-side glow markers: a real (non-persistent) BlockDisplay entity is spawned
 * at each listed block position. Real entities are tracked by vanilla, so every player in range
 * sees them — no per-player packets or client mod are needed.
 */
public final class MarkerManager {
	public static final int MARKER_LIFETIME_TICKS = 200; // 10 seconds

	private static final int PENDING_BREAK_COLOR = 0xFF5555; // red
	private static final int PLAYER_PLACED_COLOR = 0x55DDFF; // cyan
	private static final float MARKER_SCALE = 1.004F;
	private static final Transformation MARKER_TRANSFORM = new Transformation(
			new Vector3f(-0.5F * MARKER_SCALE, -0.5F * MARKER_SCALE, -0.5F * MARKER_SCALE),
			new Quaternionf(),
			new Vector3f(MARKER_SCALE, MARKER_SCALE, MARKER_SCALE),
			new Quaternionf()
	);

	private final MinecraftServer server;
	private final List<ActiveMarker> markers = new ArrayList<>();

	public MarkerManager(MinecraftServer server) {
		this.server = server;
	}

	/**
	 * Replaces any previous markers with glow markers for the given records.
	 *
	 * @return the number of marker entities actually spawned
	 */
	public int show(ServerLevel level, List<VisualRecord> records) {
		this.clear();
		if (records.isEmpty()) {
			return 0;
		}

		long expiresAt = (long) this.server.getTickCount() + MARKER_LIFETIME_TICKS;
		int shown = 0;
		for (VisualRecord record : records) {
			Block block = BuiltInRegistries.BLOCK.getOptional(record.block()).orElse(null);
			if (block == null || block.defaultBlockState().isAir() || !level.isLoaded(record.pos())) {
				continue;
			}

			MarkerDisplay display = new MarkerDisplay(level);
			// Mixin adds these interfaces to Display/BlockDisplay at runtime; javac cannot see
			// that through the inheritance hierarchy, so the cast goes through Object.
			((BlockDisplayAccessor) (Object) display).worldinstability$setBlockState(block.defaultBlockState());
			((DisplayAccessor) (Object) display).worldinstability$setTransformation(MARKER_TRANSFORM);
			((DisplayAccessor) (Object) display).worldinstability$setGlowColorOverride(
					record.kind() == RecordKind.PENDING_BREAK ? PENDING_BREAK_COLOR : PLAYER_PLACED_COLOR);
			display.setPos(record.pos().getX() + 0.5, record.pos().getY() + 0.5, record.pos().getZ() + 0.5);
			display.setNoGravity(true);
			display.setInvulnerable(true);
			display.setSilent(true);
			display.setGlowingTag(true);

			if (level.addFreshEntity(display)) {
				this.markers.add(new ActiveMarker(display, expiresAt));
				shown++;
			} else {
				display.discard();
			}
		}
		return shown;
	}

	public void tick() {
		if (this.markers.isEmpty()) {
			return;
		}

		long now = this.server.getTickCount();
		Iterator<ActiveMarker> iterator = this.markers.iterator();
		while (iterator.hasNext()) {
			ActiveMarker marker = iterator.next();
			if (marker.display().isRemoved() || now >= marker.expiresAt()) {
				if (!marker.display().isRemoved()) {
					marker.display().discard();
				}
				iterator.remove();
			}
		}
	}

	public void clear() {
		for (ActiveMarker marker : this.markers) {
			if (!marker.display().isRemoved()) {
				marker.display().discard();
			}
		}
		this.markers.clear();
	}

	private record ActiveMarker(MarkerDisplay display, long expiresAt) {
	}

	/**
	 * Marker entities must never end up in a saved chunk. shouldBeSaved=false covers chunk
	 * unloads between saves; the manager also clears markers before saves/stop as a safety net.
	 */
	private static final class MarkerDisplay extends Display.BlockDisplay {
		MarkerDisplay(ServerLevel level) {
			super(EntityType.BLOCK_DISPLAY, level);
		}

		@Override
		public boolean shouldBeSaved() {
			return false;
		}
	}
}
