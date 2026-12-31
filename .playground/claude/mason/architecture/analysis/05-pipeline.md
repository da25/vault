# 05 - Sync, scan and identification pipeline (features/sync, inventory, identification, catalog)

All `L123` references are `MediaLibrary.kt:123` unless a path is given. Slice sizes: sync 1,322 lines, inventory 587,
identification 1,559, catalog 530 (3,998 total). Tests for the sync slice add about 1,200 lines (`test/.../sync/*`, `InventoryWorkflowTests` 325).
Facts are cited; judgments are marked "Judgment".

## 1. What the pipeline actually does (10,000 ft)

Data held: per linked inventory account one `inventory_sync` row (scan state), `inventory_entry` (published copies, first-seen
metadata, `last_seen_epoch`), `inventory_scan_item` (staging), per entry at most one `entry_identification` (accepted movie), one
`identification_observation` (latest non-accepted result), one `identification_lease` (write fence), global `media` +
`media_external_id` + `media_metadata_sync` (catalog).

Data fetched: Real-Debrid torrent pages (pull), RD file details (on demand), TMDB search/details, optional Simkl artwork, LLM tokens.

Real query patterns: (a) "all published entries of this owner" (`publishedEntries`, L3814: entry epoch == account completed epoch);
(b) "entries of this scan with no accepted/unresolved decision at version >= V" (L2975); (c) "accepted copy by hash within this owner" (L3000);
(d) catalog lookup by external id and metadata snapshot merge. Everything else is point lookup by id.

Flow of one user click (all facts):
1. `POST /api/syncs` -> `SyncCommands.start` (L9222) resolves ownership for the whole selection first (`scanTargets`, L3950), rejects
   accounts needing reauthorization, then `signalWithStart` per account (L9254-9257) on workflow id `media-library/sync/{user}/{account}` (L1690).
2. `ConnectionSyncWorkflow` loops passes (L1733). Pass = `preparePass` activity (reads grant generation, allocates epoch from a DB sequence,
   L3759) -> child `ConnectionScanWorkflow` (initialize, scan, close) -> child `IdentificationWorkflow` on a different task queue.
3. Scan publishes atomically; identification then selects entries of that exact published epoch and runs the LLM tool loop per entry.

## 2. Temporal inventory

### 2.1 Workflows (6 interfaces, 6 impls)
| Workflow | Where | Queue | What it does |
|---|---|---|---|
| `ConnectionSyncWorkflow` | L1721 | `connector-real-debrid` (yaml L5) | Pass loop; signal `requestResync` sets a boolean (L1724); after a pass, loop again iff flag set (L1756). Upserts memo `syncEpoch` (L1738) and cumulative `result` (L1755) for visibility listing. |
| `ConnectionScanWorkflow` (child) | L1641 | same as parent (`info.taskQueue`, L1742) | `initialize` -> `scan` -> `close` in `finally` under a detached cancellation scope (L1663-1682); returns removed count. |
| `IdentificationWorkflow` (child) | L3586 | `identification` (from command, L1699) | Select batch (<=100 ids after cursor) -> sliding window of `concurrency` async activities (L3628-3657) -> `continueAsNew` between batches when suggested (L3608). |
| `MaintenanceWorkflow` | L5171 | connector queue | One activity: delete expired device authorizations. |
| `StaleEntryPurgeWorkflow` | L5184 | connector queue | Loop `purgeStaleEntries(500)` until short batch; `continueAsNew` carrying a total (L5197). |
| (schedules) | L5056-5153 | | Two Schedules (30d, 1d) with SKIP overlap and jitter, reconciled on `ApplicationReadyEvent`, retried after 60s on gRPC unavailability. |

### 2.2 Activities (3 interfaces, 9 methods)
`InventoryActivities`: `preparePass`, `initialize`, `scan` (single long heartbeat activity doing ALL pages, L3772/L4160), `close` (L3752).
`IdentificationActivities`: `select`, `identify` (one LLM conversation), `recordFailure` (L2611). `MaintenanceActivities`: two deletes (L5012).

Options (L822-888): short inventory 45s/5 attempts; scan and identify: start-to-close = attempt timeout (30m / 10m), schedule-to-close = total
(2h / 30m), heartbeat (60s / 2-4m), max attempts (5 / 3), `WAIT_CANCELLATION_COMPLETED`. Cleanup (close) detached with its own timeout (L864).
Policies are serialized into workflow input/history (ScanPolicy inside ScanRequest L7151; IdentificationPolicy inside SyncPass L1703, batch L3562, command L2881).

### 2.3 Signal / command model and coalescing
- Single-flight per (user, account) = workflow ID; reuse policy ALLOW_DUPLICATE (L10975). `signalWithStart` starts if absent else delivers `requestResync` (L9254).
- N signals during one pass coalesce into one boolean -> exactly one extra pass. A signal "never grants permission to reuse an obsolete grant": every pass calls `preparePass` again (L1736).
- Failure or cancel of the run drops pending resync (documented ARCHITECTURE.md L10.3). Next click starts a fresh run.
- Start submission response: accepted items plus per-account `REAUTHORIZATION_REQUIRED` / `UNCONFIRMED` failures (L9202-9212); lost gRPC response is surfaced as UNCONFIRMED, not retried (L9236-9241).
- Cancel: `run.cancel()` on exact `(workflowId, runId)` after ownership check (L9277, L9600). Parent close policy REQUEST_CANCEL + wait for children (L10967).
- History/list: Temporal visibility query on owned workflow IDs, one page per request, opaque base64 page token as cursor (L9557-9595); status mapped from Temporal enum to the 7-valued `SyncState` (L9448, L9478).

### 2.4 Task queues and rate limits (yaml L5-33)
Queue `connector-real-debrid`: 8 concurrent activities, 5 activities/s (server-side per-queue limit), hosts sync, scan, maintenance workflows. Queue
`identification`: 16 concurrent, 20/s, hosts IdentificationWorkflow. Per-run window `concurrency` default 4. Virtual threads on activity workers.
Three independent throttles apply to LLM work (window 4, executors 16, queue 20/s); the docs themselves say a workflow slot is not a global quota.

### 2.5 Cross-cutting Temporal plumbing
- `ActivityBoundaryInterceptor` (L637, 104 lines): timer + failure counter + structured log + translation of any raw exception.
- `ActivityFailureTranslator` (L723): exception -> `Retryable`/`NonRetryable` -> sanitized `ApplicationFailure` (no raw cause in history). Chain of `FailureClassifier` beans first (Spring AI transient, OpenAI, Gemini; L901-1010), then built-in rules (HTTP status, `ConnectionReauthorizationRequired` -> AUTH_FAILED non-retryable, Upstream/Transient/Unstable -> retry, IllegalArgument -> invalid, else unknown non-retryable). `FailureCategory` 8 values (L2378), `classifyHttpFailure` (L2518), Retry-After honored via `newFailureWithCauseAndDelay`.
- Worker versioning (L9687, 22 lines) and build identity (L9667) config beans.
- Spring AI HTTP retries disabled (`max-retries: 0`, yaml L51; `retryOptions(attempts(1))` L2446): Temporal is the single retry layer.

## 3. Inventory scan and atomic publication

### 3.1 Tables (V1 L35-46, V13, V3, V18)
`inventory_sync(account_id PK/FK, scan_epoch, scan_attempt, scan_id, scan_lease_until, scan_open, scan_completed, completed_epoch, removed_count, last_synced_at)`,
`inventory_scan_item(account_id, source_id PK, name, hash, size, added_at, completed_at)` (staging), `inventory_entry(id uuidv7, account_id, source_id unique together, name/hash/size first-observed, last_seen_epoch)`,
sequence `inventory_epoch_seq` (global, NO CYCLE). Check constraints tie attempt/id/lease nullability together (V1 L40-42).

### 3.2 Protocol (facts)
1. `preparePass` reads `(userId, connectionId, authorizationGeneration)` and allocates `epoch = nextval` (L3979-3991). A lost ack only creates a harmless gap.
2. `initialize(scope)` (L3994): lock linked_account FOR UPDATE, check generation (else Stale) and `reauthorization_required`, then lock sync row. `row.epoch > scope.epoch` -> Stale. Equal epoch: idempotent unless already closed-unpublished (Stale). Lower: discard staging, set `epoch`, `open=true`, `completed=false`, reset attempt/id/lease/removed.
3. `scan` activity -> `begin(scope, attempt#, deadline)` (L4017): published already -> return stored `removed_count` (idempotent replay of a lost ack); not open, `attempt < stored`, or deadline already past (DB clock) -> Stale. `attempt > stored`: discard staging if a previous attempt existed, new `scan_id=uuidv7()`, `lease_until = Temporal effective activity deadline` (L622).
4. Per page: fetch from provider OUTSIDE any transaction (L4169), `ScanProgress.accept` (L7249) validates: page size, total stable across pages, no duplicate `source_id` (incl. non-downloaded rows), short page <=> observed==total; only `downloaded` rows are returned; then `stagePage` in its own tx re-checking `writable` (open, !completed, same scan_id, same attempt, lease > DB now; L4140). Insert count must equal row count else `UnstableInventoryException` (retryable) (L3883).
5. `publish(attempt, expectedDownloads)` (L4049), ONE transaction: re-lock + `writable`; `INSERT ... SELECT` staging into `inventory_entry` with `ON CONFLICT (account, source) DO UPDATE SET last_seen_epoch` only (keeps entry id, first-seen metadata and its identification; L3888-3919); affected rows must equal expected downloads; clear staging; count entries still at `previousEpoch` = removals (L3925); then `UPDATE inventory_sync SET completed_epoch=epoch, scan_completed, removed_count, scan_open=false WHERE scan_lease_until > now()` and `updated == 1` else rollback (L4062-4074).
6. `close(scope)` always runs in the workflow `finally` (detached): if the row still has this epoch and `scan_open`, set open=false and discard staging (L4079). It never touches a newer epoch.
7. Visibility: an entry is visible iff `entry.last_seen_epoch == account.completed_epoch` (L3820). A copy that returns in an in-flight scan stays hidden until the publish commit. Removed copies are invisible immediately at publish; rows physically deleted later by `purgeStaleEntries` (L3784): `last_seen < completed_epoch AND NOT scan_open`, `FOR UPDATE SKIP LOCKED`, 500/batch. Purge deletes cascade to identification (decisions are lost; copy must be re-identified if it returns after purge).
8. Lock order everywhere: linked_account -> inventory_sync -> inventory_entry (comments L4126, L3310). Identification takes the first two FOR SHARE, scan writer FOR UPDATE.

### 3.3 State machine: `inventory_sync` per account (text)
```
            initialize(epoch E > scan_epoch)                 begin(attempt n>stored)
 IDLE/PUBLISHED(completed_epoch=C) ------------------> OPEN(E, attempt 0) ------------------> OPEN(E, attempt n, scan_id, lease) <-+ begin(n' > n): discard staging, new id/lease
        ^                                                    |                                  |  stagePage*  (needs open && same id/attempt && lease live)
        | publish tx: merge, last_seen=E, completed_epoch=E, |                                  | publish tx (lease live) -> PUBLISHED(completed_epoch=E, removed_count)
        |            removed_count, open=false  <------------+----------------------------------+
        |                                           close(E) (finally): open=false, discard staging  -> CLOSED-UNPUBLISHED(E)  (terminal for E: initialize(E) again => Stale)
 any state: initialize/begin/stage/publish with older epoch/attempt/generation/expired lease => StaleInventoryScanException (non-retryable, unknown category)
```
Notes: `Published` replay in `begin`/`publish` returns the same removed count (L4020, L4051). Reauthorization bumps `authorization_generation`; every scan write checks it under the parent lock (L4120).

### 3.4 Judgment on the scan
- The scan is ONE activity looping over pages (L4167). Temporal contributes only retry, deadline and heartbeat liveness; there is no page-level resumption (a retry discards staging and refetches, L4027). The DB staging table + lease is the real durability. That is correct and simple enough; the surplus is the per-page `writable` re-lock round trip (each page = tx with two row locks + clock query).
- Epoch is a global sequence but is only ever compared per account (scan_epoch, completed_epoch, last_seen_epoch, lease.scan_epoch). A per-account counter incremented inside `initialize` would drop `inventory_epoch_seq`, `allocateEpoch`, and `preparePass`'s second job.
- `scan_id` is redundant with `(scan_epoch, scan_attempt)`: Temporal attempt numbers are monotonic within an activity; id is compared only in `writable` (L4141) and publish idempotency (L4051). Low-value column + two CHECK clauses.
- Three booleans (`scan_open`, `scan_completed`, plus epoch comparisons) encode a 4-state machine (IDLE, OPEN, PUBLISHED, CLOSED). A single `scan_state` text with CHECK would be more legible, but the DB invariants matter more than the representation.

## 4. Identification

### 4.1 Selection and per-entry state machine
Selection (L2975): published entries of THIS account/generation/epoch (`COMPLETED_EPOCH == scope.epoch`), keyset-paged by entry id, excluding entries with
`entry_identification.version >= V` or an `UNRESOLVED` observation at `>= V`. FAILED and IN_PROGRESS observations do not exclude (retry next sync).

```
                         begin tx (L3037): lock account(S) -> sync row(S, epoch matches, completed, !open) -> entry(X, last_seen==epoch)
 SELECTED --------------> terminalOutcome? (accepted>=V => IDENTIFIED if same epoch else SKIPPED; unresolved>=V => UNRESOLVED/SKIPPED) -> return, no work
   |  else: deadline check; upsert lease (only if existing lease older epoch, or same epoch with attempt <= mine; new lease id uuidv7); observe IN_PROGRESS
   v
 LEASED --tryReuse tx--> same-owner accepted by hash? ----yes----> ACCEPTED(reused=true, original model/prompt, evidence "Matched by same-owner info hash")
   | no
   v
 LLM tool loop (outside tx; heartbeat per tool call; tool-call limit; every response validated)
   |-- decision UNRESOLVED(category, reason) --tx--> canPublish; observe UNRESOLVED; delete lease --> UNRESOLVED
   |-- decision IDENTIFIED(tmdbId,...) -----------> acceptIfCurrent tx: TMDB snapshot at >= metadataVersion with title+backdrop => ACCEPTED
   |                                                else fetch TMDB movie + Simkl artwork OUTSIDE tx -> accept tx: catalog.contributeIdentified + upsert identification (WHERE old.version < V) + delete observation + consume lease => ACCEPTED
   |-- no decision / rejected response / tool-call limit => IdentificationRejectedException (non-retryable unknown)
   v
 any exception (after Temporal retries or non-retryable) --workflow settle()--> recordFailure tx: observe FAILED(constant message), delete lease --> FAILED
 any write with missing/expired/superseded lease or changed source snapshot => IdentificationWriteRejectedException (non-retryable)
 cancel => ActivityFailure(CanceledFailure) rethrown, no recordFailure (L3662)
```
`canPublish` (L3243): entry gone -> false; already accepted >= V -> false (outcome SKIPPED); lease row locked FOR UPDATE must match leaseId and deadline > DB now; entry name/hash/size/source unchanged since snapshot, else reject.
Final write consumes the lease and rolls back catalog writes if the lease expired during catalog locking (L3294-3306).

### 4.2 Evidence, tools, LLM
- User message holds only entry name, size, current time, prompt version (L2683). Tools (L3367-3449): `tmdb_search_movie`, `tmdb_search_tv`, `tmdb_search_multi`, `tmdb_movie_details`, `source_details` (RD file list via `ProviderSourceDetailsReader`, L9179), terminal `identify_media` and `report_unresolved` (`returnDirect`).
- Rules enforced in code, not prompt: details only for ids returned by a search in this attempt (L3402); `identify_media` requires the id to appear in a YEARLESS search result AND have been inspected (L3427); TV and person ids never qualify (`mixed` filter L3385); a second terminal call is rejected (L3464); tool-call limit via `DefaultToolCallingManager.maxTotalToolCalls` (L2664); JSON-schema validation of arguments (networknt, L3454); infrastructure exceptions from tools bypass the model and reach Temporal, only `IllegalArgumentException` is returned to the model as feedback (L3485-3491).
- Response validators (L5465): portable finish-reason check (TRUNCATED/FILTERED/OTHER rejected) plus OpenAI status/refusal check; usage accumulator logs tokens (L3506, 56 lines with Gemini-specific branches).
- `TmdbResponseProjector` (198 lines) shrinks TMDB payloads from ~10-25k to ~300 tokens: a real cost control.
- Owner-scoped reuse (L3000): `identifiedCopies(owner)` join, hash must be 40 lowercase hex and not sha1("")/zeros, only `reused=false` originals, `DISTINCT ON media_id ... LIMIT 2 ... singleOrNull`: two different movies for the same hash => no reuse. No global/cross-owner reuse (privacy rule). Reused rows keep the source model/prompt and leave resolution null.
- Decision versions: `identificationVersion` (accepted and unresolved), `metadataVersion` (TMDB snapshot freshness; also `MovieContribution.schemaVersion`), `promptVersion` constant `entry-identification-v5` (L2879) checked at startup (L2747) and per entry (L2259), `model` recorded per decision and observation. Upgrade write `WHERE existing.version < target` (L3172) means older workers cannot downgrade.

### 4.3 Provider/model configuration
`IdentificationPolicy` (11 fields, L2910) is bound from `app.identification.*`, injected into `preparePass`, copied into every workflow input and every per-entry command. Providers: `spring.ai.model.chat` = `openai` (Responses API) or `google-genai` (Gemini, optional Vertex, FLEX tier). Support code: `GeminiClientProperties` 22, `GeminiConfiguration` 81 (custom OkHttp Client, Vertex project/credentials), `IdentificationConfigurationValidator` 165 (fail-fast diagnostics: model/provider mismatch, api key, Vertex location, `timeout < heartbeat`, max-retries == 0, thinking level), `ModelResponseValidator` 38, `AiFailureClassifier` 122 (OpenAI + Gemini + Spring AI), usage accumulator Gemini branches. Chain constraint: request timeout (3m) < heartbeat (4m) < attempt (10m) < total (30m) (yaml L353).

### 4.4 Failure handling and retry classification
- Within an activity: any exception -> interceptor -> translator -> sanitized `ApplicationFailure` (retryable with optional Retry-After delay, or non-retryable). Temporal retries up to `maxAttempts`.
- After exhaustion/non-retryable: workflow catches `ActivityFailure` (not cancellation) and runs `recordFailure` (L3662-3670). The entry stays eligible next sync. Recording failure itself failing fails the whole workflow.
- Quota exhaustion (OpenAI `insufficient_quota` etc., L921) is NonRetryable: each remaining entry in the batch fails fast and is recorded FAILED. A systemic outage (auth, quota) therefore burns through the whole batch rather than pausing the run. (Judgment: a `RunAborting` category that stops the loop would be better.)
- `UnresolvedReason` {UNSUPPORTED_CONTENT, MULTIPLE_MOVIES, AMBIGUOUS, NO_MATCH} is the only model-visible negative classification; no timed retry until the version is bumped.

## 5. Catalog (movie identity, ids, merge, precedence)

- Identity: `media(id uuid)`; `media_external_id(media_id, source, external_id, slug)` unique per `(media,source)`; `ExternalMovieId` sealed class with `Tmdb(Long>0)`, `Simkl(Long>0)`, `Imdb(tt\d+)` (L2340-2368). Only exact same-namespace id equality links records; titles/years/slugs never do. `imdbOrNull` drops malformed optional ids (never evidence).
- `MovieContribution` (L5632): source (TMDB, SIMKL, SIMKL_LIST), >=1 identifiers, at most one per namespace, optional `simklSlug` (only for non-TMDB, requires Simkl id), optional `schemaVersion`.
- Reconcile (L5515 `contribute`): (1) lock all identifiers via `pg_advisory_xact_lock(hashtextextended(key))` in sorted `COLLATE "C"` order (L5672), (2) lock matching `media` rows ordered by id (L5680), size mismatch => transient error (L5687), (3) `resolve`: candidates sorted TMDB > SIMKL > IMDB (survivor = first, L5662, L5700); any namespace where the contribution and the union of candidates' stored ids disagree => `MovieIdentityConflictException` (L5722); if >1 candidates, watch history of all candidates must be equal per account else `MovieWatchConflictException` (L5731, rows locked FOR UPDATE). (4) `save`: first match or new row, apply metadata, merge duplicates into survivor (re-point identifications, drop dup watch rows, move external ids, delete duplicate; L5755), attach ids (slug upsert only when non-null and different; L5793).
- Conflict policy: fail closed. Identification caller sees an exception (activity failure -> FAILED, entry retried later). `contributeBatch` (Simkl list) returns `null` per conflicting row instead of throwing (L5551): repeated ids in the batch make every involved row null ("neither wins by arriving first").
- `contributeIdentified` (L5527): TMDB movie plus optional Simkl artwork contribution; locks the union once; if the union conflicts, falls back to TMDB alone; supplemental never blocks a TMDB match.
- Metadata precedence (L5905): per-source snapshots in `media_metadata_sync(media, source, schema_version, synced_at, metadata jsonb)`; resolved per field with TMDB > SIMKL (detail) > SIMKL_LIST > `legacy`; `withFallback` treats null/blank/0-runtime as absent (L5884). `apply` (L5994): contribution replaces its own source snapshot iff `version >= stored`; on merge all snapshots of all matches are re-saved to the survivor; `media` columns are the denormalized resolved result. Resolved title defaults to "Untitled".
- `currentTmdbMovie` (L5970): reuse a catalog row iff TMDB snapshot version >= metadataVersion with non-blank title and backdrop; share-locks `media` to survive a concurrent merge.
- Lookup `find(id)` (L5503) is the only read API besides library queries.

## 6. Essential vs accidental

### 6.1 Concept census (types introduced across the four slices)
Roughly 55 named types for the pipeline. Classification (judgment):

| Type(s) | Verdict | Why |
|---|---|---|
| `ScanScope{request,epoch}` + `ScanRequest{user,conn,generation,policy}` | Merge into ONE fence value `Fence(accountId, generation, epoch)` | `ScanRequest.policy` serializes config into history; `userId` is derivable from the account row. Two nested records for 3 facts. |
| `ScanPolicy` (6 fields, annotation + `init` double validation L7168-7199) | Config props read in the activity; workflow keeps only timeouts | Validated twice (Bean Validation and `require`). |
| `SyncPass`, `IdentificationBatch`, `IdentificationCommand`, `ConnectionSyncCommand` | Accidental carriers | `SyncPass` exists only so one activity result feeds two child inputs; `IdentificationCommand` = scope+entry+policy; `ConnectionSyncCommand` carries a task-queue name that is config. |
| `ScanStart`, `ScanAttempt` (sealed + data) | Essential idea (idempotent begin), accidental form | Could return `removed: Long?` + attempt token. |
| `EntrySnapshot` | Essential | Snapshot for write-time source-unchanged check. |
| `IdentificationOutcome` {IDENTIFIED, UNRESOLVED, FAILED, SKIPPED} | Mostly essential; SKIPPED is a race artifact | Only used to count; web uses `identified>0 || removed>0` (syncCompletion.ts:37). |
| `SyncResult` 5 counters + `+`/`record` | Shrink to {identified, unresolved, failed, removed} | `skipped` is not user-meaningful. |
| `ObservationStatus` {IN_PROGRESS, UNRESOLVED, FAILED} + `identification_observation` | Reduce to UNRESOLVED only | Grep: only UNRESOLVED is ever READ (L2970, L3234, L2985). IN_PROGRESS and FAILED are write-only diagnostics. |
| `identification_lease` + `IDENTIFICATION_LEASE` code | Essential guarantee, relaxable (see 8) | |
| `FailureCategory` (8), `FailureClassification` (2), `TranslatedActivityFailure`, `ActivityOutcome`, `FailureClassifier` chain | Collapse | Category is used only as a metric/log tag; the operative decision is a boolean + Retry-After. |
| `SyncStartIssue`, `SyncStartFailure`, `SyncSubmission` | Essential API surface, can flatten | Needed for partial success of a multi-account start. |
| `SyncState` (7) + `SyncExecutionMapper` | Pass Temporal status name through | Mapper is 61 lines translating 1:1 (paused/terminated/timedOut are never produced by the app). |
| `CachedHashIdentification`, `InventoryPage`, `InventoryItem`, `ScanTarget` | Fine; small | |
| `MetadataSource` {TMDB, SIMKL, SIMKL_LIST} vs `MovieIdNamespace` {TMDB, IMDB, SIMKL} | Overlapping enums | Source = (namespace, completeness tier); precedence is a single ordered list. |
| `ExternalMovieId` sealed (3 subclasses + base, 29 lines) | Replace with `data class ExternalId(namespace, value)` + validating factories | Subclass types are never matched on except in `MovieLookup.find`. |
| `Snapshot`, `MovieMetadata` (14 nullable fields) | Essential | Field-wise merge is the real rule. |

### 6.2 Where Temporal pays
| Use | Verdict | Reason |
|---|---|---|
| workflow-id single flight + signalWithStart + coalescing flag | Pays strongly | Replaces a job table, advisory lock and re-run flag. 20 lines of workflow. |
| Cancel and status via run id | Pays | `run.cancel()`, describe, memo result: no run table. |
| Activity retries/backoff/Retry-After, heartbeat timeout on long scan and LLM calls | Pays | Core need for flaky RD/LLM/TMDB. |
| Per-queue activity rate limits and concurrency (server-side) | Pays, mildly | Cheap in yaml. |
| Identification child workflow with `continueAsNew` | Pays | Isolates event-history growth (thousands of per-entry activities) from the signal-handling parent. |
| Detached cleanup scope on cancellation | Pays (needed once) | Keep, but in the parent. |
| `ConnectionScanWorkflow` child | Ceremony | Wraps one activity in try/finally; same queue as parent; no history to isolate. 54 lines + 154 test lines + `ScanScope` result plumbing. |
| Maintenance workflows + 2 Schedules + registrar with gRPC-unavailable retry | Ceremony | Two `DELETE`s. 38+115+49 main lines, `SyncProperties` knobs, 217 test lines. Could be a step at the end of each sync (stale entries are per account and the sync row already knows `scan_open`) plus lazy purge on authorization creation. |
| Visibility-based history (list/cursor/describe/memo/result fetch) | Pays moderately, heavily coded | 83+61+60+29 lines to avoid a run table; web only calls "latest syncs" and create. |
| Interceptor + translator + 3 classifiers + category enum | Over-built | A function `retryability(Throwable): (retryable, retryAfter)` plus `setDoNotRetry` covers the behavior. Sanitization (no raw messages in history) is the real requirement and is ~15 lines. |
| Worker versioning + build identity customizers | Optional ops config | Not pipeline logic. |
| Parallel window with `Async.function` + `Workflow.await` (L3628) | Pays | Rolling window with cancellation draining is exactly workflow code. Keep verbatim. |

### 6.3 Unification: one durable-job pattern
Scan and identification are the same pattern: a unit of work (account scan, entry identification) executed in a Temporal activity attempt,
fenced by `(owner row, generation, epoch)` + `attempt` + `deadline` stored in the DB, with the final effect written in the same transaction that
consumes the fence, and failure recorded as non-blocking. Today it is implemented twice with different shapes (columns on `inventory_sync`; a separate
`identification_lease` table; two sets of exceptions `StaleInventoryScanException`/`IdentificationWriteRejectedException`; two `Published/terminalOutcome` idempotency paths).
Judgment: one `attempt_fence` table `(key uuid pk, epoch bigint, attempt int, deadline timestamptz)` plus ONE `FenceRejectedException` (non-retryable) and a helper
`fenced(key, scope) { tx -> ... }` would host both. Scan-specific state (open/completed, staging) stays on `inventory_sync`.

## 7. Concrete simplified design

### 7.1 Workflows and activities (target: 2 workflows, 6 activities)
```
SyncWorkflow(accountId)            [workflow id sync/{account}; signal resync(); one parent]
  loop:
    resync=false
    scope  = openScan(accountId)                    activity: lock account, check generation/reauth, epoch = ++per-account counter, discard staging -> Fence(account, generation, epoch)
    removed = try scan(scope)                       activity: pages -> stage -> publish (unchanged protocol, heartbeat) ; finally detached closeScan(scope)
    result += child IdentifyWorkflow(scope)         child on `identification` queue; select / window of identify / continueAsNew
    result += purgeStale(accountId)                 activity (replaces StaleEntryPurgeWorkflow + schedule; per account, runs while scan is not open)
    memo(result)
  until !resync
IdentifyWorkflow(scope, after, summary)             unchanged algorithm; activities: select, identify, recordFailure
```
Removed: `ConnectionScanWorkflow`, `preparePass`+`initialize` (merged into `openScan`), `SyncPass`, `ScanRequest`, `IdentificationBatch`, both Maintenance workflows, both schedules, registrar, `MaintenanceActivities`. Expired device authorizations: delete expired rows when a new authorization is created (another slice).

### 7.2 Types (target ~25 vs ~55)
`Fence`, `InventoryItem`, `ScanProgress` (state), `Decision` (Identified/Unresolved), `Outcome` (IDENTIFIED/UNRESOLVED/FAILED), `SyncResult(identified, unresolved, failed, removed)`,
`Retryability`, `ExternalId`, `MovieContribution`, `MovieMetadata`, `Sync` (API view), `UnresolvedReason`, `VideoResolution`, `EntrySnapshot`, config `ScanProperties` (3 fields: pageSize, timeouts group) and `IdentificationProperties` (model, revision, concurrency, batchSize, toolCallLimit, timeouts).

### 7.3 Versions and policy
One `identification.revision` int (replaces `identificationVersion` and `promptVersion` checks); `model` and a hash of the bundled prompt are stored as provenance columns but NOT enforced at startup. `metadataVersion` remains in the catalog as the per-source `schema_version` (needed for the "older snapshot cannot overwrite newer" rule) and is derived from the contribution, not from a second config knob.
Workflow input carries only `(accountId)` and, for the child, `(Fence, after, summary)`. Activity options derive from config read at worker start (a replay-safe constant), so policy is not serialized into history.

### 7.4 Provider/model configuration
Keep Spring AI `ChatClient` and its standard provider properties. Delete the custom Gemini client, the 165-line validator and provider-specific classifiers. Replace with: (1) one `init` check `requestTimeout < heartbeat < attempt` on the properties object (the real invariant, L2465, L2779), (2) `max-retries: 0` asserted in a 3-line `@PostConstruct` or left as yaml default, (3) one retry classifier that unwraps the cause chain (existing `providerCauses`, L898) and maps HTTP status via `classifyHttpFailure`. If both OpenAI and Gemini must stay, keep a tiny `when(provider)` for the status extractor only.

### 7.5 Catalog
Keep the reconcile algorithm (lock -> resolve -> save) unchanged; it embodies the hardest invariants. Reduce: drop `legacy` source (no production data), merge `MetadataSource` into an ordered `Precedence` list, replace sealed `ExternalMovieId` with a data class, move `contributeBatch`/`unchangedListMovies` (about 70 lines) into the watchlist feature (its only caller, L8837) so catalog exposes `contribute(contributions)` once, with `contribute(single)` as `contribute(listOf(x))`.

### 7.6 Sync API
Keep `signalWithStart` start, `cancel`, and a "latest N runs for my accounts" list; drop cursor pagination (web fetches latest only: `LATEST_SYNCS_PARAMS`, useSyncState.ts:48) and pass Temporal status through. If owner accepts a single table: `sync_run(id, account_id, status, started_at, finished_at, result)` written by the workflow's first/last activity would delete `SyncQueries`, mapper, visibility query, and the lagging-visibility caveat, but it adds a table and two activities; recommend keeping Temporal as source (see open questions).

## 8. Candidate cuts

| Item | Est. lines removed (main / test) | Risk |
|---|---|---|
| Maintenance workflows, schedules, registrar, activities, `SyncProperties` cleanup knobs; stale purge becomes a per-account step of `SyncWorkflow` | ~250 / ~217 | Low. Must keep SKIP LOCKED/no-open-scan guard (L3792-3798). |
| `ConnectionScanWorkflow` child; merge `preparePass`+`initialize` into `openScan`; per-account epoch counter (drop sequence) | ~110 / ~150 | Low-medium. Replay-incompatible but nothing is deployed. |
| Failure stack: interceptor + translator + classifier chain + `FailureCategory` + `TranslatedActivityFailure` -> one `retryability()` + sanitizing wrapper | ~250 (of 520) / ~100 | Medium: keep Retry-After and no-raw-cause-in-history. |
| Gemini/dual-provider support: client config, properties, validator body, classifier, validator, usage branches | ~330 | Owner decision: loses Gemini/Vertex. If kept, savings fall to ~120. |
| `identification_observation` -> `entry_unresolved` (IN_PROGRESS/FAILED never read), `ObservationStatus`, FAILED write path | ~45 | Low. Loses diagnostic "last failure" row; log it instead (or keep a single `last_error` text). |
| Policy/command carriers: `ScanRequest.policy`, `SyncPass`, `IdentificationBatch`, `IdentificationCommand`, `ConnectionSyncCommand.taskQueue`, double validation of `ScanPolicy` | ~120 | Low. |
| Version knobs: prompt-version constant + checks (L2259, L2747), `identificationVersion`+`promptVersion` -> `revision` | ~40 | Low. |
| `SyncState`/mapper/exception handler/cursor pagination reduced to Temporal passthrough + latest-N | ~110 | Low-medium: visible API change (openapi enum, web pagination unused). |
| Catalog tidy: sealed `ExternalMovieId`, `legacy` source, enum overlap, move batch methods | ~70 | Low. |
| `scan_id` column and checks | ~15 | Low. |
| JSON-schema validation of tool args (networknt, L3452-3481, plus dependency) | ~45 | Medium: Spring AI already deserializes arguments; verify `strict:false` (yaml L60) still yields adequate errors. |
| `TmdbResponseProjector` -> allowlist-driven projection | ~80 | Low; token savings must not regress. |
| Identification lease table relaxation (rely on version-guarded upsert + entry epoch fence) | ~90 | HIGH/semantic: a zombie attempt could accept after `recordFailure`; harmless for data, wrong for counts. NOT recommended without owner sign-off. |
| **Total (excluding the lease relaxation)** | **~1,200-1,350 of ~4,000 (about 30-33%), plus ~450-500 test lines** | |

## 9. Invariants to preserve

1. **Atomic publication.** Entries become visible only when `last_seen_epoch == completed_epoch`; merge, staging clear, completed_epoch bump and removed_count happen in one transaction that also requires the lease to be live (L3820, L4049-4076).
2. **Write fence = owner generation + epoch + attempt + deadline, checked under row locks with the DB clock.** `owned()` locks linked_account then sync row, rejects generation mismatch and reauthorization (L4105-4132); `writable` L4140-4149; `begin` rejects a lower attempt (L4023).
3. **Stale scope can never clear or overwrite newer work.** `close` is epoch-scoped and conditional on `scan_open` (L4091-4102); `initialize` rejects older epochs (L3996).
4. **Idempotent replay of a lost acknowledgement.** Published scan returns the stored removed count without fetching (L4020, L4051, V18 constraint).
5. **Provider validation before publication.** Count every provider row including non-downloaded, reject duplicate ids, unstable totals, short-page mismatch (L7249-7275); merge count must equal staged count (L3920); staging insert count must match (L3883).
6. **Remote calls outside transactions.** Page fetch (L4169), LLM loop, TMDB/Simkl enrichment before `accept` (L2283-2287); transactions only wrap DB writes.
7. **Lock ordering.** linked_account -> inventory_sync -> inventory_entry (L4126, L3310); advisory locks sorted `COLLATE "C"` then media rows by id (L5672, L5685); cleanup uses `SKIP LOCKED` and never touches accounts with an open scan (L3793-3798).
8. **Returning copies keep their entry id and identification** until physically purged: merge only updates `last_seen_epoch` (L3918); purge only below `completed_epoch` and not while scanning (L3792).
9. **Identification is owner-scoped.** Reuse query is restricted to `identifiedCopies(owner)`, published entries only, non-reused originals, valid non-degenerate hash, unambiguous (L3000-3023, L3814-3826).
10. **Identification writes are fenced twice:** published scan/generation/epoch share-locked (L3308-3329), entry locked FOR UPDATE with `last_seen==epoch`, lease id and unexpired deadline locked FOR UPDATE, source snapshot unchanged (L3243-3264); the lease is consumed in the final write so an expired lease rolls back the catalog contribution (L3295-3306).
11. **Decision upgrade is monotone.** `ON CONFLICT ... WHERE version < target` (L3172); selection excludes accepted/unresolved at `>= V` (L2988-2993); a completed decision replays to its original outcome (L3182, L3212).
12. **Evidence rules enforced in code:** inspect-before-decide, yearless search required, TV/people never qualify, single terminal decision, tool-call cap, only movie ids from this attempt (L3402, L3427, L3464, L2664).
13. **Infrastructure errors reach Temporal; only argument errors return to the model** (L3485-3491). Failure messages persisted are constants, never upstream text (L3202; translator L795-817).
14. **Single retry layer.** Spring AI/HTTP retries disabled; request timeout < heartbeat timeout < attempt timeout (yaml L51, L353; L2465, L2779).
15. **Cancellation semantics.** Scan cleanup runs detached after cancellation (L1663-1673); identification stops filling slots on cancel but drains started activities (L3643-3657); cancellation is never recorded as an identification FAILURE (L3665).
16. **Single flight per (user, account) and coalesced resync** with a fresh grant/epoch each pass (L1690, L1733-1737, L9254-9257); multi-account start validates ownership of the whole set before any side effect (L9223).
17. **Catalog identity is fail-closed.** Exact namespace ids only; conflicting namespace values or incompatible watch histories reject the merge; both movies remain (L5722, L5741); locks cover the union before resolving (L5538); optional artwork cannot block or change the authoritative TMDB match (L5539-5546, L5819-5824).
18. **Metadata never regresses.** Older schema version cannot overwrite newer; empty/blank values never erase known ones; field precedence TMDB > Simkl detail > list (L5884, L5995-6000, L5905).
19. **Catalog read-modify-write under share lock** so a concurrent merge cannot remove the movie selected by `acceptIfCurrent` (L5510, L5984).
20. **Ownership is established through `LINKED_ACCOUNT.USER_ID` on every read/write path**, including Temporal list queries built only from owned workflow ids (L9568; comment L9584).

## 10. Open questions for the owner
1. Keep both OpenAI and Gemini/Vertex? One provider removes about 330 lines and most failure-classification variety. Which is the real target (the default model string `gpt-6-luna` suggests OpenAI)?
2. Is the "latest N syncs via Temporal visibility" model acceptable, or do you want a `sync_run` table (extra table, no visibility lag, simpler cancel/describe errors)? What retention do you need?
3. Should decisions survive physical purge of a removed copy (today they cascade away)? Key decisions by `(account, hash)` or by user+hash would let a returning copy reuse its prior decision without an LLM call and make the purge a pure delete.
4. Systemic provider failure (quota, auth): should the run abort and mark the account "identification paused" rather than recording FAILED for every remaining entry?
5. Are Temporal Schedules wanted for anything else (e.g., periodic automatic sync)? If yes the registrar earns its place; if not, delete maintenance workflows as proposed.
6. Is the identification lease an essential guarantee or defense in depth? (See cut "lease relaxation".)
7. Is `PAUSED/TERMINATED/TIMED_OUT` in the public status contract intentional (operator actions), or may the API expose only RUNNING/COMPLETED/FAILED/CANCELED?
8. One global monotonic epoch vs per-account counter: any reporting requirement across accounts?
