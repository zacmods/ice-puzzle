#!/usr/bin/env python3
"""
Difficulty measures for Classic boards (Dana's rules).

Explores every position Dana can reach, works out which ones can still be
solved, and reports numbers that track how hard a board feels, not how long it is:

  par        fewest moves (steps, pushes, climbs, casts)
  states     positions reachable from the start
  dead       share of reachable positions that can no longer be solved (traps)
  early      share of positions within 4 moves of the start that are already traps
  pressure   along the best solution: how many of the moves on offer at each
             point lead into a trap, added up (more = more ways to go wrong)
  ways       how many different shortest solutions there are (fewer = narrower)
  walk%      share of the solution that's plain walking (lower = more decisions)
  setup      casts and pushes needed before the first flame goes out
  score      rough overall difficulty (see score())

  python3 tools/difficulty.py classic            # every Classic board
  python3 tools/difficulty.py classic 7 12       # some boards
  python3 tools/difficulty.py draft.txt          # a draft file
"""
import sys
from collections import deque
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import boardsim as bs  # noqa: E402

PUPPET_ACTIONS = bs.actions(False, True)


def explore(board, cap=60000):
    """Every reachable position: depth, and moves out as (action, kind, next position)."""
    start = bs.Sim(board, board.player, board.ice, board.flames, True)
    if not start.player_gravity():
        return None
    s0 = (start.player, frozenset(start.ice), frozenset(start.flames))
    depth = {s0: 0}
    edges = {}
    q = deque([s0])
    while q:
        st = q.popleft()
        player, ice, flames = st
        out = []
        if flames:  # finished positions have no moves out
            for name, fn in PUPPET_ACTIONS:
                sim = bs.Sim(board, player, ice, flames, True)
                if not fn(sim):
                    continue
                kind = "cast" if name.startswith("wand") else sim.last
                nxt = (sim.player, frozenset(sim.ice), frozenset(sim.flames))
                if nxt == st:
                    continue
                out.append((name, kind, nxt))
                if nxt not in depth:
                    if len(depth) >= cap:
                        return None  # too big to analyse
                    depth[nxt] = depth[st] + 1
                    q.append(nxt)
        edges[st] = out
    return s0, depth, edges


def analyse(board, cap=60000):
    ex = explore(board, cap)
    if ex is None:
        return None
    s0, depth, edges = ex
    # Which positions can still reach a finished one (no flames)?
    back = {}
    for st, out in edges.items():
        for _, _, nxt in out:
            back.setdefault(nxt, []).append(st)
    goals = [st for st in depth if not st[2]]
    if not goals:
        return {"solvable": False, "states": len(depth)}
    alive = set(goals)
    q = deque(goals)
    while q:
        st = q.popleft()
        for prev in back.get(st, ()):
            if prev not in alive:
                alive.add(prev)
                q.append(prev)
    if s0 not in alive:
        return {"solvable": False, "states": len(depth)}

    # Distance to finish (for shortest solutions), from the goal side.
    to_goal = {g: 0 for g in goals}
    q = deque(goals)
    while q:
        st = q.popleft()
        for prev in back.get(st, ()):
            if prev not in to_goal:
                to_goal[prev] = to_goal[st] + 1
                q.append(prev)
    par = to_goal[s0]

    # Count shortest solutions (capped) and walk one of them.
    ways_memo = {}

    def ways(st):
        if not st[2]:
            return 1
        if st in ways_memo:
            return ways_memo[st]
        total = 0
        seen_next = set()
        for _, _, nxt in edges[st]:
            if nxt in seen_next:
                continue
            seen_next.add(nxt)
            if to_goal.get(nxt, 10 ** 9) == to_goal[st] - 1:
                total += ways(nxt)
                if total > 10 ** 6:
                    break
        ways_memo[st] = total
        return total

    sys.setrecursionlimit(10000)
    n_ways = ways(s0)

    path, st = [], s0
    pressure = 0.0
    setup = 0
    first_flame_seen = False
    flames0 = len(s0[2])
    while st[2]:
        out = edges[st]
        if out:
            dead_moves = sum(1 for _, _, nxt in out if nxt not in alive)
            pressure += dead_moves / len(out)
        name, kind, nxt = next((a, k, n) for a, k, n in out if to_goal.get(n, 10 ** 9) == to_goal[st] - 1)
        if not first_flame_seen and kind in ("cast", "push"):
            setup += 1
        if len(nxt[2]) < flames0:
            first_flame_seen = True
        path.append((name, kind))
        st = nxt

    reachable = len(depth)
    dead = reachable - len([s for s in depth if s in alive])
    early_states = [s for s, d in depth.items() if d <= 4]
    early_dead = sum(1 for s in early_states if s not in alive)
    walks = sum(1 for _, k in path if k == "walk")
    m = {
        "solvable": True,
        "par": par,
        "states": reachable,
        "dead": dead / reachable,
        "early": early_dead / max(1, len(early_states)),
        "pressure": pressure,
        "ways": n_ways,
        "walk": walks / max(1, par),
        "setup": setup,
        "path": path,
    }
    m["score"] = score(m)
    return m


def score(m):
    """A rough single difficulty number. Rewards traps along the way, narrow solutions,
    setup before progress and real decisions; doesn't reward plain length."""
    decisions = m["par"] * (1 - m["walk"])
    narrow = 1.0 / (1 + (m["ways"] - 1) ** 0.5) if m["ways"] >= 1 else 0
    return round(
        3.0 * m["pressure"]
        + 1.5 * decisions
        + 6.0 * m["early"]
        + 1.0 * m["setup"]
        + 4.0 * narrow
        + 2.0 * m["dead"], 1)


def line(name, board, m):
    if m is None:
        return f"{name} {board.title!r:24} too big to analyse"
    if not m["solvable"]:
        return f"{name} {board.title!r:24} UNSOLVABLE ({m['states']} states)"
    return (f"{name} {board.title!r:24} par {m['par']:3} states {m['states']:6} dead {m['dead']:4.0%} "
            f"early {m['early']:4.0%} pressure {m['pressure']:5.1f} ways {m['ways']:6} "
            f"walk {m['walk']:4.0%} setup {m['setup']:2}  score {m['score']:5.1f}")


def main():
    args = sys.argv[1:]
    files = [Path(a) for a in args if a.endswith(".txt")]
    campaign = next((a for a in args if a in bs.CAMPAIGNS), None)
    nums = [a for a in args if a.isdigit()]
    if campaign:
        folder = bs.BOARDS_ROOT / campaign
        files += [folder / f"{int(n):02d}.txt" for n in nums] if nums else sorted(folder.glob("[0-9][0-9].txt"))
    for f in files:
        b = bs.Board(f)
        print(line(f.stem, b, analyse(b)), flush=True)


if __name__ == "__main__":
    main()
