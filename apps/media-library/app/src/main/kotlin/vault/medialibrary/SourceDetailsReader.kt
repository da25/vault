package vault.medialibrary.identification.evidence

import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.stereotype.Component
import vault.medialibrary.connection.AuthorizedAccount
import vault.medialibrary.connection.ConnectionNotFoundException
import vault.medialibrary.connection.LinkedAccount
import vault.medialibrary.connection.LinkedAccountRepository
import vault.medialibrary.connection.provider.indexByProvider
import vault.medialibrary.connection.resolveConnection
import vault.medialibrary.jooq.enums.ServiceProvider

/** Only these fields can enter the identification tool response. */
class SourceEvidence(
    val filename: String,
    @get:JsonProperty("original_filename")
    val originalFilename: String?,
    val files: List<File>,
) {
    class File(
        val path: String,
        val bytes: Long,
    )
}

/** Evidence capability: fetches sanitized source metadata for media identification (no links or credentials). */
fun interface SourceDetailsReader {
    fun readDetails(connection: AuthorizedAccount, sourceId: String): SourceEvidence
}

/** Provider-specific implementation of [SourceDetailsReader], receiving an ownership- and generation-fenced connection. */
interface ProviderSourceDetailsReader {
    val provider: ServiceProvider

    fun readDetails(connection: LinkedAccount, sourceId: String): SourceEvidence
}

@Component
internal class RoutingSourceDetailsReader(
    private val connections: LinkedAccountRepository,
    readers: List<ProviderSourceDetailsReader>,
) : SourceDetailsReader {
    private val byProvider = indexByProvider(readers) { it.provider }

    override fun readDetails(connection: AuthorizedAccount, sourceId: String): SourceEvidence {
        val record = resolveConnection(connections, connection)
        val adapter = byProvider[record.provider] ?: throw ConnectionNotFoundException()
        return adapter.readDetails(record, sourceId)
    }
}
