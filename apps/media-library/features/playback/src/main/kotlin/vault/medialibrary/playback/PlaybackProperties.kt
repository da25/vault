package vault.medialibrary.playback

import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotEmpty
import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

@Validated
@ConfigurationProperties("app.playback")
class PlaybackProperties(
    @get:DurationMin(seconds = 1)
    val ticketLifetime: Duration,
    @get:Min(256)
    val maxTicketLength: Int,
    @get:NotEmpty
    val videoSuffixes: Set<String>,
) {
    init {
        require(videoSuffixes.all { it.startsWith(".") && it.length > 1 && it.none(Char::isWhitespace) }) {
            "app.playback.video-suffixes must contain dot-prefixed extensions"
        }
    }
}
