package vault.medialibrary.identification.inference

import com.networknt.schema.Schema
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import org.springframework.ai.chat.model.ToolContext
import org.springframework.ai.support.ToolCallbacks
import org.springframework.ai.tool.ToolCallback
import org.springframework.ai.tool.annotation.Tool
import org.springframework.ai.tool.annotation.ToolParam
import org.springframework.ai.tool.execution.ToolExecutionException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.identification.Identification
import vault.medialibrary.identification.IdentificationRejectedException
import vault.medialibrary.identification.UnresolvedReason
import vault.medialibrary.identification.VideoResolution
import vault.medialibrary.identification.evidence.TmdbResponseProjector
import vault.medialibrary.tmdb.TmdbClient
import java.util.concurrent.ConcurrentHashMap

/** Each conversation owns its candidates, inspections and terminal decision. */
class IdentificationTools(
    private val mapper: JsonMapper,
    private val tmdb: TmdbClient,
    source: () -> JsonNode,
    private val checkpoint: () -> Unit,
) {
    private val details by lazy(source)
    private val candidates = mutableSetOf<Long>()
    private val yearlessCandidates = mutableSetOf<Long>()
    private val inspections = mutableMapOf<Long, JsonNode>()
    var decision: Identification? = null
        private set

    fun callbacks(): List<ToolCallback> = ToolCallbacks.from(this).map(::guarded)

    @Tool(
        name = "tmdb_search_movie",
        description = "Search movies by original, translated or alternative title. Omit year first.",
    )
    fun searchMovies(query: String, page: Int? = null, year: String? = null): JsonNode =
        movies(tmdb.searchMovies(query, page, year), year == null, mixed = false)

    @Tool(name = "tmdb_search_tv", description = "Check television candidates for disambiguation only.")
    fun searchTv(query: String, page: Int? = null): JsonNode =
        TmdbResponseProjector.projectSearch(mapper, tmdb.searchTv(query, page))

    @Tool(name = "tmdb_search_multi", description = "Search movies, TV and people. Only movies can be identified.")
    fun searchMulti(query: String, page: Int? = null): JsonNode =
        movies(tmdb.searchMulti(query, page), yearless = true, mixed = true)

    private fun movies(raw: JsonNode, yearless: Boolean, mixed: Boolean): JsonNode {
        val projected = TmdbResponseProjector.projectSearch(mapper, raw)
        for (candidate in projected.path("results")) {
            if (mixed && candidate.path("media_type").asString("") != "movie") {
                continue
            }
            val id = candidate.path("id").asLong()
            candidates.add(id)
            if (yearless) {
                yearlessCandidates.add(id)
            }
        }
        return projected
    }

    @Tool(
        name = "tmdb_movie_details",
        description = "Inspect a searched movie's cast, titles, directors and release evidence.",
    )
    fun movieDetails(tmdbId: Long): JsonNode {
        require(tmdbId in candidates) { "Inspect a movie returned by search in this attempt" }
        return inspections.getOrPut(tmdbId) {
            TmdbResponseProjector.projectMovieDetails(mapper, tmdb.movieEvidence(tmdbId))
        }
    }

    @Tool(
        name = "source_details",
        description = "Inspect this entry's original names, file paths and sizes; no measured duration.",
    )
    fun sourceDetails(): JsonNode = details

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
        require(tmdbId in yearlessCandidates && tmdbId in inspections) {
            "First search without a year, then inspect the returned movie's details"
        }
        require(evidenceSummary.isNotBlank()) { "Supply factual evidence" }
        decision = Identification.Identified(tmdbId, evidenceSummary, VideoResolution.reported(videoResolution))
        return mapOf("decisionRecorded" to true)
    }

    @Tool(
        name = "report_unresolved",
        description = "Finish without an association when evidence is insufficient or unsupported.",
        returnDirect = true,
    )
    fun reportUnresolved(
        @ToolParam(description = "Select the factual reason for declining")
        category: UnresolvedReason,
        @ToolParam(description = "Why the evidence cannot establish one supported work")
        reason: String,
    ): Map<String, Boolean> {
        require(reason.isNotBlank()) { "Supply a reason" }
        decision = Identification.Unresolved(category, reason)
        return mapOf("decisionRecorded" to true)
    }

    /** Native callbacks own conversion; this boundary owns schema, attempt and infrastructure-failure rules. */
    private fun guarded(delegate: ToolCallback): ToolCallback {
        val definition = delegate.toolDefinition
        val validator = schemas.computeIfAbsent(definition.inputSchema()) { registry.getSchema(mapper.readTree(it)) }
        return object : ToolCallback {
            override fun getToolDefinition() = definition

            override fun getToolMetadata() = delegate.toolMetadata

            override fun call(toolInput: String): String = call(toolInput, null)

            override fun call(toolInput: String, toolContext: ToolContext?): String {
                checkpoint()
                if (decision != null) {
                    throw IdentificationRejectedException("Multiple terminal decisions")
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
        val registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
        val schemas = ConcurrentHashMap<String, Schema>()
    }
}
