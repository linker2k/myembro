#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt: totals over a per-case SatinAltMeasure run (one <id>.json per case).

usage: python3 tools/experiments/satin_alt_summary.py <run-dir> <results.json out> [--top 10]
Prints the totals table (OFF→ON), designs changed/better/worse per metric, the count of designs with a 0.5mm cell
≥ 16 penetrations (AGENTS.md P7 warning level), and the --top designs whose same-colour jump count (SE400 hand cuts)
changed most (ties: jump length change). Writes the combined rows to <results.json out>.
"""
import argparse, json
from pathlib import Path

KEYS = ["same_color_jumps", "jump_len_mm", "lock_sites", "satin_area_mm2", "short_lt_05mm", "outside_mm2",
        "uncovered_mm2", "cell05_max", "blockers", "mirror_same", "mirror_pairs"]
WARN = 16  # AGENTS.md P7: 16–30 penetrations in a 0.5mm cell = warning


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("run", type=Path); ap.add_argument("out", type=Path); ap.add_argument("--top", type=int, default=10)
    a = ap.parse_args()
    rows = [json.loads(p.read_text()) for p in sorted(a.run.glob("*.json")) if p.name != "results.json"]
    rows = [r for r in rows if "OFF" in r and "ON" in r]
    a.out.parent.mkdir(parents=True, exist_ok=True)
    a.out.write_text(json.dumps(rows, indent=1, ensure_ascii=False) + "\n")
    print(f"designs {len(rows)}")
    print("| metric | OFF total | ON total | designs changed | ON better | ON worse |")
    print("|---|---|---|---|---|---|")
    higher_better = {"satin_area_mm2", "mirror_same"}
    for k in KEYS:
        off = sum(r["OFF"].get(k, 0) for r in rows); on = sum(r["ON"].get(k, 0) for r in rows)
        ch = [r for r in rows if r["OFF"].get(k, 0) != r["ON"].get(k, 0)]
        better = sum((r["ON"].get(k, 0) > r["OFF"].get(k, 0)) == (k in higher_better) for r in ch)
        print(f"| {k} | {round(off, 1)} | {round(on, 1)} | {len(ch)} | {better} | {len(ch) - better} |")
    for m in ("OFF", "ON"):
        print(f"{m}: designs with a 0.5mm cell >= {WARN}: {sum(r[m]['cell05_max'] >= WARN for r in rows)}; "
              f"designs with blockers: {sum(r[m]['blockers'] > 0 for r in rows)}")
    newly = [r["id"] for r in rows if r["ON"]["cell05_max"] >= WARN > r["OFF"]["cell05_max"]]
    print("newly >= 16 under ON:", newly)
    worse_j = [(r["id"], r["OFF"]["same_color_jumps"], r["ON"]["same_color_jumps"]) for r in rows if r["ON"]["same_color_jumps"] > r["OFF"]["same_color_jumps"]]
    print("jumps worse under ON:", worse_j)
    top = sorted(rows, key=lambda r: (abs(r["ON"]["same_color_jumps"] - r["OFF"]["same_color_jumps"]),
                                      abs(r["ON"]["jump_len_mm"] - r["OFF"]["jump_len_mm"])), reverse=True)[:a.top]
    print("top:", ",".join(r["id"] for r in top))
    for r in top:
        print(f"  {r['id']}: jumps {r['OFF']['same_color_jumps']}→{r['ON']['same_color_jumps']}, "
              f"jump mm {r['OFF']['jump_len_mm']}→{r['ON']['jump_len_mm']}, satin {r['OFF']['satin_area_mm2']}→{r['ON']['satin_area_mm2']}")


if __name__ == "__main__":
    main()
