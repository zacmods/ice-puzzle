# Ice Puzzle (Fabric, Minecraft 26.4.1)

Grid-based sliding-ice puzzle mechanics, in the style of classic "put out every flame" puzzle games.
Vanilla ice is not touched. Everything runs on a new block, **Magic Ice**.

## Build

Requires JDK 25.

```
./gradlew build
```

The jar goes to `build/libs/`. To test in a dev client, run `./gradlew runClient`.
Versions are in `gradle.properties` (Minecraft 26.4.1, Fabric API 0.170.1+26.4.1, Loader 0.20.1, Loom 1.20-SNAPSHOT).
If you're on a different 26.x, update those four values from https://fabricmc.net/develop.

GitHub Actions builds every push (`.github/workflows/build.yml`) and attaches the jar to the run as the `icepuzzle-jar` artifact.

## How to play (First Person)

| Action | How |
|---|---|
| Make or remove ice | Right-click with the **Ice Wand**. It toggles the cell one forward and one down from your feet (diagonally in front of you, toward the floor). |
| Push ice | Walk into it for about 0.2 s, or punch it. Punching never breaks Magic Ice. |
| Win | Put out every flame. Ice that touches a flame (sliding into it or falling onto it) removes both. |

## Physics rules (IceEngine.java)

Each step (every 2 ticks), moving ice is updated bottom-up in a fixed order, so the same moves always give the same result.

1. **Flame directly below:** the ice and the flame both vanish.
2. **Gravity:** ice with air below falls one cell, unless it is resting and *frozen*.
3. **Landing:** falling ice stops when it lands, and it does not keep sliding.
4. **Sliding:** pushed ice moves one cell per step until something stops it. A flame ahead removes both.
5. **Frozen:** ice that touches a full block from the side, or touches other frozen ice, does not fall and cannot be pushed.
   This lets you build hanging ledges and bridges. Falling ice does not catch on walls in mid-air.
6. Ice won't move into a cell where a player or mob is standing.

## Campaigns

There are two campaigns, each with its own boards:

- **Classic**: closest to the original game. You watch the board from a fixed camera in front of it and steer **Dana** (an Allay) around the grid. Boards are flat and 2D. 27 boards in three chapters of 9: **First Frost** (the basics), **Cold Logic**, and **One-Way Doors**.
- **First Person**: you're on the board yourself with the Ice Wand. For now it uses the same 10 starter boards as Classic. Later these get replaced with boards built for first person, including 3D ones.

Boards are built high in the sky (y=200), so they don't damage terrain and the Classic camera has a clear view. If there's a hub, each player's boards go in their own slot beside it.

### The hub

The hub is a small ice room where players pick boards, so nobody needs commands to play.

- An op builds it once by standing where it should go and running `/icepuzzle hub build`. Running it again moves it.
- Anyone can go there with `/icepuzzle hub`. Players without a board are reminded of this when they join.
- Right-click the **Classic** pedestal (chiseled packed ice) or the **First Person** pedestal (lodestone), or the sign above either one, to open that campaign's board list.
- Board 1 is always open, and clearing a board opens the next one. Locked boards show as barriers.
- Each row of the Classic menu is one chapter, and boards are labelled like `2-5` (chapter 2, board 5).
- Every Classic board has a **par**: the fewest moves it can be done in. Steps, pushes, climbs and casts each count as one move; turning is free. Clear a board in par or fewer and you earn a **★**. The action bar counts your moves as you play, and the menu shows your best and your stars.
- When you clear a board, press **N** for the next one or **X** to go back to the hub, or click **[Next board] [Play again] [Leave]** in chat.
- To leave the hub, right-click the **EXIT** sign by the windows or press **X**. You go back to where you were before you came.
- Hub and board blocks can only be broken in Creative.

### Controls

All of these can be rebound under **Options → Controls → Ice Puzzle**. The vanilla keys work at the same time, so you can choose which hand moves and which hand casts.

| Action | Keys | Where |
|---|---|---|
| Walk left / right | A / D **or** ← / → | Classic |
| Cast ice | Space **or** Right Shift | Classic (in First Person, right-click with the Ice Wand) |
| Reset the board | R | both |
| Leave the board (back to the hub), or leave the hub | X | both |
| Next board, once this one's cleared | N | both |

In Classic, tap the other direction to turn in place. Walking into ice pushes it, and if it can't move Dana climbs onto it. Dana is one block tall, climbs one-block steps, and can fall any distance, like the original. Falling onto a flame restarts the board. Sneaking no longer drops you off the camera; X is the way out.

### Commands

Players only need `/icepuzzle hub`. Commands marked (op) are for testing and building.

- `/icepuzzle hub` takes you to the hub.
- `/icepuzzle hub build` (op) builds or moves the hub.
- `/icepuzzle play classic <n>` / `/icepuzzle play firstperson <n>` (op) builds any board, locked or not.
- `/icepuzzle board <n>` (op) builds board *n* of the campaign you're in.
- `/icepuzzle next` goes to the next board once this one is cleared (same as N).
- `/icepuzzle reset` rebuilds the current board (same as R).
- `/icepuzzle exit` takes you off the board, back to where you started it (usually the hub), or out of the hub (same as X).
- `/icepuzzle list [classic|firstperson]` lists the boards, with a ✔ on the ones you've cleared.

### Saving

Your current board, the spot to return to, your board slot, and the boards you've cleared are saved with your player. The hub's location is saved with the world. If you quit in the middle of a board, it's rebuilt from the start when you come back, and X still takes you home.

### Making your own boards

Each campaign folder has a `chapters.txt` naming its chapters (`1: First Frost`). Every 9 boards make a chapter.

Boards are text files in `src/main/resources/icepuzzle_boards/<campaign>/` (`classic` or `firstperson`), named `01.txt`, `02.txt` and so on:

```
title: First Light
hint: Walk into the ice to push it.
############
#..........#
#.P.I....F.#
############
```

`#` wall, `.` air, `I` Magic Ice, `F` flame (needs a wall under it), `P` where the player starts.
An optional `par: N` line sets the board's par. `python3 tools/boardsim.py classic --write-par` fills it in from the solver.
Leave at least 2 cells of headroom wherever the player walks, and 3 where they need to step up.

`tools/boardsim.py` is a copy of the engine's rules with a solver. It proves a board can be solved and prints the shortest solution:

```
python3 tools/boardsim.py                    # check every board in both campaigns
python3 tools/boardsim.py classic 7 --moves  # shortest solution for Classic board 7
python3 tools/boardsim.py classic 7 --show   # every step drawn out
python3 tools/boardsim.py --leaps            # First Person: also allow gap jumps, to spot shortcuts
```

Classic boards are checked with Dana's rules and First Person boards with the player's rules.

`tools/design.py` is for designing Classic boards. It draws the shortest solution step by step, counts its walks, pushes, climbs and casts, and checks whether the board could be solved **without** the wand or without pushing. That way a board meant to teach a mechanic really needs it.

#### Difficulty and the board generator

Under Dana's rules the wand is unlimited and casting again removes ice, so most mistakes can be undone. A long par mostly measures walking. These tools measure what actually makes a board hard instead:

- `tools/fastsim.c` is a fast C copy of Dana's rules that explores every reachable position. Build it with `gcc -O3 -o tools/fastsim tools/fastsim.c`, and run `python3 tools/check_fastsim.py` after any rule change to confirm it still agrees with the Python solver.
- `tools/fastsim < board.txt` reports **traps** (share of positions that can no longer be solved), **early traps** (within 4 moves of the start), **pressure** (how many moves along the solution lead into a trap), **ways** (how many different shortest solutions; fewer means narrower), the walking share, and the setup before the first flame goes out. `tools/difficulty.py` does the same in Python, slowly.
- `tools/generate.py OUTDIR` searches for hard, compact boards. It makes random boards with ledges, pits, thin shelves and curtains, then changes them one step at a time, keeping changes that stay solvable and score as harder. The score rewards narrow solutions, real decisions and traps; it penalizes repetitive bridge-laying, long walks, floating wall bits and extra blocks. Results still need a person to judge them, name them and tidy them up.

`tools/board_sheet.py` draws a review sheet (PNG) of each chapter's boards, with titles, pars and hints. It needs Pillow (`pip install pillow`).

```
python3 tools/design.py classic 22     # one board, solution drawn out
python3 tools/design.py classic        # summary of every board
python3 tools/design.py draft.txt      # a draft file anywhere
```

With the player's rules, the solver can walk, step up one block, fall at most 3 blocks (more would cause fall damage), use the wand, and push.
With `--leaps` it can also jump gaps, which real players can do. The solver is 2D, so 3D First Person boards will need it extended.
If you change the rules in `IceEngine.java`, change them in `boardsim.py` too.

## Building a level by hand

- Build each level as a vertical 2D slice that is one block thick.
- Put **barriers or glass** in front and behind (the `icepuzzle:non_sticky` tag). If you use stone, every ice block will freeze to the back wall.
- For flames, use **soul fire on soul sand or soul soil**: it never burns out and never spreads. Normal fire also works (`icepuzzle:flames` tag).
- Put players in Adventure mode so they can't break the level.
- Save the level as a structure, or keep a clean copy to `/clone` back, so players can reset it.
- When a flame goes out, the action bar counts the flames left within 16 blocks.

## Automated tests

`src/gametest/` holds a client game test that plays the mod like a person: it starts a real singleplayer world, presses the real keys (arrows, D, R, N, X), types `/icepuzzle next`, builds the hub, and checks what happened on the server.

- `./gradlew runClientGameTest` runs it from the dev build.
- `./gradlew runProductionClientGameTest` runs it against the built jar, the way a launcher loads the mod.

CI runs both on every push. Screenshots from the test (board camera, hub) are pushed to the `ci-screenshots` branch.

## Tuning

Constants at the top of `IceEngine.java`: `STEP_TICKS` (slide speed), `PUSH_HOLD_TICKS` (how long to walk into ice before it moves), `FLAME_SCAN_RADIUS`.

## Status

Builds against 26.4.1 in CI, and the automated client test passes against both the dev build and the built jar. The ice rules, first-person play, Classic mode, the boards and the hub have been played. The mod's own keys (arrows, Right Shift, R, N, X) pass the automated test but didn't respond in one player's CurseForge install, which is still being looked into. The chat buttons and commands work as a fallback.

Rule choices where the original game's behavior was uncertain: frozen ice can't be pushed, falling ice doesn't catch on walls, and pushed ice stops sliding after it falls.

## Ideas for v2

- Smooth sliding with block display entities, instead of moving one cell at a time
- First Person boards that use 3D
- Fire pots, and other blocks from the original game
