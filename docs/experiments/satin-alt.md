# exp/satin-alt — narrow fill parts as variable-width satin (stage 1)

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
5. **Fewer jumps**: from the tatami end to each satin start, use a straight running travel (Ink/Stitch running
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
(priority 1 worse), all from the split path (tatami remainder + separate satin parts; straight travel only works when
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
