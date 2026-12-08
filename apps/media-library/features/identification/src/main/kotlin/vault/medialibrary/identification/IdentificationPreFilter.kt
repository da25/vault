package vault.medialibrary.identification

/**
 * Deterministic pre-LLM refusal guardrails for release names that cannot be a single canonical movie.
 *
 * Adapted from production failure modes observed in Debrid Media Manager:
 * - Pure audio/music releases (FLAC/MP3/discographies with no video tag)
 * - JAV release codes (e.g. PKPD-234.mp4)
 * - Multi-film collections/trilogies/anthologies without a single release year
 */
internal object IdentificationPreFilter {
    private val audioTag =
        Regex(
            """\b(?:flac|mp3|alac|\d{2}[- ]?bit|\d+(?:\.\d+)?[- ]?khz|\d+[- ]?kbps|discography)\b""",
            RegexOption.IGNORE_CASE,
        )
    private val videoTag =
        Regex(
            """\b(?:\d{3,4}[pi]|4k|uhd|blu-?ray|bd(?:rip|remux)?|br-?rip|web(?:-?dl|-?rip)?|hdtv|dvd\w*|remux|[xh]\.?26[45]|hevc|avc|xvid|divx|mkv|mp4|avi)\b""",
            RegexOption.IGNORE_CASE,
        )
    private val javCode = Regex("""^(?:[\w.-]+@)?[a-z]{2,6}-\d{3,5}(?:\.\w{2,4})?$""", RegexOption.IGNORE_CASE)
    private val boxSet =
        Regex("""\b(?:collection|trio?logy|quadrilogy|saga|anthology|\d+[- ]?films?)\b""", RegexOption.IGNORE_CASE)
    private val singleYear = Regex("""(?<!\d)(?:19\d{2}|20\d{2})(?!\d)""")
    private val yearRange = Regex("""(?:19\d{2}|20\d{2})\s*[-–—]\s*(?:19\d{2}|20\d{2})""")

    fun refusalReason(filename: String): String? {
        val trimmed = filename.trim()
        if (trimmed.isEmpty()) {
            return null
        }
        if (javCode.matches(trimmed)) {
            return "Release name matches non-catalog adult release code pattern"
        }
        if (audioTag.containsMatchIn(trimmed) && !videoTag.containsMatchIn(trimmed)) {
            return "Release appears to be an audio/music archive rather than a movie"
        }
        if (boxSet.containsMatchIn(trimmed) &&
            (yearRange.containsMatchIn(trimmed) || !singleYear.containsMatchIn(trimmed))
        ) {
            return "Release appears to be a multi-film collection or box set rather than a single movie"
        }
        return null
    }
}
