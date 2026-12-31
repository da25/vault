package vault.medialibrary

import java.util.UUID

// Single-connection convenience belongs in fixtures, not the production repository API.
internal fun InventoryScanRepository.request(userId: UUID, connectionId: UUID, policy: ScanPolicy): ScanRequest =
    currentRequest(userId, connectionId, policy)
