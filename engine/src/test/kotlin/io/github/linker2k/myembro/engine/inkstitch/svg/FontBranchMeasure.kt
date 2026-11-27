// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.linker2k.myembro.engine.inkstitch.svg

import io.github.linker2k.myembro.engine.geometry.Point
import io.github.linker2k.myembro.engine.inkstitch.lettering.InkSatin
import io.github.linker2k.myembro.engine.inkstitch.lettering.InkStitchFont
import org.locationtech.jts.geom.*
import org.locationtech.jts.linearref.LengthIndexedLine
import java.io.File
import kotlin.math.max

/**
 * exp/satin-alt basis: how Ink/Stitch fonts split forked glyphs (Y, V, K, X, ...) into satin columns and how
 * the columns meet at the fork. Read-only over <embroidery-fonts/src>. Per glyph and per overlapping column pair:
 * - inside_mm: length of column A's centerline inside column B's footprint (rail polygon), at font scale 1
 *   (px × 25.4/96);
 * - kind: END (the inside part touches A's end: A stops in B), THROUGH (inside part is interior: A crosses B);
 * - ratio: inside_mm ÷ B's mean width at that place (rung-free: rail distance at A's entry point).
 * Rails = the two longest subpaths (the same rule as InkStitchFont's ink bounds); rungs are ignored.
 * args: <fonts-src-dir> <out.tsv> [glyphs, default YVKXWMA]
 */
object FontBranchMeasure {
    private val f = GeometryFactory()
    private const val MM = 25.4 / 96

    private fun line(p: List<Point>) = f.createLineString(p.map { Coordinate(it.x * MM, it.y * MM) }.toTypedArray())
    private fun len(p: List<Point>) = p.zipWithNext().sumOf { (a, b) -> a.distance(b) }

    class Column(val left: LineString, val right: LineString) {
        val footprint: Geometry = run {
            val c = left.coordinates.toList() + right.coordinates.reversed() + left.coordinates.first()
            f.createPolygon(c.toTypedArray()).buffer(0.0)
        }
        // Centerline: rails sampled at equal length fractions (Ink/Stitch pairs rails by fraction without rungs).
        val pairs = (0..200).map { i -> LengthIndexedLine(left).extractPoint(left.length * i / 200) to LengthIndexedLine(right).extractPoint(right.length * i / 200) }
        val center: LineString = f.createLineString(pairs.map { (a, b) -> Coordinate((a.x + b.x) / 2, (a.y + b.y) / 2) }.toTypedArray())
        fun widthNear(c: Coordinate) = pairs.minBy { (a, b) -> Coordinate((a.x + b.x) / 2, (a.y + b.y) / 2).distance(c) }.let { (a, b) -> a.distance(b) }
    }

    @JvmStatic fun main(args: Array<String>) {
        val root = File(args[0]); val out = File(args[1]); val wanted = (args.getOrNull(2) ?: "YVKXWMA").map { it.toString() }
        val rows = mutableListOf("font\tglyph\tcolumns\tother\tpair\tkind\tinside_mm\twidth_mm\tratio\toverlap_mm2\tglyph_h_mm\tgap_mm\torder_gap_mm")
        for (dir in root.listFiles()!!.filter { File(it, "font.json").isFile }.sortedBy { it.name }) {
            val font = runCatching { InkStitchFont.parse(dir) }.getOrNull() ?: continue
            for (g in wanted) {
                val glyph = font.glyphs[g] ?: continue
                val sat = glyph.elements.filterIsInstance<InkSatin>().mapNotNull { s ->
                    val rails = s.subpaths.sortedByDescending(::len).take(2)
                    if (rails.size < 2 || rails.any { it.size < 2 }) null else runCatching { Column(line(rails[0]), line(rails[1])) }.getOrNull()
                }
                val other = glyph.elements.size - sat.size
                val h = (glyph.inkBottom - glyph.inkTop) * MM
                if (sat.isEmpty()) continue
                var pairsFound = 0
                for (i in sat.indices) for (j in sat.indices) if (i != j) {
                    val a = sat[i]; val b = sat[j]
                    val overlap = runCatching { a.footprint.intersection(b.footprint).area }.getOrDefault(0.0)
                    if (overlap < 0.05) continue
                    val inside = runCatching { a.center.intersection(b.footprint) }.getOrNull() ?: continue
                    val parts = (0 until inside.numGeometries).map(inside::getGeometryN).filterIsInstance<LineString>().filter { it.length > 0.05 }
                    for (p in parts) {
                        val ends = listOf(a.center.startPoint, a.center.endPoint)
                        val atEnd = ends.any { e -> e.distance(p) < 0.05 }
                        val entry = if (atEnd) (if (ends[0].distance(p) < 0.05) p.endPoint else p.startPoint).coordinate else p.startPoint.coordinate
                        val w = b.widthNear(entry)
                        rows += listOf(dir.name, g, sat.size, other, "${i + 1}>${j + 1}", if (atEnd) "END" else "THROUGH",
                            "%.2f".format(p.length), "%.2f".format(w), "%.2f".format(p.length / max(w, 1e-9)), "%.2f".format(overlap), "%.1f".format(h)).joinToString("\t")
                        pairsFound++
                    }
                }
                if (pairsFound == 0) {
                    // Nearest distance between non-overlapping columns: ~0 = they abut; larger = separate strokes.
                    val gaps = sat.indices.flatMap { i -> (i + 1 until sat.size).map { j -> sat[i].footprint.distance(sat[j].footprint) } }
                    rows += listOf(dir.name, g, sat.size, other, "-", "NONE", "", "", "", "", "%.1f".format(h),
                        gaps.minOrNull()?.let { "%.2f".format(it) } ?: "").joinToString("\t")
                }
                // Sewing order: document order; gap from column k's centerline end to column k+1's nearest centerline end.
                val order = sat.zipWithNext().map { (a, b) -> minOf(a.center.endPoint.distance(b.center.startPoint), a.center.endPoint.distance(b.center.endPoint),
                    a.center.startPoint.distance(b.center.startPoint), a.center.startPoint.distance(b.center.endPoint)) }
                if (order.isNotEmpty()) rows += listOf(dir.name, g, sat.size, other, "-", "ORDER", "", "", "", "", "%.1f".format(h), "",
                    order.joinToString(",") { "%.2f".format(it) }).joinToString("\t")
            }
        }
        out.parentFile.mkdirs(); out.writeText(rows.joinToString("\n") + "\n")
        println("rows ${rows.size - 1} -> $out")
    }
}
