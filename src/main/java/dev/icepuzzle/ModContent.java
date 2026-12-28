package dev.icepuzzle;

import java.util.function.Function;

import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.references.BlockItemId;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.sounds.BlockSoundSets;
import net.minecraft.world.level.block.state.BlockBehaviour;

/** Everything the mod registers. Vanilla ice is left completely alone. */
public final class ModContent {
	private ModContent() {}

	// --- Blocks -------------------------------------------------------------

	/**
	 * The puzzle ice. Unbreakable in survival/adventure so players can only
	 * change it through the puzzle rules (the wand and pushing).
	 */
	public static final Block MAGIC_ICE = registerBlockWithItem(
			BlockItemId.create(IcePuzzle.id("magic_ice"), IcePuzzle.id("magic_ice")),
			Block::new,
			BlockBehaviour.Properties.of()
					.sound(BlockSoundSets.GLASS)
					.strength(-1.0F, 3600000.0F)
	);

	// --- Items --------------------------------------------------------------

	public static final ResourceKey<Item> ICE_WAND_KEY = ResourceKey.create(Registries.ITEM, IcePuzzle.id("ice_wand"));
	public static final Item ICE_WAND = Registry.register(
			BuiltInRegistries.ITEM,
			ICE_WAND_KEY,
			new IceWandItem(new Item.Properties().stacksTo(1).setId(ICE_WAND_KEY))
	);

	// --- Tags (data/icepuzzle/tags/block/*.json) ----------------------------

	/** Blocks that count as a flame: ice that touches one destroys both. */
	public static final TagKey<Block> FLAMES = TagKey.create(Registries.BLOCK, IcePuzzle.id("flames"));

	/**
	 * Full blocks that ice does NOT freeze onto. Put your front/back walls of a
	 * 2D level here (barriers and glass by default), or every block would stick.
	 */
	public static final TagKey<Block> NON_STICKY = TagKey.create(Registries.BLOCK, IcePuzzle.id("non_sticky"));

	public static void init() {
		CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.TOOLS_AND_UTILITIES).register(tab -> {
			tab.accept(ICE_WAND);
			tab.accept(MAGIC_ICE.asItem());
		});
	}

	private static Block registerBlockWithItem(BlockItemId id, Function<BlockBehaviour.Properties, Block> factory, BlockBehaviour.Properties properties) {
		Block block = Registry.register(BuiltInRegistries.BLOCK, id.block(), factory.apply(properties.setId(id.block())));
		Registry.register(BuiltInRegistries.ITEM, id.item(),
				new BlockItem(block, new Item.Properties().useBlockDescriptionPrefix().setId(id.item())));
		return block;
	}
}
