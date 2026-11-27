#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt: where the short needle segments (< 0.5mm, < 1mm, exclusive) come from, OFF vs ON, 126 designs.

usage: satin_alt_v4_short_breakdown_tsv.py <merged-run-dir> <summary.tsv> <out.tsv>
merged-run-dir: <id>.json, <id>-OFF/ON.pes, <id>-OFF/ON.pieces.json (symlinks into run126s8/run126s9 per source_run).
summary.tsv: satin-alt-v4-126-summary-s9.tsv (source_run column copied to the per-design rows).
Needle segment = STITCH→STITCH or JUMP end→STITCH, zero length excluded (same as SatinAltMeasure needleLines).

The saved PES and the renders keep no stitch tags (VectorArt.Result has EmbPattern only) and the pieces.json part
order is not the sewing order (247/252 files differ), so the split is:
  exact, from each part's own pattern (pieces.json parts[].stats, region pattern of that part):
    satin_part    every needle of SATIN parts: top + underlay + locks + travel inside the part
    tatami_part   every needle of TATAMI parts: fill + fill underlay + locks + travel inside the part
    other_part    parts with any other method (running, etc.)
    between_parts all needles minus the part sums (moves between parts; can be negative by 1 per design start)
  estimate, from PES geometry (no tags):
    satin_top_est needles inside zigzag chains (>= 6 collinear-merged lines, each next line starts at the previous
                  end, turns back > 120° and ends within 1.0mm of its start; as satin_alt_v4_rowwidth_tsv.py)
    satin_rest    satin_part - satin_top_est = underlay + locks + in-part travel, NOT separable without tags
  Unattributed by tag: satin_rest and tatami_part (fill top / fill underlay / locks inside them) are written as counts.
per_mm2 = count / part area (source piece mm²) for part classes; per thread mm² (thread_area_mm2) for "all".
Converted pieces: OFF part TATAMI and ON part SATIN with the same piece key; their own pattern counts OFF vs ON.
Refuses to overwrite.
"""
import json, math, sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from satin_alt_v4_rowwidth_tsv import pec, ang, CHAIN_MIN  # noqa: E402


def segments(st):
    """Needle segments (length mm, start, end) in sewing order."""
    out, prev = [], None
    for f, x, y in st:
        if f == "S" and prev is not None and prev[0] in "SJ" and (x, y) != (prev[1], prev[2]):
            out.append((math.hypot(x - prev[1], y - prev[2]) / 10, (prev[1], prev[2]), (x, y)))
        prev = None if f == "C" else (f, x, y)
    return out


def top_segments(segs):
    """Indices of segments inside zigzag chains (satin top estimate)."""
    lines = []  # (angle, start, end, [segment indices])
    for k, (_, a, b) in enumerate(segs):
        d = math.atan2(b[1] - a[1], b[0] - a[0])
        if lines and lines[-1][2] == a and ang(d, lines[-1][0]) < 4:
            s = lines[-1][1]; lines[-1] = (math.atan2(b[1] - s[1], b[0] - s[0]), s, b, lines[-1][3] + [k])
        else:
            lines.append((d, a, b, [k]))
    ok = []
    for (d1, s, e, _), (d2, s2, e2, _) in zip(lines, lines[1:]):
        ok.append(s2 == e and ang(d1, d2) > 120 and math.dist(s, e2) <= 10)
    top, j = set(), 0
    while j < len(ok):
        if not ok[j]: j += 1; continue
        k = j
        while k < len(ok) and ok[k]: k += 1
        if k - j + 1 >= CHAIN_MIN:
            for ln in lines[j:k + 1]: top.update(ln[3])
        j = k
    return top


def cnt(lengths):
    return len(lengths), sum(v < 0.5 for v in lengths), sum(v < 1.0 for v in lengths)


def main():
    run, summ, out = map(Path, sys.argv[1:4])
    if out.exists():
        sys.exit(f"refusing to overwrite {out}")
    src = {}
    with summ.open() as fh:
        h = fh.readline().rstrip("\n").split("\t")
        for line in fh:
            r = dict(zip(h, line.rstrip("\n").split("\t"))); src[r["design"]] = r.get("source_run", "")
    rows = []; tot = {}; conv_tot = {"OFF": [0, 0, 0, 0.0], "ON": [0, 0, 0, 0.0]}; conv_n = 0

    def add(design, mode, cls, n, l05, l1, area):
        rows.append((design, src.get(design, ""), mode, cls, n, l05, l1, round(l05 / n, 4) if n else 0, round(l1 / n, 4) if n else 0,
                     round(area, 1), round(l05 / area, 3) if area else "", round(l1 / area, 3) if area else ""))
        t = tot.setdefault((mode, cls), [0, 0, 0, 0.0]); t[0] += n; t[1] += l05; t[2] += l1; t[3] += area

    for jf in sorted(run.glob("*.json")):
        if jf.name.endswith(".pieces.json") or jf.name == "results.json":
            continue
        i = json.loads(jf.read_text())["id"]; r = json.loads(jf.read_text())
        P = {}
        for mode in ("OFF", "ON"):
            p = json.loads((run / f"{i}-{mode}.pieces.json").read_text()); P[mode] = p
            segs = segments(pec(run / f"{i}-{mode}.pes")); top = top_segments(segs)
            a = p["all"]; add(i, mode, "all", a["n"], a["lt05"], a["lt1"], r[mode]["thread_area_mm2"])
            by = {}
            for q in p["parts"]:
                c = {"SATIN": "satin_part", "TATAMI": "tatami_part"}.get(q["method"], "other_part")
                b = by.setdefault(c, [0, 0, 0, 0.0]); s = q["stats"]; b[0] += s["n"]; b[1] += s["lt05"]; b[2] += s["lt1"]; b[3] += q["area"]
            for c in ("satin_part", "tatami_part", "other_part"):
                b = by.get(c, [0, 0, 0, 0.0]); add(i, mode, c, *b)
            pn = sum(b[0] for b in by.values())
            add(i, mode, "between_parts", a["n"] - pn, a["lt05"] - sum(b[1] for b in by.values()), a["lt1"] - sum(b[2] for b in by.values()), 0.0)
            t = cnt([segs[k][0] for k in top]); sb = by.get("satin_part", [0, 0, 0, 0.0])
            add(i, mode, "satin_top_est", *t, sb[3])
            add(i, mode, "satin_rest_unattributed", sb[0] - t[0], sb[1] - t[1], sb[2] - t[2], sb[3])
        on = {q["key"]: q for q in P["ON"]["parts"]}
        for q in P["OFF"]["parts"]:
            o = on.get(q["key"])
            if q["method"] == "TATAMI" and o is not None and o["method"] == "SATIN":
                conv_n += 1
                for mode, x in (("OFF", q), ("ON", o)):
                    c = conv_tot[mode]; s = x["stats"]; c[0] += s["n"]; c[1] += s["lt05"]; c[2] += s["lt1"]; c[3] += x["area"]
                    add(i, mode, "converted_piece:" + q["key"], s["n"], s["lt05"], s["lt1"], x["area"])
    for (mode, cls), t in sorted(tot.items()):
        if cls.startswith("converted_piece"):
            continue
        rows.append(("TOTAL", "", mode, cls, t[0], t[1], t[2], round(t[1] / t[0], 4) if t[0] else 0, round(t[2] / t[0], 4) if t[0] else 0,
                     round(t[3], 1), round(t[1] / t[3], 3) if t[3] else "", round(t[2] / t[3], 3) if t[3] else ""))
    for mode, c in conv_tot.items():
        rows.append((f"TOTAL converted ({conv_n})", "", mode, "converted_pieces", c[0], c[1], c[2], round(c[1] / c[0], 4) if c[0] else 0,
                     round(c[2] / c[0], 4) if c[0] else 0, round(c[3], 1), round(c[1] / c[3], 3) if c[3] else "", round(c[2] / c[3], 3) if c[3] else ""))
    with out.open("w") as fh:
        fh.write("design\tsource_run\tmode\tclass\tneedles\tlt05\tlt1\tlt05_ratio\tlt1_ratio\tarea_mm2\tlt05_per_mm2\tlt1_per_mm2\n")
        for x in rows:
            fh.write("\t".join(map(str, x)) + "\n")
    for x in rows:
        if str(x[0]).startswith("TOTAL"):
            print("\t".join(map(str, x)))


if __name__ == "__main__":
    main()
