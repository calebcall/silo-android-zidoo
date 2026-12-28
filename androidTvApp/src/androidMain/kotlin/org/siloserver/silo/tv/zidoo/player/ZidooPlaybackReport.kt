package org.siloserver.silo.tv.zidoo.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.siloserver.silo.model.playback.PlaybackDelivery

/** Result at stop time. A completed stop does not prove how Silo applied the position. */
internal enum class PlaybackExit(val label: String) {
    Closing("Ending session…"),
    NoSample("No final position available"),
    Untracked("No resume update sent"),
    Completed("Stop completed"),
    Settled("No retry needed"),
    Pending("Saved locally for sync"),
    Unknown("Sync unconfirmed"),
}

/** Acceptance means the existing policy allowed progress. It cannot prove
 * the first frame matched the requested point or rule out a manual seek. */
internal enum class ResumeCheck(val label: String) {
    NoSample("No valid position"),
    Early("Early position ignored"),
    Retried("Retry unconfirmed"),
    Accepted("Position accepted"),
    AfterRetry("Accepted after retry"),
}

/** One process-local report, owned by the main thread except for the exit StateFlow. A new attempt replaces
 * the old object, so late callbacks can update only their original report.
 * No titles, identifiers, stream URLs, positions or absolute clock values. */
internal class ZidooPlaybackReport {
    private var latest: Attempt? = null

    fun begin(generation: Long): Attempt = Attempt(generation).also { latest = it }

    fun forViewer(generation: Long): Attempt? = latest?.takeIf { it.generation == generation }

    class Attempt(val generation: Long) {
        private val ending = MutableStateFlow<PlaybackExit?>(null)
        val exit: StateFlow<PlaybackExit?> get() = ending

        private var usedLastStatus = false

        fun endUntracked() {
            if (handoffMs != null) ending.compareAndSet(null, PlaybackExit.Untracked)
        }

        fun closing(hasPosition: Boolean, usedLastStatus: Boolean = false) {
            if (handoffMs == null || ending.value != null) return
            this.usedLastStatus = hasPosition && usedLastStatus
            ending.value = if (hasPosition) PlaybackExit.Closing else PlaybackExit.NoSample
        }

        // The application-owned stop can finish after the dialog has opened,
        // after switching profiles, or after another movie replaced this attempt.
        fun closed(outcome: ZidooStopOutcome) {
            val result = when (outcome) {
                ZidooStopOutcome.Completed -> PlaybackExit.Completed
                ZidooStopOutcome.SettledAfterCleanup -> PlaybackExit.Settled
                ZidooStopOutcome.Pending -> PlaybackExit.Pending
                ZidooStopOutcome.Unconfirmed -> PlaybackExit.Unknown
            }
            ending.compareAndSet(PlaybackExit.Closing, result)
        }

        private var refusal: PlaybackRefusal? = null
        private var declined: PlaybackDelivery? = null
        private var videoSize: String? = null
        private val observedRates = StablePlaybackRates()
        var before: PlaybackDisplay? = null
            private set
        val during get() = observedRates.display
        val rates get() = observedRates.confirmed

        fun observeRates(pair: PlaybackRates?, mode: PlaybackDisplay? = null) {
            if (playingMs != null && ending.value == null) observedRates.observe(pair, mode)
        }

        var handoffMs: Long? = null
            private set
        var playingMs: Long? = null
            private set

        private val preparing get() = handoffMs == null && declined == null && refusal == null

        fun failed(reason: PlaybackIssue) = failed(reason.refusal)

        fun failed(reason: PlaybackRefusal) {
            if (preparing) refusal = reason
        }

        fun refused(delivery: PlaybackDelivery) {
            if (preparing) declined = delivery
        }

        var resume: ResumeCheck? = null
            private set

        private var sentSource: ZidooSourceFile? = null
        val source: ZidooSourceFile? get() = sentSource.takeIf { playingMs != null }

        fun launched(
            elapsedMs: Long, checkingResume: Boolean = false, source: ZidooSourceFile? = null,
            display: PlaybackDisplay? = null,
        ) {
            if (!preparing) return
            before = display
            sentSource = source
            handoffMs = elapsedMs.coerceAtLeast(0)
            if (checkingResume) resume = ResumeCheck.NoSample
        }

        // Only valid, session-matched status or the native activity result.
        // Never retain the requested offset, observed position or elapsed time.
        fun resumeSample(accepted: Boolean) {
            if (ending.value != null) return
            resume = when (resume) {
                ResumeCheck.NoSample, ResumeCheck.Early ->
                    if (accepted) ResumeCheck.Accepted else ResumeCheck.Early
                ResumeCheck.Retried -> if (accepted) ResumeCheck.AfterRetry else ResumeCheck.Retried
                else -> return
            }
        }

        fun retryingResume() {
            if (ending.value == null && resume == ResumeCheck.Early) resume = ResumeCheck.Retried
        }

        // Called only for a validated status matching this exact stream.
        fun matched(elapsedMs: Long, paused: Boolean, width: Int? = null, height: Int? = null) {
            val sent = handoffMs ?: return
            if (paused || elapsedMs < sent || ending.value != null) return
            if (playingMs == null) playingMs = elapsedMs
            // Early status may omit video dimensions. Require both from
            // one playing sample. Never display arbitrary firmware strings.
            if (videoSize == null && width != null && height != null &&
                width in 64..8192 && height in 64..8192
            ) videoSize = "$width × $height"
        }

        val summary: String
            get() = when {
                playingMs != null -> "Direct play confirmed"
                handoffMs != null -> "Playback unconfirmed"
                declined == PlaybackDelivery.SERVER_TRANSCODE_HLS -> "Transcode declined"
                declined == PlaybackDelivery.SERVER_REMUX_HLS ||
                    declined == PlaybackDelivery.SERVER_REMUX_PROGRESSIVE -> "Remux declined"
                declined != null -> "Direct play unavailable"
                else -> refusal?.heading ?: "Preparation ended"
            }

        val explanation: String
            get() = when {
                usedLastStatus -> {
                    val detail = videoSize?.let { "$it video. " }
                        ?: if (playingMs == null) "Playback unconfirmed. " else ""
                    detail + "Silo used the last matching player status for the stop position."
                }
                videoSize != null -> "Zidoo reported $videoSize video while playing the original file from Silo."
                playingMs != null -> "The native player reported playing the original file from Silo."
                handoffMs != null -> "Silo handed off the original file. No matching playing status arrived before exit."
                declined != null -> "Silo’s offer did not meet this player’s direct play requirements."
                else -> refusal?.hint ?: "Playback preparation ended before the native player opened."
            }
    }

    companion object {
        val local = ZidooPlaybackReport()
    }
}
