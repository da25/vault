package vault.medialibrary.identification

// A read model, never an execution scheduler. Interrupted work is derived from expired/superseded leases.
enum class IdentificationStatus { NOT_ATTEMPTED, IN_PROGRESS, IDENTIFIED, UNRESOLVED, FAILED, INTERRUPTED }
