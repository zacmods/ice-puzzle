package dev.icepuzzle;

import java.util.ArrayList;
import java.util.List;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Per-player data saved with the player (Fabric data attachments), so it
 * survives quitting, server restarts and death.
 */
public final class PlayerData {
	private PlayerData() {}

	/** Where the player was before their first board, so Exit can send them back. */
	public record ReturnPoint(ResourceKey<Level> dimension, Vec3 pos, float yaw, float pitch) {
		public static final Codec<ReturnPoint> CODEC = RecordCodecBuilder.create(i -> i.group(
				Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(ReturnPoint::dimension),
				Vec3.CODEC.fieldOf("pos").forGetter(ReturnPoint::pos),
				Codec.FLOAT.fieldOf("yaw").forGetter(ReturnPoint::yaw),
				Codec.FLOAT.fieldOf("pitch").forGetter(ReturnPoint::pitch)
		).apply(i, ReturnPoint::new));
	}

	/** The board the player is currently on. anchor is the board's start cell in the world. */
	public record CurrentBoard(String campaign, int number, ResourceKey<Level> dimension, BlockPos anchor) {
		public static final Codec<CurrentBoard> CODEC = RecordCodecBuilder.create(i -> i.group(
				Codec.STRING.fieldOf("campaign").forGetter(CurrentBoard::campaign),
				Codec.INT.fieldOf("number").forGetter(CurrentBoard::number),
				Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(CurrentBoard::dimension),
				BlockPos.CODEC.fieldOf("anchor").forGetter(CurrentBoard::anchor)
		).apply(i, CurrentBoard::new));

		public Campaign campaignEnum() {
			return Campaign.byId(campaign);
		}
	}

	public static final AttachmentType<ReturnPoint> RETURN_POINT = AttachmentRegistry.create(
			IcePuzzle.id("return_point"),
			builder -> builder.persistent(ReturnPoint.CODEC).copyOnDeath()
	);

	public static final AttachmentType<CurrentBoard> CURRENT_BOARD = AttachmentRegistry.create(
			IcePuzzle.id("current_board"),
			builder -> builder.persistent(CurrentBoard.CODEC).copyOnDeath()
	);

	/** Cleared boards, as "campaign:number" (e.g. "classic:3"). */
	public static final AttachmentType<List<String>> CLEARED = AttachmentRegistry.create(
			IcePuzzle.id("cleared"),
			builder -> builder.persistent(Codec.STRING.listOf()).copyOnDeath()
	);

	/** Where the player was before going to the hub, so leaving the hub sends them back. */
	public static final AttachmentType<ReturnPoint> HUB_RETURN = AttachmentRegistry.create(
			IcePuzzle.id("hub_return"),
			builder -> builder.persistent(ReturnPoint.CODEC).copyOnDeath()
	);

	/** The player's board slot next to the hub (so players' boards never overlap). */
	public static final AttachmentType<Integer> SLOT = AttachmentRegistry.create(
			IcePuzzle.id("slot"),
			builder -> builder.persistent(Codec.INT).copyOnDeath()
	);

	public static void init() {
		// Loading this class registers the attachment types.
	}

	public static boolean hasCleared(ServerPlayer player, Campaign campaign, int number) {
		List<String> cleared = player.getAttached(CLEARED);
		return cleared != null && cleared.contains(campaign.id + ":" + number);
	}

	/** Board 1 is always open; each cleared board opens the next one. */
	public static boolean isUnlocked(ServerPlayer player, Campaign campaign, int number) {
		return number <= 1 || hasCleared(player, campaign, number - 1) || hasCleared(player, campaign, number);
	}

	public static void markCleared(ServerPlayer player, Campaign campaign, int number) {
		String key = campaign.id + ":" + number;
		List<String> cleared = player.getAttached(CLEARED);
		if (cleared != null && cleared.contains(key)) {
			return;
		}
		List<String> updated = cleared == null ? new ArrayList<>() : new ArrayList<>(cleared);
		updated.add(key);
		player.setAttached(CLEARED, List.copyOf(updated));
	}
}
