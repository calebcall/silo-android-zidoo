package org.siloserver.silo.tv.zidoo.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.repository.PlaybackStopRecord

class ZidooStopOutcomeTest {
    @Test fun successSkipsTheJournalLookup() = runBlocking {
        assertEquals(ZidooStopOutcome.Completed, finishNativeStop({ error("unexpected lookup") }) { true })
    }

    @Test fun managerCleanupCanSettleTheInitialFailureWithoutAnotherRequest() = runBlocking {
        var requests = 0
        val result = finishNativeStop({ PlaybackStopRecord.Settled }) { requests++; false }
        assertEquals(ZidooStopOutcome.SettledAfterCleanup, result)
        assertEquals(null, result.notice)
        assertEquals(1, requests)
    }

    @Test fun anExceptionAndARejectionUseTheSameLocalEvidence() = runBlocking {
        for (outcome in listOf(ZidooStopOutcome.Pending, ZidooStopOutcome.Unconfirmed)) {
            val record = if (outcome == ZidooStopOutcome.Pending)
                PlaybackStopRecord.PendingPosition else PlaybackStopRecord.Unknown
            assertEquals(outcome, finishNativeStop({ record }) { false })
            assertEquals(outcome, finishNativeStop({ record }) { error("storage inaccessible") })
            assertTrue(outcome.notice != null)
        }
    }

    @Test fun unreadableJournalCannotLeaveTheExitReportWaiting() = runBlocking {
        assertEquals(ZidooStopOutcome.Unconfirmed, finishNativeStop({ error("unavailable") }) { false })
    }

    @Test fun cancellationCannotTurnIntoAFailureNotice() = runBlocking {
        val ready = CompletableDeferred<Unit>()
        var checked = false
        val work = launch {
            finishNativeStop({ checked = true; PlaybackStopRecord.Unknown }) {
                ready.complete(Unit)
                awaitCancellation()
            }
        }
        ready.await()
        work.cancelAndJoin()
        assertTrue(!checked)
    }
}
