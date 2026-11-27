package vault.medialibrary.provider.realdebrid

import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.util.MultiValueMap
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.service.annotation.GetExchange
import org.springframework.web.service.annotation.PostExchange
import tools.jackson.databind.JsonNode

interface RealDebridApi {
    @GetExchange("/torrents/info/{id}")
    fun torrentInfo(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @PathVariable
        id: String,
    ): JsonNode?

    @GetExchange("/user")
    fun user(@RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String): RealDebridUser?

    @GetExchange("/torrents")
    fun torrents(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestParam
        page: Int,
        @RequestParam
        limit: Int,
    ): ResponseEntity<List<RealDebridTorrent>>

    @PostExchange(url = "/unrestrict/link", contentType = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    fun unrestrictLink(
        @RequestHeader(HttpHeaders.AUTHORIZATION)
        authorization: String,
        @RequestBody
        form: MultiValueMap<String, String>,
    ): UnrestrictedLink?
}
