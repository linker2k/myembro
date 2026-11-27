// SPDX-License-Identifier: GPL-3.0-or-later
// Ported from Ink/Stitch lib/extensions/fill_to_satin.py:FillElementToSatin
// @b0edd96311ece82ee48816dc93466274b12c2a9c, Copyright (c) 2025 Ink/Stitch contributors.
package io.github.linker2k.myembro.engine.inkstitch.elements.utils

import io.github.linker2k.myembro.engine.inkstitch.elements.SatinColumn
import io.github.linker2k.myembro.engine.inkstitch.elements.SatinParameters
import io.github.linker2k.myembro.engine.inkstitch.utils.Point
import io.github.linker2k.myembro.engine.model.EmbThread
import org.locationtech.jts.geom.*
import org.locationtech.jts.linearref.LengthIndexedLine
import org.locationtech.jts.operation.buffer.OffsetCurve
import org.locationtech.jts.operation.linemerge.LineMerger
import org.locationtech.jts.operation.overlay.snap.GeometrySnapper
import org.locationtech.jts.simplify.TopologyPreservingSimplifier

/** Fill outline + explicitly supplied rungs → variable-width satin ladders, in SVG px.
 * No rung inference, stitch-style selection, SVG/GUI state or application integration.
 * Constants, including the asymmetric end-section fractions, are upstream literals.
 */
object FillToSatin {
    data class Section(val left: List<Point>, val right: List<Point>, val rungs: List<List<Point>>) {
        fun column(parameters: SatinParameters = SatinParameters(), color: EmbThread? = null) =
            SatinColumn(left, right, parameters, rungs.map { SatinColumn.Rung(it.first(), it.last(), it) }, color)
    }

    fun convert(shape: Polygon, selectedRungs: List<List<Point>>, skipEndSection: Boolean = false): List<Section> {
        require(shape.isValid && !shape.isEmpty) { "Fill must be a nonempty valid polygon" }
        require(shape.coordinates.all { it.x.isFinite() && it.y.isFinite() })
        require(selectedRungs.all { r -> r.size >= 2 && r.all { it.x.isFinite() && it.y.isFinite() } })
        // FillToSatin._fill_to_linestrings: ensure_multi_line_string(boundary, 1).
        val outlines = (listOf(shape.exteriorRing) + (0 until shape.numInteriorRing).map(shape::getInteriorRingN))
            .filter { it.length > 1 }
        return Conversion(shape, outlines, selectedRungs.map { line(it.map { p -> Coordinate(p.x, p.y) }) }, skipEndSection).convert()
    }

    private val factory = GeometryFactory()
    private fun line(coords: List<Coordinate>): LineString = factory.createLineString(coords.toTypedArray())
    private fun multi(lines: List<LineString>): MultiLineString = factory.createMultiLineString(lines.toTypedArray())
    private fun lines(g: Geometry): List<LineString> = when (g) {
        is LineString -> if (g.isEmpty) emptyList() else listOf(g)
        is GeometryCollection -> (0 until g.numGeometries).flatMap { lines(g.getGeometryN(it)) }
        else -> emptyList()
    }
    private fun points(g: Geometry): List<org.locationtech.jts.geom.Point> = when (g) {
        is org.locationtech.jts.geom.Point -> if (g.isEmpty) emptyList() else listOf(g)
        is GeometryCollection -> (0 until g.numGeometries).flatMap { points(g.getGeometryN(it)) }
        else -> emptyList()
    }
    private fun merge(input: List<LineString>): List<LineString> = LineMerger().let { merger ->
        merger.add(input)
        merger.mergedLineStrings.map { it as LineString }
    }
    private fun at(l: LineString, distance: Double, normalized: Boolean = false): org.locationtech.jts.geom.Point =
        factory.createPoint(LengthIndexedLine(l).extractPoint(if (normalized) distance * l.length else distance))
    private fun sub(l: LineString, start: Double, end: Double, normalized: Boolean = false): LineString {
        val length = if (normalized) l.length else 1.0
        // Shapely clamps negative distances relative to the end (as does LengthIndexedLine).
        return LengthIndexedLine(l).extractLine(start * length, end * length) as LineString
    }
    private fun snapped(g: Geometry, reference: Geometry, tolerance: Double) = GeometrySnapper(g).snapTo(reference, tolerance)
    private fun roll(l: LineString, distance: Double): LineString {
        // geometry.py:roll_linear_ring first segmentizes short inputs, then closes a LinearRing.
        var coords = l.coordinates.toList()
        if (coords.size < 4) {
            val maxLength = l.length / 3
            coords = coords.zipWithNext().flatMap { (a, b) ->
                val count = kotlin.math.ceil(a.distance(b) / maxLength).toInt().coerceAtLeast(1)
                (0 until count).map { i ->
                    val t = i.toDouble() / count
                    Coordinate(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
                }
            } + coords.last()
        }
        if (!coords.first().equals2D(coords.last())) coords = coords + coords.first()
        val ring = line(coords)
        if (distance <= 0 || distance >= ring.length) return ring
        return line(sub(ring, distance, ring.length).coordinates.toList() + sub(ring, 0.0, distance).coordinates.drop(1))
    }
    private fun path(l: LineString) = l.coordinates.map { Point(it.x, it.y) }

    private class Conversion(val shape: Polygon, val outlines: List<LineString>, val selected: List<LineString>, val skipEnds: Boolean) {
        val rungs = mutableListOf<LineString>()
        val halfRungs = mutableListOf<Int>()
        val sections = mutableListOf<LineString>()
        val rungSections = linkedMapOf<Int, MutableList<Int>>()
        val sectionRungs = linkedMapOf<Int, MutableList<Int>>()
        val bridgedRungs = linkedMapOf<Int, List<Int>>()
        var rungSegments: Map<Int, List<Int>> = emptyMap()
        fun MutableMap<Int, MutableList<Int>>.add(key: Int, value: Int) { getOrPut(key) { mutableListOf() }.add(value) }

        fun convert(): List<Section> {
            val (intersections, bridges) = validateRungs()
            generateSections()
            defineRelations(bridges)
            if (sections.size == 2 && sections[0].distance(sections[1]) > 0 && rungs.isNotEmpty())
                return listOf(Section(path(sections[0]), path(sections[1]), listOf(path(rungs[0]))))
            val (connections, segments) = getSegments(intersections)
            if (segments.size == 1) {
                val rails = segments[0]
                val a = at(rails[0], 0.5, true).coordinate
                val b = at(rails[1], 0.5, true).coordinate
                val cx = (a.x + b.x) / 2
                val cy = (a.y + b.y) / 2
                val rung = listOf(a, b).map { Coordinate(cx + (it.x - cx) * 1.1, cy + (it.y - cy) * 1.1) }
                return listOf(Section(path(rails[0]), path(rails[1]), listOf(path(line(rung)))))
            }
            if (rungSections.size == 2 && rungSections[0] == rungSections[1])
                return combinedToSections(linkedMapOf(0 to listOf(0, 1)), linkedMapOf(0 to listOf(0, 1)), segments)
            rungSegments = connections.filterValues { it.size == 2 }
            val finishedRungs = mutableSetOf<Int>()
            val finishedSegments = mutableSetOf<Int>()
            val combined = linkedMapOf<Int, MutableList<Int>>()
            val combinedRungs = linkedMapOf<Int, MutableList<Int>>()
            for ((rung, indices) in rungSegments)
                findConnected(rung, indices, rung, finishedRungs, finishedSegments, combined, combinedRungs)
            val unfinished = segments.indices.filter { it !in finishedSegments }
            for ((i, segment) in unfinished.withIndex()) combined[segments.size + i + 1] = mutableListOf(segment)
            return combinedToSections(combined, combinedRungs, segments)
        }

        private fun validateRungs(): Pair<List<Geometry>, List<LineString>> {
            val outline = multi(outlines)
            val bridges = mutableListOf<LineString>()
            val full = mutableListOf<LineString>()
            val half = mutableListOf<LineString>()
            val intersections = mutableListOf<Geometry>()
            for (rung in selected) {
                val intersection = outline.intersection(rung)
                when {
                    intersection is MultiPoint && intersection.numGeometries == 2 -> full += rung
                    intersection.isEmpty && rung.within(shape) -> bridges += rung
                    intersection is org.locationtech.jts.geom.Point -> half += rung
                }
            }
            for ((i, rung) in full.withIndex()) {
                val other = multi(full.filterIndexed { j, _ -> i != j })
                if (!rung.intersects(other) || !rung.intersection(other).intersects(shape)) {
                    rungs += rung
                    intersections += outline.intersection(rung)
                }
            }
            val bridgeLines = multi(bridges)
            for (rung in half) if (rung.intersects(bridgeLines)) {
                halfRungs += rungs.size
                rungs += rung
                intersections += outline.intersection(rung)
            }
            return intersections to validateBridges(bridges, intersections)
        }

        private fun validateBridges(bridges: List<LineString>, intersections: MutableList<Geometry>): List<LineString> {
            val initialRungs = multi(rungs)
            for ((i, bridge) in bridges.withIndex()) {
                val rungIntersection = bridge.intersection(initialRungs)
                val bridgeIntersection = bridge.intersection(multi(bridges.filterIndexed { j, _ -> i != j }))
                if (rungIntersection.isEmpty && bridgeIntersection !is MultiPoint) {
                    halfRungs += rungs.size
                    rungs += bridge
                    intersections += factory.createPoint()
                }
            }
            val allRungs = multi(rungs)
            val validated = mutableListOf<LineString>()
            for (bridge in bridges) {
                val intersection = bridge.intersection(allRungs)
                if (intersection is MultiPoint) {
                    if (intersection.numGeometries == 2) validated += bridge
                    else if (intersection.numGeometries > 2) {
                        val index = LengthIndexedLine(bridge)
                        val sorted = points(intersection).sortedBy { index.project(it.coordinate) }
                        for ((a, b) in sorted.zipWithNext())
                            validated += sub(bridge, index.project(a.coordinate) - 0.1, index.project(b.coordinate) + 0.1)
                    }
                } else if (intersection is org.locationtech.jts.geom.Point) validated += bridge
            }
            return validated
        }

        private fun generateSections() {
            val splitter = multi(rungs)
            for (outline in outlines) {
                val intersection = outline.intersection(splitter)
                require(lines(intersection).isEmpty()) { "Rung overlaps fill boundary (upstream split rejects overlap)" }
                val index = LengthIndexedLine(outline)
                val cuts = points(intersection).map { index.project(it.coordinate) }.filter { it > 0 && it < outline.length }.distinct().sorted()
                val positions = listOf(0.0) + cuts + outline.length
                val parts = positions.zipWithNext().map { (a, b) -> sub(outline, a, b) }.toMutableList()
                if (parts.size > 1) {
                    parts[0] = merge(listOf(parts[0], parts.last())).single()
                    parts.removeAt(parts.lastIndex)
                }
                sections += parts
            }
        }

        private fun defineRelations(bridges: List<LineString>) {
            for ((i, section) in sections.withIndex()) for ((j, rung) in rungs.withIndex()) {
                if (section.distance(rung) < 0.01) {
                    sectionRungs.add(i, j)
                    rungSections.add(j, i)
                }
            }
            val seen = mutableListOf<List<Int>>()
            for ((i, bridge) in bridges.withIndex()) {
                val indices = rungs.indices.filter { bridge.intersects(rungs[it]) }
                if (indices !in seen) bridgedRungs[i] = indices
                seen += indices
            }
        }

        private fun getSegments(intersections: List<Geometry>): Pair<Map<Int, List<Int>>, List<List<LineString>>> {
            val outline = multi(sections)
            val connections = linkedMapOf<Int, MutableList<Int>>()
            val segments = mutableListOf<List<LineString>>()
            val usedBridges = mutableSetOf<Int>()
            val finished = mutableSetOf<Int>()
            fun add(segment: List<LineString>, indices: List<Int>) {
                for (r in indices) connections.add(r, segments.size)
                segments += segment
            }
            for ((i, section) in sections.withIndex()) {
                if (i in finished) continue
                val indices = sectionRungs[i].orEmpty()
                if (indices.size == 1) {
                    if (skipEnds && rungs.size > 1) continue
                    add(endSegment(section), indices)
                    finished += i
                } else if (indices.size == 2) {
                    val connected = rungSections[indices[0]].orEmpty().intersect(rungSections[indices[1]].orEmpty().toSet()).filter { it != i }
                    if (connected.isNotEmpty()) {
                        val candidate = if (connected.size == 1) connected.single() else {
                            val offset = OffsetCurve.getCurve(rungs[indices[0]], 0.01)
                            connected.firstOrNull { it !in finished && offset.intersects(section) == offset.intersects(sections[it]) }
                        }
                        if (candidate == null) continue
                        add(listOf(section, sections[candidate]), indices)
                        finished += listOf(i, candidate)
                    } else {
                        for ((bridge, bridged) in bridgedRungs) {
                            if (bridged.size != 2) continue
                            for (rung in indices) if (bridge !in usedBridges && rung in bridged) {
                                val segment = bridgedSegment(bridged[0], bridged[1], intersections, outline) ?: continue
                                add(segment, bridged)
                                finished += i
                                usedBridges += bridge
                            }
                        }
                    }
                }
                // Upstream deliberately ignores unmatched sections (poorly specified rungs).
            }
            for ((bridge, bridged) in bridgedRungs) if (bridge !in usedBridges && bridged.size == 2) {
                val segment = bridgedSegment(bridged[0], bridged[1], intersections, outline) ?: continue
                add(segment, bridged)
            }
            return connections to segments
        }

        private fun rungPoints(rung: Int, intersections: List<Geometry>): List<org.locationtech.jts.geom.Point> {
            val geom = rungs[rung]
            val intersection = intersections[rung]
            if (intersection.isEmpty) return listOf(at(geom, 0.3), at(geom, geom.length - 0.3))
            if (intersection is MultiPoint) return points(intersection)
            val position = LengthIndexedLine(geom).project(intersection.coordinate) / geom.length
            val other = at(geom, if (position > 0.5) 0.3 else geom.length - 0.3)
            return listOf(intersection as org.locationtech.jts.geom.Point, other)
        }

        private fun bridgedSegment(a: Int, b: Int, intersections: List<Geometry>, outline: Geometry): List<LineString>? {
            var pa = rungPoints(a, intersections)
            var pb = rungPoints(b, intersections)
            val connected = rungSections[a].orEmpty().intersect(rungSections[b].orEmpty().toSet()).toList()
            if (connected.size > 1) return null
            if (connected.size == 1) {
                val first = sections[connected[0]]
                pa = pa.sortedByDescending { first.distance(it) }
                pb = pb.sortedByDescending { first.distance(it) }
                return listOf(snapped(first, outline, 0.0001) as LineString,
                    snapped(line(listOf(pa[0].coordinate, pb[0].coordinate)), outline, 0.0001) as LineString)
            }
            var first = line(listOf(pa[0].coordinate, pb[0].coordinate))
            var second = line(listOf(pa[1].coordinate, pb[1].coordinate))
            if (first.intersects(second)) {
                first = line(listOf(pa[0].coordinate, pb[1].coordinate))
                second = line(listOf(pa[1].coordinate, pb[0].coordinate))
            }
            return listOf(snapped(first, outline, 0.0001) as LineString, snapped(second, outline, 0.0001) as LineString)
        }

        private fun endSegment(section: LineString): List<LineString> {
            val simplified = TopologyPreservingSimplifier.simplify(section, 0.5) as LineString
            var first = sub(simplified, 0.0, 0.40009, true).coordinates.toList()
            var second = sub(simplified, 0.50001, 1.0, true).coordinates.toList()
            if (first.size > 2) first = first.dropLast(1)
            if (second.size > 2) second = second.drop(1)
            return listOf(line(first), line(second))
        }

        private fun findConnected(rung: Int, indices: List<Int>, first: Int, finishedRungs: MutableSet<Int>,
            finishedSegments: MutableSet<Int>, combined: MutableMap<Int, MutableList<Int>>, combinedRungs: MutableMap<Int, MutableList<Int>>) {
            if (!finishedRungs.add(rung)) return
            combined.getOrPut(first) { mutableListOf() }.addAll(indices)
            combinedRungs.add(first, rung)
            finishedSegments.addAll(indices)
            for (segment in indices) for ((other, neighbors) in rungSegments)
                if (segment in neighbors && indices != neighbors)
                    findConnected(other, neighbors, first, finishedRungs, finishedSegments, combined, combinedRungs)
        }

        private fun combinedToSections(combined: Map<Int, List<Int>>, combinedRungs: Map<Int, List<Int>>, segments: List<List<LineString>>): List<Section> {
            val result = mutableListOf<Section>()
            for ((i, indices) in combined) {
                var rails = merge(indices.toSet().flatMap { segments[it] })
                val selectedRungs = combinedRungs[i].orEmpty()
                if (rails.size == 1) rails = fixSingleRail(rails.single(), indices, segments, selectedRungs.toSet()) ?: continue
                else if (rails.size != 2) continue
                rails = adjustDirection(rails)
                if (selectedRungs.isNotEmpty() && rails[0].isClosed) {
                    val rung = rungs[selectedRungs[0]]
                    rails = rails.map { rail ->
                        val intersection = rail.intersection(rung)
                        if (intersection is org.locationtech.jts.geom.Point && !intersection.isEmpty)
                            roll(rail, LengthIndexedLine(rail).project(intersection.coordinate)) else rail
                    }
                }
                val start = factory.createPoint(rails[0].getCoordinateN(0))
                val end = factory.createPoint(rails[1].getCoordinateN(rails[1].numPoints - 1))
                val kept = selectedRungs.toSet().map { rungs[it] }.filter { it.distance(start) > 1 && it.distance(end) > 1 }
                result += Section(path(rails[0]), path(rails[1]), kept.map(::path))
            }
            return result
        }

        private fun adjustDirection(rails: List<LineString>): List<LineString> {
            val same = (0 until 10).sumOf { at(rails[0], it / 10.0, true).distance(at(rails[1], it / 10.0, true)) }
            val reverse = (0 until 10).sumOf { at(rails[0], it / 10.0, true).distance(at(rails[1], 1 - it / 10.0, true)) }
            return if (same > reverse) listOf(rails[0].reverse(), rails[1]) else rails
        }

        private fun fixSingleRail(rail: LineString, indices: List<Int>, segments: List<List<LineString>>, selected: Set<Int>): List<LineString>? {
            var intersection: Geometry = factory.createPoint()
            for (rung in selected) if (bridgedRungs.values.count { rung in it } > 1) {
                intersection = multi(listOf(rail)).intersection(snapped(rungs[rung], multi(listOf(rail)), 0.001))
                break
            }
            if (intersection.isEmpty) {
                val single = indices.toSet().map { segments[it] }.filter { seg ->
                    selected.count { multi(seg).distance(rungs[it]) < 0.001 } == 1
                }
                if (single.size == 2) {
                    fun ends(seg: List<LineString>) = factory.createMultiPointFromCoords(seg.flatMap {
                        listOf(it.getCoordinateN(0), it.getCoordinateN(it.numPoints - 1)) }.toTypedArray())
                    intersection = ends(single[0]).intersection(ends(single[1]))
                }
            }
            if (intersection !is MultiPoint) return null
            val rolled = roll(rail, LengthIndexedLine(rail).project(intersection.getGeometryN(0).coordinate))
            val index = LengthIndexedLine(rolled)
            val cuts = points(intersection).map { index.project(it.coordinate) }.filter { it > 0 && it < rolled.length }.distinct().sorted()
            return (listOf(0.0) + cuts + rolled.length).zipWithNext().map { (a, b) -> sub(rolled, a, b) }
        }
    }
}
