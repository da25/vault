package vault.medialibrary.watchlist

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.UserLibraryLookup
import vault.medialibrary.simkl.SimklClient
import vault.medialibrary.simkl.SimklCredentials
import vault.medialibrary.simkl.SimklMovieDetail
import vault.medialibrary.simkl.SimklSettings
import vault.medialibrary.simkl.SimklUnauthorizedException
import vault.medialibrary.simkl.SimklWatchlistItem
import java.net.URI
import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val WSRV_SIMKL_BASE = "https://wsrv.nl/?url=https://simkl.in"
private const val SIMKL_LOGO_BASE = "https://simkl.in/logos"
private const val SIMKL_WEB_MOVIE_BASE = "https://simkl.com/movies"

private val logger = KotlinLogging.logger {}

enum class WatchlistSort { RECENT, RELEASED, TITLE }

data class WatchlistMedia(
    val id: String,
    val simklId: Long,
    val title: String,
    val year: Int?,
    val backdropUrl: URI?,
    val logoUrl: URI?,
    val youtubeTrailerKey: String?,
    val simklUrl: URI,
    val imdbId: String?,
    val tmdbId: Long?,
    val rating: Double?,
    val runtimeMinutes: Int?,
    val genres: List<String>,
    val libraryMediaId: UUID? = null,
)

data class WatchlistPage(
    val connected: Boolean,
    val accountName: String?,
    val items: List<WatchlistMedia>,
    val nextCursor: String?,
)

/**
 * Postgres-backed Simkl Plan to Watch service implementing Simkl's two-phase sync:
 * - Phase 1 (initial): pulls `/sync/all-items/movies/plantowatch` once into `simkl_watchlist_item`.
 * - Phase 2 (incremental): gates on `/sync/activities` (at most once per `activitiesCheckInterval`),
 *   pulls only the `?date_from=<last_activities_all>` delta when `movies.plantowatch` moves, and
 *   reconciles removals via `extended=simkl_ids_only` inside a single DB transaction.
 * - Serves sorted, searched, paginated slices directly from indexed Postgres queries.
 * - Lazily hydrates only cache-missed movies on the current page via Cloudflare-cached `/movies/{id}`
 *   (no `Authorization`, bounded concurrency) into shared `simkl_movie_cache`.
 */
@Service
class SimklWatchlistService(
    private val settings: SimklSettings,
    private val client: SimklClient,
    private val connections: SimklConnectionService,
    private val repository: SimklWatchlistRepository,
    private val libraryLookup: UserLibraryLookup,
    private val transactions: TransactionTemplate,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val accountLocks = ConcurrentHashMap<String, ReentrantLock>()
    private val detailSemaphore = Semaphore(settings.detailConcurrency.coerceAtLeast(1))

    fun list(userId: UUID, sort: WatchlistSort, search: String, cursor: String?, limit: Int): WatchlistPage {
        val active = connections.getValidConnection(userId)
            ?: return WatchlistPage(
                connected = false,
                accountName = null,
                items = emptyList(),
                nextCursor = null,
            )

        val synced = ensureSyncedWithRetry(userId, active)
        if (!synced) {
            return WatchlistPage(
                connected = false,
                accountName = null,
                items = emptyList(),
                nextCursor = null,
            )
        }

        val simklAccountId = active.credentials.simklAccountId
        val offset = cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val page = repository.queryPage(simklAccountId, sort, search, offset, limit)
        if (page.rows.isEmpty()) {
            return WatchlistPage(
                connected = true,
                accountName = active.displayName,
                items = emptyList(),
                nextCursor = null,
            )
        }

        val hydrated = hydrateMissingDetails(page.rows)
        val resolvedRows =
            page.rows.map { row ->
                val detail = row.detail ?: hydrated[row.item.simklId]
                row.item to detail
            }
        val tmdbIds = resolvedRows.mapNotNullTo(mutableSetOf()) { (item, detail) -> detail?.tmdbId ?: item.tmdbId }
        val imdbIds = resolvedRows.mapNotNullTo(mutableSetOf()) { (item, detail) -> detail?.imdbId ?: item.imdbId }
        val libraryMatches = libraryLookup.findMovies(userId, tmdbIds, imdbIds)
        val mediaItems =
            resolvedRows.map { (item, detail) ->
                val tmdbId = detail?.tmdbId ?: item.tmdbId
                val imdbId = detail?.imdbId ?: item.imdbId
                toWatchlistMedia(item, detail, libraryMatches.resolve(tmdbId, imdbId))
            }
        val nextCursor =
            if (page.hasMore) {
                (offset + page.rows.size).toString()
            } else {
                null
            }

        return WatchlistPage(
            connected = true,
            accountName = active.displayName,
            items = mediaItems,
            nextCursor = nextCursor,
        )
    }

    private fun ensureSyncedWithRetry(userId: UUID, initial: ActiveSimklConnection): Boolean = try {
        ensureSynced(initial.credentials)
        true
    } catch (_: SimklUnauthorizedException) {
        val refreshed = connections.getValidConnection(userId, forceRefresh = true) ?: return false
        try {
            ensureSynced(refreshed.credentials)
            true
        } catch (_: SimklUnauthorizedException) {
            connections.markReauthorizationRequired(userId, refreshed)
            false
        }
    }

    private fun ensureSynced(creds: SimklCredentials) {
        val accountId = creds.simklAccountId
        val now = clock.instant().atOffset(ZoneOffset.UTC)
        val state = repository.getSyncState(accountId)
        if (isFresh(state, now)) {
            return
        }

        val lock = accountLocks.computeIfAbsent(accountId) { ReentrantLock() }
        lock.withLock {
            val recheckNow = clock.instant().atOffset(ZoneOffset.UTC)
            val current = repository.getSyncState(accountId)
            if (isFresh(current, recheckNow)) {
                return
            }

            val activities = client.fetchActivities(creds)
            if (activities == null) {
                repository.touchCheckedAt(accountId, recheckNow)
                return
            }

            val isInitialSync = current?.lastReconciledAt == null
            val unchanged =
                !isInitialSync &&
                    activities.moviesPlanToWatch != null &&
                    activities.moviesPlanToWatch == current.lastMoviesPlanToWatch

            if (unchanged) {
                repository.touchCheckedAt(accountId, recheckNow)
                return
            }

            if (isInitialSync) {
                val pulled = client.fetchPlanToWatchMovies(creds)
                transactions.executeWithoutResult {
                    repository.upsertWatchlistItems(accountId, pulled)
                    repository.retainOnlySimklIds(accountId, pulled.map { it.simklId }.toSet())
                    repository.saveSyncState(
                        simklAccountId = accountId,
                        activitiesAll = activities.all,
                        moviesPlanToWatch = activities.moviesPlanToWatch,
                        checkedAt = recheckNow,
                        reconciledAt = recheckNow,
                    )
                }
                logger.atInfo {
                    message = "Initial Simkl sync completed"
                    payload = mapOf("accountId" to accountId, "movies" to pulled.size)
                }
            } else {
                val delta = client.fetchPlanToWatchMovies(creds, dateFrom = current.lastActivitiesAll)
                val activeIds = client.fetchPlanToWatchSimklIds(creds)
                var removed = 0
                transactions.executeWithoutResult {
                    repository.upsertWatchlistItems(accountId, delta)
                    removed = repository.retainOnlySimklIds(accountId, activeIds)
                    repository.saveSyncState(
                        simklAccountId = accountId,
                        activitiesAll = activities.all,
                        moviesPlanToWatch = activities.moviesPlanToWatch,
                        checkedAt = recheckNow,
                        reconciledAt = recheckNow,
                    )
                }
                logger.atInfo {
                    message = "Incremental Simkl sync completed"
                    payload = mapOf("accountId" to accountId, "upserted" to delta.size, "removed" to removed)
                }
            }
        }
    }

    private fun isFresh(state: SimklAccountSyncState?, now: OffsetDateTime): Boolean {
        val checkedAt = state?.lastCheckedAt ?: return false
        return now.isBefore(checkedAt.plus(settings.activitiesCheckInterval))
    }

    private fun hydrateMissingDetails(rows: List<WatchlistJoinedRow>): Map<Long, SimklMovieDetail> {
        val missing = rows.filter { it.detail == null }.map { it.item }
        if (missing.isEmpty()) {
            return emptyMap()
        }
        val fetched = mutableListOf<SimklMovieDetail>()
        Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            val futures =
                missing.map { item ->
                    executor.submit<SimklMovieDetail?> {
                        detailSemaphore.acquire()
                        try {
                            client.fetchMovieDetail(item.simklId)
                        } catch (ex: Exception) {
                            logger.atDebug {
                                message = "Simkl movie detail fetch failed"
                                payload = mapOf("simklId" to item.simklId, "errorType" to ex.javaClass.simpleName)
                            }
                            null
                        } finally {
                            detailSemaphore.release()
                        }
                    }
                }
            for (future in futures) {
                future.get()?.let { fetched.add(it) }
            }
        }
        if (fetched.isNotEmpty()) {
            repository.upsertMovieDetails(fetched)
        }
        return fetched.associateBy { it.simklId }
    }

    private fun toWatchlistMedia(
        item: SimklWatchlistItem,
        detail: SimklMovieDetail?,
        libraryMediaId: UUID?,
    ): WatchlistMedia {
        val slug = detail?.slug ?: item.slug
        val simklPath =
            if (slug.isNullOrBlank()) {
                "${item.simklId}/"
            } else {
                "${item.simklId}/$slug"
            }
        val fanart = detail?.fanartPath
        val poster = detail?.posterPath ?: item.posterPath
        val backdropUrl =
            when {
                !fanart.isNullOrBlank() -> parseUriOrNull("$WSRV_SIMKL_BASE/fanart/${fanart}_mobile.webp&q=90")
                !poster.isNullOrBlank() -> parseUriOrNull("$WSRV_SIMKL_BASE/posters/${poster}_w.webp&q=90")
                else -> null
            }
        val logoUrl = detail?.logoPath?.let { parseUriOrNull("$SIMKL_LOGO_BASE/${it}_w.avif") }
        val simklUrl =
            parseUriOrNull("$SIMKL_WEB_MOVIE_BASE/$simklPath")
                ?: URI.create("$SIMKL_WEB_MOVIE_BASE/${item.simklId}/")
        return WatchlistMedia(
            id = "simkl:${item.simklId}",
            simklId = item.simklId,
            title = item.title,
            year = item.year,
            backdropUrl = backdropUrl,
            logoUrl = logoUrl,
            youtubeTrailerKey = detail?.youtubeTrailerKey,
            simklUrl = simklUrl,
            imdbId = detail?.imdbId ?: item.imdbId,
            tmdbId = detail?.tmdbId ?: item.tmdbId,
            rating = detail?.rating,
            runtimeMinutes = detail?.runtimeMinutes,
            genres = detail?.genres ?: emptyList(),
            libraryMediaId = libraryMediaId,
        )
    }

    private fun parseUriOrNull(raw: String): URI? = runCatching { URI.create(raw) }.getOrNull()
}
