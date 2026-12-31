package vault.medialibrary.simkl

import com.fasterxml.jackson.annotation.JsonIgnoreProperties

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class SimklIdsDto(
    val simkl: Long,
    val slug: String? = null,
    val imdb: String? = null,
    val tmdb: String? = null,
)

internal fun parseTmdbIdOrNull(raw: String?): Long? = raw?.trim()?.toLongOrNull()?.takeIf { it > 0L }
