package vault.medialibrary.provider.realdebrid

open class ProviderFailure(message: String) : RuntimeException(message)

class ProviderAuthorizationRejected : ProviderFailure("Real-Debrid rejected authorization")
