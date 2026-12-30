package vault.medialibrary.realdebrid.client

import jakarta.validation.Validator
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClientResponseException
import tools.jackson.databind.JsonNode
import java.net.URI

private const val HTTPS_SCHEME = "https"
private const val BEARER_TOKEN_TYPE = "Bearer"
private const val TOTAL_COUNT_HEADER = "X-Total-Count"
private const val HTTP_UNAVAILABLE_FOR_LEGAL_REASONS = 451
private const val HTTP_BANDWIDTH_LIMIT_EXCEEDED = 509

@Component
class RealDebridClient(
    private val validator: Validator,
    private val api: RealDebridApi,
) {
    fun user(accessToken: String): RealDebridUser = validator.checked(api.user("$BEARER_TOKEN_TYPE $accessToken"))

    fun torrentInfo(accessToken: String, id: String): JsonNode {
        val detail = authorizedResponse { api.torrentInfo("$BEARER_TOKEN_TYPE $accessToken", id) }
        if (!detail.isObject || !detail.path("id").isString || detail.path("id").asString() != id ||
            !detail.path("filename").isString || !detail.path("files").isArray ||
            detail.path("files").any {
                !it.isObject || !it.path("path").isString || !it.path("bytes").isIntegralNumber ||
                    it.path("bytes").asLong() < 0
            }
        ) {
            throw RealDebridException("Invalid Real-Debrid source details")
        }
        val original = detail.path("original_filename")
        if (!original.isMissingNode && !original.isNull && !original.isString) {
            throw RealDebridException("Invalid Real-Debrid original filename")
        }
        return detail
    }

    fun torrentPlayback(accessToken: String, id: String): TorrentPlayback {
        val detail = torrentInfo(accessToken, id)
        val linksNode = detail.path("links")
        if (!linksNode.isArray || linksNode.any { !it.isString || it.asString().isBlank() }) {
            throw RealDebridException("Invalid Real-Debrid torrent links")
        }
        val files =
            buildList {
                for (node in detail.path("files")) {
                    val fileId = node.path("id")
                    val selected = node.path("selected")
                    if (!fileId.isIntegralNumber || fileId.asInt() <= 0 ||
                        !selected.isIntegralNumber || selected.asInt() !in 0..1
                    ) {
                        throw RealDebridException("Invalid Real-Debrid file metadata")
                    }
                    add(
                        TorrentFile(
                            path = node.path("path").asString(),
                            bytes = node.path("bytes").asLong(),
                            selected = selected.asInt() == 1,
                        ),
                    )
                }
            }
        val links = buildList {
            for (node in linksNode) {
                add(node.asString())
            }
        }
        return TorrentPlayback(files = files, links = links)
    }

    fun unrestrictLink(accessToken: String, link: String): UnrestrictedLink {
        val form = LinkedMultiValueMap<String, String>().apply { add("link", link) }
        val unrestricted = validator.checked(
            authorizedResponse { api.unrestrictLink("$BEARER_TOKEN_TYPE $accessToken", form) },
        )
        val parsed =
            try {
                URI.create(unrestricted.download)
            } catch (_: IllegalArgumentException) {
                throw RealDebridException("Invalid Real-Debrid download URL")
            }
        if (parsed.scheme != HTTPS_SCHEME || parsed.host.isNullOrBlank() || parsed.userInfo != null) {
            throw RealDebridException("Invalid Real-Debrid download URL")
        }
        return unrestricted
    }

    private fun <T : Any> authorizedResponse(operation: () -> T?): T = try {
        operation() ?: throw RealDebridException("Missing Real-Debrid response", retryable = true)
    } catch (_: HttpClientErrorException.Unauthorized) {
        throw RealDebridAuthorizationException()
    } catch (ex: RestClientResponseException) {
        when (ex.statusCode.value()) {
            HTTP_UNAVAILABLE_FOR_LEGAL_REASONS -> throw RealDebridException(
                "Real-Debrid refused this request (451); the release may be blocked or the account temporarily paused",
            )

            HTTP_BANDWIDTH_LIMIT_EXCEEDED -> throw RealDebridException(
                "Real-Debrid account slots or bandwidth limit exceeded",
            )

            else -> throw ex
        }
    }

    fun torrents(accessToken: String, page: Int, limit: Int): TorrentPage {
        val response = authorizedResponse { api.torrents("$BEARER_TOKEN_TYPE $accessToken", page, limit) }
        val entries =
            if (response.statusCode == HttpStatus.NO_CONTENT) {
                emptyList()
            } else {
                response.body ?: throw RealDebridException("Missing Real-Debrid torrent response", retryable = true)
            }
        if (entries.size > limit) {
            throw RealDebridException("Real-Debrid exceeded the requested page size")
        }
        val ids = mutableSetOf<String>()
        for (entry in entries) {
            validator.checked(entry)
            if (!ids.add(entry.id)) {
                throw RealDebridException("Real-Debrid repeated an entry within a page", retryable = true)
            }
        }
        return TorrentPage(entries, totalCount(response.headers))
    }

    // Missing means unknown; a present but invalid count is a provider fault.
    private fun totalCount(headers: HttpHeaders): Long? {
        val raw = headers.getFirst(TOTAL_COUNT_HEADER) ?: return null
        val count = raw.toLongOrNull()
        if (count == null || count < 0) {
            throw RealDebridException("Invalid Real-Debrid total count")
        }
        return count
    }
}
