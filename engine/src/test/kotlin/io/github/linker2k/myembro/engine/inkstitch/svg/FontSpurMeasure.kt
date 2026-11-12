// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.linker2k.myembro.engine.inkstitch.svg

import io.github.linker2k.myembro.engine.inkstitch.lettering.InkSatin
import io.github.linker2k.myembro.engine.inkstitch.lettering.InkStitchFont
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Polygon
import java.io.File

/**
 * Basis for the SIMPLE one-stroke test: every Ink/Stitch satin column is one stroke by design. For each column of
 * letters A–Z in the first N fonts, the column outline (rails joined, mm at font scale 1) goes through the same AutoTrace
 * centerline and [NarrowSatin.simpleChain]; the share of raw centerlines with extra lines and the share restored to one
 * chain tell how often the spur/corner rules are needed and whether they hold. args: <fonts/src> <out.tsv> [N].
 */
object FontSpurMeasure {
    @JvmStatic fun main(args: Array<String>) {
        val f = GeometryFactory(); val mm = 25.4 / 96
        val rows = mutableListOf("font\tglyph\traw_lines\tone_chain\treason")
        fun len(p: List<io.github.linker2k.myembro.engine.geometry.Point>) = p.zipWithNext().sumOf { (a, b) -> a.distance(b) }
        val dirs = File(args[0]).listFiles()!!.filter { File(it, "font.json").isFile }.sortedBy { it.name }.take(args.getOrNull(2)?.toInt() ?: 40)
        for (dir in dirs) {
            val font = runCatching { InkStitchFont.parse(dir) }.getOrNull() ?: continue
            for (g in ('A'..'Z').map { it.toString() }) {
                val glyph = font.glyphs[g] ?: continue
                for (e in glyph.elements.filterIsInstance<InkSatin>()) {
                    val r = e.subpaths.sortedByDescending(::len).take(2); if (r.size < 2) continue
                    var right = r[1]; if (r[0].first().distance(right.last()) < r[0].first().distance(right.first())) right = right.reversed()
                    val ring = (r[0] + right.reversed() + r[0].first()).map { Coordinate(it.x * mm, it.y * mm) }
                    val poly = runCatching { f.createPolygon(ring.toTypedArray()).buffer(0.0) }.getOrNull() as? Polygon ?: continue
                    if (poly.area < 0.5) continue
                    val raw = runCatching { NarrowSatin.centerlines(poly) }.getOrDefault(emptyList())
                    val (chain, why) = runCatching { NarrowSatin.simpleChain(poly, raw) }.getOrDefault(null to "error")
                    rows += listOf(dir.name, g, raw.size, chain != null, why).joinToString("\t")
                }
            }
        }
        File(args[1]).writeText(rows.joinToString("\n") + "\n"); println("columns ${rows.size - 1} -> ${args[1]}")
    }
}
