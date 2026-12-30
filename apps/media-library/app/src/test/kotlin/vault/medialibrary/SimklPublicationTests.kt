package vault.medialibrary

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.absent
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.okJson
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import org.assertj.core.api.Assertions.assertThat
import org.jooq.DSLContext
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.jdbc.core.queryForObject
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.jdbc.Sql
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.transaction.annotation.Transactional
import vault.medialibrary.integrations.simkl.SimklConnectionService
import vault.medialibrary.library.WatchStatus
import vault.medialibrary.simkl.SimklUpstreamException
import vault.medialibrary.simkl.account.SimklUserProfile
import vault.medialibrary.simkl.authorization.SimklTokenResponse
import vault.medialibrary.simkl.sync.SimklActivities
import vault.medialibrary.simkl.sync.SimklCredentials
import vault.medialibrary.watchlist.WatchlistProperties
import vault.medialibrary.watchlist.WatchlistSort
import vault.medialibrary.watchlist.WatchlistState
import vault.medialibrary.watchlist.query.WatchlistQueries
import vault.medialibrary.watchlist.query.WatchlistReader
import vault.medialibrary.watchlist.sync.ActiveSimklConnection
import vault.medialibrary.watchlist.sync.SimklWatchRefresh
import vault.medialibrary.watchlist.sync.WatchStatusRepository
import vault.medialibrary.watchlist.sync.WatchStatusUpsert
import vault.medialibrary.web.InvalidCursorException
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.test.assertFailsWith
import com.github.tomakehurst.wiremock.client.WireMock.get as endpoint

internal class SimklPublicationTests : ApplicationIntegrationTest() {
    @BeforeEach
    fun resetSimkl() = server.resetAll()

    @Autowired
    lateinit var repository: WatchStatusRepository

    @Test
    @Transactional
    @Sql("/sql/library.sql")
    fun `large watch status batches update existing rows including nullable dates`() {
        val account = requireNotNull(
            jdbc.queryForObject<UUID>(
                """
                INSERT INTO linked_account (user_id, provider, external_account_id, credentials)
                SELECT id, 'simkl', '123', 'test' FROM app_user WHERE display_name='google-42' RETURNING id
                """.trimIndent(),
            ),
        )
        val ids = jdbc
            .queryForList(
                "INSERT INTO media (type, title) SELECT 'movie', i::text FROM generate_series(1, 1001) i RETURNING id",
                UUID::class.java,
            ).requireNoNulls()
        val now = OffsetDateTime.now()
        repository.upsertWatchStatuses(account, ids.map { WatchStatusUpsert(it, WatchStatus.WATCHED, now, now) })
        val dropped = ids.map { WatchStatusUpsert(it, WatchStatus.DROPPED, null, null) }
        repository.upsertWatchStatuses(account, dropped)
        fun versions() = jdbc.queryForList(
            "SELECT ctid::text FROM watch_status WHERE account_id = ? ORDER BY media_id",
            String::class.java,
            account,
        )
        val before = versions()
        repository.upsertWatchStatuses(account, dropped)
        assertThat(versions()).isEqualTo(before)
        assertThat(
            jdbc.queryForObject<Int>(
                """
                SELECT count(*) FROM watch_status
                WHERE account_id = ? AND status = 'dropped' AND added_at IS NULL AND watched_at IS NULL
                """.trimIndent(),
                account,
            ),
        ).isEqualTo(1001)
    }

    @Test
    @Transactional
    @Sql("/sql/library.sql")
    fun `checkpoint round trips and stale or revoked publications are rejected`() {
        val id = UUID.randomUUID()
        val generation = UUID.randomUUID()
        jdbc.update(
            """
            INSERT INTO linked_account (id, user_id, provider, external_account_id, credentials, authorization_generation)
            SELECT ?, id, 'simkl', '123', 'test', ? FROM app_user WHERE display_name='google-42'
            """.trimIndent(),
            id,
            generation,
        )
        val inventory = jdbc.queryForMap(
            "SELECT id, authorization_generation FROM linked_account WHERE provider = 'real_debrid' LIMIT 1",
        )
        assertThat(
            repository.lockForPublication(inventory["id"] as UUID, inventory["authorization_generation"] as UUID, null),
        ).isFalse()
        val now = OffsetDateTime.parse("2026-12-25T10:00:00Z")
        val cursor = now.toString()
        val activity = SimklActivities(cursor, cursor, cursor, cursor, cursor, cursor)
        assertThat(repository.lockForPublication(id, generation, null)).isTrue()
        repository.saveSyncState(id, SimklActivities(null, null), now.minusDays(1))
        val old = repository.getSyncState(id)
        assertThat(old?.activity).isEqualTo(SimklActivities(null, null))
        repository.saveSyncState(id, activity, now)
        val saved = repository.getSyncState(id)
        assertThat(saved?.activity).isEqualTo(activity)
        assertThat(repository.lockForPublication(id, generation, old)).isFalse()
        assertThat(repository.lockForPublication(id, generation, saved)).isTrue()
        assertThat(repository.retainOnlySimklIds(id, (1L..66000L).toSet())).isZero()
        val active = ActiveSimklConnection(id, generation, SimklCredentials("fixture"), null)
        val movieId = UUID.fromString("0194b8a0-0000-7000-8000-000000000101")
        val item = WatchStatusUpsert(movieId, WatchStatus.WATCHED, now, now)
        assertThat(repository.publishWrite(active, item)).isTrue()
        assertThat(repository.lockForPublication(id, generation, saved)).isFalse()
        val afterWrite = repository.getSyncState(id)
        assertThat(afterWrite?.activity).isEqualTo(activity)
        assertThat(repository.publishWrite(active, item.copy(status = WatchStatus.NONE))).isTrue()
        assertThat(repository.lockForPublication(id, generation, afterWrite)).isFalse()
        jdbc.update("UPDATE linked_account SET reauthorization_required = true WHERE id = ?", id)
        assertThat(repository.publishWrite(active, item)).isFalse()
        assertThat(repository.lockForPublication(id, generation, saved)).isFalse()
    }

    @Test
    @Sql("/sql/library.sql")
    fun `outage and partial removal preserve the last successful import until recovery`(
        @Autowired
        accounts: SimklConnectionService,
        @Autowired
        sync: SimklWatchRefresh,
    ) {
        val browser = Browser()
        val user = browser.signIn("google-42").id
        val account = accounts.saveConnection(
            user,
            SimklUserProfile("123", "Alice"),
            SimklTokenResponse("token", "refresh", 604800, "media:read"),
        )
        fun activities() = endpoint(urlPathEqualTo("/sync/activities"))
        fun movies() = endpoint(urlPathEqualTo("/sync/all-items/movies"))
        fun activity(time: String, removed: String) = """
            {"all":"$time","movies":{"all":"$time","plantowatch":"2026-01-01T00:00:00Z",
            "completed":null,"dropped":null,"removed_from_list":$removed}}
        """.trimIndent()
        fun page(owner: Browser = browser): String {
            val result = owner.request(get("/api/watchlist"))
            assertThat(result).hasStatusOk()
            return result.response.contentAsString
        }
        server.stubFor(activities().willReturn(okJson(activity("2026-01-01T00:00:00Z", "null"))))
        server.stubFor(
            movies().willReturn(
                okJson(
                    """
                    {"movies":[{"status":"plantowatch","movie":{"title":"Charlie","ids":{"simkl":7,"tmdb":"1"}}}]}
                    """.trimIndent(),
                ),
            ),
        )
        sync.refresh(user, true)
        val other = Browser()
        val otherUser = other.signIn("other-user").id
        val otherAccount = accounts.saveConnection(
            otherUser,
            SimklUserProfile("456", "Bob"),
            SimklTokenResponse("other-token", "other-refresh", 604800, "media:read"),
        )
        sync.refresh(otherUser, true)
        val otherBefore = repository.getSyncState(otherAccount)
        val otherPage = page(other)
        assertThat(otherPage).contains("0194b8a0-0000-7000-8000-000000000101")
        val before = repository.getSyncState(account)
        val saved = page()
        assertThat(saved).contains("0194b8a0-0000-7000-8000-000000000101")
        server.resetAll()
        server.stubFor(activities().willReturn(aResponse().withStatus(503)))
        assertFailsWith<SimklUpstreamException> { sync.refresh(user, true) }
        assertThat(page()).isEqualTo(saved)
        assertThat(server.allServeEvents).hasSize(1)
        assertThat(repository.getSyncState(account)).isEqualTo(before)
        val next = "2026-01-02T00:00:00Z"
        server.stubFor(activities().willReturn(okJson(activity(next, "\"$next\""))))
        server.stubFor(movies().willReturn(okJson("{}")))
        assertFailsWith<SimklUpstreamException> { sync.refresh(user, true) }
        assertThat(page()).isEqualTo(saved)
        assertThat(repository.getSyncState(account)).isEqualTo(before)
        server.stubFor(movies().willReturn(okJson("""{"movies":[]}""")))
        sync.refresh(user, true)
        assertThat(json.readTree(page())["items"].size()).isZero()
        assertThat(repository.getSyncState(account)?.activity?.removed).isEqualTo(next)
        assertThat(page(other)).isEqualTo(otherPage)
        assertThat(repository.getSyncState(otherAccount)).isEqualTo(otherBefore)
    }

    @Test
    @Sql("/sql/library.sql")
    fun `a rejected status write preserves saved data and a busy account cannot block another owner`(
        @Autowired
        accounts: SimklConnectionService,
    ) {
        val alice = Browser()
        val bob = Browser()
        fun connect(browser: Browser, name: String, external: String) = accounts.saveConnection(
            browser.signIn(name).id,
            SimklUserProfile(external, name),
            SimklTokenResponse(name, "refresh", 604800, "media:read media:write"),
        )
        val first = connect(alice, "google-42", "123")
        val second = connect(bob, "google-bob", "124")
        alice.csrf()
        bob.csrf()
        fun setStatus(browser: Browser, status: String = "WATCHED") = browser.request(
            put("/api/media/0194b8a0-0000-7000-8000-000000000101/watch-status")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"status":"$status"}"""),
        )
        assertThat(setStatus(alice, "DROPPED")).hasStatus(400)
        assertThat(server.allServeEvents).isEmpty()
        val path = urlPathEqualTo("/sync/history")
        server.stubFor(post(path).willReturn(okJson("""{"error":"RATE_LIMIT"}""").withStatus(400)))
        assertThat(setStatus(alice)).hasStatus(429)
        assertThat(setStatus(alice)).hasStatus(429)
        server.verify(1, postRequestedFor(path))
        server.stubFor(post(path).willReturn(okJson("""{"added":{"movies":0},"not_found":{"movies":[{}]}}""")))
        assertThat(setStatus(bob)).hasStatus(502)
        assertThat(repository.getSyncState(first)).isNull()
        assertThat(repository.getSyncState(second)).isNull()
        server.stubFor(post(path).willReturn(okJson("""{"added":{"movies":1},"not_found":{"movies":[]}}""")))
        assertThat(setStatus(bob)).hasStatus(204)
        assertThat(repository.getSyncState(second)?.revision).isNotNull()
        assertThat(repository.getSyncState(first)).isNull()
    }

    companion object {
        private val server = WireMockServer(wireMockConfig().dynamicPort()).apply { start() }

        @JvmStatic
        @DynamicPropertySource
        fun simkl(registry: DynamicPropertyRegistry) {
            registry.add("app.simkl.client-id") { "test-client" }
            registry.add("app.simkl.issuer", server::baseUrl)
            registry.add("spring.http.serviceclient.simkl-authed.base-url", server::baseUrl)
            registry.add("spring.http.serviceclient.simkl-public.base-url", server::baseUrl)
        }

        @JvmStatic
        @AfterAll
        fun stop() = server.stop()
    }

    @Test
    fun `status deltas replace completed with dropped without downloading membership`(
        @Autowired
        accounts: SimklConnectionService,
        @Autowired
        sync: SimklWatchRefresh,
    ) {
        val user = Browser().signIn().id
        val account = accounts.saveConnection(
            user,
            SimklUserProfile("321", "Test"),
            SimklTokenResponse("token", "refresh", 604800, "media:read"),
        )
        val first = "2026-01-01T01:02:03.000Z"
        val second = "2026-01-01T02:02:03.000Z"
        val third = "2026-01-01T03:02:03.000Z"
        fun importStatus(time: String, previous: String?, status: String, completed: String, dropped: String) {
            val activities = """
                {"all":"$time","movies":{"all":"$time","plantowatch":"$first",
                "completed":$completed,"dropped":$dropped,"removed_from_list":null}}
            """.trimIndent()
            server.stubFor(endpoint(urlPathEqualTo("/sync/activities")).willReturn(okJson(activities)))
            val movies = """{"movies":[{"status":"$status","movie":{"title":"Arrival","ids":{"simkl":9}}}]}"""
            server.stubFor(
                endpoint(urlPathEqualTo("/sync/all-items/movies"))
                    .withQueryParam("extended", absent())
                    .withQueryParam("date_from", previous?.let { equalTo(it) } ?: absent())
                    .willReturn(okJson(movies)),
            )
            sync.refresh(user, true)
        }
        fun saved() = jdbc.queryForObject<String>("SELECT status FROM watch_status WHERE account_id = ?", account)
        importStatus(first, null, "plantowatch", "null", "null")
        assertThat(saved()).isEqualTo("plan_to_watch")
        val revision = requireNotNull(repository.watchlistAccount(user)?.revision)
        importStatus(second, first, "completed", "\"$second\"", "null")
        assertThat(saved()).isEqualTo("watched")
        assertThat(requireNotNull(repository.watchlistAccount(user)?.revision)).isNotEqualTo(revision)
        importStatus(third, second, "dropped", "\"$second\"", "\"$third\"")
        assertThat(saved()).isEqualTo("dropped")
        assertThat(server.allServeEvents).hasSize(6)
    }

    @Test
    @Transactional
    @Sql("/sql/library.sql")
    fun `planned movies page by release group and stable keys and disappear only while revoked`(
        @Autowired
        reader: WatchlistReader,
        @Autowired
        queries: WatchlistQueries,
        @Autowired
        dsl: DSLContext,
    ) {
        val owner = requireNotNull(jdbc.queryForObject<UUID>("SELECT id FROM app_user WHERE display_name='google-42'"))
        val account = UUID.randomUUID()
        jdbc.update(
            """INSERT INTO linked_account (id, user_id, provider, external_account_id, credentials, authorization_generation)
                VALUES (?, ?, 'simkl', '123', 'test', uuidv7())""",
            account,
            owner,
        )
        jdbc.update("INSERT INTO media (type,title) VALUES ('movie','Later'), ('movie','Unknown')")
        jdbc.update(
            """UPDATE media SET released_date = current_date +
                CASE title WHEN 'Charlie' THEN -1 WHEN 'Alpha' THEN -5 WHEN 'Bravo' THEN 10 WHEN 'Later' THEN 30 END""",
        )
        jdbc.update(
            "INSERT INTO media_external_id (media_id, source, external_id) SELECT id, 'simkl', row_number() OVER (ORDER BY id)::text FROM media",
        )
        jdbc.update(
            """
            INSERT INTO watch_status (account_id, media_id, status, added_at)
            SELECT ?, id, 'plan_to_watch',
                   CASE WHEN title IN ('Alpha', 'Bravo', 'Charlie') THEN '2025-01-01'::timestamptz END
            FROM media
            """.trimIndent(),
            account,
        )
        val now = OffsetDateTime.now()
        repository.saveSyncState(account, SimklActivities(null, null), now)
        fun list(sort: WatchlistSort, cursor: String? = null) = reader.list(owner, sort, "", cursor, 2)
        // Simkl can acknowledge a planned movie by TMDB ID before returning its own ID.
        jdbc.update(
            """DELETE FROM media_external_id WHERE source = 'simkl'
                AND media_id = '0194b8a0-0000-7000-8000-000000000101'""",
        )
        val first = list(WatchlistSort.RELEASED)
        assertThat(first.items.first().needsDetails).isFalse()
        assertThat(first.items.map { it.title }).containsExactly("Charlie", "Alpha")
        assertThat(
            first.items
                .first()
                .id
                .toString(),
        ).isEqualTo("0194b8a0-0000-7000-8000-000000000101")
        repository.touchCheckedAt(account, now.plusMinutes(1))
        repository.saveSyncState(
            account,
            SimklActivities("2025-01-01T00:00:00Z", null),
            now.plusMinutes(2),
            changed = false,
        )
        assertThat(list(WatchlistSort.RELEASED).revision).isEqualTo(first.revision)
        val later = WatchlistQueries(dsl, Clock.offset(Clock.systemUTC(), Duration.ofDays(15)), WatchlistProperties())
        val continued = later.plannedMovies(account, WatchlistSort.RELEASED, "", first.nextCursor, 2)
        assertThat(continued.items.map { it.title }).containsExactly("Bravo", "Later")
        val second = list(WatchlistSort.RELEASED, first.nextCursor)
        assertThat(second.items.map { it.title }).containsExactly("Bravo", "Later")
        val final = list(WatchlistSort.RELEASED, second.nextCursor)
        assertThat(final.items.single().title).isEqualTo("Unknown")
        assertThat(final.nextCursor).isNull()
        assertFailsWith<InvalidCursorException> { list(WatchlistSort.TITLE, first.nextCursor) }
        assertFailsWith<InvalidCursorException> { list(WatchlistSort.RECENT, "invalid") }
        for (sort in WatchlistSort.entries) {
            val pages = generateSequence(list(sort)) { page -> page.nextCursor?.let { list(sort, it) } }.take(4)
            val items = pages.flatMap { it.items }.toList()
            assertThat(items.map { it.id }).describedAs(sort.name).hasSize(5).doesNotHaveDuplicates()
            if (sort == WatchlistSort.RECENT) {
                assertThat(items.take(3).map { it.title }).containsExactlyInAnyOrder("Alpha", "Bravo", "Charlie")
            }
        }
        val byTitle = list(WatchlistSort.TITLE)
        assertFailsWith<InvalidCursorException> {
            reader.list(owner, WatchlistSort.TITLE, "Charlie", byTitle.nextCursor, 2)
        }
        jdbc.update(
            "UPDATE watch_status SET status='watched' WHERE media_id IN (SELECT id FROM media WHERE title='Bravo')",
        )
        val remaining = list(WatchlistSort.TITLE, byTitle.nextCursor)
        assertThat(remaining.items.map { it.title }).containsExactly("Charlie", "Later")
        val ids = first.items.mapTo(mutableSetOf()) { it.id }
        assertThat(queries.missingMovieDetails(owner, ids)).containsExactly(2L)
        jdbc.update(
            "INSERT INTO media_external_id (media_id, source, external_id) VALUES (?, 'simkl', '1')",
            first.items.first().id,
        )
        assertThat(queries.missingMovieDetails(owner, ids)).containsExactlyInAnyOrder(1L, 2L)
        assertThat(queries.missingMovieDetails(UUID.randomUUID(), ids)).isEmpty()
        jdbc.update(
            "INSERT INTO media_metadata_sync (media_id,source,schema_version,synced_at) SELECT id,'simkl',1,current_timestamp - interval '8 days' FROM media",
        )
        jdbc.update("UPDATE media SET released_date = current_date - 100 WHERE title='Alpha'")
        assertThat(queries.missingMovieDetails(owner, ids)).hasSize(1)
        jdbc.update("UPDATE linked_account SET reauthorization_required = true WHERE id = ?", account)
        val hidden = list(WatchlistSort.TITLE)
        assertThat(hidden.state).isEqualTo(WatchlistState.RECONNECT_REQUIRED)
        assertThat(hidden.items).isEmpty()
        assertThat(queries.missingMovieDetails(owner, ids)).isEmpty()
        jdbc.update("UPDATE watch_status SET status='plan_to_watch' WHERE account_id = ?", account)
        jdbc.update("UPDATE linked_account SET reauthorization_required = false WHERE id = ?", account)
        assertThat(list(WatchlistSort.TITLE).items.map { it.title }).containsExactly("Alpha", "Bravo")
    }
}
