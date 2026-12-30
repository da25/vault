package vault.medialibrary.connection.web

import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.Resource
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.connection.provider.AccountCardinality
import vault.medialibrary.connection.provider.ProviderCapability
import vault.medialibrary.connection.provider.ServiceCatalog
import vault.medialibrary.connection.provider.accountCardinality
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.web.Items
import java.net.URI
import java.time.Duration

private const val PROVIDERS_PATH = "/api/providers"
private const val SVG_MEDIA_TYPE = "image/svg+xml"
private val PROVIDERS_CACHE_CONTROL = CacheControl.maxAge(Duration.ofHours(1)).cachePublic()
private val LOGO_CACHE_CONTROL = CacheControl
    .maxAge(
        Duration.ofDays(30),
    ).cachePublic()
    .staleWhileRevalidate(Duration.ofDays(1))
private val SVG_CONTENT_TYPE = MediaType.parseMediaType(SVG_MEDIA_TYPE)

data class Provider(
    val id: ServiceProvider,
    val displayName: String,
    val logoUrl: URI,
    val capabilities: Set<ProviderCapability>,
    val accountCardinality: AccountCardinality = id.accountCardinality,
)

private fun ServiceProvider.describe(capabilities: Set<ProviderCapability>) = Provider(
    id = this,
    displayName = when (this) {
        ServiceProvider.real_debrid -> "Real-Debrid"
        ServiceProvider.simkl -> "Simkl"
    },
    logoUrl = URI.create("$PROVIDERS_PATH/$literal/logo"),
    capabilities = capabilities,
)

@RestController
@RequestMapping(PROVIDERS_PATH)
internal class ProviderController(private val services: ServiceCatalog) {
    @GetMapping(produces = [MediaType.APPLICATION_JSON_VALUE])
    fun listProviders(): ResponseEntity<Items<Provider>> = ResponseEntity
        .ok()
        .cacheControl(PROVIDERS_CACHE_CONTROL)
        .body(
            Items(
                ServiceProvider.entries.mapNotNull { provider ->
                    services.capabilities(provider).takeIf { it.isNotEmpty() }?.let { provider.describe(it) }
                },
            ),
        )

    @GetMapping("/{provider}/logo", produces = [SVG_MEDIA_TYPE])
    fun logo(@PathVariable provider: ServiceProvider): ResponseEntity<Resource> {
        val resource = ClassPathResource("providers/${provider.literal}.svg")
        if (!resource.exists()) {
            return ResponseEntity.notFound().build()
        }
        return ResponseEntity
            .ok()
            .cacheControl(LOGO_CACHE_CONTROL)
            .contentType(SVG_CONTENT_TYPE)
            .body(resource)
    }
}
