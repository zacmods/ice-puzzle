package dev.icepuzzle.client;

import com.mojang.blaze3d.platform.InputConstants;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

import dev.icepuzzle.IcePuzzle;
import dev.icepuzzle.Network;

/**
 * Client-side controls. They show up under "Ice Puzzle" in Options > Controls,
 * so players can rebind them. The vanilla keys keep working too (A/D and Space
 * reach the server as normal movement input), so either hand can move or cast.
 */
public class IcePuzzleClient implements ClientModInitializer {
	private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(IcePuzzle.id("controls"));

	// Default keys, as GLFW key codes.
	private static final int KEY_RIGHT_ARROW = 262;
	private static final int KEY_LEFT_ARROW = 263;
	private static final int KEY_RIGHT_SHIFT = 344;
	private static final int KEY_R = 82;
	private static final int KEY_X = 88;
	private static final int KEY_N = 78;

	private static final KeyMapping LEFT = key("left", KEY_LEFT_ARROW);
	private static final KeyMapping RIGHT = key("right", KEY_RIGHT_ARROW);
	private static final KeyMapping CAST = key("cast", KEY_RIGHT_SHIFT);
	private static final KeyMapping RESET = key("reset", KEY_R);
	private static final KeyMapping EXIT = key("exit", KEY_X);
	private static final KeyMapping NEXT = key("next", KEY_N);

	private Network.HeldKeys lastSent = Network.HeldKeys.NONE;

	private static KeyMapping key(String name, int defaultKey) {
		return KeyMappingHelper.registerKeyMapping(
				new KeyMapping("key.icepuzzle." + name, InputConstants.Type.KEYBOARD, defaultKey, CATEGORY));
	}

	@Override
	public void onInitializeClient() {
		ClientTickEvents.END_CLIENT_TICK.register(this::tick);
	}

	private void tick(Minecraft client) {
		if (client.player == null || !ClientPlayNetworking.canSend(Network.HeldKeys.TYPE)) {
			lastSent = Network.HeldKeys.NONE;
			return;
		}

		Network.HeldKeys held = new Network.HeldKeys(LEFT.isDown(), RIGHT.isDown(), CAST.isDown());
		if (!held.equals(lastSent)) {
			ClientPlayNetworking.send(held);
			lastSent = held;
		}

		while (RESET.consumeClick()) {
			ClientPlayNetworking.send(new Network.Action(Network.Action.RESET));
		}
		while (EXIT.consumeClick()) {
			ClientPlayNetworking.send(new Network.Action(Network.Action.EXIT));
		}
		while (NEXT.consumeClick()) {
			ClientPlayNetworking.send(new Network.Action(Network.Action.NEXT));
		}
	}
}
