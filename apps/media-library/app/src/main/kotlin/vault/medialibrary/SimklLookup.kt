package vault.medialibrary

import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Service
import org.springframework.web.client.HttpClientErrorException
import java.time.Clock

@Service
class SimklLookup internal constructor(
    private val api: SimklRedirectApi,
    private val clock: Clock,
) {
    fun byTmdb(id: Long) = lookup { api.redirectByTmdb(id) }
    fun byImdb(id: String) = lookup { api.redirectByImdb(id) }

    private fun lookup(request: () -> ResponseEntity<Void>): Long? = try {
        val response = simklRequest(clock, request)
        response.headers.location?.path?.substringAfter("/movies/", "")?.substringBefore('/')?.toLongOrNull()?.takeIf {
            it >
                0
        }
    } catch (_: HttpClientErrorException.NotFound) {
        null
    }
}
