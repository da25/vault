---
sources:
  - path: platform/persistence/src/main/resources/db/migration/V1__create_application.sql
    status: tracked / committed at 03ffcfb
    source_sha256: 68ef7a398013ea2bd01b1056d0e50fdde43525ffa0f759ff9a123f12e7f94edb
    source_bytes: 6866
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationService.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 38fa722ca32f5a025ef42dce635e2fa689e1954424c10a6318d8c76daa686c3f
    source_bytes: 7635
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationRepository.kt
    status: tracked / committed at 03ffcfb
    source_sha256: d18c257dea506931b68b5de36a1007323978f1a4f6850465c8472336ede34970
    source_bytes: 8415
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationState.kt
    status: tracked / committed at 03ffcfb
    source_sha256: a3fea30f3485f63947cf7108040378aca2a48ab4306f7611e75292bbf026f83b
    source_bytes: 1329
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationStateCodec.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 823bc3a7e7cc3d7f92599c21fc6f33cd2eb60eeb1ddfb9908d9639027553c34a
    source_bytes: 691
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationSettings.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 996a3cf778b7cbf246f298a5b44850bce01cd8b6906a5ef9f10714b46ad659ca
    source_bytes: 591
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationFailure.kt
    status: tracked / committed at 03ffcfb
    source_sha256: f24f45be31566f64c8aca738e6c2840b5326f4b9884301980fcc6e9611ecdf77
    source_bytes: 374
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/ConnectionAuthorizationController.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 83dac0a3e1e777e96fe692da0335ac5f8997696af5116a9f86930c8b735a4e2e
    source_bytes: 3019
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridClient.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 3a653787b6967c110bf780fb4ca60b2eafe0ad09c50a52500260a958a59aba42
    source_bytes: 8709
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionRepository.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 452678c22ceb193fc676e2737313ce9d83db3395e3c16c018d1a41b31984c2df
    source_bytes: 6292
repo_head: 03ffcfb
generated_utc: 2026-11-27T12:57:15Z
note: every source here is tracked and committed at 03ffcfb (the whole connectors/real-debrid
  authorization/ package, the connections repository, and V1). Each sha is this doc's snapshot —
  re-hash (`shasum -a 256`) and compare before trusting; a mismatch means the code moved and
  this doc may be stale.
---

# Thread 3 — Connect a Real-Debrid account (device authorization)

`~10 min read.` **How an already-signed-in user links a Real-Debrid account without the app ever
seeing a password.** Scope: the OAuth device-authorization grant, the `real_debrid_device_authorization`
row as a leased/expiring state machine, and the idempotent write of a `service_connection` +
`debrid_connection` on completion. This flow is **resource-linking only** — the user is already
authenticated (Google sign-in, [T2](T2-identity-and-security.md)); it adds a connection to *that*
user, never creates one. The `service_connection` / `debrid_connection` columns are
[T1](T1-data-model.md)'s and the connection write itself is [T6](T6-connections-and-reads.md)'s; both
are cross-referenced, not re-explained here.

**Related:** [T1 — Data Model](T1-data-model.md) · [T2 — Identity & Security](T2-identity-and-security.md) ·
[T5 — Provider adapters](T5-provider-adapters.md) · [T6 — Connections & reads](T6-connections-and-reads.md).
Lives in the **`connectors/real-debrid`** module (package `vault.medialibrary.authorization`); the
connection write crosses into **`features/connections`**.

## Concepts first (the vocabulary this flow assumes)

**OAuth device-authorization grant — the reason the app never holds a password.**
- The user approves the app *on Real-Debrid's own site*; the app only ever holds an opaque
  `device_code` and polls for the result.
- Real-Debrid returns a short `user_code` + a `verification_url`; the user enters the code there and
  approves, after which tokens are issued to the app, never scraped from a typed password.
- `new_credentials=yes` on the device-code call tells Real-Debrid to mint a *fresh* per-attempt OAuth
  client; the resulting `client_id` / `client_secret` arrive later, at the `device/credentials` step
  after approval, so a client leaked from one attempt can't redeem another.
- It is the *draft* variant of the grant: the token call sends `grant_type =
  http://oauth.net/grant_type/device/1.0` and carries the per-attempt client, not the published one.

**The attempt (`real_debrid_device_authorization`) — one row, leased, expiring, then a receipt.**
- One row *is* one in-progress linking; it holds the mid-flight secrets in `state` until completion,
  then keeps only a `connection_id` as proof it finished.
- `expires_at` mirrors the device code's own TTL. `find` filters expired rows out and
  `deleteExpired` sweeps them, so an attempt can't outlive the code it polls.
- `user_id` is **NOT NULL** and is the signed-in principal from the first call — the owner is fixed at
  `start`, not discovered at the end. Every `find` / `claim` / `cancel` is scoped to it, so one user
  can neither see nor drive another user's attempt.

**`state` stages — the persisted OAuth progression, encrypted, polymorphic.**
- `state` is an encrypted `bytea`. `DeviceAuthorizationStateCodec` serializes the stage through the
  shared `CredentialCodec` ([T4](T4-credentials-and-encryption.md)), so no mid-flight secret ever
  touches a column in the clear.
- The stage is a sealed `DeviceAuthorizationState` with Jackson polymorphism: `@JsonTypeInfo` writes a
  `stage` discriminator and `@JsonSubTypes` pins the three names. The names (`awaiting_approval` /
  `approved` / `authorized`) are stable on disk and independent of Kotlin class/package names, so the
  blob survives refactors.
- Three stages advance in order: `AwaitingApproval` (device code only) → `Approved` (per-attempt
  `client_id`/`client_secret` obtained) → `Authorized` (access/refresh tokens + computed expiry). The
  persisted stage is a resume point: a poll that already reached `Authorized` reuses the stored tokens
  instead of re-approving. A normal poll advances straight from `AwaitingApproval` to `Authorized`
  within one call; `Approved` is written only as a crash-safety checkpoint between obtaining the client
  and exchanging it for tokens, so it is rarely observed as a resumable state.
- A `stage` the running code no longer understands (`InvalidTypeIdException`) is rejected as expired —
  the attempt must restart, and the raw Jackson diagnostic (which can carry secrets) is never surfaced.

**DB-lease single-flight poll (`lease_id` / `lease_until`) — one poller per attempt across pods.**
- The app may run as several instances (pods) and a browser polls every few seconds, so two polls on
  different pods can land on the same attempt at once and both try to redeem the one device code.
  Real-Debrid can reject a doubly-redeemed code; that race is exactly what the lease fences.
- A *lease* is a timed "I'm polling this attempt until T" claim. `claim` grabs it with a single
  conditional `UPDATE` only if the row is unleased (or the lease expired); `checkpoint` and `complete`
  both fence on *still holding the same* `lease_id` with `lease_until` in the future. `release` clears
  it whenever a poll ends without completing; a successful `complete` clears it atomically in its own write.
- *Trade-off:* a lease bounds overlap, it does not make remote redemption exactly-once — if the holder
  crashes or the lease expires mid-redemption, the next poll can re-drive the stage. The checkpoint/
  complete fences keep *database* writes consistent; provider idempotency is not assumed.

**`poll_interval` / `next_poll_at` — honoring Real-Debrid's rate limit server-side.**
- Real-Debrid dictates a minimum poll `interval`; polling faster earns throttling, and a client can't
  be trusted to pace itself.
- `claim` refuses until `next_poll_at <= now` and pushes `next_poll_at` forward by `poll_interval` in
  the same `UPDATE`, so the server paces polling no matter how fast a client hammers `complete`.

**Completion receipt (`connection_id`) — idempotency, not identity.**
- A polling client fires `complete` repeatedly; the network work (token exchange, connection write)
  must happen **once**.
- Once `connection_id` is set, `state` is null and the row is a pure *receipt*: a later `complete`
  short-circuits in `find` and returns the same `ConnectionSummary` without re-contacting Real-Debrid.
  The owner is already `user_id`, so the receipt records only *what* was linked.

**SSRF URL hardening — pin the one URL the user is told to trust.**
- The `verification_url` returned by Real-Debrid is rejected unless it is `https` on
  `real-debrid.com` / `www.real-debrid.com`; a hostile or redirected URL can't be shown to the user.
- The `oauth-url` base is validated at startup (`requireHttpBaseUri`: absolute HTTP(S), no embedded
  credentials/query/fragment), so the provider base itself can't be pointed at an attacker.

## State machine — the `real_debrid_device_authorization` row

```mermaid
stateDiagram-v2
    [*] --> AwaitingApproval : start → INSERT (state set, connection_id null, owned by user_id)

    state "in-flight (state ≠ null, connection_id null)" as InFlight {
        AwaitingApproval --> AwaitingApproval : poll pending (RD 403) → Pending(interval)
        AwaitingApproval --> Approved : per-attempt client obtained → checkpoint (fenced on lease)
        Approved --> Authorized : token exchanged → checkpoint (fenced on lease)
    }

    Authorized --> Completed : complete → connection_id set, state nulled, lease cleared
    InFlight --> [*] : cancel → DELETE (only while connection_id null)
    InFlight --> [*] : expires_at reached → swept / invisible
    Completed --> Completed : complete again → short-circuit, return same ConnectionSummary
```

The three inner stages are the encrypted `state`; the box boundary (`state` set ⇄ nulled) is the
row-level transition the `CHECK`s below enforce. A poll that can't take the lease (leased, or before
`next_poll_at`) returns `Pending(poll_interval)` without changing the row.

## Flow — one successful link

```mermaid
sequenceDiagram
    participant U as Browser (signed-in user)
    participant C as Polling client
    participant S as connectors/real-debrid
    participant RD as Real-Debrid
    participant DB as PostgreSQL

    Note over U,S: user is already authenticated (Google session, T2), principal.userId is known

    C->>S: POST /api/connections/real-debrid/authorizations
    S->>RD: GET device/code (client_id, new_credentials=yes)
    RD-->>S: device_code, user_code, verification_url, interval, expires_in
    Note over S: reject verification_url unless https on real-debrid.com
    S->>DB: INSERT real_debrid_device_authorization (user_id, state=awaiting_approval, encrypted)
    S-->>C: 201 Created, Location /{id} + {userCode, verificationUrl, expiresAt, interval}
    U->>RD: open verification_url, enter user_code, approve

    loop every poll_interval, until linked
        C->>S: POST /api/connections/real-debrid/authorizations/{id}/complete
        S->>DB: claim lease (skip if leased, or before next_poll_at)
        alt stage = awaiting_approval
            S->>RD: GET device/credentials?code
            RD-->>S: 403 pending (→ 202 Retry-After) or client_id + client_secret
            S->>DB: checkpoint approved (fenced on lease)
        end
        S->>RD: POST token (device grant, per-attempt client)
        RD-->>S: access_token, refresh_token, expires_in
        S->>DB: checkpoint authorized (fenced on lease)
        S->>RD: GET /user
        RD-->>S: account id, email, username
        S->>DB: tx { connectDebrid (upsert service_connection + debrid_connection), set receipt, clear lease }
        S-->>C: 200 ConnectionSummary
    end
```

`C` (the polling client) is the user's browser/SPA driving the poll loop; `U` is that same person
acting on Real-Debrid's own site — the split separates the automated poll from the one manual approval
step. The provider calls finish **before** the short write transaction opens; `connectDebrid`
([T6](T6-connections-and-reads.md)) and the receipt write share one transaction, nothing else. On any
failure after a claim, `release` clears the lease so the attempt isn't stranded under a live lease
until the TTL.

## `real_debrid_device_authorization` — column usage & why

| Column | Usage | Why |
|---|---|---|
| `id` | PK of the attempt; the `{id}` in the route path | generated `uuidv7` |
| `user_id` | FK → `app_user`: the signed-in owner, fixed at `start` | **NOT NULL** — this is resource-linking for a known user; scopes every `find`/`claim`/`cancel` |
| `state` | encrypted `bytea`: the current OAuth stage + its mid-flight secrets | null **only** after completion — the finished receipt holds no secret |
| `expires_at` | the device code's deadline | past it the attempt is invisible to `find` and swept by `deleteExpired`; can't outlive the code |
| `poll_interval` | Real-Debrid's minimum poll interval (seconds) | `CHECK (> 0)`; drives `next_poll_at` and the `Retry-After` the client gets |
| `next_poll_at` | earliest time the next poll may claim | server-side pacing; `claim` requires `<= now`, then pushes it forward |
| `lease_id` | who currently holds the single-flight poll | stops two pods redeeming the same device code |
| `lease_until` | when that claim expires | paired `CHECK` forbids a half-set lease; a stale lease frees itself |
| `connection_id` | FK → `service_connection`: the account that got linked (the receipt) | set ⇒ completed, `state` null; returned verbatim on replay |

**One row is either an in-flight attempt (`state` set) or a completion receipt (`connection_id` set) —
never both, never neither; the `CHECK`s below enforce exactly that.**

### The `CHECK`s as impossible-state guards

| CHECK | Forbidden state it rules out |
|---|---|
| `(state IS NULL) = (connection_id IS NOT NULL)` | in-flight-yet-linked, or completed-yet-still-holding-secrets — `state` and `connection_id` are exact opposites |
| `(lease_id IS NULL) = (lease_until IS NULL)` | a half-set lease (id without expiry, or the reverse) |
| `connection_id IS NULL OR lease_id IS NULL` | a finished link still carrying a poll lease |

## Example flow (concrete values)

UUIDs are real; `user_code` / `device_code` / the RD account id keep Real-Debrid's own formats. Inline
`//` notes mark **generated / PK / FK**. The user signed in earlier (T2); `user_id` already exists.

**Step 1 — `start`: Real-Debrid issues a device code; the attempt is born `awaiting_approval`.**

`real_debrid_device_authorization`
```json
{
  "id": "ea36d1c2-f7ba-4c15-a1ca-64dd26d11e2c",   // PK · generated (uuidv7)
  "user_id": "7be9105e-1925-4f9f-8a20-dbd971a9a288", // FK → app_user.id · the signed-in principal
  "state": "<encrypted {stage:'awaiting_approval', device:{device_code, user_code:'ABCD1234', verification_url, interval, expires_in}}>",
  "expires_at": "2026-11-27T13:10:00Z",            // now + device.expires_in
  "poll_interval": 5,                              // RD interval (seconds), CHECK > 0
  "next_poll_at": "2026-11-27T13:00:05Z",          // now + poll_interval
  "lease_id": null,
  "lease_until": null,
  "connection_id": null                            // state set ⇒ connection_id null (CHECK)
}
```
→ the client receives `201 Created`, `Location: /api/connections/real-debrid/authorizations/ea36d1c2-…`,
and a body with `user_code` `ABCD1234` + `verification_url` to show the user.

**Step 2 — a poll claims the lease (fencing concurrent polls).**
```json
{
  "lease_id": "fa6f4ab5-d6b5-4fd9-ab39-b38349b844cd",  // generated (uuidv7) on claim
  "lease_until": "2026-11-27T13:01:00Z",               // now + app.real-debrid.authorization-lease (60s)
  "next_poll_at": "2026-11-27T13:00:10Z"               // pushed forward by poll_interval
}
```
→ any other pod's poll now fails `claim` and returns `Pending(5)` → HTTP `202` with `Retry-After: 5`.

**Step 3 — approval arrives; `state` advances to `authorized` under the held lease.**
```json
{
  "state": "<encrypted {stage:'authorized', device, credentials:{client_id, client_secret}, tokens:{access_token, refresh_token}, tokens_expire_at}>",
  "lease_id": "fa6f4ab5-d6b5-4fd9-ab39-b38349b844cd"   // unchanged — same holder rewrites state; checkpoint fenced on this id
}
```
→ inside this one `complete` call `device/credentials` returned the per-attempt client (checkpoint
`approved`) and the device grant then returned tokens (checkpoint `authorized`), so the row jumps
straight to `authorized`. `approved` is a *transient* checkpoint within the single call — it persists
across polls only if the token exchange crashes between the two writes; a normal poll observes the row
as either `awaiting_approval` or `authorized`. `GET /user` then yields RD account `12345678`.

**Step 4 — `complete`: the account is linked and the row becomes a receipt.**

`service_connection` (columns per [T1](T1-data-model.md); `connectDebrid` upserts on `UNIQUE(user_id, provider, external_account_id)` — [T6](T6-connections-and-reads.md))
```json
{
  "id": "1f81b13d-f6cf-450d-bb28-eea71d0690d2",    // PK · generated (uuidv7)
  "user_id": "7be9105e-1925-4f9f-8a20-dbd971a9a288", // FK → app_user.id · same signed-in user
  "provider": "real_debrid",
  "external_account_id": "12345678",               // the RD account id as text
  "credentials": "<encrypted RealDebridCredentials>", // secrets moved here from state (T4)
  "authorization_generation": "46ed95b3-719e-4b61-ae55-f2e7e80af313", // generated; rotates on reconnect (T4)
  "refresh_lease_id": null,
  "refresh_lease_until": null
}
```
`real_debrid_device_authorization` — now a secret-free receipt
```json
{
  "id": "ea36d1c2-f7ba-4c15-a1ca-64dd26d11e2c",    // PK (unchanged)
  "user_id": "7be9105e-1925-4f9f-8a20-dbd971a9a288",
  "state": null,                                   // nulled ⇒ completed (CHECK); secrets live in service_connection now
  "connection_id": "1f81b13d-f6cf-450d-bb28-eea71d0690d2", // FK → service_connection.id · the receipt
  "lease_id": null,
  "lease_until": null
}
```
→ a `debrid_connection` row is created with the same id `1f81b13d-…` (shared-PK extension,
[T1](T1-data-model.md)), and the client gets `200` + the `ConnectionSummary`. Any later `complete` for
`ea36d1c2-…` short-circuits in `find` and returns this same summary without touching Real-Debrid.

## Design notes

1. **Resource-linking only; the owner is an input, not an outcome.** `start(userId)` takes the
   authenticated principal and `user_id` is `NOT NULL` from the first `INSERT`. There is no anonymous
   sign-in path and no `app_user` / `login_identity` creation here — authentication is
   [T2](T2-identity-and-security.md)'s, and this thread only attaches a `service_connection` to the
   user who is already signed in.
2. **Idempotent at the row, not just the SQL.** The polling client may fire `complete` again after the
   link succeeds (slow response, retry). `find` returns a `Completed` attempt straight to a
   `ConnectionSummary`, so no second token exchange or connection write happens; the fenced `complete`
   `UPDATE` (same `lease_id`, `lease_until` + `expires_at` in the future) is the backstop if two polls
   somehow both reach the write.
3. **Where secrets live at each moment.** Mid-flight secrets sit encrypted in
   `real_debrid_device_authorization.state`; on completion they move (re-encrypted) into
   `service_connection.credentials` and `state` is nulled. The attempt row never retains a usable
   secret past completion. Ongoing token refresh of the stored connection is
   [T4](T4-credentials-and-encryption.md)'s `refresh_lease_*` single-flight, not this flow.
4. **Lease vs. expiry are different clocks.** `lease_until` fences *concurrent polls* (seconds, from
   `app.real-debrid.authorization-lease`, validated `≥ 1s`); `expires_at` is the *device code's life*
   (minutes). A freed/expired lease lets the next poll proceed; a passed `expires_at` kills the attempt
   entirely (invisible to `find`, swept by `deleteExpired`).
5. **Expired tokens are a hard stop, not a silent link.** If the exchanged token's `tokens_expire_at`
   is already in the past, `complete` raises `DeviceAuthorizationExpired` (`410 Gone`) rather than
   store a dead credential; a lost checkpoint fence raises `DeviceAuthorizationConflict` (`409`).

## Source files (where this lives in the code)

**Device-authorization engine** (module `connectors/real-debrid`, package `vault.medialibrary.authorization`)
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationService.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationService.kt) — orchestrates start / poll / complete / cancel.
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationRepository.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationRepository.kt) — the `real_debrid_device_authorization` row (create / claim / checkpoint / complete / release / cancel / deleteExpired).
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationState.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationState.kt) — the sealed stages + Jackson `stage` polymorphism.
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationStateCodec.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationStateCodec.kt) — encrypts the stage via the shared codec; unknown stage → expired.
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationSettings.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationSettings.kt) — `app.real-debrid.authorization-lease` (the poll lease).
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationFailure.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationFailure.kt) — `DeviceAuthorizationExpired` (410) / `DeviceAuthorizationConflict` (409).
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/ConnectionAuthorizationController.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/ConnectionAuthorizationController.kt) — the routes `POST`, `POST /{id}/complete`, `DELETE /{id}` under `/api/connections/real-debrid/authorizations`.

**Provider & connection write**
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridClient.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridClient.kt) — device-code / credentials / token / user calls + the `verification_url` host check ([T5](T5-provider-adapters.md)).
- [`features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionRepository.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionRepository.kt) — `connectDebrid` upserts `service_connection` + `debrid_connection` ([T6](T6-connections-and-reads.md)).

**Schema**
- [`platform/persistence/src/main/resources/db/migration/V1__create_application.sql`](../../platform/persistence/src/main/resources/db/migration/V1__create_application.sql) — `real_debrid_device_authorization`, `service_connection`, `debrid_connection`.

*(Per-file sha + status is in the frontmatter; the whole `authorization/` package and the schema are committed at 03ffcfb.)*
</content>
</invoke>
