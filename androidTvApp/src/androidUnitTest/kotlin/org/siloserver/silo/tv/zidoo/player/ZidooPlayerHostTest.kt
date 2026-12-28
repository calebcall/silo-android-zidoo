package org.siloserver.silo.tv.zidoo.player

import android.content.Intent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.siloserver.silo.model.playback.ProgressPersistenceV3

class ZidooPlayerHostTest {
    @After fun tearDown() = stopKoin()

    @Test fun theDefaultKeepsMedia3AndOrdinaryPlayback() = runTest {
        assertFalse(DefaultZidooPlayerHost.nativeOnly)
        assertEquals(LaunchPlan.Ordinary, launchPlan(DefaultZidooPlayerHost.customStart(Intent())))
    }

    @Test fun lookupFallsBackWithoutKoinOrARegistration() {
        assertSame(DefaultZidooPlayerHost, zidooPlayerHost())
        startKoin {}
        assertSame(DefaultZidooPlayerHost, zidooPlayerHost())
    }

    @Test fun lookupReturnsTheRegisteredHost() {
        val host = object : ZidooPlayerHost {}
        startKoin { modules(module { single<ZidooPlayerHost> { host } }) }
        assertSame(host, zidooPlayerHost())
    }

    @Test fun aRefusedRequestStopsInsteadOfPlayingNormally() {
        assertEquals(LaunchPlan.Stop, launchPlan(CustomStart.Refused))
    }

    @Test fun onlyServerPersistenceSendsProgress() {
        for (persistence in ProgressPersistenceV3.entries) {
            val start = object : CustomStart.Fixed("movie", 1, 2, 3.0, persistence, PlaybackRefusal("a", "b")) {
                override fun allowed() = true
            }
            assertEquals(LaunchPlan.Custom(start, persistence == ProgressPersistenceV3.SERVER), launchPlan(start))
        }
    }

    @Test fun aRefusalReachesTheReportWithItsOwnText() {
        val attempt = ZidooPlaybackReport().begin(1)
        attempt.failed(PlaybackRefusal("Scene unavailable", "Pick another scene."))
        attempt.failed(PlaybackIssue.Native)
        assertEquals("Scene unavailable", attempt.summary)
        assertEquals("Pick another scene.", attempt.explanation)
    }

    @Test fun aLaunchThatSendsNoProgressNeverSavesAPosition() {
        assertNull(finalPosition(sendsProgress = false, returned = 90.0, lastStatus = 60.0))
        assertEquals(90.0, finalPosition(sendsProgress = true, returned = 90.0, lastStatus = 60.0))
        assertEquals(60.0, finalPosition(sendsProgress = true, returned = null, lastStatus = 60.0))
        assertNull(finalPosition(sendsProgress = true, returned = null, lastStatus = null))
    }
}
