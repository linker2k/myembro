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
        var left = region
        for (c in lines.chunked(2000)) left = diff(left, factory.createMultiLineString(c.toTypedArray()).buffer(SatinCoverage.allowedDistanceMm))
        return left.area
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
            PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry })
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
        val shapes = result.parts.filter { it.paths.isNotEmpty() }.map { it to PolygonRegion.fromPaths(it.paths, FillRule.EVEN_ODD).geometry }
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
            put("cell05_max", cells.values.maxOrNull() ?: 0)
            put("blockers", report.severityCounts[Severity.BLOCKER] ?: 0)
            put("blocking_codes", JsonArray(report.findings.filter { it.severity == Severity.BLOCKER }.map { JsonPrimitive(it.code.toString()) }.distinct()))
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

    @JvmStatic fun main(args: Array<String>) {
        if (args[0] == "offcheck") { offCheck(File(args[1]), args[2].split(','), args.getOrNull(3)?.let(::File)); return }
        val input = File(args[0]); val out = File(args[1]).apply { mkdirs() }
        val manifest = Json.parseToJsonElement(File("app/src/main/assets/samples/manifest.json").readText())
            .jsonObject.getValue("samples").jsonArray.map { it.jsonObject }
        val catalog = Json.parseToJsonElement(File("tools/samples/catalog.json").readText()).jsonObject.getValue("designs").jsonArray.map { it.jsonObject }
        for (key in args[2].split(',')) {
            val done = File(out, "$key.json")
            if (done.isFile) { println("SKIP $key (done)"); continue }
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
            val row = buildJsonObject {
                put("id", key); put("width_mm", "%.1f".format(width).toDouble())
                for (mode in NarrowSatin.Experiment.entries) {
                    val t0 = System.nanoTime()
                    val r = VectorArt.render(art, width, name = key, hoop = hoop, narrowSatin = mode)
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    val c = VectorArt.render(art, width, name = key, hoop = hoop, narrowSatin = mode, captureRegions = true)
                    val m = metrics(r, c, hoop)
                    put(mode.name, JsonObject(m + ("render_ms" to JsonPrimitive(ms))))
                    val pes = PesWriter.write(PesWriter.prepareForOutput(r.pattern), PesWriteSettings(hoop = HoopSpec.H130x180))
                    File(out, "$key-${mode.name}.pes").writeBytes(pes)
                    png(PesReader.read(pes), File(out, "$key-${mode.name}.png"))
                    println("DONE $key $mode $m"); System.out.flush()
                }
            }
            done.writeText(row.toString() + "\n")
        }
        val rows = JsonArray(args[2].split(',').map { Json.parseToJsonElement(File(out, "$it.json").readText()) })
        File(out, "results.json").writeText(Json { prettyPrint = true }.encodeToString(JsonArray.serializer(), rows) + "\n")
    }
}
