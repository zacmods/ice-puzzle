package dev.icepuzzle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Puppet mode: the player watches the board from a fixed camera in front of it
 * and steers "Dana" (an Allay) around the grid with the movement keys.
 *
 * The camera is an invisible armor stand the player rides, so the player can't
 * move. Two sets of keys reach the server and both work:
 *   - vanilla movement (ServerPlayer#getLastClientInput): A / D and Space
 *   - the mod's own keys (Network.HeldKeys, rebindable in Controls): arrows and Right Shift
 *
 *   Left / Right  walk. Tap the other way to turn without moving.
 *                 Walking into ice pushes it; if it won't move, Dana climbs onto it.
 *   Cast          make or remove ice diagonally below and in front
 * Reset (R) and Exit (X) are handled in Network / Boards. Sneaking doesn't leave:
 * if the vanilla dismount kicks in, the player is put straight back in the seat.
 *
 * Dana is one block tall, climbs one-block steps, and can fall any distance,
 * like the original. Falling onto a flame restarts the board.
 */
public final class Puppets {
	private Puppets() {}

	private static final int STEP_TICKS = 4;  // ticks per cell while a key is held
	private static final int TURN_TICKS = 5;  // pause after turning before walking
	private static final int FALL_TICKS = 2;  // ticks per cell when falling
	/** Camera height below the board's center: armor stand seat plus the player's eye height. */
	private static final double EYE_OFFSET = 3.6;
	private static final String TAG = "icepuzzle_puppet";

	private static final class Session {
		final ServerLevel level;
		final Allay dana;
		final ArmorStand camera;
		Direction facing = Direction.EAST;
		int moveCooldown;
		int fallCooldown;
		boolean prevCast = true; // ignore a cast key that's already held when we start
		int moves; // steps, pushes, climbs and casts so far (turning is free), compared with par
		int remountNotices;

		Session(ServerLevel level, Allay dana, ArmorStand camera) {
			this.level = level;
			this.dana = dana;
			this.camera = camera;
		}
	}

	private static final Map<UUID, Session> SESSIONS = new HashMap<>();

	// --- Setup ----------------------------------------------------------------

	public static void init() {
		ServerTickEvents.END_SERVER_TICK.register(Puppets::tick);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> SESSIONS.clear());
	}

	/** Dana's cell, or null if the player isn't in puppet mode. */
	public static BlockPos danaCell(ServerPlayer player) {
		Session s = SESSIONS.get(player.getUUID());
		return s == null ? null : s.dana.blockPosition();
	}

	public static boolean inSession(ServerPlayer player) {
		return SESSIONS.containsKey(player.getUUID());
	}

	// --- Starting and ending --------------------------------------------------

	/**
	 * Put Dana on the board's start cell and the player in the camera seat.
	 * origin is board cell (0, 0); width and height are the board's size in cells.
	 */
	public static void start(ServerPlayer player, ServerLevel level, BlockPos startCell, BlockPos origin, int width, int height) {
		end(player);

		Allay dana = new Allay(EntityTypes.ALLAY, level);
		dana.setNoAi(true);
		dana.setNoGravity(true);
		dana.setSilent(true);
		dana.setPersistenceRequired();
		dana.addTag(TAG);
		dana.setPos(startCell.getX() + 0.5, startCell.getY(), startCell.getZ() + 0.5);
		face(dana, Direction.EAST);
		level.addFreshEntity(dana);

		// Camera: south of the board, looking north, far enough back to see all of it.
		double cx = origin.getX() + width / 2.0;
		// The eye sits a little below the board's middle, so the board shows above the chat box.
		double distance = (Math.max(height * 0.75, width * 0.46) + 2.5) * 1.1;
		double cy = origin.getY() + height / 2.0 - distance * 0.2 - EYE_OFFSET;
		double cz = origin.getZ() + 0.5 + distance;

		ArmorStand camera = new ArmorStand(EntityTypes.ARMOR_STAND, level);
		camera.setInvisible(true);
		camera.setNoGravity(true);
		camera.setSilent(true);
		camera.addTag(TAG);
		camera.setPos(cx, cy, cz);
		level.addFreshEntity(camera);

		// Look slightly up at the board's middle.
		float pitch = (float) -Math.toDegrees(Math.atan2(distance * 0.2, distance)) * 0.5F;
		player.teleportTo(level, cx, cy, cz, Set.of(), 180.0F, pitch, true);
		player.startRiding(camera, true, true);
		player.resetFallDistance();

		SESSIONS.put(player.getUUID(), new Session(level, dana, camera));
		controlsReminder(player, "Walk: A/D or \u2190/\u2192   Cast: Space or Right Shift   Reset: R   Leave: X");
	}

	private static final Set<String> REMINDED = new HashSet<>();

	/** Show a controls line once per player per kind of board, per server session. */
	public static void controlsReminder(ServerPlayer player, String text) {
		if (REMINDED.add(player.getUUID() + text)) {
			player.sendSystemMessage(Component.literal(text).withStyle(ChatFormatting.DARK_GRAY));
		}
	}

	/** Remove Dana and the camera, and take the player out of the seat. Doesn't move the player. */
	public static void end(ServerPlayer player) {
		Session s = SESSIONS.remove(player.getUUID());
		if (s == null) {
			return;
		}
		if (player.isPassenger()) {
			player.stopRiding();
		}
		s.camera.discard();
		s.dana.discard();
	}

	// --- Tick -----------------------------------------------------------------

	private static void tick(MinecraftServer server) {
		for (Map.Entry<UUID, Session> entry : new ArrayList<>(SESSIONS.entrySet())) {
			UUID id = entry.getKey();
			Session s = entry.getValue();
			if (SESSIONS.get(id) != s) {
				continue; // replaced while we were iterating (board reset)
			}
			ServerPlayer player = server.getPlayerList().getPlayer(id);
			if (player == null) {
				SESSIONS.remove(id);
				s.camera.discard();
				s.dana.discard();
				continue;
			}
			if (!s.dana.isAlive() || !s.camera.isAlive()) {
				Boards.rebuild(player); // something removed them: start the board over
				continue;
			}
			if (!player.isPassenger()) {
				// Vanilla dismounts on Sneak. Put the player back; X is the way out.
				player.startRiding(s.camera, true, true);
				if (s.remountNotices++ < 2) {
					player.sendOverlayMessage(Component.literal("Press X (or /icepuzzle exit) to leave the board."));
				}
			}
			update(player, s);
		}
	}

	private static void update(ServerPlayer player, Session s) {
		Input input = player.getLastClientInput();
		Network.HeldKeys keys = Network.held(player);
		boolean left = input.left() || keys.left();
		boolean right = input.right() || keys.right();
		boolean cast = input.jump() || keys.cast();
		ServerLevel level = s.level;
		BlockPos cell = s.dana.blockPosition();

		if (s.moveCooldown > 0) s.moveCooldown--;
		if (s.fallCooldown > 0) s.fallCooldown--;

		// Gravity
		BlockPos below = cell.below();
		BlockState under = level.getBlockState(below);
		if (IceEngine.isFlame(under)) {
			burn(player);
			return;
		}
		if (under.isAir()) {
			if (s.fallCooldown == 0) {
				moveDana(s, below);
				s.fallCooldown = FALL_TICKS;
			}
			s.prevCast = cast;
			return;
		}

		// Cast (once per press)
		if (cast && !s.prevCast) {
			if (IceEngine.castWand(level, cell, s.facing)) {
				countMove(player, s);
			}
		}
		s.prevCast = cast;

		// Walking. The camera looks north, so the player's right is east.
		Direction dir = right && !left ? Direction.EAST
				: left && !right ? Direction.WEST
				: null;
		if (dir == null) {
			s.moveCooldown = 0;
			return;
		}
		if (dir != s.facing) {
			s.facing = dir;
			face(s.dana, dir);
			s.moveCooldown = TURN_TICKS;
			return;
		}
		if (s.moveCooldown > 0) {
			return;
		}
		if (step(s, cell, dir)) {
			countMove(player, s);
		}
		s.moveCooldown = STEP_TICKS;
	}

	/** One step in a direction. Returns true if anything happened (a move that counts). */
	private static boolean step(Session s, BlockPos cell, Direction dir) {
		ServerLevel level = s.level;
		BlockPos target = cell.relative(dir);
		BlockState ahead = level.getBlockState(target);

		if (ahead.is(ModContent.MAGIC_ICE) && IceEngine.push(level, target, dir)) {
			return true; // Dana stays put while the ice slides
		}
		if (ahead.isAir()) {
			moveDana(s, target);
			return true;
		}
		if (IceEngine.isFlame(ahead)) {
			return false; // never walk into fire
		}
		// Climb a one-block step (wall, or ice that won't move).
		if (level.getBlockState(cell.above()).isAir() && level.getBlockState(target.above()).isAir()) {
			moveDana(s, target.above());
			return true;
		}
		return false;
	}

	private static void countMove(ServerPlayer player, Session s) {
		s.moves++;
		int par = Boards.currentPar(player);
		player.sendOverlayMessage(Component.literal("Moves: " + s.moves + (par > 0 ? "   Par: " + par : "")));
	}

	/** Moves made on the current board so far (Classic only). */
	public static int moves(ServerPlayer player) {
		Session s = SESSIONS.get(player.getUUID());
		return s == null ? 0 : s.moves;
	}

	private static void moveDana(Session s, BlockPos pos) {
		// setPos (not a teleport) so clients smoothly interpolate the move.
		s.dana.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
	}

	private static void face(Allay dana, Direction dir) {
		float yaw = dir == Direction.EAST ? -90.0F : 90.0F;
		dana.setYRot(yaw);
		dana.setYHeadRot(yaw);
		dana.setYBodyRot(yaw);
	}

	private static void burn(ServerPlayer player) {
		player.sendOverlayMessage(Component.literal("Ouch! Dana got singed. Starting over..."));
		Boards.rebuild(player);
	}
}
