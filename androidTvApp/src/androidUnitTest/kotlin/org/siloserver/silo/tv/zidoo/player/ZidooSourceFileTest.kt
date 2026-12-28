package org.siloserver.silo.tv.zidoo.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.siloserver.silo.model.playback.PlaybackDelivery
import org.siloserver.silo.model.playback.PlaybackSourceDescriptorV3

class ZidooSourceFileTest {
    private val source = PlaybackSourceDescriptorV3(
        mediaFileId = 42, container = "Matroska", videoCodec = " hevc ",
        audioCodec = "truehd", dynamicRange = "dolby_vision", dolbyVisionProfile = 7,
        bitrateKbps = 11674,
    )

    @Test fun labelsDescribeOnlyKnownFileFacts() {
        val facts = checkNotNull(ZidooSourceFile.from(source, 42))
        assertEquals("HEVC · MKV", facts.video)
        assertEquals("TrueHD", facts.audio)
        assertEquals("Dolby Vision P7", facts.range)
        assertEquals("11.7 Mbps", facts.bitrate)
        assertEquals("HDR10", ZidooSourceFile.from(source.copy(dynamicRange = "hdr10"), 42)?.range)
        assertEquals("Dolby Vision", ZidooSourceFile.from(source.copy(dolbyVisionProfile = -1), 42)?.range)
        assertEquals("DTS", ZidooSourceFile.from(source.copy(audioCodec = "dts"), 42)?.audio)
        assertEquals("960 kbps", ZidooSourceFile.from(source.copy(bitrateKbps = 960), 42)?.bitrate)
    }

    @Test fun noArbitraryMetadataOrOtherVersionCanEnterTheReport() {
        assertEquals(null, ZidooSourceFile.from(source, 43))
        assertEquals(null, ZidooSourceFile.from(PlaybackSourceDescriptorV3(), 42))
        val arbitrary = "https://example.invalid/private"
        val bad = source.copy(
            videoCodec = arbitrary, audioCodec = "DTS\n" + arbitrary, dynamicRange = arbitrary,
            container = arbitrary, bitrateKbps = Int.MAX_VALUE,
        )
        assertEquals(null, ZidooSourceFile.from(bad, 42))
        assertEquals("MP4", ZidooSourceFile.from(bad.copy(container = "mp4", mediaFileId = null), 42)?.video)
    }

    @Test fun factsRequireAConfirmedLaunchAndLeaveWithTheViewerOrAttempt() {
        val history = ZidooPlaybackReport()
        val facts = checkNotNull(ZidooSourceFile.from(source, 42))
        val first = history.begin(1)
        first.launched(200, source = facts)
        assertEquals(null, first.source)
        first.matched(400, true)
        assertEquals(null, first.source)
        first.matched(600, false)
        assertEquals(facts, first.source)
        assertTrue(history.forViewer(2) == null)
        val next = history.begin(1)
        next.refused(PlaybackDelivery.SERVER_TRANSCODE_HLS)
        next.launched(200, source = facts)
        next.matched(600, false)
        assertEquals(null, history.forViewer(1)?.source)
    }
}
