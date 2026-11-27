// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.linker2k.myembro.engine.inkstitch.stitch_plan

/**
 * Measurement only (exp/satin-alt, SATIN_ALT_TAGLOG=1): the stitch kind of every final pattern command of the last
 * [GeneratedPatternProcessor.fromGroups] call, so a harness can split needle segments by source. Off by default; it
 * never changes stitches, commands or region owners (output PES bytes are the same; checked by the harness).
 */
object MeasureTags {
    @Volatile var enabled: Boolean = System.getenv("SATIN_ALT_TAGLOG") == "1"
    const val SEP = "\u0001"
    /** One entry per final command; "inserted" = command added after planning (PEC jump/trim). */
    @Volatile var last: List<String> = emptyList()

    fun kind(s: Stitch): String {
        val t = s.tags
        return when {
            s.isLock -> "lock"
            "tatami_fill" in t -> (if ("fill_underlay" in t) "fill_underlay" else "fill_top") +
                (if ("m.travel" in t) ":travel" else if ("m.fill_row_start" in t) ":row_start" else if ("m.fill_row_end" in t) ":row_end" else if ("m.fill_row" in t) ":row" else ":untagged")
            "satin_column_underlay" in t -> "satin_underlay"
            "satin_column" in t -> "satin_top"
            s.isJump -> "jump"
            "running_stitch" in t || "travel" in t -> "running"
            else -> "other:" + t.filterNot { it.startsWith("myembro.") }.sorted().joinToString(",")
        }
    }
}
