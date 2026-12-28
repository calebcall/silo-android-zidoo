package org.siloserver.silo.tv.zidoo.player

import android.content.Intent
import org.koin.core.context.GlobalContext
import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.catalog.WatchDetail
import org.siloserver.silo.model.playback.ProgressPersistenceV3
import org.siloserver.silo.network.AuthScopeSnapshot

/**
 * Hooks for an app that embeds this player. The defaults are ordinary
 * playback, so the standalone client registers nothing. Register another host
 * in Koin as `single<ZidooPlayerHost>`. The player never refers to that app.
 */
internal interface ZidooPlayerHost {
    /**
     * Always uses the native player, whatever the viewer chose earlier. An app
     * that sets this must also hide the Video player row in its settings.
     */
    val nativeOnly: Boolean get() = false

    /** Called once per launch, on the main thread. Null means ordinary playback. Must not throw. */
    suspend fun customStart(intent: Intent): CustomStart? = null

    /** Called before metadata loads, for ordinary playback only. The result receives the exit evidence. */
    fun onPlaybackStarted(start: PlaybackStart): PlaybackEndListener? = null
}

internal object DefaultZidooPlayerHost : ZidooPlayerHost

internal fun zidooPlayerHost(): ZidooPlayerHost =
    GlobalContext.getOrNull()?.getOrNull<ZidooPlayerHost>() ?: DefaultZidooPlayerHost

internal sealed interface CustomStart {
    /** Ends the launch. A stale request must never become ordinary playback. */
    data object Refused : CustomStart

    /** One fixed file and start time. */
    abstract class Fixed(
        val contentId: String,
        val libraryId: Int?,
        val fileId: Int,
        val startSeconds: Double,
        val persistence: ProgressPersistenceV3,
        val refusal: PlaybackRefusal,
    ) : CustomStart {
        /** Cheap and synchronous. Repeated until the native launch and before a corrective seek. */
        abstract fun allowed(): Boolean

        /** Checked once, before metadata loads. */
        open suspend fun permitted(): Boolean = true
        open fun matches(detail: WatchDetail): Boolean = true
        open fun fits(durationSeconds: Double?): Boolean = true
    }
}

/** Fixed text only. It reaches the TV, the playback report and logcat. */
internal data class PlaybackRefusal(val heading: String, val hint: String)

internal class PlaybackStart(
    val contentId: String,
    val libraryId: Int?,
    val generation: Long,
    val revision: Long,
    val owner: AuthScopeSnapshot,
    val startedAt: Long,
)

/** Called only for an accepted exit position and the viewer who started playback. */
internal fun interface PlaybackEndListener {
    fun ended(end: PlaybackEnd)
}

/** The native player has no end-of-stream flag. Times use the elapsed realtime clock. */
internal class PlaybackEnd(
    val detail: WatchDetail,
    val version: FileVersion,
    val launchedAt: Long,
    val returnedAt: Long,
    val expectedDuration: Double?,
    val nativeDuration: Double?,
    val lastPlaying: Double?,
    val playingAt: Long?,
    val position: Double,
)

internal sealed interface LaunchPlan {
    data object Stop : LaunchPlan
    data object Ordinary : LaunchPlan
    data class Custom(val start: CustomStart.Fixed, val sendsProgress: Boolean) : LaunchPlan
}

internal fun launchPlan(custom: CustomStart?): LaunchPlan = when (custom) {
    null -> LaunchPlan.Ordinary
    CustomStart.Refused -> LaunchPlan.Stop
    is CustomStart.Fixed -> LaunchPlan.Custom(custom, custom.persistence == ProgressPersistenceV3.SERVER)
}

/** The position saved when playback ends. Null leaves Silo's resume point alone. */
internal fun finalPosition(sendsProgress: Boolean, returned: Double?, lastStatus: Double?): Double? =
    if (sendsProgress) returned ?: lastStatus else null
