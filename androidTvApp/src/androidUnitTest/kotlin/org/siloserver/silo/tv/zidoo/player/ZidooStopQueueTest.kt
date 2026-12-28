package org.siloserver.silo.tv.zidoo.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZidooStopQueueTest {
    @Test fun replayWaitsForTheNewestStopQueuedWhileItWasWaiting() = runBlocking {
        val first = CompletableDeferred<Unit>()
        val last = CompletableDeferred<Unit>()
        val firstJob = ZidooStopQueue.enqueue { first.await() }
        val replay = async(start = CoroutineStart.UNDISPATCHED) { ZidooStopQueue.awaitPending() }
        val lastJob = ZidooStopQueue.enqueue { last.await() }
        try {
            withTimeout(3000) {
                first.complete(Unit)
                firstJob.join()
                // Drain the runBlocking dispatcher so the first join's
                // continuation can see the newer outstanding final position.
                kotlinx.coroutines.yield()
                assertFalse(replay.isCompleted)
                last.complete(Unit)
                replay.await()
                assertTrue(lastJob.isCompleted)
            }
        } finally {
            first.complete(Unit)
            last.complete(Unit)
            lastJob.join()
            replay.cancelAndJoin()
        }
    }

    @Test fun leavingTheReplayScreenNeverCancelsSavingProgress() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val saving = ZidooStopQueue.enqueue { release.await() }
        try {
            withTimeout(3000) {
                val replay = async(start = CoroutineStart.UNDISPATCHED) { ZidooStopQueue.awaitPending() }
                replay.cancelAndJoin()
                assertTrue(saving.isActive)
                release.complete(Unit)
                ZidooStopQueue.awaitPending()
                assertTrue(saving.isCompleted)
                assertFalse(saving.isCancelled)
            }
        } finally {
            release.complete(Unit)
            saving.join()
        }
    }
}
