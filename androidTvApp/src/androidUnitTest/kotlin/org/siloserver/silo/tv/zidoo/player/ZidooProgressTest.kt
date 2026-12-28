package org.siloserver.silo.tv.zidoo.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZidooProgressTest {
    @Test fun completedProgressLeavesTheNativeResultUsable() = runBlocking {
        val returned = CompletableDeferred<Long>()
        assertEquals(200, reportWhilePlaying(returned) { 200 })
        assertFalse(returned.isCompleted)
        returned.complete(1234L)
        assertEquals(1234L, returned.await())
    }

    @Test fun latePollNeverStartsARequest() = runBlocking {
        val returned = CompletableDeferred(9876L)
        var sent = false
        val result = reportWhilePlaying(returned) { sent = true; 200 }
        assertTrue(result == null)
        assertFalse(sent)
    }

    @Test fun exitReleasesAStalledProgressRequestBeforeSavingTheFinalPosition() = runBlocking {
        withTimeout(2_000) {
            val returned = CompletableDeferred<Long>()
            val pending = CompletableDeferred<Unit>()
            val order = mutableListOf<String>()
            val player = async {
                val result = reportWhilePlaying<Int>(returned) {
                    order += "journal"
                    pending.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        order += "release"
                    }
                }
                assertTrue(result == null)
                order += "stop ${returned.await()}"
            }
            pending.await()
            returned.complete(246725L)
            player.await()
            assertEquals(listOf("journal", "release", "stop 246725"), order)
        }
    }

    @Test fun exitCanUseTheFinalPositionWhileTheStatusSocketIsStillBlocked() = runBlocking {
        val activity = this
        val returned = CompletableDeferred<Long>()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val stopped = async {
            val sample = activity.pollWhilePlaying(returned) {
                started.complete(Unit)
                try {
                    // Simulate a vendor socket read which ignores cancellation.
                    withContext(NonCancellable) { release.await() }
                    100L
                } finally {
                    closed.complete(Unit)
                }
            }
            assertEquals(null, sample)
            returned.await()
        }
        try {
            withTimeout(2_000) { started.await() }
            returned.complete(4490703L)
            assertEquals(4490703L, withTimeoutOrNull(1_000) { stopped.await() })
            assertFalse(closed.isCompleted)
        } finally {
            release.complete(Unit)
        }
        withTimeout(2_000) { closed.await() }
    }

    @Test fun statusReadStillDeliversSamplesAndSkipsRequestsAfterExit() = runBlocking {
        val returned = CompletableDeferred<Int>()
        assertEquals(100, pollWhilePlaying(returned) { 100 })
        assertFalse(returned.isCompleted)
        returned.complete(501)
        var attempted = false
        assertEquals(null, pollWhilePlaying(returned) { attempted = true; 200 })
        assertFalse(attempted)
        assertEquals(501, returned.await())
    }
}
