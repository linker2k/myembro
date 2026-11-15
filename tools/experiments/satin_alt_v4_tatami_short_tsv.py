#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt: short needle segments inside tatami pieces, split by stitch source (tags), OFF vs ON.

usage: satin_alt_v4_tatami_short_tsv.py <run-dir> <out.tsv>
run-dir: main-mode SatinAltMeasure with SATIN_ALT_TAGLOG=1 SATIN_ALT_PIECES=1 (<id>-<mode>.segs.tsv, .pieces.json).
segs.tsv (SatinAltMeasure.writeSegs): one line per needle segment of the final pattern (STITCH→STITCH, JUMP end→STITCH,
zero length excluded), with the MeasureTags kind, the method of the part holding the segment midpoint and the midpoint's
distance to that part's outline.
Tatami piece segments = method TATAMI. Classes:
  fill_top      tatami top rows (row stitches and row start/end points)
  fill_underlay tatami underlay rows
  row_link      fill row end → next row start (the short connection at a row end), top or underlay
  lock          either end is a lock stitch (Ink/Stitch half_stitch lock, P6)
  travel        fill travel (tagged travel in routing), running stitches, segments landing after a jump
  unattributed  anything else (inserted PEC commands, untagged); counted, not guessed
Columns: n, lt05, lt1 (exclusive), ratios, per_mm2 (count / tatami part area mm²), edge05_* = segments with midpoint
within 0.5mm (inclusive) of the piece outline, and their share of that class's lt05.
Refuses to overwrite.
"""
import json, sys
from pathlib import Path

CLASSES = ["fill_top", "fill_underlay", "row_link", "lock", "travel", "unattributed"]


def cls(kind):
    if kind == "lock": return "lock"
    if kind.endswith(":row_link"): return "row_link"
    if kind.endswith(":travel") or kind in ("running", "jump"): return "travel"
    if kind.startswith("fill_top:"): return "fill_top"
    if kind.startswith("fill_underlay:"): return "fill_underlay"
    return "unattributed"


def main():
    run, out = map(Path, sys.argv[1:3])
    if out.exists():
        sys.exit(f"refusing to overwrite {out}")
    rows = []; tot = {}; kinds_unattr = {}
    for f in sorted(run.glob("*.segs.tsv")):
        i, mode = f.name[:-len(".segs.tsv")].rsplit("-", 1)
        lines = f.read_text().splitlines()
        if not lines or lines[0].startswith("#"):
            print("skip", f.name, lines[:1]); continue
        p = json.loads((run / f"{i}-{mode}.pieces.json").read_text())
        area = sum(q["area"] for q in p["parts"] if q["method"] == "TATAMI")
        c = {k: [0, 0, 0, 0, 0] for k in CLASSES + ["all_tatami"]}  # n, lt05, lt1, edge_n, edge_lt05
        for ln in lines[1:]:
            L, kind, method, edge = ln.split("\t")
            if method != "TATAMI": continue
            L = float(L); e = edge != "" and float(edge) <= 0.5
            k = cls(kind)
            if k == "unattributed": kinds_unattr[kind] = kinds_unattr.get(kind, 0) + 1
            for key in (k, "all_tatami"):
                v = c[key]; v[0] += 1; v[1] += L < 0.5; v[2] += L < 1.0; v[3] += e; v[4] += e and L < 0.5
        for k, v in c.items():
            rows.append((i, mode, k, *v, area))
            t = tot.setdefault((mode, k), [0, 0, 0, 0, 0, 0.0])
            for j in range(5): t[j] += v[j]
            t[5] += area
    def fmt(i, mode, k, n, l05, l1, en, el05, area):
        return (i, mode, k, n, l05, l1, round(l05 / n, 4) if n else 0, round(l1 / n, 4) if n else 0, round(area, 1),
                round(l05 / area, 3) if area else "", round(l1 / area, 3) if area else "", en, el05, round(el05 / l05, 4) if l05 else 0)
    out_rows = [fmt(*r) for r in rows] + [fmt("TOTAL", m, k, *v) for (m, k), v in sorted(tot.items())]
    with out.open("w") as fh:
        fh.write("design\tmode\tclass\tn\tlt05\tlt1\tlt05_ratio\tlt1_ratio\ttatami_area_mm2\tlt05_per_mm2\tlt1_per_mm2\tedge05_n\tedge05_lt05\tedge05_share_of_lt05\n")
        for r in out_rows:
            fh.write("\t".join(map(str, r)) + "\n")
    for r in out_rows:
        if r[0] == "TOTAL":
            print("\t".join(map(str, r)))
    print("unattributed kinds:", dict(sorted(kinds_unattr.items(), key=lambda t: -t[1])[:10]))


if __name__ == "__main__":
    main()
