package vault.medialibrary.connection.provider

import vault.medialibrary.jooq.enums.ServiceProvider

enum class ProviderCapability {
    INVENTORY,
    PLAYBACK,
    WATCHLIST,
}

enum class AccountCardinality { SINGLE, MULTIPLE }

val ServiceProvider.accountCardinality: AccountCardinality
    get() = when (this) {
        ServiceProvider.simkl -> AccountCardinality.SINGLE
        ServiceProvider.real_debrid -> AccountCardinality.MULTIPLE
    }

interface ServiceCatalog {
    val inventoryServices: Set<ServiceProvider>
    fun capabilities(provider: ServiceProvider): Set<ProviderCapability>

    fun offers(capability: ProviderCapability): Boolean = ServiceProvider.entries.any { capability in capabilities(it) }
}
