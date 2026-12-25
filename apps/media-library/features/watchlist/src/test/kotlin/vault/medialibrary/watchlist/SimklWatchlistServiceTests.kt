package vault.medialibrary.watchlist

import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.TransactionTemplate
import vault.medialibrary.simkl.SimklActivities
import vault.medialibrary.simkl.SimklClient
import vault.medialibrary.simkl.SimklCredentials
import vault.medialibrary.simkl.SimklMovieDetail
import vault.medialibrary.simkl.SimklSettings
import vault.medialibrary.simkl.SimklWatchlistItem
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
    private val transactions =
        mockk<TransactionTemplate>().apply {
            every { executeWithoutResult(any()) } answers {
                firstArg<Consumer<TransactionStatus>>().accept(mockk(relaxed = true))
            }
        }
    private val service = SimklWatchlistService(settings, client, connections, repository, transactions, clock)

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
}
