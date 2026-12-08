package vault.medialibrary

import org.springframework.http.HttpStatus
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

private val ALLOWED_HTTP_SCHEMES = setOf("http", "https")

/** Base type for domain errors with explicit HTTP problem semantics. */
abstract class DomainException(
    val status: HttpStatus,
    message: String,
    val problemType: URI? = null,
    val retryAfterSeconds: Long? = null,
) : RuntimeException(message)

/** Executes [block] while holding a lease, suppressing any cleanup error if [block] fails. */
inline fun <T> withLeaseCleanup(release: () -> Unit, block: () -> T): T = try {
    block()
} catch (error: Exception) {
    try {
        release()
    } catch (cleanup: Exception) {
        error.addSuppressed(cleanup)
    }
    throw error
}

/** Validates that [uri] is an absolute HTTP(S) base URL without embedded credentials, query, or fragment. */
fun requireHttpBaseUri(uri: URI, propertyName: String) {
    require(uri.isAbsolute && uri.scheme in ALLOWED_HTTP_SCHEMES && uri.host != null) {
        "$propertyName must be an absolute HTTP(S) URL"
    }
    require(uri.rawQuery == null && uri.rawFragment == null && uri.userInfo == null) {
        "$propertyName must not contain credentials, query parameters or fragments"
    }
}

/** Validates that [path] is a safe same-origin relative path starting with '/' (no protocol-relative '//'). */
fun requireRelativeAppPath(path: String, propertyName: String) {
    require(path.startsWith("/") && !path.startsWith("//") && !path.contains('\r') && !path.contains('\n')) {
        "$propertyName must be a safe relative path starting with '/'"
    }
}

/** Parses an HTTP Retry-After header value (seconds or RFC 1123 HTTP-date) relative to [clock]. */
fun parseRetryAfter(value: String, clock: Clock): Duration? {
    value
        .toLongOrNull()
        ?.takeIf { it >= 0 }
        ?.let { return Duration.ofSeconds(it) }
    return try {
        Duration
            .between(clock.instant(), ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant())
            .coerceAtLeast(Duration.ZERO)
    } catch (_: DateTimeParseException) {
        null
    }
}
