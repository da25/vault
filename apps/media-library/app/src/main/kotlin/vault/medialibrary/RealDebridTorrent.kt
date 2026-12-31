package vault.medialibrary.realdebrid.client

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.PositiveOrZero
import java.time.Instant

const val MAX_TORRENT_PAGE_SIZE = 5000

// Preserve provider values. Download links and other private wire fields are not exposed.
class RealDebridTorrent(
    @get:NotBlank
    val id: String,
    @get:NotBlank
    val filename: String,
    @get:NotBlank
    val hash: String,
    @get:PositiveOrZero
    val bytes: Long,
    @get:NotBlank
    val host: String,
    @get:Min(0)
    @get:Max(100)
    val progress: Int,
    @get:NotBlank
    val status: String,
    val added: Instant,
    val ended: Instant? = null,
) {
    val downloaded: Boolean get() = status == "downloaded"
}

class TorrentPage(
    val entries: List<RealDebridTorrent>,
    val totalCount: Long?,
)

class TorrentFile(
    val path: String,
    val bytes: Long,
    val selected: Boolean,
)

class TorrentPlayback(
    val files: List<TorrentFile>,
    val links: List<String>,
)
