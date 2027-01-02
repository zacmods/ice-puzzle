#!/usr/bin/env python3
"""
Search for hard, compact Classic boards.

Makes random boards with natural-looking terrain (ledges, pits, thin shelves,
curtains, floating blocks), ice and flames, then improves them step by step:
each step changes one thing (a wall, an ice block, a flame, Dana's start) and
is kept if the board is still solvable and harder by the score below. Boards are
analysed with tools/fastsim (build it first: gcc -O3 -o tools/fastsim tools/fastsim.c).

  python3 tools/generate.py OUTDIR [--seeds 20] [--steps 300] [--w 9-13] [--h 7-9] [--flames 1-3] [--par 8-30]

The best boards go to OUTDIR as NN.txt with their measures in the title line,
ready to be judged, edited and named by hand.
"""
import argparse
import os
import random
import subprocess
import sys
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
FASTSIM = str(HERE / "fastsim")
CAP = 250000


# ---------------------------------------------------------------- analysis

def analyse(rows, cap=CAP):
    try:
        out = subprocess.run([FASTSIM, str(cap)], input="\n".join(rows) + "\n",
                             capture_output=True, text=True, timeout=20).stdout
    except subprocess.TimeoutExpired:
        return None
    m = {}
    for part in out.split():
        if "=" in part:
            k, v = part.split("=", 1)
            m[k] = v
    if m.get("solvable") != "1" or m.get("unstable") == "1":
        return None  # unsolvable, or starting ice that would shift when the board loads
    for k in ("par", "states", "walks", "pushes", "climbs", "casts", "setup", "hay"):
        m[k] = int(m[k])
    for k in ("dead", "early", "pressure", "ways"):
        m[k] = float(m[k])
    return m


def score(m, par_lo, par_hi, g=None):
    """Difficulty for these rules. Dana can undo almost anything (casting again removes
    ice), so real dead ends are rare; what makes a board hard is a big space of options
    with only one or two sequences that work, and many real decisions in that sequence."""
    if m is None:
        return -1e9
    import math
    decisions = m["par"] - m["walks"]
    narrow = 1.0 / (1.0 + max(0.0, m["ways"] - 1) ** 0.5)
    haystack = math.log10(max(1, m["hay"]))
    # Weights from playtesting: early traps didn't track how hard boards felt (they're
    # mostly obviously-bad moves); options in reach and setup before progress did.
    s = (1.5 * decisions + 5.0 * haystack + 6.0 * narrow + 1.5 * m["setup"]
         + 1.0 * m["pressure"] + 1.0 * m["dead"])
    # Repetitive bridge-laying (cast, step, cast, step in a line) is work, not thinking.
    steps = m.get("path", "").split(",")
    for i in range(len(steps) - 2):
        if steps[i] == "k" and steps[i + 1] in ("w>", "w<") and steps[i + 2] == "k":
            s -= 2.5
    run = 0
    for st in steps:  # long walks
        run = run + 1 if st.startswith("w") else 0
        if run > 3:
            s -= 0.8
    if g is not None:
        s -= 2.5 * fragments(g)            # floating wall bits look random
        s -= 0.6 * len(g.find("I"))        # prefer few pre-placed blocks
        s -= 0.15 * interior_walls(g)      # prefer clean, open shapes
    if m["par"] < par_lo:
        s -= 3.0 * (par_lo - m["par"])
    if m["par"] > par_hi:
        s -= 2.0 * (m["par"] - par_hi)
    s -= 4.0 * max(0.0, m["walks"] / max(1, m["par"]) - 0.4) * 10  # too much walking
    if m["casts"] == 0 or m["pushes"] + m["climbs"] == 0:
        s -= 5.0  # use more than one kind of move
    return s


# ---------------------------------------------------------------- tidiness

def fragments(g):
    """Wall pieces not connected to the outer frame."""
    seen = set()
    stack = [(x, y) for x in range(g.w) for y in (0, g.h - 1)] + [(x, y) for y in range(g.h) for x in (0, g.w - 1)]
    for c in stack:
        seen.add(c)
    while stack:
        x, y = stack.pop()
        for nx, ny in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
            if 0 <= nx < g.w and 0 <= ny < g.h and (nx, ny) not in seen and g.c[ny][nx] == "#":
                seen.add((nx, ny))
                stack.append((nx, ny))
    loose = [(x, y) for y in range(g.h) for x in range(g.w) if g.c[y][x] == "#" and (x, y) not in seen]
    # count connected pieces among the loose walls
    pieces, done = 0, set()
    for c in loose:
        if c in done:
            continue
        pieces += 1
        stack = [c]
        done.add(c)
        while stack:
            x, y = stack.pop()
            for n in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
                if n in loose and n not in done:
                    done.add(n)
                    stack.append(n)
    return pieces


def interior_walls(g):
    return sum(1 for y in range(1, g.h - 1) for x in range(1, g.w - 1) if g.c[y][x] == "#")


# ---------------------------------------------------------------- boards

class Grid:
    def __init__(self, w, h):
        self.w, self.h = w, h
        self.c = [["." for _ in range(w)] for _ in range(h)]  # c[y][x], y = 0 bottom
        for x in range(w):
            self.c[0][x] = self.c[h - 1][x] = "#"
        for y in range(h):
            self.c[y][0] = self.c[y][w - 1] = "#"

    def copy(self):
        g = Grid.__new__(Grid)
        g.w, g.h = self.w, self.h
        g.c = [row[:] for row in self.c]
        return g

    def rows(self):
        return ["".join(self.c[y]) for y in range(self.h - 1, -1, -1)]

    def get(self, x, y):
        return self.c[y][x]

    def interior(self, x, y):
        return 0 < x < self.w - 1 and 0 < y < self.h - 1

    def surfaces(self):
        """Empty cells with a wall directly below (where flames and Dana can sit)."""
        return [(x, y) for y in range(1, self.h - 1) for x in range(1, self.w - 1)
                if self.c[y][x] == "." and self.c[y - 1][x] == "#"]

    def find(self, ch):
        return [(x, y) for y in range(self.h) for x in range(self.w) if self.c[y][x] == ch]


def random_board(rng, w, h, flames):
    g = Grid(w, h)
    top = h - 3  # leave headroom
    height = rng.randint(1, max(1, top - 2))
    for x in range(1, w - 1):
        r = rng.random()
        if r < 0.25:
            height = max(1, min(top - 1, height + rng.choice([-2, -1, 1, 2])))
        elif r < 0.33:
            height = 1  # pit to the floor
        for y in range(1, height):
            g.c[y][x] = "#"
    for _ in range(rng.randint(0, 2)):  # thin shelves (overhangs)
        y = rng.randint(2, top - 1)
        x0 = rng.randint(1, w - 4)
        for x in range(x0, min(w - 1, x0 + rng.randint(2, 5))):
            if g.c[y - 1][x] == ".":
                g.c[y][x] = "#"
    if rng.random() < 0.3:  # a curtain from the ceiling
        x = rng.randint(3, w - 4)
        for y in range(rng.randint(top - 2, top), h - 1):
            g.c[y][x] = "#"
    for _ in range(rng.randint(0, 1)):  # floating blocks
        x, y = rng.randint(2, w - 3), rng.randint(2, top)
        g.c[y][x] = "#"
    surf = g.surfaces()
    rng.shuffle(surf)
    if len(surf) < flames + 2:
        return None
    for i in range(flames):
        x, y = surf[i]
        g.c[y][x] = "F"
    x, y = surf[flames]
    g.c[y][x] = "P"
    for _ in range(rng.randint(0, 3)):
        add_ice(rng, g)
    return g


def add_ice(rng, g):
    empty = [(x, y) for y in range(1, g.h - 1) for x in range(1, g.w - 1) if g.c[y][x] == "."]
    if not empty:
        return
    # prefer resting or hanging spots
    good = [(x, y) for (x, y) in empty if g.c[y - 1][x] in "#I" or g.c[y][x - 1] == "#" or g.c[y][x + 1] == "#"]
    x, y = rng.choice(good or empty)
    g.c[y][x] = "I"


def mutate(rng, g):
    g = g.copy()
    r = rng.random()
    if r < 0.40:  # toggle an interior wall
        x, y = rng.randint(1, g.w - 2), rng.randint(1, g.h - 2)
        if g.c[y][x] == "#":
            g.c[y][x] = "."
        elif g.c[y][x] == ".":
            g.c[y][x] = "#"
    elif r < 0.60:  # move / add / remove ice
        ice = g.find("I")
        k = rng.random()
        if ice and k < 0.4:
            x, y = rng.choice(ice)
            g.c[y][x] = "."
            add_ice(rng, g)
        elif ice and k < 0.6:
            x, y = rng.choice(ice)
            g.c[y][x] = "."
        else:
            add_ice(rng, g)
    elif r < 0.80:  # move a flame
        fl = g.find("F")
        surf = g.surfaces()
        if fl and surf:
            x, y = rng.choice(fl)
            g.c[y][x] = "."
            nx, ny = rng.choice(surf)
            g.c[ny][nx] = "F"
    else:  # move Dana
        p = g.find("P")
        surf = g.surfaces()
        if p and surf:
            x, y = p[0]
            g.c[y][x] = "."
            nx, ny = rng.choice(surf)
            g.c[ny][nx] = "P"
    return g if valid(g) else None


def valid(g):
    if len(g.find("P")) != 1 or not g.find("F"):
        return False
    for x, y in g.find("F"):
        if g.c[y - 1][x] != "#":
            return False
    # no ice or flame sealed off completely, no fully enclosed air pockets checks kept simple
    return True


# ---------------------------------------------------------------- search

def grid_from_rows(rows):
    g = Grid.__new__(Grid)
    g.h, g.w = len(rows), max(len(r) for r in rows)
    g.c = [list(rows[g.h - 1 - y].ljust(g.w, "#")) for y in range(g.h)]
    return g


def search(args):
    seed, steps, wr, hr, fr, par_lo, par_hi, start_rows = args
    rng = random.Random(seed)
    best, best_m, best_s = None, None, -1e9
    if start_rows:  # improve an existing board: accept it even if currently broken
        best = grid_from_rows(start_rows)
        best_m = analyse(best.rows())
        best_s = score(best_m, par_lo, par_hi, best) if best_m else -1e8
    for _ in range(0 if start_rows else 200):  # find a solvable start
        g = random_board(rng, rng.randint(*wr), rng.randint(*hr), rng.randint(*fr))
        if g is None:
            continue
        m = analyse(g.rows())
        if m:
            best, best_m, best_s = g, m, score(m, par_lo, par_hi, g)
            break
    if best is None:
        return None
    if best_m is None:  # starting from a broken board: take the first working neighbour
        for _ in range(2000):
            cand = mutate(rng, best)
            m = analyse(cand.rows()) if cand else None
            if m:
                best, best_m, best_s = cand, m, score(m, par_lo, par_hi, cand)
                break
        if best_m is None:
            return None
    cur, cur_s = best, best_s
    for step in range(steps):
        cand = mutate(rng, cur)
        if cand is None:
            continue
        m = analyse(cand.rows())
        s = score(m, par_lo, par_hi, cand)
        temp = max(0.05, 2.0 * (1 - step / steps))
        if s > cur_s or (s > -1e8 and rng.random() < pow(2.718, (s - cur_s) / temp) * 0.3):
            cur, cur_s = cand, s
            if s > best_s:
                best, best_m, best_s = cand, m, s
    return best_s, best.rows(), best_m, seed


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--seeds", type=int, default=16)
    ap.add_argument("--start", type=int, default=1)
    ap.add_argument("--steps", type=int, default=300)
    ap.add_argument("--w", default="9-13")
    ap.add_argument("--h", default="7-9")
    ap.add_argument("--flames", default="1-3")
    ap.add_argument("--par", default="8-30")
    ap.add_argument("--jobs", type=int, default=os.cpu_count() or 2)
    ap.add_argument("--from", dest="start_from", help="start every search from this board file")
    a = ap.parse_args()
    rng_ = lambda s: tuple(int(v) for v in s.split("-"))
    par_lo, par_hi = rng_(a.par)
    start_rows = None
    if a.start_from:
        start_rows = [l for l in Path(a.start_from).read_text().splitlines()
                      if l.strip() and not l.startswith(("title:", "hint:", "par:"))]
    jobs = [(a.start + i, a.steps, rng_(a.w), rng_(a.h), rng_(a.flames), par_lo, par_hi, start_rows) for i in range(a.seeds)]
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    results = []
    with ProcessPoolExecutor(a.jobs) as ex:
        for r in ex.map(search, jobs):
            if r:
                results.append(r)
                s, rows, m, seed = r
                (out / f"seed-{seed}.txt").write_text(  # saved as soon as it's found
                    f"title: gen seed {seed} score {s:.1f}\n" + "\n".join(rows) + "\n")
                print(f"seed {seed:4}: score {s:5.1f} par {m['par']:3} hay {m['hay']:7} states {m['states']:7} dead {m['dead']:.2f} "
                      f"early {m['early']:.2f} pressure {m['pressure']:.1f} ways {m['ways']:.0f} walks {m['walks']} "
                      f"casts {m['casts']} pushes {m['pushes']} climbs {m['climbs']} setup {m['setup']}", flush=True)
    results.sort(key=lambda r: -r[0])
    for i, (s, rows, m, seed) in enumerate(results, 1):
        (out / f"{i:02d}.txt").write_text(
            f"title: gen seed {seed} score {s:.1f}\n"
            f"hint: par {m['par']} hay {m['hay']} pressure {m['pressure']:.1f} early {m['early']:.2f} ways {m['ways']:.0f} "
            f"walks {m['walks']} casts {m['casts']} pushes {m['pushes']} climbs {m['climbs']} setup {m['setup']}\n"
            + "\n".join(rows) + "\n")


if __name__ == "__main__":
    main()
