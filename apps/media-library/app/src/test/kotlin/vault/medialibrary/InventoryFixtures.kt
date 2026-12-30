package vault.medialibrary

import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanRequest
import vault.medialibrary.inventory.persistence.InventoryScanRepository
import java.util.UUID

// Single-connection convenience belongs in fixtures, not the production repository API.
internal fun InventoryScanRepository.request(userId: UUID, connectionId: UUID, policy: ScanPolicy): ScanRequest =
    currentRequest(userId, connectionId, policy)
