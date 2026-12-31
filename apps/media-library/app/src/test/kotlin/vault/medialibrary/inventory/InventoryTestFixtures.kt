package vault.medialibrary.inventory

import java.time.Duration
import java.util.UUID

fun testScanPolicy(
    pageSize: Int = 100,
    attemptTimeout: Duration = Duration.ofMinutes(10),
    totalTimeout: Duration = Duration.ofMinutes(30),
    heartbeatTimeout: Duration = Duration.ofSeconds(60),
    maxAttempts: Int = 1,
    cleanupTimeout: Duration = Duration.ofMinutes(2),
): ScanPolicy = ScanPolicy(
    pageSize = pageSize,
    attemptTimeout = attemptTimeout,
    totalTimeout = totalTimeout,
    heartbeatTimeout = heartbeatTimeout,
    maxAttempts = maxAttempts,
    cleanupTimeout = cleanupTimeout,
)

fun testScanRequest(
    userId: UUID = UUID.randomUUID(),
    connectionId: UUID = UUID.randomUUID(),
    authorizationGeneration: UUID = UUID.randomUUID(),
    policy: ScanPolicy = testScanPolicy(),
): ScanRequest = ScanRequest(
    userId = userId,
    connectionId = connectionId,
    authorizationGeneration = authorizationGeneration,
    policy = policy,
)

fun testScanScope(request: ScanRequest = testScanRequest(), epoch: Long = 1L): ScanScope =
    ScanScope(request = request, epoch = epoch)
