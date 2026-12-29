#!/usr/bin/env python3
"""
Board design helper for Classic (Dana's rules).

  python3 tools/design.py classic 5        # one board: solution drawn step by step, plus checks
  python3 tools/design.py classic          # summary table for the whole campaign
  python3 tools/design.py path/to/file.txt # a draft board file anywhere

Checks for each board:
  - shortest solution (par) and how many positions the solver searched (a rough difficulty number)
  - steps, pushes, climbs and casts in that solution
  - whether it can be solved WITHOUT the wand, or WITHOUT pushing (so a board that's
    meant to teach a mechanic really needs it)
"""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import boardsim as bs  # noqa: E402


def analyse(board, puppet=True):
    path, states = bs.solve(board, puppet=puppet)
    if path is None:
        return None
    acts = dict(bs.actions(True, puppet))
    s = bs.Sim(board, board.player, board.ice, board.flames, puppet)
    s.player_gravity()
    frames = [("start", bs.render(board, s.player, s.ice, s.flames, puppet).split("\n"))]
    kinds = {"walk": 0, "push": 0, "climb": 0, "cast": 0}
    for name in path:
        acts[name](s)
        if name.startswith("wand"):
            kinds["cast"] += 1
            label = name.replace("wand", "cast")
        else:
            kinds[s.last] += 1
            label = name.replace("move", s.last)
        frames.append((label, bs.render(board, s.player, s.ice, s.flames, puppet).split("\n")))
    no_wand, _ = bs.solve(board, puppet=puppet, allow_wand=False)
    no_push, _ = bs.solve(board, puppet=puppet, allow_push=False)
    return dict(path=path, states=states, kinds=kinds, frames=frames,
                no_wand=None if no_wand is None else len(no_wand),
                no_push=None if no_push is None else len(no_push))


def summary_line(name, board, a):
    if a is None:
        return f"{name} {board.title!r:30} {board.w}x{board.h}  UNSOLVABLE"
    k = a["kinds"]
    extra = []
    if a["no_wand"] is not None:
        extra.append(f"no-wand:{a['no_wand']}")
    if a["no_push"] is not None:
        extra.append(f"no-push:{a['no_push']}")
    return (f"{name} {board.title!r:30} {board.w}x{board.h}  par {len(a['path']):3}  "
            f"states {a['states']:7}  walk {k['walk']:2} push {k['push']} climb {k['climb']} cast {k['cast']}  "
            + ("  ".join(extra) or "needs wand & push"))


def show_frames(board, frames, width=110):
    w = board.w + 2
    per = max(1, width // w)
    for i in range(0, len(frames), per):
        group = frames[i:i + per]
        print("".join(f"{str(i + j) + '.' + lbl:<{w}}"[:w - 1] + " " for j, (lbl, _) in enumerate(group)))
        for r in range(board.h):
            print("".join(f[r].ljust(w) for _, f in group))
        print()


def main():
    args = sys.argv[1:]
    puppet = "--player" not in args
    files = []
    campaign = next((a for a in args if a in bs.CAMPAIGNS), None)
    nums = [a for a in args if a.isdigit()]
    for a in args:
        if a.endswith(".txt"):
            files.append(Path(a))
    if campaign:
        folder = bs.BOARDS_ROOT / campaign
        files += [folder / f"{int(n):02d}.txt" for n in nums] if nums else sorted(folder.glob("[0-9][0-9].txt"))
    single = len(files) == 1
    for f in files:
        b = bs.Board(f)
        a = analyse(b, puppet)
        print(summary_line(f.stem, b, a))
        if single and a:
            print()
            show_frames(b, a["frames"])


if __name__ == "__main__":
    main()
