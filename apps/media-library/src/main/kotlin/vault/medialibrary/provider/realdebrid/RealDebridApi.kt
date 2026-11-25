package vault.medialibrary.provider.realdebrid

import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.service.annotation.GetExchange

interface RealDebridApi {
    @GetExchange("/user")
    fun user(@RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String): RealDebridUser?

    @GetExchange("/torrents")
    fun torrents(
        @RequestHeader(HttpHeaders.AUTHORIZATION) authorization: String,
        @RequestParam page: Int,
        @RequestParam limit: Int,
    ): ResponseEntity<List<RealDebridTorrent>>
}
