package org.siloserver.silo.tv.zidoo.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

/**
 * A sequenced report saves its sample before the HTTP call. On native
 * return, let the durable final stop supersede an unacknowledged sample.
 * Structured cancellation joins the report before the stop takes the
 * journal lock. Never cancel the result or the final stop itself.
 */
internal suspend fun <T : Any> reportWhilePlaying(
    returned: Deferred<*>,
    report: suspend () -> T,
): T? = coroutineScope {
    if (returned.isCompleted) return@coroutineScope null
    val request = async { report() }
    select {
        returned.onAwait {
            request.cancel()
            null
        }
        request.onAwait { it }
    }
}

/**
 * For read-only status polls only. A loopback socket can still be blocked
 * when MovieActivity returns. Own the poll in the activity's lifecycle so
 * stop processing can proceed without joining that socket. A late result
 * cannot change progress or initiate a seek. Writes still use reportWhilePlaying.
 */
internal suspend fun <T> CoroutineScope.pollWhilePlaying(
    returned: Deferred<*>,
    poll: suspend () -> T,
): T? {
    if (returned.isCompleted) return null
    val request = async { poll() }
    return try {
        select {
            returned.onAwait { null }
            request.onAwait { it }
        }
    } finally {
        request.cancel()
    }
}
