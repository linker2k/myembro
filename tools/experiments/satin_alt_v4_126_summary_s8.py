#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt run126s8 (v4: JUDGEALL + GAPRATIO + SPLIT + MAXW=10): OFF (main) vs ON per design, plus a total row.

usage: satin_alt_v4_126_summary_s8.py <run-dir> <gate.json> <ids.txt> <out.tsv>
run-dir: main-mode SatinAltMeasure with SATIN_ALT_PIECES=1 SATIN_ALT_CAPTUREREJ=1 (<id>.json, <id>-OFF/ON.pieces.json).
gate.json: SatinAltMeasure gatecheck on the run's PES (cell05_max, same_point_max, max_stitch_mm); blockers from the run JSON.
Columns per mode (off_/on_):
  satin_mm2, satin_parts       satin area (thread lines of satin parts) and parts, main-mode definition
  thread_mm2                   area covered by all thread lines (0.2mm half-width), mm²
  needles                      needle segments (STITCH→STITCH and JUMP end→STITCH, zero length excluded)
  lt05_ratio / lt1_ratio       share of needle segments < 0.5mm / < 1.0mm (exclusive)
  median_mm                    median needle segment length
  per_cm2                      needles / thread_mm2 × 100
  satin_top_max_mm             ON only: longest top-satin segment (len_log, pieces not denied by renderSimple)
  cell05_max, same_point_max, max_stitch_mm (gate), blockers (run)
  denied_mirror/travel/coverage/mixed  ON renderSimple rule denials (v3_log)
source_run = directory the design JSON resolves to (a merged dir of symlinks gives the original run).
Designs in ids.txt without a run JSON are listed as failed. Total row: sums; ratios/median over all needles are
needle-weighted (median = mean of design medians, marked); gate items = worst design. Refuses to overwrite.
"""
import json, sys
from pathlib import Path


def main():
    run, gatef, idsf, out = map(Path, sys.argv[1:5])
    if out.exists():
        sys.exit(f"refusing to overwrite {out}")
    gate = {r["id"]: r for r in json.loads(gatef.read_text())} if gatef.exists() else {}
    ids = idsf.read_text().split()
    cols = ["design", "source_run"]
    for m in ("off", "on"):
        cols += [f"{m}_{k}" for k in ("satin_mm2", "satin_parts", "thread_mm2", "needles", "lt05_ratio", "lt1_ratio", "median_mm",
                                     "per_cm2", "cell05_max", "same_point_max", "max_stitch_mm", "blockers")]
    cols += ["on_satin_top_max_mm", "denied_mirror", "denied_travel", "denied_coverage", "denied_mixed"]
    rows, failed = [], []
    for i in sorted(ids):
        f = run / f"{i}.json"
        if not f.exists() or not (run / f"{i}-ON.pieces.json").exists():
            failed.append(i); continue
        r = json.loads(f.read_text()); row = {"design": i, "source_run": f.resolve().parent.name}
        for m, M in (("off", "OFF"), ("on", "ON")):
            p = json.loads((run / f"{i}-{M}.pieces.json").read_text()); a = p["all"]; t = r[M]["thread_area_mm2"]
            g = gate.get(i, {}).get(M, {})
            row.update({f"{m}_satin_mm2": r[M]["satin_area_mm2"], f"{m}_satin_parts": r[M]["satin_parts"], f"{m}_thread_mm2": t,
                        f"{m}_needles": a["n"], f"{m}_lt05": a["lt05"], f"{m}_lt1": a["lt1"],
                        f"{m}_lt05_ratio": round(a["lt05"] / a["n"], 4) if a["n"] else 0, f"{m}_lt1_ratio": round(a["lt1"] / a["n"], 4) if a["n"] else 0,
                        f"{m}_median_mm": a["median_mm"], f"{m}_per_cm2": round(a["n"] / t * 100, 1) if t else 0,
                        f"{m}_cell05_max": g.get("cell05_max", ""), f"{m}_same_point_max": g.get("same_point_max", ""),
                        f"{m}_max_stitch_mm": g.get("max_stitch_mm", ""), f"{m}_blockers": r[M]["blockers"]})
            if M == "ON":
                log = p.get("v3_log", []); denied = {l.split("\t")[1] for l in log if "\t" in l}
                last = {}
                for l in p.get("len_log", []):
                    k, top, *_ = l.split("\t"); last[k] = float(top)
                row["on_satin_top_max_mm"] = max((v for k, v in last.items() if k not in denied), default=0.0)
                for rule in ("mirror", "travel", "coverage", "mixed"):
                    row[f"denied_{rule}"] = len({l.split("\t")[1] for l in log if l.startswith(rule + "\t")})
        rows.append(row)
    tot = {"design": f"TOTAL ({len(rows)})"}
    for c in cols[2:]:
        vals = [r[c] for r in rows if isinstance(r.get(c), (int, float))]
        if not vals:
            tot[c] = ""
        elif c.endswith(("cell05_max", "same_point_max", "max_stitch_mm", "top_max_mm")):
            tot[c] = max(vals)
        elif c.endswith("_ratio"):
            m, k = c.split("_")[0], c.split("_")[1]
            tot[c] = round(sum(r[f"{m}_{k}"] for r in rows) / sum(r[f"{m}_needles"] for r in rows), 4)
        elif c.endswith("_median_mm"):
            tot[c] = f"{sum(vals) / len(vals):.3f} (mean of medians)"
        elif c.endswith("_per_cm2"):
            m = c.split("_")[0]
            tot[c] = round(sum(r[f"{m}_needles"] for r in rows) / sum(r[f"{m}_thread_mm2"] for r in rows) * 100, 1)
        else:
            tot[c] = round(sum(vals), 2)
    with out.open("w") as fh:
        fh.write("\t".join(cols) + "\n")
        for r in rows + [tot]:
            fh.write("\t".join(str(r.get(c, "")) for c in cols) + "\n")
    print("\n".join(f"{c}\t{tot[c]}" for c in cols[2:]))
    src = {}
    for r in rows: src[r["source_run"]] = src.get(r["source_run"], 0) + 1
    print("source_run " + " ".join(f"{k}={v}" for k, v in sorted(src.items())))
    print(f"designs {len(rows)}; failed {len(failed)}: {' '.join(failed)}")


if __name__ == "__main__":
    main()
