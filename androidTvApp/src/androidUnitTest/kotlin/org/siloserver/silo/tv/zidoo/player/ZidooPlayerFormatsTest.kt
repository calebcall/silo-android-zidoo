package org.siloserver.silo.tv.zidoo.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.model.playback.AudioPassthroughCapabilities
import org.siloserver.silo.model.playback.CLIENT_DV8_BASE_LAYER_FALLBACK_V1_CLAIM
import org.siloserver.silo.model.playback.CLIENT_SELECTED_AUDIO_TRACK_V1_CLAIM
import org.siloserver.silo.model.playback.ClientCodecCapabilities
import org.siloserver.silo.model.playback.ClientPlaybackContext
import org.siloserver.silo.model.playback.DELIVERY_CLASS_HLS
import org.siloserver.silo.model.playback.DELIVERY_CLASS_ORIGINAL_HTTP
import org.siloserver.silo.model.playback.DeliveryCapability
import org.siloserver.silo.model.playback.HdrCapabilities
import org.siloserver.silo.model.playback.PlaybackOutputContext
import org.siloserver.silo.model.playback.PlaybackTransformationV3

/** A stereo, SDR screen, which made Silo convert a Dolby Vision film with DTS 5.1. */
class ZidooPlayerFormatsTest {
    private val stereo = AudioPassthroughCapabilities(maxChannels = 2)
    private val capabilities = ClientCodecCapabilities(
        codecsVideo = listOf("hevc"), codecsAudio = listOf("aac", "flac"),
        hdrDetails = HdrCapabilities(), audioPassthrough = stereo,
    )
    private val delivery = DeliveryCapability(
        containers = listOf("mkv"), videoCodecs = listOf("hevc"), audioDecodeCodecs = listOf("aac", "flac"),
        maxChannels = 2, hdrDetails = HdrCapabilities(),
        transformations = listOf(PlaybackTransformationV3("client_dv7_to_hdr10")),
        validatedClaims = listOf(CLIENT_SELECTED_AUDIO_TRACK_V1_CLAIM, CLIENT_DV8_BASE_LAYER_FALLBACK_V1_CLAIM),
    )
    private val context = ClientPlaybackContext(
        formFactor = "tv", appVersion = "test",
        output = PlaybackOutputContext(hdrDetails = HdrCapabilities(), audioPassthrough = stereo),
        deliveries = mapOf(DELIVERY_CLASS_ORIGINAL_HTTP to delivery, DELIVERY_CLASS_HLS to delivery),
    )
    private val original = context.forZidooPlayer().deliveries.getValue(DELIVERY_CLASS_ORIGINAL_HTTP)

    @Test fun surroundAudioDoesNotDependOnTheScreen() {
        val surround = listOf("ac3", "eac3", "eac3_joc", "dts", "dts_hd", "truehd")
        assertEquals(listOf("aac", "flac") + surround, capabilities.forZidooPlayer().codecsAudio)
        assertEquals(listOf("aac", "flac") + surround, original.audioDecodeCodecs)
        // A leftover two-channel ceiling would still refuse 5.1.
        assertNull(original.maxChannels)
        val once = capabilities.forZidooPlayer()
        assertEquals(once, once.forZidooPlayer())
    }

    @Test fun thePlayerConvertsHdrInsteadOfTheServer() {
        assertTrue("client_managed_dynamic_range_v1" in original.validatedClaims)
        assertTrue(CLIENT_SELECTED_AUDIO_TRACK_V1_CLAIM in original.validatedClaims)
    }

    @Test fun media3RoutesAreWithdrawnBecauseTheNativeRouteRefusesThem() {
        assertTrue(original.transformations.isEmpty())
        assertFalse(CLIENT_DV8_BASE_LAYER_FALLBACK_V1_CLAIM in original.validatedClaims)
    }

    @Test fun theScreenItselfIsStillReportedHonestly() {
        val native = context.forZidooPlayer()
        assertEquals(context.output, native.output)
        assertEquals(delivery, native.deliveries.getValue(DELIVERY_CLASS_HLS))
        assertEquals(capabilities.hdrDetails, capabilities.forZidooPlayer().hdrDetails)
        assertEquals(stereo, capabilities.forZidooPlayer().audioPassthrough)
    }

    @Test fun aMissingOriginalDeliveryIsLeftAlone() {
        val none = context.copy(deliveries = emptyMap())
        assertEquals(none, none.forZidooPlayer())
    }
}
