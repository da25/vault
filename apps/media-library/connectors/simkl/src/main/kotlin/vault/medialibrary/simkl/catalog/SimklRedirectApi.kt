package vault.medialibrary.simkl.catalog

import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.service.annotation.GetExchange

internal interface SimklRedirectApi {
    @GetExchange("/redirect?to=simkl&type=movie")
    fun redirectByTmdb(@RequestParam tmdb: Long): ResponseEntity<Void>

    @GetExchange("/redirect?to=simkl&type=movie")
    fun redirectByImdb(@RequestParam imdb: String): ResponseEntity<Void>
}
