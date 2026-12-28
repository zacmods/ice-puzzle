package dev.icepuzzle;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;

import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Puzzle boards: loads them from src/main/resources/icepuzzle_boards/NN.txt,
 * builds them in the world, and remembers where they are.
 *
 * A board is built as a vertical slice along the X axis (east = right) at the
 * player's position, with the player standing on the board's P cell. It's
 * viewed from the south (that's where the puppet-mode camera sits):
 *   z-1: tinted glass (dark backdrop; glass is non-sticky so ice won't freeze to it)
 *   z  : the board
 *   z+1: barriers (invisible front wall)
 * In puppet mode the board is built high up (Puppets.SKY_Y) so nothing blocks the view.
 */
public final class Boards {
	private Boards() {}

	private static final BlockState WALL = Blocks.STONE_BRICKS.defaultBlockState();
	private static final BlockState FLAME_BASE = Blocks.SOUL_SOIL.defaultBlockState();
	private static final BlockState FLAME = Blocks.SOUL_FIRE.defaultBlockState();
	private static final BlockState FRONT = Blocks.BARRIER.defaultBlockState();
	private static final BlockState BACK = Blocks.TINTED_GLASS.defaultBlockState();
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();
	private static final int UPDATE_CLIENTS = 2;
	private static final int UPDATE_ALL = 3;
	private static final int NIGHT_VISION_TICKS = 20 * 60 * 30;

	/** A board definition. rows.get(0) is the top row. */
	public record Board(int number, String title, String hint, List<String> rows) {
		int height() { return rows.size(); }
		int width() { return rows.stream().mapToInt(String::length).max().orElse(0); }
		char at(int x, int y) { // y = 0 is the bottom row
			String row = rows.get(height() - 1 - y);
			return x < row.length() ? row.charAt(x) : '.';
		}
	}

	/** A board that has been built in the world. min/max cover all three layers. */
	public record Placed(ServerLevel level, int number, BlockPos anchor, BlockPos min, BlockPos max) {
		boolean contains(ServerLevel l, BlockPos p) {
			return l == level
					&& p.getX() >= min.getX() && p.getX() <= max.getX()
					&& p.getY() >= min.getY() && p.getY() <= max.getY()
					&& p.getZ() >= min.getZ() && p.getZ() <= max.getZ();
		}

		boolean overlaps(Placed o) {
			return o.level == level
					&& o.min.getX() <= max.getX() && o.max.getX() >= min.getX()
					&& o.min.getY() <= max.getY() && o.max.getY() >= min.getY()
					&& o.min.getZ() <= max.getZ() && o.max.getZ() >= min.getZ();
		}
	}

	private static final List<Board> BOARDS = new ArrayList<>();
	private static final List<Placed> ACTIVE = new ArrayList<>();
	private static final Map<UUID, Placed> LAST = new HashMap<>();

	// --- Setup ----------------------------------------------------------------

	public static void init() {
		loadAll();
		IcePuzzle.LOGGER.info("Loaded {} puzzle boards", BOARDS.size());

		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> dispatcher.register(
				Commands.literal("icepuzzle")
						.then(Commands.literal("list").executes(Boards::listCommand))
						.then(Commands.literal("reset").executes(Boards::resetCommand))
						.then(Commands.literal("mode")
								.then(Commands.literal("puppet").executes(ctx -> modeCommand(ctx, true)))
								.then(Commands.literal("player").executes(ctx -> modeCommand(ctx, false))))
						.then(Commands.literal("next")
								.requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
								.executes(Boards::nextCommand))
						.then(Commands.literal("board")
								.requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
								.then(Commands.argument("number", IntegerArgument.integer(1))
										.executes(ctx -> buildCommand(ctx, IntegerArgument.getInteger(ctx, "number")))))
		));

		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			ACTIVE.clear();
			LAST.clear();
		});
	}

	private static void loadAll() {
		for (int n = 1; n < 100; n++) {
			Board b = load(n);
			if (b == null) {
				break;
			}
			BOARDS.add(b);
		}
	}

	private static Board load(int n) {
		String path = "/icepuzzle_boards/%02d.txt".formatted(n);
		try (InputStream in = Boards.class.getResourceAsStream(path)) {
			if (in == null) {
				return null;
			}
			String title = "Board " + n;
			String hint = "";
			List<String> rows = new ArrayList<>();
			BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
			for (String line; (line = reader.readLine()) != null; ) {
				if (line.startsWith("title:")) {
					title = line.substring(6).trim();
				} else if (line.startsWith("hint:")) {
					hint = line.substring(5).trim();
				} else if (!line.isBlank()) {
					rows.add(line.stripTrailing());
				}
			}
			return new Board(n, title, hint, rows);
		} catch (IOException e) {
			IcePuzzle.LOGGER.error("Couldn't read board {}", path, e);
			return null;
		}
	}

	public static int count() {
		return BOARDS.size();
	}

	/** The built board that contains this position, or null. */
	public static Placed findAt(ServerLevel level, BlockPos pos) {
		for (Placed p : ACTIVE) {
			if (p.contains(level, pos)) {
				return p;
			}
		}
		return null;
	}

	// --- Commands -------------------------------------------------------------

	private static int listCommand(CommandContext<CommandSourceStack> ctx) {
		StringBuilder sb = new StringBuilder("Ice Puzzle boards:");
		for (Board b : BOARDS) {
			sb.append("\n ").append(b.number()).append(". ").append(b.title());
		}
		ctx.getSource().sendSuccess(() -> Component.literal(sb.toString()), false);
		return BOARDS.size();
	}

	private static int buildCommand(CommandContext<CommandSourceStack> ctx, int number) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		return build(player, number, anchorFor(player)) ? Command.SINGLE_SUCCESS : 0;
	}

	private static int resetCommand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		if (LAST.get(player.getUUID()) == null) {
			ctx.getSource().sendFailure(Component.literal("No board to reset. Build one with /icepuzzle board <number>."));
			return 0;
		}
		return rebuild(player) ? Command.SINGLE_SUCCESS : 0;
	}

	private static int nextCommand(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		Placed last = LAST.get(player.getUUID());
		if (last == null) {
			return build(player, 1, anchorFor(player)) ? Command.SINGLE_SUCCESS : 0;
		}
		if (last.number() >= BOARDS.size()) {
			ctx.getSource().sendFailure(Component.literal("That was the last board!"));
			return 0;
		}
		return build(player, last.number() + 1, last.anchor()) ? Command.SINGLE_SUCCESS : 0;
	}

	private static int modeCommand(CommandContext<CommandSourceStack> ctx, boolean puppet) throws CommandSyntaxException {
		ServerPlayer player = ctx.getSource().getPlayerOrException();
		Puppets.setPuppetMode(player, puppet);
		if (LAST.get(player.getUUID()) != null) {
			rebuild(player); // switch the current board over
		} else {
			if (!puppet) {
				Puppets.end(player, true);
			}
			player.sendSystemMessage(Component.literal((puppet ? "Puppet" : "Player") + " mode on. Build a board with /icepuzzle board 1."));
		}
		return Command.SINGLE_SUCCESS;
	}

	/** Rebuild the player's current board in place (also used when Dana gets burned). */
	public static boolean rebuild(ServerPlayer player) {
		Placed last = LAST.get(player.getUUID());
		return last != null && build(player, last.number(), last.anchor());
	}

	/** Where to build: reuse the current board's spot if the player is on it or watching it. */
	private static BlockPos anchorFor(ServerPlayer player) {
		Placed last = LAST.get(player.getUUID());
		if (last != null && (Puppets.inSession(player) || last.contains(player.level(), player.blockPosition()))) {
			return last.anchor();
		}
		return player.blockPosition();
	}

	// --- Building -------------------------------------------------------------

	private static boolean build(ServerPlayer player, int number, BlockPos requestedAnchor) {
		if (number < 1 || number > BOARDS.size()) {
			player.sendSystemMessage(Component.literal("There are " + BOARDS.size() + " boards (1-" + BOARDS.size() + ")."));
			return false;
		}
		ServerLevel level = player.level();
		Board board = BOARDS.get(number - 1);
		boolean puppet = Puppets.isPuppetMode(player);
		BlockPos anchor = puppet
				? new BlockPos(requestedAnchor.getX(), Puppets.SKY_Y, requestedAnchor.getZ())
				: requestedAnchor;

		// Find the player's start cell.
		int px = -1, py = -1;
		for (int y = 0; y < board.height(); y++) {
			for (int x = 0; x < board.width(); x++) {
				if (board.at(x, y) == 'P') {
					px = x;
					py = y;
				}
			}
		}
		if (px < 0) {
			player.sendSystemMessage(Component.literal("Board " + number + " has no start (P)."));
			return false;
		}

		BlockPos origin = anchor.offset(-px, -py, 0); // board cell (0, 0)
		BlockPos min = origin.offset(0, 0, -1);
		BlockPos max = origin.offset(board.width() - 1, board.height() - 1, 1);
		Placed placed = new Placed(level, number, anchor.immutable(), min, max);

		// Remove this player's previous board (it may be bigger than the new one).
		Placed previous = LAST.get(player.getUUID());
		if (previous != null && previous.level() == level) {
			IceEngine.forget(level, previous.min(), previous.max());
			fill(level, previous.min(), previous.max(), AIR);
		}
		ACTIVE.removeIf(p -> p.overlaps(placed) || p == previous);
		IceEngine.forget(level, min, max);

		// Clear the whole volume, then build front, back and the board itself.
		fill(level, min, max, AIR);
		for (int y = 0; y < board.height(); y++) {
			for (int x = 0; x < board.width(); x++) {
				BlockPos cell = origin.offset(x, y, 0);
				level.setBlock(cell.south(), FRONT, UPDATE_CLIENTS);
				level.setBlock(cell.north(), BACK, UPDATE_CLIENTS);
				char c = board.at(x, y);
				if (c == '#') {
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

		ACTIVE.add(placed);
		LAST.put(player.getUUID(), placed);

		player.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, NIGHT_VISION_TICKS, 0, false, false, true));
		player.sendSystemMessage(Component.literal("Board " + number + ": " + board.title()
				+ (board.hint().isEmpty() ? "" : "\n" + board.hint())
				+ "\n/icepuzzle reset to start over."));

		if (puppet) {
			Puppets.start(player, level, anchor, origin, board.width(), board.height());
		} else {
			Puppets.end(player, false);
			player.teleportTo(anchor.getX() + 0.5, anchor.getY(), anchor.getZ() + 0.5);
			player.resetFallDistance();
		}
		return true;
	}

	private static void fill(ServerLevel level, BlockPos a, BlockPos b, BlockState state) {
		for (BlockPos p : BlockPos.betweenClosed(a, b)) {
			level.setBlock(p, state, UPDATE_CLIENTS);
		}
	}
}
