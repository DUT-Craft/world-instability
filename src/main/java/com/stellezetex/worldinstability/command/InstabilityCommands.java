package com.stellezetex.worldinstability.command;

import java.util.List;
import java.util.Locale;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.stellezetex.worldinstability.InstabilityConfig;
import com.stellezetex.worldinstability.InstabilityManager;
import com.stellezetex.worldinstability.InstabilityManager.RecordKind;
import com.stellezetex.worldinstability.InstabilityManager.VisualRecord;
import com.stellezetex.worldinstability.InstabilitySavedData.ChunkKey;
import com.stellezetex.worldinstability.MarkerManager;
import com.stellezetex.worldinstability.WorldInstability;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

/**
 * Player and operator commands.
 *
 * <ul>
 *     <li>{@code /worldinstability status} – shared counts and percentage limits of your chunk</li>
 *     <li>{@code /worldinstability list [page]} – nearest 10 records (page size 10), also spawns
 *         temporary glow markers visible to all players</li>
 *     <li>{@code /worldinstability show [page]} – alias of {@code list}</li>
 *     <li>{@code /worldinstability reload} – re-read the config file without restarting
 *         (permission level 2)</li>
 *     <li>{@code /worldinstability reset} – clear the current chunk (permission level 2)</li>
 *     <li>{@code /worldinstability reset all} – clear every chunk (permission level 2)</li>
 * </ul>
 */
public final class InstabilityCommands {
	private static final SimpleCommandExceptionType NOT_READY = new SimpleCommandExceptionType(
			Component.literal("World Instability 尚未完成初始化。"));

	private InstabilityCommands() {
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("worldinstability")
				.then(Commands.literal("status").executes(InstabilityCommands::status))
				.then(Commands.literal("list")
						.executes(context -> visualize(context, 1))
						.then(Commands.argument("page", IntegerArgumentType.integer(1))
								.executes(context -> visualize(context, IntegerArgumentType.getInteger(context, "page")))))
				.then(Commands.literal("show")
						.executes(context -> visualize(context, 1))
						.then(Commands.argument("page", IntegerArgumentType.integer(1))
								.executes(context -> visualize(context, IntegerArgumentType.getInteger(context, "page")))))
				.then(Commands.literal("reload")
						.requires(source -> source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER))
						.executes(InstabilityCommands::reloadConfig))
				.then(Commands.literal("reset")
						.requires(source -> source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER))
						.executes(InstabilityCommands::resetCurrentChunk)
						.then(Commands.literal("all").executes(InstabilityCommands::resetAll))));
	}

	private static InstabilityManager requireManager() throws CommandSyntaxException {
		InstabilityManager manager = WorldInstability.getManager();
		if (manager == null) {
			throw NOT_READY.create();
		}
		return manager;
	}

	private static int status(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		InstabilityManager manager = requireManager();
		CommandSourceStack source = context.getSource();
		ServerLevel level = source.getLevel();
		BlockPos pos = BlockPos.containing(source.getPosition());
		InstabilityManager.ChunkStatus status = manager.status(level, pos);
		ChunkKey key = status.key();
		InstabilityConfig config = manager.config();

		StringBuilder message = new StringBuilder();
		message.append("区块 ").append(key.dimension())
				.append(" [").append(key.chunkX()).append(", ").append(key.chunkZ()).append("]")
				.append("（全服共享，原有方块 ").append(status.originalBlockCount())
				.append("；").append(config.limitRuleSummary()).append("）: ")
				.append("自然破坏 ").append(status.breakCount()).append('/').append(status.breakLimit());
		if (status.breaksBlocked()) {
			message.append("（破坏额度已满）");
		}
		message.append("；玩家放置 ").append(status.placementCount()).append('/').append(status.placeLimit());
		if (status.placementsBlocked()) {
			message.append("（放置额度已满）");
		}
		message.append('。');

		String text = message.toString();
		source.sendSuccess(() -> Component.literal(text), false);
		return 1;
	}

	/**
	 * Lists the requested page of nearest records for the trigger position and spawns glow
	 * markers for exactly that page. The markers are real BlockDisplay entities, so every
	 * player tracking the chunk sees them; the list output goes to the command executor.
	 */
	private static int visualize(CommandContext<CommandSourceStack> context, int page) throws CommandSyntaxException {
		InstabilityManager manager = requireManager();
		CommandSourceStack source = context.getSource();
		ServerLevel level = source.getLevel();
		Vec3 origin = source.getPosition();
		BlockPos pos = BlockPos.containing(origin);
		InstabilityManager.ChunkStatus status = manager.status(level, pos);
		List<VisualRecord> records = manager.chunkRecords(level, pos);
		int totalRecords = records.size();

		if (totalRecords == 0) {
			manager.clearMarkers();
			source.sendSuccess(() -> Component.literal("此区块当前没有待修复或待回收记录。"), false);
			return 0;
		}

		int totalPages = InstabilityManager.pageCount(totalRecords);
		if (page > totalPages) {
			String text = "页码超出范围：此区块共 " + totalRecords + " 条记录，共 " + totalPages + " 页。";
			source.sendFailure(Component.literal(text));
			return 0;
		}

		List<VisualRecord> pageRecords = InstabilityManager.pageOfNearest(records, origin, page);
		int marked = manager.showMarkers(level, pageRecords);
		MutableComponent message = buildListMessage(manager, status, pageRecords, origin, page, totalRecords,
				totalPages, marked);
		source.sendSuccess(() -> message, false);
		return pageRecords.size();
	}

	private static MutableComponent buildListMessage(InstabilityManager manager,
			InstabilityManager.ChunkStatus status, List<VisualRecord> pageRecords, Vec3 origin,
			int page, int totalRecords, int totalPages, int marked) {
		ChunkKey key = status.key();
		InstabilityConfig config = manager.config();
		MutableComponent message = Component.literal("");

		message.append(Component.literal("区块 " + key.dimension() + " [" + key.chunkX() + ", " + key.chunkZ()
				+ "]（全服共享）\n").withStyle(ChatFormatting.GOLD));
		String limitLine;
		if (config.usesLogFormula()) {
			limitLine = "原有方块 " + status.originalBlockCount()
					+ " · 上限按对数曲线计算 · 破坏 " + status.breakCount() + "/" + status.breakLimit()
					+ " · 放置 " + status.placementCount() + "/" + status.placeLimit() + "\n";
		} else {
			limitLine = "原有方块 " + status.originalBlockCount()
					+ " · 破坏 " + status.breakCount() + "/" + status.breakLimit()
					+ "（上限 " + InstabilityConfig.formatPercent(config.breakBasisPoints()) + "%）"
					+ " · 放置 " + status.placementCount() + "/" + status.placeLimit()
					+ "（上限 " + InstabilityConfig.formatPercent(config.placeBasisPoints()) + "%）\n";
		}
		message.append(Component.literal(limitLine).withStyle(ChatFormatting.GRAY));
		message.append(Component.literal("按距触发点的距离由近到远，第 " + page + "/" + totalPages
				+ " 页，共 " + totalRecords + " 条记录：\n").withStyle(ChatFormatting.GRAY));

		int firstNumber = (page - 1) * InstabilityManager.PAGE_SIZE;
		for (int i = 0; i < pageRecords.size(); i++) {
			VisualRecord record = pageRecords.get(i);
			boolean pendingBreak = record.kind() == RecordKind.PENDING_BREAK;
			BlockPos recordPos = record.pos();
			String coords = recordPos.getX() + " " + recordPos.getY() + " " + recordPos.getZ();
			double distance = Math.sqrt(Vec3.atCenterOf(recordPos).distanceToSqr(origin));

			message.append(Component.literal((firstNumber + i + 1) + ". ").withStyle(ChatFormatting.DARK_GRAY));
			message.append(Component.literal(pendingBreak ? "[待修复] " : "[待回收] ")
					.withStyle(pendingBreak ? ChatFormatting.RED : ChatFormatting.AQUA));
			message.append(Component.literal("(" + coords + ") ").withStyle(ChatFormatting.WHITE));
			message.append(blockName(record.block()));
			message.append(Component.literal(" · 距离 " + String.format(Locale.ROOT, "%.1f", distance) + "m  ")
					.withStyle(ChatFormatting.GRAY));
			message.append(Component.literal("[复制坐标]").withStyle(copyStyle(coords)));
			message.append(Component.literal("\n"));
		}

		MutableComponent footer = Component.literal("第 " + page + "/" + totalPages + " 页").withStyle(ChatFormatting.GRAY);
		if (page > 1) {
			footer.append(Component.literal("  ")).append(pageLink("« 上一页", page - 1));
		}
		if (page < totalPages) {
			footer.append(Component.literal("  ")).append(pageLink("下一页 »", page + 1));
		}
		footer.append(Component.literal(" · 已发光标记 " + marked + " 个位置（"
				+ (MarkerManager.MARKER_LIFETIME_TICKS / 20) + " 秒）").withStyle(ChatFormatting.DARK_GRAY));
		message.append(footer);
		return message;
	}

	private static Component blockName(Identifier blockId) {
		return BuiltInRegistries.BLOCK.getOptional(blockId)
				.<Component>map(Block::getName)
				.orElseGet(() -> Component.literal(blockId.toString()));
	}

	private static Style copyStyle(String coords) {
		return Style.EMPTY
				.withColor(ChatFormatting.GRAY)
				.withClickEvent(new ClickEvent.CopyToClipboard(coords))
				.withHoverEvent(new HoverEvent.ShowText(Component.literal("点击复制坐标 " + coords)));
	}

	private static Component pageLink(String label, int targetPage) {
		return Component.literal(label).withStyle(Style.EMPTY
				.withColor(ChatFormatting.YELLOW)
				.withClickEvent(new ClickEvent.RunCommand("/worldinstability list " + targetPage))
				.withHoverEvent(new HoverEvent.ShowText(
						Component.literal("查看第 " + targetPage + " 页，并重新发光标记该页最近 10 个位置"))));
	}

	private static int resetCurrentChunk(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		InstabilityManager manager = requireManager();
		CommandSourceStack source = context.getSource();
		ServerLevel level = source.getLevel();
		BlockPos pos = BlockPos.containing(source.getPosition());
		ChunkKey key = new ChunkKey(level.dimension().identifier(), pos.getX() >> 4, pos.getZ() >> 4);

		boolean cleared = manager.resetChunk(level, pos);
		String text = cleared
				? "已清空区块 " + key.dimension() + " [" + key.chunkX() + ", " + key.chunkZ() + "] 的破坏/放置记录。"
				: "区块 " + key.dimension() + " [" + key.chunkX() + ", " + key.chunkZ() + "] 没有需要清空的记录。";
		source.sendSuccess(() -> Component.literal(text), false);
		return cleared ? 1 : 0;
	}

	private static int reloadConfig(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		InstabilityManager manager = requireManager();
		manager.reloadConfig(WorldInstability.LOGGER);
		context.getSource().sendSuccess(
				() -> Component.literal("World Instability 配置已重新加载，新参数立即生效。"), false);
		return 1;
	}

	private static int resetAll(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		InstabilityManager manager = requireManager();
		int cleared = manager.resetAll();
		String text = "已清空全部 " + cleared + " 个区块的破坏/放置记录。";
		context.getSource().sendSuccess(() -> Component.literal(text), true);
		return cleared;
	}
}
