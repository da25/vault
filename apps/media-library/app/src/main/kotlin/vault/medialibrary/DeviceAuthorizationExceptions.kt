package vault.medialibrary

class DeviceAuthorizationExpiredException(message: String) : RuntimeException(message)

class DeviceAuthorizationConflictException(message: String = "Device authorization attempt changed; retry") :
    RuntimeException(message)
