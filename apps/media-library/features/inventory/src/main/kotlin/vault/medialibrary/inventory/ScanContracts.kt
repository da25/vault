package vault.medialibrary.inventory

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import org.hibernate.validator.constraints.time.DurationMin
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated
import vault.medialibrary.connection.AuthorizedAccount
import vault.medialibrary.connection.LinkedAccountId
import vault.medialibrary.connection.OwnerId
import java.time.Duration
import java.util.UUID

// Temporal's standard converter needs explicit creators, independently of Boot's HTTP mapper.
data class ScanRequest
@JsonCreator
constructor(
    @param:JsonProperty("userId")
    val userId: UUID,
    @param:JsonProperty("connectionId")
    val connectionId: UUID,
    @param:JsonProperty("authorizationGeneration")
    val authorizationGeneration: UUID,
    @param:JsonProperty("policy")
    val policy: ScanPolicy,
) {
    @get:JsonIgnore
    val connection: AuthorizedAccount
        get() = AuthorizedAccount(OwnerId(userId), LinkedAccountId(connectionId), authorizationGeneration)
}

@Validated
@ConfigurationProperties("app.inventory.scan")
data class ScanPolicy
@JsonCreator
constructor(
    @param:JsonProperty("pageSize")
    @get:Min(1)
    @get:Max(100)
    val pageSize: Int,
    @param:JsonProperty("attemptTimeout")
    @get:DurationMin(seconds = 30)
    val attemptTimeout: Duration,
    @param:JsonProperty("totalTimeout")
    @get:DurationMin(seconds = 30)
    val totalTimeout: Duration,
    @param:JsonProperty("heartbeatTimeout")
    @get:DurationMin(seconds = 1)
    val heartbeatTimeout: Duration,
    @param:JsonProperty("maxAttempts")
    @get:Min(1)
    val maxAttempts: Int,
    @param:JsonProperty("cleanupTimeout")
    @get:DurationMin(seconds = 45)
    val cleanupTimeout: Duration,
) {
    init {
        require(pageSize in 1..100)
        require(attemptTimeout >= Duration.ofSeconds(30) && totalTimeout >= attemptTimeout)
        require(heartbeatTimeout >= Duration.ofSeconds(1) && heartbeatTimeout < attemptTimeout)
        require(maxAttempts > 0)
        require(cleanupTimeout >= Duration.ofSeconds(45))
    }
}

data class ScanScope
@JsonCreator
constructor(
    @param:JsonProperty("request")
    val request: ScanRequest,
    @param:JsonProperty("epoch")
    val epoch: Long,
) {
    init {
        require(epoch > 0) { "ScanScope epoch must be positive" }
    }
}

sealed interface ScanStart {
    data class Published(val removed: Long) : ScanStart
}

data class ScanAttempt(
    val scope: ScanScope,
    val id: UUID,
    val number: Int,
) : ScanStart {
    init {
        require(number > 0) { "ScanAttempt number must be positive" }
    }
}

class StaleInventoryScanException : RuntimeException("Inventory scan no longer has write permission")

class UnstableInventoryException :
    RuntimeException("Provider inventory changed or repeated entries; retry the full scan")
