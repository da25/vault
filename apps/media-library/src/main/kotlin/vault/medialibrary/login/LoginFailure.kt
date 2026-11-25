package vault.medialibrary.login

class LoginExpired(message: String) : RuntimeException(message)
class LoginConflict(message: String = "Login attempt changed; retry") : RuntimeException(message)
