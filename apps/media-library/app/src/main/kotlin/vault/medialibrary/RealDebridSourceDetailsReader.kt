package vault.medialibrary.integrations.realdebrid

import org.springframework.stereotype.Component
import vault.medialibrary.connection.LinkedAccount
import vault.medialibrary.identification.evidence.ProviderSourceDetailsReader
import vault.medialibrary.identification.evidence.SourceEvidence
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.realdebrid.RealDebridAccess
import vault.medialibrary.realdebrid.client.RealDebridClient

@Component
internal class RealDebridSourceDetailsReader(
    private val access: RealDebridAccess,
    private val client: RealDebridClient,
) : ProviderSourceDetailsReader {
    override val provider: ServiceProvider = ServiceProvider.real_debrid

    override fun readDetails(connection: LinkedAccount, sourceId: String): SourceEvidence {
        val detail = access.authorized(connection) { token -> client.torrentInfo(token, sourceId) }
        return SourceEvidence(
            filename = detail.path("filename").asString(),
            originalFilename = detail.path("original_filename").takeIf { it.isString }?.asString(),
            files = detail.path("files").values().map { file ->
                SourceEvidence.File(file.path("path").asString(), file.path("bytes").asLong())
            },
        )
    }
}
