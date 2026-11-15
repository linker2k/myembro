#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt D10 check: longest satin stitch per class (top / underlay / other) for the SATIN_ALT_MAXW sweep.

usage: satin_alt_v4_maxw_top_tsv.py <out.tsv> <run-dir>...
Run dirs: main-mode SatinAltMeasure with SATIN_ALT_SPLIT=1 SATIN_ALT_PIECES=1; <id>-ON.pieces.json carries len_log
(NarrowSatin.logLengths, one line per accepted SIMPLE candidate: key, top, underlay, other mm, by routed stitch tags).
top = segment whose both ends are tagged satin_column and not satin_column_underlay; underlay = segment ending on a
satin_column_underlay stitch (zigzag/contour/center underlay and the underlay connector); other = travel and connectors.
Pieces denied afterwards by renderSimple (v3_log key) are left out; the last line per key wins.
top_over_limit = top segments > TOP_LIMIT_MM = 7.0 + 2 × √2 × 0.05 = 7.1414mm (7.0mm split stitch plus the
largest growth from rounding both ends to the PES 0.1mm grid; manager correction 2026-11-16, was 7.1).
satin_all_max_mm = the earlier satin_max_mm (all needle segments of satin parts in the final pattern, incl. locks).
Refuses to overwrite.
"""
import json, math, sys
from pathlib import Path

TOP_LIMIT_MM = 7.0 + 2 * math.sqrt(2) * 0.05


def main():
    out = Path(sys.argv[1])
    if out.exists():
        sys.exit(f"refusing to overwrite {out}")
    cols = ["design", "maxw_mm", "split", "satin_pieces_logged", "top_max_mm", "top_over_limit", "underlay_max_mm", "other_max_mm",
            "satin_all_max_mm", "top_max_key"]
    rows = []
    for d in map(Path, sys.argv[2:]):
        for f in sorted(d.glob("*-ON.pieces.json")):
            p = json.loads(f.read_text())
            denied = {l.split("\t")[1] for l in p.get("v3_log", []) if "\t" in l}
            last = {}
            for l in p.get("len_log", []):
                k, t, u, o = l.split("\t"); last[k] = (float(t), float(u), float(o))
            keep = {k: v for k, v in last.items() if k not in denied}
            tk = max(keep, key=lambda k: keep[k][0]) if keep else ""
            rows.append({"design": p["id"], "maxw_mm": p["satin_max_mm"], "split": p["split"], "satin_pieces_logged": len(keep),
                         "top_max_mm": keep[tk][0] if keep else "", "top_over_limit": sum(v[0] > TOP_LIMIT_MM for v in keep.values()),
                         "underlay_max_mm": max((v[1] for v in keep.values()), default=""),
                         "other_max_mm": max((v[2] for v in keep.values()), default=""),
                         "satin_all_max_mm": p["satin"]["max_mm"], "top_max_key": tk})
    rows.sort(key=lambda r: (r["design"], r["maxw_mm"]))
    with out.open("w") as fh:
        fh.write("\t".join(cols) + "\n")
        for r in rows:
            fh.write("\t".join(str(r[c]) for c in cols) + "\n")
    print("\t".join(cols))
    for r in rows:
        print("\t".join(str(r[c]) for c in cols))


if __name__ == "__main__":
    main()
