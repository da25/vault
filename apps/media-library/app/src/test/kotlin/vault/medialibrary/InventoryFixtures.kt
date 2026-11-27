package vault.medialibrary

import vault.medialibrary.connection.ConnectionNotFound
import vault.medialibrary.inventory.InventoryRepository
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanRequest
import java.util.UUID

// Single-connection convenience belongs in fixtures, not the production repository API.
internal fun InventoryRepository.request(userId: UUID, connectionId: UUID, policy: ScanPolicy): ScanRequest =
    allScanRequests(userId, policy).firstOrNull { it.connectionId == connectionId } ?: throw ConnectionNotFound()
