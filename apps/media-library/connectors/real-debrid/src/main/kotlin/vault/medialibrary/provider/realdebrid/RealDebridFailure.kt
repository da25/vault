package vault.medialibrary.provider.realdebrid

import vault.medialibrary.provider.DebridProviderFailure

open class RealDebridFailure(message: String) : DebridProviderFailure(message)

class RealDebridAuthorizationRejected : RealDebridFailure("Real-Debrid rejected authorization")
