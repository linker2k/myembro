// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.linker2k.myembro.engine.inkstitch.svg

import io.github.linker2k.myembro.engine.edit.HoopSpec
import io.github.linker2k.myembro.engine.geometry.FillRule
import io.github.linker2k.myembro.engine.geometry.PolygonRegion
import io.github.linker2k.myembro.engine.io.*
import io.github.linker2k.myembro.engine.model.Command
import io.github.linker2k.myembro.engine.model.EmbPattern
import io.github.linker2k.myembro.engine.render.realistic.*
import io.github.linker2k.myembro.engine.sewout.*
import kotlinx.serialization.json.*
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.LineString
import org.locationtech.jts.operation.union.UnaryUnionOp
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlin.math.min

/**
 * exp/satin-alt offline measurement: each case rendered with [NarrowSatin.Experiment.OFF] and ON.
 * args: <sample-svg-dir> <out-dir> <id,...>. A case "c29-dark58" = c29-mandala-lotus darkest fill only, 58mm.
 * All metrics are computed on the app's own EmbPattern (local 0.1mm) and on the checked PES report.
 */
object SatinAltMeasure {
    private val factory = GeometryFactory()
    /** 0.4mm thread line (half-width 0.2mm), the task's satin-area unit. */
    private const val THREAD_HALF_MM = 0.2

    private fun png(pattern: EmbPattern, file: File) {
        val edge = 108 * 16
        val segments = PatternThreadSegments.from(pattern, -40.0, -40.0).toList()
        val pixels = RealisticThreadRenderer.render(edge, edge, FixedRealisticPreview.dpi, segments,
            io.github.linker2k.myembro.engine.render.realistic.RealisticThreadRendererTest().rasterizer, pixelsPerSvgUnit = FixedRealisticPreview.svgScale)
        val image = BufferedImage(edge, edge, BufferedImage.TYPE_INT_RGB)
        image.setRGB(0, 0, edge, edge, pixels, 0, edge)
        ImageIO.write(image, "png", file)
    }

    private fun needleLines(p: EmbPattern): List<LineString> {
        val lines = ArrayList<LineString>(); var prev: Coordinate? = null
        for (s in p.stitches) {
            val c = Coordinate(s.x / 10.0, s.y / 10.0)
            when (s.command) {
                Command.STITCH -> { prev?.let { if (!it.equals2D(c)) lines += factory.createLineString(arrayOf(it, c)) }; prev = c }
                Command.JUMP -> prev = c
                else -> prev = null
            }
        }
        return lines
    }

    /** Union of line buffers in chunks of 2000 segments (one whole-design buffer ran out of 3g heap). */
    private fun buffered(lines: List<LineString>, d: Double): org.locationtech.jts.geom.Geometry =
        if (lines.isEmpty()) factory.createPolygon()
        else UnaryUnionOp.union(lines.chunked(2000).map { factory.createMultiLineString(it.toTypedArray()).buffer(d) })
    private fun diff(a: org.locationtech.jts.geom.Geometry, b: org.locationtech.jts.geom.Geometry) =
        org.locationtech.jts.operation.overlayng.OverlayNGRobust.overlay(a, b, org.locationtech.jts.operation.overlayng.OverlayNG.DIFFERENCE)
    private fun threadArea(lines: List<LineString>) = buffered(lines, THREAD_HALF_MM)
    /** Same definition as SatinCoverage.uncoveredAreaMm2 (finished needle segments, round-cap buffer), chunked. */
    private fun uncovered(region: org.locationtech.jts.geom.Geometry, lines: List<LineString>): Double {
        var left = polygonal(region, "uncovered region")
        for (c in lines.chunked(2000)) left = polygonal(diff(left, polygonal(factory.createMultiLineString(c.toTypedArray()).buffer(SatinCoverage.allowedDistanceMm), "uncovered buffer")), "uncovered left")
        return left.area
    }
    /** Area parts only: OverlayNG refuses mixed-dimension input (45-milk-carton); lines/points have no area, so the measured area is unchanged. */
    private fun polygonal(g: org.locationtech.jts.geom.Geometry, what: String): org.locationtech.jts.geom.Geometry {
        if (g is org.locationtech.jts.geom.Polygonal) return g
        val parts = (0 until g.numGeometries).map(g::getGeometryN)
        val keep = parts.filterIsInstance<org.locationtech.jts.geom.Polygonal>()
        System.err.println("polygonal($what): ${g.geometryType} with ${parts.groupingBy { it.geometryType }.eachCount()}, kept ${keep.size}")
        return UnaryUnionOp.union(keep.map { it as org.locationtech.jts.geom.Geometry }) ?: factory.createPolygon()
    }

    /** Needle segment lengths in mm (STITCH→STITCH and JUMP-end→STITCH, zero-length excluded, as [needleLines]). */
    private fun lengthStats(lines: List<LineString>): JsonObject {
        val l = lines.map { it.length }.sorted()
        return buildJsonObject {
            put("n", l.size); put("lt05", l.count { it < 0.5 }); put("lt1", l.count { it < 1.0 })
            put("median_mm", "%.3f".format(l.getOrElse(l.size / 2) { 0.0 }).toDouble()); put("max_mm", "%.3f".format(l.lastOrNull() ?: 0.0).toDouble())
        }
    }

    /**
     * SATIN_ALT_PIECES=1 (D10 MAXW sweep / step 4 metrics, measurement only): <key>-<mode>.pieces.json with the whole
     * design's needle-length stats, satin-only stats, and one row per part (key, method, colour, area, max width =
     * 2 × inscribed radius, own needle-length stats, bbox mm). ON: crops <key>-ON-wide-<n>.png of the satin parts wider
     * than 6.0mm (StitchTypeRule.SATIN_MAX_MM), widest 3, only that part's stitches at 16px/mm, bbox ± 40px, cyan outline.
     */
    /**
     * SATIN_ALT_TAGLOG=1: one line per needle segment of r (STITCH→STITCH, JUMP end→STITCH, zero length excluded):
     * length mm, segment kind, method of the c part holding the midpoint, midpoint distance to that part's outline mm.
     * kind: lock if either end is a lock stitch; row_link = fill row end → next row start (same pass); else the end
     * stitch's MeasureTags kind (fill_top:row / fill_top:travel / fill_underlay:… / satin_top / running / inserted …).
     */
    private fun writeSegs(key: String, mode: NarrowSatin.Experiment, r: VectorArt.Result, c: VectorArt.Result, kinds: List<String>, out: File) {
        val st = r.pattern.stitches
        val f = File(out, "$key-${mode.name}.segs.tsv"); require(!f.exists()) { "refusing to overwrite $f" }
        if (kinds.size != st.size) { f.writeText("# kinds ${kinds.size} != stitches ${st.size}\n"); return }
        val parts = c.parts.filter { it.paths.isNotEmpty() }.map { it to PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry }.filter { !it.second.isEmpty }
            .map { (p, g) -> Triple(p.method?.name ?: "NONE", g, org.locationtech.jts.algorithm.locate.IndexedPointInAreaLocator(g)) to
                org.locationtech.jts.operation.distance.IndexedFacetDistance(g.boundary) }
        val sb = StringBuilder("len_mm\tkind\tmethod\tedge_mm\n")
        var prev = -1
        for (i in st.indices) {
            val s = st[i]
            when (s.command) {
                Command.STITCH -> if (prev >= 0 && (st[prev].x != s.x || st[prev].y != s.y)) {
                    val a = st[prev]; val len = hypot((s.x - a.x).toDouble(), (s.y - a.y).toDouble()) / 10
                    val k0 = kinds[prev]; val k1 = kinds[i]
                    val kind = when {
                        k0 == "lock" || k1 == "lock" -> "lock"
                        k0.endsWith(":row_end") && k1.endsWith(":row_start") -> k1.substringBefore(":") + ":row_link"
                        else -> k1
                    }
                    val mid = Coordinate((a.x + s.x) / 20.0, (a.y + s.y) / 20.0)
                    val hit = parts.firstOrNull { (t, _) -> t.second.envelopeInternal.contains(mid) && t.third.locate(mid) != org.locationtech.jts.geom.Location.EXTERIOR }
                    val edge = hit?.second?.distance(factory.createPoint(mid))
                    sb.append(String.format(java.util.Locale.ROOT, "%.4f\t%s\t%s\t%s\n", len, kind, hit?.first?.first ?: "-", edge?.let { String.format(java.util.Locale.ROOT, "%.3f", it) } ?: ""))
                    prev = i
                } else prev = i
                Command.JUMP -> prev = i
                else -> prev = -1
            }
        }
        f.writeText(sb.toString())
    }

    private fun writePieces(key: String, mode: NarrowSatin.Experiment, r: VectorArt.Result, c: VectorArt.Result, out: File) {
        val parts = c.parts.filter { it.paths.isNotEmpty() }.map { it to PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry }.filter { !it.second.isEmpty }
        val satinLines = parts.filter { it.first.method == StitchTypeRule.Type.SATIN }.flatMap { (p, _) -> c.regionPatterns[p.regionId]?.let(::needleLines).orEmpty() }
        val minXu = r.pattern.stitches.minOf { it.x }.toDouble(); val minYu = r.pattern.stitches.minOf { it.y }.toDouble()
        val rows = parts.map { (p, g) ->
            val e = g.envelopeInternal
            buildJsonObject {
                put("key", NarrowSatin.pieceKey(g)); put("region", p.regionId); put("method", p.method?.name ?: "NONE")
                put("color", "%06x".format(p.thread.color and 0xFFFFFF)); put("area", "%.3f".format(g.area).toDouble())
                put("max_width_mm", "%.3f".format(StitchTypeRule.maxWidth(g)).toDouble())
                put("bbox_mm", JsonArray(listOf(e.minX, e.minY, e.maxX, e.maxY).map { JsonPrimitive("%.2f".format(it).toDouble()) }))
                put("stats", lengthStats(c.regionPatterns[p.regionId]?.let(::needleLines).orEmpty()))
            }
        }
        val wide = if (mode != NarrowSatin.Experiment.ON) emptyList() else parts.filter { it.first.method == StitchTypeRule.Type.SATIN }
            .map { Triple(it.first, it.second, StitchTypeRule.maxWidth(it.second)) }.filter { it.third > StitchTypeRule.SATIN_MAX_MM }.sortedByDescending { it.third }
        val crops = wide.take(3).mapIndexedNotNull { n, (p, g, w) ->
            val pat = c.regionPatterns[p.regionId] ?: return@mapIndexedNotNull null
            val e = g.envelopeInternal
            // px = (mm − ON minimum + 4) × 16 (ON frame; the run's PES has the same frame shifted by 4mm).
            fun px(v: Double, mu: Double) = (v - mu / 10.0 + 4.0) * 16
            val x0 = kotlin.math.floor(px(e.minX, minXu)).toInt() - 40; val y0 = kotlin.math.floor(px(e.minY, minYu)).toInt() - 40
            val w0 = kotlin.math.ceil(px(e.maxX, minXu)).toInt() + 40 - x0; val h0 = kotlin.math.ceil(px(e.maxY, minYu)).toInt() + 40 - y0
            val segs = PatternThreadSegments.from(pat, minXu - 40.0 + x0 / 1.6, minYu - 40.0 + y0 / 1.6).toList()
            val pixels = RealisticThreadRenderer.render(w0, h0, FixedRealisticPreview.dpi, segs,
                io.github.linker2k.myembro.engine.render.realistic.RealisticThreadRendererTest().rasterizer, pixelsPerSvgUnit = FixedRealisticPreview.svgScale)
            val img = BufferedImage(w0, h0, BufferedImage.TYPE_INT_RGB); img.setRGB(0, 0, w0, h0, pixels, 0, w0)
            val g2 = img.createGraphics(); g2.color = java.awt.Color.CYAN; g2.stroke = java.awt.BasicStroke(1.5f)
            g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
            for (i in 0 until g.numGeometries) { val poly = g.getGeometryN(i) as? org.locationtech.jts.geom.Polygon ?: continue
                for (ring in listOf(poly.exteriorRing) + (0 until poly.numInteriorRing).map(poly::getInteriorRingN)) {
                    val path = java.awt.geom.Path2D.Double(); ring.coordinates.forEachIndexed { k, q ->
                        val x = px(q.x, minXu) - x0; val y = px(q.y, minYu) - y0; if (k == 0) path.moveTo(x, y) else path.lineTo(x, y) }
                    g2.draw(path) } }
            g2.dispose()
            val f = File(out, "$key-ON-wide-$n.png"); if (!f.exists()) ImageIO.write(img, "png", f)
            buildJsonObject { put("png", f.name); put("key", NarrowSatin.pieceKey(g)); put("max_width_mm", "%.3f".format(w).toDouble())
                put("px", "%.1f".format(px(g.centroid.x, minXu)).toDouble()); put("py", "%.1f".format(px(g.centroid.y, minYu)).toDouble())
                put("png_origin_px", JsonArray(listOf(JsonPrimitive(x0), JsonPrimitive(y0)))) }
        }
        File(out, "$key-${mode.name}.pieces.json").writeText(buildJsonObject {
            put("id", key); put("mode", mode.name); put("satin_max_mm", NarrowSatin.satinMaxMm); put("split", NarrowSatin.split); put("gap_ratio", NarrowSatin.gapRatio)
            put("frame_min_u", JsonArray(listOf(JsonPrimitive(minXu), JsonPrimitive(minYu))))
            put("all", lengthStats(needleLines(r.pattern))); put("satin", lengthStats(satinLines))
            put("wide_satin", wide.size); put("crops", JsonArray(crops)); put("parts", JsonArray(rows))
            // SATIN_ALT_CAPTUREREJ=1: every SIMPLE attempt (key → status, reasons); v3Log = renderSimple denials.
            put("attempts", JsonArray(NarrowSatin.Stats.attempts.entries.sortedBy { it.key }.map { (k, v) -> buildJsonObject {
                put("key", k); put("status", v.substringBefore("\t")); put("reason", v.substringAfter("\t", "")) } }))
            put("v3_log", JsonArray(NarrowSatin.Stats.v3Log.map(::JsonPrimitive)))
            put("len_log", JsonArray(NarrowSatin.Stats.lenLog.map(::JsonPrimitive)))
        }.toString() + "\n")
    }

    /** Sample design as the measurement renders it: (art, width mm, hoop); c29-dark58 = c29's darkest fill colour at 58mm. */
    fun loadDesign(input: File, key: String, manifest: List<JsonObject>, catalog: List<JsonObject>): Triple<VectorArt.Art, Double, HoopSpec> {
        val id = if (key == "c29-dark58") "c29-mandala-lotus" else key
        val entry = catalog.first { it.getValue("id").jsonPrimitive.content == id }
        val sample = manifest.first { it.getValue("file") == entry.getValue("file") }
        var art = VectorArt.parseSvg(File(input, "$id.svg").readText())
        var fit = sample.getValue("fitMm").jsonArray.map { it.jsonPrimitive.double }
        if (key == "c29-dark58") {
            // Darkest fill colour only (luma), at 58mm.
            val dark = art.shapes.mapNotNull { it.fill }.minBy { (it shr 16 and 255) * 299 + (it shr 8 and 255) * 587 + (it and 255) * 114 }
            art = art.copy(shapes = art.shapes.filter { it.fill == dark }.map { it.copy(stroke = null) }); fit = listOf(58.0, 58.0)
        }
        val width = min(fit[0], fit[1] / VectorArt.aspectRatio(art))
        val hoop = mapOf(listOf(100, 100) to HoopSpec.H100, listOf(130, 180) to HoopSpec.H130x180)
            .getValue(entry.getValue("hoopMm").jsonArray.map { it.jsonPrimitive.int })
        return Triple(art, width, hoop)
    }

    fun metrics(result: VectorArt.Result, captured: VectorArt.Result, hoop: HoopSpec): JsonObject {
        val p = result.pattern
        // Same-colour moves: a stitch run ends at JUMP/TRIM; the next stitch in the same thread starts a new one.
        var jumps = 0; var jumpLen = 0.0; var trims = 0; var runs = 0; var short = 0; var stitches = 0
        var last: io.github.linker2k.myembro.engine.model.Stitch? = null; var moving = false; var trimmed = false
        val cells = HashMap<Long, Int>()
        for (s in p.stitches) when (s.command) {
            Command.STITCH -> {
                stitches++
                val k = Math.floorDiv(s.x, 5).toLong() shl 32 or (Math.floorDiv(s.y, 5).toLong() and 0xffffffffL)
                cells.merge(k, 1, Int::plus)
                if (last == null || trimmed) runs++
                if (moving && last != null) { jumps++; jumpLen += hypot((s.x - last.x).toDouble(), (s.y - last.y).toDouble()) / 10 }
                else if (last != null && !trimmed) { val d = hypot((s.x - last.x).toDouble(), (s.y - last.y).toDouble()); if (d > 0 && d < 5) short++ }
                moving = false; trimmed = false; last = s
            }
            Command.JUMP -> moving = true
            Command.TRIM -> { trims++; trimmed = true }
            Command.COLOR_CHANGE -> { trimmed = true; moving = false }
            else -> {}
        }
        val footprint = UnaryUnionOp.union(result.parts.filter { it.paths.isNotEmpty() }.map {
            PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry }).let { g -> UnaryUnionOp.union((0 until g.numGeometries).map(g::getGeometryN).filter { it is org.locationtech.jts.geom.Polygonal }) ?: factory.createPolygon() }
        val lines = needleLines(p)
        val thread = threadArea(lines)
        val outside = diff(thread, footprint.buffer(THREAD_HALF_MM)).area // beyond the edge stitch's own half-width
        val uncovered = uncovered(footprint, lines)
        val satinIds = captured.parts.filter { it.method == StitchTypeRule.Type.SATIN }.map { it.regionId }.toSet()
        val satinArea = threadArea(satinIds.flatMap { id -> captured.regionPatterns[id]?.let(::needleLines).orEmpty() }).let { org.locationtech.jts.operation.overlayng.OverlayNGRobust.overlay(it, thread, org.locationtech.jts.operation.overlayng.OverlayNG.INTERSECTION) }.area
        val checked = runCatching { PesWriter.writeChecked(p, PesWriteSettings(hoop = hoop), origin = DesignOrigin.APP_GENERATED) }
        val bytes = checked.getOrNull()?.bytes ?: PesWriter.write(PesWriter.prepareForOutput(p), PesWriteSettings(hoop = HoopSpec.H130x180))
        val report = checked.getOrNull()?.report ?: SewoutCheck.checkPes(bytes, options = SewoutOptions(hoop = hoop, origin = DesignOrigin.APP_GENERATED))
        // Mirror pairs about x = 0 (designs are centred): centroids within 0.5mm after mirroring, areas within 5%
        // (measurement-only tolerances). A pair matches when both parts got the same stitch type.
        val shapes = result.parts.filter { it.paths.isNotEmpty() }.map { it to PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry }.filter { (_, g) -> !g.isEmpty && g.area > 0 }
            .map { (part, g) -> Triple(part, g.centroid.coordinate, g.area) }
        var mirrorPairs = 0; var mirrorSame = 0
        for ((part, c, area) in shapes) if (c.x > 0.5) {
            val twin = shapes.filter { (_, d, a2) -> hypot(d.x + c.x, d.y - c.y) < 0.5 && kotlin.math.abs(a2 - area) < 0.05 * area }
                .minByOrNull { (_, d, _) -> hypot(d.x + c.x, d.y - c.y) } ?: continue
            mirrorPairs++; if (twin.first.method == part.method) mirrorSame++
        }
        return buildJsonObject {
            put("mirror_pairs", mirrorPairs); put("mirror_same", mirrorSame)
            put("stitches", stitches); put("same_color_jumps", jumps); put("jump_len_mm", "%.1f".format(jumpLen).toDouble())
            put("trims", trims); put("lock_sites", runs * 2 - 0)
            put("satin_parts", result.parts.count { it.method == StitchTypeRule.Type.SATIN })
            put("satin_area_mm2", "%.1f".format(satinArea).toDouble()); put("thread_area_mm2", "%.1f".format(thread.area).toDouble())
            put("short_lt_05mm", short); put("outside_mm2", "%.2f".format(outside).toDouble()); put("uncovered_mm2", "%.2f".format(uncovered).toDouble())
            // SewoutCheck definition (4 half-cell phases); the old single-grid value is kept as cell05_single for reference.
            put("cell05_max", report.statistics.peakCellPenetrations); put("cell05_single", cells.values.maxOrNull() ?: 0)
            put("blockers", report.severityCounts[Severity.BLOCKER] ?: 0)
            put("blocking_codes", JsonArray(report.findings.filter { it.severity == Severity.BLOCKER }.map { JsonPrimitive(it.code.toString()) }.distinct()))
        }
    }

    private class Case(val art: VectorArt.Art, val width: Double, val hoop: HoopSpec)
    private fun loadCase(input: File, key: String): Case {
        val manifest = Json.parseToJsonElement(File("app/src/main/assets/samples/manifest.json").readText())
            .jsonObject.getValue("samples").jsonArray.map { it.jsonObject }
        val catalog = Json.parseToJsonElement(File("tools/samples/catalog.json").readText()).jsonObject.getValue("designs").jsonArray.map { it.jsonObject }
        val id = if (key == "c29-dark58") "c29-mandala-lotus" else key
        val entry = catalog.first { it.getValue("id").jsonPrimitive.content == id }
        val sample = manifest.first { it.getValue("file") == entry.getValue("file") }
        var art = VectorArt.parseSvg(File(input, "$id.svg").readText())
        var fit = sample.getValue("fitMm").jsonArray.map { it.jsonPrimitive.double }
        if (key == "c29-dark58") {
            val dark = art.shapes.mapNotNull { it.fill }.minBy { (it shr 16 and 255) * 299 + (it shr 8 and 255) * 587 + (it and 255) * 114 }
            art = art.copy(shapes = art.shapes.filter { it.fill == dark }.map { it.copy(stroke = null) }); fit = listOf(58.0, 58.0)
        }
        val hoop = mapOf(listOf(100, 100) to HoopSpec.H100, listOf(130, 180) to HoopSpec.H130x180)
            .getValue(entry.getValue("hoopMm").jsonArray.map { it.jsonPrimitive.int })
        return Case(art, min(fit[0], fit[1] / VectorArt.aspectRatio(art)), hoop)
    }

    /**
     * Why ON adds same-colour jumps. Pieces = OFF parts (whole visible pieces). Each jump's ends are mapped to pieces;
     * ON jumps not matched by an OFF jump with the same piece pair are classified: WITHIN (same piece: split/route
     * inside a piece), ENDPOINT (OFF moved between the same two pieces without a jump: a changed piece end/start turned
     * a short stitched move into a jump), ORDER (OFF never moved directly between these pieces). <out>/<id>.jumps.json.
     */
    private fun jumpCheck(input: File, out: File, ids: List<String>) {
        out.mkdirs()
        for (key in ids) {
            val c = loadCase(input, key)
            val off = VectorArt.render(c.art, c.width, name = key, hoop = c.hoop)
            NarrowSatin.Stats.reset()
            val on = VectorArt.render(c.art, c.width, name = key, hoop = c.hoop, narrowSatin = NarrowSatin.Experiment.ON)
            val mixed = NarrowSatin.Stats.mixedPieces
            val pieces = off.parts.filter { it.paths.isNotEmpty() }.map { PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry }
            val tree = org.locationtech.jts.index.strtree.STRtree().apply { pieces.forEachIndexed { i, g -> if (!g.isEmpty) insert(g.envelopeInternal.apply { expandBy(1.0) }, i) } }
            fun piece(c: Coordinate): Int {
                val pt = factory.createPoint(c)
                @Suppress("UNCHECKED_CAST") val near = tree.query(org.locationtech.jts.geom.Envelope(c)) as List<Int>
                return near.minByOrNull { pieces[it].distance(pt) }?.takeIf { pieces[it].distance(pt) <= 1.0 } ?: -1
            }
            fun jumps(r: VectorArt.Result) = NarrowSatin.sameColorJumps(r.pattern).map { (a, b) -> piece(a) to piece(b) }
            val offJ = jumps(off).groupingBy { it }.eachCount().toMutableMap()
            val onJ = jumps(on)
            // OFF stitched (no jump) moves between different pieces.
            val stitched = HashSet<Pair<Int, Int>>(); var prev: Int? = null
            for (st in off.pattern.stitches) when (st.command) {
                Command.STITCH -> { val k = piece(Coordinate(st.x / 10.0, st.y / 10.0)); if (prev != null && prev != k && k >= 0) stitched += prev!! to k; if (k >= 0) prev = k }
                else -> prev = null
            }
            var within = 0; var endpoint = 0; var order = 0; var matched = 0
            for (j in onJ) {
                val left = offJ[j] ?: 0
                if (left > 0) { offJ[j] = left - 1; matched++; continue }
                when { j.first == j.second -> within++; j in stitched -> endpoint++; else -> order++ }
            }
            val removed = offJ.values.sum()
            val row = buildJsonObject {
                put("id", key); put("off_jumps", jumps(off).size); put("on_jumps", onJ.size); put("matched", matched)
                put("on_extra_within", within); put("on_extra_endpoint", endpoint); put("on_extra_order", order)
                put("off_jumps_removed", removed); put("mixed_pieces", mixed)
            }
            File(out, "$key.jumps.json").writeText(row.toString() + "\n"); println("JUMPS $row"); System.out.flush()
        }
    }

    /**
     * Stage 8 measurement (user 11-14), no rule change. Per case writes <out>/<id>.cov.json (skips existing):
     * (A) coverage of a piece = area(piece ∩ thread area of that piece's own stitches, 0.2mm half-width) ÷ piece area,
     *     for every OFF TATAMI piece and for every v2 SATIN piece that was TATAMI under OFF (centroid < 0.3mm, area ±5%);
     * (B) v2 connected spaces: same thread colour, pieces within SatinCoverage.allowedDistanceMm, SATIN/TATAMI mix.
     * v2 = SIMPLE + SIMPLEGUARD (env SATIN_ALT_SIMPLE=1), the run126s3 setting.
     */
    private fun coverage(input: File, out: File, ids: List<String>) {
        out.mkdirs()
        for (key in ids) {
            val done = File(out, "$key.cov4.json"); if (done.isFile) { println("SKIP $key"); continue }
            val c = loadCase(input, key)
            val off = VectorArt.render(c.art, c.width, name = key, hoop = c.hoop, captureRegions = true)
            var denied: Set<String> = emptySet()
            // Engine view, accumulated over the renderSimple rounds: SIMPLE coverage per piece and the last pieceLog line.
            val engCov = HashMap<String, Double>(); val engLog = LinkedHashMap<String, List<String>>()
            fun keep() { engCov.putAll(NarrowSatin.Stats.pieceCoverage)
                NarrowSatin.Stats.pieceLog.toList().map { it.split("\t") }.forEach { engLog["%.2f,%.2f,%.1f".format(it[0].toDouble(), it[1].toDouble(), it[2].toDouble())] = it } }
            NarrowSatin.Stats.v3Log.clear()
            NarrowSatin.renderSimple { m, deny -> keep(); NarrowSatin.Stats.reset(); denied = deny.toSet()
                VectorArt.render(c.art, c.width, name = key, hoop = c.hoop, narrowSatin = m, narrowDeny = deny, captureRegions = true) }
            keep(); NarrowSatin.Stats.reset()
            val v3Deny = NarrowSatin.Stats.v3Log.toList().map { it.split("\t") }.associate { it[1] to it[0] }
            val v2 = VectorArt.render(c.art, c.width, name = key, hoop = c.hoop, narrowSatin = NarrowSatin.Experiment.ON, narrowDeny = denied, captureRegions = true)
            val minX = v2.pattern.stitches.minOf { it.x } / 10.0; val minY = v2.pattern.stitches.minOf { it.y } / 10.0
            fun px(v: Double, m: Double) = (v - m + 4.0) * 16
            data class P(val part: VectorArt.Part, val g: org.locationtech.jts.geom.Geometry)
            fun pieces(r: VectorArt.Result) = r.parts.filter { it.paths.isNotEmpty() && it.method != StitchTypeRule.Type.RUNNING }
                .map { P(it, PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry) }.filter { !it.g.isEmpty && it.g.area > 0 }
            fun cov(r: VectorArt.Result, p: P): Double {
                val lines = r.regionPatterns[p.part.regionId]?.let(::needleLines).orEmpty()
                if (lines.isEmpty()) return 0.0
                return org.locationtech.jts.operation.overlayng.OverlayNGRobust.overlay(p.g, threadArea(lines), org.locationtech.jts.operation.overlayng.OverlayNG.INTERSECTION).area / p.g.area
            }
            val offP = pieces(off); val v2P = pieces(v2)
            fun row(r: VectorArt.Result, p: P) = buildJsonObject {
                val e = p.g.envelopeInternal; val cc = p.g.centroid.coordinate
                put("area", "%.2f".format(p.g.area).toDouble()); put("cov", "%.4f".format(cov(r, p)).toDouble())
                put("color", "%06x".format(p.part.thread.color and 0xFFFFFF))
                put("px", "%.0f".format(px(cc.x, minX)).toDouble()); put("py", "%.0f".format(px(cc.y, minY)).toDouble())
                put("bbox_px", JsonArray(listOf(px(e.minX, minX), px(e.minY, minY), px(e.maxX, minX), px(e.maxY, minY)).map { JsonPrimitive("%.0f".format(it).toDouble()) }))
            }
            val offTatami = offP.filter { it.part.method == StitchTypeRule.Type.TATAMI }
            // Source-region coverage (user correction 2026-11-14): denominator = the OFF tatami piece (main's emit region);
            // numerator = that region ∩ thread area of every satin part sewn over it (a part is "over" a source piece when
            // more than half of the part's area lies inside it; several parts = union of their stitches).
            val v2Satin = v2P.filter { it.part.method == StitchTypeRule.Type.SATIN }
            fun inter(a: org.locationtech.jts.geom.Geometry, b: org.locationtech.jts.geom.Geometry) =
                org.locationtech.jts.operation.overlayng.OverlayNGRobust.overlay(a, b, org.locationtech.jts.operation.overlayng.OverlayNG.INTERSECTION)
            val srcRows = offP.filter { it.part.method == StitchTypeRule.Type.TATAMI || it.part.method == StitchTypeRule.Type.SATIN }.mapNotNull { o ->
                val over = v2Satin.filter { p -> p.g.envelopeInternal.intersects(o.g.envelopeInternal) && inter(p.g, o.g).area > 0.5 * p.g.area }
                val oc = o.g.centroid
                val eng = engLog.entries.filter { (_, l) -> kotlin.math.hypot(l[0].toDouble() - oc.x, l[1].toDouble() - oc.y) < 0.3 && kotlin.math.abs(l[2].toDouble() - o.g.area) < 0.05 * o.g.area }
                val mainSatin = o.part.method == StitchTypeRule.Type.SATIN
                // ruleCoverage/v3Log persist across renderSimple rounds (pieceLog is reset between rounds).
                val ruleKey = NarrowSatin.Stats.ruleCoverage.keys.firstOrNull { k -> val q = k.split(","); kotlin.math.hypot(q[0].toDouble() - oc.x, q[1].toDouble() - oc.y) < 0.3 && kotlin.math.abs(q[2].toDouble() - o.g.area) < 0.05 * o.g.area + 0.05 }
                if (over.isEmpty() && !mainSatin && ruleKey == null && eng.none { it.value[3] == "accepted" }) return@mapNotNull null
                val engKey = ruleKey ?: eng.firstOrNull()?.key
                val reason = when {
                    over.isNotEmpty() -> "satin"
                    engKey != null && engKey in v3Deny -> "denied:" + v3Deny.getValue(engKey)
                    engKey != null && engKey in denied -> "denied:guard(mirror/travel)"
                    eng.any { it.value[3] == "accepted" } -> "accepted, then coverage check (generateRegion)"
                    eng.isNotEmpty() -> "rejected: " + eng.first().value.getOrElse(4) { "" }.take(160)
                    else -> "not offered"
                }
                val offLines = if (mainSatin) off.regionPatterns[o.part.regionId]?.let(::needleLines).orEmpty() else emptyList()
                val offUnc = if (mainSatin) (if (offLines.isEmpty()) 1.0 else 1 - inter(o.g, threadArea(offLines)).area / o.g.area) else null
                val lines = over.flatMap { NarrowSatin.needleLinesMm(v2.regionPatterns[it.part.regionId]) }
                val covered = NarrowSatin.sourceCoverage(o.g, lines) * o.g.area
                val engCovV = engKey?.let { NarrowSatin.Stats.ruleCoverage[it] }
                val e = o.g.envelopeInternal; val cc = o.g.centroid.coordinate
                over to buildJsonObject {
                    put("color", "%06x".format(o.part.thread.color and 0xFFFFFF))
                    put("px", "%.0f".format(px(cc.x, minX)).toDouble()); put("py", "%.0f".format(px(cc.y, minY)).toDouble())
                    put("bbox_px", JsonArray(listOf(px(e.minX, minX), px(e.minY, minY), px(e.maxX, minX), px(e.maxY, minY)).map { JsonPrimitive("%.0f".format(it).toDouble()) }))
                    put("area_src", "%.3f".format(o.g.area).toDouble()); put("area_satin", "%.3f".format(over.sumOf { it.g.area }).toDouble())
                    put("satin_parts", over.size); put("uncovered_mm2", "%.4f".format(o.g.area - covered).toDouble())
                    put("cov", "%.5f".format(covered / o.g.area).toDouble())
                    put("origin", if (mainSatin) "main" else "new"); put("verdict", if (over.isNotEmpty()) "satin" else "tatami")
                    put("uncovered_off", offUnc?.let { JsonPrimitive("%.5f".format(it).toDouble()) } ?: JsonNull)
                    put("engine_cov", engCovV?.let { JsonPrimitive("%.5f".format(it).toDouble()) } ?: JsonNull)
                    put("reason", reason)
                }
            }
            val newSatin = srcRows.filter { it.second.getValue("origin").jsonPrimitive.content == "new" }.flatMap { it.first }.toSet()
            // (B) union-find over v2 pieces of one colour within the coverage tolerance.
            val parent = IntArray(v2P.size) { it }
            fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
            val tree = org.locationtech.jts.index.strtree.STRtree()
            v2P.forEachIndexed { i, p -> tree.insert(p.g.envelopeInternal.copy().apply { expandBy(SatinCoverage.allowedDistanceMm) }, i) }
            v2P.forEachIndexed { i, p ->
                @Suppress("UNCHECKED_CAST") val near = tree.query(p.g.envelopeInternal) as List<Int>
                for (j in near) if (j > i && v2P[j].part.thread.color == p.part.thread.color && p.g.distance(v2P[j].g) <= SatinCoverage.allowedDistanceMm)
                    parent[find(i)] = find(j)
            }
            val spaces = v2P.indices.groupBy(::find).values.map { idx ->
                val sat = idx.filter { v2P[it].part.method == StitchTypeRule.Type.SATIN }; val tat = idx.filter { v2P[it].part.method == StitchTypeRule.Type.TATAMI }
                val big = idx.maxBy { v2P[it].g.area }; val cc = v2P[big].g.centroid.coordinate
                buildJsonObject {
                    put("color", "%06x".format(v2P[big].part.thread.color and 0xFFFFFF)); put("pieces", idx.size)
                    put("satin_pieces", sat.size); put("tatami_pieces", tat.size)
                    put("satin_mm2", "%.2f".format(sat.sumOf { v2P[it].g.area }).toDouble()); put("tatami_mm2", "%.2f".format(tat.sumOf { v2P[it].g.area }).toDouble())
                    put("new_satin_pieces", sat.count { v2P[it] in newSatin })
                    put("px", "%.0f".format(px(cc.x, minX)).toDouble()); put("py", "%.0f".format(px(cc.y, minY)).toDouble())
                }
            }.filter { it.getValue("satin_pieces").jsonPrimitive.int > 0 }
            val rowJ = buildJsonObject {
                put("id", key); put("min_mm", JsonArray(listOf(JsonPrimitive(minX), JsonPrimitive(minY))))
                put("off_tatami", JsonArray(offTatami.map { row(off, it) }))
                put("src", JsonArray(srcRows.map { it.second }))
                // Every SIMPLE attempt (last pieceLog line per piece over all rounds): key x,y,area (mm), status, reason.
                put("attempts", JsonArray(engLog.map { (k, l) -> buildJsonObject { put("key", k); put("status", l.getOrElse(3) { "" }); put("reason", l.getOrElse(4) { "" }.take(300))
                    put("px", "%.0f".format(px(l[0].toDouble(), minX)).toDouble()); put("py", "%.0f".format(px(l[1].toDouble(), minY)).toDouble()) } }))
                put("v3_log", JsonArray(NarrowSatin.Stats.v3Log.map { JsonPrimitive(it) }))
                put("engine_cov", JsonArray(NarrowSatin.Stats.pieceCoverage.map { (k, v) -> JsonPrimitive("$k=%.5f".format(v)) }))
                put("v2_satin_spaces", JsonArray(spaces))
            }
            // SATIN_ALT_FORKS=1 (fork recheck, user request 2026-11-14): pieces that failed the one-stroke test are built with
            // the stage 2–5 fork-split path inside the same v4 render (other pieces unchanged); per piece: source coverage,
            // band test, joints, mixed space. Writes <id>.forks.json and <id>-FORK.pes.
            if (System.getenv("SATIN_ALT_FORKS") == "1") {
                val forks = engLog.values.filter { it[3] == "rejected" && it.getOrElse(4) { "" }.contains("one-stroke") }
                val keys = forks.flatMap { l -> val a = l[2].toDouble(); listOf(a - 0.005, a, a + 0.005).map { "%s,%s,%.1f".format(l[0], l[1], it) } }.toSet()
                NarrowSatin.forkAllow = keys; NarrowSatin.Stats.reset()
                val fr = try { VectorArt.render(c.art, c.width, name = key, hoop = c.hoop, narrowSatin = NarrowSatin.Experiment.ON, narrowDeny = denied, captureRegions = true) }
                    finally { NarrowSatin.forkAllow = emptySet() }
                val probe = NarrowSatin.Stats.forkProbe.toMap(); val frLog = NarrowSatin.Stats.pieceLog.toList().map { it.split("\t") }
                val frP = pieces(fr); val frSatin = frP.filter { it.part.method == StitchTypeRule.Type.SATIN }
                val sp = frP.map { NarrowSatin.SpacePiece(it.g, it.part.thread.color, it.part.method, false) }
                val spaceOf = HashMap<Int, List<Int>>(); NarrowSatin.connectedSpaces(sp).forEach { idx -> idx.forEach { spaceOf[it] = idx } }
                val rowsF = forks.mapNotNull { l ->
                    val fx = l[0].toDouble(); val fy = l[1].toDouble(); val fa = l[2].toDouble()
                    val o = offP.firstOrNull { kotlin.math.hypot(it.g.centroid.x - fx, it.g.centroid.y - fy) < 0.3 && kotlin.math.abs(it.g.area - fa) < 0.05 * fa } ?: return@mapNotNull null
                    val over = frSatin.filter { p -> p.g.envelopeInternal.intersects(o.g.envelopeInternal) && inter(p.g, o.g).area > 0.5 * p.g.area }
                    val lines = over.flatMap { fr.regionPatterns[it.part.regionId]?.let(::needleLines).orEmpty() }
                    val covered = if (lines.isEmpty()) 0.0 else inter(o.g, threadArea(lines)).area
                    val pr = probe.entries.firstOrNull { (k, _) -> val q = k.split(","); kotlin.math.hypot(q[0].toDouble() - fx, q[1].toDouble() - fy) < 0.05 }?.value
                    val why = frLog.lastOrNull { kotlin.math.hypot(it[0].toDouble() - fx, it[1].toDouble() - fy) < 0.05 }
                    val mixed = over.any { p -> spaceOf[frP.indexOf(p)].orEmpty().any { frP[it].part.method == StitchTypeRule.Type.TATAMI } }
                    val cc = o.g.centroid.coordinate; val e = o.g.envelopeInternal
                    buildJsonObject {
                        put("color", "%06x".format(o.part.thread.color and 0xFFFFFF)); put("area_src", "%.3f".format(o.g.area).toDouble())
                        put("px", "%.0f".format(px(cc.x, minX)).toDouble()); put("py", "%.0f".format(px(cc.y, minY)).toDouble())
                        put("bbox_px", JsonArray(listOf(px(e.minX, minX), px(e.minY, minY), px(e.maxX, minX), px(e.maxY, minY)).map { JsonPrimitive("%.0f".format(it).toDouble()) }))
                        put("origin", if (o.part.method == StitchTypeRule.Type.SATIN) "main" else "new"); put("v4", "tatami")
                        put("one_stroke_reason", l.getOrElse(4) { "" }.take(200))
                        put("fork_built", over.isNotEmpty()); put("fork_parts", over.size)
                        put("uncovered_fork", if (over.isEmpty()) JsonNull else JsonPrimitive("%.5f".format(1 - covered / o.g.area).toDouble()))
                        put("probe", pr ?: ""); put("fork_mixed", mixed)
                        put("fork_reason", if (over.isNotEmpty()) "satin" else why?.getOrElse(4) { "" }?.take(200) ?: "not offered")
                    }
                }
                File(out, "$key.forks.json").writeText(buildJsonObject { put("id", key); put("min_mm", JsonArray(listOf(JsonPrimitive(minX), JsonPrimitive(minY)))); put("forks", JsonArray(rowsF)) }.toString() + "\n")
                File(out, "$key-FORK.pes").writeBytes(PesWriter.write(PesWriter.prepareForOutput(fr.pattern), PesWriteSettings(hoop = HoopSpec.H130x180)))
                println("FORKS $key ${rowsF.size} pieces, built ${rowsF.count { it.getValue("fork_built").jsonPrimitive.boolean }}"); System.out.flush()
            }
            // SATIN_ALT_COVPES=1: also save the ON result (captured render; same stitches) for crops.
            if (System.getenv("SATIN_ALT_COVPES") == "1") File(out, "$key-ON.pes").writeBytes(PesWriter.write(PesWriter.prepareForOutput(v2.pattern), PesWriteSettings(hoop = HoopSpec.H130x180)))
            done.writeText(rowJ.toString() + "\n"); println("COV $key off_tatami ${offTatami.size} src_pieces ${srcRows.size} new_satin ${newSatin.size} satin_spaces ${spaces.size}"); System.out.flush()
        }
    }

    /**
     * Needle-down moves outside the source (user rule 11-12: travel only inside shapes, jumps across gaps):
     * total length (mm) of STITCH→STITCH segments beyond footprint + [SatinCoverage.allowedDistanceMm], OFF and ON.
     * Writes <out>/<id>.travel.json per case; skips existing.
     */
    private fun travelCheck(input: File, out: File, ids: List<String>) {
        out.mkdirs()
        val manifest = Json.parseToJsonElement(File("app/src/main/assets/samples/manifest.json").readText())
            .jsonObject.getValue("samples").jsonArray.map { it.jsonObject }
        val catalog = Json.parseToJsonElement(File("tools/samples/catalog.json").readText()).jsonObject.getValue("designs").jsonArray.map { it.jsonObject }
        for (key in ids) {
            val done = File(out, "$key.travel.json"); if (done.isFile) continue
            val id = if (key == "c29-dark58") "c29-mandala-lotus" else key
            val entry = catalog.first { it.getValue("id").jsonPrimitive.content == id }
            val sample = manifest.first { it.getValue("file") == entry.getValue("file") }
            var art = VectorArt.parseSvg(File(input, "$id.svg").readText())
            var fit = sample.getValue("fitMm").jsonArray.map { it.jsonPrimitive.double }
            if (key == "c29-dark58") {
                val dark = art.shapes.mapNotNull { it.fill }.minBy { (it shr 16 and 255) * 299 + (it shr 8 and 255) * 587 + (it and 255) * 114 }
                art = art.copy(shapes = art.shapes.filter { it.fill == dark }.map { it.copy(stroke = null) }); fit = listOf(58.0, 58.0)
            }
            val width = min(fit[0], fit[1] / VectorArt.aspectRatio(art))
            val hoop = mapOf(listOf(100, 100) to HoopSpec.H100, listOf(130, 180) to HoopSpec.H130x180)
                .getValue(entry.getValue("hoopMm").jsonArray.map { it.jsonPrimitive.int })
            val allowed = VectorArt.footprintMm(art, width).buffer(SatinCoverage.allowedDistanceMm)
            val row = buildJsonObject {
                put("id", key)
                for (mode in NarrowSatin.Experiment.entries) {
                    NarrowSatin.Stats.reset()
                    val lines = needleLines(VectorArt.render(art, width, name = key, hoop = hoop, narrowSatin = mode).pattern)
                    put("${mode.name}_mixed_pieces", NarrowSatin.Stats.mixedPieces)
                    put("${mode.name}_adjacent_angles", JsonArray(NarrowSatin.Stats.angles.map { JsonPrimitive("%.1f".format(it).toDouble()) }))
                    var len = 0.0
                    for (c in lines.chunked(2000)) len += diff(factory.createMultiLineString(c.toTypedArray()), allowed).length
                    put("${mode.name}_travel_outside_mm", "%.2f".format(len).toDouble())
                }
            }
            done.writeText(row.toString() + "\n"); println("TRAVEL $row"); System.out.flush()
        }
    }

    /** OFF (default arguments) vs the bundled sample PES made by main: byte equality, as SatinUnderlayMeasure's "changed". */
    private fun offCheck(input: File, ids: List<String>, mainAfter: File? = null) {
        val manifest = Json.parseToJsonElement(File("app/src/main/assets/samples/manifest.json").readText())
            .jsonObject.getValue("samples").jsonArray.map { it.jsonObject }
        val catalog = Json.parseToJsonElement(File("tools/samples/catalog.json").readText()).jsonObject.getValue("designs").jsonArray.map { it.jsonObject }
        for (id in ids) {
            val entry = catalog.first { it.getValue("id").jsonPrimitive.content == id }
            val sample = manifest.first { it.getValue("file") == entry.getValue("file") }
            val art = VectorArt.parseSvg(File(input, "$id.svg").readText())
            val fit = sample.getValue("fitMm").jsonArray.map { it.jsonPrimitive.double }
            val width = min(fit[0], fit[1] / VectorArt.aspectRatio(art))
            val hoop = mapOf(listOf(100, 100) to HoopSpec.H100, listOf(130, 180) to HoopSpec.H130x180)
                .getValue(entry.getValue("hoopMm").jsonArray.map { it.jsonPrimitive.int })
            val r = VectorArt.render(art, width, name = id, hoop = hoop)
            val bytes = PesWriter.writeChecked(r.pattern, PesWriteSettings(hoop = hoop), origin = DesignOrigin.APP_GENERATED).bytes
            val bundled = File("app/src/main/assets/samples", sample.getValue("file").jsonPrimitive.content).readBytes()
            // mainAfter: main's own current output (SatinUnderlayMeasure "<id>-after.pes", same writeChecked call).
            val main = mainAfter?.let { File(it, "$id-after.pes") }?.takeIf { it.isFile }?.readBytes()
            println("OFFCHECK $id bundled=${bytes.contentEquals(bundled)} main_after=${main?.let { bytes.contentEquals(it) }}")
        }
    }

    /**
     * Needle-down travel not covered by later same-colour stitches (mm): segments tagged "travel" (Ink/Stitch fill
     * travel) or "myembro.travel" (ours), and moves between consecutive same-colour groups shorter than collapse_len
     * (3.0mm, sewn by the stitch plan) without a trim. Covered = within SatinCoverage 0.27mm of later needle segments.
     */
    fun travelUncoveredMm(groups: List<io.github.linker2k.myembro.engine.inkstitch.stitch_plan.StitchGroup>): Pair<Double, Double> {
        fun mm(x: io.github.linker2k.myembro.engine.inkstitch.stitch_plan.Stitch) = Coordinate(Units.pixelsToMm(x.x), Units.pixelsToMm(x.y))
        data class Seg(val gi: Int, val si: Int, val line: LineString)
        val tree = org.locationtech.jts.index.strtree.STRtree(); val travel = ArrayList<Seg>()
        groups.forEachIndexed { gi, g ->
            g.stitches.zipWithNext().forEachIndexed { si, (x, y) -> if (!y.jump) {
                val l = factory.createLineString(arrayOf(mm(x), mm(y))); tree.insert(l.envelopeInternal, Seg(gi, si, l))
                if ("travel" in y.tags || "myembro.travel" in y.tags) travel += Seg(gi, si, l) } }
            if (gi + 1 < groups.size) {
                val b = groups[gi + 1]; val p = g.stitches.lastOrNull(); val q = b.stitches.firstOrNull()
                if (p != null && q != null && !g.trimAfter && g.color == b.color) {
                    val l = factory.createLineString(arrayOf(mm(p), mm(q))); if (l.length in 0.1..3.0) travel += Seg(gi, Int.MAX_VALUE, l)
                }
            }
        }
        var total = 0.0; var uncovered = 0.0
        for (t in travel) {
            total += t.line.length
            val env = org.locationtech.jts.geom.Envelope(t.line.envelopeInternal).apply { expandBy(SatinCoverage.allowedDistanceMm) }
            @Suppress("UNCHECKED_CAST")
            val later = (tree.query(env) as List<Seg>).filter { (it.gi > t.gi || (it.gi == t.gi && it.si > t.si)) && groups[it.gi].color == groups[t.gi].color }.map { it.line }
            uncovered += if (later.isEmpty()) t.line.length else diff(t.line, factory.createMultiLineString(later.toTypedArray()).buffer(SatinCoverage.allowedDistanceMm)).length
        }
        return total to uncovered
    }

    /**
     * covgeom <sample-svg-dir> <out-dir> <id,...> (user request 2026-11-14, read/output only): for every piece rule (c)
     * (D4 1%) sent back to tatami, the satin v4 tried before the revert = that piece's regionPatterns stitches in the
     * renderSimple round that denied it. Writes <id>.covgeom.json (geom_src / geom_covered / geom_uncovered as
     * [shell, holes] px rings, px = (mm - OFF render minimum + 4) * 16, thread half-width 0.2mm; cov recomputed with
     * NarrowSatin.sourceCoverage must equal the engine value) and <id>.covgeom-<n>.png (only those stitches, 16px/mm,
     * piece bbox ± 40px). Skips existing outputs.
     */
    private fun covGeom(input: File, out: File, ids: List<String>) {
        out.mkdirs()
        for (key in ids) {
            val done = File(out, "$key.covgeom.json"); if (done.isFile) { println("SKIP $key"); continue }
            val c = loadCase(input, key)
            val off = VectorArt.render(c.art, c.width, name = key, hoop = c.hoop, captureRegions = true)
            val minXu = off.pattern.stitches.minOf { it.x }.toDouble(); val minYu = off.pattern.stitches.minOf { it.y }.toDouble()
            fun px(v: Double, mu: Double) = "%.1f".format((v - mu / 10.0 + 4.0) * 16).toDouble()
            // ON results of every renderSimple round, with the v3Log size at the time the next round started.
            val rounds = ArrayList<VectorArt.Result>()
            NarrowSatin.Stats.v3Log.clear()
            NarrowSatin.renderSimple { m, deny -> NarrowSatin.Stats.reset()
                VectorArt.render(c.art, c.width, name = key, hoop = c.hoop, narrowSatin = m, narrowDeny = deny, captureRegions = true).also { if (m == NarrowSatin.Experiment.ON) rounds += it } }
            // SATIN_ALT_COVGEOM_LOWEST=1: instead, the passing satin piece with the lowest rule coverage (final round).
            val lowest = System.getenv("SATIN_ALT_COVGEOM_LOWEST") == "1"
            val denied = if (!lowest) NarrowSatin.Stats.v3Log.map { it.split("\t") }.filter { it[0] == "coverage" }
                else NarrowSatin.Stats.ruleCoverage.entries.filter { (k, _) -> val q = k.split(",")
                    rounds.last().parts.any { it.method == StitchTypeRule.Type.SATIN && it.paths.isNotEmpty() && PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry.let { g ->
                        !g.isEmpty && hypot(g.centroid.x - q[0].toDouble(), g.centroid.y - q[1].toDouble()) < 0.6 && kotlin.math.abs(g.area - q[2].toDouble()) < 0.05 * g.area + 0.05 } } }
                    .minByOrNull { it.value }?.let { listOf(listOf("lowest-pass", it.key, "%.5f".format(it.value))) }.orEmpty()
            if (lowest) { // whole ON design, same px frame (OFF minimum), 16px/mm
                val on = rounds.last().pattern
                val w = ((on.stitches.maxOf { it.x } - minXu) / 10.0 + 8) * 16; val h = ((on.stitches.maxOf { it.y } - minYu) / 10.0 + 8) * 16
                val segs = PatternThreadSegments.from(on, minXu - 40.0, minYu - 40.0).toList()
                val wi = kotlin.math.ceil(w).toInt(); val hi = kotlin.math.ceil(h).toInt()
                val pixels = RealisticThreadRenderer.render(wi, hi, FixedRealisticPreview.dpi, segs,
                    io.github.linker2k.myembro.engine.render.realistic.RealisticThreadRendererTest().rasterizer, pixelsPerSvgUnit = FixedRealisticPreview.svgScale)
                val img = BufferedImage(wi, hi, BufferedImage.TYPE_INT_RGB); img.setRGB(0, 0, wi, hi, pixels, 0, wi)
                File(out, "$key-ON-full.png").let { if (!it.exists()) ImageIO.write(img, "png", it) }
            }
            fun ring(r: org.locationtech.jts.geom.LinearRing) = JsonArray(r.coordinates.map { JsonArray(listOf(JsonPrimitive(px(it.x, minXu)), JsonPrimitive(px(it.y, minYu)))) })
            fun polys(g: org.locationtech.jts.geom.Geometry) = JsonArray((0 until g.numGeometries).map { g.getGeometryN(it) }.filterIsInstance<org.locationtech.jts.geom.Polygon>().filter { !it.isEmpty }
                .map { p -> JsonArray(listOf(ring(p.exteriorRing)) + (0 until p.numInteriorRing).map { ring(p.getInteriorRingN(it)) }) })
            val rows = denied.mapIndexed { n, l ->
                val q = l[1].split(","); val kx = q[0].toDouble(); val ky = q[1].toDouble(); val ka = q[2].toDouble()
                // The round that denied it is the last ON round still holding the piece as satin.
                val hit = rounds.asReversed().firstNotNullOf { r -> r.parts.filter { it.method == StitchTypeRule.Type.SATIN && it.paths.isNotEmpty() }
                    .map { it to PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry }
                    .firstOrNull { (_, g) -> !g.isEmpty && hypot(g.centroid.x - kx, g.centroid.y - ky) < 0.6 && kotlin.math.abs(g.area - ka) < 0.05 * g.area + 0.05 }?.let { Triple(r, it.first, it.second) } }
                val (r, part, g) = hit
                val pat = r.regionPatterns.getValue(part.regionId)
                val lines = NarrowSatin.needleLinesMm(pat)
                val cov = NarrowSatin.sourceCoverage(g, lines)
                val thread = buffered(lines, THREAD_HALF_MM)
                val covered = org.locationtech.jts.operation.overlayng.OverlayNGRobust.overlay(g, thread, org.locationtech.jts.operation.overlayng.OverlayNG.INTERSECTION)
                val unc = diff(g, thread)
                val e = g.envelopeInternal; val cc = g.centroid.coordinate
                val bb = listOf(px(e.minX, minXu), px(e.minY, minYu), px(e.maxX, minXu), px(e.maxY, minYu))
                // PNG: only the tried stitches, 16px/mm (FixedRealisticPreview), frame bbox ± 40px.
                val x0 = kotlin.math.floor(bb[0]).toInt() - 40; val y0 = kotlin.math.floor(bb[1]).toInt() - 40
                val w = kotlin.math.ceil(bb[2]).toInt() + 40 - x0; val h = kotlin.math.ceil(bb[3]).toInt() + 40 - y0
                val segs = PatternThreadSegments.from(pat, minXu - 40.0 + x0 / 1.6, minYu - 40.0 + y0 / 1.6).toList()
                val pixels = RealisticThreadRenderer.render(w, h, FixedRealisticPreview.dpi, segs,
                    io.github.linker2k.myembro.engine.render.realistic.RealisticThreadRendererTest().rasterizer, pixelsPerSvgUnit = FixedRealisticPreview.svgScale)
                val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB); img.setRGB(0, 0, w, h, pixels, 0, w)
                val pngFile = File(out, "$key.covgeom-$n.png"); if (!pngFile.exists()) ImageIO.write(img, "png", pngFile)
                buildJsonObject {
                    put("key", l[1]); put("engine_cov", l[2].toDouble()); put("cov", "%.5f".format(cov).toDouble())
                    put("region", part.regionId); put("color", "%06x".format(part.thread.color and 0xFFFFFF))
                    put("area_src", "%.3f".format(g.area).toDouble()); put("uncovered_mm2", "%.4f".format(unc.area).toDouble())
                    put("uncovered_pct", "%.3f".format(100 * (1 - cov)).toDouble())
                    put("px", px(cc.x, minXu)); put("py", px(cc.y, minYu)); put("bbox_px", JsonArray(bb.map { JsonPrimitive(it) }))
                    put("png", pngFile.name); put("png_origin_px", JsonArray(listOf(JsonPrimitive(x0), JsonPrimitive(y0))))
                    put("stitches", pat.stitches.size); put("needle_segments", lines.size)
                    put("geom_src", polys(g)); put("geom_covered", polys(covered)); put("geom_uncovered", polys(unc))
                }
            }
            done.writeText(buildJsonObject {
                put("id", key); put("px_frame", "px = (OFF render mm - OFF render minimum + 4) * 16, same as bbox_px")
                put("polygon_format", "list of polygons; polygon = [shell ring, hole rings...]; ring = [[x_px, y_px], ...] closed")
                put("definition", (if (lowest) "lowest rule-coverage satin piece that passed (final renderSimple round)" else "pieces denied by rule (c) (D4 1%)") + ": geom_src = the satin part's outline (main's emit region); stitches = that part's regionPatterns in the renderSimple round that denied it (locks, 0.1mm units); geom_covered = src ∩ 0.2mm half-width thread area; geom_uncovered = src − covered")
                put("pieces", JsonArray(rows))
            }.toString() + "\n")
            rows.forEach { println("COVGEOM $key ${it.getValue("key")} engine ${it.getValue("engine_cov")} recomputed ${it.getValue("cov")} uncovered ${it.getValue("uncovered_mm2")} mm2 bbox ${it.getValue("bbox_px")}") }
            println("COVGEOM $key pieces ${rows.size}"); System.out.flush()
        }
    }

    /**
     * rejcov <sample-svg-dir> <out-dir> <id,...> (user request 2026-11-15, measurement only): every v4 piece SIMPLE tried
     * and did not sew as satin, with the uncovered share of the source piece (D4: piece ∩ 0.2mm half-width thread area).
     *  - built and rejected inside SIMPLE (outside / coverage gap / band): candidate needles rounded to 0.1mm, no locks
     *    ([NarrowSatin.captureRejected]); several variants → the lowest uncovered one;
     *  - accepted, then denied by renderSimple (1% / mixed / guard): rule coverage on finished stitches (= engine value);
     *  - rejected before stitches exist (one-stroke, no centreline, ...): "no stitches".
     * Writes <id>.rejcov.json; with SATIN_ALT_REJCOV_DRAW="key;key" also geometry + crop per key like covgeom
     * (<id>.rejcov-<n>.json/.png). Skips existing outputs.
     */
    private fun rejCov(input: File, out: File, ids: List<String>) {
        out.mkdirs()
        val draw = System.getenv("SATIN_ALT_REJCOV_DRAW")?.split(';')?.filter { it.isNotBlank() }.orEmpty()
        for (key in ids) {
            val done = File(out, "$key.rejcov.json"); if (done.isFile && draw.isEmpty() && System.getenv("SATIN_ALT_OUTSIDE_DRAW").isNullOrBlank()) { println("SKIP $key"); continue }
            val c = loadCase(input, key)
            NarrowSatin.captureRejected = true
            NarrowSatin.Stats.rejected.clear(); NarrowSatin.Stats.attempts.clear(); NarrowSatin.Stats.v3Log.clear()
            val rounds = ArrayList<VectorArt.Result>(); var offR: VectorArt.Result? = null
            NarrowSatin.renderSimple { m, deny -> NarrowSatin.Stats.reset()
                VectorArt.render(c.art, c.width, name = key, hoop = c.hoop, narrowSatin = m, narrowDeny = deny, captureRegions = true).also {
                    if (m == NarrowSatin.Experiment.ON) rounds += it else { offR = it; NarrowSatin.Stats.rejected.clear(); NarrowSatin.Stats.attempts.clear() } } }
            NarrowSatin.captureRejected = false
            val off = offR!!
            val minXu = off.pattern.stitches.minOf { it.x }.toDouble(); val minYu = off.pattern.stitches.minOf { it.y }.toDouble()
            fun px(v: Double, mu: Double) = "%.1f".format((v - mu / 10.0 + 4.0) * 16).toDouble()
            fun geomOf(p: VectorArt.Part) = PolygonRegion.fromPaths(p.paths, FillRule.EVEN_ODD).geometry
            val offParts = off.parts.filter { it.paths.isNotEmpty() }.map { it to geomOf(it) }.filter { !it.second.isEmpty && it.second.area > 0 }
            val finalSatin = rounds.last().parts.filter { it.method == StitchTypeRule.Type.SATIN && it.paths.isNotEmpty() }.map(::geomOf).filter { !it.isEmpty }
            fun near(g: org.locationtech.jts.geom.Geometry, x: Double, y: Double, a: Double) = hypot(g.centroid.x - x, g.centroid.y - y) < 0.6 && kotlin.math.abs(g.area - a) < 0.05 * g.area + 0.05
            val v3 = NarrowSatin.Stats.v3Log.map { it.split("\t") }.associate { it[1] to it[0] }
            val rej = NarrowSatin.Stats.rejected.toList().groupBy { it.key }
            data class Row(val k: String, val x: Double, val y: Double, val a: Double, val reason: String, val unc: Double?, val region: org.locationtech.jts.geom.Geometry?, val lines: List<LineString>?)
            val rows = NarrowSatin.Stats.attempts.entries.sortedBy { it.key }.mapNotNull { (k, v) ->
                val q = k.split(","); val x = q[0].toDouble(); val y = q[1].toDouble(); val a = q[2].toDouble()
                val (status, reasons) = v.split("\t", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                if (status == "accepted") {
                    if (finalSatin.any { near(it, x, y, a) }) return@mapNotNull null
                    val cov = NarrowSatin.Stats.ruleCoverage[k]
                    Row(k, x, y, a, v3[k]?.let { "denied:$it" } ?: if (cov != null) "denied:guard(mirror/travel)" else "accepted, not sewn", cov?.let { 1 - it }, null, null)
                } else {
                    val best = rej[k]?.map { r -> Triple(r, 1 - NarrowSatin.sourceCoverage(r.region, r.lines), r.reason) }?.minByOrNull { it.second }
                    if (best == null) Row(k, x, y, a, "no stitches: " + reasons.take(160), null, null, null)
                    else Row(k, x, y, a, best.third + " (best of ${rej.getValue(k).size} built variants; all: " + reasons.take(160) + ")", best.second, best.first.region, best.first.lines)
                }
            }
            // D7 (outside > 0.27mm): per piece, every built variant rejected as "outside", measured on the raw needles
            // (the segments NarrowSatin.outsideLengthMm judges): length beyond the 0.27mm buffer, largest distance from the
            // outline; the variant with the smallest largest distance is reported and drawn.
            val allowedMm = SatinCoverage.allowedDistanceMm
            data class Out(val r: NarrowSatin.Stats.Rejected, val len: Double, val maxDist: Double, val segs: List<org.locationtech.jts.geom.Geometry>)
            fun outsideOf(r: NarrowSatin.Stats.Rejected): Out {
                val allowed = r.region.buffer(allowedMm); val boundary = r.region.boundary
                val segs = r.raw.filter { !allowed.covers(it) }.map { diff(it, allowed) }.filter { !it.isEmpty }
                val maxD = segs.flatMap { it.coordinates.toList() }.maxOfOrNull { if (r.region.covers(factory.createPoint(it))) 0.0 else boundary.distance(factory.createPoint(it)) } ?: 0.0
                return Out(r, segs.sumOf { it.length }, maxD, segs)
            }
            val outs = rej.mapValues { (_, l) -> l.filter { it.reason.startsWith("outside") }.map(::outsideOf).minByOrNull { it.maxDist } }.filterValues { it != null }.mapValues { it.value!! }
            val drawOut = System.getenv("SATIN_ALT_OUTSIDE_DRAW")?.split(';')?.filter { it.isNotBlank() }.orEmpty()
            val json = buildJsonObject {
                put("id", key); put("px_frame", "px = (OFF render mm - OFF render minimum + 4) * 16")
                put("outside", JsonArray(outs.entries.sortedBy { it.key }.map { (k, o) ->
                    val q = k.split(","); val x = q[0].toDouble(); val y = q[1].toDouble(); val a = q[2].toDouble()
                    val op = offParts.filter { near(it.second, x, y, a) }.minByOrNull { hypot(it.second.centroid.x - x, it.second.centroid.y - y) }
                    val final = rows.firstOrNull { it.k == k }?.reason ?: "sewn as satin by a later variant"
                    buildJsonObject {
                        put("key", k); put("color", op?.let { "%06x".format(it.first.thread.color and 0xFFFFFF) } ?: ""); put("px", px(x, minXu)); put("py", px(y, minYu)); put("area", a)
                        put("origin", if (op?.first?.method == StitchTypeRule.Type.SATIN) "main" else "new")
                        put("outside_len_mm", "%.4f".format(o.len).toDouble()); put("engine_reason", o.r.reason); put("max_dist_mm", "%.4f".format(o.maxDist).toDouble())
                        put("outside_variants", rej.getValue(k).count { it.reason.startsWith("outside") }); put("piece_result", final)
                    }
                }))
                put("rows", JsonArray(rows.map { r ->
                    val o = offParts.filter { near(it.second, r.x, r.y, r.a) }.minByOrNull { hypot(it.second.centroid.x - r.x, it.second.centroid.y - r.y) }
                    buildJsonObject {
                        put("key", r.k); put("color", o?.let { "%06x".format(it.first.thread.color and 0xFFFFFF) } ?: "")
                        put("px", px(r.x, minXu)); put("py", px(r.y, minYu)); put("area", r.a)
                        put("origin", if (o?.first?.method == StitchTypeRule.Type.SATIN) "main" else "new")
                        put("reject_reason", r.reason); put("uncovered_pct", r.unc?.let { JsonPrimitive("%.3f".format(100 * it).toDouble()) } ?: JsonNull)
                    }
                }))
            }
            if (!done.isFile) done.writeText(json.toString() + "\n")
            drawOut.forEachIndexed { n, dk ->
                val o = outs[dk] ?: run { println("REJCOV $key outside draw $dk: none"); return@forEachIndexed }
                val g = o.r.region; val allowedRing = g.buffer(allowedMm)
                val q = dk.split(","); val op = offParts.filter { near(it.second, q[0].toDouble(), q[1].toDouble(), q[2].toDouble()) }.minByOrNull { hypot(it.second.centroid.x - q[0].toDouble(), it.second.centroid.y - q[1].toDouble()) }
                fun ring(rr: org.locationtech.jts.geom.LineString) = JsonArray(rr.coordinates.map { JsonArray(listOf(JsonPrimitive(px(it.x, minXu)), JsonPrimitive(px(it.y, minYu)))) })
                fun polys(gg: org.locationtech.jts.geom.Geometry) = JsonArray((0 until gg.numGeometries).map { gg.getGeometryN(it) }.filterIsInstance<org.locationtech.jts.geom.Polygon>().filter { !it.isEmpty }
                    .map { p -> JsonArray(listOf(ring(p.exteriorRing)) + (0 until p.numInteriorRing).map { ring(p.getInteriorRingN(it)) }) })
                val e = allowedRing.envelopeInternal.also { env -> o.segs.forEach { env.expandToInclude(it.envelopeInternal) } }
                val bb = listOf(px(e.minX, minXu), px(e.minY, minYu), px(e.maxX, minXu), px(e.maxY, minYu))
                val x0 = kotlin.math.floor(bb[0]).toInt() - 40; val y0 = kotlin.math.floor(bb[1]).toInt() - 40
                val w = kotlin.math.ceil(bb[2]).toInt() + 40 - x0; val h = kotlin.math.ceil(bb[3]).toInt() + 40 - y0
                val rgb = PatternThreadSegments.displayRgb(op?.first?.thread?.color ?: 0xFF000000.toInt())
                val units = io.github.linker2k.myembro.engine.render.realistic.ThreadShape.SVG_PIXELS_PER_MM
                fun rp(cc: Coordinate) = io.github.linker2k.myembro.engine.render.realistic.RenderPoint((cc.x - minXu / 10.0 + 4.0 - x0 / 16.0) * units, (cc.y - minYu / 10.0 + 4.0 - y0 / 16.0) * units)
                val segs = o.r.raw.map { l -> io.github.linker2k.myembro.engine.render.realistic.RenderThreadSegment(rp(l.getCoordinateN(0)), rp(l.getCoordinateN(1)), rgb) }
                val pixels = RealisticThreadRenderer.render(w, h, FixedRealisticPreview.dpi, segs,
                    io.github.linker2k.myembro.engine.render.realistic.RealisticThreadRendererTest().rasterizer, pixelsPerSvgUnit = FixedRealisticPreview.svgScale)
                val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB); img.setRGB(0, 0, w, h, pixels, 0, w)
                val pngFile = File(out, "$key.outside-$n.png"); if (!pngFile.exists()) ImageIO.write(img, "png", pngFile)
                val jf = File(out, "$key.outside-$n.json")
                if (!jf.exists()) jf.writeText(buildJsonObject {
                    put("id", key); put("px_frame", "px = (OFF render mm - OFF render minimum + 4) * 16"); put("png", pngFile.name); put("png_origin_px", JsonArray(listOf(JsonPrimitive(x0), JsonPrimitive(y0))))
                    put("definition", "D7: candidate needles (raw, as NarrowSatin.outsideLengthMm) beyond geom_src buffered by 0.27mm (SatinCoverage.allowedDistanceMm); variant with the smallest largest distance of this piece")
                    put("key", dk); put("color", op?.let { "%06x".format(it.first.thread.color and 0xFFFFFF) } ?: ""); put("engine_reason", o.r.reason)
                    put("outside_len_mm", "%.4f".format(o.len).toDouble()); put("max_dist_mm", "%.4f".format(o.maxDist).toDouble())
                    put("bbox_px", JsonArray(listOf(px(g.envelopeInternal.minX, minXu), px(g.envelopeInternal.minY, minYu), px(g.envelopeInternal.maxX, minXu), px(g.envelopeInternal.maxY, minYu)).map { JsonPrimitive(it) }))
                    put("geom_src", polys(g)); put("buffer_027", polys(allowedRing))
                    put("outside_segments", JsonArray(o.segs.flatMap { sg -> (0 until sg.numGeometries).map { sg.getGeometryN(it) } }.filterIsInstance<org.locationtech.jts.geom.LineString>().map { ring(it) }))
                }.toString() + "\n")
                println("REJCOV $key outside draw $dk len %.4f max %.4f".format(o.len, o.maxDist))
            }
            draw.forEachIndexed { n, dk ->
                val r = rows.firstOrNull { it.k == dk && it.lines != null } ?: run { println("REJCOV $key draw $dk: no built candidate"); return@forEachIndexed }
                val g = r.region!!; val lines = r.lines!!
                val o = offParts.filter { near(it.second, r.x, r.y, r.a) }.minByOrNull { hypot(it.second.centroid.x - r.x, it.second.centroid.y - r.y) }
                val thread = buffered(lines, THREAD_HALF_MM)
                val covered = org.locationtech.jts.operation.overlayng.OverlayNGRobust.overlay(g, thread, org.locationtech.jts.operation.overlayng.OverlayNG.INTERSECTION)
                val unc = diff(g, thread)
                fun ring(rr: org.locationtech.jts.geom.LinearRing) = JsonArray(rr.coordinates.map { JsonArray(listOf(JsonPrimitive(px(it.x, minXu)), JsonPrimitive(px(it.y, minYu)))) })
                fun polys(gg: org.locationtech.jts.geom.Geometry) = JsonArray((0 until gg.numGeometries).map { gg.getGeometryN(it) }.filterIsInstance<org.locationtech.jts.geom.Polygon>().filter { !it.isEmpty }
                    .map { p -> JsonArray(listOf(ring(p.exteriorRing)) + (0 until p.numInteriorRing).map { ring(p.getInteriorRingN(it)) }) })
                val e = g.envelopeInternal
                val bb = listOf(px(e.minX, minXu), px(e.minY, minYu), px(e.maxX, minXu), px(e.maxY, minYu))
                val x0 = kotlin.math.floor(bb[0]).toInt() - 40; val y0 = kotlin.math.floor(bb[1]).toInt() - 40
                val w = kotlin.math.ceil(bb[2]).toInt() + 40 - x0; val h = kotlin.math.ceil(bb[3]).toInt() + 40 - y0
                val rgb = PatternThreadSegments.displayRgb(o?.first?.thread?.color ?: 0xFF000000.toInt())
                val units = io.github.linker2k.myembro.engine.render.realistic.ThreadShape.SVG_PIXELS_PER_MM
                // mm → svg units of the crop frame: image px = (mm - min + 4) * 16 - x0
                fun rp(cc: Coordinate) = io.github.linker2k.myembro.engine.render.realistic.RenderPoint((cc.x - minXu / 10.0 + 4.0 - x0 / 16.0) * units, (cc.y - minYu / 10.0 + 4.0 - y0 / 16.0) * units)
                val segs = lines.map { l -> io.github.linker2k.myembro.engine.render.realistic.RenderThreadSegment(rp(l.getCoordinateN(0)), rp(l.getCoordinateN(1)), rgb) }
                val pixels = RealisticThreadRenderer.render(w, h, FixedRealisticPreview.dpi, segs,
                    io.github.linker2k.myembro.engine.render.realistic.RealisticThreadRendererTest().rasterizer, pixelsPerSvgUnit = FixedRealisticPreview.svgScale)
                val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB); img.setRGB(0, 0, w, h, pixels, 0, w)
                val pngFile = File(out, "$key.rejcov-$n.png"); if (!pngFile.exists()) ImageIO.write(img, "png", pngFile)
                val jf = File(out, "$key.rejcov-$n.json")
                if (!jf.exists()) jf.writeText(buildJsonObject {
                    put("id", key); put("px_frame", "px = (OFF render mm - OFF render minimum + 4) * 16, same as bbox_px")
                    put("polygon_format", "list of polygons; polygon = [shell ring, hole rings...]; ring = [[x_px, y_px], ...] closed")
                    put("definition", "v4 SIMPLE candidate built with stitches and rejected (${r.reason.substringBefore(" (")}); geom_src = the piece (main's emit region); stitches = NarrowSatin.candidatePattern of the candidate (locks at thread boundaries, 0.1mm units; the set checked() judges); geom_covered = src ∩ 0.2mm half-width thread area; geom_uncovered = src − covered")
                    put("pieces", JsonArray(listOf(buildJsonObject {
                        put("key", r.k); put("color", o?.let { "%06x".format(it.first.thread.color and 0xFFFFFF) } ?: ""); put("reject_reason", r.reason)
                        put("area_src", "%.3f".format(g.area).toDouble()); put("uncovered_mm2", "%.4f".format(unc.area).toDouble()); put("uncovered_pct", "%.3f".format(100 * r.unc!!).toDouble())
                        put("px", px(g.centroid.x, minXu)); put("py", px(g.centroid.y, minYu)); put("bbox_px", JsonArray(bb.map { JsonPrimitive(it) }))
                        put("png", pngFile.name); put("png_origin_px", JsonArray(listOf(JsonPrimitive(x0), JsonPrimitive(y0)))); put("needle_segments", lines.size)
                        put("geom_src", polys(g)); put("geom_covered", polys(covered)); put("geom_uncovered", polys(unc))
                    })))
                }.toString() + "\n")
                println("REJCOV $key draw ${r.k} uncovered %.3f%% bbox $bb".format(100 * r.unc!!))
            }
            println("REJCOV $key rows ${rows.size} built ${rows.count { it.unc != null }}"); System.out.flush()
        }
    }

    /**
     * travelguard <sample-svg-dir> <out-dir> <id,...> (user question 2026-11-15, log only): pieces renderSimple guard (b)
     * denied (same-colour fill travel covered under OFF, exposed under ON, within 0.27 + 0.2mm of the satin piece), with
     * the other rules that also hit the piece (mirror (a), coverage (c), mixed (d)). Per hit: <id>.travelguard.json rows
     * and <id>.travelguard-<n>.png = crop of the ON round that denied it (16px/mm, OFF px frame, ±40px) with the piece
     * outline (cyan) and the exposed travel segments (red).
     */
    private fun travelGuard(input: File, out: File, ids: List<String>) {
        out.mkdirs()
        for (key in ids) {
            val done = File(out, "$key.travelguard.json"); if (done.isFile) { println("SKIP $key"); continue }
            val c = loadCase(input, key)
            val rounds = ArrayList<VectorArt.Result>(); var offR: VectorArt.Result? = null
            NarrowSatin.Stats.v3Log.clear()
            NarrowSatin.renderSimple { m, deny -> NarrowSatin.Stats.reset()
                VectorArt.render(c.art, c.width, name = key, hoop = c.hoop, narrowSatin = m, narrowDeny = deny, captureRegions = true).also { if (m == NarrowSatin.Experiment.ON) rounds += it else offR = it } }
            val off = offR!!
            val minXu = off.pattern.stitches.minOf { it.x }.toDouble(); val minYu = off.pattern.stitches.minOf { it.y }.toDouble()
            fun px(v: Double, mu: Double) = "%.1f".format((v - mu / 10.0 + 4.0) * 16).toDouble()
            val log = NarrowSatin.Stats.v3Log.map { it.split("\t") }
            val travel = log.filter { it[0] == "travel" }.groupBy { it[1] }
            val rulesOf = log.groupBy({ it[1] }, { it[0] })
            fun geomOf(p: VectorArt.Part) = PolygonRegion.fromPaths(p.paths, FillRule.EVEN_ODD).geometry
            val rows = travel.entries.mapIndexed { n, (k, ls) ->
                val q = k.split(","); val kx = q[0].toDouble(); val ky = q[1].toDouble(); val ka = q[2].toDouble()
                val hit = rounds.asReversed().firstNotNullOfOrNull { r -> r.parts.filter { it.method == StitchTypeRule.Type.SATIN && it.paths.isNotEmpty() }.map { it to geomOf(it) }
                    .firstOrNull { (_, g) -> !g.isEmpty && hypot(g.centroid.x - kx, g.centroid.y - ky) < 0.6 }?.let { Triple(r, it.first, it.second) } }
                val segs = ls.map { l -> l[4].split(",").map { it.toDouble() } }.distinct()
                val segLen = ls.associate { it[4] to it[2].toDouble() }; val segDist = ls.associate { it[4] to it[3].toDouble() }
                val g = hit?.third
                var envX0 = segs.minOf { minOf(it[0], it[2]) }; var envY0 = segs.minOf { minOf(it[1], it[3]) }
                var envX1 = segs.maxOf { maxOf(it[0], it[2]) }; var envY1 = segs.maxOf { maxOf(it[1], it[3]) }
                g?.envelopeInternal?.let { e -> envX0 = minOf(envX0, e.minX); envY0 = minOf(envY0, e.minY); envX1 = maxOf(envX1, e.maxX); envY1 = maxOf(envY1, e.maxY) }
                val x0 = kotlin.math.floor(px(envX0, minXu)).toInt() - 40; val y0 = kotlin.math.floor(px(envY0, minYu)).toInt() - 40
                val w = kotlin.math.ceil(px(envX1, minXu)).toInt() + 40 - x0; val h = kotlin.math.ceil(px(envY1, minYu)).toInt() + 40 - y0
                val pngFile = File(out, "$key.travelguard-$n.png")
                if (hit != null && !pngFile.exists()) {
                    val segsR = PatternThreadSegments.from(hit.first.pattern, minXu - 40.0 + x0 / 1.6, minYu - 40.0 + y0 / 1.6).toList()
                    val pixels = RealisticThreadRenderer.render(w, h, FixedRealisticPreview.dpi, segsR,
                        io.github.linker2k.myembro.engine.render.realistic.RealisticThreadRendererTest().rasterizer, pixelsPerSvgUnit = FixedRealisticPreview.svgScale)
                    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB); img.setRGB(0, 0, w, h, pixels, 0, w)
                    val gr = img.createGraphics(); gr.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
                    fun ix(v: Double): Double = px(v, minXu) - x0
                    fun iy(v: Double): Double = px(v, minYu) - y0
                    gr.color = java.awt.Color(0, 200, 255); gr.stroke = java.awt.BasicStroke(1.5f)
                    for (i in 0 until g!!.numGeometries) { val p = g.getGeometryN(i) as? org.locationtech.jts.geom.Polygon ?: continue
                        for (ring in listOf(p.exteriorRing) + (0 until p.numInteriorRing).map { p.getInteriorRingN(it) }) {
                            val path = java.awt.geom.Path2D.Double(); ring.coordinates.forEachIndexed { j, cc -> if (j == 0) path.moveTo(ix(cc.x), iy(cc.y)) else path.lineTo(ix(cc.x), iy(cc.y)) }; gr.draw(path) } }
                    gr.color = java.awt.Color.RED; gr.stroke = java.awt.BasicStroke(3f)
                    for (s in segs) gr.draw(java.awt.geom.Line2D.Double(ix(s[0]), iy(s[1]), ix(s[2]), iy(s[3])))
                    gr.dispose(); ImageIO.write(img, "png", pngFile)
                }
                val op = off.parts.filter { it.paths.isNotEmpty() }.map { it to geomOf(it) }.filter { !it.second.isEmpty && it.second.area > 0 }
                    .filter { (_, gg) -> hypot(gg.centroid.x - kx, gg.centroid.y - ky) < 0.6 && kotlin.math.abs(gg.area - ka) < 0.05 * gg.area + 0.05 }.firstOrNull()
                buildJsonObject {
                    put("key", k); put("color", hit?.let { "%06x".format(it.second.thread.color and 0xFFFFFF) } ?: "")
                    put("px", px(g?.centroid?.x ?: kx, minXu)); put("py", px(g?.centroid?.y ?: ky, minYu)); put("area", ka)
                    put("origin", if (op?.first?.method == StitchTypeRule.Type.SATIN) "main" else "new")
                    put("also", JsonArray(rulesOf.getValue(k).filter { it != "travel" }.distinct().map { JsonPrimitive(it) }))
                    put("segments", segs.size); put("exposed_len_mm", "%.3f".format(segs.sumOf { segLen.getValue(it.joinToString(",") { v -> "%.1f".format(v) }) }).toDouble())
                    put("min_dist_mm", "%.3f".format(segDist.values.min()).toDouble())
                    put("segments_px", JsonArray(segs.map { s -> JsonArray(listOf(px(s[0], minXu), px(s[1], minYu), px(s[2], minXu), px(s[3], minYu)).map { JsonPrimitive(it) }) }))
                    put("png", if (hit != null) pngFile.name else ""); put("png_origin_px", JsonArray(listOf(JsonPrimitive(x0), JsonPrimitive(y0))))
                }
            }
            done.writeText(buildJsonObject { put("id", key); put("v3_log", JsonArray(NarrowSatin.Stats.v3Log.map { JsonPrimitive(it) })); put("rows", JsonArray(rows)) }.toString() + "\n")
            println("TRAVELGUARD $key travel ${rows.size} mirror ${log.count { it[0] == "mirror" }.let { _ -> log.filter { it[0] == "mirror" }.map { it[1] }.distinct().size }} log ${log.size}"); System.out.flush()
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        // Measurement records on (D11 2026-11-26); appcheck/rendertime measure the app path, which keeps them off.
        NarrowSatin.measure = args[0] != "appcheck" && args[0] != "rendertime"
        if (args[0] == "travelguard") { travelGuard(File(args[1]), File(args[2]), args[3].split(',')); return }
        if (args[0] == "rejcov") { rejCov(File(args[1]), File(args[2]), args[3].split(',')); return }
        if (args[0] == "covgeom") { covGeom(File(args[1]), File(args[2]), args[3].split(',')); return }
        if (args[0] == "coverage") { coverage(File(args[1]), File(args[2]), args[3].split(',')); return }
        if (args[0] == "cellcheck") { // cellcheck <pes-dir> <out.json> <ids>: SewoutCheck cell peak of saved OFF/ON PES (no re-render)
            val hoops = Json.parseToJsonElement(File("tools/samples/catalog.json").readText()).jsonObject.getValue("designs").jsonArray
                .associate { it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject.getValue("hoopMm").jsonArray.map { v -> v.jsonPrimitive.int } }
            val rows = args[3].split(',').map { id ->
                val hoop = mapOf(listOf(100, 100) to HoopSpec.H100, listOf(130, 180) to HoopSpec.H130x180)
                    .getValue(hoops.getValue(if (id == "c29-dark58") "c29-mandala-lotus" else id))
                buildJsonObject {
                    put("id", id)
                    for (m in NarrowSatin.Experiment.entries) {
                        val r = SewoutCheck.checkPes(File(args[1], "$id-${m.name}.pes").readBytes(), options = SewoutOptions(hoop = hoop, origin = DesignOrigin.APP_GENERATED))
                        put(m.name, buildJsonObject { put("cell05_max", r.statistics.peakCellPenetrations); put("blockers", r.severityCounts[Severity.BLOCKER] ?: 0) })
                    }
                }
            }
            File(args[2]).also { require(!it.exists()) { "refusing to overwrite $it" } }.writeText(JsonArray(rows).toString() + "\n")
            return
        }
        if (args[0] == "gatecheck") { // gatecheck <pes-dir> <out.json> <ids>: quality-gate items of saved OFF/ON PES via SewoutCheck (no re-render)
            val hoops = Json.parseToJsonElement(File("tools/samples/catalog.json").readText()).jsonObject.getValue("designs").jsonArray
                .associate { it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject.getValue("hoopMm").jsonArray.map { v -> v.jsonPrimitive.int } }
            File(args[2]).also { require(!it.exists()) { "refusing to overwrite $it" } }
            val rows = args[3].split(',').map { id ->
                val hoop = mapOf(listOf(100, 100) to HoopSpec.H100, listOf(130, 180) to HoopSpec.H130x180)
                    .getValue(hoops.getValue(if (id == "c29-dark58") "c29-mandala-lotus" else id))
                buildJsonObject {
                    put("id", id)
                    for (m in NarrowSatin.Experiment.entries) {
                        val f = File(args[1], "$id-${m.name}.pes"); if (!f.isFile) continue
                        val r = SewoutCheck.checkPes(f.readBytes(), options = SewoutOptions(hoop = hoop, origin = DesignOrigin.APP_GENERATED))
                        put(m.name, buildJsonObject { put("cell05_max", r.statistics.peakCellPenetrations)
                            put("same_point_max", r.statistics.maximumConsecutiveNeedles); put("same_position_max", r.statistics.maximumConsecutivePositions)
                            put("max_stitch_mm", "%.2f".format(r.statistics.maximumStitchMm).toDouble())
                            put("blockers", r.severityCounts[Severity.BLOCKER] ?: 0); put("warnings", r.severityCounts[Severity.WARNING] ?: 0) })
                    }
                }
            }
            File(args[2]).writeText(JsonArray(rows).toString() + "\n"); println("GATECHECK ${rows.size}"); return
        }
        if (args[0] == "png") { // png <out> <id,...>: render saved OFF/ON PES (for runs made with SATIN_ALT_PNG=0)
            for (id in args[2].split(',')) for (m in NarrowSatin.Experiment.entries)
                png(PesReader.read(File(args[1], "$id-${m.name}.pes").readBytes()), File(args[1], "$id-${m.name}.png"))
            return
        }
        if (args[0] == "bandcheck") { // bandcheck <svg-dir> <out> <ids>: band summaries per satin piece, OFF and ON
            val out = File(args[2]).apply { mkdirs() }
            for (key in args[3].split(',')) {
                val done = File(out, "$key.band.json"); if (done.isFile) continue
                val c = loadCase(File(args[1]), key)
                val row = buildJsonObject {
                    put("id", key)
                    for (mode in NarrowSatin.Experiment.entries) {
                        NarrowSatin.Stats.reset()
                        val r = VectorArt.render(c.art, c.width, name = key, hoop = c.hoop, narrowSatin = mode)
                        // Which recorded OFF attempts ended as satin: parts with SATIN whose centroid matches.
                        val satinCentroids = r.parts.filter { it.method == StitchTypeRule.Type.SATIN && it.paths.isNotEmpty() }
                            .map { PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry }.filter { !it.isEmpty }.mapNotNull { it.centroid.coordinate }
                        put(mode.name, JsonArray(NarrowSatin.Stats.bands.map { b -> buildJsonObject {
                            put("x", "%.2f".format(b.x).toDouble()); put("y", "%.2f".format(b.y).toDouble()); put("area", "%.2f".format(b.area).toDouble())
                            put("normal_p90", "%.2f".format(b.normalP90).toDouble()); put("ratio_p90", "%.3f".format(b.ratioP90).toDouble())
                            put("turn_p90", "%.2f".format(b.turnP90).toDouble()); put("rejected", b.rejected); put("source", b.source)
                            put("joint_max", "%.1f".format(b.jointMax).toDouble()); put("joints", b.joints)
                            put("sewn", satinCentroids.any { it.distance(org.locationtech.jts.geom.Coordinate(b.x, b.y)) < 0.3 })
                        } }))
                    }
                }
                done.writeText(row.toString() + "\n"); println("BAND $key"); System.out.flush()
            }
            return
        }
        if (args[0] == "colcheck") { // colcheck <svg-dir> <out.tsv> <id>: ON render, per-column log (SATIN_ALT_COLS=1)
            val c = loadCase(File(args[1]), args[3]); NarrowSatin.Stats.reset(); NarrowSatin.Stats.colLog.clear()
            val r = VectorArt.render(c.art, c.width, name = args[3], hoop = c.hoop, narrowSatin = NarrowSatin.Experiment.ON)
            File(args[2]).writeText("piece_area\tcolumn\tstripe\treason\tvalue\tlimit\n" + NarrowSatin.Stats.colLog.joinToString("\n") + "\n")
            val checked = runCatching { PesWriter.writeChecked(r.pattern, PesWriteSettings(hoop = c.hoop), origin = DesignOrigin.APP_GENERATED) }
            val lines = needleLines(r.pattern)
            val satinIds = r.parts.filter { it.method == StitchTypeRule.Type.SATIN }.size
            println("COLS accepted ${NarrowSatin.Stats.columnsAccepted} logged ${NarrowSatin.Stats.colLog.size} satin_parts $satinIds blockers ${checked.getOrNull()?.report?.severityCounts?.get(Severity.BLOCKER) ?: ("write rejected: " + checked.exceptionOrNull()?.message)}")
            val footprint = UnaryUnionOp.union(r.parts.filter { it.paths.isNotEmpty() }.map { PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry })
                .let { g -> UnaryUnionOp.union((0 until g.numGeometries).map(g::getGeometryN).filter { it is org.locationtech.jts.geom.Polygonal }) ?: factory.createPolygon() }
            // Needle-down segments beyond the block (source footprint from the art + SatinCoverage 0.27mm), largest first.
            val block = VectorArt.footprintMm(c.art, c.width).buffer(SatinCoverage.allowedDistanceMm)
            val outs = lines.mapNotNull { l -> val d = diff(l, block); if (d.length > 0.01) Triple(d.length, l.getCoordinateN(0), l.getCoordinateN(1)) else null }.sortedByDescending { it.first }
            println("COLS travel_outside_mm %.2f segments %d".format(outs.sumOf { it.first }, outs.size))
            for ((len, a, b) in outs.take(8)) println("COLS   outside %.2fmm segment (%.2f,%.2f)->(%.2f,%.2f) length %.2fmm".format(len, a.x, a.y, b.x, b.y, a.distance(b)))
            val cells = HashMap<Long, Int>()
            for (st in r.pattern.stitches) if (st.command == Command.STITCH) cells.merge(Math.floorDiv(st.x, 5).toLong() shl 32 or (Math.floorDiv(st.y, 5).toLong() and 0xffffffffL), 1, Int::plus)
            val satinArea = r.parts.filter { it.method == StitchTypeRule.Type.SATIN }.sumOf { it.areaMm2 }
            println("COLS gap_mm2 %.2f cell05_max %d satin_region_mm2 %.1f blockers %s".format(uncovered(footprint, lines), cells.values.maxOrNull() ?: 0, satinArea,
                checked.getOrNull()?.report?.severityCounts?.get(Severity.BLOCKER)?.toString() ?: (if (checked.isSuccess) "0" else "write rejected")))
            val pes = PesWriter.write(PesWriter.prepareForOutput(r.pattern), PesWriteSettings(hoop = HoopSpec.H130x180))
            File(args[2].replace(".tsv", ".pes")).writeBytes(pes); png(PesReader.read(pes), File(args[2].replace(".tsv", ".png")))
            return
        }
        if (args[0] == "pieces") { // pieces <svg-dir> <out.tsv> <id>: ON render; every recorded satin piece with metrics and preview px
            val c = loadCase(File(args[1]), args[3]); NarrowSatin.Stats.reset()
            val r = VectorArt.render(c.art, c.width, name = args[3], hoop = c.hoop, narrowSatin = NarrowSatin.Experiment.ON)
            val minX = r.pattern.stitches.minOf { it.x } / 10.0; val minY = r.pattern.stitches.minOf { it.y } / 10.0
            // Preview: px = (PES mm + 4) × 16, PES mm = render mm − render minimum (PatternThreadSegments origin −40 units).
            fun px(v: Double, m: Double) = (v - m + 4.0) * 16
            File(args[2]).writeText("source\tsewn_or_rejected\tx\ty\tpx\tpy\tarea\twidth_max\twidth_p90\tturn_p90\twin5_max\tratio_p90\tnormal_p90\tcurve_ratio_p10\n" +
                NarrowSatin.Stats.bands.joinToString("\n") { b -> listOf(b.source, if (b.rejected) "rejected" else "accepted", "%.1f".format(b.x), "%.1f".format(b.y),
                    "%.0f".format(px(b.x, minX)), "%.0f".format(px(b.y, minY)), "%.1f".format(b.area), "%.2f".format(b.widthMax), "%.2f".format(b.widthP90),
                    "%.1f".format(b.turnP90), "%.1f".format(b.turnWin5Max), "%.2f".format(b.ratioP90), "%.1f".format(b.normalP90), "%.2f".format(b.curveRatioP10.coerceAtMost(9999.0))).joinToString("\t") } + "\n")
            println("PIECES ${NarrowSatin.Stats.bands.size} min ($minX,$minY)"); return
        }
        if (args[0] == "diagnose") { // diagnose <svg-dir> <out-prefix> <id>: uncovered travel segments OFF/ON + mirror mismatches with reasons
            val c = loadCase(File(args[1]), args[3]); val out = File(args[2])
            val text = StringBuilder()
            for (mode in NarrowSatin.Experiment.entries) {
                NarrowSatin.Stats.reset()
                val r = VectorArt.render(c.art, c.width, name = args[3], hoop = c.hoop, narrowSatin = mode)
                val groups = NarrowSatin.lastGroups
                fun mm(x: io.github.linker2k.myembro.engine.inkstitch.stitch_plan.Stitch) = Coordinate(Units.pixelsToMm(x.x), Units.pixelsToMm(x.y))
                val tree = org.locationtech.jts.index.strtree.STRtree()
                data class Seg(val gi: Int, val si: Int, val line: LineString, val kind: String)
                val travel = ArrayList<Seg>()
                groups.forEachIndexed { gi, g -> g.stitches.zipWithNext().forEachIndexed { si, (x, y) -> if (!y.jump) {
                    val l = factory.createLineString(arrayOf(mm(x), mm(y))); tree.insert(l.envelopeInternal, Seg(gi, si, l, ""))
                    if ("travel" in y.tags) travel += Seg(gi, si, l, "fill-travel") else if ("myembro.travel" in y.tags) travel += Seg(gi, si, l, "our-travel") } }
                    if (gi + 1 < groups.size) { val b = groups[gi + 1]; val p = g.stitches.lastOrNull(); val q = b.stitches.firstOrNull()
                        if (p != null && q != null && !g.trimAfter && g.color == b.color) { val l = factory.createLineString(arrayOf(mm(p), mm(q)))
                            val ours = g.stitches.any { "myembro.satin" in it.tags } || b.stitches.any { "myembro.satin" in it.tags }
                            if (l.length in 0.1..3.0) travel += Seg(gi, Int.MAX_VALUE, l, if (ours) "move-touching-our-satin" else "move") } } }
                val rows = travel.mapNotNull { t ->
                    val env = org.locationtech.jts.geom.Envelope(t.line.envelopeInternal).apply { expandBy(SatinCoverage.allowedDistanceMm) }
                    @Suppress("UNCHECKED_CAST") val later = (tree.query(env) as List<Seg>).filter { (it.gi > t.gi || (it.gi == t.gi && it.si > t.si)) && groups[it.gi].color == groups[t.gi].color }.map { it.line }
                    val u = if (later.isEmpty()) t.line.length else diff(t.line, factory.createMultiLineString(later.toTypedArray()).buffer(SatinCoverage.allowedDistanceMm)).length
                    if (u > 0.01) Triple(t, u, groups[t.gi].color?.let { Integer.toHexString(it.color) }) else null }
                text.append("== ${mode.name} uncovered travel total %.2f mm in %d segments\n".format(rows.sumOf { it.second }, rows.size))
                rows.groupBy { it.first.kind }.forEach { (k, v) -> text.append("   kind %s: %.2f mm, %d segments\n".format(k, v.sumOf { it.second }, v.size)) }
                for ((t, u, col) in rows.sortedByDescending { it.second }.take(12)) text.append("   %s %.2fmm uncovered of %.2fmm at (%.2f,%.2f)->(%.2f,%.2f) group %d thread %s\n".format(
                    t.kind, u, t.line.length, t.line.getCoordinateN(0).x, t.line.getCoordinateN(0).y, t.line.getCoordinateN(1).x, t.line.getCoordinateN(1).y, t.gi, col))
                if (mode == NarrowSatin.Experiment.ON) {
                    val shapes = r.parts.filter { it.paths.isNotEmpty() }.map { it to PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry }.filter { (_, g) -> !g.isEmpty && g.area > 0 }
                        .map { (part, g) -> Triple(part, g.centroid.coordinate, g.area) }
                    text.append("== mirror mismatches (ON)\n")
                    for ((part, cc, area) in shapes) if (cc.x > 0.5) {
                        val twin = shapes.filter { (_, d, a2) -> hypot(d.x + cc.x, d.y - cc.y) < 0.5 && kotlin.math.abs(a2 - area) < 0.05 * area }.minByOrNull { (_, d, _) -> hypot(d.x + cc.x, d.y - cc.y) } ?: continue
                        if (twin.first.method == part.method) continue
                        fun why(p: Coordinate) = NarrowSatin.Stats.pieceLog.map { it.split("\t") }.filter { hypot(it[0].toDouble() - p.x, it[1].toDouble() - p.y) < 0.6 }
                            .joinToString(" | ") { "${it[3]}: ${it.getOrElse(4) { "" }}" }.ifEmpty { "not offered to satin (main rule / not satin-preferred)" }
                        text.append("   right (%.1f,%.1f) a=%.1f %s  <->  left (%.1f,%.1f) %s\n     right: %s\n     left:  %s\n".format(cc.x, cc.y, area, part.method, twin.second.x, twin.second.y, twin.first.method, why(cc), why(twin.second)))
                    }
                }
            }
            out.writeText(text.toString()); print(text); return
        }
        if (args[0] == "simplelog") { // simplelog <svg-dir> <out.tsv> <id>: SIMPLE one-stroke reasons per satin-preferred piece
            val c = loadCase(File(args[1]), args[3]); NarrowSatin.Stats.reset()
            VectorArt.render(c.art, c.width, name = args[3], hoop = c.hoop, narrowSatin = NarrowSatin.Experiment.ON)
            File(args[2]).writeText("x\ty\tarea\treason\n" + NarrowSatin.Stats.simpleLog.distinct().joinToString("\n") + "\n")
            println("SIMPLELOG ${NarrowSatin.Stats.simpleLog.distinct().size} pieces"); return
        }
        if (args[0] == "jumpcheck") { jumpCheck(File(args[1]), File(args[2]), args[3].split(',')); return }
        if (args[0] == "travelcheck") { travelCheck(File(args[1]), File(args[2]), args[3].split(',')); return }
        if (args[0] == "offcheck") { offCheck(File(args[1]), args[2].split(','), args.getOrNull(3)?.let(::File)); return }
        val manifest = Json.parseToJsonElement(File("app/src/main/assets/samples/manifest.json").readText())
            .jsonObject.getValue("samples").jsonArray.map { it.jsonObject }
        val catalog = Json.parseToJsonElement(File("tools/samples/catalog.json").readText()).jsonObject.getValue("designs").jsonArray.map { it.jsonObject }
        if (args[0] == "partdiff") {
            // Test expectation basis (2026-11-26): per region, main (VectorArt.render) vs app default (renderApp) method.
            // usage: partdiff <svg-file> <width-mm>[,<width-mm>...]
            val art = VectorArt.parseSvg(File(args[1]).readText())
            for (w in args[2].split(',').map { it.toDouble() }) {
                val off = VectorArt.render(art, w, captureRegions = true); val app = VectorArt.renderApp(art, w)
                println("PARTDIFF\twidth=$w\tstitches off=${off.pattern.stitches.size} app=${app.pattern.stitches.size}")
                val am = app.parts.associateBy { it.regionId }
                for (p in off.parts) { val q = am[p.regionId]
                    println("PART\t$w\t${p.regionId}\t${p.role}\t%06x\t%.2fmm2\toff=${p.method}\tapp=${q?.method}${if (q?.method != p.method) "\tCHANGED" else ""}".format(p.thread.color and 0xFFFFFF, p.areaMm2)) }
            }
            return
        }
        if (args[0] == "rendertime") {
            // Wall time of one render per JVM (2026-11-24): OFF = main's path as ShapeObject called it before (captureRegions),
            // APP = the same steps as VectorArt.renderApp with a counter on the render calls (ON renders = guard rounds).
            // usage: rendertime <svg-dir> <out-dir> <key> <OFF|APP>; prints one TSV line, writes <key>-T<mode>.pes.
            val (art, width, hoop) = loadDesign(File(args[1]), args[3], manifest, catalog); val key = args[3]
            var renders = 0; var onRenders = 0
            val t0 = System.nanoTime()
            val r = if (args[4] == "OFF") VectorArt.render(art, width, name = key, hoop = hoop, captureRegions = true).also { renders = 1 }
                else synchronized(NarrowSatin) { NarrowSatin.Stats.v3Log.clear()
                    NarrowSatin.renderSimple { mode, deny -> NarrowSatin.Stats.reset(); renders++; if (mode == NarrowSatin.Experiment.ON) onRenders++
                        val s0 = System.currentTimeMillis()
                        VectorArt.render(art, width, name = key, regionOverride = null, captureRegions = true, hoop = hoop, myThreads = art.myThreads, narrowSatin = mode, narrowDeny = deny)
                            .also { val s1 = System.currentTimeMillis()
                                // Profile marks (2026-11-25): epoch ms of each render, for JFR sample attribution; pieces = SIMPLE attempts logged.
                                println("RENDERMARK\t$key\t$renders\t$mode\t$s0\t$s1\t${s1 - s0}\tdeny=${deny.size}\tpieces=${NarrowSatin.Stats.pieceLog.size}" +
                                    "\taccepted=${NarrowSatin.Stats.pieceLog.count { it.split("\t")[3] == "accepted" }}\treasons=${NarrowSatin.Stats.pieceLog.sumOf { l -> l.split("\t")[4].split("; ").count { it.isNotEmpty() } }}")
                                System.out.flush() } } }
                .also { println("GUARDEND\t${System.currentTimeMillis()}") }
            val ms = (System.nanoTime() - t0) / 1_000_000
            val pes = PesWriter.write(PesWriter.prepareForOutput(r.pattern), PesWriteSettings(hoop = HoopSpec.H130x180))
            File(args[2], "$key-T${args[4]}.pes").writeBytes(pes)
            val denied = NarrowSatin.Stats.v3Log.map { it.split("\t")[1] }.toSet().size
            println("RENDERTIME\t$key\t${args[4]}\t$ms\t$renders\t${if (args[4] == "OFF") "" else onRenders}\t${if (args[4] == "OFF") "" else denied}\t${pes.size}")
            return
        }
        if (args[0] == "appcheck") {
            // App default check (2026-11-23): VectorArt.renderApp (no env switches) vs saved ON PES of earlier runs.
            // usage: appcheck <svg-dir> <out-dir> <keys> <ref-dir>[,<ref-dir>...] — first ref dir holding <key>-ON.pes wins.
            val out = File(args[2]).apply { mkdirs() }; val refs = args[4].split(',').map(::File)
            for (key in args[3].split(',')) {
                val (art, width, hoop) = loadDesign(File(args[1]), key, manifest, catalog)
                val t0 = System.nanoTime()
                val r = VectorArt.renderApp(art, width, name = key, hoop = hoop)
                val ms = (System.nanoTime() - t0) / 1_000_000
                val pes = PesWriter.write(PesWriter.prepareForOutput(r.pattern), PesWriteSettings(hoop = HoopSpec.H130x180))
                File(out, "$key-APP.pes").writeBytes(pes)
                val ref = refs.map { File(it, "$key-ON.pes") }.firstOrNull { it.isFile }
                val same = ref != null && ref.readBytes().contentEquals(pes)
                println("APPCHECK $key ${if (same) "SAME" else "DIFF"} ref=${ref?.parentFile?.name} bytes=${pes.size} render_ms=$ms")
            }
            return
        }
        val input = File(args[0]); val out = File(args[1]).apply { mkdirs() }
        for (key in args[2].split(',')) {
            val done = File(out, "$key.json")
            if (done.isFile) { println("SKIP $key (done)"); continue }
            val (art, width, hoop) = loadDesign(input, key, manifest, catalog)
            val row = buildJsonObject {
                put("id", key); put("width_mm", "%.1f".format(width).toDouble())
                for (mode in NarrowSatin.Experiment.entries) {
                    val t0 = System.nanoTime()
                    // SATIN_ALT_GUARD=1: ON through NarrowSatin.renderGuarded (shapes that add jumps stay OFF).
                    val guard = System.getenv("SATIN_ALT_GUARD") == "1" && mode == NarrowSatin.Experiment.ON
                    var shapesOn: Set<Int>? = null
                    NarrowSatin.Stats.reset(); NarrowSatin.Stats.v3Log.clear()
                    // App default since 2026-11-23 (VectorArt.renderApp); SATIN_ALT_SIMPLEGUARD=0 measures ON without the rules.
                    val simpleGuard = System.getenv("SATIN_ALT_SIMPLEGUARD") != "0" && mode == NarrowSatin.Experiment.ON
                    var denied: Set<String> = emptySet()
                    val r = if (simpleGuard) NarrowSatin.renderSimple { m, deny -> NarrowSatin.Stats.reset(); denied = deny.toSet()
                            VectorArt.render(art, width, name = key, hoop = hoop, narrowSatin = m, narrowDeny = deny, captureRegions = true) }
                        else if (guard) NarrowSatin.renderGuarded({ shapes, m -> VectorArt.render(art, width, name = key, hoop = hoop, narrowSatin = m, narrowShapes = shapes) }, art.shapes.size)
                        .also { shapesOn = it.second }.first
                        else VectorArt.render(art, width, name = key, hoop = hoop, narrowSatin = mode)
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    val kinds = io.github.linker2k.myembro.engine.inkstitch.stitch_plan.MeasureTags.last
                    val (travelTotal, travelUncovered) = travelUncoveredMm(NarrowSatin.lastGroups)
                    val sewnCentroids = r.parts.filter { it.method == StitchTypeRule.Type.SATIN && it.paths.isNotEmpty() }
                        .map { PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry }.filter { !it.isEmpty }.mapNotNull { it.centroid.coordinate }
                    val src = if (mode == NarrowSatin.Experiment.ON) "on" else "off"
                    // Accepted records only, one per piece (rejected variants are tried again and must not be counted).
                    val sewnBands = NarrowSatin.Stats.bands.filter { b -> b.source == src && !b.rejected && sewnCentroids.any { it.distance(Coordinate(b.x, b.y)) < 0.3 } }
                        .distinctBy { "%.2f,%.2f".format(it.x, it.y) }
                    val notBand = sewnBands.count { b -> b.normalP90 > NarrowSatin.BAND_NORMAL_P90 || b.ratioP90 > NarrowSatin.BAND_RATIO_P90 || b.turnP90 > NarrowSatin.BAND_TURN_P90 }
                    val st = NarrowSatin.Stats
                    val ruleCounts = mapOf("jump_rule_tatami" to st.jumpRuleTatami, "jump_kept_pieces" to st.jumpKeptPieces,
                        "split_undone" to st.splitUndone, "split_with_jumps" to st.splitWithJumps, "mixed_pieces" to st.mixedPieces)
                    val c = VectorArt.render(art, width, name = key, hoop = hoop, narrowSatin = if (guard && shapesOn!!.isEmpty()) NarrowSatin.Experiment.OFF else mode,
                        narrowShapes = shapesOn, captureRegions = true, narrowDeny = denied)
                    val m = metrics(r, c, hoop)
                    if (System.getenv("SATIN_ALT_PIECES") == "1") writePieces(key, mode, r, c, out)
                    if (io.github.linker2k.myembro.engine.inkstitch.stitch_plan.MeasureTags.enabled) writeSegs(key, mode, r, c, kinds, out)
                    // Connected same-colour spaces holding satin and tatami (Stage 8 definition), and SIMPLE v3 denials.
                    val sp = c.parts.filter { it.paths.isNotEmpty() && it.method != StitchTypeRule.Type.RUNNING }
                        .map { it to PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry }.filter { !it.second.isEmpty && it.second.area > 0 }
                        .map { (part, g) -> NarrowSatin.SpacePiece(g, part.thread.color, part.method, false) }
                    val mixedSpaces = NarrowSatin.connectedSpaces(sp).count { idx -> idx.any { sp[it].method == StitchTypeRule.Type.SATIN } && idx.any { sp[it].method == StitchTypeRule.Type.TATAMI } }
                    val v3 = NarrowSatin.Stats.v3Log.toList()
                    // Needle-down length beyond the block (source footprint + SatinCoverage tolerance 0.27mm).
                    val allowed = VectorArt.footprintMm(art, width).buffer(SatinCoverage.allowedDistanceMm)
                    var outsideLen = 0.0
                    for (ch in needleLines(r.pattern).chunked(2000)) outsideLen += diff(factory.createMultiLineString(ch.toTypedArray()), allowed).length
                    val strict = NarrowSatin.sameColorJumps(r.pattern).size
                    put(mode.name, JsonObject(m + ("render_ms" to JsonPrimitive(ms)) + ruleCounts.mapValues { JsonPrimitive(it.value) } +
                        ("travel_outside_mm" to JsonPrimitive("%.2f".format(outsideLen).toDouble())) + ("strict_jumps" to JsonPrimitive(strict)) +
                        ("travel_total_mm" to JsonPrimitive("%.2f".format(travelTotal).toDouble())) + ("travel_uncovered_mm" to JsonPrimitive("%.2f".format(travelUncovered).toDouble())) +
                        ("band_pieces_sewn" to JsonPrimitive(sewnBands.size)) + ("not_band_pieces" to JsonPrimitive(notBand)) +
                        ("mixed_spaces" to JsonPrimitive(mixedSpaces)) + ("v3_denied_mixed" to JsonPrimitive(v3.count { it.startsWith("mixed") })) +
                        ("v3_denied_coverage" to JsonPrimitive(v3.count { it.startsWith("coverage") })) +
                        ("min_piece_coverage" to JsonPrimitive("%.4f".format(NarrowSatin.Stats.pieceCoverage.values.minOrNull() ?: 1.0).toDouble())) +
                        ("min_rule_coverage" to JsonPrimitive("%.5f".format(NarrowSatin.Stats.ruleCoverage.values.minOrNull() ?: 1.0).toDouble()))))
                    val pes = PesWriter.write(PesWriter.prepareForOutput(r.pattern), PesWriteSettings(hoop = HoopSpec.H130x180))
                    File(out, "$key-${mode.name}.pes").writeBytes(pes)
                    if (System.getenv("SATIN_ALT_PNG") != "0") png(PesReader.read(pes), File(out, "$key-${mode.name}.png"))
                    println("DONE $key $mode $m"); System.out.flush()
                }
            }
            done.writeText(row.toString() + "\n")
        }
        val rows = JsonArray(args[2].split(',').mapNotNull { File(out, "$it.json").takeIf(File::isFile)?.let { f -> Json.parseToJsonElement(f.readText()) } })
        File(out, "results.json").writeText(Json { prettyPrint = true }.encodeToString(JsonArray.serializer(), rows) + "\n")
    }
}
