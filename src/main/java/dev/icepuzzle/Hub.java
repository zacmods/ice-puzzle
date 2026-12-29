package dev.icepuzzle;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * The hub: a small ice room where players pick a campaign and a board, so
 * nobody needs commands to play.
 *
 * An op builds it once with /icepuzzle hub build (where they stand). Anyone can
 * go there with /icepuzzle hub. Right-click a pedestal (or the sign above it) to
 * open that campaign's board list. Board 1 is always open; each cleared board
 * opens the next. The EXIT sign (or X) sends you back to where you were before.
 * Hub blocks can't be broken outside Creative.
 *
 * Boards started from the hub are built in the sky next to it. Each player gets
 * their own slot, so players' boards never overlap.
 *
 * Layout, relative to the hub's origin (the floor cell in the middle). North is -z:
 *   room: x -6..6, z -4..4, floor y -1, ceiling y 5
 *   Classic pedestal at (-3, 0, -2), First Person pedestal at (3, 0, -2), signs on the north wall
 *   EXIT sign on the south wall at (0, 2, 3)
 *   arrival spot at (0, 0, 2), facing north
 */
public final class Hub {
	private Hub() {}

	/** Where the hub is. Saved on the overworld. nextSlot is the next free board slot. */
	public record HubData(ResourceKey<Level> dimension, BlockPos origin, int nextSlot) {
		public static final Codec<HubData> CODEC = RecordCodecBuilder.create(i -> i.group(
				Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(HubData::dimension),
				BlockPos.CODEC.fieldOf("origin").forGetter(HubData::origin),
				Codec.INT.fieldOf("next_slot").forGetter(HubData::nextSlot)
		).apply(i, HubData::new));
	}

	public static final AttachmentType<HubData> HUB = AttachmentRegistry.create(
			IcePuzzle.id("hub"),
			builder -> builder.persistent(HubData.CODEC)
	);

	private static final int HALF_W = 6;  // x -6..6
	private static final int HALF_D = 4;  // z -4..4
	private static final int HEIGHT = 5;  // ceiling at y 5
	private static final BlockPos CLASSIC_PEDESTAL = new BlockPos(-3, 0, -2);
	private static final BlockPos FIRST_PERSON_PEDESTAL = new BlockPos(3, 0, -2);
	private static final BlockPos ARRIVAL = new BlockPos(0, 0, 2);
	private static final BlockPos EXIT_SIGN = new BlockPos(0, 2, HALF_D - 1);

	/** Board slots: a 4-wide grid of 48x48 plots, starting 32 blocks east and south of the hub. */
	private static final int SLOT_SPACING = 48;
	private static final int SLOTS_PER_ROW = 4;
	private static final int SLOT_OFFSET = 32;

	private static final int UPDATE_ALL = 3;

	public static void init() {
		UseBlockCallback.EVENT.register(Hub::onUseBlock);
		// Hub and board blocks can only be broken in Creative.
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> {
			if (player.isCreative() || !(level instanceof ServerLevel serverLevel)) {
				return true;
			}
			return !contains(serverLevel, pos) && Boards.findAt(serverLevel, pos) == null;
		});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			ServerPlayer player = handler.getPlayer();
			if (get(server) != null && player.getAttached(PlayerData.CURRENT_BOARD) == null) {
				player.sendSystemMessage(Component.literal("Ice Puzzle: /icepuzzle hub to play.").withStyle(ChatFormatting.AQUA));
			}
		});
	}

	public static HubData get(MinecraftServer server) {
		return server.overworld().getAttached(HUB);
	}

	// --- Building and visiting ------------------------------------------------

	/** Build (or move) the hub with its floor centered under the player's feet. */
	public static void build(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		HubData old = get(server);
		if (old != null) {
			ServerLevel oldLevel = server.getLevel(old.dimension());
			if (oldLevel != null) {
				fill(oldLevel, old.origin().offset(-HALF_W, -1, -HALF_D), old.origin().offset(HALF_W, HEIGHT, HALF_D), Blocks.AIR.defaultBlockState());
			}
		}

		ServerLevel level = player.level();
		BlockPos o = player.blockPosition();
		BlockState bricks = Blocks.PACKED_ICE_BRICKS.defaultBlockState();
		BlockState lantern = Blocks.SEA_LANTERN.defaultBlockState();
		BlockState glass = Blocks.GLASS.defaultBlockState();

		fill(level, o.offset(-HALF_W, -1, -HALF_D), o.offset(HALF_W, HEIGHT, HALF_D), Blocks.AIR.defaultBlockState());
		for (int x = -HALF_W; x <= HALF_W; x++) {
			for (int z = -HALF_D; z <= HALF_D; z++) {
				boolean edge = Math.abs(x) == HALF_W || Math.abs(z) == HALF_D;
				boolean corner = Math.abs(x) == HALF_W && Math.abs(z) == HALF_D;
				// floor, with a lantern stripe down the middle
				level.setBlock(o.offset(x, -1, z), x == 0 && !edge ? lantern : bricks, UPDATE_ALL);
				// ceiling, with a grid of lanterns
				level.setBlock(o.offset(x, HEIGHT, z), x % 3 == 0 && z % 3 == 0 && !edge ? lantern : bricks, UPDATE_ALL);
				if (!edge) {
					continue;
				}
				for (int y = 0; y < HEIGHT; y++) {
					BlockState wall = corner ? lantern : bricks;
					// windows in the south wall
					if (z == HALF_D && !corner && Math.abs(x) <= 4 && x != 0 && y >= 1 && y <= 3) {
						wall = glass;
					}
					level.setBlock(o.offset(x, y, z), wall, UPDATE_ALL);
				}
			}
		}

		// Pedestals
		level.setBlock(o.offset(CLASSIC_PEDESTAL), Blocks.CHISELED_PACKED_ICE.defaultBlockState(), UPDATE_ALL);
		level.setBlock(o.offset(FIRST_PERSON_PEDESTAL), Blocks.LODESTONE.defaultBlockState(), UPDATE_ALL);

		// Signs on the north wall, facing into the room
		BlockPos wallSigns = o.offset(0, 0, -HALF_D + 1);
		sign(level, wallSigns.offset(0, 3, 0), "ICE PUZZLE", "", "Pick a campaign", "");
		sign(level, wallSigns.offset(CLASSIC_PEDESTAL.getX(), 2, 0), "CLASSIC", "Steer Dana", "", "Right-click");
		sign(level, wallSigns.offset(FIRST_PERSON_PEDESTAL.getX(), 2, 0), "FIRST PERSON", "You + the wand", "", "Right-click");
		sign(level, o.offset(EXIT_SIGN), Direction.NORTH, "EXIT", "", "Right-click", "or press X");

		int nextSlot = old != null ? old.nextSlot() : 0;
		server.overworld().setAttached(HUB, new HubData(level.dimension(), o.immutable(), nextSlot));
		visit(player);
		player.sendSystemMessage(Component.literal("Hub built here. Players can come with /icepuzzle hub."));
	}

	/** Send the player to the hub (leaving any board first). Returns false if there is no hub. */
	public static boolean visit(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		HubData hub = get(server);
		ServerLevel level = hub == null ? null : server.getLevel(hub.dimension());
		if (level == null) {
			return false;
		}
		if (player.getAttached(PlayerData.CURRENT_BOARD) != null) {
			Boards.exit(player);
		}
		if (!isInHub(player)) {
			player.setAttached(PlayerData.HUB_RETURN, new PlayerData.ReturnPoint(
					player.level().dimension(), player.position(), player.getYRot(), player.getXRot()));
		}
		BlockPos p = hub.origin().offset(ARRIVAL);
		player.teleportTo(level, p.getX() + 0.5, p.getY(), p.getZ() + 0.5, Set.of(), 180.0F, 0.0F, true);
		player.resetFallDistance();
		return true;
	}

	/** Leave the hub: back to where the player was before. Returns false if they're not in the hub. */
	public static boolean leave(ServerPlayer player) {
		if (!isInHub(player)) {
			return false;
		}
		MinecraftServer server = player.level().getServer();
		HubData hub = get(server);
		PlayerData.ReturnPoint back = player.removeAttached(PlayerData.HUB_RETURN);
		ServerLevel level = back == null ? null : server.getLevel(back.dimension());
		if (back != null && level != null) {
			player.teleportTo(level, back.pos().x, back.pos().y, back.pos().z, Set.of(), back.yaw(), back.pitch(), true);
		} else {
			// No saved spot (e.g. the hub was built around you): the ground just south of the hub.
			ServerLevel hubLevel = server.getLevel(hub.dimension());
			int x = hub.origin().getX();
			int z = hub.origin().getZ() + HALF_D + 6;
			int y = hubLevel.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
			player.teleportTo(hubLevel, x + 0.5, y, z + 0.5, Set.of(), 0.0F, 0.0F, true);
		}
		player.resetFallDistance();
		return true;
	}

	public static boolean isInHub(ServerPlayer player) {
		return contains(player.level(), player.blockPosition());
	}

	/** Is this position inside the hub room (walls included)? */
	public static boolean contains(ServerLevel level, BlockPos pos) {
		HubData hub = get(level.getServer());
		if (hub == null || level.dimension() != hub.dimension()) {
			return false;
		}
		BlockPos r = pos.subtract(hub.origin());
		return Math.abs(r.getX()) <= HALF_W && Math.abs(r.getZ()) <= HALF_D && r.getY() >= -1 && r.getY() <= HEIGHT;
	}

	/** Where this player's boards go: their own slot beside the hub, high up. Null if there is no hub. */
	public static BlockPos boardAnchor(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		HubData hub = get(server);
		if (hub == null || player.level().dimension() != hub.dimension()) {
			return null;
		}
		Integer slot = player.getAttached(PlayerData.SLOT);
		if (slot == null) {
			slot = hub.nextSlot();
			player.setAttached(PlayerData.SLOT, slot);
			server.overworld().setAttached(HUB, new HubData(hub.dimension(), hub.origin(), slot + 1));
		}
		int col = slot % SLOTS_PER_ROW;
		int row = slot / SLOTS_PER_ROW;
		return new BlockPos(
				hub.origin().getX() + SLOT_OFFSET + col * SLOT_SPACING,
				Boards.SKY_Y,
				hub.origin().getZ() + SLOT_OFFSET + row * SLOT_SPACING);
	}

	// --- Pedestals and the board menu ----------------------------------------

	private static InteractionResult onUseBlock(Player player, Level level, InteractionHand hand, net.minecraft.world.phys.BlockHitResult hit) {
		if (!(level instanceof ServerLevel serverLevel) || !(player instanceof ServerPlayer serverPlayer)) {
			return InteractionResult.PASS;
		}
		HubData hub = get(serverLevel.getServer());
		if (hub == null || serverLevel.dimension() != hub.dimension()) {
			return InteractionResult.PASS;
		}
		BlockPos rel = hit.getBlockPos().subtract(hub.origin());
		BlockPos signRow = new BlockPos(0, 2, -HALF_D + 1);
		Campaign campaign = null;
		if (rel.equals(CLASSIC_PEDESTAL) || rel.equals(signRow.offset(CLASSIC_PEDESTAL.getX(), 0, 0))) {
			campaign = Campaign.CLASSIC;
		} else if (rel.equals(FIRST_PERSON_PEDESTAL) || rel.equals(signRow.offset(FIRST_PERSON_PEDESTAL.getX(), 0, 0))) {
			campaign = Campaign.FIRST_PERSON;
		}
		if (rel.equals(EXIT_SIGN)) {
			if (hand == InteractionHand.MAIN_HAND) {
				leave(serverPlayer);
			}
			return InteractionResult.SUCCESS;
		}
		if (campaign == null) {
			return InteractionResult.PASS;
		}
		if (hand == InteractionHand.MAIN_HAND) {
			openMenu(serverPlayer, campaign);
		}
		return InteractionResult.SUCCESS;
	}

	public static void openMenu(ServerPlayer player, Campaign campaign) {
		int count = Boards.count(campaign);
		int rows = Math.max(1, Math.min(6, (count + 8) / 9));
		SimpleContainer items = new SimpleContainer(rows * 9);
		for (int n = 1; n <= Math.min(count, rows * 9); n++) {
			items.setItem(n - 1, boardItem(player, campaign, n));
		}
		player.openMenu(new SimpleMenuProvider(
				(id, inventory, p) -> new BoardMenu(id, inventory, items, rows, campaign, player),
				Component.literal(campaign.displayName + " boards" + starSummary(player, campaign))));
	}

	private static String starSummary(ServerPlayer player, Campaign campaign) {
		if (!campaign.puppet) {
			return "";
		}
		int stars = 0;
		int total = 0;
		for (int n = 1; n <= Boards.count(campaign); n++) {
			int par = Boards.get(campaign, n).par();
			if (par > 0) {
				total++;
				int best = PlayerData.best(player, campaign, n);
				if (best > 0 && best <= par) {
					stars++;
				}
			}
		}
		return total == 0 ? "" : "   \u2605 " + stars + "/" + total;
	}

	private static ItemStack boardItem(ServerPlayer player, Campaign campaign, int n) {
		Boards.Board board = Boards.get(campaign, n);
		boolean cleared = PlayerData.hasCleared(player, campaign, n);
		boolean unlocked = PlayerData.isUnlocked(player, campaign, n);
		int best = PlayerData.best(player, campaign, n);
		boolean showPar = campaign.puppet && board.par() > 0;
		boolean star = showPar && best > 0 && best <= board.par();

		ItemStack stack = new ItemStack(star ? Items.BLUE_ICE : cleared ? Items.PACKED_ICE : unlocked ? Items.ICE : Items.BARRIER);
		stack.set(DataComponents.CUSTOM_NAME, Component.literal(board.label() + "  " + board.title() + (star ? "  \u2605" : ""))
				.withStyle(unlocked ? ChatFormatting.AQUA : ChatFormatting.GRAY));

		List<Component> lore = new ArrayList<>();
		lore.add(Component.literal("Chapter " + board.chapter() + ": " + Boards.chapterName(campaign, board.chapter()))
				.withStyle(ChatFormatting.DARK_AQUA));
		lore.add(cleared
				? Component.literal("\u2714 Cleared").withStyle(ChatFormatting.GREEN)
				: unlocked
						? Component.literal("Click to play").withStyle(ChatFormatting.YELLOW)
						: Component.literal("Locked: clear the board before it first").withStyle(ChatFormatting.RED));
		if (showPar && unlocked) {
			lore.add(Component.literal("Par " + board.par() + (best > 0 ? "   Best " + best : "")
					+ (star ? "   \u2605" : "")).withStyle(star ? ChatFormatting.GOLD : ChatFormatting.GRAY));
		}
		if (unlocked && !board.hint().isEmpty()) {
			lore.add(Component.literal(board.hint()).withStyle(ChatFormatting.DARK_GRAY));
		}
		stack.set(DataComponents.LORE, new ItemLore(lore));
		if (star) {
			stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
		}
		return stack;
	}

	/** A chest-style menu whose items are buttons. Nothing can be taken out of it. */
	private static final class BoardMenu extends ChestMenu {
		private final Campaign campaign;
		private final ServerPlayer owner;
		private final int menuSlots;

		BoardMenu(int id, Inventory inventory, SimpleContainer items, int rows, Campaign campaign, ServerPlayer owner) {
			super(menuType(rows), id, inventory, items, rows);
			this.campaign = campaign;
			this.owner = owner;
			this.menuSlots = rows * 9;
		}

		private static MenuType<ChestMenu> menuType(int rows) {
			return switch (rows) {
				case 1 -> MenuType.GENERIC_9x1;
				case 2 -> MenuType.GENERIC_9x2;
				case 3 -> MenuType.GENERIC_9x3;
				case 4 -> MenuType.GENERIC_9x4;
				case 5 -> MenuType.GENERIC_9x5;
				default -> MenuType.GENERIC_9x6;
			};
		}

		@Override
		public void clicked(int slot, int button, ContainerInput input, Player player) {
			// Never let items move; treat a click on a board as "play it".
			broadcastFullState();
			if (slot < 0 || slot >= menuSlots || player != owner) {
				return;
			}
			int n = slot + 1;
			if (n > Boards.count(campaign)) {
				return;
			}
			if (!PlayerData.isUnlocked(owner, campaign, n)) {
				owner.level().playSound(null, owner.blockPosition(), SoundEvents.NOTE_BLOCK_BASS.value(), SoundSource.PLAYERS, 1.0F, 0.6F);
				return;
			}
			// Close the menu and build after this click has been handled.
			owner.level().getServer().execute(() -> {
				owner.closeContainer();
				Boards.play(owner, campaign, n);
			});
		}

		@Override
		public ItemStack quickMoveStack(Player player, int index) {
			return ItemStack.EMPTY;
		}

		@Override
		public boolean stillValid(Player player) {
			return true;
		}
	}

	// --- Helpers --------------------------------------------------------------

	private static void sign(ServerLevel level, BlockPos pos, String l1, String l2, String l3, String l4) {
		sign(level, pos, Direction.SOUTH, l1, l2, l3, l4);
	}

	private static void sign(ServerLevel level, BlockPos pos, Direction facing, String l1, String l2, String l3, String l4) {
		BlockState state = Blocks.SPRUCE_WALL_SIGN.defaultBlockState().setValue(WallSignBlock.FACING, facing);
		level.setBlock(pos, state, UPDATE_ALL);
		if (level.getBlockEntity(pos) instanceof SignBlockEntity sign) {
			List<Component> lines = List.of(
					Component.literal(l1).withStyle(ChatFormatting.BOLD),
					Component.literal(l2), Component.literal(l3), Component.literal(l4));
			sign.setText(new SignText(lines, lines, DyeColor.WHITE, true), SignTextSlot.FRONT);
			sign.setWaxed(true);
			sign.setChanged();
			level.sendBlockUpdated(pos, state, state, UPDATE_ALL);
		}
	}

	private static void fill(ServerLevel level, BlockPos a, BlockPos b, BlockState state) {
		for (BlockPos p : BlockPos.betweenClosed(a, b)) {
			level.setBlock(p, state, UPDATE_ALL);
		}
	}
}
