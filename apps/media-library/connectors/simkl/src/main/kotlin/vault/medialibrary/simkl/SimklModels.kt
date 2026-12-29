package vault.medialibrary.simkl

import org.springframework.http.HttpStatus
import vault.medialibrary.DomainException
import java.time.LocalDate
import java.time.OffsetDateTime

/** Secret-bearing types intentionally use plain classes so tokens never leak via generated `toString()`. */
class SimklCredentials(
    val accessToken: String,
    val simklAccountId: String,
)

class SimklTokenResponse(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSeconds: Long,
    val scope: String,
)

class SimklDeviceCodeResponse(
    val deviceCode: String,
    val userCode: String,
    val verificationUriComplete: String,
    val expiresInSeconds: Long,
    val intervalSeconds: Int,
)

data class SimklUserProfile(
    val accountId: String,
    val displayName: String?,
)

data class SimklActivities(
    val all: String?,
    val moviesAll: String?,
)

enum class SimklMovieStatus {
    PLAN_TO_WATCH,
    WATCHED,
    DROPPED,
}

data class SimklMovieListItem(
    val simklId: Long,
    val status: SimklMovieStatus,
    val slug: String?,
    val imdbId: String?,
    val title: String,
    val year: Int?,
    val posterPath: String?,
    val addedAt: OffsetDateTime?,
    val watchedAt: OffsetDateTime? = null,
    val tmdbId: Long? = null,
)

data class SimklRecommendedMovie(
    val simklId: Long,
    val slug: String? = null,
    val title: String,
    val year: Int? = null,
    val fanartPath: String? = null,
    val logoPath: String? = null,
)

data class SimklMovieDetail(
    val simklId: Long,
    val title: String? = null,
    val year: Int? = null,
    val slug: String? = null,
    val imdbId: String? = null,
    val fanartPath: String? = null,
    val logoPath: String? = null,
    val posterPath: String? = null,
    val releasedDate: LocalDate? = null,
    val youtubeTrailerKey: String? = null,
    val runtimeMinutes: Int? = null,
    val genres: List<String> = emptyList(),
    val director: String? = null,
    val overview: String? = null,
    val originalLanguage: String? = null,
    val country: String? = null,
    val certification: String? = null,
    val tmdbId: Long? = null,
    val recommendations: List<SimklRecommendedMovie> = emptyList(),
    val similar: List<SimklRecommendedMovie> = emptyList(),
)

sealed interface SimklDevicePollResult {
    class Approved(val tokens: SimklTokenResponse) : SimklDevicePollResult

    data object Pending : SimklDevicePollResult

    data object SlowDown : SimklDevicePollResult

    data object Expired : SimklDevicePollResult

    data object Denied : SimklDevicePollResult
}

data class SimklMovieIds(
    val simklId: Long? = null,
    val imdbId: String? = null,
    val tmdbId: Long? = null,
) {
    fun hasAny(): Boolean =
        (simklId != null && simklId > 0L) || !imdbId.isNullOrBlank() || (tmdbId != null && tmdbId > 0L)
}

class SimklUnauthorizedException : RuntimeException("Simkl access token rejected (401)")

class SimklInsufficientScopeException :
    DomainException(
        HttpStatus.FORBIDDEN,
        "Reconnect Simkl in Accounts to enable Watchlist and Watched updates.",
    )

class SimklOAuthRejectedException(message: String) : DomainException(HttpStatus.UNAUTHORIZED, message)

class SimklRateLimitException(
    message: String,
    retryAfterSeconds: Long? = null,
) : DomainException(HttpStatus.TOO_MANY_REQUESTS, message, retryAfterSeconds = retryAfterSeconds)

class SimklUpstreamException(
    message: String,
    cause: Throwable? = null,
) : DomainException(HttpStatus.BAD_GATEWAY, message) {
    init {
        if (cause != null) {
            initCause(cause)
        }
    }
}
