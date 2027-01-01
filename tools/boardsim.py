#!/usr/bin/env python3
"""
Board simulator and solver for Ice Puzzle.

Mirrors IceEngine.java's rules exactly (same update order), plus a model of
what a Minecraft player can do inside a 1-block-thick board:
  walk     left/right one cell (needs 2 free cells: feet and head)
  step     jump up onto a block one cell to the side (needs headroom)
  fall     walking off a ledge; more than MAX_FALL cells counts as a fail
           (fall damage), and landing in a flame is a fail
  wand     toggle ice one cell forward and one down
  push     walk into ice at feet level
  leap     (optional) gap jumps that a real player can also make

Usage:
  python3 tools/boardsim.py                      # check every board in both campaigns
  python3 tools/boardsim.py classic 3 --moves    # one campaign / board
  python3 tools/boardsim.py 3 --show             # solve board 3 and print each step
  python3 tools/boardsim.py --leaps              # also allow gap jumps
  python3 tools/boardsim.py --moves              # list each solution's moves
  python3 tools/boardsim.py --puppet             # force Dana's rules (1 tall, any fall is safe)
  python3 tools/boardsim.py classic --write-par  # store each board's par (shortest solution length)

Classic boards are checked with Dana's rules (--puppet), First Person boards with
the player's rules (--player); either flag overrides that.

Board files (src/main/resources/icepuzzle_boards/<campaign>/NN.txt):
  title: <name>
  hint: <one line>
  # wall   . air   I magic ice   F flame (needs a wall under it)   P player start
"""
import sys
from collections import deque
from pathlib import Path

BOARDS_ROOT = Path(__file__).resolve().parent.parent / "src/main/resources/icepuzzle_boards"
# Each campaign is checked with its own rules: Classic is played as Dana (puppet), First Person in person.
CAMPAIGNS = {"classic": True, "firstperson": False}
BOARD_DIR = BOARDS_ROOT / "classic"
MAX_FALL = 3
MAX_GROUP = 256
DOWN = "D"


class Board:
    def __init__(self, path):
        self.path = path
        self.title, self.hint, self.par = "", "", None
        rows = []
        for line in Path(path).read_text().splitlines():
            if line.startswith("title:"):
                self.title = line[6:].strip()
            elif line.startswith("hint:"):
                self.hint = line[5:].strip()
            elif line.startswith("par:"):
                self.par = int(line[4:].strip())
            elif line.strip():
                rows.append(line.rstrip())
        self.h = len(rows)
        self.w = max(len(r) for r in rows)
        self.walls, self.ice, self.flames = set(), set(), set()
        self.player = None
        for r, row in enumerate(rows):
            y = self.h - 1 - r
            for x, ch in enumerate(row.ljust(self.w)):
                if ch == "#":
                    self.walls.add((x, y))
                elif ch == "I":
                    self.ice.add((x, y))
                elif ch == "F":
                    self.flames.add((x, y))
                elif ch == "P":
                    self.player = (x, y)
                elif ch not in ". ":
                    raise ValueError(f"{path}: unknown char {ch!r}")
        assert self.player, f"{path}: no P"
        for (x, y) in self.flames:
            assert (x, y - 1) in self.walls, f"{path}: flame at {(x, y)} needs a wall under it"


class Sim:
    """One mutable game state. Physics copied from IceEngine.java."""

    def __init__(self, board, player, ice, flames, puppet=False, allow_push=True):
        self.puppet = puppet
        self.allow_push = allow_push
        self.last = ""  # what the last puppet move did: walk / push / climb
        self.b = board
        self.player = player
        self.ice = set(ice)
        self.flames = set(flames)
        self.moving = {}
        self.dirty = set()
        self.failed = False

    # --- cells ---
    def inside(self, c):
        return 0 <= c[0] < self.b.w and 0 <= c[1] < self.b.h

    def is_air(self, c):
        return self.inside(c) and c not in self.b.walls and c not in self.ice and c not in self.flames

    def solid(self, c):
        return (not self.inside(c)) or c in self.b.walls or c in self.ice

    def occupied(self, c):
        px, py = self.player
        return c == (px, py) or (not self.puppet and c == (px, py + 1))

    # --- engine ---
    def frozen(self, start):
        q, seen = deque([start]), {start}
        while q:
            x, y = q.popleft()
            for n in ((x - 1, y), (x + 1, y)):
                if n in self.ice:
                    if n not in self.moving and len(seen) < MAX_GROUP and n not in seen:
                        seen.add(n)
                        q.append(n)
                elif n in self.b.walls or not self.inside(n):
                    return True
        return False

    def mark(self, p):
        x, y = p
        self.dirty.update({(x, y + 1), (x - 1, y), (x + 1, y)})

    def move(self, a, b, motion):
        self.ice.discard(a)
        self.ice.add(b)
        self.moving.pop(a, None)
        self.moving[b] = motion
        self.mark(a)

    def extinguish(self, i, f):
        self.flames.discard(f)
        self.ice.discard(i)
        self.moving.pop(i, None)
        self.mark(i)
        self.mark(f)

    def update(self, pos):
        if pos not in self.ice:
            self.moving.pop(pos, None)
            return None
        motion = self.moving.get(pos)
        x, y = pos
        below = (x, y - 1)
        if below in self.flames:
            self.extinguish(pos, below)
            return None
        if self.is_air(below):
            if motion is not None or not self.frozen(pos):
                if self.occupied(below):
                    self.failed = True  # ice would land on the player
                    return None
                self.move(pos, below, DOWN)
                return below
            return None
        if motion == DOWN:
            self.moving.pop(pos)
            return None
        if motion is None:
            return None
        nxt = (x + motion, y)
        if nxt in self.flames:
            self.extinguish(pos, nxt)
            return None
        if self.is_air(nxt) and not self.occupied(nxt):
            self.move(pos, nxt, motion)
            return nxt
        self.moving.pop(pos)
        return None

    def step(self):
        work = list(self.moving.keys()) + [p for p in self.dirty if p not in self.moving]
        self.dirty.clear()
        work.sort(key=lambda p: (p[1], p[0]))
        arrived = set()
        i = 0
        while i < len(work):
            pos = work[i]
            i += 1
            if pos in arrived:
                continue
            dest = self.update(pos)
            if dest is not None:
                arrived.add(dest)
                above = (pos[0], pos[1] + 1)
                if above not in arrived and above in self.ice:
                    work.append(above)

    def settle(self):
        for _ in range(1000):
            if self.failed:
                return False
            if not self.moving and not self.dirty:
                return self.player_gravity()
            self.step()
        return False

    def settle_start(self):
        """The game lets unsupported starting ice fall as soon as a board is built
        (Boards.build -> IceEngine.notifyChanged), so do the same before anything else."""
        self.dirty |= set(self.ice)
        return self.settle()

    def player_gravity(self):
        x, y = self.player
        fell = 0
        while not self.solid((x, y - 1)):
            if (x, y - 1) in self.flames:
                return False
            y -= 1
            fell += 1
        if fell > MAX_FALL and not self.puppet:
            return False
        self.player = (x, y)
        return True

    # --- player actions (return False if not possible / fatal) ---
    def free(self, c):
        return self.is_air(c)

    def walk(self, d):
        x, y = self.player
        t = (x + d, y)
        if not (self.free(t) and self.free((x + d, y + 1))):
            return False
        self.player = t
        return self.player_gravity()

    def stepup(self, d):
        x, y = self.player
        if not self.free((x, y + 2)):
            return False
        if not self.solid((x + d, y)) or not self.inside((x + d, y)):
            return False
        if not (self.free((x + d, y + 1)) and self.free((x + d, y + 2))):
            return False
        self.player = (x + d, y + 1)
        return True

    def leap(self, d, k, dy):
        """Gap jump: k cells sideways, landing dy cells higher/lower."""
        x, y = self.player
        if not self.free((x, y + 2)):
            return False
        for i in range(1, k):
            for h in (0, 1, 2):
                if not self.free((x + i * d, y + h)):
                    return False
        lx, ly = x + k * d, y + dy
        if not (self.free((lx, ly)) and self.free((lx, ly + 1)) and self.solid((lx, ly - 1))):
            return False
        if dy > 0 and not self.free((lx, ly + 2)):
            return False
        self.player = (lx, ly)
        return True

    def puppet_move(self, d):
        """Puppet mode (Puppets.java): walking into ice pushes it; if it won't move, climb it."""
        x, y = self.player
        t = (x + d, y)
        if t in self.ice and self.allow_push:
            snapshot = (set(self.ice), set(self.flames), dict(self.moving), set(self.dirty))
            if self.push(d):
                self.last = "push"
                return True
            self.ice, self.flames, self.moving, self.dirty = snapshot
            self.failed = False
        if self.free(t):
            self.player = t
            self.last = "walk"
            return self.player_gravity()
        if t in self.flames:
            return False
        if self.solid(t) and self.inside(t) and self.free((x, y + 1)) and self.free((x + d, y + 1)):
            self.player = (x + d, y + 1)
            self.last = "climb"
            return True
        return False

    def wand(self, d):
        x, y = self.player
        t = (x + d, y - 1)
        if t in self.ice:
            if t in self.moving:
                return False
            self.ice.discard(t)
            self.mark(t)
        elif self.is_air(t) and not self.occupied(t):
            self.ice.add(t)
            self.dirty.add(t)
        else:
            return False
        return self.settle()

    def push(self, d):
        x, y = self.player
        t = (x + d, y)
        if t not in self.ice or t in self.moving or self.frozen(t):
            return False
        if self.is_air((t[0], t[1] - 1)):
            return False
        n = (x + 2 * d, y)
        if n in self.flames:
            self.extinguish(t, n)
        elif self.is_air(n) and not self.occupied(n):
            self.moving[t] = d
        else:
            return False
        return self.settle()


def actions(leaps, puppet=False):
    acts = []
    if puppet:
        for d, name in ((-1, "left"), (1, "right")):
            acts.append((f"move {name}", lambda s, d=d: s.puppet_move(d)))
            acts.append((f"wand {name}", lambda s, d=d: s.wand(d)))
        return acts
    for d, name in ((-1, "left"), (1, "right")):
        acts.append((f"walk {name}", lambda s, d=d: s.walk(d)))
        acts.append((f"step up {name}", lambda s, d=d: s.stepup(d)))
        acts.append((f"wand {name}", lambda s, d=d: s.wand(d)))
        acts.append((f"push {name}", lambda s, d=d: s.push(d)))
        if leaps:
            for k in (2, 3, 4):
                for dy in (1, 0, -1, -2, -3):
                    if dy == 1 and k > 3:
                        continue
                    acts.append((f"leap {name} {k}/{dy:+d}", lambda s, d=d, k=k, dy=dy: s.leap(d, k, dy)))
    return acts


def solve(board, leaps=False, limit=400000, puppet=False, allow_wand=True, allow_push=True):
    acts = actions(leaps, puppet)
    if not allow_wand:
        acts = [a for a in acts if not a[0].startswith("wand")]
    if not allow_push:
        acts = [a for a in acts if not a[0].startswith("push")]
    start = Sim(board, board.player, board.ice, board.flames, puppet, allow_push)
    if not start.settle_start():
        raise ValueError("start position is unsupported")
    key0 = (start.player, frozenset(start.ice), frozenset(start.flames))
    prev = {key0: None}
    q = deque([key0])
    while q:
        key = q.popleft()
        player, ice, flames = key
        if not flames:
            path = []
            while prev[key] is not None:
                key, name = prev[key]
                path.append(name)
            return list(reversed(path)), len(prev)
        for name, fn in acts:
            s = Sim(board, player, ice, flames, puppet, allow_push)
            if not fn(s):
                continue
            nk = (s.player, frozenset(s.ice), frozenset(s.flames))
            if nk not in prev:
                prev[nk] = (key, name)
                q.append(nk)
        if len(prev) > limit:
            return None, len(prev)
    return None, len(prev)


def render(board, player, ice, flames, puppet=False):
    out = []
    for y in range(board.h - 1, -1, -1):
        row = ""
        for x in range(board.w):
            c = (x, y)
            row += ("#" if c in board.walls else "I" if c in ice else "F" if c in flames
                    else "P" if c == player else "p" if (not puppet and c == (player[0], player[1] + 1)) else ".")
        out.append(row)
    return "\n".join(out)


def replay(board, path, puppet=False):
    acts = dict(actions(True, puppet))
    s = Sim(board, board.player, board.ice, board.flames, puppet)
    s.settle_start()
    print(render(board, s.player, s.ice, s.flames), "\n")
    for name in path:
        acts[name](s)
        print(f"-- {name}")
        print(render(board, s.player, s.ice, s.flames), "\n")


def write_par(path, par):
    """Store the shortest solution's length as the board's par (shown in the hub, used for stars)."""
    lines = [l for l in Path(path).read_text().splitlines() if not l.startswith("par:")]
    at = max((i for i, l in enumerate(lines) if l.startswith(("title:", "hint:"))), default=-1) + 1
    lines.insert(at, f"par: {par}")
    Path(path).write_text("\n".join(lines) + "\n")


def main():
    args = sys.argv[1:]
    leaps = "--leaps" in args
    show = "--show" in args
    nums = [a for a in args if a.isdigit()]
    campaigns = [a for a in args if a in CAMPAIGNS] or list(CAMPAIGNS)
    for campaign in campaigns:
        puppet = CAMPAIGNS[campaign]
        if "--puppet" in args:
            puppet = True
        if "--player" in args:
            puppet = False
        folder = BOARDS_ROOT / campaign
        files = sorted(folder.glob("[0-9][0-9].txt"))
        if nums:
            files = [folder / f"{int(n):02d}.txt" for n in nums]
        print(f"== {campaign} ({'Dana' if puppet else 'player'} rules)")
        for f in files:
            b = Board(f)
            path, n = solve(b, leaps=False, puppet=puppet)
            line = f"{f.stem} {b.title!r:28} {b.w}x{b.h}  "
            if path is None:
                line += f"UNSOLVABLE ({n} states)"
            else:
                core = sum(1 for p in path if p.startswith(("wand", "push")))
                line += f"solved in {len(path)} moves ({core} wand/push), {n} states"
            if leaps and not puppet:
                lp, _ = solve(b, leaps=True)
                if lp is not None:
                    lcore = sum(1 for p in lp if p.startswith(("wand", "push")))
                    line += f" | with leaps: {len(lp)} moves ({lcore} wand/push)"
            print(line)
            if "--write-par" in args and path is not None:
                write_par(f, len(path))
            if "--moves" in args and path:
                print("    " + ", ".join(path))
            if show and path:
                replay(b, path, puppet)


if __name__ == "__main__":
    main()
