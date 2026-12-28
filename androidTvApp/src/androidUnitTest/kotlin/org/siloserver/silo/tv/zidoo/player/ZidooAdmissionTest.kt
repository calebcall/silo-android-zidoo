package org.siloserver.silo.tv.zidoo.player

import org.junit.Assert.assertEquals
import org.junit.Test
import org.siloserver.silo.model.playback.PlaybackDelivery
import org.siloserver.silo.model.playback.PlaybackPlanV3
import org.siloserver.silo.model.playback.PlaybackSourceDescriptorV3
import org.siloserver.silo.model.playback.PlaybackStreamProtocol
import org.siloserver.silo.model.playback.PlaybackStreamV3
import org.siloserver.silo.model.playback.PlaybackTransformationV3

class ZidooAdmissionTest {
    private val stream = PlaybackStreamV3("/stream/test", PlaybackStreamProtocol.HTTP_PROGRESSIVE)
    private val plan = PlaybackPlanV3(
        planId = "test", delivery = PlaybackDelivery.ORIGINAL_HTTP, stream = stream, decisionReason = "test",
    )

    @Test fun fileHintsCanBeOmittedButMustAgreeWhenPresent() {
        val ids = listOf(null, 0, 17, 18)
        for (requested in ids) for (effective in ids) for (source in ids) for (session in listOf(17, 18)) {
            val candidate = plan.copy(
                requestedMediaFileId = requested, effectiveMediaFileId = effective,
                source = PlaybackSourceDescriptorV3(mediaFileId = source),
            )
            val valid = listOf(requested, effective, source, session).filterNotNull().all { it == 17 }
            assertEquals(if (valid) NativeAdmission.Direct else NativeAdmission.DifferentFile,
                candidate.nativeAdmission(17, session))
        }
        assertEquals(NativeAdmission.DifferentFile, plan.nativeAdmission(0, 0))
    }

    @Test fun originalHttpStillRequiresProgressiveDeliveryWithoutTransformsOrHeaders() {
        for (delivery in PlaybackDelivery.entries) for (protocol in PlaybackStreamProtocol.entries) {
            val candidate = plan.copy(delivery = delivery, stream = stream.copy(protocol = protocol))
            val direct = delivery == PlaybackDelivery.ORIGINAL_HTTP && protocol == PlaybackStreamProtocol.HTTP_PROGRESSIVE
            assertEquals(if (direct) NativeAdmission.Direct else NativeAdmission.UnsupportedDelivery,
                candidate.nativeAdmission(17, 17))
        }
        assertEquals(NativeAdmission.UnsupportedDelivery, plan.copy(
            transformations = listOf(PlaybackTransformationV3("remux")),
        ).nativeAdmission(17, 17))
        assertEquals(NativeAdmission.Headers, plan.copy(
            stream = stream.copy(headers = mapOf("X-Example" to "test")),
        ).nativeAdmission(17, 17))
    }
}
