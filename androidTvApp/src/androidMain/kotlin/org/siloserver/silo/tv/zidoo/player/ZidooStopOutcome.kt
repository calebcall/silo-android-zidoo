package org.siloserver.silo.tv.zidoo.player

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.siloserver.silo.repository.PlaybackStopRecord

internal enum class ZidooStopOutcome(val notice: String? = null) {
    Completed,
    SettledAfterCleanup,
    Pending("Position saved on this player. Waiting to sync with Silo."),
    Unconfirmed("Could not confirm that Silo saved your position."),
}

/** The session manager can retry during cleanup and still return the first
 * error. Check the coordinator only on failure. Never issue a second stop. */
internal suspend fun finishNativeStop(
    record: () -> PlaybackStopRecord,
    stop: suspend () -> Boolean,
): ZidooStopOutcome {
    try {
        if (stop()) return ZidooStopOutcome.Completed
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
    }
    val evidence = try {
        record()
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        PlaybackStopRecord.Unknown
    }
    return when (evidence) {
        PlaybackStopRecord.Settled -> ZidooStopOutcome.SettledAfterCleanup
        PlaybackStopRecord.PendingPosition -> ZidooStopOutcome.Pending
        PlaybackStopRecord.Unknown -> ZidooStopOutcome.Unconfirmed
    }
}
