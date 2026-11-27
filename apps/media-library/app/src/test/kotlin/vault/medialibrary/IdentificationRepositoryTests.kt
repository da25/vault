package vault.medialibrary

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.queryForObject
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import vault.medialibrary.identification.Identification
import vault.medialibrary.identification.IdentificationCommand
import vault.medialibrary.identification.IdentificationOutcome
import vault.medialibrary.identification.IdentificationPolicy
import vault.medialibrary.identification.IdentificationRepository
import vault.medialibrary.identification.IdentificationStatus
import vault.medialibrary.identification.IdentificationWriteRejected
import vault.medialibrary.inventory.InventoryRepository
import vault.medialibrary.inventory.InventoryScanner
import vault.medialibrary.inventory.ScanPolicy
import vault.medialibrary.inventory.ScanScope
import vault.medialibrary.media.MediaRepository
import vault.medialibrary.media.MediaSort
import vault.medialibrary.provider.tmdb.MovieMetadata
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

internal class IdentificationRepositoryTests : ApplicationIntegrationTest() {
    @Autowired lateinit var inventory: InventoryRepository

    @Autowired lateinit var scanner: InventoryScanner

    @Autowired lateinit var repository: IdentificationRepository

    @Autowired lateinit var policy: IdentificationPolicy

    @Autowired lateinit var scanPolicy: ScanPolicy

    @Autowired lateinit var media: MediaRepository

    @Test
    fun `successful acceptance is atomic immutable and incremental`() {
        val command = entry()
        val snapshot = assertNotNull(repository.begin(command, 1, Instant.now().plusSeconds(60)))
        assertThat(repository.accept(snapshot, selection(), metadata())).isEqualTo(IdentificationOutcome.IDENTIFIED)
        assertThat(repository.accept(snapshot, selection(), metadata())).isEqualTo(IdentificationOutcome.SKIPPED)
        assertThat(repository.begin(command, 2, Instant.now().plusSeconds(60))).isNull()
        assertThat(repository.completedOutcome(command)).isEqualTo(IdentificationOutcome.IDENTIFIED)
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM identification_observation")).isZero()
        assertFailsWith<DataIntegrityViolationException> {
            jdbc.update(
                "INSERT INTO entry_identification SELECT * FROM entry_identification WHERE entry_id = ?",
                command.entryId,
            )
        }
        assertFailsWith<DataIntegrityViolationException> {
            jdbc.update(
                "UPDATE entry_identification SET media_id = NULL",
            )
        }
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM entry_identification")).isEqualTo(1)
        assertThat(repository.select(command.scope, null, 100).size).isEqualTo(2)
        val visible = media.list(localUserId(), "movie", MediaSort.RECENT, "", null, 48).items
        assertThat(visible.single().backdropUrl).isEqualTo("https://artwork.invalid/backdrop")
        assertThat(visible.map { it.title }).isEqualTo(listOf("Synthetic title"))
        assertThat(media.list(UUID.randomUUID(), "movie", MediaSort.RECENT, "", null, 48).items).isEmpty()
        val mediaId = assertNotNull(visible.single().id)
        assertThat(media.entriesForMedia(localUserId(), mediaId, null, 100).items).hasSize(1)
        assertThat(media.entriesForMedia(UUID.randomUUID(), mediaId, null, 100).items).isEmpty()
        val browser = Browser().apply { login() }
        val path = "/api/media/${visible.single().id}/entries"
        val firstPage = browser.request(get(path).param("limit", "1"), csrf = false)
        assertThat(firstPage).hasStatusOk()
        assertThat(json.readTree(firstPage.response.contentAsString)["nextCursor"].isNull).isTrue()
        assertThat(browser.request(get(path).param("cursor", "not-valid"), csrf = false)).hasStatus(400)
        assertThat(browser.request(get(path).param("limit", "101"), csrf = false)).hasStatus(400)
        val mediaResponse = browser.request(get("/api/media"), csrf = false)
        assertThat(mediaResponse).hasStatusOk()
        val publicMedia = json.readTree(mediaResponse.response.contentAsString)["items"].single()
        assertThat(publicMedia["backdropUrl"].asString()).isEqualTo("https://artwork.invalid/backdrop")
        assertThat(publicMedia.has("artworkUrl")).isFalse()
        assertThat(media.list(localUserId(), "movie", MediaSort.TITLE, "%", null, 48).items).isEmpty()
    }

    @Test
    fun `newer attempt expiry source changes and new scan epoch fence stale acceptance`() {
        val command = entry()
        val old = assertNotNull(repository.begin(command, 1, Instant.now().plusSeconds(60)))
        val fresh = assertNotNull(repository.begin(command, 2, Instant.now().plusSeconds(60)))
        assertFailsWith<IdentificationWriteRejected> { repository.accept(old, selection(), metadata()) }
        assertFailsWith<IdentificationWriteRejected> { repository.begin(command, 1, Instant.now().plusSeconds(60)) }
        jdbc.update("UPDATE debrid_entry SET name = 'changed' WHERE id = ?", command.entryId)
        assertFailsWith<IdentificationWriteRejected> { repository.accept(fresh, selection(), metadata()) }
        val replacement = assertNotNull(repository.begin(command, 3, Instant.now().plusSeconds(60)))
        jdbc.update("UPDATE identification_lease SET deadline = CURRENT_TIMESTAMP - INTERVAL '1 second'")
        assertFailsWith<IdentificationWriteRejected> { repository.accept(replacement, selection(), metadata()) }
        val last = assertNotNull(repository.begin(command, 4, Instant.now().plusSeconds(60)))
        val next = ScanScope(command.scope.request, inventory.allocateEpoch())
        inventory.initialize(next)
        assertFailsWith<IdentificationWriteRejected> { repository.accept(last, selection(), metadata()) }
        assertThat(jdbc.queryForObject<Int>("SELECT count(*) FROM entry_identification")).isEqualTo(0)
    }

    @Test
    fun `deleted entry cannot be accepted and another user cannot identify it`() {
        val command = entry()
        val snapshot = assertNotNull(repository.begin(command, 1, Instant.now().plusSeconds(60)))
        val foreignScope =
            command.scope.copy(
                request =
                command.scope.request
                    .copy(userId = UUID.randomUUID()),
            )
        assertFailsWith<IdentificationWriteRejected> {
            repository.begin(command.copy(scope = foreignScope), 1, Instant.now().plusSeconds(60))
        }
        jdbc.update("DELETE FROM debrid_entry WHERE id = ?", command.entryId)
        assertThat(repository.accept(snapshot, selection(), metadata())).isEqualTo(IdentificationOutcome.SKIPPED)
    }

    @Test
    fun `latest observations distinguish unattempted active interrupted unresolved and failed privately`() {
        val command = entry()

        fun status() = observationStatus(command.entryId)
        assertThat(status().first).isEqualTo(IdentificationStatus.NOT_ATTEMPTED)
        val first = assertNotNull(repository.begin(command, 1, Instant.now().plusSeconds(60)))
        assertThat(status().first).isEqualTo(IdentificationStatus.IN_PROGRESS)
        assertFailsWith<DataIntegrityViolationException> {
            jdbc.update("UPDATE identification_observation SET status = 'FAILED', reason = NULL")
        }
        jdbc.update("UPDATE identification_lease SET deadline = CURRENT_TIMESTAMP - INTERVAL '1 second'")
        assertThat(status().first).isEqualTo(IdentificationStatus.INTERRUPTED)
        val fresh = assertNotNull(repository.begin(command, 2, Instant.now().plusSeconds(60)))
        assertFailsWith<IdentificationWriteRejected> { repository.unresolved(first, "old decision") }
        assertThat(repository.unresolved(fresh, "The entry describes unsupported TV content"))
            .isEqualTo(IdentificationOutcome.UNRESOLVED)
        assertThat(status().first).isEqualTo(IdentificationStatus.UNRESOLVED)
        assertThat(status().second).contains("unsupported TV")
        assertThat(repository.begin(command, 3, Instant.now().plusSeconds(60))).isNull()
        assertThat(repository.completedOutcome(command)).isEqualTo(IdentificationOutcome.UNRESOLVED)
        assertThat(repository.recordFailure(command)).isEqualTo(IdentificationOutcome.UNRESOLVED)

        val nextScope = ScanScope(command.scope.request, inventory.allocateEpoch())
        inventory.initialize(nextScope)
        scanner.scan(nextScope, 1, Instant.now().plusSeconds(60)) {}
        inventory.close(nextScope)
        val next = command.copy(scope = nextScope)
        val running = assertNotNull(repository.begin(next, 1, Instant.now().plusSeconds(60)))
        assertThat(repository.recordFailure(next)).isEqualTo(IdentificationOutcome.FAILED)
        assertThat(status().first).isEqualTo(IdentificationStatus.FAILED)
        assertThat(status().second).contains("exhausted or rejected")
        assertFailsWith<IdentificationWriteRejected> { repository.accept(running, selection(), metadata()) }
        assertFailsWith<IdentificationWriteRejected> { repository.recordFailure(command) }
        assertThat(status().first).isEqualTo(IdentificationStatus.FAILED)
    }

    @Test
    fun `reauthorization makes an unfinished observation interrupted without changing its source snapshot`() {
        val command = entry()
        repository.begin(command, 1, Instant.now().plusSeconds(60))
        Browser().login()
        assertThat(observationStatus(command.entryId).first).isEqualTo(IdentificationStatus.INTERRUPTED)
        assertFailsWith<IdentificationWriteRejected> { repository.recordFailure(command) }
    }

    private fun observationStatus(entryId: UUID): Pair<IdentificationStatus, String?> {
        val rows =
            jdbc.queryForList(
                """
                SELECT o.status,
                       o.reason,
                       (
                           l.deadline > CURRENT_TIMESTAMP
                           AND l.scan_epoch = dc.scan_epoch
                           AND o.authorization_generation = sc.authorization_generation
                       ) AS active_identification
                FROM debrid_entry e
                JOIN service_connection sc ON sc.id = e.connection_id
                JOIN debrid_connection dc ON dc.id = e.connection_id
                LEFT JOIN identification_observation o ON o.entry_id = e.id
                LEFT JOIN identification_lease l ON l.entry_id = e.id
                WHERE e.id = ?
                """.trimIndent(),
                entryId,
            )
        val row = rows.single()
        val rawStatus = row["status"] as String?
        val status =
            when {
                rawStatus == IdentificationStatus.IN_PROGRESS.name -> {
                    if (row["active_identification"] == true) {
                        IdentificationStatus.IN_PROGRESS
                    } else {
                        IdentificationStatus.INTERRUPTED
                    }
                }

                rawStatus != null -> {
                    IdentificationStatus.valueOf(rawStatus)
                }

                else -> {
                    IdentificationStatus.NOT_ATTEMPTED
                }
            }
        return status to (row["reason"] as String?)
    }

    private fun entry(): IdentificationCommand {
        Browser().login()
        val request =
            inventory.request(
                localUserId(),
                connectionId(),
                scanPolicy,
            )
        val scope = ScanScope(request, inventory.allocateEpoch())
        inventory.initialize(scope)
        scanner.scan(scope, 1, Instant.now().plusSeconds(60)) {}
        inventory.close(scope)
        return IdentificationCommand(scope, repository.select(scope, null, 100).first(), policy)
    }

    private fun selection() = Identification.Identified(17, "Synthetic test evidence", "1080p")

    private fun metadata() =
        MovieMetadata(17, "tt-test", "Synthetic title", 2025, "https://artwork.invalid/backdrop", null)
}
