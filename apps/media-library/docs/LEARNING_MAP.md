# Learning Map — start here

The lessons cite specific revisions of the source files. Some paths and names have changed since those revisions. Use the [current implementation map](ARCHITECTURE.md#implementation-map-and-review-order) to locate their equivalents and the [naming conventions](ARCHITECTURE.md#naming-and-ownership) to interpret the current code.

> **What this is:** a teacher's syllabus for understanding this codebase from the ground up, built
> for Socratic/axiomatic learning — start from base layers that carry *no* prior baggage, then stack.
> Each **thread** is as isolated as possible and lists its prerequisites, so you never have to
> understand five things at once. We'll walk them in order; ask me to expand any thread into a lesson.
>
> **Companion working notes** (kept in the repository-root `.playground/docs/` scratch area, not part of
> this tracked doc set): `AUDIT.md` (critique/findings), `SYNC_EXPLAINER.md` (deep dive on scan+identify),
> `decision-ledger.md` (settled design decisions).
> Each thread's lesson lives in `lessons/` (e.g. [`lessons/A1-module-architecture.md`](lessons/A1-module-architecture.md)).
>
> **Legend:** ✅ live in Kotlin · 🔑 a "hard concept" (Part 4) lives here · 📄 exact files to read.

---

## Part 0 — the 60-second picture

**What the app is:** a personal media library over debrid accounts. You **sign in with Google**,
**connect** one or more Real-Debrid accounts, the app **scans** each account's torrent inventory into its
own database, uses an **LLM** to **identify** each torrent as a canonical movie (via TMDB), lets you
**browse** the library and **play** a stream. It's a **Spring Boot modular monolith** (multiple Gradle
modules) on **PostgreSQL**, with **Temporal** orchestrating the long-running scan/identify pipeline.

**The one core loop:**
```
sign in ──▶ connect a Real-Debrid account ──▶ SCAN inventory ──▶ IDENTIFY each entry ──▶ browse & play
 (Google OIDC)   (RD OAuth device grant)       (Temporal)        (LLM + TMDB)        (HTTP API + ticket)
```
Note the split that shapes everything: **Google is the identity**; **Real-Debrid is a linked resource**,
not a login.

**The shape (technologies):** Kotlin 2.4 / Java 25 · Spring Boot 4 (WebMVC, Security/OAuth2-client,
Session-JDBC, Validation, Actuator) · PostgreSQL 18 + Flyway + jOOQ (typed SQL) · Temporal (workflows) ·
Spring AI with **OpenAI + Google-GenAI** (one active per environment) · TMDB (movie metadata) · Google
Tink (at-rest encryption) · structured JSON logging + OpenTelemetry tracing.

**The structure:** `platform/*` (shared: `common` contracts, `crypto`, `persistence`) ← `connectors/*`
(provider adapters: `http`, `real-debrid`, `tmdb`) ← `features/*` (`identity`, `connections`, `inventory`,
`identification`, `media`, `playback`, `sync`) ← `app` (the Spring Boot composition root). Features depend
on **capability ports**, never on a connector directly. **A1 is the map of this.**

---

## Part 1 — the vocabulary (learn these words first; everything uses them)

| Term | Plain meaning |
|---|---|
| **module / layer** | a Gradle module in one of three tiers — `platform` (shared), `connectors` (provider adapters), `features` — assembled by `app`. (A1) |
| **capability port** | an interface a feature depends on for a capability (list inventory, read metadata, resolve a stream); a **connector** implements it. Real-Debrid is *one connector* behind the ports. (A1/T5/T6) |
| **app user** (`app_user`) | a person's account *in this app* (id + profile email/name). |
| **login identity** (`login_identity`) | *how* a user signs in — a verified `(issuer, subject)`, now from **Google OIDC**. One user can have several. |
| **service connection** (`service_connection`) | a *linked external account* (a specific Real-Debrid account). Generic; a user may link many, and the same account may be linked by many users (**many-to-many**). |
| **credentials** | the per-connection secret (OAuth tokens), stored **encrypted at rest** (Google Tink AEAD). |
| **authorization generation** | a version stamp on a connection's credentials; changes on re-authorization, fencing in-flight work. |
| **debrid connection / entry** (`debrid_connection` / `debrid_entry`) | the debrid-specific *extension* of a connection (scan state) and one mirrored torrent (`source_id`, verbatim `name`, `hash`, …). |
| **scan** | listing a connection's current inventory and mirroring it into `debrid_entry`. |
| **epoch / attempt / scan_id / lease** | the fences that make scans safe under retries & concurrency (Part 4). |
| **media** (`media`) | the canonical movie (TMDB identity + metadata). Shared installation-wide. |
| **identification** | deciding *which movie* a debrid entry is, using an LLM with TMDB tools. |
| **accepted identification / observation** | `entry_identification` is the immutable accepted answer per entry; `identification_observation` is the latest-status read model; `identification_lease` is the write fence. |
| **Temporal workflow / activity** | durable orchestration code (deterministic) vs. the steps that do I/O (activities). (Part 4) |
| **maintenance** | a scheduled Temporal workflow that purges expired, never-completed device-authorization rows. (T7) |
| **playback ticket** | a short-lived, encrypted, stateless token that authorizes one stream without exposing credentials. (T11) |
| **session / CSRF** | how the browser stays signed in (Spring Session JDBC cookie) and request-forgery protection. |

---

## Part 2 — the base layers (axioms: little/no prerequisite, learn in isolation)

The structural map plus four tech substrates. Everything else stacks on them.

- **A1 · The module architecture.** 📄 [`lessons/A1-module-architecture.md`](lessons/A1-module-architecture.md)
  — the `platform ← connectors ← features ← app` tiers, the dependency direction, the capability-port
  seam, and how ArchUnit enforces the boundaries. 🔑 read this to know *what may depend on what*.
- **B1 · The schema is the ground truth.** 📄 `platform/persistence/.../V1__create_application.sql`
  — one file, the entire database. Every noun in Part 1 is a table here. 🔑 reading it *is* learning the data model.
- **B2 · Flyway** — the schema is an append-only list of migrations, applied at startup. Today one baseline (`V1`).
- **B3 · jOOQ** — code is generated from the live schema into typed Kotlin, in the `platform:persistence` module. Repositories use that, not SQL strings.
- **B4 · Spring Boot** — the container: dependency injection, typed config (`application.yaml` + `@ConfigurationProperties`), and profiles. 📄 `app/.../MediaLibraryApplication.kt`, `application*.yaml`, `*Settings.kt`.

---

## Part 3 — the threads, in dependency order

Each thread depends only on earlier ones, so you can stop at any point and still have a complete,
self-contained understanding.

```mermaid
flowchart TD
    A1["A1 Module architecture"] --> T1["T1 Data model"]
    B["B1-B4 base layers<br/>(Postgres/Flyway/jOOQ/Spring)"] --> T1
    T1 --> T2["T2 Identity & security<br/>(Google OIDC)"]
    T2 --> T3["T3 Connect an account<br/>(RD device grant)"]
    T1 --> T4["T4 Credentials & encryption"]
    A1 --> T5["T5 Provider adapters<br/>(+ capability ports)"]
    T4 --> T6["T6 Connections & reads<br/>(capability routing)"]
    T5 --> T6
    T3 --> T6
    B --> T7["T7 Temporal foundations<br/>(+ maintenance)"]
    T6 --> T8["T8 The scan (inventory sync)"]
    T7 --> T8
    T8 --> T9["T9 Identification (the LLM)"]
    T5 --> T9
    T6 --> T11["T11 Playback"]
    T2 --> T10["T10 HTTP API & errors"]
    T8 --> T10
    T9 --> T10
    T11 --> T10
```

| # | Thread | Axiom / opening question | 📄 Where (module) | Needs |
|---|---|---|---|---|
| **[A1](lessons/A1-module-architecture.md)** | **Module architecture** | "How is this organized, and what may depend on what?" | `settings.gradle.kts`, each module's `build.gradle.kts`, `features/connections` ports, `app` `ArchitectureTests` | — |
| **[T1](lessons/T1-data-model.md)** | **Data model** | "What nouns exist and how do they relate?" | `platform/persistence/.../V1__create_application.sql` | B1 |
| **[T2](lessons/T2-identity-and-security.md)** | **Identity & security** | "Who is making this request, and are they allowed?" | `features/identity` (`security/`, `identity/`, `web/AuthController`) — **Google OIDC** | T1, B4 |
| **[T3](lessons/T3-connect-an-account.md)** | **Connect an account (device grant)** | "How does a signed-in user link a Real-Debrid account without us seeing a password?" | `connectors/real-debrid/authorization/*` + `real_debrid_device_authorization` 🔑 impossible-states | T1, T2 |
| **[T4](lessons/T4-credentials-and-encryption.md)** | **Credentials & encryption** | "How is a secret stored so a DB leak is useless, and refreshed safely?" | `platform/crypto` (`CredentialCodec` **Tink AEAD**, `CryptoConfiguration`), `authorization_generation` + refresh lease | T1 |
| **[T5](lessons/T5-provider-adapters.md)** | **Provider adapters & capability ports** | "How do we talk to an untrusted external API without its shape leaking in — and make RD one provider among many?" | `connectors/{real-debrid,simkl,tmdb}`, HTTP in `platform/infrastructure`, ports in `features/{connections,inventory,playback}` 🔑 anti-corruption, capability ports | A1 |
| **[T6](lessons/T6-connections-and-reads.md)** | **Connections & reads** | "A generic connection vs its provider adapter; how a torrent read refreshes a token under contention." | `features/connections` (`CapabilityPorts`, `CapabilityRouting`, `ConnectionController`) + `connectors/real-debrid/connection/*` | T3, T4, T5 |
| **[T7](lessons/T7-temporal-foundations.md)** | **Temporal foundations** | "Why split code into deterministic *workflow* vs I/O *activity*? (+ scheduled maintenance)" | `features/sync/*` workflows/activities + the maintenance trio 🔑 determinism | B4 |
| **[T8](lessons/T8-the-scan.md)** | **The scan (inventory sync)** | "How do we mirror inventory safely under retries, and delete only what truly vanished?" | `features/sync` (`SyncWorkflow`, `ConnectionScanWorkflow`, `InventoryActivities`) + `features/inventory/*` 🔑 fencing, successful-scan-only deletion — see `SYNC_EXPLAINER.md` | T6, T7 |
| **[T9](lessons/T9-identification.md)** | **Identification (the LLM)** | "How does an LLM turn a raw torrent name into a canonical movie — grounded, not hallucinated?" | `features/identification/*` (Spring AI + OpenAI/Gemini + TMDB tools); tables `media`/`entry_identification`/`identification_observation`/`identification_lease` 🔑 grounding, immutable acceptance | T5, T8 |
| **[T10](lessons/T10-api-and-errors.md)** | **HTTP API & errors** | "What does the outside world see, and how do failures become clean responses?" | all `*Controller.kt` across features, `app/web/ApiExceptionHandler`, `features/sync/web/SyncExceptionHandler` (`ProblemDetail`) | T2–T9, T11 |
| **[T11](lessons/T11-playback.md)** | **Playback** | "How do we hand a client a playable stream without exposing provider credentials?" | `features/playback/*` (`PlaybackController`, `PlaybackTicketService`, `PlayResult`) 🔑 stateless encrypted ticket | T2, T6 |

**Cross-cutting threads** (touch everything; learn opportunistically):
- **[X1](lessons/X1-observability.md) Observability** — structured JSON logging + OTel tracing, redaction by construction (`kotlin-logging`, named payloads). 🔑 redaction.
- **[X2](lessons/X2-build-and-codegen.md) Build/codegen pipeline** — multi-module Gradle, version catalog, Flyway→jOOQ (in `platform:persistence`), Spotless/ktlint/Detekt/Kover, dependency locking. 📄 build files.
- **[X3](lessons/X3-testing.md) Testing** — Testcontainers Postgres, in-JVM provider/LLM fakes, Temporal test server, `testFixtures` sharing, module test topology. 📄 `*/src/test`.

---

## Part 4 — the hard concepts (the "why this is complex"; learn each when its thread hits it)

- **Capability ports / dependency inversion.** Features depend on a capability interface; connectors implement it; the module graph (compiler-enforced) keeps provider wire types out of features. (A1/T5/T6)
- **Determinism (Temporal).** Workflow code must replay identically — no I/O/clock/random, only activity calls. (T7/T8/T9)
- **At-least-once + idempotency + fences.** Effects may run more than once, so every mutation is guarded by **epoch** (which sync run), **authorization_generation** (credential version), **attempt + scan_id** (which retry), and a **time lease**. (T4, T8, T9)
- **Successful-scan-only deletion.** Stale entries are removed *only after* a full scan completes. (T8)
- **Impossible states unrepresentable.** State machines (device auth, scan) are sealed types + DB `CHECK`s. (T3, T8)
- **Immutable acceptance.** `entry_identification` is the immutable accepted answer per entry; corrections create a new one, never rewrite history. (T9)
- **Anti-corruption.** A provider's wire shape is validated and translated at the connector boundary so its quirks never reach the domain. (T5)
- **Stateless capability tokens.** A playback ticket carries its own authorization encrypted; losing it costs nothing, redemption re-checks liveness. (T11)

---

## Part 5 — the suggested path (how we'll work)

1. **A1 + B1/T1** — the module map, then the schema: the two "ground truths" (structure + data).
2. **T2 + T3** — Google sign-in, then linking a Real-Debrid account: exercisable end-to-end, and a gentle first state machine.
3. **T5 + T6** — the provider adapters, capability ports, and reads: the anti-corruption idea made concrete.
4. **T7 + T8** — Temporal, then the scan: the first "hard" thread, with `SYNC_EXPLAINER.md` as backup.
5. **T9 + T11** — identification (LLM grounding, immutable acceptance) and playback (the stateless ticket).
6. **T10 + cross-cutting** — the API surface and the build/test/observability machinery, as review scaffolding.

At each thread I'll: (a) state the axiom, (b) explain the concept with no baggage, (c) point you at the
exact file(s) to read, (d) answer questions, (e) only then connect it upward. Tell me which thread to
start, or say "start at the top" and I'll begin with the module map.
