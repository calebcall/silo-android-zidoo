package org.siloserver.silo.tv.zidoo.player

import java.net.URI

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
