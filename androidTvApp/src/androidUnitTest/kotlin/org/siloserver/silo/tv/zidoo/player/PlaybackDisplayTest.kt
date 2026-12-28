package org.siloserver.silo.tv.zidoo.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackDisplayTest {
    private val menu = checkNotNull(PlaybackDisplay.sample(1920, 1080, 60.0))
    private val film = checkNotNull(PlaybackDisplay.sample(3840, 2160, 23.97602))
    private val fps = checkNotNull(PlaybackRates.sample(23.976, 23.976))

    @Test fun onlyUsableModesWithExplicitUnits() {
        assertEquals("1920 × 1080 · 60 Hz", menu.label)
        assertEquals("3840 × 2160 · 23.976 Hz", film.label)
        for (hz in listOf(0.0, 999.0, Double.NaN, Double.NEGATIVE_INFINITY)) {
            assertEquals(null, PlaybackDisplay.sample(1920, 1080, hz))
        }
        assertEquals(null, PlaybackDisplay.sample(0, 1080, 60.0))
        assertEquals(null, PlaybackDisplay.sample(1920, 10000, 60.0))
    }

    @Test fun theSameDisplayMustBeStableWhilePlayingAndCannotChangeAfterExit() {
        val report = ZidooPlaybackReport().begin(1)
        report.launched(20, display = menu)
        repeat(2) { report.observeRates(fps, film) }
        assertEquals(menu, report.before)
        assertEquals(null, report.during)
        report.matched(150, false)
        report.observeRates(fps, film)
        report.observeRates(null)
        report.observeRates(fps, film)
        assertEquals(null, report.during)
        report.observeRates(fps, film)
        assertEquals(film, report.during)
        assertEquals(fps, report.rates)
        report.endUntracked()
        repeat(2) { report.observeRates(null, menu) }
        assertEquals(film, report.during)
    }

    @Test fun modeChangeWithoutFpsDoesNotMixNewDisplayWithOldRate() {
        val report = ZidooPlaybackReport().begin(2)
        report.launched(20)
        report.matched(100, false)
        repeat(2) { report.observeRates(fps, film) }
        repeat(2) { report.observeRates(null, menu) }
        assertEquals(menu, report.during)
        assertEquals(null, report.rates)
        repeat(2) { report.observeRates(fps, menu) }
        assertEquals(null, report.rates)
    }

    @Test fun sameRefreshAndSwitchBackBothRequireFreshFrameRateEvidence() {
        val hd = checkNotNull(PlaybackDisplay.sample(1920, 1080, 23.976))
        val readings = StablePlaybackRates()
        repeat(2) { readings.observe(fps, film) }
        assertEquals(fps, readings.confirmed)
        repeat(2) { readings.observe(null, hd) }
        assertEquals(hd, readings.display)
        assertEquals(null, readings.confirmed)
        repeat(2) { readings.observe(null, film) }
        assertEquals(film, readings.display)
        assertEquals(null, readings.confirmed)
        readings.observe(fps, film)
        assertEquals(null, readings.confirmed)
        readings.observe(fps, film)
        assertEquals(fps, readings.confirmed)
    }
}
