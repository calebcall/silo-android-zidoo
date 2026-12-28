package org.siloserver.silo.tv.zidoo.player

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Application-owned stop work. The caller journals the final sample before
 * publishing the job, so leaving the player cannot lose the resume position.
 * A new native start and return-refresh can await the same in-flight stop. */
internal object ZidooStopQueue {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var pending: Job? = null

    fun activeJob(): Job? = synchronized(lock) { pending?.takeUnless { it.isCompleted } }

    suspend fun awaitPending() {
        // A later stop may have joined the queue while this caller waited.
        // Recheck the tail before another session reads server progress.
        while (true) {
            val job = activeJob() ?: return
            job.join()
        }
    }

    fun enqueue(stop: suspend () -> Unit): Job {
        val job = synchronized(lock) {
            val predecessor = pending
            scope.launch(start = CoroutineStart.LAZY) {
                predecessor?.join()
                try {
                    stop()
                } catch (_: Exception) {
                    // Keep URLs, session IDs, and credentials out of logs.
                    Log.w("SiloZidoo", "Background playback stop failed; journal retained.")
                }
            }.also { pending = it }
        }
        job.invokeOnCompletion {
            synchronized(lock) {
                if (pending === job) pending = null
            }
        }
        job.start()
        return job
    }
}
