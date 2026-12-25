package vault.medialibrary.simkl

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.http.HttpHeaders
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.service.annotation.GetExchange

/** Authenticated Simkl user endpoints (`simkl-authed` HTTP service group). */
interface SimklUsersApi {
    @GetExchange("/users/settings")
    fun settings(@RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String): SimklUserSettingsDto?
}

/** Authenticated Simkl sync endpoints (`simkl-authed` HTTP service group). */
interface SimklSyncApi {
    @GetExchange("/sync/activities")
    fun activities(@RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String): SimklActivitiesDto?

    @GetExchange("/sync/all-items/movies/plantowatch")
    fun planToWatchMovies(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestParam(name = "date_from", required = false)
        dateFrom: String? = null,
    ): SimklPlanToWatchDto?

    @GetExchange("/sync/all-items/movies/plantowatch?extended=simkl_ids_only")
    fun planToWatchMovieIds(@RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String): SimklPlanToWatchIdsDto?
}

/**
 * Unauthenticated, Cloudflare edge-cached Simkl catalog endpoints (`simkl-public` HTTP service group).
 * Kept in a separate interface and HTTP group so `Authorization` is never sent here by construction.
 */
interface SimklCatalogApi {
    @GetExchange("/movies/{id}")
    fun movie(@PathVariable id: Long): SimklMovieDetailDto?
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class SimklUserSettingsDto(
    val account: AccountDto,
    val user: UserDto,
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class AccountDto(val id: String)

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class UserDto(val name: String? = null)
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class SimklActivitiesDto(
    val all: String? = null,
    val movies: MoviesActivitiesDto,
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class MoviesActivitiesDto(
        val all: String? = null,
        @param:JsonProperty("plantowatch")
        val planToWatch: String? = null,
    )
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class SimklPlanToWatchDto(val movies: List<EntryDto>? = null) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class EntryDto(
        @param:JsonProperty("added_to_watchlist_at")
        val addedToWatchlistAt: String? = null,
        val movie: MovieDto,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class MovieDto(
        val title: String,
        val year: Int? = null,
        val poster: String? = null,
        val ids: SimklIdsDto,
    )
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class SimklPlanToWatchIdsDto(val movies: List<EntryDto>? = null) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class EntryDto(val movie: MovieIdHolder)

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class MovieIdHolder(val ids: SimklIdOnlyDto)

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class SimklIdOnlyDto(val simkl: Long)
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class SimklIdsDto(
    val simkl: Long,
    val slug: String? = null,
    val imdb: String? = null,
    val tmdb: String? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class SimklMovieDetailDto(
    val ids: SimklIdsDto,
    val fanart: String? = null,
    val logo: String? = null,
    val poster: String? = null,
    val runtime: Int? = null,
    val ratings: RatingsDto? = null,
    val trailers: List<TrailerDto>? = null,
    val genres: List<String>? = null,
    val director: String? = null,
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class RatingsDto(
        val imdb: ScoreDto? = null,
        val simkl: ScoreDto? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class ScoreDto(val rating: Double? = null)

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class TrailerDto(
        val youtube: String? = null,
        val type: String? = null,
    )
}
