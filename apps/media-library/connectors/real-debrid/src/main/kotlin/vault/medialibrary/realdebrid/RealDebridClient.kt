package vault.medialibrary.realdebrid

import jakarta.validation.Validator
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClient
import org.springframework.web.client.body
import tools.jackson.databind.JsonNode
import vault.medialibrary.DebridInventoryEntry
import vault.medialibrary.DebridInventoryPage
import vault.medialibrary.PlayableFile
import vault.medialibrary.PlayableSource
import java.net.URI

private const val HTTPS_SCHEME = "https"
private const val PARAM_CLIENT_ID = "client_id"
private const val DEVICE_GRANT_TYPE = "http://oauth.net/grant_type/device/1.0"
private const val BEARER_TOKEN_TYPE = "Bearer"
private const val TOTAL_COUNT_HEADER = "X-Total-Count"
private const val HTTP_UNAVAILABLE_FOR_LEGAL_REASONS = 451
private const val HTTP_BANDWIDTH_LIMIT_EXCEEDED = 509
private val ALLOWED_VERIFICATION_HOSTS = setOf("real-debrid.com", "www.real-debrid.com")
private val AUTH_REJECTED_STATUSES = setOf(400, 401, 403)

@Component
class RealDebridClient(
    settings: RealDebridSettings,
    builder: RestClient.Builder,
    private val validator: Validator,
    private val api: RealDebridApi,
    pacing: RealDebridRequestPacing,
) {
    private val oauth =
        builder
            .clone()
            .baseUrl(settings.oauthUrl.toString())
            .requestInterceptor(pacing)
            .build()
    private val clientId = settings.clientId

    fun start(): DeviceCode {
        val device =
            checked(
                oauth
                    .get()
                    .uri {
                        it
                            .path("device/code")
                            .queryParam(PARAM_CLIENT_ID, clientId)
                            .queryParam("new_credentials", "yes")
                            .build()
                    }.retrieve()
                    .body<DeviceCode>(),
            )
        if (device.verificationUrl.scheme != HTTPS_SCHEME ||
            device.verificationUrl.host !in ALLOWED_VERIFICATION_HOSTS
        ) {
            throw RealDebridFailure("Invalid Real-Debrid verification URL")
        }
        return device
    }

    fun credentials(code: String): DeviceCredentials? = oauth
        .get()
        .uri {
            it
                .path("device/credentials")
                .queryParam(PARAM_CLIENT_ID, clientId)
                .queryParam("code", code)
                .build()
        }.exchange { _, response ->
            // Real-Debrid returns 403 while device approval is pending.
            if (response.statusCode.value() == HttpStatus.FORBIDDEN.value()) {
                null
            } else if (response.statusCode.isError) {
                throw RealDebridFailure("Real-Debrid authorization failed; start again")
            } else {
                checked(response.bodyTo(DeviceCredentials::class.java))
            }
        }

    fun authorize(credentials: DeviceCredentials, deviceCode: String): RealDebridTokens =
        exchangeToken(credentials, deviceCode)

    // Real-Debrid refresh uses its device grant with the refresh token in `code`.
    fun refresh(credentials: DeviceCredentials, refreshToken: String): RealDebridTokens =
        exchangeToken(credentials, refreshToken)

    private fun exchangeToken(credentials: DeviceCredentials, code: String): RealDebridTokens {
        val form =
            LinkedMultiValueMap<String, String>().apply {
                add(PARAM_CLIENT_ID, credentials.clientId)
                add("client_secret", credentials.clientSecret)
                add("code", code)
                add("grant_type", DEVICE_GRANT_TYPE)
            }
        return checked(
            oauth
                .post()
                .uri("token")
                .contentType(APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .onStatus({ it.value() in AUTH_REJECTED_STATUSES }) { _, _ ->
                    throw RealDebridAuthorizationRejected()
                }.body<RealDebridTokens>(),
        ).also {
            if (!it.tokenType.equals(BEARER_TOKEN_TYPE, ignoreCase = true)) {
                throw RealDebridFailure("Unsupported Real-Debrid token type")
            }
        }
    }

    fun user(accessToken: String): RealDebridUser = checked(api.user("$BEARER_TOKEN_TYPE $accessToken"))

    fun torrentInfo(accessToken: String, id: String): JsonNode {
        val detail = authorizedResponse { api.torrentInfo("$BEARER_TOKEN_TYPE $accessToken", id) }
        if (!detail.isObject || !detail.path("id").isString || detail.path("id").asString() != id ||
            !detail.path("filename").isString || !detail.path("files").isArray ||
            detail.path("files").any {
                !it.isObject || !it.path("path").isString || !it.path("bytes").isIntegralNumber ||
                    it.path("bytes").asLong() < 0
            }
        ) {
            throw RealDebridFailure("Invalid Real-Debrid source details")
        }
        val original = detail.path("original_filename")
        if (!original.isMissingNode && !original.isNull && !original.isString) {
            throw RealDebridFailure("Invalid Real-Debrid original filename")
        }
        return detail
    }

    fun torrentPlayback(accessToken: String, id: String): PlayableSource {
        val detail = torrentInfo(accessToken, id)
        val linksNode = detail.path("links")
        if (!linksNode.isArray || linksNode.any { !it.isString || it.asString().isBlank() }) {
            throw RealDebridFailure("Invalid Real-Debrid torrent links")
        }
        val files =
            buildList {
                for (node in detail.path("files")) {
                    val fileId = node.path("id")
                    val selected = node.path("selected")
                    if (!fileId.isIntegralNumber || fileId.asInt() <= 0 ||
                        !selected.isIntegralNumber || selected.asInt() !in 0..1
                    ) {
                        throw RealDebridFailure("Invalid Real-Debrid file metadata")
                    }
                    add(
                        PlayableFile(
                            id = fileId.asInt(),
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
        return PlayableSource(files = files, links = links)
    }

    fun unrestrictLink(accessToken: String, link: String): UnrestrictedLink {
        val form = LinkedMultiValueMap<String, String>().apply { add("link", link) }
        val unrestricted = checked(authorizedResponse { api.unrestrictLink("$BEARER_TOKEN_TYPE $accessToken", form) })
        val parsed =
            try {
                URI.create(unrestricted.download)
            } catch (_: IllegalArgumentException) {
                throw RealDebridFailure("Invalid Real-Debrid download URL")
            }
        if (parsed.scheme != HTTPS_SCHEME || parsed.host.isNullOrBlank() || parsed.userInfo != null) {
            throw RealDebridFailure("Invalid Real-Debrid download URL")
        }
        return unrestricted
    }

    private fun <T : Any> authorizedResponse(operation: () -> T?): T = try {
        operation() ?: throw RealDebridFailure("Missing Real-Debrid response")
    } catch (_: HttpClientErrorException.Unauthorized) {
        throw RealDebridAuthorizationRejected()
    } catch (ex: HttpClientErrorException) {
        when (ex.statusCode.value()) {
            HTTP_UNAVAILABLE_FOR_LEGAL_REASONS -> throw RealDebridFailure(
                "Real-Debrid refused this request (451); the release may be blocked or the account temporarily paused",
            )

            HTTP_BANDWIDTH_LIMIT_EXCEEDED -> throw RealDebridFailure(
                "Real-Debrid account slots or bandwidth limit exceeded",
            )

            else -> throw ex
        }
    }

    fun torrents(accessToken: String, page: Int, limit: Int): DebridInventoryPage {
        val response = authorizedResponse { api.torrents("$BEARER_TOKEN_TYPE $accessToken", page, limit) }
        val entries =
            if (response.statusCode == HttpStatus.NO_CONTENT) {
                emptyList()
            } else {
                response.body ?: throw RealDebridFailure("Missing Real-Debrid torrent response")
            }
        if (entries.size > limit) {
            throw RealDebridFailure("Real-Debrid exceeded the requested page size")
        }
        entries.forEach(::checked)
        if (entries
                .map { it.id }
                .toSet()
                .size != entries.size
        ) {
            throw RealDebridFailure("Real-Debrid repeated an entry within a page")
        }
        return DebridInventoryPage(
            entries =
            entries.map {
                DebridInventoryEntry(
                    sourceId = it.id,
                    name = it.filename,
                    hash = it.hash,
                    sizeBytes = it.bytes,
                    status = it.status,
                    addedAt = it.added,
                    completedAt = it.ended,
                )
            },
            totalCount = totalCount(response.headers),
        )
    }

    // Missing means unknown; a present but invalid count is a provider fault.
    private fun totalCount(headers: HttpHeaders): Long? {
        val raw = headers.getFirst(TOTAL_COUNT_HEADER) ?: return null
        val count = raw.toLongOrNull()
        if (count == null || count < 0) {
            throw RealDebridFailure("Invalid Real-Debrid total count")
        }
        return count
    }

    private fun <T : Any> checked(value: T?): T {
        if (value == null || validator.validate(value).isNotEmpty()) {
            throw RealDebridFailure("Invalid Real-Debrid response")
        }
        return value
    }
}
