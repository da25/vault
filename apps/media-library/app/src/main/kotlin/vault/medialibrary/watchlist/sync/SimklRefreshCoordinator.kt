package vault.medialibrary.watchlist.sync

import com.google.common.cache.CacheBuilder
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.event.EventListener
import org.springframework.core.task.AsyncTaskExecutor
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent
import org.springframework.stereotype.Service
import org.springframework.transaction.event.TransactionalEventListener
import vault.medialibrary.connection.ConnectionReauthorizationRequiredException
import vault.medialibrary.http.toSecondsCeiling
import vault.medialibrary.identity.AppPrincipal
import vault.medialibrary.simkl.SimklRateLimitException
import vault.medialibrary.watchlist.WatchlistRefresh
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

data class SimklLinked(val userId: UUID)

private val logger = KotlinLogging.logger {}

@Service
class SimklRefreshCoordinator(
    private val repository: WatchStatusRepository,
    private val sync: SimklWatchRefresh,
    @Qualifier("applicationTaskExecutor")
    private val executor: AsyncTaskExecutor,
    private val clock: Clock,
) {
    private val running = ConcurrentHashMap<UUID, CompletableFuture<WatchlistRefresh>>()
    private val retryAt = CacheBuilder.newBuilder().expireAfterWrite(Duration.ofHours(25)).build<UUID, Instant>()

    @EventListener
    fun signedIn(event: InteractiveAuthenticationSuccessEvent) {
        val user = event.authentication.principal as? AppPrincipal ?: return
        startInBackground(user.userId)
    }

    @TransactionalEventListener
    fun linked(event: SimklLinked) {
        startInBackground(event.userId, force = true)
    }

    private fun startInBackground(userId: UUID, force: Boolean = false) {
        // Even task rejection must not turn successful authentication into a failed login.
        runCatching { refreshAsync(userId, force) }
            .onFailure { logger.warn { "Could not schedule watchlist refresh" } }
    }

    fun refreshAsync(userId: UUID, force: Boolean = false): CompletableFuture<WatchlistRefresh> {
        val job = running.computeIfAbsent(userId) {
            executor.submitCompletable<WatchlistRefresh> {
                val account =
                    repository.watchlistAccount(userId) ?: return@submitCompletable WatchlistRefresh(null, null)
                if (account.reconnectRequired) {
                    throw ConnectionReauthorizationRequiredException()
                }
                if (!force && sync.isFresh(account.lastCheckedAt)) {
                    return@submitCompletable account.snapshot()
                }
                val remaining = retryAt.getIfPresent(account.id)?.let { Duration.between(clock.instant(), it) }
                if (remaining != null && remaining.isPositive) {
                    throw SimklRateLimitException("Simkl rate limit reached", remaining.toSecondsCeiling())
                }
                try {
                    sync.refresh(userId, force) ?: throw ConnectionReauthorizationRequiredException()
                    retryAt.invalidate(account.id)
                    val current = repository.watchlistAccount(userId)
                    if (current?.reconnectRequired == true) {
                        throw ConnectionReauthorizationRequiredException()
                    }
                    current?.snapshot() ?: WatchlistRefresh(null, null)
                } catch (ex: SimklRateLimitException) {
                    retryAt.put(account.id, clock.instant().plusSeconds(ex.retryAfterSeconds ?: 60))
                    throw ex
                }
            }
        }
        // A fast task can already be complete. Register cleanup only after map insertion.
        // Cancellation of a single HTTP response must not cancel shared cleanup.
        return job
            .whenComplete { _, error ->
                if (running.remove(userId, job) && error != null) {
                    logger.warn { "Watchlist refresh failed (${(error.cause ?: error).javaClass.simpleName})" }
                }
            }.copy()
    }
}

private fun WatchlistAccount.snapshot() = WatchlistRefresh(revision, lastCheckedAt?.toInstant())
