package org.siloserver.silo.tv.zidoo.player

import org.siloserver.silo.common.ui.eligibleResumePosition
import org.siloserver.silo.common.ui.savedPositionMatchesEdition
import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.catalog.LeafItemUserData
import org.siloserver.silo.model.catalog.WatchDetail

/** A card can predate a journaled stop. Use the fresh watch detail even
 * when it resets progress. Only an explicit Start Over always wins. */
internal fun zidooStartPosition(
    cardPosition: Double?,
    saved: LeafItemUserData?,
    selected: FileVersion,
    versions: List<FileVersion>,
): Double {
    if (cardPosition == 0.0 || !savedPositionMatchesEdition(saved, selected, versions)) return 0.0
    val position = eligibleResumePosition(saved?.positionSeconds ?: cardPosition, saved?.durationSeconds)
    // Two encodes of the same cut can have slightly different runtimes.
    return eligibleResumePosition(position, selected.duration) ?: 0.0
}

/** Admission can replay a journaled exit after the initial metadata read.
 * Ask the server which position actually won, keeping the admitted file fixed.
 * Null means the refreshed selection could not be verified. */
internal suspend fun zidooAdmittedPosition(
    requestPosition: Double,
    startOver: Boolean,
    stopRevisionChanged: Boolean,
    contentId: String,
    fileId: Int,
    reread: suspend () -> WatchDetail?,
): Double? {
    if (startOver) return 0.0
    if (!stopRevisionChanged) return requestPosition
    val fresh = reread()?.takeIf { it.contentId == contentId } ?: return null
    val selected = fresh.versions.singleOrNull { it.fileId == fileId } ?: return null
    return zidooStartPosition(null, fresh.userData, selected, fresh.versions)
}
