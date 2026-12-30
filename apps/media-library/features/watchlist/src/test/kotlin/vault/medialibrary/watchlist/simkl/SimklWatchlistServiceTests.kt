package vault.medialibrary.watchlist.simkl

import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.CanonicalMediaStore
import vault.medialibrary.UserLibraryLookup
import vault.medialibrary.simkl.SimklActivities
import vault.medialibrary.simkl.SimklClient
import vault.medialibrary.simkl.SimklCredentials
import vault.medialibrary.simkl.SimklMovieDetail
import vault.medialibrary.simkl.SimklMovieListItem
import vault.medialibrary.simkl.SimklMovieStatus
import vault.medialibrary.simkl.SimklSettings
import vault.medialibrary.simkl.SimklUnauthorizedException
import vault.medialibrary.watchlist.WatchlistSort
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.function.Consumer

internal class SimklWatchlistServiceTests {
    private val now = Instant.parse("2026-12-25T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val userId = UUID.randomUUID()
    private val accountId = UUID.randomUUID()
    private val settings = SimklSettings(clientId = "cid")

    private val client = mockk<SimklClient>()
    private val connections = mockk<SimklConnectionService>()
    private val repository = mockk<SimklWatchlistRepository>()
    private val canonicalMedia = mockk<CanonicalMediaStore>()
    private val libraryLookup =
        mockk<UserLibraryLookup>().apply {
            every { findOwnedMediaIds(any(), any()) } returns emptySet()
        }
    private val transactions =
        mockk<TransactionTemplate>().apply {
            every { executeWithoutResult(any()) } answers {
                firstArg<Consumer<TransactionStatus>>().accept(mockk(relaxed = true))
            }
        }
    private val service =
        SimklWatchlistService(
            settings,
            client,
            connections,
            repository,
            canonicalMedia,
            libraryLookup,
            transactions,
            clock,
        )

    private val active =
        ActiveSimklConnection(
            connectionId = accountId,
            authorizationGeneration = UUID.randomUUID(),
            credentials = SimklCredentials("access-1", "9343479"),
            displayName = "Dost",
        )

    private fun canonicalRow(
        mediaId: UUID = UUID.randomUUID(),
        simklId: Long = 1L,
        slug: String? = "movie",
        imdbId: String? = null,
        tmdbId: Long? = null,
        title: String = "Movie",
        year: Int? = 2025,
        backdropUrl: String? = null,
        posterUrl: String? = null,
        logoUrl: String? = null,
        youtubeTrailerKey: String? = null,
        runtimeMinutes: Int? = null,
        genres: List<String> = emptyList(),
        simklHydrated: Boolean = true,
    ) = WatchlistCanonicalRow(
        mediaId = mediaId,
        simklId = simklId,
        simklSlug = slug,
        imdbId = imdbId,
        tmdbId = tmdbId,
        title = title,
        year = year,
        releasedDate = null,
        backdropUrl = backdropUrl,
        posterUrl = posterUrl,
        logoUrl = logoUrl,
        youtubeTrailerKey = youtubeTrailerKey,
        runtimeMinutes = runtimeMinutes,
        genres = genres,
        simklHydrated = simklHydrated,
    )

    @Test
    fun `fresh sync state skips Simkl API even when activities all is null`() {
        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState(accountId) } returns
            WatchStatusSyncState(
                remoteCursor = null,
                moviesCursor = null,
                lastCheckedAt = now.minusSeconds(10).atOffset(ZoneOffset.UTC),
            )
        every { repository.queryPlanToWatchPage(accountId, WatchlistSort.RELEASED, "", 0, 18) } returns
            WatchlistQueryPage(rows = emptyList(), hasMore = false)

        val page = service.list(userId, WatchlistSort.RELEASED, "", null, 18)

        assertThat(page.connected).isTrue()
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
        every { client.fetchAllMovies(active.credentials) } returns listOf(item)
        every { canonicalMedia.upsertMovies(any()) } returns listOf(mediaId)
        justRun { repository.upsertWatchStatuses(accountId, any()) }
        every { repository.retainOnlySimklIds(accountId, setOf(42L)) } returns 0
        justRun { repository.saveSyncState(accountId, any(), any(), any(), any()) }
        every { repository.queryPlanToWatchPage(accountId, WatchlistSort.RELEASED, "", 0, 18) } returns
            WatchlistQueryPage(
                rows =
                listOf(
                    canonicalRow(
                        mediaId = mediaId,
                        simklId = 42L,
                        slug = "bad slug with spaces",
                        imdbId = "tt0000042",
                        title = "Test Movie",
                        backdropUrl = "https://simkl.in/fanart/bad fanart path_mobile.webp",
                        logoUrl = "https://simkl.in/logos/bad logo path_w.avif",
                        simklHydrated = true,
                    ),
                ),
                hasMore = false,
            )

        val page = service.list(userId, WatchlistSort.RELEASED, "", null, 18)

        assertThat(page.items).hasSize(1)
        assertThat(page.items.first().backdropUrl).isNull()
        assertThat(page.items.first().logoUrl).isNull()
        assertThat(
            page.items
                .first()
                .simklUrl
                .toString(),
        ).isEqualTo("https://simkl.com/movies/42/")
    }

    @Test
    fun `incremental sync uses date_from, reconciles removals, and hydrates missing details resiliently`() {
        val mediaId1 = UUID.randomUUID()
        val mediaId2 = UUID.randomUUID()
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
                remoteCursor = "2026-12-24T00:00:00Z",
                moviesCursor = "2026-12-24T00:00:00Z",
                lastCheckedAt = now.minusSeconds(120).atOffset(ZoneOffset.UTC),
                lastReconciledAt = now.minusSeconds(120).atOffset(ZoneOffset.UTC),
            )
        every { client.fetchActivities(active.credentials) } returns
            SimklActivities("2026-12-25T09:00:00Z", "2026-12-25T09:00:00Z")
        every { client.fetchAllMovies(active.credentials, dateFrom = "2026-12-24T00:00:00Z") } returns
            listOf(item1)
        every { client.fetchAllMovieSimklIds(active.credentials) } returns setOf(1L, 2L)
        every { canonicalMedia.upsertMovies(any()) } returns listOf(mediaId1)
        every { canonicalMedia.upsertMovie(any()) } returns mediaId1
        justRun { repository.upsertWatchStatuses(accountId, any()) }
        every { repository.retainOnlySimklIds(accountId, setOf(1L, 2L)) } returns 1
        justRun { repository.saveSyncState(accountId, any(), any(), any(), any()) }
        every { repository.queryPlanToWatchPage(accountId, WatchlistSort.RELEASED, "", 0, 18) } returns
            WatchlistQueryPage(
                rows =
                listOf(
                    canonicalRow(
                        mediaId = mediaId1,
                        simklId = 1L,
                        slug = "one",
                        title = "Movie One",
                        simklHydrated = false,
                    ),
                    canonicalRow(
                        mediaId = mediaId2,
                        simklId = 2L,
                        slug = "two",
                        title = "Movie Two",
                        simklHydrated = false,
                    ),
                ),
                hasMore = false,
            )
        every { client.fetchMovieDetail(1L) } returns detail1
        every { client.fetchMovieDetail(2L) } throws RuntimeException("transient detail error")

        val page = service.list(userId, WatchlistSort.RELEASED, "", null, 18)

        assertThat(page.connected).isTrue()
        assertThat(page.items).hasSize(2)
        assertThat(page.items[0].youtubeTrailerKey).isEqualTo("yt1")
        assertThat(page.items[1].youtubeTrailerKey).isNull()
        verify(exactly = 1) { canonicalMedia.upsertMovies(any()) }
        verify(exactly = 1) { canonicalMedia.upsertMovie(any()) }
    }

    @Test
    fun `401 triggers force-refresh retry and marks reauth required if second attempt fails`() {
        val refreshed =
            ActiveSimklConnection(
                connectionId = active.connectionId,
                authorizationGeneration = active.authorizationGeneration,
                credentials = SimklCredentials("access-2", "9343479"),
                displayName = "Dost",
            )
        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState(accountId) } returns null
        every { client.fetchActivities(active.credentials) } throws SimklUnauthorizedException()
        every { connections.getValidConnection(userId, forceRefresh = true) } returns refreshed
        every { client.fetchActivities(refreshed.credentials) } throws SimklUnauthorizedException()
        justRun { connections.markReauthorizationRequired(userId, refreshed) }

        val page = service.list(userId, WatchlistSort.RELEASED, "", null, 18)

        assertThat(page.connected).isFalse()
        verify(exactly = 1) { connections.markReauthorizationRequired(userId, refreshed) }
    }

    @Test
    fun `list populates libraryMediaId directly from owned canonical mediaIds including merged hydration`() {
        val initialSimklMediaId = UUID.randomUUID()
        val mergedLibraryMediaId = UUID.randomUUID()
        val ownedMediaId = UUID.randomUUID()
        val unownedMediaId = UUID.randomUUID()
        val hydratedDetail = SimklMovieDetail(simklId = 10L, slug = "hydrated", imdbId = "tt0000010", tmdbId = 100L)

        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState(accountId) } returns
            WatchStatusSyncState(
                remoteCursor = "2026-12-25T09:00:00Z",
                moviesCursor = "2026-12-25T09:00:00Z",
                lastCheckedAt = now.minusSeconds(10).atOffset(ZoneOffset.UTC),
                lastReconciledAt = now.minusSeconds(10).atOffset(ZoneOffset.UTC),
            )
        every { repository.queryPlanToWatchPage(accountId, WatchlistSort.RELEASED, "", 0, 18) } returns
            WatchlistQueryPage(
                rows =
                listOf(
                    canonicalRow(mediaId = initialSimklMediaId, simklId = 10L, simklHydrated = false),
                    canonicalRow(mediaId = ownedMediaId, simklId = 20L, imdbId = "tt0000020", simklHydrated = true),
                    canonicalRow(mediaId = unownedMediaId, simklId = 30L, tmdbId = 300L, simklHydrated = true),
                ),
                hasMore = false,
            )
        every { client.fetchMovieDetail(10L) } returns hydratedDetail
        every { canonicalMedia.upsertMovie(any()) } returns mergedLibraryMediaId
        every {
            libraryLookup.findOwnedMediaIds(userId, setOf(mergedLibraryMediaId, ownedMediaId, unownedMediaId))
        } returns setOf(mergedLibraryMediaId, ownedMediaId)

        val page = service.list(userId, WatchlistSort.RELEASED, "", null, 18)

        assertThat(page.items).hasSize(3)
        assertThat(page.items[0].tmdbId).isEqualTo(100L)
        assertThat(page.items[0].libraryMediaId).isEqualTo(mergedLibraryMediaId)
        assertThat(page.items[1].libraryMediaId).isEqualTo(ownedMediaId)
        assertThat(page.items[2].libraryMediaId).isNull()
    }
}
