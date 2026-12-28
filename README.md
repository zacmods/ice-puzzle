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

## Building a level

- Build each level as a vertical 2D slice that is one block thick.
- Put **barriers or glass** in front and behind (the `icepuzzle:non_sticky` tag). If you use stone, every ice block will freeze to the back wall.
- For flames, use **soul fire on soul sand or soul soil**: it never burns out and never spreads. Normal fire also works (`icepuzzle:flames` tag).
- Put players in Adventure mode so they can't break the level.
- Save the level as a structure, or keep a clean copy to `/clone` back, so players can reset it.
- When a flame goes out, the action bar counts the flames left within 16 blocks.

## Tuning

Constants at the top of `IceEngine.java`: `STEP_TICKS` (slide speed), `PUSH_HOLD_TICKS` (how long to walk into ice before it moves), `FLAME_SCAN_RADIUS`.

## If it doesn't compile

The registration, events and `Item.use` match Fabric's own 26.4 reference code. The calls below were written from older Mojang mappings and are the likeliest to have been renamed:

- `BlockSoundSets.GLASS` (ModContent): use any `BlockSoundSets` constant
- `SoundEvents.GLASS_PLACE / GLASS_HIT / GLASS_STEP / STONE_HIT / FIRE_EXTINGUISH / PLAYER_LEVELUP`: if any is now a `Holder`, add `.value()`
- `level.levelEvent(2001, ...)`, `level.sendParticles(...)`, `new AABB(pos)`, `state.isCollisionShapeFullBlock(...)`
- `player.horizontalCollision` (walk-to-push): if walking into ice doesn't push it, punching still will

## Ideas for v2

- Smooth sliding with block display entities, instead of moving one cell at a time
- Puppet-camera mode with true grid movement for "Dana", using the player-input predicate
- A level-controller block: bounds, reset button, flame counter, and "next level" teleport
- Fire pots, and other blocks from the original game
