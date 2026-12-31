package vault.medialibrary.api

import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.media.Content
import io.swagger.v3.oas.models.media.IntegerSchema
import io.swagger.v3.oas.models.media.MediaType
import io.swagger.v3.oas.models.media.ObjectSchema
import io.swagger.v3.oas.models.media.StringSchema
import io.swagger.v3.oas.models.responses.ApiResponse
import org.springdoc.core.customizers.OpenApiCustomizer
import org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON_VALUE
import org.springframework.stereotype.Component

/** MVC produces ProblemDetail. Security and proxy failures can also have an empty body. */
@Component
internal class ApiProblemDocumentation : OpenApiCustomizer {
    override fun customise(openApi: OpenAPI) {
        val problem = ObjectSchema()
            .addProperty("type", StringSchema().format("uri-reference"))
            .addProperty("title", StringSchema())
            .addProperty("status", IntegerSchema())
            .addProperty("detail", StringSchema())
            .addProperty("instance", StringSchema().format("uri-reference"))
        openApi.components.addSchemas("ApiProblem", problem)
        val response = ApiResponse()
            .description("Request failed. The response may include problem details.")
            .content(
                Content().addMediaType(
                    APPLICATION_PROBLEM_JSON_VALUE,
                    MediaType().schema(ObjectSchema().`$ref`("#/components/schemas/ApiProblem")),
                ),
            )
        openApi.components.addResponses("ApiError", response)
        openApi.paths.values.flatMap { it.readOperations() }.forEach { operation ->
            operation.responses.putIfAbsent("default", ApiResponse().`$ref`("#/components/responses/ApiError"))
        }
    }
}
