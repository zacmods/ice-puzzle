package dev.icepuzzle.test;

import java.util.ArrayList;
import java.util.List;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import dev.icepuzzle.Boards;
import dev.icepuzzle.Campaign;
import dev.icepuzzle.Hub;
import dev.icepuzzle.PlayerData;
import dev.icepuzzle.Puppets;
import dev.icepuzzle.client.IcePuzzleClient;

/**
 * Plays the mod the way a person does: presses the real keys in a real client
 * and checks what happened on the server. Run with ./gradlew runClientGameTest
 * (CI runs it on every push). Failures are collected so one run shows them all.
 */
@SuppressWarnings("UnstableApiUsage")
public class IcePuzzleClientGameTest implements FabricClientGameTest {
	private final List<String> failures = new ArrayList<>();

	@Override
	public void runTest(ClientGameTestContext ctx) {
		try (TestSingleplayerContext sp = ctx.worldBuilder().create()) {
			sp.getConnection().waitForChunksRender();
			ctx.waitTicks(20);

			// --- Classic board 1 ---
			sp.getServer().runOnServer(server -> Boards.play(player(server), Campaign.CLASSIC, 1));
			ctx.waitTicks(40);
			check(sp.getServer().computeOnServer(s -> Puppets.inSession(player(s))), "Classic board starts puppet mode");
			BlockPos start = sp.getServer().computeOnServer(s -> Puppets.danaCell(player(s)));
			check(start != null, "Dana exists");
			ctx.takeScreenshot("classic-board-1");
			if (start == null) {
				finish();
				return;
			}

			// Left arrow (mod key): turn, then one step left.
			ctx.getInput().holdKeyFor(IcePuzzleClient.LEFT, 14);
			ctx.waitTicks(10);
			BlockPos afterArrow = sp.getServer().computeOnServer(s -> Puppets.danaCell(player(s)));
			check(afterArrow != null && afterArrow.getX() == start.getX() - 1,
					"Left arrow walks Dana one cell left (start " + start + ", now " + afterArrow + ")");

			// R (mod key): board resets, Dana back on the start.
			ctx.getInput().pressKey(IcePuzzleClient.RESET);
			ctx.waitTicks(20);
			BlockPos afterReset = sp.getServer().computeOnServer(s -> Puppets.danaCell(player(s)));
			check(start.equals(afterReset), "R resets the board (Dana at " + afterReset + ", expected " + start + ")");

			// D (vanilla key): one step right.
			ctx.getInput().holdKeyFor(options -> options.keyRight, 3);
			ctx.waitTicks(10);
			BlockPos afterD = sp.getServer().computeOnServer(s -> Puppets.danaCell(player(s)));
			check(afterD != null && afterD.getX() == start.getX() + 1,
					"D walks Dana one cell right (start " + start + ", now " + afterD + ")");

			// N before clearing: stays on board 1.
			ctx.getInput().pressKey(IcePuzzleClient.NEXT);
			ctx.waitTicks(20);
			check(boardNumber(sp) == 1, "N does nothing before the board is cleared (on board " + boardNumber(sp) + ")");

			// N after clearing: board 2.
			sp.getServer().runOnServer(server -> PlayerData.markCleared(player(server), Campaign.CLASSIC, 1));
			ctx.getInput().pressKey(IcePuzzleClient.NEXT);
			ctx.waitTicks(40);
			check(boardNumber(sp) == 2, "N goes to board 2 once board 1 is cleared (on board " + boardNumber(sp) + ")");
			ctx.takeScreenshot("classic-board-2");

			// /icepuzzle next typed by the player (what the chat buttons run), after clearing board 2.
			sp.getServer().runOnServer(server -> PlayerData.markCleared(player(server), Campaign.CLASSIC, 2));
			ctx.runOnClient(mc -> mc.player.connection.sendCommand("icepuzzle next"));
			ctx.waitTicks(40);
			check(boardNumber(sp) == 3, "/icepuzzle next works for players once cleared (on board " + boardNumber(sp) + ")");

			// X (mod key): leave the board.
			ctx.getInput().pressKey(IcePuzzleClient.EXIT);
			ctx.waitTicks(20);
			check(boardNumber(sp) == 0, "X leaves the board (on board " + boardNumber(sp) + ")");
			check(!sp.getServer().computeOnServer(s -> Puppets.inSession(player(s))), "X ends puppet mode");

			// --- A screenshot of every Classic board, for reviewing layouts and camera framing ---
			int classicCount = sp.getServer().computeOnServer(s -> Boards.count(Campaign.CLASSIC));
			for (int n = 1; n <= classicCount; n++) {
				int board = n;
				sp.getServer().runOnServer(server -> Boards.play(player(server), Campaign.CLASSIC, board));
				ctx.waitTicks(30);
				ctx.takeScreenshot("classic-%02d".formatted(board));
			}
			ctx.getInput().pressKey(IcePuzzleClient.EXIT);
			ctx.waitTicks(20);

			// --- Hub ---
			sp.getServer().runOnServer(server -> Hub.build(player(server)));
			ctx.waitTicks(40);
			ctx.takeScreenshot("hub");
			check(sp.getServer().computeOnServer(s -> Hub.isInHub(player(s))), "Building the hub puts you in it");

			// X in the hub: leave it.
			ctx.getInput().pressKey(IcePuzzleClient.EXIT);
			ctx.waitTicks(20);
			check(!sp.getServer().computeOnServer(s -> Hub.isInHub(player(s))), "X leaves the hub");
			ctx.takeScreenshot("after-leaving-hub");
		}
		finish();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static int boardNumber(TestSingleplayerContext sp) {
		return sp.getServer().computeOnServer(s -> {
			PlayerData.CurrentBoard b = player(s).getAttached(PlayerData.CURRENT_BOARD);
			return b == null ? 0 : b.number();
		});
	}

	private void check(boolean ok, String what) {
		System.out.println("[icepuzzle-test] " + (ok ? "PASS " : "FAIL ") + what);
		if (!ok) {
			failures.add(what);
		}
	}

	private void finish() {
		if (!failures.isEmpty()) {
			throw new AssertionError("Ice Puzzle checks failed:\n - " + String.join("\n - ", failures));
		}
	}
}
