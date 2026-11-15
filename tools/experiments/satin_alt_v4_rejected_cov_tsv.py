#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt v4: per-piece uncovered share of every piece SIMPLE tried and did not sew as satin (SatinAltMeasure rejcov).

usage: satin_alt_v4_rejected_cov_tsv.py <rejcov-dir> <out.tsv> [--top 3]
Columns: design, color, px, py, area, origin (main/new), reject_reason, uncovered_pct ("no stitches" when SIMPLE stopped
before building stitches). Definition (D4): denominator = source piece, numerator = piece ∩ 0.2mm half-width thread
area; built-and-rejected candidates use the lock-and-0.1mm stitch set of NarrowSatin.checked, the best of the built
variants; denied pieces use the engine's rule value on finished stitches.
Prints the lowest --top rows above 1% (exclusive, as D4). --outside: D7 table (per piece, the outside variant with the
smallest largest distance; length beyond 0.27mm and largest distance from the outline on the raw needles), smallest
--top printed. Refuses to overwrite.
"""
import argparse, json, sys
from pathlib import Path


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("run", type=Path); ap.add_argument("out", type=Path); ap.add_argument("--top", type=int, default=3)
    ap.add_argument("--outside", type=Path, help="D7 table: pieces with a variant rejected as outside > 0.27mm")
    a = ap.parse_args()
    for o in (a.out, a.outside):
        if o is not None and o.exists():
            sys.exit(f"refusing to overwrite {o}")
    rows = []
    files = sorted(a.run.glob("*.rejcov.json"))
    for f in files:
        d = json.loads(f.read_text())
        for r in d["rows"]:
            rows.append((d["id"], r))
    with a.out.open("w") as fh:
        fh.write("design\tcolor\tpx\tpy\tarea\torigin\treject_reason\tuncovered_pct\tkey\n")
        for i, r in rows:
            u = "no stitches" if r["uncovered_pct"] is None else f"{r['uncovered_pct']:.3f}"
            fh.write(f"{i}\t{r['color']}\t{r['px']:.0f}\t{r['py']:.0f}\t{r['area']}\t{r['origin']}\t{r['reject_reason']}\t{u}\t{r['key']}\n")
    if a.outside:
        outs = [(json.loads(f.read_text())["id"], o) for f in files for o in json.loads(f.read_text()).get("outside", [])]
        with a.outside.open("w") as fh:
            fh.write("design\tcolor\tpx\tpy\tarea\torigin\toutside_len_mm\tmax_dist_mm\toutside_variants\tpiece_result\tengine_reason\tkey\n")
            for i, o in outs:
                fh.write(f"{i}\t{o['color']}\t{o['px']:.0f}\t{o['py']:.0f}\t{o['area']}\t{o['origin']}\t{o['outside_len_mm']}\t{o['max_dist_mm']}\t"
                         f"{o['outside_variants']}\t{o['piece_result'][:60]}\t{o['engine_reason']}\t{o['key']}\n")
        print(f"outside pieces {len(outs)} in {len({i for i, _ in outs})} designs; still rejected {sum(not o['piece_result'].startswith('sewn') for _, o in outs)}")
        for i, o in sorted(outs, key=lambda t: t[1]["max_dist_mm"])[:a.top]:
            print(f"outside\t{i}\t{o['key']}\t{o['color']}\tpx {o['px']:.0f} py {o['py']:.0f}\tlen {o['outside_len_mm']}mm max {o['max_dist_mm']}mm\t{o['piece_result'][:50]}")
    built = [(i, r) for i, r in rows if r["uncovered_pct"] is not None]
    over = sorted([(i, r) for i, r in built if r["uncovered_pct"] > 1.0], key=lambda t: t[1]["uncovered_pct"])
    print(f"designs {len(files)} rows {len(rows)} built {len(built)} no-stitches {len(rows) - len(built)} over1pct {len(over)} "
          f"le1pct {len(built) - len(over)}")
    for i, r in over[:a.top]:
        print(f"over1pct\t{i}\t{r['key']}\t{r['color']}\tpx {r['px']:.0f} py {r['py']:.0f}\tarea {r['area']}\t{r['origin']}\t"
              f"{r['uncovered_pct']:.3f}%\t{r['reject_reason'][:80]}")


if __name__ == "__main__":
    main()
