package org.siloserver.silo.tv.zidoo.player

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Values supplied by the firmware can be strings or JSON numbers. Ignore
 * ambiguous unit conversions, labels, non-finite values and partial readings. */
@ConsistentCopyVisibility
internal data class PlaybackRates private constructor(
    private val frameMilliHz: Int,
    private val displayMilliHz: Int,
) {
    fun matches(display: PlaybackDisplay) = displayMilliHz == display.milliHz
    val frameRate get() = format(frameMilliHz) + " fps"
    val displayRate get() = format(displayMilliHz) + " Hz"
    val multiple: Int?
        get() {
            val nearest = (displayMilliHz.toDouble() / frameMilliHz).roundToInt()
            // Allow normal rounding (23.98 vs 23.976), but keep fractional
            // broadcast rates distinct from 24, 30 and 60.
            return nearest.takeIf {
                it >= 1 && abs(displayMilliHz - it * frameMilliHz) <= displayMilliHz * 0.00025
            }
        }
    val ratio: String
        get() = String.format(Locale.US, "%.3f", displayMilliHz.toDouble() / frameMilliHz)
            .trimEnd('0').trimEnd('.') + "×"

    companion object {
        private fun format(value: Int) = String.format(Locale.US, "%.3f", value / 1000.0)
            .trimEnd('0').trimEnd('.')

        private val rate = Regex("[0-9]{1,3}(?:[.][0-9]{1,9})?")
        private fun decimal(value: String): Double? = value.takeIf(rate::matches)?.toDoubleOrNull()

        fun parseFps(value: String): Double? {
            if (value.length !in 1..24) return null
            val text = value.trim()
            val result = if ('/' in text) {
                val a = text.substringBefore('/')
                val b = text.substringAfter('/')
                if (a.length !in 1..6 || b.length !in 1..5 ||
                    !a.all { it in '0'..'9' } || !b.all { it in '0'..'9' }) return null
                a.toInt().toDouble() / b.toInt()
            } else decimal(text) ?: return null
            return result.takeIf { it in 1.0..240.0 }
        }

        fun sample(fps: Double?, hz: Double?): PlaybackRates? {
            if (fps == null || hz == null || fps !in 1.0..240.0 || hz !in 10.0..360.0) return null
            return PlaybackRates((fps * 1000).roundToInt(), (hz * 1000).roundToInt())
        }
    }
}

/** The mode can still be changing when the first status arrives. Only
 * surface a pair observed together on successive matching playing samples. */
internal class StablePlaybackRates {
    private var prior: PlaybackRates? = null
    private var priorMode: PlaybackDisplay? = null
    var display: PlaybackDisplay? = null
        private set
    var confirmed: PlaybackRates? = null
        private set

    fun observe(pair: PlaybackRates?, mode: PlaybackDisplay? = null) {
        val reading = pair?.takeIf { mode == null || it.matches(mode) }
        if (mode == priorMode) {
            // A resolution change can leave Hz unchanged. Discard the old
            // pair even then, and never resurrect it on a later switch back.
            if (mode != null && mode != display) {
                display = mode
                confirmed = null
            }
            if (reading != null && reading == prior && mode == display) confirmed = reading
        }
        prior = reading
        priorMode = mode
    }
}
