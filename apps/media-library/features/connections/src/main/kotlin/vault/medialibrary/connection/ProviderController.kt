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

enum class ProviderAuthFlow {
    DEVICE_CODE,
}

data class Provider(
    val id: ServiceProvider,
    val displayName: String,
    val authFlow: ProviderAuthFlow,
    val logoUrl: URI,
)

fun ServiceProvider.toProvider(): Provider = when (this) {
    ServiceProvider.real_debrid -> Provider(
        id = this,
        displayName = "Real-Debrid",
        authFlow = ProviderAuthFlow.DEVICE_CODE,
        logoUrl = URI.create("/api/providers/${this.literal}/logo"),
    )
}

@RestController
@RequestMapping("/api/providers")
class ProviderController {
    @GetMapping(produces = [MediaType.APPLICATION_JSON_VALUE])
    fun listProviders(): Items<Provider> = Items(ServiceProvider.entries.map { it.toProvider() })

    @GetMapping("/{provider}/logo", produces = [SVG_MEDIA_TYPE])
    fun logo(@PathVariable provider: ServiceProvider): ResponseEntity<Resource> {
        val resource = ClassPathResource("providers/${provider.literal}.svg")
        if (!resource.exists()) {
            return ResponseEntity.notFound().build()
        }
        return ResponseEntity
            .ok()
            .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic())
            .contentType(MediaType.parseMediaType(SVG_MEDIA_TYPE))
            .body(resource)
    }

    private companion object {
        const val SVG_MEDIA_TYPE = "image/svg+xml"
    }
}
