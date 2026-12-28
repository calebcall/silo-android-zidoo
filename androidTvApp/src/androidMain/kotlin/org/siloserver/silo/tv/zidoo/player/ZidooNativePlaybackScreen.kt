package org.siloserver.silo.tv.zidoo.player

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.tv.material3.Text
import org.siloserver.silo.tv.zidoo.SiloZidooPerf

/** Separate route from the Media3 screen, so it never constructs a second player. */
@Composable
internal fun ZidooNativePlaybackScreen(
    contentId: String,
    libraryId: Int?,
    fileId: Int?,
    resumePositionSeconds: Double?,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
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
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("Opening Zidoo player…")
    }
}
