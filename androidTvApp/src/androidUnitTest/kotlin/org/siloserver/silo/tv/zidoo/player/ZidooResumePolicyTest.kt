package org.siloserver.silo.tv.zidoo.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZidooResumePolicyTest {
    private val session = "12345678-1234-1234-1234-123456789abc"
    private val path = "/api/v2/stream/$session"
    private val url = "http://silo.local:8096$path?st=fake"

    @Test fun fullUrlAndExactSessionPathMatch() {
        assertTrue(matchesZidooStream(url, url, session))
        assertTrue(matchesZidooStream(path, url, session))
    }

    @Test fun wrongSessionAndGenericPathsNeverMatch() {
        assertFalse(matchesZidooStream("$path-other", url, session))
        assertFalse(matchesZidooStream("/stream/$session", url, session))
        assertFalse(matchesZidooStream("/video.mkv", "http://silo.local/video.mkv?token=fake", session))
        assertFalse(matchesZidooStream("http://other.local$path", url, session))
    }

    @Test fun failedResumeDoesNotReplaceProgressAndSeeksOnlyOnce() {
        val policy = ZidooResumePolicy(2_859_584)
        assertFalse(policy.accept(2_000, 3_000))
        assertTrue(policy.shouldSeek(2_000, 3_000, false))
        assertFalse(policy.shouldSeek(4_000, 5_000, false))
        assertFalse(policy.accept(10_000, 13_000))
        assertTrue(policy.accept(2_859_000, 5_000))
        assertTrue(policy.confirmed)
        assertTrue(policy.accept(0, 15_000))
    }

    @Test fun correctiveSeekDoesNotOverridePauseOrLateManualPlayback() {
        val policy = ZidooResumePolicy(60_000)
        assertFalse(policy.shouldSeek(0, 1_000, true))
        assertFalse(policy.shouldSeek(16_000, 16_000, false))
        assertTrue(policy.accept(30_000, 2_000))
        assertFalse(policy.shouldSeek(0, 3_000, false))
    }

    @Test fun malformedResultsAreNeverMistakenForAnIntentionalRewind() {
        for (value in listOf(null, Double.NaN, Float.NaN, Double.POSITIVE_INFINITY, -0.1, 0.1f, -1,
            "NaN", "1.2", "0.", "1.0.0", "9223372036854775808", Double.MAX_VALUE, true)) {
            assertEquals(null, zidooWholeNumber(value))
        }
        for (value in listOf(0, 0L, 0.0, 0f, "0", "0.000")) assertEquals(0L, zidooWholeNumber(value))
        assertEquals(4_490_703L, zidooWholeNumber("4490703"))
        assertEquals(4_490_703L, zidooWholeNumber(4_490_703.0))
        assertEquals(0.0, zidooPositionSeconds(0, 1800.0))
        assertEquals(1800.0, zidooPositionSeconds(1_805_000, 1800.0))
        assertEquals(null, zidooPositionSeconds(1_805_001, 1800.0))
    }

    @Test fun integerAndTextPlayerResultsPreserveTheSameFinalPosition() {
        for (value in listOf(4_490_703, 4_490_703L, "4490703", " 4490703.000 ")) {
            assertEquals(ZidooExitPosition(4_490_703L, 4490.703), zidooExitPosition(value, 10144.0))
        }
        assertEquals(ZidooExitPosition(0L, 0.0), zidooExitPosition("0", 120.0))
        assertEquals(ZidooExitPosition(125_000L, 120.0), zidooExitPosition("125000", 120.0))
    }

    @Test fun invalidAndUnconfirmedTextExitsCannotResetAnExistingResume() {
        val resume = ZidooResumePolicy(2_859_584)
        for (value in listOf(null, "", "null", "0.", "0.5", "-1", "1e3", "7100000", "9223372036854775808")) {
            assertEquals(null, zidooExitPosition(value, 7010.0))
        }
        val early = checkNotNull(zidooExitPosition("10406", 7010.0))
        assertFalse(resume.accept(early.milliseconds, 13_000))
        assertFalse(resume.confirmed)
    }

    @Test fun startOverAcceptsZero() {
        val policy = ZidooResumePolicy(0)
        assertTrue(policy.accept(0, 1_000))
        assertFalse(policy.shouldSeek(0, 1_000, false))
    }
}
