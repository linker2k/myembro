#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt v4: per source piece table from `SatinAltMeasure coverage` (<id>.cov4.json, SATIN_ALT_JUDGEALL=1).

usage: python3 tools/experiments/satin_alt_v4_cov_tsv.py <run-dir> <out.tsv>
Rows: every OFF fill piece main sews as satin (origin main) or that v4 sews / SIMPLE accepted (origin new).
uncovered_off_pct = main's RegionSatin over the source piece (origin main only); uncovered_v4_pct = v4 satin over the
source piece (verdict satin only); thread line 0.4mm. Refuses to overwrite.
"""
import json, sys
from collections import Counter
from pathlib import Path

run, out = Path(sys.argv[1]), Path(sys.argv[2])
if out.exists():
    sys.exit(f"refusing to overwrite {out}")
rows = []
for f in sorted(run.glob("*.cov4.json")):
    d = json.loads(f.read_text())
    src = d["src"]
    c = Counter((x["origin"], x["verdict"]) for x in src)
    area = lambda o, v: sum(x["area_src"] for x in src if x["origin"] == o and x["verdict"] == v)
    sat = [x for x in src if x["verdict"] == "satin"]
    print(f"{d['id']}: main→satin {c['main','satin']} ({area('main','satin'):.1f} mm²), main→tatami {c['main','tatami']} ({area('main','tatami'):.1f}), "
          f"new→satin {c['new','satin']} ({area('new','satin'):.1f}), new→tatami {c['new','tatami']} ({area('new','tatami'):.1f}); "
          f"max v4 uncovered {max((1 - x['cov'] for x in sat), default=0):.2%}; "
          f"main pieces >1% under OFF {sum(1 for x in src if x['origin'] == 'main' and x['uncovered_off'] > 0.01)}/{c['main','satin'] + c['main','tatami']}")
    for x in src:
        rows.append([d["id"], x["color"], f"{x['px']:.0f}", f"{x['py']:.0f}", f"{x['area_src']:.3f}", x["origin"], x["verdict"],
                     "" if x["uncovered_off"] is None else f"{x['uncovered_off'] * 100:.3f}",
                     f"{(1 - x['cov']) * 100:.3f}" if x["verdict"] == "satin" else "",
                     "" if x["engine_cov"] is None else f"{(1 - x['engine_cov']) * 100:.3f}", x["reason"]])
out.write_text("design\tcolor\tpx\tpy\tarea_src_mm2\torigin\tverdict\tuncovered_off_pct\tuncovered_v4_pct\tengine_uncovered_pct\treason\n"
               + "".join("\t".join(r) + "\n" for r in rows))
print(out, len(rows), "rows")
print("reasons:", Counter(r[10].split(":")[0] if not r[10].startswith("rejected") else "rejected: " + r[10][10:].split(";")[0][:40] for r in rows).most_common(8))
