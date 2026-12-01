package vault.medialibrary.realdebrid

import vault.medialibrary.DebridProviderFailure

open class RealDebridFailure(message: String) : DebridProviderFailure(message)

class RealDebridAuthorizationRejected : RealDebridFailure("Real-Debrid rejected authorization")
