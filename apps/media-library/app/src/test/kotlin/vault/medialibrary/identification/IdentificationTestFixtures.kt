package vault.medialibrary.identification

import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.inventory.testScanScope
import java.time.Duration
import java.time.Instant
import java.util.UUID

fun testIdentificationPolicy(
    model: String = "synthetic-model",
    promptVersion: String = IDENTIFICATION_PROMPT_VERSION,
    batchSize: Int = 100,
    concurrency: Int = 4,
    toolCallLimit: Int = 16,
    attemptTimeout: Duration = Duration.ofMinutes(5),
    totalTimeout: Duration = Duration.ofMinutes(15),
    heartbeatTimeout: Duration = Duration.ofMinutes(2),
    maxAttempts: Int = 3,
): IdentificationPolicy = IdentificationPolicy(
    model = model,
    promptVersion = promptVersion,
    batchSize = batchSize,
    concurrency = concurrency,
    toolCallLimit = toolCallLimit,
    attemptTimeout = attemptTimeout,
    totalTimeout = totalTimeout,
    heartbeatTimeout = heartbeatTimeout,
    maxAttempts = maxAttempts,
)

fun testEntrySnapshot(
    scope: ScanScope = testScanScope(),
    entryId: UUID = UUID.randomUUID(),
    policy: IdentificationPolicy = testIdentificationPolicy(),
    sourceId: String = "source",
    name: String = "Synthetic title",
    hash: String = "synthetic-hash",
    sizeBytes: Long = 100L,
    leaseId: UUID = UUID.randomUUID(),
    deadline: Instant = Instant.now().plusSeconds(60),
): EntrySnapshot = EntrySnapshot(
    command = IdentificationCommand(scope, entryId, policy),
    sourceId = sourceId,
    name = name,
    hash = hash,
    sizeBytes = sizeBytes,
    leaseId = leaseId,
    deadline = deadline,
)
