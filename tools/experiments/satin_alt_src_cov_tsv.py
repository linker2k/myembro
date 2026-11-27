#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt Stage 9: per source piece coverage table from `SatinAltMeasure coverage` (<id>.cov3.json).

usage: python3 tools/experiments/satin_alt_src_cov_tsv.py <run-dir> <out.tsv>
Source piece = OFF tatami piece (main's emit region) that SIMPLE sews as satin; area_src = its area, area_satin = summed
area of the satin parts over it; uncovered = area_src - area(src ∩ satin thread area, 0.2mm half-width).
Also prints the engine's own per-piece coverage minimum (NarrowSatin.Stats.pieceCoverage). Refuses to overwrite.
"""
import json, sys
from pathlib import Path

run, out = Path(sys.argv[1]), Path(sys.argv[2])
if out.exists():
    sys.exit(f"refusing to overwrite {out}")
rows = []
for f in sorted(run.glob("*.cov3.json")):
    d = json.loads(f.read_text())
    eng = [float(x.split("=")[1]) for x in d.get("engine_cov", [])]
    src = d["v3_src"]
    print(f"{d['id']}: source pieces {len(src)}, area_src {sum(x['area_src'] for x in src):.1f} mm², area_satin {sum(x['area_satin'] for x in src):.1f} mm², "
          f"uncovered {sum(x['uncovered_mm2'] for x in src):.2f} mm²; max uncovered {max((1 - x['cov'] for x in src), default=0):.2%}; "
          f"max |src-satin| {max((abs(x['area_src'] - x['area_satin']) for x in src), default=0):.3f} mm²; engine min cov {min(eng, default=1):.4f} ({len(eng)} pieces)")
    for x in src:
        rows.append([d["id"], x["color"], f"{x['px']:.0f}", f"{x['py']:.0f}", f"{x['area_src']:.3f}", f"{x['area_satin']:.3f}",
                     f"{x['area_src'] - x['area_satin']:.3f}", str(x["satin_parts"]), f"{x['uncovered_mm2']:.4f}", f"{(1 - x['cov']) * 100:.3f}",
                     "1" if 1 - x["cov"] > 0.01 else "0"])
rows.sort(key=lambda r: -float(r[9]))
out.write_text("design\tcolor\tpx\tpy\tarea_src_mm2\tarea_satin_mm2\tsrc_minus_satin_mm2\tsatin_parts\tuncovered_mm2\tuncovered_pct\tover_1pct\n"
               + "".join("\t".join(r) + "\n" for r in rows))
print(out, len(rows), "rows; over 1%:", sum(r[10] == "1" for r in rows))
print("top 5 uncovered %:", [(r[0], r[1], r[4], r[5], r[8], r[9]) for r in rows[:5]])
