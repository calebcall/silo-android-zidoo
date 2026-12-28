package org.siloserver.silo.tv.zidoo.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.model.playback.PlaybackDelivery

class ZidooPlaybackReportTest {
    @Test fun refreshEvidenceRequiresConfirmedPlaybackAndNeverTransfersToAnotherAttempt() {
        val reports = ZidooPlaybackReport()
        val report = reports.begin(1)
        val film = checkNotNull(PlaybackRates.sample(24.0, 24.0))
        report.launched(1)
        report.matched(10, true)
        repeat(2) { report.observeRates(film) }
        assertEquals(null, report.rates)
        report.matched(20, false)
        report.observeRates(film)
        assertEquals(null, report.rates)
        report.observeRates(film)
        assertEquals(film, report.rates)
        report.closing(false)
        repeat(2) { report.observeRates(PlaybackRates.sample(24.0, 60.0)) }
        assertEquals(film, report.rates)
        assertEquals(null, reports.forViewer(2)?.rates)
        assertEquals(null, reports.begin(1).rates)
    }

    @Test fun launchAndPauseAloneCannotConfirmPlayback() {
        val last = ZidooPlaybackReport().begin(2)
        last.matched(5, false)
        assertTrue(last.playingMs == null)
        last.launched(270)
        last.matched(245, false)
        last.matched(2100, true)
        assertTrue(last.playingMs == null)
        assertEquals("Playback unconfirmed", last.summary)
        last.matched(3220, false)
        last.matched(7600, false)
        assertEquals(270L, last.handoffMs)
        assertEquals(3220L, last.playingMs)
        assertEquals("Direct play confirmed", last.summary)
    }

    @Test fun nativeVideoSizeNeedsOneValidPlayingSampleAndStaysWithItsViewer() {
        val history = ZidooPlaybackReport()
        val last = history.begin(1)
        last.matched(100, false, 1920, 1080)
        last.launched(200)
        last.matched(190, false, 1920, 1080)
        last.matched(300, true, 1920, 1080)
        last.matched(400, false, 1920, null)
        last.matched(500, false, null, 1080)
        last.matched(600, false, 0, 1080)
        last.matched(700, false, 1920, Int.MAX_VALUE)
        assertTrue("×" !in last.explanation)
        last.matched(800, false, 3840, 1608)
        last.matched(900, false, 1280, 720)
        assertTrue("3840 × 1608" in last.explanation)
        assertEquals(400L, last.playingMs)
        assertEquals(null, history.forViewer(2))
        val next = history.begin(2)
        next.launched(100)
        next.closing(true)
        next.matched(200, false, 1920, 1080)
        assertTrue("×" !in next.explanation)
        assertEquals(null, next.playingMs)
    }

    @Test fun refusalsCannotTurnIntoNativePlayback() {
        for (delivery in PlaybackDelivery.entries) {
            val attempt = ZidooPlaybackReport().begin(1)
            attempt.refused(delivery)
            attempt.launched(1)
            attempt.matched(2, false)
            assertTrue(attempt.handoffMs == null && attempt.playingMs == null)
            if (delivery == PlaybackDelivery.SERVER_TRANSCODE_HLS) {
                assertEquals("Transcode declined", attempt.summary)
            }
        }
    }

    @Test fun exitOnlyDescribesTheStopThatBelongsToThisAttempt() {
        val history = ZidooPlaybackReport()
        for ((outcome, expected) in listOf(
            ZidooStopOutcome.Completed to PlaybackExit.Completed,
            ZidooStopOutcome.SettledAfterCleanup to PlaybackExit.Settled,
            ZidooStopOutcome.Pending to PlaybackExit.Pending,
            ZidooStopOutcome.Unconfirmed to PlaybackExit.Unknown,
        )) {
            val old = history.begin(1)
            old.closing(true)
            assertEquals(null, old.exit.value)
            old.launched(12)
            old.closing(true)
            assertEquals(PlaybackExit.Closing, old.exit.value)
            val next = history.begin(1)
            old.closed(outcome)
            old.closed(ZidooStopOutcome.Completed)
            assertEquals(expected, old.exit.value)
            assertEquals(null, history.forViewer(1)?.exit?.value)
            assertTrue(history.forViewer(1) === next)
            assertEquals(null, history.forViewer(2))
        }
    }

    @Test fun stopPositionFallbackBelongsToTheOriginalAttemptAndDoesNotClaimSync() {
        val history = ZidooPlaybackReport()
        for (paused in listOf(false, true)) {
            val last = history.begin(1)
            last.launched(50)
            last.matched(500, paused, 3840, 2160)
            last.closing(hasPosition = true, usedLastStatus = true)
            last.closing(hasPosition = true)
            last.closed(ZidooStopOutcome.Unconfirmed)
            assertEquals(PlaybackExit.Unknown, last.exit.value)
            assertTrue("last matching player status" in last.explanation)
            assertEquals(!paused, "3840 × 2160" in last.explanation)
            assertEquals(null, history.forViewer(2))
            val next = history.begin(2)
            next.launched(50)
            next.closing(hasPosition = true)
            assertTrue("last matching player status" !in next.explanation)
        }
        val empty = history.begin(2)
        empty.launched(50)
        empty.closing(hasPosition = false, usedLastStatus = true)
        assertTrue("last matching player status" !in empty.explanation)
    }

    @Test fun missingSampleNeverClaimsThatProgressWasSent() {
        val last = ZidooPlaybackReport().begin(1)
        last.launched(10)
        last.closing(false)
        last.closed(ZidooStopOutcome.Completed)
        assertEquals(PlaybackExit.NoSample, last.exit.value)
    }

    @Test fun identityChangesAndLateCallbacksNeverExposePreviousPlayback() {
        val report = ZidooPlaybackReport()
        assertTrue(report.forViewer(1) == null)
        val first = report.begin(1)
        first.launched(100)
        assertTrue(report.forViewer(2) == null)
        val second = report.begin(2)
        first.matched(1123, false)
        assertTrue(report.forViewer(2) === second)
        assertTrue(report.forViewer(1) == null)
        assertTrue(second.playingMs == null && second.handoffMs == null)
        val third = report.begin(2)
        second.launched(349)
        assertTrue(report.forViewer(2) === third)
        assertTrue(third.handoffMs == null)
    }

    @Test fun resumeTracksTheOriginalFailureAndTheCorrectiveSeekSeparatelyFromDirectPlay() {
        val policy = ZidooResumePolicy(2_859_584)
        val last = ZidooPlaybackReport().begin(1)
        last.launched(202, checkingResume = !policy.confirmed)
        assertEquals(ResumeCheck.NoSample, last.resume)
        last.matched(2_100, false)
        last.resumeSample(policy.accept(1_000, 1_900))
        assertEquals("Direct play confirmed", last.summary)
        assertEquals(ResumeCheck.Early, last.resume)
        assertTrue(policy.shouldSeek(2_000, 3_000, false))
        last.retryingResume()
        last.resumeSample(policy.accept(10_406, 13_000))
        assertEquals(ResumeCheck.Retried, last.resume)
        last.closing(false)
        last.resumeSample(true)
        assertEquals(ResumeCheck.Retried, last.resume)
        assertEquals(PlaybackExit.NoSample, last.exit.value)
    }

    @Test fun aValidReturnCanResolveResumeWithoutAnyPlayingSample() {
        for (retry in listOf(false, true)) {
            val policy = ZidooResumePolicy(748_510)
            val last = ZidooPlaybackReport().begin(1)
            last.launched(245, checkingResume = !policy.confirmed)
            if (retry) {
                last.resumeSample(policy.accept(1_500, 3_000))
                last.retryingResume()
            }
            last.resumeSample(policy.accept(748_347, 8_000))
            last.resumeSample(policy.accept(0, 9_000))
            last.retryingResume()
            last.closing(true)
            assertEquals(if (retry) ResumeCheck.AfterRetry else ResumeCheck.Accepted, last.resume)
            assertEquals("Playback unconfirmed", last.summary)
        }
    }

    @Test fun startingOverOrSwitchingProfilesCannotInheritAResumeCheck() {
        val history = ZidooPlaybackReport()
        val old = history.begin(5)
        old.launched(5, checkingResume = true)
        old.resumeSample(false)
        for (start in listOf(0L, 3_000L)) {
            val current = history.begin(6)
            current.launched(5, checkingResume = !ZidooResumePolicy(start).confirmed)
            old.retryingResume()
            current.resumeSample(true)
            current.retryingResume()
            assertEquals(null, history.forViewer(5))
            assertEquals(null, history.forViewer(6)?.resume)
        }
        val declined = history.begin(6)
        declined.refused(PlaybackDelivery.SERVER_REMUX_HLS)
        declined.launched(1, checkingResume = true)
        assertEquals(null, declined.resume)
    }
}
