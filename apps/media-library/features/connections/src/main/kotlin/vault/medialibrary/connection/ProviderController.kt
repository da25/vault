package vault.medialibrary.connection

import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.Resource
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import vault.medialibrary.Items
import vault.medialibrary.jooq.enums.ServiceProvider
import java.net.URI
import java.time.Duration

private const val PROVIDERS_PATH = "/api/providers"
private const val SVG_MEDIA_TYPE = "image/svg+xml"
private val PROVIDERS_CACHE_CONTROL = CacheControl.maxAge(Duration.ofHours(1)).cachePublic()
private val LOGO_CACHE_CONTROL = CacheControl
    .maxAge(Duration.ofDays(30))
    .cachePublic()
    .staleWhileRevalidate(Duration.ofDays(1))
private val SVG_CONTENT_TYPE = MediaType.parseMediaType(SVG_MEDIA_TYPE)

enum class ProviderAuthFlow {
    DEVICE_CODE,
}

enum class ProviderCapability {
    INVENTORY,
    PLAYBACK,
    WATCHLIST,
}

data class Provider(
    val id: ServiceProvider,
    val displayName: String,
    val authFlow: ProviderAuthFlow,
    val logoUrl: URI,
    val capabilities: Set<ProviderCapability>,
)

fun ServiceProvider.toProvider(): Provider = when (this) {
    ServiceProvider.real_debrid -> Provider(
        id = this,
        displayName = "Real-Debrid",
        authFlow = ProviderAuthFlow.DEVICE_CODE,
        logoUrl = URI.create("$PROVIDERS_PATH/${this.literal}/logo"),
        capabilities = setOf(ProviderCapability.INVENTORY, ProviderCapability.PLAYBACK),
    )

    ServiceProvider.simkl -> Provider(
        id = this,
        displayName = "Simkl",
        authFlow = ProviderAuthFlow.DEVICE_CODE,
        logoUrl = URI.create("$PROVIDERS_PATH/${this.literal}/logo"),
        capabilities = setOf(ProviderCapability.WATCHLIST),
    )
}

@RestController
@RequestMapping(PROVIDERS_PATH)
class ProviderController {
    @GetMapping(produces = [MediaType.APPLICATION_JSON_VALUE])
    fun listProviders(): ResponseEntity<Items<Provider>> = ResponseEntity
        .ok()
        .cacheControl(PROVIDERS_CACHE_CONTROL)
        .body(Items(ServiceProvider.entries.map { it.toProvider() }))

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
