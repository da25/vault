package vault.medialibrary

import com.sun.net.httpserver.HttpServer
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal class TestRealDebrid {
    class Device(val number: Int, @Volatile var accountId: Long? = null)
    val devices = ConcurrentHashMap<String, Device>()
    val issuedTokens = ConcurrentHashMap<String, Long>()
    val credentialsCalls = AtomicInteger()
    val tokenCalls = AtomicInteger()
    val redirectCalls = AtomicInteger()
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
                        mapOf("device_code" to "device-$n", "user_code" to "CODE-$n", "interval" to 1,
                            "expires_in" to 300, "verification_url" to if (invalidVerificationUrl) "https://evil.example/device" else "https://real-debrid.com/device")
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
                    } else mapOf("client_id" to "client-${device.number}", "client_secret" to "secret-${device.number}")
                }
                "/oauth/token" -> {
                    tokenCalls.incrementAndGet()
                    val form = parameters(exchange.requestBody.readAllBytes().toString(UTF_8))
                    val device = devices[form["code"]]
                    if (device?.accountId == null || form["client_id"] != "client-${device.number}" ||
                        form["client_secret"] != "secret-${device.number}" || form["grant_type"] != "http://oauth.net/grant_type/device/1.0") {
                        status = 400
                        mapOf("error" to "bad_request")
                    } else {
                        issuedTokens["access-${device.number}"] = requireNotNull(device.accountId)
                        mapOf("access_token" to "access-${device.number}", "refresh_token" to "refresh-${device.number}",
                            "expires_in" to 3600, "token_type" to "Bearer")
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
                else -> { status = 404; emptyMap<String, String>() }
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

    private fun parameters(query: String): Map<String, String> = query.split('&').associate {
        val pair = it.split('=', limit = 2)
        URLDecoder.decode(pair[0], UTF_8) to URLDecoder.decode(pair.getOrElse(1) { "" }, UTF_8)
    }
}
