package vault.medialibrary.tmdb

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.body
import org.springframework.web.util.UriComponentsBuilder
import tools.jackson.databind.JsonNode

private val logger = LoggerFactory.getLogger(FanartClient::class.java)
private const val API_KEY_PARAM = "api_key"
private const val PREFERRED_LANGUAGE = "en"
private const val ALLOWED_ASSET_HTTPS_PREFIX = "https://assets.fanart.tv/fanart/"
private const val ALLOWED_ASSET_HTTP_PREFIX = "http://assets.fanart.tv/fanart/"

@Component
class FanartClient(
    builder: RestClient.Builder,
    private val settings: FanartSettings,
) {
    private val http =
        builder
            .clone()
            .baseUrl(settings.baseUrl.toString())
            .build()

    fun movieThumb(tmdbId: Long): String? {
        val uri =
            UriComponentsBuilder
                .fromUri(settings.baseUrl)
                .path("movies/{tmdbId}")
                .queryParam(API_KEY_PARAM, "{apiKey}")
                .encode()
                .buildAndExpand(mapOf("tmdbId" to tmdbId, "apiKey" to settings.apiKey))
                .toUri()
        val response =
            try {
                http
                    .get()
                    .uri(uri)
                    .retrieve()
                    .body<JsonNode>()
            } catch (_: HttpClientErrorException.NotFound) {
                return null
            } catch (ex: RestClientException) {
                logger
                    .atWarn()
                    .addKeyValue("tmdbId", tmdbId)
                    .addKeyValue("failureType", ex::class.simpleName)
                    .log("Fanart.tv artwork unavailable; falling back to TMDB")
                return null
            }
        if (response == null || !response.isObject) {
            return null
        }
        val thumbs = response.path("moviethumb")
        if (!thumbs.isArray) {
            return null
        }
        val chosen =
            thumbs
                .mapNotNull { item -> parseThumb(item) }
                .maxWithOrNull(compareBy<FanartThumb>({ it.lang == PREFERRED_LANGUAGE }, { it.likes }, { it.url }))
                ?: return null
        return chosen.url.replaceFirst("http://", "https://")
    }

    private fun parseThumb(node: JsonNode): FanartThumb? {
        if (!node.isObject) {
            return null
        }
        val urlNode = node.path("url")
        if (!urlNode.isString) {
            return null
        }
        val url = urlNode.asString()
        val allowed =
            url.startsWith(ALLOWED_ASSET_HTTPS_PREFIX) ||
                url.startsWith(ALLOWED_ASSET_HTTP_PREFIX)
        if (!allowed) {
            return null
        }
        val langNode = node.path("lang")
        val lang =
            if (langNode.isString) {
                langNode.asString()
            } else {
                null
            }
        val likesNode = node.path("likes")
        val likes =
            when {
                likesNode.isIntegralNumber -> likesNode.asInt()
                likesNode.isString -> likesNode.asString().toIntOrNull() ?: 0
                else -> 0
            }
        return FanartThumb(url = url, lang = lang, likes = likes)
    }

    private data class FanartThumb(
        val url: String,
        val lang: String?,
        val likes: Int,
    )
}
