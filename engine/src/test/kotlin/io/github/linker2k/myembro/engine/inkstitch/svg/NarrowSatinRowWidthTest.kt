// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.linker2k.myembro.engine.inkstitch.svg

import io.github.linker2k.myembro.engine.inkstitch.elements.utils.StrokeToSatin
import io.github.linker2k.myembro.engine.inkstitch.stitch_plan.Stitch
import io.github.linker2k.myembro.engine.inkstitch.stitch_plan.StitchGroup
import io.github.linker2k.myembro.engine.inkstitch.stitches.AutoSatin
import io.github.linker2k.myembro.engine.inkstitch.utils.Point
import io.github.linker2k.myembro.engine.model.EmbThread
import kotlin.test.*

/** D10 (2026-11-16): final top-satin row width ≤ SATIN_ALT_MAXW (inclusive), else the attempt is rejected ("width"). */
class NarrowSatinRowWidthTest {
    private val color = EmbThread(0xff000000.toInt(), "Black")
    private val edge = setOf("satin_column", "satin_column_edge")
    private val split = setOf("satin_column", "satin_split_stitch")

    private fun <T> withMax(mm: Double, split: Boolean = true, f: () -> T): T {
        val old = NarrowSatin.satinMaxMm; val oldSplit = NarrowSatin.split
        try { NarrowSatin.satinMaxMm = mm; NarrowSatin.split = split; return f() } finally { NarrowSatin.satinMaxMm = old; NarrowSatin.split = oldSplit }
    }

    /** One row across two rails, split into two needle segments: 0 → w/2 (split) → w. */
    private fun row(wMm: Double) = listOf(StitchGroup(color, listOf(
        Stitch(Point(0.0, 0.0), edge), Stitch(Point(Units.mmToPixels(wMm / 2), 0.0), split), Stitch(Point(Units.mmToPixels(wMm), 0.0), edge))))

    @Test fun boundaryNineNinetyNineAndTenKeptTenOhOneRejected() = withMax(10.0) {
        assertFalse(NarrowSatin.rowWidthRejects(row(9.99)).first, "9.99")
        assertFalse(NarrowSatin.rowWidthRejects(row(10.00)).first, "10.00 inclusive")
        val (rej, w) = NarrowSatin.rowWidthRejects(row(10.01))
        assertTrue(rej, "10.01"); assertEquals(10.01, w, 1e-9)
    }

    @Test fun underlayAndTravelBreakTheRowChain() = withMax(10.0) {
        val under = setOf("satin_column", "satin_column_underlay", "satin_zigzag_underlay")
        val g = listOf(StitchGroup(color, listOf(Stitch(Point(0.0, 0.0), edge), Stitch(Point(Units.mmToPixels(6.0), 0.0), under),
            Stitch(Point(Units.mmToPixels(12.0), 0.0), edge), Stitch(Point(Units.mmToPixels(18.0), 0.0)), Stitch(Point(Units.mmToPixels(24.0), 0.0), edge))))
        assertFalse(NarrowSatin.rowWidthRejects(g).first, "underlay zigzag 12mm and a travel stitch are not rows")
    }

    /** Real routed satin: rows sit slightly wider than the nominal column width (see NarrowSatinSplitTest). */
    @Test fun routedColumnsNarrowKeptWideRejected() = withMax(10.0) {
        fun routed(widthMm: Double): List<StitchGroup> {
            val len = Units.mmToPixels(20.0)
            val section = StrokeToSatin.filteredRungs(requireNotNull(StrokeToSatin.convertPathToSatin(
                listOf(Point(0.0, 0.0), Point(len, 0.0)), Units.mmToPixels(widthMm))))
            return AutoSatin.route(listOf(section), color, NarrowSatin.satinParameters()).groups
        }
        val narrow = NarrowSatin.rowWidthRejects(routed(9.0)); val wide = NarrowSatin.rowWidthRejects(routed(11.0))
        assertFalse(narrow.first, "9mm column, widest row ${narrow.second}"); assertTrue(narrow.second > 9.0)
        assertTrue(wide.first, "11mm column, widest row ${wide.second}")
    }
}
