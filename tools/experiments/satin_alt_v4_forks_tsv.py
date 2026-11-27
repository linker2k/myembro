#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt v4 fork recheck (D1/D6): per fork piece table from `SatinAltMeasure coverage` with SATIN_ALT_FORKS=1.

usage: python3 tools/experiments/satin_alt_v4_forks_tsv.py <run-dir> <out.tsv>
Rows: every piece that failed the one-stroke test in v4 (v4 verdict tatami). Fork satin = the stage 2–5 fork-split
variable-width satin built for that piece only, inside the same v4 render. uncovered_fork_pct = over the source piece
(OFF emit region), thread 0.4mm. band_pass = font p99 band test on the fork satin sections. Refuses to overwrite.
"""
import json, sys
from pathlib import Path

run, out = Path(sys.argv[1]), Path(sys.argv[2])
if out.exists():
    sys.exit(f"refusing to overwrite {out}")
rows = []
for f in sorted(run.glob("*.forks.json")):
    d = json.loads(f.read_text())
    for x in d["forks"]:
        pr = dict(kv.split("=", 1) for kv in x["probe"].split("\t")[:4]) if x["probe"] else {}
        rows.append([d["id"], x["color"], f"{x['px']:.0f}", f"{x['py']:.0f}", f"{x['area_src']:.3f}", x["origin"], x["v4"],
                     "yes" if x["fork_built"] else "no", "" if x["uncovered_fork"] is None else f"{x['uncovered_fork'] * 100:.3f}",
                     {"1": "pass", "0": "fail"}.get(pr.get("band", ""), ""), pr.get("joints", ""), pr.get("sections", ""),
                     ("yes" if x["fork_mixed"] else "no") if x["fork_built"] else "",
                     x["probe"].split("\t")[4] if x["probe"].count("\t") >= 4 else "", x["fork_reason"], x["one_stroke_reason"]])
    built = [r for r in rows if r[0] == d["id"] and r[7] == "yes"]
    print(f"{d['id']}: fork pieces {sum(r[0] == d['id'] for r in rows)} (main {sum(r[0] == d['id'] and r[5] == 'main' for r in rows)}), "
          f"{sum(float(r[4]) for r in rows if r[0] == d['id']):.1f} mm²; fork satin built {len(built)}; "
          f"of those uncovered ≤1% {sum(float(r[8]) <= 1 for r in built)}, band pass {sum(r[9] == 'pass' for r in built)}, mixed {sum(r[12] == 'yes' for r in built)}, "
          f"all three {sum(float(r[8]) <= 1 and r[9] == 'pass' and r[12] == 'no' for r in built)}")
rows.sort(key=lambda r: (r[0], -float(r[4])))
out.write_text("design\tcolor\tpx\tpy\tarea_src_mm2\torigin\tv4\tfork_satin_built\tuncovered_fork_pct\tband\tjoints\tsections\tmixed_space\tband_values\tfork_reason\tone_stroke_reason\n"
               + "".join("\t".join(r) + "\n" for r in rows))
print(out, len(rows), "rows")
for r in rows:
    if r[0].startswith("c01") and r[1] == "d15c00" and float(r[4]) > 100:
        print("tiger forehead orange:", r[:15])
