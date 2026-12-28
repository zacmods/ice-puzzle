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

## How to play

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

## Boards

The mod ships with 10 puzzle boards, in order of difficulty:

| # | Board | Teaches |
|---|---|---|
| 1 | First Light | pushing ice |
| 2 | Down the Well | pushed ice falls; climbing over ice |
| 3 | Thaw | frozen ice can't be pushed |
| 4 | Snuff | dropping ice straight onto a flame |
| 5 | Bridge Builder | building ice bridges |
| 6 | Let It Drop | cutting a bridge so it falls |
| 7 | Stairway | using ice as a step |
| 8 | Pillar of Fire | cutting a bridge in the right place |
| 9 | Point of No Return | planning before you drop |
| 10 | Last Ember | everything at once |

Commands (`board` and `next` need cheats/op):

- `/icepuzzle board <n>` builds board *n* around you, with you standing on its start.
- `/icepuzzle next` builds the next board in the same spot.
- `/icepuzzle reset` rebuilds your current board.
- `/icepuzzle list` lists the boards.
- `/icepuzzle mode puppet` / `/icepuzzle mode player` switches how you play (see below) and rebuilds your current board.

### Two ways to play

**Player mode** (default): you are on the board yourself. You walk, push ice by walking into it, and cast with the Ice Wand.

**Puppet mode**: the board is built high in the sky, and you watch it from a fixed camera in front while steering **Dana** (an Allay) around the grid:

| Key | Action |
|---|---|
| A / D | Walk left / right. Tap the other way to turn in place. |
| (walk into ice) | Push it. If it can't move, Dana climbs onto it. |
| Space | Cast: make or remove ice diagonally below and in front of Dana |
| Sneak | Leave puppet mode (you go back to where you started) |

Dana is one block tall, climbs one-block steps, and can fall any distance, like the original game. Falling onto a flame restarts the board.
Every board can be solved in both modes (`python3 tools/boardsim.py --puppet`).

Boards are built along the X axis (east is right). Build them in open space: the board replaces whatever is there.
Building gives you Night Vision, because the boards are dark inside. Play in Adventure mode so you can't break the walls.

### Making your own boards

Boards are text files in `src/main/resources/icepuzzle_boards/` named `01.txt`, `02.txt` and so on:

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
python3 tools/boardsim.py              # check every board
python3 tools/boardsim.py 7 --moves    # shortest solution for board 7
python3 tools/boardsim.py 7 --show     # every step drawn out
python3 tools/boardsim.py --leaps      # also allow gap jumps, to spot shortcuts
python3 tools/boardsim.py --puppet     # puppet-mode rules (Dana)
```

The solver's player can walk, step up one block, fall at most 3 blocks (more would cause fall damage), use the wand, and push.
With `--leaps` it can also jump gaps, which real players can do.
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

It compiles against 26.4.1 in CI, but it hasn't been play-tested yet. Two things to check first:
- **Walk-to-push** relies on the server seeing `player.horizontalCollision`. If walking into ice doesn't push it, punching still will.
- **Rule choices** where the original game's behavior was uncertain: frozen ice can't be pushed, falling ice doesn't catch on walls, and pushed ice stops sliding after it falls.

## Ideas for v2

- Smooth sliding with block display entities, instead of moving one cell at a time
- A level-controller block: bounds, reset button, flame counter, and "next level" teleport
- Fire pots, and other blocks from the original game
