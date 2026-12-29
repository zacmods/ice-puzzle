package dev.icepuzzle;

import net.fabricmc.api.ModInitializer;

import net.minecraft.resources.Identifier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class IcePuzzle implements ModInitializer {
	public static final String MOD_ID = "icepuzzle";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitialize() {
		ModContent.init();
		PlayerData.init();
		Network.init();
		IceEngine.init();
		Boards.init();
		Puppets.init();
		Hub.init();
		LOGGER.info("Ice Puzzle loaded");
	}

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}
}
