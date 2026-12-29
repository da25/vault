package vault.medialibrary.simkl

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.service.annotation.GetExchange
import org.springframework.web.service.annotation.PostExchange

/** Authenticated Simkl user endpoints (`simkl-authed` HTTP service group). */
interface SimklUsersApi {
    @GetExchange("/users/settings")
    fun settings(@RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String): SimklUserSettingsDto?
}

/** Authenticated Simkl sync endpoints (`simkl-authed` HTTP service group). */
interface SimklSyncApi {
    @GetExchange("/sync/activities")
    fun activities(@RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String): SimklActivitiesDto?

    @GetExchange("/sync/all-items/movies")
    fun allMovies(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestParam(name = "date_from", required = false)
        dateFrom: String? = null,
    ): SimklAllMoviesDto?

    @GetExchange("/sync/all-items/movies?extended=simkl_ids_only")
    fun allMovieIds(@RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String): SimklMovieIdsDto?

    @PostExchange("/sync/add-to-list")
    fun addToList(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        request: SimklAddToListRequest,
    ): String?

    @PostExchange("/sync/history")
    fun addToHistory(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        request: SimklHistoryRequest,
    ): String?

    @PostExchange("/sync/history/remove")
    fun removeFromHistory(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        request: SimklHistoryRequest,
    ): String?

    @PostExchange("/scrobble/checkin")
    fun checkin(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        request: SimklCheckinRequest,
    ): String?
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class SimklWriteIdsDto(
    val simkl: Long? = null,
    val imdb: String? = null,
    val tmdb: Long? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class SimklAddToListRequest(val movies: List<EntryDto>) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    data class EntryDto(
        val to: String,
        val ids: SimklWriteIdsDto,
    )
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class SimklHistoryRequest(val movies: List<EntryDto>) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    data class EntryDto(
        val ids: SimklWriteIdsDto,
        @param:JsonProperty("watched_at")
        val watchedAt: String? = null,
    )
}

@JsonInclude(JsonInclude.Include.NON_NULL)
data class SimklCheckinRequest(val movie: MovieDto) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    data class MovieDto(val ids: SimklWriteIdsDto)
}

/**
 * Unauthenticated, Cloudflare edge-cached Simkl catalog endpoints (`simkl-public` HTTP service group).
 * Kept in a separate interface and HTTP group so `Authorization` is never sent here by construction.
 */
interface SimklCatalogApi {
    @GetExchange("/movies/{id}")
    fun movie(@PathVariable id: Long): SimklMovieDetailDto?

    @GetExchange("/redirect?to=simkl&type=movie")
    fun redirectByTmdb(@RequestParam tmdb: Long): ResponseEntity<Void>

    @GetExchange("/redirect?to=simkl&type=movie")
    fun redirectByImdb(@RequestParam imdb: String): ResponseEntity<Void>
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
        val completed: String? = null,
    )
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class SimklAllMoviesDto(val movies: List<EntryDto>? = null) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class EntryDto(
        val status: String? = null,
        @param:JsonProperty("added_to_watchlist_at")
        val addedToWatchlistAt: String? = null,
        @param:JsonProperty("last_watched_at")
        val lastWatchedAt: String? = null,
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
data class SimklMovieIdsDto(val movies: List<EntryDto>? = null) {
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
