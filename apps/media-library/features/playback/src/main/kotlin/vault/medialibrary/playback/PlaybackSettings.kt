package vault.medialibrary.playback

import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotEmpty
import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import java.time.Duration

@Validated
@ConfigurationProperties("app.playback")
class PlaybackSettings(
    @get:DurationMin(seconds = 1)
    val ticketLifetime: Duration = Duration.ofMinutes(15),
    @get:Min(256)
    val maxTicketLength: Int = 4096,
    @get:NotBlank
    val playlistFilename: String = "vault.m3u8",
    @get:NotEmpty
    videoSuffixes: Set<String> = DEFAULT_VIDEO_SUFFIXES,
) {
    val videoSuffixes: Set<String> = videoSuffixes.map { it.lowercase() }.toSet()

    init {
        require(ticketLifetime >= Duration.ofSeconds(1)) { "app.playback.ticket-lifetime must be at least 1s" }
        require(maxTicketLength >= 256) { "app.playback.max-ticket-length must be at least 256" }
        require(playlistFilename.isNotBlank() && !playlistFilename.contains('/') && !playlistFilename.contains('\\')) {
            "app.playback.playlist-filename must be a nonblank filename"
        }
        require(this.videoSuffixes.isNotEmpty() && this.videoSuffixes.all { it.startsWith(".") && it.length > 1 }) {
            "app.playback.video-suffixes must contain non-empty dot-prefixed extensions"
        }
    }

    companion object {
        val DEFAULT_VIDEO_SUFFIXES: Set<String> =
            setOf(".mkv", ".mp4", ".m4v", ".avi", ".mov", ".webm", ".ts", ".m2ts", ".wmv")
    }
}
