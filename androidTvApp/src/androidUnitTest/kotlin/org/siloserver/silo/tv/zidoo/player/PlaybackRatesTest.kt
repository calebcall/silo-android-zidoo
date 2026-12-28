package org.siloserver.silo.tv.zidoo.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRatesTest {
    @Test fun acceptsOnlyUnambiguousFrameRateValues() {
        assertEquals(24.0, PlaybackRates.parseFps("24"))
        assertEquals(23.976, PlaybackRates.parseFps(" 23.976 "))
        assertEquals(24000.0 / 1001.0, PlaybackRates.parseFps("24000/1001"))
        for (bad in listOf("", "24fps", "24.0 Hz", "23976", "24000/0", "0/0", "-30", "Infinity",
            "NaN", "1e2", "24/1/1", "24/ 1", "24/+", "24.0.0", "60,0", "0", "241", "1".repeat(25))) {
            assertEquals(null, PlaybackRates.parseFps(bad))
        }
    }

    @Test fun doesNotConflateFractionalAndWholeRates() {
        fun multiple(fps: Double, hz: Double) = checkNotNull(PlaybackRates.sample(fps, hz)).multiple
        assertEquals(1, multiple(23.976, 23.98))
        assertEquals(2, multiple(29.97, 59.94))
        assertEquals(5, multiple(24.0, 120.0))
        assertEquals(null, multiple(24.0, 60.0))
        assertEquals(null, multiple(23.976, 24.0))
        assertEquals(null, multiple(59.94, 60.0))
        assertEquals(null, multiple(60.0, 30.0))
        assertEquals(null, multiple(23.976, 120.0))
    }

    @Test fun pairedValuesAreRequiredAndDisplayedInExplicitUnits() {
        for (bad in listOf(null, -1.0, 0.0, 1000.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals(null, PlaybackRates.sample(bad, 60.0))
            assertEquals(null, PlaybackRates.sample(24.0, bad))
        }
        val film = checkNotNull(PlaybackRates.sample(23.97602397, 59.94005994))
        assertEquals("23.976 fps", film.frameRate)
        assertEquals("59.94 Hz", film.displayRate)
        assertEquals("2.5×", film.ratio)
        assertEquals("24 fps", PlaybackRates.sample(24.0, 60.0)?.frameRate)
        assertEquals("60 Hz", PlaybackRates.sample(24.0, 60.0)?.displayRate)
    }

    @Test fun waitsForASecondReadingAndRetainsTheLastStablePair() {
        val stats = StablePlaybackRates()
        val film = checkNotNull(PlaybackRates.sample(24.0, 24.0))
        val menu = checkNotNull(PlaybackRates.sample(24.0, 60.0))
        stats.observe(menu)
        stats.observe(film)
        stats.observe(null)
        stats.observe(film)
        assertEquals(null, stats.confirmed)
        stats.observe(PlaybackRates.sample(24.0, 24.0))
        assertEquals(film, stats.confirmed)
        stats.observe(menu)
        assertTrue(stats.confirmed == film)
        stats.observe(menu)
        assertEquals(menu, stats.confirmed)
    }
}
