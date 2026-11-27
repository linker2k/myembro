// SPDX-License-Identifier: GPL-3.0-or-later
// Experimental (exp/satin-alt): narrow parts of a fill area as variable-width satin. Original myembro
// rung inference feeding the Ink/Stitch fill_to_satin port; see docs/experiments/satin-alt.md.
package io.github.linker2k.myembro.engine.inkstitch.svg

import io.github.linker2k.myembro.engine.geometry.Affine2D
import io.github.linker2k.myembro.engine.geometry.SvgPath
import io.github.linker2k.myembro.engine.inkstitch.elements.SatinParameters
import io.github.linker2k.myembro.engine.inkstitch.elements.SatinUnderlayPolicy
import io.github.linker2k.myembro.engine.inkstitch.elements.utils.FillToSatin
import io.github.linker2k.myembro.engine.inkstitch.elements.utils.StrokeToSatin
import io.github.linker2k.myembro.engine.inkstitch.stitch_plan.Stitch
import io.github.linker2k.myembro.engine.inkstitch.stitch_plan.StitchGroup
import io.github.linker2k.myembro.engine.inkstitch.stitches.AutoSatin
import io.github.linker2k.myembro.engine.inkstitch.stitches.RunningStitch
import io.github.linker2k.myembro.engine.inkstitch.svg.image.autotrace.AutoTraceCenterline
import io.github.linker2k.myembro.engine.inkstitch.svg.image.autotrace.AutoTraceFit
import io.github.linker2k.myembro.engine.inkstitch.svg.image.autotrace.AutoTraceThinning
import io.github.linker2k.myembro.engine.inkstitch.utils.Point
import io.github.linker2k.myembro.engine.model.EmbThread
import org.locationtech.jts.algorithm.locate.IndexedPointInAreaLocator
import org.locationtech.jts.geom.*
import org.locationtech.jts.geom.util.AffineTransformation
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.abs

/**
 * Splits one fill piece (mm) into a wide part (tatami) and narrow parts (variable-width satin).
 *
 * 1. Narrow = piece − opening(piece, r = [StitchTypeRule.SATIN_MAX_MM]/2): every point that no
 *    6.0mm disk inside the piece reaches (morphological opening, JTS buffer −r then +r).
 * 2. Each narrow component that the shared [StitchTypeRule] already calls SATIN (median ≥ 1.0mm,
 *    elongated) gets rungs perpendicular to its AutoTrace centerline (the same tracer as [RegionSatin]),
 *    each clipped to the component, so both rails are the component's own outline (variable width).
 * 3. Ink/Stitch fill_to_satin (port, [FillToSatin]) cuts the outline into satin sections at those rungs;
 *    Ink/Stitch auto-satin routes them. A component is kept as satin only if no needle segment leaves
 *    the component by more than [SatinCoverage.allowedDistanceMm]; otherwise it stays tatami.
 * 4. Moves between the tatami and the satins (user rule 2026-11-12: only a new line exposed outside the block is
 *    forbidden): a running travel that stays inside the piece (straight, or along the centerline graph), else a jump
 *    with a trim on the previous group (hand cut).
 */
object NarrowSatin {
    enum class Experiment { OFF, ON }

    /** Opening radius = half the shared satin maximum (6.0mm = corpus satin crossing p95). */
    /**
     * Satin width limit of the experiment (D10, 2026-11-15): StitchTypeRule.SATIN_MAX_MM (6.0, corpus satin crossing p95)
     * unless SATIN_ALT_MAXW overrides it for the 6/8/10/12mm measurement; 12mm = P8 maximum stitch length. Main (OFF)
     * keeps StitchTypeRule.SATIN_MAX_MM.
     */
    @Volatile var satinMaxMm: Double = System.getenv("SATIN_ALT_MAXW")?.toDoubleOrNull() ?: DEFAULT_MAXW_MM
    /** App default (user decisions D10 2026-11-16 MAXW = 10mm, final row width, inclusive; default switch 2026-11-23). */
    const val DEFAULT_MAXW_MM = 10.0
    /** App default since 2026-11-23 (user decision: SIMPLE v4 as the app default): "1" on, "0" off (measurement only), unset = [default]. */
    private fun flag(name: String, default: Boolean): Boolean = when (System.getenv(name)) { "1" -> true; "0" -> false; else -> default }
    val OPEN_RADIUS_MM: Double get() = satinMaxMm / 2
    /**
     * D10 (2026-11-15) split satin, SATIN_ALT_SPLIT=1: variable-width satin pieces use Ink/Stitch's split stitches with
     * max_stitch_length_mm = [SPLIT_MAX_STITCH_MM] and random_split_phase = true; every other split value stays the
     * Ink/Stitch v3.3.0 default. Basis: Wilcom EmbroideryStudio Auto Split tip "7.00 mm to preserve the satin effect".
     */
    @Volatile var split: Boolean = flag("SATIN_ALT_SPLIT", true)
    /**
     * D11 speed (2026-11-26): measurement-only records (Stats.pieceCoverage, simpleLog, bands, angles, lenLog) are
     * computed only when true; they never feed generation. SatinAltMeasure sets it; the app keeps false.
     */
    @Volatile var measure: Boolean = flag("SATIN_ALT_MEASURE", false)
    const val SPLIT_MAX_STITCH_MM = 7.0
    fun satinParameters(): SatinParameters =
        if (split) SatinParameters(max_stitch_length_mm = SPLIT_MAX_STITCH_MM, random_split_phase = true) else SatinParameters()
    /** Rung pitch along the centerline. Unverified (미확인): new value, to be swept. */
    const val RUNG_PITCH_MM = 0.8
    /** Ink/Stitch running_stitch_length default (2.5mm) and tolerance default (0.2mm) for travel inside a block. */
    private const val TRAVEL_MM = 2.5
    private const val TRAVEL_TOLERANCE_MM = 0.2
    private const val PIXEL_MM = RegionSatin.PIXEL_MM
    private const val PAD = 8

    data class Satin(val regionMm: Geometry, val groups: List<StitchGroup>)
    data class Split(val wideMm: Geometry, val satins: List<Satin>, val rejected: Int)

    private val factory = GeometryFactory()

    /** Any geometry failure (JTS robustness) means no split: the piece stays as main sews it. */
    fun split(pieceMm: Polygon, thread: EmbThread): Split? = runCatching { entry = null; splitOrThrow(pieceMm, thread) }
        .onFailure { if (it is InterruptedException || it is java.util.concurrent.CancellationException) throw it }.getOrNull()

    private fun splitOrThrow(pieceMm: Polygon, thread: EmbThread): Split? {
        if (debug) current = pieceMm.centroid.let { "[%.1f,%.1f a=%.1f]".format(it.x, it.y, pieceMm.area) }
        dbg { "split entry widths=" + StitchTypeRule.widths(pieceMm, 1.0).let { "max %.3f median %.3f centerline %.2f".format(it.maxMm, it.medianMm, it.centerlineMm) } }
        val opened = pieceMm.buffer(-OPEN_RADIUS_MM).buffer(OPEN_RADIUS_MM).intersection(pieceMm)
        val narrow = pieceMm.difference(opened)
        val candidates = (0 until narrow.numGeometries).map(narrow::getGeometryN).filterIsInstance<Polygon>()
            .filter { it.area > 0 && StitchTypeRule.classify(it, 1.0) == StitchTypeRule.Type.SATIN }
        dbg { "piece area=%.1f narrow=%d candidates=%d types=%s".format(pieceMm.area, narrow.numGeometries, candidates.size,
            (0 until narrow.numGeometries).map(narrow::getGeometryN).filterIsInstance<Polygon>().filter { it.area > 1 }.map { StitchTypeRule.widths(it, 1.0).let { w -> "%.1f/%.1f/%.1f".format(w.maxMm, w.medianMm, w.centerlineMm) } }) }
        if (candidates.isEmpty()) return null
        var rejected = 0
        val satins = candidates.flatMap { c -> satin(c, thread)?.let { listOf(Satin(c, it)) }
            ?: (if (perColumn) columnsSatin(c, thread) else emptyList()).ifEmpty { rejected++; emptyList() } }
        if (satins.isEmpty()) return Split(pieceMm, emptyList(), rejected)
        val wide = pieceMm.difference(factory.buildGeometry(satins.map { it.regionMm }).union())
        return Split(wide, satins, rejected)
    }

    private fun toPx(g: Geometry): Geometry = AffineTransformation.scaleInstance(Units.mmToPixels(1.0), Units.mmToPixels(1.0)).transform(g)
    private fun px(x: Double, y: Double) = Point(Units.mmToPixels(x), Units.mmToPixels(y))

    /** Centerlines of a region (mm) by RegionSatin's raster → AutoTrace thinning → fit path. */
    fun centerlines(regionMm: Geometry): List<List<Coordinate>> {
        val env = regionMm.envelopeInternal
        val left = floor(env.minX / PIXEL_MM).toInt() - PAD; val top = floor(env.minY / PIXEL_MM).toInt() - PAD
        val width = ceil(env.maxX / PIXEL_MM).toInt() + PAD - left; val height = ceil(env.maxY / PIXEL_MM).toInt() + PAD - top
        if (width.toLong() * height > 1_048_576) return emptyList()
        val inside = IndexedPointInAreaLocator(regionMm)
        val pixels = ByteArray(width * height) { i ->
            val c = Coordinate((left + i % width + .5) * PIXEL_MM, (top + i / width + .5) * PIXEL_MM)
            if (inside.locate(c) == Location.EXTERIOR) 255.toByte() else 0
        }
        val traced = runCatching { AutoTraceCenterline.trace(width, height, AutoTraceThinning.thin(width, height, pixels)) }.getOrNull()
            ?: return emptyList()
        return AutoTraceFit.fit(traced).mapNotNull { fitted ->
            fun v(p: AutoTraceFit.Point) = "${fmt(p.x.toDouble())} ${fmt(height - 1 - p.y.toDouble())}"
            val segments = fitted.segments.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val d = buildString {
                append("M ${v(segments.first().v[0])} ")
                for (s in segments) if (s.degree == 1) append("L ${v(s.v[3])} ") else append("C ${v(s.v[1])} ${v(s.v[2])} ${v(s.v[3])} ")
            }
            SvgPath.flatten(d, Affine2D.IDENTITY, tolerance = 0.1).singleOrNull()?.points
                ?.map { Coordinate((left + it.x + .5) * PIXEL_MM, (top + it.y + .5) * PIXEL_MM) }?.takeIf { it.size >= 2 }
        }
    }

    /** Rungs (mm) perpendicular to the centerlines, clipped to the region, non-crossing, ≤ satin maximum. */
    fun rungs(regionMm: Polygon, lines: List<List<Coordinate>>, phase: Double = 0.5): List<LineString> {
        val kept = ArrayList<LineString>()
        val reach = 2 * satinMaxMm
        for (line in lines) {
            val path = factory.createLineString(line.toTypedArray())
            val index = org.locationtech.jts.linearref.LengthIndexedLine(path)
            var s = RUNG_PITCH_MM * phase
            while (s < path.length) {
                val p = index.extractPoint(s)
                val a = index.extractPoint((s - 0.3).coerceAtLeast(0.0)); val b = index.extractPoint((s + 0.3).coerceAtMost(path.length))
                val dx = b.x - a.x; val dy = b.y - a.y; val n = hypot(dx, dy)
                s += RUNG_PITCH_MM
                if (n == 0.0) continue
                val nx = -dy / n; val ny = dx / n
                val ray = factory.createLineString(arrayOf(Coordinate(p.x - nx * reach, p.y - ny * reach), Coordinate(p.x + nx * reach, p.y + ny * reach)))
                val here = factory.createPoint(p)
                val clipped = runCatching { ray.intersection(regionMm) }.getOrNull() ?: continue // JTS robustness failure: skip this rung
                val piece = (0 until clipped.numGeometries).map(clipped::getGeometryN).filterIsInstance<LineString>()
                    .minByOrNull { it.distance(here) }?.takeIf { it.distance(here) < 1e-6 } ?: continue
                if (piece.length > satinMaxMm || piece.length < 0.05) continue
                // Extend 0.02mm past both rails so the rung crosses the outline (fill_to_satin needs 2 crossings).
                val c0 = piece.coordinates.first(); val c1 = piece.coordinates.last()
                val ux = (c1.x - c0.x) / piece.length; val uy = (c1.y - c0.y) / piece.length
                val rung = factory.createLineString(arrayOf(Coordinate(c0.x - ux * .02, c0.y - uy * .02), Coordinate(c1.x + ux * .02, c1.y + uy * .02)))
                if (kept.none { it.distance(rung) < 0.05 }) kept += rung
            }
        }
        return kept
    }

    private val debug = System.getProperty("myembro.narrowSatinDebug") == "true" || System.getenv("NARROW_SATIN_DEBUG") == "1"
    private var current = ""
    private inline fun dbg(m: () -> String) { if (debug) println("NS $current " + m()) }
    /** A whole piece (mm) as variable-width satin; null when it cannot be built inside the piece. */
    fun whole(pieceMm: Geometry, thread: EmbThread, previous: Stitch? = null): List<StitchGroup>? = runCatching { entry = previous; (pieceMm as? Polygon)?.let { satin(it, thread) } }
        .onFailure { if (it is InterruptedException || it is java.util.concurrent.CancellationException) throw it }.getOrNull()

    /** Stage 2 switch inside the experiment: fork pieces split into columns like font Y/V glyphs. */
    @Volatile var forkSplit: Boolean = true

    /**
     * Overlap of an ending column into its neighbour at a fork, mm. Ink/Stitch fonts (embroidery-fonts c7e3a05),
     * simple Y glyphs (2–3 columns) whose columns overlap: median END length 0.54mm
     * (docs/experiments/satin-alt/font-branches.tsv; FontBranchMeasure).
     */
    const val FORK_OVERLAP_MM = 0.54
    /** Measurement override (SATIN_ALT_OVERLAP mm); default [FORK_OVERLAP_MM]. Font simple-glyph END p90 = 1.46mm. */
    @Volatile var forkOverlapMm: Double = System.getenv("SATIN_ALT_OVERLAP")?.toDoubleOrNull() ?: FORK_OVERLAP_MM
    @Volatile var mergeThin: Boolean = System.getenv("SATIN_ALT_MERGETHIN") == "1"
    /** Centerline endpoints closer than this are one graph node. Unverified (미확인): 3 raster pixels. */
    private const val NODE_MM = 3 * PIXEL_MM

    /** Centerline chains: polylines joined at forks into the straightest through pair (font Y: stem + one arm). */
    fun chains(lines: List<List<Coordinate>>): List<List<Coordinate>> {
        val chains = lines.map { it.toMutableList() }.toMutableList()
        fun dir(c: List<Coordinate>, atStart: Boolean): Pair<Double, Double> {
            val path = if (atStart) c else c.reversed()
            val e = path.first()
            val far = path.firstOrNull { it.distance(e) >= 1.0 } ?: path.last()
            val n = hypot(far.x - e.x, far.y - e.y).takeIf { it > 0 } ?: 1.0
            return (far.x - e.x) / n to (far.y - e.y) / n
        }
        var merged = true
        while (merged) {
            merged = false
            // Every chain end with its node neighbours.
            data class End(val chain: Int, val start: Boolean) { }
            val ends = chains.indices.flatMap { listOf(End(it, true), End(it, false)) }
            fun point(e: End) = if (e.start) chains[e.chain].first() else chains[e.chain].last()
            for (e in ends) {
                val node = ends.filter { o -> point(o).distance(point(e)) < NODE_MM }
                if (node.size < 3 || node.map { it.chain }.toSet().size < node.size) continue
                // Straightest continuation: outgoing directions most opposite.
                var best: Pair<End, End>? = null; var bestDot = 2.0
                for (i in node.indices) for (j in i + 1 until node.size) {
                    val a = dir(chains[node[i].chain], node[i].start); val b = dir(chains[node[j].chain], node[j].start)
                    val dot = a.first * b.first + a.second * b.second
                    if (dot < bestDot) { bestDot = dot; best = node[i] to node[j] }
                }
                val (a, b) = best ?: continue
                val pa = if (a.start) chains[a.chain].reversed() else chains[a.chain]
                val pb = if (b.start) chains[b.chain] else chains[b.chain].reversed()
                val joined = (pa + pb.drop(1)).toMutableList()
                val keep = chains.filterIndexed { k, _ -> k != a.chain && k != b.chain }
                chains.clear(); chains += keep; chains += joined
                merged = true; break
            }
        }
        return chains
    }

    /** SATIN_ALT_STRIPE=1 (measurement): per-column mode uses [stripeColumns]. Neck rate (mm width per mm length) from
     * SATIN_ALT_NECK; basis = font column width-rate p99 (font-band.tsv, columns ≥ 20 rows). */
    @Volatile var stripeMode: Boolean = System.getenv("SATIN_ALT_STRIPE") == "1"
    @Volatile var neckRate: Double = System.getenv("SATIN_ALT_NECK")?.toDoubleOrNull() ?: Double.POSITIVE_INFINITY

    /**
     * One column per stripe: a chain with a free end (its endpoint is farther than the local width from every other
     * chain), walked from that end until the width (2 × distance to the piece boundary, sampled every 0.4mm = the
     * upstream satin row spacing) grows faster than [neckRate] — the neck where the stripe meets the outline mass.
     * Column = piece ∩ variable-width buffer of that part (radius = distance to boundary). Returns (chain index, column).
     */
    fun stripeColumns(regionMm: Polygon, chains: List<List<Coordinate>>): List<Pair<Int, Geometry>> {
        val boundary = regionMm.boundary
        val lines = chains.map { factory.createLineString(it.toTypedArray()) }
        fun width(c: Coordinate) = 2 * boundary.distance(factory.createPoint(c))
        fun free(k: Int, e: Coordinate): Boolean {
            val w = width(e); val p = factory.createPoint(e)
            return lines.indices.none { it != k && lines[it].distance(p) <= w }
        }
        val out = ArrayList<Pair<Int, Geometry>>()
        for (k in chains.indices) {
            val c = chains[k]; if (c.size < 2) continue
            val startFree = free(k, c.first()); val endFree = free(k, c.last())
            if (startFree == endFree) continue // both free = isolated stroke (normal path); none free = outline segment
            val path = if (startFree) c else c.reversed()
            val line = factory.createLineString(path.toTypedArray()); val idx = org.locationtech.jts.linearref.LengthIndexedLine(line)
            val step = SatinParameters().zigzag_spacing_mm
            var s = 0.0; var prevW = width(idx.extractPoint(0.0)); var cut = line.length
            while (s + step <= line.length) {
                val w = width(idx.extractPoint(s + step))
                if ((w - prevW) / step > neckRate) { cut = s; break }
                prevW = w; s += step
            }
            if (cut < 1.0) continue
            val part = idx.extractLine(0.0, cut) as LineString
            val coords = part.coordinates
            val radii = coords.map { boundary.distance(factory.createPoint(it)).coerceAtLeast(0.05) }.toDoubleArray()
            val band = runCatching { org.locationtech.jts.operation.buffer.VariableBuffer(part, radii).result }.getOrNull() ?: continue
            val col = runCatching { org.locationtech.jts.operation.overlayng.OverlayNGRobust.overlay(regionMm, band, org.locationtech.jts.operation.overlayng.OverlayNG.INTERSECTION) }.getOrNull() ?: continue
            out += k to col
        }
        return out
    }

    /** SATIN_ALT_TY=1 (measurement): [tyColumns] instead of Voronoi columns. */
    @Volatile var tyJoints: Boolean = System.getenv("SATIN_ALT_TY") == "1"

    /**
     * Font-style T/Y joints (basis: Ink/Stitch fonts, simple T/Y glyphs abut the ending column on the through column's
     * edge — T 13/21 fonts, Y 17/30, font-joints-TYV.tsv). Chains longest first (the through stroke); each column is the
     * remaining piece ∩ a variable-width buffer of its centerline whose radius at every vertex is that vertex's distance
     * to the piece boundary (JTS VariableBuffer), so the through column keeps the joint and an ending column's rails end
     * on its edge. No Voronoi seam, no overlap value. Leftover bits go to the column they touch most.
     */
    fun tyColumns(regionMm: Polygon, chains: List<List<Coordinate>>): List<Geometry> {
        fun polys(g: Geometry): Geometry {
            val p = (0 until g.numGeometries).map(g::getGeometryN).flatMap { x ->
                if (x is Polygon) listOf(x) else if (x is org.locationtech.jts.geom.MultiPolygon) (0 until x.numGeometries).map { x.getGeometryN(it) } else emptyList() }
                .filter { !it.isEmpty && it.area > 0 }
            return if (p.isEmpty()) factory.createPolygon() else factory.buildGeometry(p).union()
        }
        fun op(a: Geometry, b: Geometry, code: Int) = polys(org.locationtech.jts.operation.overlayng.OverlayNGRobust.overlay(a, b, code))
        val boundary = regionMm.boundary
        val order = chains.indices.sortedByDescending { factory.createLineString(chains[it].toTypedArray()).length }
        var remaining: Geometry = regionMm
        val out = MutableList<Geometry>(chains.size) { factory.createPolygon() }
        for (k in order) {
            val line = factory.createLineString(chains[k].toTypedArray())
            val radii = chains[k].map { c -> boundary.distance(factory.createPoint(c)).coerceAtLeast(0.05) }.toDoubleArray()
            val band = runCatching { polys(org.locationtech.jts.operation.buffer.VariableBuffer(line, radii).result) }.getOrNull() ?: continue
            val col = op(remaining, band, org.locationtech.jts.operation.overlayng.OverlayNG.INTERSECTION)
            out[k] = col; remaining = op(remaining, col, org.locationtech.jts.operation.overlayng.OverlayNG.DIFFERENCE)
        }
        for (i in 0 until remaining.numGeometries) {
            val bit = remaining.getGeometryN(i); if (bit.isEmpty || bit.area <= 0) continue
            val near = bit.buffer(0.05)
            val j = out.indices.maxByOrNull { op(near, out[it], org.locationtech.jts.operation.overlayng.OverlayNG.INTERSECTION).area } ?: continue
            out[j] = op(out[j], bit, org.locationtech.jts.operation.overlayng.OverlayNG.UNION)
        }
        return out
    }

    /** One column region per chain: the piece's Voronoi cells of the chain's points (Ink/Stitch fill_to_stroke uses
     * shapely voronoi_diagram for centerlines), plus [FORK_OVERLAP_MM] into its neighbours. */
    fun columns(regionMm: Polygon, chains: List<List<Coordinate>>): List<Geometry> {
        val sites = HashMap<Coordinate, Int>()
        chains.forEachIndexed { k, c ->
            val line = factory.createLineString(c.toTypedArray()); val index = org.locationtech.jts.linearref.LengthIndexedLine(line)
            var s = 0.0
            while (s <= line.length) { sites.putIfAbsent(index.extractPoint(s), k); s += 2 * PIXEL_MM }
            sites.putIfAbsent(c.last(), k)
        }
        val builder = org.locationtech.jts.triangulate.VoronoiDiagramBuilder()
        builder.setSites(sites.keys)
        builder.setClipEnvelope(org.locationtech.jts.geom.Envelope(regionMm.envelopeInternal).apply { expandBy(1.0) })
        val diagram = builder.getDiagram(factory)
        val cells = chains.indices.map { mutableListOf<Geometry>() }
        for (i in 0 until diagram.numGeometries) {
            val cell = diagram.getGeometryN(i); val site = cell.userData as Coordinate
            sites[site]?.let { cells[it] += cell }
        }
        val owned = cells.map { org.locationtech.jts.operation.union.UnaryUnionOp.union(it).intersection(regionMm) }.toMutableList()
        if (mergeThin) {
            // SATIN_ALT_MERGETHIN=1 (measurement): a cell the shared rule calls RUNNING (median < 1.0mm) joins the
            // neighbour it shares the longest boundary with; its own column becomes empty.
            for (i in owned.indices) {
                val g = owned[i]; if (g.isEmpty || g.area <= 0) continue
                if (StitchTypeRule.classify(g, 1.0) != StitchTypeRule.Type.RUNNING) continue
                val near = g.buffer(0.05)
                val j = owned.indices.filter { it != i && !owned[it].isEmpty }.maxByOrNull { near.intersection(owned[it]).area } ?: continue
                if (near.intersection(owned[j]).area <= 0) continue
                owned[j] = owned[j].union(g); owned[i] = factory.createPolygon()
            }
        }
        return owned.map { if (it.isEmpty) it else it.buffer(forkOverlapMm).intersection(regionMm) }
    }

    private fun forked(regionMm: Polygon, lines: List<List<Coordinate>>, thread: EmbThread, phase: Double): List<StitchGroup>? {
        val chains = chains(lines)
        val cols = runCatching { if (tyJoints) tyColumns(regionMm, chains) else columns(regionMm, chains) }
            .onFailure { e -> dbg { "columns failed ${e.javaClass.simpleName}: ${e.message}" }; Stats.colLog.add("${regionMm.area.toInt()}\t-1\t-\twhole-columns-failed\t${e.javaClass.simpleName}: ${e.message?.take(100)}\t") }
            .getOrNull() ?: return null
        val sections = ArrayList<StrokeToSatin.Section>()
        for ((k, col) in cols.withIndex()) {
            if (col.isEmpty) continue
            val poly = (0 until col.numGeometries).map(col::getGeometryN).filterIsInstance<Polygon>().maxByOrNull { it.area } ?: return null
            val rungs = rungs(poly, listOf(chains[k]), phase).ifEmpty { dbg { "fork col $k no rungs" }; return null }
            val made = runCatching { FillToSatin.convert(toPx(poly) as Polygon, rungs.map { r -> r.coordinates.map { px(it.x, it.y) } }) }
                .onFailure { dbg { "fork col $k f2s fail $it" } }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
            sections += made.map { s -> StrokeToSatin.Section(s.left, s.right, s.rungs.map { it.first() to it.last() }) }
            lastSections = sections.toList()
        }
        val median = StitchTypeRule.medianWidth(regionMm)
        for (routed in routings(sections, thread, SatinUnderlayPolicy.withDefault(satinParameters(), median))) {
            dbg { "fork chains=${chains.size} sections=${sections.size} jumpEdges=${routed.jumpEdges}" }
            chainsForTravel = chains
            joinRouted(regionMm, routed)?.let { j -> checked(regionMm, j)?.let { return it } }
        }
        return null
    }

    private fun joinRouted(regionMm: Polygon, routed: AutoSatin.Result): List<StitchGroup>? {
        // User rule (2026-11-12): only a new line exposed outside the block is forbidden. A move between groups is a running
        // travel inside the piece (straight or along the centerline graph); otherwise the previous group trims (jump +
        // hand cut), so no short move is sewn across empty space. Old rule ([allowJumps] false): tatami.
        val joined = ArrayList<StitchGroup>()
        for (g in routed.groups) {
            if (g.stitches.any { it.jump }) {
                if (!allowJumps) { dbg { "fork jump inside group" }; jumpRuleHit = true; return null }
                usedJump = true
            }
            val from = joined.lastOrNull()?.stitches?.lastOrNull()
            if (from == null) { joined += g; continue }
            val moved = travelOrNull(regionMm, from, listOf(g), chainsForTravel)
            if (moved != null) { joined += moved; continue }
            if (!allowJumps) { dbg { "fork move leaves piece" }; jumpRuleHit = true; return null }
            joined[joined.lastIndex] = joined.last().copy(trimAfter = true); usedJump = true
            joined += g
        }
        return joined
    }

    /** Stage B (user, 2026-11-12: fewer jumps without new stitches): piece order and satin entry/direction. */
    @Volatile var optimizeOrder: Boolean = System.getenv("SATIN_ALT_ORDER") == "1"
    /** Last stitch before the piece being built (px), for the entry choice; null = no preference. */
    @Volatile var entry: Stitch? = null

    /**
     * Auto-satin routings of the same sections, best entry first. Stage A: the sections as given. Stage B: also reversed
     * section order and reversed rails (sewing direction), sorted by distance from [entry] to the first stitch. Only
     * order/direction change; every stitch still comes from the Ink/Stitch satin and auto-satin ports.
     */
    private fun routings(sections: List<StrokeToSatin.Section>, thread: EmbThread, params: SatinParameters): List<AutoSatin.Result> {
        fun rev(x: StrokeToSatin.Section) = StrokeToSatin.Section(x.left.reversed(), x.right.reversed(), x.rungs)
        val from = entry
        val candidates = if (!optimizeOrder || from == null) listOf(sections)
            else listOf(sections, sections.reversed(), sections.map(::rev), sections.reversed().map(::rev))
        val routed = candidates.mapNotNull { c -> runCatching { AutoSatin.route(c, thread, params) }.getOrNull()
            ?.takeIf { it.discardedSatins == 0 && it.groups.any { g -> g.stitches.isNotEmpty() } } }
        if (from == null) return routed
        return routed.sortedBy { r -> r.groups.first { it.stitches.isNotEmpty() }.stitches.first().let { hypot(it.x - from.x, it.y - from.y) } }
    }

    private var chainsForTravel: List<List<Coordinate>> = emptyList()

    /** SATIN_ALT_COLS=1 (split path only): when a forked candidate fails as a whole, accept its columns one by one. */
    @Volatile var perColumn: Boolean = System.getenv("SATIN_ALT_COLS") == "1"

    /**
     * Each fork column of [regionMm] on its own: rungs, fill_to_satin, auto-satin, and the same checks (zero outside,
     * zero uncovered, band test) against that column. Passing columns become separate satins; the rest stays in the
     * piece's tatami remainder. Rung phase ½, forward centerline only.
     */
    /** Measurement switch (SATIN_ALT_COLSEAM=1, with COLS): only stripe columns (a chain with a free end), and their
     * coverage is judged outside the seam zone (the column's overlap with neighbouring columns). Not a rule. */
    @Volatile var colSeam: Boolean = System.getenv("SATIN_ALT_COLSEAM") == "1"

    private fun columnsSatin(regionMm: Polygon, thread: EmbThread): List<Satin> {
        val lines = centerlines(regionMm); if (lines.size < 2) { Stats.colLog.add("${regionMm.area.toInt()}\t-1\t-\tcenterlines<2\t${lines.size}\t"); return emptyList() }
        val chains = chains(lines)
        val stripeCols = if (stripeMode) runCatching { stripeColumns(regionMm, chains) }.getOrDefault(emptyList()) else null
        if (stripeCols != null) Stats.colLog.add("${regionMm.area.toInt()}\t-1\t-\tstripes-found\t${stripeCols.size} of ${chains.size} chains\t")
        val cols = if (stripeCols != null) chains.indices.map { k -> stripeCols.firstOrNull { it.first == k }?.second ?: factory.createPolygon() }
            else runCatching { if (tyJoints) tyColumns(regionMm, chains) else columns(regionMm, chains) }
            .onFailure { Stats.colLog.add("${regionMm.area.toInt()}\t-1\t-\tcolumns-failed\t${it.javaClass.simpleName}: ${it.message?.take(80)}\t") }.getOrNull() ?: return emptyList()
        val ends = chains.flatMap { listOf(it.first(), it.last()) }
        fun stripe(k: Int) = listOf(chains[k].first(), chains[k].last()).any { e -> ends.count { it.distance(e) < NODE_MM } == 1 }
        val out = ArrayList<Satin>()
        fun log(k: Int, reason: String, value: String = "", limit: String = "") =
            Stats.colLog.add("${regionMm.area.toInt()}\t$k\t${stripe(k)}\t$reason\t$value\t$limit")
        for ((k, col) in cols.withIndex()) {
            if (stripeCols != null && col.isEmpty) continue // not a stripe: outline part stays tatami
            val poly = (0 until col.numGeometries).map(col::getGeometryN).filterIsInstance<Polygon>().maxByOrNull { it.area }
                ?: run { log(k, "empty"); null } ?: continue
            if (colSeam && !stripe(k)) { log(k, "outline-column (skipped in seam test)"); continue }
            val w = StitchTypeRule.widths(poly, 1.0)
            val type = StitchTypeRule.classify(w)
            if (type != StitchTypeRule.Type.SATIN) { log(k, "classify=$type", "max %.2f median %.2f centerline %.2f".format(w.maxMm, w.medianMm, w.centerlineMm),
                "max<=6.0 median>=1.0 centerline>=2*max"); continue }
            val rungs = rungs(poly, listOf(chains[k])); if (rungs.isEmpty()) { log(k, "no-rungs", "chain %.2fmm".format(factory.createLineString(chains[k].toTypedArray()).length)); continue }
            val made = runCatching { FillToSatin.convert(toPx(poly) as Polygon, rungs.map { r -> r.coordinates.map { px(it.x, it.y) } }) }
                .getOrNull()?.takeIf { it.isNotEmpty() } ?: run { log(k, "fill_to_satin-failed", "rungs ${rungs.size}"); null } ?: continue
            val sections = made.map { x -> StrokeToSatin.Section(x.left, x.right, x.rungs.map { it.first() to it.last() }) }
            val worst = sections.mapNotNull { x -> SatinBand.summary(x.left, x.right, x.rungs.map { r -> io.github.linker2k.myembro.engine.inkstitch.elements.SatinColumn.Rung(r.first, r.second) }) }
            if (bandFilter && worst.any { it.normalP90 > BAND_NORMAL_P90 || it.ratioP90 > BAND_RATIO_P90 || it.turnP90 > BAND_TURN_P90 || it.turnWin5Max > bandWinLimit }) {
                log(k, "band", "turn %.1f ratio %.2f normal %.1f win5 %.1f".format(worst.maxOf { it.turnP90 }, worst.maxOf { it.ratioP90 }, worst.maxOf { it.normalP90 }, worst.maxOf { it.turnWin5Max }),
                    "turn<=$BAND_TURN_P90 ratio<=$BAND_RATIO_P90 normal<=$BAND_NORMAL_P90"); continue }
            val routed = runCatching { AutoSatin.route(sections, thread, SatinUnderlayPolicy.withDefault(SatinParameters(), StitchTypeRule.medianWidth(poly))) }
                .getOrNull()?.takeIf { it.discardedSatins == 0 && it.groups.isNotEmpty() } ?: run { log(k, "auto_satin-failed"); null } ?: continue
            chainsForTravel = listOf(chains[k])
            val joined = joinRouted(poly, routed) ?: run { log(k, "join-failed"); null } ?: continue
            val outLen = outsideLengthMm(poly, joined)
            if (outLen > 0.0) { log(k, "outside", "%.3fmm".format(outLen), "0"); Stats.columnsRejected++; continue }
            val gap = SatinCoverage.uncoveredAreaMm2(poly, joined)
            val seamZone = runCatching { poly.intersection(UnaryUnionOpHelper.union(cols.filterIndexed { j, _ -> j != k }).buffer(FORK_OVERLAP_MM)) }.getOrNull()
            val gapOff = if (seamZone == null || seamZone.isEmpty) gap else SatinCoverage.uncoveredAreaMm2(poly.difference(seamZone), joined)
            if (gap > gapTol && !(colSeam && gapOff <= 0.0)) { log(k, "coverage", "gap %.4fmm2 (outside seam zone %.4f)".format(gap, gapOff), "0"); Stats.columnsRejected++; continue }
            val cen = poly.centroid
            log(k, "ACCEPTED", "gap %.4f outside-seam %.4f win5 %.1f at %.1f,%.1f".format(gap, gapOff, worst.maxOfOrNull { it.turnWin5Max } ?: 0.0, cen.x, cen.y))
            out += Satin(poly, joined); Stats.columnsAccepted++
        }
        dbg { "per-column: ${out.size}/${cols.size} columns satin" }
        return out
    }

    /** Band test (SATIN_ALT_BAND=1): a piece is satin only if every section passes. Limits = Ink/Stitch font columns'
     * p99 of the per-column p90 (FontBandMeasure, docs/experiments/satin-alt/font-band.tsv); set after measuring. */
    @Volatile var bandFilter: Boolean = System.getenv("SATIN_ALT_BAND") == "1" || flag("SATIN_ALT_SIMPLE", true)
    // Ink/Stitch font satin columns with ≥ 20 rows (38212 columns, embroidery-fonts c7e3a05), p99 of the per-column p90
    // (font-band.tsv). Short columns are excluded: fonts use them as deliberate corner/miter pieces (e.g. the corner of "L").
    var BAND_NORMAL_P90 = 62.16
    var BAND_RATIO_P90 = 7.39
    var BAND_TURN_P90 = 41.85
    /** Measurement switches: SATIN_ALT_BANDWIN = limit on SatinBand.turnWin5Max (°/mm); SATIN_ALT_GAPTOL = uncovered
     * area (mm²) still counted as covered (P2: one 0.1×0.1mm PES unit = 0.01mm²). Defaults change nothing. */
    @Volatile var bandWinLimit: Double = System.getenv("SATIN_ALT_BANDWIN")?.toDoubleOrNull() ?: Double.POSITIVE_INFINITY
    /**
     * SATIN_ALT_GAPRATIO=1 (D4 supplement 2026-11-15, user: "채우기 판단 기준은 조각이야 =(세틴/원조각 넓이)"): [checked]
     * drops the absolute gap test ([gapTol], 0mm²) and rejects a candidate only when its uncovered share of the piece is
     * above [maxUncovered] (D4 definition: [sourceCoverage] with the 0.2mm half-width thread area of [candidatePattern]).
     */
    @Volatile var gapRatio: Boolean = flag("SATIN_ALT_GAPRATIO", true)
    /** [gapRatio] decision: (reject, coverage) for a piece and its needle segments (mm). */
    fun gapRatioRejects(regionMm: Geometry, lines: List<LineString>): Pair<Boolean, Double> =
        sourceCoverage(regionMm, lines).let { uncoveredTooHigh(it) to it }
    @Volatile var gapTol: Double = System.getenv("SATIN_ALT_GAPTOL")?.toDoubleOrNull() ?: 0.0

    /** false = the stage-3 rule (any needed jump inside a piece → tatami); measurement switch only. */
    @Volatile var allowJumps: Boolean = System.getenv("SATIN_ALT_OLDJUMP") != "1"
    private var jumpRuleHit = false
    private var usedJump = false

    /**
     * Rung sampling variants, tried in order; the first that passes every guard wins (no guard is relaxed).
     * Rungs start at one centerline end, so a mirrored shape gets a different rung phase and direction: tiny
     * coverage differences made mirror-symmetric pieces disagree (c29: left accepted, right gap 0.0004–0.31mm²).
     * Phases: ½ (stage 2), ¼, ¾ of [RUNG_PITCH_MM]; each forward and with reversed centerlines.
     */
    private val VARIANTS = listOf(0.5, 0.25, 0.75).flatMap { listOf(it to false, it to true) }

    /**
     * SATIN_ALT_SIMPLE=1 (user decision 2026-11-12, scope option 1): variable-width satin only for a piece whose
     * centerline is one open line (2 ends, no branch) and that passes the band test; no opening split, no fork split.
     */
    @Volatile var simpleMode: Boolean = flag("SATIN_ALT_SIMPLE", true)

    private var simpleLine: List<Coordinate>? = null

    /**
     * One-stroke test (SIMPLE): drop spurs — a centerline line with a free end whose length ≤ the local width (2 × distance
     * to the boundary) at its other end — then join what is left at forks ([chains]). One chain left (open, or a closed
     * loop) = one stroke. Returns the chain or null, and a reason line (raw lines, spurs dropped, chains left, closed).
     */
    fun simpleChain(regionMm: Polygon, raw: List<List<Coordinate>>): Pair<List<Coordinate>?, String> {
        if (raw.isEmpty()) return null to "no centerline"
        val boundary = regionMm.boundary
        var lines = raw
        var dropped = 0; val spurInfo = ArrayList<String>()
        while (lines.size > 1) {
            val ends = lines.flatMap { listOf(it.first(), it.last()) }
            fun near(e: Coordinate) = ends.count { it.distance(e) < NODE_MM } > 1 ||
                lines.any { l -> l.first() != e && l.last() != e && factory.createLineString(l.toTypedArray()).distance(factory.createPoint(e)) < NODE_MM }
            val spur = lines.withIndex().firstOrNull { (_, l) ->
                val len = factory.createLineString(l.toTypedArray()).length
                val aFree = !near(l.first()); val bFree = !near(l.last())
                if (aFree == bFree) false else {
                    val attached = if (aFree) l.last() else l.first()
                    len <= 2 * boundary.distance(factory.createPoint(attached))
                }
            } ?: break
            spurInfo += "%.2f".format(factory.createLineString(spur.value.toTypedArray()).length)
            lines = lines.filterIndexed { i, _ -> i != spur.index }; dropped++
        }
        // Join lines that meet end to end with no third line there (degree-2 node: a corner such as a V apex, not a
        // branch); then join at forks as [chains] does.
        val work = lines.map { it.toMutableList() }.toMutableList()
        // D11 speed (2026-11-26): the piece buffer is the same for every end pair; built once per call, on first use.
        val inside by lazy { org.locationtech.jts.geom.prep.PreparedGeometryFactory.prepare(regionMm.buffer(1e-6)) }
        var merged = true
        while (merged && work.size > 1) {
            merged = false
            loop@ for (i in work.indices) for (j in work.indices) if (i < j) {
                for ((ai, aEnd) in listOf(0 to work[i].first(), 1 to work[i].last())) for ((bi, bEnd) in listOf(0 to work[j].first(), 1 to work[j].last())) {
                    // Meeting ends, or ends of a band bent at a sharp corner (AutoTrace leaves a gap there): the straight
                    // segment between them stays inside the piece and no third line end is nearer than that gap.
                    val gap = aEnd.distance(bEnd)
                    if (gap >= NODE_MM && !inside.covers(factory.createLineString(arrayOf(aEnd, bEnd)))) continue
                    val others = work.indices.filter { it != i && it != j }.flatMap { listOf(work[it].first(), work[it].last()) }
                    if (others.any { it.distance(aEnd) <= maxOf(gap, NODE_MM) || it.distance(bEnd) <= maxOf(gap, NODE_MM) }) continue
                    val a = if (ai == 1) work[i] else work[i].reversed()
                    val b = if (bi == 0) work[j] else work[j].reversed()
                    val m = (a + b.drop(1)).toMutableList()
                    val rest = work.filterIndexed { k, _ -> k != i && k != j }
                    work.clear(); work += rest; work += m; merged = true; break@loop
                }
            }
        }
        val joined = chains(work)
        val closed = joined.size == 1 && joined[0].first().distance(joined[0].last()) < NODE_MM
        val gaps = if (work.size == 2) {
            val ends = listOf(work[0].first(), work[0].last()); val ends2 = listOf(work[1].first(), work[1].last())
            val (a, b) = ends.flatMap { x -> ends2.map { y -> x to y } }.minBy { (x, y) -> x.distance(y) }
            ", end gap %.2fmm local width %.2fmm".format(a.distance(b), 2 * boundary.distance(factory.createPoint(Coordinate((a.x + b.x) / 2, (a.y + b.y) / 2))))
        } else ""
        val why = "raw ${raw.size} lines, spurs dropped $dropped ${spurInfo}, chains ${joined.size}, closed $closed$gaps"
        return (if (joined.size == 1) joined[0] else null) to why
    }

    /** Measurement: the finished group list of the last render (px), set by VectorArt. */
    @Volatile var lastGroups: List<StitchGroup> = emptyList()

    private val reasons = ArrayList<String>()
    private fun satin(regionMm: Polygon, thread: EmbThread): List<StitchGroup>? {
        reasons.clear()
        val made = satinInner(regionMm, thread)
        val c = regionMm.centroid
        Stats.pieceLog.add("%.2f\t%.2f\t%.2f\t%s\t%s".format(c.x, c.y, regionMm.area, if (made != null) "accepted" else "rejected", reasons.distinct().joinToString("; ")))
        if (captureRejected) Stats.attempts["%.2f,%.2f,%.1f".format(c.x, c.y, regionMm.area)] = (if (made != null) "accepted" else "rejected") + "\t" + reasons.distinct().joinToString("; ")
        if (made != null && simpleMode && measure) Stats.pieceCoverage["%.2f,%.2f,%.1f".format(c.x, c.y, regionMm.area)] = coverage(regionMm, made)
        return made
    }

    /**
     * Measurement only (fork recheck, user request 2026-11-14): pieces (keys "x,y,area" as [pieceKey] with 2/2/1 digits)
     * built with the stage 2–5 fork-split path inside a SIMPLE render — no one-stroke test and no band filter; the band
     * result, joints and sections are recorded in [Stats.forkProbe]. Empty = no effect.
     */
    @Volatile var forkAllow: Set<String> = emptySet()

    private fun satinInner(regionMm: Polygon, thread: EmbThread): List<StitchGroup>? {
        val probeKey = "%.2f,%.2f,%.1f".format(regionMm.centroid.x, regionMm.centroid.y, regionMm.area)
        val forkProbe = simpleMode && probeKey in forkAllow
        val bandFilter = bandFilter && !forkProbe
        if (simpleMode && !forkProbe) {
            val (chain, why) = simpleChain(regionMm, centerlines(regionMm))
            if (measure) Stats.simpleLog.add("%.1f\t%.1f\t%.1f\t%s".format(regionMm.centroid.x, regionMm.centroid.y, regionMm.area, why))
            if (chain == null) { dbg { "simple: $why" }; reasons += "one-stroke: $why"; return null }
            // Qualification is topology (one stroke); construction stays as before: a stroke bent at a corner (raw lines
            // joined across the corner gap) is still sewn as one column per raw line (fork split), which covers the corner.
            simpleLine = if (why.startsWith("raw 1 ")) chain else null
        }
        if (debug) current = regionMm.centroid.let { "[%.1f,%.1f a=%.1f]".format(it.x, it.y, regionMm.area) }
        dbg { "satin entry widths=" + StitchTypeRule.widths(regionMm, 1.0).let { "max %.3f median %.3f centerline %.2f".format(it.maxMm, it.medianMm, it.centerlineMm) } }
        val traced = (if (simpleMode && !forkProbe) simpleLine?.let { listOf(it) } else null) ?: centerlines(regionMm).ifEmpty { dbg { "no centerline" }; return null }
        jumpRuleHit = false
        for ((phase, reversed) in VARIANTS) {
            usedJump = false
            val lines = if (reversed) traced.reversed().map { it.reversed() } else traced
            val made = if (forkSplit && lines.size >= 2) forked(regionMm, lines, thread, phase)?.let { checked(regionMm, it) }
                else single(regionMm, lines, thread, phase)
            if (made != null) {
                if (simpleMode) {
                    val (wide, w) = rowWidthRejects(made)
                    if (wide) { dbg { "row width %.3f".format(w) }; reasons += "width %.3fmm".format(w); captureRejected(regionMm, made, reasons.last()); continue }
                }
                val worst = lastSections.mapNotNull { SatinBand.summary(it.left, it.right,
                    it.rungs.map { r -> io.github.linker2k.myembro.engine.inkstitch.elements.SatinColumn.Rung(r.first, r.second) }) }
                val band = worst.isEmpty() || worst.all { it.normalP90 <= BAND_NORMAL_P90 && it.ratioP90 <= BAND_RATIO_P90 && it.turnP90 <= BAND_TURN_P90 && it.turnWin5Max <= bandWinLimit }
                val c = regionMm.centroid
                val joints = if (measure || forkProbe) SatinBand.jointAngles(lastSections.map { Triple(it.left, it.right, it.rungs.map { r -> io.github.linker2k.myembro.engine.inkstitch.elements.SatinColumn.Rung(r.first, r.second) }) }) else emptyList()
                if (measure) Stats.bands += Stats.Band(c.x, c.y, regionMm.area, worst.maxOfOrNull { it.normalP90 } ?: 0.0, worst.maxOfOrNull { it.ratioP90 } ?: 0.0,
                    worst.maxOfOrNull { it.turnP90 } ?: 0.0, bandFilter && !band, "on", joints.maxOrNull() ?: 0.0, joints.size, worst.maxOfOrNull { it.turnWin5Max } ?: 0.0,
                    worst.maxOfOrNull { it.widthMax } ?: 0.0, worst.maxOfOrNull { it.widthP90 } ?: 0.0, worst.minOfOrNull { it.curveRatioP10 } ?: Double.POSITIVE_INFINITY)
                if (bandFilter && !band) { dbg { "not a band: $worst" }
                    reasons += "band: turn %.1f ratio %.2f normal %.1f win5 %.1f".format(worst.maxOf { it.turnP90 }, worst.maxOf { it.ratioP90 }, worst.maxOf { it.normalP90 }, worst.maxOf { it.turnWin5Max }); captureRejected(regionMm, made, reasons.last()); continue }
                if (forkProbe) Stats.forkProbe[probeKey] = "band=${if (band) 1 else 0}\tjoints=${joints.size}\tsections=${lastSections.size}\tlines=${lines.size}\t" +
                    "normal=%.1f ratio=%.2f turn=%.1f".format(worst.maxOfOrNull { it.normalP90 } ?: 0.0, worst.maxOfOrNull { it.ratioP90 } ?: 0.0, worst.maxOfOrNull { it.turnP90 } ?: 0.0)
                dbg { "variant phase=$phase reversed=$reversed" }; if (measure) Stats.record(lastSections); if (usedJump) Stats.jumpKeptPieces++
                return made.map { g -> g.copy(stitches = g.stitches.map { st -> st.copy(tags = st.tags + "myembro.satin") }) }
            }
        }
        if (jumpRuleHit) { Stats.jumpRuleTatami++; dbg { "TATAMI by jump rule" } }
        return null
    }

    private fun single(regionMm: Polygon, lines: List<List<Coordinate>>, thread: EmbThread, phase: Double): List<StitchGroup>? {
        val rungs = rungs(regionMm, lines, phase).ifEmpty { dbg { "no rungs" }; return null }
        dbg { "lines=${lines.size} rungs=${rungs.size}" }
        val shapePx = toPx(regionMm) as Polygon
        val sections = runCatching {
            FillToSatin.convert(shapePx, rungs.map { r -> r.coordinates.map { px(it.x, it.y) } })
        }.onFailure { dbg { "f2s fail $it" } }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        val asStroke = sections.map { s -> StrokeToSatin.Section(s.left, s.right, s.rungs.map { it.first() to it.last() }) }
        lastSections = asStroke
        val median = StitchTypeRule.medianWidth(regionMm)
        for (routed in routings(asStroke, thread, SatinUnderlayPolicy.withDefault(satinParameters(), median))) {
            if (routed.jumpEdges != 0) {
                if (!allowJumps) { dbg { "route jumps ${routed.jumpEdges}" }; jumpRuleHit = true; continue }
                usedJump = true
            }
            checked(regionMm, routed.groups)?.let { return it }
        }
        return null
    }

    /** Zero needle length outside the piece and main's satin rule (StitchTypeRule.generateRegion): no uncovered area. */
    private fun checked(regionMm: Polygon, groups: List<StitchGroup>): List<StitchGroup>? {
        val out = outsideLengthMm(regionMm, groups)
        if (gapRatio) {
            // D4 supplement 2026-11-15: the coverage test is the piece ratio only (uncovered / source piece > 1%), on the
            // whole piece (all its bands together); outside stays as before.
            if (out > 0.0) { reasons += "outside %.3fmm".format(out); captureRejected(regionMm, groups, "outside %.3fmm".format(out)); return null }
            val (reject, cov) = gapRatioRejects(regionMm, needleLinesMm(candidatePattern(groups)))
            lastGap = (1 - cov) * regionMm.area
            if (reject) { val why = "uncovered %.3f%%".format(100 * (1 - cov)); reasons += why; captureRejected(regionMm, groups, why); return null }
            logLengths(regionMm, groups)
            return groups
        }
        val gap = if (out > 0.0) Double.NaN else SatinCoverage.uncoveredAreaMm2(regionMm, groups)
        dbg { "outside=%.2fmm uncovered=%.3fmm2 area=%.1f".format(out, gap, regionMm.area) }
        lastGap = gap
        if (out > 0.0) reasons += "outside %.3fmm".format(out) else if (gap > gapTol) reasons += "coverage gap %.4fmm2".format(gap)
        if (out > 0.0 || gap > gapTol) { captureRejected(regionMm, groups, if (out > 0.0) "outside %.3fmm".format(out) else "coverage gap %.4fmm2".format(gap)); return null }
        dbg { "ACCEPTED" }
        logLengths(regionMm, groups)
        return groups
    }

    /**
     * D10 (2026-11-16): the satin width limit applies to the final top-satin rows, not only to the seed rungs. A row =
     * the distance between two consecutive needle points tagged satin_column_edge (one on each rail) of the top layer,
     * split stitches between them skipped; any other stitch (underlay, travel, connector) breaks the chain. Limit
     * inclusive: a row of exactly [satinMaxMm] is kept, longer rejects the attempt (reason "width"). Compared in px
     * against mmToPixels(satinMaxMm) so the boundary is not moved by a mm round trip. Returns (reject, widest row mm).
     */
    internal fun rowWidthRejects(groups: List<StitchGroup>): Pair<Boolean, Double> {
        var widest = 0.0
        for (g in groups) {
            var edge: Stitch? = null
            for (s in g.stitches) {
                val top = "satin_column" in s.tags && "satin_column_underlay" !in s.tags
                when {
                    top && "satin_column_edge" in s.tags -> { edge?.let { e -> widest = maxOf(widest, hypot(s.x - e.x, s.y - e.y)) }; edge = s }
                    top && s.tags.any { it.endsWith("split_stitch") } -> Unit
                    else -> edge = null
                }
            }
        }
        return (widest > Units.mmToPixels(satinMaxMm)) to Units.pixelsToMm(widest)
    }

    /** Measurement only (D10 check): longest accepted-candidate segment per stitch class, by the routed stitch tags.
     * top = both ends tagged satin_column without satin_column_underlay; underlay = end tagged satin_column_underlay;
     * other = the rest (travel, connectors, jumps). Locks are not in the routed groups. Keyed by pieceKey. */
    private fun logLengths(regionMm: Polygon, groups: List<StitchGroup>) {
        if (!measure) return
        var top = 0.0; var under = 0.0; var other = 0.0
        for (g in groups) g.stitches.zipWithNext { a, b ->
            val d = Units.pixelsToMm(hypot(b.x - a.x, b.y - a.y))
            fun isTop(t: Set<String>) = "satin_column" in t && "satin_column_underlay" !in t
            when { isTop(a.tags) && isTop(b.tags) -> top = maxOf(top, d); "satin_column_underlay" in b.tags -> under = maxOf(under, d); else -> other = maxOf(other, d) }
        }
        Stats.lenLog += "%s\t%.3f\t%.3f\t%.3f".format(pieceKey(regionMm), top, under, other)
    }
    /**
     * Measurement only (SATIN_ALT_CAPTUREREJ=1, user request 2026-11-15): candidates built with stitches and then
     * rejected (outside / coverage gap / band) are kept in [Stats.rejected] with their needle segments in mm from
     * [candidatePattern] (the stitch set [checked]'s gap test uses: locks at thread boundaries, 0.1mm units). No effect
     * on generation.
     */
    fun candidatePattern(groups: List<StitchGroup>): io.github.linker2k.myembro.engine.model.EmbPattern =
        io.github.linker2k.myembro.engine.inkstitch.stitch_plan.GeneratedPatternProcessor.fromGroups(groups, pecJumpTrims = true, lockAtThreadBoundaries = true, omitZeroLengthMotions = true)
    @Volatile var captureRejected: Boolean = System.getenv("SATIN_ALT_CAPTUREREJ") == "1"
    private fun captureRejected(regionMm: Polygon, groups: List<StitchGroup>, reason: String) {
        if (!captureRejected) return
        val lines = needleLinesMm(candidatePattern(groups))
        val c = regionMm.centroid
        // Raw candidate needles (mm, unrounded): the segments outsideLengthMm judges.
        val raw = groups.flatMap { g -> g.stitches.zipWithNext().filter { (a, b) -> !b.jump && (a.x != b.x || a.y != b.y) }.map { (a, b) ->
            factory.createLineString(arrayOf(Coordinate(Units.pixelsToMm(a.x), Units.pixelsToMm(a.y)), Coordinate(Units.pixelsToMm(b.x), Units.pixelsToMm(b.y)))) } }
        Stats.rejected += Stats.Rejected("%.2f,%.2f,%.1f".format(c.x, c.y, regionMm.area), regionMm, reason, lines, raw)
    }
    /** Debug only: last checked gap (mm²). */
    @Volatile var lastGap: Double = 0.0

    /** Length (mm) of needle segments farther than the coverage tolerance outside [regionMm]. */
    fun outsideLengthMm(regionMm: Geometry, groups: List<StitchGroup>): Double {
        val allowed = regionMm.buffer(SatinCoverage.allowedDistanceMm)
        var total = 0.0
        for (g in groups) for ((a, b) in g.stitches.zipWithNext()) {
            if (b.jump) continue
            val seg = factory.createLineString(arrayOf(Coordinate(Units.pixelsToMm(a.x), Units.pixelsToMm(a.y)), Coordinate(Units.pixelsToMm(b.x), Units.pixelsToMm(b.y))))
            if (!allowed.covers(seg)) total += seg.difference(allowed).length
        }
        return total
    }

    /**
     * Prefix [next] with a running travel from [from] when the straight line stays inside [pieceMm],
     * so the processor sees a continuous thread (no jump, trim or lock). Otherwise [next] unchanged.
     */
    fun travel(pieceMm: Geometry, from: Stitch?, next: List<StitchGroup>): List<StitchGroup> = travelOrNull(pieceMm, from, next) ?: next

    /**
     * As [travel], but null when the move would stay a jump. Straight line if it stays inside the piece; otherwise,
     * with [chains], along the centerline graph (font Y: back along one arm to the fork, out along the other), entered
     * and left by straight inside segments. Shortest such path (Dijkstra over chain vertices).
     */
    fun travelOrNull(pieceMm: Geometry, from: Stitch?, next: List<StitchGroup>, chains: List<List<Coordinate>> = emptyList()): List<StitchGroup>? {
        val first = next.firstOrNull { it.stitches.isNotEmpty() } ?: return next
        from ?: return next
        val start = first.stitches.first()
        val a = Coordinate(Units.pixelsToMm(from.x), Units.pixelsToMm(from.y)); val b = Coordinate(Units.pixelsToMm(start.x), Units.pixelsToMm(start.y))
        if (a.distance(b) < 0.1) return next
        val inside = pieceMm.buffer(1e-6)
        fun clear(p: Coordinate, q: Coordinate) = inside.covers(factory.createLineString(arrayOf(p, q)))
        val route = if (clear(a, b)) listOf(a, b) else centerlineRoute(a, b, chains, ::clear) ?: return null
        val path = RunningStitch.runningStitch(route.map { px(it.x, it.y) },
            listOf(Units.mmToPixels(TRAVEL_MM)), Units.mmToPixels(TRAVEL_TOLERANCE_MM))
        val prefix = path.drop(1).dropLast(1).map { Stitch(it.x, it.y, tags = setOf("myembro.travel")) }
        val index = next.indexOf(first)
        return next.mapIndexed { i, g -> if (i == index) g.copy(stitches = prefix + g.stitches) else g }
    }

    private fun centerlineRoute(a: Coordinate, b: Coordinate, chains: List<List<Coordinate>>, clear: (Coordinate, Coordinate) -> Boolean): List<Coordinate>? {
        if (chains.isEmpty()) return null
        val v = chains.flatten()
        val n = v.size
        val adj = Array(n) { mutableListOf<Pair<Int, Double>>() }
        var offset = 0
        for (c in chains) { for (i in 0 until c.size - 1) { val d = c[i].distance(c[i + 1]); adj[offset + i] += (offset + i + 1) to d; adj[offset + i + 1] += (offset + i) to d }; offset += c.size }
        // Chain ends meet at forks/apexes: join ends closer than the node distance.
        val ends = mutableListOf<Int>(); offset = 0
        for (c in chains) { ends += offset; ends += offset + c.size - 1; offset += c.size }
        for (i in ends) for (j in ends) if (i < j && v[i].distance(v[j]) < NODE_MM) { adj[i] += j to v[i].distance(v[j]); adj[j] += i to v[i].distance(v[j]) }
        val dist = DoubleArray(n + 2) { Double.POSITIVE_INFINITY }; val prev = IntArray(n + 2) { -1 }
        val src = n; val dst = n + 1
        val queue = java.util.PriorityQueue<Pair<Int, Double>>(compareBy { it.second })
        dist[src] = 0.0; queue += src to 0.0
        while (queue.isNotEmpty()) {
            val (u, du) = queue.poll(); if (du > dist[u]) continue; if (u == dst) break
            val edges: List<Pair<Int, Double>> = when (u) {
                src -> (0 until n).filter { clear(a, v[it]) }.map { it to a.distance(v[it]) }
                else -> adj[u] + (if (clear(v[u], b)) listOf(dst to v[u].distance(b)) else emptyList())
            }
            for ((w, d) in edges) if (du + d < dist[w]) { dist[w] = du + d; prev[w] = u; queue += w to dist[w] }
        }
        if (dist[dst].isInfinite()) return null
        val out = ArrayList<Coordinate>(); var u = dst
        while (u != -1) { out += when (u) { src -> a; dst -> b; else -> v[u] }; u = prev[u] }
        return out.reversed()
    }

    /** True when the straight move between two stitches (px) stays inside [pieceMm] (or is shorter than 0.1mm). */
    fun insideMove(pieceMm: Geometry, from: Stitch, to: Stitch): Boolean {
        val a = Coordinate(Units.pixelsToMm(from.x), Units.pixelsToMm(from.y)); val b = Coordinate(Units.pixelsToMm(to.x), Units.pixelsToMm(to.y))
        return a.distance(b) < 0.1 || pieceMm.buffer(1e-6).covers(factory.createLineString(arrayOf(a, b)))
    }

    /** Same-colour jumps of a finished pattern as (from, to) in its own 0.1mm coordinates ÷ 10 = mm. A move after a
     * trim or colour change is not counted (new thread); a JUMP run followed by a stitch in the same thread is one jump. */
    fun sameColorJumps(p: io.github.linker2k.myembro.engine.model.EmbPattern): List<Pair<Coordinate, Coordinate>> {
        val out = ArrayList<Pair<Coordinate, Coordinate>>()
        var last: io.github.linker2k.myembro.engine.model.Stitch? = null; var moving = false; var fresh = true
        for (s in p.stitches) when (s.command) {
            io.github.linker2k.myembro.engine.model.Command.STITCH -> {
                if (moving && !fresh && last != null) out += Coordinate(last.x / 10.0, last.y / 10.0) to Coordinate(s.x / 10.0, s.y / 10.0)
                moving = false; fresh = false; last = s
            }
            io.github.linker2k.myembro.engine.model.Command.JUMP -> moving = true
            io.github.linker2k.myembro.engine.model.Command.COLOR_CHANGE -> { fresh = true; moving = false }
            else -> {}
        }
        return out
    }

    /** Shape index whose emitted region is nearest to [c] (mm, render coordinates); -1 if none within 1mm. */
    fun shapeAt(parts: List<Pair<Int, Geometry>>, c: Coordinate): Int {
        val p = factory.createPoint(c)
        return parts.minByOrNull { it.second.distance(p) }?.takeIf { it.second.distance(p) <= 1.0 }?.first ?: -1
    }

    fun partGeometries(r: VectorArt.Result): List<Pair<Int, Geometry>> = r.parts.filter { it.paths.isNotEmpty() }.map {
        it.shape to io.github.linker2k.myembro.engine.geometry.PolygonRegion.fromPaths(it.paths, io.github.linker2k.myembro.engine.geometry.FillRule.EVEN_ODD).geometry
    }.filter { !it.second.isEmpty }

    /** Jumps touching each shape (from or to end), by shape index. */
    fun jumpsPerShape(r: VectorArt.Result, parts: List<Pair<Int, Geometry>>): Map<Int, Int> =
        sameColorJumps(r.pattern).flatMap { (a, b) -> setOf(shapeAt(parts, a), shapeAt(parts, b)) }.groupingBy { it }.eachCount()

    /**
     * User rule (one jump = one hand cut): ON may never add a same-colour jump. Renders OFF, then ON for every shape;
     * any shape touched by more jumps than under OFF goes back to OFF, re-render, up to 4 rounds; if the total still
     * exceeds OFF, the result is OFF. Returns the result and the shapes left ON.
     */
    fun renderGuarded(render: (Set<Int>?, Experiment) -> VectorArt.Result, shapeCount: Int): Pair<VectorArt.Result, Set<Int>> {
        val off = render(null, Experiment.OFF)
        val offParts = partGeometries(off)
        val offTotal = sameColorJumps(off.pattern).size
        val offPer = jumpsPerShape(off, offParts)
        var shapes = (0 until shapeCount).toSet()
        repeat(4) {
            val on = render(shapes, Experiment.ON)
            val onPer = jumpsPerShape(on, offParts)
            val bad = shapes.filter { (onPer[it] ?: 0) > (offPer[it] ?: 0) }.toSet()
            val total = sameColorJumps(on.pattern).size
            if (bad.isEmpty() && total <= offTotal) return on to shapes
            if (bad.isEmpty()) return off to emptySet()
            shapes = shapes - bad
            if (shapes.isEmpty()) return off to emptySet()
        }
        val on = render(shapes, Experiment.ON)
        return if (sameColorJumps(on.pattern).size <= offTotal) on to shapes else off to emptySet()
    }

    /** Stable id of a piece across renders of the same art: centroid and area in render mm. */
    fun pieceKey(pieceMm: Geometry): String = pieceMm.centroid.let { "%.2f,%.2f,%.1f".format(it.x, it.y, pieceMm.area) }

    /** Fill-travel segments (Ink/Stitch "travel" tag) of a group list that are not covered by later same-colour needle
     * segments (SatinCoverage 0.27mm); key = rounded endpoints, value = (segment in mm, thread colour). */
    fun uncoveredFillTravel(groups: List<StitchGroup>): Map<String, Pair<LineString, Int?>> = TravelCover(groups).uncovered(null)

    /**
     * [uncoveredFillTravel] with the segment index built once (D11 speed, 2026-11-26). [uncovered] with a key filter
     * evaluates only the travel segments whose key passes; every evaluated segment gets the same test, in the same
     * order and with the same map writes as the full call, so the returned entries equal the full result's entries
     * for those keys.
     */
    class TravelCover(private val groups: List<StitchGroup>) {
        private data class Seg(val gi: Int, val si: Int, val line: LineString)
        private val tree = org.locationtech.jts.index.strtree.STRtree(); private val travel = ArrayList<Seg>()
        init {
            fun mm(x: Stitch) = Coordinate(Units.pixelsToMm(x.x), Units.pixelsToMm(x.y))
            groups.forEachIndexed { gi, g -> g.stitches.zipWithNext().forEachIndexed { si, (x, y) -> if (!y.jump) {
                val l = factory.createLineString(arrayOf(mm(x), mm(y))); tree.insert(l.envelopeInternal, Seg(gi, si, l)); if ("travel" in y.tags) travel += Seg(gi, si, l) } } }
        }
        private fun key(t: Seg): String { val a = t.line.getCoordinateN(0); val b = t.line.getCoordinateN(1); return "%.1f,%.1f,%.1f,%.1f".format(a.x, a.y, b.x, b.y) }
        /** Travel segments (line, colour) per key, in sewing order. */
        fun segments(): Map<String, List<Pair<LineString, Int?>>> = travel.groupBy(::key).mapValues { (_, v) -> v.map { it.line to groups[it.gi].color?.color } }
        fun uncovered(keys: Set<String>?): Map<String, Pair<LineString, Int?>> {
        val out = LinkedHashMap<String, Pair<LineString, Int?>>()
        for (t in travel) {
            if (keys != null && key(t) !in keys) continue
            val env = org.locationtech.jts.geom.Envelope(t.line.envelopeInternal).apply { expandBy(SatinCoverage.allowedDistanceMm) }
            @Suppress("UNCHECKED_CAST")
            val later = (tree.query(env) as List<Seg>).filter { (it.gi > t.gi || (it.gi == t.gi && it.si > t.si)) && groups[it.gi].color == groups[t.gi].color }.map { it.line }
            val covered = later.isNotEmpty() && factory.createMultiLineString(later.toTypedArray()).buffer(SatinCoverage.allowedDistanceMm).covers(t.line)
            if (!covered) {
                val a = t.line.getCoordinateN(0); val b = t.line.getCoordinateN(1)
                out["%.1f,%.1f,%.1f,%.1f".format(a.x, a.y, b.x, b.y)] = t.line to groups[t.gi].color?.color
            }
        }
        return out
        }
    }

    /**
     * SIMPLE with design-level guards (manager decision 2026-11-13): (a) a mirror pair (centroids mirrored about x = 0
     * within 0.5mm, areas within 5%, the harness's pair rule) is satin only if both members are; otherwise both stay on
     * main's path. (b) a satin piece next to (≤ 0.27mm + 0.2mm thread half-width) same-colour fill travel that becomes
     * uncovered compared with OFF stays on main's path. SIMPLE v3 (user decision 2026-11-14): (c) uncovered share >
     * [maxUncovered] (D4, [sourceCoverage] on the finished stitches; the caller renders with captureRegions = true); (d) [mixedSpaces]. Re-render until no new piece is denied (≤ 4 rounds).
     */
    /**
     * SIMPLE v4 (user decisions 2026-11-14: the experiment judges every piece itself; "replace the app's satin with the
     * variable width"): with SATIN_ALT_JUDGEALL=1 every fill region (main's RegionSatin candidates and main's tatami
     * regions) tries the SIMPLE variable-width satin and is satin only if SIMPLE accepts it (one stroke + band test, then
     * the renderSimple rules: source coverage, mixed space, guards); otherwise tatami. RegionSatin is not used on ON.
     * Stroke/lettering satin is out of scope. Main (OFF) is unchanged; default switch and merge wait for the user.
     * Measured basis: main's own satin over the source piece, tiger 8/8 and F-sheet 5/5 pieces > 1% uncovered
     * (max 37.9% / 31.2%; ~/myembro-private/reports/satin-cov-allsatin-*.json).
     */
    @Volatile var judgeAll: Boolean = flag("SATIN_ALT_JUDGEALL", true)

    /**
     * Satin candidate of one fill piece on the ON path. v4 ([judgeAll]): SIMPLE result or nothing (empty = the caller
     * falls through to tatami); a denied piece gets nothing. Before v4: SIMPLE result unless denied, else main's RegionSatin.
     */
    fun satinCandidate(denied: Boolean, simple: () -> List<StitchGroup>?, main: () -> List<StitchGroup>): List<StitchGroup> =
        if (judgeAll && simpleMode) (if (denied) null else simple()).orEmpty()
        else (if (denied) null else simple()) ?: main()

    /** Thread half-width for [coverage]: a 0.4mm thread line (the Stage 8 measurement unit). */
    const val THREAD_HALF_MM = 0.2
    /**
     * SIMPLE v3 (user decision 2026-11-14): a SIMPLE satin piece whose uncovered share is above this goes back to main's
     * path. Basis: user decision; Stage 8 measured 0 of 754 new satin pieces above it (largest 0.77%), so no change on
     * the 126 designs. Measurement override SATIN_ALT_MAXUNCOVERED (fraction).
     */
    @Volatile var maxUncovered: Double = System.getenv("SATIN_ALT_MAXUNCOVERED")?.toDoubleOrNull() ?: 0.01
    /** Rule (c): exclusive — exactly [maxUncovered] uncovered stays satin. */
    fun uncoveredTooHigh(coverage: Double): Boolean = 1 - coverage > maxUncovered + 1e-12
    /** SIMPLE v3 switch for the mixed-space rule (default on in SIMPLE); SATIN_ALT_NOMIXED=1 turns it off for measurement. */
    @Volatile var mixedRule: Boolean = System.getenv("SATIN_ALT_NOMIXED") != "1"

    /** Needle segments (mm) of a finished pattern: STITCH after STITCH/JUMP, zero-length dropped (0.1mm units / 10). */
    fun needleLinesMm(p: io.github.linker2k.myembro.engine.model.EmbPattern?): List<LineString> {
        if (p == null) return emptyList()
        val lines = ArrayList<LineString>(); var prev: Coordinate? = null
        for (s in p.stitches) {
            val c = Coordinate(s.x / 10.0, s.y / 10.0)
            when (s.command) {
                io.github.linker2k.myembro.engine.model.Command.STITCH -> { prev?.let { if (!it.equals2D(c)) lines += factory.createLineString(arrayOf(it, c)) }; prev = c }
                io.github.linker2k.myembro.engine.model.Command.JUMP -> prev = c
                else -> prev = null
            }
        }
        return lines
    }

    /** D4 coverage: share of the source piece [regionMm] inside the thread area ([THREAD_HALF_MM]) of [lines] (mm). */
    fun sourceCoverage(regionMm: Geometry, lines: List<LineString>): Double {
        if (regionMm.area <= 0) return 1.0
        if (lines.isEmpty()) return 0.0
        val memo = covMemo
        val key = memo?.let { CovKey.of(regionMm, lines) }
        if (key != null) memo[key]?.let { return it }
        val thread = UnaryUnionOpHelper.union(lines.chunked(2000).map { factory.createMultiLineString(it.toTypedArray()).buffer(THREAD_HALF_MM) })
        val v = org.locationtech.jts.operation.overlayng.OverlayNGRobust.overlay(regionMm, thread, org.locationtech.jts.operation.overlayng.OverlayNG.INTERSECTION).area / regionMm.area
        if (key != null) memo[key] = v
        return v
    }

    /**
     * D11 speed (2026-11-26): [sourceCoverage] results inside one [renderSimple] (its renders repeat the same pieces with
     * the same candidates across rounds). Key = the exact inputs: piece WKB (x, y doubles) and every line's coordinates
     * in order, so a hit returns the value the same computation gave.
     */
    @Volatile private var covMemo: HashMap<CovKey, Double>? = null
    private class CovKey(val region: ByteArray, val lines: DoubleArray) {
        private val hash = 31 * region.contentHashCode() + lines.contentHashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is CovKey && other.hash == hash && other.region.contentEquals(region) && other.lines.contentEquals(lines)
        companion object {
            fun of(regionMm: Geometry, lines: List<LineString>): CovKey {
                val n = lines.sumOf { 1 + 2 * it.numPoints }; val a = DoubleArray(n); var i = 0
                for (l in lines) { a[i++] = l.numPoints.toDouble(); for (c in l.coordinates) { a[i++] = c.x; a[i++] = c.y } }
                return CovKey(org.locationtech.jts.io.WKBWriter(2).write(regionMm), a)
            }
        }
    }

    /** Pre-lock estimate (measurement only, Stats.pieceCoverage): share of [regionMm] covered by the thread area (needle segments buffered by [THREAD_HALF_MM]) of [groups] (px). */
    fun coverage(regionMm: Geometry, groups: List<StitchGroup>): Double {
        if (regionMm.area <= 0) return 1.0
        val lines = groups.flatMap { g -> g.stitches.zipWithNext().filter { (a, b) -> !b.jump && (a.x != b.x || a.y != b.y) }
            .map { (a, b) -> factory.createLineString(arrayOf(Coordinate(Units.pixelsToMm(a.x), Units.pixelsToMm(a.y)), Coordinate(Units.pixelsToMm(b.x), Units.pixelsToMm(b.y)))) } }
        if (lines.isEmpty()) return 0.0
        val thread = UnaryUnionOpHelper.union(lines.chunked(2000).map { factory.createMultiLineString(it.toTypedArray()).buffer(THREAD_HALF_MM) })
        return org.locationtech.jts.operation.overlayng.OverlayNGRobust.overlay(regionMm, thread, org.locationtech.jts.operation.overlayng.OverlayNG.INTERSECTION).area / regionMm.area
    }

    /** One sewn piece for [mixedSpaces]: outline (mm), thread colour, method, and whether SIMPLE made it satin. */
    data class SpacePiece(val geometry: Geometry, val color: Int, val method: StitchTypeRule.Type, val newSatin: Boolean)

    /**
     * SIMPLE v3 mixed-space rule (user decision 2026-11-14): pieces of one colour within [SatinCoverage.allowedDistanceMm]
     * form a connected space (the Stage 8 definition); in a space that holds any TATAMI piece every new satin piece goes
     * back to main's path. Main's own satin is never touched. Returns the indices of the new satin pieces to revert.
     */
    fun mixedSpaces(pieces: List<SpacePiece>): Set<Int> = connectedSpaces(pieces)
        .filter { idx -> idx.any { pieces[it].method == StitchTypeRule.Type.TATAMI } }
        .flatMap { idx -> idx.filter { pieces[it].newSatin && pieces[it].method == StitchTypeRule.Type.SATIN } }.toSet()

    /** Connected same-colour spaces (pieces within [SatinCoverage.allowedDistanceMm]) as index lists. */
    fun connectedSpaces(pieces: List<SpacePiece>): List<List<Int>> {
        val parent = IntArray(pieces.size) { it }
        fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        val tree = org.locationtech.jts.index.strtree.STRtree()
        pieces.forEachIndexed { i, p -> tree.insert(Envelope(p.geometry.envelopeInternal).apply { expandBy(SatinCoverage.allowedDistanceMm) }, i) }
        pieces.forEachIndexed { i, p ->
            @Suppress("UNCHECKED_CAST") val near = tree.query(p.geometry.envelopeInternal) as List<Int>
            for (j in near) if (j > i && pieces[j].color == p.color && p.geometry.distance(pieces[j].geometry) <= SatinCoverage.allowedDistanceMm) parent[find(i)] = find(j)
        }
        return pieces.indices.groupBy(::find).values.toList()
    }

    fun renderSimple(render: (Experiment, Set<String>) -> VectorArt.Result): VectorArt.Result {
        val memo = HashMap<CovKey, Double>(); covMemo = memo
        try { return renderSimpleInner(render) } finally { covMemo = null }
    }

    private fun renderSimpleInner(render: (Experiment, Set<String>) -> VectorArt.Result): VectorArt.Result {
        val off = render(Experiment.OFF, emptySet())
        // (b) on OFF is evaluated lazily, only for keys rule (b) asks about (D11 speed; same per-key result).
        val offCover = TravelCover(lastGroups); val offKnown = HashMap<String, Boolean>()
        fun offUncovered(k: String): Boolean = offKnown[k] ?: false
        fun offAsk(keys: Set<String>) { val todo = keys.filter { it !in offKnown }.toSet(); if (todo.isEmpty()) return
            val hit = offCover.uncovered(todo).keys; for (k in todo) offKnown[k] = k in hit }
        Stats.ruleCoverage.clear()
        fun geom(part: VectorArt.Part) = io.github.linker2k.myembro.engine.geometry.PolygonRegion.fromPaths(part.paths, io.github.linker2k.myembro.engine.geometry.FillRule.EVEN_ODD).geometry
        val offTatami = off.parts.filter { it.method == StitchTypeRule.Type.TATAMI && it.paths.isNotEmpty() }.map(::geom).filter { !it.isEmpty && it.area > 0 }
        val deny = HashSet<String>()
        var on = render(Experiment.ON, deny)
        repeat(4) {
            val accepted = Stats.pieceLog.map { it.split("\t") }.filter { it[3] == "accepted" }
                .map { Triple(it[0].toDouble(), it[1].toDouble(), it[2].toDouble()) }
            val satinParts = on.parts.filter { it.method == StitchTypeRule.Type.SATIN && it.paths.isNotEmpty() }
                .map { it to io.github.linker2k.myembro.engine.geometry.PolygonRegion.fromPaths(it.paths, io.github.linker2k.myembro.engine.geometry.FillRule.EVEN_ODD).geometry }
                .filter { !it.second.isEmpty }
            val allParts = on.parts.filter { it.paths.isNotEmpty() }
                .map { io.github.linker2k.myembro.engine.geometry.PolygonRegion.fromPaths(it.paths, io.github.linker2k.myembro.engine.geometry.FillRule.EVEN_ODD).geometry }
                .filter { !it.isEmpty && it.area > 0 }.map { it.centroid.coordinate to it.area }
            val newDeny = HashSet<String>()
            for ((x, y, area) in accepted) {
                val key = "%.2f,%.2f,%.1f".format(x, y, area)
                // (a) mirror twin present but not our satin
                val twin = allParts.filter { (c, a) -> hypot(c.x + x, c.y - y) < 0.5 && abs(a - area) < 0.05 * area }.minByOrNull { (c, _) -> hypot(c.x + x, c.y - y) }
                if (twin != null && accepted.none { (x2, y2, a2) -> hypot(x2 - twin.first.x, y2 - twin.first.y) < 0.6 && abs(a2 - twin.second) < 0.05 * twin.second }) { newDeny += key; Stats.v3Log += "mirror\t$key" }
            }
            // (b) newly uncovered fill travel next to a satin part of the same colour
            // Only keys with a travel segment that passes the rule's own satin-part test below can change the result.
            val dist = SatinCoverage.allowedDistanceMm + 0.2
            val partTree = org.locationtech.jts.index.strtree.STRtree()
            satinParts.forEach { pg -> partTree.insert(Envelope(pg.second.envelopeInternal).apply { expandBy(dist) }, pg) }
            val nowCover = TravelCover(lastGroups)
            val relevant = nowCover.segments().filter { (_, segs) -> segs.any { (seg, color) ->
                @Suppress("UNCHECKED_CAST") (partTree.query(seg.envelopeInternal) as List<Pair<VectorArt.Part, Geometry>>)
                    .any { (part, g) -> part.thread.color == color && g.distance(seg) <= dist } } }.keys
            val nowUncovered = nowCover.uncovered(relevant)
            offAsk(nowUncovered.keys)
            for ((k, v) in nowUncovered) if (!offUncovered(k)) {
                val (seg, color) = v
                for ((part, g) in satinParts) if (part.thread.color == color && g.distance(seg) <= SatinCoverage.allowedDistanceMm + 0.2) {
                    val c = g.centroid
                    // Log only (user question 2026-11-15): exposed travel segment length, its distance to the piece, its ends (mm).
                    accepted.filter { (x, y, _) -> hypot(x - c.x, y - c.y) < 0.6 }.forEach { (x, y, a) -> val key = "%.2f,%.2f,%.1f".format(x, y, a); newDeny += key
                        Stats.v3Log += "travel\t$key\t%.3f\t%.3f\t%s".format(seg.length, g.distance(seg), k) }
                }
            }
            // (c) SIMPLE v3: uncovered share above [maxUncovered]
            // D4 definition (decisions.md): denominator = the source piece (the satin part's outline = main's emit region
            // in SIMPLE), numerator = that piece ∩ thread area of the part's finished stitches (regionPatterns: locks and
            // 0.1mm PES units included), the same function the measurement harness uses.
            require(on.regionPatterns.isNotEmpty() || satinParts.isEmpty()) { "renderSimple needs render(..., captureRegions = true)" }
            for ((part, g) in satinParts) {
                val c = g.centroid
                val hit = accepted.filter { (x, y, a) -> hypot(x - c.x, y - c.y) < 0.6 && abs(a - g.area) < 0.05 * g.area }
                if (hit.isEmpty()) continue
                val cov = sourceCoverage(g, needleLinesMm(on.regionPatterns[part.regionId]))
                for ((x, y, a) in hit) { val key = "%.2f,%.2f,%.1f".format(x, y, a); Stats.ruleCoverage[key] = cov
                    if (uncoveredTooHigh(cov)) { newDeny += key; Stats.v3Log += "coverage\t$key\t%.5f".format(cov) } }
            }
            // (d) SIMPLE v3: new satin in a connected same-colour space that holds tatami
            if (mixedRule) {
                val pieces = on.parts.filter { it.paths.isNotEmpty() && it.method != StitchTypeRule.Type.RUNNING }
                    .map { it to geom(it) }.filter { !it.second.isEmpty && it.second.area > 0 }
                    .map { (part, g) -> SpacePiece(g, part.thread.color, part.method, part.method == StitchTypeRule.Type.SATIN &&
                        // v4: every satin piece SIMPLE sewed (main-origin too); before v4: only pieces main sewed as tatami.
                        (if (judgeAll) accepted.any { (x, y, a) -> hypot(x - g.centroid.x, y - g.centroid.y) < 0.6 && abs(a - g.area) < 0.05 * g.area }
                         else offTatami.any { o -> o.centroid.distance(g.centroid) < 0.3 && abs(o.area - g.area) < 0.05 * g.area })) }
                for (i in mixedSpaces(pieces)) {
                    val c = pieces[i].geometry.centroid; val a = pieces[i].geometry.area
                    accepted.filter { (x, y, a2) -> hypot(x - c.x, y - c.y) < 0.6 && abs(a2 - a) < 0.05 * a }
                        .forEach { (x, y, a2) -> val key = "%.2f,%.2f,%.1f".format(x, y, a2); if (newDeny.add(key)) Stats.v3Log += "mixed\t$key\t%06x".format(pieces[i].color and 0xFFFFFF) }
                }
            }
            if (!deny.addAll(newDeny)) return on
            Stats.reset()
            on = render(Experiment.ON, deny)
        }
        return on
    }

    private var lastSections: List<StrokeToSatin.Section> = emptyList()

    /**
     * Measurement only (exp/satin-alt "patchwork" metrics; never read by generation). Reset before a render.
     * [angles]: per accepted piece, for each pair of its satin sections, the angle (0–90°) between their closest
     * stitch rows when those rows' midpoints are within [ADJACENT_MM]. [mixedPieces]: pieces sewn as tatami + satin.
     */
    object Stats {
        const val ADJACENT_MM = 1.0 // measurement-only adjacency; unverified (미확인)
        val angles = java.util.Collections.synchronizedList(mutableListOf<Double>())
        @Volatile var mixedPieces = 0
        /** Pieces left tatami because a variant needed a jump (old rule), pieces kept satin with a jump (new rule),
         * split pieces undone by the old split rule (move leaves the piece or several tatami remainders), split pieces kept with jumps. */
        @Volatile var jumpRuleTatami = 0
        @Volatile var jumpKeptPieces = 0
        @Volatile var splitUndone = 0
        @Volatile var splitWithJumps = 0
        @Volatile var columnsAccepted = 0
        /** Per piece in satin(): centroid x, y, area and the reasons of every failed attempt (measurement only). */
        val pieceLog = java.util.Collections.synchronizedList(mutableListOf<String>())
        /** SIMPLE one-stroke test per piece: centroid x, y, area, reason. */
        val simpleLog = java.util.Collections.synchronizedList(mutableListOf<String>())
        /** Per-column log lines (piece area, column, stripe, reason, value, limit); measurement only. */
        val colLog = java.util.Collections.synchronizedList(mutableListOf<String>())
        @Volatile var columnsRejected = 0
        /** Per accepted (or band-rejected) piece: centroid mm, area mm², worst section band summary, rejected flag. */
        data class Band(val x: Double, val y: Double, val area: Double, val normalP90: Double, val ratioP90: Double, val turnP90: Double, val rejected: Boolean, val source: String = "on", val jointMax: Double = 0.0, val joints: Int = 0, val turnWin5Max: Double = 0.0,
            val widthMax: Double = 0.0, val widthP90: Double = 0.0, val curveRatioP10: Double = Double.POSITIVE_INFINITY)
        /** SATIN_ALT_BANDLOG=1: also record main's RegionSatin (constant width) attempts, source "off"; measurement only. */
        val logOff: Boolean = System.getenv("SATIN_ALT_BANDLOG") == "1"
        val bands = java.util.Collections.synchronizedList(mutableListOf<Band>())
        /** SIMPLE: covered share per accepted piece (key "x,y,area" as [pieceKey]); measurement + rule (c). */
        val pieceCoverage = java.util.concurrent.ConcurrentHashMap<String, Double>()
        /** Rule (c) value per piece key (D4 definition, finished stitches); kept across rounds, cleared by renderSimple. */
        val ruleCoverage = java.util.concurrent.ConcurrentHashMap<String, Double>()
        /** [forkAllow] pieces built with the fork-split path: band pass, joints, sections, centerline lines, band values. */
        val forkProbe = java.util.concurrent.ConcurrentHashMap<String, String>()
        /** [captureRejected] candidates and every satin() attempt ("status\treasons" per piece key); not cleared by [reset]. */
        data class Rejected(val key: String, val region: Polygon, val reason: String, val lines: List<LineString>, val raw: List<LineString> = emptyList())
        val rejected = java.util.Collections.synchronizedList(mutableListOf<Rejected>())
        val attempts = java.util.concurrent.ConcurrentHashMap<String, String>()
        /** SIMPLE v3 denials: rule, piece key, value. Not cleared by [reset] (renderSimple resets between rounds). */
        val v3Log = java.util.Collections.synchronizedList(mutableListOf<String>())
        /** logLengths: "key\ttop\tunderlay\tother" mm, accepted candidates (later rounds/denials may drop some). */
        val lenLog = java.util.Collections.synchronizedList(mutableListOf<String>())
        fun reset() { forkProbe.clear(); pieceCoverage.clear(); angles.clear(); bands.clear(); simpleLog.clear(); pieceLog.clear(); mixedPieces = 0; jumpRuleTatami = 0; jumpKeptPieces = 0; splitUndone = 0; splitWithJumps = 0 }
        fun record(sections: List<StrokeToSatin.Section>) {
            if (sections.size < 2) return
            val rows = sections.map { s ->
                io.github.linker2k.myembro.engine.inkstitch.elements.SatinColumn.routingPairs(s.left, s.right, SatinParameters(),
                    s.rungs.map { io.github.linker2k.myembro.engine.inkstitch.elements.SatinColumn.Rung(it.first, it.second) })
            }
            val limit = Units.mmToPixels(ADJACENT_MM)
            for (i in rows.indices) for (j in i + 1 until rows.size) {
                var best = Double.POSITIVE_INFINITY; var angle = 0.0
                for ((a1, b1) in rows[i]) for ((a2, b2) in rows[j]) {
                    val d = hypot((a1.x + b1.x - a2.x - b2.x) / 2, (a1.y + b1.y - a2.y - b2.y) / 2)
                    if (d < best) {
                        best = d
                        val t1 = Math.atan2(b1.y - a1.y, b1.x - a1.x); val t2 = Math.atan2(b2.y - a2.y, b2.x - a2.x)
                        var diff = Math.toDegrees(Math.abs(t1 - t2)) % 180.0
                        if (diff > 90) diff = 180 - diff
                        angle = diff
                    }
                }
                if (best <= limit) angles += angle
            }
        }
    }

    private object UnaryUnionOpHelper { fun union(g: List<Geometry>): Geometry = org.locationtech.jts.operation.union.UnaryUnionOp.union(g) ?: factory.createPolygon() }

    private fun fmt(value: Double) = String.format(Locale.ROOT, "%.6g", value)
}
