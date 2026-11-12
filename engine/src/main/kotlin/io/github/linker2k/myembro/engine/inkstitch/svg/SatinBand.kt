// SPDX-License-Identifier: GPL-3.0-or-later
// exp/satin-alt: is a satin a band? Same measure for Ink/Stitch font columns (basis) and our generated sections.
package io.github.linker2k.myembro.engine.inkstitch.svg

import io.github.linker2k.myembro.engine.inkstitch.elements.SatinColumn
import io.github.linker2k.myembro.engine.inkstitch.elements.SatinParameters
import io.github.linker2k.myembro.engine.inkstitch.utils.Point
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.LineString
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Per satin column (rails in px, as SatinColumn reads them), over the stitch rows SatinColumn itself places
 * (`routingPairs`, upstream rail pairing at zigzag spacing):
 * - normalDeg: angle between a row and the rail's normal at its two ends (mean), 0 = perpendicular row;
 * - ratio: row length ÷ column width at the row's middle (2 × distance to the nearer rail), 1 = straight across;
 * - turnDegPerMm: row direction change between neighbouring rows ÷ distance between their middles (fan = large).
 * Column summary = p90 of each. A band has small values everywhere; a fan/radial fill has large ones.
 */
object SatinBand {
    data class Summary(val rows: Int, val normalP90: Double, val ratioP90: Double, val turnP90: Double,
        /** p90 of |Δ row length| ÷ distance between neighbouring rows' middles (width change rate, mm/mm). */ val widthRateP90: Double = 0.0,
        /** Row length at the column's two ends (first and last row), mm. */ val endWidths: Pair<Double, Double> = 0.0 to 0.0,
        /** Max over the column of the mean turn (°/mm) across 5 consecutive rows (~2mm at 0.4mm spacing): a local fan. */ val turnWin5Max: Double = 0.0,
        /** Row length max and p90 (mm); centerline curvature radius ÷ local width, p10 over the column (low = tight bend). */
        val widthMax: Double = 0.0, val widthP90: Double = 0.0, val curveRatioP10: Double = Double.POSITIVE_INFINITY)
    private val f = GeometryFactory()

    private fun line(p: List<Point>): LineString = f.createLineString(p.map { Coordinate(Units.pixelsToMm(it.x), Units.pixelsToMm(it.y)) }.toTypedArray())
    private fun undirected(a: Double, b: Double): Double { var d = Math.toDegrees(abs(a - b)) % 180.0; if (d > 90) d = 180 - d; return d }
    private fun tangentAt(l: LineString, c: Coordinate): Double {
        val idx = org.locationtech.jts.linearref.LengthIndexedLine(l)
        val t = idx.project(c)
        val a = idx.extractPoint((t - 0.1).coerceAtLeast(0.0)); val b = idx.extractPoint((t + 0.1).coerceAtMost(l.length))
        return atan2(b.y - a.y, b.x - a.x)
    }
    private fun p90(v: List<Double>) = if (v.isEmpty()) 0.0 else v.sorted()[((v.size - 1) * 0.9).toInt()]

    fun summary(left: List<Point>, right: List<Point>, rungs: List<SatinColumn.Rung> = emptyList()): Summary? {
        if (left.size < 2 || right.size < 2) return null
        val pairs = runCatching { SatinColumn.routingPairs(left, right, SatinParameters(), rungs) }.getOrNull() ?: return null
        if (pairs.size < 3) return null
        val l = line(left); val r = line(right)
        val normals = ArrayList<Double>(); val ratios = ArrayList<Double>(); val turns = ArrayList<Double>()
        var prevDir: Double? = null; var prevMid: Coordinate? = null; var prevLen: Double? = null
        val rates = ArrayList<Double>(); val lens = ArrayList<Double>(); val angSteps = ArrayList<Double>(); val distSteps = ArrayList<Double>()
        for ((a, b) in pairs) {
            val ca = Coordinate(Units.pixelsToMm(a.x), Units.pixelsToMm(a.y)); val cb = Coordinate(Units.pixelsToMm(b.x), Units.pixelsToMm(b.y))
            val len = ca.distance(cb); if (len < 0.05) continue
            val dir = atan2(cb.y - ca.y, cb.x - ca.x)
            normals += (undirected(dir, tangentAt(l, ca) + Math.PI / 2) + undirected(dir, tangentAt(r, cb) + Math.PI / 2)) / 2
            val mid = Coordinate((ca.x + cb.x) / 2, (ca.y + cb.y) / 2); val pm = f.createPoint(mid)
            val width = 2 * minOf(l.distance(pm), r.distance(pm))
            if (width > 0.05) ratios += len / width
            if (prevDir != null && prevMid != null) { val d = prevMid.distance(mid); if (d > 0.05) { turns += undirected(dir, prevDir) / d; rates += abs(len - prevLen!!) / d; angSteps += undirected(dir, prevDir); distSteps += d } }
            prevDir = dir; prevMid = mid; prevLen = len; lens += len
        }
        if (normals.isEmpty()) return null
        // Curvature radius of the row-middle line through points ~5 rows apart (circumradius), ÷ row length there.
        val mids = pairs.map { (a, b) -> Coordinate(Units.pixelsToMm((a.x + b.x) / 2), Units.pixelsToMm((a.y + b.y) / 2)) to Units.pixelsToMm(hypot(b.x - a.x, b.y - a.y)) }
        val curve = ArrayList<Double>()
        for (i in 5 until mids.size - 5) {
            val (p, _) = mids[i - 5]; val (q, w) = mids[i]; val (r, _) = mids[i + 5]
            val a = p.distance(q); val b = q.distance(r); val c = p.distance(r)
            val area2 = abs((q.x - p.x) * (r.y - p.y) - (r.x - p.x) * (q.y - p.y))
            if (w > 0.05) curve += if (area2 < 1e-9) Double.POSITIVE_INFINITY else (a * b * c / (2 * area2)) / w
        }
        val p10 = if (curve.isEmpty()) Double.POSITIVE_INFINITY else curve.sorted()[((curve.size - 1) * 0.1).toInt()]
        var win = 0.0
        for (i in 0..angSteps.size - 4) { val a = (i until i + 4).sumOf { angSteps[it] }; val d = (i until i + 4).sumOf { distSteps[it] }; if (d > 0) win = maxOf(win, a / d) }
        return Summary(normals.size, p90(normals), p90(ratios), p90(turns), p90(rates), lens.first() to lens.last(), win, lens.max(), p90(lens), p10)
    }

    /**
     * Joint metric: for every pair of columns, the angle (0–90°) between their closest stitch rows when the rows' middles
     * are within [adjacentMm] (the same rule as NarrowSatin.Stats.record). Columns = (left, right, rungs) in px.
     */
    fun jointAngles(columns: List<Triple<List<Point>, List<Point>, List<SatinColumn.Rung>>>, adjacentMm: Double = 1.0): List<Double> {
        val rows = columns.map { (l, r, g) -> runCatching { SatinColumn.routingPairs(l, r, SatinParameters(), g) }.getOrDefault(emptyList()) }
        val limit = Units.mmToPixels(adjacentMm); val out = ArrayList<Double>()
        for (i in rows.indices) for (j in i + 1 until rows.size) {
            var best = Double.POSITIVE_INFINITY; var angle = 0.0
            for ((a1, b1) in rows[i]) for ((a2, b2) in rows[j]) {
                val d = hypot((a1.x + b1.x - a2.x - b2.x) / 2, (a1.y + b1.y - a2.y - b2.y) / 2)
                if (d < best) { best = d; angle = undirected(atan2(b1.y - a1.y, b1.x - a1.x), atan2(b2.y - a2.y, b2.x - a2.x)) }
            }
            if (best <= limit) out += angle
        }
        return out
    }
}
