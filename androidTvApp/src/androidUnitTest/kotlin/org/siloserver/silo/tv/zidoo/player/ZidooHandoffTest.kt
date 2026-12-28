package org.siloserver.silo.tv.zidoo.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.IdentityTransitionKind

class ZidooHandoffTest {
    @Test fun selectingBeforeASwitchCannotLaunchForTheNewViewer() = runBlocking {
        for (kind in IdentityTransitionKind.entries) {
            val barrier = DefaultIdentityTransitionBarrier()
            val original = ZidooLaunchViewer(0, 1, barrier, { 1L }) { true }
            assertTrue(original.current())
            barrier.changing(kind) {}
            assertFalse(original.current())
            assertFalse(original.open { error("stale request") })
            val current = ZidooLaunchViewer(1, 1, barrier, { 1L }) { true }
            assertTrue(current.open { true })
        }
    }

    @Test fun pendingSwitchBeatsLaunchEvenBeforeGenerationIsPublished() = runBlocking {
        withTimeout(3000) {
            val barrier = DefaultIdentityTransitionBarrier()
            val unlock = CompletableDeferred<Unit>()
            barrier.installGate { unlock.await() }
            val viewer = ZidooLaunchViewer(0, 1, barrier, { 1L }) { true }
            val change = async(start = CoroutineStart.UNDISPATCHED) {
                barrier.changing(IdentityTransitionKind.PROFILE_SWITCH) {}
            }
            assertTrue(viewer.current())
            val opening = async(start = CoroutineStart.UNDISPATCHED) {
                viewer.open { error("switch in progress") }
            }
            assertFalse(opening.isCompleted)
            unlock.complete(Unit)
            change.await()
            assertFalse(opening.await())
        }
    }

    @Test fun missingCountersPolicyChangeAndProfilePromptsBlockTheHandoff() = runBlocking {
        val barrier = DefaultIdentityTransitionBarrier()
        var policy = 8L
        var clear = true
        fun viewer(generation: Long = 0, revision: Long = 8) =
            ZidooLaunchViewer(generation, revision, barrier, { policy }) { clear }
        val initial = viewer()
        assertFalse(viewer(generation = -1).open { error("missing viewer") })
        assertFalse(viewer(revision = -1).open { error("missing policy") })
        assertFalse(initial.open { false })
        clear = false
        assertFalse(initial.open { error("blocked by prompt") })
        clear = true
        policy++
        assertFalse(initial.open { error("policy changed") })
        assertTrue(viewer(revision = policy).open { true })
    }

    @Test fun normalLaunchDoesNotShowSyncOrSkipOwnership() = runBlocking {
        var acquired = false
        val handoff = ZidooHandoff()
        assertTrue(handoff.awaitPlaybackSlot({ acquired = true }, { error("no previous save") }))
        assertTrue(acquired)
        handoff.leave(null)
        assertFalse(handoff.awaitPlaybackSlot({ error("abandoned") }, { error("abandoned") }))
    }

    @Test fun syncMessageCoversOwnershipAndTheNewestSave() = runBlocking {
        val handoff = ZidooHandoff()
        val messages = mutableListOf<Boolean>()
        val release = CompletableDeferred<Unit>()
        val first = ZidooStopQueue.enqueue { release.await() }
        val next = CompletableDeferred<Unit>()
        val replay = async(start = CoroutineStart.UNDISPATCHED) {
            handoff.awaitPlaybackSlot({ first.join() }, { messages += it })
        }
        val last = ZidooStopQueue.enqueue { next.await() }
        try {
            withTimeout(3000) {
                release.complete(Unit)
                first.join()
                kotlinx.coroutines.yield()
                assertFalse(replay.isCompleted)
                assertTrue(messages == listOf(true))
                next.complete(Unit)
                assertTrue(replay.await())
                assertTrue(messages == listOf(true, false))
            }
        } finally {
            release.complete(Unit)
            next.complete(Unit)
            last.join()
        }
    }

    @Test fun leavingDuringSyncNeverCancelsTheStopOrShowsAnotherMessage() = runBlocking {
        val handoff = ZidooHandoff()
        val messages = mutableListOf<Boolean>()
        val release = CompletableDeferred<Unit>()
        val saving = ZidooStopQueue.enqueue { release.await() }
        try {
            withTimeout(3000) {
                val replay = launch(start = CoroutineStart.UNDISPATCHED) {
                    handoff.awaitPlaybackSlot({ saving.join() }, { messages += it })
                }
                handoff.leave(replay)
                replay.join()
                assertTrue(replay.isCancelled)
                assertTrue(saving.isActive)
                assertTrue(messages == listOf(true))
                assertFalse(handoff.begin(true))
            }
        } finally {
            release.complete(Unit)
            saving.join()
        }
    }

    @Test fun abandoningSlowPreparationCancelsWorkAndRunsCleanup() = runBlocking {
        withTimeout(2000) {
            val handoff = ZidooHandoff()
            val ready = CompletableDeferred<Unit>()
            var cleaned = false
            val pending = launch {
                try {
                    ready.complete(Unit)
                    awaitCancellation()
                } finally {
                    cleaned = true
                }
            }
            ready.await()
            handoff.leave(pending)
            pending.join()
            assertTrue(cleaned)
            assertTrue(pending.isCancelled)
            assertFalse(handoff.begin(foreground = true))
        }
    }

    @Test fun stoppingForTheNativePlayerKeepsProgressAlive() {
        val handoff = ZidooHandoff()
        val progress = Job()
        assertTrue(handoff.begin(foreground = true))
        handoff.leave(progress)
        assertTrue(progress.isActive)
        assertFalse(handoff.begin(foreground = true))
        progress.cancel()
    }

    @Test fun lateAdmissionCannotPopUpAfterLosingForeground() {
        val handoff = ZidooHandoff()
        assertFalse(handoff.begin(foreground = false))
        assertFalse(handoff.begin(foreground = true))
        assertFalse(handoff.preparing)
    }

    @Test fun stoppedBeforeResumeCannotLaunchLater() {
        val handoff = ZidooHandoff()
        handoff.leave(null)
        assertFalse(handoff.begin(foreground = true))
    }
}
