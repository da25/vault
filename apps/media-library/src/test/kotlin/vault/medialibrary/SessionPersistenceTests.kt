package vault.medialibrary

import jakarta.servlet.http.Cookie
import org.junit.jupiter.api.Test
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertContains
import kotlin.test.assertEquals

internal class SessionPersistenceTests : ApplicationIntegrationTest() {
    @Test
    fun `pending approval and authenticated sessions survive restart and policy changes apply`() {
        val browser = Browser()
        val start = browser.start()
        val code = json.readTree(start.response.contentAsString)["userCode"].asString()
        provider.approve(code)
        ready()
        val client = HttpClient.newHttpClient()
        val arguments = arrayOf(
            "--server.port=0", "--spring.docker.compose.enabled=false",
            "--spring.datasource.url=${postgres.jdbcUrl}", "--spring.datasource.username=${postgres.username}",
            "--spring.datasource.password=${postgres.password}", "--server.servlet.session.cookie.secure=false",
            "--app.real-debrid.oauth-url=${provider.base}/oauth/",
            "--spring.http.serviceclient.realdebrid.base-url=${provider.base}/rest/",
            "--app.real-debrid.client-id=public-test-client",
            "--app.real-debrid.encryption-key=test-encryption-key",
            "--logging.level.root=WARN",
        )
        var cookie = browser.cookie!!.value
        var userId: String? = null
        for ((index, allowed) in listOf("42", "42", "84").withIndex()) {
            SpringApplicationBuilder(MediaLibraryApplication::class.java).profiles("test")
                .run(*arguments, "--app.real-debrid.allowed-account-ids=$allowed").use { application ->
                    val port = application.environment.getRequiredProperty("local.server.port")
                    val uri = "http://127.0.0.1:$port"
                    val path = if (index == 0) "/api/auth/real-debrid/complete" else "/api/me"
                    val builder = HttpRequest.newBuilder(URI(uri + path))
                        .header("Cookie", "SESSION=$cookie")
                    if (index == 0) {
                        builder
                            .header("X-CSRF-TOKEN", browser.token!!)
                            .POST(HttpRequest.BodyPublishers.noBody())
                    } else {
                        builder.GET()
                    }
                    val result = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
                    assertEquals(if (index == 2) 403 else 200, result.statusCode(), result.body())
                    if (index == 0) {
                        userId = json.readTree(result.body())["id"].asString()
                        cookie = result.headers().allValues("set-cookie").single { it.startsWith("SESSION=") }
                            .substringAfter("SESSION=").substringBefore(';')
                        expireConnection(connectionId())
                    } else if (index == 1) {
                        assertContains(result.body(), userId!!)
                        val torrentUri = URI("$uri/api/connections/${connectionId()}/torrents")
                        val torrents = client.send(
                            HttpRequest.newBuilder(torrentUri)
                                .header("Cookie", "SESSION=$cookie").GET().build(),
                            HttpResponse.BodyHandlers.ofString(),
                        )
                        assertEquals(200, torrents.statusCode(), torrents.body())
                        assertEquals(1, provider.refreshCalls.get())
                    }
                }
        }
    }
}
