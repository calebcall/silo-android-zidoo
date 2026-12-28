package org.siloserver.silo.tv.zidoo.player

import org.siloserver.silo.tv.zidoo.SiloZidooPerf
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.koin.core.context.GlobalContext
import org.siloserver.silo.common.player.PlaybackCapabilityDetector
import org.siloserver.silo.common.player.PlaybackSessionLifecycle
import org.siloserver.silo.common.player.PlaybackSessionManager
import org.siloserver.silo.common.player.VideoSessionStartV3
import org.siloserver.silo.common.player.audio.PassthroughSuppressionScope
import org.siloserver.silo.common.player.playbackDisplayId
import org.siloserver.silo.common.player.resolvePlaybackStreamUrl
import org.siloserver.silo.domain.player.BufferingQualityMode
import org.siloserver.silo.model.playback.ProgressPersistenceV3
import org.siloserver.silo.common.profiles.ProfileAwayTracker
import org.siloserver.silo.network.AccessChangeSignals
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.IdentityTransitionBarrier
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.playback.selectPlaybackVersion
import org.siloserver.silo.repository.CatalogRepository
import org.siloserver.silo.repository.PlaybackRepository
import org.siloserver.silo.repository.PlaybackStopRecord
import org.siloserver.silo.repository.ProfileVerificationRecovery
import org.siloserver.silo.tv.BuildConfig
import org.siloserver.silo.tv.auth.TvSignOut

/**
 * Local experimental TV-only player handoff. A separate session manager
 * negotiates a signed original HTTP stream, without mounting Media3 or
 * forwarding Silo's login token. The native activity result is the final
 * resume sample; the local Zidoo status endpoint provides periodic progress.
 */
@UnstableApi
class ZidooPlaybackActivity : ComponentActivity() {
    private val nativeResult = CompletableDeferred<ActivityResult>()
    private val nativePlayer = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        nativeReturnedAt = SiloZidooPerf.now()
        SiloZidooPerf.mark("native_activity_result")
        nativeResult.complete(it)
    }
    private lateinit var status: TextView
    private val launchState = ZidooHandoff()
    private var playbackJob: Job? = null
    private var nativeReturnedAt: Long? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null || !ZidooNativeSettings.enabled(this)) {
            finish()
            return
        }
        status = TextView(this).apply {
            text = "Starting playback…"
            textSize = 20f
            setPadding(32, 32, 32, 32)
            gravity = android.view.Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            visibility = android.view.View.INVISIBLE
        }
        // This activity is a bridge. Avoid a second task animation and
        // show a quiet progress indicator only for slow server admission.
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
        setContentView(status)
        lifecycleScope.launch {
            kotlinx.coroutines.delay(650)
            if (launchState.preparing && !isFinishing) status.visibility = android.view.View.VISIBLE
        }
        playbackJob = lifecycleScope.launch {
            lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
            if (isFinishing || !launchState.preparing) return@launch
            runPlayback()
        }
    }

    override fun onStop() {
        super.onStop()
        if (launchState.preparing) {
            launchState.leave(playbackJob)
            // Also close a bridge that stopped before it ever reached RESUMED.
            if (!isFinishing) finish()
        }
    }

    private suspend fun runPlayback() {
        val prepareStartedAt = SiloZidooPerf.now()
        val koin = GlobalContext.get()
        val identity = koin.get<IdentityTransitionBarrier>()
        val signals = koin.get<AccessChangeSignals>()
        val away = koin.get<ProfileAwayTracker>()
        val recovery = koin.get<ProfileVerificationRecovery>()
        val signOut = koin.get<TvSignOut>()
        val accessRevision = intent.getLongExtra(ZidooLaunchViewer.REVISION, -1L)
        val viewer = ZidooLaunchViewer(
            intent.getLongExtra(ZidooLaunchViewer.GENERATION, -1L), accessRevision,
            identity, { signals.revision.value },
        ) {
            !away.selectionRequired.value && !signOut.running.value && recovery.pending.value == null
        }
        // Reject stale routes before creating a report in the new profile.
        if (!viewer.current()) {
            finish()
            return
        }
        // An expired or replayed custom request must never fall through to a
        // progress-saving library session.
        val host = zidooPlayerHost()
        val plannedLaunch = launchPlan(host.customStart(intent))
        // The host may have suspended while the profile changed.
        if (plannedLaunch == LaunchPlan.Stop || !viewer.current()) return finish()
        val custom = (plannedLaunch as? LaunchPlan.Custom)?.start
        val sendsProgress = (plannedLaunch as? LaunchPlan.Custom)?.sendsProgress ?: true
        fun customAllowed() = custom == null || custom.allowed()
        val report = ZidooPlaybackReport.local.begin(viewer.generation)
        fun canNotify() = !isFinishing && !isDestroyed &&
            ZidooPlaybackReport.local.forViewer(identity.generation.value) === report
        fun reject(refusal: PlaybackRefusal) {
            if (!canNotify()) return
            report.failed(refusal)
            fail(refusal.hint)
        }
        fun reject(issue: PlaybackIssue) = reject(issue.refusal)
        val repository = koin.get<PlaybackRepository>()
        val manager = PlaybackSessionManager(
            playbackRepository = repository,
            tokenManager = koin.get(),
            passthroughSuppression = PassthroughSuppressionScope.None,
            bufferingQualityMode = { BufferingQualityMode.NEVER },
        )
        val detector = koin.get<PlaybackCapabilityDetector>()
        val displayBinding = detector.bindPlaybackDisplay(playbackDisplayId())
        var sessionId: String? = null
        var lastStatusSeconds: Double? = null
        var returnedSeconds: Double? = null
        try {
            val contentId = custom?.contentId ?: intent.getStringExtra("content_id")?.takeIf(String::isNotBlank)
                ?: return reject(PlaybackIssue.NoSelection)
            val catalog = koin.get<CatalogRepository>()
            val owner = catalog.captureWatchAuthority() ?: return reject(PlaybackIssue.SignedOut)
            val profileId = owner.profileId ?: return reject(PlaybackIssue.NoProfile)
            // If the preceding Media3 route is still releasing a session,
            // wait for that queued teardown before opening another.
            val sessions = koin.get<PlaybackSessionLifecycle>()
            val waitStarted = SiloZidooPerf.now()
            val available = launchState.awaitPlaybackSlot(
                acquire = { sessions.acquireOwnershipEpoch() },
                syncing = { waiting ->
                    if (!waiting) SiloZidooPerf.span("native_previous_stop_wait", waitStarted)
                    // Same delayed reveal as an ordinary start. Fast syncs stay invisible.
                    status.text = if (waiting) "Syncing previous playback with Silo…" else "Starting playback…"
                },
            )
            if (!available || !canNotify() || !viewer.current() || lifecycle.currentState != Lifecycle.State.RESUMED) return
            val explicitFileId = custom?.fileId ?: intent.getIntExtra("file_id", -1).takeIf { it > 0 }
            val libraryId = if (custom != null) custom.libraryId else intent.getIntExtra("library_id", -1).takeIf { it > 0 }
            if (custom != null && (!custom.allowed() || !custom.permitted() || !custom.allowed())) return reject(custom.refusal)
            val endListener = if (custom != null) null else host.onPlaybackStarted(
                PlaybackStart(
                    contentId, libraryId, viewer.generation, accessRevision, owner, SystemClock.elapsedRealtime(),
                ),
            )
            // Fetch metadata and probe the current HDMI and codec state in
            // parallel, so neither is stale.
            val stopRevision = repository.positionStopRevision
            val (watchResult, capabilitiesAndContext) = coroutineScope {
                val watch = async {
                    val start = SiloZidooPerf.now()
                    catalog.getWatchDetail(contentId, owner, libraryId, explicitFileId).also {
                        SiloZidooPerf.span("watch_detail_ready", start)
                    }
                }
                val detected = async(Dispatchers.IO) {
                    val start = SiloZidooPerf.now()
                    val caps = detector.detect(ffmpegAvailable = false)
                    val context = detector.detectPlaybackContext(
                        formFactor = "tv", ffmpegAvailable = false, capabilities = caps,
                    )
                    SiloZidooPerf.span("native_capabilities_ready", start)
                    // Silo must judge the file against the Zidoo player, not the screen.
                    caps.forZidooPlayer() to context.forZidooPlayer()
                }
                watch.await() to detected.await()
            }
            val detail = when (watchResult) {
                is ApiResult.Success -> watchResult.data
                else -> return reject(nativePlaybackIssue(watchResult, selectingFile = true))
            }
            if (custom != null && (!custom.allowed() || !custom.matches(detail))) return reject(custom.refusal)
            if (detail.versions.isEmpty()) return reject(PlaybackIssue.NoFile)
            val version = if (explicitFileId != null) {
                detail.versions.firstOrNull { it.fileId == explicitFileId }
                    ?: return reject(PlaybackIssue.Version)
            } else {
                selectPlaybackVersion(detail.versions, detail.userData?.lastFileId, "auto", detail.playbackVariants)
            }
            var durationSeconds = version.duration.takeIf { it.isFinite() && it > 0.0 }

            val overridePosition = intent.getDoubleExtra("resume_seconds", Double.NaN)
                .takeIf { it.isFinite() && it >= 0.0 }
            val saved = detail.userData
            // Explicit start over (0) must override the server's old resume.
            // Do not carry a different edition's saved timeline across files.
            val requestPosition = custom?.startSeconds
                ?: zidooStartPosition(overridePosition, saved, version, detail.versions)

            val (capabilities, context) = capabilitiesAndContext
            if (!viewer.current()) return
            val admissionStartedAt = SiloZidooPerf.now()
            val decision = manager.startVideoSessionV3(
                fileId = version.fileId,
                profileId = profileId,
                capabilities = capabilities,
                clientPlaybackContext = context,
                audioTrackIndex = null,
                subtitleTrackIndex = null,
                qualityPreference = "auto",
                startPosition = requestPosition,
                progressPersistence = custom?.persistence ?: ProgressPersistenceV3.SERVER,
                expectedMetadataOwner = owner,
                allowAlternateVersions = false,
                headerAuthenticatedMedia = false,
            )
            SiloZidooPerf.span("silo_admission_ready", admissionStartedAt)
            val ready = (decision as? ApiResult.Success)?.data as? VideoSessionStartV3.Ready
                ?: return reject(nativePlaybackIssue(decision, selectingFile = false))
            sessionId = ready.session.sessionId
            val plan = ready.plan
            when (plan.nativeAdmission(version.fileId, ready.session.mediaFileId)) {
                NativeAdmission.Direct -> Unit
                NativeAdmission.DifferentFile -> return reject(PlaybackIssue.FileMismatch)
                NativeAdmission.Headers -> return reject(PlaybackIssue.Headers)
                NativeAdmission.UnsupportedDelivery -> {
                    if (!canNotify()) return
                    report.refused(plan.delivery)
                    return fail("Native playback requires the original file. Silo offered a different stream.")
                }
            }
            if (!catalog.isWatchAuthorityCurrent(owner)) return reject(PlaybackIssue.ProfileChanged)
            val uri = Uri.parse(resolvePlaybackStreamUrl(owner.serverUrl, plan.stream.url))
            if (uri.scheme !in listOf("http", "https") || uri.host.isNullOrBlank() || uri.userInfo != null) {
                return reject(PlaybackIssue.Stream)
            }
            val mime = plan.stream.mimeType?.takeIf { it.startsWith("video/") } ?: when (plan.stream.container?.lowercase()) {
                "mkv", "matroska" -> "video/x-matroska"
                "mp4", "m4v" -> "video/mp4"
                else -> "video/*"
            }
            durationSeconds = ready.session.durationSeconds?.takeIf { it.isFinite() && it > 0 } ?: durationSeconds
            val startPosition = if (custom != null) {
                if (!custom.allowed() || !custom.fits(ready.session.durationSeconds)) return reject(custom.refusal)
                custom.startSeconds
            } else {
                val admitted = zidooAdmittedPosition(
                    requestPosition = requestPosition,
                    startOver = overridePosition == 0.0,
                    stopRevisionChanged = repository.positionStopRevision != stopRevision,
                    contentId = detail.contentId,
                    fileId = version.fileId,
                ) {
                    val start = SiloZidooPerf.now()
                    val updated = catalog.getWatchDetail(contentId, owner, libraryId, explicitFileId).getOrNull()
                    SiloZidooPerf.span("resume_after_stop_recheck", start)
                    updated?.takeIf { catalog.isWatchAuthorityCurrent(owner) }
                } ?: return reject(PlaybackIssue.Resume)
                // Admission can supply a more accurate runtime than the catalog.
                org.siloserver.silo.common.ui.eligibleResumePosition(admitted, durationSeconds) ?: 0.0
            }
            // Zidoo's MovieActivity reads this extra as an Android int, unlike
            // the long used by several other external players. A long extra
            // is not coerced by Bundle.getInt and silently becomes zero.
            val startPositionMs = (startPosition * 1000.0)
                .coerceIn(0.0, Int.MAX_VALUE.toDouble()).toInt()
            val handoff = Intent(Intent.ACTION_VIEW).apply {
                component = ZidooNativeSettings.playerComponent
                setDataAndType(uri, mime)
                putExtra("title", detail.title)
                putExtra("from_start", startPositionMs == 0)
                putExtra("position", startPositionMs)
                putExtra("return_result", true)
            }
            // Retain this exact display. Never substitute a different screen after hotplug.
            val playbackDisplay = window.decorView.display
            fun readMode(): PlaybackDisplay? = try {
                playbackDisplay?.takeIf { it.isValid }?.mode?.let {
                    PlaybackDisplay.sample(it.physicalWidth, it.physicalHeight, it.refreshRate.toDouble())
                }
            } catch (_: RuntimeException) {
                null
            }
            val before = readMode()
            fun launchNative(): Boolean {
                val foreground = canNotify() && customAllowed() && lifecycle.currentState == Lifecycle.State.RESUMED
                if (!launchState.begin(foreground)) return false
                // The signed URI stays out of logs.
                Log.i(TAG, "Launching original_http")
                status.visibility = android.view.View.INVISIBLE
                nativePlayer.launch(handoff)
                return true
            }
            if (!viewer.open(::launchNative)) {
                SiloZidooPerf.mark("native_launch_abandoned")
                return
            }
            val resumePolicy = ZidooResumePolicy(startPositionMs.toLong())
            SiloZidooPerf.span("native_intent_launched", prepareStartedAt)
            report.launched(
                SiloZidooPerf.now() - prepareStartedAt, checkingResume = !resumePolicy.confirmed,
                source = ZidooSourceFile.from(plan.source, version.fileId), display = before,
            )

            val launchedAt = SystemClock.elapsedRealtime()
            val expectedUrl = uri.toString()
            val expectedSession = ready.session.sessionId
            var lastReportAt = 0L
            var lastPaused: Boolean? = null
            var lastAcknowledged: Boolean? = null
            var warnedUnmatched = false
            var statusSeen = false
            var lastNativeDuration: Double? = null
            var playingAt: Long? = null
            while (true) {
                val pollInterval = if (BuildConfig.ZIDOO_OPTIMIZED && !statusSeen) 750L else 2_000L
                val result = withTimeoutOrNull(pollInterval) { nativeResult.await() }
                if (result != null) {
                    if (sendsProgress && result.resultCode == Activity.RESULT_OK) {
                        @Suppress("DEPRECATION")
                        val rawPosition = result.data?.extras?.get("position")
                        // Use only the last duration from this exact stream if Silo had no runtime.
                        zidooExitPosition(rawPosition, durationSeconds ?: lastNativeDuration)?.let { position ->
                            val seconds = position.seconds
                            val accepted = resumePolicy.accept(position.milliseconds, SystemClock.elapsedRealtime() - launchedAt)
                            report.resumeSample(accepted)
                            if (accepted) {
                                returnedSeconds = seconds
                                if (endListener != null && viewer.current() && canNotify()) {
                                    endListener.ended(
                                        PlaybackEnd(
                                            detail = detail, version = version, launchedAt = launchedAt,
                                            returnedAt = SystemClock.elapsedRealtime(),
                                            expectedDuration = durationSeconds, nativeDuration = lastNativeDuration,
                                            lastPlaying = lastStatusSeconds, playingAt = playingAt, position = seconds,
                                        ),
                                    )
                                }
                            } else Log.w(TAG, "Resume not confirmed; preserving the previous watch position.")
                        }
                    }
                    Log.i(TAG, "Native returned ok=${result.resultCode == Activity.RESULT_OK}")
                    break
                }
                val sample = lifecycleScope.pollWhilePlaying(nativeResult) { readStatus(expectedUrl, expectedSession) }
                if (nativeResult.isCompleted) continue
                if (sample == null) {
                    report.observeRates(null)
                    if (sendsProgress && !warnedUnmatched) {
                        Log.i(TAG, "Waiting for matching native status (will still save the returned position).")
                        warnedUnmatched = true
                    }
                    continue
                }
                // A pause, rejected sample or invalid position invalidates the
                // end-of-film evidence without changing the last good progress fallback.
                playingAt = null
                val seconds = zidooPositionSeconds(sample.positionMs, durationSeconds)
                if (seconds == null) {
                    report.observeRates(null)
                    continue
                }
                lastNativeDuration = sample.durationMs / 1000.0
                if (!statusSeen) {
                    statusSeen = true
                    SiloZidooPerf.span("native_first_matching_status", launchedAt)
                    SiloZidooPerf.span("play_to_matching_status", prepareStartedAt)
                }
                val now = SystemClock.elapsedRealtime()
                report.matched(now - prepareStartedAt, sample.paused, sample.width, sample.height)
                val mode = if (sample.paused) null else readMode()
                report.observeRates(PlaybackRates.sample(sample.fps, mode?.milliHz?.div(1000.0)), mode)
                val elapsed = now - launchedAt
                val wasConfirmed = resumePolicy.confirmed
                val accepted = resumePolicy.accept(sample.positionMs, elapsed)
                report.resumeSample(accepted)
                if (!accepted) {
                    // Only a status response for this exact session can
                    // authorize the fallback seek. Don't report the opening
                    // frames as a new resume point while the seek is pending.
                    if (elapsed >= 2_000L && resumePolicy.shouldSeek(sample.positionMs, elapsed, sample.paused)) {
                        if (!catalog.isWatchAuthorityCurrent(owner) || !customAllowed() || nativeResult.isCompleted) continue
                        report.retryingResume()
                        val acknowledged = seekNative(startPositionMs.toLong())
                        Log.i(TAG, "Resume seek acknowledged=$acknowledged")
                    }
                    continue
                }
                if (!wasConfirmed) {
                    Log.i(TAG, "Resume confirmed")
                }
                // Observe the native handoff, but never post positions Silo must not keep.
                if (!sendsProgress) continue
                if (!sample.paused) playingAt = now
                lastStatusSeconds = seconds
                if (now - lastReportAt >= 10_000L || lastPaused != sample.paused) {
                    if (!catalog.isWatchAuthorityCurrent(owner)) {
                        return reject(PlaybackIssue.ProfileChanged)
                    }
                    lastReportAt = now
                    lastPaused = sample.paused
                    val id = ready.session.sessionId
                    val ack = if (manager.isSequenced(id)) {
                        reportWhilePlaying(nativeResult) { manager.reportProgress(id, seconds, sample.paused) }
                    } else manager.reportProgress(id, seconds, sample.paused)
                    if (ack == null) {
                        // Consume the completed activity result at the top of the
                        // loop before journaling its (possibly newer) position.
                        SiloZidooPerf.mark("native_return_during_progress")
                        continue
                    }
                    val acknowledged = ack is ApiResult.Success
                    if (lastAcknowledged != acknowledged) {
                        Log.i(TAG, "Progress acknowledged=$acknowledged")
                        lastAcknowledged = acknowledged
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (report.handoffMs == null) reject(PlaybackIssue.Native)
            else if (canNotify()) {
                fail("Native playback was interrupted.")
            }
        } finally {
            displayBinding.release()
            withContext(NonCancellable) {
                sessionId?.let { id ->
                    val final = finalPosition(sendsProgress, returnedSeconds, lastStatusSeconds)
                    if (!sendsProgress) report.endUntracked()
                    else report.closing(hasPosition = final != null, usedLastStatus = returnedSeconds == null && final != null)
                    val finalPaused = final?.let { true }
                    val stopStartedAt = SiloZidooPerf.now()
                    val appContext = applicationContext
                    // Make the final progress durable before returning to the
                    // library. Only the network acknowledgement is deferred.
                    // If journaling fails, retain the proven synchronous stop.
                    val journaled = if (BuildConfig.ZIDOO_OPTIMIZED && manager.isSequenced(id)) {
                        try {
                            repository.journalStopPlayback(id, final, finalPaused) is ApiResult.Success
                        } catch (_: Exception) {
                            false
                        }
                    } else false
                    if (journaled) SiloZidooPerf.span("stop_journaled", stopStartedAt)
                    val stop: suspend () -> Unit = {
                        val outcome = finishNativeStop(
                            record = {
                                if (journaled) repository.stopRecord(id, final)
                                else PlaybackStopRecord.Unknown
                            },
                            stop = {
                                manager.stopSession(
                                    id,
                                    finalPosition = final,
                                    finalIsPaused = finalPaused,
                                ) is ApiResult.Success
                            },
                        )
                        report.closed(outcome)
                        Log.i(TAG, "Session stop outcome=$outcome")
                        SiloZidooPerf.span("stop_server_ack_or_failure", stopStartedAt)
                        if (final != null && outcome.notice != null) {
                            withContext(Dispatchers.Main) {
                                if (ZidooPlaybackReport.local.forViewer(identity.generation.value) === report) {
                                    Toast.makeText(appContext, outcome.notice, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                    if (journaled) {
                        val pending = ZidooStopQueue.enqueue(stop)
                        koin.get<PlaybackSessionLifecycle>().trackExternalStop(pending)
                    } else stop()
                }
            }
            nativeReturnedAt?.let { SiloZidooPerf.span("return_to_library", it) }
            if (!isFinishing) finish()
        }
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val TAG = "SiloZidoo"
    }
}

private data class NativeSample(
    val positionMs: Long,
    val durationMs: Long,
    val paused: Boolean,
    val width: Int?,
    val height: Int?,
    val fps: Double?,
)

/** Query only loopback, no redirects/proxy/credentials. Refuse an unrelated
 * native playback session rather than recording somebody else's progress. */
private suspend fun readStatus(expectedUrl: String, sessionId: String): NativeSample? {
    val json = localPlayerRequest("getPlayStatus") ?: return null
    if (zidooWholeNumber(json.opt("status")) != 200L) return null
    val video = json.optJSONObject("video") ?: return null
    if (!matchesZidooStream(video.optString("path"), expectedUrl, sessionId)) return null
    val position = zidooWholeNumber(video.opt("currentPosition")) ?: return null
    val duration = zidooWholeNumber(video.opt("duration")) ?: return null
    val state = zidooWholeNumber(video.opt("status")) ?: return null
    if (duration == 0L || position > duration || state > 2L) return null
    return NativeSample(
        position, duration, paused = state != 1L,
        width = video.optString("width").toIntOrNull(),
        height = video.optString("height").toIntOrNull(),
        fps = PlaybackRates.parseFps(video.optString("fps")),
    )
}

/** The vendor API really uses "positon" (not "position"). */
private suspend fun seekNative(positionMs: Long): Boolean =
    localPlayerRequest("seekTo?positon=$positionMs")?.optInt("status") == 200

private suspend fun localPlayerRequest(endpoint: String): JSONObject? =
    localZidooRequest("ZidooVideoPlay/$endpoint")
