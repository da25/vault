package vault.medialibrary

import vault.medialibrary.inventory.InventoryRepository
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanRequest
import java.util.UUID

// Single-connection convenience belongs in fixtures, not the production repository API.
internal fun InventoryRepository.request(userId: UUID, connectionId: UUID, policy: ScanPolicy): ScanRequest =
    scanRequests(userId, setOf(connectionId), policy).single()
