package vault.medialibrary.simkl.http

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import org.springframework.http.HttpHeaders
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClientException
import vault.medialibrary.http.parseRetryAfterOrNull
import vault.medialibrary.http.toSecondsCeiling
import vault.medialibrary.simkl.SimklRateLimitException
import vault.medialibrary.simkl.SimklUnauthorizedException
import vault.medialibrary.simkl.SimklUpstreamException
import java.time.Clock
import java.time.Duration
import java.time.ZoneId

@JsonIgnoreProperties(ignoreUnknown = true)
private data class SimklError(val error: String?)

internal fun HttpClientErrorException.simklError(): String? =
    runCatching { getResponseBodyAs(SimklError::class.java)?.error }.getOrNull()

internal inline fun <T> simklRequest(clock: Clock, block: () -> T): T = try {
    block()
} catch (_: HttpClientErrorException.Unauthorized) {
    throw SimklUnauthorizedException()
} catch (ex: HttpClientErrorException.TooManyRequests) {
    val wait = ex.responseHeaders
        ?.getFirst(HttpHeaders.RETRY_AFTER)
        ?.let { parseRetryAfterOrNull(it, clock) }
        ?.toSecondsCeiling()
    val retry = wait ?: when (ex.simklError()) {
        "rate_limit" -> 1L

        "user_limit_exceeded", "app_limit_exceeded" -> {
            val now = clock.instant().atZone(ZoneId.of("America/New_York"))
            val reset = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
            Duration.between(now, reset).toSecondsCeiling()
        }

        else -> 60L
    }
    throw SimklRateLimitException("Simkl rate limit reached", retry.coerceIn(1, Duration.ofHours(25).seconds))
} catch (ex: HttpClientErrorException) {
    throw ex
} catch (_: RestClientException) {
    throw SimklUpstreamException("Simkl request failed or returned invalid data", retryable = true)
}
