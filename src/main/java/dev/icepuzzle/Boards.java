package dev.icepuzzle;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;

import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Puzzle boards: loads both campaigns from src/main/resources/icepuzzle_boards/<campaign>/NN.txt,
 * builds them in the world, and keeps track of who is on which board.
 *
 * Each player has at most one board. It's built high up (SKY_Y), in the player's
 * slot beside the hub if there is one (see Hub), otherwise above where the player
 * was standing. It's a vertical slice along the X axis (east = right),
 * viewed from the south (where the Classic camera sits):
 *   z-2: obsidian (dark background)
 *   z-1: tinted glass (glass is non-sticky, so ice won't freeze to the back wall)
 *   z  : the board
 *   z+1: barriers (invisible front wall)
 *
 * The current board, the spot to return to, and cleared boards are saved with the
 * player (PlayerData), so quitting and restarting picks up where you left off.
 */
public final class Boards {
	private Boards() {}

	public static final int SKY_Y = 200;

	private static final BlockState WALL = Blocks.STONE_BRICKS.defaultBlockState();
	private static final BlockState FLAME_BASE = Blocks.SOUL_SOIL.defaultBlockState();
	private static final BlockState FLAME = Blocks.SOUL_FIRE.defaultBlockState();
	private static final BlockState FRONT = Blocks.BARRIER.defaultBlockState();
	private static final BlockState BACK = Blocks.TINTED_GLASS.defaultBlockState();
	/** Solid dark layer behind the glass, so the board reads against a dark background, not the sky. */
	private static final BlockState BACKDROP = Blocks.OBSIDIAN.defaultBlockState();
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();
	private static final int UPDATE_CLIENTS = 2;
	private static final int UPDATE_ALL = 3;
	private static final int NIGHT_VISION_TICKS = 20 * 60 * 60;

	/** Boards are grouped in chapters of this many (one row of the hub menu each). */
	public static final int PER_CHAPTER = 9;

	/** A board definition. rows.get(0) is the top row. par is the fewest moves (0 if unknown). */
	public record Board(Campaign campaign, int number, String title, String hint, int par, List<String> rows) {
		public int chapter() { return (number - 1) / PER_CHAPTER + 1; }
		/** "2-5" for chapter 2, board 5. */
		public String label() { return chapter() + "-" + ((number - 1) % PER_CHAPTER + 1); }
		int height() { return rows.size(); }
		int width() { return rows.stream().mapToInt(String::length).max().orElse(0); }
		char at(int x, int y) { // y = 0 is the bottom row
			String row = rows.get(height() - 1 - y);
			return x < row.length() ? row.charAt(x) : '.';
		}
		/** The start cell (P) in board coordinates, or null. */
		int[] start() {
			for (int y = 0; y < height(); y++) {
				for (int x = 0; x < width(); x++) {
					if (at(x, y) == 'P') {
						return new int[] {x, y};
					}
				}
			}
			return null;
		}
	}

	/** A board built in the world. origin is board cell (0, 0); min/max cover all three layers. */
	public record Placed(ServerLevel level, UUID owner, Board board, BlockPos anchor, BlockPos origin, BlockPos min, BlockPos max) {
		public Campaign campaign() { return board.campaign(); }
		public int number() { return board.number(); }

		boolean contains(ServerLevel l, BlockPos p) {
			return l == level
					&& p.getX() >= min.getX() && p.getX() <= max.getX()
					&& p.getY() >= min.getY() && p.getY() <= max.getY()
					&& p.getZ() >= min.getZ() && p.getZ() <= max.getZ();
		}
	}

	private static final Map<Campaign, List<Board>> BOARDS = new EnumMap<>(Campaign.class);
	/** Chapter names from icepuzzle_boards/<campaign>/chapters.txt ("1: First Frost"). */
	private static final Map<Campaign, Map<Integer, String>> CHAPTERS = new EnumMap<>(Campaign.class);
	/** Boards built in the world right now, by owner. */
	private static final Map<UUID, Placed> ACTIVE = new HashMap<>();

	// --- Setup ----------------------------------------------------------------

	public static void init() {
		for (Campaign c : Campaign.values()) {
			BOARDS.put(c, loadCampaign(c));
			CHAPTERS.put(c, loadChapters(c));
			IcePuzzle.LOGGER.info("Loaded {} {} boards", BOARDS.get(c).size(), c.id);
		}

		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
			LiteralArgumentBuilder<CommandSourceStack> play = Commands.literal("play")
					.requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS));
			LiteralArgumentBuilder<CommandSourceStack> list = Commands.literal("list").executes(ctx -> listCommand(ctx, null));
			for (Campaign c : Campaign.values()) {
				play.then(Commands.literal(c.id)
						.executes(ctx -> playCommand(ctx, c, 1))
						.then(Commands.argument("number", IntegerArgument.integer(1))
								.executes(ctx -> playCommand(ctx, c, IntegerArgument.getInteger(ctx, "number")))));
				list.then(Commands.literal(c.id).executes(ctx -> listCommand(ctx, c)));
			}

			dispatcher.register(Commands.literal("icepuzzle")
					.then(play)
					.then(list)
					.then(Commands.literal("board")
							.requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
							.then(Commands.argument("number", IntegerArgument.integer(1))
									.executes(ctx -> boardCommand(ctx, IntegerArgument.getInteger(ctx, "number")))))
					.then(Commands.literal("next").executes(Boards::nextCommand))
					.then(Commands.literal("hub")
							.executes(Boards::hubCommand)
							.then(Commands.literal("build")
									.requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
									.executes(ctx -> {
										Hub.build(ctx.getSource().getPlayerOrException());
										return Command.SINGLE_SUCCESS;
									})))
					.then(Commands.literal("reset").executes(Boards::resetCommand))
					.then(Commands.literal("exit").executes(Boards::exitCommand)));
		});

		// Coming back: rebuild the board the player was on (the mod forgets boards on restart).
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			ServerPlayer player = handler.getPlayer();
			if (player.getAttached(PlayerData.CURRENT_BOARD) != null && rebuild(player)) {
				player.sendSystemMessage(Component.literal("Welcome back! Your board has been restarted. Exit: X or /icepuzzle exit"));
			}
		});
		// Leaving: take the player off the camera and stand them on the board, so they never log out in mid-air.
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> parkForLogout(handler.getPlayer()));
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			for (ServerPlayer player : server.getPlayerList().getPlayers()) {
				parkForLogout(player);
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> ACTIVE.clear());
	}

	private static List<Board> loadCampaign(Campaign campaign) {
		List<Board> boards = new ArrayList<>();
		for (int n = 1; n < 100; n++) {
			Board b = load(campaign, n);
			if (b == null) {
				break;
			}
			boards.add(b);
		}
		return boards;
	}

	private static Map<Integer, String> loadChapters(Campaign campaign) {
		Map<Integer, String> names = new HashMap<>();
		String path = "/icepuzzle_boards/%s/chapters.txt".formatted(campaign.id);
		try (InputStream in = Boards.class.getResourceAsStream(path)) {
			if (in != null) {
				BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
				for (String line; (line = reader.readLine()) != null; ) {
					int colon = line.indexOf(':');
					if (colon > 0) {
						names.put(Integer.parseInt(line.substring(0, colon).trim()), line.substring(colon + 1).trim());
					}
				}
			}
		} catch (IOException | NumberFormatException e) {
			IcePuzzle.LOGGER.error("Couldn't read {}", path, e);
		}
		return names;
	}

	public static String chapterName(Campaign campaign, int chapter) {
		return CHAPTERS.get(campaign).getOrDefault(chapter, "Chapter " + chapter);
	}

	/** Par of the player's current board, or 0. */
	public static int currentPar(ServerPlayer player) {
		PlayerData.CurrentBoard current = player.getAttached(PlayerData.CURRENT_BOARD);
		if (current == null || current.number() < 1 || current.number() > count(current.campaignEnum())) {
			return 0;
		}
		return get(current.campaignEnum(), current.number()).par();
	}

	private static Board load(Campaign campaign, int n) {
		String path = "/icepuzzle_boards/%s/%02d.txt".formatted(campaign.id, n);
		try (InputStream in = Boards.class.getResourceAsStream(path)) {
			if (in == null) {
				return null;
			}
			String title = "Board " + n;
			String hint = "";
			int par = 0;
			List<String> rows = new ArrayList<>();
			BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
			for (String line; (line = reader.readLine()) != null; ) {
				if (line.startsWith("title:")) {
					title = line.substring(6).trim();
				} else if (line.startsWith("hint:")) {
					hint = line.substring(5).trim();
				} else if (line.startsWith("par:")) {
					par = Integer.parseInt(line.substring(4).trim());
				} else if (!line.isBlank()) {
					rows.add(line.stripTrailing());
				}
			}
			return new Board(campaign, n, title, hint, par, rows);
		} catch (IOException e) {
			IcePuzzle.LOGGER.error("Couldn't read board {}", path, e);
			return null;
		}
	}

	public static int count(Campaign campaign) {
		return BOARDS.get(campaign).size();
	}

	public static Board get(Campaign campaign, int number) {
		return BOARDS.get(campaign).get(number - 1);
	}

	/** Start a board (from the hub menu). */
	public static boolean play(ServerPlayer player, Campaign campaign, int number) {
		return build(player, campaign, number);
	}

	/** The built board that contains this position, or null. */
	public static Placed findAt(ServerLevel level, BlockPos pos) {
		for (Placed p : ACTIVE.values()) {
			if (p.contains(level, pos)) {
				return p;
			}
		}
		return null;
	}

	// --- Commands -------------------------------------------------------------

	private static int listCommand(CommandContext<CommandSourceStack> ctx, Campaign only) {
		ServerPlayer player = ctx.getSource().getPlayer();
		StringBuilder sb = new StringBuilder();
		for (Campaign c : Campaign.values()) {
			if (only != null && c != only) {
				continue;
			}
			if (!sb.isEmpty()) {
				sb.append('\n');
			}
			sb.append(c.displayName).append(" (/icepuzzle play ").append(c.id).append(" <n>):");
			for (Board b : BOARDS.get(c)) {
				boolean done = player != null && PlayerData.hasCleared(player, c, b.number());
				sb.append("\n ").append(done ? "\u2714 " : "  ").append(b.number()).append(". ").append(b.title());
			}
		}
		ctx.getSource().sendSuccess(() -> Component.literal(sb.toString()), false);
		return Command.SINGLE_SUCCESS;
	}

	private static int playCommand(CommandContext<CommandSourceStack> ctx, Campaign campaign, int number) throws CommandSyntaxException {
		return build(ctx.getSource().getPlayerOrException(), campaign, number) ? Command.SINGLE_SUCCESS : 0;
	}

	/** /icepuzzle board n: board n of the campaign you're in (Classic if you're not on one). */
	private static int boardCommand(CommandContext<CommandSourceStack> ctx, int number) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		PlayerData.CurrentBoard current = player.getAttached(PlayerData.CURRENT_BOARD);
		Campaign campaign = current != null ? current.campaignEnum() : Campaign.CLASSIC;
		return build(player, campaign, number) ? Command.SINGLE_SUCCESS : 0;
	}

	/** Same as the N key: the next board, once this one is cleared. */
	private static int nextCommand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		nextIfCleared(ctx.getSource().getPlayerOrException());
		return Command.SINGLE_SUCCESS;
	}

	private static int hubCommand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		if (!Hub.visit(ctx.getSource().getPlayerOrException())) {
			ctx.getSource().sendFailure(Component.literal("There's no hub yet. An op can build one with /icepuzzle hub build."));
			return 0;
		}
		return Command.SINGLE_SUCCESS;
	}

	private static int resetCommand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		if (!rebuild(player)) {
			ctx.getSource().sendFailure(Component.literal("You're not on a board."));
			return 0;
		}
		return Command.SINGLE_SUCCESS;
	}

	/** Same as the X key: off the board, or out of the hub. */
	private static int exitCommand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		if (!exit(player) && !Hub.leave(player)) {
			ctx.getSource().sendFailure(Component.literal("You're not on a board or in the hub."));
			return 0;
		}
		return Command.SINGLE_SUCCESS;
	}

	// --- Board lifecycle ------------------------------------------------------

	/** Rebuild the player's current board from scratch (reset key, Dana got burned, rejoining). */
	public static boolean rebuild(ServerPlayer player) {
		PlayerData.CurrentBoard current = player.getAttached(PlayerData.CURRENT_BOARD);
		return current != null && build(player, current.campaignEnum(), current.number());
	}

	/** Leave the board: remove it, and send the player back to where they started. */
	public static boolean exit(ServerPlayer player) {
		PlayerData.CurrentBoard current = player.getAttached(PlayerData.CURRENT_BOARD);
		if (current == null) {
			return false;
		}
		Puppets.end(player);
		clearCurrent(player, current);
		player.removeAttached(PlayerData.CURRENT_BOARD);
		player.removeEffect(MobEffects.NIGHT_VISION);

		PlayerData.ReturnPoint back = player.removeAttached(PlayerData.RETURN_POINT);
		ServerLevel level = back == null ? null : player.level().getServer().getLevel(back.dimension());
		if (back != null && level != null) {
			player.teleportTo(level, back.pos().x, back.pos().y, back.pos().z, Set.of(), back.yaw(), back.pitch(), true);
		} else {
			// No saved spot (shouldn't happen): drop them at world spawn height under the board.
			BlockPos below = current.anchor();
			player.teleportTo(player.level(), below.getX() + 0.5, player.level().getMaxY(), below.getZ() + 0.5,
					Set.of(), player.getYRot(), player.getXRot(), true);
		}
		player.resetFallDistance();
		player.sendSystemMessage(Component.literal("Left the board."));
		return true;
	}

	/** The Next key: go on to the next board, but only once the current one is cleared. */
	public static void nextIfCleared(ServerPlayer player) {
		PlayerData.CurrentBoard current = player.getAttached(PlayerData.CURRENT_BOARD);
		if (current == null) {
			return;
		}
		Campaign campaign = current.campaignEnum();
		if (!PlayerData.hasCleared(player, campaign, current.number())) {
			player.sendOverlayMessage(Component.literal("Put out every flame first!"));
		} else if (current.number() >= count(campaign)) {
			player.sendOverlayMessage(Component.literal("That was the last " + campaign.displayName + " board!"));
		} else {
			build(player, campaign, current.number() + 1);
		}
	}

	/** Called by the engine when the last flame on a board goes out. Returns the message to show. */
	public static Component onCleared(Placed placed) {
		ServerPlayer player = placed.level().getServer().getPlayerList().getPlayer(placed.owner());
		boolean more = placed.number() < count(placed.campaign());
		String result = "";
		if (player != null) {
			PlayerData.markCleared(player, placed.campaign(), placed.number());
			int par = placed.board().par();
			if (placed.campaign().puppet && par > 0) {
				int moves = Puppets.moves(player);
				int previous = PlayerData.recordMoves(player, placed.campaign(), placed.number(), moves);
				result = "in " + moves + " moves (par " + par + ")"
						+ (moves <= par ? " \u2605" : "")
						+ (previous > 0 && moves < previous ? " New best!" : "") + " ";
			}

			// Clickable buttons in chat, so nobody depends on the keys.
			MutableComponent line = Component.literal("Board " + placed.board().label() + " clear " + result)
					.withStyle(ChatFormatting.GREEN);
			if (more) {
				line.append(button("Next board", "/icepuzzle next", ChatFormatting.AQUA)).append(" ");
			}
			line.append(button("Play again", "/icepuzzle reset", ChatFormatting.YELLOW)).append(" ")
					.append(button("Leave", "/icepuzzle exit", ChatFormatting.GRAY));
			player.sendSystemMessage(line);
		}
		if (more) {
			return Component.literal("Board " + placed.board().label() + " clear " + result + "  N: next   X: leave");
		}
		return Component.literal("That's every " + placed.campaign().displayName + " board. Well done!  X: leave");
	}

	private static void parkForLogout(ServerPlayer player) {
		Network.forget(player);
		if (!Puppets.inSession(player)) {
			return;
		}
		Puppets.end(player);
		PlayerData.CurrentBoard current = player.getAttached(PlayerData.CURRENT_BOARD);
		if (current != null) {
			BlockPos a = current.anchor();
			player.teleportTo(a.getX() + 0.5, a.getY(), a.getZ() + 0.5);
			player.resetFallDistance();
		}
	}

	// --- Building -------------------------------------------------------------

	private static boolean build(ServerPlayer player, Campaign campaign, int number) {
		List<Board> boards = BOARDS.get(campaign);
		if (number < 1 || number > boards.size()) {
			player.sendSystemMessage(Component.literal(campaign.displayName + " has " + boards.size() + " boards (1-" + boards.size() + ")."));
			return false;
		}
		Board board = boards.get(number - 1);
		int[] start = board.start();
		if (start == null) {
			player.sendSystemMessage(Component.literal(campaign.displayName + " board " + number + " has no start (P)."));
			return false;
		}

		// Where: the same spot as the player's current board, or high above them for a first board.
		PlayerData.CurrentBoard current = player.getAttached(PlayerData.CURRENT_BOARD);
		ServerLevel level;
		BlockPos anchor;
		if (current != null) {
			level = player.level().getServer().getLevel(current.dimension());
			if (level == null) {
				level = player.level();
			}
			anchor = current.anchor();
			Puppets.end(player);
			clearCurrent(player, current);
		} else {
			level = player.level();
			BlockPos slot = Hub.boardAnchor(player);
			anchor = slot != null ? slot : new BlockPos(player.getBlockX(), SKY_Y, player.getBlockZ());
			player.setAttached(PlayerData.RETURN_POINT, new PlayerData.ReturnPoint(
					level.dimension(), player.position(), player.getYRot(), player.getXRot()));
		}

		BlockPos origin = anchor.offset(-start[0], -start[1], 0);
		Placed placed = placedAt(level, player.getUUID(), board, anchor);
		IceEngine.forget(level, placed.min(), placed.max());

		// Clear the whole volume, then build front, back and the board itself.
		fill(level, placed.min(), placed.max(), AIR);
		for (int y = 0; y < board.height(); y++) {
			for (int x = 0; x < board.width(); x++) {
				BlockPos cell = origin.offset(x, y, 0);
				level.setBlock(cell.south(), FRONT, UPDATE_CLIENTS);
				level.setBlock(cell.north(), BACK, UPDATE_CLIENTS);
				level.setBlock(cell.north(2), BACKDROP, UPDATE_CLIENTS);
				if (board.at(x, y) == '#') {
					boolean underFlame = y + 1 < board.height() && board.at(x, y + 1) == 'F';
					level.setBlock(cell, underFlame ? FLAME_BASE : WALL, UPDATE_CLIENTS);
				}
			}
		}
		// Ice and flames go in after the walls they sit on.
		for (int y = 0; y < board.height(); y++) {
			for (int x = 0; x < board.width(); x++) {
				BlockPos cell = origin.offset(x, y, 0);
				char c = board.at(x, y);
				if (c == 'I') {
					level.setBlock(cell, ModContent.MAGIC_ICE.defaultBlockState(), UPDATE_ALL);
					IceEngine.notifyChanged(level, cell);
				} else if (c == 'F') {
					level.setBlock(cell, FLAME, UPDATE_ALL);
				}
			}
		}

		ACTIVE.put(player.getUUID(), placed);
		player.setAttached(PlayerData.CURRENT_BOARD,
				new PlayerData.CurrentBoard(campaign.id, number, level.dimension(), anchor.immutable()));

		player.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, NIGHT_VISION_TICKS, 0, false, false, true));
		// Kept to two lines so the chat doesn't cover the board.
		player.sendSystemMessage(Component.literal(campaign.displayName + " " + board.label() + ": " + board.title()
						+ (campaign.puppet && board.par() > 0 ? "  (par " + board.par() + ")  " : "  "))
				.withStyle(ChatFormatting.AQUA)
				.append(button("Reset", "/icepuzzle reset", ChatFormatting.YELLOW)).append(" ")
				.append(button("Leave", "/icepuzzle exit", ChatFormatting.GRAY)));
		if (!board.hint().isEmpty()) {
			player.sendSystemMessage(Component.literal(board.hint()).withStyle(ChatFormatting.GRAY));
		}

		if (campaign.puppet) {
			Puppets.start(player, level, anchor, origin, board.width(), board.height());
		} else {
			player.teleportTo(level, anchor.getX() + 0.5, anchor.getY(), anchor.getZ() + 0.5,
					Set.of(), player.getYRot(), player.getXRot(), true);
			player.resetFallDistance();
			Puppets.controlsReminder(player, "Keys: R reset   X leave   N next (after clearing)");
		}
		return true;
	}

	private static Placed placedAt(ServerLevel level, UUID owner, Board board, BlockPos anchor) {
		int[] start = board.start();
		BlockPos origin = anchor.offset(-start[0], -start[1], 0);
		BlockPos min = origin.offset(0, 0, -2);
		BlockPos max = origin.offset(board.width() - 1, board.height() - 1, 1);
		return new Placed(level, owner, board, anchor.immutable(), origin, min, max);
	}

	/** Remove the player's current board from the world (works after a restart too). */
	private static void clearCurrent(ServerPlayer player, PlayerData.CurrentBoard current) {
		ACTIVE.remove(player.getUUID());
		ServerLevel level = player.level().getServer().getLevel(current.dimension());
		List<Board> boards = BOARDS.get(current.campaignEnum());
		if (level == null || current.number() < 1 || current.number() > boards.size()) {
			return;
		}
		Board board = boards.get(current.number() - 1);
		if (board.start() == null) {
			return;
		}
		Placed old = placedAt(level, player.getUUID(), board, current.anchor());
		IceEngine.forget(level, old.min(), old.max());
		fill(level, old.min(), old.max(), AIR);
	}

	/** A clickable [label] in chat that runs a command. */
	static MutableComponent button(String label, String command, ChatFormatting color) {
		return Component.literal("[" + label + "]").withStyle(style -> style
				.withColor(color)
				.withClickEvent(new ClickEvent.RunCommand(command))
				.withHoverEvent(new HoverEvent.ShowText(Component.literal(command))));
	}

	private static void fill(ServerLevel level, BlockPos a, BlockPos b, BlockState state) {
		for (BlockPos p : BlockPos.betweenClosed(a, b)) {
			level.setBlock(p, state, UPDATE_CLIENTS);
		}
	}
}
