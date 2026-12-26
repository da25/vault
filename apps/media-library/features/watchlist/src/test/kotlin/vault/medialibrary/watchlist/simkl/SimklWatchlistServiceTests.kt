package vault.medialibrary.watchlist.simkl

import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.UserLibraryLookup
import vault.medialibrary.UserLibraryMatches
import vault.medialibrary.simkl.SimklActivities
import vault.medialibrary.simkl.SimklClient
import vault.medialibrary.simkl.SimklCredentials
import vault.medialibrary.simkl.SimklMovieDetail
import vault.medialibrary.simkl.SimklSettings
import vault.medialibrary.simkl.SimklUnauthorizedException
import vault.medialibrary.simkl.SimklWatchlistItem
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
    private val settings = SimklSettings(clientId = "cid")

    private val client = mockk<SimklClient>()
    private val connections = mockk<SimklConnectionService>()
    private val repository = mockk<SimklWatchlistRepository>()
    private val libraryLookup =
        mockk<UserLibraryLookup>().apply {
            every { findMovies(any(), any(), any()) } returns UserLibraryMatches()
        }
    private val transactions =
        mockk<TransactionTemplate>().apply {
            every { executeWithoutResult(any()) } answers {
                firstArg<Consumer<TransactionStatus>>().accept(mockk(relaxed = true))
            }
        }
    private val service =
        SimklWatchlistService(settings, client, connections, repository, libraryLookup, transactions, clock)

    private val active =
        ActiveSimklConnection(
            connectionId = UUID.randomUUID(),
            authorizationGeneration = UUID.randomUUID(),
            credentials = SimklCredentials("access-1", "9343479"),
            displayName = "Dost",
        )

    @Test
    fun `fresh sync state skips Simkl API even when activities all is null`() {
        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState("9343479") } returns
            SimklAccountSyncState(
                lastActivitiesAll = null,
                lastMoviesPlanToWatch = null,
                lastCheckedAt = now.minusSeconds(10).atOffset(ZoneOffset.UTC),
            )
        every { repository.queryPage("9343479", WatchlistSort.RELEASED, "", 0, 18) } returns
            WatchlistQueryPage(rows = emptyList(), hasMore = false)

        val page = service.list(userId, WatchlistSort.RELEASED, "", null, 18)

        assertThat(page.connected).isTrue()
        assertThat(page.items).isEmpty()
        verify(exactly = 0) { client.fetchActivities(any()) }
    }

    @Test
    fun `initial sync pulls full list and safely handles malformed Simkl image paths`() {
        val item =
            SimklWatchlistItem(
                simklId = 42L,
                slug = "bad slug with spaces",
                imdbId = "tt0000042",
                title = "Test Movie",
                year = 2025,
                posterPath = "bad poster path",
                addedAt = null,
            )
        val detail =
            SimklMovieDetail(
                simklId = 42L,
                slug = "bad slug with spaces",
                fanartPath = "bad fanart path",
                logoPath = "bad logo path",
                rating = 8.1,
            )
        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState("9343479") } returns null
        every { client.fetchActivities(active.credentials) } returns
            SimklActivities("2026-12-25T09:00:00Z", "2026-12-25T09:00:00Z")
        every { client.fetchPlanToWatchMovies(active.credentials) } returns listOf(item)
        justRun { repository.upsertWatchlistItems("9343479", listOf(item)) }
        every { repository.retainOnlySimklIds("9343479", setOf(42L)) } returns 0
        justRun { repository.saveSyncState("9343479", any(), any(), any(), any()) }
        every { repository.queryPage("9343479", WatchlistSort.RELEASED, "", 0, 18) } returns
            WatchlistQueryPage(rows = listOf(WatchlistJoinedRow(item, detail)), hasMore = false)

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
        val item1 = SimklWatchlistItem(1L, "one", "tt1", "Movie One", 2024, null, null)
        val item2 = SimklWatchlistItem(2L, "two", "tt2", "Movie Two", 2025, null, null)
        val detail1 =
            SimklMovieDetail(1L, "one", "tt1", "fanart1", "logo1", null, "yt1", 7.8, 120, listOf("Drama"), "Dir")

        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState("9343479") } returns
            SimklAccountSyncState(
                lastActivitiesAll = "2026-12-24T00:00:00Z",
                lastMoviesPlanToWatch = "2026-12-24T00:00:00Z",
                lastCheckedAt = now.minusSeconds(120).atOffset(ZoneOffset.UTC),
                lastReconciledAt = now.minusSeconds(120).atOffset(ZoneOffset.UTC),
            )
        every { client.fetchActivities(active.credentials) } returns
            SimklActivities("2026-12-25T09:00:00Z", "2026-12-25T09:00:00Z")
        every { client.fetchPlanToWatchMovies(active.credentials, dateFrom = "2026-12-24T00:00:00Z") } returns
            listOf(item1)
        every { client.fetchPlanToWatchSimklIds(active.credentials) } returns setOf(1L, 2L)
        justRun { repository.upsertWatchlistItems("9343479", listOf(item1)) }
        every { repository.retainOnlySimklIds("9343479", setOf(1L, 2L)) } returns 1
        justRun { repository.saveSyncState("9343479", any(), any(), any(), any()) }
        every { repository.queryPage("9343479", WatchlistSort.RELEASED, "", 0, 18) } returns
            WatchlistQueryPage(
                rows = listOf(WatchlistJoinedRow(item1, null), WatchlistJoinedRow(item2, null)),
                hasMore = false,
            )
        every { client.fetchMovieDetail(1L) } returns detail1
        every { client.fetchMovieDetail(2L) } throws RuntimeException("transient detail error")
        justRun { repository.upsertMovieDetails(listOf(detail1)) }

        val page = service.list(userId, WatchlistSort.RELEASED, "", null, 18)

        assertThat(page.connected).isTrue()
        assertThat(page.items).hasSize(2)
        assertThat(page.items[0].youtubeTrailerKey).isEqualTo("yt1")
        assertThat(page.items[1].youtubeTrailerKey).isNull()
        verify(exactly = 1) { repository.upsertMovieDetails(listOf(detail1)) }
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
        every { repository.getSyncState("9343479") } returns null
        every { client.fetchActivities(active.credentials) } throws SimklUnauthorizedException()
        every { connections.getValidConnection(userId, forceRefresh = true) } returns refreshed
        every { client.fetchActivities(refreshed.credentials) } throws SimklUnauthorizedException()
        justRun { connections.markReauthorizationRequired(userId, refreshed) }

        val page = service.list(userId, WatchlistSort.RELEASED, "", null, 18)

        assertThat(page.connected).isFalse()
        verify(exactly = 1) { connections.markReauthorizationRequired(userId, refreshed) }
    }

    @Test
    fun `list populates libraryMediaId via UserLibraryLookup including freshly hydrated tmdbIds`() {
        val mediaIdByTmdb = UUID.randomUUID()
        val mediaIdByImdb = UUID.randomUUID()
        val itemHydrated =
            SimklWatchlistItem(
                simklId = 10L,
                slug = "hydrated",
                imdbId = null,
                title = "Hydrated Movie",
                year = 2025,
                posterPath = null,
                addedAt = null,
                tmdbId = null,
            )
        val itemImdbOnly =
            SimklWatchlistItem(
                simklId = 20L,
                slug = "imdb-only",
                imdbId = "tt0000020",
                title = "Imdb Only Movie",
                year = 2024,
                posterPath = null,
                addedAt = null,
                tmdbId = null,
            )
        val itemUnowned =
            SimklWatchlistItem(
                simklId = 30L,
                slug = "unowned",
                imdbId = "tt0000030",
                title = "Unowned Movie",
                year = 2023,
                posterPath = null,
                addedAt = null,
                tmdbId = 300L,
            )
        val hydratedDetail =
            SimklMovieDetail(
                simklId = 10L,
                slug = "hydrated",
                imdbId = "tt0000010",
                tmdbId = 100L,
            )

        every { connections.getValidConnection(userId) } returns active
        every { repository.getSyncState("9343479") } returns
            SimklAccountSyncState(
                lastActivitiesAll = "2026-12-25T09:00:00Z",
                lastMoviesPlanToWatch = "2026-12-25T09:00:00Z",
                lastCheckedAt = now.minusSeconds(10).atOffset(ZoneOffset.UTC),
                lastReconciledAt = now.minusSeconds(10).atOffset(ZoneOffset.UTC),
            )
        every { repository.queryPage("9343479", WatchlistSort.RELEASED, "", 0, 18) } returns
            WatchlistQueryPage(
                rows =
                listOf(
                    WatchlistJoinedRow(itemHydrated, null),
                    WatchlistJoinedRow(itemImdbOnly, SimklMovieDetail(simklId = 20L, imdbId = "tt0000020")),
                    WatchlistJoinedRow(
                        itemUnowned,
                        SimklMovieDetail(simklId = 30L, imdbId = "tt0000030", tmdbId = 300L),
                    ),
                ),
                hasMore = false,
            )
        every { client.fetchMovieDetail(10L) } returns hydratedDetail
        justRun { repository.upsertMovieDetails(listOf(hydratedDetail)) }
        every {
            libraryLookup.findMovies(
                userId = userId,
                tmdbIds = setOf(100L, 300L),
                imdbIds = setOf("tt0000010", "tt0000020", "tt0000030"),
            )
        } returns
            UserLibraryMatches(
                byTmdbId = mapOf(100L to mediaIdByTmdb),
                byImdbId = mapOf("tt0000020" to mediaIdByImdb),
            )

        val page = service.list(userId, WatchlistSort.RELEASED, "", null, 18)

        assertThat(page.items).hasSize(3)
        assertThat(page.items[0].tmdbId).isEqualTo(100L)
        assertThat(page.items[0].libraryMediaId).isEqualTo(mediaIdByTmdb)
        assertThat(page.items[1].libraryMediaId).isEqualTo(mediaIdByImdb)
        assertThat(page.items[2].libraryMediaId).isNull()
        verify(exactly = 1) {
            libraryLookup.findMovies(
                userId = userId,
                tmdbIds = setOf(100L, 300L),
                imdbIds = setOf("tt0000010", "tt0000020", "tt0000030"),
            )
        }
    }
}
