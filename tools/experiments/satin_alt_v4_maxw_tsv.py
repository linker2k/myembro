#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt D10: satin width limit sweep (SATIN_ALT_MAXW), one row per design and width.

usage: satin_alt_v4_maxw_tsv.py <out.tsv> <run-dir>... [--crops <dir>]
Each run dir: main-mode SatinAltMeasure run with SATIN_ALT_PIECES=1 SATIN_ALT_CAPTUREREJ=1 (<id>.json, <id>-OFF/ON.pieces.json,
<id>-ON-wide-<n>.png) and gatecheck output gate.json. The first run dir is the reference for new_satin_vs_ref (normally 6mm).
Columns:
  satin_mm2           ON satin area (thread lines of satin parts ∩ all thread, main-mode definition)
  satin_parts         ON satin parts
  new_satin_vs_off    ON satin parts whose OFF part (same piece key) is not satin
  new_satin_vs_ref    ON satin parts not satin in the reference run
  wide_satin          ON satin parts with max width (2 × inscribed radius) > 6.0mm
  lt05 / lt1 / median / max  ON needle segments (STITCH→STITCH and JUMP end→STITCH, zero length excluded), whole design;
                      satin_* the same on satin parts only; off_lt05 for OFF
  cell05_max, same_point_max, max_stitch_mm, blockers  SewoutCheck (gatecheck on the run's PES; blockers from the run)
  reject_uncovered    SIMPLE attempts rejected with "uncovered" (D4 ratio in NarrowSatin.checked, > 1%)
  denied_coverage     renderSimple rule (c) denials (D4 on finished stitches)
--crops copies <id>-ON-wide-<n>.png as satin-alt-v4-maxw<w>-<id>-wide-<n>.png (refuses to overwrite).
"""
import argparse, json, shutil, sys
from pathlib import Path


def pieces(d: Path, i: str, mode: str):
    f = d / f"{i}-{mode}.pieces.json"
    return json.loads(f.read_text()) if f.exists() else None


def ratio(s, k):
    return round(s[k] / s["n"], 4) if s["n"] else 0.0


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("out", type=Path); ap.add_argument("runs", type=Path, nargs="+"); ap.add_argument("--crops", type=Path)
    a = ap.parse_args()
    if a.out.exists():
        sys.exit(f"refusing to overwrite {a.out}")
    ref = a.runs[0]
    cols = ["design", "maxw_mm", "satin_mm2", "satin_parts", "new_satin_vs_off", "new_satin_vs_ref", "wide_satin",
            "lt05_ratio", "lt1_ratio", "median_mm", "max_mm", "satin_lt05_ratio", "satin_max_mm", "off_lt05_ratio",
            "cell05_max", "same_point_max", "max_stitch_mm", "blockers", "reject_uncovered", "denied_coverage", "crops"]
    rows = []
    for d in a.runs:
        gate = {r["id"]: r for r in json.loads((d / "gate.json").read_text())} if (d / "gate.json").exists() else {}
        for f in sorted(d.glob("*.json")):
            if f.name.endswith(".pieces.json") or f.name in ("results.json", "gate.json"):
                continue
            r = json.loads(f.read_text()); i = r["id"]
            on, off, rf = pieces(d, i, "ON"), pieces(d, i, "OFF"), pieces(ref, i, "ON")
            if on is None:
                continue
            sat = {p["key"] for p in on["parts"] if p["method"] == "SATIN"}
            offm = {p["key"]: p["method"] for p in (off or {"parts": []})["parts"]}
            refs = {p["key"] for p in rf["parts"] if p["method"] == "SATIN"} if rf else set()
            g = gate.get(i, {}).get("ON", {})
            crops = []
            for c in on["crops"]:
                crops.append(f"{c['png']}@{c['px']:.0f},{c['py']:.0f}w{c['max_width_mm']}")
                if a.crops:
                    dst = a.crops / f"satin-alt-v4-maxw{on['satin_max_mm']:g}-{i}-{c['png'].removeprefix(i + '-ON-')}"
                    if not dst.exists():
                        shutil.copyfile(d / c["png"], dst)
            rows.append({
                "design": i, "maxw_mm": on["satin_max_mm"], "satin_mm2": r["ON"]["satin_area_mm2"], "satin_parts": r["ON"]["satin_parts"],
                "new_satin_vs_off": sum(offm.get(k) not in (None, "SATIN") for k in sat), "new_satin_vs_ref": len(sat - refs) if rf else "",
                "wide_satin": on["wide_satin"], "lt05_ratio": ratio(on["all"], "lt05"), "lt1_ratio": ratio(on["all"], "lt1"),
                "median_mm": on["all"]["median_mm"], "max_mm": on["all"]["max_mm"], "satin_lt05_ratio": ratio(on["satin"], "lt05"),
                "satin_max_mm": on["satin"]["max_mm"], "off_lt05_ratio": ratio(off["all"], "lt05") if off else "",
                "cell05_max": r["ON"]["cell05_max"], "same_point_max": g.get("same_point_max", ""), "max_stitch_mm": g.get("max_stitch_mm", ""),
                "blockers": r["ON"]["blockers"],
                "reject_uncovered": sum(x["status"] == "rejected" and "uncovered" in x["reason"] for x in on.get("attempts", [])),
                "denied_coverage": sum(l.startswith("coverage") for l in on.get("v3_log", [])), "crops": ";".join(crops)})
    rows.sort(key=lambda r: (r["design"], r["maxw_mm"]))
    with a.out.open("w") as fh:
        fh.write("\t".join(cols) + "\n")
        for r in rows:
            fh.write("\t".join(str(r[c]) for c in cols) + "\n")
    for r in rows:
        print("\t".join(str(r[c]) for c in cols[:-1]))


if __name__ == "__main__":
    main()
