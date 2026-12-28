package org.siloserver.silo.tv.zidoo.player

import kotlinx.coroutines.Job
import org.siloserver.silo.network.IdentityTransitionBarrier

/** Process-local counters travel only to our private bridge. Never send a
 * profile ID or credentials to the vendor activity to identify a selection. */
internal class ZidooLaunchViewer(
    val generation: Long,
    private val accessRevision: Long,
    private val transitions: IdentityTransitionBarrier,
    private val currentRevision: () -> Long,
    private val promptClear: () -> Boolean,
) {
    fun current() = generation >= 0 && accessRevision >= 0 &&
        generation == transitions.generation.value && accessRevision == currentRevision() && promptClear()

    // Identity can change between admission and the activity launch. Hold
    // the barrier for the synchronous launch only, never playback or HTTP.
    suspend fun open(launch: () -> Boolean): Boolean =
        transitions.withCurrentGeneration(generation) { current() && launch() } == true

    companion object {
        const val GENERATION = "zidoo_viewer_generation"
        const val REVISION = "zidoo_access_revision"
    }
}

/** Main-thread ownership of a single native launch. Opening MovieActivity
 * stops the bridge too, but its result and progress job must keep running. */
internal class ZidooHandoff {
    private enum class Phase { Preparing, Launched, Abandoned }
    private var phase = Phase.Preparing
    val preparing get() = phase == Phase.Preparing

    // A replay waits for the previous save, which runs independently
    // of this caller. Back must only cancel the wait and the new launch.
    suspend fun awaitPlaybackSlot(
        acquire: suspend () -> Unit,
        syncing: (Boolean) -> Unit,
    ): Boolean {
        if (!preparing) return false
        val pending = ZidooStopQueue.activeJob() != null
        if (pending) syncing(true)
        try {
            acquire()
            ZidooStopQueue.awaitPending()
        } finally {
            if (pending && preparing) syncing(false)
        }
        return preparing
    }

    fun leave(job: Job?) {
        if (!preparing) return
        phase = Phase.Abandoned
        job?.cancel()
    }

    fun begin(foreground: Boolean): Boolean {
        if (!preparing) return false
        phase = if (foreground) Phase.Launched else Phase.Abandoned
        return foreground
    }
}
