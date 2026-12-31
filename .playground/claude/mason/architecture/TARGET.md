# TARGET — first-principles architecture for Vault media-library (milestone 1 draft)

Status: PROPOSAL for owner review. Nothing here is implemented. Branch `exp/north-star-redesign`, no commits.
Sources: `analysis/01..07` (cite as [01]..[07]). Line estimates overlap between reports; treat totals as a range, not a sum.
`MediaLibrary.kt` stays ONE file during the whole refactor (sections ordered by the slices in §7).

## 0. The product, in one paragraph (10,000 ft)

A private movie library for one or few users. A user **links Accounts** on **Services** (Real-Debrid = what files I have; Simkl = what I watch/plan).
A **Scan** lists the Service's inventory and atomically publishes it. **Identification** (LLM + TMDB tools) decides which global **Movie** each Item is.
The user browses **Movies** (those they own copies of, and/or have a watch status for), sees **Copies**, and plays one through a short-lived **ticket**.
Everything is user-private except `movie`. Write protocols (fences) make all of this safe under retries and re-authorization.

Data we hold: users, accounts (+sealed credentials, grant generation), per-account sync state, inventory items (+ the identification decision), global movies (+ external ids, per-source metadata snapshots), per-account watch statuses, in-flight link attempts.
Data we fetch: Service inventory pages and per-item evidence; Service watch deltas; TMDB/Simkl movie metadata; LLM decisions; stream URLs on demand.
Query patterns ([01] §2): 6 families only: owner-scoped point reads, visible-copy/movie-card reads, fenced writes, idempotent upserts, purges, catalog reconciliation.

## 1. Glossary — one name per concept (adopts [02] §3 + [04] §3.1)

| Concept | Name | Replaces (examples) |
|---|---|---|
| A linkable remote product | **Service** (`REAL_DEBRID`, `SIMKL`) | ServiceProvider, Provider, ProviderConnection, ServiceCatalog |
| What a Service can do for an Account | **Capability** ∈ {INVENTORY, PLAYBACK, WATCH_STATUS} | `ProviderCapability`, `capabilities` on wire (kept, now actually derived from implemented interfaces) |
| A user's link to one remote account | **Account** (`account_id`, `AccountId`) | Connection, LinkedAccount, AuthorizedAccount, ActiveSimklConnection, `connectionId`, OwnerId/LinkedAccountId |
| User's current approval of an Account | **Grant** (`generation`) | `authorizationGeneration`, `reauthorizationRequired` → `needsRelink` |
| Device-code flow creating an Account or renewing a Grant | **LinkAttempt** | ConnectionAuthorization, AccountAuthorization, DeviceAuthorization(+RD facade types) |
| A file bundle in an Account's inventory | **Item** (`inventory_item`) | InventoryItem/inventory_entry/entry/source file |
| A published Item with an accepted identification | **Copy** (a view, not a table) | LibraryCopy, `entries` |
| Full-inventory listing + atomic publication | **Scan** (`epoch`→`revision`) | scan, scan_id, completed_epoch |
| User-visible run = Scan + Identification, repeated on resync | **Sync** (status = Temporal's) | 7 meanings of "sync" |
| Per-item LLM decision | **Identification** → `Decision{IDENTIFIED, UNRESOLVED, FAILED}` | EntryIdentification, observation, outcome |
| Canonical global film | **Movie** (`movie`) | Media, MediaType(one value), `media.type` |
| Movie id in an outside namespace | **ExternalId** (`TMDB`, `IMDB`, `SIMKL`) | MetadataSource ∪ MovieIdNamespace |
| One account's latest status for one movie | **WatchStatus** `PLAN_TO_WATCH|WATCHED|DROPPED` (absence = none) | WatchlistState, SimklMovieStatus, `NONE`, `watched` boolean |
| Browse views | **Library** (movies with ≥1 Copy), **Watchlist** (PLAN_TO_WATCH) | two separate query stacks |

Operational words (one meaning each): `generation` = Grant version; `revision` = published-state counter (replaces epoch/scan_epoch/completed_epoch/inventory_epoch); `lease` = single-writer claim with expiry; `version` = operator policy knob (one `identification.revision`); `cursor` = opaque page/delta position.
Naming rules: no `*Service` class suffix (ban `*Manager/*Handler/*Access/*Reader/*Writer/*Coordinator/*Publisher/Routing*` too); `Status` not `State`; `<X>Id` local UUID, `externalId` remote id; `*Impl` only where Temporal requires; `Dto` only for vendor wire types; one `<Aggregate>Repository`.
Wire: enums UPPER_SNAKE everywhere incl. service ids; one TS type per enum.

Conflict resolved: [06] kept Connection/Provider; [02]+[04] argued Service/Account. This draft follows [02]+[04] (Decision D1).

## 2. Conceptual schema and ONE data-access pattern (from [01] §4)

15 tables/121 cols → 8 tables/~74 cols:
`app_user(…issuer,subject)` · `account(id,user_id,service,remote_id,credentials,generation,needs_relink,refresh_lease_*)` ·
`account_sync(account_id, revision, synced_at, cursor jsonb, last_removed)` (inventory+watch sync merged) ·
`link_attempt(id,user_id,service,state,expires_at,interval_s,next_poll_at,lease_*,account_id)` (reconnect target inside encrypted state) ·
`movie(…tmdb_id,imdb_id,simkl_id,simkl_slug,…)` (3 UNIQUE nullable id columns; `media_external_id` gone) · `movie_source(movie_id,source,schema_version,synced_at,data jsonb)` ·
`inventory_item(…+decision block+lease)` (4 tables merged) · `watch_status(account_id,movie_id,status,added_at[,watched_at])`.
PG enums for `service`, `watch_status`, `decision`; `resolution` smallint + Kotlin enum; timestamps `Instant`.
Dropped as dead/constant: `media.type`, `inventory_entry.status`, `IN_PROGRESS`/observation write-only rows, `legacy`/`simkl_list` sources, `scan_id`, ~14 columns/5 indexes ([01] §5).

Canonical data access (replaces one-repository-per-noun; the problem was five ideas re-derived per noun):
1. **Two views as the single visibility predicate**: `visible_copy`, `user_library` (+ `user_watch` join view). Library, copies, detail, playback, hash reuse all read them.
2. **Projections by constructor**: jOOQ `kotlinNotNullRecordAttributes` + `Records.mapping`/`fetchInto`; ~24 DB-facing classes → 9; kills the 89 `requireNotNull`.
3. **One keyset helper + one cursor codec** (`page(cursor, limit)`); NOT NULL sort keys via COALESCE in the view.
4. **Three lease helpers + one `AccountFence(owner,id,generation)`** (predicate + `FOR UPDATE`, lock order account → sync → item encoded once) replacing 4 lease implementations / 8 predicate copies.
5. **One generic upsert helper**; one `@Snapshot` meta-annotation for REPEATABLE_READ reads.
Result: ~104 → ~38 statements, ~2,800 → ~1,100 persistence lines. Repositories per aggregate (accounts, inventory, catalog, watch, link attempts, users) — six, not fifteen.
Optional (D5): in-memory scan staging deletes `inventory_scan_item` + scan attempt/lease columns (~170 lines); otherwise keep "variant A".

## 3. Capabilities, registry, linking, HTTP (from [04])

```
sealed interface ServiceRole { val service: Service }
InventoryRole  { page(grant,page,limit); evidence(grant,sourceId) }   // evidence merged in (was SourceDetailsReader)
PlaybackRole   { resolve(grant,sourceId): URI }
WatchStatusRole{ canWrite; pull(grant,cursor): WatchDelta; push(grant,write) }   // incl. check-in; opaque cursor
LinkRole       { begin(); advance(state): LinkStep; refresh(creds); revoke(creds)= no-op }   // mandatory for every installed Service
fun interface MetadataRole { contribution(id): MovieContribution? }   // account-free; Simkl implements; TMDB stays a concrete client
```
- ONE `Services` registry built from `List<ServiceRole>` (fail-fast duplicates); `role<R>(service)`, `capabilities(service)` computed from `is`-checks, `installed()`. Installation = bean presence via `@ConditionalOnProperty`; every `configured` check disappears. A saved Account of a non-installed Service stays listable/removable (static `Service` properties only).
- ONE account resolve: `accounts.grant(ref)` (owner+generation fenced) then `services.role<R>(service)`. Callers never see credentials. "Not installed" is never "rejected".
- ONE `LinkAttempts` engine (start/find/complete/cancel, claim loop, link transaction, `AccountLinked` event); vendors implement only `begin/advance/refresh/revoke` using RFC 8628 vocabulary (Pending, SlowDown, Checkpoint, Linked, Denied, Expired). RD's 3-stage checkpoint maps onto `Checkpoint`.
- ONE `GrantAccess.withToken(grant, op)` (decode → refresh-if-expired → op → on Unauthorized refresh once and retry once → mark relink). Replaces 3 hand-written 401 loops.
- ONE `VendorHttp` base: per-service `HttpBudget` + `Pacer`, one sealed `UpstreamFailure{Unauthorized,RateLimited(retryAfter),Rejected,Unavailable,Invalid}` with per-vendor `classify` hook, `Cooldown(service,account)`, `HttpsUrl.require`. Both the HTTP problem handler and Temporal translator map `UpstreamFailure` once.
- Likely bug to fix regardless ([04] §1.6): Simkl credentials are encrypted with a context built in the RD file (`real-debrid:account:…`) with no service in it → make the context service-bound.
- TMDB gets the shared base (404 → null instead of 502) and, if accepted (D14), bearer auth instead of `api_key` in the URL.
Net: ~850 lines (~940 with optional Nimbus replacement).

## 4. Pipeline (Temporal kept; from [05] §7)

Target: **2 workflows, 6 activities** (from 6 + 9), ~25 types (from ~55):
```
SyncWorkflow(accountId)  id sync/{account}; signal resync()
  loop: openScan → Fence(account,generation,revision) ; scan (pages→stage→publish; finally detached closeScan)
        → child IdentifyWorkflow(fence)  (own history, continueAsNew; select/identify/recordFailure)
        → purgeStale(account) ; memo(result) ; until !resync
```
Removed: `ConnectionScanWorkflow` (wraps one activity), both Maintenance workflows + 2 schedules + registrar (purge becomes a step), `SyncPass/ScanRequest/IdentificationBatch`, per-account counter instead of global sequence, `scan_id`, policy carried in history (workflow input = ids only; options read from config at worker start).
Failure stack (~520 lines: interceptor, translator, classifier chain, category enum) → one `FailureClass(retryable, category, retryAfter?, httpStatus?)` + sanitizing wrapper (keep Retry-After; never raw upstream text in history).
Identification: one `identification.revision` (replaces identificationVersion+promptVersion; model + prompt hash stored as provenance only); keep Spring AI `ChatClient`; keep reconcile/catalog algorithm unchanged; keep per-entry lease (do NOT relax — [05] flags high semantic risk).
Catalog tidy: drop `legacy`, merge MetadataSource→ordered precedence, data class instead of sealed `ExternalMovieId`, batch methods move to the watch slice.
Sync API: passthrough of Temporal status + "latest run per account" (no history pagination; web only fetches latest).
Net: ~1,200–1,350 of ~4,000 pipeline lines (≈ 30%) + ~450–500 test lines; ~330 of it depends on D2 (dropping a second LLM provider).

## 5. API (from [06] §4; 27 operations → 18, schemas 36 → ~23, wire enums 15 → 9)

```
GET  /api/me                                   401 when no session
GET  /api/services                             installed services + capabilities
GET  /api/accounts            Page<Account{id,service,capabilities,externalAccountId,status,lastSyncedAt?,sync?}>
DELETE /api/accounts/{id}
POST|GET|DELETE /api/accounts/{id}/sync        start (signalWithStart; also drives Simkl refresh) / latest / cancel
POST /api/link-attempts {service}              + POST /api/accounts/{id}/link-attempts (relink)
POST /api/link-attempts/{id}/poll   (always 200, Retry-After while PENDING)   DELETE /api/link-attempts/{id}
GET  /api/movies?owned&watchStatus*&q&accountId*&sort&cursor&limit   (library + watchlist unified; one MovieSort ADDED|RELEASED|TITLE)
GET  /api/movies/{id}  (copies embedded)   GET /api/movies/{id}/enrichment   PUT /api/movies/{id}/watch-status   POST /api/movies/resolve
POST /api/copies/{id}/playbacks            GET|HEAD /api/playbacks/{ticket}  (307; hidden)
```
- One `Page<T>(items,nextCursor)`, one `PageQuery`, one `CursorCodec`. One RFC 9457 error format with ~11 problem types (incl. a distinct non-retryable `StaleGrant`); security 401/403 get bodies.
- Status vocabulary: `AccountStatus ACTIVE|RELINK_REQUIRED`, `SyncStatus RUNNING|COMPLETED|FAILED|CANCELED` (+`libraryChanged`), `LinkAttemptStatus PENDING|COMPLETED` (failures are problems), `WatchStatus`.
- Deleted: 4 unused GETs, `/watchlist/details` (hydration inside refresh), provider-logo endpoint (web owns logos/display names), `/syncs` list+batch, `/api/auth/csrf` (→ `csrf{spa()}` if cookie refresh after login/logout verifies, D26).
- Web: regenerate orval; delete `ConnectedAccount` join, watchlist detail hydration, sync-run tracking workarounds, CSRF bootstrap (~400 hand-written lines, ~1,100 generated).
- Identity: `@CurrentUserId`; `AppPrincipal` slimmed to userId only if OIDC logout/refresh don't need the token (D20).

## 6. Library verdicts (each must delete code; from [07] §6, [03] §9)

| Library / feature | Verdict | Deletes |
|---|---|---|
| Temporal Kotlin `DataConverter` (jackson-module-kotlin already on classpath) | ADOPT | ~50 `@JsonCreator`/camelCase `@param:JsonProperty`; fixes silent replay bug class |
| jOOQ `kotlinNotNullRecordAttributes` + `Records.mapping` | ADOPT | 89 `requireNotNull`, hand mappers (~250 incl. classes) |
| jOOQ enum converters / PG enums, `Instant` forced type | ADOPT | `stored/code/fromStored`, `ServiceProviderSchemaVerifier` (31 + test), conversions (~120–180) |
| Spring `ErrorResponseException` for domain exceptions | ADOPT | ~100 lines of handlers, 36 exception classes shrink |
| Jackson snake_case naming strategy on vendor DTOs; drop 18 `ignoreUnknown` | ADOPT after verifying Boot 4.2 mapper default | ~40 |
| One small `Pacer` replacing Resilience4j + Simkl sleep slot | ADOPT | ~35, −2 deps |
| Guava `CacheBuilder`/`Striped` (already a dep) | KEEP, use for enrichment cache + Cooldown | ~25 |
| Boot `buildInfo()` | ADOPT | ~40, −3 env vars |
| Reactor-Netty pool → JDK client | INVESTIGATE (needs RD socket test) | ~35, −1 starter |
| Arrow, Commons, kotlinx-immutable, MapStruct, jOOQ `multiset`, Spring `@ConcurrencyLimit` | REJECT | adds a second error channel / needs kapt / nothing to delete |
| Lombok | N/A (Kotlin data classes already do it) | — |
| Monoids | `SyncResult.plus` and `withFallback` already exist; no new structure deletes meaningful code | — |
| Replace Nimbus OAuth stack with 3 shared-client form POSTs (Simkl) | OPTIONAL (D) | ~90; loses RFC 8414 discovery |
| networknt JSON-schema tool-arg validation | OPTIONAL: verify Spring AI args deserialisation first | ~45 + a dep |

To verify before relying: Temporal starter picks up the `DataConverter` bean for the root namespace; jOOQ `INSTANT` forced-type name; Boot 4.2 vendor-client mapper unknown-property default; `csrf{spa()}` cookie refresh; Spring 7.1 `instance` problem-detail behaviour.

## 7. Single-module layout (sections of the one file; split later is optional)

Order of sections in `MediaLibrary.kt` (one package `vault.medialibrary`): `platform` (Crypto, VendorHttp/Pacer, Failure, Db helpers, Observability, Config) →
`identity` → `accounts` (Service, Account, Grant, roles, Services registry, LinkAttempts, GrantAccess) → `integrations` (realdebrid, simkl, tmdb, llm) →
`catalog` → `inventory` → `identification` → `library` → `watch` → `playback` → `jobs` (Temporal workflows/activities/sync API) → controllers sit with their slice.
Rules: slices depend on platform + accounts roles; `jobs` depends on everything, nothing depends on jobs. Because ArchUnit can't see sections, keep (a) the exact-list/records/controller/workflow-by-name rules, (b) a cheap "section order" lint (script reading `// ===== <slice> =====` markers) as the architecture guard. Splitting into per-slice packages later restores real `slices().beFreeOfCycles()` rules (D27).
Build: one `build.gradle.kts`, collapse root + `app` project, trim redundant explicit deps. Flyway: squash V1..V18 into one baseline (D25) at the end of the data-layer milestone, verified by `pg_dump` schema diff against the incrementally migrated DB.

## 8. Test strategy (from [07] §9; no forks/parallelism, per owner)

Tiers: (1) pure unit (failure class, cursor codec, Pacer w/ fake clock, derived deadlines, tool-arg validation, projector; property tests for cursor round-trip) · (2) repository/SQL on one shared Postgres 18 container: the write protocols as executable specs (publication, grant/lease fencing, owner-scoped identification, fenced watch writes) + two-thread race tests · (3) WireMock contract per vendor (401/429/5xx/Retry-After/redirect refusal; replace the 395-line stateful `TestRealDebrid` with scenario stubs) · (4) Temporal `TestWorkflowEnvironment`, one per workflow (add the missing purge test) · (5) `@WebMvcTest` per controller · (6) one smoke `@SpringBootTest` + OpenAPI contract + ArchUnit/section lint.
Delete tests that only prove framework behaviour (`ObservabilityConfigurationTests`, most of `RuntimeProfilesTests` once deadlines are derived). Test count will shrink with the code; the gate is that every invariant in §10 keeps at least one executable test.

## 9. Candidate cuts and decisions for the owner (short index; full briefings with answer slots are in §13)

Legend: R = my recommendation; "lines" are rough, overlapping.

**Product / semantics decisions**
- D1 Vocabulary: Service/Account/Grant/LinkAttempt/Capability + `/api/services,/accounts,/link-attempts` (R: yes) vs keep Provider/Connection ([06]).
- D2 LLM providers: keep both OpenAI + Gemini/Vertex, or one (R: one; −330 main, −450–600 test; but `gcp` profile targets Vertex Flex for 50% cost — your call which).
- D3 Simkl writes (watch/plan/check-in; ~300 lines): essential? (R: keep unless read-only v1 is acceptable).
- D4 Simkl as public metadata/related-films source (~330 lines + `SIMKL_*` precedence): keep next to TMDB? 
- D5 Scan staging in memory instead of `inventory_scan_item` (−170; needs purge grace) (R: yes).
- D6 Link-attempt polling owned by Temporal (−190; API change + payload codec) (R: NO, keep DB lease).
- D7 Sync status source: Temporal visibility (R) vs `sync_run` table.
- D8 Do decisions survive purge of a removed copy (key by (account,hash))? (R: yes later; not in this refactor).
- D9 Systemic LLM failure (quota/auth): abort run + "identification paused" instead of marking every entry FAILED (R: yes, small).
- D10 Relax identification lease (−90): R: NO.
- D11 Watchlist RELEASED three-bucket ordering → plain release-date sort (−45) (product call).
- D12 Store model/prompt/evidence as one write-only audit blob or drop (R: keep one `ident_info` jsonb).
- D13 Fold `login_identity` into `app_user` (single issuer per user) (R: yes).
- D14 TMDB key as bearer header (R: yes).
- D15 `Movie` replaces `Media` and the one-valued `MediaType` is deleted (R: yes; only if TV is not planned).
- D16 `COPY` playback intent → `COPY_URL` (R: yes) — or rename noun.
- D17 Watch status naming `WATCHED` canonical (vs Simkl `COMPLETED`), nullable instead of `NONE` (R: yes).
- D18 `lastSyncedAt` = last Scan published (R: keep) vs last Sync completed.
- D19 Keep `watch_status.watched_at`? (R: drop unless a screen needs it).

**Mechanism decisions**
- D20 Slim `AppPrincipal` to userId only (R: verify OIDC logout first).
- D21 Pacing: per-process (today) vs global; two processes in `gcp` multiply budgets (R: accept now, document).
- D22 Typed IDs: all (UserId, AccountId, MovieId, ItemId via jOOQ forced types) or none (R: all, since schema is rewritten anyway).
- D23 Public `SyncStatus` independent of Temporal enum, mapped mechanically (R: yes).
- D24 PG enums vs TEXT+CHECK+enumConverter for service/status columns (R: PG enums, generated).
- D25 Squash Flyway V1..V18 into one baseline + change jOOQ codegen options now (R: yes; your local app DB will not survive — only isolated Compose/Testcontainers are used).
- D26 `csrf{spa()}` and delete `/api/auth/csrf` (R: yes if verified).
- D27 After the refactor, split the single file into per-slice packages (restores ArchUnit) or keep one file (your call; the layout in §7 serves both).
- D28 Drop `local-oidc` profile/compose service if unused; cut Temporal worker versioning until first deploy; drop per-user `/resolve` limiter + 12 h enrichment cache for a private library (R: yes to all three, confirm each).
- D29 Replace Nimbus Simkl OAuth with shared client (optional, −90).
- D30 Typed TMDB wire models replacing hand JSON parsing (−100; needs golden tests first) (R: later).

**Low-risk mechanical cuts (R: do without further questions unless you object)**: `Routing*`/`Provider*`/`ProviderIndex`/`InstalledServices`/`ServiceCatalog` → `Services` (−230); RD facade attempt types (−125); `ServiceProviderSchemaVerifier` (−31); 11 movie shapes → ~4 (−220); 4 tables→1 item table (−110); `media_external_id`→columns (−110); constructor projections (−250); `ErrorResponse` exceptions (−100); single cursor codec (−120); `Items<T>`/unused endpoints (−90); duplicate validation (@get: AND require, −40); `ObservabilityConfigurationTests` etc.

Estimated overall: main file ~11.0k → roughly 6.5–7.5k lines (−30…40%), concept count (types ~368 → target ~200), tables 15 → 8, endpoints 27 → 18, wire enums 15 → 9, SQL statements ~104 → ~38. Treat as order-of-magnitude until measured at each gate.

## 10. Invariants that must survive (union of the seven reports)

1. Atomic inventory publication per account (visible only when `seen_revision = account_sync.revision`; one transaction: merge, clear staging, revision bump, removed count; replay returns original removed count; older revision rejected).
2. Grant generation fence: scan, identification, playback ticket, watch writes, link completion all bound to (owner, account, generation); refresh rotates credentials without changing generation; not-found checked before generation mismatch.
3. Leases: link attempt, refresh, scan, identification are single-writer with expiry, fenced with DB `clock_timestamp()`; refresh CAS on (ciphertext, generation, lease); rejected token never reused; cleanup never masks the original error.
4. Owner-scoped everything: every read/write path joins through `account.user_id`; identification reuse only from the same owner's visible, non-reused decisions with exactly one candidate and a valid hash; `movie` is the only global row.
5. Identification write fence: lease + deadline + item snapshot + generation + published revision checked under locks; lease consumed last so a lapsed lease rolls back the catalog write; decisions upgrade monotonically by version.
6. Catalog identity fails closed (conflicting ids / incompatible watch histories reject merge; advisory lock then movie rows by id; read-modify-write under share lock); metadata never regresses (older schema version never overwrites newer, empty never erases, TMDB > Simkl detail > Simkl list).
7. Watch writes fenced by generation + observed revision; delta never deletes, only a complete validated membership snapshot does; `revision` changes only when statuses change.
8. Remote calls (page fetch, LLM, TMDB/Simkl, provider polling, disconnect) never inside DB transactions.
9. Link flow: reconnect target verified at creation and completion (same external account); completion idempotent via receipt and wipes state in the same transaction as the account upsert; RD checkpoints before the next remote call.
10. Playback re-checks visibility + generation after provider I/O and at redeem; ticket is encrypted, length-capped, one expiry; stream endpoint is the only unauthenticated route; `instance` never echoes the bearer URL; secret-bearing types never expose credentials via `toString`.
11. Credentials/state encrypted with AEAD context binding owner+account (now also service); decrypt failures leak no detail.
12. One retry layer (Temporal); HTTP and AI SDKs retry zero times; request timeout < heartbeat < attempt (derived, not configured); provider redirects disabled; Retry-After rounded up and forwarded; no raw upstream body/URL/SQL in problems or Temporal history; request ids never echoed from the client.
13. Library visibility: copies of accounts needing relink stay visible, rank last, not playable; page reads under REPEATABLE_READ; keyset ties by id.
14. Cancellation: scan cleanup runs detached; identification drains started activities; cancellation never recorded as FAILED; single-flight per (user, account) with coalesced resync; multi-account start validates ownership before side effects.
15. Removal semantics: unseen items leave the library immediately; physical purge only when no scan can resurrect them (SKIP LOCKED, no open scan); account removal cascades all private rows, never the shared movie.
16. Temporal payloads deterministic; `SyncResult` stays an additive monoid with empty identity.

## 11. Refactor milestones (each ends with a pause for your approval; gates run in the isolated Compose env)

Gate for every milestone: `build bootJar --rerun-tasks` in isolated Compose (all tests green or consciously changed), invariant tests (§10) still present, and from M5 onward the web chain (drift, format, typecheck, lint, test, build, audit). Uncommitted until you approve; commits only on your word.
- M0 You decide §9 (D1–D30).
- M1 Behavior-neutral rename to the glossary (mechanical, tool-driven; DB renames via migration) + fix Simkl credential-context bug (needs your OK: changes stored ciphertext context; nothing deployed).
- M2 Data layer: jOOQ options/forced types/enums, views, constructor projections, helpers, merged tables (migration-by-migration), then Flyway squash with `pg_dump` equivalence check.
- M3 Integrations: `Services` registry + role interfaces, `LinkAttempts` engine, `GrantAccess`, `VendorHttp`/`UpstreamFailure`, Temporal `DataConverter`.
- M4 Pipeline: `SyncWorkflow` + `IdentifyWorkflow`, purge as step, failure stack, revision knob, LLM provider decision applied.
- M5 API + web: unified `/api/movies`, Page/error format, sync sub-resource, CSRF; regenerate orval; delete web workarounds; full web checks.
- M6 Config/tests/guards: derived deadlines, drop dead knobs/profiles, test tiers, section lint, final full verification and a before/after metrics report (lines, types, tables, endpoints, test time).

## 12. Risks and open facts (honest list)

- Estimates come from seven read-only analyses; no code was compiled or run. Several claims are marked "verify" (§6).
- Highest-risk items: merging identification tables (lock footprint), keyset merge of library + watchlist (RELEASED buckets), Temporal-owned link polling (rejected), failure-stack collapse (Retry-After, sanitization), in-memory staging (purge race → wasteful re-identification, never wrong).
- A single-file architecture guard is weaker than package rules; §7 mitigates, D27 decides the end state.
- All Postgres data in the isolated environment is disposable; your running `media-library-*` containers are never touched.

---

## 13. Decision briefings (the surface where you answer)

How to use: read a batch, write your choice after each **Your answer:** line (a letter, or your own words), add notes if the reason matters, and tell me "batch N answered". Write "explain more" on any item and I will deepen it here. Batches are ordered so earlier answers fix the vocabulary and scope that later questions depend on.

| Batch | Theme | Decisions | Why this order |
|---|---|---|---|
| 1 | Vocabulary and naming | D1, D15, D16, D17, D18 | Every later question uses these words |
| 2 | Product scope | D2, D3, D4, D11, D28 | Decides which features exist; sizes everything below |
| 3 | Data and schema | D13, D19, D12, D5, D22, D24, D25 | Needs the vocabulary (1) and scope (2) |
| 4 | Pipeline and jobs | D6, D7, D8, D9, D10, D23, D30 | Needs the schema (3) |
| 5 | API, security, infra, end state | D14, D20, D21, D26, D27, D29 | Needs everything above |

Status: Batch 1 written below. Batches 2–5 will be appended here in the same format.

### BATCH 1 — Vocabulary and naming (D1, D15, D16, D17, D18)

#### D1. What do we call the core things? (Service / Account vs Provider / Connection)

**How it is today.** The same two real-world things get different names depending on the file. Those two things are the vendor (Real-Debrid, Simkl) and your link to that vendor. The vocabulary report counted the names:

- **The vendor** appears as `ServiceProvider` (the DB enum), `Provider` (the API object), `Provider*` (a prefix on four interfaces), `Service` (the docs, 26 `@Service` annotations, and "this service is not configured" in user-facing text) and "connector" (config only). "Provider" also means the AI model vendor, the OIDC login provider, and "any upstream system".
- **Your link to the vendor** is one database row with four Kotlin type names: `Connection`, `LinkedAccount`, `AuthorizedAccount` and `ActiveSimklConnection`. It has three id names: `connectionId` (116 uses), `accountId` (67) and `LinkedAccountId`. The wire API says "connection", the database says "account", and the web calls it `ConnectedAccount`, which it builds by joining the two client-side.
- **"Capability"** is declared but barely used. It is an enum of 3 values (15 Kotlin mentions), and the actual interfaces are named `Provider*`.

**Why it matters.** A new person or an AI agent cannot tell whether `Connection`, `LinkedAccount` and `AuthorizedAccount` are the same thing. Every duplicated type and mapper in the bloat report grew from this confusion.

**Options**
- **A. Service / Account / Grant / LinkAttempt / Capability (recommended).**
  - *Pros:* "Service" matches the docs and the user-facing text. "Account" is what the web already shows the user. "Grant" names a concept the docs already use (the `authorizationGeneration` counter). It lets us ban the `*Service` class suffix, so the word "service" gets exactly one meaning. `/api/services`, `/api/accounts` and `/api/link-attempts` read naturally.
  - *Cons:* Every layer renames at once: DB, API, web, Temporal ids, tests. "Account" means one thing for the user and another on the vendor's side; we would call the vendor-side id `externalId`.
- **B. Keep Provider / Connection** (what the API report assumed).
  - *Pros:* The smallest rename, and the web already says "connection".
  - *Cons:* "Provider" stays overloaded (AI vendor, OIDC, upstream). The DB column is already `account_id`, so the split between "connection" and "account" stays.
- **C. Something else** (Integration, Link, Source and so on). I do not recommend any of those. "Source" in particular already has 5 meanings.

**My recommendation: A.** It matches the glossary the vocabulary analysis built, with the fewest collisions. The rename is behavior-neutral, so I would do it first as its own milestone with the tests as a safety net.

**Question:** A (recommended), B, or C with your own words? If A, are you happy with `/api/services`, `/api/accounts` and `/api/link-attempts` as the new URLs?

**Your answer:** ______________________
**Notes:**

---

#### D15. `Media` or `Movie`? And do we delete the single-value `MediaType`?

**How it is today.** The global film record is called `media` in the DB (63 SQL mentions), `MediaDetail` and `/api/media/{id}` in the API, and `Movie*` in other places (`LibraryMovie`, `MovieCatalog`, `/api/library/movies`). So the codebase says both words for one thing. The table has a column `type TEXT CHECK (type = 'movie')`, and a Kotlin enum `MediaType { movie }` with exactly one value (30 uses). It is a placeholder for a future that may never arrive.

**Options**
- **A. Movie everywhere and delete `type` (recommended).**
  - *Pros:* One word. Deletes the enum, the column, the CHECK, the request parameter and ~20 lines. If TV is ever added, we rename once.
  - *Cons:* If you do plan TV soon, you would re-add a general kind later, and that costs a migration.
- **B. Keep `Media` and a `type` column** for future TV shows.
  - *Pros:* TV is cheap to add.
  - *Cons:* The placeholder stays, and the code still says both words.
- **C. Rename the concept to `Title`** (a neutral word covering movies and series) now.
  - *Pros:* Future-proof.
  - *Cons:* It is a new word on top of everything else, and nothing needs it today.

**My recommendation: A.** Add TV when there is a TV feature.

**Question:** Is TV or series on your roadmap? If not, A. If maybe, would you take B or C?

**Your answer:** ______________________
**Notes:**

---

#### D16. The playback `COPY` intent collides with the noun "Copy"

**How it is today.** The playback `POST` takes `intent`: `PLAY` or `COPY` (code: `enum PlaybackIntent { PLAY, COPY }`). I traced it:

- `PLAY` creates a playback ticket and also records a Simkl check-in ("I'm watching this").
- `COPY` creates a ticket without the check-in. The web uses it for "copy stream URL to the clipboard" (`MediaDetailView.tsx`: `{ copyId: entry.id, intent: "COPY" }`).

Meanwhile "Copy" is also the noun for a file version of a movie (`copyId` is in the same request). So `{ copyId, intent: "COPY" }` reads as "copy the copy".

**Options**
- **A. Replace the enum with `checkIn: Boolean`** (the API report's idea).
  - *Pros:* It names the actual effect, so there is no enum and no collision.
  - *Cons:* It changes the request shape, and a boolean cannot grow to a third intent.
- **B. Rename `COPY` to `COPY_URL`** (keeps the enum).
  - *Pros:* A minimal change.
  - *Cons:* It is still an enum with two values.
- **C. Rename the noun** "Copy" to "Version" or "File".
  - *Pros:* It removes the collision at the source.
  - *Cons:* "copy" is used 67 times in Kotlin and 99 in the web, and the API and DB say copy too.

**My recommendation: A.** The only real difference is whether to check in, so the API should say that. If you want to keep an enum, B.

**Question:** A, B or C?

**Your answer:** ______________________
**Notes:**

---

#### D17. How do we name watch statuses, and is "no status" a value or an absence?

**How it is today.** The same idea has several shapes:
- Our `WatchStatus` has 4 values: `NONE`, `PLAN_TO_WATCH`, `WATCHED`, `DROPPED`. `NONE` is never stored. It means "no row", and setting it deletes the row.
- `WatchStatusUpdate` has 3 values (a subset used for writes).
- Simkl's own enum `SimklMovieStatus` uses `plantowatch`, `completed` and `dropped`.
- The DB column holds lowercase `plan_to_watch|watched|dropped`, the API uses uppercase, and `LibraryMovie` has a redundant `watched` boolean next to the status.
- Simkl says `completed`, and we say `WATCHED`.

**Options**
- **A. One 3-value enum `PLAN_TO_WATCH | WATCHED | DROPPED`, with "no status" as null/absent (recommended).**
  - *Pros:* It deletes `NONE`, `WatchStatusUpdate`, the `watched` boolean and the DB/API case mismatch. "No row means no status" is already how the DB works. The Simkl names are translated only inside the Simkl adapter.
  - *Cons:* Clients now handle null in place of a `NONE` value. The "unwatched" filter becomes `status in (null, PLAN_TO_WATCH, DROPPED)`, which is slightly less obvious in the API.
- **B. Adopt Simkl's names** (`COMPLETED` instead of `WATCHED`).
  - *Pros:* Less translation.
  - *Cons:* It ties our domain to one vendor's vocabulary. Simkl is a single-cardinality service today, so a second watch service would need its own mapping anyway.
- **C. Keep `NONE` as an explicit value.**
  - *Pros:* Clients never see null.
  - *Cons:* It keeps a value that is never stored.

**My recommendation: A.**

**Question:** A, B or C?

**Your answer:** ______________________
**Notes:**

---

#### D18. What does `lastSyncedAt` mean on an account?

**How it is today.** An account shows `lastSyncedAt`, but it reads only `inventory_sync.last_synced_at`, which is set when a Scan publishes. Two consequences:
- For a **Simkl** account it is always null, because Simkl accounts never scan an inventory. Simkl has its own sync table, and `lastSyncedAt` never looks at it.
- For a **Real-Debrid** account it means "the last time the inventory was published", not "the last time a full sync finished". Identification may still be running after the timestamp moved.

**Options**
- **A. Last Scan published (today's meaning, made honest).** Rename the field to something like `inventoryUpdatedAt`, and give Simkl its own equivalent.
  - *Pros:* It is accurate, and it matches the new merged `account_sync` table (one `synced_at` per account).
  - *Cons:* It still says nothing about identification.
- **B. Last Sync completed** (scan, identification and purge all finished).
  - *Pros:* It is what a user probably means by "synced".
  - *Cons:* It needs a new write at the end of the workflow, and the value lags behind what you can already browse.
- **C. Show both** (a scan time and a "fully synced" time).
  - *Pros:* Complete.
  - *Cons:* It adds a field and a concept for something you may never look at.

**My recommendation: A.** It matches what the web shows today, and it fixes the Simkl null bug through the merged table without a new concept.

**Question:** A, B or C?

**Your answer:** ______________________
**Notes:**

---

### BATCH 2 — Product scope (D2, D3, D4, D11, D28) — NOT YET WRITTEN (comes after batch 1 is answered)
### BATCH 3 — Data and schema (D13, D19, D12, D5, D22, D24, D25) — NOT YET WRITTEN
### BATCH 4 — Pipeline and jobs (D6, D7, D8, D9, D10, D23, D30) — NOT YET WRITTEN
### BATCH 5 — API, security, infra, end state (D14, D20, D21, D26, D27, D29) — NOT YET WRITTEN
