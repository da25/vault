package vault.medialibrary.media

import org.springframework.http.HttpStatus
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import vault.medialibrary.DomainException
import java.time.OffsetDateTime
import java.util.Base64
import java.util.UUID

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

private const val FIELD_KIND = "k"
private const val FIELD_ADDED_AT = "t"
private const val FIELD_TITLE = "s"
private const val FIELD_SIZE_BYTES = "b"
private const val FIELD_ID = "id"
private const val KIND_RECENT = "recent"
private const val KIND_TITLE = "title"
private const val KIND_ENTRY = "entry"

internal object CursorCodec {
    private val mapper = JsonMapper.builder().build()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun encode(cursor: MediaCursor): String {
        val map =
            when (cursor) {
                is MediaCursor.Recent -> mapOf(
                    FIELD_KIND to KIND_RECENT,
                    FIELD_ADDED_AT to cursor.addedAt.toString(),
                    FIELD_ID to cursor.id.toString(),
                )

                is MediaCursor.Title -> mapOf(
                    FIELD_KIND to KIND_TITLE,
                    FIELD_TITLE to cursor.titleKey,
                    FIELD_ID to cursor.id.toString(),
                )

                is MediaCursor.Entry -> mapOf(
                    FIELD_KIND to KIND_ENTRY,
                    FIELD_SIZE_BYTES to cursor.sizeBytes,
                    FIELD_ID to cursor.id.toString(),
                )
            }
        return encoder.encodeToString(mapper.writeValueAsBytes(map))
    }

    fun decodeRecent(raw: String): MediaCursor.Recent {
        val node = parse(raw, KIND_RECENT)
        val addedAt =
            try {
                OffsetDateTime.parse(node.path(FIELD_ADDED_AT).asString())
            } catch (_: Exception) {
                throw InvalidCursorException()
            }
        return MediaCursor.Recent(addedAt, parseId(node))
    }

    fun decodeTitle(raw: String): MediaCursor.Title {
        val node = parse(raw, KIND_TITLE)
        val titleKey = node.path(FIELD_TITLE)
        if (!titleKey.isString) {
            throw InvalidCursorException()
        }
        return MediaCursor.Title(titleKey.asString(), parseId(node))
    }

    fun decodeEntry(raw: String): MediaCursor.Entry {
        val node = parse(raw, KIND_ENTRY)
        val bytes = node.path(FIELD_SIZE_BYTES)
        if (!bytes.isIntegralNumber) {
            throw InvalidCursorException()
        }
        return MediaCursor.Entry(bytes.asLong(), parseId(node))
    }

    private fun parse(raw: String, expectedKind: String) = try {
        val node = mapper.readTree(decoder.decode(raw))
        if (!node.isObject || node.path(FIELD_KIND).asString() != expectedKind) {
            throw InvalidCursorException()
        }
        node
    } catch (_: Exception) {
        throw InvalidCursorException()
    }

    private fun parseId(node: JsonNode): UUID = try {
        UUID.fromString(node.path(FIELD_ID).asString())
    } catch (_: Exception) {
        throw InvalidCursorException()
    }
}
