package vault.medialibrary

import org.springframework.stereotype.Component
import vault.medialibrary.jooq.enums.ServiceProvider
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
