package vault.medialibrary.watchlist.sync

import vault.medialibrary.simkl.SimklUpstreamException
import vault.medialibrary.simkl.sync.SimklActivities
import java.time.OffsetDateTime

internal enum class MovieChanges { INITIAL, STATUSES, REMOVALS, BOTH, NONE }

// Simkl's date_from excludes removals. Ratings and playback alone need no watch status work.
internal fun SimklActivities.changesSince(previous: SimklActivities?): MovieChanges {
    if (previous == null) {
        return MovieChanges.INITIAL
    }
    fun advanced(before: String?, after: String?): Boolean {
        if (before == after) {
            return false
        }
        if (before == null) {
            return true
        }
        if (after == null || OffsetDateTime.parse(after).isBefore(OffsetDateTime.parse(before))) {
            throw SimklUpstreamException("Simkl activity moved backwards", retryable = true)
        }
        return true
    }
    val changed = advanced(previous.all, all)
    val moviesChanged = advanced(previous.moviesAll, moviesAll)
    val statuses = listOf(
        advanced(previous.planned, planned),
        advanced(previous.completed, completed),
        advanced(previous.dropped, dropped),
    ).any { it }
    val removals = advanced(previous.removed, removed)
    if ((!changed && moviesChanged) || (!moviesChanged && (statuses || removals))) {
        throw SimklUpstreamException("Inconsistent Simkl activity snapshot", retryable = true)
    }
    return when {
        !statuses && !removals -> MovieChanges.NONE
        previous.all == null -> MovieChanges.INITIAL
        statuses && removals -> MovieChanges.BOTH
        removals -> MovieChanges.REMOVALS
        else -> MovieChanges.STATUSES
    }
}
