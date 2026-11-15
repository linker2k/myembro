#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt D10 (2026-11-16): final top-satin row widths > MAXW in saved ON PES, per satin piece.

usage: satin_alt_v4_rowwidth_tsv.py <run-dir> <out.tsv> [--limit 10.0]
run-dir: main-mode run with SATIN_ALT_PIECES=1 (<id>-ON.pes, <id>-ON.pieces.json).
The PES has no stitch tags, so rows are found geometrically (estimate, not the engine's tag rule):
  1. consecutive STITCH segments (no JUMP/TRIM/colour change between) whose directions differ by < 4° are merged into
     one line (split stitches of one row are collinear up to the 0.1mm grid);
  2. a line is a satin row when the next line starts at its end, runs back (direction difference > 120°) and ends
     within 1.0mm of the line's start (top satin row spacing; zigzag underlay spacing 3mm and tatami turns are excluded);
  2b. only zigzag chains of at least CHAIN_MIN = 6 such lines count (an out-and-back travel is 2 lines);
  3. a row belongs to the SATIN part(s) of the pieces.json whose bbox holds its midpoint.
Top segment check (--seg-limit, default 7.2414 = engine split allowance 7.1 + 2 x 0.05 x sqrt(2) PES rounding, manager
decision 2026-11-16): longest single needle segment inside the counted row lines.
Width = straight distance of the row's end needle points (0.1mm grid). Rows > limit (exclusive; = limit allowed).
Refuses to overwrite.
"""
import argparse, json, math, struct, sys
from pathlib import Path

CHAIN_MIN = 6


def pec(path):
    b = path.read_bytes(); p = struct.unpack_from("<I", b, 8)[0] + 532
    x = y = 0; out = []; i = p

    def val(i):
        b1 = b[i]
        if b1 & 0x80:
            v = ((b1 & 0x0F) << 8) | b[i + 1]
            if v > 0x7FF: v -= 0x1000
            return v, i + 2, "J" if b1 & 0x10 else ("T" if b1 & 0x20 else "S")
        return (b1 - 128 if b1 > 63 else b1), i + 1, "S"
    while i < len(b):
        if b[i] == 0xFF: break
        if b[i] == 0xFE and b[i + 1] == 0xB0: i += 3; out.append(("C", x, y)); continue
        dx, i, f1 = val(i); dy, i, f2 = val(i); x += dx; y += dy
        out.append(("J" if "J" in (f1, f2) else ("T" if "T" in (f1, f2) else "S"), x, y))
    return out


def ang(a, b):
    d = abs(a - b) % (2 * math.pi)
    return math.degrees(min(d, 2 * math.pi - d))


def lines(st):
    """Runs of collinear STITCH segments: (start, end) in 0.1mm units."""
    out, cur, prev = [], None, None
    for f, x, y in st:
        if f != "S" or prev is None or prev[0] == "C":
            if cur: out.append(cur); cur = None
            prev = (f, x, y); continue
        if (x, y) == (prev[1], prev[2]):
            continue
        a = math.atan2(y - prev[2], x - prev[1]); seg = math.hypot(x - prev[1], y - prev[2])
        if cur and cur[3] == (prev[1], prev[2]) and ang(a, cur[0]) < 4:
            cur = (math.atan2(y - cur[2][1], x - cur[2][0]), max(cur[1], seg), cur[2], (x, y))
        else:
            if cur: out.append(cur)
            cur = (a, seg, (prev[1], prev[2]), (x, y))
        prev = (f, x, y)
    if cur: out.append(cur)
    return [(s, e, m) for _, m, s, e in out]


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("run", type=Path); ap.add_argument("out", type=Path); ap.add_argument("--limit", type=float, default=10.0)
    ap.add_argument("--seg-limit", type=float, default=7.2414, help="top needle segment limit (PES grid), exclusive")
    a = ap.parse_args()
    if a.out.exists():
        sys.exit(f"refusing to overwrite {a.out}")
    rows = []; designs = 0; seg_over = []; longest = []
    for pj in sorted(a.run.glob("*-ON.pieces.json")):
        P = json.loads(pj.read_text()); i = P["id"]; pes = a.run / f"{i}-ON.pes"
        if not pes.exists(): continue
        designs += 1
        st = pec(pes); mx = min(s[1] for s in st); my = min(s[2] for s in st); mu = P["frame_min_u"]
        sat = [q for q in P["parts"] if q["method"] == "SATIN"]
        L = lines(st); per = {}

        def pair(j):
            (s, e, _), (s2, e2, _) = L[j], L[j + 1]
            if s2 != e: return False
            d1 = math.atan2(e[1] - s[1], e[0] - s[0]); d2 = math.atan2(e2[1] - s2[1], e2[0] - s2[0])
            return ang(d1, d2) > 120 and math.dist(s, e2) <= 10
        ok = [pair(j) for j in range(len(L) - 1)]
        j = 0
        while j < len(ok):
            if not ok[j]: j += 1; continue
            k = j
            while k < len(ok) and ok[k]: k += 1
            chain = L[j:k + 1]  # lines j..k zigzag
            j = k
            if len(chain) < CHAIN_MIN: continue
            longest.append(max(m for _, _, m in chain) / 10)
            for (p0, p1, mseg) in chain:
                if mseg / 10 > a.seg_limit: seg_over.append((i, round(mseg / 10, 3)))
                w = math.dist(p0, p1) / 10
                if w <= a.limit: continue
                cx = ((p0[0] + p1[0]) / 2 - mx + mu[0]) / 10; cy = ((p0[1] + p1[1]) / 2 - my + mu[1]) / 10
                hit = [q for q in sat if q["bbox_mm"][0] <= cx <= q["bbox_mm"][2] and q["bbox_mm"][1] <= cy <= q["bbox_mm"][3]]
                key = ";".join(q["key"] for q in hit) or "(no satin part bbox)"
                n, mw, mxw = per.get(key, (0, 0.0, None))
                per[key] = (n + 1, max(mw, w), mxw or (hit[0]["max_width_mm"] if hit else ""))
        for k, (n, w, mw) in sorted(per.items(), key=lambda t: -t[1][1]):
            rows.append((i, k, n, round(w, 3), mw))
    with a.out.open("w") as fh:
        fh.write("design\tpiece_key\trows_over_limit\tmax_row_mm\tpiece_max_width_mm\n")
        for r in rows:
            fh.write("\t".join(map(str, r)) + "\n")
    ds = sorted({r[0] for r in rows})
    print(f"designs read {designs}; designs with a row > {a.limit}mm: {len(ds)}; pieces {len(rows)}")
    print(f"top needle segments in rows > {a.seg_limit}mm: {len(seg_over)}; longest top segment {max(longest) if longest else 0:.3f}mm")
    for r in seg_over[:20]:
        print("seg_over\t" + "\t".join(map(str, r)))
    for r in rows:
        print("\t".join(map(str, r)))


if __name__ == "__main__":
    main()
