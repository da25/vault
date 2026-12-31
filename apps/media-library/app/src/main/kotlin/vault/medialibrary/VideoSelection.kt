package vault.medialibrary.playback.selection

import org.springframework.stereotype.Component
import vault.medialibrary.playback.PlaybackProperties
import vault.medialibrary.playback.PlaybackUnavailableException

@Component
class VideoSelection(settings: PlaybackProperties) {
    private val suffixes = settings.videoSuffixes

    /** Preserve provider order on ties. An index keeps the original file-to-link pairing intact. */
    fun <T> largestIndex(files: List<T>, path: (T) -> String, bytes: (T) -> Long): Int = files.indices
        .asSequence()
        .filter { index -> isVideo(path(files[index])) }
        .maxByOrNull { bytes(files[it]) }
        ?: throw PlaybackUnavailableException("No supported video was found in this copy")

    private fun isVideo(path: String): Boolean = suffixes.any { path.endsWith(it, ignoreCase = true) }
}
