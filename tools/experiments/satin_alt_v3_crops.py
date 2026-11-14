#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt Stage 9: OFF | SIMPLE v2 | SIMPLE v3 crops with the v2 red circles (satin-alt-v2-issues.tsv).

usage: python3 tools/experiments/satin_alt_v3_crops.py <v2-dir> <v3-dir> <issues.tsv> <out-dir>
<v2-dir> holds <id>-OFF-full.png and <id>-ON-full.png (v2), <v3-dir> holds <id>-ON-full.png (v3), rendered with
satin_alt_render_full.jsh. Same boxes and scales as the v2 images. Writes satin-alt-v3-<name>.png; refuses to overwrite.
"""
import csv, sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont, ImageChops

CASES = {"tiger": ("c01-minhwa-tiger-magpie", (86, 560, 907, 1340), 1.0), "fsheet": ("F-sheet-130x180", (1150, 150, 1750, 700), 1.0),
         "butterfly-c19": ("c19-stainedglass-butterfly", None, 0.5), "c29": ("c29-mandala-lotus", None, 0.5)}
RADIUS = {"tiger": 70, "fsheet": 50, "butterfly-c19": 50, "c29": 55}


def main():
    v2, v3, issues, out = map(Path, sys.argv[1:5])
    font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 22)
    fb = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 26)
    rows = list(csv.DictReader(issues.open(), delimiter="\t"))
    for name, (id, box, scale) in CASES.items():
        dst = out / f"satin-alt-v3-{name}.png"
        if dst.exists():
            sys.exit(f"refusing to overwrite {dst}")
        ims = [Image.open(v2 / f"{id}-OFF-full.png").convert("RGB"), Image.open(v2 / f"{id}-ON-full.png").convert("RGB"),
               Image.open(v3 / f"{id}-ON-full.png").convert("RGB")]
        if box is None:
            bg = Image.new("RGB", ims[0].size, ims[0].getpixel((0, 0))); box = ImageChops.difference(ims[0], bg).getbbox()
        ims = [i.crop(box) for i in ims]
        if scale != 1:
            ims = [i.resize((int(i.width * scale), int(i.height * scale)), Image.LANCZOS) for i in ims]
        w, h = ims[0].size; s = Image.new("RGB", (w * 3, h + 34), "white"); d = ImageDraw.Draw(s)
        for j, (im, label) in enumerate(zip(ims, ["OFF", "SIMPLE v2", "SIMPLE v3 (mixed-space revert + 1% coverage)"])):
            s.paste(im, (j * w, 34)); d.text((j * w + 6, 5), label, fill="black", font=font)
        for r in rows:
            if r["image"] != f"satin-alt-v2-{name}.png" or r["no"] == "-":
                continue
            x, y = map(float, r["full_px(16px/mm, PES mm+4)"].split(","))
            for j in range(3):
                cx = (x - box[0]) * scale + j * w; cy = (y - box[1]) * scale + 34; rr = RADIUS[name] * scale
                d.ellipse((cx - rr, cy - rr, cx + rr, cy + rr), outline=(230, 0, 0), width=4)
                d.text((cx + rr * 0.7, cy - rr - 26), r["no"], fill=(230, 0, 0), font=fb, stroke_width=2, stroke_fill="white")
        s.save(dst, optimize=True); print(dst, s.size)


if __name__ == "__main__":
    main()
