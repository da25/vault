package vault.medialibrary.media

import org.springframework.http.HttpStatus
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.DomainException
import java.time.OffsetDateTime
import java.util.Base64
import java.util.UUID

data class CursorPage<T>(
    val items: List<T>,
    val nextCursor: String?,
) {
    companion object {
        fun <R, T> fromLimitPlusOne(
            rows: List<R>,
            limit: Int,
            transform: (R) -> T,
            cursorOf: (R) -> String,
        ): CursorPage<T> {
            val hasMore = rows.size > limit
            val pageRows =
                if (hasMore) {
                    rows.subList(0, limit)
                } else {
                    rows
                }
            val nextCursor =
                if (hasMore && pageRows.isNotEmpty()) {
                    cursorOf(pageRows.last())
                } else {
                    null
                }
            return CursorPage(items = pageRows.map(transform), nextCursor = nextCursor)
        }
    }
}

class InvalidCursorException : DomainException(HttpStatus.BAD_REQUEST, "Invalid pagination cursor")

internal sealed interface MediaCursor {
    data class Recent(
        val addedAt: OffsetDateTime,
        val id: UUID,
    ) : MediaCursor

    data class Title(
        val titleKey: String,
        val id: UUID,
    ) : MediaCursor

    data class Entry(
        val sizeBytes: Long,
        val id: UUID,
    ) : MediaCursor
}

internal object CursorCodec {
    private val mapper = JsonMapper.builder().build()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun encode(cursor: MediaCursor): String {
        val map =
            when (cursor) {
                is MediaCursor.Recent -> mapOf(
                    "k" to "recent",
                    "t" to cursor.addedAt.toString(),
                    "id" to cursor.id.toString(),
                )

                is MediaCursor.Title -> mapOf("k" to "title", "s" to cursor.titleKey, "id" to cursor.id.toString())

                is MediaCursor.Entry -> mapOf("k" to "entry", "b" to cursor.sizeBytes, "id" to cursor.id.toString())
            }
        return encoder.encodeToString(mapper.writeValueAsBytes(map))
    }

    fun decodeRecent(raw: String): MediaCursor.Recent {
        val node = parse(raw, "recent")
        val addedAt =
            try {
                OffsetDateTime.parse(node.path("t").asString())
            } catch (_: Exception) {
                throw InvalidCursorException()
            }
        return MediaCursor.Recent(addedAt, parseId(node))
    }

    fun decodeTitle(raw: String): MediaCursor.Title {
        val node = parse(raw, "title")
        val titleKey = node.path("s")
        if (!titleKey.isString) {
            throw InvalidCursorException()
        }
        return MediaCursor.Title(titleKey.asString(), parseId(node))
    }

    fun decodeEntry(raw: String): MediaCursor.Entry {
        val node = parse(raw, "entry")
        val bytes = node.path("b")
        if (!bytes.isIntegralNumber) {
            throw InvalidCursorException()
        }
        return MediaCursor.Entry(bytes.asLong(), parseId(node))
    }

    private fun parse(raw: String, expectedKind: String) = try {
        val node = mapper.readTree(decoder.decode(raw))
        if (!node.isObject || node.path("k").asString() != expectedKind) {
            throw InvalidCursorException()
        }
        node
    } catch (_: Exception) {
        throw InvalidCursorException()
    }

    private fun parseId(node: JsonNode): UUID = try {
        UUID.fromString(node.path("id").asString())
    } catch (_: Exception) {
        throw InvalidCursorException()
    }
}
