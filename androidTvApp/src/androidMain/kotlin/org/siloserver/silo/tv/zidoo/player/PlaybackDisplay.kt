package org.siloserver.silo.tv.zidoo.player

import java.util.Locale
import kotlin.math.roundToInt

/** Android's display mode, which may describe the UI rather than the HDMI signal. */
@ConsistentCopyVisibility
internal data class PlaybackDisplay private constructor(
    val width: Int, val height: Int, val milliHz: Int,
) {
    val label: String get() {
        val hz = String.format(Locale.US, "%.3f", milliHz / 1000.0).trimEnd('0').trimEnd('.')
        return "$width × $height · $hz Hz"
    }

    companion object {
        fun sample(width: Int, height: Int, hz: Double): PlaybackDisplay? {
            if (width !in 64..8192 || height !in 64..8192 || hz !in 10.0..360.0) return null
            return PlaybackDisplay(width, height, (hz * 1000).roundToInt())
        }
    }
}
