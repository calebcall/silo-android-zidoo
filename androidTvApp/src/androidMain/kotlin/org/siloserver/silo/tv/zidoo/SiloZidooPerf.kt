package org.siloserver.silo.tv.zidoo

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import org.siloserver.silo.tv.BuildConfig

/** Local monotonic durations only: no URLs, tokens, media titles or profile IDs. */
internal object SiloZidooPerf {
    private const val TAG = "SiloPerf"
    private val origin = SystemClock.elapsedRealtime()
    private val homeMarked = AtomicBoolean(false)
    private val nativeWarmupStarted = AtomicBoolean(false)

    fun mark(event: String) {
        if (BuildConfig.ZIDOO_OPTIMIZED) Log.i(TAG, "$event processMs=${SystemClock.elapsedRealtime() - origin}")
    }

    fun markFirstHome() {
        if (homeMarked.compareAndSet(false, true)) mark("home_content_ready")
    }

    fun claimNativeWarmup(): Boolean = nativeWarmupStarted.compareAndSet(false, true)
    fun now(): Long = SystemClock.elapsedRealtime()

    fun span(event: String, startedAt: Long) {
        if (BuildConfig.ZIDOO_OPTIMIZED) Log.i(TAG, "$event elapsedMs=${now() - startedAt}")
    }
}
