#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt: OFF/ON table + realistic comparison sheet from a SatinAltMeasure run.

usage: python3 tools/experiments/satin_alt_sheet.py <run-dir> <sheet.png> [--copy-results docs/experiments/satin-alt/results-01.json]
Each tile is cropped to the design's painted bounds (the renderer canvas is 108mm square).
"""
import argparse, json, shutil
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont, ImageChops

KEYS = [("same_color_jumps", "jumps"), ("jump_len_mm", "jump mm"), ("lock_sites", "locks"), ("satin_area_mm2", "satin mm2"),
        ("short_lt_05mm", "<0.5mm"), ("outside_mm2", "outside mm2"), ("uncovered_mm2", "gap mm2"), ("cell05_max", "cell max"), ("blockers", "blockers"), ("mirror_same", "mirror same"), ("mirror_pairs", "mirror pairs")]


def crop(img):
    bg = Image.new(img.mode, img.size, img.getpixel((img.width - 1, img.height - 1)))
    box = ImageChops.difference(img, bg).getbbox() or (0, 0, img.width, img.height)
    return img.crop(box)


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("run", type=Path); ap.add_argument("sheet", type=Path); ap.add_argument("--copy-results", type=Path)
    ap.add_argument("--results", type=Path, help="combined results file (default <run>/results.json)")
    ap.add_argument("--ids", default="", help="comma list: only these cases, in this order")
    a = ap.parse_args()
    rows = json.loads((a.results or a.run / "results.json").read_text())
    if a.ids:
        by = {r["id"]: r for r in rows}; rows = [by[i] for i in a.ids.split(",")]
    print("| case | " + " | ".join(f"{label} OFF→ON" for _, label in KEYS) + " |")
    print("|---" * (len(KEYS) + 1) + "|")
    for r in rows:
        print(f"| {r['id']} | " + " | ".join(f"{r['OFF'].get(k, '-')}→{r['ON'].get(k, '-')}" for k, _ in KEYS) + " |")
    tot = {m: {k: sum(r[m].get(k, 0) for r in rows) for k, _ in KEYS} for m in ("OFF", "ON")}
    print("| **total** | " + " | ".join(f"{round(tot['OFF'][k], 1)}→{round(tot['ON'][k], 1)}" for k, _ in KEYS) + " |")
    tile, title = 520, 46
    sheet = Image.new("RGB", (tile * 2, (tile + title) * len(rows)), "#f1f1f1")
    draw = ImageDraw.Draw(sheet)
    font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 15)
    for i, r in enumerate(rows):
        for j, m in enumerate(("OFF", "ON")):
            img = crop(Image.open(a.run / f"{r['id']}-{m}.png").convert("RGB"))
            img.thumbnail((tile - 8, tile - 8), Image.LANCZOS)
            sheet.paste(img, (j * tile + 4, i * (tile + title) + title))
            x = r[m]
            draw.text((j * tile + 6, i * (tile + title) + 4), f"{r['id']} / {m}", fill="black", font=font)
            draw.text((j * tile + 6, i * (tile + title) + 23),
                      f"jumps {x['same_color_jumps']} ({x['jump_len_mm']}mm), satin {x['satin_area_mm2']}mm2, blockers {x['blockers']}", fill="black", font=font)
    a.sheet.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(a.sheet, optimize=True)
    print("sheet", a.sheet, sheet.size)
    if a.copy_results:
        a.copy_results.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(a.run / "results.json", a.copy_results)


if __name__ == "__main__":
    main()
