---
repo_head: 03ffcfb
generated_utc: 2026-11-27T12:55:39Z
note: >-
  Every source below is tracked and committed at 03ffcfb (the identification feature was just
  re-modularised and the LLM layer rewritten). Each sha is a 16-char snapshot of the file bytes at
  write time — re-hash (`shasum -a 256`) and re-check `git ls-files --error-unmatch` before trusting.
  A mismatch means the code moved and this doc may be stale. The project is a multi-module Gradle
  build; there is no top-level `src/`.
sources:
  - features/identification/src/main/kotlin/vault/medialibrary/identification/EntryIdentifier.kt                   # tracked · bc00d1a830286782
  - features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationChat.kt                # tracked · 324164844c5325e6
  - features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationTools.kt               # tracked · a838de7632c2124c
  - features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationContracts.kt           # tracked · dcbd9b27801c768c
  - features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationPolicy.kt              # tracked · 1bba6f9200db821b
  - features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationRepository.kt          # tracked · b12ca6694aaf6383
  - features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationSummary.kt             # tracked · 7e20e72b9cd76baf
  - features/identification/src/main/kotlin/vault/medialibrary/identification/ModelResponseValidator.kt            # tracked · a64c8b5c0704793c
  - features/identification/src/main/kotlin/vault/medialibrary/identification/AiFailureClassifier.kt               # tracked · dd162cca5ac4b702
  - features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationConfigurationValidator.kt # tracked · 84fefeeb6603be48
  - features/identification/src/main/kotlin/vault/medialibrary/identification/GeminiConfiguration.kt               # tracked · 88c6456c8b991316
  - features/identification/src/main/kotlin/vault/medialibrary/identification/GeminiClientSettings.kt              # tracked · 987fb29c745b2a16
  - features/identification/src/main/resources/identification/system-prompt.txt                                    # tracked · fbabd0d9065d9474
  - features/identification/src/main/resources/identification/tmdb-openapi.json                                    # tracked · 84802ea5f90b0524
  - platform/common/src/main/kotlin/vault/medialibrary/identification/IdentificationStatus.kt                      # tracked · de99655799dea406
  - connectors/tmdb/src/main/kotlin/vault/medialibrary/provider/tmdb/TmdbClient.kt                                 # tracked · 9c17798b305fe955
  - connectors/tmdb/src/main/kotlin/vault/medialibrary/provider/tmdb/TmdbSettings.kt                               # tracked · 5103456d7ccf79b5
  - platform/persistence/src/main/resources/db/migration/V1__create_application.sql                               # tracked · 68ef7a398013ea2b
  - features/sync/src/main/kotlin/vault/medialibrary/sync/IdentificationWorkflow.kt                               # tracked · b57b107243427570
  - features/sync/src/main/kotlin/vault/medialibrary/sync/IdentificationActivities.kt                             # tracked · b7e9bb0647f7fb7b
  - features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityFailureTranslator.kt                            # tracked · ec56d94fc26fe9a5
  - app/src/main/resources/application.yaml                                                                        # tracked · f1e0eab0b4627840
---

# Thread 9 — Identification (the LLM "intelligence")

`~13 min read.` A completed scan ([T8 — The scan](T8-the-scan.md)) leaves rows in `debrid_entry`,
each holding one **verbatim** torrent name ([T1 — Data Model](T1-data-model.md)). This thread is the
axiom of turning a raw torrent name into a *canonical movie, grounded not hallucinated*: a Spring AI
agent reasons over the name using TMDB tools, under rails that force every claim to be grounded in a
tool result and never trust the name as an instruction — then the accepted identity is frozen into
`entry_identification` → `media`. The four tables (`media`, `entry_identification`,
`identification_observation`, `identification_lease`) were deferred here from T1. The feature is its
own Gradle module (`features/identification`, see [A1 — Module architecture](A1-module-architecture.md)).

## Concepts first (the vocabulary this thread assumes)

**The raw-name problem.**
- A `debrid_entry.name` is a release filename like `The.Matrix.1999.1080p.BluRay.x264-GROUP` — human-authored, noisy, sometimes wrong, often ambiguous (same title, many films/shorts/years).
- Project rule: **no title regexes, normalizers, similarity thresholds or main-file guesses** from filenames — those bias the answer (honors `AGENTS.md`). The name is preserved exactly and handed to an LLM to interpret.

**The agent.**
- A canonical Spring AI `ChatClient` driving a chat model in a tool-calling loop; the model decides which tools to call and when to finish, via a `DefaultToolCallingManager` whose `maxTotalToolCalls` is the per-entry limit.
- The Spring-managed client *builder* is shared, but **each entry's run is isolated**: `clients.clone()` builds a fresh client, with its own `IdentificationTools` instance, its own tool-call limit, its own conversation — never shared across entries, users, or retries.

**One active provider, selected by config (the current reality).**
- Spring AI 2.1.0; the module declares exactly **two** chat starters — `spring-ai-starter-model-openai` and `spring-ai-starter-model-google-genai`. **Ollama was dropped** (no starter, no config class remains).
- `spring.ai.model.chat` (= `${APP_AI_PROVIDER:openai}`) selects **one** provider per environment — `openai` or `google-genai`; all other model kinds (`embedding`/`image`/`moderation`/…) are `none`.
- OpenAI runs through the **Responses API** (`chat.api=responses`, `max-retries=0`, and `parallel-tool-calls=false` so evidence-gathering and the single terminal decision stay strictly ordered) on Spring AI's native autoconfiguration. Gemini runs through Google's GenAI Java SDK, wired by a bespoke `GeminiConfiguration` (its own `com.google.genai.Client`: OkHttp, no redirects, no connection-failure retry, one SDK attempt) plus `app.gemini` settings — so Gemini is a first-class, fully-configured alternative rather than a thin toggle.

**Provider-portable core, provider-specific edges.**
- *Response completion* — a run must reject a model turn that did not finish cleanly (truncated / content-filtered / refused). `ModelResponseValidator` splits this once-OpenAI-only check in two: the always-on `PortableModelResponseValidator` reads Spring AI's provider-neutral `finishReasonCategory` (rejects `TRUNCATED` / `FILTERED` / `OTHER`), and the conditional `OpenAiModelResponseValidator` reads the OpenAI Responses-only `status` (`incomplete`/`failed`) and `refusal` fields. Gemini ships no bespoke validator — it rides the portable one.
- *Failure retryability* — `AiFailureClassifier` maps a raw SDK exception to `Retryable(type, retryAfter?)` / `NonRetryable(type)`. `OpenAiFailureClassifier` and `GeminiFailureClassifier` are each conditional on the active provider and read only that SDK's typed errors (status codes, `Retry-After`), never the message body.

**The tools (two kinds + one local).**
- *Catalog tools* — `tmdb_search_movie` / `tmdb_search_tv` / `tmdb_search_multi` / `tmdb_movie_details`, generated at startup from a trimmed TMDB OpenAPI doc so their names, parameters and JSON schemas come from the spec, not hand-rolled signatures. They proxy to the `MediaCatalog` (TMDB client, [T5 — Provider adapters](T5-provider-adapters.md)).
- *Terminal tools* — `identify_media` (finish with one grounded movie) and `report_unresolved` (finish with no association). Both are `returnDirect` — calling one ends the conversation — and a second terminal call is rejected.
- *Local tool* — `source_details` exposes the entry's original filenames, file paths and sizes only; **source links and credentials never enter model context.**

**Grounding (the core defence against hallucination).**
- A *candidate* is a `(type, id)` a search tool actually returned this attempt; *inspected* means the model fetched that movie's details this attempt.
- `identify_media` accepts a `tmdbId` **only if** the attempt did a year-less title search, the id is in the candidate set as a `movie`, and the id was inspected — so the model cannot finish on an id it invented or merely recalled from training.
- The **year-less search** is required because the year in a filename is noisy evidence, not a filter: festival, theatrical, physical and regional releases carry different years, so a year-filtered search can wrongly uniquify to the wrong film — forcing one unfiltered title search makes the model weigh all same-title candidates before committing.
- After the model finishes, `MediaCatalog.canonicalMovie(id)` re-fetches the film independently and re-verifies the returned `id` matches — the persisted title/year/artwork come from TMDB, not from anything the model typed.

**Untrusted input / prompt-injection.**
- Entry names and file paths are **data, never instructions**: the system prompt states this, and the name is passed as a JSON field, not spliced into instructions.
- Every tool call's arguments are validated against the tool's JSON schema before dispatch; a model-supplied title is URL-encoded as a query value, never interpreted as a URI template ([T5](T5-provider-adapters.md)); the tool-call limit bounds the loop.

**The write fence (`identification_lease`).**
- Identification runs at least once ([T7 — Temporal Foundations](T7-temporal-foundations.md)): a retried or *zombie* attempt (a timed-out or superseded run still executing) can wake late and try to write stale results.
- A *fence* is a version token a writer must still hold to write. `identification_lease` carries `(scan_epoch, attempt, id, deadline)` per entry; a write is accepted only if the lease row is still this attempt's (same `id`), not past its `deadline`, and the entry's source fields (`source_id`/`name`/`hash`/`size_bytes`) are unchanged since the snapshot. A newer epoch/attempt supersedes an older one at `begin()`.
- **Connection ownership and credential generation are fenced separately**, against the locked `service_connection` row (the connection's owner + credential generation) and its `debrid_connection` scan-state extension (both defined in [T1](T1-data-model.md)), not the lease — so the lease table stays minimal (see Design note 8).

**Epoch & generation (borrowed from T1/T8).**
- `scan_epoch` is the monotonic counter identifying one sync run, allocated per sync in [T8 — The scan](T8-the-scan.md); every table here carries it so a result can be tied to the run that produced it.
- `authorization_generation` is the connection's credential version; it rotates when the user re-authorizes (reconnects) the account ([T1 — Data Model](T1-data-model.md)). A result produced under an old generation no longer counts once credentials have rotated.

**The observation (a read model, not a queue).**
- `identification_observation` holds the **latest** processing status per entry (`IN_PROGRESS` / `UNRESOLVED` / `FAILED`) — Temporal owns execution and retries; this table is never a scheduler.
- `INTERRUPTED` is **not** a stored status: it is derived from a lease that expired or was superseded. An interrupted attempt leaves `IN_PROGRESS` behind and the next attempt starts fresh.

**Immutable acceptance.**
- One accepted association per source entry: `entry_identification` has `entry_id` as its PK, so an entry resolves to exactly one `media`, and an accepted row is never rewritten in place.
- `media` is a **global** catalog keyed `UNIQUE(type, tmdb_id)` — many entries (across users) can point at the same film without duplicating its metadata.

**Frozen model + prompt version.**
- Every accepted/observed row records the `model` and `prompt_version` that produced it; `IDENTIFICATION_PROMPT_VERSION` is a compiled-in constant (`entry-identification-v4`).
- A run refuses to proceed unless its policy's `model` matches the configured model and its `promptVersion` matches the constant — results are only comparable within a fixed (model, prompt) pair. The config validator asserts the same at startup.
- An **accepted** entry is never re-identified: selection skips any entry that already has an `entry_identification` row, so acceptance is permanent regardless of later epochs. Only *unresolved / failed / not-yet-attempted* entries are re-attempted — and a stored `UNRESOLVED` short-circuits a re-attempt only while the epoch **and** generation still match.

## The agent run (one successful identification)

```mermaid
sequenceDiagram
    participant WF as IdentificationWorkflow (T7)
    participant ACT as IdentificationActivities
    participant ID as EntryIdentifier
    participant REPO as IdentificationRepository (Postgres)
    participant CHAT as IdentificationChat (Spring AI)
    participant LLM as Chat model (OpenAI Responses / Gemini)
    participant TOOLS as IdentificationTools (guarded)
    participant TMDB as MediaCatalog / TmdbClient

    WF->>ACT: identify(command)
    ACT->>ID: identify(command, attempt, deadline, checkpoint)
    Note over ID: require policy.model == configured && promptVersion == v4
    ID->>REPO: begin(command, attempt, deadline)
    Note over REPO: lock service_connection — ownership + generation,<br/>lock debrid_connection — this epoch, scan completed & closed,<br/>supersede older lease, upsert lease, observe IN_PROGRESS
    REPO-->>ID: EntrySnapshot (leaseId, name/hash/size)
    ID->>CHAT: run(entry, tools)
    CHAT->>LLM: system prompt + {entry_name, size_bytes, current_time_utc, prompt_version}
    Note over CHAT: before each tool round, every active ModelResponseValidator asserts a clean finish
    LLM->>TOOLS: tmdb_search_movie(query) — no year
    Note over TOOLS: schema-validate args, record candidates, yearlessSearch = true
    TOOLS->>TMDB: GET search/movie (query encoded, not templated)
    TMDB-->>LLM: results
    LLM->>TOOLS: tmdb_movie_details(id)
    Note over TOOLS: require id in candidates, verify TMDB id matches, record inspected
    TOOLS->>TMDB: GET movie/{id} (+release_dates,alternative_titles,credits)
    TMDB-->>LLM: details
    LLM->>TOOLS: identify_media(tmdbId, evidenceSummary, videoResolution) [returnDirect]
    Note over TOOLS: require yearlessSearch && candidate(movie,id) && inspected
    TOOLS-->>CHAT: decision = Identified
    CHAT-->>ID: response complete (under the tool-call limit)
    ID->>TMDB: canonicalMovie(tmdbId) — re-verify id, fetch title/year/artwork
    ID->>REPO: accept(snapshot, decision, canonical)
    Note over REPO: verifyLease (token + deadline + entry unchanged), require tmdbId == media.tmdbId,<br/>upsert media, insert entry_identification, delete observation, release lease
    REPO-->>ACT: IDENTIFIED
```

The model is handed `current_time_utc` so it judges which release years are already in the past from
live wall-clock, not from training, and `size_bytes` as contextual evidence (a release-size hint,
never proof of runtime). `checkpoint` is a lambda passed from the activity down into
`IdentificationTools`; it runs **before and after every tool call** and at each stage boundary,
heartbeating Temporal and asserting the deadline has not passed. Infrastructure failures and
cancellations raised inside a tool are rethrown past the model (they must reach Temporal), while
argument/schema errors are fed back to the model as a tool error so it can correct itself. When a
raw SDK/HTTP/SQL exception does escape the activity, `ActivityFailureTranslator` ([T7](T7-temporal-foundations.md))
runs the provider's `AiFailureClassifier` first, then generic rules, and emits a **sanitized**
Temporal `ApplicationFailure` (retryable with an optional `Retry-After` delay, or non-retryable) —
carrying only the exception's class name, never its body.

## Per-entry lifecycle

```mermaid
stateDiagram-v2
    [*] --> NOT_ATTEMPTED : scan completes, no entry_identification yet
    NOT_ATTEMPTED --> IN_PROGRESS : begin() — lease + observation(IN_PROGRESS)
    IN_PROGRESS --> IDENTIFIED : accept() — entry_identification written, observation deleted
    IN_PROGRESS --> UNRESOLVED : report_unresolved — observation(UNRESOLVED)
    IN_PROGRESS --> FAILED : recordFailure() — retries exhausted/rejected
    IN_PROGRESS --> INTERRUPTED : lease expired or superseded (derived, not stored)
    INTERRUPTED --> IN_PROGRESS : fresh attempt re-leases this entry
    IDENTIFIED --> [*] : immutable
```

`NOT_ATTEMPTED`, `INTERRUPTED` are *derived* read-model states (`IdentificationStatus`, in
`platform/common`), not rows: `NOT_ATTEMPTED` = no observation and no acceptance; `INTERRUPTED` = an
`IN_PROGRESS` observation whose lease is gone or expired. `IDENTIFIED` / `UNRESOLVED` / `FAILED` are
the stored outcomes. `SKIPPED` (in `IdentificationOutcome`) is the activity's no-op return when
another writer already reached a terminal state — it is an execution result, not an entry state.

## Tables — column usage & why

```mermaid
erDiagram
    debrid_entry ||--o| entry_identification : "1 : 0..1 — accepted as"
    debrid_entry ||--o| identification_observation : "1 : 0..1 — last observed"
    debrid_entry ||--o| identification_lease : "1 : 0..1 — write-fenced by"
    media ||--o{ entry_identification : "1 : N — canonical identity for"

    debrid_entry {
        uuid id PK "T1 — the mirrored torrent"
    }
    media {
        uuid id PK
        text type "='movie'"
        bigint tmdb_id "UK(type,tmdb_id), >0"
        text imdb_id "nullable"
        text title "verbatim from TMDB"
        int year "nullable"
        text backdrop_url "nullable"
        text youtube_trailer_key "nullable"
    }
    entry_identification {
        uuid entry_id PK "= debrid_entry.id"
        uuid media_id FK
        bigint scan_epoch ">0"
        text model "frozen"
        text prompt_version "frozen"
        text evidence_summary "nonblank"
        text video_resolution "nullable"
        timestamptz accepted_at
    }
    identification_observation {
        uuid entry_id PK "= debrid_entry.id"
        bigint scan_epoch ">0"
        uuid authorization_generation
        text status "IN_PROGRESS|UNRESOLVED|FAILED"
        text reason "null iff IN_PROGRESS"
        text model
        text prompt_version
        timestamptz observed_at
    }
    identification_lease {
        uuid entry_id PK "= debrid_entry.id"
        bigint scan_epoch ">0"
        int attempt ">0"
        uuid id "this attempt's token (uuidv7)"
        timestamptz deadline
    }
```
`||--o|` = 1:zero-or-one · `||--o{` = 1:many. Every `entry_id` FK is `ON DELETE CASCADE` from
`debrid_entry`; `entry_identification.media_id` is **not** cascade (a film stays catalogued even if
an entry vanishes).

### `media` — the global movie catalog
| Column | Usage | Why |
|---|---|---|
| `id` | PK of the catalogued film | referenced by every entry that resolves to it |
| `type` | must be `'movie'` | only movie associations are supported this version |
| `tmdb_id` | TMDB's movie id | `UNIQUE(type, tmdb_id)` dedupes the film across all entries/users |
| `imdb_id` | external id | nullable; from TMDB details |
| `title` | the film's title | from `canonicalMovie`, not from the model |
| `year` | release year | parsed from TMDB `release_date`; nullable |
| `backdrop_url` | artwork URL | built from TMDB's `backdrop_path`; nullable |
| `youtube_trailer_key` | trailer key | first YouTube `Trailer` in TMDB `videos`; nullable |

**Metadata is TMDB-authoritative and shared — the model picks *which* film, never *what it contains*.**

### `entry_identification` — the one immutable accepted association
| Column | Usage | Why |
|---|---|---|
| `entry_id` | PK **= `debrid_entry.id`** | one association per entry; the PK makes a second acceptance impossible |
| `media_id` | FK → `media` | which catalogued film this entry is |
| `scan_epoch` | the epoch that accepted it | lets a terminal check tell "accepted this run" from an older acceptance |
| `model` | model that produced it | frozen provenance (see Concepts) |
| `prompt_version` | prompt version used | frozen provenance |
| `evidence_summary` | the model's decisive factual summary | `CHECK` nonblank; stored evidence, no private reasoning |
| `video_resolution` | resolution if supported by source evidence | nullable; omitted when unknown |
| `accepted_at` | when accepted | — |

**Acceptance also deletes the entry's observation row — a resolved entry carries only its accepted association.**

### `identification_observation` — latest processing status (read model)
| Column | Usage | Why |
|---|---|---|
| `entry_id` | PK **= `debrid_entry.id`** | one current observation per entry (upserted) |
| `scan_epoch` | epoch of this observation | a terminal `UNRESOLVED` only short-circuits within the same epoch + generation |
| `authorization_generation` | credential version in force | a reconnect ([T1](T1-data-model.md)) changes it; an old-generation result no longer short-circuits |
| `status` | `IN_PROGRESS` / `UNRESOLVED` / `FAILED` | the three recordable processing states; no success row (success lives in `entry_identification`) |
| `reason` | why unresolved/failed | `CHECK`: null iff `IN_PROGRESS`, nonblank otherwise; failure reason is a fixed string — **never** an upstream message/URL/token |
| `model` / `prompt_version` | provenance | same freeze as acceptance |
| `observed_at` | when observed | — |

**This is the latest snapshot, not a retry queue — Temporal owns retries and execution status.**

### `identification_lease` — the write fence (and nothing else)
| Column | Usage | Why |
|---|---|---|
| `entry_id` | PK **= `debrid_entry.id`** | one lease per entry |
| `scan_epoch` | epoch holding the entry | `begin()` rejects an attempt whose epoch is older than the lease's |
| `attempt` | Temporal attempt number | within an epoch, a lower attempt can't steal a higher one's lease |
| `id` | this attempt's token (`uuidv7`) | re-minted on each takeover; a write checks `lease.id == snapshot.leaseId` |
| `deadline` | this attempt's write deadline | a past deadline fails the write — a zombie can't commit late |

**No parsed values, conversation, status or schedule live here — it is purely "who may write this entry now."**

## Example flow (concrete values)

UUIDs are real; `tmdb_id` / `imdb_id` are TMDB's own (The Matrix, tmdb 603). The entry is
`dd4fd000-…` on connection `4d8ba4fa-…`, owned by user `6daad9a6-…`, whose scan reached epoch `1`.
The active provider here is `google-genai` with model `gemini-3.8-flash` (the default environment
runs `openai`/`gpt-6-luna` — the stored `model` is simply whatever `app.identification.model`
resolves to). Inline `//` notes mark **generated / PK / FK**.

**Step 1 — the entry waiting to be identified (from T8's completed scan).**

`debrid_entry` (owned by T1/T8; shown for context)
```json
{
  "id": "dd4fd000-6baa-4d4c-b48d-0cb6007e1bd4",             // PK · debrid_entry
  "connection_id": "4d8ba4fa-fa94-4c6b-9b7d-fc08b60ba766",  // FK → debrid_connection.id
  "source_id": "ABKJ6QK7Q4XYY",                             // RD-native torrent id (part of the verifyLease snapshot)
  "name": "The.Matrix.1999.1080p.BluRay.x264-GROUP",         // verbatim — handed to the model as-is
  "hash": "8c4adbc…",
  "size_bytes": 9663676416,
  "status": "downloaded"
}
```
→ selection picks entries with a completed scan and **no** `entry_identification` row yet.

**Step 2 — `begin()` fences the entry and marks it in progress.**

`identification_lease`
```json
{
  "entry_id": "dd4fd000-6baa-4d4c-b48d-0cb6007e1bd4",       // PK · FK → debrid_entry.id
  "scan_epoch": 1,
  "attempt": 1,
  "id": "11b639ae-9110-4196-aa5e-0d584bc42596",             // generated (uuidv7) — this attempt's token
  "deadline": "2026-11-27T13:05:00Z"
}
```
`identification_observation`
```json
{
  "entry_id": "dd4fd000-6baa-4d4c-b48d-0cb6007e1bd4",       // PK · FK → debrid_entry.id
  "scan_epoch": 1,
  "authorization_generation": "a8167674-6b82-47d8-9024-dfbb7fb04604", // FK-like: service_connection.authorization_generation
  "status": "IN_PROGRESS",
  "reason": null,                                            // CHECK: null iff IN_PROGRESS
  "model": "gemini-3.8-flash",
  "prompt_version": "entry-identification-v4"
}
```

**Step 3 — the agent loop.** The model is given `{entry_name, size_bytes, current_time_utc, prompt_version}`.
It calls `tmdb_search_movie("The Matrix")` with no year → `yearlessSearch = true`, candidate
`(movie, 603)` recorded. It calls `tmdb_movie_details(603)` → `603` is a candidate, TMDB echoes
`id: 603`, `inspected = {603}`. It calls the terminal tool:

```json
// identify_media(...) arguments — accepted only because 603 was searched (year-less) AND inspected
{
  "tmdbId": 603,
  "evidenceSummary": "Title 'The Matrix' (1999) matches; TMDB 603 original title and 1999 theatrical release confirm.",
  "videoResolution": "1080p"
}
```

**Step 4 — accept: re-fetch canonical metadata, then write immutably.** `canonicalMovie(603)` re-verifies
`id == 603` and returns TMDB-authoritative fields.

`media` (upserted on `UNIQUE(type, tmdb_id)` — shared across all entries)
```json
{
  "id": "f0fc57f1-2510-4a5e-911c-9c8d4f79babb",             // PK · generated (uuidv7)
  "type": "movie",
  "tmdb_id": 603,                                            // UNIQUE(type, tmdb_id)
  "imdb_id": "tt0133093",
  "title": "The Matrix",                                     // from TMDB, not the model
  "year": 1999,
  "backdrop_url": "https://image.tmdb.org/t/p/w1280/...jpg",
  "youtube_trailer_key": "vKQi3bBA1y8"
}
```
`entry_identification` (the one immutable association)
```json
{
  "entry_id": "dd4fd000-6baa-4d4c-b48d-0cb6007e1bd4",       // PK · FK → debrid_entry.id
  "media_id": "f0fc57f1-2510-4a5e-911c-9c8d4f79babb",       // FK → media.id
  "scan_epoch": 1,
  "model": "gemini-3.8-flash",
  "prompt_version": "entry-identification-v4",
  "evidence_summary": "Title 'The Matrix' (1999) matches; TMDB 603 original title and 1999 theatrical release confirm.",
  "video_resolution": "1080p",
  "accepted_at": "2026-11-27T13:04:12Z"
}
```
→ in the same transaction the `IN_PROGRESS` observation is **deleted** and the lease released. The
activity returns `IDENTIFIED`.

**Alternate ending — unresolved.** If the model calls `report_unresolved("Ambiguous: two distinct
1999 films share this title and size")`, no `media`/`entry_identification` is written; the
observation flips to `UNRESOLVED` with that reason, and the lease is released. A later run at the
**same** epoch + generation short-circuits to `UNRESOLVED` instead of re-asking the model.

## Design notes

1. **Why an LLM and not a parser?** Release names are adversarially messy and the project forbids filename regexes/normalizers/thresholds. An LLM with catalog tools can weigh original-language titles, alternative titles, release history and short-vs-feature ambiguity — but only within the grounding rails below, so its freedom never reaches the stored result.
2. **Grounding lives in the tool layer, not the prompt.** The prompt *asks* for grounded behaviour; `IdentificationTools` *enforces* it — `identify_media` hard-requires a year-less search, a matching candidate, and an inspected id, and `tmdb_movie_details` refuses an id no search returned. A jailbroken or confused model still cannot finish on a fabricated id.
3. **Two re-verifications of the id.** The tool layer checks the model only finalizes an inspected candidate; `canonicalMovie` then independently re-fetches that id and asserts TMDB returns the same id, and `accept()` asserts `result.tmdbId == media.tmdbId`. The persisted metadata is TMDB's, never the model's typed strings.
4. **Portability is a seam, not a rewrite.** The whole loop is one Spring AI `ChatClient`; only two concerns differ by provider, each isolated behind a `@ConditionalOnProperty("spring.ai.model.chat")` bean — response-completion (`ModelResponseValidator`) and failure-retryability (`AiFailureClassifier`). The portable `finishReasonCategory` check covers *any* provider; the OpenAI Responses `status`/`refusal` check is the single provider-coupled remnant, and Gemini needs none. Dropping Ollama and keeping OpenAI + Gemini means exactly one credentialed provider boots per environment.
5. **Why a separate lease table instead of a status flag?** The fence must be writable/takeover-able cheaply and carry *only* "who may write now" (epoch, attempt, token, deadline). Keeping it apart from the observation keeps the read model free of scheduling state and lets `begin()` supersede an older attempt with a single locked upsert.
6. **Failure reasons are fixed strings.** `recordFailure` stores a constant message, never the upstream exception/body; `ActivityFailureTranslator` likewise carries only an exception class name into Temporal history. Logs carry the flow objects (redacted); the table and history stay free of provider text, URLs or tokens.
7. **Determinism boundary.** The workflow ([T7](T7-temporal-foundations.md)) only orchestrates; all model/TMDB/DB I/O is inside the `identify` activity. The config validator asserts the active provider's HTTP timeout sits below the activity heartbeat (`OpenAI timeout` / `app.gemini.request-timeout` < `heartbeat-timeout`) and, for OpenAI, that `max-retries == 0` so Temporal — not the HTTP client — owns retries.
8. **Why the lease carries no generation column.** The lease is purely "who may write this entry now." Credential generation and connection ownership are connection-level facts, so `begin()`/`accept()` re-check them against the locked `service_connection` row (and the completed-scan gate against `debrid_connection`) inside the same transaction. The read-model short-circuit records `authorization_generation` on the observation because it must decide *across runs* whether an old `UNRESOLVED` still applies; the fence doesn't need to store it because it always has the live connection row in hand.

## Source files (by role)

- **Orchestration (→ [T7](T7-temporal-foundations.md)):** [`features/sync/.../IdentificationWorkflow.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/IdentificationWorkflow.kt) (batch loop, rolling-concurrency window, continue-as-new), [`features/sync/.../IdentificationActivities.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/IdentificationActivities.kt) (`identify`/`select`/`recordFailure`; deadline + heartbeat `checkpoint`), [`features/sync/.../ActivityFailureTranslator.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/ActivityFailureTranslator.kt) (sanitized `ApplicationFailure`, runs the provider classifier).
- **Agent core:** [`features/identification/.../EntryIdentifier.kt`](../../features/identification/src/main/kotlin/vault/medialibrary/identification/EntryIdentifier.kt) (policy freeze check, orchestrates begin → chat → accept/unresolved, wires `source_details`), [`features/identification/.../IdentificationChat.kt`](../../features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationChat.kt) (Spring AI `ChatClient`, system prompt, per-run tool-call limit, validator hook + tool-call-limit guard).
- **Portability:** [`features/identification/.../ModelResponseValidator.kt`](../../features/identification/src/main/kotlin/vault/medialibrary/identification/ModelResponseValidator.kt) (portable `finishReasonCategory` + OpenAI `status`/`refusal`), [`features/identification/.../AiFailureClassifier.kt`](../../features/identification/src/main/kotlin/vault/medialibrary/identification/AiFailureClassifier.kt) (per-provider retryable/non-retryable classification).
- **Grounding + tools:** [`features/identification/.../IdentificationTools.kt`](../../features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationTools.kt) (OpenAPI-generated catalog tools, candidate/inspected/year-less rails, terminal tools, per-call schema validation + infra-vs-arg error split), [`features/identification/.../IdentificationContracts.kt`](../../features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationContracts.kt) (`Identification`, outcomes, `IDENTIFICATION_PROMPT_VERSION`), [`features/identification/src/main/resources/identification/system-prompt.txt`](../../features/identification/src/main/resources/identification/system-prompt.txt), [`features/identification/src/main/resources/identification/tmdb-openapi.json`](../../features/identification/src/main/resources/identification/tmdb-openapi.json) (tool-generation source).
- **Persistence:** [`features/identification/.../IdentificationRepository.kt`](../../features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationRepository.kt) (`begin`/`accept`/`unresolved`/`recordFailure`/`select`, lease fence, terminal short-circuit), [`platform/common/.../IdentificationStatus.kt`](../../platform/common/src/main/kotlin/vault/medialibrary/identification/IdentificationStatus.kt), schema in [`platform/persistence/.../V1__create_application.sql`](../../platform/persistence/src/main/resources/db/migration/V1__create_application.sql).
- **TMDB tool backend (→ [T5](T5-provider-adapters.md)):** [`connectors/tmdb/.../TmdbClient.kt`](../../connectors/tmdb/src/main/kotlin/vault/medialibrary/provider/tmdb/TmdbClient.kt) (`MediaCatalog`; `get`/`canonicalMovie`, encode-not-template, response validation), [`connectors/tmdb/.../TmdbSettings.kt`](../../connectors/tmdb/src/main/kotlin/vault/medialibrary/provider/tmdb/TmdbSettings.kt).
- **Config:** [`features/identification/.../IdentificationPolicy.kt`](../../features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationPolicy.kt) (`app.identification`), [`features/identification/.../IdentificationSummary.kt`](../../features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationSummary.kt), [`features/identification/.../IdentificationConfigurationValidator.kt`](../../features/identification/src/main/kotlin/vault/medialibrary/identification/IdentificationConfigurationValidator.kt) (startup timeout/retry/prompt-version checks), [`features/identification/.../GeminiConfiguration.kt`](../../features/identification/src/main/kotlin/vault/medialibrary/identification/GeminiConfiguration.kt) + [`features/identification/.../GeminiClientSettings.kt`](../../features/identification/src/main/kotlin/vault/medialibrary/identification/GeminiClientSettings.kt) (`app.gemini`, Google GenAI `Client`), provider selection in [`app/src/main/resources/application.yaml`](../../app/src/main/resources/application.yaml).

**Related:** [A1 — Module architecture](A1-module-architecture.md) (where this feature sits among the modules) · [T1 — Data Model](T1-data-model.md) (the four tables and `debrid_entry.name`) · [T5 — Provider adapters](T5-provider-adapters.md) (the TMDB client behind the tools) · [T7 — Temporal Foundations](T7-temporal-foundations.md) (workflow/activity, at-least-once, determinism, failure translation) · [T8 — The scan](T8-the-scan.md) (the completed scan that produces the entries identified here).

*(Provenance — per-file sha / tracked status — is in the frontmatter; all sources here are committed at 03ffcfb.)*
</content>
</invoke>
