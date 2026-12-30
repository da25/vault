package vault.medialibrary.connection.provider

import vault.medialibrary.jooq.enums.ServiceProvider

fun <T> indexByProvider(adapters: List<T>, providerOf: (T) -> ServiceProvider): Map<ServiceProvider, T> {
    val indexed = linkedMapOf<ServiceProvider, T>()
    for (adapter in adapters) {
        val key = providerOf(adapter)
        check(indexed.put(key, adapter) == null) { "Duplicate capability adapter registered for provider $key" }
    }
    return indexed
}
