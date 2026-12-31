# 07 - Cross-cutting concerns, configuration surface, library opportunities, layout and test strategy

Scope: platform/infrastructure + `app` operations slices, every `@ConfigurationProperties`, `application.yaml`, the three build files,
and `app/src/test`. Citations: `ML:n` = `MediaLibrary.kt:n`, `Y:n` = `application.yaml:n`. Counts are from grep/wc on the checked-out tree
(facts); verdicts are judgments. Test timings come from `app/build/test-results/test` (written 31 Dec; 61 classes, 333 executions, 0 failures).

## 1. Summary (10,000 ft)

- The cross-cutting layer is mostly sound in intent and each piece is small. The excess is not in any one mechanism. It is in
  (a) **configuration**: 15 properties classes, ~74 typed properties, 102 distinct env placeholders in `application.yaml`, most of them
  tuning knobs nobody has ever changed (nothing is in production), plus a validation layer (`AuthorizationTimeouts`, 98 `require(` calls,
  a 165-line `IdentificationConfigurationValidator`) whose job is to stop those knobs being set inconsistently;
  (b) **two of everything** for LLM providers (OpenAI and Gemini);
  (c) **five unrelated "limit" mechanisms** and **two failure taxonomies** (HTTP ProblemDetail and Temporal ApplicationFailure);
  (d) Jackson annotations compensating for a Temporal payload converter that is not Kotlin-aware.
- Best single moves, in order of lines deleted per concept added: derive leases instead of configuring and validating them (S7.1);
  pick one LLM provider (S3.3); give Temporal a Kotlin-aware `DataConverter` (L1); make exceptions carry their ProblemDetail so
  `ApiExceptionHandler` shrinks (L7); let jOOQ codegen produce typed enums / non-null attributes (L8-L10).
- No library in the "functional/immutable" family (Arrow, kotlinx immutable collections, MapStruct, Commons) earns its place here.

## 2. Cross-cutting mechanisms: what, how big, necessary?

| Mechanism | Where | Size | Verdict |
|---|---|---|---|
| Encryption at rest (Tink AEAD) | `CryptoConfiguration` ML:1787-1815, `EncryptedJson` ML:2200-2240; 10 call sites (ML:1904,1920,2095,2190,6319,6336,6497,6533,7608,7706,7779,7890) | ~70 lines | Essential. Keep as is |
| Outbound HTTP pool | `OutboundHttpConfiguration` ML:6072-6101, `Y:138-141` | 30 lines + 2 props + reactor-netty | Needed behaviour, heavy mechanism (L11) |
| Outbound rate limits | `RateLimitingConfiguration/Interceptor` ML:6430-6456, RD pacing ML:6983-7020, Simkl pacing ML:7973-7987, Simkl write slot ML:9132-9154 | ~110 lines, 2 libs | Necessary, over-built and duplicated (L4) |
| Retries | none in process; deliberately disabled (`Y:36-37,51`, ML:2446, ML:2481); Temporal owns them (ML:821-826) | 0 | Good. Keep "one retry owner" rule |
| Failure classification (Temporal side) | `FailureClassifier` ML:2377-2411, `classifyHttpFailure` ML:2515-2537, `ActivityFailureTranslator` ML:710-820, `AiFailureClassifier` ML:890-1011, `UpstreamServiceException` ML:10108-10115 | ~300 lines | Needed (sanitised, retry-after-aware failures). Shrinks with one LLM provider |
| Failure presentation (HTTP side) | `ApiExceptionHandler` ML:1012-1139, `ApiProblem` ML:1140-1147, `ApiProblemDocumentation` ML:1148-1175, `SyncExceptionHandler` ML:9348-9407 | ~290 lines | Needed, but 25+ exception classes are mapped by hand (L7) |
| Concurrency helpers | see S2.5 | ~180 lines spread over 9 sites | Mixed |
| Observability | OTel starter, JSON logs, 3 custom metrics, `ActivityBoundaryInterceptor` ML:606-709 | ~120 lines + yaml 227-270 | Keep logs + traces. Metrics are thin (S2.6) |
| Request diagnostics | `RequestDiagnosticsFilter` ML:7099-7124 | 26 lines | Keep (support correlation) |
| Build metadata | `BuildMetadata*` ML:1330-1371, Temporal identity ML:9660-9686, `Y:134-136,227-231,236,267`, `Dockerfile:63-64`, `ActivityBoundaryInterceptor` `@Value` ML:640 | ~130 lines over 7 places | Needed intent, scattered (L12) |
| Runtime profiles | `local`, `local-oidc`, `gcp` (`Y:271-358`) | 35 yaml lines | Keep `local` and `gcp`. See S3.3 for `local-oidc` |
| Deadline coherence checks | `AuthorizationTimeouts` ML:1257-1315, `IdentificationPolicy.init` ML:2937-2953, `ScanPolicy.init`, `IdentificationConfigurationValidator` ML:2713-2877 | ~330 lines | Invariant is real, mechanism is wrong (S7.1) |

### 2.1 Encryption (keep)
Tink AEAD with a JSON keyset from `app.crypto.keyset-json`; payloads are Jackson JSON; an `EncryptionContext` (associated data) binds a blob to
`real-debrid:account:{user}:{externalId}` (ML:6729), `simkl:account:...` (ML:7734), device-approval state (ML:2192) or the literal `STREAM`
(ML:6288). Decrypt failures and Jackson failures both collapse to `UnreadablePayloadException` with no diagnostics (ML:2227-2237).
Playback tickets reuse the same primitive as stateless encrypted grants (ML:6287-6346). One primitive, one use pattern. Spring Security
`Encryptors` would lose keyset rotation and AAD, so reject it. Only tweak: `InsecureSecretKeyAccess` reads a plaintext keyset from an
env var; fine for this threat model but document it as the single secret that must be rotated out of band.

### 2.2 Outbound HTTP
Declarative `@ImportHttpServices` groups (`realdebrid`, `simkl-authed`, `simkl-public`) plus a shared Reactor-Netty `ConnectionProvider`
whose only purpose is `maxIdleTime(2s)` to dodge "Connection prematurely closed" on keep-alive sockets the provider has already closed
(comment ML:6089-6090). Redirects are forced to `dont-follow` and checked at startup (ML:1271), and base URLs are validated against
credentials/query/fragment (`requireHttpBaseUri` ML:2538-2550, 8 call sites). These are credential-safety rules: preserve.
Cost: `spring-boot-starter-webclient` is on the classpath only to supply Reactor-Netty for this one setting (`app/build.gradle.kts`),
while `spring-boot-starter-restclient` is also declared. See L11.

### 2.3 Rate limits: five mechanisms for one idea
1. Resilience4j `RateLimiter` with `limitForPeriod(1)`, i.e. a minimum-interval gate, for Real-Debrid (ML:7001-7020) and Simkl-authed (ML:7973-7987),
   exported to Micrometer via `TaggedRateLimiterMetrics` (ML:6430-6439).
2. A hand-written sleep-based slot for Simkl writes: `ReentrantLock` + `nextWriteAllowedAt` + `Thread.sleep` (ML:9041, 9132-9154) plus a
   second "lockout" state from an HTTP 400 body marker (ML:9124-9127).
3. A hand-written per-user sliding window with `synchronized` for `/media/resolve` (ML:5419-5453).
4. Temporal worker `max-task-queue-activities-per-second` and `max-concurrent-activity-executors`, 4 properties (`Y:10-12,25-27`).
5. A `Semaphore(detailConcurrency)` around Simkl detail fetches (ML:8065, 8088-8093).
All are per-process. The `gcp` profile runs "Cloud Run Service + Worker Pool" (`Y:315-317`), i.e. two processes that both reach Real-Debrid, and
the property comment says "Shared by all Real-Debrid HTTP calls in this process" (`Y:221`). The limiter is therefore not a global budget.
Flag for the owner (S9, Q4): either accept per-process as best effort, or confine provider calls to the worker process.

### 2.4 Failure classification
Two outputs from one concept ("what kind of failure, retry or not, how long to wait"):
- Temporal: `FailureCategory` (8 values, ML:2378-2387) + `Retryable/NonRetryable` (ML:2390-2406); a chain of `FailureClassifier` beans
  (Spring AI, OpenAI, Gemini; ML:890-1011) then a hard-coded `when` for Spring/jOOQ/provider exceptions (ML:729-791). Raw errors never
  become Temporal causes (comment ML:718-721). Retry-After propagates as the activity retry delay (ML:797-799).
- HTTP: ~18 `@ExceptionHandler` branches choosing among ~15 `urn:media-library:*` problem types (ML:1012-1139); a second
  advice for syncs (ML:9348-9407); 429 and 5xx Retry-After passthrough (ML:1110-1135).
The two share only `parseRetryAfterOrNull` (ML:7125-7148, 6 call sites) and `UpstreamServiceException.retryable`. `FailureClassifier` as
an open SPI exists solely because provider SDK exceptions differ; with one LLM provider it has one real extension (S3.3) and could be a
single `when`. The `retryable` flag on exceptions and the classifier `when` overlap (ML:745-755 re-derives it).

### 2.5 Concurrency helpers (inventory)
| Site | Mechanism | Lines |
|---|---|---|
| `releaseOnFailure` ML:7083-7098, used at ML:1774, 2048, 7803 | try/catch + suppressed cleanup error; 3 uses | 16 |
| Guava `Striped.lock(256)` ML:8890/8913 and ML:10450/10456 | per-account in-process mutex | 2 sites |
| Guava `CacheBuilder` ML:8071, 8464, 10451 | cooldown / retry-at maps | 3 sites |
| Enrichment cache: `ConcurrentHashMap` + TTL + manual eviction ML:5315-5388 | duplicate of the Guava cache above | ~25 |
| Virtual-thread fan-out per request ML:5326-5356 | two calls in parallel, `runCatching` each | 30 |
| Single-flight `ConcurrentHashMap<_, CompletableFuture>` ML:8067, 8463 | dedupe running refresh/enrich | 2 sites |
| `Thread.startVirtualThread` ML:8389 | fire-and-forget (Simkl checkin) | 1 |
| `AsyncTaskExecutor` qualifier ML:8062, 8459 | Spring executor for refresh | 2 |
Judgment: `releaseOnFailure` is the right-sized idiom for "claim a DB lease, release it only if the work fails" and stays. The in-process locks
and single-flight maps are optimisations. If the DB fences (generation/lease checks) are the correctness guard, as ARCHITECTURE.md states, these can
be removed one at a time without behaviour change, which also removes the multi-process caveat. See L3.

### 2.6 Observability
Boot structured JSON logs (logstash format, `Y:263-268`), `buildSha` added to every line, OTel starter with tracing on (sampling 1.0,
`Y:247-256`), OTLP exporters off, actuator exposes `health,info`. Custom metrics: `media.library.activity` timer and
`media.library.activity.failures` counter (ML:608-609, 656-696) and `vault.identification.decisions` (ML:2299). Three metrics, one of
them (limiter gauges) via Resilience4j. Fine and small. Inconsistencies to fix at layout time: two logging APIs (kotlin-logging in 19 files
vs `LoggerFactory` at ML:5313), and `ObservabilityConfigurationTests` verifying Boot's own MDC wiring (51 lines of testing the framework).

## 3. Configuration surface

### 3.1 Inventory (facts)
`@ConfigurationProperties` classes (15 annotated, one nested policy), typed properties counted from constructors:

| Prefix | Class (ML line) | Props | Essential vs. tuning |
|---|---|---|---|
| `app.build` | `BuildMetadata` 1338 | 3 | 1 essential (sha) |
| `app.connections` | `ConnectionProperties` 1627 | 1 | derivable (lease) |
| `app.crypto` | `CryptoProperties` 1789 | 1 | essential secret |
| `app.real-debrid` | `DeviceAuthorizationProperties` 1834 AND `RealDebridProperties` 6984 (two classes, one prefix) | 1 + 4 | clientId, oauthUrl essential; 3 leases/pacing are tuning |
| `app.gemini` | `GeminiClientProperties` 2419 | 3 | variant-only |
| `app.identification` | `IdentificationPolicy` 2909 (also a Temporal payload) | 11 | model essential; 10 tuning/versioning |
| `app.identity` | `IdentityProperties` 3682 | 3 | all defaults; could be constants |
| `app.http.outbound` | `OutboundHttpProperties` 6073 | 2 | tuning |
| `app.playback` | `PlaybackProperties` 6166 | 3 | video suffixes is domain data, not config |
| `app.inventory.scan` | `ScanPolicy` 7169 (also a Temporal payload) | 6 | tuning |
| `app.simkl` | `SimklProperties` 8405 | 11 (5 not in yaml) | clientId essential |
| `app.sync` | `SyncProperties` 9499 | 12 | taskQueue names, 4 throughput knobs, versioning pair, 4 cleanup knobs |
| `app.tmdb` | `TmdbProperties` 9893 | 4 | apiKey essential |
| `app.watchlist` (+ `.metadata`) | `WatchlistProperties` 10628, `WatchlistMetadataPolicy` | 4 + 5 | all tuning |
Plus Spring-owned: Temporal workers block (`Y:3-33`, 30 lines duplicating `SyncProperties` values via `${app.sync.*}`), Spring AI (`Y:34-88`),
`spring.http.*` (`Y:89-100`), datasource/hikari (`Y:101-107`), session/cookies, management/otel/logging (`Y:227-270`).
Totals: `application.yaml` 358 lines, 4 documents (default 138 value lines, `local` 6, `local-oidc` 5, `gcp` 24); 102 distinct `${ENV}`
placeholders; 98 `require(` calls and 43 `@get:` constraints in the main file; `@Validated` on 7 classes.

### 3.2 Essential versus not
- Genuinely environment-specific (about 16): `CONNECTION_ENCRYPTION_KEY`, `TMDB_API_KEY`, `SIMKL_CLIENT_ID`, `GOOGLE_CLIENT_ID/SECRET`,
  one LLM key + `IDENTIFICATION_MODEL`, `DB_URL/USERNAME/PASSWORD`, `TEMPORAL_TARGET/NAMESPACE/API_KEY`, `PORT`, `POSTGRES_PORT` (dev).
  `REAL_DEBRID_CLIENT_ID` has a published default.
- Test-only seams exposed as env vars: `*_BASE_URL` (6), `TMDB_IMAGE_BASE_URL`, `REAL_DEBRID_OAUTH_URL`. WireMock tests can set these with
  `@DynamicPropertySource`; keep the properties, drop the `${ENV:default}` indirection.
- Tuning knobs with defaults, no evidence anyone tuned them (about 60): all timeouts, intervals, page sizes, concurrency, jitter, TTLs.
  Bean Validation ranges on each (`IdentificationPolicy` `batchSize in 1..100`, `concurrency in 1..16`, etc.) are code for configuration
  that has no second value.
- Pointless properties: `app.identification.prompt-version` must equal a Kotlin constant or startup fails (ML:2747-2751), so it is
  not configuration; `identification-version` and `metadata-version` are cache-bust integers that are versioning data (belongs in code
  next to the prompt); `app.schema-verification.enabled` (ML:7347) is undocumented; `OUTBOUND_HTTP_POOL_NAME` is cosmetic.

### 3.3 Toggles for unused variants (proposed cuts)
- **Two LLM providers** (`APP_AI_PROVIDER`, `Y:34-88`): OpenAI Responses and Gemini/Vertex, selected via
  `@ConditionalOnProperty` at ML:912, 986, 5480. Variant-specific footprint (lines): `GeminiClientProperties` 22 + `GeminiConfiguration` 81;
  `OpenAiFailureClassifier` ~72 + `GeminiFailureClassifier` ~25; `OpenAiModelResponseValidator` 16 (Gemini has no equivalent, so
  behaviour already differs per provider); `IdentificationConfigurationValidator` 165 (of which `validateOpenAi` ~35, `validateGoogleGenAi` ~75);
  yaml: `Y:48-72`, `Y:146-152`, `Y:332-338`, `Y:349-352`, 16 env vars (6 OPENAI_*, 8 GEMINI_*/VERTEX_*, 2 GOOGLE_*); two Spring AI starters and
  their SDKs (openai-java, google-genai, OkHttp, google-auth); tests `GeminiTransportTests` 222, `OpenAiTransportTests` 261,
  `ChatProviderConfigurationTests` 176, `IdentificationConfigurationValidatorTests` 207, `IdentificationConfigurationTests` 95.
  Removing the non-chosen provider deletes roughly 200-250 main lines, ~25 yaml lines and ~450-600 test lines, and collapses the validator to
  about 30 lines. The `prod` profile targets Vertex/Gemini Flex (`Y:332-355`) while the default is OpenAI (`Y:35-38`); the owner must pick (Q1).
  Spring AI's `ChatModel` abstraction already makes a later switch a dependency + yaml change, so keeping both "just in case" buys nothing.
- **`local-oidc` profile** (`Y:296-312`, compose service `oidc`, `GOOGLE_ISSUER_URI`, `OIDC_PORT`, one `RuntimeProfilesTests` case): dev convenience,
  about 40 lines of config and zero Kotlin. Keep unless local Google OAuth is already the default (Q2).
- **Temporal worker versioning**: `deployment-name`/`build-id` (ML:9510-9511, 9515-9517), `TemporalWorkerVersioningConfiguration` ML:9687-9708
  (22 lines), `Y:355-356`. Off by default. Cut now, re-add on first real deploy (Q3). About 35 lines + test share.
- **Flex service tier** (`GeminiServiceTier`, ML:2413-2416, `Y:350-352`, validator branches ML:2825-2845): only meaningful if Gemini is kept.

### 3.4 Duplicated validation
The same rule is stated twice: `@get:DurationMin(seconds=1)` plus `require(>= 1s)` in `DeviceAuthorizationProperties` (ML:1834-1843), `ScanPolicy`
(ML:7166-7200), `GeminiClientProperties` (ML:2419-2431), `PlaybackProperties` (ML:6166-6180). Pick Bean Validation
(constraint on the property, reported with the property path by Boot's `BindValidationFailureAnalyzer`) for single-field rules
and a single `@PostConstruct`-style cross-field check for the deadline relations. Saves about 40 lines and one failure style.

### 3.5 S7.1 proposal: derive, do not configure-and-validate
`AuthorizationTimeouts` (ML:1257-1315) reads six properties objects plus `spring.http.serviceclient.*` to prove four leases exceed the
provider request budget; `RuntimeProfilesTests` (99 lines) exists to test it; `IdentificationPolicy` and the Gemini validator prove
`request < heartbeat < attempt < total`. The invariant is real: a lease shorter than the provider exchange lets two workers hold the same
authorization or refresh (ARCHITECTURE.md lease/generation rules). But the lease values are internal. Define one `Deadlines` value
(connect, read, pacing wait per provider, from the HTTP client config) and compute
`refreshLease = oauthBudget + margin`, `authorizationLease = approvalBudget + margin`, `heartbeat = requestTimeout + margin`.
Deletes `connections.refresh-lease`, `real-debrid.authorization-lease`, `simkl.authorization-lease`, `DeviceAuthorizationProperties`,
`ConnectionProperties`, `AuthorizationTimeouts` and most of the profile tests: about 90-110 lines, 4 properties, 4 env vars, and the whole class
of "someone raised a timeout and a lease became too short" misconfiguration becomes unrepresentable.

## 4. Build files

Facts: root `build.gradle.kts` 120 lines + `app/build.gradle.kts` 239 + `libs.versions.toml` 114 (92 entries) + `settings.gradle.kts` 5 +
`Dockerfile` 67 + `compose.yaml` 89. 65 dependency declarations in `app`. Quality plugins: Spotless+ktlint, detekt (66-line config, separate
embedded Kotlin pin), Kover (verification disabled `onCheck=false`, no coverage report is produced in `build/reports`). Dependency locking on all
configurations (`gradle.lockfile`, `settings-gradle.lockfile`). Java 25, Kotlin 2.5.0, Boot 4.2.0, Spring AI 2.1.0, jOOQ 3.21.10, Temporal 1.41.1.
- The root project exists only to configure one subproject (`subprojects { if (childProjects.isNotEmpty()) return }`, `include(":app")`). A single
  module needs one `build.gradle.kts`; the `subprojects` block, `catalog` alias and the `java-test-fixtures` hook (unused) disappear. About 50 lines.
- `app/build.gradle.kts:12-70`: ~60 lines of guard rails for the codegen database (port collision checks, three env vars, `docker compose up codegen`
  `Exec` task, a regex forbidding `mydatabase`). Real-Postgres codegen is correct (PG enums, jsonb, partial indexes defeat jOOQ `DDLDatabase`/H2: reject that).
  Evaluate a purpose-built Gradle plugin that starts a throwaway container, runs Flyway and invokes jOOQ (unverified, e.g. `dev.monosoul.jooq-docker`)
  against the current hand-rolled task: only worth it if it removes the compose `codegen` service and the guards.
- Redundant or questionable dependencies: `spring-boot-starter-webclient` (only for Reactor-Netty, L11); `spring-boot-starter-restclient` AND
  `spring-boot-http-client` AND `spring-web` AND `spring-context` AND `spring-tx` declared explicitly although starters bring them;
  `micrometer-core` + `resilience4j-micrometer` (L4); two Spring AI starters (S3.3); `error_prone_annotations` constraint hack for Guava;
  `spring-boot-starter-opentelemetry` with all exporters disabled (keeps trace ids in logs; acceptable);
  `swagger-annotations-jakarta` + `springdoc` (kept only for `openapi.json` export and `@Parameter(hidden)` ML:1252, springdoc disabled in `gcp`).
  Explicit-versus-BOM mixing in the catalog is fine.
- Test deps: mockk, kotest-property (1 use: `InventoryPropertyTests`), archunit, assertj, wiremock-standalone, testcontainers, temporal-testing (declared twice
  at `app/build.gradle.kts` test block), spring-boot test starters (10). `exportOpenApi` is a second `Test` task that regenerates `openapi.json`.
- Gradle: parallel + caching + configuration cache on; tests run in one fork on purpose (shared Testcontainers DB, `gradle.properties` comment).

## 5. Test suite

### 5.1 Layout (facts)
71 files / 11,451 lines under `app/src/test/kotlin`; **all 71 declare `package vault.medialibrary`** although files sit in leftover sub-directories from the
module split (`realdebrid/`, `sync/`, `inventory/`...). 322 `@Test/@ParameterizedTest/@Property` annotations, 333 executions, 61 classes run.
Resources: `application-test.yaml` (16 lines), `sql/cleanup.sql` (1 `TRUNCATE ... CASCADE`), `sql/library.sql` (58), `identification/evaluation-cases.json` (50).
Wall time 103.9 s total, serial.

| Tier | Classes | How |
|---|---|---|
| Full-context integration (`ApplicationIntegrationTest`, 233 lines) | 18 | `@SpringBootTest` + MockMvcTester + one shared `postgres:18` Testcontainer + in-JVM `TestRealDebrid` WireMock fake (395 lines) + `cleanup.sql` TRUNCATE before AND after every test; synthetic Tink key, Google client, RD lease overrides |
| Temporal workflow tests | 11 | `TestWorkflowEnvironment` (test server) against real activities and DB |
| `ApplicationContextRunner` config tests | 8 | `RuntimeProfilesTests` 99, `ObservabilityConfigurationTests` 51, `ChatProviderConfigurationTests` 176... |
| Plain unit tests | ~25 | mockk (15 files), WireMock (7 files), AssertJ; classifier, codec, retry-after, rate-limit interceptor, release-on-failure, tools, usage accumulator |
| Structure | 1 | `ArchitectureTests` 101: 4 ArchUnit rules |
| Contract | 1 | `OpenApiContractTests` 54 compares generated spec to committed `openapi.json` |
Fixtures: `TestRealDebrid` (395), `TestIdentificationModel` (42), `IdentificationTestFixtures` (47), `InventoryTestFixtures` (35), `InventoryFixtures` (7),
`CapturedLogs` (22), `TemporalTestSupport` (27). Provider fakes: RD is a stateful WireMock re-implementation (devices, tokens, torrents); Simkl/TMDB/OpenAI/Gemini
are per-test WireMock stubs.

### 5.2 Slowest classes (seconds, tests)
`ConnectionTests` 15.4 (21), `SyncApiTests` 9.7 (10), `IdentificationContinuationTests` 7.2 (1), `DeviceLoginTests` 7.2 (16), `InventoryWorkflowTests`
6.9 (7), `GeminiTransportTests` 6.8 (15), `SimklPublicationTests` 5.7 (6), `IdentificationRepositoryTests` 5.2 (12), `InventoryTests` 4.2 (21),
`ChatProviderConfigurationTests` 4.1 (5). The top 8 are 64 s of 104 s (62%). They are the classes that boot the full context (~1 s amortised) and use
Temporal test server or poll. `IdentificationContinuationTests`: one test, 7 s (workflow time skipping or real waits; worth checking).

### 5.3 What is tested well
Fencing/lease behaviour through real Postgres (`InventoryTests`, `ScanCleanupTests`, `MultipleConnectionTests`, `SimklPublicationTests`,
`UserIdentityTests`, `IdentificationRepositoryTests`), provider wire contracts (`SimklClientTests`, `SimklOAuthClientTests`, `TmdbClientTests`,
transport tests), crypto, retry-after, release-on-failure, rate limiting interceptor, the OpenAPI contract, workflow histories.

### 5.4 Gaps (from symbol and endpoint grep; "no reference" means not named in any test)
- `StaleEntryPurgeWorkflowImpl` (registered `Y:19`) has zero references in tests.
- No direct tests, only incidental HTTP coverage, for `PlaybackService`, `WatchStatusWriter` (1 endpoint test), `LibraryCursor`/`keysetPage` (one invalid-cursor
  assertion), `MediaEnrichmentService` cache and partial-failure rule (ML:5367-5374), `ModelResponseValidator` (2 files), `artworkPath`, `InventoryPublication` (0 direct references).
- No negative-path test for the `gcp` profile as a whole (only property-level assertions in `RuntimeProfilesTests`).
- `ArchitectureTests` rules are name heuristics (`*Repository`, facade `MediaLibraryKt`, a hard-coded set of three workflow names) and now tautological after the file merge;
  `ArchitectureTests` also misses `StaleEntryPurgeWorkflowImpl` and `MaintenanceWorkflowImpl`.
- Kover is configured but does not gate and produces no report, so there is no measured coverage; this analysis uses reference grep only.
- Tests that assert framework behaviour: `ObservabilityConfigurationTests` (Boot MDC), parts of `RuntimeProfilesTests` (Boot property binding).

## 6. LIBRARY OPPORTUNITIES

Format: candidate / what it deletes (cites) / net concept cost / verdict. "Verify" marks claims not run, since this task is read-only.

**L1 Temporal Kotlin-aware `DataConverter` (temporal-kotlin `KotlinObjectMapperFactory`) - RECOMMEND.**
Temporal's default converter is a plain Jackson 2 mapper with `JavaTimeModule`/`Jdk8Module` and field visibility, no Kotlin module (SDK docs; confirmed
by grepping temporal-sdk 1.41.1: no reference to `KotlinObjectMapperFactory`). That is why Temporal payload classes carry `@param:JsonProperty("sameName")`
and `@JsonCreator constructor`: 9 `@JsonCreator` and ~40 camelCase `@param:JsonProperty` (ML:1600-1700, 2800-2950, 3500, 7154-7207, 9633-9641), a bug class where a new
field without annotation silently fails on replay. `temporal-kotlin` and `jackson-module-kotlin 2.21.8` are already on the runtime classpath (`app/gradle.lockfile:16`).
Add one `@Bean DataConverter` (starter picks up a `DataConverter` bean per its README; verify for the root namespace) built on `KotlinObjectMapperFactory`.
Deletes ~50 annotation lines and removes the config-class-as-wire-DTO hazard (`IdentificationPolicy`, `ScanPolicy`). Net: +5 lines, +0 concepts.
The remaining ~21 `@param:JsonProperty` are real snake_case wire names (RD ML:6788-6824, Simkl ML:7479-7486, 8600-8626, 9009): replace with
`@JsonNaming(SnakeCaseStrategy)` on those DTOs or a naming strategy on the provider's converter where 3+ fields share it (RECOMMEND, -10 lines).

**L2 Arrow (core, `Either`/`Raise`, resilience, fx-coroutines) - REJECT.**
Error handling here is exception based because the two frameworks that consume it are: Spring `@ExceptionHandler` (ML:1012-1139) and Temporal, which needs thrown
`ApplicationFailure` (ML:790-819). `Either` would add a second error channel and a translation at each boundary. Arrow `Schedule`/`CircuitBreaker`: retries are
owned by Temporal (S2.2). `parMap`/fx: no coroutines in the codebase. Validated/`NonEmptyList`: Bean Validation covers it. Net: adds ~4 modules and a paradigm for zero deleted lines.

**L3 Guava (already a dependency; used at `Striped` x2, `CacheBuilder` x3) - KEEP, USE MORE NARROWLY.**
Use `CacheBuilder` for the enrichment cache and replace the hand-rolled TTL map (ML:5315-5388: `CachedEnrichment`, `putCache`, eviction, ~25 lines) with
`maximumSize(2000).expireAfterWrite(12h)` (the existing value, ML:5297); keep the "cache only if both calls succeeded" rule at ML:5367. Net -25 lines, 0 new.
`Striped` has no stdlib equivalent; keep only if a DB fence does not already make the in-process lock redundant (S2.5). Prefer deleting the lock to keeping it.
Guava `RateLimiter` could replace Resilience4j but admits bursts after idle, which differs from `limitForPeriod(1)`; see L4. Caffeine would be a drop-in with a new dependency: reject, not worth it.

**L4 Resilience4j `RateLimiter` -> one small `Pacer` - RECOMMEND (moderate).**
Today: Resilience4j + `resilience4j-micrometer` for a min-interval gate (ML:6430-6456, 7001-7020, 7966-7987) AND a separate sleep-based
write slot (ML:9132-9154, plus `writeInterval` ML:8415). A 15-line `Pacer(interval, maxWait, clock)` with `acquire()` serves RD, Simkl-authed and Simkl writes, and is testable with a fake clock
(the current Simkl write slot calls `Thread.sleep`). Deletes 2 deps, `RateLimitingConfiguration` (10), `awaitWriteSlot` + `ReentrantLock` (~25), one of two pacing concepts; loses limiter gauges
(low value). Net -35 lines, -2 deps, +1 class. Alternative with fewer changes: keep Resilience4j and route Simkl writes through it.

**L5 Apache Commons (Lang/Collections/IO) - REJECT.**
Nothing to delete: no string/collection utility duplication was found; `parseRetryAfterOrNull` (ML:7125-7140) and `toSecondsCeiling` (ML:7143-7148) are 20 lines of java.time and not in Commons.

**L6 kotlinx.collections.immutable - REJECT.**
0 current uses (no `persistentListOf`). Data classes expose `List`/`Set` read-only interfaces, nothing mutates after construction, and persistent collections would need Jackson (two majors),
jOOQ and Temporal converter support. No bug class to remove.

**L7 Spring `ErrorResponseException`/`ErrorResponse` + `spring.mvc.problemdetails.enabled` (already `true`, `Y:87`) - RECOMMEND.**
Spring renders any exception implementing `ErrorResponse` as RFC 9457 without an `@ExceptionHandler` (reference docs, "Error Responses"). Make the ~25 domain exceptions extend one
`ApiException(status, type, detail, headers)`; then `ApiExceptionHandler` keeps only `RestClientResponseException` (Retry-After passthrough, ML:1110-1135) and `AccessDeniedException`.
Deletes about 70 of 128 lines (ML:1012-1100) and the `if (error is X) "type"` lookups (ML:1043-1066), and removes the "added an exception, forgot the handler, got a 500" bug class.
The `instance` override (ML:1019-1021, comment "Spring otherwise populates instance with the bearer URL"): Spring Framework 7.1 no longer sets `instance` to the path (reference docs note); verify against the resolved
Spring version and delete the override and its test if confirmed. Net: +1 class, -70 lines. `SyncExceptionHandler` (ML:9348-9407) collapses the same way.

**L8 jOOQ forced enum converters / Postgres enums - RECOMMEND.**
`ServiceProvider` is already the jOOQ-generated PG enum (ML:289). Other enums are Kotlin duplicates of string columns converted by hand: `MediaType.valueOf(requireNotNull(row[MEDIA.TYPE]))` (ML:4527, 4639),
`WatchStatus.stored`/`fromStored` (ML:10223-10234; ~7 uses), `SyncState.visibilityValue` (ML:9478), `ObservationStatus.name` comparisons (ML:2970). Declare PG enums in migrations (one source of truth, DB-enforced)
or add `forcedType { userType=...; isEnumConverter=true; includeExpression=".*\\.STATUS" }` (jOOQ 3.21 manual, verified). Deletes the `stored`/`code`/`literal` plumbing (24 sites) and removes
silent drift (the whole `ServiceProviderSchemaVerifier`, ML:7343-7373, becomes redundant because the Kotlin type is generated from the same migrations: delete it, -31 lines). Net: 0 new concepts.

**L9 jOOQ Kotlin nullability and POJOs (`kotlinNotNullRecordAttributes`, `kotlinNotNullPojoAttributes`, `pojosAsKotlinDataClasses`) - RECOMMEND for flat reads.**
Codegen currently sets none (`app/build.gradle.kts` generator block). 38 `requireNotNull(row[X])` lines (89 `requireNotNull` total) exist to un-null NOT NULL columns, e.g. ML:4524-4537.
With the flags, `fetchInto(TablePojo::class.java)` / `.into(TABLE)` give non-null attributes; joined or derived projections keep explicit lambdas. Also deletes table-shaped read data classes and the
`snapshot()` mappers that `ArchitectureTests` special-cases (ArchitectureTests:49-61). Estimate -60 to -100 lines and fewer data classes; Net: 0 concepts (codegen options). Risk: generated POJO names leak into
signatures; confine them to repositories.

**L10 jOOQ `INSTANT` forced type / DefaultRecordMapper into Kotlin constructors - RECOMMEND (small).**
25 `OffsetDateTime` mentions, 8 `.toInstant()`, 7 `atOffset/ZoneOffset.UTC` conversions exist because `timestamptz` generates `OffsetDateTime` (`databaseNow` ML:1822-1825). A forced type to `Instant` on timestamptz
columns removes them (verify the `INSTANT` forced type name in 3.21). `DefaultRecordMapper` to Kotlin data classes works with constructor parameter names (`javaParameters = true` is already set, root `build.gradle.kts`) and
could replace `keysetPage(transform=...)` lambdas for flat shapes (verify on one query first).
**jOOQ `multiset`/nested records: HOLD.** 0 uses, no read model currently needs a nested collection (library and watchlist are flat keyset pages, ML:4428-4734, 10656-10919). Revisit for a movie-detail read that
returns copies inline; do not adopt pre-emptively.

**L11 Replace Reactor-Netty pool config with the JDK client - INVESTIGATE (medium confidence).**
`OutboundHttpConfiguration` (30 lines) + `OutboundHttpProperties` + `spring-boot-starter-webclient` exist only to evict idle keep-alive sockets after 2 s. `ClientHttpRequestFactoryBuilder.jdk()` with the JDK keep-alive timeout system property
(`jdk.httpclient.keepalive.timeout`) could achieve the same and drop a reactive stack from a servlet app. Needs one test against the RD fake before adopting. Net -35 lines, -1 starter, -2 properties.

**L12 Spring Boot `buildInfo()` / `BuildProperties` + `info.build` - RECOMMEND (small).**
`springBoot { buildInfo { properties { additional = ... } } }` writes `META-INF/build-info.properties`; Boot then exposes it in `/actuator/info` (`Y:227-231`) and as a `BuildProperties` bean. Replace `BuildMetadata`, `normalizeBuildSha`
(ML:1330-1344), `info.build.*`, `management.opentelemetry.resource-attributes`, `logging.structured.json.add.buildSha` hand-wiring, and the third copy in `ActivityBoundaryInterceptor` (`@Value`, ML:640). Keep `RequestDiagnosticsFilter`.
Deletes ~40 lines and 3 env vars (`APP_BUILD_SHA/ID`, `K_REVISION` stays for Cloud Run). Net: 0 concepts.

**L13 MapStruct - REJECT.** Kotlin needs kapt (no KSP support), and the mappings are jOOQ row to domain (not bean to bean). L9/L10 remove those mappings at the source. **Lombok** does not apply to Kotlin (data classes,
`copy`, properties and `@JvmInline` cover it).

**L14 Spring Framework 7 resilience annotations (`@ConcurrencyLimit`) - REJECT for now.** Would replace one `Semaphore` (ML:8065-8093, 8 lines) at the price of proxying and `@EnableResilientMethods`.

**L15 Kotlin language/stdlib - RECOMMEND, small.** Collapse `FailureClassification.Retryable/NonRetryable` x `FailureCategory` (ML:2378-2406) into one data class (`type`, `category`, `retryAfter?`, `httpStatus?`);
`retryable` is derivable from the category, and `ActivityFailureTranslator` already re-derives it (ML:745-755): about -15 lines and one fewer type to keep in sync. The enrichment fan-out (ML:5326-5356) is
reasonable as written; whether it needs parallelism at all is Q5.

Combined estimate of the library moves above: about -400 to -550 main lines, -4 dependencies (Resilience4j x2, webclient starter, one LLM SDK stack with S3.3), no new libraries.

## 7. Consolidated proposal: make leases and deadlines derived (see S3.5)
Covered in S3.5. It is listed here because it is the largest single cross-cutting simplification and is not a library.

## 8. Physical layout for the final single-module codebase

One Gradle module, package by vertical slice, one file per concept family (not one file per class, not one mega-file). Names are placeholders pending the semantics work in the other analyses.

```
vault.medialibrary
  VaultApplication.kt          main, Clock bean
  platform/                    knows nothing about any slice
    Crypto.kt                  Tink loader + EncryptedJson (+ EncryptionContext)
    Http.kt                    outbound client factory, requireHttpBaseUri, Retry-After parsing, Pacer
    Failure.kt                 FailureClass (retryable?, category), HTTP classification, ApiException + ProblemDetail helpers
    Db.kt                      databaseNow, keyset pagination helper, CursorCodec
    Observability.kt           request-id filter, build info, metric names
    Config.kt                  Deadlines (derived leases) + shared property types
  identity/                    User, OIDC user service, SecurityConfiguration, AuthController, UserRepository
  accounts/                    linked account (the one concept for a user's connection to a provider), authorization flows,
                               credential refresh, the role interfaces and ONE registry (Inventory/WatchStatus/Playback roles)
  integrations/                adapters only; depend on accounts + platform, never the reverse
    realdebrid/  (Client, OAuth, Models, Properties, role impls)
    simkl/       (Client, OAuth, Sync, Writes, Models, Properties, role impls)
    tmdb/        (Client, Models, Properties)
    llm/         (one provider: model config, failure classifier, response validator)
  inventory/                   scan, publication, entries, cleanup
  identification/              identifier, tools, policy, repository, usage accounting
  catalog/                     movie, external ids, metadata
  library/                     browse queries, detail, availability, copies
  watch/                       watch status, watchlist reads, status writer, publish/refresh to the watch-status provider
  playback/                    tickets, service, controller
  jobs/                        Temporal only: workflows, activities, options, interceptor, schedule registrar, sync API
resources/db/migration/        Flyway (squash V1..V18 into one baseline since nothing is deployed)
resources/application.yaml     one default document + `local` + `gcp`
```
Rules: slices depend on `platform` and (for adapters) on role interfaces owned by `accounts`; `jobs` may depend on every slice but nothing depends on `jobs`;
controllers sit in their slice, not in a `web` folder; repository classes sit next to their slice's service (one repository per aggregate, not per noun).
Enforce with ArchUnit `slices().matching("vault.medialibrary.(*)..").should().beFreeOfCycles()` plus allowed-dependency rules,
which replaces the current filename heuristics. Properties live next to their slice and are bound by one `@ConfigurationPropertiesScan`.
Build: one `build.gradle.kts`, `settings.gradle.kts` with only `rootProject.name`.

## 9. Test strategy for the final layout

1. **Pure unit tier (no Spring, no DB, milliseconds):** failure classification, Retry-After, pacing with a fake clock, cursor codec, Tink round trip, URL/derived-deadline rules,
   tool schema validation, response projection, identification decision logic. Property tests (kotest) where an invariant exists: cursor round trip, deadline derivation, classification totality.
2. **Repository/SQL tier on one shared Postgres 18 Testcontainer** (Flyway baseline, no mocks): the write protocols from ARCHITECTURE.md as executable specs: atomic inventory publication,
   grant generation and lease fencing, owner-scoped identification, fenced watch writes. Use the transaction-per-test or targeted `DELETE` instead of `TRUNCATE ... CASCADE` before and after each test.
   Add two-thread race tests for the fences; today only `UserIdentityTests`/`MovieCatalogTests`/workflow tests touch concurrency.
3. **Adapter contract tier (WireMock per integration):** one request/response contract file per provider (RD, Simkl, TMDB, the chosen LLM) including 401/429/5xx + Retry-After and redirect refusal.
   Replace the stateful 395-line `TestRealDebrid` with scenario stubs unless two or more test classes need its state machine.
4. **Workflow tier (Temporal `TestWorkflowEnvironment`)**: one class per workflow including `StaleEntryPurgeWorkflow` (currently untested), with time skipping; assert sanitised failures and retry delay.
5. **Slice tier (`@WebMvcTest`-style with MockMvcTester):** one class per controller for status codes, ProblemDetail type, auth/CSRF, cursor validation; services mocked at the role interface.
6. **Single smoke tier:** one `@SpringBootTest` that starts the full context on `local`-like properties and the `gcp` profile with stubs, plus `OpenApiContractTests` and ArchUnit.
   Delete tests that only prove Boot or Spring behaviour (`ObservabilityConfigurationTests`, most of `RuntimeProfilesTests` once leases are derived).
Housekeeping: move test files into packages that match their slice; one `Fixtures.kt` per slice with builders; keep the single-fork Gradle setting only for tier 2 and run tiers 1, 3, 5 in parallel forks;
turn Kover verification on at a modest floor for `platform` and the write-protocol classes, not a global percentage. Expected effect: the 8 slowest classes (64 s) shrink as tiers 1 and 5 absorb what they
verify through the full context today; target the full suite under ~60 s.

## Candidate cuts
| Item | Est. lines removed | Risk |
|---|---|---|
| Keep one LLM provider (S3.3): Gemini/Vertex or OpenAI classes, validator branches, yaml, env vars, starter | main 200-250 + yaml 25 + tests 450-600 | Medium: prod profile targets Vertex Flex, owner picks (Q1) |
| Derive leases/deadlines; delete `AuthorizationTimeouts`, `ConnectionProperties`, `DeviceAuthorizationProperties`, 4 properties | 90-110 + tests ~60 | Low |
| Temporal Kotlin `DataConverter`; drop `@JsonCreator` + camelCase `@param:JsonProperty` | ~50 (+30 reflow) | Low (Temporal payloads change only if converter changes naming; nothing deployed) |
| `ErrorResponse`-based exceptions; shrink `ApiExceptionHandler`, `SyncExceptionHandler` | ~100 | Low |
| Delete `ServiceProviderSchemaVerifier` (generated enum makes it redundant) | 31 + 1 test | None |
| Delete worker-versioning config until first real deploy | ~35 + test | Low (Q3) |
| Remove `prompt-version`, `identification-version`, `metadata-version` as properties (constants in code) | ~25 + validator check | Low |
| Resilience4j -> single `Pacer` incl. Simkl write slot | ~35, -2 deps | Low |
| Enrichment cache via Guava `CacheBuilder` | ~25 | None |
| jOOQ enum converters / PG enums + NOT NULL codegen flags + `INSTANT` | ~120-180 | Medium (touches every repository; do while nothing is deployed) |
| Build metadata via Boot `buildInfo()` | ~40, -3 env vars | Low |
| Reactor-Netty pool -> JDK client | ~35, -1 starter | Medium (needs an RD socket test) |
| Collapse root + `app` Gradle projects; trim redundant explicit deps | ~60 | None |
| Duplicate validation (`@get:` AND `require`) | ~40 | None |
| Per-user `/media/resolve` rate limiter, in-process (ML:5419-5453) | 35 | Low (single-user product; TMDB cost bound) (Q5) |
| `ObservabilityConfigurationTests` and framework-behaviour tests | ~100 test lines | None |

## Invariants to preserve
- Credential and device-state ciphertext is bound to owner+account (or attempt) via AEAD associated data; a blob copied to another row must fail to decrypt, and decrypt failures never leak Jackson/Tink detail (ML:2227-2237, 6729, 7734).
- Leases must exceed the provider exchange they protect; DB fencing remains the real guard (AuthorizationTimeouts rationale ML:1257-1259). Deadlines use the database clock `clock_timestamp()`, not the JVM clock (ML:1816-1825; uses at ML:3042, 4023, 4145).
- Exactly one layer retries: HTTP clients and AI SDKs retry zero times (`Y:36-37,51`, ML:2446, 2481); Temporal owns retries; request timeout < heartbeat < attempt < total (`Y:148-150`, ML:2950-2953).
- Raw provider bodies, headers, URLs, SQL and model exceptions never reach API responses or Temporal history (ML:718-721, ML:1110, ML:2231).
- Provider redirects stay disabled and base URLs stay credential-free (ML:1271, 1302-1307, 2538-2550).
- Retry-After is rounded up, never down, and forwarded for 429 and 5xx (ML:7143-7148, 1112-1135).
- Real-Debrid and Simkl request pacing, including token refresh, shares one budget per provider (`Y:221`); Simkl write interval and lockout stay honoured (ML:8415-8416, 9124-9127).
- Playback stream endpoint is the only unauthenticated API route and relies on an encrypted, length-capped, expiring bearer ticket (ML:7292, 6319-6327); its `instance` must not echo the URL (ML:1019-1021).
- Never echo an inbound request id; use the server span or a random id (ML:7099-7124).
- Session cookie: http-only, same-site lax, secure except `local` (`Y:119-130,290`); CSRF token endpoint stays public.
- Workflow classes must not reach Spring HTTP, jOOQ, `java.net`, repositories or `EncryptedJson` (ArchitectureTests:80-101); controllers must not touch jOOQ (ArchitectureTests:63-78). Keep the rule, rewrite it by slice.
- Keep-alive sockets idle longer than the provider tolerates must be evicted (ML:6089-6090).
- Cleanup of a claimed lease on failure never masks the original error (`releaseOnFailure` ML:7083-7098).

## Open questions for the owner
1. Which LLM provider is the product's provider: OpenAI (default profile) or Gemini/Vertex Flex (`gcp` profile, a deliberate 50% cost lever)? Both cannot stay without ~600 test lines and a validator.
2. Is `local-oidc` (mock OAuth server) used day to day, or is real Google sign-in the local default? If the latter, drop the profile and compose service.
3. Is Temporal worker versioning wanted at first deploy? If yes keep it, otherwise cut until needed.
4. Is Real-Debrid/Simkl pacing meant to be global across the Service and the Worker Pool? Today it is per process (`Y:221`). Confine provider calls to the worker, or accept a best-effort budget?
5. Is the per-user `/media/resolve` limit and the 12 h enrichment cache worth keeping for a private single-user library, or do TMDB/Simkl quotas already bound the cost?
6. May the Flyway baseline be squashed (V1..V18 to one) and the jOOQ codegen options changed now (enum converters, NOT NULL attributes, `Instant`)? This is the cheapest moment; it touches every repository.
7. Should Kover enforce anything, and is the 100 s serial test run acceptable as is, or is a ~60 s target worth the tier restructure?
