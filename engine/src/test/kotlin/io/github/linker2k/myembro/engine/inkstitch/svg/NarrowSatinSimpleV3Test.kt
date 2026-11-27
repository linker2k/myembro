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

    /**
     * SATIN_ALT_GAPRATIO (D4 supplement 2026-11-15): 10×10mm piece, horizontal needle lines spanning past both sides
     * cover it from y=0 up to [top] (flat 0.2mm buffer edge), so uncovered = 10·(10 − top) mm² of 100 mm².
     * 0.99% and exactly 1.00% stay satin, 1.01% is rejected (exclusive limit, same as rule (c)).
     */
    @Test fun gapRatioBoundaryOnePercentOfThePiece() {
        val piece = rect(0.0, 10.0, 0.0, 10.0)
        fun linesTo(top: Double): List<org.locationtech.jts.geom.LineString> {
            val ys = generateSequence(0.2) { it + 0.3 }.takeWhile { it < top - 0.2 }.toList() + (top - 0.2)
            return ys.map { y -> f.createLineString(arrayOf(org.locationtech.jts.geom.Coordinate(-1.0, y), org.locationtech.jts.geom.Coordinate(11.0, y))) }
        }
        assertEquals(0.01, NarrowSatin.maxUncovered)
        for ((pct, rejected) in listOf(0.99 to false, 1.00 to false, 1.01 to true)) {
            val (reject, cov) = NarrowSatin.gapRatioRejects(piece, linesTo(10.0 - pct / 10.0))
            assertEquals(pct / 100, 1 - cov, 1e-9, "uncovered share at $pct%")
            assertEquals(rejected, reject, "$pct% of the piece uncovered")
        }
    }
}

/** SIMPLE v4 (user direction 2026-11-14): on the ON path every fill piece is judged by SIMPLE; main's RegionSatin is not inherited. */
class NarrowSatinJudgeAllTest {
    private val main = listOf(StitchGroup(EmbThread(0xff000000.toInt()), listOf(Stitch(0.0, 0.0), Stitch(10.0, 0.0))))
    private val simple = listOf(StitchGroup(EmbThread(0xff000000.toInt()), listOf(Stitch(0.0, 0.0), Stitch(0.0, 10.0))))

    private fun <T> with(judgeAll: Boolean, simpleMode: Boolean = true, block: () -> T): T {
        val j = NarrowSatin.judgeAll; val s = NarrowSatin.simpleMode
        NarrowSatin.judgeAll = judgeAll; NarrowSatin.simpleMode = simpleMode
        try { return block() } finally { NarrowSatin.judgeAll = j; NarrowSatin.simpleMode = s }
    }

    @Test fun v4NeverFallsBackToMainSatin() = with(true) {
        assertEquals(simple, NarrowSatin.satinCandidate(false, { simple }) { main })
        assertEquals(emptyList(), NarrowSatin.satinCandidate(false, { null }) { main })
        assertEquals(emptyList(), NarrowSatin.satinCandidate(true, { simple }) { main })
    }

    @Test fun beforeV4MainSatinIsInherited() = with(false) {
        assertEquals(simple, NarrowSatin.satinCandidate(false, { simple }) { main })
        assertEquals(main, NarrowSatin.satinCandidate(false, { null }) { main })
        assertEquals(main, NarrowSatin.satinCandidate(true, { simple }) { main })
    }

    @Test fun judgeAllNeedsSimpleMode() = with(true, simpleMode = false) {
        assertEquals(main, NarrowSatin.satinCandidate(false, { null }) { main })
    }

    @Test fun branchedMainSatinPieceIsTatamiInV4() {
        // A 1.5mm "Q": a ring with a tail is a fork (not one stroke); main sews it as RegionSatin.
        val art = VectorArt.parseSvg("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 40 40"><path fill="#224488" d="M20 3A12 12 0 1 1 19.99 3ZM20 4.5A10.5 10.5 0 1 0 20.01 4.5Z M28 23L38 37L36.8 37.9L26.8 23.9Z"/></svg>""")
        fun method(mode: NarrowSatin.Experiment, judgeAll: Boolean) = with(judgeAll) {
            VectorArt.render(art, 40.0, narrowSatin = mode).parts.single { it.paths.isNotEmpty() }.method
        }
        val off = method(NarrowSatin.Experiment.OFF, false)
        assertEquals(StitchTypeRule.Type.SATIN, off, "main sews the plus as RegionSatin (precondition)")
        assertEquals(off, method(NarrowSatin.Experiment.ON, false), "before v4 the ON path inherits main's satin")
        assertEquals(StitchTypeRule.Type.TATAMI, method(NarrowSatin.Experiment.ON, true))
    }

    @Test fun mainTatamiRegionIsOfferedToVariableSatinInV4() {
        // A 12mm-wide bar: main sews it as tatami; v4 offers it to SIMPLE first (a piece log entry), before v4 it is not offered.
        // 12mm > MAXW 10mm (user decision D10): the ON path classifies with satinMaxMm = MAXW, so the earlier 6mm bar
        // (a fixture from the 6mm limit) became a satin candidate even before v4.
        val art = VectorArt.parseSvg("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 40 40"><path fill="#224488" d="M5 14H35V26H5Z"/></svg>""")
        assertEquals(StitchTypeRule.Type.TATAMI, VectorArt.render(art, 40.0).parts.single { it.paths.isNotEmpty() }.method)
        fun offered(judgeAll: Boolean) = with(judgeAll) { NarrowSatin.Stats.reset(); VectorArt.render(art, 40.0, narrowSatin = NarrowSatin.Experiment.ON); NarrowSatin.Stats.pieceLog.isNotEmpty() }
        assertFalse(offered(false))
        assertTrue(offered(true))
    }

    @Test fun oneStrokeMainSatinPieceIsRemadeAsVariableSatinInV4() {
        // A 1.5mm ring: main sews it as RegionSatin; v4 sews it with the SIMPLE variable-width satin (myembro.satin tag).
        val art = VectorArt.parseSvg("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 40 40"><path fill="#224488" d="M20 5A15 15 0 1 1 19.99 5ZM20 6.5A13.5 13.5 0 1 0 20.01 6.5Z"/></svg>""")
        assertEquals(StitchTypeRule.Type.SATIN, VectorArt.render(art, 40.0).parts.single { it.paths.isNotEmpty() }.method)
        with(true) {
            val r = VectorArt.render(art, 40.0, narrowSatin = NarrowSatin.Experiment.ON)
            assertEquals(StitchTypeRule.Type.SATIN, r.parts.single { it.paths.isNotEmpty() }.method)
            assertTrue(NarrowSatin.lastGroups.any { g -> g.stitches.any { "myembro.satin" in it.tags } })
        }
    }

    private val ringArt = VectorArt.parseSvg("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 40 40"><path fill="#224488" d="M20 5A15 15 0 1 1 19.99 5ZM20 6.5A13.5 13.5 0 1 0 20.01 6.5Z"/><path fill="#cc4422" d="M5 17H35V23H5Z"/></svg>""")

    @Test fun captureRegionsDoesNotChangeStitches() = with(true) {
        val a = VectorArt.render(ringArt, 40.0, narrowSatin = NarrowSatin.Experiment.ON).pattern.stitches
        val b = VectorArt.render(ringArt, 40.0, narrowSatin = NarrowSatin.Experiment.ON, captureRegions = true).pattern.stitches
        assertEquals(a.map { Triple(it.x, it.y, it.command) }, b.map { Triple(it.x, it.y, it.command) })
    }

    @Test fun engineRuleCoverageEqualsMeasurementOnFinishedStitches() = with(true) {
        val r = NarrowSatin.renderSimple { m, deny -> NarrowSatin.Stats.reset(); VectorArt.render(ringArt, 40.0, narrowSatin = m, narrowDeny = deny, captureRegions = true) }
        val f = org.locationtech.jts.geom.GeometryFactory()
        val satin = r.parts.filter { it.method == StitchTypeRule.Type.SATIN && it.paths.isNotEmpty() }
        assertTrue(satin.isNotEmpty())
        assertTrue(NarrowSatin.Stats.ruleCoverage.isNotEmpty())
        for (part in satin) {
            val g = io.github.linker2k.myembro.engine.geometry.PolygonRegion.fromPaths(part.paths, io.github.linker2k.myembro.engine.geometry.FillRule.EVEN_ODD).geometry
            // Independent D4 measurement: needle segments of the finished region pattern (0.1mm units), 0.2mm half-width.
            val pts = r.regionPatterns.getValue(part.regionId).stitches
            val segs = pts.zipWithNext().filter { (a, b) -> b.command == Command.STITCH && (a.command == Command.STITCH || a.command == Command.JUMP) && (a.x != b.x || a.y != b.y) }
                .map { (a, b) -> f.createLineString(arrayOf(org.locationtech.jts.geom.Coordinate(a.x / 10.0, a.y / 10.0), org.locationtech.jts.geom.Coordinate(b.x / 10.0, b.y / 10.0))) }
            val measured = g.intersection(f.createMultiLineString(segs.toTypedArray()).buffer(0.2)).area / g.area
            val c = g.centroid
            val engine = NarrowSatin.Stats.ruleCoverage.entries.single { (k, _) -> val q = k.split(","); kotlin.math.hypot(q[0].toDouble() - c.x, q[1].toDouble() - c.y) < 0.6 }.value
            assertEquals(measured, engine, 1e-9)
        }
    }
}
