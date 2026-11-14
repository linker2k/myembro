#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt Stage 8: piece coverage and mixed connected spaces from a `SatinAltMeasure coverage` run.

usage: python3 tools/experiments/satin_alt_coverage_summary.py <run-dir> <coverage.tsv> <mixed-space.tsv> [--issues issues.tsv]
(A) Coverage = piece area covered by its own stitches' thread area (0.2mm half-width) / piece area.
    Basis = every OFF TATAMI piece (successful fills); compared = v2 SATIN pieces that were TATAMI under OFF.
    For candidate limits (basis p1, p5, p10) counts the satin pieces below the limit (pieces, mm², designs).
(B) v2 connected spaces (same colour, pieces within 0.27mm) holding satin; mixed = satin and tatami together.
--issues: the red-circle table (satin-alt-v2-issues.tsv); each point is mapped to the smallest new-satin piece whose
preview bbox contains it. Refuses to overwrite either output file.
"""
import argparse, csv, json, sys
from pathlib import Path

ISSUE_IDS = {"satin-alt-v2-tiger.png", "satin-alt-v2-fsheet.png", "satin-alt-v2-butterfly-c19.png", "satin-alt-v2-c29.png"}


def pct(vals, q, weights=None):
    """Lower empirical percentile (no interpolation); weighted by area when weights are given."""
    pairs = sorted(zip(vals, weights or [1.0] * len(vals)))
    total = sum(w for _, w in pairs); acc = 0.0
    for v, w in pairs:
        acc += w
        if acc >= q / 100 * total:
            return v
    return pairs[-1][0]


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("run", type=Path); ap.add_argument("cov_out", type=Path); ap.add_argument("mixed_out", type=Path)
    ap.add_argument("--issues", type=Path)
    a = ap.parse_args()
    for o in (a.cov_out, a.mixed_out):
        if o.exists():
            sys.exit(f"refusing to overwrite {o}")
    rows = [json.loads(p.read_text()) for p in sorted(a.run.glob("*.cov.json"))]
    print(f"designs {len(rows)}")
    base = [(r["id"], x) for r in rows for x in r["off_tatami"]]
    new = [(r["id"], x) for r in rows for x in r["v2_new_satin"]]
    bv = [x["cov"] for _, x in base]; bw = [x["area"] for _, x in base]
    nv = [x["cov"] for _, x in new]; nw = [x["area"] for _, x in new]
    print("| distribution | pieces | mm² | p1 | p5 | p10 | p50 | area-weighted p1 | p5 | p10 | p50 | min |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|")
    for name, v, w in (("OFF tatami (basis)", bv, bw), ("v2 satin, was tatami", nv, nw)):
        print(f"| {name} | {len(v)} | {sum(w):.1f} | " + " | ".join(f"{pct(v, q):.4f}" for q in (1, 5, 10, 50)) + " | "
              + " | ".join(f"{pct(v, q, w):.4f}" for q in (1, 5, 10, 50)) + f" | {min(v):.4f} |")
    limits = {f"p{q}": pct(bv, q) for q in (1, 5, 10)}
    print("| candidate limit (basis) | value | satin pieces below | mm² | designs | share of new satin pieces | share of mm² |")
    print("|---|---|---|---|---|---|---|")
    for k, t in limits.items():
        below = [(i, x) for i, x in new if x["cov"] < t]
        print(f"| {k} | {t:.4f} | {len(below)} | {sum(x['area'] for _, x in below):.1f} | {len({i for i, _ in below})} | "
              f"{len(below) / max(1, len(new)):.1%} | {sum(x['area'] for _, x in below) / max(1e-9, sum(nw)):.1%} |")
    # Red-circle issues → new satin piece.
    hits = {}
    if a.issues:
        for r in csv.DictReader(a.issues.open(), delimiter="\t"):
            if r["image"] not in ISSUE_IDS or r["no"] == "-":
                continue
            x, y = map(float, r["full_px(16px/mm, PES mm+4)"].split(","))
            design = next((rr for rr in rows if rr["id"] == r["design"]), None)
            if design is None:
                print(f"issue {r['image']}#{r['no']}: design {r['design']} not in run"); continue
            cand = [(p, i) for i, p in enumerate(design["v2_new_satin"])
                    if p["bbox_px"][0] <= x <= p["bbox_px"][2] and p["bbox_px"][1] <= y <= p["bbox_px"][3]]
            p = min(cand, key=lambda c: (c[0]["bbox_px"][2] - c[0]["bbox_px"][0]) * (c[0]["bbox_px"][3] - c[0]["bbox_px"][1]), default=None)
            tag = f"{r['image'].removeprefix('satin-alt-v2-').removesuffix('.png')}#{r['no']}"
            if p is None:
                print(f"issue {tag} ({r['kind']}): no new-satin piece at this point (piece not changed to satin)")
                continue
            hits.setdefault((r["design"], p[1]), []).append(tag)
            print(f"issue {tag} ({r['kind']}): piece area {p[0]['area']} cov {p[0]['cov']:.4f}; below " +
                  ", ".join(f"{k}={'yes' if p[0]['cov'] < t else 'no'}" for k, t in limits.items()))
    with a.cov_out.open("w") as f:
        f.write("design\tcolor\tpx\tpy\tarea_mm2\tcoverage\tuncovered_mm2\t" + "\t".join(f"below_basis_{k}" for k in limits) + "\tissue\n")
        for r in rows:
            for i, x in enumerate(r["v2_new_satin"]):
                f.write(f"{r['id']}\t{x['color']}\t{x['px']:.0f}\t{x['py']:.0f}\t{x['area']}\t{x['cov']}\t{x['area'] * (1 - x['cov']):.3f}\t"
                        + "\t".join("1" if x["cov"] < t else "0" for t in limits.values())
                        + "\t" + ",".join(hits.get((r["id"], i), [])) + "\n")
    # (B) mixed spaces.
    spaces = [(r["id"], s) for r in rows for s in r["v2_satin_spaces"]]
    mixed = [(i, s) for i, s in spaces if s["tatami_pieces"] > 0]
    sat_all = sum(s["satin_mm2"] for _, s in spaces); sat_mixed = sum(s["satin_mm2"] for _, s in mixed)
    mixed_new = [(i, s) for i, s in mixed if s["new_satin_pieces"] > 0]
    print(f"satin spaces {len(spaces)} ({sat_all:.1f} mm² satin); mixed {len(mixed)} spaces in {len({i for i, _ in mixed})} designs, "
          f"satin {sat_mixed:.1f} mm², tatami {sum(s['tatami_mm2'] for _, s in mixed):.1f} mm²; share {len(mixed) / max(1, len(spaces)):.1%} "
          f"of spaces, {sat_mixed / max(1e-9, sat_all):.1%} of satin mm²")
    print(f"  of which holding v2-new satin: {len(mixed_new)} spaces in {len({i for i, _ in mixed_new})} designs, satin {sum(s['satin_mm2'] for _, s in mixed_new):.1f} mm²")
    mixed.sort(key=lambda t: -t[1]["satin_mm2"])
    with a.mixed_out.open("w") as f:
        f.write("design\tcolor\tpx\tpy\tpieces\tsatin_pieces\ttatami_pieces\tnew_satin_pieces\tsatin_mm2\ttatami_mm2\n")
        for i, s in mixed:
            f.write(f"{i}\t{s['color']}\t{s['px']:.0f}\t{s['py']:.0f}\t{s['pieces']}\t{s['satin_pieces']}\t{s['tatami_pieces']}\t"
                    f"{s['new_satin_pieces']}\t{s['satin_mm2']}\t{s['tatami_mm2']}\n")
    print("top 10 mixed spaces (satin mm²):")
    for i, s in mixed[:10]:
        print(f"  {i} #{s['color']} px ({s['px']:.0f},{s['py']:.0f}) satin {s['satin_mm2']} / tatami {s['tatami_mm2']} mm² "
              f"({s['satin_pieces']}+{s['tatami_pieces']} pieces, new satin {s['new_satin_pieces']})")


if __name__ == "__main__":
    main()
