package vault.medialibrary.identification

import com.networknt.schema.Schema
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import org.springframework.ai.chat.model.ToolContext
import org.springframework.ai.support.ToolCallbacks
import org.springframework.ai.tool.ToolCallback
import org.springframework.ai.tool.annotation.Tool
import org.springframework.ai.tool.annotation.ToolParam
import org.springframework.ai.tool.execution.ToolExecutionException
import org.springframework.ai.tool.function.FunctionToolCallback
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.MediaCatalog
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Function

private const val TMDB_OPENAPI_RESOURCE = "identification/tmdb-openapi.json"
private const val TOOL_MOVIE_DETAILS = "tmdb_movie_details"
private const val TOOL_SEARCH_MOVIE = "tmdb_search_movie"
private const val TOOL_SEARCH_TV = "tmdb_search_tv"
private const val TOOL_SEARCH_MULTI = "tmdb_search_multi"
private const val MEDIA_TYPE_MOVIE = "movie"
private const val MEDIA_TYPE_TV = "tv"
private val SUPPORTED_MEDIA_TYPES = setOf(MEDIA_TYPE_MOVIE, MEDIA_TYPE_TV)
private val MOVIE_SEARCH_TOOLS = setOf(TOOL_SEARCH_MOVIE, TOOL_SEARCH_MULTI)
private val YEAR_FILTER_PARAMS = setOf("year", "primary_release_year")

internal data class SearchToolSpec(
    val name: String,
    val path: String,
    val description: String,
    val schemaJson: String,
)

/** Singleton factory that parses the TMDB OpenAPI spec and caches compiled JSON schemas once at startup. */
@Component
internal class IdentificationToolFactory(
    private val mapper: JsonMapper,
    private val catalog: MediaCatalog,
) {
    private val registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
    private val schemas = ConcurrentHashMap<String, Schema>()
    private val searchSpecs: List<SearchToolSpec> = loadSearchSpecs(mapper)

    fun create(source: () -> JsonNode, checkpoint: () -> Unit): IdentificationTools = IdentificationTools(
        mapper = mapper,
        catalog = catalog,
        source = source,
        checkpoint = checkpoint,
        searchSpecs = searchSpecs,
        schemaLookup = ::compiledSchema,
    )

    private fun compiledSchema(schemaJson: String): Schema =
        schemas.computeIfAbsent(schemaJson) { registry.getSchema(mapper.readTree(it)) }

    internal companion object {
        fun loadSearchSpecs(mapper: JsonMapper): List<SearchToolSpec> {
            val document =
                ClassPathResource(TMDB_OPENAPI_RESOURCE).inputStream.use {
                    mapper.readTree(it)
                }
            return document.path("paths").properties().map { (path, methods) ->
                val operation = methods.path("get")
                val parameters = operation.path("parameters").toList()
                val required =
                    parameters
                        .filter { it.path("required").asBoolean(false) }
                        .map { it.path("name").asString() }
                val schema =
                    mapper.valueToTree<JsonNode>(
                        mapOf(
                            "type" to "object",
                            "properties" to parameters.associate { it.path("name").asString() to it.path("schema") },
                            "required" to required,
                            "additionalProperties" to false,
                        ),
                    )
                val name =
                    when (operation.path("operationId").asString()) {
                        "movie-details" -> {
                            TOOL_MOVIE_DETAILS
                        }

                        else -> {
                            "tmdb_" +
                                operation
                                    .path("operationId")
                                    .asString()
                                    .replace('-', '_')
                        }
                    }
                SearchToolSpec(
                    name = name,
                    path = path.removePrefix("/3/"),
                    description = operation.path("description").asString(),
                    schemaJson = schema.toString(),
                )
            }
        }
    }
}

/** One attempt's evidence. Never shared between entries, users, or retries. */
class IdentificationTools internal constructor(
    private val mapper: JsonMapper,
    private val catalog: MediaCatalog,
    private val source: () -> JsonNode,
    private val checkpoint: () -> Unit,
    private val searchSpecs: List<SearchToolSpec> = IdentificationToolFactory.loadSearchSpecs(mapper),
    private val schemaLookup: (String) -> Schema = defaultSchemaLookup(mapper),
) {
    constructor(
        mapper: JsonMapper,
        catalog: MediaCatalog,
        source: () -> JsonNode,
        checkpoint: () -> Unit,
    ) : this(
        mapper = mapper,
        catalog = catalog,
        source = source,
        checkpoint = checkpoint,
        searchSpecs = IdentificationToolFactory.loadSearchSpecs(mapper),
        schemaLookup = defaultSchemaLookup(mapper),
    )
    private val candidates = mutableSetOf<Pair<String, Long>>()
    private val inspected = mutableSetOf<Long>()
    private var yearlessSearch = false
    var decision: Identification? = null
        private set

    fun callbacks(): List<ToolCallback> = (searchCallbacks() + ToolCallbacks.from(this)).map(::guarded)

    @Tool(
        name = "source_details",
        description = "Inspect this entry's original names, file paths and sizes; no measured duration.",
    )
    fun sourceDetails(): JsonNode = source()

    @Tool(
        name = "identify_media",
        description = "Finish with one grounded movie identity and a concise factual evidence summary.",
        returnDirect = true,
    )
    fun identifyMedia(
        @ToolParam(description = "Movie ID returned by TMDB search and inspected in this attempt")
        tmdbId: Long,
        @ToolParam(description = "Concise decisive facts, without private reasoning")
        evidenceSummary: String,
        @ToolParam(description = "Resolution supported by source evidence; omit when unknown", required = false)
        videoResolution: String?,
    ): Map<String, Boolean> {
        require(yearlessSearch && candidates.contains(MEDIA_TYPE_MOVIE to tmdbId) && tmdbId in inspected) {
            "First search without a year, then inspect the returned movie's details"
        }
        require(evidenceSummary.isNotBlank()) { "Supply factual evidence" }
        decision = Identification.Identified(tmdbId, evidenceSummary, videoResolution)
        return mapOf("decisionRecorded" to true)
    }

    @Tool(
        name = "report_unresolved",
        description = "Finish without an association when evidence is insufficient or unsupported.",
        returnDirect = true,
    )
    fun reportUnresolved(
        @ToolParam(description = "Why the evidence cannot establish one supported work")
        reason: String,
    ): Map<String, Boolean> {
        require(reason.isNotBlank()) { "Supply a reason" }
        decision = Identification.Unresolved(reason)
        return mapOf("decisionRecorded" to true)
    }

    private fun searchCallbacks(): List<ToolCallback> = searchSpecs.map { spec ->
        FunctionToolCallback
            .builder(
                spec.name,
                Function<JsonNode, JsonNode> { input ->
                    val args =
                        input
                            .properties()
                            .associate { it.key to it.value }
                            .toMutableMap()
                    if (spec.name == TOOL_MOVIE_DETAILS) {
                        val id = args.remove("movie_id")!!.asLong()
                        require(candidates.contains(MEDIA_TYPE_MOVIE to id)) {
                            "Inspect a movie returned by a search in this attempt"
                        }
                        val raw = catalog.movieDetails(id, args)
                        inspected.add(id)
                        TmdbResponseProjector.projectMovieDetails(mapper, raw)
                    } else {
                        val raw =
                            when (spec.name) {
                                TOOL_SEARCH_MOVIE -> catalog.searchMovies(args)
                                TOOL_SEARCH_TV -> catalog.searchTv(args)
                                TOOL_SEARCH_MULTI -> catalog.searchMulti(args)
                                else -> throw IllegalArgumentException("Unsupported catalog tool: ${spec.name}")
                            }
                        val projected = TmdbResponseProjector.projectSearch(mapper, raw)
                        for (candidate in projected.path("results")) {
                            val type =
                                when (spec.name) {
                                    TOOL_SEARCH_MOVIE -> MEDIA_TYPE_MOVIE
                                    TOOL_SEARCH_TV -> MEDIA_TYPE_TV
                                    else -> candidate.path("media_type").asString("")
                                }
                            val id = candidate.path("id").asLong(0)
                            if (type in SUPPORTED_MEDIA_TYPES && id > 0) {
                                candidates.add(type to id)
                            }
                        }
                        if (spec.name in MOVIE_SEARCH_TOOLS &&
                            args.keys.none { it in YEAR_FILTER_PARAMS }
                        ) {
                            yearlessSearch = true
                        }
                        projected
                    }
                },
            ).description(spec.description)
            .inputType(JsonNode::class.java)
            .inputSchema(spec.schemaJson)
            .build()
    }

    /** Native callbacks own conversion; this boundary owns schema, attempt and infrastructure-failure rules. */
    private fun guarded(delegate: ToolCallback): ToolCallback {
        val definition = delegate.toolDefinition
        val validator = schemaLookup(definition.inputSchema())
        return object : ToolCallback {
            override fun getToolDefinition() = definition

            override fun getToolMetadata() = delegate.toolMetadata

            override fun call(toolInput: String): String = call(toolInput, null)

            override fun call(toolInput: String, toolContext: ToolContext?): String {
                checkpoint()
                if (decision != null) {
                    throw IdentificationRejected("Multiple terminal decisions")
                }
                val input =
                    try {
                        mapper.readTree(toolInput)
                    } catch (_: RuntimeException) {
                        throw ToolExecutionException(
                            definition,
                            IllegalArgumentException("Supply valid JSON arguments"),
                        )
                    }
                if (validator.validate(input).isNotEmpty()) {
                    throw ToolExecutionException(
                        definition,
                        IllegalArgumentException("Arguments do not match the tool schema"),
                    )
                }
                val result =
                    try {
                        delegate.call(toolInput, toolContext)
                    } catch (error: ToolExecutionException) {
                        // Infrastructure failures and cancellation must reach Temporal, not model feedback.
                        val cause = error.cause
                        if (cause != null && cause !is IllegalArgumentException) {
                            throw cause
                        }
                        throw error
                    }
                checkpoint()
                return result
            }
        }
    }

    private companion object {
        fun defaultSchemaLookup(mapper: JsonMapper): (String) -> Schema {
            val registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            return { schemaJson -> registry.getSchema(mapper.readTree(schemaJson)) }
        }
    }
}
