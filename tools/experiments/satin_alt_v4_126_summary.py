#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt: v2 (SIMPLE v2 126 run) vs v4 (judge-all) per design, one TSV row each plus a total row.

usage: satin_alt_v4_126_summary.py <v2-results.json> <v4-run-dir> <v4-cov-dir> <gate-v2.json> <gate-v4.json> <out.tsv>
  v2-results.json  docs/experiments/satin-alt/results-126-simple-v2.json (ON = v2, OFF = main)
  v4-run-dir       main-mode run (SATIN_ALT_JUDGEALL=1): <id>.json
  v4-cov-dir       coverage-mode run, same switches: <id>.cov4.json (src rows + attempts)
  gate-*.json      SatinAltMeasure gatecheck on the saved PES (cell05_max, same_point_max = most needles in a row at one
                   point (P5), max_stitch_mm); blockers come from the run JSON (writeChecked, design hoop)
Reverted-to-fill pieces in v4, one reason per piece:
  one_stroke / band / cover_gap = SIMPLE rejected the piece; the reason string lists every tried variant, the piece is
    counted under the first failing check in this order: one-stroke, band, coverage gap ("coverage gap", "outside",
    or accepted by SIMPLE but then refused by generateRegion's coverage check);
  pct1 / mixed / guard = accepted by SIMPLE, then renderSimple rule (c) D4 1%, (d) D5 mixed space, (a)/(b) mirror/travel.
  other = SIMPLE returned no satin without a logged reason (no centreline, no rungs, FillToSatin failure, fork build
    failure); the engine logs nothing for these exits.
tried_v4 = pieces in the coverage run's attempts list; it misses pieces denied in an earlier renderSimple round
    (renderSimple resets pieceLog before the harness copies it), so it is a lower bound.
main_satin = pieces main (10/24 RegionSatin) sews as satin; their v4 result satin/tatami.
Refuses to overwrite the output.
"""
import json, sys
from pathlib import Path


def cat(reason: str) -> str:
    r = reason
    if r == "satin":
        return "satin"
    if r.startswith("denied:coverage"):
        return "pct1"
    if r.startswith("denied:mixed"):
        return "mixed"
    if r.startswith("denied:guard"):
        return "guard"
    if r.startswith("accepted, then coverage check"):
        return "cover_gap"
    if "one-stroke" in r:
        return "one_stroke"
    if "band" in r:
        return "band"
    if "coverage gap" in r or "outside" in r:
        return "cover_gap"
    return "other"


CATS = ["one_stroke", "band", "cover_gap", "pct1", "mixed", "guard", "other"]


def main():
    v2f, runD, covD, g2f, g4f, out = sys.argv[1:7]
    out = Path(out)
    if out.exists():
        sys.exit(f"refusing to overwrite {out}")
    v2 = {r["id"]: r for r in json.loads(Path(v2f).read_text())}
    g2 = {r["id"]: r for r in json.loads(Path(g2f).read_text())}
    g4 = {r["id"]: r for r in json.loads(Path(g4f).read_text())}
    cols = (["design", "satin_mm2_main", "satin_mm2_v2", "satin_mm2_v4", "satin_parts_v2", "satin_parts_v4",
             "main_satin_pieces", "main_satin_v4_satin", "main_satin_v4_tatami", "tried_v4", "satin_v4"]
            + [f"to_fill_{c}" for c in CATS]
            + [f"{m}_{k}" for k in ("travel_outside_mm", "travel_uncovered_mm", "strict_jumps") for m in ("main", "v2", "v4")]
            + [f"{m}_{k}" for k in ("cell05_max", "same_point_max", "max_stitch_mm", "blockers") for m in ("v2", "v4")])
    rows = []
    for f in sorted(Path(runD).glob("*.json")):
        if f.name == "results.json":
            continue
        r4 = json.loads(f.read_text())
        if "ON" not in r4:
            continue
        i = r4["id"]; r2 = v2.get(i)
        cf = Path(covD) / f"{i}.cov4.json"
        cov = json.loads(cf.read_text()) if cf.exists() else None
        row = {"design": i, "satin_mm2_main": r4["OFF"]["satin_area_mm2"], "satin_mm2_v4": r4["ON"]["satin_area_mm2"],
               "satin_parts_v4": r4["ON"]["satin_parts"], "main_satin_pieces": r4["OFF"]["satin_parts"],
               "satin_mm2_v2": r2["ON"]["satin_area_mm2"] if r2 else "", "satin_parts_v2": r2["ON"]["satin_parts"] if r2 else ""}
        if cov:
            n = {c: 0 for c in CATS}
            seen = set()
            for s in cov["src"]:
                c = cat(s["reason"])
                if s["origin"] == "main":
                    row["main_satin_v4_satin"] = row.get("main_satin_v4_satin", 0) + (s["verdict"] == "satin")
                    row["main_satin_v4_tatami"] = row.get("main_satin_v4_tatami", 0) + (s["verdict"] != "satin")
                if s["verdict"] != "satin":
                    n[c if c in n else "other"] += 1
                seen.add((round(s["px"]), round(s["py"])))
            # Rejected attempts not already in src (pieces main sews as tatami that SIMPLE refused).
            for a in cov.get("attempts", []):
                if a["status"] == "rejected" and not any(abs(a["px"] - x) <= 8 and abs(a["py"] - y) <= 8 for x, y in seen):
                    n[cat("rejected: " + a["reason"])] += 1
            row.update({f"to_fill_{c}": v for c, v in n.items()})
            row["tried_v4"] = len(cov.get("attempts", []))
            row["satin_v4"] = sum(s["verdict"] == "satin" for s in cov["src"])
            row.setdefault("main_satin_v4_satin", 0); row.setdefault("main_satin_v4_tatami", 0)
        for k in ("travel_outside_mm", "travel_uncovered_mm", "strict_jumps"):
            row[f"main_{k}"] = r4["OFF"][k]; row[f"v4_{k}"] = r4["ON"][k]; row[f"v2_{k}"] = r2["ON"][k] if r2 else ""
        for m, g in (("v2", g2), ("v4", g4)):
            on = g.get(i, {}).get("ON", {})
            for k in ("cell05_max", "same_point_max", "max_stitch_mm"):
                row[f"{m}_{k}"] = on.get(k, "")
        # Blockers from the run's own PesWriter.writeChecked (design hoop); the saved PES carry a 130x180 header, so
        # gatecheck blockers there are a hoop-header artefact (OFF shows the same 20).
        row["v4_blockers"] = r4["ON"]["blockers"]; row["v2_blockers"] = r2["ON"]["blockers"] if r2 else ""
        rows.append(row)
    tot = {"design": f"TOTAL ({len(rows)})"}
    for c in cols[1:]:
        vals = [r.get(c) for r in rows if isinstance(r.get(c), (int, float))]
        if not vals:
            tot[c] = ""
        elif c.endswith(("cell05_max", "same_point_max", "max_stitch_mm")):
            tot[c] = max(vals)  # gate items: worst design
        else:
            tot[c] = round(sum(vals), 2)
    with out.open("w") as fh:
        fh.write("\t".join(cols) + "\n")
        for r in rows + [tot]:
            fh.write("\t".join(str(r.get(c, "")) for c in cols) + "\n")
    print("\n".join(f"{c}\t{tot[c]}" for c in cols[1:]))
    missing = [r["design"] for r in rows if "tried_v4" not in r]
    print(f"designs {len(rows)}; without coverage-mode rows: {len(missing)}")


if __name__ == "__main__":
    main()
