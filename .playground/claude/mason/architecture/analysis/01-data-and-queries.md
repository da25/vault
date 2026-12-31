# 01 - Data model and queries

Scope: Flyway V1..V18 (final schema), every jOOQ statement in the persistence slices, and a first-principles minimal schema.
Citations are `MediaLibrary.kt:LINE` (file omitted) unless a migration name is given. Counts are hand counts (+/- 5%).
Facts and judgments are separated: sections 1-3 are facts, section 4 is judgment.

## 0. Headline numbers

| Measure | Today | Proposed |
|---|---|---|
| Application tables (excl. 2 Spring Session tables) | 15 | 8 (7 if scan staging is removed) |
| Application columns | 121 | ~74 |
| Hand-written persistence Kotlin (24 slices, repos/queries/cursors/verifier) | ~2,800 lines (25% of the file) | ~1,000-1,200 |
| Distinct SQL statements in Kotlin | ~104 in 15 classes | ~38 in ~6 files |
| Raw-SQL strings (not typed jOOQ) | 7 | 3 (advisory lock, claim lease, nextval) |
| Pessimistic lock sites (`forUpdate` 10, `forShare` 3, advisory 1) | 14 | ~7 |
| Lease implementations (distinct column shapes) | 4 | 1 helper, 3 uses |
| Counters that mean "generation/epoch/version/revision" | 8 | 3 |
| Hand-written DB-facing projection/data classes | ~24 | ~9 |
| `requireNotNull` mapper noise | 89 (+14 `!!`) | ~0 (constructor mapping, see 4.4) |
| Cursor codecs for SQL pages | 2 (`LibraryCursor` 61 lines, `WatchlistCursor` ~40) | 1 |

## 1. Final schema (V1..V18 applied)

Migration trail that matters: V9 renamed `service_connection`->`linked_account`, `debrid_connection`->`inventory_sync`,
`debrid_entry`->`inventory_entry`, and replaced two provider-specific device-auth tables with `account_authorization`.
V10 dropped `media.tmdb_id/imdb_id/metadata_version`, replaced them with `media_external_id` + `media_metadata_sync`, created
`watch_status*`, and dropped `simkl_movie_cache`, `simkl_watchlist_item`, `simkl_account_sync`. V13 added staging and dropped
`inventory_entry.last_seen_scan_id`. V14 added per-source JSON snapshots plus a `legacy` backfill. V16 added four Simkl
cursors. V17 added `revision`. V18 added `removed_count`.

Ownership root: `app_user`. Everything private hangs off `linked_account.user_id`; there is no `user_id` on any other private
table, so every owner check is a join to `linked_account` (see 3.5).

### 1.1 Identity and accounts

**app_user** (id uuidv7, email NOT NULL, display_name). Writer: `UserRepository.recordSignIn` (10119-10154), 5 statements incl.
a first-sign-in race branch that deletes the loser user. Readers: `find` (10175), sign-in service (`AppOidcUserService`, 1176).
**login_identity** (id, user_id FK cascade, issuer, subject, email; UNIQUE(issuer,subject)). Same writer. `email` duplicates
`app_user.email`; it is only used to detect "profile changed" (10131). Only one issuer exists in practice.

**linked_account** (9 cols): id, user_id FK cascade, provider enum `service_provider` {real_debrid, simkl}, external_account_id,
credentials BYTEA (encrypted), authorization_generation UUID, reauthorization_required bool, refresh_lease_id/until.
UNIQUE(user_id, provider, external_account_id); partial UNIQUE(user_id) WHERE provider='simkl' (V12, the single-account rule
hard-coded in SQL while `accountCardinality` at 7328 says the same in Kotlin); index `linked_account_user_idx` is redundant
with the unique index prefix. CHECK: lease id/until both null or both set.
Lifecycle: created/rotated by `linkAccount` upsert (4852) which mints a NEW generation and clears lease on reauthorization;
`reauthorization_required` set by `markReauthorizationRequired` (4898) fenced on credentials+generation+lease; credentials
rotated only through `claimRefresh`/`saveRefreshed`/`releaseRefresh` (4952-4999) with a 3-way compare-and-set (credentials
ciphertext + generation + lease). Deleted by `deleteOwned` (4920) fenced on generation; cascades to all private data.
Invariant: generation changes only on (re)approval; refresh never changes it.

**account_authorization** (12 cols; ephemeral link attempt): id, user_id, provider, state BYTEA (encrypted device code),
expires_at, poll_interval_seconds, next_poll_at, lease_id/until, account_id (completion receipt), target_id/target_generation
(reconnect target, V11). CHECKs: `(state IS NULL) = (account_id IS NOT NULL)`, lease pair, `account_id IS NULL OR lease_id IS NULL`,
target pair, `receipt_matches_target`. 4 indexes (expiry, user, account, partial target) of which 3 exist only for FK cascades.
Writers: `AccountAuthorizationRepository` (405-582, 11 statements, 4 raw SQL), via the RD facade `DeviceAuthorizationRepository`
(1882, no SQL, 125 lines) and directly by `SimklDeviceAuthService` (7737). Purged by `MaintenanceActivities` (5002).
Lifecycle: create (INSERT..SELECT that re-checks target generation, 430) -> claim lease (raw UPDATE, 471) -> checkpoint ->
poll outside txn -> complete (wipes state, stores receipt) in the same transaction as account link (2101, 7842) -> expires.

### 1.2 Inventory (Real-Debrid)

**inventory_sync** (10 cols, 1:1 with a debrid-capable account): account_id PK/FK, scan_epoch, scan_attempt, scan_id,
scan_lease_until, scan_open, scan_completed, completed_epoch, removed_count, last_synced_at. Four CHECKs encode a state machine
(attempt=0 <=> no scan id/lease; completed => not open; removed_count only if completed). Created by
`linkInventoryAccount` (4933), mutated by `InventoryScanRepository` (3943-4150), read by account summaries (4768), conditions
(3814), identification `entry()` (3319) and purge (3786). `scan_completed` is derivable from `completed_epoch = scan_epoch` and
`!scan_open`; `scan_open`/`scan_attempt`/`scan_id`/`scan_lease_until` implement a write fence for the staging table (4.2).
**inventory_entry** (10 cols): id, account_id FK cascade, source_id, name, hash, size_bytes, status (CHECK = 'downloaded', i.e.
a constant), added_at, completed_at (written at 3900, never read), last_seen_epoch. UNIQUE(account_id, source_id), index
(account_id,last_seen_epoch), index on `lower(hash)`. Written only by `InventoryPublication.merge` (3888, INSERT..SELECT from
staging ON CONFLICT updates only `last_seen_epoch`: metadata is first-observed, identification survives a returning copy) and
deleted by `InventoryCleanup.purgeStaleEntries` (3784, `FOR UPDATE OF .. SKIP LOCKED`, only if scan not open).
Visibility rule (3814-3825): entry is published iff `last_seen_epoch = inventory_sync.completed_epoch`; that is the atomic
publication switch. Entries not seen stay as invisible tombstones until purge.
**inventory_scan_item** (7 cols, same shape as entry; PK(account_id, source_id)): per-account staging, written by
`InventoryPublication.stage/discard/merge` (3846-3934). Duplicate rows or a count mismatch raise `UnstableInventoryException`.
Because each Temporal attempt restarts at page 1 (`ScanProgress` 7237 restarts; `begin` discards on a new attempt, 4027), the
staging table never carries data across attempts.
Sequence `inventory_epoch_seq`: allocated at 3988, gaps tolerated.

### 1.3 Catalog (global, not owner-scoped)

**media** (16 cols after V10): id, type (CHECK = 'movie', constant), title ("Untitled" placeholder, 5746), year, released_date,
runtime_minutes, director, genres text[], overview, original_language and country (written 6021, read nowhere), certification,
backdrop_url, poster_url, logo_url, youtube_trailer_key. It is the materialized resolution of the per-source snapshots below.
**media_external_id** (media_id, source text, external_id, slug; PK(media_id,source), UNIQUE(source,external_id)): sources
tmdb/imdb/simkl, a closed set (`MovieIdNamespace`, 2333). Written by `attach` (5793) and `merge` (5755); read by `MovieCatalog.find`
(5503), `loadExternalIds` (4673, a 30-line string-switch re-parse), `retainOnlySimklIds` (10411), watchlist queries.
**media_metadata_sync** (5 cols: media_id, source, schema_version, synced_at, metadata jsonb): one patch per source in
{tmdb, simkl, simkl_list, legacy}, resolved by fixed precedence (5905). `legacy` exists only because V14 backfilled it
from rows that predate provenance. Written by `MovieMetadataRepository.save` (6054); read at 5927, 5970, 6032 and for staleness
(`needsDetails`, 10768). Index (source, schema_version, media_id) has no reader I could find (not in any query).
Invariants: older schema version cannot overwrite a newer snapshot (5999); a missing field never erases a known one
(`withFallback`, 5884); `contributeBatch` returns null for repeated/conflicting identifiers instead of choosing a winner (5551).

### 1.4 Identification

**entry_identification** (10 cols): entry_id PK/FK cascade, media_id FK, scan_epoch, model, prompt_version, evidence_summary
(written only; 2 refs), video_resolution CHECK in 8 labels, accepted_at, identification_version, reused. One decision per entry;
upgraded only when `identification_version` is lower (3172). Writer `saveAcceptance` (3140). Readers: library/playback
via `identifiedCopies` (3823), hash reuse (3000), `terminalOutcome` (3212). `reused` marks copy-by-hash; reuse only counts
rows with `reused=false` (3010) so reuse is never transitive.
**identification_observation** (10 cols): entry_id PK/FK cascade, scan_epoch, authorization_generation (NOT NULL, never read),
status {IN_PROGRESS, UNRESOLVED, FAILED}, reason (never read), unresolved_reason {5 values, CHECK iff status=UNRESOLVED},
model, prompt_version, observed_at, identification_version. Writer `observe` (3266). The only readers use `status` and
`identification_version` (`unresolvedAt` 2969, `terminalOutcome` 3229). IN_PROGRESS is written at 3066 and overwritten later; no
reader distinguishes it from "has a lease".
**identification_lease** (5 cols): entry_id PK/FK cascade, scan_epoch, attempt, id, deadline. Upsert fence (3047, replaces a
lease only from an older epoch or same-or-older attempt), verified `FOR UPDATE` at 3255, consumed at 3295 (last write of the
transaction so a lapsed lease rolls back the catalog contribution too).

### 1.5 Watch status (Simkl)

**watch_status_sync** (10 cols; account_id PK/FK): remote_cursor, movies_cursor, planned/completed/dropped/removed_cursor (V16),
last_checked_at, last_reconciled_at (NULL means "never initialized", read as `initialized` at 10276), revision UUID (V17,
bumped only when statuses changed; fences older in-flight refreshes). Writers: `touchCheckedAt`, `saveSyncState`,
`publishWrite` (10286-10383). The six cursor strings are one value object (`SimklActivities`) in Kotlin.
**watch_status** (5 cols; PK(account_id, media_id), FK media with no cascade): status CHECK {plan_to_watch, watched, dropped},
added_at (sort key), watched_at (compared in merge conflicts 5741, never shown or sorted). "No row" is the fourth state
(`WatchStatus.NONE`, 10224; its string `"none"` leaks into SQL at 4483). Indexes (account,status,added_at desc,media), (media,status).
Hard-codes Simkl: `lockAccount`, `watchlistAccount`, `missingMovieDetails` all filter `provider = simkl` (10270, 10317, 10694)
inside tables named "provider-agnostic".

### 1.6 Enumerated state stored in the database

| Column | Values | Parallel Kotlin vocabulary |
|---|---|---|
| `service_provider` (PG enum) | real_debrid, simkl | `ServiceProvider` + `ServiceProviderSchemaVerifier` (7348, 31 lines) + `ProviderCapability` + `AccountCardinality` |
| `linked_account.reauthorization_required` | bool | `ConnectionStatus` {ACTIVE, REAUTH}, `WatchlistState` {DISCONNECTED, RECONNECT_REQUIRED, PENDING, READY}, `reconnectRequired` |
| `inventory_sync.scan_open/scan_completed/scan_attempt` | 2 bools + int | `ScanStart`, `ScanAttempt` (7219) |
| `inventory_entry.status` | 'downloaded' only | `InventoryItem.available` (3834) |
| `media.type` | 'movie' only | `MediaType {movie}` (4399) + API param `type` |
| `identification_observation.status` | IN_PROGRESS, UNRESOLVED, FAILED | `ObservationStatus` (3028), `IdentificationOutcome {IDENTIFIED, UNRESOLVED, FAILED, SKIPPED}` (2902), `SyncResult` counters |
| `unresolved_reason` | 5 (incl. UNSPECIFIED legacy) | `UnresolvedReason` (4 values, 2552) |
| `video_resolution` | 8 text labels | `VideoResolution` (2555) + `copyRank` CASE with the same 8 literals (4571) + rank int inside `LibraryCursor.Copy` |
| `watch_status.status` | plan_to_watch, watched, dropped | `WatchStatus` (+NONE), `WatchStatusUpdate` (3), `SimklMovieStatus` (3), `WatchedFilter` (3) |
| metadata/external-id `source` | tmdb, simkl, simkl_list, legacy / tmdb, imdb, simkl | `MetadataSource` (5654), `MovieIdNamespace` (2333) |

Total: 4 PG-level state encodings plus ~14 Kotlin enums for them; 7 of those columns carry a single value or a boolean pair.

## 2. Access patterns (every distinct statement, grouped)

Transaction facts: only 4 methods are `readOnly + REPEATABLE_READ` (`LibraryQueries.list` 4435, `listCopies` 4546, `detail` 4609,
`WatchlistReader.list` 10926); everything else is READ COMMITTED. `@Transactional` appears 22 times, `TransactionTemplate`
2 (link transactions 2101, 7842). Time source: `clock_timestamp()` (`databaseTimestamp` 1819) for fences,
`statement_timestamp()` in raw SQL for schedules. No OFFSET paging anywhere.

### 2.1 Canonical patterns and their counts (total ~104)

| # | Pattern | Statements | Where |
|---|---|---|---|
| A | **Point read by key, owner-scoped** (`WHERE id=? AND user_id=?`, sometimes + generation), returns a small projection or exists | 22 | `LinkedAccountRepository` 4768-4850 (listSummaries, summary, ownedIds, requireOwned, hasAccount, reconnectTarget, findOwned, findSingleAccount), auth `find`/`providerFor` (407, 461), `UserRepository` sign-in lookup + `find`, `PlaybackQueries.findOwnedCopy` (6193), `scanTargets` (3950), `loadExternalIds`/`findExternalIds`/`loadWatchStatus`/`detail` (4610-4732), `MovieCatalog.find` (5503), `watchlistAccount`, `getSyncState`, `terminalOutcome` x2, `hasAcceptedIdentification` |
| B | **Visible-copy / movie-card reads** (joins of the visibility predicate, keyset-paged) | 10 | library movies (4439-4544: 1 grouped page + 1 title-anchor lookup + 1 account validation `fetchCount` at 10212), copies page (4547), detail copies (4635), playback copy (6193), identification candidate page (2975), hash reuse (3000), watchlist page (10781, one builder, 3 sorts), `missingMovieDetails` (10678) |
| C | **Fenced write: lease / generation / revision compare-and-set, or lock-then-check** | 32 | auth attempt claim/checkpoint/updateNextPoll/release/complete/terminate (6); account refresh claim/save/release, reauth flag, delete, reconnect lock, link upsert, inventory link (8); scan `owned` 2 locks, initialize, begin (3 stmts), publish update, close 2 (9); identification lease upsert, lease verify, lease consume, lease delete, 3 `entry()` locks, observe (8); watch lockAccount, revision bump, touch, saveSyncState (4); `allocateEpoch` nextval (1) |
| D | **Idempotent upsert / insert-select of observed facts** (`ON CONFLICT`) | 12 | stage items (3860), merge inventory (3890), `saveAcceptance` (3150), `observe`, ext-id `attach` (5801), metadata `save` (6057), `upsertWatchStatuses` (10389), sign-in identity + user insert, auth `create`, `linkAccount` |
| E | **Delete / purge / retain-only** | 9 | `deleteExpired`, `cancel`, `terminatePoll`, `discard` staging, stale entries (select SKIP LOCKED + delete = 2), `retainOnlySimklIds` (2 variants 10411-10430), observation delete (3175), movie `merge` deletes |
| F | **Catalog identity reconciliation under locks** | 16 | advisory lock + media `FOR UPDATE` (5672-5685), `matches`, `resolve`, `checkWatchHistory FOR UPDATE` (5738), `create`, `merge` (5 updates/deletes 5757-5790), `unchangedListMovies`, `currentTmdbMovie FOR SHARE` (5984), `load` snapshots, `apply` media update, 2 more reads in `contributeBatch` |
| G | **Infra** (`databaseNow`, enum verifier, epoch seq counted in C) | 3 | 1819, 7352 |

Locking order that must survive any rewrite: linked_account (share/exclusive) -> inventory_sync -> inventory_entry (identification and
scan agree, 3310, 4126); identifier advisory locks sorted by key `COLLATE "C"` -> media rows ordered by id (5667-5690);
watch publish locks the account then compares the observed sync state (10283).

### 2.2 Projection types returned (hand-written, DB-facing)

Account views (7 for one row type): `LinkedAccount` (4738, carries credentials), `Connection` (1384), `AuthorizedAccount`
(1324 owner+id+generation), `ScanTarget` (3937), `WatchlistAccount` (10249), `ActiveSimklConnection` (7380), `ScanRequest.connection`.
Attempt views (4 for one row): `AuthorizationAttempt` (371), `DeviceAuthorizationAttempt.Pending/Completed` (1847),
`ClaimedDeviceAuthorizationAttempt` (1870). Movie views (5): `LibraryMovie` (4405), `MediaDetail` (5251, a strict superset),
`WatchlistRow` (10657) then re-mapped to `WatchlistMovie` (10600) by `toWatchlistMovie` (10947), `Snapshot`/`MovieMetadata` (5865).
Copy views (3): `LibraryCopy` (4420), `PlaybackCopy` (6183), `InventoryItem` (3828, remote shape). Others: `AppUser`,
`CachedHashIdentification` (2956), `EntrySnapshot`, `WatchStatusSyncState`/`WatchStatusUpsert`, `MediaExternalIds`.
Mapping is hand-written with `requireNotNull` (89) because generated record attributes are nullable (codegen config
`app/build.gradle.kts:78-95` enables no POJOs and no `kotlinNotNullRecordAttributes`).

### 2.3 Pagination styles

| Style | Used by | Notes |
|---|---|---|
| Keyset `limit+1`, grouped `HAVING (max(added_at), id)` cursor | library RECENT (4467-4522) | `LibraryCursor.Recent` (id, addedAt) |
| Keyset via jOOQ `seek` + anchor lookup of the title key | library TITLE (4503-4520) | extra SELECT to resolve `lower(title)` for the cursor id (4509) |
| Keyset `seek` with 4-key mixed directions | copies (4556) | `LibraryCursor.Copy(reconnect, rank, bytes, id)` |
| Hand-built bucket+key keyset, scope-bound (UUID of account+sort+search), pinned `asOf` date | watchlist x3 sorts (10781-10878) | custom cursor codec, ~110 lines incl. bucket CASE |
| Id keyset `id > after` | identification candidates (2981) | plain UUID, batch loop in workflow |
| Remote page numbers | provider scan (4169) | `ScanProgress` consistency checks |
| Temporal visibility token | sync history (9557) | `SyncQueries` has no SQL |

One shared helper exists (`keysetPage` 4238, takes `LibraryCursor`, so watchlist cannot use it) and `CursorPage` (6105).

## 3. Duplication and overlap

3.1 **Eight generation-like counters** for different races: `authorization_generation` (UUID, account), `scan_epoch`,
`completed_epoch`, `last_seen_epoch` (bigint, inventory), `identification_version` (int, twice: decision and observation) with
`scan_epoch` copies on decision/observation/lease, `schema_version` (metadata), `watch_status_sync.revision` (UUID, minted with
`UUID.randomUUID()` at 10307, a v4, while defaults elsewhere use `uuidv7()`). `scan_epoch` and `revision` are the same idea
(monotone publication id) with different types and allocators.

3.2 **Four lease encodings**: link attempt (`lease_id/lease_until` + `next_poll_at`), account refresh (`refresh_lease_*`),
scan (`scan_id/scan_attempt/scan_lease_until/scan_open`), identification (a whole table with epoch+attempt+deadline). Each has its own
claim, verify and release code (~45 + 30 + 80 + 60 lines).

3.3 **Three tables where one row per entry would do**: `inventory_entry`, `entry_identification`, `identification_observation`,
`identification_lease` all have `entry_id` as PK/FK with cascade. They are 1:1 and share one lifetime. The outcome of one
decision is stored in 3 places (accepted row, observation status, `IdentificationOutcome` returned).

3.4 **Staging table duplicates entry** (5 of 7 columns identical, 3.3 in 1.2), plus 6 inventory_sync columns to fence it.

3.5 **Owner predicate re-derived everywhere**: `LINKED_ACCOUNT.ID.eq(x).and(USER_ID.eq(u))` or with generation appears at
4813, 4834, 4846, 4888-4892, 4909-4911, 4923-4925, 4085-4088, 4113-4117, 3312-3316, 10315-10320, 6196 and joins for the
watch status in 3 places (4476, 4724, 10683). Three helper functions (`publishedEntries` 3814, `identifiedCopies` 3823,
`visibleCopies` 10205) build the visibility join; the first two also decide "which entries are published" (epoch equality).

3.6 **Media row duplicates its snapshots** (14 fields stored in both `media` and `media_metadata_sync.metadata`); `legacy` and
`simkl_list` sources are artifacts: `schema_version` already orders a list patch (0) below a detail patch (1)
(`apply` 5999), the extra source key only lets `unchangedListMovies` skip repeated list rows.

3.7 **Provider-specific facts in generic tables**: `watch_status*` filters `provider='simkl'` in code; `media_external_id.slug` is
Simkl-only; `inventory_sync` exists only for RD but is joined for every account summary (`lastSyncedAt` is therefore NULL for Simkl,
although Simkl also syncs; docs 14 say these are different facts, the schema makes them accidentally different).

3.8 **Dead or constant columns** (written, never read, or one value): `inventory_entry.status`, `inventory_entry.completed_at`,
`media.type`, `media.original_language`, `media.country`, `identification_observation.{reason, model, prompt_version,
authorization_generation, observed_at}`, `entry_identification.evidence_summary`, `watch_status.watched_at` (read only in
merge comparison), index `media_metadata_sync_source_version_idx`, `linked_account_user_idx`, 3 of 4 `account_authorization`
indexes, `login_identity.email`. About 14 columns and 5 indexes.

3.9 **Projections**: see 2.2; the distinct information content is 9 shapes (4.5).

3.10 **Resolution encoded three times** (text labels, `VideoResolution`, CASE rank) and **watch status "none"** as a string.

## 4. Minimal conceptual schema (judgment)

### 4.1 What the product needs

Behaviors, from the owner's example and docs: link/reconnect/unlink services (secret, generation-fenced); import an inventory
atomically per account; identify each item to a movie (owner-private, versioned, retryable under a lease); keep a shared movie
catalog with merged external ids and per-source metadata; show a library (owner-visible, grouped by movie, filter by account,
watched filter, two sorts) with copy picker; show a watchlist (Simkl "plan to watch") with lazy detail enrichment; write watch status
back to Simkl (fenced) and mirror it; issue playback tickets (no DB state, derived from a visible copy).
Everything private is an account fact; everything shared is a movie fact. Entities and ownership:

| Entity | Scope | Key / uniqueness | Versioning field |
|---|---|---|---|
| user | global root | (issuer, subject) | none |
| account (grant) | user | (user, service, remote_id) + single-account rule | `generation` (uuid, changes only on approval) |
| account_sync (checkpoint of whatever the service provides) | account | account_id | `revision` (bigint, one sequence, changes only when published data changed) |
| link_attempt | user (ephemeral) | id; completion receipt = `account_id` | lease |
| inventory_entry (a remote item, plus its decision) | account | (account, source_id) | `seen_revision` (visible iff = account_sync.revision), `ident_version` |
| movie | global | one UNIQUE per external namespace | none |
| movie_source (per-source metadata patch) | movie | (movie, source) | `schema_version` |
| watch_status | account x movie | (account, movie) | account_sync.revision |

### 4.2 Proposed tables (8; ~74 columns)

1. `app_user(id, email, display_name, issuer, subject)` with UNIQUE(issuer, subject): absorbs `login_identity` (-1 table, -5 cols).
2. `account(id, user_id, service, remote_id, credentials, generation, needs_reauth, refresh_lease_id, refresh_lease_until)`:
   same as `linked_account`; drop the redundant index.
3. `account_sync(account_id, revision bigint, synced_at, cursor jsonb, last_removed int)`: replaces `inventory_sync` (10) and
   `watch_status_sync` (10). `cursor` holds the Simkl activities object (6 columns -> 1). `revision` comes from one sequence
   (today's `inventory_epoch_seq`); inventory publication sets it to the scan's epoch only if greater (monotone, rejects older),
   watch publication sets `nextval`. `last_removed` preserves "never count a retry twice" for a replayed publish (today `removed_count`).
4. `link_attempt(id, user_id, service, state, expires_at, interval_s, next_poll_at, lease_id, lease_until, account_id)`: 10 cols;
   target (`target_id`, `target_generation`) moves inside the encrypted `state` (it is already an `AuthorizedAccount` value that
   is re-verified under lock at 4893); drops 2 columns, 1 index, 2 CHECKs. Keep `INSERT..SELECT` target check (430).
5. `movie(id, tmdb_id, imdb_id, simkl_id, simkl_slug, title, year, released_date, runtime_minutes, director, genres, overview,
   certification, backdrop_url, poster_url, logo_url, youtube_trailer_key)`: 17 cols, each id UNIQUE nullable. Replaces `media` (16)
   + `media_external_id` (4) = 20 cols in 2 tables. The namespace set is closed in code (`ExternalMovieId` has 3 subclasses), so
   "at most one id per source per movie" and "an id maps to one movie" become two column-level constraints instead of a
   composite key plus a re-fetch/re-verify loop (`resolve` 5705, `attach` 5793, `loadExternalIds` 4673 delete or shrink).
   Drop `type`, `original_language`, `country`.
6. `movie_source(movie_id, source, schema_version, synced_at, data jsonb)` with source in {tmdb, simkl}: 5 cols, unchanged shape;
   drop `legacy`, fold `simkl_list` into `simkl` with version 0.
7. `inventory_entry(id, account_id, source_id, name, hash, size_bytes, added_at, seen_revision)` + the decision block
   `movie_id, resolution smallint, ident_version, ident_outcome, ident_revision, decided_at, reused, ident_info jsonb` + lease
   `lease_id, lease_until` = 18 cols replacing four tables (35 cols). `ident_outcome` in {IDENTIFIED, UNRESOLVED, FAILED} or NULL;
   CHECK `(ident_outcome = 'IDENTIFIED') = (movie_id IS NOT NULL)`. `ident_info` holds model, prompt, evidence and unresolved
   reason (write-only audit). Drop `status`, `completed_at`, `IN_PROGRESS`. `hash` stored lower-cased at ingest so the index is a plain one.
8. `watch_status(account_id, movie_id, status, added_at, watched_at)`: unchanged (drop `watched_at` if the owner confirms 4.7-Q4).
Optional table 9 (only if staging is kept): `inventory_scan_item` + `scan_lease_id, scan_lease_until` on `account_sync`.

PG enums for `service`, `watch_status`, `ident_outcome`; `resolution` as smallint rank 0..8 with a Kotlin enum mapped by a jOOQ
forced type (removes the CASE at 4571 and the label CHECK); views `visible_copy` and `user_library` (4.4). The generated jOOQ enum
for `service` becomes the Kotlin enum (extension functions carry `accountUrl`, cardinality, roles), which deletes the
`ServiceProviderSchemaVerifier` and `ProviderCapability`/cardinality duplicates of the DB fact.

### 4.3 Mapping from today

| Today (15) | Proposed (8) | Disposition |
|---|---|---|
| app_user, login_identity | app_user | merge |
| linked_account | account | rename, drop index |
| inventory_sync, watch_status_sync | account_sync | merge, cursor jsonb, one revision |
| account_authorization | link_attempt | 12 -> 10 cols |
| inventory_entry, entry_identification, identification_observation, identification_lease | inventory_entry | merge 4 -> 1 |
| inventory_scan_item | (removed) or optional | in-memory staging, see 4.6 |
| media, media_external_id | movie | merge |
| media_metadata_sync | movie_source | drop `legacy`/`simkl_list` |
| watch_status | watch_status | keep |

### 4.4 Single data-access approach (what replaces one-repository-per-noun)

Judgment: the problem is not the number of nouns, it is that the same five ideas (owner scope, visibility, fence, upsert,
keyset) are re-derived per noun. Use jOOQ as the only tool, with five reusable pieces:

1. **Two SQL views as the visibility predicate**, created by Flyway and codegen'd: `visible_copy(user_id, entry_id, account_id,
   movie_id, source_id, name, size_bytes, resolution, added_at, needs_reauth, generation)` (entry JOIN account WHERE
   `seen_revision = account_sync.revision AND movie_id IS NOT NULL`) and `user_library(user_id, movie_id, last_added_at, copies)`
   (GROUP BY). Library, copies, detail, playback, hash reuse, candidates all read these; `publishedEntries`,
   `identifiedCopies`, `visibleCopies` (3 functions, 50 lines) and the account-filter validation join disappear. Playback's
   "re-check before and after the provider call" (6237-6242) is the same view query twice. A `user_watch` view (account JOIN
   watch_status) removes the 3 duplicated watch joins.
2. **Projections via constructor mapping, no hand mappers**: `kotlinNotNullRecordAttributes=true` and `fetch(Records.mapping(::Ctor))` or
   `fetchInto(Projection::class.java)` (jOOQ 3.21 docs: `Records.mapping`, `Row.mapping`, `multiset` + `convertFrom` for nested
   lists). One `MovieCard` serves library and watchlist (watch status and `needsDetails` as optional fields); `MovieDetail` extends it;
   one `Copy`, one `Account` (secret-free) and one `AccountSecrets`; 9 classes total (4.5). Deletes ~89 `requireNotNull`.
3. **One keyset helper**: `fun <R : Record> SelectSeekStepN<R>.page(cursor: Cursor?, limit: Int): CursorPage<R>` over jOOQ `seek`
   (the code already seeks with mixed directions at 4557, so mixed order works), cursor = JSON of the sort-key values, Base64,
   optionally scope-bound; makes sort keys NOT NULL (`COALESCE` in the view; `added_at` defaulted at insert) so no bucket logic is
   needed except the optional RELEASED three-bucket sort (Q3). Replaces `LibraryCursor` + `CursorCodec` (61), `WatchlistCursor`
   (40), `keysetPage` (17), the title-anchor lookup (4509) and ~60 lines of inline seek/limit code.
4. **Three fence helpers, not 4 lease implementations**: `claimLease(table, key, token, ttl)`, `releaseLease(...)`, `requireLease(...)`
   (SQL with `clock_timestamp()` uniformly), plus `AccountFence(owner, id, generation)` that renders both the predicate and the
   `FOR UPDATE` lock (used by link, reauth, delete, publish, close, identification, watch write: 8 current copies of the predicate).
   Lock order is encoded once in the fence (account first).
5. **A generic `upsert` helper** for "insert rows, on conflict set non-key columns to excluded where distinct" (currently 5 handwritten
   variants incl. `setNonKeyToExcluded` at 10380, `excluded()` chains at 3164 and 6065).

Transactions (what must be atomic, unchanged semantics): (T1) link/reconnect: receipt + account upsert + `account_sync` row
under the target lock; (T2) inventory publish: lock account (owner+generation+not-reauth), require `epoch > revision`, merge entries,
set revision/synced_at/last_removed; (T3) identification decision: shared account+sync lock, entry `FOR UPDATE`, lease
verify/consume LAST, catalog contribution in the same txn; (T4) catalog contribution/merge under advisory+row locks, re-pointing
`inventory_entry.movie_id` and `watch_status`; (T5) watch publish: account lock + CAS on `revision` + catalog batch + statuses +
cursor + membership delete; (T6) fenced watch write after the provider call. Four `readOnly + REPEATABLE_READ` reads collapse to one
`@Snapshot` meta-annotation (library page, copies, detail, watchlist). Remote calls stay outside all of these.

Resulting statement inventory (~38): reads - library page, copies page, movie detail, watchlist page, missing-details, candidate
page, hash reuse, playback copy, account list, account-by-key (via one generic `getOwned`), user by key, link attempt find (9);
fenced writes - link/rotate, refresh CAS (claim, save, release), reauth flag, delete, publish inventory, discard/stage if kept,
decision accept/unresolved/fail (one `UPDATE ... WHERE lease`), watch publish upsert + delete-missing + sync CAS, link-attempt claim/
checkpoint/complete (~16); catalog - lock, lookup-by-ids (one `WHERE tmdb_id=? OR imdb_id=? OR simkl_id=?`), merge (3), apply snapshot (2),
current TMDB (1) (~9); maintenance - purge attempts, purge stale entries (2); infra - nextval (1), sign-in upsert (1).

### 4.5 Projection classes (9)

`AppUser`; `Account` (public) + `AccountCredentials` (secret, toString redacted, 4738); `LinkAttempt`; `MovieCard`; `MovieDetail`
(extends card + external ids + copies); `Copy` (library) with `PlayableCopy` adding source id and `AuthorizedAccount`;
`SyncCheckpoint`; `EntryCandidate` (id, source id, name, hash, size); `Decision`. Deleted: `Connection`, `ScanTarget`,
`WatchlistAccount`, `WatchlistRow`/`WatchlistMovie` duplication, `DeviceAuthorizationAttempt` x3, `AuthorizationAttempt`,
`MediaExternalIds`, `LibraryMovie`/`MediaDetail` split, `PlaybackCopy`, `CachedHashIdentification`, `WatchStatusSyncState`.

### 4.6 The staging decision (needs the owner)

Fact: `ScanProgress` already holds every observed `source_id` in memory (7239) and each attempt restarts from page 1. Judgment:
staging name/hash/size in memory costs a bounded extra (about 3 small fields per row) and removes `inventory_scan_item`,
`scan_attempt`, `scan_id`, `scan_lease_until`, `scan_open`, `scan_completed` and the zombie-write window, because a stale attempt
cannot write anything before the single publish transaction, and that transaction is already fenced by owner + generation +
`epoch > revision`. What would be lost: nothing persistent across attempts. Remaining price: the purge race ("a returning copy may
still be staged", 3782) becomes "purge may delete a tombstone just before publish, so that item is re-identified": wasteful but
never wrong; avoid it by purging only tombstones older than a grace interval. Option kept as "variant A" in 4.2 if the owner
prefers the old shape.

## 5. Observations and risks found while reading

- `Connection.lastSyncedAt` is read from `inventory_sync` only (4774-4793); a Simkl account always reports NULL.
- `UUID.randomUUID()` (10307) for `revision` breaks the otherwise time-ordered id convention (cosmetic).
- `watch_status.media_id` and `entry_identification.media_id` FKs have no cascade: a movie merge must re-point both; today
  `merge` does (5757-5790) and a new `movie`-referencing table would silently break it. Keep one test per referencing table.
- `retainOnlySimklIds` (10411) deletes watch rows by Simkl-id membership via a join through `media_external_id`; with `movie.simkl_id`
  it becomes a single `DELETE ... WHERE movie_id NOT IN (SELECT id FROM movie WHERE simkl_id = ANY(?))`.
- `WatchStatusWriter.writeFor` (10454) holds a per-account JVM lock across a remote call: correct for one node, not a fence across nodes
  (the DB revision bump after it is). Not a data-model issue, flagged for the concurrency analysis.
- `ServiceProviderSchemaVerifier` runs a catalog query at startup (7352) only because the enum is defined twice.
- Library `RECENT` ranks movies by `max(added_at)` of visible copies (4447) so reconnect-needed copies still influence order; the
  copy page sorts them last (4595). Make sure the proposed view keeps both.

## Candidate cuts

| Item | Est. lines removed | Risk |
|---|---|---|
| Fold `login_identity` into `app_user` (one upsert replaces 5-statement race handling) | ~45 + 1 table | Low (multi-IdP linking not supported; confirm Q1) |
| Merge `entry_identification`, `identification_observation`, `identification_lease` into `inventory_entry` (decision block + lease) | ~110 (IdentificationRepository 322 -> ~170, conditions, join sites) | Medium (data migration; lock footprint same, row wider) |
| Drop `inventory_scan_item` + scan attempt/lease/open columns; stage in memory, publish in one txn | ~170 (InventoryPublication stage/discard, scan begin/stage/writable/close, ScanAttempt/ScanStart, `close` activity) | Medium (memory for very large accounts; purge grace needed) |
| `media_external_id` -> 3 unique columns on `movie` | ~110 + 1 table | Medium (new namespace needs a migration) |
| Remove `legacy` + `simkl_list` sources | ~30 | Low |
| `account_sync` replacing `inventory_sync` + `watch_status_sync`; Simkl cursors as jsonb | ~60 + 1 table + 12 cols | Low-medium |
| Views `visible_copy`/`user_library` + one visibility predicate | ~80 | Low |
| One keyset helper + one cursor codec | ~120 | Medium (watchlist RELEASED buckets, Q3) |
| Native PG enums mapped to Kotlin (service, watch status, outcome) + `resolution` smallint; delete `ServiceProviderSchemaVerifier`, `fromStored`, `copyRank`, label CHECKs | ~90 | Low |
| Constructor-mapped projections; 15 fewer data classes | ~250 (mapping + class declarations) | Low |
| Generic fence/lease helpers replacing 4 lease implementations | ~100 | Medium (must keep each fence's exact CAS terms) |
| Dead columns and indexes (3.8) | ~15 + 14 cols + 5 indexes | Low |
| Link-attempt polling owned by Temporal (workflow per attempt) instead of lease/next_poll rows | ~190 + 5 columns | High (API contract change for the polling endpoint, secrets in workflow history need a payload codec) |
| Watchlist RELEASED three-bucket ordering -> plain release-date sort | ~45 | Product call (Q3) |

Estimated net: ~2,800 -> ~1,100 persistence lines, 15 -> 8 tables, 121 -> ~74 columns, ~104 -> ~38 statements.

## Invariants to preserve

1. **Atomic inventory publication**: all-or-nothing visibility per account via one epoch/revision switch; no partial pages visible (3814, 4049-4075).
2. **Epoch monotonicity**: initialization/publish reject an older epoch; epoch gaps are harmless (3987).
3. **Grant generation fence**: reapproval mints a new generation; scan, identification, playback ticket and watch writes bound to a
   generation fail after it changes; refresh rotates credentials without changing it (4868, 4897).
4. **Refresh and link attempt compare-and-set**: refresh claims on (credentials ciphertext, generation, not-reauth, lease free);
   link attempt claims need owner+service+unexpired+poll-due+lease free; completion stores the receipt and wipes state in the
   same transaction as the account upsert (542, 2101, 4952).
5. **Owner-scoped identification**: reuse only from the same owner's visible, non-reused decisions, exactly one candidate movie,
   valid non-degenerate hash (2999-3023); decisions upgrade only to a higher version (3172).
6. **Identification write fence**: lease id + deadline + entry snapshot (source, name, hash, size) + account generation + completed
   epoch checked under lock; lease consumed last so a lapsed lease rolls back the catalog write (3243, 3294).
7. **Watch writes**: delta never deletes; only a complete validated membership snapshot deletes (10411, 8928); malformed/conflicting
   snapshots leave cursor and rows intact; `revision` changes only when statuses changed; publication CAS on observed sync state
   (10283; ARCHITECTURE write protocol 5).
8. **Catalog identity**: contradictory ids never merge silently (`MovieIdentityConflictException`), `MovieWatchConflictException` blocks a
   merge that would disagree on one account's history, lock order advisory -> media by id, no last-writer-wins on identity (5705-5744).
9. **Metadata precedence and versions**: TMDB > Simkl detail > Simkl list; older schema version never overwrites newer; empty never erases.
10. **Remote calls outside transactions**; polling schedule from `statement_timestamp`, lease/fence checks from `clock_timestamp`.
11. **Removal semantics**: entries not seen stay out of the library immediately; hard delete only when no scan can resurrect them
    (3782); removing an account cascades all its private rows, never the shared movie.
12. **Library visibility**: copies of accounts needing reauthorization stay visible but rank last and are not playable (4595, 6258);
    watched filter independent of account filter; absence of a row means no known watch state.
13. **Replay safety**: a retried publish returns the original removed count (4051); retried link `/complete` is idempotent via receipt.

## Open questions for the owner

1. Is one login issuer per user enough (fold `login_identity` into `app_user`), or must two identity providers resolve to one user?
2. Is in-memory staging acceptable (4.6), i.e. what is the largest inventory per account you expect, and is a re-scan on purge race fine?
3. Should the watchlist keep three release buckets (released / upcoming / undated, pinned to a day) or sort plainly by release date?
   This single product choice removes or keeps ~45 lines and the day-pinned cursor.
4. Is `watch_status.watched_at` (or "when added" for planned) needed by any planned screen, or can it go (it is compared only in merge conflict detection)?
5. Do you want model/prompt/evidence stored per decision as one write-only audit blob, or dropped (affects `reused` provenance logic)?
6. May Temporal own link-attempt polling (cut #13), accepting a polling-API change and a payload codec, or keep DB leases?
7. Should the catalog stay strictly three namespaces (tmdb, imdb, simkl columns) or can a fourth appear soon (then keep the table)?
8. `inventory_entry.hash` consensus is per-owner today; confirm global (cross-owner) reuse remains out of scope, since the proposed schema keeps it owner-scoped by view.
