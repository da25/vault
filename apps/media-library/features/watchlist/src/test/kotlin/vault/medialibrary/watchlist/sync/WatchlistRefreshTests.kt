package vault.medialibrary.watchlist.sync

import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.core.task.support.TaskExecutorAdapter
import vault.medialibrary.catalog.MovieCatalog
import vault.medialibrary.library.LibraryAvailability
import vault.medialibrary.simkl.SimklRateLimitException
import vault.medialibrary.simkl.SimklUnauthorizedException
import vault.medialibrary.simkl.SimklUpstreamException
import vault.medialibrary.simkl.catalog.SimklCatalogClient
import vault.medialibrary.simkl.catalog.SimklMovieDetail
import vault.medialibrary.simkl.sync.SimklActivities
import vault.medialibrary.simkl.sync.SimklCredentials
import vault.medialibrary.simkl.sync.SimklMovieListItem
import vault.medialibrary.simkl.sync.SimklMovieStatus
import vault.medialibrary.simkl.sync.SimklSyncClient
import vault.medialibrary.watchlist.WatchlistProperties
import vault.medialibrary.watchlist.WatchlistSort
import vault.medialibrary.watchlist.WatchlistState
import vault.medialibrary.watchlist.enrichment.SimklMovieEnrichment
import vault.medialibrary.watchlist.query.WatchlistQueries
import vault.medialibrary.watchlist.query.WatchlistReader
import vault.medialibrary.watchlist.query.WatchlistRow
import vault.medialibrary.web.CursorPage
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith

internal class WatchlistRefreshTests {
    private val now = Instant.parse("2026-12-25T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val userId = UUID.randomUUID()
    private val accountId = UUID.randomUUID()
    private val queries = mockk<WatchlistQueries>()

    private val catalog = mockk<SimklCatalogClient>()
    private val client = mockk<SimklSyncClient>()
    private val connections = mockk<SimklAccountAccess>()
    private val repository = mockk<WatchStatusRepository>().apply {
        every { watchlistAccount(userId) } returns
            WatchlistAccount(accountId, lastCheckedAt = now.atOffset(ZoneOffset.UTC))
        every { lockForPublication(any(), any(), any()) } returns true
    }
    private val movieCatalog = mockk<MovieCatalog>()
    private val libraryLookup =
        mockk<LibraryAvailability>().apply {
            every { availableMovieIds(any(), any()) } returns emptySet()
        }
    private val sync = SimklWatchRefresh(
        WatchlistProperties(),
        client,
        connections,
        repository,
        SimklWatchPublisher(repository, movieCatalog, clock),
        clock,
    )
    private val enrichment =
        SimklMovieEnrichment(WatchlistProperties(), catalog, movieCatalog, queries, TaskExecutorAdapter { it.run() })
    private val service = WatchlistReader(queries, repository, libraryLookup)

    private val active =
        ActiveSimklConnection(
            connectionId = accountId,
            authorizationGeneration = UUID.randomUUID(),
            credentials = SimklCredentials("access-1"),
            displayName = "Dost",
        )

    private fun canonicalRow(
        mediaId: UUID = UUID.randomUUID(),
        simklId: Long = 1L,
        slug: String? = "movie",
        imdbId: String? = null,
        title: String = "Movie",
        year: Int? = 2025,
        backdropUrl: String? = null,
        posterUrl: String? = null,
        logoUrl: String? = null,
        youtubeTrailerKey: String? = null,
        runtimeMinutes: Int? = null,
        genres: List<String> = emptyList(),
        needsDetails: Boolean = false,
    ) = WatchlistRow(
        mediaId = mediaId,
        simklId = simklId,
        simklSlug = slug,
        imdbId = imdbId,
        title = title,
        year = year,
        backdropUrl = backdropUrl,
        posterUrl = posterUrl,
        logoUrl = logoUrl,
        youtubeTrailerKey = youtubeTrailerKey,
        runtimeMinutes = runtimeMinutes,
        genres = genres,
        needsDetails = needsDetails,
    )

    @Test
    fun `a conflicting movie preserves the sync cursor and existing membership while valid statuses update`() {
        val accepted = UUID.randomUUID()
        val first = SimklMovieListItem(1L, SimklMovieStatus.COMPLETED, "one", "tt1", "First", 2024, null, null)
        val second = first.copy(simklId = 2L, imdbId = "tt2")
        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState(accountId) } returns null
        every { client.fetchActivities(active.credentials) } returns SimklActivities("new", "new")
        every { client.fetchMovies(active.credentials) } returns listOf(first, second)
        every { movieCatalog.contributeBatch(any()) } returns listOf(null, accepted)
        justRun { repository.upsertWatchStatuses(accountId, any()) }
        justRun { repository.touchCheckedAt(accountId, any(), any()) }

        sync.refresh(userId)

        verify { repository.upsertWatchStatuses(accountId, match { it.single().mediaId == accepted }) }
        verify(exactly = 0) { repository.retainOnlySimklIds(any(), any()) }
        verify(exactly = 0) { repository.saveSyncState(any(), any(), any()) }
    }

    @Test
    fun `fresh sync state skips Simkl API even when activities all is null`() {
        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState(accountId) } returns
            WatchStatusSyncState(
                activity = null,
                lastCheckedAt = now.minusSeconds(10).atOffset(ZoneOffset.UTC),
            )
        every { queries.plannedMovies(accountId, WatchlistSort.RELEASED, "", null, 18) } returns
            CursorPage(items = emptyList(), nextCursor = null)

        sync.refresh(userId)
        val page = service.list(userId, WatchlistSort.RELEASED, "", null, 18)

        assertThat(page.state).isEqualTo(WatchlistState.PENDING)
        assertThat(page.items).isEmpty()
        verify(exactly = 0) { client.fetchActivities(any()) }
    }

    @Test
    fun `initial sync pulls full list and safely handles malformed Simkl image paths`() {
        val mediaId = UUID.randomUUID()
        val item =
            SimklMovieListItem(
                simklId = 42L,
                status = SimklMovieStatus.PLAN_TO_WATCH,
                slug = "bad slug with spaces",
                imdbId = "tt0000042",
                title = "Test Movie",
                year = 2025,
                posterPath = "bad poster path",
                addedAt = null,
            )
        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState(accountId) } returns null
        every { client.fetchActivities(active.credentials) } returns
            SimklActivities("2026-12-25T09:00:00Z", "2026-12-25T09:00:00Z")
        every { client.fetchMovies(active.credentials) } returns listOf(item)
        every { movieCatalog.contributeBatch(any()) } returns listOf(mediaId)
        justRun { repository.upsertWatchStatuses(accountId, any()) }
        every { repository.retainOnlySimklIds(accountId, setOf(42L)) } returns 0
        justRun { repository.saveSyncState(accountId, any(), any(), any()) }
        every { queries.plannedMovies(accountId, WatchlistSort.RELEASED, "", null, 18) } returns
            CursorPage(
                items =
                listOf(
                    canonicalRow(
                        mediaId = mediaId,
                        simklId = 42L,
                        slug = "bad slug with spaces",
                        imdbId = "tt0000042",
                        title = "Test Movie",
                        backdropUrl = "https://simkl.in/fanart/bad fanart path_mobile.webp",
                        logoUrl = "https://simkl.in/logos/bad logo path_w.avif",
                        needsDetails = false,
                    ),
                ),
                nextCursor = null,
            )

        sync.refresh(userId)
        val page = service.list(userId, WatchlistSort.RELEASED, "", null, 18)

        assertThat(page.items).hasSize(1)
        assertThat(page.items.first().backdropUrl).isNull()
        assertThat(page.items.first().logoUrl).isNull()
        assertThat(
            page.items
                .first()
                .providerUrl
                .toString(),
        ).isEqualTo("https://simkl.com/movies/42/")
    }

    @Test
    fun `incremental sync uses date_from, reconciles removals, and hydrates missing details resiliently`() {
        val mediaId1 = UUID.randomUUID()
        val item1 =
            SimklMovieListItem(1L, SimklMovieStatus.PLAN_TO_WATCH, "one", "tt1", "Movie One", 2024, null, null)
        val detail1 =
            SimklMovieDetail(
                simklId = 1L,
                slug = "one",
                imdbId = "tt1",
                fanartPath = "fanart1",
                logoPath = "logo1",
                youtubeTrailerKey = "yt1",
                runtimeMinutes = 120,
                genres = listOf("Drama"),
                director = "Dir",
            )

        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState(accountId) } returns
            WatchStatusSyncState(
                activity = SimklActivities("2026-12-24T00:00:00Z", "2026-12-24T00:00:00Z"),
                lastCheckedAt = now.minusSeconds(901).atOffset(ZoneOffset.UTC),
            )
        every { client.fetchActivities(active.credentials) } returns
            SimklActivities(
                "2026-12-25T09:00:00Z",
                "2026-12-25T09:00:00Z",
                completed = "2026-12-25T09:00:00Z",
                removed = "2026-12-25T08:00:00Z",
            )
        every { client.fetchMovies(active.credentials, dateFrom = "2026-12-24T00:00:00Z") } returns
            listOf(item1)
        every { client.trackedMovieIds(active.credentials) } returns setOf(1L, 2L)
        every { movieCatalog.contributeBatch(any()) } returns listOf(mediaId1)
        every { movieCatalog.contribute(any()) } returns mediaId1
        justRun { repository.upsertWatchStatuses(accountId, any()) }
        every { repository.retainOnlySimklIds(accountId, setOf(1L, 2L)) } returns 1
        justRun { repository.saveSyncState(accountId, any(), any(), any()) }
        val ids = setOf(mediaId1, UUID.randomUUID())
        every { queries.missingMovieDetails(userId, ids) } returns listOf(1L, 2L)
        every { catalog.fetchMovieDetail(1L) } returns detail1
        every { catalog.fetchMovieDetail(2L) } throws RuntimeException("transient detail error")

        sync.refresh(userId)
        assertThat(enrichment.enrich(userId, ids).join()).isEqualTo(1)
        verify { repository.retainOnlySimklIds(accountId, setOf(1L, 2L)) }
        verify(exactly = 1) { movieCatalog.contribute(any()) }
    }

    @Test
    fun `401 triggers force-refresh retry and marks reauth required if second attempt fails`() {
        val refreshed =
            ActiveSimklConnection(
                connectionId = active.connectionId,
                authorizationGeneration = active.authorizationGeneration,
                credentials = SimklCredentials("access-2"),
                displayName = "Dost",
            )
        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState(accountId) } returns null
        every { client.fetchActivities(active.credentials) } throws SimklUnauthorizedException()
        every { connections.getValidConnection(userId, rejected = active) } returns refreshed
        every { client.fetchActivities(refreshed.credentials) } throws SimklUnauthorizedException()
        justRun { connections.markReauthorizationRequired(userId, refreshed) }

        assertThat(sync.refresh(userId)).isNull()
        verify(exactly = 1) { connections.markReauthorizationRequired(userId, refreshed) }
    }

    @Test
    fun `list marks library membership by canonical movie ID even before enrichment`() {
        val mergedLibraryMediaId = UUID.randomUUID()
        val ownedMediaId = UUID.randomUUID()
        val unownedMediaId = UUID.randomUUID()
        every { queries.plannedMovies(accountId, WatchlistSort.RELEASED, "", null, 18) } returns
            CursorPage(
                items =
                listOf(
                    canonicalRow(mediaId = mergedLibraryMediaId, simklId = 10L, needsDetails = true),
                    canonicalRow(mediaId = ownedMediaId, simklId = 20L, imdbId = "tt0000020", needsDetails = false),
                    canonicalRow(mediaId = unownedMediaId, simklId = 30L, needsDetails = false),
                ),
                nextCursor = null,
            )
        every {
            libraryLookup.availableMovieIds(userId, setOf(mergedLibraryMediaId, ownedMediaId, unownedMediaId))
        } returns setOf(mergedLibraryMediaId, ownedMediaId)

        val page = service.list(userId, WatchlistSort.RELEASED, "", null, 18)

        verify(exactly = 0) { catalog.fetchMovieDetail(any()) }
        assertThat(page.items.first().needsDetails).isTrue()
        assertThat(page.items).hasSize(3)
        assertThat(page.items.map { it.inLibrary }).containsExactly(true, true, false)
        assertThat(page.items[0].id).isEqualTo(mergedLibraryMediaId)
        assertThat(page.items[1].id).isEqualTo(ownedMediaId)
        assertThat(page.items[2].id).isEqualTo(unownedMediaId)
    }

    @Test
    fun `simultaneous callers share work and manual refresh bypasses freshness`() {
        val queue = ArrayDeque<Runnable>()
        val coordinator =
            SimklRefreshCoordinator(repository, sync, TaskExecutorAdapter { queue.add(it) }, clock)
        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState(accountId) } returns
            WatchStatusSyncState(SimklActivities("all", "movies"), now.atOffset(ZoneOffset.UTC))
        every { client.fetchActivities(active.credentials) } returns SimklActivities("all", "movies")
        justRun { repository.touchCheckedAt(accountId, any(), any()) }

        val first = coordinator.refreshAsync(userId, force = true)
        val second = coordinator.refreshAsync(userId)
        assertThat(queue).hasSize(1)
        queue.removeFirst().run()
        first.join()
        second.join()
        verify(exactly = 1) { client.fetchActivities(any()) }
        verify(exactly = 1) { repository.touchCheckedAt(accountId, any(), any()) }
        verify(exactly = 0) { client.fetchMovies(any(), any()) }
    }

    @Test
    fun `a cancelled caller cannot strand a completed job and prevent future refreshes`() {
        val queue = ArrayDeque<Runnable>()
        val coordinator = SimklRefreshCoordinator(repository, sync, TaskExecutorAdapter { queue.add(it) }, clock)
        every { repository.watchlistAccount(userId) } returns null
        val abandoned = coordinator.refreshAsync(userId)
        abandoned.cancel(false)
        queue.removeFirst().run()
        val retry = coordinator.refreshAsync(userId)
        assertThat(queue).hasSize(1)
        queue.removeFirst().run()
        assertThat(retry.isDone).isTrue()
        verify(exactly = 2) { repository.watchlistAccount(userId) }
    }

    @Test
    fun `manual refresh still respects provider retry after`() {
        val coordinator = SimklRefreshCoordinator(repository, sync, TaskExecutorAdapter { it.run() }, clock)
        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState(accountId) } returns null
        every { client.fetchActivities(any()) } throws SimklRateLimitException("slow down", 120)
        repeat(2) {
            assertThat(coordinator.refreshAsync(userId, force = true)).isCompletedExceptionally()
        }
        verify(exactly = 1) { client.fetchActivities(any()) }
        verify(exactly = 0) { repository.touchCheckedAt(any(), any(), any()) }
    }

    @Test
    fun `failed initial sync does not mark an empty list as successfully checked`() {
        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState(accountId) } returns null
        every { client.fetchActivities(any()) } throws SimklUpstreamException("missing")
        assertFailsWith<SimklUpstreamException> { sync.refresh(userId) }
        verify(exactly = 0) { repository.touchCheckedAt(any(), any(), any()) }
        verify(exactly = 0) { repository.saveSyncState(any(), any(), any()) }
    }

    @Test
    fun `only status changes request a delta and only removals reconcile membership`() {
        val old = "2026-12-24T10:00:00Z"
        val next = "2026-12-25T09:00:00Z"
        val previous = SimklActivities(old, old)
        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState(accountId) } returns WatchStatusSyncState(previous, null)
        every { client.fetchActivities(any()) } returnsMany listOf(
            SimklActivities(next, next),
            SimklActivities(next, next, planned = next),
            SimklActivities(next, next, removed = next),
            SimklActivities(old, old, removed = old),
        )
        justRun { repository.saveSyncState(accountId, any(), any(), any()) }
        every { client.fetchMovies(active.credentials, old) } returns emptyList()
        every { client.trackedMovieIds(any()) } returns emptySet()
        every { repository.retainOnlySimklIds(accountId, emptySet()) } returns 1
        sync.refresh(userId)
        verify(exactly = 0) { client.fetchMovies(any(), any()) }
        sync.refresh(userId)
        verify(exactly = 0) { client.trackedMovieIds(any()) }
        sync.refresh(userId)
        assertFailsWith<SimklUpstreamException> { sync.refresh(userId) }
        verify(exactly = 1) { client.fetchMovies(active.credentials, old) }
        verify(exactly = 1) { repository.retainOnlySimklIds(accountId, emptySet()) }
        verify(exactly = 3) { repository.saveSyncState(accountId, any(), any(), any()) }
    }

    @Test
    fun `overlapping requests share one running refresh and saved movies remain readable during outage`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState(accountId) } returns null
        every { client.fetchActivities(any()) } answers {
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            throw SimklUpstreamException("unavailable")
        }
        every { queries.plannedMovies(accountId, WatchlistSort.RELEASED, "", null, 18) } returns
            CursorPage(listOf(canonicalRow()), null)
        Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            val coordinator = SimklRefreshCoordinator(repository, sync, TaskExecutorAdapter(executor), clock)
            val first = coordinator.refreshAsync(userId, true)
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue()
            val second = coordinator.refreshAsync(userId, true)
            assertThat(service.list(userId, WatchlistSort.RELEASED, "", null, 18).items).hasSize(1)
            release.countDown()
            for (job in listOf(first, second)) {
                assertThat(job)
                    .failsWithin(5, TimeUnit.SECONDS)
                    .withThrowableOfType(ExecutionException::class.java)
                    .withCauseInstanceOf(SimklUpstreamException::class.java)
            }
            assertThat(service.list(userId, WatchlistSort.RELEASED, "", null, 18).items).hasSize(1)
            verify(exactly = 1) { client.fetchActivities(any()) }
            verify(exactly = 0) { repository.retainOnlySimklIds(any(), any()) }
        }
    }

    @Test
    fun `daily limit only blocks its own account until the retry deadline`() {
        val time = mockk<Clock>()
        every { time.instant() } returns now
        val worker = mockk<SimklWatchRefresh>()
        val coordinator = SimklRefreshCoordinator(repository, worker, TaskExecutorAdapter { it.run() }, time)
        val other = UUID.randomUUID()
        every { repository.watchlistAccount(other) } returns WatchlistAccount(UUID.randomUUID(), lastCheckedAt = null)
        every { worker.refresh(other, true) } returns active
        every { worker.refresh(userId, true) } throws SimklRateLimitException("slow down", 120) andThen active
        assertThat(coordinator.refreshAsync(userId, true)).isCompletedExceptionally()
        coordinator.refreshAsync(other, true).join()
        every { time.instant() } returns now.plusSeconds(119)
        assertThat(coordinator.refreshAsync(userId, true)).isCompletedExceptionally()
        every { time.instant() } returns now.plusSeconds(120)
        coordinator.refreshAsync(userId, true).join()
        verify(exactly = 2) { worker.refresh(userId, true) }
    }

    @Test
    fun `overlapping detail requests share a lookup and missing movies have a cooldown`() {
        val queue = mutableListOf<Runnable>()
        val loader =
            SimklMovieEnrichment(
                WatchlistProperties(),
                catalog,
                movieCatalog,
                queries,
                TaskExecutorAdapter { queue.add(it) },
            )
        val ids = setOf(UUID.randomUUID())
        every { queries.missingMovieDetails(userId, ids) } returns listOf(10L)
        every { catalog.fetchMovieDetail(10L) } returns null
        val first = loader.enrich(userId, ids)
        val second = loader.enrich(userId, ids)
        queue.removeFirst().run()
        assertThat(queue).isEmpty()
        assertThat(first.join()).isZero()
        assertThat(second.join()).isZero()
        val later = loader.enrich(userId, ids)
        queue.removeFirst().run()
        assertThat(later.join()).isZero()
        verify(exactly = 1) { catalog.fetchMovieDetail(10L) }
    }
}
