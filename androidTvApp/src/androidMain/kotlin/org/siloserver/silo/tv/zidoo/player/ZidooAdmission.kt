package org.siloserver.silo.tv.zidoo.player

import org.siloserver.silo.model.playback.PlaybackDelivery
import org.siloserver.silo.model.playback.PlaybackPlanV3
import org.siloserver.silo.model.playback.PlaybackStreamProtocol

internal enum class NativeAdmission { Direct, DifferentFile, UnsupportedDelivery, Headers }

/**
 * The session can inherit our requested ID when Silo omits the effective ID.
 * Check the other file identities before applying a resume point or custom start.
 * Older plans can omit any of those optional fields.
 */
internal fun PlaybackPlanV3.nativeAdmission(selectedId: Int, sessionFileId: Int): NativeAdmission {
    val ids = listOfNotNull(sessionFileId, requestedMediaFileId, effectiveMediaFileId, source.mediaFileId)
    if (selectedId <= 0 || ids.any { it != selectedId }) return NativeAdmission.DifferentFile
    if (delivery != PlaybackDelivery.ORIGINAL_HTTP ||
        stream.protocol != PlaybackStreamProtocol.HTTP_PROGRESSIVE || transformations.isNotEmpty()
    ) return NativeAdmission.UnsupportedDelivery
    if (stream.effectiveRequestHeaders.isNotEmpty()) return NativeAdmission.Headers
    return NativeAdmission.Direct
}
