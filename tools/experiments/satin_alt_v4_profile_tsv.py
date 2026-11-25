#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""exp/satin-alt D11 (2026-11-25) step 1: where the app-default render (VectorArt.renderApp) spends its time.

usage: satin_alt_v4_profile_tsv.py <out.tsv> <design>=<jfr-text>,<rendertime-log>[,<debug-log>] ...
jfr-text: `jfr print --events jdk.ExecutionSample --stack-depth 2048 <design>.jfr` of
  SatinAltMeasure rendertime <svg> <out> <design> APP, run with
  -XX:StartFlightRecording:settings=profile (Java samples every 10–20 ms) -XX:FlightRecorderOptions:stackdepth=2048.
rendertime-log: its stdout (RENDERMARK lines = epoch ms of each render inside renderSimple, GUARDEND = end).
debug-log (optional): the same command with NARROW_SATIN_DEBUG=1 (separate run; counts only, its timing is not used).

Windows: render k (OFF / ON round) = between its RENDERMARK start and end; guard after render k = from its end to the
next render start (or GUARDEND) = renderSimple's own rules (a)–(d) and part geometry. Samples outside the windows
(JVM start, SVG parse, PES write) are dropped.
Stage of a sample = deepest frame of the stage list below on its stack (method name match); est_ms = window wall ms
× stage samples / window samples (sampling estimate, not a timer). jts_* = samples whose stack also holds a JTS
overlay / union / buffer frame (org.locationtech.jts.operation.{overlayng,overlay,union,buffer}).
Refuses to overwrite.
"""
import re, sys, time
from datetime import datetime
from pathlib import Path

NS = "io.github.linker2k.myembro.engine."
# (label, frame prefix after NS), deepest match wins; order only breaks ties on one frame.
STAGES = [
    ("satin:centerline trace (centerlines)", "inkstitch.svg.NarrowSatin.centerlines"),
    ("satin:one-stroke test (simpleChain)", "inkstitch.svg.NarrowSatin.simpleChain"),
    ("satin:rungs", "inkstitch.svg.NarrowSatin.rungs"),
    ("satin:fill-to-satin sections", "inkstitch.elements.utils.FillToSatin.convert"),
    ("satin:routing + satin stitches (routings)", "inkstitch.svg.NarrowSatin.routings"),
    ("satin:routing + satin stitches (routings)", "inkstitch.svg.NarrowSatin.joinRouted"),
    ("satin:outside check (outsideLengthMm)", "inkstitch.svg.NarrowSatin.outsideLengthMm"),
    ("satin:candidate pattern (candidatePattern)", "inkstitch.svg.NarrowSatin.candidatePattern"),
    ("satin:D4 coverage (gapRatioRejects)", "inkstitch.svg.NarrowSatin.gapRatioRejects"),
    ("satin:row width (rowWidthRejects)", "inkstitch.svg.NarrowSatin.rowWidthRejects"),
    ("satin:band test (SatinBand)", "inkstitch.svg.SatinBand."),
    ("satin:pieceCoverage, measurement only (coverage)", "inkstitch.svg.NarrowSatin.coverage"),
    ("satin:Stats.record, measurement only", "inkstitch.svg.NarrowSatin$Stats.record"),
    ("satin:logLengths, measurement only", "inkstitch.svg.NarrowSatin.logLengths"),
    ("satin:other", "inkstitch.svg.NarrowSatin.satin"),
    ("render:tatami", "inkstitch.svg.VectorArt.render$tatamiGroups"),
    ("render:main RegionSatin", "inkstitch.svg.RegionSatin."),
    ("render:stitch plan (GeneratedPatternProcessor)", "inkstitch.stitch_plan.GeneratedPatternProcessor."),
    ("render:ON move checks (fix/cover)", "inkstitch.svg.VectorArt.render$fix"),
    ("render:ON move checks (fix/cover)", "inkstitch.svg.VectorArt.render$cover"),
    ("render:PES gate inside render (writeChecked)", "io.PesWriter.writeChecked"),
    ("render:classify/widths", "inkstitch.svg.StitchTypeRule.widths"),
    ("render:classify/widths", "inkstitch.svg.VectorArt$Rules.classify"),
    ("render:other", "inkstitch.svg.VectorArt.render"),
    ("guard:(b) fill travel cover (uncoveredFillTravel)", "inkstitch.svg.NarrowSatin.uncoveredFillTravel"),
    ("guard:(c) D4 coverage (sourceCoverage)", "inkstitch.svg.NarrowSatin.sourceCoverage"),
    ("guard:(c) needle lines (needleLinesMm)", "inkstitch.svg.NarrowSatin.needleLinesMm"),
    ("guard:(d) mixed space (mixedSpaces)", "inkstitch.svg.NarrowSatin.mixedSpaces"),
    ("guard:part geometry (PolygonRegion.fromPaths)", "geometry.PolygonRegion.fromPaths"),
    ("guard:other", "inkstitch.svg.NarrowSatin.renderSimple"),
]
JTS = re.compile(r"org\.locationtech\.jts\.operation\.(overlayng|overlay|union|buffer)\.")
FRAME = re.compile(r"^\s+([\w.$]+)\(")


def samples(path):
    """(epoch ms, [frames innermost first])"""
    t = None; frames = []; inside = False
    for line in open(path):
        if line.startswith("  startTime = "):
            m = re.match(r"  startTime = (\d+:\d+:\d+\.\d+) \((\d+-\d+-\d+)\)", line)
            dt = datetime.strptime(m.group(2) + " " + m.group(1), "%Y-%m-%d %H:%M:%S.%f")
            t = time.mktime(dt.timetuple()) * 1000 + dt.microsecond / 1000
        elif line.startswith("  stackTrace = ["):
            inside = True; frames = []
        elif inside and line.startswith("  ]"):
            inside = False; yield t, frames
        elif inside:
            m = FRAME.match(line)
            if m: frames.append(m.group(1))


def stage(frames):
    for f in frames:  # innermost first: first stage frame = deepest
        if f.startswith(NS):
            name = f[len(NS):]
            for label, pre in STAGES:
                if name.startswith(pre) and (len(name) == len(pre) or not name[len(pre)].isalnum() or pre.endswith(".")):
                    if label.startswith("guard:") and any(x.startswith(NS + "inkstitch.svg.VectorArt.render") for x in frames):
                        if label == "guard:(c) needle lines (needleLinesMm)": return "satin:D4 needle lines (needleLinesMm)"
                        continue
                    return label
    return "outside engine stages"


def main():
    out = Path(sys.argv[1])
    if out.exists():
        sys.exit(f"refusing to overwrite {out}")
    rows = []
    for arg in sys.argv[2:]:
        design, files = arg.split("=", 1); files = files.split(",")
        marks = []; end = None
        for l in open(files[1]):
            f = l.rstrip("\n").split("\t")
            if f[0] == "RENDERMARK": marks.append((int(f[2]), f[3], int(f[4]), int(f[5]), f[7:]))
            if f[0] == "GUARDEND": end = int(f[1])
        wins = []
        for i, (k, mode, s0, s1, extra) in enumerate(marks):
            wins.append((f"render {k} {mode}", s0, s1, extra))
            nxt = marks[i + 1][2] if i + 1 < len(marks) else end
            wins.append((f"guard after render {k}", s1, nxt, []))
        agg = {}; nwin = {w[0]: 0 for w in wins}
        for t, fr in samples(files[0]):
            w = next((w for w in wins if w[1] <= t < w[2]), None)
            if w is None: continue
            nwin[w[0]] += 1
            st = stage(fr); a = agg.setdefault((w[0], st), [0, 0]); a[0] += 1; a[1] += bool(any(JTS.match(x) for x in fr))
        tot_ms = end - marks[0][2]
        for name, s0, s1, extra in wins:
            ms = s1 - s0; n = nwin[name]
            rows.append((design, name, "(window total)", n, ms, "", "", " ".join(extra)))
            for (wn, st), (c, j) in sorted(agg.items(), key=lambda kv: -kv[1][0]):
                if wn != name: continue
                rows.append((design, name, st, c, round(ms * c / n) if n else 0, j, round(ms * j / n) if n else 0, ""))
        # Whole renderApp, by stage over all windows.
        allw = sum(nwin.values()); by = {}
        for (wn, st), (c, j) in agg.items():
            b = by.setdefault(st, [0, 0]); b[0] += c; b[1] += j
        rows.append((design, "renderApp total", "(window total)", allw, tot_ms, "", "", f"renders={len(marks)}"))
        for st, (c, j) in sorted(by.items(), key=lambda kv: -kv[1][0]):
            rows.append((design, "renderApp total", st, c, round(tot_ms * c / allw), j, round(tot_ms * j / allw), f"share={c / allw:.3f}"))
        if len(files) > 2:
            txt = Path(files[2]).read_text()
            cnt = {"pieces offered (satin entry, after one-stroke test)": txt.count("satin entry widths"),
                   "one-stroke rejected": txt.count(" simple: "),
                   "variant attempts single (lines= rungs=)": len(re.findall(r" lines=\d+ rungs=", txt)),
                   "variant attempts forked (fork chains=)": txt.count(" fork chains="),
                   "variant no rungs / f2s fail": txt.count("no rungs") + txt.count("f2s fail"),
                   "row width rejects": txt.count(" row width "),
                   "band rejects": txt.count("not a band"),
                   "accepted variants": txt.count("variant phase=")}
            for k, v in cnt.items():
                rows.append((design, "counts (debug run, all renders)", k, v, "", "", "", ""))
    with out.open("w") as fh:
        fh.write("design\twindow\tstage\tsamples\test_ms\tjts_samples\tjts_est_ms\tnote\n")
        for r in rows: fh.write("\t".join(map(str, r)) + "\n")
    for r in rows: print("\t".join(map(str, r)))


if __name__ == "__main__":
    main()
