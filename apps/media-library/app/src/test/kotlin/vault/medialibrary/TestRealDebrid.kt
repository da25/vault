package vault.medialibrary

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder
import com.github.tomakehurst.wiremock.client.WireMock.any
import com.github.tomakehurst.wiremock.client.WireMock.anyUrl
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2
import com.github.tomakehurst.wiremock.http.ResponseDefinition
import com.github.tomakehurst.wiremock.stubbing.ServeEvent
import com.github.tomakehurst.wiremock.verification.LoggedRequest
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal class TestRealDebrid : AutoCloseable {
    class Device(
        val number: Int,
        @Volatile var accountId: Long? = null,
    )

    val devices = ConcurrentHashMap<String, Device>()
    val issuedTokens = ConcurrentHashMap<String, Long>()
    val credentialsCalls = AtomicInteger()
    val tokenCalls = AtomicInteger()
    val redirectCalls = AtomicInteger()
    val refreshCalls = AtomicInteger()
    val torrentCalls = AtomicInteger()
    val refreshTokens = ConcurrentHashMap<String, Device>()

    @Volatile var totalCountHeader: String? = "3"
    val rejectedAccessTokens: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile var refreshStatus = 200

    @Volatile var torrentStatus = 200

    @Volatile var torrentRetryAfter: String? = null

    @Volatile var rejectAllAccess = false

    @Volatile var invalidTorrent = false

    @Volatile var downloadingTorrent = false

    @Volatile var missingEnded = false

    @Volatile var sharedSourceIds = false

    @Volatile var repeatedTorrent = false

    @Volatile var redirectTorrents = false
    private val refreshSequence = AtomicInteger()

    @Volatile var beforeUserResponse: (() -> Unit)? = null

    @Volatile var userFailureStatus: Int? = null

    @Volatile var throttleApproval = false

    @Volatile var playbackMultiFile = false

    @Volatile var playbackLinks: List<String>? = null

    @Volatile var onUnrestrict: (() -> Unit)? = null

    @Volatile var invalidVerificationUrl = false

    @Volatile var redirectDeviceStart = false
    private val sequence = AtomicInteger()
    private val json = JsonMapper.builder().build()
    private val server =
        WireMockServer(
            options().bindAddress("127.0.0.1").dynamicPort().extensions(
                object : ResponseDefinitionTransformerV2 {
                    override fun getName(): String = "real-debrid-synthetic-state"

                    override fun transform(event: ServeEvent): ResponseDefinition = respond(event.request)
                },
            ),
        ).apply {
            start()
            stubFor(any(anyUrl()).willReturn(ResponseDefinitionBuilder.responseDefinition()))
        }
    val base: String get() = server.baseUrl()

    private fun respond(request: LoggedRequest): ResponseDefinition {
        val response = ResponseDefinitionBuilder.responseDefinition()
        var status = 200
        val body: Any =
            when (URI.create(request.url).path) {
                "/oauth/device/code" -> {
                    if (redirectDeviceStart) {
                        status = 302
                        response.withHeader("Location", "$base/redirect-target")
                        emptyMap<String, String>()
                    } else {
                        val query = request.queryParams.mapValues { it.value.firstValue() }
                        check(query["client_id"] == "public-test-client" && query["new_credentials"] == "yes")
                        val n = sequence.incrementAndGet()
                        devices["device-$n"] = Device(n)
                        mapOf(
                            "device_code" to "device-$n",
                            "user_code" to "CODE-$n",
                            "interval" to 1,
                            "expires_in" to 300,
                            "verification_url" to
                                if (invalidVerificationUrl) {
                                    "https://evil.example/device"
                                } else {
                                    "https://real-debrid.com/device"
                                },
                        )
                    }
                }

                "/redirect-target" -> {
                    redirectCalls.incrementAndGet()
                    status = 500
                    emptyMap<String, String>()
                }

                "/oauth/device/credentials" -> {
                    credentialsCalls.incrementAndGet()
                    val device = devices[request.queryParams.mapValues { it.value.firstValue() }["code"]]
                    if (throttleApproval) {
                        status = 429
                        response.withHeader("Retry-After", "7")
                        mapOf("error" to "PRIVATE_UPSTREAM_BODY")
                    } else if (device?.accountId == null) {
                        status = 403
                        mapOf("error" to "authorization_pending")
                    } else {
                        mapOf("client_id" to "client-${device.number}", "client_secret" to "secret-${device.number}")
                    }
                }

                "/oauth/token" -> {
                    val form = request.formParameters().mapValues { it.value.firstValue() }
                    val device = devices[form["code"]]
                    val refreshing = device == null
                    val source = device ?: refreshTokens[form["code"]]
                    if (refreshing) {
                        refreshCalls.incrementAndGet()
                    } else {
                        tokenCalls.incrementAndGet()
                    }
                    if (refreshing && refreshStatus != 200) {
                        status = refreshStatus
                        mapOf("error" to "PRIVATE_REFRESH_BODY")
                    } else if (source?.accountId == null || form["client_id"] != "client-${source.number}" ||
                        form["client_secret"] != "secret-${source.number}" ||
                        form["grant_type"] != "http://oauth.net/grant_type/device/1.0"
                    ) {
                        status = 400
                        mapOf("error" to "bad_request")
                    } else {
                        val suffix =
                            if (refreshing) {
                                "${source.number}-r${refreshSequence.incrementAndGet()}"
                            } else {
                                source.number.toString()
                            }
                        val access = "access-$suffix"
                        val refresh = "refresh-$suffix"
                        issuedTokens[access] = requireNotNull(source.accountId)
                        refreshTokens[refresh] = source
                        if (refreshing) {
                            refreshTokens.remove(form["code"])
                        }
                        mapOf(
                            "access_token" to access,
                            "refresh_token" to refresh,
                            "expires_in" to 3600,
                            "token_type" to "Bearer",
                        )
                    }
                }

                "/rest/torrents" -> {
                    torrentCalls.incrementAndGet()
                    val token =
                        request
                            .getHeader("Authorization")
                            .orEmpty()
                            .removePrefix("Bearer ")
                    val accountId = issuedTokens[token]
                    if (accountId == null || token in rejectedAccessTokens || rejectAllAccess) {
                        status = 401
                        mapOf("error" to "PRIVATE_TORRENT_BODY")
                    } else if (redirectTorrents) {
                        status = 302
                        response.withHeader("Location", "$base/redirect-target")
                        emptyMap<String, String>()
                    } else if (torrentStatus != 200) {
                        status = torrentStatus
                        torrentRetryAfter?.let { response.withHeader("Retry-After", it) }
                        mapOf("error" to "PRIVATE_TORRENT_BODY")
                    } else {
                        val query = request.queryParams.mapValues { it.value.firstValue() }
                        check(query.keys == setOf("page", "limit"))
                        val page = requireNotNull(query["page"]).toInt()
                        val limit = requireNotNull(query["limit"]).toInt()
                        val sourcePrefix = if (sharedSourceIds) {
                            "shared"
                        } else {
                            accountId.toString()
                        }
                        totalCountHeader?.let { response.withHeader("X-Total-Count", it) }
                        (1..3).drop((page - 1) * limit).take(limit).map { index ->
                            val sourceIndex = if (repeatedTorrent && index == 2) {
                                1
                            } else {
                                index
                            }
                            mapOf(
                                "id" to if (invalidTorrent) {
                                    ""
                                } else {
                                    "$sourcePrefix-torrent-$sourceIndex"
                                },
                                "filename" to "原始 Title $index (2025)",
                                "hash" to "0123456789012345678901234567890123456789",
                                "bytes" to 7577983069L,
                                "host" to "real-debrid.com",
                                "progress" to 100,
                                "status" to if (downloadingTorrent && index == 2) {
                                    "downloading"
                                } else {
                                    "downloaded"
                                },
                                "added" to "2025-01-01T00:00:00.000Z",
                                "ended" to if (missingEnded) {
                                    null
                                } else {
                                    "2025-01-01T01:00:00.000Z"
                                },
                                "split" to 2000,
                                "links" to listOf("https://private.example.invalid/not-for-response"),
                            )
                        }
                    }
                }

                "/rest/user" -> {
                    beforeUserResponse?.invoke()
                    val failure = userFailureStatus
                    if (failure != null) {
                        status = failure
                        response.withHeader("Retry-After", "12")
                        mapOf("error" to "PRIVATE_UPSTREAM_BODY")
                    } else {
                        val token = request.getHeader("Authorization").removePrefix("Bearer ")
                        val id = requireNotNull(issuedTokens[token])
                        mapOf("id" to id, "username" to "user-$id", "email" to "user-$id@example.test")
                    }
                }

                "/rest/unrestrict/link" -> {
                    val token = request.getHeader("Authorization").orEmpty().removePrefix("Bearer ")
                    if (issuedTokens[token] == null || token in rejectedAccessTokens || rejectAllAccess) {
                        status = 401
                        mapOf("error" to "unauthorized")
                    } else {
                        onUnrestrict?.invoke()
                        val link = request.formParameters()["link"]?.firstValue().orEmpty()
                        val filename = link.substringAfterLast('/')
                        mapOf(
                            "download" to "https://download.real-debrid.example/stream/$filename",
                            "filename" to filename,
                        )
                    }
                }

                else -> {
                    val path = URI.create(request.url).path
                    if (path.startsWith("/rest/torrents/info/")) {
                        val token = request.getHeader("Authorization").orEmpty().removePrefix("Bearer ")
                        if (issuedTokens[token] == null || token in rejectedAccessTokens || rejectAllAccess) {
                            status = 401
                            mapOf("error" to "unauthorized")
                        } else {
                            val torrentId = path.removePrefix("/rest/torrents/info/")
                            if (playbackMultiFile) {
                                mapOf(
                                    "id" to torrentId,
                                    "filename" to "Multi Video Pack",
                                    "files" to
                                        listOf(
                                            mapOf(
                                                "id" to 1,
                                                "path" to "/Movie.Part1.mkv",
                                                "bytes" to 2_000_000_000L,
                                                "selected" to 1,
                                            ),
                                            mapOf(
                                                "id" to 2,
                                                "path" to "/Movie.Part2.mkv",
                                                "bytes" to 1_500_000_000L,
                                                "selected" to 1,
                                            ),
                                            mapOf(
                                                "id" to 3,
                                                "path" to "/Subs.srt",
                                                "bytes" to 50_000L,
                                                "selected" to 0,
                                            ),
                                        ),
                                    "links" to
                                        (
                                            playbackLinks ?: listOf(
                                                "https://real-debrid.com/d/Movie.Part1.mkv",
                                                "https://real-debrid.com/d/Movie.Part2.mkv",
                                            )
                                            ),
                                )
                            } else {
                                mapOf(
                                    "id" to torrentId,
                                    "filename" to "Single Video",
                                    "files" to
                                        listOf(
                                            mapOf(
                                                "id" to 1,
                                                "path" to "/Main.Movie.2025.mkv",
                                                "bytes" to 4_200_000_000L,
                                                "selected" to 1,
                                            ),
                                            mapOf(
                                                "id" to 2,
                                                "path" to "/Readme.txt",
                                                "bytes" to 1024L,
                                                "selected" to 0,
                                            ),
                                        ),
                                    "links" to listOf("https://real-debrid.com/d/Main.Movie.2025.mkv"),
                                )
                            }
                        }
                    } else {
                        status = 404
                        emptyMap<String, String>()
                    }
                }
            }
        return response
            .withStatus(status)
            .withHeader("Content-Type", "application/json")
            .withBody(json.writeValueAsBytes(body))
            .build()
    }

    fun approve(userCode: String, accountId: Long = 42) {
        devices.values
            .single { "CODE-${it.number}" == userCode }
            .accountId = accountId
    }

    override fun close() {
        server.stop()
    }

    fun reset() {
        server.resetRequests()
        devices.clear()
        issuedTokens.clear()
        refreshTokens.clear()
        totalCountHeader = "3"
        beforeUserResponse = null
        userFailureStatus = null
        throttleApproval = false
        playbackMultiFile = false
        playbackLinks = null
        onUnrestrict = null
        invalidVerificationUrl = false
        redirectDeviceStart = false
        redirectCalls.set(0)
        credentialsCalls.set(0)
        tokenCalls.set(0)
        refreshCalls.set(0)
        torrentCalls.set(0)
        refreshStatus = 200
        torrentStatus = 200
        torrentRetryAfter = null
        rejectAllAccess = false
        invalidTorrent = false
        downloadingTorrent = false
        missingEnded = false
        sharedSourceIds = false
        repeatedTorrent = false
        redirectTorrents = false
        rejectedAccessTokens.clear()
    }
}
