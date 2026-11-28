---
paths_relative_to: apps/media-library/
source:
  - path: app/src/main/resources/application.yaml
    status: tracked / committed at 03ffcfb
    source_sha256: f1e0eab0b46278405f80d76c2f5fdab1df49fbc80099320acdff63432e761358
    source_bytes: 6866
  - path: features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityBoundaryInterceptor.kt
    status: tracked / committed at 03ffcfb
    source_sha256: c89b650ef29a813970778b2262954ed35af75613fef7099f357c1d8d45c8624c
    source_bytes: 4078
  - path: features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityFailureTranslator.kt
    status: tracked / committed at 03ffcfb
    source_sha256: ec56d94fc26fe9a53331830504d85026e045ca4694cc8734ce213f60e2e1c9e9
    source_bytes: 3529
  - path: features/identification/src/main/kotlin/vault/medialibrary/identification/AiFailureClassifier.kt
    status: tracked / committed at 03ffcfb
    source_sha256: dd162cca5ac4b70290e46a68e32ca047a0e97ec65537ee48f9910ff3d68cad3b
    source_bytes: 3819
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridFailure.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 1fedb57dc24a5037a61628eeeb3825a204c25a77b1c24c51acd0b7f31b58fca7
    source_bytes: 282
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationService.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 38fa722ca32f5a025ef42dce635e2fa689e1954424c10a6318d8c76daa686c3f
    source_bytes: 7635
repo_head: 03ffcfb
generated_utc: 2026-11-27T13:00:53Z
note: >
  Tracked/untracked determined with `git ls-files --error-unmatch`; this app is now split into
  Gradle modules, so every source cited here is committed at 03ffcfb. Each sha is this doc's snapshot — re-hash (`shasum -a 256 <path>`) and compare before
  trusting; a mismatch means the source moved and this doc may be stale. The discipline this lesson
  describes lives across many modules and call sites (see Source files), not one file.
---

# Thread X1 — Observability (logging)

`~7 min read.` How the app emits logs you can **search** (structured JSON, one field per fact) without **leaking** secrets or PII — now that the code is split across Gradle modules. Scope: the logging config in the `app` module's `application.yaml`, the `kotlin-logging` fluent convention that each library module carries, and the secret-safety rule every call site follows. Cross-cut thread: the same discipline recurs in device authorization (T3), reads (T6), scan (T8), identification (T9).

## Concepts first (the vocabulary this thread assumes)

**One discipline, many modules (what changed)**
- The app is a multi-module Gradle build (`platform/*`, `connectors/*`, `features/*`, `app`). Logging is no longer in one source tree: call sites live in `connectors/real-debrid`, `features/inventory`, `features/sync`, `features/identification`, `features/identity`, and `features/playback`.
- Each of those modules declares `io.github.oshai:kotlin-logging-jvm` as its **own** `implementation` dependency — the fluent API is a per-module library choice, not a shared base class.
- The **rendering** (structured JSON) is chosen once, in the `app` assembly: `app` brings `spring-boot-starter-actuator`/`-webmvc` and sets `logging.structured.format.console: logstash`. Libraries log through SLF4J; the deployable decides the wire shape. Nothing about the module split changes the output format.

**Structured logging (Boot-native)**
- Each log event is emitted as one JSON object with named fields, not a free-text line, so a log backend can index and query by field (`level:WARN AND failureType:RealDebridFailure`).
- Spring Boot renders this itself from SLF4J events; `logging.structured.format.console: logstash` selects the Logstash JSON shape. No `logstash-logback-encoder` dependency and no custom appender are in the build — the only `logstash` token anywhere is that one config line.
- *Trade-off:* console output is machine-shaped JSON rather than human-pretty, in exchange for being greppable and backend-ingestable.

**Named-key payload (the `logger.atInfo { }` convention)**
- Every log site sets a short literal `message` plus a `payload = mapOf(...)` of named key/value pairs; it never string-interpolates values into the message.
- `kotlin-logging`'s fluent builder forwards each payload entry through SLF4J's `addKeyValue`, and Boot's Logstash formatter flattens those key/value pairs to **top-level JSON fields** — so `"connectionId" to id` becomes a `connectionId` field you can filter on, with the message left constant for grouping.

**Safe boundary field**
- A value that is safe to persist in a log: an opaque id, a stage/outcome label, a count, a duration, or `failureType` (the exception's class *name*).
- These describe *what happened and to which record* without carrying the record's contents or any secret — they are the only things payloads are allowed to hold.

**`failureType` (not the exception)**
- On a caught error the payload records `error.javaClass.simpleName` — e.g. `RealDebridFailure`, `DataAccessResourceFailureException` — and nothing else from the throwable.
- An exception's message, cause chain, and suppressed causes routinely embed provider URLs, tokens, request/response bodies, prompts, or profile data; the class name alone says what *kind* of failure occurred and stays safe.

**By-construction safety (no redaction serializer here)**
- These Kotlin modules have **no redaction/scrubbing serializer**. Safety holds because call sites only ever put safe boundary fields into payloads and never pass a throwable, URL, token, credential blob, or source name as a log value.
- The repo-wide rule in `AGENTS.md` splits by language: *"Python uses the shared redaction serializer; Kotlin uses Boot structured logging and safe boundary fields."* The serializer lives in the sibling `apps/backend-python` app — not in media-library.
- *Trade-off:* no net catches a mistake, so the discipline is enforced only by review and by what the code chooses to log; adding a raw exception to a payload would silently leak.

**Trace context is added for free**
- The `app` module brings `spring-boot-starter-opentelemetry`, including Boot's tracing auto-configuration and the Micrometer/OpenTelemetry bridge. JSON lines written inside an active tracing scope carry `traceId`/`spanId`; background lines outside a scope do not. The starter supplies correlation without application code writing those fields. OTLP trace export defaults off (`management.tracing.export.otlp.enabled`, controlled by `OTEL_EXPORTER_ENABLED`), and metrics/log export are explicitly disabled. No collector is required for local correlation.

**"Private despite redaction"**
- Even with secrets kept out, logs still contain account ids, torrent/source names, and paths (`README.md`: *"Logs redact credentials/private links but still contain account names, source names and paths"*).
- So the whole log stream is treated as private data: loopback-only, never committed. Redaction is about secrets/credentials, not about making logs publishable.

**Log group (`debrid`) — grouped by package, not by module**
- `logging.group.debrid` names the debrid-flow **packages** (`authorization`, `connection`, `provider.realdebrid`, `inventory`, `sync`) as one unit, so a single level setting (`logging.level.debrid=DEBUG`) turns verbosity up or down across the whole flow at once.
- Those packages now live in *different Gradle modules* (`authorization`/`provider.realdebrid` in `connectors/real-debrid`, `inventory` in `features/inventory`, `sync` in `features/sync`), but all share the `vault.medialibrary.*` root. Logging groups by logger name (= package), so the module refactor left the group untouched.

## How a payload becomes a searchable field

```mermaid
flowchart LR
    A["call site in any module<br/>logger.atInfo { message=…; payload=mapOf(…) }"] --> B["kotlin-logging<br/>(per-module dependency)"]
    B -->|"each entry → SLF4J addKeyValue(k, v)"| C["SLF4J LoggingEvent<br/>message + key/value pairs"]
    C --> D["Boot LogstashStructuredLogFormatter<br/>(app sets logging.structured.format.console: logstash)"]
    D -->|"kv pairs flattened to top-level fields"| E["JSON line on console<br/>@timestamp, level, logger_name, message,<br/>traceId/spanId, + payload keys"]
```

The `message` stays a constant literal (good for grouping); the varying facts ride in `payload` and land as individual JSON fields. Standard fields (`@timestamp`, `@version`, `level`, `level_value`, `logger_name`, `thread_name`) are added by the formatter, trace fields by the Micrometer/OTel bridge; MDC entries and SLF4J markers, if any, flatten the same way.

## The field discipline

### Allowed in a payload — safe boundary fields
| Field kind | Example keys | Why it's safe |
|---|---|---|
| Opaque id | `attemptId`, `connectionId`, `entryId`, `userId`, `workflowId`, `runId`, `activityId`, `sourceId`, `scheduleId` | names *which* record without exposing its contents |
| Stage / outcome | `outcome`, `status`, `reason`, `activityType` | a label from a fixed vocabulary, not user data |
| Progress / shape | `page`, `entryCount`, `observed`, `epoch`, `attempt`, `count`, `connections` | counts and positions; no payload bytes |
| Duration / timing | `durationMs`, `retryAfter`, `interval` | timing only |
| Failure class | `failureType` | the exception's simple class name — never its message/cause |
| Policy knobs | `model`, `promptVersion`, `taskQueue` | config identifiers already present in `application.yaml` |

**Takeaway: a payload answers "what happened, to which record, how far, how long, what kind of failure" — never "with what contents".**

### Never logged
| Forbidden | Where it would tempt you | Instead |
|---|---|---|
| Raw exception (message/cause/suppressed) | every `catch` block | `failureType` = `error.javaClass.simpleName` |
| Provider/model response bodies & URLs | HTTP and AI error paths | the id of the call + `failureType` |
| Credentials, tokens, the encrypted blob | refresh / authorize paths | `connectionId` only |
| Prompts & model reasoning | identification | `entryId`, `model`, `promptVersion`, `reason` |
| Device/user codes, personal profile | device authorization | `attemptId` only |
| Source filename / path | reads, playback | `entryId` / `sourceId` only |

The same rule guards a second boundary: Temporal's **durable history**. Background work runs as activities (T7) that persist each failure into queryable history and replay it on retry. `ActivityFailureTranslator` (in `features/sync`) converts a caught error into an `ApplicationFailure` whose type is only `error.javaClass.simpleName`, with `null` cause and no details — so **raw provider/SQL/model exceptions never become causes or details in persisted Temporal history** either. The leak surface is closed in the log *and* in the durable record. `features/identification`'s `AiFailureClassifier` (OpenAI and Gemini variants) feeds that translator the same way: it classifies retryable vs non-retryable off the typed SDK error and carries only `type = error.javaClass.simpleName` forward, never the model's diagnostic body.

## Where it shows up (by module → thread)
| Module · call site | Thread | Representative message | Payload keys (all safe) |
|---|---|---|---|
| `connectors/real-debrid` · `DeviceAuthorizationService` | T3 | `Device authorization committed` / `Device authorization attempt failed` | `attemptId`, `durationMs` / `attemptId`, `failureType` |
| `connectors/real-debrid` · `RealDebridAccess` | T4 | `Real-Debrid credentials refreshed` / `… refresh failed` | `connectionId` / `connectionId`, `failureType` |
| `connectors/real-debrid` · `RealDebridCapabilityAdapters` / `ConnectionTorrentsService` | T6 | `Real-Debrid torrent page read` | `connectionId`, `page`, `entryCount` |
| `features/inventory` · `InventoryScanner` | T8 | `Inventory scan page stored` / `Inventory scan completed` | `connectionId`, `epoch`, `attempt`, `page`, `observed` |
| `features/inventory` · `InventoryRepository` | T8 | `Inventory page rejected because an entry is not downloaded` | `connectionId`, `epoch`, `sourceId`, `status` |
| `features/identification` · `EntryIdentifier` | T9 | `Entry left unresolved` | `entryId`, `reason`, `model`, `promptVersion` |
| `features/sync` · `IdentificationActivities` | T9 | `Entry identification finished` | `entryId`, `outcome`, `attempt` |
| `features/sync` · `ActivityBoundaryInterceptor` | T7/T8/T9 | `Activity failed` | `failureType`, `workflowId`, `runId`, `activityId`, `activityType`, `attempt` |
| `features/sync` · `SyncService` / `MaintenanceScheduleRegistrar` | T7/T8 | `Sync accepted by Temporal` / `Temporal maintenance schedule ensured` | `workflowId`, `runId`, `connections` / `scheduleId`, `interval`, `taskQueue` |
| `features/identity` · `AppOidcUserService` | T2 | `App user signed in` | `userId` |
| `features/playback` · `PlaybackService` | (playback) | `Playback links issued` / `Entry video size unavailable` | `entryId` / `entryId`, `failureType` |

**Takeaway: the shape is uniform across modules — a constant message plus ids/stages/outcomes/durations — so one query pattern works everywhere, regardless of which jar the class ships in.**

## Example (a real log line)

A successful device-authorization commit (`DeviceAuthorizationService` in `connectors/real-debrid`) as it reaches the console under the `logstash` format. Standard fields come from the formatter, `traceId`/`spanId` from the OTel bridge; `attemptId` and `durationMs` are the payload, flattened to top level.

```json
{
  "@timestamp": "2026-11-27T13:00:53.903+00:00", // added by the formatter
  "@version": "1",
  "message": "Device authorization committed",    // constant literal — groups all commits
  "logger_name": "vault.medialibrary.authorization.DeviceAuthorizationService",
  "thread_name": "http-nio-127.0.0.1-8080-exec-3",
  "level": "INFO",
  "level_value": 20000,
  "traceId": "0af7651916cd43dd8448eb211c80319c", // from micrometer-tracing-bridge-otel
  "spanId": "b7ad6b7169203331",
  "attemptId": "1175232f-657c-439d-a6f5-d2a12b9a004a", // payload → top-level field
  "durationMs": 412                                     // payload → top-level field
}
```

The same attempt failing logs at `WARN` with the throwable kept out:

```json
{
  "message": "Device authorization attempt failed", // constant literal
  "level": "WARN",
  "logger_name": "vault.medialibrary.authorization.DeviceAuthorizationService",
  "attemptId": "1175232f-657c-439d-a6f5-d2a12b9a004a",
  "failureType": "RealDebridFailure"               // class name only — no URL/token/body
}
```

And a scan page, queryable by `connectionId` + `epoch` across its pages (ids reused from T1's example rows):

```json
{
  "message": "Inventory scan page stored",
  "level": "INFO",
  "logger_name": "vault.medialibrary.inventory.InventoryScanner",
  "connectionId": "b3208542-9385-4e64-9200-3cb877e31a0a", // the service_connection
  "epoch": 1,
  "attempt": 1,
  "page": 2,
  "observed": 200                                   // running count — not the torrents themselves
}
```

## Design notes

1. **Why no custom encoder or appender?** Boot ≥ 3.4 ships structured JSON (`logstash`, `ecs`, `gelf`) as first-class config. Adding `logstash-logback-encoder` or a hand-written appender would duplicate framework behavior — the project rule is to prefer existing framework behavior over custom infrastructure. The `application.yaml` comment states it directly: *"Boot provides structured JSON directly."*
2. **Why `logstash` rather than `ecs`?** Both are Boot-native JSON formats that also emit MDC and SLF4J key/value pairs as fields; `logstash` is the chosen shape. Switching is a one-line config change (`console: ecs`), not a code change.
3. **Why class name, not exception, for failures?** A throwable's text and cause chain are the single richest source of accidental leakage (provider URLs, tokens, bodies, prompts, PII). `failureType = error.javaClass.simpleName` preserves the diagnostic signal — *which kind* of failure — at zero leak risk, and is the same string Temporal uses to classify retry vs. reject (`ActivityFailureTranslator` + `AiFailureClassifier`).
4. **Why the format lives in `app`, not in each library.** Modules log through SLF4J and depend only on `kotlin-logging`; they say nothing about rendering. The deployable (`app`) owns the single format decision and the actuator/tracing wiring. A library reused elsewhere keeps its log *content* and lets the next assembly pick the *shape* — and metric labels stay bounded (`ActivityBoundaryInterceptor` tags only `activity`/`outcome`, never ids).
5. **Why no redaction serializer in Kotlin?** Safety here is by-construction: payloads only ever receive safe boundary fields, so there is nothing to scrub. The shared redaction serializer is the Python backend's mechanism for a codebase that logs richer objects; the Kotlin side deliberately logs less instead. The cost is that the guarantee rests on review discipline, not a runtime filter.
6. **Logs are private even when "redacted".** Redaction removes credentials/links, not account names, source names, or paths — so the stream is still PII-bearing and stays loopback-only and uncommitted (`AGENTS.md`, `README.md`).

## Source files (where this lives in the code)

- **Config (format + log group + tracing):** [`app/src/main/resources/application.yaml`](../../app/src/main/resources/application.yaml) — `logging.structured.format.console: logstash`, `logging.group.debrid`, `management.tracing`.
- **Format + tracing dependencies:** `app/build.gradle.kts` — `spring-boot-starter-actuator`, `spring-boot-starter-opentelemetry` (no logstash encoder). The starter supplies the tracing bridge and OTLP libraries with Boot auto-configuration. `kotlin-logging-jvm` 8.0.7 is declared per library module.
- **Durable-record secret-safety:** [`features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityBoundaryInterceptor.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityBoundaryInterceptor.kt) (`Activity failed` log) and [`features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityFailureTranslator.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityFailureTranslator.kt) (`failureType`-only `ApplicationFailure`); [`features/identification/src/main/kotlin/vault/medialibrary/identification/AiFailureClassifier.kt`](../../features/identification/src/main/kotlin/vault/medialibrary/identification/AiFailureClassifier.kt) (typed SDK errors → class-name-only classification).
- **Representative login/connector call site:** [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationService.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationService.kt); failure type at [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridFailure.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridFailure.kt).
- **Other call sites cited above:** `features/inventory/.../InventoryScanner.kt` & `InventoryRepository.kt`; `connectors/real-debrid/.../connection/RealDebridAccess.kt`, `RealDebridCapabilityAdapters.kt`, `ConnectionTorrentsService.kt`; `features/sync/.../SyncService.kt`, `IdentificationActivities.kt`, `MaintenanceActivities.kt`, `MaintenanceScheduleRegistrar.kt`; `features/identification/.../EntryIdentifier.kt`; `features/identity/.../security/AppOidcUserService.kt`; `features/playback/.../PlaybackService.kt`.
- **Repo-wide rule:** `AGENTS.md` (logging bullet — Python-serializer vs Kotlin-by-construction split); `README.md` (logs private despite redaction).
- **Shared redaction serializer (NOT this app):** `apps/backend-python/src/real_debrid_vault/logging_config.py`.

*(Provenance — per-file sha / tracked status — is in the frontmatter; the whole module tree is currently committed at 03ffcfb.)*

**Related:** [T7 — Temporal Foundations](T7-temporal-foundations.md) defines the activity/workflow machinery behind the `Activity failed` log and `failureType`-only persisted history. [T2 — Identity & Security](T2-identity-and-security.md), [T3 — Connect an Account](T3-connect-an-account.md) and [T6 — Connections and Reads](T6-connections-and-reads.md) show this discipline in the sign-in, authorization and read paths; the scan ([T8 — The Scan](T8-the-scan.md)) and identification ([T9 — Identification](T9-identification.md)) threads reuse the same field vocabulary. Data-model ids referenced here are defined in [T1 — Data Model](T1-data-model.md). How these modules are assembled and bounded is [A1 — Module Architecture](A1-module-architecture.md); how they build is [X2 — Build & Codegen](X2-build-and-codegen.md); how the discipline is tested end-to-end is [X3 — Testing](X3-testing.md).
