package org.siloserver.silo.tv.zidoo.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.common.player.VideoSessionStartV3
import org.siloserver.silo.network.ApiResult

class ZidooPlaybackFailureTest {
    private val privateText = "private-source"
    private fun error(code: Int) = ApiResult.Error(code, privateText, privateText)

    @Test fun failureHintsNeverQuoteRemoteResponseOrExceptionText() {
        val failures = listOf(
            error(401), error(403), error(410), error(429), error(503), error(500),
            ApiResult.NetworkError(java.net.UnknownHostException(privateText)),
            ApiResult.Success(VideoSessionStartV3.Terminal(privateText, privateText, false)),
        )
        for (result in failures) for (selecting in listOf(true, false)) {
            val hint = nativePlaybackIssue(result, selecting).hint
            assertFalse(privateText in hint)
            assertTrue(hint.isNotBlank())
        }
    }

    @Test fun hintsSeparateMissingItemsFromAdmissionAndTimeoutFromNetworkLoss() {
        assertTrue(nativePlaybackIssue(error(404), true) != nativePlaybackIssue(error(404), false))
        val timeout = ApiResult.NetworkError(java.net.SocketTimeoutException(privateText))
        val offline = ApiResult.NetworkError(java.net.UnknownHostException(privateText))
        assertTrue(nativePlaybackIssue(timeout, true) != nativePlaybackIssue(offline, true))
        assertTrue(nativePlaybackIssue(ApiResult.Success(VideoSessionStartV3.ServerUpgradeRequired), false).hint.contains("Update"))
    }

    @Test fun onlyTheFixedReasonReachesSettings() {
        val report = ZidooPlaybackReport()
        for ((code, reason) in listOf(
            401 to PlaybackIssue.SignIn, 403 to PlaybackIssue.Denied,
            404 to PlaybackIssue.Missing, 410 to PlaybackIssue.Missing,
            408 to PlaybackIssue.Timeout, 504 to PlaybackIssue.Timeout,
            429 to PlaybackIssue.Throttled, 502 to PlaybackIssue.Unavailable,
            503 to PlaybackIssue.Unavailable, 500 to PlaybackIssue.Details,
        )) {
            val last = report.begin(7)
            last.failed(nativePlaybackIssue(error(code), true))
            assertEquals(reason.heading, last.summary)
            assertEquals(reason.hint, last.explanation)
            assertFalse(privateText in last.explanation)
            assertEquals(null, report.forViewer(8))
        }
    }

    @Test fun staleFailuresCannotReplaceANewerOrSuccessfulAttempt() {
        val history = ZidooPlaybackReport()
        val previous = history.begin(2)
        val active = history.begin(3)
        previous.failed(PlaybackIssue.Denied)
        assertEquals(null, history.forViewer(2))
        assertTrue(history.forViewer(3) !== previous)
        assertEquals("Preparation ended", active.summary)
        active.launched(200)
        active.failed(PlaybackIssue.Timeout)
        active.matched(500, false)
        assertEquals("Direct play confirmed", active.summary)
        val newer = history.begin(3)
        assertTrue(history.forViewer(3) !== active)
        newer.refused(org.siloserver.silo.model.playback.PlaybackDelivery.SERVER_TRANSCODE_HLS)
        newer.failed(PlaybackIssue.Native)
        assertEquals("Transcode declined", newer.summary)
    }

    @Test fun theOriginalFailureSurvivesLateCallbacksAndContainsNoPlaybackMeasurements() {
        for (issue in PlaybackIssue.entries) {
            val attempt = ZidooPlaybackReport().begin(1)
            attempt.failed(issue)
            attempt.failed(PlaybackIssue.Native)
            attempt.launched(150)
            attempt.matched(160, false)
            attempt.closing(true)
            assertEquals(issue.heading, attempt.summary)
            assertEquals(issue.hint, attempt.explanation)
            assertEquals(null, attempt.handoffMs)
            assertEquals(null, attempt.playingMs)
            assertEquals(null, attempt.exit.value)
        }
    }
}
