package org.siloserver.silo.tv.zidoo.player

import org.siloserver.silo.common.player.VideoSessionStartV3
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.isTimeout

/** Safe for the TV, the process-local report and logcat. No response text,
 * stream URLs, exception data, account names or file identifiers. */
internal enum class PlaybackIssue(val heading: String, val hint: String) {
    NoSelection("No selection", "No Silo item was selected."),
    SignedOut("Sign-in required", "Sign in to Silo first."),
    NoProfile("Profile required", "Select a Silo profile first."),
    SignIn("Sign-in required", "Silo needs you to sign in again."),
    Denied("Access denied", "Silo denied playback. Check the active profile."),
    ProfileChanged("Profile changed", "The active Silo profile changed."),
    Missing("Item unavailable", "This item is unavailable. Reopen it from the library."),
    NoFile("File unavailable", "No playable file was found."),
    FileMismatch("Version mismatch", "Silo returned a conflicting file selection. Reopen the movie or episode and select the version again."),
    Version("Version unavailable", "The selected file is no longer available."),
    Timeout("Silo timed out", "Silo took too long to respond. Try again."),
    Network("Connection failed", "Couldn’t reach Silo. Check the player’s network connection."),
    Throttled("Server busy", "Too many requests. Wait a moment before trying again."),
    Unavailable("Server unavailable", "Silo is temporarily unavailable. Try again shortly."),
    Upgrade("Server update required", "Update Silo Server to enable playback."),
    Retry("Playback failed", "Silo couldn’t start this file. Try playing it again."),
    CheckVersion("Playback failed", "Silo couldn’t start this file. Check the selected version."),
    Details("Item lookup failed", "Could not load the selected Silo item."),
    Admission("Playback setup failed", "Silo could not prepare native direct playback."),
    Headers("Unsupported stream", "The stream requires request headers that the native player cannot accept safely."),
    Stream("Unsupported stream", "Silo did not return a suitable HTTP stream."),
    Resume("Resume check failed", "Could not verify the updated resume position. Try again."),
    Native("Player did not open", "Silo could not start the native player. Try again."),
    ;

    val refusal get() = PlaybackRefusal(heading, hint)
}

internal fun nativePlaybackIssue(result: ApiResult<*>, selectingFile: Boolean): PlaybackIssue {
    val fallback = if (selectingFile) PlaybackIssue.Details else PlaybackIssue.Admission
    return when (result) {
        is ApiResult.NetworkError -> {
            if (result.isTimeout || result.exception is java.net.SocketTimeoutException) {
                PlaybackIssue.Timeout
            } else PlaybackIssue.Network
        }
        is ApiResult.Error -> when (result.code) {
            401 -> PlaybackIssue.SignIn
            403 -> PlaybackIssue.Denied
            404, 410 -> if (selectingFile) PlaybackIssue.Missing else fallback
            408, 504 -> PlaybackIssue.Timeout
            429 -> PlaybackIssue.Throttled
            502, 503 -> PlaybackIssue.Unavailable
            else -> fallback
        }
        is ApiResult.Success -> when (val decision = result.data) {
            VideoSessionStartV3.ServerUpgradeRequired -> PlaybackIssue.Upgrade
            is VideoSessionStartV3.Terminal ->
                if (decision.retryable) PlaybackIssue.Retry else PlaybackIssue.CheckVersion
            else -> fallback
        }
    }
}
