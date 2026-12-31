package vault.medialibrary.library.pagination

import vault.medialibrary.web.InvalidCursorException
import java.time.DateTimeException
import java.time.OffsetDateTime
import java.util.Base64
import java.util.UUID

internal sealed interface LibraryCursor {
    data class Recent(
        val addedAt: OffsetDateTime,
        val id: UUID,
    ) : LibraryCursor
    data class Title(val id: UUID) : LibraryCursor
    data class Copy(
        val reconnect: Boolean,
        val resolution: Int,
        val bytes: Long,
        val id: UUID,
    ) : LibraryCursor
}

internal object CursorCodec {
    fun encode(cursor: LibraryCursor): String {
        val value = when (cursor) {
            is LibraryCursor.Recent -> "recent|${cursor.id}|${cursor.addedAt}"
            is LibraryCursor.Title -> "title|${cursor.id}"
            is LibraryCursor.Copy -> "copy|${cursor.id}|${cursor.reconnect}|${cursor.resolution}|${cursor.bytes}"
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray())
    }

    inline fun <reified T : LibraryCursor> decode(raw: String?): T? {
        if (raw.isNullOrBlank()) {
            return null
        }
        return parse(raw) as? T ?: throw InvalidCursorException()
    }

    fun parse(raw: String): LibraryCursor = try {
        val fields = Base64
            .getUrlDecoder()
            .decode(raw)
            .decodeToString()
            .split('|')
        val id = UUID.fromString(fields.getOrNull(1) ?: throw InvalidCursorException())
        require(id.toString() == fields[1])
        when {
            fields.first() == "recent" && fields.size == 3 -> LibraryCursor.Recent(OffsetDateTime.parse(fields[2]), id)

            fields.first() == "title" && fields.size == 2 -> LibraryCursor.Title(id)

            fields.first() == "copy" && fields.size == 5 -> {
                val resolution = fields[3].toInt()
                val bytes = fields[4].toLong()
                require(resolution >= 0 && bytes >= 0)
                LibraryCursor.Copy(fields[2].toBooleanStrict(), resolution, bytes, id)
            }

            else -> throw InvalidCursorException()
        }
    } catch (_: IllegalArgumentException) {
        throw InvalidCursorException()
    } catch (_: DateTimeException) {
        throw InvalidCursorException()
    }
}
