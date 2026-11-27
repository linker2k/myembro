# exp/satin-alt — narrow fill parts as variable-width satin (stage 1)

**Quality criteria (user, 2026-11-12, final; replace the earlier "priority 1: no extra same-colour jump"):** no thread
beyond the shape, no patchwork, left/right symmetry, 0 blockers, no new line exposed outside the block (travel inside
the shape/piece is allowed; across gaps jump + hand cut). Minimise jumps by order, entry/exit, direction and in-block
travel only; more jumps never send satin back to tatami. Stages 2–4 below were measured under the old jump priority.

Independent alternative to the Codex G2 design (the feat/fill-to-satin experiment code and docs were not read).
Switch: `VectorArt.render(..., narrowSatin = NarrowSatin.Experiment.ON)`; default `OFF` = main's output, byte-identical.
Code: `engine/.../inkstitch/svg/NarrowSatin.kt`, the switch in `VectorArt.render`, a copy of the verified port
`elements/utils/FillToSatin.kt` (e83b14e0, 161/161 against upstream). Measurement: `SatinAltMeasure` (test source set),
`tools/experiments/satin_alt_sheet.py`.

## 1. Survey of existing methods

| Method | What it does | Limits for automatic use | Source |
|---|---|---|---|
| Ink/Stitch `fill_to_satin` | Fill outline + **user-drawn rungs** → satin sections; the outline itself becomes the rails (variable width) | No rung inference; the user draws them | `lib/extensions/fill_to_satin.py` v3.3.0; port `FillToSatin.kt` |
| Ink/Stitch `stroke_to_satin` | Stroke path + width → constant-width rails | Constant width: spills over or leaves gaps when the source width varies | `lib/extensions/stroke_to_satin.py`; port `StrokeToSatin.kt` |
| Ink/Stitch `fill_to_stroke` | Fill → centerline via shapely `voronoi_diagram`, removes short dead ends (`threshold_mm` default 10) | Gives centerlines only, no width or satin | `lib/extensions/fill_to_stroke.py` |
| Ink/Stitch `auto_satin` | Routes satin sections with running underpaths, without trims inside a group | Needs sections as input | `lib/stitches/auto_satin.py`; port `AutoSatin.kt` |
| myembro `RegionSatin` (main) | Whole region → AutoTrace centerline → constant-width satin at the median width; rejected if any area is left uncovered | Used only when the whole piece is ≤ 6.0mm; constant width fails coverage on tapered shapes, which then fall back to tatami | `svg/RegionSatin.kt`, `StitchTypeRule.generateRegion` |
| Morphological opening (erode r, dilate r) | Separates parts that a disk of radius r cannot enter | Cut boundaries are circular arcs; corner bits of wide parts also show up as "narrow" | Serra, *Image Analysis and Mathematical Morphology* (1982); JTS `buffer` |
| Commercial auto-digitizers (PE-Design Auto Punch, Wilcom/Hatch) | Pick satin for narrow objects | Algorithm not public | **Unverified (미확인)**: no public documentation reviewed |

Known pitfall (from the task brief): a satin stitch joins the two rails with a straight line, so on concave shapes (a crescent) it crosses the empty space. At bends the stitch direction fans out.

## 2. Design (stage-1 prototype)

1. **Split narrow parts** (only for pieces that main sews as tatami): narrow = piece − opening(piece, r).
   r = `StitchTypeRule.SATIN_MAX_MM / 2` = 3.0mm (6.0mm = satin crossing p95 in the corpus; basis already in the code).
   Each narrow component is kept only if the shared `StitchTypeRule` itself calls it SATIN (median ≥ 1.0mm =
   Ink/Stitch `min_satin_stroke_width_mm`, elongation ≥ 2× its maximum width = existing policy value). Corner bits are
   short blobs, so they go back to tatami.
2. **Rung inference (new)**: AutoTrace centerline (the same tracer as `RegionSatin`). Every `RUNG_PITCH_MM` along it,
   a line perpendicular to the local tangent (±0.3mm chord) is clipped to the component; only the piece through the
   centerline point is used. Rungs longer than 6.0mm, or closer than 0.05mm to a kept rung, are dropped, so no rung
   crosses another.
3. **Variable-width satin**: rungs + component → `FillToSatin.convert` (upstream port) → `AutoSatin.route` with the
   app's default underlay (`SatinUnderlayPolicy` at the measured median width).
4. **Safety**: the component stays tatami if any needle segment leaves the component by more than
   `SatinCoverage.allowedDistanceMm` (0.27mm, the existing coverage tolerance). Pieces that main already wants as
   satin also try this variable-width satin first. These pieces still go through main's coverage rule (any uncovered
   area → tatami), unchanged.
5. **Travel inside the block** (final rule 2026-11-12, see "Quality criteria"): from the tatami end to each satin start, use a straight running travel (Ink/Stitch running
   defaults 2.5mm / 0.2mm) when that line lies inside the piece. Otherwise keep the normal jump. Satins are ordered
   nearest-first.

New numbers: `RUNG_PITCH_MM = 0.8` **unverified (미확인)**. The tangent chord ±0.3mm, the rung de-duplication distance
0.05mm and the 0.02mm rung overshoot are **unverified (미확인)** geometric tolerances, to be swept one at a time.

## 3. Results (stage 1)

Run: `./gradlew --max-workers=4 :engine:satinAltMeasure -PmeasureArgs="<sample-svg-dir> <out> <ids>"`, then
`python3 tools/experiments/satin_alt_sheet.py <out> ~/myembro-private/reports/satin-alt-01.png --copy-results docs/experiments/satin-alt/results-01.json`.
Metrics on the app's own pattern: jumps = same-colour JUMP moves between stitches; locks = 2 × stitch runs; satin
mm² = 0.4mm thread-line area of satin parts; outside mm² = thread area beyond the source footprint + 0.2mm (the edge
stitch's own half-width); gap mm² = `SatinCoverage` definition; cell max = penetrations per 0.5mm cell; blockers =
`PesWriter.writeChecked` report. Version: v2 (coverage guard added after v1 produced fan-shaped satin in 35-maple-leaf).

| case | jumps OFF→ON | jump mm | locks | satin mm² | <0.5mm | outside mm² | gap mm² | cell max | blockers |
|---|---|---|---|---|---|---|---|---|---|
| c29-dark58 | 17→16 | 282.0→316.3 | 36→34 | 0.0→131.9 | 1328→1047 | 12.47→10.42 | 0.01→0.01 | 9→9 | 0→0 |
| 02-lightning | 0→0 | 0→0 | 2→2 | 0→0 | 284→284 | 2.68→2.68 | 0.03→0.03 | 6→6 | 0→0 |
| 04-anchor | 1→1 | 60.6→60.6 | 4→4 | 0→0 | 742→742 | 6.48→6.48 | 0.01→0.01 | 6→6 | 0→0 |
| 09-flame | 0→0 | 0→0 | 4→4 | 0→0 | 1008→1008 | 2.42→2.42 | 0→0 | 12→12 | 0→0 |
| 22-wolf-head | 0→0 | 0→0 | 2→2 | 0→0 | 482→482 | 4.31→4.31 | 0.01→0.01 | 5→5 | 0→0 |
| 30-crescent-star | 8→8 | 129.3→129.3 | 18→18 | 0→0 | 553→553 | 5.97→5.97 | 0.01→0.01 | 6→6 | 0→0 |
| 35-maple-leaf | 1→2 | 42.9→60.9 | 4→6 | 0→5.1 | 1329→1344 | 5.7→5.7 | 8.74→8.71 | 8→9 | 0→0 |
| c04-linocut-fox-moon | 27→30 | 826.0→889.7 | 56→62 | 598.6→649.5 | 4711→4711 | 6.64→6.66 | 51.74→51.73 | 16→16 | 0→0 |
| c09-celtic-heart | 19→19 | 291.4→377.0 | 40→40 | 0→1314.6 | 2471→1708 | 19.68→16.02 | 0→0 | 9→9 | 0→0 |
| c21-paper-cut-rabbit-moon | 6→13 | 218.0→321.1 | 14→28 | 0→153.6 | 2699→2632 | 19.65→18.57 | 0.2→0.2 | 11→11 | 0→0 |
| c26-tattoo-panther | 25→27 | 610.7→670.9 | 52→56 | 39.8→355.9 | 4564→4147 | 9.55→9.55 | 0.86→0.86 | 12→12 | 0→0 |
| **total** | 104→116 | 2460.9→2825.8 | 232→256 | 638.4→2610.6 | 20171→18658 | 95.5→88.8 | 61.6→61.6 | 100→101 | 0→0 |

Stage-1 verdict: satin area ×4.1 and outside area −7%, gap area unchanged, 0 blockers; **but same-colour jumps +12**
(then treated as priority 1; withdrawn 2026-11-12), all from the split path (tatami remainder + separate satin parts; straight travel only works when
the line stays inside the piece). Fork pieces (c29 V petals) stay tatami: 2-centerline pieces left 2–10% uncovered.

### Stage 2: forks split like font Y/V (`NarrowSatin.chains/columns/forked`)

Pieces with ≥ 2 centerlines: chains joined at forks into the straightest through pair (font Y with 2 columns); one
column per chain = the piece's Voronoi cells of that chain's points (Ink/Stitch `fill_to_stroke` uses shapely
`voronoi_diagram`), grown by `FORK_OVERLAP_MM` = 0.54mm (font Y END overlap median, §5) inside the piece; rungs per
column; all columns routed together with the auto-satin port. Moves between routed groups become a straight running
travel inside the piece, else the piece stays tatami. Every satin also needs zero needle length outside the piece and zero
uncovered area. Split-path guard: one tatami remainder and every satin reached by travel, else main's tatami.

Iterations on the same 11 cases (totals, OFF → ON):

| version | jumps | locks | satin mm² | gap mm² | outside mm² | blockers | note |
|---|---|---|---|---|---|---|---|
| stage 1 v2 | 104→116 | 232→256 | 638→2611 | 61.6→61.6 | 95.5→88.8 | 0 | split adds jumps |
| stage 2 v1 (run3) | 104→121 | 232→266 | 638→3526 | 61.6→61.6 | 95.5→84.4 | 0 | forks satin; jumps worse |
| stage 2 v2 (run4) | 104→103 | 232→230 | 638→2406 | 61.6→61.6 | 95.5→89.8 | 0 | no-jump guard; fork route had jump edges → forks rejected |
| **stage 2 v3 (run5)** | **104→104** | **232→232** | **638→2857** | **61.6→61.6** | **95.5→86.9** | **0** | fork jumps → inside travel |

Stage 2 v3 per case (`results-02.json`, sheet `~/myembro-private/reports/satin-alt-02.png`):

| case | jumps OFF→ON | jump mm | locks | satin mm² | <0.5mm | outside mm² | gap mm² | cell max | blockers |
|---|---|---|---|---|---|---|---|---|---|
| c29-dark58 | 17→17 | 282.0→345.0 | 36→36 | 0.0→402.1 | 1328→752 | 12.47→7.49 | 0.01→0.01 | 9→9 | 0→0 |
| 02-lightning | 0→0 | 0→0 | 2→2 | 0→0 | 284→284 | 2.68→2.68 | 0.03→0.03 | 6→6 | 0→0 |
| 04-anchor | 1→1 | 60.6→60.6 | 4→4 | 0→0 | 742→742 | 6.48→6.48 | 0.01→0.01 | 6→6 | 0→0 |
| 09-flame | 0→0 | 0→0 | 4→4 | 0→0 | 1008→1008 | 2.42→2.42 | 0→0 | 12→12 | 0→0 |
| 22-wolf-head | 0→0 | 0→0 | 2→2 | 0→0 | 482→482 | 4.31→4.31 | 0.01→0.01 | 5→5 | 0→0 |
| 30-crescent-star | 8→8 | 129.3→129.3 | 18→18 | 0→0 | 553→553 | 5.97→5.97 | 0.01→0.01 | 6→6 | 0→0 |
| 35-maple-leaf | 1→1 | 42.9→42.9 | 4→4 | 0→0 | 1329→1329 | 5.7→5.7 | 8.74→8.74 | 8→8 | 0→0 |
| c04-linocut-fox-moon | 27→27 | 826.0→826.0 | 56→56 | 598.6→598.6 | 4711→4711 | 6.64→6.64 | 51.74→51.74 | 16→16 | 0→0 |
| c09-celtic-heart | 19→19 | 291.4→377.0 | 40→40 | 0→1314.6 | 2471→1708 | 19.68→16.02 | 0→0 | 9→9 | 0→0 |
| c21-paper-cut-rabbit-moon | 6→6 | 218.0→231.7 | 14→14 | 0→46.1 | 2699→2602 | 19.65→19.65 | 0.2→0.2 | 11→11 | 0→0 |
| c26-tattoo-panther | 25→25 | 610.7→686.2 | 52→52 | 39.8→496.0 | 4564→3978 | 9.55→9.55 | 0.86→0.86 | 12→13 | 0→0 |
| **total** | 104→104 | 2460.9→2698.7 | 232→232 | 638.4→2857.4 | 20171→18149 | 95.5→86.9 | 61.6→61.6 | 100→101 | 0→0 |

Verdict vs the stage-2 criteria: lotus V petals: bottom V and both large side petals → satin; **top centre V stays
tatami** (moving between its arms would leave the piece, i.e. a jump). Gap area equal. Needle length outside the piece = 0
for every accepted satin (guard); the thread-area "outside" metric (thread beyond the source edge + 0.2mm) is never 0
for tatami either, ON ≤ OFF in every case. Same-colour jumps = OFF in every case. Blockers 0.
Note: same jump **count**, but jump **length** +238mm in total (moves end elsewhere); trims follow the count.

OFF identity: `satinAltMeasure -PmeasureArgs="offcheck <svg-dir> <ids> /tmp/myembro-satin-underlay/measure"`, 11/11
byte-identical to main's own current output. Side finding for main: bundled `sample_c04…`/`sample_c26…` PES predate
795d257d (default satin underlay) and no longer equal main's output (`docs/experiments/satin-underlay/results.json`
also has `changed: true` for both).


### Stage 3: same shape, same treatment (`VARIANTS`, centerline-graph travel)

Rejection log (c29, `NARROW_SATIN_DEBUG=1`, before the fix; mirror pairs about x = 0):

| piece (mm, area mm²) | left | right | right rejected by |
|---|---|---|---|
| large petal ±15.9,−3.9 (105.5) | satin | tatami | coverage: gap 0.311mm² |
| small petal ±14.4,11.3 (73.7) | satin | tatami | coverage: gap 0.002mm² |
| leaf ±12.1,−16.9 (19.4) | satin | tatami | coverage: gap < 0.0005mm² |
| top V 0,−8.2 (111.1) | — | tatami | travel between arms leaves the piece |

Cause: not the jump guard or order. Rungs start at one centerline end, so a mirrored piece gets a different rung
phase and direction, and main's coverage rule (any gap → tatami) turns tiny differences into opposite decisions.
Fix (no guard relaxed): try rung phase ½, ¼, ¾ × forward/reversed centerlines in that order, take the first variant that
passes every guard. Moves that a straight line cannot make inside the piece now follow the centerline graph (font Y: back
along one arm to the fork, out along the other); the moved-along stitches are still checked for zero outside length.

New metric: mirror pairs = parts whose centroids mirror about x = 0 within 0.5mm and areas within 5% (measurement-only
tolerances); "same" = both parts got the same stitch type.

Stage 3 per case (`results-03.json`, sheet `~/myembro-private/reports/satin-alt-03.png`):

| case | jumps | jump mm | locks | satin mm² | <0.5mm | outside mm² | gap mm² | cell max | blockers | mirror same/pairs |
|---|---|---|---|---|---|---|---|---|---|---|
| c29-dark58 | 17→17 | 282.0→390.7 | 36→36 | 0.0→774.0 | 1328→239 | 12.47→4.04 | 0.01→0.0 | 9→9 | 0→0 | 8/8→7/8 |
| 02-lightning | 0→0 | 0→0 | 2→2 | 0→0 | 284→284 | 2.68→2.68 | 0.03→0.03 | 6→6 | 0→0 | – |
| 04-anchor | 1→1 | 60.6→60.6 | 4→4 | 0→0 | 742→742 | 6.48→6.48 | 0.01→0.01 | 6→6 | 0→0 | – |
| 09-flame | 0→0 | 0→0 | 4→4 | 0→0 | 1008→1008 | 2.42→2.42 | 0→0 | 12→12 | 0→0 | – |
| 22-wolf-head | 0→0 | 0→0 | 2→2 | 0→0 | 482→482 | 4.31→4.31 | 0.01→0.01 | 5→5 | 0→0 | – |
| 30-crescent-star | 8→8 | 129.3→123.4 | 18→18 | 0→69.5 | 553→581 | 5.97→5.97 | 0.01→0.0 | 6→9 | 0→0 | – |
| 35-maple-leaf | 1→1 | 42.9→42.9 | 4→4 | 0→0 | 1329→1329 | 5.7→5.7 | 8.74→8.74 | 8→8 | 0→0 | – |
| c04-linocut-fox-moon | 27→27 | 826.0→856.3 | 56→56 | 598.6→717.0 | 4711→4564 | 6.64→6.64 | 51.74→51.74 | 16→16 | 0→0 | – |
| c09-celtic-heart | 19→19 | 291.4→377.0 | 40→40 | 0→1314.6 | 2471→1708 | 19.68→16.02 | 0→0 | 9→9 | 0→0 | 1/1→1/1 |
| c21-paper-cut-rabbit-moon | 6→6 | 218.0→233.2 | 14→14 | 0→243.9 | 2699→2498 | 19.65→19.63 | 0.2→0.21 | 11→13 | 0→0 | – |
| c26-tattoo-panther | 25→25 | 610.7→688.5 | 52→52 | 39.8→714.8 | 4564→3746 | 9.55→9.55 | 0.86→0.86 | 12→13 | 0→0 | – |
| **total** | 104→104 | 2460.9→2772.6 | 232→232 | 638.4→3833.8 | 20171→17181 | 95.5→83.4 | 61.6→61.6 | 100→106 | 0→0 | 9/9→8/9 |

All c29 pieces are satin now, including the top V. The one remaining mirror mismatch is main's classification, not this
algorithm: piece ±9.7,18.6 (11.6mm²) measures median width 0.989mm on the left (< 1.0mm satin minimum → small-region
tatami, never offered to satin) and 1.013mm on the right (→ satin). `StitchTypeRule.medianWidth` samples a grid aligned
to the envelope, so mirrored pieces can fall on either side of 1.0mm. Not changed here (main rule); candidate fix:
mirror-invariant width sampling, or classify both members of a mirror pair alike.
OFF identity: 11/11 `main_after=true`. Tests: `inkstitch.svg.*` 162 passed.

### Stage 4: all 126 app samples (catalog fitMm/hoopMm; the 10 line drawings have no SVG)

Run: one JVM per case, 2 at a time, `nice -n 10`, per-case JSON (`SatinAltMeasure`; `travelcheck` and `jumpcheck`
passes), then `python3 tools/experiments/satin_alt_summary.py <run> docs/experiments/satin-alt/results-126.json`.
Sheet of the 10 designs whose hand-cut count changed most: `~/myembro-private/reports/satin-alt-126.png`
(the preview canvas is 108mm, so F-sheet-130x180 is cut off).

| metric (126 designs) | OFF | ON | designs changed | ON better | ON worse |
|---|---|---|---|---|---|
| same-colour jumps* | 3021 | 3078 | 40 | 13 | **27** |
| jump length mm | 71362 | 77026 | 91 | 9 | 82 |
| lock sites | 6348 | 6452 | 37 | 13 | 24 |
| satin mm² | 55039 | 91430 | 92 | 91 | 1 |
| stitches < 0.5mm | 313113 | 273372 | 91 | 83 | 8 |
| thread outside mm² | 1075.0 | 1010.1 | 41 | 33 | 8 |
| gap mm² | 1460.3 | 1432.9 | 48 | 30 | 18 |
| blockers | 0 | 0 | 0 | – | – |
| mirror pairs same / pairs | 236/237 | 210/233 | 17 | 2 | 15 |
| designs with a 0.5mm cell ≥ 16 (P7 warning) | 13 | 11 | – | – | new: 14-rabbit, 50-bicycle |
| needle-down travel outside the source (> 0.27mm), mm | 110.7 (26 designs) | 105.7 (26 designs) | – | – | – |
| pieces mixing tatami + satin | 0 | 50 (35 designs) | – | – | – |

\* The summary metric also counts the first move after a colour change (equal in OFF and ON, so deltas hold, totals
are high). `jumpcheck` uses the strict same-thread definition (`NarrowSatin.sameColorJumps`).

Adjacent satin sections inside a piece (patchwork metric b): angle between the closest stitch rows of two sections whose
rows are within 1.0mm (measurement-only adjacency): n = 757 in 91 designs, median 52.4°, p90 83.8°, p99 89.4°;
0–15° 25, 15–30° 83, 30–45° 176, 45–60° 167, 60–90° 306. No threshold is used (**unverified, 미확인**): fork columns
meet at the stroke angle by design, so a font baseline (same metric over Ink/Stitch glyph columns) is needed first.

**Jump increase: +57 in 27 designs — user decision 2026-11-12: not important, not an acceptance criterion.** The default result is ON without the guard (the table above). Decomposition (kept for reference) (`jumpcheck`, strict definition, the 27 designs: OFF 1441 →
ON 1511, +70): ON jumps not matched by an OFF jump between the same two pieces are WITHIN a piece **0**, ENDPOINT
(OFF stitched between those pieces, ON's changed piece end/start made it a jump) **178** in 23 designs, ORDER (OFF never
moved directly between them; the sequence of pieces visited changed) **215** in 24 designs; OFF jumps that disappeared
323. The in-piece guards hold; the regression is between pieces: a satin piece ends elsewhere than its tatami did, the
next piece starts nearest to that end, and the chain of nearest starts shifts. Mirror drop (236 → 210, unverified
cause, 미확인): ON decisions depend on where the previous piece ended (first-move and travel guards), and pieces are sewn
in document order, which is not mirror-symmetric.

Optional guard, recorded only (not the default: it returns satin to OFF) (`NarrowSatin.renderGuarded`, harness `SATIN_ALT_GUARD=1`): render OFF; render ON; every shape touched (either end)
by more strict same-colour jumps than under OFF goes back to OFF; re-render, ≤ 4 rounds; if the total still exceeds OFF,
the whole design is OFF. Rerun on the 27 designs:

Rerun of the 27 designs in progress at commit time; results will be added as an option record.

### Stage 5: final user rule (2026-11-12)

"Minimise jumps, but never add a new line exposed outside the block." Only a running line that leaves the block
(source shape/piece outline within `SatinCoverage` 0.27mm) is forbidden; travel that stays inside is allowed. Jumps are
reduced only by order, entry/exit points, satin direction and inside-block travel; a jump never sends satin back to
tatami. (The interim instructions "no extra jump = priority 1" and "remove all running travel" are withdrawn.)

Connections in ON output, by origin:

| connection | origin | status |
|---|---|---|
| tatami rows and travel inside one fill area | Ink/Stitch auto_fill port (`FontTatami`), upstream defaults | kept, untouched |
| running underpaths between satin sections of one auto-satin group | Ink/Stitch auto_satin port (`AutoSatin.route`) | kept, untouched |
| moves shorter than `collapse_len` sewn instead of jumped | Ink/Stitch stitch plan, `collapse_len` default 3.0mm (`stitch_plan.py`), passed by main's `VectorArt.render` | kept, untouched |
| (a) straight running travel tatami → satin, satin → satin (split path) | ours (`NarrowSatin.travelOrNull`) | kept **only inside the piece**; else jump + trim |
| (b) running travel between auto-satin groups of a fork piece | ours (`travelOrNull`) | same |
| (c) travel along the centerline graph (c29 top V) | ours (`centerlineRoute`) | same (path checked inside the piece) |
| trim before a move that would leave the piece | ours (`trimAfter`) | added: the stitch plan cannot sew a short move across empty space |
| piece order within one shape, satin entry/direction | ours, stage B (`SATIN_ALT_ORDER=1`) | order/direction only, no stitch added |

Stage A = the rule above; stage B = A + nearest-first piece order inside one shape and the auto-satin routing (section
order × rail direction) whose start is nearest the previous stitch, among those passing every check.

12 cases (stage-3 set + full c29), strict same-thread jumps (`NarrowSatin.sameColorJumps`), travel outside = needle-down
length beyond footprint + 0.27mm. run10 (with the ON-only trim of short moves that would leave the block):

| version | jumps total | per design | max increase | max ratio | satin mm² | travel outside mm | blockers | mirror same/pairs | gap mm² |
|---|---|---|---|---|---|---|---|---|---|
| OFF | 146 | 12.17 | – | – | 638.4 | 2.44 | 0 | 32/32 | 61.6 |
| A (rule only) | 175 | 14.58 | +9 (c21) | 2.80 (c21, 5→14) | 6098.2 | **0.00** | 0 | 27/29 | 61.6 |
| B (A + order/entry/direction) | 180 | 15.00 | +9 (c26) | 2.80 (c21) | 6114.4 | **0.00** | 0 | 27/29 | 61.7 |

Before the ON-only trim (run9) ON exceeded OFF in travel outside on c29 full (1.39 → 3.97 mm) and c09: ON moved piece
ends, so more short (< 3mm, Ink/Stitch collapse) moves crossed empty space; the trim fixes that (ON 0.00 < OFF 2.44).
Stage B's greedy nearest piece order and entry choice did **not** reduce jumps (A 175 → B 180); not adopted.
Per-design jumps OFF/A/B where they differ: c29-dark58 17/18/18, c29 full 51/55/55, c04 24/31/32, c09 19/22/22,
c21 5/14/14, c26 22/27/31. "Abnormal increase" threshold: **unverified (미확인)**.


### Stage 6: band test (fan / radial satin), tiger stripes

User report: F-sheet small butterfly and c01 tiger have fan/radial satin instead of variable-width bands; c29 joints show
wedges. Metric (`SatinBand`, same code for Ink/Stitch font columns, ON sections and main's RegionSatin sections; rows =
SatinColumn's own `routingPairs`): per column p90 of (a) row vs rail-normal angle, (b) row length ÷ local width,
(c) row direction turn per mm between neighbouring rows; joint angle between adjacent columns' closest rows (≤ 1mm).

Basis (`FontBandMeasure`, `font-band.tsv` 77707 columns, `font-band-joints.tsv` 29169 joints): straight columns give
0.4° / 1.000 / 0.1°/mm (geneva_simple "I"), so the metric works; short columns are deliberate corner pieces ("L" corner:
6 rows, 45°, ratio 9.2). Columns with ≥ 20 rows (38212), p99 of the per-column p90: **normal 62.2°, ratio 7.39,
turn 41.85°/mm** (used as limits, `SATIN_ALT_BAND=1`). Normal angle and joint angle do not separate: fonts' own p50 normal
is 27° (slanted satin) and joints reach 90° (font joints p50 8.9°, p90 85°; Y V K X W M A p90 81°).

Satin pieces failing the limits (sewn ones; `bandcheck`, `SATIN_ALT_BANDLOG=1` also records main's RegionSatin):

| design | ON satin pieces | not a band (area) | OFF (main) satin pieces | not a band |
|---|---|---|---|---|
| c29-dark58 | 17 | 1 (11.6mm²; turn 50.8) | 0 | – |
| F-sheet-130x180 | 57 | 12 (267.9 of 1194.3mm²; all by turn) | 5 | 1 |
| c01-minhwa-tiger-magpie | 52 | 23 (482.5 of 1161.0mm²; 22 by turn) | 8 | 4 |

With the band test (run11): satin c29 774→758mm² (mirror 7/8→8/8), F-sheet 1650→1508, tiger 2752→2312; gap F-sheet OFF
27.2 / ON 20.2 / ON+band 27.25 mm² — the white gaps are main's own (ON's fan satin had filled part of them); tiger gap
OFF 72.9 / ON 74.0 / ON+band 74.1. Blockers 0, travel outside ≤ OFF. Crops: `~/myembro-private/reports/satin-alt-band-fsheet.png`
(OFF / ON / ON+band; the radial red fill beside the body is gone, the wavy yellow band's corner fan still passes) and
`satin-alt-band-tiger.png`. The c29 joint wedges are **not** caught: font Y/V joints have the same angles.

All 126 samples (`bandcheck`, per-case files copied to `~/myembro-private/reports/satin-alt-run126/band/`), sewn satin
pieces failing the font limits (piece area = source region area):

| | satin pieces | not a band | area not a band / all | designs with any | failing by turn / ratio / normal |
|---|---|---|---|---|---|
| ON (stage-3 rules, no band test) | 1325 | 394 (29.7%) | 8600 / 52721 mm² | 91 | 382 / 8 / 57 |
| OFF (main, constant-width RegionSatin) | 176 | 19 (10.8%) | 3053 / 49283 mm² | 9 | 19 / 0 / 1 |

Most affected ON designs: c10-botanical-mushrooms 25, c01 tiger 23, c16-linocut-owl 20, c08-cabin-starry-badge 15,
c20-surreal-fish-balloon 14, c25 13, c22 13, F13-horse-head 12.

Tiger back stripes (OFF and ON tatami): the black stripes and the outline are one narrow network (split candidate 1244mm²,
max 4.0mm, median 2.2mm, centerline 566mm) inside a 1320mm² piece; the fork split cuts it into ~79 columns and one
column without rungs rejected the whole network (all-or-nothing). Per-column acceptance (`SATIN_ALT_COLS=1`, split path,
each column checked alone): only 6/79 columns pass (tiger satin 2520.7mm², gap 75.1, blockers 0); per-column rejection
reasons are not logged yet (likely the coverage check at the Voronoi seams: **unverified, 미확인**).

Per-column reasons (tiger, `colcheck`, `SATIN_ALT_BAND=1 SATIN_ALT_COLS=1`; logs `tiger-columns-a.tsv`,
`tiger-columns-seam.tsv`), stripe network 1244mm², 79 columns:

| reason | A: as checked | B: + seam exception (measurement only) |
|---|---|---|
| too thin: shared rule says RUNNING (median < 1.0mm; Voronoi slivers near joints) | 31 | 31 |
| coverage gap > 0 (all of it inside the seam zone: gap outside the seam 0.0000mm²; e.g. 0.37, 0.09, 0.016mm²) | 25 | 4 |
| band test (turn/ratio/normal over the font limits) | 8 | 8 |
| needle length outside the column | 5 | 5 |
| shared rule says TATAMI | 4 | 4 |
| **accepted** | **6** | **27** |

B (coverage judged outside the seam zone = the column's 0.54mm overlap with neighbours): satin parts 48 → 72, whole-design
gap 75.11 → **95.31mm²** (+20mm²: the seam gaps are real, not a measurement artefact), blockers 0 in both
(`PesWriter.writeChecked`). The left-body black stripes become satin in B (crop
`~/myembro-private/reports/satin-alt-tiger-cols.png`: OFF, ON+band, A, B). Stripe vs outline columns could not be
separated: the "free chain end" test marked all 79 as stripes (chain ends rarely meet within 0.3mm), so B is all columns.
Cause in one line: columns are Voronoi cells of the centerline, so neighbouring columns' satin ends do not reach the
shared seam; the 0.54mm overlap does not close it.

F-sheet yellow wavy band corner and bottom yellow fan: the 45 passing ON pieces are all below the limits (highest turn
38.9 / 41.85°/mm, ratio ≤ 1.9 / 7.39, normal ≤ 44.8 / 62.2). Mapping those two preview spots to piece ids is not done
(preview pixels ↔ render coordinates not built). Likely reason (**unverified, 미확인**): the limit is a per-column p90,
so a fan that occupies under 10% of a long column's rows does not move it.

Closing the seam gaps (measurement only, no rule adopted):

Basis: `FontBranchMeasure` over T Y V K X W M A E F H (`font-joints-TYV.tsv`, 4458 rows). Length of a column's centerline
end inside its neighbour (END), glyphs with ≤ 3 columns (n = 89): **p50 0.52, p90 1.46, p99 3.57mm** (÷ neighbour width
p90 0.69). All glyphs together give p90 16.6mm because decorative fonts lay columns along each other; not a joint value.

Tiger stripe network (79 columns), `colcheck`, `SATIN_ALT_BAND=1 SATIN_ALT_COLS=1`:

| variant | accepted | RUNNING | coverage | outside | band | TATAMI | design gap mm² | 0.5mm cell max | blockers |
|---|---|---|---|---|---|---|---|---|---|
| overlap 0.54 (current) | 6 | 31 | 25 | 5 | 8 | 4 | 75.11 | – | 0 |
| overlap 1.46 (font p90, `SATIN_ALT_OVERLAP`) | 4 | 31 | 7 | **23** | 9 | 5 | 74.43 | 17 | 0 |
| 1.46 + thin cells merged into the longest-boundary neighbour (`SATIN_ALT_MERGETHIN=1`) | 4 | 41* | 5 | 18 | 7 | 4 | 73.85 | 17 | 0 |

\* includes the 10 emptied (merged) columns. A longer overlap closes most seam gaps but the extended column ends now leave
the column at concave corners (straight rows between rails), so "outside" takes over; merging thin cells does not make
the receiving columns pass. Neither closes the problem. Crop: `~/myembro-private/reports/satin-alt-tiger-seam.png`.
Per-column logs: `tiger-columns-overlap146*.tsv`. Next candidate (not tried): a joint handled like font T/Y — the ending
column's rails end on the through column's edge (shared rail points), not a Voronoi seam.

Font-style T/Y joints (`SATIN_ALT_TY=1`, measurement only; `NarrowSatin.tyColumns`). Basis: in Ink/Stitch fonts
(embroidery-fonts c7e3a05, `font-joints-TYV.tsv`), simple glyphs (2–3 satin columns) abut the ending column on the through
column's edge without overlap (gap ≤ 0.05mm) in **T: 13/21 fonts** (allegria55, ambigue, bluenesia_satin, cyrillic,
digory_doodles_bean, dinomouse72, emilio_20_tricolore, marifenda, …) and **Y: 17/30** (alchemy, amitaclo, amitaclo_small,
barstitch_bold, bluenesia_satin, digory_doodles_bean, dinomouse72, emilio_20_tricolore, …); the rest overlap (T 7, Y 8:
geneva_rounded, geneva_simple, …). Construction: chains longest first (through stroke); column = remaining piece ∩
variable-width buffer of the centerline (radius = each vertex's distance to the piece boundary, JTS VariableBuffer); an
ending column's rails stop on the through column's edge; leftovers join the column they touch most. No Voronoi seam and
no overlap value. (First version failed on GeometryCollection overlay results; fixed with polygon-only robust overlay.)

| tiger stripe network (79 columns) | accepted | RUNNING | coverage | outside | band | fill_to_satin failed | TATAMI | design gap mm² | 0.5mm cell max | blockers |
|---|---|---|---|---|---|---|---|---|---|---|
| Voronoi, overlap 0.54 | 6 | 31 | 25 | 5 | 8 | 0 | 4 | 75.11 | – | 0 |
| font T/Y joints | 6 | 40 | 7 | 10 | 9 | 5 | 2 | 73.13 | 17 | 0 |

T/Y joints remove most seam gaps (coverage 25 → 7) but a short chain's band is mostly taken by the longer column first,
so more remainders are too thin (RUNNING 31 → 40); accepted columns stay 6. c29-dark58 (ON + band): satin 758.1 →
674.7mm², parts 16 → 15, mirror 8/8 → 7/8, gap 0, jumps 18 = 18, blockers 0; the joint wedges (top-left large petal
corner, top V apex) are not visibly smaller and the lower-left large petal returns to tatami. Crops:
`~/myembro-private/reports/satin-alt-tiger-ty.png`, `satin-alt-c29-ty.png`. Not adopted.

Stripe columns (`SATIN_ALT_STRIPE=1 SATIN_ALT_NECK=2.43`, measurement only; `NarrowSatin.stripeColumns`). Basis
(`font-band.tsv` re-measured with two new columns): width change rate along a column (|Δ row length| ÷ distance
between rows, per-column p90; columns ≥ 20 rows, n = 38212): p50 0.337, p90 1.257, **p99 2.430 mm/mm** = neck threshold.
Column end width (narrower end): p10 0.21, p50 1.41, p90 3.71mm; **40.1% of font columns end narrower than 1.0mm**, so a
tapering stripe is judged as a whole (median), not its tip. Construction: a chain with exactly one free end (endpoint
farther than its local width from every other chain) is a stripe; walk from the free end, width sampled every 0.4mm
(upstream satin row spacing), cut where the width grows faster than 2.43mm/mm; column = piece ∩ variable-width buffer of
that part. Non-stripe chains (outline) stay tatami.

| tiger stripe network (1244mm²) | stripes found | accepted | RUNNING | coverage | band | TATAMI | outside |
|---|---|---|---|---|---|---|---|
| Voronoi columns | – | 6 | 31 | 25 | 8 | 4 | 5 |
| stripe columns | 53 of 79 chains | **11** | 19 | 16 (gaps 0.0002–0.0085mm²) | 3 | 3 | 1 |

Whole design: 16 columns accepted, gap 75.37mm², 0.5mm cell max 17, blockers 0. Crop
`~/myembro-private/reports/satin-alt-tiger-stripe.png` (OFF / Voronoi / stripe): **side effect** — two white chest pieces
became fan/radial satin that the band test did not reject, with a visible white travel line; the left-body black stripes
are still tatami in that crop. Not adopted. Open: why those white pieces pass the band test (per-column p90 hides a fan
that covers part of a column — the same suspicion as the F-sheet yellow band).

Follow-up (measurement only, defaults unchanged):

1. Gap tolerance = one PES unit cell (P2: integer 0.1mm units → 0.1 × 0.1 = 0.01mm²; `SATIN_ALT_GAPTOL=0.01`, stripe
   columns): network accepted 11 → 18 (design 16 → 28), but **design gap 75.37 → 96.48mm²** (+21mm²), blockers 0,
   0.5mm cell max 20. Per-column gaps are tiny, yet the design loses coverage elsewhere (the tatami remainder around
   more satin columns): not a fix. Log `tiger-columns-stripe-gaptol.tsv`.
2. Local fan metric: `SatinBand.turnWin5Max` = max over a column of the mean turn across 5 consecutive rows (~2mm at
   0.4mm spacing). Font columns ≥ 20 rows (`font-band.tsv`, n = 38212): p50 14.6, p90 32.9, p95 42.2, **p99 92.6°/mm**.
   With that limit (`SATIN_ALT_BANDWIN=92.6`) nothing changes: tiger stripe run still 16 accepted (same log), F-sheet
   satin parts 57 → 57 (1508.2mm²), c29 16 → 16 (758.1mm², mirror 8/8). Accepted tiger columns reach at most
   74.9°/mm; the white-chest and yellow fans are below the font p99, so a font-p99 window limit does not separate them.
   Which accepted column is the white-chest fan is not identified yet (preview ↔ render coordinates not built).
3. Needle-down length beyond the block (footprint + 0.27mm), tiger stripe run: 4.85mm in 30 segments, the largest
   0.37mm beyond (e.g. (14.5,29.8)→(11.8,29.9), 2.70mm long) — the same total as ON+band without stripes (4.85) and below
   OFF (5.31). The white line in the stripe crop is therefore not an outside line by this metric; it is most likely
   in-block running travel (`NarrowSatin.travelOrNull` / `centerlineRoute`) over already-sewn satin
   (**unverified, 미확인**: position not matched to the preview).
Crop: `~/myembro-private/reports/satin-alt-tiger-stripe2.png` (OFF / stripe / stripe + gap tolerance).

### Stage 7: reduced scope (user decision 2026-11-12, option 1) — `SATIN_ALT_SIMPLE=1`

Decision: variable-width satin only for a piece whose centerline is **one open line** (2 ends, no branch) **and** that
passes the band test (font p99 limits, Stage 6). Branched, wide and fork-split pieces are sewn as main sews them (no
opening split, no fork split). Travel rule: a needle-down move, even inside the block, is allowed only where later
same-colour stitches cover it (within `SatinCoverage` 0.27mm); otherwise jump + trim (VectorArt, SIMPLE only, for moves
the stitch plan would sew: < 3.0mm `collapse_len`). New metric `travel_uncovered_mm`: needle-down travel (Ink/Stitch fill
"travel" tag, our "myembro.travel" tag, and stitched moves between same-colour groups < 3.0mm) farther than 0.27mm from
every later same-colour needle segment; must not exceed OFF. Auto-satin underpaths (sewn before the satin that covers
them, upstream) are not counted.

First run (`run126s`, stopped by the manager after c29 showed 158mm²): a strict "one open AutoTrace line" test dropped the
large c29 petals. Per-piece reasons (`simplelog`): the 6 large petals have 2 raw lines whose ends do not meet — AutoTrace
leaves a 1.43–4.16mm gap at the sharp corner of a bent band (local width 1.33–1.76mm). Revised one-stroke test
(`NarrowSatin.simpleChain`): drop spurs (a line with a free end no longer than the local width at its attached end), join
lines meeting end to end with no third end nearby, also across a corner gap when the straight join stays inside the piece,
then join at forks; one chain left (open or closed loop) = one stroke. Construction is unchanged: a corner-joined stroke is
still sewn as one column per raw line (one straight centerline across the corner left 0.85–9.3mm² uncovered).

Basis (`FontSpurMeasure`, `font-spur.tsv`, 40 fonts, letters A–Z, every satin column = one stroke by design, n = 4558):
raw AutoTrace centerline 1 line 4214, 0 lines 42, > 1 line 302; with the spur/corner rules **4452 (97.7%) are one chain**
(238/302 multi-line columns restored; spurs dropped in 143 columns).

Three designs (`run15b`, SIMPLE vs OFF):

| design | mode | satin mm² | parts | gap mm² | travel uncovered mm | travel outside mm | jumps (strict) | cell max | blockers | mirror |
|---|---|---|---|---|---|---|---|---|---|---|
| c29-dark58 | OFF | 0.0 | 0 | 0.01 | 33.57 | 0.0 | 17 | 9 | 0 | 8/8 |
| c29-dark58 | SIMPLE | 758.1 | 16 | 0.0 | 1.83 | 0.0 | 20 | 9 | 0 | 8/8 |
| F-sheet-130x180 | OFF | 330.3 | 5 | 27.2 | 597.6 | 0.0 | 145 | 15 | 0 | – |
| F-sheet-130x180 | SIMPLE | 1464.0 | 54 | 27.35 | 487.15 | 0.0 | 188 | 16 | 0 | – |
| c01-minhwa-tiger-magpie | OFF | 1536.4 | 8 | 72.88 | 522.22 | 5.31 | 153 | 20 | 0 | – |
| c01-minhwa-tiger-magpie | SIMPLE | 2187.6 | 37 | 74.09 | 413.24 | 4.85 | 223 | 20 | 0 | – |

travel uncovered and travel outside ≤ OFF everywhere; blockers 0. Two problems before the 126 rerun: (1) jumps rise
(17→20, 145→188, 153→223) because the covered-travel rule also turns main's own short moves (e.g. tatami → tatami)
into jump + trim — OFF does not apply it; (2) F-sheet crop still shows the yellow wavy-band corner fan, the bottom yellow
fan and a radial red area at the right edge: they pass both the one-stroke test and the band test. Crops:
`~/myembro-private/reports/satin-alt-simple-{c29,fsheet,tiger}.png`. 126 rerun (`run126s2`) not started.


Follow-up 1 — travel rule only for moves that touch our satin (manager decision; stitches of accepted pieces tagged
`myembro.satin`), other moves as OFF (`run16`):

| design | OFF jumps | SIMPLE, rule on all moves | SIMPLE, rule on our moves | travel uncovered mm OFF → SIMPLE | travel outside | blockers |
|---|---|---|---|---|---|---|
| c29-dark58 | 17 | 20 | 20 | 33.57 → 1.83 | 0 → 0 | 0 |
| F-sheet-130x180 | 145 | 188 | 154 | 597.6 → 519.47 | 0 → 0 | 0 |
| c01-minhwa-tiger-magpie | 153 | 223 | 167 | 522.22 → 473.31 | 5.31 → 4.85 | 0 |

Satin unchanged (758.1 / 1464.0 / 2187.6mm²), gap 0.0 / 27.25 / 74.08, cell max 9 / 14 / 20, mirror c29 8/8. Jumps
come back close to OFF (+3, +9, +14), not equal.

Follow-up 2 — the three F-sheet fan spots. Preview px = (render mm − render minimum + 4) × 16
(`PatternThreadSegments` origin −40 units, 16px/mm); `pieces` mode lists every recorded satin piece with its preview px
(`pieces-*.tsv`). One accepted piece per spot:

| spot (preview px) | area mm² | width max | width p90 | turn p90 | 5-row window max | ratio p90 | normal p90 | curve radius ÷ width p10 |
|---|---|---|---|---|---|---|---|---|
| yellow wave corner (1465, 313) | 27.4 | 2.62 | 2.49 | 33.2 | 33.1 | 1.17 | 28.0 | 0.77 |
| bottom yellow fan (1604, 694) | 33.4 | 3.41 | 3.30 | 23.9 | 22.1 | 1.17 | 23.9 | 0.73 |
| right red radial (1727, 419) | 79.5 | 5.65 | 4.30 | 17.7 | 48.8 | 2.03 | 51.3 | 0.43 |
| font columns ≥ 20 rows (n = 38212) | | p99 18.25 | p99 16.26 | p99 41.85 | p99 92.62 | p99 7.39 | p99 62.16 | p1 0.31 |
| good bands (c29 16 + tiger 29 accepted) | | max 5.63 | max 4.21 | max 41.40 | max 64.10 | max 3.06 | max 54.40 | min 0.80 |

None of the three exceeds a font p99 (p1) limit, and no good band is flagged by them either. The only measure that
separates these three from the c29/tiger bands is the curvature ratio (spots ≤ 0.77, good ≥ 0.80), with a thin margin and
**no font basis**: 16.3% of font columns are below 0.78 (3.1% below 0.43). Proposal only: none font-based; a curvature
limit would need its own basis (e.g. a real sew-out of tight-bend satin), **unverified (미확인)**.
Crops: `~/myembro-private/reports/satin-alt-simple2-{c29,fsheet,tiger}.png`. 126 rerun not started.

126 samples, OFF vs SIMPLE (`run126s2` at 31386422, 4 JVMs, nice 10; `results-126-simple.json`;
`tools/experiments/satin_alt_simple_summary.py`; PES/JSON copied to `~/myembro-private/reports/satin-alt-run126-simple/`):

| metric (126 designs) | OFF | SIMPLE | designs changed | SIMPLE higher | SIMPLE lower |
|---|---|---|---|---|---|
| satin mm² | 55038.8 | 86856.1 | 82 | 80 | 2 |
| gap (uncovered) mm² | 1460.34 | 1458.78 | 39 | 18 | 21 |
| thread outside mm² | 1074.98 | 1009.55 | 33 | 4 | 29 |
| travel outside the block mm | 110.68 | 86.04 | 17 | 0 | 17 |
| travel uncovered mm | 12983.98 | 11378.42 | 81 | **2** | 79 |
| same-colour jumps (strict) | 2717 | 2905 (+188) | 49 | 48 | 1 |
| mirror pairs same / pairs | 236 / 237 | 215 / 237 | 11 | 0 | 11 |
| designs with a 0.5mm cell ≥ 16 | 13 | 11 | | | |
| blockers | 0 | 0 | 0 | | |

Jumps: mean per design 21.56 → 23.06, largest increase +17 (c25-botanical-fern-flat 70 → 87), 48 designs more. Travel
uncovered above OFF in 2 designs (72-eye-amulet 34.06 → 34.16, F15-floral-sprig 96.0 → 110.41) — the rule is checked only
for our moves, these come from other moves around our satin (not investigated yet). `not_band_pieces` in this run is
**invalid for SIMPLE** (88): the harness counted band-rejected variants that are retried (c16: 44 records for 27 satin
parts); accepted SIMPLE satin passes the band test by construction. Harness fixed after the run (accepted, one per piece);
OFF value 19 is unaffected (no variants). Top 5 by jump increase: c25 +17, c01 +14, c07 +13, c02 +12, c10 +10; by satin
increase: c15 0 → 2958, c07 54 → 2029, c30 231 → 2148, c02 284 → 1820, c29 0 → 1520mm². Sheet:
`~/myembro-private/reports/satin-alt-simple-126.png`.

Diagnosis of the 126-sample SIMPLE run (`diagnose` mode, logs in `diag-simple/`, measurement only):

1. travel uncovered above OFF: **all of it is Ink/Stitch's own fill travel** (`travel` tag of the auto-fill port), none of
   ours. 72-eye-amulet: the same 187 fill-travel segments, total 34.01 → 34.11mm (+0.10). F15-floral-sprig: 95.65 →
   110.09mm; new uncovered fill-travel e.g. pink 2.24mm at (23.28,−6.50)→(25.51,−6.61) and a black run along
   (28.1,−7.5)→(36.4,−17.5): a later same-colour piece that covered that travel as tatami is now satin.
   Fix proposal (one line, not implemented): per piece, keep main's tatami when switching it to satin leaves earlier
   same-colour fill travel uncovered (compare the travel-uncovered length with and without that piece).
2. Mirror 236 → 215 (21 mismatched pairs in 11 designs): coverage gap only **11** (7 of them with the smallest gap
   < 0.01mm² = one PES unit cell, e.g. c02 0.0000, astronaut 0.0002mm²); not offered to satin on one side **7** (main's
   classification differs between mirror pieces, as the c29 0.989/1.013mm median width before); needle outside in some
   variant **3** (F15 2.3–5.0mm, c30 0.16–0.23mm, c19 0.42mm).
   Fix proposals (one line each, not implemented): (a) decide a mirror pair together — both satin only if both pass,
   else both main's way; (b) mirror-invariant width sampling in `StitchTypeRule.medianWidth` (main rule, needs its own
   decision).

126 samples with the SIMPLE guards (`run126s3` at f32f60cf, `SATIN_ALT_SIMPLE=1 SATIN_ALT_SIMPLEGUARD=1`;
`results-126-simple-v2.json`; PES/JSON in `~/myembro-private/reports/satin-alt-run126-simple-v2/`):

| metric (126 designs) | OFF | SIMPLE v2 | designs changed | higher | lower |
|---|---|---|---|---|---|
| satin mm² | 55038.8 | 85330.8 | 81 | 79 | 2 |
| sewn satin pieces not a band (accepted, one per piece) | 19 | 0 | 9 | 0 | 9 |
| gap (uncovered) mm² | 1460.34 | 1458.77 | 39 | 18 | 21 |
| thread outside mm² | 1074.98 | 1010.95 | 33 | 4 | 29 |
| travel outside the block mm | 110.68 | 86.04 | 17 | 0 | 17 |
| travel uncovered mm | 12983.98 | 11399.31 | 79 | **1** | 78 |
| same-colour jumps (strict) | 2717 | 2897 (+180) | 47 | 47 | 0 |
| mirror pairs same / pairs | 236 / 237 | **236 / 237** | 0 | 0 | 0 |
| designs with a 0.5mm cell ≥ 16 (SewoutCheck, 4 phases; corrected 2026-11-13) | 21 | 20 | | 3 newly ≥ 16 | |
| largest 0.5mm cell peak (SewoutCheck) | 23 | 23 | 11 | 11 | 0 |
| blockers | 0 | 0 | 0 | | |

Mirror back to OFF in every design (no design below OFF). Travel uncovered above OFF only in 72-eye-amulet (34.06 → 34.16mm,
+0.10: the same 187 fill-travel segments, partly covered differently, so the "newly uncovered segment" guard does not
trigger). Jumps: mean 21.56 → 22.99, largest increase +14 (c25-botanical-fern-flat 70 → 84). Guards cost satin 86856 →
85331mm² (−1.8%) against the unguarded SIMPLE run. The SIMPLE "not a band" count is now correct (0; harness fix).

**Cell correction 2026-11-13:** the harness `cell05_max` used one 0.5mm grid at phase 0, lower than the SewoutCheck
definition (max over phases 0/0.25mm in x and y). Codex independent verification found the mismatch (jumps all matched).
The harness now records `report.statistics.peakCellPenetrations` (old value kept as `cell05_single`); `cellcheck` mode
re-read the saved PES only (no re-render) → `results-126-simple-v2-cell.json`, 0 differences from Codex's
`satin-alt-126-simple-v2-verify.json` over 252 files. Cell peaks rise under SIMPLE in 11 designs (+1 to +5); newly ≥ 16:
11-sword-shield 11→16, 83-frog 15→16, F08-eagle 15→17; all ≤ 30 (no P7 block). Cell rows in earlier tables (stages
1–6) are single-grid values.
Blockers when the saved 130×180 PES are re-read with the default SE400 machine (12 designs, OFF = ON): MACHINE_AREA_EXCEEDED in all 12 (design > 100×100 field) + STITCH_LIMIT_EXCEEDED (> 30000 stitches) in 8; with the 130×180 machine kr-f580 the blockers are 0 in all 24 files, so they are machine choice, not SIMPLE.

**User decision 2026-11-13:** the SIMPLE v2 jump increase is accepted — +1.4 strict same-colour jumps per design
(2717 → 2897 over 126 designs, mean 21.56 → 22.99). No SE400 sew-out files are made yet (separate decision pending).

### Stage 8: piece coverage and mixed connected spaces (user 2026-11-14, measurement only)

No rule or default changed. `SatinAltMeasure coverage` re-renders OFF and v2 (SIMPLE + SIMPLEGUARD, engine as f32f60cf)
for the 126 designs; `tools/experiments/satin_alt_coverage_summary.py` → `satin-alt/coverage-v2.tsv` (one row per v2
satin piece that was tatami under OFF) and `satin-alt/mixed-space-v2.tsv`.

(A) Coverage = piece area covered by the thread area (0.2mm half-width) of the piece's own stitches ÷ piece area.
Basis = every OFF tatami piece (successful fills).

| distribution | pieces | mm² | p1 | p5 | p10 | p50 | min |
|---|---|---|---|---|---|---|---|
| OFF tatami (basis) | 2832 | 398661.1 | 0.9978 | 0.9993 | 0.9997 | 1.0000 | 0.9924 |
| v2 satin, was tatami | 754 | 27606.5 | 0.9937 | 0.9953 | 0.9960 | 0.9980 | 0.9923 |

| candidate limit | value | satin pieces below (back to fill) | mm² | designs |
|---|---|---|---|---|
| basis p1 | 0.9978 | 320 (42.4%) | 8534.5 (30.9%) | 52 |
| basis p5 | 0.9993 | 652 (86.5%) | 23849.1 (86.4%) | 69 |
| basis p10 | 0.9997 | 715 (94.8%) | 26275.2 (95.2%) | 73 |

Red-circle pieces (`satin-alt-v2-issues.tsv`): F-sheet fans #1–3, tiger #3, c19 #3, c29 #5 are below every limit; c29 #1–3
(fork seam, the folded inner petals) pass p1 and fail p5/p10; tiger #1–2, c19 #1–2 and c29 #4 are not v2-new satin
pieces. Both distributions sit within 0.8% of full cover. The satin median (0.9980) is at the fill p1, so any fill-based
limit sends back the good pieces with the problem ones (all 21 c29 petals included at p5). By this measurement, coverage
does not separate the problem pieces.

(B) Connected spaces in v2 = same thread colour, pieces within `SatinCoverage` 0.27mm (union of touching pieces); only
spaces holding satin are counted. Mixed (satin + tatami): **20 of 903 spaces (2.2%) in 10 designs**, satin 1510.3 of
76290.8mm² (2.0%), tatami 2809.7mm² in those spaces; 15 of them (8 designs, satin 270.9mm²) hold v2-new satin, the rest
are main's own satin next to tatami. Largest: 20-baby-trex #003822 841.6 satin / 53.1 tatami, tiger #d15c00 253.0 / 5.9,
c07 #00673e 71.7 / 23.0, c02 #ba9800 69.1 / 437.9 (full list with preview px in `mixed-space-v2.tsv`).

## 5. Fork basis: Ink/Stitch fonts (embroidery-fonts c7e3a05, read-only)

Tool: `FontBranchMeasure` (`./gradlew :engine:fontBranchMeasure -PmeasureArgs="<fonts/src> <out.tsv>"`), output
`docs/experiments/satin-alt/font-branches.tsv` (87 fonts with satin Y/V/K/X/W/M/A, 2891 rows). Rails = two longest
subpaths of each satin path (InkStitchFont's ink-bounds rule); rungs ignored; font scale 1 (px × 25.4/96).
Overlap kinds per column pair: END = A's centerline ends inside B; THROUGH = A's centerline crosses B;
NONE = no pair with ≥ 0.05mm² overlap (then `gap_mm` = nearest distance between columns).

| Glyph (simple: 2–3 columns) | fonts | columns (most common) | fork joint | END overlap, median | next column start (doc order), median | Usable for Hangul (stage 3) |
|---|---|---|---|---|---|---|
| Y | 30 | 2 (17), 3 (13) | NONE (abut, gap median 0.00mm, p90 0.11) 22; with overlap 8 | 0.54mm (n=13, ≈0.16 × width) | 4.97mm | ㅅ ㅈ ㅊ forks: yes. Rule "straightest pair through, third ends" = Y with 2 columns |
| V | 27 | 2 | NONE (abut, gap median 0.00) 21; overlap 6 | 1.12mm (n=7) | 1.16mm | ㅅ apex: yes (2 columns meeting) |
| K | 14 | 3 (9), 2 (5) | NONE (abut) 14 | — | 4.15mm | ㅌ ㅠ T-joints: yes, as "bar through, legs end" (T not measured directly) |
| X | 3 | 2 | NONE (gap 0.00) 3 | — | 0.58mm | 4-way crossings (rare in Hangul): **unverified (미확인)**, n=3 |

Findings used in stage 2:
- Fonts split forks into one column per stroke (Y mostly 2–3 columns). Most fonts **abut** columns at the fork (gap 0);
  the rest overlap the ending column by a median **0.54mm (Y) / 1.12mm (V)**. Stage 2 uses the Y overlap 0.54mm
  everywhere (abutting relies on exact rails, which a Voronoi split does not give; the overlap removes the seam gap).
- Sewing order: 140/142 fonts set `auto_satin: false` (`font.py` default true, overridden in font.json); in document
  order the next column starts a median 5mm away (Y), so fonts connect columns with hand-placed non-satin elements
  (the "other" column in the TSV; split into run/fill not measured: **unverified (미확인)**). Stage 2 routes all columns
  of a piece together with the Ink/Stitch auto-satin port (running underpaths under later satin, no trims), which is the
  automatic form of the same connection.

### Hangul plan (stage 3, not implemented; HangulSatin.kt unchanged)

Today (`HangulSatin.generate`): one constant-width `StrokeToSatin` column per AutoTrace path; paths end at the fork
centre, so columns overlap by about half the stroke width (≈0.5 × width vs. font Y 0.16 × width); no through-merge;
`docs/hangul-centerline.md` leaves fork connection unconfirmed.

| Jamo | Joint | Font rule that applies | Change in stage 3 |
|---|---|---|---|
| ㅅ | λ fork | Y/V: long stroke through, short stroke ends with 0.54mm overlap | merge the straightest pair; trim the ending column to the overlap |
| ㅈ ㅊ | bar + ㅅ fork (T + λ) | Y + K | same; dot of ㅊ is its own column |
| ㅌ | E-like T-joints and corners | K (abut), T not measured | bar/vertical through, arms end; T-joint overlap **unverified (미확인)** until T glyphs (E, F, T) are measured |
| ㅠ | bar with two legs (2 T-joints) | as ㅌ | bar through, legs end |
| ㅎ | dot, bar, ring | no fork (ring = closed column) | none |
| crossings (some fonts' ㅊ/ㅈ strokes) | 4-way | X: n=3 only | **unverified (미확인)**; measure more fonts first |

Stage 3 steps: measure T-joints (E, F, T, H glyphs) with the same tool; apply `NarrowSatin.chains` (through-merge) to the
Hangul centerlines; compare against the current output with the existing font snapshot tests and the satin-coverage audit.

## 4. Limits found and next steps

- Same jump count but longer jump paths (+10% total length): the order between pieces is unchanged; ending a piece
  near the next piece's start is not attempted yet.
- (Stage 3 fixed the c29 top V with centerline travel.) Rejected pieces: the opening split when its
  remainder breaks into several tatami pieces (most narrow parts in 09-flame, 22-wolf-head, 35-maple-leaf). A running
  path along the piece edge (not a straight line) would accept more; to measure in stage 3.
- Stitch direction fans at sharp outer corners of wedge petals (c29 side petals, visible in the sheet); rung direction
  comes from the local centerline tangent only.
- Unverified numbers: `RUNG_PITCH_MM` 0.8, node merge 0.3mm, tangent chord ±0.3mm, rung de-duplication 0.05mm,
  overshoot 0.02mm. Sweep one at a time on ~4 files.
- Fonts mostly **abut** columns (gap 0); we overlap 0.54mm (the font minority) because the Voronoi split does not give
  shared rails. Real sew-out of an overlap vs. abut sample is the deciding test.
- Run time: ON renders 1.5–3× slower on most samples (render_ms in results JSON).

- Travel along a centerline can run over an arm that is already sewn (visible running on satin); the length is not
  measured yet (unverified, 미확인). 0.5mm cell maximum rose in some cases (total 100→106, max 16, below the 30 block).
- Up to 6 rung variants per piece: ON render time grows accordingly.
