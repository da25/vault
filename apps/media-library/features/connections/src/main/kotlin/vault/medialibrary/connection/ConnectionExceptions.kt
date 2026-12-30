package vault.medialibrary.connection

import vault.medialibrary.jooq.enums.ServiceProvider

class ProviderNotConfiguredException : RuntimeException("This service is not configured on this installation")

class ConnectionNotFoundException : RuntimeException("Connection not found")

class ConnectionBusyException : RuntimeException("Connection credentials changed or are being refreshed; retry shortly")

class ConnectionReauthorizationRequiredException :
    RuntimeException("Service authorization was rejected; reconnect this account")

class ReconnectMismatchException : RuntimeException("Account changed or a different account was approved")

class AuthorizationNotFoundException(message: String = "Authorization expired or not found; start again") :
    RuntimeException(message)

class AccountLimitException : RuntimeException("An account is already linked. Reconnect it or disconnect it first.")

class UnsupportedProviderException(provider: ServiceProvider) : RuntimeException("Unsupported provider: $provider")
