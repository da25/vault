---
paths_relative_to: apps/media-library/
source: platform/persistence/src/main/resources/db/migration/V1__create_application.sql
status: tracked / committed at 03ffcfb
repo_head: 03ffcfb
source_sha256: 68ef7a398013ea2bd01b1056d0e50fdde43525ffa0f759ff9a123f12e7f94edb
source_bytes: 6866
generated_utc: 2026-11-27T12:56:06Z
note: >-
  This file is tracked and committed at 03ffcfb. The sha is this doc's snapshot — re-hash
  (`shasum -a 256`) and re-check `git ls-files --error-unmatch` before trusting; a mismatch means the
  schema moved and this doc may be stale. The schema now lives in the `platform:persistence` module.
---

# Thread 1 — Data Model (`V1__create_application.sql`)

`~10 min read.` The **5 spine tables** (identity → connection → inventory) plus the **device-authorization**
attempt table are detailed below. Deferred to their own threads: the device-auth *flow* → T3;
`media` / `entry_identification` / `identification_observation` / `identification_lease` → T8/T9;
`SPRING_SESSION`×2 = Spring Session JDBC framework. Total: **12 tables, 1 sequence** (`inventory_epoch_seq`),
**1 enum type** (`service_provider`).

The schema is one baseline migration in the `platform:persistence` module; the typed Kotlin that reads
and writes it is **jOOQ-generated from this file** (package `vault.medialibrary.jooq`) — see X2.

## Concepts first (the vocabulary this schema assumes)

**`issuer` / `subject`** — the two ids an external login returns.
- `issuer` = *who* authenticated you (the login provider — now **Google OIDC**, e.g. `https://accounts.google.com`);
  `subject` = *your* stable id there (the Google `sub`), unchanged even if your email changes.
- Emails get reassigned and can't reliably name a person → the pair `(issuer, subject)` is the identity,
  the UNIQUE key on `login_identity`. (How sign-in actually works → T2.)
- Note the shift: **Real-Debrid is no longer a login.** Google OIDC is the login; Real-Debrid is only a
  linked *resource* (a `service_connection`). This is why device authorization (T3) is always driven by an
  already-signed-in user — there is no anonymous Real-Debrid sign-in.

**External account & `external_account_id`** — the account you hold *at* a provider (for Real-Debrid, account `12345678`).
- Recorded in `service_connection.external_account_id` so a connection knows which provider account it points to.

**OAuth vs API-key providers** — the two ways a service connects.
- OAuth (Real-Debrid, Trakt): you authorize the app; it receives tokens tied to *your account* → there's an `external_account_id`.
- API-key (OpenAI): you paste a secret; no account identity is exposed → `external_account_id` stays null.
- The column is `TEXT`, not a number, because providers format ids differently (numeric, UUID, string).

**The credentials blob (and the "per-provider columns" it avoids)**
- Each provider's secret has a different shape: OAuth = `{access_token, refresh_token, client_id, client_secret, expiry}`; API-key = `{key}`.
- Typed columns would need a different set per provider — a sparse schema that grows with every integration. So the secret is serialized into one encrypted `bytea`.
- *Trade-off:* the blob is opaque to SQL and the app must (de)serialize each shape — but the schema stays uniform and the secret is encrypted at rest. (Encryption → T4.)

**In-flight work, the fence, and two kinds of token**
- A *scan* is a long background job paging through an account's torrents; "in-flight work" = such a job *while it's still running*.
- Danger: mid-scan the user reconnects (a new authorization) or a retried/zombie copy wakes up late and overwrites newer state.
- A *fence* = version tokens each writer carries; the DB accepts a write only if they're current.
- `authorization_generation` = the *credential* version → lives on the generic `service_connection`. `scan_epoch` / `scan_attempt` / `scan_id` / `scan_lease_until` = *scan-local* → live on `debrid_connection`. A scan writes only if its captured generation still matches **and** its scan tokens are current. (The scan itself → T8.)

**Lease & single-flight refresh**
- OAuth access tokens expire and are renewed with a refresh token.
- If two requests refresh at once, the refresh token can rotate twice and invalidate one → refresh is *single-flight*: at most one at a time, others wait.
- The waiting is coordinated by a *lease* — a timed "I'm refreshing until T" claim held in `refresh_lease_id` / `refresh_lease_until`.

**CHECK & half-set**
- A `CHECK` is a DB rule that rejects any row breaking it.
- `CHECK ((refresh_lease_id IS NULL) = (refresh_lease_until IS NULL))` forces both lease fields set together or cleared together; a "half-set" lease (id without expiry, or vice-versa) is meaningless and can't be stored.

**Many-to-many account ownership**
- `UNIQUE(user_id, provider, external_account_id)` → the owner is *part of* the key. The same external account can be linked by **several users**, and one user can link several accounts of a provider.
- This is the deliberate **m:n** model. It **replaced** the old one-owner `UNIQUE(provider, external_account_id)`, which let only a single app user ever claim a given Real-Debrid account.
- Why change: a Real-Debrid account is legitimately shared (household, friends); each linker keeps *their own* `service_connection` row — own credentials, own scan state — over the same external account. The key still stops one user double-linking the same account.

**The two-table extension (`service_connection` + `debrid_connection`)**
- `service_connection` holds what every provider needs; `debrid_connection` holds the scan state only debrid needs, in a table sharing the same primary key (1:1 "is-a").
- A non-debrid provider (Trakt, OpenAI) simply has no `debrid_connection` row, instead of carrying scan columns that would always be null.

## Diagram

```mermaid
erDiagram
    app_user ||--o{ login_identity : "1 : N  authenticates via"
    app_user ||--o{ service_connection : "1 : N  owns"
    app_user ||--o{ real_debrid_device_authorization : "1 : N  initiates"
    service_connection ||--o{ real_debrid_device_authorization : "1 : N  completion receipt"
    service_connection ||--o| debrid_connection : "1 : 0..1  extended by"
    debrid_connection ||--o{ debrid_entry : "1 : N  mirrors"

    app_user {
        uuid id PK
        text email
        text display_name "nullable"
    }
    login_identity {
        uuid id PK
        uuid user_id FK
        text issuer "UK(issuer,subject); Google OIDC"
        text subject "UK(issuer,subject)"
        text email "nullable"
    }
    service_connection {
        uuid id PK
        uuid user_id FK
        service_provider provider "enum; part of UK"
        text external_account_id "UK(user_id,provider,external_account_id), nullable"
        bytea credentials "encrypted"
        uuid authorization_generation "cred version"
        uuid refresh_lease_id "nullable"
        timestamptz refresh_lease_until "nullable"
    }
    real_debrid_device_authorization {
        uuid id PK
        uuid user_id FK "NOT NULL (signed-in user)"
        bytea state "nullable; encrypted; mid-flight"
        timestamptz expires_at
        int poll_interval
        timestamptz next_poll_at
        uuid lease_id "nullable"
        timestamptz lease_until "nullable"
        uuid connection_id FK "nullable; completion receipt"
    }
    debrid_connection {
        uuid id PK "= service_connection.id"
        bigint scan_epoch
        int scan_attempt
        uuid scan_id "nullable"
        timestamptz scan_lease_until "nullable"
        bool scan_open
        bool scan_completed
    }
    debrid_entry {
        uuid id PK
        uuid connection_id FK
        text source_id "UK(connection_id,source_id)"
        text name "verbatim"
        text hash
        bigint size_bytes
        text status "='downloaded'"
        timestamptz added_at
        timestamptz completed_at "nullable"
        uuid last_seen_scan_id "nullable"
    }
```
`||--o{` = 1:many · `||--o|` = 1:zero-or-one. Every FK is `ON DELETE CASCADE`.

## Tables — column usage & why

### 1. `app_user` — the person / app account
| Column | Usage | Why |
|---|---|---|
| `id` | the app account's primary key | — |
| `email` | the app's own contact/profile email for this person | distinct from `login_identity.email`: this is authoritative-for-the-app; that is a raw provider claim |
| `display_name` | optional display name | nullable |

### 2. `login_identity` — one external login for a person
| Column | Usage | Why |
|---|---|---|
| `id` | PK of this login | — |
| `user_id` | FK → `app_user`: which person this login is | one person can have many logins; indexed (`login_identity_user_idx`) |
| `issuer` | the provider that authenticated — now the Google OIDC issuer | namespaces `subject` across providers; `CHECK` rejects blank |
| `subject` | the user's stable id at that provider (the Google `sub`) | the actual identity; `(issuer, subject)` is unique; `CHECK` rejects blank |
| `email` | the email the provider asserted at login | a claim only, mutable → never the key; nullable |

### 3. `service_connection` — a linked external account (any provider)
| Column | Usage | Why |
|---|---|---|
| `id` | PK of the linked account | — |
| `user_id` | FK → `app_user`: the owner | many connections per person; indexed (`service_connection_user_idx`) |
| `provider` | which service | a DB enum `service_provider` (currently only `real_debrid`) — see Design note 2 |
| `external_account_id` | the account's id at the provider | null for API-key providers; `TEXT` (see Concepts); `CHECK` rejects blank-but-not-null |
| `credentials` | the encrypted secret blob | one encrypted column fits any provider's secret shape (see Concepts) |
| `authorization_generation` | the connection's authorization/credential version | changes on **reconnect/re-authorization**; a property of the *credentials* → generic. A scan captures it and won't write if it changed — **not** scan state |
| `refresh_lease_id` | who currently holds the refresh right | **single-flight** token refresh |
| `refresh_lease_until` | when that claim expires | paired `CHECK` forbids a half-set lease |

**`UNIQUE(user_id, provider, external_account_id)` = many-to-many ownership** (see Concepts): the same
external account may be linked by several users; one user may link several accounts of a provider. This
replaced the old one-owner `UNIQUE(provider, external_account_id)`.

### 4. `real_debrid_device_authorization` — one in-flight (or completed) device-link attempt
*The flow that drives these columns is T3; here is just the shape.*

| Column | Usage | Why |
|---|---|---|
| `id` | PK of the attempt | — |
| `user_id` | FK → `app_user`: the **signed-in** user linking an account | **NOT NULL** — device auth is always a logged-in user linking a resource (Google is the login; no anonymous RD sign-in). Indexed (`…_user_idx`) |
| `state` | the encrypted mid-flight OAuth state | `bytea`, nullable; set while the attempt is in-flight, cleared atomically on completion |
| `expires_at` | when the device code expires | drives expiry cleanup; indexed (`…_expiry_idx`) |
| `poll_interval` | seconds between polls, as RD dictates | `CHECK > 0` |
| `next_poll_at` | when the next poll is due | defaults to `CURRENT_TIMESTAMP` |
| `lease_id` | who currently holds the poll right | single-flight polling across pods |
| `lease_until` | when that poll claim expires | paired `CHECK` forbids a half-set lease |
| `connection_id` | FK → `service_connection`: the connection this attempt produced | nullable; the **idempotent completion receipt**; indexed (`…_connection_idx`) |

**CHECK constraints**
| CHECK | Forces | Why |
|---|---|---|
| `(state IS NULL) = (connection_id IS NOT NULL)` | exactly one of *in-flight* (`state` set, `connection_id` null) or *completed* (`state` cleared, `connection_id` set) | the row is either still running or a finished receipt — never both, never neither |
| `(lease_id IS NULL) = (lease_until IS NULL)` | the poll lease is both-set or both-null | no half-set lease (same pattern as the refresh lease) |
| `connection_id IS NULL OR lease_id IS NULL` | a completed receipt holds no lease | once the attempt has produced a connection, there is nothing left to poll, so it is never leased |

### 5. `debrid_connection` — debrid-only extension (scan state)
| Column | Usage | Why |
|---|---|---|
| `id` | PK **= `service_connection.id`** | shared PK (1:1 "is-a"); non-debrid providers have no row here |
| `scan_epoch` | which sync run owns this connection | fence — *which run*; `CHECK >= 0`, allocated from `inventory_epoch_seq` |
| `scan_attempt` | which retry of the current scan | fence — *which attempt*; `CHECK >= 0` |
| `scan_id` | marker stamped on this attempt's entries | fence — *marker*; also drives deletion |
| `scan_lease_until` | this attempt's write deadline | time-fence against a zombie attempt |
| `scan_open` | *is a write window active right now?* | `writable()`/`begin` use it to permit or reject page writes |
| `scan_completed` | *did a scan succeed this epoch?* | `begin()` skips a completed connection (no re-delete) |

**Two CHECK constraints bound the scan state (details in T8):**
- *Attempt pairing* — `(scan_attempt = 0 AND scan_id IS NULL AND scan_lease_until IS NULL) OR (scan_attempt > 0 AND scan_id IS NOT NULL AND scan_lease_until IS NOT NULL)`: either no attempt is running (all three null/zero), or a real attempt carries both a marker and a deadline. No attempt without its marker/lease, and no marker/lease without an attempt.
- *Completion* — `NOT scan_completed OR (scan_id IS NOT NULL AND NOT scan_open)`: a connection can only be `completed` if it carries the `scan_id` that completed it **and** its write window is closed. `scan_open & scan_completed` is therefore impossible.

The state reads as a 3-step machine: `IDLE` (never scanned / window closed without finishing) → `OPEN` (`scan_open`) → `COMPLETED` (`scan_completed`). Two flags because they answer two different questions (window active? vs succeeded?); a single `scan_status` enum would be the tidier encoding of the same three states.

### 6. `debrid_entry` — one mirrored torrent
| Column | Usage | Why |
|---|---|---|
| `id` | PK of the entry | — |
| `connection_id` | FK → `debrid_connection`: which account | many entries per connection |
| `source_id` | the torrent's id at the provider | `UNIQUE(connection_id, source_id)`: unique **per account**, and the key a scan upserts on; `CHECK` rejects blank |
| `name` | the torrent's filename | **verbatim** — the LLM interprets it (T9); normalizing would bias identification; `CHECK` rejects blank |
| `hash` | content hash (infohash) | identifies the content regardless of filename; `CHECK` rejects blank |
| `size_bytes` | size in bytes | `CHECK >= 0` |
| `status` | must be `'downloaded'` | only complete torrents count as inventory (`CHECK status = 'downloaded'`) |
| `added_at` | when added at the provider | — |
| `completed_at` | when it finished downloading | nullable |
| `last_seen_scan_id` | the `scan_id` that last saw this entry | set-difference deletion: a finished scan deletes rows it *didn't* stamp (vanished from the account) |

> `source_id` / `name` / `hash` / `size_bytes` / `added_at` / `completed_at` are a **first-observed snapshot**:
> imported once and preserved verbatim until the entry disappears; later scans update presence, not metadata.

### Deferred tables (verified against the file, detailed elsewhere)
- `media` — the canonical movie (`UNIQUE(type, tmdb_id)`, `type = 'movie'`), installation-wide shared metadata. → T9
- `entry_identification` — one immutable accepted association per `debrid_entry` (PK = `entry_id`), pointing at a `media` row. → T9
- `identification_observation` — the latest *private* processing observation per entry (`IN_PROGRESS` / `UNRESOLVED` / `FAILED`), **not** a retry queue. → T9
- `identification_lease` — a write fence only (epoch / attempt / id / deadline), no parsed values. → T9
- `SPRING_SESSION` + `SPRING_SESSION_ATTRIBUTES` — the Spring Session JDBC 4.1.1 schema (browser session storage); framework-owned.

## Example flow (concrete values)

UUIDs are real; `subject` (Google `sub`), `external_account_id` (RD account id), `source_id` (RD torrent id)
and `hash` (infohash) are the real-world formats. Inline `//` notes mark **generated / PK / FK**.

**Step 1 — Alice signs in with Google (first time).** *(Sign-in mechanics → T2.)*

`app_user`
```json
{
  "id": "56a916fd-091a-4394-996f-592ccd6602ad",      // PK · generated (uuidv7)
  "email": "alice@mail.com",
  "display_name": "Alice"
}
```
`login_identity`
```json
{
  "id": "f0617e2c-a073-4977-b008-772582a009e5",      // PK · generated
  "user_id": "56a916fd-091a-4394-996f-592ccd6602ad", // FK → app_user.id
  "issuer": "https://accounts.google.com",           // UNIQUE(issuer, subject) — Google OIDC
  "subject": "100432876123456789012",                // UNIQUE(issuer, subject) — the Google sub
  "email": "alice@mail.com"                          // provider claim, nullable
}
```
→ one person with one Google login. `(issuer, subject)` is the unique identity.

**Step 2 — Alice links her Real-Debrid account** (the device-auth attempt that gets her here → T3).

`service_connection`
```json
{
  "id": "eed18156-b339-439f-853b-f4a48ea47064",      // PK · generated
  "user_id": "56a916fd-091a-4394-996f-592ccd6602ad", // FK → app_user.id
  "provider": "real_debrid",                         // enum service_provider
  "external_account_id": "12345678",                 // part of UNIQUE(user_id, provider, external_account_id)
  "credentials": "<encrypted {access_token, refresh_token, client_id, client_secret, expiry}>", // encrypted blob
  "authorization_generation": "3320dd5e-03e7-4a67-9777-129867face1d", // generated (uuidv7); rotates on reconnect
  "refresh_lease_id": null,
  "refresh_lease_until": null
}
```
`debrid_connection` — same `id` (the shared-PK extension)
```json
{
  "id": "eed18156-b339-439f-853b-f4a48ea47064",      // PK · FK → service_connection.id (shared; NOT generated)
  "scan_epoch": 0,
  "scan_attempt": 0,
  "scan_id": null,
  "scan_lease_until": null,
  "scan_open": false,
  "scan_completed": false
}
```
→ because the owner is now part of the key, **Bob could also link RD `12345678`** under his own
`service_connection` row (his own credentials, his own scan state). The key only blocks *Alice* from
double-linking the same account.

**Step 3 — a scan runs and finishes.** *(The scan → T8.)*

`debrid_connection` — while scanning
```json
{
  "id": "eed18156-b339-439f-853b-f4a48ea47064",      // PK · FK → service_connection.id
  "scan_epoch": 1,
  "scan_attempt": 1,
  "scan_id": "e7b582fe-54e5-4199-8444-dea880ac3e5d", // generated per attempt (uuidv7)
  "scan_lease_until": "<now+30m>",
  "scan_open": true,
  "scan_completed": false
}
```
`debrid_entry` — one per torrent
```json
{
  "id": "a6f393ed-eeaa-4f88-91e2-8864def02e38",       // PK · generated
  "connection_id": "eed18156-b339-439f-853b-f4a48ea47064", // FK → debrid_connection.id
  "source_id": "QKZ7X3M2N8ABCD",                      // from provider; UNIQUE(connection_id, source_id)
  "name": "Some.Movie.2021.1080p.BluRay-GRP",         // verbatim from provider
  "hash": "2b66a9e4f1c08d3b7e5a0c9d4f21e8b6a7c3d012", // from provider (infohash)
  "size_bytes": 8589934592,
  "status": "downloaded",
  "added_at": "2024-03-11T09:21:44Z",
  "completed_at": "2024-03-11T09:23:10Z",
  "last_seen_scan_id": "e7b582fe-54e5-4199-8444-dea880ac3e5d" // = current scan_id (stamp)
}
```
→ every entry is stamped `last_seen_scan_id = e7b582fe-…`. On finish, `debrid_connection` flips to
`scan_open: false, scan_completed: true`, and any entry whose `last_seen_scan_id ≠ e7b582fe-…`
(not seen this scan = removed from the account) is deleted.

**Step 4 — Alice reconnects; an old scan was still in-flight.**

`authorization_generation` rotates `3320dd5e-…` → `790180ee-60a2-442c-8eb4-f4c35efef304`. The old in-flight
scan still carries `3320dd5e-…`, so its next write is rejected (fenced): the generation changed — reconnect
cleanly invalidates work started on the old credentials.

## Design notes

1. **Email in two tables?** Yes, different roles. `app_user.email` = the app's canonical contact email (NOT NULL); `login_identity.email` = whatever a given provider asserted (nullable, may differ per provider / change). The first can be seeded from a login's email but is the app's own field.
2. **`provider` — a DB enum.** The schema uses a Postgres `ENUM` type `service_provider` (currently only `real_debrid`), not free `TEXT`. *Pro:* the database itself rejects an unknown provider, and code can mirror it with a sealed/enum type. *Con:* adding a provider needs a migration (`ALTER TYPE service_provider ADD VALUE '…'`), and the type is global.
3. **Why many-to-many ownership now?** The owner was folded *into* the account's unique key (`(user_id, provider, external_account_id)`) so a genuinely shared Real-Debrid account can be linked by each household member — each keeping their own credentials and scan state. The old `(provider, external_account_id)` key assumed one app user per external account; that single-owner assumption is gone. The key still prevents one user double-linking the same account.
4. **A new extension table per service type?** Only when that type needs structured extra state (like debrid's scan state). Most won't; an API-key provider lives entirely in `service_connection`.
5. **Why is `authorization_generation` on `service_connection`, not `debrid_connection`?** Because it describes the *credentials*, not a scan — and an attribute lives with what it functionally depends on. Every connection has credentials and can be re-authorized, so the credential version is generic. Only the debrid scan reads it today, but moving it onto the scan extension would be a normalization error and would wrongly imply non-debrid connections have no credential version. The scan-specific fences (`scan_epoch`/`scan_attempt`/`scan_id`/`scan_lease_until`) are the ones on `debrid_connection`.
6. **Device auth is never anonymous.** `real_debrid_device_authorization.user_id` is NOT NULL: a device-link attempt is always started by a signed-in (Google) user. The old `initiator_id` column — which distinguished an anonymous sign-in from a logged-in user adding an account — is gone, because Real-Debrid is no longer a login at all.

## Source files (where this lives in the code)

- **Schema (the entire lesson):** [`platform/persistence/src/main/resources/db/migration/V1__create_application.sql`](../../platform/persistence/src/main/resources/db/migration/V1__create_application.sql)
- Typed access is **jOOQ-generated** from that schema (in the `platform:persistence` module, package `vault.medialibrary.jooq`) — see [X2 — Build & Codegen](X2-build-and-codegen.md). The repositories that read/write each table live in their feature modules and are covered in their threads (`identity/`, `authorization/`, `connection/`, `inventory/`, `sync/`, …).

*(Provenance — sha / tracked status — is in the frontmatter; the schema file is committed at 03ffcfb.)*

**Related:** [A1 — Module Architecture](A1-module-architecture.md) (where `platform:persistence` sits among the modules) · [T2 — Identity & Security](T2-identity-and-security.md) (the Google sign-in behind `login_identity`) · [T3 — Connect an Account](T3-connect-an-account.md) (the device-auth flow behind `real_debrid_device_authorization`) · [T8 — The Scan](T8-the-scan.md) (the scan-state fences on `debrid_connection`/`debrid_entry`) · [T9 — Identification](T9-identification.md) (the `media`/`entry_identification`/`identification_observation`/`identification_lease` tables) · [X2 — Build & Codegen](X2-build-and-codegen.md) (jOOQ generation from this schema).
