package org.siloserver.silo.tv.zidoo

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
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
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
import org.siloserver.silo.model.playback.PlaybackDelivery
import org.siloserver.silo.model.playback.PlaybackStreamProtocol
import org.siloserver.silo.model.playback.ProgressPersistenceV3
import org.siloserver.silo.model.playback.resolvePlaybackStartPosition
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.playback.selectPlaybackVersion
import org.siloserver.silo.repository.CatalogRepository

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
        nativeResult.complete(it)
    }
    private lateinit var status: TextView
    private var lastPositionSeconds: Double? = null
    private var durationSeconds: Double? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null || !ZidooNativeSettings.enabled(this)) {
            finish()
            return
        }
        status = TextView(this).apply {
            text = "Preparing Zidoo native playback…"
            textSize = 20f
            setPadding(32, 32, 32, 32)
        }
        setContentView(status)
        lifecycleScope.launch { runPlayback() }
    }

    private suspend fun runPlayback() {
        val koin = GlobalContext.get()
        val manager = PlaybackSessionManager(
            playbackRepository = koin.get(),
            tokenManager = koin.get(),
            passthroughSuppression = PassthroughSuppressionScope.None,
            bufferingQualityMode = { BufferingQualityMode.NEVER },
        )
        val detector = koin.get<PlaybackCapabilityDetector>()
        val displayBinding = detector.bindPlaybackDisplay(playbackDisplayId())
        var sessionId: String? = null
        try {
            val contentId = intent.getStringExtra("content_id")?.takeIf(String::isNotBlank)
                ?: return fail("No Silo item was selected.")
            val catalog = koin.get<CatalogRepository>()
            val owner = catalog.captureWatchAuthority() ?: return fail("Sign in to Silo first.")
            val profileId = owner.profileId ?: return fail("Select a Silo profile first.")
            // If the preceding Media3 route is still releasing a session,
            // wait for that queued teardown before opening another.
            koin.get<PlaybackSessionLifecycle>().acquireOwnershipEpoch()
            val explicitFileId = intent.getIntExtra("file_id", -1).takeIf { it > 0 }
            val libraryId = intent.getIntExtra("library_id", -1).takeIf { it > 0 }
            val detail = when (val result = catalog.getWatchDetail(contentId, owner, libraryId, explicitFileId)) {
                is ApiResult.Success -> result.data
                else -> return fail("Could not load the selected Silo item.")
            }
            if (detail.versions.isEmpty()) return fail("No playable file was found.")
            val version = if (explicitFileId != null) {
                detail.versions.firstOrNull { it.fileId == explicitFileId }
                    ?: return fail("The selected file is no longer available.")
            } else {
                selectPlaybackVersion(detail.versions, detail.userData?.lastFileId, "auto", detail.playbackVariants)
            }
            durationSeconds = version.duration.takeIf { it.isFinite() && it > 0.0 }

            val overridePosition = intent.getDoubleExtra("resume_seconds", Double.NaN)
                .takeIf { it.isFinite() && it >= 0.0 }
            val saved = detail.userData
            val savedPosition = saved?.positionSeconds?.takeIf {
                saved?.lastFileId == null || saved.lastFileId == version.fileId
            }?.takeIf { it.isFinite() && it >= 0.0 }
            // Explicit start over (0) must override the server's old resume.
            // Do not carry a different edition's saved timeline across files.
            val requestPosition = overridePosition ?: savedPosition ?: 0.0

            val capabilities = detector.detect(ffmpegAvailable = false)
            val context = detector.detectPlaybackContext(
                formFactor = "tv", ffmpegAvailable = false, capabilities = capabilities,
            )
            val decision = manager.startVideoSessionV3(
                fileId = version.fileId,
                profileId = profileId,
                capabilities = capabilities,
                clientPlaybackContext = context,
                audioTrackIndex = null,
                subtitleTrackIndex = null,
                qualityPreference = "auto",
                startPosition = requestPosition,
                progressPersistence = ProgressPersistenceV3.SERVER,
                expectedMetadataOwner = owner,
                allowAlternateVersions = false,
                headerAuthenticatedMedia = false,
            )
            val ready = (decision as? ApiResult.Success)?.data as? VideoSessionStartV3.Ready
                ?: return fail("Silo could not prepare native direct playback.")
            sessionId = ready.session.sessionId
            val plan = ready.plan
            if (ready.session.mediaFileId != version.fileId ||
                plan.delivery != PlaybackDelivery.ORIGINAL_HTTP ||
                plan.stream.protocol != PlaybackStreamProtocol.HTTP_PROGRESSIVE ||
                plan.transformations.isNotEmpty()
            ) {
                return fail("Silo did not offer the original file. Native playback requires direct play; nothing was transcoded for playback.")
            }
            if (plan.stream.effectiveRequestHeaders.isNotEmpty()) {
                return fail("The stream requires request headers that the native player cannot accept safely.")
            }
            if (!catalog.isWatchAuthorityCurrent(owner)) return fail("The active Silo profile changed.")
            val uri = Uri.parse(resolvePlaybackStreamUrl(owner.serverUrl, plan.stream.url))
            if (uri.scheme !in listOf("http", "https") || uri.host.isNullOrBlank() || uri.userInfo != null) {
                return fail("Silo did not return a suitable HTTP stream.")
            }
            val mime = plan.stream.mimeType?.takeIf { it.startsWith("video/") } ?: when (plan.stream.container?.lowercase()) {
                "mkv", "matroska" -> "video/x-matroska"
                "mp4", "m4v" -> "video/mp4"
                else -> "video/*"
            }
            durationSeconds = ready.session.durationSeconds?.takeIf { it.isFinite() && it > 0 } ?: durationSeconds
            val startPosition = resolvePlaybackStartPosition(
                overridePosition = requestPosition,
                sessionPosition = ready.session.position,
                detailPosition = savedPosition,
            ).let { position -> durationSeconds?.let { position.coerceAtMost(it) } ?: position }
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
            // Do not log the URI, native result Intent, or raw status response:
            // the session-scoped stream URL can contain a signed token.
            Log.i(TAG, "Launching original_http, fileId=${version.fileId}, startMs=$startPositionMs (int extra)")
            status.text = "Zidoo native player – press Back to return to Silo."
            nativePlayer.launch(handoff)

            val launchedAt = SystemClock.elapsedRealtime()
            val resumePolicy = ZidooResumePolicy(startPositionMs.toLong())
            var lastReportAt = 0L
            var lastPaused: Boolean? = null
            var warnedUnmatched = false
            while (true) {
                val result = withTimeoutOrNull(2_000) { nativeResult.await() }
                if (result != null) {
                    @Suppress("DEPRECATION")
                    val finalPositionMs = (result.data?.extras?.get("position") as? Number)?.toLong()
                    if (result.resultCode == Activity.RESULT_OK && finalPositionMs != null) {
                        if (resumePolicy.accept(finalPositionMs, SystemClock.elapsedRealtime() - launchedAt)) {
                            validSeconds(finalPositionMs)?.let { lastPositionSeconds = it }
                        } else {
                            Log.w(TAG, "Resume not confirmed; preserving the previous watch position.")
                        }
                    }
                    Log.i(TAG, "Native returned ok=${result.resultCode == Activity.RESULT_OK}, positionMs=${finalPositionMs ?: -1}")
                    break
                }
                val sample = readStatus(uri.toString(), ready.session.sessionId)
                if (nativeResult.isCompleted) continue
                if (sample == null) {
                    if (!warnedUnmatched) {
                        Log.i(TAG, "Waiting for matching native status (will still save the returned position).")
                        warnedUnmatched = true
                    }
                    continue
                }
                val seconds = validSeconds(sample.positionMs) ?: continue
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - launchedAt
                val wasConfirmed = resumePolicy.confirmed
                if (!resumePolicy.accept(sample.positionMs, elapsed)) {
                    // Only a status response for this exact session can
                    // authorize the fallback seek. Don't report the opening
                    // frames as a new resume point while the seek is pending.
                    if (resumePolicy.shouldSeek(sample.positionMs, elapsed, sample.paused)) {
                        if (!catalog.isWatchAuthorityCurrent(owner) || nativeResult.isCompleted) continue
                        val acknowledged = seekNative(startPositionMs.toLong())
                        Log.i(TAG, "Resume seek targetMs=$startPositionMs acknowledged=$acknowledged")
                    }
                    continue
                }
                if (!wasConfirmed) {
                    Log.i(TAG, "Resume confirmed positionMs=${sample.positionMs}")
                }
                lastPositionSeconds = seconds
                if (now - lastReportAt >= 10_000L || lastPaused != sample.paused) {
                    if (!catalog.isWatchAuthorityCurrent(owner)) {
                        return fail("The active Silo profile changed.")
                    }
                    lastReportAt = now
                    lastPaused = sample.paused
                    val ack = manager.reportProgress(ready.session.sessionId, seconds, sample.paused)
                    Log.i(TAG, "Progress positionMs=${sample.positionMs}, paused=${sample.paused}, acknowledged=${ack is ApiResult.Success}")
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            fail("Native playback failed (${error.javaClass.simpleName}).")
        } finally {
            displayBinding.release()
            withContext(NonCancellable) {
                sessionId?.let { id ->
                    try {
                        val final = lastPositionSeconds
                        val result = manager.stopSession(
                            id,
                            finalPosition = final,
                            finalIsPaused = final?.let { true },
                        )
                        Log.i(TAG, "Session stop acknowledged=${result is ApiResult.Success}, finalPositionMs=${final?.let { (it * 1000).toLong() } ?: -1}")
                        if (result !is ApiResult.Success) {
                            Toast.makeText(this@ZidooPlaybackActivity, "Could not confirm Silo progress was saved.", Toast.LENGTH_LONG).show()
                        }
                    } catch (_: Exception) {
                        Log.w(TAG, "Could not confirm session stop.")
                    }
                }
            }
            if (!isFinishing) finish()
        }
    }

    private fun validSeconds(ms: Long): Double? {
        if (ms < 0) return null
        val seconds = ms / 1000.0
        val duration = durationSeconds
        if (duration != null && seconds > duration + 5.0) return null
        return duration?.let { seconds.coerceAtMost(it) } ?: seconds
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val TAG = "SiloZidoo"
    }
}

private data class NativeSample(val positionMs: Long, val paused: Boolean)

/** Query only loopback, no redirects/proxy/credentials. Refuse an unrelated
 * native playback session rather than recording somebody else's progress. */
private suspend fun readStatus(expectedUrl: String, sessionId: String): NativeSample? {
    val json = localPlayerRequest("getPlayStatus") ?: return null
    if (json.optInt("status") != 200) return null
    val video = json.optJSONObject("video") ?: return null
    if (!matchesZidooStream(video.optString("path"), expectedUrl, sessionId)) return null
    val position = video.optLong("currentPosition", -1)
    val duration = video.optLong("duration", -1)
    val state = video.optInt("status", -1)
    if (position < 0 || duration <= 0 || position > duration || state !in 0..2) return null
    return NativeSample(position, paused = state != 1)
}

/** The vendor API really uses "positon" (not "position"). */
private suspend fun seekNative(positionMs: Long): Boolean =
    localPlayerRequest("seekTo?positon=$positionMs")?.optInt("status") == 200

private suspend fun localPlayerRequest(endpoint: String): JSONObject? = withContext(Dispatchers.IO) {
    var connection: HttpURLConnection? = null
    try {
        connection = (URL("http://127.0.0.1:9529/ZidooVideoPlay/$endpoint")
            .openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
            connectTimeout = 1_000
            readTimeout = 1_000
            instanceFollowRedirects = false
        }
        if (connection.responseCode != 200) return@withContext null
        val body = connection.inputStream.bufferedReader().use { reader ->
            val buffer = CharArray(4096)
            val text = StringBuilder()
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                if (text.length + count > 65_536) return@withContext null
                text.append(buffer, 0, count)
            }
            text.toString()
        }
        JSONObject(body)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } finally {
        connection?.disconnect()
    }
}
