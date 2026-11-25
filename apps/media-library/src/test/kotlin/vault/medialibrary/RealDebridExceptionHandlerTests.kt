package vault.medialibrary

import org.junit.jupiter.api.Test
import vault.medialibrary.web.RealDebridExceptionHandler
import kotlin.test.assertEquals

class RealDebridExceptionHandlerTests {
    @Test
    fun `missing failure messages have a safe public fallback`() {
        val response = RealDebridExceptionHandler().failure(Exception())
        assertEquals(502, response.statusCode.value())
        assertEquals("Request could not be completed", response.body?.detail)
    }
}
