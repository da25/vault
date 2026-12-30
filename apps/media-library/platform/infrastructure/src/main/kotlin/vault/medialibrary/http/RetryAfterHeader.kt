package vault.medialibrary.http

import java.time.Clock
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** Parses an HTTP Retry-After header value (seconds or RFC 1123 HTTP-date) relative to [clock]. */
fun parseRetryAfterOrNull(value: String, clock: Clock): Duration? {
    val header = value.trim()
    if (header.all { it in '0'..'9' }) {
        return header.toLongOrNull()?.let(Duration::ofSeconds)
    }
    return try {
        Duration
            .between(clock.instant(), ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant())
            .coerceAtLeast(Duration.ZERO)
    } catch (_: DateTimeParseException) {
        null
    }
}

/** HTTP delays use whole seconds. Truncation would allow a request before the deadline. */
fun Duration.toSecondsCeiling(): Long = if (nano == 0) {
    seconds
} else {
    seconds + 1
}
