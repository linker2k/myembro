// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.linker2k.myembro.engine.inkstitch.svg

import io.github.linker2k.myembro.engine.inkstitch.stitch_plan.Stitch
import io.github.linker2k.myembro.engine.inkstitch.stitch_plan.StitchGroup
import io.github.linker2k.myembro.engine.model.*
import org.locationtech.jts.geom.Envelope
import org.locationtech.jts.geom.GeometryFactory
import kotlin.test.*

/** SIMPLE v3 rules (user decision 2026-11-14): mixed connected spaces and the 1% uncovered limit. */
class NarrowSatinSimpleV3Test {
    private val f = GeometryFactory()
    private fun rect(x0: Double, x1: Double, y0: Double = 0.0, y1: Double = 1.0) = f.toGeometry(Envelope(x0, x1, y0, y1))
    private val satin = StitchTypeRule.Type.SATIN; private val tatami = StitchTypeRule.Type.TATAMI
    private val d = SatinCoverage.allowedDistanceMm

    @Test fun newSatinTouchingSameColourTatamiReverts() {
        val p = listOf(NarrowSatin.SpacePiece(rect(0.0, 5.0), 1, satin, true), NarrowSatin.SpacePiece(rect(5.0, 9.0), 1, tatami, false))
        assertEquals(setOf(0), NarrowSatin.mixedSpaces(p))
    }

    @Test fun distanceLimitIsInclusive() {
        fun at(gap: Double) = NarrowSatin.mixedSpaces(listOf(NarrowSatin.SpacePiece(rect(0.0, 5.0), 1, satin, true),
            NarrowSatin.SpacePiece(rect(5.0 + gap, 9.0), 1, tatami, false)))
        assertEquals(setOf(0), at(d - 0.01))
        assertEquals(setOf(0), at(d))
        assertEquals(emptySet(), at(d + 0.01))
    }

    @Test fun otherColourOrNoTatamiKeepsSatin() {
        assertEquals(emptySet(), NarrowSatin.mixedSpaces(listOf(NarrowSatin.SpacePiece(rect(0.0, 5.0), 1, satin, true),
            NarrowSatin.SpacePiece(rect(5.0, 9.0), 2, tatami, false))))
        assertEquals(emptySet(), NarrowSatin.mixedSpaces(listOf(NarrowSatin.SpacePiece(rect(0.0, 5.0), 1, satin, true),
            NarrowSatin.SpacePiece(rect(5.0, 9.0), 1, satin, false))))
    }

    @Test fun mainSatinIsNeverRevertedAndChainsConnect() {
        // new satin — main satin — tatami: one space through the chain; only the new satin piece reverts.
        val p = listOf(NarrowSatin.SpacePiece(rect(0.0, 3.0), 1, satin, true), NarrowSatin.SpacePiece(rect(3.0, 6.0), 1, satin, false),
            NarrowSatin.SpacePiece(rect(6.0, 9.0), 1, tatami, false))
        assertEquals(setOf(0), NarrowSatin.mixedSpaces(p))
    }

    @Test fun uncoveredLimitIsOnePercentExclusive() {
        assertEquals(0.01, NarrowSatin.maxUncovered)
        assertFalse(NarrowSatin.uncoveredTooHigh(0.991))
        assertFalse(NarrowSatin.uncoveredTooHigh(0.99))
        assertTrue(NarrowSatin.uncoveredTooHigh(0.989))
    }

    @Test fun coverageOfRowsOverRectangle() {
        val thread = EmbThread(0xff202020.toInt())
        fun rows(step: Double) = (0..(1.0 / step).toInt()).map { i -> StitchGroup(thread, listOf(
            Stitch(Units.mmToPixels(0.0), Units.mmToPixels(i * step)), Stitch(Units.mmToPixels(10.0), Units.mmToPixels(i * step)))) }
        assertEquals(1.0, NarrowSatin.coverage(rect(0.0, 10.0), rows(0.25)), 1e-6)
        // rows 1mm apart with 0.4mm thread: 0.2 + 0.2 of each 1mm → 40% covered
        assertEquals(0.4, NarrowSatin.coverage(rect(0.0, 10.0), rows(1.0)), 0.01)
        assertEquals(0.0, NarrowSatin.coverage(rect(0.0, 10.0), emptyList()))
    }
}
