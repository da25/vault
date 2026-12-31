package vault.medialibrary.concurrency

/** Release a claimed lease on failure. Keep any cleanup exception attached to the original error. */
inline fun <T> releaseOnFailure(release: () -> Unit, block: () -> T): T = try {
    block()
} catch (error: Exception) {
    try {
        release()
    } catch (cleanup: Exception) {
        if (cleanup !== error) {
            error.addSuppressed(cleanup)
        }
    }
    throw error
}
