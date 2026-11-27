package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import tools.jackson.databind.SerializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.nio.file.Files
import java.nio.file.Path

internal class OpenApiContractTests : ApplicationIntegrationTest() {
    @Test
    fun `exported OpenAPI contract matches live API specification`() {
        val browser = Browser()
        browser.signIn("openapi-contract")

        val response = browser.request(get("/v3/api-docs"))
        assertThat(response).hasStatusOk()

        val canonical = canonicalize(response.response.contentAsString)
        val contractPath = Path.of(
            requireNotNull(System.getProperty("openapi.contract.path")) {
                "openapi.contract.path system property must be set"
            },
        )

        if (System.getProperty("openapi.export") == "true") {
            contractPath.parent?.let { Files.createDirectories(it) }
            Files.writeString(contractPath, canonical)
            return
        }

        assertThat(Files.exists(contractPath))
            .withFailMessage("Missing %s. Run ./gradlew :app:exportOpenApi.", contractPath)
            .isTrue()
        assertThat(Files.readString(contractPath))
            .withFailMessage("OpenAPI contract drift detected. Run ./gradlew :app:exportOpenApi.")
            .isEqualTo(canonical)
    }

    private fun canonicalize(raw: String): String {
        val mapper =
            JsonMapper
                .builder()
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
                .build()
        val tree = mapper.readTree(raw) as ObjectNode
        // Remove environment-specific MockMvc server URL so exports are deterministic everywhere.
        tree.remove("servers")
        val normalized = mapper.treeToValue(tree, Any::class.java)
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(normalized) + "\n"
    }
}
