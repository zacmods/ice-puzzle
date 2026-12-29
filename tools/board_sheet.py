#!/usr/bin/env python3
"""
Draw review sheets: one PNG per chapter, each board drawn from its text file
with its number, title, par and hint. Needs Pillow (pip install pillow).

  python3 tools/board_sheet.py                 # Classic, all chapters, into ./sheets/
  python3 tools/board_sheet.py classic out/    # campaign and output folder
"""
import sys
import textwrap
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, str(Path(__file__).resolve().parent))
import boardsim as bs  # noqa: E402

CELL = 22
PER_CHAPTER = 9
COLORS = {"wall": (92, 92, 100), "air": (22, 24, 34), "ice": (130, 210, 245), "flame": (255, 140, 40), "dana": (170, 120, 255)}


def font(size, bold=False):
    name = "DejaVuSans-Bold.ttf" if bold else "DejaVuSans.ttf"
    try:
        return ImageFont.truetype(f"/usr/share/fonts/truetype/dejavu/{name}", size)
    except OSError:
        return ImageFont.load_default()


def draw_board(b):
    img = Image.new("RGB", (b.w * CELL, b.h * CELL), COLORS["air"])
    d = ImageDraw.Draw(img)
    for y in range(b.h):
        for x in range(b.w):
            c = (x, y)
            X, Y = x * CELL, (b.h - 1 - y) * CELL
            if c in b.walls:
                d.rectangle([X, Y, X + CELL - 1, Y + CELL - 1], fill=COLORS["wall"], outline=(70, 70, 78))
            elif c in b.ice:
                d.rectangle([X + 1, Y + 1, X + CELL - 2, Y + CELL - 2], fill=COLORS["ice"], outline=(70, 150, 200))
                d.line([X + 5, Y + 5, X + 10, Y + 5], fill=(235, 250, 255), width=2)
            elif c in b.flames:
                d.polygon([(X + CELL // 2, Y + 2), (X + CELL - 4, Y + CELL - 3), (X + 3, Y + CELL - 3)], fill=COLORS["flame"])
                d.polygon([(X + CELL // 2, Y + 9), (X + CELL - 8, Y + CELL - 4), (X + 7, Y + CELL - 4)], fill=(255, 220, 90))
            elif c == b.player:
                d.ellipse([X + 4, Y + 4, X + CELL - 5, Y + CELL - 3], fill=COLORS["dana"])
    return img


def chapter_names(folder):
    names = {}
    f = folder / "chapters.txt"
    if f.exists():
        for line in f.read_text().splitlines():
            if ":" in line:
                k, v = line.split(":", 1)
                names[int(k)] = v.strip()
    return names


def main():
    args = sys.argv[1:]
    campaign = next((a for a in args if a in bs.CAMPAIGNS), "classic")
    out = Path(next((a for a in args if a not in bs.CAMPAIGNS), "sheets"))
    out.mkdir(parents=True, exist_ok=True)
    folder = bs.BOARDS_ROOT / campaign
    boards = [bs.Board(f) for f in sorted(folder.glob("[0-9][0-9].txt"))]
    names = chapter_names(folder)
    tw, th = 24 * CELL + 40, 12 * CELL + 110
    title_font, label_font, hint_font = font(34, True), font(22, True), font(15)
    for ch in range(1, (len(boards) + PER_CHAPTER - 1) // PER_CHAPTER + 1):
        group = boards[(ch - 1) * PER_CHAPTER: ch * PER_CHAPTER]
        rows = (len(group) + 2) // 3
        sheet = Image.new("RGB", (3 * tw + 20, rows * th + 90), (12, 14, 22))
        d = ImageDraw.Draw(sheet)
        d.text((24, 22), f"{campaign.capitalize()}, chapter {ch}: {names.get(ch, '')}", font=title_font, fill=(200, 235, 255))
        for i, b in enumerate(group):
            ox, oy = 10 + (i % 3) * tw, 80 + (i // 3) * th
            par = f"   par {b.par}" if b.par else ""
            d.text((ox + 12, oy + 6), f"{ch}-{i + 1}  {b.title}{par}", font=label_font, fill=(255, 255, 255))
            im = draw_board(b)
            sheet.paste(im, (ox + 12 + (24 * CELL - im.width) // 2, oy + 40))
            d.text((ox + 12, oy + 50 + 12 * CELL), "\n".join(textwrap.wrap(b.hint, 70)[:2]), font=hint_font, fill=(170, 180, 195))
        path = out / f"{campaign}-chapter-{ch}.png"
        sheet.save(path)
        print(path)


if __name__ == "__main__":
    main()
