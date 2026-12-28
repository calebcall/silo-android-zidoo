package org.siloserver.silo.tv.zidoo.player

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

    @Test fun startOverAcceptsZero() {
        val policy = ZidooResumePolicy(0)
        assertTrue(policy.accept(0, 1_000))
        assertFalse(policy.shouldSeek(0, 1_000, false))
    }
}
