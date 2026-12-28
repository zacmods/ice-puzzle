package dev.icepuzzle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;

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
import net.minecraft.world.phys.Vec3;

/**
 * Puppet mode: the player watches the board from a fixed camera in front of it
 * and steers "Dana" (an Allay) around the grid with the movement keys.
 *
 * The camera is an invisible armor stand the player rides, so the player can't
 * move, but their keys still reach the server (ServerPlayer#getLastClientInput).
 *
 *   A / D  walk left / right. Tap the other way to turn without moving.
 *          Walking into ice pushes it; if it won't move, Dana climbs onto it.
 *   Space  cast the wand (make or remove ice diagonally below and in front)
 *   Sneak  leave puppet mode (vanilla dismount)
 *
 * Dana is one block tall, climbs one-block steps, and can fall any distance,
 * like the original. Falling onto a flame restarts the board.
 */
public final class Puppets {
	private Puppets() {}

	/** Boards in puppet mode are built at this height so the camera has a clear view. */
	public static final int SKY_Y = 200;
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
		final ServerLevel returnLevel;
		final Vec3 returnPos;
		final float returnYaw, returnPitch;
		Direction facing = Direction.EAST;
		int moveCooldown;
		int fallCooldown;
		boolean prevJump = true; // ignore a Space press that's already held when we start

		Session(ServerLevel level, Allay dana, ArmorStand camera, ServerLevel returnLevel, Vec3 returnPos, float yaw, float pitch) {
			this.level = level;
			this.dana = dana;
			this.camera = camera;
			this.returnLevel = returnLevel;
			this.returnPos = returnPos;
			this.returnYaw = yaw;
			this.returnPitch = pitch;
		}
	}

	private static final Map<UUID, Session> SESSIONS = new HashMap<>();
	private static final Set<UUID> PUPPET_MODE = new HashSet<>();

	// --- Setup ----------------------------------------------------------------

	public static void init() {
		ServerTickEvents.END_SERVER_TICK.register(Puppets::tick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> end(handler.getPlayer(), true));
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			for (ServerPlayer player : server.getPlayerList().getPlayers()) {
				end(player, true);
			}
			SESSIONS.clear();
		});
	}

	public static boolean inSession(ServerPlayer player) {
		return SESSIONS.containsKey(player.getUUID());
	}

	public static boolean isPuppetMode(ServerPlayer player) {
		return PUPPET_MODE.contains(player.getUUID());
	}

	public static void setPuppetMode(ServerPlayer player, boolean puppet) {
		if (puppet) {
			PUPPET_MODE.add(player.getUUID());
		} else {
			PUPPET_MODE.remove(player.getUUID());
		}
	}

	// --- Starting and ending --------------------------------------------------

	/**
	 * Put Dana on the board's start cell and the player in the camera seat.
	 * origin is board cell (0, 0); width and height are the board's size in cells.
	 */
	public static void start(ServerPlayer player, ServerLevel level, BlockPos startCell, BlockPos origin, int width, int height) {
		Session old = SESSIONS.remove(player.getUUID());
		ServerLevel returnLevel;
		Vec3 returnPos;
		float yaw, pitch;
		if (old != null) {
			returnLevel = old.returnLevel;
			returnPos = old.returnPos;
			yaw = old.returnYaw;
			pitch = old.returnPitch;
			removeEntities(player, old);
		} else {
			returnLevel = player.level();
			returnPos = player.position();
			yaw = player.getYRot();
			pitch = player.getXRot();
		}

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
		double cy = origin.getY() + height / 2.0 - EYE_OFFSET;
		double distance = Math.max(height * 0.75, width * 0.46) + 2.5;
		double cz = origin.getZ() + 0.5 + distance;

		ArmorStand camera = new ArmorStand(EntityTypes.ARMOR_STAND, level);
		camera.setInvisible(true);
		camera.setNoGravity(true);
		camera.setSilent(true);
		camera.addTag(TAG);
		camera.setPos(cx, cy, cz);
		level.addFreshEntity(camera);

		player.teleportTo(level, cx, cy, cz, Set.of(), 180.0F, 0.0F, true);
		player.startRiding(camera, true, true);
		player.resetFallDistance();

		SESSIONS.put(player.getUUID(), new Session(level, dana, camera, returnLevel, returnPos, yaw, pitch));
		player.sendSystemMessage(Component.literal("Puppet mode: A/D walk, Space casts ice, Sneak to leave."));
	}

	/** Leave puppet mode. If sendBack, the player returns to where they started. */
	public static void end(ServerPlayer player, boolean sendBack) {
		Session s = SESSIONS.remove(player.getUUID());
		if (s == null) {
			return;
		}
		removeEntities(player, s);
		if (sendBack) {
			player.teleportTo(s.returnLevel, s.returnPos.x, s.returnPos.y, s.returnPos.z, Set.of(), s.returnYaw, s.returnPitch, true);
			player.resetFallDistance();
		}
	}

	private static void removeEntities(ServerPlayer player, Session s) {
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
			if (!s.dana.isAlive() || !s.camera.isAlive() || !player.isPassenger()) {
				// Sneaking dismounts: that's how the player leaves.
				end(player, true);
				player.sendSystemMessage(Component.literal(
						"Left puppet mode. /icepuzzle reset to jump back in, or /icepuzzle mode player to play in person."));
				continue;
			}
			update(player, s);
		}
	}

	private static void update(ServerPlayer player, Session s) {
		Input input = player.getLastClientInput();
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
			s.prevJump = input.jump();
			return;
		}

		// Wand on Space (once per press)
		if (input.jump() && !s.prevJump) {
			IceEngine.castWand(level, cell, s.facing);
		}
		s.prevJump = input.jump();

		// Walking. The camera looks north, so the player's right is east.
		Direction dir = input.right() && !input.left() ? Direction.EAST
				: input.left() && !input.right() ? Direction.WEST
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
		step(s, cell, dir);
		s.moveCooldown = STEP_TICKS;
	}

	private static void step(Session s, BlockPos cell, Direction dir) {
		ServerLevel level = s.level;
		BlockPos target = cell.relative(dir);
		BlockState ahead = level.getBlockState(target);

		if (ahead.is(ModContent.MAGIC_ICE) && IceEngine.push(level, target, dir)) {
			return; // Dana stays put while the ice slides
		}
		if (ahead.isAir()) {
			moveDana(s, target);
			return;
		}
		if (IceEngine.isFlame(ahead)) {
			return; // never walk into fire
		}
		// Climb a one-block step (wall, or ice that won't move).
		if (level.getBlockState(cell.above()).isAir() && level.getBlockState(target.above()).isAir()) {
			moveDana(s, target.above());
		}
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
