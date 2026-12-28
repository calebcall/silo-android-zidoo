package org.siloserver.silo.tv.zidoo.player

import java.net.URI

/** The firmware sends integer milliseconds and status codes, sometimes
 * as strings. Number.toLong() and JSONObject.optLong() would turn NaN or
 * a small negative fraction into a real seek to the beginning. */
internal fun zidooWholeNumber(raw: Any?): Long? {
    val value = when (raw) {
        is Int, is Long, is Short, is Byte -> (raw as Number).toLong()
        is Double, is Float -> {
            val n = (raw as Number).toDouble()
            if (!n.isFinite() || n >= Long.MAX_VALUE.toDouble() || n % 1.0 != 0.0) return null
            n.toLong()
        }
        is String -> {
            val text = raw.trim()
            val point = text.indexOf('.')
            if (point < 0) text.toLongOrNull() else {
                // Some status responses encode whole values with a decimal suffix.
                if (point == text.lastIndex || text.substring(point + 1).any { it != '0' }) return null
                text.substring(0, point).toLongOrNull()
            }
        }
        else -> null
    }
    return value?.takeIf { it >= 0L }
}

internal data class ZidooExitPosition(val milliseconds: Long, val seconds: Double)

/** Keep the raw Bundle value until the same strict conversion used by
 * getPlayStatus. Never advance the resume guard with an invalid exit. */
internal fun zidooExitPosition(raw: Any?, durationSeconds: Double?): ZidooExitPosition? {
    val ms = zidooWholeNumber(raw) ?: return null
    val seconds = zidooPositionSeconds(ms, durationSeconds) ?: return null
    return ZidooExitPosition(ms, seconds)
}

internal fun zidooPositionSeconds(ms: Long, durationSeconds: Double?): Double? {
    if (ms < 0) return null
    val seconds = ms / 1000.0
    val duration = durationSeconds ?: return seconds
    if (seconds > duration + 5.0) return null
    return seconds.coerceAtMost(duration)
}

/**
 * Zidoo firmware can return a bare path instead of the signed HTTP URL.
 * Only accept it if that exact path is Silo's session-scoped original
 * media endpoint. Matching on a title, filename or URL prefix is unsafe.
 */
internal fun matchesZidooStream(
    nativePath: String,
    expectedUrl: String,
    sessionId: String,
): Boolean {
    if (nativePath.isBlank()) return false
    if (nativePath == expectedUrl) return true
    val expectedPath = try {
        URI(expectedUrl).rawPath
    } catch (_: Exception) {
        return false
    }
    return expectedPath == nativePath && (
        nativePath == "/api/v2/stream/$sessionId" ||
            nativePath == "/stream/$sessionId" ||
            nativePath == "/stream/v3/$sessionId"
        )
}

/**
 * Don't turn a failed resume into a history reset. A sample reached from
 * zero in ordinary elapsed time is ambiguous until Zidoo reaches the
 * requested position or demonstrates a seek. Once confirmed, manual
 * backwards seeks (including to zero) are valid progress.
 */
internal class ZidooResumePolicy(private val requestedMs: Long) {
    var confirmed: Boolean = requestedMs <= 3_000L
        private set
    private var attemptedSeek = false

    fun accept(positionMs: Long, elapsedMs: Long): Boolean {
        if (positionMs < 0) return false
        if (confirmed) return true
        if (positionMs >= requestedMs - 3_000L || positionMs > elapsedMs + 5_000L) {
            confirmed = true
        }
        return confirmed
    }

    /** One corrective seek, only during the initial handoff window. Never
     * repeatedly drag the user back after they have started watching. */
    fun shouldSeek(positionMs: Long, elapsedMs: Long, paused: Boolean): Boolean {
        if (confirmed || attemptedSeek || paused || elapsedMs > 15_000L ||
            positionMs < 0 || positionMs > elapsedMs + 5_000L
        ) return false
        attemptedSeek = true
        return true
    }
}
