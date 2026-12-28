package dev.icepuzzle;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;

/**
 * Right-click: create ice in the cell diagonally below-and-in-front of you,
 * or remove the ice that is already there.
 *
 * Vanilla calls use() after useOn() passes, so this works whether you click
 * air or a block.
 */
public class IceWandItem extends Item {
	public IceWandItem(Properties properties) {
		super(properties);
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		if (level instanceof ServerLevel serverLevel) {
			IceEngine.castWand(serverLevel, player);
		}
		return InteractionResult.SUCCESS;
	}
}
