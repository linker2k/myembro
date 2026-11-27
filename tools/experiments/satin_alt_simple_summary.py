#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt SIMPLE: totals over a per-case run (OFF vs ON = SATIN_ALT_SIMPLE=1).

usage: python3 tools/experiments/satin_alt_simple_summary.py <run-dir> <results.json (new file)> [--top 5]
Prints the totals table, jump statistics (strict same-thread jumps: total, mean per design, largest increase and ratio),
P7 warning designs (a 0.5mm cell >= 16), and the --top designs by jump increase and by satin increase (comma lists for
the sheet). Refuses to overwrite an existing results file.
"""
import argparse, json, sys
from pathlib import Path

KEYS = ["satin_area_mm2", "not_band_pieces", "uncovered_mm2", "outside_mm2", "travel_outside_mm", "travel_uncovered_mm",
        "strict_jumps", "mirror_same", "mirror_pairs", "blockers"]


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("run", type=Path); ap.add_argument("out", type=Path); ap.add_argument("--top", type=int, default=5)
    a = ap.parse_args()
    if a.out.exists():
        sys.exit(f"refusing to overwrite {a.out}")
    rows = [json.loads(p.read_text()) for p in sorted(a.run.glob("*.json")) if p.name != "results.json"]
    rows = [r for r in rows if "OFF" in r and "ON" in r]
    a.out.write_text(json.dumps(rows, indent=1, ensure_ascii=False) + "\n")
    n = len(rows)
    print(f"designs {n}")
    print("| metric | OFF | SIMPLE | designs changed | SIMPLE higher | SIMPLE lower |")
    print("|---|---|---|---|---|---|")
    for k in KEYS:
        off = sum(r["OFF"].get(k, 0) for r in rows); on = sum(r["ON"].get(k, 0) for r in rows)
        ch = [r for r in rows if r["OFF"].get(k, 0) != r["ON"].get(k, 0)]
        up = sum(r["ON"].get(k, 0) > r["OFF"].get(k, 0) for r in ch)
        print(f"| {k} | {round(off, 2)} | {round(on, 2)} | {len(ch)} | {up} | {len(ch) - up} |")
    for m in ("OFF", "ON"):
        print(f"{m}: designs with a 0.5mm cell >= 16: {sum(r[m]['cell05_max'] >= 16 for r in rows)}; with blockers: {sum(r[m]['blockers'] > 0 for r in rows)}")
    inc = [(r["ON"]["strict_jumps"] - r["OFF"]["strict_jumps"], r["id"], r["OFF"]["strict_jumps"], r["ON"]["strict_jumps"]) for r in rows]
    tot_off = sum(x[2] for x in inc); tot_on = sum(x[3] for x in inc)
    ratio = max(((x[3] / x[2]) if x[2] else (1.0 if x[3] == 0 else float("inf")), x[1]) for x in inc)
    print(f"jumps: total {tot_off} -> {tot_on} ({tot_on - tot_off:+d}), mean per design {tot_off / n:.2f} -> {tot_on / n:.2f}, "
          f"largest increase {max(inc)[0]:+d} ({max(inc)[1]}), largest ratio {ratio[0]:.2f} ({ratio[1]}), designs with more jumps {sum(x[0] > 0 for x in inc)}")
    travel_worse = [(r["id"], r["OFF"]["travel_uncovered_mm"], r["ON"]["travel_uncovered_mm"]) for r in rows if r["ON"]["travel_uncovered_mm"] > r["OFF"]["travel_uncovered_mm"] + 1e-9]
    outside_worse = [(r["id"], r["OFF"]["travel_outside_mm"], r["ON"]["travel_outside_mm"]) for r in rows if r["ON"]["travel_outside_mm"] > r["OFF"]["travel_outside_mm"] + 1e-9]
    print("travel_uncovered higher than OFF:", travel_worse)
    print("travel_outside higher than OFF:", outside_worse)
    top_j = sorted(inc, reverse=True)[:a.top]
    top_s = sorted(rows, key=lambda r: r["ON"]["satin_area_mm2"] - r["OFF"]["satin_area_mm2"], reverse=True)[:a.top]
    print("top jump increase:", ",".join(x[1] for x in top_j), [(x[1], x[2], x[3]) for x in top_j])
    print("top satin increase:", ",".join(r["id"] for r in top_s),
          [(r["id"], r["OFF"]["satin_area_mm2"], r["ON"]["satin_area_mm2"]) for r in top_s])


if __name__ == "__main__":
    main()
