# 03 - Types, state and mapping bloat

Scope: every top-level and nested declaration in `MediaLibrary.kt` (10,988 lines). Line refs are `MediaLibrary.kt:LINE`.
Counts come from scripts in `/tmp/t3` (declaration parser plus brace-balance spans). Estimates of lines saved are judgments and are marked `~`.
The repo was not touched.

## 1. Headline findings

- **368 type declarations**: 195 classes, 101 data classes, 25 enums, 37 abstraction types, 3 value classes, 7 objects. Plus 122 top-level `val`/`const` and 55 top-level `fun` (20 extensions). There are 0 typealiases.
- **The type shapes are not the biggest cost.** Declared top-level data classes cost only ~750 lines, enums ~110 and sealed hierarchies ~160. The weight is in the **mapping layers between near-identical shapes** (~700 lines of constructors, `requireNotNull`, `takeIf { isNotBlank }`, `snapshot()`, `toX()`).
- **`movie metadata` exists in 11 hand-copied shapes.** Authorization attempts exist in 13. The account/grant identity tuple exists in 12. See section 4.
- **Plain-class zoo:** 94 of the 195 classes are Spring beans, 36 are exceptions, 33 are secret-bearing or plain data holders (mostly written without `data` to avoid leaking `toString`), 13 are `@ConfigurationProperties`, 14 are helpers and 5 are Temporal workflow impls.
- **Realistic total from this analysis:** ~1,100-1,300 lines (10-12% of the file) after removing overlap between items. The raw sum of section 10 is ~1,490.

## 2. Counts by kind and by former module

Types only (excluding `val`/`fun`). "Type-decl lines" is the sum of top-level type spans, bodies included.

| module | types | class | data | enum | iface | sealed | obj/value | type-decl lines |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| connectors/simkl | 59 | 19 | 29 | 1 | 5 | 1 | 4 | 980 |
| features/sync | 40 | 19 | 10 | 3 | 8 | 0 | 0 | 1093 |
| features/identification | 38 | 21 | 6 | 5 | 4 | 1 | 1 | 1441 |
| features/connections | 36 | 18 | 8 | 4 | 3 | 1 | 2 | 764 |
| connectors/real-debrid | 34 | 31 | 0 | 0 | 1 | 2 | 0 | 826 |
| app | 30 | 23 | 7 | 0 | 0 | 0 | 0 | 837 |
| features/watchlist | 28 | 12 | 10 | 4 | 1 | 0 | 1 | 995 |
| features/inventory | 19 | 8 | 8 | 0 | 2 | 1 | 0 | 540 |
| platform/infrastructure | 18 | 10 | 4 | 1 | 1 | 1 | 1 | 140 |
| features/library | 18 | 4 | 8 | 4 | 0 | 1 | 1 | 496 |
| features/playback | 17 | 12 | 2 | 1 | 2 | 0 | 0 | 220 |
| features/catalog | 15 | 6 | 5 | 2 | 0 | 2 | 0 | 494 |
| features/identity | 10 | 8 | 2 | 0 | 0 | 0 | 0 | 189 |
| connectors/tmdb | 6 | 4 | 2 | 0 | 0 | 0 | 0 | 154 |
| **total** | **368** | **195** | **101** | **25** | **27** | **10** | **10** | **9169** |

Notes:
- `data` = 75 top-level plus 26 nested. `iface` = 22 interfaces plus 5 `fun interface`. `sealed` = 8 interfaces plus 2 classes. `obj` = 3 top-level plus 4 nested `data object`. `value` = 3.
- **connectors/simkl** has 29 data classes, of which 23 are wire DTOs. **connectors/real-debrid** has 0 data classes but 31 plain classes (secret-bearing, no `toString`).
- **Interfaces (22):**
  - 5 Temporal workflow interfaces, 3 activity interfaces, 6 `@HttpExchange` clients. All are framework-required and kept.
  - 8 capability/port interfaces, the real target (section 6).
- **Top-level constants:** 73 `const`, 25 `UPPER_CASE` vals, 18 loggers, 4 regexes.
- **Companion objects:** a few (`ExternalMovieId`, `WatchStatus`, `WatchlistCursor`).

### Classes by role (195)

| role | count | lines | comment |
| --- | --- | --- | --- |
| Spring beans (`@Service/@Component/@Repository/@Configuration/@RestController`) | 94 | ~6,080 | the real code |
| exceptions | 36 | ~55 | see section 7 |
| plain data holders without behaviour | 33 | ~250 | mostly vendor wire, tokens, attempts |
| `@ConfigurationProperties` holders | 13 (+2 data) | ~290 | section 8 |
| helpers (`ScanProgress`, `TmdbImages`, `EncryptedJson`, interceptors, ...) | 14 | ~890 | |
| Temporal `*Impl` | 5 | ~200 | |

## 3. Data-class classification (101)

| class | n | members |
| --- | --- | --- |
| **Vendor wire models (Simkl)** | 23 | `SimklUserSettingsDto` (+`AccountDto`, `UserDto`), `SimklMovieDetailDto` (+`TrailerDto`, `RecommendationDto`), `SimklIdsDto`, `SimklError`, `SimklActivitiesDto` (+`MoviesActivitiesDto`), `SimklAllMoviesDto` (+`EntryDto`, `MovieDto`), `SimklMovieIdsDto` (+`EntryDto`, `MovieIdHolder`), `SimklWriteIdsDto`, `SimklAddToListRequest`/`HistoryRequest`/`CheckinRequest` (+3 nested). Real-Debrid wire is 6 plain classes: `DeviceCode`, `DeviceCredentials`, `RealDebridTokens`, `RealDebridUser`, `UnrestrictedLink`, `RealDebridTorrent`. TMDB wire is untyped `JsonNode`. |
| **Projections / read models / API responses** | 35 | `Connection`, `DeviceCodeFlow`, `ConnectionAuthorization.Pending/Completed`, `LibraryMovie`, `LibraryCopy`, `MediaDetail`, `MediaExternalIds`, `RecommendedMovie`, `RelatedMovies`, `MediaEnrichment`, `CastMember`, `Provider`, `Sync`, `SyncStartFailure`, `SyncSubmission`, `WatchlistMovie`, `WatchlistPage`, `WatchlistRefresh`, `WatchlistRow`, `WatchlistAccount`, `WatchStatusSyncState`, `PlaybackCopy`, `ScanTarget`, `InventoryPage`, `EntrySnapshot`, `CachedHashIdentification`, `Snapshot`, `Items`, `CursorPage`, `LibraryFilter`, `SimklUserProfile`, `SimklLinked`, `SimklMovieIds`, `MediaResolveResponse` |
| **Domain essentials** | 13 | `AuthorizedAccount`, `LinkedAccount`, `MovieMetadata`, `ExternalMovieId.Tmdb/Simkl/Imdb`, `Identification.Identified/Unresolved`, `AppUser`, `LoginIdentity`, `InventoryItem`, `WatchStatusUpsert`, `SyncResult` |
| **Commands / Temporal payloads / results** | 12 | `ConnectionSyncCommand`, `SyncPass`, `IdentificationCommand`, `IdentificationBatch`, `ScanRequest`, `ScanScope`, `ScanAttempt`, `ScanStart.Published`, `FailureClassification.Retryable/NonRetryable`, `InFlightIdentification`, `TranslatedActivityFailure` |
| **Request DTOs (API input)** | 6 | `CreateConnectionAuthorizationRequest`, `UpdateWatchStatusRequest`, `MediaResolveRequest`, `CreatePlaybackRequest`, `CreateSyncRequest`, `WatchlistDetailsRequest` |
| **Normalized vendor models (mapper targets)** | 5 | `SimklMovieDetail`, `SimklRecommendedMovie`, `SimklActivities`, `SimklMovieListItem`, `TmdbMovie` |
| **Config / policy** | 2 data (+13 plain) | `ScanPolicy`, `IdentificationPolicy`. Both are `@ConfigurationProperties` and Temporal payload at once. |
| **Internal cursor / cache records** | 5 | `LibraryCursor.Recent/Title/Copy`, `WatchlistCursor`, `CachedEnrichment` |

The OpenAPI document exposes 36 schemas. The generic nested names `Pending`, `Completed`, `Items*` and `CursorPage*` leak in as schemas. `CsrfHeaders` and `SyncStartFailure` are also exposed.

## 4. Near-duplicate shape families

### 4a. Movie metadata, 11 shapes, ~125 fields (largest family)

| shape | fields | where |
| --- | --- | --- |
| `SimklMovieDetailDto` (wire) | 17 | :7469 |
| `SimklMovieDetail` | 20 | :8021 |
| `SimklRecommendedMovie` | 6 | :8044 |
| `RecommendedMovie` | 6 | :5283 |
| `TmdbMovie` | 9 | :9842 |
| `MovieMetadata` (canonical) | 14 | :5868 |
| `MovieContribution` (metadata+ids+source+slug+version) | 5 | :5632 |
| `MediaDetail` | 17 | :5260 |
| `LibraryMovie` | 10 | :4405 |
| `WatchlistRow` | 10 | :10657 |
| `WatchlistMovie` | 9 | :10600 |

Overlap measured by field-name intersection:
- `MovieMetadata` shares 13 fields with `SimklMovieDetail`, 12 with `MediaDetail`, 8 with `WatchlistRow`, 7 with `TmdbMovie`/`LibraryMovie`.
- `WatchlistRow` and `WatchlistMovie` share 8 of 9 fields. They differ only in `String` versus `URI`, plus a backdrop-or-poster fallback done in `toWatchlistMovie` (:10947).

**Chains:**
- Simkl detail is `SimklMovieDetailDto` -> `SimklMovieDetail` (:7506-7575, ~55 mapping lines) -> `MovieContribution` (`SimklMovieDetail.contribution()` :8127) -> `MovieMetadata`. In `MovieLookup.find` (:5830) the contribution is re-wrapped field by field to append one identifier. Then there is the jsonb `Snapshot` (:5914) -> `resolveMetadata` fold -> `media` columns -> `LibraryMovie` / `MediaDetail` / `WatchlistRow` -> `WatchlistMovie`. That is 7-8 hops.
- Recommendations: `RecommendationDto` -> `SimklRecommendedMovie` -> `RecommendedMovie` (`convert` in `MovieLookup.movieRelated` :5849), 3 hops for 6 fields.
- TMDB is `JsonNode` -> `TmdbMovie` (`toMovie` :9859) -> `MovieContribution` (`contribution` :2312). The `TmdbMovie` init-validated intermediate adds no information over `MovieContribution`.

**Recommendation:**
- The vendor client returns `MovieContribution` directly, built from the DTO in one place. Delete `TmdbMovie`, `SimklMovieDetail` and `SimklRecommendedMovie`.
- `RecommendedMovie` is built from the DTO.
- `MovieMetadata` is the single metadata value. `LibraryMovie`, `MediaDetail` and `WatchlistMovie` compose it (`id` + `MovieMetadata` + `watchStatus`) or read it with `Records.mapping`.
- Delete `WatchlistRow`.
- URL fields are `String` in the domain and `URI` only if OpenAPI needs `format: uri`. There are 21 `URI.create`/`URI::create` conversions.
- ~220 lines saved.

### 4b. Authorization attempt and device-code flow, 13 shapes

| shape | where |
| --- | --- |
| `AuthorizationAttempt` (8 fields, from record) | :371 |
| `DeviceAuthorizationAttempt.Pending/Completed` | :1847-1869 |
| `ClaimedDeviceAuthorizationAttempt` (7 fields, 6 shared with `AuthorizationAttempt`) | :1870 |
| `ConnectionAuthorization.Pending/Completed` (API) | :1426-1451 |
| `ConnectionAuthorizationStatus` (PENDING/COMPLETED) | :1407 |
| `DeviceCodeFlow` | :1412 |
| `DeviceCode` (RD wire) | :6787 |
| `DeviceAuthorizationState.AwaitingApproval/Approved/Authorized` | :2170 |
| `SimklDeviceCodeResponse` | :7437 |
| `SimklDeviceSessionState` | :7746 |
| `SimklDevicePollResult` | :7445 |

**Chain:** `AccountAuthorizationRecord` -> `AuthorizationAttempt` (`snapshot` :382) -> `DeviceAuthorizationAttempt.Pending/Completed` or `ClaimedDeviceAuthorizationAttempt` (`attempt`/`pendingAttempt`/`claimedAttempt` :1936-1970) -> decrypt `DeviceAuthorizationState` -> `ConnectionAuthorization.Pending/Completed` (`pendingView`/`completedView` :2138-2161, repeated in Simkl at :7855-7890).

`DeviceAuthorizationRepository` (:1882, 125 lines) is a facade whose own types are copies of `AuthorizationAttempt`. Simkl bypasses it and uses the shared repository directly. So there are two styles for the same lifecycle.

**Recommendation:**
- One `AuthorizationAttempt` (id, userId, provider, expiresAt, pollInterval, leaseId, `accountId?`, `target?`, encrypted `state`).
- Provider handlers decrypt their own state.
- One `toView(attempt, flow)` builds `ConnectionAuthorization`.
- Delete the RD facade types and mappers.
- Replace the `@Schema(oneOf, discriminatorMapping)`, `status` enum and per-class `allowableValues` (:1417-1451, ~25 lines) with `@JsonTypeInfo(property="status")` plus `@JsonSubTypes`. Springdoc reads those.
- ~140 lines saved.

### 4c. Account/grant identity tuple, 12 spellings of (user, account, generation)

`AuthorizedAccount(OwnerId, LinkedAccountId, UUID)` (:1324), `LinkedAccount` (:4738), `Connection` (:1386), `ScanRequest` (userId, connectionId, authorizationGeneration + a `connection` getter :7165), `ScanTarget` (:3937), `ConnectionSyncCommand` (:1692), `PlaybackCopy.account` (:6183), `StreamGrant.account` (:6298), `ActiveSimklConnection` (:7380), `SimklLinked(userId)` (:8451), `WatchlistAccount` (:10249), `AuthorizationAttempt.target`.

- `OwnerId` and `LinkedAccountId` are the only typed IDs. There are 272 raw `UUID` mentions elsewhere. The wrappers appear in 6 places each. `resolveConnection(...)` unwraps them with `.value` and has 2 overloads (:354, :367).
- **Recommendation:** drop both value classes unless the owner wants fully typed IDs (`UserId`, `AccountId`, `MediaId`, `EntryId`). A half-adoption protects 3 sites and costs `.value` plumbing.
- Keep one `AccountGrant(userId, accountId, generation)` as the fenced handle and the Temporal payload field. `ScanScope(request, epoch)` -> `ScanScope(grant, epoch)`.
- ~45 lines saved.

### 4d. Tokens and credentials, 7 shapes

| shape | fields |
| --- | --- |
| `RealDebridTokens` | access, refresh, expiresIn, tokenType |
| `RealDebridCredentials` | client + tokens + expiresAt |
| `DeviceCredentials` | RD client id/secret |
| `SimklTokenResponse` | access, refresh, expiresInSeconds, scope |
| `SimklStoredToken` | access, refresh, scope, expiresAt, displayName |
| `SimklCredentials` | access |
| `ActiveSimklConnection` | id, generation, credentials, displayName, canWrite |

A single `OAuthTokens(accessToken, refreshToken, expiresAt, scope?)` could serve as wire result and stored form. The RD `client` pair is the only truly provider-specific part.
- ~50 lines saved.
- Secret-bearing classes avoid `data` to avoid `toString` leaks. See the `Secret` value-class idea in section 9.

### 4e. Simkl id and activity duplicates

- `SimklIdsDto` (simkl, slug, imdb, tmdb: String), `SimklWriteIdsDto` (simkl, imdb, tmdb: Long), `SimklMovieIds` (:9023, same three fields), `MediaExternalIds` (:5252) and `simklMovieIdentifiers` (:8150) are all "ids of one movie".
- `SimklActivitiesDto` (:8599) maps to `SimklActivities` (:8772) after `fetchActivities` validation. Fields are the same strings.
- `SimklMovieIdsDto` + `EntryDto` + `MovieIdHolder` are 3 classes to read `movies[].movie.ids.simkl`.
- ~45 lines saved.

### 4f. Run context and activity payloads

- `ScanRequest` (userId, connectionId, generation, `ScanPolicy` 6 fields) -> `ScanScope(request, epoch)` -> `ScanAttempt(scope, id, number)` -> `IdentificationCommand(scope, entryId, IdentificationPolicy 11 fields)` -> `EntrySnapshot(command, ...)`.
- Each per-entry activity input therefore carries ~25 values, including both policies, into Temporal history. `SyncPass` and `IdentificationBatch` repeat scope+policy.
- Flatten to `ScanScope(grant, epoch)` plus `IdentificationCommand(scope, entryId)`. The pinned policy stays in the workflow input only.
- Risk: ARCHITECTURE section 3 "pin model, policy and prompt versions per run" must still hold per entry. Pin a `policyVersion` id, or keep the policy in the command.
- ~45 lines saved, and smaller history.

## 5. Enums and statuses (25 enums + 1 jOOQ-generated)

### 5a. Value sets

| enum | values | note |
| --- | --- | --- |
| `ServiceProvider` (jOOQ, from PG enum) | real_debrid, simkl | lower-case entries; `.literal` x5 |
| `ProviderCapability` | INVENTORY, PLAYBACK, WATCHLIST | |
| `AccountCardinality` | SINGLE, MULTIPLE | derived per provider (:7330) |
| `ConnectionStatus` | ACTIVE, REAUTHORIZATION_REQUIRED | boolean in disguise |
| `ConnectionAuthorizationStatus` | PENDING, COMPLETED | mirrors sealed subtype |
| `WatchStatus` | NONE, PLAN_TO_WATCH, WATCHED, DROPPED (+ `stored` string) | |
| `WatchStatusUpdate` | PLAN_TO_WATCH, WATCHED, NONE | subset of `WatchStatus` |
| `SimklMovieStatus` | PLAN_TO_WATCH, COMPLETED, DROPPED (+ vendor `code`) | **mirrors upstream** |
| `WatchedFilter` | ALL, UNWATCHED, WATCHED | derived from `WatchStatus` |
| `WatchlistState` | DISCONNECTED, RECONNECT_REQUIRED, PENDING, READY | |
| `WatchlistSort` / `LibrarySort` | RECENT, RELEASED, TITLE / RECENT, TITLE | |
| `MovieChanges` | INITIAL, STATUSES, REMOVALS, BOTH, NONE | two booleans plus initial |
| `SyncState` (+`visibilityValue`) | RUNNING, PAUSED, COMPLETED, FAILED, CANCELED, TERMINATED, TIMED_OUT | **mirrors Temporal `WorkflowExecutionStatus`** (minus CONTINUED_AS_NEW) |
| `SyncStartIssue` | REAUTHORIZATION_REQUIRED, UNCONFIRMED | |
| `IdentificationOutcome` | IDENTIFIED, UNRESOLVED, FAILED, SKIPPED | |
| `ObservationStatus` (DB) | IN_PROGRESS, UNRESOLVED, FAILED | stored in `identification_observation.status` |
| `UnresolvedReason` | UNSUPPORTED_CONTENT, MULTIPLE_MOVIES, AMBIGUOUS, NO_MATCH | |
| `VideoResolution` (+label) | SD, P480, P576, HD, FULL_HD, QHD, UHD, UHD_8K | |
| `MetadataSource` (+code) | TMDB, SIMKL, SIMKL_LIST | DB uses a 4th magic `"legacy"` (:5906) |
| `MovieIdNamespace` (+code) | TMDB, IMDB, SIMKL | overlaps `MetadataSource` |
| `FailureCategory` (+tag) | 8 values | |
| `ActivityOutcome` (+tag) | COMPLETED, CANCELLED, FAILED | |
| `MediaType` | `movie` only | single value, lower-case entry |
| `PlaybackIntent` | PLAY, COPY | |
| `GeminiServiceTier` | STANDARD, FLEX | vendor values |

### 5b. Overlaps and mirrors

- **"Needs reconnect" has 6 spellings.**
  - `ConnectionStatus.REAUTHORIZATION_REQUIRED` (:1383)
  - `LinkedAccount.reauthorizationRequired` (:4738)
  - `ScanTarget.requiresReauthorization` (:3937)
  - `WatchlistAccount.reconnectRequired` (:10249)
  - `WatchlistState.RECONNECT_REQUIRED`
  - `SyncStartIssue.REAUTHORIZATION_REQUIRED`
  - Plus the same word is used in `PlaybackCopy.reauthorizationRequired` and the exception `ConnectionReauthorizationRequiredException`.
  - Recommendation: one boolean `reauthorizationRequired` on the account. Delete `ConnectionStatus` (4 lines plus mapping in `summaryOf` :4783). Make `WatchlistState` and `SyncStartIssue` derive from it, or unify the name.
- **Four lifecycle models for one device flow.**
  - Sealed `ConnectionAuthorization` (pending/completed).
  - Sealed `DeviceAuthorizationAttempt` (pending/completed).
  - `DeviceAuthorizationState` (awaiting/approved/authorized).
  - `SimklDevicePollResult` (approved/pending/slow_down/expired/denied).
  - Only the last is vendor-specific.
- **Identification outcome vocabulary repeated 4 times.**
  - `IdentificationOutcome` (IDENTIFIED, UNRESOLVED, FAILED, SKIPPED).
  - `SyncResult` counters (identified, unresolved, failed, skipped, + removed).
  - `ObservationStatus` (IN_PROGRESS, UNRESOLVED, FAILED).
  - `Identification` sealed (Identified, Unresolved) + `UnresolvedReason`.
  - The ARCHITECTURE rule "do not merge execution outcome and item outcome; store only actual observation states" stays. Do not collapse `SyncState` into `IdentificationOutcome`.
  - Do unify names. `SyncResult` counters could be `EnumMap<IdentificationOutcome, Long>` plus `removed`.
- **Watch-status family, 4 enums.**
  - `WatchStatus`, `WatchStatusUpdate`, `SimklMovieStatus` and `WatchedFilter`.
  - `WatchStatusUpdate` can be `WatchStatus` plus a validation constraint (not DROPPED). That deletes the enum and `.status` mapping.
  - Keep `SimklMovieStatus` as the wire enum. Put the Simkl-to-`WatchStatus` mapping in one adapter function.
  - `WatchStatus.stored`/`fromStored` (:10223) plus 8 `.stored` call sites exist only because DB text is lower-case. Use a jOOQ `forcedType` with `enumConverter` on the `watch_status.status` column and migrate values to upper case (nothing is in production). Delete `stored`, `fromStored` and the 8 call sites.
  - Same for `MetadataSource.code`, `MovieIdNamespace.code` and `ObservationStatus` (already upper case).
- **Vendor-mirroring enums.**
  - `SyncState` plus `visibilityValue` plus the 20-line `state()` switch in `SyncExecutionMapper` (:9455) mirror Temporal's status. The public API must stay independent of the proto enum.
  - Derive instead: `SyncState.valueOf(status.name.removePrefix("WORKFLOW_EXECUTION_STATUS_"))`, with CONTINUED_AS_NEW special-cased to RUNNING. Compute the visibility string from the name. ~20 lines saved.
  - `SimklMovieStatus` mirrors Simkl `plantowatch|completed|dropped`. Keep (wire). The literal `"plantowatch"` is duplicated as `PLAN_TO_WATCH_LIST` (:9033).
- **Same-concept enum pairs.**
  - `MetadataSource` vs `MovieIdNamespace` vs `ServiceProvider`. Partly legitimate (a metadata source is not an id namespace), but both carry a `code` string.
  - `FailureCategory.tag` vs `ActivityOutcome.tag`.
- **`MediaType` has one value.** It appears in `LibraryFilter.type`, `LibraryMovie.type`, `MediaDetail.type`, a controller parameter, `MediaResolveRequest.type: String` and `MEDIA.TYPE`. Proposed cut (section 11): ~20 lines, one DB column, one query parameter.
- **`ServiceProviderSchemaVerifier`** (:7348, 31 lines) checks that the PG enum matches the Kotlin enum. `ServiceProvider` is generated from that same PG enum, so drift cannot happen. Delete.

## 6. Interfaces: one-implementation, forwarding and role plumbing

### 6a. One-implementation interfaces (framework-required ones excluded)

| interface | impls | comment |
| --- | --- | --- |
| `InventorySource` (:4200) | `RoutingInventorySource` | forwards to provider interface |
| `ProviderInventorySource` (:4211) | `RealDebridInventorySource` | |
| `SourceDetailsReader` (:9174) | `RoutingSourceDetailsReader` | forwards |
| `ProviderSourceDetailsReader` (:9179) | `RealDebridSourceDetailsReader` | |
| `PlaybackSource` (:6277) | `RealDebridPlaybackSource` | single provider |
| `ProviderConnectionRevoker` (:585) | `SimklConnectionService` | RD has none |
| `SimklAccountAccess` (:7375) | `SimklConnectionService` | |
| `PlaybackCheckin` (:6223) | `SimklPlaybackCheckin` | fun interface |
| `MovieEnrichment` (:2328) | `MovieLookup` | fun interface |
| `ServiceCatalog` (:7336) | `InstalledServices` | |

Multi-impl and legitimate: `ProviderAuthorizationHandler` (2), `FailureClassifier` (3), `ModelResponseValidator` (2).

### 6b. Forwarding wrappers

- **`RoutingInventorySource` (:4218) and `RoutingSourceDetailsReader` (:9186)** each resolve the account, look up an adapter by provider and delegate. The `indexByProvider` map-building (:6421) is repeated at 10 call sites. Each capability needs 2 interfaces plus 1 router.
- **`MovieCatalog`** delegates to `MovieIdentityRepository` and `MovieMetadataRepository` (private classes, `currentTmdbMovie` forwards verbatim). It also hosts 3 `contribute*` entry points.
- **`SimklAccountClient`** (21 lines) maps one DTO. `SimklLookup` (20 lines) wraps a 2-method `@HttpExchange`.
- **`MaintenanceActivitiesImpl`** (38 lines) adds log-if-positive around two repository calls.
- **`ConnectionAuthorizationService`** (33 lines) and `AccountDisconnectionService` (22 lines) each do a provider lookup and delegate. They are small but each re-implements the same `byProvider[...] ?: throw` pattern.

### 6c. Role plumbing as a whole

`InventorySource`+routing (40) + `SourceDetailsReader` family (41) + `PlaybackSource` (13) + `ServiceCatalog` (22) + `InstalledServices` (38) + `ProviderIndex` (10) + `ProviderConnectionRevoker` (8) + `SimklAccountAccess` + `ActiveSimklConnection` (21) + `PlaybackCheckin`/`SimklPlaybackCheckin` (18) + `ProviderCapability`/`AccountCardinality` (10) + `ServiceProviderSchemaVerifier` (31) is ~250 lines of plumbing for 2 providers.

**Recommendation:**
- One base `interface Integration { val provider }`.
- Role interfaces take `LinkedAccount`/`AccountGrant` directly: `InventoryRole`, `EvidenceRole`, `PlaybackRole`, `WatchStatusRole`, `Revoker`, `AuthorizationHandler`.
- One `ProviderRegistry` (Spring injects `List<Integration>`) answers `find<T>(provider)`. Capabilities are derived from "which role interfaces does this bean implement", so `ProviderCapability`, `InstalledServices` and the startup checks collapse.
- Delete both routers, both `Provider*` duplicates, `ServiceProviderSchemaVerifier` and `ProviderIndex`.
- ~170 lines saved. The "ONE canonical registration/lookup" decision matches this.

## 7. Exceptions (36 classes, :1607-10115)

- `ConnectionExceptions.kt` has 8 one-liners. Plus `Library*NotFound` x2, `Playback*` x3, `Device*` x2, `Simkl*` x5, `RealDebrid*` x2, `Tmdb...`, `Stale/Unstable...`, `IdentificationRejected/WriteRejected`, `IdentificationConfigurationException`, `UnreadablePayloadException`, `InvalidCursorException`/`InvalidSyncCursorException`/`InvalidPlaybackTicketException`.
- **Not-found family:** `ConnectionNotFound`, `AuthorizationNotFound`, `LibraryMovieNotFound`, `InventoryAccountNotFound`, `PlaybackCopyNotFound`, `UnsupportedProvider`, `ProviderNotConfigured`. These carry only different message strings and map to 404/409.
- **Upstream family is inconsistent.**
  - `UpstreamServiceException(retryable)` is the base of `RealDebridException`, `SimklUpstreamException` and `SimklUnauthorizedException`.
  - `SimklRateLimitException` and `SimklOAuthRejectedException` extend `RuntimeException` directly.
  - `TmdbInvalidResponseException` is separate.
  - Retry classification (`FailureClassification`, `FailureCategory`, `TranslatedActivityFailure`) repeats `retryable` and category.
- **Recommendation:**
  - Have exceptions implement Spring 7 `ErrorResponse` (or extend `ErrorResponseException`) with status and ProblemDetail. Then most of the 17 `@ExceptionHandler` methods in `ApiExceptionHandler` (:1015-1139, 128 lines) vanish.
  - ~10 well-named exceptions instead of 36.
  - One `UpstreamException(provider, kind, retryable, retryAfter)` with kind in {UNAUTHORIZED, RATE_LIMITED, UNAVAILABLE, INVALID_RESPONSE}.
  - Merge `FailureClassification` into one data class (type, category, retryable, retryAfter, httpStatus). Delete `TranslatedActivityFailure` (:711).
  - ~80 lines saved for exceptions plus advice, ~40 for the failure taxonomy.
  - Keep the rule that raw provider/SQL/model exceptions never reach Temporal history (`ActivityFailureTranslator`).

## 8. Config properties (13 plain + 2 data = 15 holders)

Prefixes: `app.build`, `connections`, `crypto`, `real-debrid` (x2!), `gemini`, `identification`, `identity`, `http.outbound`, `playback`, `inventory.scan`, `simkl`, `sync`, `tmdb`, `watchlist`.

- **`DeviceAuthorizationProperties` (:1835, 14 lines) is a second class bound to `app.real-debrid`**, next to `RealDebridProperties`, for one `authorizationLease`. `SimklProperties` has its own `authorizationLease`; `ConnectionProperties.refreshLease` is a third lease. `AuthorizationTimeouts` (:1262, 59 lines) cross-validates all three against HTTP timeouts.
- **Pacing duplicated:**
  - `RealDebridProperties.requestInterval/requestWaitTimeout` and `SimklProperties.requestInterval/requestWaitTimeout` are identical.
  - `RealDebridRequestPacing` (:7005) and `SimklRequestPacing` (:7973) are copy-paste `RateLimiterConfig` builders over `RateLimitingInterceptor`.
  - Use a `Pacing(interval, waitTimeout)` value plus one factory function.
- **Shared fields:** `ScanPolicy` and `IdentificationPolicy` repeat `attemptTimeout`, `totalTimeout`, `heartbeatTimeout`, `maxAttempts` plus near-identical `require` blocks (:7187-7199 vs :2940-2951). Extract `RetryBudget`.
- **Validation mixes two styles.** `init { require(...) }` in about 11 classes, plus jakarta `@get:Min/@DurationMin` in ~6.
- ~90 lines saved by merging, plus one fewer prefix collision.
- Kept: `@ConfigurationProperties` itself. Nothing else is simpler.

## 9. Mapping chains, library features and data structures

### 9a. Mapper chains A -> B -> C (all counted in the top-20 below)

1. Simkl movie detail (7-8 hops). See 4a.
2. TMDB movie: `JsonNode` -> `TmdbMovie` -> `MovieContribution` -> `MovieMetadata`.
3. Simkl list: `SimklAllMoviesDto.EntryDto` -> `SimklMovieListItem` (`toMovie` :8734) -> `MovieContribution(SIMKL_LIST)` + `WatchStatusUpsert` (via `SimklMovieStatus` -> `WatchStatus`) -> `watch_status` row.
4. RD inventory: `RealDebridTorrent` (9 fields) -> `TorrentPage` -> `InventoryItem` (7 fields) + `InventoryPage` (:6760-6783). 7 of 9 fields map one-to-one with renames. `TorrentPage` and `InventoryPage` have the same shape.
5. Accounts: `LinkedAccountRecord` -> `LinkedAccount` (`snapshot` :4752) -> `AuthorizedAccount` (:4831) and `Connection` (`summaryOf` :4783) and `ActiveSimklConnection` (`toActive` :7722, with `SimklStoredToken` decrypt).
6. Authorization attempts. See 4b.
7. Sync: Temporal `WorkflowExecutionInfo` -> `Sync` (`SyncExecutionMapper`, 61 lines) with a memo payload `SyncResult`.
8. `PlaybackCopy` -> `StreamGrant` -> `PlaybackTicket`/`PlaybackLink`. These carry different data; keep.

### 9b. Library features that delete code

| feature | applies to | est. saved |
| --- | --- | --- |
| jOOQ `kotlinNotNullRecordAttributes` and `Records.mapping(::Ctor)` / `fetchInto(DataClass)` (Kotlin primary-constructor mapping needs `kotlin-reflect`) | 89 `requireNotNull(` calls (LibraryQueries 19, LinkedAccountRepository 12, ...), 9 `snapshot`/`summaryOf` mappers | ~90 |
| jOOQ `forcedType` with `enumConverter` for text columns | `WatchStatus`, `MetadataSource`, `MovieIdNamespace`, `ObservationStatus`, `VideoResolution`, `ServiceProvider` entries | ~40 |
| `jackson-module-kotlin` (Jackson 2 artifact) registered in Temporal's `JacksonJsonPayloadConverter` | 44 identity `@param:JsonProperty` + 9 `@JsonCreator constructor` on 9 Temporal payloads | ~65 |
| Naming strategy `SNAKE_CASE` on the vendor RestClient mapper | 17 renames in RD and Simkl wire classes | ~17 |
| Boot-built mapper already ignores unknown properties | 18 `@JsonIgnoreProperties(ignoreUnknown=true)` | ~20 (verify the Boot 4 `JsonMapper` default) |
| Spring 7 `ErrorResponse` / `ProblemDetail` | exception zoo and `ApiExceptionHandler` | ~80 |
| Guava `Cache` (already a dependency for `Striped` and `CacheBuilder`) | `MediaEnrichmentService` manual cache (`CachedEnrichment`, `putCache` ~25 lines) | ~20 |
| one generic Jackson-or-record cursor codec | 3 hand cursors | ~70 |
| `@JsonTypeInfo`/`@JsonSubTypes` + springdoc | `ConnectionAuthorization` discriminator (:1417-1451) | ~25 |

- Do not add Arrow or kotlinx immutable collections. 0 usages today. Nothing here is persistent-collection shaped, there are 9 `toList()` defensive copies and no concurrent-sharing problem. No class of bug is removed.
- Guava is only used in 2 imports; keep it for `Striped` and `CacheBuilder` or replace by `ConcurrentHashMap<..., ReentrantLock>` plus a Spring cache, but do not add more.

### 9c. Data structure choices

- **`MovieContribution.identifiers: List<ExternalMovieId>`** is deduped with `.distinct()` in the constructor, then checked twice with `distinctBy { namespace }` (:5535, :5643). The real invariant is "at most one id per namespace". An `EnumMap<MovieIdNamespace, ExternalMovieId>` makes it structural. `lock(refs: Collection)` and `resolve(refs: List)` take mixed collection types.
- **Genres have 3 representations:** `MovieMetadata.genres: List<String>?` (null = omitted), `List<String>` with `emptyList()` default in 4 classes, and `row[MEDIA.GENRES]?.filterNotNull() ?: emptyList()` in 2 queries. Make the DB column `NOT NULL DEFAULT '{}'` and use `List<String>` everywhere. `MovieMetadata` keeps null-versus-empty only if "do not erase" semantics need it (they do for the merge, so keep that one field nullable).
- **`Set<ProviderCapability>` built with `buildSet`** has no stable order. Use `EnumSet`. Tiny.
- **`ownedIds: List<UUID>`** is only used as a set of workflow keys. `Set` is correct.
- **Mutable state:** 28 `var`, 18 `ConcurrentHashMap`/`mutableMapOf`. Notables:
  - `MediaResolveService.userWindows` (:5415) is a never-evicted `ConcurrentHashMap<UUID, MutableList<Instant>>` and a hand-rolled sliding-window limiter. Resilience4j is already present. Memory grows with distinct users.
  - `MediaEnrichmentService.cache` clears the whole map at 2,000 entries.
  - `ScanProgress` (:7237, 6 mutable fields) is a single-threaded accumulator inside one activity. Fine.
- **Identifier typing:** 272 `UUID` mentions and only 2 value classes. See 4c.
- **Secrets:** 20+ plain classes avoid `data`. A `@JvmInline value class Secret(val value: String)` with a redacting `toString` lets those be ordinary data classes and makes the leak structural rather than convention-based. Not a line saver. It removes the "someone adds `data`" bug class. Jackson 2 and 3 need a delegating creator for value classes, so verify before adopting.

### 9d. Monoidal and combinable structures

- **Already present, keep:**
  - `SyncResult` (:9630) is an additive commutative monoid. Identity is `SyncResult()`. `plus` is used in `ConnectionSyncWorkflowImpl` (:1754), and `record(outcome)` is "plus a unit". ARCHITECTURE asks for identity and associativity tests. It is not idempotent, so replays must not re-add.
  - `MovieMetadata.withFallback` (:5885) is a left-biased semigroup with identity `MovieMetadata()`. `resolveMetadata` is a precedence fold. The precedence is hard-coded as 3 chained lines and a magic `"legacy"` key. Replace with `listOf(TMDB, SIMKL, SIMKL_LIST).mapNotNull(sources::get).reduce(...)` over an explicit precedence list.
- **Candidates to introduce:**
  - **Watch-change flags.** `MovieChanges` (5 values) is a lattice of {statuses, removals, initial}. A two-boolean `Changes` plus `|` removes the enum and the 3 `when` blocks in `SimklWatchRefresh` (:8923-8941). ~15 lines.
  - **Usage totals.** `IdentificationUsageAccumulator` (56 lines) as `Usage` with `plus` is cleaner but does not shrink much. ~10 lines.
  - **Scan outcome.** `ScanStart.Published(removed)` can be a `Long`. `ScanAttempt: ScanStart` is a sum type used once.
- No generic functional framework is justified. Deleted code comes from removing hops, not from adding abstractions.

## 10. Ranked top-20 bloat list

Estimates are net lines removed from `MediaLibrary.kt` (tests excluded, not overlap-adjusted unless noted). Risk is relative.

| # | item | evidence | what to do | est. lines | risk |
| --- | --- | --- | --- | --- | --- |
| 1 | Movie metadata in 11 shapes plus 7-8 hop mapper chain | 4a; ~125 fields; 13/14 shared with `MovieMetadata` | vendor clients produce `MovieContribution` directly; compose `MovieMetadata`; delete `TmdbMovie`, `SimklMovieDetail`, `SimklRecommendedMovie`, `WatchlistRow`, re-wraps | ~220 | medium |
| 2 | Provider role plumbing (2-layer ports, routers, `ServiceCatalog`, `InstalledServices`, `ProviderIndex`, revoker, access, checkin, verifier) | 6a-6c; 10 one-impl interfaces, ~250 lines | one `Integration` base, role interfaces on `LinkedAccount`, one registry | ~170 | low |
| 3 | Authorization attempt family (13 shapes), RD facade repo, duplicated view builders | 4b; :1847-1970, :2138-2161, :7855-7890 | one attempt type, provider decrypts own state, one `toView` | ~140 | low-medium |
| 4 | TMDB hand-parsed `JsonNode` plus `TmdbResponseProjector` | :9713-9840 (client+images ~130), :9910-10107 (198) | typed wire DTOs (`@JsonInclude(NON_EMPTY)`), projection by annotations; keeps token budget only if golden tests pass | ~100 | medium-high |
| 5 | Jackson annotation noise | 44 identity `@param:JsonProperty`, 9 `@JsonCreator`, 17 renames, 18 `ignoreUnknown` | Kotlin module for Temporal, `SNAKE_CASE` on vendor clients, Boot mapper defaults | ~105 | low |
| 6 | Config property duplication | 8; 2 classes on `app.real-debrid`, 3 leases, 2 pacing beans, shared policy fields | merge, `Pacing`, `RetryBudget` | ~90 | low |
| 7 | jOOQ nullability and record mapping | 89 `requireNotNull`, 9 mapper fns | `kotlinNotNullRecordAttributes`, `Records.mapping`/`fetchInto` | ~90 | low-medium |
| 8 | Exception zoo and per-exception advice | 36 classes, 17+3 `@ExceptionHandler` | `ErrorResponse`-based exceptions, ~10 classes | ~80 | low |
| 9 | Three hand cursors | `LibraryCursor`+`CursorCodec` :4323, `WatchlistCursor` :10881, sync cursor :9545 | one generic encode/decode, one `InvalidCursorException` | ~70 | low |
| 10 | Token/credential shapes | 4d; 7 shapes | one `OAuthTokens` plus RD client pair | ~50 | medium (encrypted payload formats) |
| 11 | Fence-handle tuple, 12 spellings | 4c; `OwnerId`/`LinkedAccountId`, 2 `resolveConnection` | one `AccountGrant`, drop value classes | ~45 | low |
| 12 | Run context payload chain | 4f; `ScanRequest`>`ScanScope`>`ScanAttempt`>`IdentificationCommand` | flatten scope; pin policy by version | ~45 | medium (Temporal replay) |
| 13 | Simkl id/activity/membership duplicates | 4e | merge ids DTOs, use `SimklActivitiesDto`, collapse `SimklMovieIdsDto` | ~45 | low |
| 14 | Enum stored-code mirrors | 5b; `stored`/`fromStored`, 3 `code` fields, `ServiceProvider` lower-case | jOOQ `enumConverter`, upper-case migration | ~40 | low |
| 15 | Failure taxonomy duplication | 7; `FailureClassification` sealed, `TranslatedActivityFailure`, `ActivityOutcome`, 5 upstream exceptions | one classification type, one upstream exception | ~40 | low |
| 16 | Hand-rolled caches/limiters | `MediaEnrichmentService` cache, `MediaResolveService.userWindows` | Guava `Cache` / Resilience4j limiter | ~35 | low |
| 17 | `ConnectionAuthorization` schema boilerplate plus status enum | :1407-1451 | `@JsonTypeInfo`+`@JsonSubTypes` | ~25 | low |
| 18 | `SyncState` mirror of Temporal status plus mapper | :9478, :9455 | derive from proto name | ~20 | low |
| 19 | `MediaType` single-value enum plus "reauthorization" 6 spellings, `ConnectionStatus` | 5b | drop the enum and the `type` plumbing (owner call); one boolean | ~35 | low |
| 20 | Single-field wrapper DTOs | `Items`, `SimklLinked`, `MediaResolveResponse`, `SimklMovieIdsDto`... | return plain lists; delete 2 `Items*` OpenAPI schemas | ~15 | low (web client change) |

Sum ~1,490 raw, ~1,100-1,300 after overlap (items 1/10/13, 3/11 and 5/12 overlap).

## Candidate cuts

| item | est. lines removed | risk |
| --- | --- | --- |
| Merge/delete near-duplicate movie shapes (`TmdbMovie`, `SimklMovieDetail`, `SimklRecommendedMovie`, `WatchlistRow`, converters) | ~220 | medium |
| Collapse provider role plumbing into one registry plus role interfaces; delete both routers, `ServiceProviderSchemaVerifier`, `ProviderIndex` | ~170 | low |
| One authorization attempt model; delete RD facade types and duplicate view builders | ~140 | low-medium |
| Typed TMDB wire models replacing hand JSON parsing and projector (conditional on golden tests) | ~100 | medium-high |
| Remove Jackson boilerplate (Kotlin module for Temporal, naming strategy, mapper defaults) | ~105 | low |
| Merge config classes; `Pacing`, `RetryBudget` | ~90 | low |
| jOOQ not-null record attributes and mapping | ~90 | low-medium |
| `ErrorResponse`-based exceptions; shrink `ApiExceptionHandler` | ~80 | low |
| Single generic cursor codec | ~70 | low |
| One `OAuthTokens` | ~50 | medium |
| Drop `OwnerId`/`LinkedAccountId`; one `AccountGrant` | ~45 | low |
| Flatten `ScanRequest`/`ScanScope`; pin policy by version | ~45 | medium |
| jOOQ `enumConverter`; delete `stored`/`code`/`fromStored` | ~40 | low |
| **Product cuts for the owner (not silent):** delete `MediaType` and `type` plumbing (single value; ~20 lines, one DB column, one API parameter); drop `Items<T>` wrapper (~15, 2 OpenAPI schemas); drop `MediaEnrichmentService` related/cast hand cache if enrichment stays | ~50 | low |

## Invariants to preserve

- **Secret-bearing types never expose credentials via `toString`.** This applies to `LinkedAccount` (:4748), RD tokens/credentials/device code, `SimklStoredToken`, `SimklCredentials`, `PlaybackLink` (bearer in path, :6159) and `SimklDeviceSessionState`. Any merge into data classes must override `toString` or use a `Secret` value type.
- **Stable persisted field names.** `DeviceAuthorizationState` uses `@JsonTypeInfo` stage names (`awaiting_approval`/`approved`/`authorized`, :2162) and the RD credential JSON names. Changing the Kotlin shape is fine, but the encrypted-state format changes only with a deliberate break (acceptable pre-production).
- **Temporal payload compatibility.** The 9 payload classes are replay-sensitive. Renaming or flattening is free pre-production, but adding the Kotlin module must keep serialized forms deterministic. `SyncResult` is also read from the workflow memo (`SYNC_MEMO_RESULT`, :9470, :9436).
- **`SyncResult` is additive with an empty identity.** Keep `plus` associative and commutative, add no idempotence, and never merge execution state (`SyncState`) with item outcomes. ARCHITECTURE "Kotlin, state and transformations".
- **`ScanProgress` invariants.** Consistent totals, no duplicate source ids and short-page logic (:7234-7277) decide `UnstableInventoryException`, i.e. atomic inventory publication. Do not "simplify" it into the repository.
- **`ScanScope.epoch > 0` and `ScanAttempt.number > 0`.** These are write-fence guards (also in `ScanPolicy` timeouts: `heartbeat < attempt <= total`). Keep the `init { require }` guards (or equivalents) after any flattening. Also keep `IdentificationPolicy` bounds.
- **Owner-scoped identification.** `AuthorizedAccount.owner` plus `authorizationGeneration` fence reads and writes (`resolveConnection` :354-368: not-found before generation mismatch). Any `AccountGrant` merge must keep that order, and `ScanTarget.generation`.
- **Grant generations, leases and refresh claims** are carried by `LinkedAccount.refreshLeaseId` and `AuthorizationAttempt.leaseId`. Do not drop either field when merging attempt types; `target` (reconnect) must stay generation-fenced.
- **Remote calls outside transactions.** Neither `AccountDisconnectionService.disconnect` (:595) nor the watch-refresh code may be folded into repository methods that open a transaction.
- **`MovieContribution`/`ExternalMovieId` invariants.** Unique namespace per contribution (:5643), positive ids, `imdbOrNull` never treating malformed ids as merge evidence (:2361), simklSlug only for non-TMDB (:5645). `withFallback` order: TMDB > SIMKL detail > SIMKL list > legacy.
- **Watch-status writes are fenced** by account generation and previous revision (`WatchStatusSyncState.revision`, `WatchStatusUpsert`). Do not split `WatchlistAccount`/`WatchStatusSyncState` without keeping both.
- **Failure translation** to sanitized `ApplicationFailure` at the activity boundary, and no raw provider/SQL/model details in Temporal history or metric labels.

## Open questions for the owner

1. **Typed IDs: all or none?** Either fully adopt (`UserId`, `AccountId`, `MediaId`, `EntryId`, via jOOQ forced types, Jackson delegating creators and Temporal), or drop the two value classes. Today's half-adoption protects 3 call sites.
2. **TMDB: typed DTO or JsonNode?** Is the identification tool response (`TmdbResponseProjector`) a stable contract with golden tests, or can it be reshaped? That decides whether the ~100-line cut is safe.
3. **Is `MediaType` (movies only) a placeholder for TV?** If TV is planned, keep one general `kind` column and enum; if not, delete the plumbing.
4. **Reconnect state:** one boolean on the account (derive `WatchlistState`, `SyncStartIssue` from it), or keep per-surface vocabulary? Preferred: one boolean named once.
5. **Public `SyncState` independence from Temporal.** Keep the enum and derive it mechanically (my recommendation), or expose Temporal's status names directly in the API?
6. **Capability model.** Derive capabilities from implemented role interfaces (no `ProviderCapability` enum), or keep the enum for the `/providers` endpoint and web UI (it appears in OpenAPI)?
7. **Pin the full `IdentificationPolicy` in every activity command, or only a policy version?** Per-entry history size versus replay self-containment.
8. **Is hand-rolled `userWindows` (resolve rate limit) and `MediaEnrichmentService` caching worth keeping at all,** or should enrichment and resolve move to cheaper paths (cached DB metadata)?
9. **DB enum strategy:** native PG enums, or `TEXT` plus jOOQ `enumConverter` (upper case)? Both remove `stored`/`code`, but PG enums need a migration per added value.
10. **Wire-DTO ignoring unknown fields.** Confirm the Boot 4 `JsonMapper` used by the vendor `RestClient`s tolerates unknown properties, so the 18 per-class annotations can go. I verified only that Boot's documented default is lenient, and checked 3.5 docs, not Boot 4.2.
