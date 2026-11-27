// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.linker2k.myembro.engine.inkstitch.svg

import io.github.linker2k.myembro.engine.geometry.Affine2D
import io.github.linker2k.myembro.engine.geometry.FillRule
import io.github.linker2k.myembro.engine.geometry.Point as MmPoint
import io.github.linker2k.myembro.engine.geometry.PolygonRegion
import io.github.linker2k.myembro.engine.geometry.Polyline
import io.github.linker2k.myembro.engine.geometry.SvgPath
import io.github.linker2k.myembro.engine.inkstitch.elements.SatinParameters
import io.github.linker2k.myembro.engine.inkstitch.elements.Stroke
import io.github.linker2k.myembro.engine.inkstitch.elements.utils.StrokeToSatin
import io.github.linker2k.myembro.engine.inkstitch.lettering.FontTatami
import io.github.linker2k.myembro.engine.inkstitch.lettering.InkFill
import io.github.linker2k.myembro.engine.inkstitch.lettering.InkStitchParams
import io.github.linker2k.myembro.engine.inkstitch.stitch_plan.GeneratedPatternProcessor
import io.github.linker2k.myembro.engine.inkstitch.stitch_plan.StitchGroup
import io.github.linker2k.myembro.engine.inkstitch.utils.Point
import io.github.linker2k.myembro.engine.io.PecThreads
import io.github.linker2k.myembro.engine.io.MyThreads
import io.github.linker2k.myembro.engine.color.DesignColor
import io.github.linker2k.myembro.engine.color.ThreadAssignment
import io.github.linker2k.myembro.engine.model.EmbPattern
import io.github.linker2k.myembro.engine.model.EmbThread
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.operation.buffer.BufferParameters
import org.locationtech.jts.operation.union.UnaryUnionOp
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Flat vector art (logo, emoji) as embroidery: one shared path for every picture source.
 *
 * Each SVG `<path>` is a color area (fill) or a constant-width stroke. Its width in mm picks the
 * stitch: wide areas Ink/Stitch tatami, strokes within the satin range Ink/Stitch stroke-to-satin,
 * narrower strokes Ink/Stitch running stitch. Every stitch uses the upstream port with default
 * parameters; only the width classification and the occlusion clip below are ours.
 */
object VectorArt {
    /**
     * One painted element as path data: fill and/or stroke colors as 0xRRGGBB (opacity already
     * composited on white), [transform] = accumulated SVG transform to root user units, stroke
     * width already in root units.
     */
    data class Shape(val d: String, val fill: Int?, val stroke: Int?, val strokeWidth: Double = 1.0,
        val lineCap: String? = null, val lineJoin: String? = null,
        val transform: Affine2D = Affine2D.IDENTITY, val fillRule: FillRule = FillRule.NON_ZERO)
    data class Art(val viewBox: List<Double>, val shapes: List<Shape>, val myThreads: MyThreads = MyThreads())

    /** Bounds of the shared [StitchTypeRule]; overridable only for sweeps. */
    data class Rules(val satinMinMm: Double = StitchTypeRule.SATIN_MIN_MM, val satinMaxMm: Double = StitchTypeRule.SATIN_MAX_MM) {
        fun classify(region: Geometry, scale: Double) =
            StitchTypeRule.classify(StitchTypeRule.widths(region, 1 / scale), satinMinMm, satinMaxMm)
    }

    /** What one source shape became: method, Brother thread and its measured width. */
    data class Part(val shape: Int, val role: String, val method: StitchTypeRule.Type, val thread: EmbThread, val widthMm: Double, val sourceRgb: Int,
        /** Measured region widths (mm) the shared rule decided on. */
        val widths: StitchTypeRule.Widths? = null,
        /** Actual emitted region boundaries, centered object-local millimeters (including holes). */
        val paths: List<Polyline> = emptyList(), val regionId: String = "",
        val satinCoverage: SatinCoverage.Audit? = null,
        val satinBorder: SatinCoverage.Border = SatinCoverage.Border.NONE, val areaMm2: Double = 0.0,
        /** An emptied block: listed as a region, sews nothing. */
        val empty: Boolean = false)
    data class RegionInput(val id: String, val paths: List<Polyline>, val thread: EmbThread,
        val previous: io.github.linker2k.myembro.engine.inkstitch.stitch_plan.Stitch?)
    class Result(val pattern: EmbPattern, val parts: List<Part>, val scale: Double, val excludedCount: Int = 0, val regionPatterns: Map<String, EmbPattern> = emptyMap(), val droppedSliverCount: Int = 0, val tinyOmittedCount: Int = 0)

    /**
     * Flat SVG 1.1 reader: `<g>` nesting with inherited presentation attributes (and `style`),
     * `transform` (all SVG 1.1 forms via [Affine2D.parse]), path and basic shapes, fill-rule and
     * opacity. Non-rendered `<defs>`/`<clipPath>`/`<title>` content is skipped. Anything that would
     * change the picture and is not drawn here (gradients, filters, masks, clip-path, images, `<use>`,
     * text) is rejected rather than approximated.
     */
    fun parseSvg(svg: String): Art {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            .parse(svg.byteInputStream())
        val root = doc.documentElement
        val viewBox = root.getAttribute("viewBox").trim().split(Regex("[\\s,]+")).map(String::toDouble)
        require(viewBox.size == 4) { "SVG viewBox is required" }
        val shapes = ArrayList<Shape>()
        fun walk(e: Element, parent: Style, outer: Affine2D) {
            when (e.localName) {
                "defs", "clipPath", "title", "desc", "metadata" -> return
                "linearGradient", "radialGradient", "mask", "filter", "image", "use", "text", "pattern", "symbol" ->
                    throw IllegalArgumentException("Unsupported SVG element <${e.localName}>")
            }
            require(!e.hasAttribute("clip-path") && !e.hasAttribute("mask") && !e.hasAttribute("filter")) {
                "Unsupported SVG clip-path/mask/filter on <${e.localName}>"
            }
            val transform = e.getAttribute("transform").takeIf { it.isNotBlank() }?.let { outer * Affine2D.parse(it) } ?: outer
            val style = parent.inherit(e)
            basicShapeData(e)?.let { d ->
                val scale = sqrt(abs(transform.a * transform.d - transform.b * transform.c))
                shapes += Shape(d, style.paint(style.fill, style.fillOpacity), style.paint(style.stroke, style.strokeOpacity),
                    style.strokeWidth * scale, style.lineCap, style.lineJoin, transform, style.fillRule)
            }
            val children = e.childNodes
            for (i in 0 until children.length) (children.item(i) as? Element)?.let { walk(it, style, transform) }
        }
        walk(root, Style(), Affine2D.IDENTITY)
        return Art(viewBox, shapes)
    }

    /** SVG 1.1 presentation attributes that this reader draws; defaults per the SVG 1.1 property table. */
    private data class Style(val fill: String = "#000000", val stroke: String = "none", val strokeWidth: Double = 1.0,
        val fillOpacity: Double = 1.0, val strokeOpacity: Double = 1.0, val opacity: Double = 1.0,
        val fillRule: FillRule = FillRule.NON_ZERO, val lineCap: String? = null, val lineJoin: String? = null) {
        fun inherit(e: Element): Style {
            val declared = e.getAttribute("style").split(';').mapNotNull { part ->
                part.split(':', limit = 2).takeIf { it.size == 2 }?.let { (k, v) -> k.trim() to v.trim() } }.toMap()
            fun v(name: String) = declared[name] ?: e.getAttribute(name).takeIf { it.isNotEmpty() }
            return Style(
                fill = v("fill") ?: fill, stroke = v("stroke") ?: stroke,
                strokeWidth = v("stroke-width")?.removeSuffix("px")?.toDouble() ?: strokeWidth,
                fillOpacity = v("fill-opacity")?.toDouble() ?: fillOpacity,
                strokeOpacity = v("stroke-opacity")?.toDouble() ?: strokeOpacity,
                // Group opacity composites the group; multiplying it down is exact for non-overlapping shapes.
                opacity = opacity * (v("opacity")?.toDouble() ?: 1.0),
                fillRule = when (v("fill-rule")) { "evenodd" -> FillRule.EVEN_ODD; "nonzero" -> FillRule.NON_ZERO; else -> fillRule },
                lineCap = v("stroke-linecap") ?: lineCap, lineJoin = v("stroke-linejoin") ?: lineJoin)
        }

        /** Paint as 0xRRGGBB composited on white paper by its opacity; null for none. */
        fun paint(value: String, paintOpacity: Double): Int? {
            if (value == "none" || value == "transparent") return null
            require(!value.startsWith("url(")) { "Unsupported SVG paint server $value" }
            val rgb = when (value.lowercase()) {
                "black" -> 0x000000; "white" -> 0xFFFFFF
                else -> { require(value.startsWith("#")) { "Unsupported SVG color $value" }; parseColor(value) }
            }
            val o = (paintOpacity * opacity).coerceIn(0.0, 1.0)
            if (o == 0.0) return null
            fun mix(shift: Int) = (((rgb shr shift) and 0xFF) * o + 255 * (1 - o)).roundToInt() shl shift
            return mix(16) or mix(8) or mix(0)
        }
    }

    /** SVG 1.1 basic shapes as their equivalent path data (SVG 1.1 §9); null for non-shape elements. */
    private fun basicShapeData(e: Element): String? {
        fun n(name: String) = e.getAttribute(name).removeSuffix("px").toDoubleOrNull() ?: 0.0
        return when (e.localName) {
            "path" -> e.getAttribute("d")
            "rect" -> {
                val x = n("x"); val y = n("y"); val w = n("width"); val h = n("height")
                if (w <= 0 || h <= 0) return null
                var rx = e.getAttribute("rx").toDoubleOrNull(); var ry = e.getAttribute("ry").toDoubleOrNull()
                if (rx == null) rx = ry; if (ry == null) ry = rx
                val ax = (rx ?: 0.0).coerceIn(0.0, w / 2); val ay = (ry ?: 0.0).coerceIn(0.0, h / 2)
                if (ax == 0.0 || ay == 0.0) "M$x,$y H${x + w} V${y + h} H$x Z"
                else "M${x + ax},$y H${x + w - ax} A$ax,$ay 0 0 1 ${x + w},${y + ay} V${y + h - ay} " +
                    "A$ax,$ay 0 0 1 ${x + w - ax},${y + h} H${x + ax} A$ax,$ay 0 0 1 $x,${y + h - ay} V${y + ay} A$ax,$ay 0 0 1 ${x + ax},$y Z"
            }
            "circle", "ellipse" -> {
                val cx = n("cx"); val cy = n("cy")
                val rx = if (e.localName == "circle") n("r") else n("rx"); val ry = if (e.localName == "circle") n("r") else n("ry")
                if (rx <= 0 || ry <= 0) return null
                "M${cx + rx},$cy A$rx,$ry 0 1 1 ${cx - rx},$cy A$rx,$ry 0 1 1 ${cx + rx},$cy Z"
            }
            "line" -> "M${n("x1")},${n("y1")} L${n("x2")},${n("y2")}"
            "polyline", "polygon" -> {
                val v = e.getAttribute("points").trim().split(Regex("[\\s,]+")).filter(String::isNotEmpty).map(String::toDouble)
                if (v.size < 4) return null
                "M" + v.chunked(2).joinToString(" L") { "${it[0]},${it[1]}" } + if (e.localName == "polygon") " Z" else ""
            }
            else -> null
        }
    }

    /** Android VectorDrawable XML → flat SVG (pathData, fill/stroke colors, width, cap, join). */
    fun vectorDrawableToSvg(xml: String): String {
        val ns = "http://schemas.android.com/apk/res/android"
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            .parse(xml.byteInputStream())
        val root = doc.documentElement
        fun Element.a(name: String) = getAttributeNS(ns, name).ifEmpty { null }
        fun rgb(argb: String?) = argb?.let { "#" + it.removePrefix("#").takeLast(6) }
        val paths = doc.getElementsByTagName("path")
        val body = (0 until paths.length).joinToString("\n") { i ->
            val p = paths.item(i) as Element
            val attrs = listOfNotNull(
                "d=\"${p.a("pathData")}\"",
                "fill=\"${rgb(p.a("fillColor")) ?: "none"}\"",
                rgb(p.a("strokeColor"))?.let { "stroke=\"$it\"" },
                p.a("strokeWidth")?.let { "stroke-width=\"$it\"" },
                p.a("strokeLineCap")?.let { "stroke-linecap=\"$it\"" },
                p.a("strokeLineJoin")?.let { "stroke-linejoin=\"$it\"" },
            )
            "  <path ${attrs.joinToString(" ")}/>"
        }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ${root.a("viewportWidth")} ${root.a("viewportHeight")}\">\n$body\n</svg>\n"
    }

    /** Nearest Brother/PEC thread by pyembroidery's red-mean distance ([PecThreads.distance]). */
    fun nearestThread(rgb: Int, myThreads: io.github.linker2k.myembro.engine.io.MyThreads = io.github.linker2k.myembro.engine.io.MyThreads()): EmbThread = threadCandidates(rgb, 1, myThreads).first().first

    /** The [count] nearest Brother/PEC threads with their red-mean distance (0 = identical). */
    fun threadCandidates(rgb: Int, count: Int, myThreads: io.github.linker2k.myembro.engine.io.MyThreads = io.github.linker2k.myembro.engine.io.MyThreads()): List<Pair<EmbThread, Int>> =
        myThreads.candidates().map { it to PecThreads.distance(it.color, rgb or (0xFF shl 24)) }
            .sortedBy { it.second }.take(count)

    private val factory = GeometryFactory()

    private fun parseColor(text: String): Int {
        val hex = text.removePrefix("#").let { if (it.length == 3) it.map { c -> "$c$c" }.joinToString("") else it }
        return hex.takeLast(6).toInt(16)
    }

    private fun subpaths(shape: Shape): List<Polyline> = SvgPath.flatten(shape.d, shape.transform, tolerance = 0.05)

    private fun fillGeometry(shape: Shape): Geometry =
        PolygonRegion.fromPaths(subpaths(shape).map { Polyline(it.points, true) }, shape.fillRule).geometry

    private fun strokeGeometry(shape: Shape): Geometry {
        val p = BufferParameters().apply {
            endCapStyle = when (shape.lineCap) { "round" -> BufferParameters.CAP_ROUND; "square" -> BufferParameters.CAP_SQUARE; else -> BufferParameters.CAP_FLAT }
            joinStyle = when (shape.lineJoin) { "round" -> BufferParameters.JOIN_ROUND; "bevel" -> BufferParameters.JOIN_BEVEL; else -> BufferParameters.JOIN_MITRE }
        }
        val lines = subpaths(shape).map { line -> factory.createLineString(line.points.map { Coordinate(it.x, it.y) }.toTypedArray()) }
        return UnaryUnionOp.union(lines.map { org.locationtech.jts.operation.buffer.BufferOp.bufferOp(it, shape.strokeWidth / 2, p) })
    }


    /** Footprints in document order: what each shape covers once sewn (fill area ∪ stroke band). */
    private fun footprint(shape: Shape): Geometry = listOfNotNull(
        shape.fill?.let { fillGeometry(shape) }, shape.stroke?.let { strokeGeometry(shape) }).let { UnaryUnionOp.union(it) }

    /** Everything the art paints, in render's centred mm (same transform as [render] at [widthMm]); measurement use. */
    fun footprintMm(art: Art, widthMm: Double): Geometry {
        val all = UnaryUnionOp.union(art.shapes.map(::footprint))
        val b = all.envelopeInternal
        val scale = widthMm / b.width
        return org.locationtech.jts.geom.util.AffineTransformation.translationInstance(-(b.minX + b.maxX) / 2, -(b.minY + b.maxY) / 2)
            .scale(scale, scale).transform(all)
    }

    /** Same painted envelope used by render, for the shared picture-width policy. */
    fun aspectRatio(art: Art): Double {
        val bounds = UnaryUnionOp.union(art.shapes.map(::footprint)).envelopeInternal
        return bounds.height / bounds.width
    }

    /**
     * [widthMm]: width of the whole picture (every footprint) in mm. Shapes are sewn in document
     * order, so later shapes cover earlier ones: a tatami area is clipped by everything drawn after
     * it, and slivers narrower than the satin minimum are dropped instead of sewn.
     */
    /** [removeOverlaps] false only to measure what overlap removal saves (tests); the app always removes. */
    /** Palette allocation without stitch generation; areas are in source-coordinate square units. */
    fun assignThreads(art: Art, myThreads: MyThreads = art.myThreads): ThreadAssignment.Result =
        ThreadAssignment.assign(art.shapes.flatMap { shape -> listOfNotNull(
            shape.fill?.let { DesignColor(it,fillGeometry(shape).area) },
            shape.stroke?.let { DesignColor(it,strokeGeometry(shape).area) }) },myThreads)

    /**
     * App rendering (user decision 2026-11-23: variable-width satin v4 is the app default). Same as the run126s9
     * measurement: [NarrowSatin.renderSimple] (main render, then the SIMPLE v4 render re-run while its rules — mirror twin,
     * exposed travel, D4 source coverage, mixed space — deny pieces), with captured regions. [render] with its default
     * [NarrowSatin.Experiment.OFF] stays main's path. NarrowSatin keeps per-render state, so renders are serialised.
     */
    fun renderApp(art: Art, widthMm: Double, name: String = "Art",
        regionOverride: ((RegionInput) -> StitchTypeRule.RegionStitches?)? = null,
        hoop: io.github.linker2k.myembro.engine.edit.HoopSpec = io.github.linker2k.myembro.engine.edit.HoopSpec.H100,
        myThreads: MyThreads = art.myThreads): Result = synchronized(NarrowSatin) {
        NarrowSatin.Stats.v3Log.clear()
        NarrowSatin.renderSimple { mode, deny -> NarrowSatin.Stats.reset()
            render(art, widthMm, name = name, regionOverride = regionOverride, captureRegions = true, hoop = hoop,
                myThreads = myThreads, narrowSatin = mode, narrowDeny = deny) }
    }

    fun render(art: Art, widthMm: Double, rules: Rules = Rules(), name: String = "Art", removeOverlaps: Boolean = true,
        regionOverride: ((RegionInput) -> StitchTypeRule.RegionStitches?)? = null,
        captureRegions: Boolean = false, hoop: io.github.linker2k.myembro.engine.edit.HoopSpec = io.github.linker2k.myembro.engine.edit.HoopSpec.H100,
        myThreads: MyThreads = art.myThreads, narrowSatin: NarrowSatin.Experiment = NarrowSatin.Experiment.OFF,
        /** ON only for these shape indices (null = all); used by [NarrowSatin.renderGuarded]. */ narrowShapes: Set<Int>? = null,
        /** Pieces (NarrowSatin.pieceKey) kept on main's path; used by [NarrowSatin.renderSimple]. */ narrowDeny: Set<String> = emptySet()): Result {
        // D10: the experiment's satin width limit (SATIN_ALT_MAXW) replaces 6.0 only on the ON (SIMPLE) path; OFF keeps [rules].
        val activeRules = if (narrowSatin == NarrowSatin.Experiment.ON && NarrowSatin.simpleMode) rules.copy(satinMaxMm = NarrowSatin.satinMaxMm) else rules
        require(widthMm.isFinite() && widthMm > 0)
        val fills = art.shapes.map { shape -> shape.fill?.let { fillGeometry(shape) } }
        val strokes = art.shapes.map { shape -> shape.stroke?.let { strokeGeometry(shape) } }
        val footprints = art.shapes.indices.map { i -> UnaryUnionOp.union(listOfNotNull(fills[i],strokes[i])) }
        val assignment = ThreadAssignment.assign(art.shapes.flatMapIndexed { i,shape -> listOfNotNull(
            shape.fill?.let { DesignColor(it,fills[i]!!.area) },shape.stroke?.let { DesignColor(it,strokes[i]!!.area) }) },myThreads)
        val bounds = UnaryUnionOp.union(footprints).envelopeInternal
        val scale = widthMm / bounds.width
        val cx = (bounds.minX + bounds.maxX) / 2; val cy = (bounds.minY + bounds.maxY) / 2
        // Ink/Stitch works in SVG px; source units → mm (scale) → px, centered on the picture.
        fun px(x: Double, y: Double) = Point(Units.mmToPixels((x - cx) * scale), Units.mmToPixels((y - cy) * scale))
        val groups = ArrayList<StitchGroup>()
        val parts = ArrayList<Part>()
        val ownedGroups = ArrayList<StitchGroup>()
        fun previous() = groups.lastOrNull()?.stitches?.lastOrNull()
        val toMm = org.locationtech.jts.geom.util.AffineTransformation.translationInstance(-cx, -cy).scale(scale, scale)
        var excludedCount = 0
        var tinyOmittedCount = 0
        var regionOrdinal = 0
        var smallRegionOrdinal = 0
        fun boundaryPaths(area: Geometry) = (0 until area.numGeometries).map { area.getGeometryN(it) }.filterIsInstance<Polygon>()
            .flatMap { poly -> (listOf(poly.exteriorRing) + (0 until poly.numInteriorRing).map(poly::getInteriorRingN))
                .map { ring -> Polyline(ring.coordinates.map { MmPoint(it.x, it.y) }, true) } }
        fun tatamiGroups(area: Geometry, thread: EmbThread) = boundaryPaths(area).takeIf { it.isNotEmpty() }?.let { paths ->
            FontTatami.stitchGroups(InkFill(paths, FillRule.EVEN_ODD, thread.color, InkStitchParams(emptyMap())), { q -> px(q.x, q.y) }, emptyMap(), thread, previous())
        }.orEmpty()
        fun outlineGroups(area: Geometry, thread: EmbThread) =
            Stroke(boundaryPaths(area).map { line -> line.points.map { px(it.x, it.y) } }, thread).toStitchGroups(previous())
        /** One region through the shared failure policy (satin → tatami → running → excluded), recorded as a part. */
        fun emit(index: Int, role: String, region: Geometry, thread: EmbThread, w: Double, rgb: Int, preferred: StitchTypeRule.Type,
            satin: () -> List<StitchGroup>, running: () -> List<StitchGroup> = { outlineGroups(region, thread) }, retainedSmall: Boolean = false) {
            val regionId = if(retainedSmall) "small-region-${smallRegionOrdinal++}" else "region-${regionOrdinal++}"
            val localPaths = boundaryPaths(toMm.transform(region)).ifEmpty {
                subpaths(art.shapes[index]).map { line -> Polyline(line.points.map { q ->
                    MmPoint((q.x - cx) * scale, (q.y - cy) * scale)
                }, line.closed) }
            }
            val sourceLines=if(role=="stroke") subpaths(art.shapes[index]) else emptyList()
            val border=SatinCoverage.border(region,sourceLines.isNotEmpty() && sourceLines.all { it.closed })
            val override = regionOverride?.invoke(RegionInput(regionId, localPaths, thread, previous()))
            if (override?.empty == true) {
                parts += Part(index, role, preferred, thread, w, rgb, StitchTypeRule.widths(region, 1 / scale), localPaths, regionId,
                    satinBorder = border, areaMm2 = region.area*scale*scale, empty = true)
                return
            }
            val attempted = override
                ?: if(preferred==StitchTypeRule.Type.RUNNING) SmallRegionStitches.running(running(),hoop)
                else StitchTypeRule.generateRegion(preferred, groups, hoop=hoop, satinRegionMm=toMm.transform(region), satinBorder=border!=SatinCoverage.Border.NONE,
                    satinAbsoluteGap=!(narrowSatin==NarrowSatin.Experiment.ON && NarrowSatin.simpleMode && NarrowSatin.judgeAll && NarrowSatin.gapRatio)) { attempt -> when (attempt) {
                StitchTypeRule.Type.SATIN -> satin()
                StitchTypeRule.Type.TATAMI -> tatamiGroups(region, thread)
                StitchTypeRule.Type.RUNNING -> running()
            } }
            val resolved=if(override==null && attempted.excluded) SmallRegionStitches.running(running(),hoop) else attempted
            if (resolved.excluded) { excludedCount++; if(override==null) tinyOmittedCount++; return }
            if (captureRegions) {
                val tag = "myembro.region:$regionId"
                fun tagged(lock: io.github.linker2k.myembro.engine.inkstitch.stitch_plan.LockStitch?) =
                    io.github.linker2k.myembro.engine.inkstitch.stitch_plan.LockStitch { stitches, position ->
                        (lock ?: io.github.linker2k.myembro.engine.inkstitch.stitch_plan.InkLockStitch()).stitches(stitches, position)
                            .map { it.copy(tags = it.tags + tag) }
                    }
                ownedGroups += resolved.groups.map { it.copy(stitches = it.stitches.map { s -> s.copy(tags = s.tags + tag) },
                    lockStart = tagged(it.lockStart), lockEnd = tagged(it.lockEnd)) }
            }
            groups += resolved.groups
            parts += Part(index, role, resolved.type!!, thread, w, rgb, StitchTypeRule.widths(region, 1 / scale), localPaths, regionId, resolved.coverage, border, region.area*scale*scale)
        }
        /**
         * An area after overlap removal (everything drawn later is cut away, JTS difference): each visible
         * piece is classified by the shared rule. Satin pieces use [RegionSatin] (letter's centerline satin
         * path); narrow regions use existing running outlines rather than being dropped.
         */
        fun area(index: Int, role: String, area: Geometry, thread: EmbThread, w: Double, rgb: Int) {
            val later = footprints.drop(index + 1)
            val visible = if (later.isEmpty() || !removeOverlaps) area else area.difference(UnaryUnionOp.union(later))
            val pieceList = (0 until visible.numGeometries).map { visible.getGeometryN(it) }.filterIsInstance<Polygon>().toMutableList()
            // Stage B (ON + SATIN_ALT_ORDER=1): pieces of one shape do not overlap, so they are sewn nearest-first from the
            // last stitch (order only, no stitch added). Otherwise main's order.
            val reorder = narrowSatin == NarrowSatin.Experiment.ON && NarrowSatin.optimizeOrder && (narrowShapes == null || index in narrowShapes)
            while (pieceList.isNotEmpty()) {
                val piece = if (!reorder) pieceList.removeAt(0) else {
                    val last = previous()
                    val at = if (last == null) 0 else {
                        val p = factory.createPoint(toMm.inverse.transform(Coordinate(Units.pixelsToMm(last.x), Units.pixelsToMm(last.y)), Coordinate()))
                        pieceList.indices.minBy { pieceList[it].distance(p) }
                    }
                    pieceList.removeAt(at)
                }
                val previousType=activeRules.classify(piece,scale)
                val type = SmallRegionStitches.type(StitchTypeRule.maxWidth(piece)*scale,previousType)
                if (narrowSatin == NarrowSatin.Experiment.ON && !NarrowSatin.simpleMode && (narrowShapes == null || index in narrowShapes) && type == StitchTypeRule.Type.TATAMI && regionOverride == null) {
                    val pieceMm = toMm.transform(piece)
                    val split = NarrowSatin.split(pieceMm as Polygon, thread)
                    // Quality rule (user, 2026-11-12): only a new line exposed outside the block is forbidden; travel inside
                    // the piece is allowed. Several tatami remainders or a move that would leave the piece: jump + hand cut,
                    // satin kept (never back to tatami for jumps). allowJumps false = the old stage-3 rule.
                    val wideParts = split?.wideMm?.let { w -> (0 until w.numGeometries).count { w.getGeometryN(it) is Polygon && !w.getGeometryN(it).isEmpty } } ?: 0
                    if (split != null && split.satins.isNotEmpty() && wideParts > 1 && !NarrowSatin.allowJumps) NarrowSatin.Stats.splitUndone++
                    if (split != null && split.satins.isNotEmpty() && (wideParts <= 1 || NarrowSatin.allowJumps)) {
                        var splitJumped = wideParts > 1
                        val back = toMm.inverse
                        val wide = back.transform(split.wideMm)
                        val mark = groups.size; val partMark = parts.size; val ownedMark = ownedGroups.size; val ordinalMark = regionOrdinal
                        for (w2 in (0 until wide.numGeometries).map { wide.getGeometryN(it) }.filterIsInstance<Polygon>()) {
                            val t2 = activeRules.classify(w2, scale)
                            emit(index, role, w2, thread, w, rgb, SmallRegionStitches.type(StitchTypeRule.maxWidth(w2)*scale, t2), satin = {
                                RegionSatin.groups(toMm.transform(w2), { x, y -> Point(Units.mmToPixels(x), Units.mmToPixels(y)) }, thread).orEmpty()
                            }, retainedSmall = t2 == StitchTypeRule.Type.RUNNING)
                        }
                        val left = split.satins.toMutableList()
                        while (left.isNotEmpty()) {
                            val from = previous()
                            val nextSatin = left.minBy { s -> s.groups.first { it.stitches.isNotEmpty() }.stitches.first()
                                .let { if (from == null) 0.0 else kotlin.math.hypot(it.x - from.x, it.y - from.y) } }
                            left.remove(nextSatin)
                            // The first move into the piece is main's own move. Later moves: running travel inside the
                            // piece, else a trim (jump + hand cut); only lines exposed outside the block are forbidden.
                            // Old rule (allowJumps false): undo the split.
                            val made = (if (groups.size == mark) nextSatin.groups else NarrowSatin.travelOrNull(pieceMm, from, nextSatin.groups)
                                ?: if (NarrowSatin.allowJumps) { groups[groups.lastIndex] = groups.last().copy(trimAfter = true)
                                    if (captureRegions && ownedGroups.isNotEmpty()) ownedGroups[ownedGroups.lastIndex] = ownedGroups.last().copy(trimAfter = true)
                                    splitJumped = true; nextSatin.groups } else null) ?: run {
                                NarrowSatin.Stats.splitUndone++
                                // Undo this piece's split output and sew the piece as main does.
                                while (groups.size > mark) groups.removeAt(groups.lastIndex)
                                while (parts.size > partMark) parts.removeAt(parts.lastIndex)
                                while (ownedGroups.size > ownedMark) ownedGroups.removeAt(ownedGroups.lastIndex)
                                regionOrdinal = ordinalMark
                                null
                            } ?: break
                            val src = back.transform(nextSatin.regionMm)
                            val satinId = "region-${regionOrdinal++}"
                            if (captureRegions) {
                                val tag = "myembro.region:$satinId"
                                fun tagged(lock: io.github.linker2k.myembro.engine.inkstitch.stitch_plan.LockStitch?) =
                                    io.github.linker2k.myembro.engine.inkstitch.stitch_plan.LockStitch { stitches, position ->
                                        (lock ?: io.github.linker2k.myembro.engine.inkstitch.stitch_plan.InkLockStitch()).stitches(stitches, position)
                                            .map { it.copy(tags = it.tags + tag) }
                                    }
                                ownedGroups += made.map { g -> g.copy(stitches = g.stitches.map { s -> s.copy(tags = s.tags + tag) },
                                    lockStart = tagged(g.lockStart), lockEnd = tagged(g.lockEnd)) }
                            }
                            groups += made
                            parts += Part(index, role, StitchTypeRule.Type.SATIN, thread, w, rgb, StitchTypeRule.widths(src, 1 / scale),
                                boundaryPaths(nextSatin.regionMm), satinId, null, SatinCoverage.Border.NONE, nextSatin.regionMm.area)
                        }
                        if (left.isEmpty() && groups.size > mark) { if (wideParts > 0) NarrowSatin.Stats.mixedPieces++; if (splitJumped) NarrowSatin.Stats.splitWithJumps++; continue }
                    }
                }
                // SIMPLE v4 (user decision 2026-11-14): every fill region tries the variable-width satin first; a region
                // main would sew as tatami falls back to tatami when SIMPLE does not accept it (generateRegion order).
                val v4 = narrowSatin == NarrowSatin.Experiment.ON && NarrowSatin.simpleMode && NarrowSatin.judgeAll &&
                    (narrowShapes == null || index in narrowShapes) && regionOverride == null && type == StitchTypeRule.Type.TATAMI
                emit(index, role, piece, thread, w, rgb, if (v4) StitchTypeRule.Type.SATIN else type, satin = {
                    val main = { RegionSatin.groups(toMm.transform(piece), { x, y -> Point(Units.mmToPixels(x), Units.mmToPixels(y)) }, thread).orEmpty() }
                    if (narrowSatin == NarrowSatin.Experiment.ON && (narrowShapes == null || index in narrowShapes))
                        NarrowSatin.satinCandidate(NarrowSatin.pieceKey(toMm.transform(piece)) in narrowDeny, { NarrowSatin.whole(toMm.transform(piece), thread, previous()) }, main)
                    else main()
                }, retainedSmall=previousType==StitchTypeRule.Type.RUNNING)
            }
        }
        art.shapes.forEachIndexed { index, shape ->
            shape.fill?.let { rgb ->
                val thread = assignment.threadFor(rgb)
                val region = fills[index]!!
                val w = StitchTypeRule.maxWidth(region) * scale
                if (activeRules.classify(region, scale) != StitchTypeRule.Type.RUNNING) area(index, "fill", region, thread, w, rgb)
                else emit(index, "fill", region, thread, w, rgb, StitchTypeRule.Type.RUNNING, satin = { emptyList() },
                    running = { Stroke(subpaths(shape).map { it.points.map { q -> px(q.x, q.y) } }, thread).toStitchGroups(previous()) })
            }
            shape.stroke?.let { rgb ->
                val thread = assignment.threadFor(rgb)
                val w = shape.strokeWidth * scale
                val band = strokes[index]!!
                // The stroke's band is the region: bends widen its maximum, so a 6.5mm arch line is tatami.
                when (val type = activeRules.classify(band, scale)) {
                    StitchTypeRule.Type.TATAMI -> area(index, "stroke", band, thread, w, rgb)
                    else -> emit(index, "stroke", band, thread, w, rgb, type, satin = {
                        val made = ArrayList<StitchGroup>()
                        for (line in subpaths(shape)) {
                            val section = requireNotNull(StrokeToSatin.convertPathToSatin(line.points.map { px(it.x, it.y) },
                                Units.mmToPixels(w), StrokeToSatin.Style.fromSvg(shape.lineJoin)))
                            made += section.column(io.github.linker2k.myembro.engine.inkstitch.elements.SatinUnderlayPolicy.withDefault(SatinParameters(), w), thread).toStitchGroups(made.lastOrNull()?.stitches?.lastOrNull() ?: previous())
                        }
                        made
                    }, running = { Stroke(subpaths(shape).map { it.points.map { q -> px(q.x, q.y) } }, thread).toStitchGroups(previous()) })
                }
            }
        }
        // ON only (user rule 2026-11-12: no new line exposed outside the block): the stitch plan sews same-colour moves
        // shorter than collapse_len (3.0mm) instead of jumping. ON changes piece ends, so such a move may now cross empty
        // space; trim before it (jump + hand cut) when its straight line leaves every footprint + SatinCoverage 0.27mm.
        if (narrowSatin == NarrowSatin.Experiment.ON) {
            val block = toMm.transform(UnaryUnionOp.union(footprints)).buffer(SatinCoverage.allowedDistanceMm)
            fun fix(list: MutableList<StitchGroup>) {
                for (k in 0 until list.size - 1) {
                    val a = list[k]; val b = list[k + 1]
                    if (a.trimAfter || a.color != b.color) continue
                    val p = a.stitches.lastOrNull() ?: continue; val q = b.stitches.firstOrNull() ?: continue
                    val d = kotlin.math.hypot(p.x - q.x, p.y - q.y)
                    if (d < Units.mmToPixels(0.1) || d >= Units.mmToPixels(3.0)) continue
                    val line = factory.createLineString(arrayOf(Coordinate(Units.pixelsToMm(p.x), Units.pixelsToMm(p.y)), Coordinate(Units.pixelsToMm(q.x), Units.pixelsToMm(q.y))))
                    if (!block.covers(line)) list[k] = a.copy(trimAfter = true)
                }
            }
            fix(groups); if (captureRegions) fix(ownedGroups)
            if (NarrowSatin.simpleMode) {
                // SIMPLE (user rule 2026-11-12): a needle-down move between groups is allowed only where later same-colour
                // stitches cover it (within SatinCoverage 0.27mm); otherwise trim (jump + hand cut).
                fun cover(list: MutableList<StitchGroup>) {
                    fun mm(x: io.github.linker2k.myembro.engine.inkstitch.stitch_plan.Stitch) = Coordinate(Units.pixelsToMm(x.x), Units.pixelsToMm(x.y))
                    val tree = org.locationtech.jts.index.strtree.STRtree()
                    list.forEachIndexed { gi, g -> g.stitches.zipWithNext().forEach { (x, y) -> if (!y.jump) {
                        val l = factory.createLineString(arrayOf(mm(x), mm(y))); tree.insert(l.envelopeInternal, gi to l) } } }
                    for (k in 0 until list.size - 1) {
                        val a = list[k]; val b = list[k + 1]
                        if (a.trimAfter || a.color != b.color) continue
                        // Only moves that touch our variable-width satin (manager decision 2026-11-12); others as OFF.
                        if (a.stitches.none { "myembro.satin" in it.tags } && b.stitches.none { "myembro.satin" in it.tags }) continue
                        val p = a.stitches.lastOrNull() ?: continue; val q = b.stitches.firstOrNull() ?: continue
                        val d = kotlin.math.hypot(p.x - q.x, p.y - q.y)
                        if (d < Units.mmToPixels(0.1) || d >= Units.mmToPixels(3.0)) continue
                        val move = factory.createLineString(arrayOf(mm(p), mm(q)))
                        val env = org.locationtech.jts.geom.Envelope(move.envelopeInternal).apply { expandBy(SatinCoverage.allowedDistanceMm) }
                        @Suppress("UNCHECKED_CAST")
                        val later = (tree.query(env) as List<Pair<Int, org.locationtech.jts.geom.LineString>>)
                            .filter { (gi, _) -> gi > k && list[gi].color == a.color }.map { it.second }
                        val covered = later.isNotEmpty() && factory.createMultiLineString(later.toTypedArray()).buffer(SatinCoverage.allowedDistanceMm).covers(move)
                        if (!covered) list[k] = a.copy(trimAfter = true)
                    }
                }
                cover(groups); if (captureRegions) cover(ownedGroups)
            }
        }
        NarrowSatin.lastGroups = groups.toList()
        // Same finishing as Ink/Stitch lettering: locks at thread boundaries, no zero-length motions.
        val owners = mutableListOf<String?>()
        val pattern = if (groups.isEmpty()) EmbPattern(emptyList(), emptyList()) else GeneratedPatternProcessor.fromGroups(if (captureRegions) ownedGroups else groups,
            collapse_len = 3.0, min_stitch_len = .1, pecJumpTrims = true, lockAtThreadBoundaries = true, omitZeroLengthMotions = true, stitchOwners = owners)
        return Result(EmbPattern(pattern.stitches, pattern.threads, pattern.metadata + mapOf("name" to name,
            "myembro.excluded_regions" to excludedCount.toString(), "myembro.tiny_regions_omitted" to tinyOmittedCount.toString()), pattern.warnings + assignment.warnings.map { it.message }), parts, scale, excludedCount, if (captureRegions) RegionOrderPatterns.split(pattern, owners, parts.associate { it.regionId to it.thread }) else emptyMap(), 0, tinyOmittedCount)
    }
}
