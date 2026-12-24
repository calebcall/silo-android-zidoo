package org.siloserver.silo.tv.zidoo

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext
import org.siloserver.silo.common.player.PlaybackCapabilityDetector
import org.siloserver.silo.common.player.PlaybackSessionManager
import org.siloserver.silo.common.player.VideoSessionStartV3
import org.siloserver.silo.common.player.audio.PassthroughSuppressionScope
import org.siloserver.silo.common.player.resolvePlaybackStreamUrl
import org.siloserver.silo.domain.player.BufferingQualityMode
import org.siloserver.silo.model.playback.PlaybackDelivery
import org.siloserver.silo.model.playback.PlaybackStreamProtocol
import org.siloserver.silo.model.playback.ProgressPersistenceV3
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.repository.CatalogRepository

/**
 * ADB-only local experiment: negotiate a fresh signed, original-file Silo
 * session using the selected profile, then pass the exact URL to Zidoo.
 *
 * No forced codec/display claims, account bearer tokens, local NAS paths,
 * or changes to normal Media3 playback. A separate session manager avoids
 * replacing the ordinary player's in-process attempt. CLIENT persistence
 * and no progress write make this a transport test, not a resume-state test.
 */
@UnstableApi
class ZidooProbeActivity : ComponentActivity() {
    private val nativeResult = CompletableDeferred<ActivityResult>()
    private val nativePlayer = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        nativeResult.complete(it)
    }
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            finish()
            return
        }
        status = TextView(this).apply {
            text = "Preparing Zidoo native playback test…"
            textSize = 20f
            setPadding(32, 32, 32, 32)
        }
        setContentView(status)
        lifecycleScope.launch { runProbe() }
    }

    private suspend fun runProbe() {
        val koin = GlobalContext.get()
        val manager = PlaybackSessionManager(
            playbackRepository = koin.get(),
            tokenManager = koin.get(),
            passthroughSuppression = PassthroughSuppressionScope.None,
            bufferingQualityMode = { BufferingQualityMode.NEVER },
        )
        var sessionId: String? = null
        try {
            val contentId = intent.getStringExtra("content_id")?.takeIf(String::isNotBlank)
                ?: return fail("Pass a Silo content_id to the test activity.")
            val catalog = koin.get<CatalogRepository>()
            val owner = catalog.captureWatchAuthority()
                ?: return fail("Sign in to the development Silo app and select a profile first.")
            val profileId = owner.profileId
                ?: return fail("Select a Silo profile first.")
            val explicitFileId = intent.getIntExtra("file_id", -1).takeIf { it > 0 }
            val detail = when (val result = catalog.getWatchDetail(contentId, owner, fileId = explicitFileId)) {
                is ApiResult.Success -> result.data
                else -> return fail("Could not load the selected Silo item.")
            }
            val version = if (explicitFileId == null) detail.versions.singleOrNull()
                else detail.versions.firstOrNull { it.fileId == explicitFileId }
            if (version == null) {
                val ids = detail.versions.joinToString(", ") { it.fileId.toString() }
                return fail("Choose one file_id for this item. Available IDs: $ids")
            }

            // A deliberately conservative first probe: current HDMI route and
            // platform decoder evidence, without Silo's own FFmpeg audio fallback.
            val detector = koin.get<PlaybackCapabilityDetector>()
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
                startPosition = 0.0,
                progressPersistence = ProgressPersistenceV3.CLIENT,
                expectedMetadataOwner = owner,
                allowAlternateVersions = false,
                headerAuthenticatedMedia = false,
            )
            val ready = (decision as? ApiResult.Success)?.data as? VideoSessionStartV3.Ready
                ?: return fail("Silo could not prepare a playable transport test.")
            sessionId = ready.session.sessionId
            val plan = ready.plan
            if (plan.delivery != PlaybackDelivery.ORIGINAL_HTTP ||
                plan.stream.protocol != PlaybackStreamProtocol.HTTP_PROGRESSIVE ||
                plan.transformations.isNotEmpty()
            ) {
                return fail("Silo selected ${plan.delivery}, not an unmodified original HTTP stream. No transcoded test will be launched.")
            }
            if (plan.stream.effectiveRequestHeaders.isNotEmpty()) {
                return fail("The stream requires request headers; the native handoff must not expose account credentials.")
            }
            if (!catalog.isWatchAuthorityCurrent(owner)) {
                return fail("The active Silo profile changed during preparation.")
            }
            val uri = Uri.parse(resolvePlaybackStreamUrl(owner.serverUrl, plan.stream.url))
            if (uri.scheme !in listOf("http", "https") || uri.host.isNullOrBlank() || uri.userInfo != null) {
                return fail("Silo returned a URL that cannot be passed safely to the native player.")
            }
            val mime = plan.stream.mimeType?.takeIf { it.startsWith("video/") } ?: when (plan.stream.container?.lowercase()) {
                "mkv", "matroska" -> "video/x-matroska"
                "mp4", "m4v" -> "video/mp4"
                else -> "video/*"
            }
            val handoff = Intent(Intent.ACTION_VIEW).apply {
                component = ComponentName("com.android.gallery3d", "com.android.gallery3d.app.MovieActivity")
                setDataAndType(uri, mime)
                putExtra("title", detail.title)
                putExtra("from_start", true)
                putExtra("return_result", true)
            }
            // Never log the URI or the response Intent; either can carry the
            // server's session-scoped stream token.
            Log.i(TAG, "Launching native player: original_http, $mime, fileId=${version.fileId}")
            status.text = "Zidoo native player launched. Return with Back to stop the test."
            nativePlayer.launch(handoff)
            val result = nativeResult.await()
            @Suppress("DEPRECATION")
            val positionMs = result.data?.extras?.get("position") as? Number
            Log.i(TAG, "Native player returned ok=${result.resultCode == Activity.RESULT_OK}, positionMs=${positionMs?.toLong() ?: -1}")
            Toast.makeText(this, "Native player returned. Stopping the Silo test session.", Toast.LENGTH_LONG).show()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Exception messages can contain authenticated URLs. Keep them out
            // of logs and diagnostics; the exception type is enough here.
            fail("Native playback test failed (${error.javaClass.simpleName}).")
        } finally {
            withContext(NonCancellable) {
                sessionId?.let { id ->
                    try {
                        val result = manager.stopSession(id)
                        Log.i(TAG, "Test session stop acknowledged=${result is ApiResult.Success}")
                    } catch (_: Exception) {
                        Log.w(TAG, "Could not confirm test session stop.")
                    }
                }
            }
            if (!isFinishing) finish()
        }
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val TAG = "SiloZidooProbe"
    }
}
