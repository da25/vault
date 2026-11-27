---
sources:
  - path: platform/persistence/src/main/resources/db/migration/V1__create_application.sql
    status: tracked / committed at 03ffcfb
    source_sha256: 68ef7a398013ea2bd01b1056d0e50fdde43525ffa0f759ff9a123f12e7f94edb
    source_bytes: 6866
  - path: features/inventory/src/main/kotlin/vault/medialibrary/inventory/InventoryRepository.kt
    status: tracked / committed at 03ffcfb
    source_sha256: f51fbd8c27e44d6bf2f1b66dd6a71c2ea6f83ffe5d18c53f4223671e70529c5c
    source_bytes: 9478
  - path: features/inventory/src/main/kotlin/vault/medialibrary/inventory/InventoryScanner.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 4082c0a4422829aab5f901082a3b291402b3ae7294086061e4a0ad457a68beb2
    source_bytes: 4100
  - path: features/inventory/src/main/kotlin/vault/medialibrary/inventory/ScanContracts.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 124b4f30eb9ba0378fd96d2c2fa48ac1c1da816d414c76f51860902a4c2e1f8b
    source_bytes: 2709
  - path: features/sync/src/main/kotlin/vault/medialibrary/sync/SyncWorkflow.kt
    status: tracked / committed at 03ffcfb
    source_sha256: fb18c8828ad55042df53df02dfa1c1a0e49959372fd1bdc80c917207554a0e4f
    source_bytes: 5348
  - path: features/sync/src/main/kotlin/vault/medialibrary/sync/ConnectionScanWorkflow.kt
    status: tracked / committed at 03ffcfb
    source_sha256: c7f15228c5e7a88f9c385d6f98a03090081e8252d93ccfd75556c02aaad0760f
    source_bytes: 4058
  - path: features/sync/src/main/kotlin/vault/medialibrary/sync/InventoryActivities.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 70255870b3e9a96dcf55f332ac3a4c92eafaa484dbd5ef62d818c094fae36dee
    source_bytes: 1111
  - path: features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityBoundaryInterceptor.kt
    status: tracked / committed at 03ffcfb
    source_sha256: c89b650ef29a813970778b2262954ed35af75613fef7099f357c1d8d45c8624c
    source_bytes: 4078
  - path: features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityFailureTranslator.kt
    status: tracked / committed at 03ffcfb
    source_sha256: ec56d94fc26fe9a53331830504d85026e045ca4694cc8734ce213f60e2e1c9e9
    source_bytes: 3529
  - path: features/sync/src/main/kotlin/vault/medialibrary/sync/SyncService.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 210569d88bdc5e22305f68e755f208f9fbc388925486119fa775806fe912159b
    source_bytes: 4973
repo_head: 03ffcfb
generated_utc: 2026-11-27T12:55:18Z
note: the whole features/inventory, features/sync packages and V1 are tracked and committed at 03ffcfb.
  Each sha is this doc's snapshot — re-hash (`shasum -a 256`) and compare before trusting;
  a mismatch means the code moved and this doc may be stale.
---

# Thread 8 — The scan (inventory sync)

`~14 min read.` **How a connection's Real-Debrid torrent inventory is mirrored into our DB safely
under retries and concurrency, deleting only what truly vanished.** Scope: the four scan fences
(epoch / attempt / scan_id / time-lease) and how each rejects a stale or zombie writer; the
`authorization_generation` credential fence checked alongside them; the `debrid_connection` scan
state machine and its CHECKs; the paginated scan with its `X-Total-Count` stability guard; and
**successful-scan-only deletion** by `last_seen_scan_id` set-difference. The logic is now split across
two modules: `features/inventory` owns the repository/scanner/contracts (pure DB + provider loop),
`features/sync` owns the Temporal orchestration (`ConnectionScanWorkflow` + `InventoryActivities`).
The `debrid_connection` / `debrid_entry` column catalogue is [T1](T1-data-model.md)'s; the torrents
HTTP call and its per-page validation are [T5](T5-provider-adapters.md)'s; the token/refresh that call
rides on is [T6](T6-connections-and-reads.md)'s; Workflow/Activity/determinism and the redaction-safe
failure boundary are [T7](T7-temporal-foundations.md)'s. This thread owns the fencing and deletion
logic that sits on top of them.

**Related:** [A1 — Module Architecture](A1-module-architecture.md) · [T1 — Data Model](T1-data-model.md) (the fence columns) ·
[T5 — Provider adapters](T5-provider-adapters.md) · [T6 — Connections & reads](T6-connections-and-reads.md)
(the fenced provider read) · [T7 — Temporal foundations](T7-temporal-foundations.md) (determinism,
retries, the activity boundary) · [T9 — Identification](T9-identification.md) (runs on each scanned
connection, after the scan). *(The module architecture is [A1 — Module Architecture](A1-module-architecture.md).)*

## The premise this thread rests on (state it before any "why")

- **The app runs as several pods, and Temporal runs the scan on worker pods.** A scan is a
  long-running job, so it is a Temporal Activity with retries and heartbeats ([T7](T7-temporal-foundations.md)).
- **"At least once" means overlap is normal, not exceptional.** A heartbeat-timed-out or lost
  Activity is *retried while the original may still be alive* — two attempts of the same scan can be
  executing on two workers at once. A browser can also fire a second sync, and the user can
  *reconnect* the account (rotating credentials) mid-scan.
- **The database is the only serialization point all of them share.** So correctness can't live in
  the workflow; it must be enforced as *write permission* in Postgres. Every fence below is a column
  the writer must still match at `UPDATE`/`INSERT` time — the DB, not the worker, decides who may write.

## Concepts first (the vocabulary this flow assumes)

**Fence** — a version token a writer carries; the DB accepts its write only if the token is still current.
- The scan carries **four** independent scan-local fences plus one credential fence; a write must pass
  *all* of them. They answer different "is this writer still the legitimate one?" questions, and each
  rejects a different kind of stale or zombie writer.
- The four scan-local fences live on `debrid_connection` ([T1](T1-data-model.md) owns the columns);
  this thread owns what they *reject*.

**Epoch (`scan_epoch`) — which sync run owns the connection.**
- A `BIGINT` drawn once per sync run from the `inventory_epoch_seq` sequence (`allocateEpoch`), then
  handed to every child; children never mint their own.
- Rejects a *stale run*: a delayed child from an older sync wakes after a newer sync already advanced
  the epoch — `initialize` throws `StaleInventoryScan` because the stored epoch is now greater.
- *Monotonic, not gapless:* a lost Activity ack redraws `nextval`, leaving harmless sequence gaps;
  only the ordering matters.

**Attempt (`scan_attempt`) — which retry of the current scan.**
- An `INTEGER` set from Temporal's Activity attempt counter (`info.attempt`). Advancing it mints a
  fresh `scan_id` and a fresh lease.
- Rejects a *zombie retry*: an earlier Activity attempt that resurrects carries a lower number than
  the one now recorded, so its writes are fenced out. Attempts are strictly non-decreasing.

**Marker (`scan_id`) — the stamp this attempt writes onto entries.**
- A per-attempt `uuidv7()`. Every entry seen in the attempt gets `debrid_entry.last_seen_scan_id = scan_id`;
  write permission is gated on the stored `scan_id` still equalling the writer's captured one.
- Doubles as the deletion key (below). Rejects a writer whose captured marker no longer matches the
  current attempt's marker.

**Time-lease (`scan_lease_until`) — this attempt's write deadline.**
- A `TIMESTAMPTZ` set to the Activity's own Temporal deadline (`effectiveDeadline()` =
  `min(start-to-close, schedule-to-close)`, computed in [T7](T7-temporal-foundations.md)) projected
  into the row. A write is refused once `clock_timestamp()` passes it.
- Rejects a *hung zombie*: an attempt that stalls past its Temporal timeout also has an expired lease
  in the DB, so even if its `scan_id`/`attempt` somehow still matched, the clock fences it. It gives
  Postgres an **independent wall clock** rather than trusting the worker's view of time.

**`authorization_generation` — the credential fence (not scan-local).**
- Captured when the sync is requested (`scanRequests`) and re-checked on every connection lock. It
  lives on `service_connection` because it versions the *credentials*, not the scan ([T1](T1-data-model.md),
  [T6](T6-connections-and-reads.md)).
- Rejects work started on credentials that have since been rotated by a **reconnect** — a cleanly
  invalidated in-flight scan. Orthogonal to the four scan fences; checked alongside them.

**`writable()` — the single chokepoint that enforces the scan-local fences together.**
- Every page write and the finish both call it. It passes only if, in one locked read: `scan_open`
  is true, `scan_completed` is false, the stored `scan_id` equals the writer's, the stored
  `scan_attempt` equals the writer's number, **and** `scan_lease_until` is still in the future by
  `clock_timestamp()` (`databaseNow()`).
- Just outside it: `owned()` re-locks the connection and checks ownership + provider +
  `authorization_generation`; `current()` is `owned()` plus the epoch match. The admission test is
  `owned → current → writable`, in that order; nothing writes inventory without passing it.

**The scan window — a 3-state machine (`scan_open` / `scan_completed`).**
- `IDLE` (both false) → `OPEN` (a write window is active) → `COMPLETED` (a scan succeeded this epoch).
  Two flags, because they answer two questions: *is a window active?* vs *did a scan succeed?*
- A `CHECK` forbids `open && completed`, and forbids `completed` without a `scan_id`. `COMPLETED`
  pins the `scan_id` that performed the deletion.

**`X-Total-Count` stability guard — the anchor that makes paging safe.**
- Real-Debrid returns a total-count header. The scanner holds the first value as `expected` and
  rejects any later page whose count differs, any overshoot past it, and any short page that arrives
  *before* the count is reached — all `UnstableInventory`.
- If the header is absent, termination falls back to "a page shorter than the requested size is the
  last page." The guard turns a shifting-under-you inventory into a retryable failure instead of a
  corrupt mirror.

**Set-difference deletion + successful-scan-only deletion.**
- Each page *stamps* every entry it sees with the current `scan_id`. On a successful finish, the DB
  deletes exactly the rows of this connection whose `last_seen_scan_id` is **not** the finishing
  `scan_id` — i.e. entries that existed but weren't seen this scan (they vanished at the provider).
- Deletion happens **only** inside `finish`, reached only after every page was stored under a held
  lease. A scan that dies mid-way deletes nothing; its window is merely closed, and the next epoch
  re-stamps and only then prunes.

**Scan knobs are validated config, not literals.** `pageSize` / `maxAttempts` / the
attempt/total/heartbeat/cleanup timeouts come from `ScanPolicy` (`app.inventory.scan`) and ride to
the workers inside each `ScanRequest.policy`, so a delayed child uses the run's values, not a pod's
current config. The per-user connection fan-out `connectionConcurrency` comes from `SyncSettings`
(`app.sync`) and is applied by the parent workflow when it chunks the connections.

## The fences — what each rejects

| Fence | Column / table | Set when | Stale/zombie writer it rejects |
|---|---|---|---|
| Epoch | `scan_epoch` (`debrid_connection`) | once per run (`allocateEpoch` → sequence), on `initialize` | a delayed child of an **older sync run** (stored epoch now greater) |
| Attempt | `scan_attempt` (`debrid_connection`) | each time a higher Temporal attempt calls `begin` | an **earlier retry** that resurrects with a lower attempt number |
| Marker | `scan_id` (`debrid_connection`) | minted per attempt in `begin` (`uuidv7()`) | a writer whose **captured marker** ≠ the current attempt's `scan_id` |
| Time-lease | `scan_lease_until` (`debrid_connection`) | per attempt in `begin`, from `effectiveDeadline()` | a **hung** attempt whose Temporal deadline (and thus lease) has passed |
| Credential | `authorization_generation` (`service_connection`) | captured at `scanRequests`, checked on every lock | work on credentials a **reconnect** has since rotated |

**The three scan-local fences (attempt / marker / lease) are verified together in `writable()`; the
epoch and credential fences are checked just outside it in `current()`/`owned()`. A page write or
finish that fails any one throws `StaleInventoryScan`, and the Activity retries from a clean `begin`.**

## Scan state machine — `debrid_connection`

```mermaid
stateDiagram-v2
    [*] --> Idle : row created with the connection (scan_epoch 0)

    Idle --> Open : initialize(scope) — epoch > stored → scan_open=true, attempt=0, scan_id/lease null
    Open --> Open : initialize again (same epoch, still open) → idempotent no-op
    Open --> Open : begin(n) — n > attempt → attempt=n, new scan_id, new lease
    Open --> Open : savePage — writable() holds → upsert + stamp last_seen_scan_id

    Open --> Completed : finish — writable() holds → set-difference DELETE, scan_open=false, scan_completed=true
    Completed --> Completed : finish again (same scan_id) → idempotent no-op
    Open --> Idle : close(scope) — scan_open=false (cleanup, detached from cancellation)

    Idle --> Idle : initialize (same epoch, window already spent) → StaleInventoryScan
    Completed --> Completed : begin — scan_completed → returns null (skip, no re-delete, no reopen)
```

Transitions guarding the arrows, from the two `CHECK`s on the table:

| CHECK | Forbidden state it rules out |
|---|---|
| `(scan_attempt = 0 AND scan_id IS NULL AND scan_lease_until IS NULL)` OR `(scan_attempt > 0 AND scan_id IS NOT NULL AND scan_lease_until IS NOT NULL)` | a **half-armed** attempt — an attempt number without its marker+lease, or a marker/lease with no attempt. `attempt 0` = never ran |
| `NOT scan_completed OR (scan_id IS NOT NULL AND NOT scan_open)` | a scan that is **completed and still open**, or **completed without the marker** that did the deletion |

**`IDLE` means two different things — *never scanned* (epoch 0) or *a window closed without
finishing* — and `begin` can't reopen the second: once an epoch's window is spent, only a newer
epoch (a new sync run) may scan again.**

## The repository operations (where each fence is checked)

Each method takes the parent `service_connection` lock then the `debrid_connection` lock in that
order — `debrid_connection` is the shared-PK 1:1 extension of `service_connection`
([T1](T1-data-model.md)), and reconnect/refresh ([T6](T6-connections-and-reads.md)) locks them the
same way, so the two paths never deadlock — and checks the clock (`databaseNow()`) only after both
locks are held.

| Operation | State effect | Admission checks (beyond the locks) |
|---|---|---|
| `allocateEpoch` | none — draws `nextval('inventory_epoch_seq')` | — |
| `initialize(scope)` | `IDLE`/older-epoch → `OPEN` with a fresh epoch | ownership; `authorization_generation`; epoch **monotonic** (older → stale; same-but-spent window → stale; same-and-open → no-op) |
| `begin(scope, n, deadline)` | `OPEN` → `OPEN` at attempt `n` (mints `scan_id`+lease when `n` rises) | epoch match; `scan_completed` → returns `null` (skip); `scan_open` true; `n ≥ scan_attempt`; `deadline` in future; then `writable` |
| `savePage(attempt, entries)` | stays `OPEN`; upserts + stamps `last_seen_scan_id` | every entry `status='downloaded'`; `writable`; per-scan duplicate guard (see below) |
| `finish(attempt)` | `OPEN` → `COMPLETED`, runs the delete | `writable`; idempotent when already `COMPLETED` with this `scan_id` |
| `close(scope)` | `OPEN` → `IDLE` (`scan_open=false`) | ownership + `authorization_generation` + epoch match; runs in a **detached** cancellation scope so cancelling the scan can't skip revoking its write window |

The `savePage` **duplicate guard**: the upsert stamps `last_seen_scan_id = scan_id` only
`WHERE last_seen_scan_id IS DISTINCT FROM scan_id`, and `RETURNING` must yield exactly as many rows
as the page held. If a `source_id` appears twice across pages of one scan, the second occurrence is
already stamped and isn't returned → `changed != entries.size` → `UnstableInventory`.

## How the modules divide the work

```mermaid
sequenceDiagram
    participant P as SyncWorkflow (1 per user, features/sync)
    participant W as ConnectionScanWorkflow (1 per connection, features/sync)
    participant A as InventoryActivities (features/sync, I/O bean)
    participant S as InventoryScanner (features/inventory)
    participant R as InventoryRepository (features/inventory)
    participant DB as PostgreSQL
    participant RD as Real-Debrid (via T5/T6)

    P->>A: allocateEpoch()  (once)
    P->>W: scan(ScanScope{request, epoch})   (per connection, ≤ concurrency parallel)
    W->>A: initialize(scope)
    A->>R: initialize → epoch > stored → OPEN, attempt=0
    W->>A: scan(scope)  [heartbeating, retried ≤ maxAttempts]
    A->>S: scan(scope, info.attempt, effectiveDeadline(), heartbeat)
    S->>R: begin(attempt, deadline) → attempt=n, new scan_id, lease
    loop every page p = 1..P  (until complete)
        S->>S: heartbeat("scanning")  (checkpoint)
        S->>RD: listPage(page=p, limit=pageSize)   (via T6 token, T5 adapter)
        RD-->>S: entries + X-Total-Count
        S->>S: stability guard (count stable, no overshoot, no early short page)
        S->>R: savePage — writable() → upsert + stamp last_seen_scan_id=scan_id
    end
    S->>R: finish — writable() → DELETE where last_seen_scan_id ≠ scan_id, COMPLETED
    W->>A: close(scope)  [detached] → scan_open=false
    W-->>P: scope (scanned)
    P->>P: per scanned scope → IdentificationWorkflow (T9)
```

`InventoryActivities` (the `@Component` bean `inventoryActivities`, implementing the
`InventoryOperations` `@ActivityInterface` the workflow stubs) is thin: its `scan` reads `info.attempt`
and `info.effectiveDeadline()` from the Temporal context and hands them to `InventoryScanner.scan` with
a heartbeat callback. Timing, redacted
failure logging and `ApplicationFailure` translation are **not** here — they're applied uniformly by
`ActivityBoundaryInterceptor` + `ActivityFailureTranslator` ([T7](T7-temporal-foundations.md)), which
is where `UnstableInventory` is marked retryable and `InventoryNotDownloaded` is not.

## Example flow (concrete values)

UUIDs are real; `source_id`/`hash` keep Real-Debrid's own formats; `scan_epoch` is a sequence value.
Inline `//` notes mark **generated / PK / FK / fence**. One connection, two sync runs: the second run
finds that one torrent was removed at the provider.

**Setup — the sync is requested.** `scanRequests` verifies ownership + provider and captures the
connection's current `authorization_generation`; `SyncWorkflow` draws the epoch once.

```json
{
  "userId": "dbc605c5-776f-421f-b329-5c0b61efc1d3",              // FK → app_user.id
  "connectionId": "733708d9-c09b-4b53-bf7c-7d105678614f",        // FK → service_connection.id == debrid_connection.id
  "authorizationGeneration": "3d426d0d-770f-4931-a55e-d96ad14512ee", // credential fence, captured now
  "epoch": 7                                                     // allocateEpoch() → inventory_epoch_seq
}
```

**Step 1 — `initialize`: the window opens for epoch 7.** Stored epoch `0 < 7`, so it advances.

`debrid_connection`
```json
{
  "id": "733708d9-c09b-4b53-bf7c-7d105678614f", // PK · FK → service_connection.id (shared; NOT generated)
  "scan_epoch": 7,                              // epoch fence
  "scan_attempt": 0,                            // no attempt armed yet (CHECK: scan_id/lease null)
  "scan_id": null,
  "scan_lease_until": null,
  "scan_open": true,                            // OPEN
  "scan_completed": false
}
```

**Step 2 — `begin` (Temporal attempt 1, counted from 1): a marker and lease are minted.**
```json
{
  "scan_attempt": 1,                            // attempt fence = info.attempt
  "scan_id": "947dbf33-a9de-46c8-a829-22da3c09527c", // marker fence · generated (uuidv7) per attempt
  "scan_lease_until": "2026-11-27T13:25:00Z",   // time fence = effectiveDeadline() projected into the row
  "scan_open": true,
  "scan_completed": false
}
```

**Step 3 — `savePage` stamps the two torrents the account holds.** `writable()` passes (open,
not completed, `scan_id`+attempt match, lease in future), so both rows are upserted and stamped.

`debrid_entry` (kept)
```json
{
  "id": "3d48d196-1d0f-4873-a279-8f7c8f06238e", // PK · generated
  "connection_id": "733708d9-c09b-4b53-bf7c-7d105678614f", // FK → debrid_connection.id
  "source_id": "QKZ7X3M2N8ABCD",               // provider id; UNIQUE(connection_id, source_id) — upsert key
  "name": "Some.Movie.2021.1080p.BluRay-GRP",  // verbatim (T1, T9)
  "hash": "2b66a9e4f1c08d3b7e5a0c9d4f21e8b6a7c3d012",
  "size_bytes": 8589934592,
  "status": "downloaded",
  "added_at": "2024-03-11T09:21:44Z",
  "completed_at": "2024-03-11T09:23:10Z",
  "last_seen_scan_id": "947dbf33-a9de-46c8-a829-22da3c09527c" // = scan_id (stamp)
}
```
`debrid_entry` (will vanish next run)
```json
{
  "id": "4d7c0e7b-62df-43d3-b818-acc471bb4715", // PK · generated
  "connection_id": "733708d9-c09b-4b53-bf7c-7d105678614f", // FK → debrid_connection.id
  "source_id": "ZZ9Y1W4V7QRSTU",
  "name": "Another.Film.2019.720p.WEB-GRP",
  "hash": "9f0c1d2e3a4b5c6d7e8f9a0b1c2d3e4f5a6b7c8d",
  "size_bytes": 1610612736,
  "status": "downloaded",
  "added_at": "2024-02-02T18:02:00Z",
  "completed_at": "2024-02-02T18:05:30Z",
  "last_seen_scan_id": "947dbf33-a9de-46c8-a829-22da3c09527c" // = scan_id (stamp)
}
```
→ The scanner held `X-Total-Count = 2`; it observed exactly 2 and the final page was short, so
`complete` is true and the loop ends.

**Step 4 — `finish`: nothing to delete this run.** Both rows carry the finishing `scan_id`, so the
set-difference `DELETE ... WHERE last_seen_scan_id IS DISTINCT FROM '947dbf33-…'` removes nothing.

`debrid_connection`
```json
{
  "scan_epoch": 7,
  "scan_attempt": 1,
  "scan_id": "947dbf33-a9de-46c8-a829-22da3c09527c", // retained (CHECK: completed needs a marker)
  "scan_lease_until": "2026-11-27T13:25:00Z",
  "scan_open": false,                           // COMPLETED
  "scan_completed": true
}
```

**Step 5 — a later sync (epoch 8): `ZZ9Y1W4V7QRSTU` was removed at Real-Debrid.** `initialize`
advances to epoch 8 and reopens; `begin` (attempt 1) mints a new marker; `savePage` sees only the
one remaining torrent and stamps it with the new `scan_id`.

```json
{
  "scan_epoch": 8,
  "scan_attempt": 1,
  "scan_id": "ca18622f-de05-49cf-b05e-4fda2d20c297", // new marker for run 8
  "scan_open": true,
  "scan_completed": false
}
```
`debrid_entry 3d48d196-…` is re-stamped `last_seen_scan_id = ca18622f-…`; `4d7c0e7b-…` is **not seen**
and keeps its old `947dbf33-…`.

**Step 6 — `finish` deletes the vanished row.** The set-difference now matches `4d7c0e7b-…`:
```json
// DELETE FROM debrid_entry
//  WHERE connection_id = '733708d9-…'
//    AND last_seen_scan_id IS DISTINCT FROM 'ca18622f-…'   // deletes 4d7c0e7b-… (old marker)
```
→ The mirror now equals the account: `3d48d196-…` kept, `4d7c0e7b-…` gone — deleted **only because a
full scan succeeded** and proved it absent.

**Fence rejection — a zombie attempt 1 wakes after attempt 2 took over.** Attempt 1 heartbeat-times
out; Temporal starts attempt 2, which `begin`s with `scan_attempt=2` and a new `scan_id`. The hung
attempt 1 finally calls `savePage` carrying its captured `ScanAttempt(number=1, id=947dbf33-…)`:

```json
// writable() in the locked read sees:
//   stored scan_attempt = 2   != writer's 1        → fail
//   stored scan_id      = <attempt-2 marker> != 947dbf33-…  → fail
//   stored scan_lease_until already advanced/expired for attempt 1
// → throws StaleInventoryScan; the zombie writes nothing
```
→ Any one mismatch is enough; the retry owns the scan and the zombie is fenced out. A **reconnect**
mid-scan is rejected the same way one level up: `authorization_generation` no longer matches, so
`owned()` throws before `writable()` is even reached.

## Design notes

1. **Why `writable()` re-reads under a lock instead of trusting the passed-in record.** The fences
   only mean anything if read in the same transaction that writes. `begin`/`savePage`/`finish` each
   lock the parent then the extension, re-read the fence columns, and compare — so a concurrent
   attempt that advanced them is observed, not assumed away. The clock (`databaseNow()` =
   `clock_timestamp()`, the live wall clock, not transaction start) is checked only after both locks are held.
2. **Why deletion is finish-only, never per page.** A page stamp is cheap and reversible; a delete is
   not. Deleting as you go would prune torrents a later page would have re-affirmed if the scan then
   failed. Confining the delete to `finish` — reached only after every page stored under a continuously
   held lease, with the count guard satisfied — makes absence provable, not inferred from a partial read.
3. **Why four scan fences and not one.** They fail independently: a new *run* (epoch), a *retry* within
   a run (attempt), a *mismatched marker* (scan_id), and a *hung* writer whose Temporal deadline passed
   (lease). `scan_id` also pulls double duty as the deletion key, which is why it must be pinned on a
   `COMPLETED` row. A single token couldn't distinguish "older run" from "same run, later attempt."
4. **Why `close` runs detached from cancellation.** Cancelling a sync (or a parent-close) must still
   revoke this execution's write window; if `close` were cancellable it could be skipped, leaving a
   phantom `OPEN` window that blocks the next epoch. It runs in a detached cancellation scope with its
   own `cleanupTimeout`, and a cleanup failure is recorded as *suppressed* so it never masks the
   original scan outcome ([T7](T7-temporal-foundations.md)).
5. **Why `UnstableInventory` is retryable but `InventoryNotDownloaded` is not.** A shifting
   `X-Total-Count`, an overshoot, a premature short page, or an intra-scan duplicate are transient —
   the account changed under the scan, so a fresh full attempt may succeed (`ActivityFailureTranslator`
   marks it retryable). A page containing a non-`downloaded` entry is a contract violation the provider
   must resolve; retrying wouldn't help, so it's non-retryable and fails fast.
6. **One sync per user.** The sync workflow id is `media-library/sync/{userId}` with a *fail* conflict
   policy, so a second concurrent sync for the same user is rejected rather than racing the first
   (surfaced as `409 sync-active`). `cancel`/`current` pin the run id so a stale browser can't cancel or
   read a replacement run ([T7](T7-temporal-foundations.md)).

## Source files (where this lives in the code)

Shas + bytes are a snapshot; these sources are committed at 03ffcfb — re-hash before trusting.

**Fencing + deletion (this thread's core, `features/inventory`)**
- [`features/inventory/src/main/kotlin/vault/medialibrary/inventory/InventoryRepository.kt`](../../features/inventory/src/main/kotlin/vault/medialibrary/inventory/InventoryRepository.kt) — `scanRequests` / `allocateEpoch` / `initialize` / `begin` / `savePage` / `finish` / `close` / `owned` / `current` / `writable`; all fence checks and the set-difference delete
- [`features/inventory/src/main/kotlin/vault/medialibrary/inventory/InventoryScanner.kt`](../../features/inventory/src/main/kotlin/vault/medialibrary/inventory/InventoryScanner.kt) — the page loop + `X-Total-Count` stability guard (`ScanProgress`/`ScanStep`) + heartbeat checkpoints
- [`features/inventory/src/main/kotlin/vault/medialibrary/inventory/ScanContracts.kt`](../../features/inventory/src/main/kotlin/vault/medialibrary/inventory/ScanContracts.kt) — `ScanRequest` / `ScanScope` / `ScanAttempt` / `ScanPolicy` (`app.inventory.scan`) and `StaleInventoryScan`/`UnstableInventory`/`InventoryNotDownloaded`

**Temporal orchestration (`features/sync`)** ([T7](T7-temporal-foundations.md))
- [`features/sync/src/main/kotlin/vault/medialibrary/sync/SyncWorkflow.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/SyncWorkflow.kt) — allocates the epoch once, fans out per-connection children by `connectionConcurrency`, then identification
- [`features/sync/src/main/kotlin/vault/medialibrary/sync/ConnectionScanWorkflow.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/ConnectionScanWorkflow.kt) — initialize → scan → `close` in a detached finally
- [`features/sync/src/main/kotlin/vault/medialibrary/sync/InventoryActivities.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/InventoryActivities.kt) — the `InventoryOperations` bean; passes `info.attempt` + `effectiveDeadline()` → scanner
- [`features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityBoundaryInterceptor.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityBoundaryInterceptor.kt) — metrics + redacted logging + `ApplicationFailure` translation wrapper; `effectiveDeadline()`
- [`features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityFailureTranslator.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityFailureTranslator.kt) — retryable-vs-terminal classification; strips raw provider/SQL causes from history
- [`features/sync/src/main/kotlin/vault/medialibrary/sync/SyncService.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/SyncService.kt) — builds the command via `scanRequests`, one-sync-per-user id, pinned cancel/status

**Provider read** ([T5](T5-provider-adapters.md), [T6](T6-connections-and-reads.md))
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/ConnectionTorrentsService.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/ConnectionTorrentsService.kt) — authorizes (token/refresh) then reads a torrent page
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridClient.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridClient.kt) — the `/torrents` call, per-page validation, `X-Total-Count` parsing

**Schema** ([T1](T1-data-model.md))
- [`platform/persistence/src/main/resources/db/migration/V1__create_application.sql`](../../platform/persistence/src/main/resources/db/migration/V1__create_application.sql) — `debrid_connection` fence columns + CHECKs, `debrid_entry.last_seen_scan_id`, `inventory_epoch_seq`

*(Per-file sha + tracked status is in the frontmatter; `features/inventory`, `features/sync` and the schema are committed at 03ffcfb. The provider-read files above are owned by [T5](T5-provider-adapters.md)/[T6](T6-connections-and-reads.md).)*
