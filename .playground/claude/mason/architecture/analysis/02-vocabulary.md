# 02 - Vocabulary and ontology

Scope: terminology across `MediaLibrary.kt` (cited as `L<line>`), migrations V1..V18, `openapi.json`, `application.yaml`, `apps/web/src`.
Facts are cited; judgments are marked "Verdict" or sit in sections 3-6.

Counting method: case-insensitive LINE counts (`rg -ic`), imports excluded from Kotlin, web = hand-written code only (generated
`lib/api` excluded). Substring noise exists (`source` also hits `resource`, `item` hits `items` arrays), so identifier-level counts
are given where they matter.

## 1. Occurrence counts by area

| Term (pattern) | Kotlin | SQL | yaml | OpenAPI | Web |
|---|---:|---:|---:|---:|---:|
| provider | 236 | 14 | 2 | 22 | 270 |
| service.?provider / service_provider | 78 | 4 | 0 | 0 | 0 |
| service (any, incl. `@Service`, `*Service`) | 213 | 12 | 6 | 0 | 2 |
| ServiceCatalog | 6 | 0 | 0 | 0 | 0 |
| connection (incl. HTTP/DB pools) | 439 | 25 | 9 | 45 | 407 |
| connectionId(s) | 119 | 0 | 0 | 16 | 47 |
| linked.?account / linked_account | 212 | 10 | 0 | 0 | 9 |
| account (any) | 510 | 46 | 0 | 5 | 304 |
| externalAccountId | 22 | 4 | 0 | 2 | 2 |
| authoriz* | 479 | 21 | 2 | 18 | 183 |
| reauthoriz* | 73 | 2 | 0 | 2 | 10 |
| grant (word) | 26 | 0 | 0 | 0 | 0 |
| credential | 102 | 1 | 1 | 0 | 3 |
| capabilit* | 15 | 0 | 0 | 2 | 26 |
| source | 132 | 29 | 6 | 0 | 26 |
| inventory | 216 | 14 | 8 | 1 | 34 |
| entry / entries | 264 | 24 | 4 | 2 | 100 |
| item (word / `_item` / `Item`) | 114 | 13 | 0 | 38 | 259 |
| copy / copies | 67 | 0 | 0 | 9 | 99 |
| release (lease-release + releasedDate) | 58 | 3 | 2 | 4 | 21 |
| scan | 164 | 20 | 8 | 0 | 1 |
| sync | 324 | 28 | 20 | 27 | 416 |
| identification | 297 | 16 | 27 | 0 | 1 |
| identity | 45 | 2 | 4 | 1 | 0 |
| evidence | 29 | 2 | 1 | 0 | 0 |
| movie | 440 | 17 | 1 | 19 | 239 |
| media | 337 | 63 | 8 | 23 | 388 |
| canonical | 1 | 3 | 0 | 0 | 2 |
| catalog | 35 | 1 | 0 | 0 | 0 |
| watchlist | 100 | 16 | 1 | 18 | 317 |
| watch.?status | 132 | 16 | 0 | 8 | 89 |
| epoch / generation / lease / revision | 49 / 59 / 179 / 18 | 12 / 4 / 20 / 1 | 0 / 0 / 5 / 1 | 0 / 0 / 4 / 2 | 0 / 0 / 23 / 6 |
| refresh | 125 | 3 | 3 | 4 | 108 |

Identifier-level facts (Kotlin body): `userId` 278 vs `OwnerId` 6 / `owner` 16; `connectionId` 116 + `connectionIds` 17 vs `accountId` 67 +
`accountIds` 4; `LinkedAccountId` 6 and `linkedAccountId` 0; `externalAccountId` 19; `mediaId` 37 + `MEDIA_ID` 54 vs `movieId` 22;
`sourceId`/`SOURCE_ID` 25; `Provider` appears in 77 `ServiceProvider` uses and 10 `indexByProvider` calls; "canonical" never names a type
(L7414 uses it for a Simkl account ID; V10 header says "canonical media catalog").

Types: 368 classes/interfaces/objects in `MediaLibrary.kt`; `Simkl*` 57, `RealDebrid*` 16, `Tmdb*` 7, `Gemini*/OpenAi*/SpringAi*` 7.

## 2. Term-by-term analysis

### 2.1 provider / service provider / service / service catalog / connector

| Meaning actually used | Where | Cite |
|---|---|---|
| (a) A linkable remote product: PG enum `service_provider` (`real_debrid`, `simkl`), jOOQ type `ServiceProvider` | V1:17, V5; 77 uses | L289 import, L7330 |
| (b) API descriptor of (a) with capabilities, logo, display name | `Provider`, `GET /api/providers` | L6373, L6393 |
| (c) Role-interface prefix "adapter for one (a)" | `ProviderInventorySource`, `ProviderSourceDetailsReader`, `ProviderAuthorizationHandler`, `ProviderConnectionRevoker` | L4211, L9179, L6350, L585 |
| (d) AI model vendor | `APP_AI_PROVIDER` yaml:40; `provider: String` in validator | L2744-2809 |
| (e) OIDC identity provider | yaml:308 `provider.google` | - |
| (f) Any upstream HTTP system, in error slugs/comments | `provider-unavailable`, `provider-rate-limited`, "Provider inventory changed" | L1136, L1102, L7232 |
| **service** (g) Spring stereotype/suffix | 26 `@Service`, 9 `*Service` classes | L6227 etc. |
| (h) = (a) in docs and user text | ARCHITECTURE.md "Service"; `ProviderNotConfiguredException("This service is not configured")` | L1607 |
| (i) Set of (a) with a role: `inventoryServices`, `playbackServices` | `InstalledServices` | L3711-3712 |
| (j) Remote system generally | `UpstreamServiceException`, Temporal `workflowServiceStubs`, `GeminiServiceTier` | L10111, L2413 |
| **service catalog** | capability registry interface, implemented by `InstalledServices` | L7336, L3704 |
| "connector" | yaml only: task queue `connector-real-debrid`, `connector-max-concurrent-activities` (yaml:8-12,162-165); Kotlin 0 hits; Gradle module names | - |

Collisions: "service" is simultaneously the domain noun (h), a Spring suffix (g), and "upstream system" (j). "provider" is simultaneously
linkable service, AI vendor, OIDC IdP and generic upstream. `ServiceProvider` is two nouns glued together; the sibling `Provider` DTO
re-uses it. `accountCardinality` (L7330) and display name (L6383-6386) are hard-coded `when` blocks per enum constant, not data.
Verdict: the domain noun is **Service**; ban `*Service` as a class suffix so the word has exactly one meaning; use "upstream" for generic
remote systems; "AI model vendor" and "identity provider" stay outside the domain vocabulary (config only). "Provider" and "connector"
disappear from domain names.

### 2.2 connection / connectionId / linked account / account / external account

| Name | Denotes | Cite |
|---|---|---|
| `Connection` (+`ConnectionStatus`) | Public summary of a user's link: id, externalAccountId, provider, status, lastSyncedAt, accountUrl | L1386, L1381; `GET /api/connections` |
| `LinkedAccount` / table `linked_account` | Credentialed row incl. encrypted blob, generation, refresh lease | L4738, V9:2 |
| `LinkedAccountId`, `OwnerId` | Value classes | L1318-1321 |
| `AuthorizedAccount` | Fence reference (owner, account, generation); parameters named `connection`, `account`, `ref` interchangeably | L1324, L7164, L9175 |
| `ActiveSimklConnection` | Decrypted handle + generation + `canWrite` | L7380 |
| `connectionId` | The `linked_account.id`. DB column is `account_id` (54 refs). Appears as `Sync.connectionId` L9491, `LibraryCopy.connectionId` L4422, `ScanTarget.connectionId` L3938, `ScanRequest.connectionId` L7156, `Completed.connectionId` L1446 | docs/ARCHITECTURE.md "Remaining decisions" already flags this split |
| `ConnectionAuthorization*`, `ConnectionSyncWorkflow`, `ConnectionScanWorkflow` | Per-account activities named after the link, not after what they do | L1426, L1713, L1635 |
| "connection" (infra) | Reactor `ConnectionProvider`, Hikari `connection-timeout`, Gemini `googleConnection`, `GoogleGenAiConnectionProperties` | L6092, yaml:103, L2437 |
| `externalAccountId` | The remote account ID on the service (RD user ID; Simkl account ID) | V1:23, L4742 |
| `Account` (web) | `ConnectedAccount` = `Connection` joined client-side to `Provider` for capabilities and label | web `features/vault/lib/linkedAccounts.ts:3-31` |

Collisions: one row has four type names (`Connection`, `LinkedAccount`, `AuthorizedAccount`, `ActiveSimklConnection`) and three id names
(`connectionId`, `accountId`, `LinkedAccountId`); wire says connection, DB says account, web says both (`/account` route,
`useVaultConnections`, 407 vs 304 lines). `ConnectionNotFoundException` is thrown when an adapter is missing (L4232, L9194; 13 throw sites),
a different failure. `lastSyncedAt` on `Connection` is `inventory_sync.last_synced_at` (L4774), set by scan publication (L4068), so it is
null for Simkl accounts and is not "synced" (identification may still be running).
Verdict: **Account** (drop "linked"/"connection"; the verb is "link"); ID is `accountId` everywhere; the remote ID is `externalId`
(not `externalAccountId`, which repeats "account"); `userId` replaces `OwnerId`/`owner`.

### 2.3 authorization / grant / credentials

| Meaning | Where |
|---|---|
| Device-code link attempt (the flow) | `ConnectionAuthorization`, `/api/connection-authorizations`, `DeviceAuthorizationAttempt`, `ClaimedDeviceAuthorizationAttempt`, `AuthorizationAttempt`, `DeviceAuthorizationState`, `SimklDeviceSessionState`, table `account_authorization`. Same row, 5 words: authorization / attempt / approval (`approvalContext` L2198) / session / flow (`DeviceCodeFlow` L1412). Three attempt data classes for one table (L371, L1847, L1870) plus a fourth `Pending/Completed` pair in the API type (L1432-1442) |
| Currently valid user approval of an account | column `authorization_generation` (39 uses), `reauthorizationRequired` (73 reauthoriz* hits), `AuthorizedAccount`, `ConnectionReauthorizationRequiredException` (20 uses). Docs and 26 comments call this a "grant"; no type is named Grant except `StreamGrant` |
| `StreamGrant` | Payload inside the playback ticket (copy, account, target URL, expiry): a third "grant" meaning (L6298) |
| RFC 8628 error | `DeviceAuthorizationGrantError`, `DeviceCodeGrant`, `RefreshTokenGrant` (OAuth protocol terms, keep) |
| HTTP/Spring Security | `Authorization` header, `SimklAuthorizationDeniedException` (user clicked deny, L7742), `RealDebridAuthorizationException` (401, L6737) |
| **credentials** | (1) encrypted blob `LinkedAccount.credentials: ByteArray` L4743; (2) RD `RealDebridCredentials(client, tokens, expiresAt)` L6722; (3) RD `DeviceCredentials(clientId, clientSecret)` L6805, a per-device OAuth client, not user secrets; (4) Simkl `SimklCredentials(accessToken)` L8770 vs `SimklStoredToken` L7581 vs `SimklTokenResponse` L7430 (three token shapes); (5) `GoogleCredentials` (GCP, unrelated) |

Verdict: **Link attempt** for the flow (rename "authorization" away, leaving it for HTTP/OAuth); **Grant** for the approval behind an
account, identified by a `generation`; **Credentials** = only the sealed secret blob of an account (service-specific shape inside);
`DeviceCredentials` is RD client registration, not Credentials. `StreamGrant` becomes `TicketClaims`.

### 2.4 capability / source / role interfaces

`ProviderCapability {INVENTORY, PLAYBACK, WATCHLIST}` (L7322) has 3 values but there are 6 role interfaces: `InventorySource`
(L4200), `SourceDetailsReader` (L9174, internal "evidence capability", not advertised), `PlaybackSource` (L6277), `PlaybackCheckin`
(L6223), `ProviderAuthorizationHandler` (L6350, mandatory), `ProviderConnectionRevoker` (L585, optional). WATCHLIST is not backed by an
interface at all: `InstalledServices` hard-codes `ServiceProvider.simkl.takeIf { simkl.configured }` (L3713). Three dispatch layers exist
for each role: generic port, `Provider*` adapter port, `Routing*` class; five separate `byProvider[...]` lookups (L601, L1550, L4232,
L6239, L9194) each from its own `indexByProvider` call (10 calls, L6421). `Provider.capabilities` is built by `describe` (L6381).
"Capability" also appears in comments as "Pull capability" (L4199) and "Evidence capability" (L9173).

"source" has five unrelated meanings:
| Meaning | Cite |
|---|---|
| remote ID of an inventory item (`source_id`, `sourceId`, 25 uses) | V1:49, L6280 |
| supplier of movie metadata, `MetadataSource {TMDB, SIMKL, SIMKL_LIST}` (SQL also stores `'legacy'`) | L5654, V14, L5906 |
| external-ID namespace, column `media_external_id.source` (`tmdb|imdb|simkl`, distinct set from the previous one) | V10:16 |
| role-interface suffix (`InventorySource`, `PlaybackSource`) | L4200, L6277 |
| the details of an item for the LLM (`SourceEvidence`, `SourceDetailsReader`) | L9161 |

Verdict: **Capability** = the one word for "what a Service can do for an Account"; role interfaces named `<Capability>Capability`;
"source" retired (metadata supplier and external-ID namespace unify as **Namespace**; remote item ID becomes `externalId`).

### 2.5 inventory / entry / item / copy / release / scan

One thing, four names, all in use at the same time:
- remote row from the Service: `InventoryItem` (L3828), staged in `inventory_scan_item` (V13:3), parameter `item`, JSON `items`.
- stored row: `inventory_entry` (V9:8; renamed from `debrid_entry`), `INVENTORY_ENTRY`, `InventoryEntryRecord`, `EntrySnapshot` L2892, `EntryIdentifier` L2243, `StaleEntryPurgeWorkflow` L5179, `entry_identification.entry_id`; `InventoryPage.entries` (L3839) holds *items*.
- user-facing: `LibraryCopy` (L4420), `/api/library/movies/{id}/copies`, `PlaybackCopy` L6183, `copyId`, but `MediaDetail.entries: LibraryCopy[]` (openapi) and web variable `entry.id` passed as `copyId` (`MediaDetailView.tsx:433`).
- `Copy` is also a cursor variant (`LibraryCursor.Copy` L4330) and `PlaybackIntent.COPY` means "copy the stream URL" (L6221), colliding with the noun on the same request (`CreatePlaybackRequest{copyId,intent}`).
- `copy.id == inventory_entry.id` (L6202), so copy is an identity-preserving *view*: published (`last_seen_epoch = completed_epoch`, L3814-3820) AND identified (L3823).
- "release": 0 uses as a noun in code; ARCHITECTURE.md uses it for a file version ("imports two releases"). In code it means lease release (L527, L1927, L7086 `releaseOnFailure`) and release date (`releasedDate`, `WatchlistSort.RELEASED`, TMDB `release_dates`).
- "scan": process of listing an account's full inventory (`InventoryScanner`, `ScanScope`, `ScanPolicy`, `ScanAttempt`, `ScanStart`, `ConnectionScanWorkflow`); but column `scan_epoch` also fences identification tables (`entry_identification`, `identification_observation`, `identification_lease`) and `ScanScope` is passed to `IdentificationBatch` (L3562-3566). Config namespace is `app.inventory.scan` (yaml:172). `ScanRequest` (L7151) is a workflow payload but uses the HTTP suffix. `ScanTarget` (L3937) is a third account-fence type.
- other column quirks: `inventory_entry.hash` vs `InventoryItem.infoHash`; `name` (file name) vs `title`; `status TEXT CHECK (status='downloaded')` stores one possible value (V1:54).

Verdict: **Item** (stored and in code), **Copy** (the user-facing view: an Item that is published and identified; not a table), **Scan** (only the
act), **Inventory** (the published set of Items of one account). Retire "entry", "release".

### 2.6 sync / refresh

"sync" denotes seven different things:
1. API resource `Sync` (`/api/syncs`) = user-triggered run = scan then identification passes (`ConnectionSyncWorkflow`, L1713; result L9630).
2. `inventory_sync` table = per-account inventory header (epoch, scan lease, completed epoch, removed_count, last_synced_at).
3. `watch_status_sync` table = remote cursors, revision, last checked (V10:211, V16, V17).
4. `media_metadata_sync` table = per-source metadata patch + schema version (V10:25, V14) (nothing is synchronised).
5. `SimklSyncApi/Client` = Simkl's own `/sync` endpoints (vendor name).
6. `SyncState` enum (7 values) = Temporal execution status (L9478); `WatchStatusSyncState` = cursor object (L10236).
7. `SyncProperties` (yaml `app.sync`) = Temporal task queues plus maintenance intervals (stale-entry cleanup, 30d cleanup) unrelated to the above.

"refresh": credentials token rotation (`refreshToken` 23, `claimRefresh`, `refresh_lease_id`, `RefreshedAccess`), watchlist re-import
(`WatchlistRefresh` L10622, `POST /api/watchlist/refresh`, `SimklWatchRefresh` L8882, `SimklRefreshCoordinator` L8456), and HTTP rate-limit
refresh (`limitRefreshPeriod`). Web hits 108.
Verdict: **Sync** = the end-to-end run (API, workflow, `SyncStatus`, `SyncResult`) only. DB state tables get nouns for what they hold
(`inventory`, `watch_status_import`, `movie_metadata`). "refresh" only means credential refresh; watchlist re-import is "import".

### 2.7 identification / evidence / identity / enrichment

- `Identification` sealed (Identified | Unresolved) L2577 = the decision; `IdentificationOutcome {IDENTIFIED, UNRESOLVED, FAILED, SKIPPED}` L2902 = per-run counter key; `ObservationStatus {IN_PROGRESS, UNRESOLVED, FAILED}` L3028 = stored latest non-accepted result (`identification_observation.status`; adds IN_PROGRESS that duplicates the lease row); `UnresolvedReason` L2552 (SQL adds `UNSPECIFIED`, V15); `entry_identification` (accepted) / `identification_lease` (fence) / `identification_observation` (outcome).
- "identity" is three things: login (`features/identity`, `AppUser`, `LoginIdentity` L1229; `IdentityController` returns the profile), movie ID resolution (`MovieIdentityRepository` L5665, `MovieIdentityConflictException`), and `identification` above.
- "evidence": (a) sanitized facts about an Item given to the LLM (`SourceEvidence` L9161, `readDetails`); (b) the LLM's justification `evidenceSummary` (L2580, column `evidence_summary`); (c) TMDB `movieEvidence()` L9736; (d) "evidence for a merge" (L2365).
- "enrichment": `MovieEnrichment` fun interface (supplemental artwork by TMDB ID, L2328), `MediaEnrichment` (cast+recommendations+similar for the UI, L5302), `SimklMovieEnrichment` (L8057), `POST /api/watchlist/details` (`enrichWatchlist`), `CachedEnrichment`.
- "resolve": `MediaResolveService` (external ID to movie, L5414), `resolveConnection` (account lookup, L354), `PlaybackSource.resolve` (stream URL, L6280), "unresolved" (identification).

Verdict: **Identification** (decision) with one **Outcome** enum for run results and stored latest-failure (`UNRESOLVED`, `FAILED`;
IN_PROGRESS is the lease). **Evidence** only for facts given to the model; the justification is `rationale`. Login stays "login"
(`login_identity`); external IDs are not "identity". Retire "enrichment" (use `details`, `related`, `artwork`); `resolve` only for ExternalId -> Movie.

### 2.8 movie / media / canonical / catalog / external id / metadata

- `media` table has `type TEXT CHECK (type='movie')` (V1:83), `MediaType {movie}` single-value enum (L4399, 30 uses). Types coexist: `MediaDetail`, `MediaController`, `/api/media/{id}`, `mediaId` 37 / `MEDIA_ID` 54 versus `LibraryMovie`, `WatchlistMovie`, `MovieCatalog`, `MovieMetadata`, `movieId` 22, `/api/library/movies`, `MovieLookup`.
- "canonical": only in SQL comments; the owner-term "canonical" is real (V10 "canonical media") but no code type says it: the `media` row *is* the canonical (global, non-user) record.
- "catalog": `MovieCatalog` (our canonical movie store, L5496), `SimklCatalogClient/Api` (Simkl's movie DB, L7508), `ServiceCatalog` (capability registry), doc section "Catalog" (write protocol 4).
- ID systems: `MovieIdNamespace {TMDB, IMDB, SIMKL}` L2333 + `ExternalMovieId` sealed L2340 (+ API `MediaExternalIds{simklId,simklSlug,simklUrl,tmdbId,imdbId}` L5252, five fixed fields) + `MetadataSource {TMDB,SIMKL,SIMKL_LIST}` L5654 + `media_external_id.source` + `media_metadata_sync.source`. Two enums, two string columns, one idea ("which outside system said this").
- `Identified.tmdbId` (L2579) is a TMDB-specific field inside a generic decision type.

Verdict: **Movie** (global canonical record; no `type`), **ExternalId** = (Namespace, value). **Namespace** is one enum for ID namespace and metadata supplier.
Avoid "media" (YAGNI: one value); if series appear later, rename once to Title.

### 2.9 watchlist / watch status / status-state enums

Watch status exists as: `WatchStatus {NONE, PLAN_TO_WATCH, WATCHED, DROPPED}` (L10223, with `stored` strings), `WatchStatusUpdate {PLAN_TO_WATCH, WATCHED, NONE}`
(L10436, a subset), `SimklMovieStatus {PLAN_TO_WATCH("plantowatch"), COMPLETED, DROPPED}` (L8794), PG text CHECK (V10:222 `plan_to_watch|watched|dropped`),
API `LibraryMovie.watchStatus` plus redundant `watched` boolean (L4417), `WatchedFilter {ALL, UNWATCHED, WATCHED}` (L4387), and `UpdateWatchStatusRequest.status`.
NONE means "no row" (L10292 deletes). The watchlist is not a table: it is `watch_status = PLAN_TO_WATCH` for the user's single Simkl account (`WATCH_STATUS.STATUS.eq(PLAN_TO_WATCH)`
L10694), hard-wired to `ServiceProvider.simkl` at L10270, L10317, L10693. Upstream Simkl vocabulary: `plantowatch | completed | dropped`; ours: `watched`.

Status / state / outcome enums (23 value-bearing types; "status" and "state" mixed):
| Type | Values | Line | Verdict |
|---|---|---|---|
| ConnectionStatus | ACTIVE, REAUTHORIZATION_REQUIRED | L1381 | keep as `AccountStatus {ACTIVE, RELINK_REQUIRED}` (or boolean) |
| ConnectionAuthorizationStatus | PENDING, COMPLETED | L1407 | `LinkAttemptStatus`; discriminator of a sealed type; keep (API) |
| SyncState | RUNNING, PAUSED, COMPLETED, FAILED, CANCELED, TERMINATED, TIMED_OUT | L9478 | upstream (Temporal) values already; rename `SyncStatus` |
| WatchStatus / WatchStatusUpdate | 4 / 3 | L10223, L10436 | one enum, 3 values; absence = null |
| SimklMovieStatus | 3 + wire codes | L8794 | vendor wire; map in adapter only |
| WatchlistState | DISCONNECTED, RECONNECT_REQUIRED, PENDING, READY | L10612 | derived page state; `WatchlistStatus`; overlaps account status (RECONNECT_REQUIRED = RELINK_REQUIRED) |
| IdentificationOutcome | IDENTIFIED, UNRESOLVED, FAILED, SKIPPED | L2902 | keep as the single outcome enum |
| ObservationStatus | IN_PROGRESS, UNRESOLVED, FAILED | L3028 | delete; use Outcome (IN_PROGRESS = lease row) |
| UnresolvedReason | 4 (+UNSPECIFIED in SQL) | L2552, V15 | keep; drop UNSPECIFIED by re-running |
| MovieChanges | INITIAL, STATUSES, REMOVALS, BOTH, NONE | L5590 | internal; bit-set of {STATUSES, REMOVALS} makes BOTH/NONE/INITIAL redundant |
| SyncStartIssue | REAUTHORIZATION_REQUIRED, UNCONFIRMED | L9202 | reuse AccountStatus value; one value left |
| DeviceAuthorizationState | AwaitingApproval, Approved, Authorized (sealed) | L2170 | private to RD linker |
| SimklDevicePollResult | Approved, Pending, SlowDown, Expired, Denied | L7445 | RFC 8628 wire, keep inside Simkl adapter |
| ActivityOutcome / FailureCategory | 3 / 8 | L615, L2378 | infrastructure; keep (not domain) |
| MediaType | movie | L4399 | delete (single value) |
| MetadataSource / MovieIdNamespace | 3 / 3 | L5654, L2333 | merge into Namespace |
| ProviderCapability / AccountCardinality | 3 / 2 | L7322, L7328 | `Capability` (3rd value `WATCH_STATUS`) / keep |
| PlaybackIntent | PLAY, COPY | L6221 | `PLAY`, `COPY_URL` (collides with Copy) |
| LibrarySort / WatchlistSort / WatchedFilter | 2 / 3 / 3 | L4385, L10598, L4387 | `MovieSort` (RECENT, TITLE, RELEASED), filter by WatchStatus |
| GeminiServiceTier | STANDARD, FLEX | L2413 | config enum for a vendor |

Casing inconsistency: wire enums are SCREAMING_SNAKE except provider (`real_debrid`, `simkl`; openapi `Connection.provider`) and `type: "movie"`.
Column `status` text values are lowercase, API uppercase (`WatchStatus.stored`, L10223).

## 3. Proposed canonical ontology

### 3.1 Glossary (13 domain concepts, 3 views)

1. **User**: a person with a local ID who owns all private data; resolved from a login identity (issuer, subject) and never given playback rights by login alone.
2. **Service**: a remote product a user can link (Real-Debrid, Simkl); identified by a stable `ServiceId`, offering a fixed set of Capabilities and an account cardinality.
3. **Capability**: one role a Service can play for an Account, one of `INVENTORY` (list items and give details about one), `PLAYBACK` (resolve an item to a stream), `WATCH_STATUS` (read and write per-movie status).
4. **Account**: one user's link to one remote account on a Service; holds sealed Credentials and the current Grant, and is the sole owner key of inventory and watch statuses.
5. **Grant**: the user's current approval of an Account, identified by a `generation` that changes only on re-approval (token refresh rotates Credentials inside a generation); all background work and tickets are fenced to (user, account, generation).
6. **LinkAttempt**: an expiring device-code flow that either creates an Account or renews the Grant of an existing one (status PENDING or COMPLETED; completion is an idempotent receipt).
7. **Item**: one file bundle (a torrent/download) in an Account's Inventory, identified by the Service's `externalId`; the published set of Items of one Account is its **Inventory**, replaced atomically by a **Scan**.
8. **Scan**: one fenced pass that lists an Account's full Inventory from its Service, stages Items, and publishes the whole set at once under a new `epoch`.
9. **Sync**: the user-visible run for one Account: a Scan followed by Identification of the new Items, repeated while a resync is requested; its status is Temporal's.
10. **Identification**: a revisable per-user decision (made by the model from Evidence) that assigns one Movie to an Item, or records an Unresolved/Failed Outcome with a reason.
11. **Movie**: the single global (not per-user) canonical record of a film, holding merged Metadata and its ExternalIds; the only entity not owned by a User.
12. **ExternalId**: a Movie's identifier in an outside Namespace (`TMDB`, `IMDB`, `SIMKL`); at most one per Namespace per Movie; also names the supplier of a Metadata patch.
13. **WatchStatus**: one Account's latest status for one Movie, `PLAN_TO_WATCH | WATCHED | DROPPED` (absence = no status); not an event history.

Views, not stored concepts (queries only; name them but do not model them):
- **Copy**: a published Item that has an accepted Identification (same ID as the Item); what the user browses and plays.
- **Library**: the user's Movies that have at least one Copy.
- **Watchlist**: the user's Movies whose WatchStatus is `PLAN_TO_WATCH`.

Words used only inside implementation, not domain: **Evidence** (sanitized Item facts given to the model; the model's answer text is `rationale`),
**Credentials** (sealed secret blob of an Account), **Ticket** (encrypted short-lived playback authorization carrying `TicketClaims`), **Metadata** (descriptive Movie fields; one patch per Namespace merged by precedence).

### 3.2 Concept map (text)

```
User 1--* Account *--1 Service --offers--> Capability {INVENTORY, PLAYBACK, WATCH_STATUS}
Account 1--1 Grant(generation)         LinkAttempt --creates--> Account | --renews--> Grant
Account[INVENTORY] 1--1 Inventory 1--* Item        (Inventory replaced atomically by Scan(epoch))
Account[INVENTORY] --Sync--> Scan -> Identify(new Items)
Item 0..1 --Identification--> Movie                 Item + Identification  =  Copy (view)
Movie 1--* ExternalId(namespace, value)             Movie 1--* Metadata(namespace patch)
Account[WATCH_STATUS] *--* Movie via WatchStatus    Watchlist = WatchStatus PLAN_TO_WATCH (view)
Library = Movies with >=1 Copy (view)               Playback = Copy -> Grant check -> Ticket -> stream URL
```

### 3.3 Operational words (one meaning each; use as column/field suffixes)

| Word | Means | Today |
|---|---|---|
| generation (UUID) | Grant version; changes on re-approval | `authorization_generation`, `target_generation` |
| epoch (BIGINT, from sequence) | Scan fence; Items with `last_seen_epoch = completed_epoch` are published | `scan_epoch`, `completed_epoch`, `inventory_epoch_seq` |
| lease (`lease_id`, `lease_until`) | Single-writer claim with expiry | refresh lease, scan lease, identification lease, link-attempt lease |
| revision (UUID) | Changes on every publish of a view; client cache key and write fence | `watch_status_sync.revision`, `WatchlistPage.revision` |
| version (int) | Operator-chosen policy knob | `prompt_version`, `identification_version`, `schema_version`, `metadata_version` |
| cursor | Opaque pagination or remote delta position | `LibraryCursor`, `remote_cursor` |

## 4. Rename map (old -> new)

### 4.1 Types

| Old | New |
|---|---|
| `ServiceProvider` (jOOQ enum, L289), `Provider` (DTO L6373) | `ServiceId` (Kotlin enum), `Service` (API descriptor incl. capabilities) |
| `ServiceCatalog`, `InstalledServices`, `indexByProvider`, `ProviderIndex`, `Routing*` (2) | one `Services` registry (capabilities + lookup) |
| `ProviderCapability` | `Capability` |
| `InventorySource`, `ProviderInventorySource` | `InventoryCapability` (one interface; routing by registry) |
| `SourceDetailsReader`, `ProviderSourceDetailsReader`, `SourceEvidence` | `InventoryCapability.details(item)`, `ItemEvidence` |
| `PlaybackSource` (+`PlaybackCheckin`) | `PlaybackCapability` (+ `WatchStatusCapability.checkin`) |
| `Simkl*` watch classes (see 6) | `WatchStatusCapability` + `SimklWatchStatus` adapter |
| `Connection`, `ConnectionStatus` | `Account`, `AccountStatus` |
| `LinkedAccount` (credentialed) | `AccountCredentials` (internal) |
| `AuthorizedAccount`, `ScanTarget` | `Grant(userId, accountId, generation)` |
| `LinkedAccountId`, `OwnerId` | `AccountId`, `UserId` |
| `LinkedAccountRepository` | `Accounts` (see 5) |
| `ConnectionAuthorization` (+Controller, Service, Status, Request, Pending, Completed) | `LinkAttempt` (+ `LinkController`, `LinkAttemptStatus`) |
| `AuthorizationAttempt`, `DeviceAuthorizationAttempt`, `ClaimedDeviceAuthorizationAttempt` | one `LinkAttempt` row type (+ `claimed` flag) |
| `AccountAuthorizationRepository`, `DeviceAuthorizationRepository` | `LinkAttempts` (facade deleted) |
| `ProviderAuthorizationHandler`, `DeviceAuthorizationService`, `SimklDeviceAuthService` | `Linker` role; `RealDebridLinker`, `SimklLinker` |
| `ProviderConnectionRevoker`, `AccountDisconnectionService` | `Linker.revoke` (default no-op) + `Accounts.unlink` |
| `AuthorizationTimeouts`, `ConnectionProperties` | `LinkTimeouts`, `AccountProperties` |
| `ConnectionNotFoundException` (also for missing adapter) | `AccountNotFoundException`; new `CapabilityUnavailableException` |
| `ConnectionReauthorizationRequiredException`, `ProviderNotConfiguredException`, `UnsupportedProviderException` | `RelinkRequiredException`, `ServiceNotConfiguredException` (merge unsupported into it) |
| `InventoryPage`, `InventoryItem`, `InventoryScanner`, `InventoryScanRepository`, `InventoryPublication` | `ItemPage`, `Item`, `Scanner`, merge into `Items`, `Scan.publish` |
| `EntrySnapshot`, `EntryIdentifier`, `StaleEntryPurgeWorkflow` | `ItemSnapshot`, `Identifier`, `StaleItemPurgeWorkflow` |
| `ScanRequest` (workflow payload) | `ScanCommand` |
| `ConnectionSyncWorkflow`, `ConnectionScanWorkflow`, `ConnectionSyncCommand` | `SyncWorkflow`, `ScanWorkflow`, `SyncCommand` |
| `SyncState` | `SyncStatus` |
| `LibraryCopy`, `PlaybackCopy` | `Copy` (one shape + playback projection) |
| `StreamGrant` | `TicketClaims` |
| `ObservationStatus` | delete (use `Outcome`); rename `IdentificationOutcome` to `Outcome` |
| `MediaType` | delete |
| `MediaDetail`, `MediaController`, `MediaResolveRequest/Response/Service`, `MediaExternalIds` | `MovieDetail`, `MovieController`, `ResolveRequest/Response`, `ExternalIds` |
| `MediaEnrichment`, `MediaEnrichmentService`, `MovieEnrichment` | `MovieRelated` (cast, recommendations, similar), `MovieArtwork` |
| `MovieCatalog` | `Movies` (repository) |
| `MovieIdNamespace`, `ExternalMovieId`, `MetadataSource` | `Namespace`, `ExternalId`, (merged into Namespace) |
| `WatchStatusUpdate`, `SimklMovieStatus` | delete; adapter maps wire strings |
| `WatchStatusSyncState`, `WatchlistAccount` | `WatchStatusImport`, derive from Account |
| `WatchlistRefresh`, `SimklRefreshCoordinator`, `SimklWatchRefresh`, `SimklWatchPublisher` | `WatchImport*` (generic over Service) |
| `SyncProperties` | split: `SyncProperties` (workflow), `MaintenanceProperties` |

### 4.2 Tables and columns

| Old | New |
|---|---|
| `service_provider` PG enum | `service` TEXT with CHECK or no constraint (see cuts) |
| `linked_account` | `account`; `external_account_id` -> `external_id`; `authorization_generation` -> `grant_generation`; `reauthorization_required` -> `relink_required`; `refresh_lease_*` kept (credential refresh) |
| `account_authorization` | `link_attempt` (`state` -> `sealed_state`; `target_id` -> `target_account_id`) |
| `inventory_sync` | `inventory` (PK `account_id`); `last_synced_at` -> `last_scanned_at` |
| `inventory_entry` | `inventory_item`; `source_id` -> `external_id`; `hash` -> `info_hash`; `name` -> `filename`; drop single-value `status` |
| `inventory_scan_item` | `inventory_staging` |
| `entry_identification` | `identification` (`entry_id` -> `item_id`, `media_id` -> `movie_id`, `evidence_summary` -> `rationale`) |
| `identification_observation` | `identification_outcome` (`status` -> `outcome`: UNRESOLVED or FAILED; drop `unresolved_reason` duplicate column) |
| `identification_lease` | unchanged (`entry_id` -> `item_id`) |
| `media` | `movie` (drop `type`) |
| `media_external_id` | `movie_external_id` (`source` -> `namespace`) |
| `media_metadata_sync` | `movie_metadata` (`source` -> `namespace`, `synced_at` -> `fetched_at`; drop `'legacy'`) |
| `watch_status` | `media_id` -> `movie_id` |
| `watch_status_sync` | `watch_status_import` |
| `app_user`, `login_identity` | unchanged |

### 4.3 Endpoints and wire fields

| Old | New |
|---|---|
| `GET /api/providers`, `/{provider}/logo` | `GET /api/services`, `/{service}/logo` (`Service.accountCardinality`, `capabilities`) |
| `GET /api/connections`, `GET/DELETE /api/connections/{id}` | `GET /api/accounts`, `GET/DELETE /api/accounts/{id}`; `Account` carries capabilities and label so the web `ConnectedAccount` join disappears |
| `/api/connection-authorizations` (+`/{id}`, `/complete`) | `/api/link-attempts` (+`/{id}`, `/{id}/complete`); request `{service, accountId?}` |
| `/api/syncs` (`connectionIds`, `Sync.connectionId`, `lastSyncedAt`) | `/api/syncs` (`accountIds`, `accountId`, `lastScannedAt`) |
| `/api/library/movies`, `/{id}`, `/{id}/copies`; filter `connectionId` | unchanged paths (Library is a named view); filter `accountId`; `LibraryCopy.connectionId` -> `accountId` |
| `/api/media/{id}`, `/{id}/enrichment`, `/{id}/watch-status`, `POST /api/media/resolve` | `/api/movies/{id}`, `/{id}/related`, `/{id}/watch-status`, `POST /api/movies/resolve` |
| `MediaDetail.entries` (array of LibraryCopy) | `copies` |
| `MediaDetail.watched` / `LibraryMovie.watched` | delete (derive from `watchStatus`); `watchStatus` nullable instead of `NONE` |
| `PUT /api/media/{id}/watch-status {status: PLAN_TO_WATCH|WATCHED|NONE}` | `PUT` with 3 statuses; `DELETE` clears |
| `POST /api/watchlist/refresh`, `/details` | `POST /api/watchlist/import`, `POST /api/watchlist/details` (drop "enrich") |
| `CreatePlaybackRequest.intent: PLAY|COPY` | `PLAY|COPY_URL` |
| `Provider.capabilities` `WATCHLIST` | `WATCH_STATUS` |
| enum values `real_debrid`, `simkl`, `movie` | `REAL_DEBRID`, `SIMKL`; drop `type` |
| `MediaExternalIds{simklId,simklSlug,simklUrl,tmdbId,imdbId}` | `externalIds: [{namespace, value, url?}]` |
| yaml `app.connections.*`, `app.sync.task-queue: connector-real-debrid`, `connector-*` | `app.accounts.*`, task queue `inventory` (named for the role), `inventory-*` |
| yaml `app.real-debrid`, `app.simkl`, `app.tmdb` | unchanged (vendor config) |

## 5. Naming conventions

| Rule | Reason / evidence |
|---|---|
| **Ban `*Service`** as a class suffix (9 classes, 26 `@Service`); keep the word for the domain concept only. A stateful orchestrator is named by its verb-er (`Linker`, `Scanner`, `Identifier`, `Importer`) | removes meaning (g) from 2.1 |
| **Ban `*Manager`** (0 today), **ban `*Handler`** for domain classes (`ProviderAuthorizationHandler`); keep only `@ExceptionHandler` advisors (`ApiExceptionHandler`, `SyncExceptionHandler`, 2) | Handler hides the verb |
| **Ban `*Access`, `*Reader`, `*Writer`, `*Coordinator`, `*Publisher`** unless it is the sole holder of one verb. `SimklAccountAccess`, `RealDebridAccess`, `WatchStatusWriter`, `WatchlistReader` are repositories or capability methods in disguise | 3 + 5 + 1 + 1 + 1 classes today |
| **Ban `*Routing*` / `*Router`** (2 classes); lookup is the registry's job | one canonical registration |
| **Data access = one `<Aggregate>Repository`** per aggregate (Account, Item, Movie, WatchStatus, LinkAttempt, User); ban `*Queries` (5 today, same job as 9 `*Repository`). Read models are methods, not classes | 14 data-access classes today, no uniform pattern |
| **`*Impl` allowed only where Temporal requires interface+Impl** (8 today: all Temporal); never for Spring beans | SDK constraint |
| **Per-service implementations** are named `<Vendor><Role>` (`RealDebridInventory`, `SimklWatchStatus`), implement `<Role>Capability`, and live under the vendor package | roles are discovered by Spring |
| **`Dto` suffix only for vendor wire types** (18 today, 18 Simkl/TMDB/RD); domain/API types carry no suffix | wire vs domain separation |
| **`*Request`** = HTTP body; **`*Command`** = workflow/activity input (`ScanRequest` and `IdentificationCommand` currently disagree) | L7151 vs L2881 |
| **`*Exception`** = thrown; **`*Failure`** = value describing an outcome (existing doc rule); one exception per condition, no reuse across meanings | `ConnectionNotFoundException` reused for missing adapter |
| **`Status`** for any enumerated lifecycle in a field or enum name; **`State`** only for opaque sealed bytes and OAuth `state` parameters | 6 `*State` enums and 6 `*Status` enums mixed today |
| **`<X>Id`** is always the local UUID of X; the remote key is `externalId`; no `sourceId`, `connectionId`, `entryId` | 3 competing names for one ID |
| **`userId`** is the owner key everywhere; ban `owner`, `OwnerId` | 278 vs 6 |
| **Enum wire values SCREAMING_SNAKE**, DB text/enum values lowercase snake; one mapping, in jOOQ forced types | 3 lowercase exceptions today |
| **Timestamps `...At`, durations `...Timeout/...Interval`, versions `...Version`** | already mostly followed |
| **Vendor name allowed only on types that speak that vendor's wire protocol or policy**; generic roles named for the role, never `Simkl*Coordinator` or `ActiveSimkl*` | see section 6 |
| Name files and types for the concept, not the layer (`Account.kt`, not `ConnectionController.kt`) | folders mix concepts today |

## 6. Types that embed vendor names

Vendor-named type counts: `Simkl*` 57, `RealDebrid*` 16, `Tmdb*` 7, `Gemini*` 4, `OpenAi*` 2, `SpringAi*` 1.

### 6.1 Genuinely vendor-specific (keep the vendor name)
- **Real-Debrid wire/protocol**: `RealDebridApi` L6553, `RealDebridClient` L6592, `RealDebridOAuthClient` L6860, `RealDebridHttpConfiguration` L6742, `RealDebridProperties` L6985, `RealDebridRequestPacing` L7005, `RealDebridException/AuthorizationException` L6732-6737, `RealDebridTokens` L6814, `RealDebridUser` L6828, `RealDebridTorrent`, `TorrentPage`, `TorrentFile`, `TorrentPlayback` L7045-7078, `RealDebridCredentials` L6722.
- **Real-Debrid role adapters** (vendor name is right; they implement a Capability): `RealDebridInventorySource` L6754, `RealDebridPlaybackSource` L6953, `RealDebridSourceDetailsReader` L7023.
- **Simkl wire**: `SimklSyncApi/Client`, `SimklCatalogApi/Client`, `SimklWriteApi`, `SimklWrites`, `SimklUsersApi`, `SimklAccountClient`, `SimklOAuthClient`, `SimklRedirectApi`, `SimklHttpConfiguration`, `SimklRequestInterceptor/Pacing`, `SimklProperties`, 7 `Simkl*Dto`, `SimklTokenResponse`, `SimklDeviceCodeResponse`, `SimklDevicePollResult`, `SimklError`, 5 `Simkl*Exception` (L7902-7911, L9021), `SimklMovieDetail(Dto)`.
- **Simkl role adapters**: `SimklPlaybackCheckin` L8387, `SimklMovieEnrichment` L8057 (to be the metadata adapter).
- **TMDB**: `TmdbClient` L9713, `TmdbImages` L9812, `TmdbMovie` L9842, `TmdbProperties` L9894, `TmdbInvalidResponseException` L9710, `TmdbResponseProjector` L9924 (shapes TMDB JSON for the model tool).
- **Model vendors**: `GeminiClientProperties`, `GeminiConfiguration`, `GeminiServiceTier`, `GeminiFailureClassifier` L987, `OpenAiFailureClassifier` L913, `OpenAiModelResponseValidator` L5481. `SpringAiFailureClassifier` L902 names the framework and is generic across vendors (keep).

### 6.2 Generic behaviour wearing a vendor name (rename, or the second Service will need a copy)
| Type | Evidence | Generic name |
|---|---|---|
| `ActiveSimklConnection` L7380 | account id + generation + decrypted credentials + `canWrite`; same job as `RealDebridAccess.RefreshedAccess` L6485 | `ActiveAccount<C>` |
| `SimklAccountAccess` L7375, `SimklConnectionService` L7595 | "valid account for user, mark relink required"; RD does the same in `RealDebridAccess` L6461 | one `CredentialAccess` |
| `SimklActivities` L8772 | remote change cursor; held in generic `WatchStatusSyncState.activity` L10237 and `MovieChanges.changesSince` L5593 | `ImportCursor` |
| `SimklMovieListItem`, `SimklMovieStatus`, `SimklMovieIds` | one watch-list row; enum duplicates `WatchStatus` | map in adapter, drop |
| `SimklRefreshCoordinator` L8456, `SimklWatchRefresh` L8882, `SimklWatchPublisher` L8811, `SimklLinked` L8451 | single-flight/backoff, fetch-decide-publish, user-linked event: all generic watch import | `WatchImport*` |
| `WatchStatusRepository`, `WatchlistQueries` | generic tables but filter `ServiceProvider.simkl` (L10270, L10317, L10693) | filter by capability |
| `InstalledServices` L3713 | watchlist capability decided by `simkl.configured` | adapter registers its Capability |
| `ServiceProvider.accountCardinality` L7330, `accountUrl` L1395, `describe` L6381 | per-vendor facts in `when` blocks | fields of `Service` data |
| `MetadataSource.SIMKL_LIST` L5657, `V10`/`V14` `'legacy'` | vendor-flavoured supplier ranks | one Namespace + precedence list |
| `MediaExternalIds{simklId,simklSlug,simklUrl,tmdbId,imdbId}` L5252 | five fixed vendor fields on the API | list of `ExternalId` |
| `Identification.Identified.tmdbId` L2579 | vendor field in the decision type | `externalId: ExternalId` if TMDB stays the sole target, else `ExternalId.Tmdb` (acceptable: TMDB is the reference namespace) |
| `ExternalMovieId.Tmdb/Simkl/Imdb` L2344-2356 | legitimate namespace values | keep as `ExternalId` cases |

### 6.3 Vendor-specific code with a generic name (hides the vendor)
`DeviceAuthorizationService/Repository/State/StateCodec/Properties/Exceptions` (L1826-2199, package `connectors/real-debrid`; hard-codes `ServiceProvider.real_debrid`
at L1888-1913, L1986, L2105-2156), `DeviceCode` L6787, `DeviceCredentials` L6805, `UnrestrictedLink` L6837, `credentialContext`/`approvalContext` (L6728, L2198, encryption context strings
`"real-debrid:..."`), `CredentialRefresh` (L1763, used by RD). Rename with the `RealDebrid` prefix or make them truly generic RFC 8628 device-flow code shared with Simkl.

## Candidate cuts

| Item | Est. lines removed | Risk |
|---|---:|---|
| `Routing*` + `Provider*` port duplicates + `indexByProvider` (2+4 types, 10 call sites) via one `Services` registry | 120-160 | Low |
| `InstalledServices`/`ServiceCatalog`/`ProviderIndex` merged into `Services` | 60 | Low |
| `ServiceProviderSchemaVerifier` (L7343-7372) + PG enum `service_provider` + `ALTER TYPE` migrations | 40 + schema | Low (generated enum cannot drift from itself; replace with TEXT + CHECK or leave) |
| `DeviceAuthorizationRepository` RD facade + two of three attempt types | 120-160 | Low |
| `ObservationStatus`, `WatchStatusUpdate`, `SimklMovieStatus`, `MediaType`, `MovieChanges` collapse | 60-90 | Low |
| `watched` boolean field (2 DTOs), `NONE` status, `unresolved_reason` duplicate column, `inventory_entry.status` column, `media.type` column | 40 + migration | Low |
| `MetadataSource` merged into `Namespace`; `'legacy'`/`SIMKL_LIST` ranks | 40 | Medium (needs metadata precedence rule) |
| Fixed-field `MediaExternalIds` replaced by a list | 15 + web | Low |
| Web `ConnectedAccount` join (`linkedAccounts.ts`) once `Account` carries capabilities | 40 web | Low |
| Separate `SourceDetailsReader` role folded into inventory capability (+ startup check L3716) | 40 | Low |

## Invariants to preserve

Naming changes must not change these (all are behavior, not names):
1. Grant generation fence: every background task, ticket and attempt carries (user, account, generation); a re-approval changes generation and invalidates them (`resolveConnection` L354-368, `lockAccount` L10312, `reconnectTarget` L4823); refresh rotates credentials inside a generation (L4897).
2. Atomic inventory publication: staged Items are visible only when `last_seen_epoch = completed_epoch` (L3814-3820); duplicates and unstable pagination abort the scan (L7229-7270).
3. Leases: link-attempt claim, credentials refresh, scan lease, identification lease are single-writer with expiry; `releaseOnFailure` (L7086) keeps the original error.
4. Owner-scoped identification and reuse: Copies and reuse queries always join through the user's accounts (`identifiedCopies`, L3822).
5. Fenced watch writes: lock account, compare generation AND the previously observed import revision/cursor before publishing (L10283, L10300-10308, `revision` V17); deletions only from a complete membership snapshot.
6. Remote calls outside transactions (disconnect L598-601, link completion L2092, inventory scan).
7. A saved Account and an installed Service are different facts: an unconfigured Service never marks credentials rejected (ARCHITECTURE "Service discovery and dispatch").
8. `movie` is global; all other rows are user-private and deleted with the Account (cascade).

## Open questions for the owner

1. Do you accept **Service** (not Provider/Integration) as the single domain noun, with `*Service` banned as a class suffix? Alternative: keep Provider and ban only `ServiceProvider`.
2. **Account** for the user's link (drop "Connection" in wire, DB, and Kotlin), with the "link / relink" verbs for the flow; or keep "connect" at the UI only?
3. **Movie** instead of **Media** now (drop `type`), or keep a general noun for future series? (One value today: `MediaType {movie}` L4399.)
4. Is `COPY` as playback intent meant as "copy stream URL"? Rename to `COPY_URL`, or rename the noun Copy (e.g. "Version")?
5. Should watch-status adoption follow Simkl (`COMPLETED`) or stay `WATCHED`? Recommendation: `WATCHED` canonical, wire strings mapped in the adapter; nullable instead of `NONE`.
6. Is an accountless Service (TMDB, model APIs) a "Service" too? Recommendation: no; Service = linkable only, TMDB is a Namespace + client config.
7. Keep `identification_observation` as a table (latest Unresolved/Failed outcome) or derive from workflow history?
8. Should `lastSyncedAt` mean "last Scan published" (current semantics) or "last Sync completed"? Rename follows the answer.
