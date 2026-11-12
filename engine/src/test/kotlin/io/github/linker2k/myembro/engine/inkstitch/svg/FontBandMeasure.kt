// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.linker2k.myembro.engine.inkstitch.svg

import io.github.linker2k.myembro.engine.inkstitch.elements.SatinColumn
import io.github.linker2k.myembro.engine.inkstitch.lettering.InkSatin
import io.github.linker2k.myembro.engine.inkstitch.lettering.InkStitchFont
import io.github.linker2k.myembro.engine.inkstitch.utils.Point
import java.io.File

/**
 * Basis for the band test: [SatinBand] over every satin column of every glyph in the Ink/Stitch fonts
 * (embroidery-fonts, read-only). Rails = two longest subpaths, rungs = the other subpaths; the second rail is reversed
 * when its start is nearer the first rail's end (rails sewn in one direction). args: <fonts/src> <out.tsv>.
 */
object FontBandMeasure {
    @JvmStatic fun main(args: Array<String>) {
        val rows = mutableListOf("font\tglyph\trows\tnormal_p90\tratio_p90\tturn_p90\twidth_rate_p90\tend_w1\tend_w2\tturn_win5_max\twidth_max\twidth_p90\tcurve_ratio_p10")
        val joints = mutableListOf("font\tglyph\tjoint_deg")
        fun len(p: List<io.github.linker2k.myembro.engine.geometry.Point>) = p.zipWithNext().sumOf { (a, b) -> a.distance(b) }
        for (dir in File(args[0]).listFiles()!!.filter { File(it, "font.json").isFile }.sortedBy { it.name }) {
            val font = runCatching { InkStitchFont.parse(dir) }.getOrNull() ?: continue
            for ((name, glyph) in font.glyphs) {
                val cols = ArrayList<Triple<List<Point>, List<Point>, List<SatinColumn.Rung>>>()
                for (e in glyph.elements.filterIsInstance<InkSatin>()) {
                val sorted = e.subpaths.sortedByDescending(::len)
                if (sorted.size < 2) continue
                val left = sorted[0].map { Point(it.x, it.y) }; var right = sorted[1].map { Point(it.x, it.y) }
                if (left.first().distance(right.last()) < left.first().distance(right.first())) right = right.reversed()
                val rungs = sorted.drop(2).filter { it.size >= 2 }.map { SatinColumn.Rung(Point(it.first().x, it.first().y), Point(it.last().x, it.last().y)) }
                val s = runCatching { SatinBand.summary(left, right, rungs) }.getOrNull() ?: continue
                rows += listOf(dir.name, name, s.rows, "%.2f".format(s.normalP90), "%.3f".format(s.ratioP90), "%.2f".format(s.turnP90), "%.3f".format(s.widthRateP90), "%.3f".format(s.endWidths.first), "%.3f".format(s.endWidths.second), "%.2f".format(s.turnWin5Max), "%.2f".format(s.widthMax), "%.2f".format(s.widthP90), "%.2f".format(s.curveRatioP10.coerceAtMost(9999.0))).joinToString("\t")
                cols += Triple(left, right, rungs)
                }
                if (cols.size >= 2) for (a in runCatching { SatinBand.jointAngles(cols) }.getOrDefault(emptyList()))
                    joints += listOf(dir.name, name, "%.1f".format(a)).joinToString("\t")
            }
        }
        File(args[1]).apply { parentFile.mkdirs() }.writeText(rows.joinToString("\n") + "\n")
        File(args[1].replace(".tsv", "-joints.tsv")).writeText(joints.joinToString("\n") + "\n")
        println("columns ${rows.size - 1}, joints ${joints.size - 1} -> ${args[1]}")
    }
}
