package org.siloserver.silo.tv.zidoo.player

import org.siloserver.silo.tv.zidoo.SiloZidooPerf
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import org.koin.compose.koinInject
import org.siloserver.silo.network.AccessChangeSignals
import org.siloserver.silo.network.IdentityTransitionBarrier

/** Separate route from the Media3 screen, so it never constructs a second player. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun ZidooNativePlaybackScreen(
    contentId: String,
    libraryId: Int?,
    fileId: Int?,
    resumePositionSeconds: Double?,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    val transitions: IdentityTransitionBarrier = koinInject()
    val signals: AccessChangeSignals = koinInject()
    val (generation, revision) = remember { transitions.generation.value to signals.revision.value }
    var launched by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        onExit()
    }
    LaunchedEffect(Unit) {
        if (!launched) {
            launched = true
            SiloZidooPerf.mark("native_route_requested")
            try {
                launcher.launch(Intent(context, ZidooPlaybackActivity::class.java).apply {
                    putExtra(ZidooLaunchViewer.GENERATION, generation)
                    putExtra(ZidooLaunchViewer.REVISION, revision)
                    putExtra("content_id", contentId)
                    libraryId?.let { putExtra("library_id", it) }
                    fileId?.let { putExtra("file_id", it) }
                    resumePositionSeconds?.let { putExtra("resume_seconds", it) }
                })
            } catch (_: Exception) {
                android.widget.Toast.makeText(context, "Could not open the Zidoo player.", android.widget.Toast.LENGTH_LONG).show()
                onExit()
            }
        }
    }
    // The bridge activity owns any message. A quick start shows no text.
    Box(Modifier.fillMaxSize())
}
