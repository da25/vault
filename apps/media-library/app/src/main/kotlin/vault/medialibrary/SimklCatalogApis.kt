package vault.medialibrary.simkl.catalog

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.service.annotation.GetExchange
import vault.medialibrary.simkl.SimklIdsDto

/**
 * Unauthenticated, Cloudflare edge-cached Simkl catalog endpoints (`simkl-public` HTTP service group).
 * Kept in a separate interface and HTTP group so `Authorization` is never sent here by construction.
 */
internal interface SimklCatalogApi {
    @GetExchange("/movies/{id}")
    fun movie(@PathVariable id: Long): SimklMovieDetailDto?
}

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class SimklMovieDetailDto(
    val ids: SimklIdsDto,
    val title: String? = null,
    val year: Int? = null,
    val fanart: String? = null,
    val logo: String? = null,
    val poster: String? = null,
    val released: String? = null,
    val runtime: Int? = null,
    val overview: String? = null,
    @param:JsonProperty("original_language")
    val originalLanguage: String? = null,
    val country: String? = null,
    val certification: String? = null,
    val trailers: List<TrailerDto>? = null,
    val genres: List<String>? = null,
    val director: String? = null,
    @param:JsonProperty("users_recommendations")
    val usersRecommendations: List<RecommendationDto>? = null,
    val similar: List<RecommendationDto>? = null,
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class TrailerDto(
        val youtube: String? = null,
        val type: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class RecommendationDto(
        val title: String? = null,
        val year: Int? = null,
        val fanart: String? = null,
        val logo: String? = null,
        val ids: SimklIdsDto? = null,
    )
}
