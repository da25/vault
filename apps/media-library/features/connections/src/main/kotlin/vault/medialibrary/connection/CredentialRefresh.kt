package vault.medialibrary.connection

import vault.medialibrary.concurrency.releaseOnFailure

/** A lost claim may reuse a rotation, but never a different grant or the same rejected token. */
fun <T> LinkedAccountRepository.refreshOrReuse(
    account: LinkedAccount,
    unavailable: (LinkedAccount?) -> T,
    reuse: (LinkedAccount) -> T,
    refresh: (LinkedAccount) -> T,
): T {
    val claim = claimRefresh(account)
    if (claim != null) {
        return releaseOnFailure(release = { releaseRefresh(claim) }) { refresh(claim) }
    }
    val current = findOwned(account.userId, account.id)
    return when {
        current == null || current.reauthorizationRequired ||
            current.authorizationGeneration != account.authorizationGeneration -> unavailable(current)

        current.credentials.contentEquals(account.credentials) -> throw ConnectionBusyException()

        else -> reuse(current)
    }
}
