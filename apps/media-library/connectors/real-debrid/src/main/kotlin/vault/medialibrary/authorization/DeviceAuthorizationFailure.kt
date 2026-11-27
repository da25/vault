package vault.medialibrary.authorization

import org.springframework.http.HttpStatus
import vault.medialibrary.DomainException

class DeviceAuthorizationExpired(message: String) : DomainException(HttpStatus.GONE, message)

class DeviceAuthorizationConflict(message: String = "Device authorization attempt changed; retry") :
    DomainException(HttpStatus.CONFLICT, message)
