---
paths_relative_to: apps/media-library/
source:
  - path: app/src/test/kotlin/vault/medialibrary/            # 25 files — the full-stack tier + topology
    status: tracked / committed at 03ffcfb
  - path: app/src/test/kotlin/vault/medialibrary/TestcontainersConfiguration.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 591016bc310be8ef1e0beffc9f33bf72fa121c3381b8765533e3853ae0bf804a
    source_bytes: 1058
  - path: app/src/test/kotlin/vault/medialibrary/TestRealDebrid.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 117135f4f11efbd6a877d95a0768c306dc028d626a95b3a590567bfb66bada91
    source_bytes: 16856
  - path: app/src/test/kotlin/vault/medialibrary/ApplicationIntegrationTest.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 7f38fa89543ebce4fc9d3f098ec098ad371c5d28358ffcc9980f08de3a29d1b7
    source_bytes: 9770
  - path: app/src/test/kotlin/vault/medialibrary/ArchitectureTests.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 1141059586f3d4f290daa5ec524c139f6aca473a159ac4e74e1623b71c0d16dc
    source_bytes: 4283
  - path: app/src/test/kotlin/vault/medialibrary/TestIdentificationModel.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 0bb678db905766267654cf78abc788c82178476c4dd47d3481563bcfa12e5d5f
    source_bytes: 1519
  - path: app/src/test/resources/application-test.yaml
    status: tracked / committed at 03ffcfb
    source_sha256: 212f223f90c2103e0ef967b3d1b0cb238912f58b3dc656fa07881d5168b40775
    source_bytes: 293
  - path: app/src/test/resources/sql/cleanup.sql
    status: tracked / committed at 03ffcfb
    source_sha256: a90da391290a3c0c44d5a43df8c500bd72d9e1758ae1d84031c9fa04d6b14f6d
    source_bytes: 152
  - path: features/sync/src/test/kotlin/vault/medialibrary/sync/TemporalTestSupport.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 47dfe2901aa1e98d033a785a3b34d2df530076d80f4f8a0ee00343262c118146
    source_bytes: 1048
  - path: features/inventory/src/testFixtures/kotlin/vault/medialibrary/inventory/InventoryTestFixtures.kt
    status: tracked / committed at 03ffcfb
    source_sha256: a6140f4ed4e7f6994f87693b7fad7b05a4a14f8d72f66a4528496ff70db69a32
    source_bytes: 1115
  - path: features/identification/src/testFixtures/kotlin/vault/medialibrary/identification/IdentificationTestFixtures.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 43ed21682524a5fa7d383180a9cdf4390676aff223f05e9786bb73b7f0db2fc0
    source_bytes: 1577
  - path: app/build.gradle.kts                               # test deps + testFixtures wiring
    status: tracked / committed at 03ffcfb
    source_sha256: 3041563a93d7c5ab026cf5191b95e82c8fe6d66faab46d8d6522de62b0b55e53
    source_bytes: 2653
repo_head: 03ffcfb
generated_utc: 2026-11-27T13:00:53Z
note: >
  Tracked/untracked determined with `git ls-files --error-unmatch`. The app is now split into
  Gradle modules; the entire test tree is committed at 03ffcfb — class and method names rename
  often. Each sha is this doc's snapshot — re-hash (`shasum -a 256 <path>`) and compare before
  trusting. A mismatch means the suite moved and the topology grids may be stale.
---

# Thread X3 — Testing

`~11 min read.` **The axiom:** *how is the whole app exercised end-to-end without touching real Postgres, Real-Debrid, a real Temporal server, or a real LLM?* Answer in one line: the **four external dependencies are each replaced by an in-JVM fake** — a disposable Postgres container, a stateful WireMock Real-Debrid, Temporal's in-memory test server, and a synthetic `@Primary ChatModel` — and that full-stack harness lives in one module (`app`) while every library module keeps fast, isolated tests next to its own code. Scope: the test harness, its module layout, and the topology; not each assertion.

## Concepts first (what the harness assumes)

**Integration-first, mock-last.** The suite prefers booting the *real* Spring context against *fake external I/O* over mocking internal collaborators.
- Internal seams (repositories, services, workflows) run for real; only the four process boundaries — database, provider HTTP, Temporal, model — are substituted.
- `mockk` is a dependency and is used freely in the *library* modules' unit tests (where there is no Spring context), but the full-stack tier is a real context with fakes at the edges.
- *Why:* the questions that matter here are **integration properties** — CSRF, session survival, single-flight refresh, and above all *fencing* (a **fence** = version tokens — `authorization_generation`, `scan_epoch`/`scan_attempt`/`scan_id` — that a writer carries so the DB rejects a write from a superseded scan or reauthorization; defined at its home [T1 — Data Model](T1-data-model.md), exercised by the scan in T8). Such properties only appear when real wiring meets a realistic boundary; a mocked collaborator would assert nothing about them.

**The full-stack tier lives only in `app`.** The four fakes (Testcontainers, WireMock, Temporal test server, synthetic model) are wired in the `app` module's test source set — because `app` is the only module that assembles the whole deployable.
- `app/build.gradle.kts` is where `spring-boot-testcontainers`, `testcontainers-postgresql`, `wiremock-standalone`, `temporal-testing` (+ its JUnit5 capability), `archunit`, `kotest-property`, and `mockk` are `testImplementation`.
- Every `@SpringBootTest` that touches all four fakes is therefore an `app` test. Library modules (`connectors/*`, `features/*`, `platform/*`) never boot the full context; they test their slice in isolation.

**Disposable Postgres via Testcontainers + `@ServiceConnection`.** A real `postgres:18` container, started per JVM, auto-wired as the datasource.
- `@ServiceConnection` on the `PostgreSQLContainer` bean lets Boot derive the JDBC URL/credentials from the running container — no hand-written test datasource.
- The container binds `127.0.0.1:0` (random loopback port) via a create-command modifier, honoring the project's loopback-only-listener rule (`AGENTS.md`).
- *Disposable schema:* the container is reused across tests, but `@Sql("/sql/cleanup.sql")` runs **before and after every method** — `TRUNCATE app_user, media, real_debrid_device_authorization, spring_session RESTART IDENTITY CASCADE` plus `ALTER SEQUENCE inventory_epoch_seq RESTART WITH 1`. Every test starts from an empty-but-migrated schema with epochs reset (Flyway migrates once at boot).

**Synthetic Real-Debrid — a stateful in-JVM HTTP stub.** `TestRealDebrid` is a WireMock server on a random loopback port that *simulates* the provider rather than replaying canned responses.
- It models OAuth device flow, token issue/refresh, `/rest/torrents` paging, `/rest/user`, `/rest/torrents/info/*` and `/rest/unrestrict/link` as a small state machine (`devices`, `issuedTokens`, `refreshTokens`, per-endpoint call counters).
- A single `ResponseDefinitionTransformerV2` computes every response from in-memory state; `@Volatile` toggles (`refreshStatus`, `torrentStatus`, `rejectAllAccess`, `downloadingTorrent`, `missingEnded`, `invalidTorrent`, `playbackMultiFile`, `invalidVerificationUrl`, …) let a test drive failure/edge scenarios.
- *Why real accounts are never hit:* the app's `oauth-url` and `realdebrid.base-url` are rewritten via `@DynamicPropertySource` to point at `sharedProvider.base`; the client literally cannot reach `real-debrid.com`. Credentials are synthetic (`client-id=public-test-client`), satisfying the `AGENTS.md` rule to use synthetic upstreams and credentials in tests.
- Error bodies are deliberately tagged `PRIVATE_*` so tests can assert those strings **never** leak into API responses or logs.

**Temporal test server — in-memory, time-skipping.** Workflows run against `io.temporal:temporal-testing`, never a deployed Temporal cluster.
- `application-test.yaml` sets `spring.temporal.test-server.enabled=true` and `start-workers=false`: the Boot context exposes an injectable `TestWorkflowEnvironment` but does **not** auto-start workers — a full-stack test (e.g. `SyncApiTests`) wires its own `WorkerFactory` so it controls activity implementations.
- `features/sync` ships the production starter with `temporal-testing` **excluded** (so the embedded test server never ships) and re-adds it as `testImplementation`; the pure workflow tests there use `TestWorkflowExtension` / a `forcedReplayWorkflowExtension` helper that forces replay on every task (`workflowCacheSize = 0`) and fails on any `NonDeterministicException`.

**Synthetic LLM + WireMock transports.** The identification model is replaced so no test calls a real model.
- `TestIdentificationModel` provides a `@Primary ChatModel` bean that always returns one tool-call (`report_unresolved`) — full-stack tests get a deterministic "no canonical identity" outcome without a GPU or network. It is imported alongside `TestcontainersConfiguration` by the shared base.
- Transport-level tests (`OpenAiTransportTests`, `GeminiTransportTests`, `TmdbClientTests`) use their own per-test `WireMockExtension` to assert the HTTP a provider client actually sends (headers, verbatim Unicode queries, redirect/key-leak protection, unknown-field tolerance).

**Shared test fixtures across modules (`testFixtures`).** Two feature modules apply the `java-test-fixtures` plugin and publish synthetic domain builders:
- `features/inventory` → `InventoryTestFixtures` (`testScanPolicy` / `testScanRequest` / `testScanScope`).
- `features/identification` → `IdentificationTestFixtures` (`testIdentificationPolicy` / `testEntrySnapshot`), which itself does `testFixturesApi(testFixtures(project(":features:inventory")))` — so an identification fixture can build on an inventory `ScanScope`, and consumers get both transitively.
- Consumers: `features/sync` tests and the `app` full-stack tier both `testImplementation(testFixtures(project(":features:inventory")))` and `…(":features:identification"))`. One set of correct-by-construction builders, reused wherever a `ScanScope` or `EntrySnapshot` is needed, instead of ad-hoc literals per test.

**The shared base + `Browser` helper.** `ApplicationIntegrationTest` is the abstract `@SpringBootTest` parent for every full-stack test in `app`.
- It imports `TestcontainersConfiguration` + `TestIdentificationModel`, sets synthetic properties (Tink encryption keyset, Google OIDC client id/secret, fast intervals), activates the `test` profile, and wires `MockMvcTester`.
- Its inner `Browser` drives real HTTP through `MockMvc` with a live `SESSION` cookie and CSRF token. `signIn()` installs a synthetic Google OIDC session; `connect()` replays the full Real-Debrid device-authorization dance against the synthetic provider; `login()` does both — so tests read like user journeys. (Note the split: **app identity is Google OIDC**; **Real-Debrid is a connected account**, authorized via device flow.)

**Architecture tests as executable boundaries.** `ArchitectureTests` (ArchUnit, in `app` where the whole classpath is assembled) fails the build when a dependency crosses an agreed seam.
- Feature packages must stay acyclic; `*WorkflowImpl` must not touch Spring/jOOQ/`java.net`/`java.sql`/connection/credentials or any `*Repository` (I/O belongs in Activities); provider adapters must not depend on app features or persistence.
- Two newer rules encode the hexagonal split: feature slices must depend on **capability ports** (`connection.CapabilityPorts` / `RealDebridAccess`), not on concrete `provider.realdebrid..` packages or clients; and read-only slices (`media`, `playback`) must not call mutating jOOQ (`insertInto`/`update`/`deleteFrom`/`delete`/`execute`).
- *Why a test and not a convention:* the determinism and layering rules in `AGENTS.md` are only real if CI enforces them.

## Topology — the app under test and its fakes

```mermaid
flowchart TB
    subgraph JVM["app module test JVM (all loopback)"]
        test["ApplicationIntegrationTest subclass<br/>+ Browser (MockMvc + SESSION cookie)"]
        app["real Spring context (all modules assembled)<br/>controllers · services · repositories · workflows"]
        subgraph fakes["in-JVM fakes — substitute each external boundary"]
            pg[("Testcontainers postgres:18<br/>@ServiceConnection · 127.0.0.1:random<br/>@Sql cleanup.sql before+after each test")]
            rd["TestRealDebrid (sharedProvider, WireMock)<br/>stateful OAuth + torrents + user + unrestrict<br/>base-url injected via @DynamicPropertySource"]
            tmp["Temporal TestWorkflowEnvironment<br/>in-memory · time-skipping · workers started by test"]
            llm["TestIdentificationModel<br/>@Primary ChatModel → report_unresolved"]
        end
    end
    test -->|"HTTP via MockMvc"| app
    app -->|"JDBC / jOOQ / Flyway"| pg
    app -->|"RestClient (rewritten URL)"| rd
    app -->|"WorkflowClient / activities"| tmp
    app -->|"Spring AI ChatClient"| llm
```
Every arrow terminates inside the JVM; nothing leaves `127.0.0.1`. `sharedProvider` is one `TestRealDebrid` reused across the whole run and `reset()` per test (`@BeforeEach`).

## Module → test layout (where each tier lives)

Harness legend: **E2E** = `@SpringBootTest` subclass of `ApplicationIntegrationTest` (all four fakes); **WF** = `TestWorkflowExtension`/`Environment` (+ forced replay); **CTX** = `ApplicationContextRunner`; **WM** = standalone `WireMockExtension`; **UNIT** = plain JUnit/mockk/Kotest.

| Module | Test source sets | Tiers present | Role in the suite |
|---|---|---|---|
| `app` | `src/test` (25 files) | E2E, CTX, WM, ArchUnit | the only full-stack tier; owns all four fakes and the boundary tests |
| `features/sync` | `src/test` | WF, UNIT | workflow determinism & activity-boundary tests (Temporal test server) |
| `features/identification` | `src/test` + `src/testFixtures` | CTX, UNIT | chat-client wiring, tools, entry mapping; publishes `IdentificationTestFixtures` |
| `features/inventory` | `src/testFixtures` only | — | publishes `InventoryTestFixtures`; its E2E behavior is proven in `app` |
| `features/connections` | `src/test` | UNIT | capability-port routing (`CapabilityRoutingTests`) |
| `connectors/real-debrid` | `src/test` | UNIT | refresh single-flight, request pacing, source validation, device-auth service |
| `connectors/tmdb` | `src/test` | WM | TMDB client HTTP contract |
| `platform/common` | `src/test` | UNIT | `parseRetryAfter`, `withLeaseCleanup` support |
| `platform/crypto` | `src/test` | UNIT | Tink keyset rotation & key-config errors (T4) |

**Takeaway: integration coverage is centralized in `app`; every library module keeps only the tests it can run without the full context, and shares domain builders through `testFixtures` rather than duplicating them.**

## Test topology — class → thread → harness → what it proves

Grouped by the thread each class exercises. Module prefix shown where it is not `app`.

### Identity & login → [T2 — Identity & Security](T2-identity-and-security.md)
| Test class | Module · Harness | What it proves |
|---|---|---|
| `UserIdentityTests` | app · E2E | Repeat Google sign-in preserves user/identity IDs; same email never merges distinct `(issuer,subject)`; concurrent first sign-ins converge without orphans; identity creation joins the login transaction; deleting a user removes its claims |
| `DeviceLoginTests` | app · E2E | Device approval creates one UUIDv7 connection with encrypted credentials; only health/CSRF public; attempts are user-bound; logout invalidates session; checkpoints/failures correlate without leaking secrets |

### Connect an account → [T3 — Connect an Account](T3-connect-an-account.md)
| Test class | Module · Harness | What it proves |
|---|---|---|
| `DeviceLoginTests` (authorization parts) | app · E2E | Device poll respects interval; resume-without-double-redeem; invalid upstream verification links rejected; DB leases admit one poll and fence stale/expired requests |
| `MultipleConnectionTests` | app · E2E | Connecting/disconnecting accounts preserves identity + session; another user's account can't attach; disconnect cascades only that connection's state |
| `DeviceAuthorizationServiceTests` | connectors/real-debrid · UNIT | Lease cleanup never masks the original failure; pending release preserves poll interval |

### Credentials & refresh → [T4 — Credentials & Encryption](T4-credentials-and-encryption.md)
| Test class | Module · Harness | What it proves |
|---|---|---|
| `CryptoTests` | platform/crypto · UNIT | Invalid keys explain required config without exposing the value; Tink rotation decrypts prior ciphertexts and enforces associated-data binding |
| `RealDebridAccessTests` | connectors/real-debrid · UNIT | Single-flight refresh: the loser reuses the winner's token (no second upstream refresh) and never reuses a new authorization; cleanup can't mask the original failure |
| `ConnectionTests` (refresh parts) | app · E2E | Expired credentials refresh once and persist rotated tokens **encrypted**; a second rejection forces reauthorization; refresh failure releases the lease and retains credentials; typed provider JSON without class metadata |

### Provider adapters & capability ports → [T5 — Provider Adapters](T5-provider-adapters.md)
| Test class | Module · Harness | What it proves |
|---|---|---|
| `CapabilityRoutingTests` | features/connections · UNIT | Router dispatches to the adapter matching the provider; fences stale `authorizationGeneration`; fails fast if two adapters claim one provider; rejects unknown connections |
| `RealDebridSourceTests` | connectors/real-debrid · UNIT | Malformed/mismatched source details can't become identification evidence; valid details keep Unicode paths, sizes, unknown fields |
| `RealDebridRequestPacingTests` | connectors/real-debrid · UNIT | Shared request-interval pacing honored |
| `TmdbClientTests` | connectors/tmdb · WM | Reserved chars + original Unicode reach the provider verbatim; unknown response fields survive |
| `OpenAiTransportTests` / `GeminiTransportTests` | app · WM + CTX | The exact HTTP each model transport sends; no SDK/Spring retry (Temporal owns it); no redirect carrying the API key; tool-loop/terminal-response handling |
| `ChatProviderConfigurationTests` | app · CTX | Correct chat model wired from `spring.ai.model.chat` |

### Connections & reads → [T6 — Connections & Reads](T6-connections-and-reads.md)
| Test class | Module · Harness | What it proves |
|---|---|---|
| `ConnectionTests` (read parts) | app · E2E | Summaries scoped to the signed-in user, never include credentials; a caller can't select another user's connections; owned torrent page preserves source data, drops private links, writes no local inventory; ownership + pagination checked **before** any provider call |

### Temporal foundations → [T7 — Temporal Foundations](T7-temporal-foundations.md)
| Test class | Module · Harness | What it proves |
|---|---|---|
| `TemporalConfigurationTests` | app · CTX | Starter alone invents no beans; Spring wires a worker; activity retries replay without repeating the activity; base config registers production workflows + named activities on virtual threads |
| `ActivityBoundaryTests` | features/sync · WF (activity) | Native activity boundary preserves cancellation and emits bounded outcome metrics without leaking private detail |
| `ActivityFailureTests` | features/sync · UNIT | Transient AI/DB failures retry without persisting private bodies; provider rate limits preserve `Retry-After` while client errors don't retry |
| `MaintenanceScheduleTests` | features/sync · WF | Maintenance workflow runs the purge activity and replays cleanly; registrar creates a non-overlapping Temporal schedule and reconciles an existing one while preserving operator pause state |
| `SyncExceptionHandlerTests` | features/sync · UNIT | RPC errors sanitized; start failures remain explicitly unconfirmed; missing execution distinct from missing namespace |

### The scan & sync end-to-end → [T8 — The Scan](T8-the-scan.md)
| Test class | Module · Harness | What it proves |
|---|---|---|
| `SyncWorkflowTests` | features/sync · WF | Parent bounds parallel scans, settles all children, replays deterministically; a failed child waits for siblings and halts the next window; cancellation reaches children and stays cancellation |
| `ScanCleanupTests` | features/sync · WF | Cleanup retries succeed; cleanup exhaustion preserves the original scan failure/cancellation |
| `SyncApiTests` | app · E2E (+ own `WorkerFactory`) | Full HTTP→parent/child workflow→activity→Postgres→synthetic-provider loop: two accounts sync to 6 entries; owned-only selection; conflict on concurrent sync; private values never surface in status; old run stays inspectable |
| `InventoryWorkflowTests` | app · E2E + WF | Request/scope round-trips through Temporal's converter **without** secrets; lost-ack returns committed completion without rescanning |
| `InventoryTests` | app · E2E | A stale scan can't issue HTTP with reauthorized credentials; epochs/attempts/markers fence older work; set-difference deletion; bounded statement/lock waits; first-observed metadata with presence advancing |
| `InventoryPropertyTests` | app · E2E (Kotest property) | Scan invariants hold across generated inputs |

### Identification → [T9 — Identification](T9-identification.md)
| Test class | Module · Harness | What it proves |
|---|---|---|
| `IdentificationRepositoryTests` | app · E2E | Acceptance is atomic, immutable, incremental; newer attempt/epoch/source-change fences stale acceptance; deleted/foreign entries can't be identified; observation states stay private |
| `IdentificationWorkflowTests` | features/sync · WF | Retry restarts one entry's failure without stopping others; cursor skips failed entries |
| `IdentificationContinuationTests` | features/sync · WF | Continue-as-new continuation across batches |
| `IdentificationChatTests` | features/identification · CTX + stub model | Client customizers/observations applied; terminal result survives per-attempt cloning |
| `IdentificationToolsTests` | features/identification · UNIT | Tool-call contract (`report_unresolved` etc.) |
| `EntryIdentifierTests` | features/identification · UNIT | Entry→snapshot mapping fed to the model |
| `IdentificationConfigurationTests` | app · CTX | Identification policy/beans wired from config |

### API, media, playback & cross-cutting → [T10 — API & Errors](T10-api-and-errors.md)
| Test class | Module · Harness | What it proves |
|---|---|---|
| `ApiExceptionHandlerTests` | app · UNIT | Missing failure messages get a safe public fallback; domain exceptions carry their own status/problem-type/`Retry-After` |
| `DomainSupportTests` | platform/common · UNIT | `withLeaseCleanup` keeps the primary failure and attaches cleanup as suppressed; `parseRetryAfter` handles seconds/RFC-1123/invalid headers |
| `MediaPaginationTests` | app · E2E | Media/entry endpoints traverse all pages via opaque keyset cursors and reject mismatched cursors |
| `PlaybackTests` | app · E2E | Single- and multi-video entries resolve playlist/stream tickets, enforce ownership, and revoke on disconnect |
| `ArchitectureTests` | app · ArchUnit (static) | Acyclic feature packages; `*WorkflowImpl` free of Spring/jOOQ/net/sql/repositories; adapters free of app features/persistence; feature slices use capability ports; read-only slices don't mutate the DB |

## The axiom answered — one end-to-end run, no real dependency touched

`SyncApiTests."one user can sync two selected accounts through the native parent and child workflows"` is the canonical whole-flow case, and it is an `app`-module test because only `app` has all four fakes. Trace which fake serves each step:

1. **Boot.** `@SpringBootTest` starts the real context assembled from every module. `TestcontainersConfiguration` starts `postgres:18` on a random loopback port; Flyway migrates; `@ServiceConnection` wires the datasource. `@DynamicPropertySource` points the Real-Debrid client at `sharedProvider.base`. `application-test.yaml` enables the in-memory Temporal test server (workers off). `@Sql cleanup.sql` empties the schema and resets epochs before the method; `@BeforeEach` `provider.reset()`s the stub.
2. **Login + connect (synthetic provider).** `Browser().login(42)` installs a synthetic Google OIDC session, then runs the real Real-Debrid device-authorization HTTP flow through `MockMvc`; `TestRealDebrid` issues device codes, `approve()` marks them, tokens are redeemed — all in-JVM. Two `service_connection` rows land in the container DB with **encrypted** credentials.
3. **Start sync (Temporal test server).** The test's own `WorkerFactory` registers the production `SyncWorkflowImpl`/`ConnectionScanWorkflowImpl`/`IdentificationWorkflowImpl` and real activity beans, then `POST /api/sync` returns `202` with a `runId`.
4. **Scan (all four fakes converge).** Activities page `/rest/torrents` on the synthetic provider (3 torrents each), upsert `debrid_entry` rows into the container DB under scan fences, then identification runs against `TestIdentificationModel` → every entry resolves to `UNRESOLVED`.
5. **Assert, privately.** The test blocks on the workflow result; the DB shows 6 entries and 2 completed connections; the status payload is scanned to prove that neither secrets (`accessToken`, `clientSecret`) nor server-only internal state (the credential-version `generation`; the raw `filename`) ever leak.

No real Postgres, no real Real-Debrid account, no deployed Temporal, no real model — yet the exact production code path ran.

## Design notes

1. **Why the full-E2E tier starts workers by hand.** `start-workers=false` keeps Boot from auto-starting a worker on a task queue the test wants to control, letting a test inject activity implementations (e.g. one that fails exactly one entry) to exercise exhausted-failure paths.
2. **Why the test server is excluded from the production starter.** `features/sync` excludes `temporal-testing` from the Temporal Spring Boot starter so the embedded test server never ships, and re-adds it as `testImplementation` (with the JUnit5 capability). The same pattern repeats in `app/build.gradle.kts`.
3. **Replay is the determinism gate.** The WF tier uses `forcedReplayWorkflowExtension` (`workflowCacheSize = 0`, fail on `NonDeterministicException`) and `WorkflowReplayer` — the concrete enforcement of "Workflows are deterministic; I/O belongs in Activities" (`AGENTS.md`), backed statically by `ArchitectureTests`.
4. **Private-body sentinels.** Stub error bodies are tagged `PRIVATE_*` precisely so assertions can prove redaction end-to-end: if such a string ever appears in an API response or captured log (`CapturedLogs`), the test fails.
5. **Why fixtures are modules, not a `test-support` jar.** `java-test-fixtures` gives each feature its own fixtures source set that ships only to consumers' test classpaths, with normal dependency edges (`identification`'s fixtures depend on `inventory`'s) — no separate module, no production leakage.

## Source files (where the harness lives)

- **Disposable Postgres:** [`app/src/test/kotlin/vault/medialibrary/TestcontainersConfiguration.kt`](../../app/src/test/kotlin/vault/medialibrary/TestcontainersConfiguration.kt); schema reset [`app/src/test/resources/sql/cleanup.sql`](../../app/src/test/resources/sql/cleanup.sql)
- **Synthetic Real-Debrid:** [`app/src/test/kotlin/vault/medialibrary/TestRealDebrid.kt`](../../app/src/test/kotlin/vault/medialibrary/TestRealDebrid.kt)
- **Shared E2E base + `Browser`:** [`app/src/test/kotlin/vault/medialibrary/ApplicationIntegrationTest.kt`](../../app/src/test/kotlin/vault/medialibrary/ApplicationIntegrationTest.kt)
- **Synthetic LLM:** [`app/src/test/kotlin/vault/medialibrary/TestIdentificationModel.kt`](../../app/src/test/kotlin/vault/medialibrary/TestIdentificationModel.kt); transports `OpenAiTransportTests.kt`, `GeminiTransportTests.kt`
- **Temporal WF helper:** [`features/sync/src/test/kotlin/vault/medialibrary/sync/TemporalTestSupport.kt`](../../features/sync/src/test/kotlin/vault/medialibrary/sync/TemporalTestSupport.kt)
- **Shared test fixtures:** [`features/inventory/src/testFixtures/kotlin/vault/medialibrary/inventory/InventoryTestFixtures.kt`](../../features/inventory/src/testFixtures/kotlin/vault/medialibrary/inventory/InventoryTestFixtures.kt), [`features/identification/src/testFixtures/kotlin/vault/medialibrary/identification/IdentificationTestFixtures.kt`](../../features/identification/src/testFixtures/kotlin/vault/medialibrary/identification/IdentificationTestFixtures.kt)
- **Boundary enforcement:** [`app/src/test/kotlin/vault/medialibrary/ArchitectureTests.kt`](../../app/src/test/kotlin/vault/medialibrary/ArchitectureTests.kt)
- **Test profile:** [`app/src/test/resources/application-test.yaml`](../../app/src/test/resources/application-test.yaml) (Temporal test server on, workers off, docker-compose off, synthetic OpenAI/TMDB keys)
- **Test deps / fixtures wiring:** [`app/build.gradle.kts`](../../app/build.gradle.kts) (`testImplementation` of the four-fakes stack + `testFixtures(project(…))`); `features/sync/build.gradle.kts` and `features/identification/build.gradle.kts` for the `java-test-fixtures` plugin and per-module test deps.

*(Provenance — per-file sha / tracked status — is in the frontmatter; the whole test tree is currently committed at 03ffcfb.)*

**Related:** [T1 — Data Model](T1-data-model.md) · [T2 — Identity & Security](T2-identity-and-security.md) · [T3 — Connect an Account](T3-connect-an-account.md) · [T4 — Credentials & Encryption](T4-credentials-and-encryption.md) · [T5 — Provider Adapters](T5-provider-adapters.md) · [T6 — Connections & Reads](T6-connections-and-reads.md) · [T7 — Temporal Foundations](T7-temporal-foundations.md) · [T8 — The Scan](T8-the-scan.md) · [T9 — Identification](T9-identification.md) · [T10 — API & Errors](T10-api-and-errors.md) · [X1 — Observability](X1-observability.md) (the `PRIVATE_*`/`failureType` safety this suite verifies) · [X2 — Build & Codegen](X2-build-and-codegen.md) (how the `temporal-testing` exclusion and `jooq.*` kover filter are declared). How these modules are assembled and bounded is [A1 — Module Architecture](A1-module-architecture.md).
