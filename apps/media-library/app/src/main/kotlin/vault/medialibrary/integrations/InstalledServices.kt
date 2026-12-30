package vault.medialibrary.integrations

import org.springframework.stereotype.Component
import vault.medialibrary.connection.authorization.ProviderAuthorizationHandler
import vault.medialibrary.connection.provider.ProviderCapability
import vault.medialibrary.connection.provider.ServiceCatalog
import vault.medialibrary.connection.provider.indexByProvider
import vault.medialibrary.identification.evidence.ProviderSourceDetailsReader
import vault.medialibrary.inventory.ProviderInventorySource
import vault.medialibrary.jooq.enums.ServiceProvider
import vault.medialibrary.playback.PlaybackSource
import vault.medialibrary.simkl.SimklProperties

@Component
class InstalledServices(
    inventories: List<ProviderInventorySource>,
    readers: List<ProviderSourceDetailsReader>,
    playback: List<PlaybackSource>,
    simkl: SimklProperties,
    authorizations: List<ProviderAuthorizationHandler>,
) : ServiceCatalog {
    override val inventoryServices = indexByProvider(inventories) { it.provider }.keys
    private val playbackServices = indexByProvider(playback) { it.provider }.keys
    private val watchlistProvider = ServiceProvider.simkl.takeIf { simkl.configured }

    init {
        val missing = inventoryServices - indexByProvider(readers) { it.provider }.keys
        check(missing.isEmpty()) { "Inventory providers without identification evidence: $missing" }
        val advertised = buildSet {
            addAll(this@InstalledServices.inventoryServices)
            addAll(this@InstalledServices.playbackServices)
            addAll(listOfNotNull(this@InstalledServices.watchlistProvider))
        }
        val unlinked = advertised - indexByProvider(authorizations) { it.provider }.keys
        check(unlinked.isEmpty()) { "Services without account authorization: $unlinked" }
    }

    override fun capabilities(provider: ServiceProvider) = buildSet {
        if (provider in inventoryServices) {
            add(ProviderCapability.INVENTORY)
        }
        if (provider in playbackServices) {
            add(ProviderCapability.PLAYBACK)
        }
        if (provider == watchlistProvider) {
            add(ProviderCapability.WATCHLIST)
        }
    }
}
