package vault.medialibrary.simkl

internal fun artworkPath(raw: String?): String? = raw?.takeIf { path ->
    path.split('/').all { segment ->
        segment.isNotEmpty() && segment != "." && segment != ".." &&
            segment.all { it.isLetterOrDigit() || it in "-_." }
    }
}
