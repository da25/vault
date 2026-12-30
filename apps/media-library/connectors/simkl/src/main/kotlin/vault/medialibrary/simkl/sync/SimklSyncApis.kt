package vault.medialibrary.simkl.sync

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.http.HttpHeaders
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.service.annotation.GetExchange
import vault.medialibrary.simkl.SimklIdsDto

/** Authenticated Simkl sync endpoints (`simkl-authed` HTTP service group). */
internal interface SimklSyncApi {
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

    @GetExchange("/sync/all-items/movies/{status}")
    fun moviesByStatus(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @PathVariable
        status: String,
        @RequestParam(name = "date_from", required = false)
        dateFrom: String?,
    ): SimklAllMoviesDto?

    @GetExchange("/sync/all-items/movies/{status}?extended=simkl_ids_only")
    fun idsByStatus(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @PathVariable
        status: String,
    ): SimklMovieIdsDto?
}

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class SimklActivitiesDto(
    @param:JsonProperty(value = "all", required = true)
    val all: String?,
    val movies: MoviesActivitiesDto,
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class MoviesActivitiesDto(
        @param:JsonProperty(value = "all", required = true)
        val all: String?,
        @param:JsonProperty(value = "plantowatch", required = true)
        val planned: String?,
        @param:JsonProperty(value = "completed", required = true)
        val completed: String?,
        @param:JsonProperty(value = "dropped", required = true)
        val dropped: String?,
        @param:JsonProperty(value = "removed_from_list", required = true)
        val removed: String?,
    )
}

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class SimklAllMoviesDto(val movies: List<EntryDto>? = null) {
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
internal data class SimklMovieIdsDto(val movies: List<EntryDto>? = null) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class EntryDto(val movie: MovieIdHolder)

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class MovieIdHolder(val ids: SimklIdsDto)
}
