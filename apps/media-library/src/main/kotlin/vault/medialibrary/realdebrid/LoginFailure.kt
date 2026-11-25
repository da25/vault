package vault.medialibrary.realdebrid

class LoginExpired(message: String) : RuntimeException(message)
class LoginConflict(message: String = "Login attempt changed; retry") : RuntimeException(message)
class ProviderFailure(message: String) : RuntimeException(message)
