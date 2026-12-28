package org.siloserver.silo.tv.zidoo.player

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.siloserver.silo.model.catalog.WatchDetail
import org.junit.Test
import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.catalog.LeafItemUserData

class ZidooStartPositionTest {
    private val original = FileVersion(fileId = 1, duration = 1200.0, editionKey = "theatrical")
    private val saved = LeafItemUserData(lastFileId = 1, positionSeconds = 500.0, durationSeconds = 1200.0)

    @Test fun startOverAndFreshRewatchBeatAStaleCard() {
        val versions = listOf(original)
        assertTrue(zidooStartPosition(0.0, saved, original, versions) == 0.0)
        assertTrue(zidooStartPosition(900.0, saved.copy(played = true), original, versions) == 500.0)
        for (position in listOf(-1.0, 0.0, 30.0, 1195.0, 1201.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertTrue(zidooStartPosition(900.0, saved.copy(positionSeconds = position), original, versions) == 0.0)
        }
        for (position in listOf(30.01, 1194.99)) {
            assertTrue(zidooStartPosition(null, saved.copy(positionSeconds = position), original, versions) == position)
        }
    }

    @Test fun aDifferentEncodeOfTheSameCutCanResume() {
        val alternate = original.copy(fileId = 2, editionKey = " theatrical ")
        assertTrue(zidooStartPosition(null, saved, alternate, listOf(original, alternate)) == 500.0)
        val extended = alternate.copy(editionKey = "extended")
        assertTrue(zidooStartPosition(900.0, saved, extended, listOf(original, extended)) == 0.0)
        val missing = saved.copy(lastFileId = 99, lastEditionKey = original.editionKey)
        assertTrue(zidooStartPosition(null, missing, alternate, listOf(alternate)) == 500.0)
        assertTrue(zidooStartPosition(900.0, missing, extended, listOf(extended)) == 0.0)
    }

    @Test fun differentPartsAndGroupsNeverInheritTheCardPosition() {
        val first = original.copy(presentationPartIndex = 1, presentationPartTotal = 2, presentationGroupKey = "a")
        val second = first.copy(fileId = 2, presentationPartIndex = 2)
        val otherGroup = first.copy(fileId = 3, presentationGroupKey = "b")
        val versions = listOf(first, second, otherGroup)
        assertTrue(zidooStartPosition(900.0, saved, second, versions) == 0.0)
        assertTrue(zidooStartPosition(900.0, saved, otherGroup, versions) == 0.0)
    }

    @Test fun checkBothKnownDurationsAndAllowMissingHistory() {
        val shorter = original.copy(duration = 505.0)
        assertTrue(zidooStartPosition(null, saved, shorter, listOf(shorter)) == 0.0)
        assertTrue(zidooStartPosition(null, saved.copy(durationSeconds = 502.0), original, listOf(original)) == 0.0)
        val unknown = original.copy(duration = 0.0)
        assertTrue(zidooStartPosition(null, saved.copy(durationSeconds = null), unknown, listOf(unknown)) == 500.0)
        assertTrue(zidooStartPosition(500.0, null, original, listOf(original)) == 500.0)
        assertTrue(zidooStartPosition(1195.0, null, original, listOf(original)) == 0.0)
        assertTrue(zidooStartPosition(null, null, original, listOf(original)) == 0.0)
    }

    @Test fun immediateReplayUsesTheServerAfterStopRecovery() = runBlocking {
        val fresh = WatchDetail("film", "movie", "A", versions = listOf(original), userData = saved)
        var reads = 0
        for (seconds in listOf(95.5, 38.0, 0.0, 1199.0)) {
            val position = zidooAdmittedPosition(52.0, false, true, "film", 1) {
                reads++
                fresh.copy(userData = saved.copy(positionSeconds = seconds))
            }
            assertTrue(position == if (seconds in 31.0..1194.0) seconds else 0.0)
        }
        assertTrue(reads == 4)
        assertTrue(zidooAdmittedPosition(52.0, false, true, "film", 1) { fresh.copy(userData = null) } == 0.0)
    }

    @Test fun ordinaryReplayAndExplicitStartOverSkipAnotherRead() = runBlocking {
        assertTrue(zidooAdmittedPosition(52.0, false, false, "film", 1) { error("unexpected") } == 52.0)
        assertTrue(zidooAdmittedPosition(52.0, true, true, "film", 1) { error("unexpected") } == 0.0)
    }

    @Test fun recoveryNeverSwapsTheSelectedFileOrUsesUnverifiedProgress() = runBlocking {
        val alternate = original.copy(fileId = 2, editionKey = "extended")
        val detail = WatchDetail("film", "movie", "A", versions = listOf(original, alternate), userData = saved)
        assertTrue(zidooAdmittedPosition(52.0, false, true, "film", 2) { detail } == 0.0)
        assertTrue(zidooAdmittedPosition(52.0, false, true, "film", 1) { null } == null)
        assertTrue(zidooAdmittedPosition(52.0, false, true, "film", 3) { detail } == null)
        assertTrue(zidooAdmittedPosition(52.0, false, true, "other", 1) { detail } == null)
    }
}
