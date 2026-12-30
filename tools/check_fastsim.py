#!/usr/bin/env python3
"""Check that tools/fastsim (C) and tools/boardsim.py (Python) agree on every Classic board's par.
Run after changing the rules in either. Boards too big for fastsim's cap are skipped."""
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import boardsim as bs  # noqa: E402

FAST = str(Path(__file__).resolve().parent / "fastsim")
bad = 0
for f in sorted((bs.BOARDS_ROOT / "classic").glob("[0-9][0-9].txt")):
    out = subprocess.run([FAST, "400000"], stdin=open(f), capture_output=True, text=True).stdout
    if "error=" in out:
        print(f"{f.stem}: skipped ({out.split('error=')[1].split()[0]})")
        continue
    fast_par = int(out.split("par=")[1].split()[0])
    path, _ = bs.solve(bs.Board(f), puppet=True)
    ok = path is not None and len(path) == fast_par
    bad += not ok
    print(f"{f.stem}: python {len(path) if path else None}  fastsim {fast_par}  {'ok' if ok else 'MISMATCH'}")
sys.exit(1 if bad else 0)
