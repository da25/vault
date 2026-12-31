package vault.medialibrary.identification

enum class UnresolvedReason { UNSUPPORTED_CONTENT, MULTIPLE_MOVIES, AMBIGUOUS, NO_MATCH }

/** A reported property of this copy. Unknown or contradictory evidence leaves it absent. */
enum class VideoResolution(val label: String) {
    SD("SD"),
    P480("480p"),
    P576("576p"),
    HD("720p"),
    FULL_HD("1080p"),
    QHD("1440p"),
    UHD("2160p"),
    UHD_8K("4320p"),
    ;

    companion object {
        fun reported(value: String?): VideoResolution? = when (val label = value?.trim()?.lowercase()) {
            "hd" -> HD
            "full hd", "fhd" -> FULL_HD
            "4k", "uhd" -> UHD
            "8k" -> UHD_8K
            else -> entries.firstOrNull { it.label.equals(label, ignoreCase = true) }
        }
    }
}

sealed interface Identification {
    data class Identified(
        val tmdbId: Long,
        val evidenceSummary: String,
        val resolution: VideoResolution?,
    ) : Identification {
        init {
            require(tmdbId > 0) { "Identified tmdbId must be positive" }
            require(evidenceSummary.isNotBlank()) { "Identified evidenceSummary must be nonblank" }
        }
    }

    data class Unresolved(
        val category: UnresolvedReason,
        val reason: String,
    ) : Identification {
        init {
            require(reason.isNotBlank()) { "Unresolved reason must be nonblank" }
        }
    }
}
