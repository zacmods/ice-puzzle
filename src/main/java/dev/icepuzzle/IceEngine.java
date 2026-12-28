package dev.icepuzzle;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Grid physics for Magic Ice. Nothing here touches vanilla blocks except to
 * read them; only Magic Ice ever moves.
 *
 * Every STEP_TICKS ticks, each "active" ice block (moving, or near something
 * that just changed) is updated once, bottom-up, so results are the same every
 * time:
 *   1. Flame directly below  -> ice and flame both vanish.
 *   2. Air below and (moving, or not frozen to a wall) -> fall one cell.
 *   3. Was falling and landed -> stop.
 *   4. Sliding -> move one cell; flame ahead = both vanish; blocked = stop.
 *
 * "Frozen": ice that horizontally touches a full, sticky block (or touches
 * other frozen ice) does not fall and cannot be pushed. This is what lets the
 * player build hanging ledges and bridges.
 */
public final class IceEngine {
	private IceEngine() {}

	// --- Tuning ---------------------------------------------------------------

	/** Ticks per one-cell move. 2 = 10 cells per second. */
	public static final int STEP_TICKS = 2;
	/** Ticks the player must walk into ice before it gets pushed. */
	public static final int PUSH_HOLD_TICKS = 4;
	/** Largest connected ice group checked when deciding if ice is frozen. */
	private static final int MAX_GROUP = 256;
	/** Half-size of the cube scanned to count the flames left in a puzzle. */
	private static final int FLAME_SCAN_RADIUS = 16;
	/** Players within this distance get the "flames left" message. */
	private static final double REPORT_DISTANCE = 48.0;

	private static final int UPDATE_ALL = 3; // Block.UPDATE_ALL
	private static final int LEVEL_EVENT_BLOCK_BREAK = 2001; // break particles and sound

	// --- State ----------------------------------------------------------------

	private static final class LevelState {
		/** Ice that is in motion: a horizontal direction = sliding, DOWN = falling. */
		final Map<BlockPos, Direction> moving = new HashMap<>();
		/** Ice that might need to start falling (something near it changed). */
		final Set<BlockPos> dirty = new HashSet<>();
		int clock;
	}

	private static final Map<ServerLevel, LevelState> STATES = new WeakHashMap<>();
	private static final Map<UUID, Integer> PUSH_HOLD = new HashMap<>();

	private static LevelState state(ServerLevel level) {
		return STATES.computeIfAbsent(level, l -> new LevelState());
	}

	// --- Setup ----------------------------------------------------------------

	public static void init() {
		ServerTickEvents.END_LEVEL_TICK.register(IceEngine::tick);

		// Punching Magic Ice never breaks it. Punching the block right beside your
		// feet pushes it away from you (the same as walking into it).
		AttackBlockCallback.EVENT.register((player, level, hand, pos, face) -> {
			if (player.isSpectator() || !level.getBlockState(pos).is(ModContent.MAGIC_ICE)) {
				return InteractionResult.PASS;
			}
			if (level instanceof ServerLevel serverLevel && player.onGround()) {
				Direction dir = directionTo(player.blockPosition(), pos);
				if (dir != null) {
					push(serverLevel, pos, dir);
				}
			}
			return InteractionResult.SUCCESS;
		});

		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			STATES.clear();
			PUSH_HOLD.clear();
		});
	}

	// --- Hooks for the board builder ------------------------------------------

	/** Something at pos changed outside the engine: re-check the ice there. */
	public static void notifyChanged(ServerLevel level, BlockPos pos) {
		state(level).dirty.add(pos.immutable());
	}

	/** Drop all motion inside a box (the board there is being rebuilt). */
	public static void forget(ServerLevel level, BlockPos min, BlockPos max) {
		LevelState st = STATES.get(level);
		if (st == null) {
			return;
		}
		st.moving.keySet().removeIf(p -> inBox(p, min, max));
		st.dirty.removeIf(p -> inBox(p, min, max));
	}

	private static boolean inBox(BlockPos p, BlockPos min, BlockPos max) {
		return p.getX() >= min.getX() && p.getX() <= max.getX()
				&& p.getY() >= min.getY() && p.getY() <= max.getY()
				&& p.getZ() >= min.getZ() && p.getZ() <= max.getZ();
	}

	// --- Player actions -------------------------------------------------------

	/** Wand: toggle ice in the cell one forward and one down from the player's feet. */
	public static void castWand(ServerLevel level, Player player) {
		castWand(level, player.blockPosition(), player.getDirection());
	}

	/** Toggle ice one cell forward (facing) and one down from feet. Used by players and by Dana. */
	public static void castWand(ServerLevel level, BlockPos feet, Direction facing) {
		LevelState st = state(level);
		BlockPos target = feet.relative(facing).below();
		BlockState current = level.getBlockState(target);

		if (current.is(ModContent.MAGIC_ICE)) {
			if (st.moving.containsKey(target)) {
				return; // can't grab ice that's in motion
			}
			level.setBlock(target, Blocks.AIR.defaultBlockState(), UPDATE_ALL);
			level.levelEvent(LEVEL_EVENT_BLOCK_BREAK, target, Block.getId(current));
			markNeighbors(st, target);
		} else if (current.isAir() && !occupied(level, target)) {
			level.setBlock(target, ModContent.MAGIC_ICE.defaultBlockState(), UPDATE_ALL);
			blockSound(level, target, SoundEvents.GLASS.placeSound(), 1.0F, 1.6F);
			st.dirty.add(target); // falls unless it's frozen to a wall
		}
	}

	/** Start ice sliding in a direction. Returns true if anything happened. */
	public static boolean push(ServerLevel level, BlockPos pos, Direction dir) {
		LevelState st = state(level);
		if (!level.getBlockState(pos).is(ModContent.MAGIC_ICE) || st.moving.containsKey(pos)) {
			return false;
		}
		if (isFrozen(level, st, pos)) {
			blockSound(level, pos, SoundEvents.STONE.placeSound(), 0.6F, 0.6F);
			return false;
		}
		if (level.getBlockState(pos.below()).isAir()) {
			return false; // it's about to fall anyway
		}

		BlockPos next = pos.relative(dir);
		BlockState ahead = level.getBlockState(next);
		if (isFlame(ahead)) {
			extinguish(level, st, pos, next);
			return true;
		}
		if (!ahead.isAir() || occupied(level, next)) {
			return false;
		}
		st.moving.put(pos.immutable(), dir);
		blockSound(level, pos, SoundEvents.GLASS.placeSound(), 0.8F, 1.9F);
		return true;
	}

	// --- Tick -----------------------------------------------------------------

	private static void tick(ServerLevel level) {
		checkWalkPushes(level);

		LevelState st = STATES.get(level);
		if (st == null || (st.moving.isEmpty() && st.dirty.isEmpty())) {
			return;
		}
		if (++st.clock % STEP_TICKS != 0) {
			return;
		}
		step(level, st);
	}

	/** Walking into ice (blocked by it, facing it) for a few ticks pushes it. */
	private static void checkWalkPushes(ServerLevel level) {
		for (ServerPlayer player : level.players()) {
			UUID id = player.getUUID();
			boolean pressing = false;

			if (!player.isSpectator() && player.onGround() && player.horizontalCollision) {
				Direction dir = player.getDirection();
				BlockPos target = player.blockPosition().relative(dir);
				if (level.getBlockState(target).is(ModContent.MAGIC_ICE)) {
					pressing = true;
					int held = PUSH_HOLD.merge(id, 1, Integer::sum);
					if (held == PUSH_HOLD_TICKS) {
						push(level, target, dir);
					}
				}
			}
			if (!pressing) {
				PUSH_HOLD.remove(id);
			}
		}
	}

	private static void step(ServerLevel level, LevelState st) {
		List<BlockPos> work = new ArrayList<>(st.moving.keySet());
		for (BlockPos p : st.dirty) {
			if (!st.moving.containsKey(p)) {
				work.add(p);
			}
		}
		st.dirty.clear();

		// Bottom-up, then by x and z: a fixed order, so the result is always the same.
		work.sort(Comparator.<BlockPos>comparingInt(p -> p.getY())
				.thenComparingInt(p -> p.getX())
				.thenComparingInt(p -> p.getZ()));

		Set<BlockPos> arrived = new HashSet<>(); // cells that ice moved into this step
		for (int i = 0; i < work.size(); i++) {
			BlockPos pos = work.get(i);
			if (arrived.contains(pos)) {
				continue; // each block moves at most once per step
			}
			BlockPos dest = update(level, st, pos);
			if (dest != null) {
				arrived.add(dest);
				// Let the block that was sitting on this one react in the same step,
				// so a stack drops together instead of one block at a time.
				BlockPos above = pos.above();
				if (!arrived.contains(above) && level.getBlockState(above).is(ModContent.MAGIC_ICE)) {
					work.add(above);
				}
			}
		}
	}

	/** Updates one ice block. Returns the cell it moved into, or null if it didn't move. */
	private static BlockPos update(ServerLevel level, LevelState st, BlockPos pos) {
		if (!level.getBlockState(pos).is(ModContent.MAGIC_ICE)) {
			st.moving.remove(pos);
			return null;
		}
		Direction motion = st.moving.get(pos);

		// 1-3: gravity
		BlockPos below = pos.below();
		BlockState under = level.getBlockState(below);
		if (isFlame(under)) {
			extinguish(level, st, pos, below);
			return null;
		}
		if (under.isAir()) {
			// Moving ice keeps falling; resting ice falls only if it isn't frozen to a wall.
			if (motion != null || !isFrozen(level, st, pos)) {
				if (occupied(level, below)) {
					st.dirty.add(pos); // something's standing there; try again next step
					return null;
				}
				move(level, st, pos, below, Direction.DOWN);
				return below;
			}
			return null;
		}
		if (motion == Direction.DOWN) {
			st.moving.remove(pos); // landed
			blockSound(level, pos, SoundEvents.GLASS.placeSound(), 1.0F, 0.7F);
			return null;
		}
		if (motion == null) {
			return null;
		}

		// 4: sliding
		BlockPos next = pos.relative(motion);
		BlockState ahead = level.getBlockState(next);
		if (isFlame(ahead)) {
			extinguish(level, st, pos, next);
			return null;
		}
		if (ahead.isAir() && !occupied(level, next)) {
			move(level, st, pos, next, motion);
			return next;
		}
		st.moving.remove(pos); // hit something
		blockSound(level, pos, SoundEvents.STONE.placeSound(), 0.7F, 1.4F);
		return null;
	}

	// --- Helpers --------------------------------------------------------------

	private static void move(ServerLevel level, LevelState st, BlockPos from, BlockPos to, Direction motion) {
		BlockState ice = level.getBlockState(from);
		level.setBlock(to, ice, UPDATE_ALL);
		level.setBlock(from, Blocks.AIR.defaultBlockState(), UPDATE_ALL);
		st.moving.remove(from);
		st.moving.put(to.immutable(), motion);
		markNeighbors(st, from);
	}

	private static void extinguish(ServerLevel level, LevelState st, BlockPos icePos, BlockPos flamePos) {
		level.setBlock(flamePos, Blocks.AIR.defaultBlockState(), UPDATE_ALL);
		level.setBlock(icePos, Blocks.AIR.defaultBlockState(), UPDATE_ALL);
		st.moving.remove(icePos);
		markNeighbors(st, icePos);
		markNeighbors(st, flamePos);

		sound(level, flamePos, SoundEvents.FIRE_EXTINGUISH, 1.0F, 1.0F);
		level.sendParticles(ParticleTypes.CLOUD,
				flamePos.getX() + 0.5, flamePos.getY() + 0.5, flamePos.getZ() + 0.5,
				12, 0.3, 0.3, 0.3, 0.02);

		reportFlames(level, flamePos);
	}

	/** Counts the flames left on this board (or nearby) and tells nearby players. */
	private static void reportFlames(ServerLevel level, BlockPos center) {
		Boards.Placed board = Boards.findAt(level, center);
		BlockPos min, max;
		if (board != null) {
			min = board.min();
			max = board.max();
		} else {
			int r = FLAME_SCAN_RADIUS;
			min = center.offset(-r, -r, -r);
			max = center.offset(r, r, r);
		}
		int left = 0;
		for (BlockPos p : BlockPos.betweenClosed(min, max)) {
			if (isFlame(level.getBlockState(p))) {
				left++;
			}
		}

		Component message;
		if (left > 0) {
			message = Component.literal(left + (left == 1 ? " flame left" : " flames left"));
		} else if (board == null) {
			message = Component.literal("All flames out! Puzzle clear!");
		} else if (board.number() < Boards.count()) {
			message = Component.literal("Board " + board.number() + " clear! Next: /icepuzzle next");
		} else {
			message = Component.literal("Board " + board.number() + " clear! That's every board. Well done!");
		}
		for (ServerPlayer player : level.players()) {
			if (player.blockPosition().closerThan(center, REPORT_DISTANCE)) {
				player.sendOverlayMessage(message);
			}
		}
		if (left == 0) {
			sound(level, center, SoundEvents.PLAYER_LEVELUP, 1.0F, 1.0F);
		}
	}

	/**
	 * True if this ice is held up by a wall: it, or ice horizontally connected to
	 * it, touches a full sticky block from the side. Moving ice never holds anything.
	 */
	private static boolean isFrozen(ServerLevel level, LevelState st, BlockPos start) {
		ArrayDeque<BlockPos> queue = new ArrayDeque<>();
		Set<BlockPos> seen = new HashSet<>();
		queue.add(start.immutable());
		seen.add(start.immutable());

		while (!queue.isEmpty()) {
			BlockPos p = queue.poll();
			for (Direction dir : Direction.Plane.HORIZONTAL) {
				BlockPos n = p.relative(dir);
				BlockState ns = level.getBlockState(n);
				if (ns.is(ModContent.MAGIC_ICE)) {
					if (!st.moving.containsKey(n) && seen.size() < MAX_GROUP && seen.add(n)) {
						queue.add(n);
					}
				} else if (isSticky(level, n, ns)) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean isSticky(ServerLevel level, BlockPos pos, BlockState state) {
		return !state.isAir()
				&& !isFlame(state)
				&& !state.is(ModContent.NON_STICKY)
				&& state.isCollisionShapeFullBlock(level, pos);
	}

	/** The horizontal direction from a player's feet to a block right beside them, or null. */
	private static Direction directionTo(BlockPos feet, BlockPos pos) {
		if (pos.getY() != feet.getY()) {
			return null;
		}
		int dx = pos.getX() - feet.getX();
		int dz = pos.getZ() - feet.getZ();
		if (dx == 1 && dz == 0) return Direction.EAST;
		if (dx == -1 && dz == 0) return Direction.WEST;
		if (dx == 0 && dz == 1) return Direction.SOUTH;
		if (dx == 0 && dz == -1) return Direction.NORTH;
		return null;
	}

	public static boolean isFlame(BlockState state) {
		return state.is(ModContent.FLAMES);
	}

	/** A living, non-spectator entity is in this cell (ice won't move into players or mobs). */
	private static boolean occupied(ServerLevel level, BlockPos pos) {
		return !level.getEntitiesOfClass(LivingEntity.class, new AABB(pos), e -> !e.isSpectator()).isEmpty();
	}

	/** Something changed at pos: the ice above it and beside it might need to fall now. */
	private static void markNeighbors(LevelState st, BlockPos pos) {
		st.dirty.add(pos.above());
		for (Direction dir : Direction.Plane.HORIZONTAL) {
			st.dirty.add(pos.relative(dir));
		}
	}

	private static void sound(ServerLevel level, BlockPos pos, SoundEvent sound, float volume, float pitch) {
		level.playSound(null, pos, sound, SoundSource.BLOCKS, volume, pitch);
	}

	/** Block sounds live in per-material sets in 26.4 (e.g. SoundEvents.GLASS.placeSound()). */
	private static void blockSound(ServerLevel level, BlockPos pos, java.util.Optional<Holder<SoundEvent>> sound, float volume, float pitch) {
		sound.ifPresent(s -> level.playSound(null, pos, s.value(), SoundSource.BLOCKS, volume, pitch));
	}
}
