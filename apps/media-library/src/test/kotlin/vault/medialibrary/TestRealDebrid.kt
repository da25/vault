package vault.medialibrary

import com.sun.net.httpserver.HttpServer
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal class TestRealDebrid : AutoCloseable {
    class Device(val number: Int, @Volatile var accountId: Long? = null)
    val devices = ConcurrentHashMap<String, Device>()
    val issuedTokens = ConcurrentHashMap<String, Long>()
    val credentialsCalls = AtomicInteger()
    val tokenCalls = AtomicInteger()
    val redirectCalls = AtomicInteger()
    val refreshCalls = AtomicInteger()
    val torrentCalls = AtomicInteger()
    val refreshTokens = ConcurrentHashMap<String, Device>()

    @Volatile var totalCountHeader: String? = "3"
    val rejectedAccessTokens = ConcurrentHashMap.newKeySet<String>()

    @Volatile var refreshStatus = 200

    @Volatile var torrentStatus = 200

    @Volatile var rejectAllAccess = false

    @Volatile var invalidTorrent = false

    @Volatile var redirectTorrents = false
    private val refreshSequence = AtomicInteger()

    @Volatile var userFailure = false

    @Volatile var invalidVerificationUrl = false

    @Volatile var redirectDeviceStart = false
    private val sequence = AtomicInteger()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val base = "http://127.0.0.1:${server.address.port}"

    init {
        val json = JsonMapper.builder().build()
        server.createContext("/") { exchange ->
            var status = 200
            val body: Any = when (exchange.requestURI.path) {
                "/oauth/device/code" -> {
                    if (redirectDeviceStart) {
                        status = 302
                        exchange.responseHeaders.set("Location", "$base/redirect-target")
                        emptyMap<String, String>()
                    } else {
                        val query = parameters(exchange.requestURI.rawQuery)
                        check(query["client_id"] == "public-test-client" && query["new_credentials"] == "yes")
                        val n = sequence.incrementAndGet()
                        devices["device-$n"] = Device(n)
                        mapOf(
                            "device_code" to "device-$n",
                            "user_code" to "CODE-$n",
                            "interval" to 1,
                            "expires_in" to 300,
                            "verification_url" to if (invalidVerificationUrl) {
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
                    val device = devices[parameters(exchange.requestURI.rawQuery)["code"]]
                    if (device?.accountId == null) {
                        status = 403
                        mapOf("error" to "authorization_pending")
                    } else {
                        mapOf("client_id" to "client-${device.number}", "client_secret" to "secret-${device.number}")
                    }
                }

                "/oauth/token" -> {
                    val form = parameters(exchange.requestBody.readAllBytes().toString(UTF_8))
                    val device = devices[form["code"]]
                    val refreshing = device == null
                    val source = device ?: refreshTokens[form["code"]]
                    if (refreshing) refreshCalls.incrementAndGet() else tokenCalls.incrementAndGet()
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
                        val suffix = if (refreshing) {
                            "${source.number}-r${refreshSequence.incrementAndGet()}"
                        } else {
                            source.number.toString()
                        }
                        val access = "access-$suffix"
                        val refresh = "refresh-$suffix"
                        issuedTokens[access] = requireNotNull(source.accountId)
                        refreshTokens[refresh] = source
                        if (refreshing) refreshTokens.remove(form["code"])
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
                    val token = exchange.requestHeaders.getFirst("Authorization").orEmpty().removePrefix("Bearer ")
                    val accountId = issuedTokens[token]
                    if (accountId == null || token in rejectedAccessTokens || rejectAllAccess) {
                        status = 401
                        mapOf("error" to "PRIVATE_TORRENT_BODY")
                    } else if (redirectTorrents) {
                        status = 302
                        exchange.responseHeaders.set("Location", "$base/redirect-target")
                        emptyMap<String, String>()
                    } else if (torrentStatus != 200) {
                        status = torrentStatus
                        mapOf("error" to "PRIVATE_TORRENT_BODY")
                    } else {
                        val query = parameters(exchange.requestURI.rawQuery)
                        check(query.keys == setOf("page", "limit"))
                        val page = requireNotNull(query["page"]).toInt()
                        val limit = requireNotNull(query["limit"]).toInt()
                        totalCountHeader?.let { exchange.responseHeaders.set("X-Total-Count", it) }
                        (1..3).drop((page - 1) * limit).take(limit).map { index ->
                            mapOf(
                                "id" to if (invalidTorrent) "" else "$accountId-torrent-$index",
                                "filename" to "原始 Title $index (2025)",
                                "hash" to "0123456789012345678901234567890123456789",
                                "bytes" to 7577983069L, "host" to "real-debrid.com", "progress" to 100,
                                "status" to "downloaded", "added" to "2025-01-01T00:00:00.000Z",
                                "ended" to "2025-01-01T01:00:00.000Z", "split" to 2000,
                                "links" to listOf("https://private.example.invalid/not-for-response"),
                            )
                        }
                    }
                }

                "/rest/user" -> {
                    if (userFailure) {
                        status = 503
                        mapOf("error" to "PRIVATE_UPSTREAM_BODY")
                    } else {
                        val token = exchange.requestHeaders.getFirst("Authorization").removePrefix("Bearer ")
                        val id = requireNotNull(issuedTokens[token])
                        mapOf("id" to id, "username" to "user-$id", "email" to "user-$id@example.test")
                    }
                }

                else -> {
                    status = 404
                    emptyMap<String, String>()
                }
            }
            val bytes = json.writeValueAsBytes(body)
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    fun approve(userCode: String, accountId: Long = 42) {
        devices.values.single { "CODE-${it.number}" == userCode }.accountId = accountId
    }

    override fun close() = server.stop(0)

    private fun parameters(query: String): Map<String, String> = query.split('&').associate {
        val pair = it.split('=', limit = 2)
        URLDecoder.decode(pair[0], UTF_8) to URLDecoder.decode(pair.getOrElse(1) { "" }, UTF_8)
    }
}
