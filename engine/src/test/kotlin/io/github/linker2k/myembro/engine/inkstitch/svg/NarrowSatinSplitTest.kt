// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.linker2k.myembro.engine.inkstitch.svg

import io.github.linker2k.myembro.engine.inkstitch.elements.utils.StrokeToSatin
import io.github.linker2k.myembro.engine.inkstitch.stitches.AutoSatin
import io.github.linker2k.myembro.engine.inkstitch.utils.Point
import io.github.linker2k.myembro.engine.model.EmbThread
import kotlin.math.hypot
import kotlin.test.*

/** D10 (2026-11-15): SATIN_ALT_SPLIT split stitches at 7.0mm with random phase; boundary 6.99 / 7.01mm (exactly 7.0 is a float tie; Ink/Stitch keeps distance <= max whole). */
class NarrowSatinSplitTest {
    private val color = EmbThread(0xff000000.toInt(), "Black")
    private fun stitchesMm(widthMm: Double, split: Boolean): List<Double> {
        val old = NarrowSatin.split
        try {
            NarrowSatin.split = split
            val len = Units.mmToPixels(20.0)
            val section = StrokeToSatin.filteredRungs(requireNotNull(StrokeToSatin.convertPathToSatin(
                listOf(Point(0.0, 0.0), Point(len, 0.0)), Units.mmToPixels(widthMm))))
            val groups = AutoSatin.route(listOf(section), color, NarrowSatin.satinParameters()).groups
            return groups.flatMap { g -> g.stitches.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) / Units.mmToPixels(1.0) } }
        } finally { NarrowSatin.split = old }
    }

    @Test fun parametersAreSevenMillimetresRandomPhaseOtherwiseInkStitchDefaults() {
        val old = NarrowSatin.split
        try {
            NarrowSatin.split = true
            val p = NarrowSatin.satinParameters()
            assertEquals(7.0, p.max_stitch_length_mm); assertTrue(p.random_split_phase)
            assertEquals(io.github.linker2k.myembro.engine.inkstitch.elements.SatinParameters()
                .copy(max_stitch_length_mm = 7.0, random_split_phase = true), p)
            NarrowSatin.split = false
            assertNull(NarrowSatin.satinParameters().max_stitch_length_mm)
        } finally { NarrowSatin.split = old }
    }

    /** The criterion is the unsplit stitch length (rails sit slightly wider than the nominal width: 6.99mm → 7.0014mm). */
    @Test fun stitchesUpToSevenStayWholeLongerOnesSplitAndNothingAboveTwelve() {
        for (w in listOf(6.9, 6.95)) {
            val on = stitchesMm(w, true); val off = stitchesMm(w, false)
            assertTrue(off.max() < 7.0, "width $w: unsplit longest ${off.max()} below 7.0")
            assertEquals(off, on, "width $w: not split")
        }
        for (w in listOf(6.99, 7.01, 7.1, 11.9)) {
            val on = stitchesMm(w, true); val off = stitchesMm(w, false)
            assertTrue(off.max() > 7.0, "width $w: unsplit longest ${off.max()} above 7.0")
            assertTrue(on.size > off.size, "width $w: split adds needle points (${off.size} -> ${on.size})")
            // Segments are at most 7.0mm; dropping a split point within min_stitch_length of a rail can join 7.0 + 0.1mm.
            assertTrue(on.max() <= 7.1, "width $w: longest ${on.max()}")
            assertTrue(on.max() <= 12.0, "P8")
        }
    }
}
