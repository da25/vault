package vault.medialibrary.watchlist.simkl

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.CanonicalMediaStore
import vault.medialibrary.CanonicalMovieUpsert
import vault.medialibrary.DomainException
import vault.medialibrary.ExternalIdRef
import vault.medialibrary.MediaMetadataSources
import vault.medialibrary.PlaybackCheckin
import vault.medialibrary.UserLibraryLookup
import vault.medialibrary.WatchStatusMutation
import vault.medialibrary.WatchStatusUpdateResult
import vault.medialibrary.WatchStatusWriter
import vault.medialibrary.simkl.SimklClient
import vault.medialibrary.simkl.SimklMovieDetail
import vault.medialibrary.simkl.SimklMovieIds
import vault.medialibrary.simkl.SimklMovieListItem
import vault.medialibrary.simkl.SimklMovieStatus
import vault.medialibrary.simkl.SimklSettings
import vault.medialibrary.simkl.SimklUnauthorizedException
import vault.medialibrary.watchlist.WatchlistMedia
import vault.medialibrary.watchlist.WatchlistPage
import vault.medialibrary.watchlist.WatchlistProvider
import vault.medialibrary.watchlist.WatchlistSort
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

private const val SIMKL_FANART_BASE = "https://simkl.in/fanart"
private const val SIMKL_POSTER_BASE = "https://simkl.in/posters"
private const val SIMKL_LOGO_BASE = "https://simkl.in/logos"
private const val SIMKL_WEB_MOVIE_BASE = "https://simkl.com/movies"
internal const val SIMKL_METADATA_SCHEMA_VERSION = 1

private val logger = KotlinLogging.logger {}

/**
 * Postgres-backed Simkl watch-status service implementing two-phase incremental sync across all
 * movie statuses (`plan_to_watch`, `watched`, `dropped`) into Vault's canonical `media` catalog
 * and provider-agnostic `watch_status` / `watch_status_sync` tables.
 */
class SimklNotConnectedException :
    DomainException(HttpStatus.CONFLICT, "Connect Simkl in Accounts to update Watchlist and Watched status.")

class SimklMediaNotFoundException : DomainException(HttpStatus.NOT_FOUND, "Media not found")

@Service
class SimklWatchlistService(
    private val settings: SimklSettings,
    private val client: SimklClient,
    private val connections: SimklConnectionService,
    private val repository: SimklWatchlistRepository,
    private val canonicalMedia: CanonicalMediaStore,
    private val libraryLookup: UserLibraryLookup,
    private val transactions: TransactionTemplate,
    private val clock: Clock = Clock.systemUTC(),
) : WatchlistProvider,
    WatchStatusWriter,
    PlaybackCheckin {
    private val accountLocks = ConcurrentHashMap<UUID, ReentrantLock>()
    private val detailSemaphore = Semaphore(settings.detailConcurrency.coerceAtLeast(1))

    override fun list(userId: UUID, sort: WatchlistSort, search: String, cursor: String?, limit: Int): WatchlistPage {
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

        val accountId = active.connectionId
        val offset = cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val page = repository.queryPlanToWatchPage(accountId, sort, search, offset, limit)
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
                val pair = hydrated[row.simklId]
                val effectiveMediaId = pair?.first ?: row.mediaId
                Triple(row, effectiveMediaId, pair?.second)
            }
        val mediaIds = resolvedRows.mapTo(mutableSetOf()) { it.second }
        val ownedMediaIds = libraryLookup.findOwnedMediaIds(userId, mediaIds)
        val mediaItems =
            resolvedRows.map { (row, effectiveMediaId, detail) ->
                val libraryMediaId =
                    if (effectiveMediaId in ownedMediaIds) {
                        effectiveMediaId
                    } else {
                        null
                    }
                toWatchlistMedia(row, effectiveMediaId, detail, libraryMediaId)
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
        ensureSynced(initial)
        true
    } catch (_: SimklUnauthorizedException) {
        val refreshed = connections.getValidConnection(userId, forceRefresh = true) ?: return false
        try {
            ensureSynced(refreshed)
            true
        } catch (_: SimklUnauthorizedException) {
            connections.markReauthorizationRequired(userId, refreshed)
            false
        }
    }

    private fun ensureSynced(active: ActiveSimklConnection) {
        val accountId = active.connectionId
        val creds = active.credentials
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
                    activities.moviesAll != null &&
                    activities.moviesAll == current.moviesCursor

            if (unchanged) {
                repository.touchCheckedAt(accountId, recheckNow)
                return
            }

            if (isInitialSync) {
                val pulled = client.fetchAllMovies(creds)
                transactions.executeWithoutResult {
                    val statuses = pulled.map { item -> upsertCanonicalAndStatus(item) }
                    repository.upsertWatchStatuses(accountId, statuses)
                    repository.retainOnlySimklIds(accountId, pulled.map { it.simklId }.toSet())
                    repository.saveSyncState(
                        accountId = accountId,
                        remoteCursor = activities.all,
                        moviesCursor = activities.moviesAll,
                        checkedAt = recheckNow,
                        reconciledAt = recheckNow,
                    )
                }
                logger.atInfo {
                    message = "Initial Simkl multi-status sync completed"
                    payload = mapOf("accountId" to accountId, "movies" to pulled.size)
                }
            } else {
                val delta = client.fetchAllMovies(creds, dateFrom = current.remoteCursor)
                val activeIds = client.fetchAllMovieSimklIds(creds)
                var removed = 0
                transactions.executeWithoutResult {
                    val statuses = delta.map { item -> upsertCanonicalAndStatus(item) }
                    repository.upsertWatchStatuses(accountId, statuses)
                    removed = repository.retainOnlySimklIds(accountId, activeIds)
                    repository.saveSyncState(
                        accountId = accountId,
                        remoteCursor = activities.all,
                        moviesCursor = activities.moviesAll,
                        checkedAt = recheckNow,
                        reconciledAt = recheckNow,
                    )
                }
                logger.atInfo {
                    message = "Incremental Simkl multi-status sync completed"
                    payload = mapOf("accountId" to accountId, "upserted" to delta.size, "removed" to removed)
                }
            }
        }
    }

    private fun upsertCanonicalAndStatus(item: SimklMovieListItem): WatchStatusUpsert {
        val externalIds =
            buildList {
                add(ExternalIdRef(MediaMetadataSources.SIMKL, item.simklId.toString(), item.slug))
                item.tmdbId?.let { add(ExternalIdRef(MediaMetadataSources.TMDB, it.toString())) }
                item.imdbId?.takeIf { it.isNotBlank() }?.let { add(ExternalIdRef(MediaMetadataSources.IMDB, it)) }
            }
        val mediaId =
            canonicalMedia.upsertMovie(
                CanonicalMovieUpsert(
                    source = MediaMetadataSources.SIMKL,
                    externalIds = externalIds,
                    title = item.title,
                    year = item.year,
                    posterUrl = item.posterPath?.takeIf { it.isNotBlank() }?.let { "$SIMKL_POSTER_BASE/${it}_w.webp" },
                    authoritativeCoreFields = false,
                ),
            )
        val statusValue =
            when (item.status) {
                SimklMovieStatus.PLAN_TO_WATCH -> STATUS_PLAN_TO_WATCH
                SimklMovieStatus.WATCHED -> STATUS_WATCHED
                SimklMovieStatus.DROPPED -> STATUS_DROPPED
            }
        return WatchStatusUpsert(
            mediaId = mediaId,
            status = statusValue,
            addedAt = item.addedAt,
            watchedAt = item.watchedAt,
        )
    }

    private fun isFresh(state: WatchStatusSyncState?, now: OffsetDateTime): Boolean {
        val checkedAt = state?.lastCheckedAt ?: return false
        return now.isBefore(checkedAt.plus(settings.activitiesCheckInterval))
    }

    private fun hydrateMissingDetails(rows: List<WatchlistCanonicalRow>): Map<Long, Pair<UUID, SimklMovieDetail>> {
        val missing = rows.filter { !it.simklHydrated }
        if (missing.isEmpty()) {
            return emptyMap()
        }
        val fetched = mutableListOf<SimklMovieDetail>()
        Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            val futures =
                missing.map { row ->
                    executor.submit<SimklMovieDetail?> {
                        detailSemaphore.acquire()
                        try {
                            client.fetchMovieDetail(row.simklId)
                        } catch (ex: Exception) {
                            logger.atDebug {
                                message = "Simkl movie detail fetch failed"
                                payload = mapOf("simklId" to row.simklId, "errorType" to ex.javaClass.simpleName)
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
        val result = linkedMapOf<Long, Pair<UUID, SimklMovieDetail>>()
        for (detail in fetched) {
            val externalIds =
                buildList {
                    add(ExternalIdRef(MediaMetadataSources.SIMKL, detail.simklId.toString(), detail.slug))
                    detail.tmdbId?.let { add(ExternalIdRef(MediaMetadataSources.TMDB, it.toString())) }
                    detail.imdbId?.takeIf { it.isNotBlank() }?.let { add(ExternalIdRef(MediaMetadataSources.IMDB, it)) }
                }
            val resolvedId =
                canonicalMedia.upsertMovie(
                    CanonicalMovieUpsert(
                        source = MediaMetadataSources.SIMKL,
                        externalIds = externalIds,
                        releasedDate = detail.releasedDate,
                        runtimeMinutes = detail.runtimeMinutes,
                        director = detail.director,
                        genres = detail.genres,
                        overview = detail.overview,
                        originalLanguage = detail.originalLanguage,
                        country = detail.country,
                        certification = detail.certification,
                        backdropUrl =
                        detail.fanartPath
                            ?.takeIf { it.isNotBlank() }
                            ?.let { "$SIMKL_FANART_BASE/${it}_mobile.webp" },
                        posterUrl =
                        detail.posterPath
                            ?.takeIf { it.isNotBlank() }
                            ?.let { "$SIMKL_POSTER_BASE/${it}_w.webp" },
                        logoUrl = detail.logoPath?.takeIf { it.isNotBlank() }?.let { "$SIMKL_LOGO_BASE/${it}_w.avif" },
                        youtubeTrailerKey = detail.youtubeTrailerKey,
                        authoritativeCoreFields = false,
                        schemaVersion = SIMKL_METADATA_SCHEMA_VERSION,
                    ),
                )
            result[detail.simklId] = resolvedId to detail
        }
        return result
    }

    override fun updateMovieStatus(userId: UUID, mediaId: UUID, status: WatchStatusMutation): WatchStatusUpdateResult {
        val active = connections.getValidConnection(userId) ?: throw SimklNotConnectedException()
        val ids = repository.findExternalIds(mediaId) ?: throw SimklMediaNotFoundException()
        if (!ids.hasAny()) {
            throw SimklMediaNotFoundException()
        }
        val now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)
        executeAuthorizedWrite(userId, active) { creds ->
            when (status) {
                WatchStatusMutation.PLAN_TO_WATCH -> client.addMovieToWatchlist(creds, ids)
                WatchStatusMutation.WATCHED -> client.markMovieWatched(creds, ids, now)
                WatchStatusMutation.REMOVED -> client.removeMovieFromLists(creds, ids)
            }
        }
        when (status) {
            WatchStatusMutation.PLAN_TO_WATCH -> {
                repository.upsertSingleWatchStatus(
                    accountId = active.connectionId,
                    mediaId = mediaId,
                    status = STATUS_PLAN_TO_WATCH,
                    addedAt = now,
                    watchedAt = null,
                )
                return WatchStatusUpdateResult(status = WatchStatusMutation.PLAN_TO_WATCH, watchedAt = null)
            }

            WatchStatusMutation.WATCHED -> {
                repository.upsertSingleWatchStatus(
                    accountId = active.connectionId,
                    mediaId = mediaId,
                    status = STATUS_WATCHED,
                    addedAt = now,
                    watchedAt = now,
                )
                return WatchStatusUpdateResult(status = WatchStatusMutation.WATCHED, watchedAt = now)
            }

            WatchStatusMutation.REMOVED -> {
                repository.deleteSingleWatchStatus(active.connectionId, mediaId)
                return WatchStatusUpdateResult(status = WatchStatusMutation.REMOVED, watchedAt = null)
            }
        }
    }

    override fun recordMovieCheckin(userId: UUID, mediaId: UUID) {
        Thread.startVirtualThread {
            runCatching {
                val active = connections.getValidConnection(userId) ?: return@runCatching
                val ids = repository.findExternalIds(mediaId) ?: return@runCatching
                if (!ids.hasAny()) {
                    return@runCatching
                }
                executeAuthorizedWrite(userId, active) { creds ->
                    client.checkinMovie(creds, ids)
                }
            }.onFailure { ex ->
                logger.atDebug {
                    message = "Silent Simkl check-in skipped"
                    cause = ex
                    payload = mapOf("mediaId" to mediaId)
                }
            }
        }
    }

    private fun executeAuthorizedWrite(
        userId: UUID,
        initial: ActiveSimklConnection,
        write: (vault.medialibrary.simkl.SimklCredentials) -> Unit,
    ) {
        try {
            write(initial.credentials)
        } catch (_: SimklUnauthorizedException) {
            val refreshed =
                connections.getValidConnection(userId, forceRefresh = true) ?: throw SimklNotConnectedException()
            try {
                write(refreshed.credentials)
            } catch (_: SimklUnauthorizedException) {
                connections.markReauthorizationRequired(userId, refreshed)
                throw SimklNotConnectedException()
            }
        }
    }

    private fun toWatchlistMedia(
        row: WatchlistCanonicalRow,
        effectiveMediaId: UUID,
        detail: SimklMovieDetail?,
        libraryMediaId: UUID?,
    ): WatchlistMedia {
        val slug = detail?.slug ?: row.simklSlug
        val simklPath =
            if (slug.isNullOrBlank()) {
                "${row.simklId}/"
            } else {
                "${row.simklId}/$slug"
            }
        val backdropRaw =
            row.backdropUrl
                ?: detail?.fanartPath?.takeIf { it.isNotBlank() }?.let { "$SIMKL_FANART_BASE/${it}_mobile.webp" }
                ?: row.posterUrl
                ?: detail?.posterPath?.takeIf { it.isNotBlank() }?.let { "$SIMKL_POSTER_BASE/${it}_w.webp" }
        val logoRaw =
            row.logoUrl
                ?: detail?.logoPath?.takeIf { it.isNotBlank() }?.let { "$SIMKL_LOGO_BASE/${it}_w.avif" }
        val simklUrl =
            parseUriOrNull("$SIMKL_WEB_MOVIE_BASE/$simklPath")
                ?: URI.create("$SIMKL_WEB_MOVIE_BASE/${row.simklId}/")
        return WatchlistMedia(
            id = "simkl:${row.simklId}",
            mediaId = effectiveMediaId,
            simklId = row.simklId,
            title = row.title,
            year = row.year,
            releasedDate = detail?.releasedDate ?: row.releasedDate,
            backdropUrl = backdropRaw?.let(::parseUriOrNull),
            logoUrl = logoRaw?.let(::parseUriOrNull),
            youtubeTrailerKey = row.youtubeTrailerKey ?: detail?.youtubeTrailerKey,
            simklUrl = simklUrl,
            imdbId = detail?.imdbId ?: row.imdbId,
            tmdbId = detail?.tmdbId ?: row.tmdbId,
            runtimeMinutes = detail?.runtimeMinutes ?: row.runtimeMinutes,
            genres = detail?.genres?.takeIf { it.isNotEmpty() } ?: row.genres,
            libraryMediaId = libraryMediaId,
        )
    }

    private fun parseUriOrNull(raw: String): URI? = runCatching { URI.create(raw) }.getOrNull()
}
