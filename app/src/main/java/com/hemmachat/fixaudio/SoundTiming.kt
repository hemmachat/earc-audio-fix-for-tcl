package com.hemmachat.fixaudio

/** Where the sound comes from: the TV's sound input number, and the key its timing is saved under. */
data class Source(val input: Int, val key: String)

/** The sound timing (ms) a person saved per TV app and HDMI input. Negative = sound earlier, positive = later. */
object SoundTiming {
    const val MIN = -100 // the TV refuses anything lower
    const val MAX = 300
    private const val STEP = 10
    const val APPS_INPUT = 21 // one sound input for Home and every app, so they share one value in the TV

    private const val INPUT = "input:"
    fun inputKey(input: Int) = "$INPUT$input"

    /** Timing to set for this source, or null to leave the TV's own value alone. */
    fun wanted(source: Source?, saved: Map<String, Int>): Int? = when {
        source == null -> null
        source.input != APPS_INPUT -> saved[source.key]
        // an app without its own timing would otherwise inherit the last app's
        saved.keys.any { !it.startsWith(INPUT) } -> saved[source.key] ?: 0
        else -> null
    }

    /** Whether opening Fix Audio should show this screen instead of fixing the Blu-ray sound. */
    fun opensFirst(lastSource: String?) = lastSource != null && !lastSource.startsWith(INPUT)

    fun step(ms: Int, direction: Int): Int =
        ((if (direction > 0) Math.floorDiv(ms, STEP) + 1 else -Math.floorDiv(-ms, STEP) - 1) * STEP).coerceIn(MIN, MAX)

    /** ".../HW16" (an HDMI port) is the TV's sound input 16. */
    fun sourceOfPort(id: String): String? = Regex("""/HW(\d+)$""").find(id)?.let { inputKey(it.groupValues[1].toInt()) }

    /** [rows]: (key, name). Last used first, then those with a timing, then by name. */
    fun order(rows: List<Pair<String, String>>, lastUsed: String?, saved: Set<String>) =
        rows.sortedWith(compareBy({ it.first != lastUsed }, { it.first !in saved }, { it.second.lowercase() }))
}
