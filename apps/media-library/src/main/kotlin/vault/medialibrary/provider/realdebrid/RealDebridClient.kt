package vault.medialibrary.provider.realdebrid

import jakarta.validation.Validator
import org.springframework.http.HttpHeaders
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClient
import org.springframework.web.client.body

@Component
class RealDebridClient(
    settings: RealDebridSettings,
    builder: RestClient.Builder,
    private val validator: Validator,
    private val api: RealDebridApi,
) {
    private val oauth = builder.clone().baseUrl(settings.oauthUrl.toString()).build()
    private val clientId = settings.clientId

    fun start(): DeviceCode {
        val device = checked(
            oauth.get().uri {
                it.path("device/code")
                    .queryParam("client_id", clientId).queryParam("new_credentials", "yes").build()
            }
                .retrieve().body<DeviceCode>(),
        )
        if (device.verificationUrl.scheme != "https" ||
            device.verificationUrl.host !in setOf("real-debrid.com", "www.real-debrid.com")
        ) {
            throw ProviderFailure("Invalid Real-Debrid verification URL")
        }
        return device
    }

    fun credentials(code: String): DeviceCredentials? = oauth.get().uri {
        it.path("device/credentials")
            .queryParam("client_id", clientId).queryParam("code", code).build()
    }
        .exchange { _, response ->
            // Real-Debrid returns 403 while device approval is pending.
            if (response.statusCode.value() == 403) {
                null
            } else if (response.statusCode.isError) {
                throw ProviderFailure("Real-Debrid authorization failed; start again")
            } else {
                checked(response.bodyTo(DeviceCredentials::class.java))
            }
        }

    fun authorize(credentials: DeviceCredentials, deviceCode: String): Tokens = exchangeToken(credentials, deviceCode)

    // Real-Debrid refresh uses its device grant with the refresh token in `code`.
    fun refresh(credentials: DeviceCredentials, refreshToken: String): Tokens = exchangeToken(credentials, refreshToken)

    private fun exchangeToken(credentials: DeviceCredentials, code: String): Tokens {
        val form = LinkedMultiValueMap<String, String>().apply {
            add("client_id", credentials.clientId)
            add("client_secret", credentials.clientSecret)
            add("code", code)
            add("grant_type", "http://oauth.net/grant_type/device/1.0")
        }
        val tokens = try {
            checked(oauth.post().uri("token").body(form).retrieve().body(Tokens::class.java))
        } catch (error: HttpClientErrorException) {
            if (error.statusCode.value() in setOf(400, 401, 403)) throw ProviderAuthorizationRejected()
            throw error
        }
        return tokens.also {
            if (!it.tokenType.equals("Bearer", ignoreCase = true)) {
                throw ProviderFailure("Unsupported Real-Debrid token type")
            }
        }
    }

    fun user(accessToken: String): RealDebridUser = checked(api.user("Bearer $accessToken"))

    fun torrents(accessToken: String, page: Int, limit: Int): TorrentPage {
        val response = try {
            api.torrents("Bearer $accessToken", page, limit)
        } catch (_: HttpClientErrorException.Unauthorized) {
            throw ProviderAuthorizationRejected()
        }
        val entries = response.body ?: throw ProviderFailure("Missing Real-Debrid torrent response")
        if (entries.size > limit) throw ProviderFailure("Real-Debrid exceeded the requested page size")
        entries.forEach(::checked)
        return TorrentPage(entries, totalCount(response.headers))
    }

    // Missing means unknown; a present but invalid count is a provider fault.
    private fun totalCount(headers: HttpHeaders): Long? {
        val raw = headers.getFirst("X-Total-Count") ?: return null
        val count = raw.toLongOrNull()
        if (count == null || count < 0) throw ProviderFailure("Invalid Real-Debrid total count")
        return count
    }

    private fun <T : Any> checked(value: T?): T {
        if (value == null || validator.validate(value).isNotEmpty()) {
            throw ProviderFailure("Invalid Real-Debrid response")
        }
        return value
    }
}
