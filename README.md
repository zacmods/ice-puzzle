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

- **Classic**: closest to the original game. You watch the board from a fixed camera in front of it and steer **Dana** (an Allay) around the grid. Boards are flat and 2D.
- **First Person**: you're on the board yourself with the Ice Wand. For now it uses the same 10 starter boards as Classic. Later these get replaced with boards built for first person, including 3D ones.

Boards are built high in the sky (y=200) above where you're standing, so they don't damage terrain and the Classic camera has a clear view.

### Controls

All of these can be rebound under **Options → Controls → Ice Puzzle**. The vanilla keys work at the same time, so you can choose which hand moves and which hand casts.

| Action | Keys | Where |
|---|---|---|
| Walk left / right | A / D **or** ← / → | Classic |
| Cast ice | Space **or** Right Shift | Classic (in First Person, right-click with the Ice Wand) |
| Reset the board | R | both |
| Exit the board | X | both |

In Classic, tap the other direction to turn in place. Walking into ice pushes it, and if it can't move Dana climbs onto it. Dana is one block tall, climbs one-block steps, and can fall any distance, like the original. Falling onto a flame restarts the board. Sneaking no longer drops you off the camera; X is the way out.

### Commands

`play`, `board` and `next` need cheats/op for now. A hub to pick boards from is planned.

- `/icepuzzle play classic <n>` / `/icepuzzle play firstperson <n>` builds a board and puts you on it.
- `/icepuzzle board <n>` builds board *n* of the campaign you're in.
- `/icepuzzle next` builds the next board.
- `/icepuzzle reset` rebuilds the current board (same as R).
- `/icepuzzle exit` removes the board and sends you back to where you were before your first board (same as X).
- `/icepuzzle list [classic|firstperson]` lists the boards, with a ✔ on the ones you've cleared.

### Saving

Your current board, the spot to return to, and the boards you've cleared are saved with your player. If you quit in the middle of a board, it's rebuilt from the start when you come back, and X still takes you home.

### Making your own boards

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
Leave at least 2 cells of headroom wherever the player walks, and 3 where they need to step up.

`tools/boardsim.py` is a copy of the engine's rules with a solver. It proves a board can be solved and prints the shortest solution:

```
python3 tools/boardsim.py                    # check every board in both campaigns
python3 tools/boardsim.py classic 7 --moves  # shortest solution for Classic board 7
python3 tools/boardsim.py classic 7 --show   # every step drawn out
python3 tools/boardsim.py --leaps            # First Person: also allow gap jumps, to spot shortcuts
```

Classic boards are checked with Dana's rules and First Person boards with the player's rules.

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

## Tuning

Constants at the top of `IceEngine.java`: `STEP_TICKS` (slide speed), `PUSH_HOLD_TICKS` (how long to walk into ice before it moves), `FLAME_SCAN_RADIUS`.

## Status

Builds against 26.4.1 in CI. The ice rules, first-person play, Classic (puppet) mode and the boards have been played. The new controls, exit and saving haven't been played yet.

Rule choices where the original game's behavior was uncertain: frozen ice can't be pushed, falling ice doesn't catch on walls, and pushed ice stops sliding after it falls.

## Ideas for v2

- Smooth sliding with block display entities, instead of moving one cell at a time
- A hub for picking boards, so players don't need commands
- First Person boards that use 3D
- Fire pots, and other blocks from the original game
