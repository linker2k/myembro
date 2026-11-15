#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt: pieces whose result changes when SATIN_ALT_GAPRATIO=1 (D4 piece ratio instead of the 0mm² gap test).

usage: satin_alt_gapratio_diff.py <out.tsv> <before.cov4.json> <after.cov4.json> [<before> <after> ...] [--rejcov <dir>]
Both runs are `SatinAltMeasure coverage` with the same v4 switches; only SATIN_ALT_GAPRATIO differs.
A piece = an attempts key (centroid mm + area). Status per run: attempts status/reason (accepted/rejected) and the final
verdict from src (satin/tatami, matched by px,py within 8px; pieces SIMPLE accepted but a renderSimple rule denied show
the v3_log rule). Uncovered % (D4: source piece denominator, 0.2mm half-width thread): after = 1 - src cov of a satin
piece; before for built-and-rejected pieces from the rejcov table (best built variant), when given.
Writes only changed pieces. Refuses to overwrite.
"""
import argparse, json, sys
from pathlib import Path


def load(p):
    d = json.loads(Path(p).read_text())
    att = {a["key"]: a for a in d.get("attempts", [])}
    denied = {}
    for line in d.get("v3_log", []):
        f = line.split("\t")
        if len(f) >= 2:
            denied.setdefault(f[1], f[0])
    return d, att, denied


def final(d, a):
    for s in d["src"]:
        if abs(s["px"] - a["px"]) <= 8 and abs(s["py"] - a["py"]) <= 8:
            return s
    return None


def state(d, att, denied, k):
    a = att.get(k)
    if a is None:
        return "not tried", None, ""
    s = final(d, a)
    if a["status"] != "accepted":
        return "rejected", s, a["reason"]
    if k in denied:
        return f"denied:{denied[k]}", s, ""
    return ("satin" if s is None or s["verdict"] == "satin" else s["verdict"]), s, ""


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("out", type=Path); ap.add_argument("pairs", nargs="+"); ap.add_argument("--rejcov", type=Path)
    a = ap.parse_args()
    if a.out.exists():
        sys.exit(f"refusing to overwrite {a.out}")
    if len(a.pairs) % 2:
        sys.exit("before/after files come in pairs")
    rows = []
    for b, f in zip(a.pairs[::2], a.pairs[1::2]):
        db, ab, nb = load(b); df, af, nf = load(f)
        rc = {}
        if a.rejcov:
            p = a.rejcov / f"{db['id']}.rejcov.json"
            if p.exists():
                rc = {r["key"]: r for r in json.loads(p.read_text())["rows"]}
        for k in sorted(set(ab) | set(af)):
            sb, srcb, rb = state(db, ab, nb, k); sf, srcf, rf = state(df, af, nf, k)
            if sb == sf:
                continue
            x = af.get(k) or ab.get(k)
            src = srcf or srcb
            ub = rc.get(k, {}).get("uncovered_pct")
            if ub is None and srcb is not None and sb == "satin" and srcb.get("cov") is not None:
                ub = round((1 - srcb["cov"]) * 100, 3)
            uf = round((1 - srcf["cov"]) * 100, 3) if srcf is not None and srcf.get("cov") is not None and sf == "satin" else None
            if uf is None and sf.startswith("denied:coverage"):
                uf = next((round((1 - float(l.split("\t")[2])) * 100, 3) for l in df["v3_log"] if l.startswith("coverage\t" + k)), None)
            if uf is None and sf == "rejected" and "uncovered " in rf:
                uf = float(rf.split("uncovered ")[1].split("%")[0])
            rows.append((db["id"], src["color"] if src else "", x["px"], x["py"], k.split(",")[2], src["origin"] if src else "new",
                         sb, rb[:70], "" if ub is None else ub, sf, rf[:70], "" if uf is None else uf))
    with a.out.open("w") as fh:
        fh.write("design\tcolor\tpx\tpy\tarea\torigin\tbefore\tbefore_reason\tbefore_uncovered_pct\tafter\tafter_reason\tafter_uncovered_pct\n")
        for r in rows:
            fh.write("\t".join(str(v) for v in r) + "\n")
    for r in rows:
        print(f"{r[0]}\t{r[1]}\tpx {r[2]:.0f} py {r[3]:.0f}\t{r[4]}mm²\t{r[6]} → {r[9]}\tunc {r[8]} → {r[11]}\t{(r[7] or r[10])[:60]}")
    print(f"changed pieces {len(rows)}; to satin {sum(r[9] == 'satin' for r in rows)}; from satin {sum(r[6] == 'satin' for r in rows)}")


if __name__ == "__main__":
    main()
