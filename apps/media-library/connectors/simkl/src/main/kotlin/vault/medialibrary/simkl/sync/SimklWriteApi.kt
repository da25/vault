package vault.medialibrary.simkl.sync

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.http.HttpHeaders
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.service.annotation.PostExchange
import tools.jackson.databind.JsonNode

internal interface SimklWriteApi {
    @PostExchange("/sync/add-to-list")
    fun addToList(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        request: SimklAddToListRequest,
    ): JsonNode?

    @PostExchange("/sync/history")
    fun addToHistory(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        request: SimklHistoryRequest,
    ): JsonNode?

    @PostExchange("/sync/history/remove")
    fun removeFromHistory(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        request: SimklHistoryRequest,
    ): JsonNode?

    @PostExchange("/scrobble/checkin")
    fun checkin(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        request: SimklCheckinRequest,
    ): String?
}

@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class SimklWriteIdsDto(
    val simkl: Long? = null,
    val imdb: String? = null,
    val tmdb: Long? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class SimklAddToListRequest(val movies: List<EntryDto>) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    data class EntryDto(
        val to: String,
        val ids: SimklWriteIdsDto,
    )
}

@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class SimklHistoryRequest(val movies: List<EntryDto>) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    data class EntryDto(
        val ids: SimklWriteIdsDto,
        @param:JsonProperty("watched_at")
        val watchedAt: String? = null,
    )
}

@JsonInclude(JsonInclude.Include.NON_NULL)
internal data class SimklCheckinRequest(val movie: MovieDto) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    data class MovieDto(val ids: SimklWriteIdsDto)
}
