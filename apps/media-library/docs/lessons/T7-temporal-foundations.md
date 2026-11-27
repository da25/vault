---
source:
  - features/sync/src/main/kotlin/vault/medialibrary/sync/SyncWorkflow.kt
  - features/sync/src/main/kotlin/vault/medialibrary/sync/ConnectionScanWorkflow.kt
  - features/sync/src/main/kotlin/vault/medialibrary/sync/IdentificationWorkflow.kt
  - features/sync/src/main/kotlin/vault/medialibrary/sync/MaintenanceWorkflow.kt
  - features/sync/src/main/kotlin/vault/medialibrary/sync/InventoryActivities.kt
  - features/sync/src/main/kotlin/vault/medialibrary/sync/IdentificationActivities.kt
  - features/sync/src/main/kotlin/vault/medialibrary/sync/MaintenanceActivities.kt
  - features/sync/src/main/kotlin/vault/medialibrary/sync/MaintenanceScheduleRegistrar.kt
  - features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityBoundaryInterceptor.kt
  - features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityFailureTranslator.kt
  - features/sync/src/main/kotlin/vault/medialibrary/sync/SyncService.kt
  - features/sync/src/main/kotlin/vault/medialibrary/sync/SyncController.kt
  - features/sync/src/main/kotlin/vault/medialibrary/sync/SyncResponse.kt
  - features/sync/src/main/kotlin/vault/medialibrary/sync/SyncSettings.kt
  - features/sync/src/main/kotlin/vault/medialibrary/web/SyncExceptionHandler.kt
  - features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt  # ExpiredAuthorizationCleaner port
  - app/src/test/kotlin/vault/medialibrary/TemporalConfigurationTests.kt
  - features/sync/src/test/kotlin/vault/medialibrary/sync/MaintenanceScheduleTests.kt
  - app/src/main/resources/application.yaml  # spring.temporal.* + app.sync.*
  - features/sync/build.gradle.kts            # io.temporal:temporal-spring-boot-starter
status: tracked / committed at 03ffcfb
repo_head: 03ffcfb
source_sha256:  # per-file; see Source files for bytes
  SyncWorkflow.kt: fb18c8828ad55042df53df02dfa1c1a0e49959372fd1bdc80c917207554a0e4f
  ConnectionScanWorkflow.kt: c7f15228c5e7a88f9c385d6f98a03090081e8252d93ccfd75556c02aaad0760f
  IdentificationWorkflow.kt: b57b1072434275705f6052f432b68c5af4160a78ea3c61c82cc5632e2aeb5d8b
  MaintenanceWorkflow.kt: 23db1df3f821b6dd7266325a485089bc56419e16500085b5a1e308fe9942ed43
  InventoryActivities.kt: 70255870b3e9a96dcf55f332ac3a4c92eafaa484dbd5ef62d818c094fae36dee
  IdentificationActivities.kt: b7e9bb0647f7fb7b0a7d920e86a8f0a0efc8510c8d6d59c728fd6c35a4d5ac5d
  MaintenanceActivities.kt: 5c59790e04e820bb452e3f3375801f647e3128f036bcfd4a06c2243ac0f3fc71
  MaintenanceScheduleRegistrar.kt: c70ec9fe210a0eb7650a5d86c0e7ef8def7f2b6b7ee4fa69886647253cb972e0
  ActivityBoundaryInterceptor.kt: c89b650ef29a813970778b2262954ed35af75613fef7099f357c1d8d45c8624c
  ActivityFailureTranslator.kt: ec56d94fc26fe9a53331830504d85026e045ca4694cc8734ce213f60e2e1c9e9
  SyncService.kt: 210569d88bdc5e22305f68e755f208f9fbc388925486119fa775806fe912159b
  SyncController.kt: b148c83efc09b2e5193ac41291701d47310f5bdbfc6c74d51cb1c591d4427ef0
  SyncResponse.kt: 9bc8402213ebe69994d5abf65fa55aa3e00d171a128eafa79ea9fe23e9687554
  SyncSettings.kt: 2bf53afefbb7bc9577fafaac2bcf8a0fdedd8bac4a6796cb6bedc6ba5c9694d1
  SyncExceptionHandler.kt: 03745d15fd49961588ad15bc97762379f9eba931e2798ae1bd9605d9cd5584dd
  CapabilityPorts.kt: 2c2e5db3fa93538518937f5487444bafbb8d2fe468c322595e04611357fd0b68
  TemporalConfigurationTests.kt: 95fcdd62d88ac7622c95a30b39a6fcbb6802a4408b3586fa0597c79558508f0f
  MaintenanceScheduleTests.kt: ad21de52bec33acf0b9dfb220d83312c74d45ca393545cb9fe1fdbe96eaddfbd
  application.yaml: f1e0eab0b46278405f80d76c2f5fdab1df49fbc80099320acdff63432e761358
temporal_version: io.temporal:temporal-spring-boot-starter 1.40.0
generated_utc: 2026-11-27T12:55:18Z
note: these sources are tracked and committed at 03ffcfb. The shas are this doc's snapshot — re-hash (`shasum -a 256 <file>`) and compare before trusting; a mismatch means the wiring moved and this doc may be stale.
---

# Thread 7 — Temporal Foundations (`features/sync`)

`~12 min read.` **Why the sync code is split into a deterministic Workflow and I/O Activities, how the
Spring Boot Temporal starter wires it, and how one worker interceptor makes every activity
redaction-safe and metered.** This is the *mechanism* thread: replay/determinism, timeouts/retries/
heartbeats, child workflows + `Async`, the cross-cutting `ActivityBoundaryInterceptor` +
`ActivityFailureTranslator`, and the **scheduled maintenance workflow** that purges abandoned device
authorizations. The scan's own fencing/deletion logic is deferred to [T8 — The Scan](T8-the-scan.md);
LLM identification to [T9 — Identification](T9-identification.md); the persisted fence columns those
effects guard are in [T1 — Data Model](T1-data-model.md).

**Related:** [A1 — Module Architecture](A1-module-architecture.md) · [T1 — Data Model](T1-data-model.md) (the fence/epoch/scan tokens this passes around) ·
[T8 — The Scan](T8-the-scan.md) and [T9 — Identification](T9-identification.md) (the scanner and
identifier these activities run) · the AI-specific failure classifiers the translator delegates to
live in [T9](T9-identification.md) · [T3 — Connect an account](T3-connect-an-account.md) (the device
authorization rows the maintenance workflow purges) · [T10 — API & errors](T10-api-and-errors.md)
(where `SyncExceptionHandler` sits in the error catalogue). *(The module architecture is [A1 — Module Architecture](A1-module-architecture.md).)*

## Concepts first (the vocabulary this wiring assumes)

**Event history & deterministic replay** — Temporal persists every workflow decision as an event history, not the workflow's in-memory state.
- To recover a workflow after a worker crash or a long sleep, Temporal re-runs the workflow code from the start and feeds it the recorded history; the code must reach the *same* decisions it reached before.
- So workflow code must be a pure function of its inputs + history: no wall-clock reads, no `UUID.randomUUID()`, no network/DB/file I/O, no `Thread` — any of those would diverge on replay and corrupt the run.
- The payload of this whole thread: that constraint is *why* the code is split — orchestration that must replay deterministically lives in `@WorkflowInterface` classes; everything non-deterministic (I/O, clock, randomness) is pushed behind `@ActivityInterface` calls, which Temporal records as single history events and never replays.

**Workflow vs Activity** — the two halves of the split.
- A *Workflow* decides *what* happens and in what order; it calls the deterministic `Workflow.*` API for time, child-spawning, and side-effect-free fan-out.
- An *Activity* is one unit of real-world effect (a repository write, an HTTP page fetch, an LLM call, a `DELETE` of expired rows); it runs on a normal worker thread with Spring beans injected and may do anything.
- Activities are **at-least-once**: a retried or lost-ack activity can run twice, so each must be idempotent. The *fence* that makes a double-run safe — version tokens (an `epoch`, an attempt number, a scan id) a writer carries so a stale or duplicate write is rejected — is defined in [T1 — Data Model](T1-data-model.md); this thread only passes those tokens around.

**Activity stub & `ActivityOptions`** — a workflow never calls an activity bean directly.
- `Workflow.newActivityStub(Iface, options)` returns a proxy; calling a method on it enqueues an activity task and suspends the workflow until the result is in history.
- The same interface can be stubbed twice with different options in one workflow (short control calls vs the long-running scan) — options are per-stub, not per-interface.

**Three timeouts, three different failure questions** — set on `ActivityOptions`.
- `startToClose` = max for **one** attempt; exceeding it fails *that attempt* (then retry policy decides).
- `scheduleToClose` = max for the **whole** activity across all retries and backoff waits; the hard wall-clock cap.
- `heartbeatTimeout` = max gap between heartbeats; a long activity that stops heartbeating is presumed dead and its attempt is failed even if `startToClose` hasn't elapsed.

**Heartbeat & the effective deadline** — a long activity's liveness ping and its self-imposed wall.
- `Activity.getExecutionContext().heartbeat(...)` both proves the activity is alive and is the point at which a requested cancellation surfaces (as an `ActivityCompletionException`).
- The activity recomputes its own deadline with `ActivityInfo.effectiveDeadline()` — `min(startedTimestamp + startToClose, scheduledTimestamp + scheduleToClose)` — and stops when crossed. The workflow can't enforce an in-activity deadline, so the activity self-bounds; the scan projects this instant into the DB as its lease ([T8](T8-the-scan.md)).

**`RetryOptions`** — Temporal, not the app, owns whole-attempt retries.
- `maximumAttempts` caps attempts; `maximumInterval` caps exponential backoff between them.
- Because Temporal retries, the per-call HTTP/model clients are configured for a *single* attempt (`spring.ai.retry.max-attempts: 0`, `spring.ai.openai.max-retries: 0`) — layering client-level retries under Temporal retries would multiply attempts and blur the backoff.

**Worker interceptor** — one cross-cutting wrapper around *every* activity invocation.
- A `WorkerInterceptorBase` registered as a Spring bean is auto-discovered by the starter and wraps each activity's `execute`, so timing, failure logging and exception translation live in **one** place instead of being hand-rolled per activity.
- This is why the activity beans themselves are thin: they call a repository/scanner/identifier and return; the boundary concerns are the interceptor's.

**`ApplicationFailure` & the retryable boundary** — how a raw exception becomes a Temporal failure.
- Activity exceptions are converted to `ApplicationFailure` carrying only a message + a type string — **never** the raw provider/SQL/model exception, whose stack would otherwise be persisted into history (private data, brittle cross-worker deserialization).
- The failure is flagged retryable or non-retryable per exception class; a retryable one may also carry a next-retry delay parsed from a provider `Retry-After` header.

**Child workflow** — a workflow started by another workflow.
- The per-connection scan and per-connection identification are *child* workflows of the one sync workflow, each with its own id, history, timeouts and retry budget — so one connection's failure or retry storm is isolated from the others.
- `ChildWorkflowOptions` pin the child's `workflowId`, `taskQueue`, a `ParentClosePolicy` (what happens to the child if the parent closes) and a `ChildWorkflowCancellationType` (how far to wait when cancelling).

**`Async.function` + `Promise`** — deterministic fan-out without threads.
- `Async.function(stub::method, arg)` starts a child workflow or activity and returns a `Promise` instead of blocking; the workflow keeps issuing commands, then `promise.get()` joins.
- This is how a batch of connections (or a window of entries) runs concurrently *inside* deterministic code — concurrency is expressed as parallel commands in history, not OS threads, so it replays identically.

**Detached cancellation scope** — a cleanup that must run even while the workflow is being cancelled.
- When a workflow is cancelled, in-flight activity calls are cancelled too; a cleanup activity issued normally in a `finally` would itself be cancelled and never revoke the scan's write permission.
- `Workflow.newDetachedCancellationScope { ... }` runs its body outside the cancellation, guaranteeing the close/revoke activity completes.

**`continueAsNew`** — bound unbounded history.
- A workflow that loops over many pages would grow its event history without limit; `Workflow.getInfo().isContinueAsNewSuggested` signals when it's large, and `continueAsNew(...)` restarts the workflow fresh with carried-over state, truncating history. (Used by identification — [T9](T9-identification.md).)

**Temporal Schedule** — a server-owned cron/interval that starts a workflow on a cadence.
- Unlike a one-shot `WorkflowClient.start`, a `Schedule` is a durable object on the Temporal service: it fires its action (start a workflow) on an interval, independent of any pod's uptime, with an **overlap policy** deciding what happens if a prior run is still going.
- The worker fleet *reconciles* the desired schedule at startup rather than assuming it exists — so config changes take effect and operator state (a manual pause) is preserved.

**The Spring Boot Temporal starter** — declarative worker/client wiring, no hand-written config.
- The starter auto-configures the `WorkflowClient`, the `ScheduleClient`, the `WorkerFactory`, and each worker from `spring.temporal.*` YAML — the app owns no `@Configuration` class for Temporal.
- `workflow-classes` are plain classes Temporal instantiates per execution (no Spring DI — they must stay deterministic POJOs); `activity-beans` are Spring bean *names*, so activities get constructor-injected repositories, the scanner/identifier, the cleaners and the meter registry.
- A `test-server` flag swaps the real connection for an in-process `TestWorkflowEnvironment`, used by the tests below and never shipped (the starter's embedded `temporal-testing` is excluded from the runtime artifact).

## Diagram — who issues what

```mermaid
sequenceDiagram
    autonumber
    participant SS as SyncService<br/>(WorkflowClient, @Service)
    participant SW as SyncWorkflow<br/>(deterministic)
    participant CW as ConnectionScanWorkflow<br/>(child, deterministic)
    participant IW as IdentificationWorkflow<br/>(child, deterministic)
    participant BI as ActivityBoundaryInterceptor<br/>(worker interceptor)
    participant IA as InventoryOperations<br/>(activity bean · I/O)
    participant DA as IdentificationOperations<br/>(activity bean · I/O)

    SS->>SW: WorkflowClient.start(sync, command)
    Note over SW: all Workflow.* only —<br/>no clock / IO / random
    SW->>IA: allocateEpoch()  (via BI)
    IA-->>SW: epoch
    SW->>SW: upsertMemo(syncEpoch)
    loop each concurrency batch
        SW->>CW: Async.function(child::scan) ×N
        CW->>IA: initialize → scan(heartbeat) → close
        Note over BI,IA: every activity passes through BI:<br/>timer + redacted log + ApplicationFailure
        Note over CW,IA: close() runs in a<br/>detached cancellation scope
        CW-->>SW: ScanScope echoed back (Promise.get)
    end
    Note over SW: every scan child joined before any identification starts
    loop each scanned connection
        SW->>IW: identify(batch)  (child)
        IW->>DA: select → windowed Async identify → recordFailure
        IW->>IW: continueAsNew when history large
        IW-->>SW: IdentificationSummary
    end
    SW-->>SS: IdentificationSummary (via getResult)
```

Arrows into `IA`/`DA` are the only I/O; everything inside `SW`/`CW`/`IW` is replayable orchestration,
and every one of those arrows is wrapped by `ActivityBoundaryInterceptor`.
`ConnectionScanWorkflow.scan` returns the same `ScanScope` it was given — the child echoes it back so
the parent drives identification over exactly the connections that scanned. The activity beans run on
the worker's **virtual-thread** activity executor (`using-virtual-threads-on-activity-worker: true`).
`InventoryOperations` / `IdentificationOperations` / `MaintenanceOperations` are the `@ActivityInterface`s
the workflows stub; their implementing `@Component` beans — `inventoryActivities` /
`identificationActivities` / `maintenanceActivities` — are the names listed under `activity-beans`.

## Timeouts & retries — what each stub bounds

The long-running stubs read their values from the policy objects (`ScanPolicy` from
`app.inventory.scan`, `IdentificationPolicy` from `app.identification`; detailed in
[T8](T8-the-scan.md) / [T9](T9-identification.md)); the control stubs hard-code short ones.

| Stub (workflow) | start-to-close | schedule-to-close | heartbeat | max attempts | cancellation |
|---|---|---|---|---|---|
| epoch / initialize / close control (`SyncWorkflow`, `ConnectionScanWorkflow`) | `45s` | — (`cleanupTimeout` 2m on `close`) | — | `5` | default |
| scan (`ConnectionScanWorkflow`) | `policy.attemptTimeout` 30m | `policy.totalTimeout` 2h | `policy.heartbeatTimeout` 60s | `policy.maxAttempts` 5 | `WAIT_CANCELLATION_COMPLETED` |
| select (`IdentificationWorkflow`) | `30s` | — | — | `5` | default |
| identify (`IdentificationWorkflow`) | `policy.attemptTimeout` 10m | `policy.totalTimeout` 30m | `policy.heartbeatTimeout` 2m | `policy.maxAttempts` 3 | `WAIT_CANCELLATION_COMPLETED` |
| purge (`MaintenanceWorkflow`) | `30s` | `2m` | — | `5` | default |

**Takeaway: long activities are time-boxed three ways (attempt, total, heartbeat) and self-check
`effectiveDeadline()` inside the activity; control and maintenance calls just need a short timeout +
a few retries.**

## The activity boundary — one interceptor, one translator

Two cross-cutting jobs — metering plus redacted logging, and raw-exception translation — are factored
out of the activities into two beans the starter wires once, so no activity implements them itself.

**`ActivityBoundaryInterceptor`** (`WorkerInterceptorBase`) wraps every activity `execute`:
- **Metrics:** a `media.library.activity` timer tagged only with `activity` (type) and `outcome`
  (`completed`/`cancelled`/`failed`). Entry/user/workflow ids are kept out of metric labels (unbounded
  cardinality) and go to logs instead.
- **Structured failure log:** on an unexpected exception it logs `failureType` (class *simple name*
  only), `workflowId`, `runId`, `activityId`, `activityType`, `attempt` — never the raw message/stack.
- **Routing:** an `ActivityCompletionException` (a cancellation) is rethrown untouched; an
  `ApplicationFailure` thrown by the activity is rethrown as-is; any other exception is logged and
  handed to the translator.
- It also hosts the `ActivityInfo.effectiveDeadline()` extension the long activities call.

**`ActivityFailureTranslator`** turns a raw exception into a sanitized `ApplicationFailure`:

| Exception | Retryable? | Why |
|---|---|---|
| (first) any injected `AiFailureClassifier` match | per classifier | model-specific verdicts live in [T9](T9-identification.md), not here |
| `RestClientResponseException` | `408`/`429` or any `5xx` (else no) | standard transient HTTP set; parses `Retry-After` into the retry delay |
| `RestClientException`, `TransientAiException`, `TransientDataAccessException`, `DataAccessResourceFailureException`, `ConnectionBusy`, `UnstableInventory`, `DebridProviderFailure` | yes | each names a transient/contended condition |
| `InterruptedException` | yes (and re-sets the interrupt flag) | cooperative interruption, safe to retry |
| anything else | **no** (`newNonRetryableFailure`) | unknown → fail fast, don't hammer |

A retryable classification becomes `newFailureWithCauseAndDelay(message, type, null, retryAfter)` — note
the **null cause**: the original exception is dropped, not chained. **Takeaway: the raw exception never
enters history — only a type string, a retryable flag, and an optional delay do, and that redaction is
enforced in exactly one place for all activities.**

## Scheduled maintenance — `MaintenanceWorkflow` / `MaintenanceActivities` / `MaintenanceScheduleRegistrar`

**The situation.** Connecting a Real-Debrid account is an OAuth device flow ([T3](T3-connect-an-account.md)):
a `real_debrid_device_authorization` row is created with an `expires_at`, and completed or cancelled
rows are removed on their own paths. A user who starts the flow and walks away leaves an **expired,
never-completed** row behind. Nothing in the request path deletes it, so without upkeep the table
accretes dead rows forever.

**The intent.** Delete `real_debrid_device_authorization` rows whose `expires_at` has passed, on a
cadence, exactly-once-enough, without any always-on scheduler thread the app has to own.

- **`ExpiredAuthorizationCleaner`** (a `fun interface` in `features/connections`) is the port:
  `deleteExpired(): Int`. Its Real-Debrid implementation is `DeviceAuthorizationRepository`, whose
  `deleteExpired` is a single `DELETE ... WHERE expires_at <= CURRENT_TIMESTAMP` (indexed by
  `real_debrid_device_authorization_expiry_idx`). The feature owns the deletion; sync only schedules it.
- **`MaintenanceActivities`** (bean `maintenanceActivities`) is the I/O boundary: it sums
  `deleteExpired()` across *all* injected cleaners and logs the count only when it removed something.
  A new provider's cleaner is swept in by just implementing the port — no change here.
- **`MaintenanceWorkflow`** is a one-line deterministic workflow: a single `purgeExpiredAuthorizations`
  activity stub (30s attempt, 2m total, 5 attempts). It carries no loop and no clock — the *cadence*
  is the schedule's job, not the workflow's.
- **`MaintenanceScheduleRegistrar`** reconciles the Temporal Schedule at startup. It is
  `@ConditionalOnProperty(spring.temporal.start-workers, matchIfMissing = true)`, so only pods that run
  workers register it. On `ApplicationReadyEvent` it `createSchedule(...)`; if the schedule already
  exists (`ScheduleAlreadyRunningException`) it `update`s the handle, rebuilding from the *existing*
  schedule and replacing only `action`/`spec`/`policy` — so a config change (a new interval) is applied
  while an operator's manual **pause/note is preserved**.

The schedule fires `MaintenanceWorkflow` on `app.sync.cleanup-interval` (5m) with
`app.sync.cleanup-jitter` (15s) and an overlap policy of **SKIP** — if a purge is somehow still
running when the next tick arrives, the tick is dropped rather than stacking a second purge. The
schedule id and workflow id are both the constant `media-library/maintenance/purge-expired-authorizations`.

**Takeaway: upkeep is a *scheduled* workflow, not a `@Scheduled` bean — the cadence, overlap and
durability live on the Temporal server, the worker fleet only declares the desired state and
reconciles it idempotently.**

## Spring starter wiring — `spring.temporal.*`

| Property / bean | Role | Note |
|---|---|---|
| `connection.target`, `namespace` | where the `WorkflowClient`/`ScheduleClient`/worker connect | `127.0.0.1:${TEMPORAL_PORT:7233}`, `default` |
| `workers[].task-queue` | the queue this worker polls | `${app.sync.task-queue}` = `inventory` |
| `workers[].workflow-classes` | deterministic workflow impls Temporal instantiates | `SyncWorkflowImpl`, `ConnectionScanWorkflowImpl`, `IdentificationWorkflowImpl`, `MaintenanceWorkflowImpl` — **no Spring DI** |
| `workers[].activity-beans` | Spring bean names registered as activities | `inventoryActivities`, `identificationActivities`, `maintenanceActivities` — DI'd |
| `virtual-threads.using-virtual-threads-on-activity-worker` | run activities on virtual threads | `true`; asserted by the wiring test |
| `start-workers` | does this pod poll + register schedules | gates `MaintenanceScheduleRegistrar` (default on) |
| `test-server.enabled` | swap the real connection for `TestWorkflowEnvironment` | test-only; starter's `temporal-testing` excluded from runtime |

The app code that touches Temporal at runtime is small: `SyncService` injects the auto-configured
`WorkflowClient` to **start** (`WorkflowClient.start`), **cancel** (pinned `workflowId`+`runId`) and
**describe/`getResult`** runs; `MaintenanceScheduleRegistrar` injects the `ScheduleClient` to reconcile
the schedule. Workflows and activities are discovered by the starter from the YAML above. **Takeaway:
worker/client/schedule lifecycle is declarative; the only imperative Temporal calls are the client ops
in `SyncService` and the one schedule reconcile.**

## Surfacing Temporal failures at HTTP — `SyncExceptionHandler`

A `@RestControllerAdvice` scoped to `SyncController` translates Temporal client exceptions into RFC-9457
`ProblemDetail`s so the browser never sees a raw gRPC error (full error catalogue is
[T10](T10-api-and-errors.md)'s):
- `WorkflowExecutionAlreadyStarted` → `409 sync-active` (a sync is already running for this user).
- `WorkflowNotFoundException` → `404 sync-not-found`, unless the gRPC cause is a `NamespaceNotFoundFailure` → `503 temporal-unavailable`.
- `TimeoutException` (the `getResult` wait) → `503`.
- `WorkflowServiceException`/`StatusRuntimeException` on a transient gRPC code → `503`; a **POST** gets `sync-operation-unconfirmed` ("inspect /api/sync/current before retrying") because the start may or may not have landed, a GET gets plain `temporal-unavailable`; anything else → `500 sync-error`.

**Takeaway: a POST whose outcome Temporal couldn't confirm is reported as *unconfirmed*, not failed —
the client must check `current` before retrying, because the workflow may already be running.**

## Example flow (concrete values)

UUIDs are real. `workflowId` is derived; child ids are built from `${workflowId}/${firstExecutionRunId}/${connectionId}`.

**Step 1 — `SyncService.start` builds the command from the DB and hands it to Temporal.** `start`
calls `inventory.scanRequests(userId, ids, policy)` ([T8](T8-the-scan.md)) to verify ownership and
capture each connection's `authorizationGeneration`, then starts the workflow. The command object is
JSON-serialized by Temporal's converter (hence the `@JsonCreator`/`@JsonProperty` on `SyncCommand` and
`ScanRequest`).

```json
{
  "workflowId": "media-library/sync/f2afdb90-1bd3-425a-aa61-ece5a5301230", // syncWorkflowId(userId)
  "runId": "f7b6bf57-151a-4db6-b13d-108a126f8554",   // firstExecutionRunId (returned as SyncStarted.runId)
  "taskQueue": "inventory",
  "command": {
    "connections": [
      { "connectionId": "476eece6-5015-4919-9021-a5e5fd2c94f5", "authorizationGeneration": "79524c06-bd5f-4bce-8d33-2d9184b2034b" }, // the T1 credential version, captured per connection for the fence
      { "connectionId": "91bfaee8-910b-4243-a0ce-734f3b3f7143", "authorizationGeneration": "79524c06-bd5f-4bce-8d33-2d9184b2034b" }
    ],
    "concurrency": 4,          // app.sync.connection-concurrency
    "identification": { "batchSize": 100, "concurrency": 4, "maxAttempts": 3 }
  }
}
```
`WorkflowIdConflictPolicy=FAIL` means a second concurrent sync for the same user is rejected (surfaced
as `409 sync-active`), not queued; `WorkflowIdReusePolicy=ALLOW_DUPLICATE` lets a *new* sync reuse the
id once the prior run closed.

**Step 2 — the workflow allocates the epoch (an activity) and records it as a memo.**

```json
{
  "activity": "allocateEpoch",            // InventoryOperations — the clock/DB live here, not in the workflow
  "result": { "epoch": 7 },
  "memo": { "syncEpoch": 7 }              // upsertMemo — searchable metadata on the execution
}
```
The epoch is minted once by the parent and passed down to every child via `ScanScope(request, epoch)`;
delayed children never mint a newer one (see the [T1](T1-data-model.md)/[T8](T8-the-scan.md) fence).

**Step 3 — children fan out per concurrency batch**, sorted by `connectionId` and chunked by
`concurrency`. Each child id is deterministic, so a replay re-targets the same child:

```json
{
  "child": "ConnectionScanWorkflow",
  "workflowId": "media-library/sync/f2afdb90-.../f7b6bf57-.../476eece6-5015-4919-9021-a5e5fd2c94f5",
  "parentClosePolicy": "REQUEST_CANCEL",     // if the parent closes, ask the child to cancel
  "cancellationType": "WAIT_CANCELLATION_COMPLETED",
  "started": "Async.function(child::scan, ScanScope(request, epoch=7))" // Promise, not a blocking call
}
```
Every child in a batch is settled (`Promise.get`) before the batch may fail — a sibling's error cancels
the others but doesn't abandon them mid-flight. `mergeFailure` prefers a `CanceledFailure` over the
earliest ordinary failure.

**Step 4 — inside a child: `initialize → scan → close`, with retry + heartbeat.** The `scan` activity
heartbeats and self-bounds on `effectiveDeadline()`; a transient failure is retried by Temporal up to
`maxAttempts`:

```json
{
  "activity": "scan",
  "attempt": 2,                       // attempt 1 threw a retryable DebridProviderFailure (translated by the boundary)
  "heartbeat": "scanning",            // keeps the attempt alive; also delivers cancellation
  "startToClose": "PT30M", "scheduleToClose": "PT2H", "heartbeatTimeout": "PT1M"
}
```
`close(scope)` runs in a **detached cancellation scope** so even a cancelled sync still revokes this
execution's write permission; if cleanup itself fails it's logged and suppressed onto the original
failure, never replacing it.

**Step 5 — identification child loops, then `continueAsNew`.** Only once every scan child has joined
does the parent start identification children — one per scanned connection, folded in sequence. For one
entry:

```json
{
  "child": "IdentificationWorkflow",
  "entryId": "1fffdfaf-704c-4698-a43d-29bdf21de71e",
  "window": "Async identify ×4",          // policy.concurrency (rolling window — T9)
  "onNonCancelFailure": "recordFailure(command)", // persisted as an outcome, loop continues
  "continueAsNew": "when Workflow.getInfo().isContinueAsNewSuggested" // truncates history, carries after+summary
}
```

**Step 6 — the caller reads the result.** `SyncService.current` describes the run and, only if
`COMPLETED`, pins the exact `runId` and calls `getResult(..., IdentificationSummary::class.java)` with
`app.sync.result-timeout` (5s) — so a newer manual sync can't change which result is read, and a slow
read becomes a `503` rather than a hang.

**Step 7 (independent) — the maintenance schedule fires.** Every 5m (±15s jitter) the Temporal
Schedule starts `MaintenanceWorkflow`, which runs the one purge activity:

```json
{
  "schedule": "media-library/maintenance/purge-expired-authorizations",
  "overlap": "SKIP",
  "activity": "purgeExpiredAuthorizations",
  "deleted": 1,                                       // e.g. an abandoned device-login row:
  "example_row": { "id": "2aada434-74d3-479b-a1c5-8958d59879b1", "expires_at": "2026-11-27T12:40:00Z" } // expires_at < now
}
```

## Design notes

1. **Why POJO workflows but Spring-bean activities?** Workflow instances are created and replayed by Temporal, not Spring — injecting beans (a clock, a repository) would both break determinism and tempt direct I/O. Activities are the sanctioned I/O boundary, so they're Spring `@Component`s with repositories/scanner/identifier/cleaners/metrics injected. This split is the whole thread, made concrete in the wiring: `workflow-classes` vs `activity-beans`.
2. **Why one interceptor instead of a wrapper inside each activity?** Timing, redacted failure logging and `ApplicationFailure` translation are identical for every activity and easy to get subtly wrong (leaking a raw cause into history). A single `WorkerInterceptorBase` applies them uniformly, so the activity beans stay thin and no activity can forget the redaction.
3. **Why does the translator drop the cause (`null`) on a retryable failure?** A Temporal `ApplicationFailure` is serialized into persisted history and shipped between workers. Chaining the real provider/SQL/model exception would persist private failure bodies and bind replay to that class being deserializable everywhere. A type string + retryable flag + optional delay is all Temporal needs.
4. **Why schedule maintenance through Temporal rather than Spring `@Scheduled`?** `@Scheduled` fires per-pod with no coordination, overlap control, durability, or operator pause. A Temporal Schedule is one durable server-side object with an overlap policy; the worker fleet only reconciles the desired state at startup, idempotently, and preserves a manual pause.
5. **Why reconcile the schedule by rebuilding from the existing one?** Replacing only `action`/`spec`/`policy` while keeping the server's `state` lets a config change (interval/jitter) take effect without clobbering an operator who paused the schedule for maintenance — the `MaintenanceScheduleTests` assert exactly this (pause + note survive an interval change).
6. **Why `app.sync.connection-concurrency` *and* `identification.concurrency`?** They bound two different fan-outs: how many connection-scan children run per batch, and how many entries one identification child processes at once. Both are validated to `1..16`.

## Source files (where this lives in the code)

Shas + bytes are a snapshot; these sources are committed at 03ffcfb — re-hash before trusting.

**Workflows (deterministic POJOs)**

| File | Bytes | What it holds |
|---|---|---|
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/SyncWorkflow.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/SyncWorkflow.kt) | 5348 | parent: epoch, batched child fan-out via `Async`, memo, identification fold |
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/ConnectionScanWorkflow.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/ConnectionScanWorkflow.kt) | 4058 | per-connection child: timeouts/heartbeat, detached-scope cleanup |
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/IdentificationWorkflow.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/IdentificationWorkflow.kt) | 7076 | per-connection child: rolling-window identify, `continueAsNew` ([T9](T9-identification.md)) |
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/MaintenanceWorkflow.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/MaintenanceWorkflow.kt) | 1217 | scheduled upkeep: single purge-expired-authorizations activity |

**Activities (I/O beans)**

| File | Bytes | What it holds |
|---|---|---|
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/InventoryActivities.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/InventoryActivities.kt) | 1111 | `InventoryOperations` bean; `scan` drives the scanner with `effectiveDeadline()`+heartbeat |
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/IdentificationActivities.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/IdentificationActivities.kt) | 2101 | `IdentificationOperations` bean (LLM I/O) — [T9](T9-identification.md) |
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/MaintenanceActivities.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/MaintenanceActivities.kt) | 859 | `MaintenanceOperations` bean; sums `ExpiredAuthorizationCleaner.deleteExpired()` |
| [`features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt) | 2473 | the `ExpiredAuthorizationCleaner` port (impl is `DeviceAuthorizationRepository`, [T3](T3-connect-an-account.md)) |

**Boundary, schedule, client, HTTP**

| File | Bytes | What it holds |
|---|---|---|
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityBoundaryInterceptor.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityBoundaryInterceptor.kt) | 4078 | worker interceptor: metrics + redacted log + translate; `effectiveDeadline()` |
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityFailureTranslator.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityFailureTranslator.kt) | 3529 | exception → sanitized `ApplicationFailure`; retryable verdict + `Retry-After` |
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/MaintenanceScheduleRegistrar.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/MaintenanceScheduleRegistrar.kt) | 3456 | reconciles the Temporal Schedule on `ApplicationReadyEvent` |
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/SyncService.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/SyncService.kt) | 4973 | `WorkflowClient` start/cancel/describe-getResult; builds the command |
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/SyncController.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/SyncController.kt) | 1858 | `POST /api/sync`, `/{runId}/cancel`, `GET /current` |
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/SyncResponse.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/SyncResponse.kt) | 518 | `SyncStarted` / `SyncStatus` / `SyncState` (decoupled from Temporal's wire enum) |
| [`features/sync/src/main/kotlin/vault/medialibrary/sync/SyncSettings.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/SyncSettings.kt) | 1451 | `app.sync` task-queue, concurrency, cleanup interval/jitter, result timeout |
| [`features/sync/src/main/kotlin/vault/medialibrary/web/SyncExceptionHandler.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/web/SyncExceptionHandler.kt) | 3477 | Temporal client errors → `ProblemDetail` ([T10](T10-api-and-errors.md)) |

**Config & tests**

| File | Bytes | What it holds |
|---|---|---|
| [`app/src/main/resources/application.yaml`](../../app/src/main/resources/application.yaml) | 6865 | `spring.temporal.*` workers (4 workflow-classes, 3 activity-beans) + `app.sync.*`/policies |
| [`features/sync/build.gradle.kts`](../../features/sync/build.gradle.kts) | 1125 | `temporal-spring-boot-starter 1.40.0`, `temporal-testing` excluded from runtime |
| [`app/src/test/kotlin/vault/medialibrary/TemporalConfigurationTests.kt`](../../app/src/test/kotlin/vault/medialibrary/TemporalConfigurationTests.kt) | 5617 | starter wiring: production workflows + named activities register; scan runs `initialize/scan/close` on a virtual thread |
| [`features/sync/src/test/kotlin/vault/medialibrary/sync/MaintenanceScheduleTests.kt`](../../features/sync/src/test/kotlin/vault/medialibrary/sync/MaintenanceScheduleTests.kt) | 7089 | maintenance workflow runs the purge + **replays cleanly**; registrar creates/reconciles the schedule preserving pause |

The scan business logic the inventory activity drives is [T8 — The Scan](T8-the-scan.md); the LLM
identification the identification activity drives is [T9 — Identification](T9-identification.md); the
fence/epoch/scan columns those effects guard are [T1 — Data Model](T1-data-model.md).

*(Provenance — per-file shas / tracked status — is in the frontmatter; all these sources are committed at 03ffcfb.)*
