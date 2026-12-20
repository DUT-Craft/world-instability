package com.stellezetex.worldinstability;

import com.stellezetex.worldinstability.command.InstabilityCommands;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class WorldInstability implements ModInitializer {
	public static final String MOD_ID = "world-instability";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static volatile InstabilityManager manager;

	@Override
	public void onInitialize() {
		InstabilityConfig config = InstabilityConfig.load(LOGGER);

		PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
			if (!(world instanceof ServerLevel level) || !(player instanceof ServerPlayer serverPlayer)) {
				return true;
			}
			InstabilityManager current = manager;
			if (current == null) {
				return true;
			}
			return !current.shouldCancelBreak(level, serverPlayer, pos, state);
		});

		PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, blockEntity) -> {
			if (!(world instanceof ServerLevel level) || !(player instanceof ServerPlayer)) {
				return;
			}
			InstabilityManager current = manager;
			if (current != null) {
				current.onBlockBroken(level, pos, state);
			}
		});

		// Create the manager as soon as the first world exists, so the chunk events fired for
		// startup/spawn chunks already capture generation-completion baselines.
		ServerWorldEvents.LOAD.register((server, world) -> {
			if (manager == null) {
				manager = new InstabilityManager(server, config);
			}
		});

		// CHUNK_GENERATE fires when a newly generated chunk is fully available. CHUNK_LOAD also
		// covers chunks loaded from disk; onChunkAvailable only counts when no baseline exists.
		ServerChunkEvents.CHUNK_GENERATE.register((world, chunk) -> {
			InstabilityManager current = manager;
			if (current != null) {
				current.onChunkAvailable(world, chunk);
			}
		});
		ServerChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
			InstabilityManager current = manager;
			if (current != null) {
				current.onChunkAvailable(world, chunk);
			}
		});

		ServerLifecycleEvents.SERVER_STARTED.register(server -> {
			InstabilityManager current = manager;
			if (current == null) {
				current = new InstabilityManager(server, config);
				manager = current;
			}
			if (config.usesLogFormula()) {
				InstabilityConfig.LogCurve curve = config.logCurve();
				LOGGER.info("World Instability ready: shared per-chunk limits use log formula (base={}, scale={}, offset={}).",
						curve.base(), curve.scale(), curve.offset());
			} else {
				LOGGER.info("World Instability ready: shared per-chunk limits break={}%, place={}% of original chunk blocks.",
						config.breakPercent(), config.placePercent());
			}
		});
		// Temporary marker entities must never be written to the world save.
		ServerLifecycleEvents.BEFORE_SAVE.register((server, flush, force) -> {
			InstabilityManager current = manager;
			if (current != null) {
				current.clearMarkers();
			}
		});
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			InstabilityManager current = manager;
			if (current != null) {
				current.clearMarkers();
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> manager = null);

		ServerTickEvents.END_SERVER_TICK.register(server -> {
			InstabilityManager current = manager;
			if (current != null) {
				current.tick();
			}
		});

		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
				InstabilityCommands.register(dispatcher));

		LOGGER.info("World Instability initialized.");
	}

	public static InstabilityManager getManager() {
		return manager;
	}

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}
}
