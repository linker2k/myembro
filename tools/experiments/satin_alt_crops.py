#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt: side-by-side crops of full renders (satin_alt_render_full.jsh) with the v2 red circles.

usage: python3 tools/experiments/satin_alt_crops.py <issues.tsv> <out-prefix> LABEL=DIR:MODE [LABEL=DIR:MODE ...]
Each panel reads DIR/<id>-MODE-full.png. Same boxes and scales as the v2 images; the circles mark the v2 issue points.
Writes <out-prefix><name>.png (e.g. .../satin-alt-v4-tiger.png); refuses to overwrite.
"""
import csv, sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont, ImageChops

CASES = {"tiger": ("c01-minhwa-tiger-magpie", (86, 560, 907, 1340), 1.0), "fsheet": ("F-sheet-130x180", (1150, 150, 1750, 700), 1.0),
         "butterfly-c19": ("c19-stainedglass-butterfly", None, 0.5), "c29": ("c29-mandala-lotus", None, 0.5)}
RADIUS = {"tiger": 70, "fsheet": 50, "butterfly-c19": 50, "c29": 55}


def main():
    issues, prefix = Path(sys.argv[1]), sys.argv[2]
    panels = [(a.split("=", 1)[0], Path(a.split("=", 1)[1].rsplit(":", 1)[0]), a.rsplit(":", 1)[1]) for a in sys.argv[3:]]
    font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 22)
    fb = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 26)
    rows = list(csv.DictReader(issues.open(), delimiter="\t"))
    for name, (id, box, scale) in CASES.items():
        dst = Path(f"{prefix}{name}.png")
        if dst.exists():
            sys.exit(f"refusing to overwrite {dst}")
        ims = [Image.open(d / f"{id}-{m}-full.png").convert("RGB") for _, d, m in panels]
        if box is None:
            bg = Image.new("RGB", ims[0].size, ims[0].getpixel((0, 0))); box = ImageChops.difference(ims[0], bg).getbbox()
        ims = [i.crop(box) for i in ims]
        if scale != 1:
            ims = [i.resize((int(i.width * scale), int(i.height * scale)), Image.LANCZOS) for i in ims]
        w, h = ims[0].size; s = Image.new("RGB", (w * len(ims), h + 34), "white"); d = ImageDraw.Draw(s)
        for j, (im, (label, _, _)) in enumerate(zip(ims, panels)):
            s.paste(im, (j * w, 34)); d.text((j * w + 6, 5), label, fill="black", font=font)
        for r in rows:
            if r["image"] != f"satin-alt-v2-{name}.png" or r["no"] == "-":
                continue
            x, y = map(float, r["full_px(16px/mm, PES mm+4)"].split(","))
            for j in range(len(ims)):
                cx = (x - box[0]) * scale + j * w; cy = (y - box[1]) * scale + 34; rr = RADIUS[name] * scale
                d.ellipse((cx - rr, cy - rr, cx + rr, cy + rr), outline=(230, 0, 0), width=4)
                d.text((cx + rr * 0.7, cy - rr - 26), r["no"], fill=(230, 0, 0), font=fb, stroke_width=2, stroke_fill="white")
        s.save(dst, optimize=True); print(dst, s.size)


if __name__ == "__main__":
    main()
