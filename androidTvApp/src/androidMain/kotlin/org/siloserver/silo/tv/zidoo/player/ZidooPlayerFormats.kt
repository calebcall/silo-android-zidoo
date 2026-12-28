package org.siloserver.silo.tv.zidoo.player

import org.siloserver.silo.model.playback.CLIENT_DV10_BASE_LAYER_FALLBACK_V1_CLAIM
import org.siloserver.silo.model.playback.CLIENT_DV8_BASE_LAYER_FALLBACK_V1_CLAIM
import org.siloserver.silo.model.playback.ClientCodecCapabilities
import org.siloserver.silo.model.playback.ClientPlaybackContext
import org.siloserver.silo.model.playback.DELIVERY_CLASS_ORIGINAL_HTTP

/**
 * Silo's claim that the player maps any source range onto the screen itself,
 * so the original file does not depend on what the screen supports.
 */
private const val CLIENT_MANAGED_DYNAMIC_RANGE = "client_managed_dynamic_range_v1"

/** Android on the Z9X has no decoder for these. The Zidoo player does. */
private val ZIDOO_AUDIO = listOf("ac3", "eac3", "eac3_joc", "dts", "dts_hd", "truehd")

/**
 * Android describes Media3 and the attached screen. The Zidoo player decodes
 * surround audio and converts HDR on its own, so a stereo or SDR screen must
 * not make Silo replace the original file.
 */
internal fun ClientCodecCapabilities.forZidooPlayer(): ClientCodecCapabilities =
    copy(codecsAudio = (codecsAudio + ZIDOO_AUDIO).distinct())

/**
 * The same for the original-file delivery. Media3's Dolby Vision routes are
 * withdrawn because the Zidoo player opens the file without them.
 */
internal fun ClientPlaybackContext.forZidooPlayer(): ClientPlaybackContext {
    val original = deliveries[DELIVERY_CLASS_ORIGINAL_HTTP] ?: return this
    val media3Only = setOf(CLIENT_DV8_BASE_LAYER_FALLBACK_V1_CLAIM, CLIENT_DV10_BASE_LAYER_FALLBACK_V1_CLAIM)
    return copy(
        deliveries = deliveries + (
            DELIVERY_CLASS_ORIGINAL_HTTP to original.copy(
                audioDecodeCodecs = (original.audioDecodeCodecs + ZIDOO_AUDIO).distinct(),
                maxChannels = null,
                transformations = emptyList(),
                validatedClaims = original.validatedClaims - media3Only + CLIENT_MANAGED_DYNAMIC_RANGE,
            )
        ),
    )
}
