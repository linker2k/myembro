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
 * 4. Same-colour moves between the tatami and the satins are sewn as a straight running travel when the
 *    straight line stays inside the piece (no jump, no trim, no lock), else left to the normal jump.
 */
object NarrowSatin {
    enum class Experiment { OFF, ON }

    /** Opening radius = half the shared satin maximum (6.0mm = corpus satin crossing p95). */
    const val OPEN_RADIUS_MM = StitchTypeRule.SATIN_MAX_MM / 2
    /** Rung pitch along the centerline. Unverified (미확인): new value, to be swept. */
    const val RUNG_PITCH_MM = 0.8
    /** Ink/Stitch running_stitch_length default (2.5mm) and tolerance default (0.2mm) for travel. */
    private const val TRAVEL_MM = 2.5
    private const val TRAVEL_TOLERANCE_MM = 0.2
    private const val PIXEL_MM = RegionSatin.PIXEL_MM
    private const val PAD = 8

    data class Satin(val regionMm: Geometry, val groups: List<StitchGroup>)
    data class Split(val wideMm: Geometry, val satins: List<Satin>, val rejected: Int)

    private val factory = GeometryFactory()

    /** Any geometry failure (JTS robustness) means no split: the piece stays as main sews it. */
    fun split(pieceMm: Polygon, thread: EmbThread): Split? = runCatching { splitOrThrow(pieceMm, thread) }
        .onFailure { if (it is InterruptedException || it is java.util.concurrent.CancellationException) throw it }.getOrNull()

    private fun splitOrThrow(pieceMm: Polygon, thread: EmbThread): Split? {
        val opened = pieceMm.buffer(-OPEN_RADIUS_MM).buffer(OPEN_RADIUS_MM).intersection(pieceMm)
        val narrow = pieceMm.difference(opened)
        val candidates = (0 until narrow.numGeometries).map(narrow::getGeometryN).filterIsInstance<Polygon>()
            .filter { it.area > 0 && StitchTypeRule.classify(it, 1.0) == StitchTypeRule.Type.SATIN }
        dbg { "piece area=%.1f narrow=%d candidates=%d types=%s".format(pieceMm.area, narrow.numGeometries, candidates.size,
            (0 until narrow.numGeometries).map(narrow::getGeometryN).filterIsInstance<Polygon>().filter { it.area > 1 }.map { StitchTypeRule.widths(it, 1.0).let { w -> "%.1f/%.1f/%.1f".format(w.maxMm, w.medianMm, w.centerlineMm) } }) }
        if (candidates.isEmpty()) return null
        var rejected = 0
        val satins = candidates.mapNotNull { c -> satin(c, thread)?.let { Satin(c, it) } ?: run { rejected++; null } }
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
    fun rungs(regionMm: Polygon, lines: List<List<Coordinate>>): List<LineString> {
        val kept = ArrayList<LineString>()
        val reach = 2 * StitchTypeRule.SATIN_MAX_MM
        for (line in lines) {
            val path = factory.createLineString(line.toTypedArray())
            val index = org.locationtech.jts.linearref.LengthIndexedLine(path)
            var s = RUNG_PITCH_MM / 2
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
                if (piece.length > StitchTypeRule.SATIN_MAX_MM || piece.length < 0.05) continue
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
    private inline fun dbg(m: () -> String) { if (debug) println("NS " + m()) }
    /** A whole piece (mm) as variable-width satin; null when it cannot be built inside the piece. */
    fun whole(pieceMm: Geometry, thread: EmbThread): List<StitchGroup>? = runCatching { (pieceMm as? Polygon)?.let { satin(it, thread) } }
        .onFailure { if (it is InterruptedException || it is java.util.concurrent.CancellationException) throw it }.getOrNull()

    /** Stage 2 switch inside the experiment: fork pieces split into columns like font Y/V glyphs. */
    @Volatile var forkSplit: Boolean = true

    /**
     * Overlap of an ending column into its neighbour at a fork, mm. Ink/Stitch fonts (embroidery-fonts c7e3a05),
     * simple Y glyphs (2–3 columns) whose columns overlap: median END length 0.54mm
     * (docs/experiments/satin-alt/font-branches.tsv; FontBranchMeasure).
     */
    const val FORK_OVERLAP_MM = 0.54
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
        val owned = cells.map { org.locationtech.jts.operation.union.UnaryUnionOp.union(it).intersection(regionMm) }
        return owned.map { it.buffer(FORK_OVERLAP_MM).intersection(regionMm) }
    }

    private fun forked(regionMm: Polygon, lines: List<List<Coordinate>>, thread: EmbThread): List<StitchGroup>? {
        val chains = chains(lines)
        val cols = columns(regionMm, chains)
        val sections = ArrayList<StrokeToSatin.Section>()
        for ((k, col) in cols.withIndex()) {
            val poly = (0 until col.numGeometries).map(col::getGeometryN).filterIsInstance<Polygon>().maxByOrNull { it.area } ?: return null
            val rungs = rungs(poly, listOf(chains[k])).ifEmpty { dbg { "fork col $k no rungs" }; return null }
            val made = runCatching { FillToSatin.convert(toPx(poly) as Polygon, rungs.map { r -> r.coordinates.map { px(it.x, it.y) } }) }
                .onFailure { dbg { "fork col $k f2s fail $it" } }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
            sections += made.map { s -> StrokeToSatin.Section(s.left, s.right, s.rungs.map { it.first() to it.last() }) }
        }
        val median = StitchTypeRule.medianWidth(regionMm)
        val routed = runCatching { AutoSatin.route(sections, thread, SatinUnderlayPolicy.withDefault(SatinParameters(), median)) }.getOrNull() ?: return null
        dbg { "fork chains=${chains.size} sections=${sections.size} jumpEdges=${routed.jumpEdges} discarded=${routed.discardedSatins}" }
        if (routed.discardedSatins != 0 || routed.groups.isEmpty()) return null
        // Priority 1 (user): no extra same-colour jump. Tatami travels inside its piece, so satin must too: each
        // move between routed groups becomes a straight running travel inside the piece, else the piece stays tatami.
        val joined = ArrayList<StitchGroup>()
        for (g in routed.groups) {
            if (g.stitches.any { it.jump }) { dbg { "fork jump inside group" }; return null }
            val from = joined.lastOrNull()?.stitches?.lastOrNull()
            joined += (if (from == null) listOf(g) else travelOrNull(regionMm, from, listOf(g)) ?: run { dbg { "fork travel leaves piece" }; return null })
        }
        return joined
    }

    private fun satin(regionMm: Polygon, thread: EmbThread): List<StitchGroup>? {
        val lines = centerlines(regionMm).ifEmpty { dbg { "no centerline" }; return null }
        if (forkSplit && lines.size >= 2) return forked(regionMm, lines, thread)?.let { checked(regionMm, it) }
        val rungs = rungs(regionMm, lines).ifEmpty { dbg { "no rungs" }; return null }
        dbg { "lines=${lines.size} rungs=${rungs.size}" }
        val shapePx = toPx(regionMm) as Polygon
        val sections = runCatching {
            FillToSatin.convert(shapePx, rungs.map { r -> r.coordinates.map { px(it.x, it.y) } })
        }.onFailure { dbg { "f2s fail $it" } }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        val asStroke = sections.map { s -> StrokeToSatin.Section(s.left, s.right, s.rungs.map { it.first() to it.last() }) }
        val median = StitchTypeRule.medianWidth(regionMm)
        val routed = runCatching { AutoSatin.route(asStroke, thread, SatinUnderlayPolicy.withDefault(SatinParameters(), median)) }.getOrNull()
            ?: return null
        if (routed.discardedSatins != 0 || routed.jumpEdges != 0 || routed.groups.isEmpty()) { dbg { "route discarded ${routed.discardedSatins} jumps ${routed.jumpEdges}" }; return null }
        return checked(regionMm, routed.groups)
    }

    /** Zero needle length outside the piece and main's satin rule (StitchTypeRule.generateRegion): no uncovered area. */
    private fun checked(regionMm: Polygon, groups: List<StitchGroup>): List<StitchGroup>? {
        val out = outsideLengthMm(regionMm, groups)
        val gap = if (out > 0.0) Double.NaN else SatinCoverage.uncoveredAreaMm2(regionMm, groups)
        dbg { "outside=%.2fmm uncovered=%.3fmm2 area=%.1f".format(out, gap, regionMm.area) }
        lastGap = gap
        if (out > 0.0 || gap > 0.0) return null
        return groups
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

    /** As [travel], but null when the move would stay a jump (straight line leaves the piece). */
    fun travelOrNull(pieceMm: Geometry, from: Stitch?, next: List<StitchGroup>): List<StitchGroup>? {
        val first = next.firstOrNull { it.stitches.isNotEmpty() } ?: return next
        from ?: return next
        val start = first.stitches.first()
        val line = factory.createLineString(arrayOf(Coordinate(Units.pixelsToMm(from.x), Units.pixelsToMm(from.y)),
            Coordinate(Units.pixelsToMm(start.x), Units.pixelsToMm(start.y))))
        if (line.length < 0.1) return next
        if (!pieceMm.buffer(1e-6).covers(line)) return null
        val path = RunningStitch.runningStitch(listOf(Point(from.x, from.y), Point(start.x, start.y)),
            listOf(Units.mmToPixels(TRAVEL_MM)), Units.mmToPixels(TRAVEL_TOLERANCE_MM))
        val prefix = path.drop(1).dropLast(1).map { Stitch(it.x, it.y) }
        val index = next.indexOf(first)
        return next.mapIndexed { i, g -> if (i == index) g.copy(stitches = prefix + g.stitches) else g }
    }

    private fun fmt(value: Double) = String.format(Locale.ROOT, "%.6g", value)
}
