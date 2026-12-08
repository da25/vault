package vault.medialibrary.playback

import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotEmpty
import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

private const val MIN_TICKET_LIFETIME_SECONDS = 1L
private const val MIN_TICKET_LENGTH = 256
private const val DEFAULT_MAX_TICKET_LENGTH = 4096
private val MIN_TICKET_LIFETIME = Duration.ofSeconds(MIN_TICKET_LIFETIME_SECONDS)
private val DEFAULT_VIDEO_SUFFIXES: Set<String> =
    setOf(".mkv", ".mp4", ".m4v", ".avi", ".mov", ".webm", ".ts", ".m2ts", ".wmv")

@Validated
@ConfigurationProperties("app.playback")
class PlaybackSettings(
    @get:DurationMin(seconds = MIN_TICKET_LIFETIME_SECONDS)
    val ticketLifetime: Duration = Duration.ofMinutes(15),
    @get:Min(MIN_TICKET_LENGTH.toLong())
    val maxTicketLength: Int = DEFAULT_MAX_TICKET_LENGTH,
    @get:NotEmpty
    videoSuffixes: Set<String> = DEFAULT_VIDEO_SUFFIXES,
) {
    val videoSuffixes: Set<String> = videoSuffixes.map { it.lowercase() }.toSet()

    init {
        require(ticketLifetime >= MIN_TICKET_LIFETIME) { "app.playback.ticket-lifetime must be at least 1s" }
        require(maxTicketLength >= MIN_TICKET_LENGTH) { "app.playback.max-ticket-length must be at least 256" }
        require(this.videoSuffixes.isNotEmpty() && this.videoSuffixes.all { it.startsWith(".") && it.length > 1 }) {
            "app.playback.video-suffixes must contain non-empty dot-prefixed extensions"
        }
    }
}
