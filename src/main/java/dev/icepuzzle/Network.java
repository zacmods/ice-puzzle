package dev.icepuzzle;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/**
 * Messages from the client-side controls (see IcePuzzleClient). The vanilla
 * movement keys (A/D, Space) reach the server on their own; these carry the
 * mod's extra keys so both sets work at once.
 */
public final class Network {
	private Network() {}

	/** Puppet keys currently held. Sent whenever any of them changes. */
	public record HeldKeys(boolean left, boolean right, boolean cast) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<HeldKeys> TYPE = new CustomPacketPayload.Type<>(IcePuzzle.id("held_keys"));
		public static final StreamCodec<RegistryFriendlyByteBuf, HeldKeys> CODEC = StreamCodec.composite(
				ByteBufCodecs.BOOL, HeldKeys::left,
				ByteBufCodecs.BOOL, HeldKeys::right,
				ByteBufCodecs.BOOL, HeldKeys::cast,
				HeldKeys::new
		);
		public static final HeldKeys NONE = new HeldKeys(false, false, false);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** A one-off action key press. */
	public record Action(int action) implements CustomPacketPayload {
		public static final int RESET = 0;
		public static final int EXIT = 1;
		public static final int NEXT = 2;
		public static final CustomPacketPayload.Type<Action> TYPE = new CustomPacketPayload.Type<>(IcePuzzle.id("action"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Action> CODEC = StreamCodec.composite(
				ByteBufCodecs.VAR_INT, Action::action,
				Action::new
		);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	private static final Map<UUID, HeldKeys> HELD = new HashMap<>();

	public static HeldKeys held(ServerPlayer player) {
		return HELD.getOrDefault(player.getUUID(), HeldKeys.NONE);
	}

	public static void forget(ServerPlayer player) {
		HELD.remove(player.getUUID());
	}

	public static void init() {
		PayloadTypeRegistry.serverboundPlay().register(HeldKeys.TYPE, HeldKeys.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(Action.TYPE, Action.CODEC);

		ServerPlayNetworking.registerGlobalReceiver(HeldKeys.TYPE, (payload, context) ->
				HELD.put(context.player().getUUID(), payload));

		ServerPlayNetworking.registerGlobalReceiver(Action.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			switch (payload.action()) {
				case Action.RESET -> Boards.rebuild(player);
				case Action.EXIT -> {
					// X backs out one step: board -> where you started it; hub -> where you were before.
					if (!Boards.exit(player)) {
						Hub.leave(player);
					}
				}
				case Action.NEXT -> Boards.nextIfCleared(player);
				default -> { }
			}
		});
	}
}
