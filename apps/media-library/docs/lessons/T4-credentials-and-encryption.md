---
sources:
  - path: platform/persistence/src/main/resources/db/migration/V1__create_application.sql
    status: tracked / committed at 03ffcfb
    source_sha256: 68ef7a398013ea2bd01b1056d0e50fdde43525ffa0f759ff9a123f12e7f94edb
    source_bytes: 6866
  - path: platform/crypto/src/main/kotlin/vault/medialibrary/credentials/CredentialCodec.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 4e0a9a7f779d267536a40393641c5aee217ca6fdc083c251221e1c7be3bd854b
    source_bytes: 1078
  - path: platform/crypto/src/main/kotlin/vault/medialibrary/credentials/CredentialSettings.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 283c959b9871a43fe95266b32047d42f4b2ea093beff5fc7be9361281f0d4a09
    source_bytes: 475
  - path: platform/crypto/src/main/kotlin/vault/medialibrary/credentials/CryptoConfiguration.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 61885ffe263b3f9bd072284155ea36bc4f2cdcede49c0d9e33e2880c1f6055b3
    source_bytes: 1209
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/RealDebridAccess.kt
    status: tracked / committed at 03ffcfb
    source_sha256: ca188cec545709fd0f1b6c3446cabc55592701799f3bff8c98828f0eb6ad4c0d
    source_bytes: 4511
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridCredentials.kt
    status: tracked / committed at 03ffcfb
    source_sha256: adb30c7b2069cca68c86704e4f3c7b5e922cc32bcc4c58bc2f4f87e0a13056be
    source_bytes: 281
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridModels.kt
    status: tracked / committed at 03ffcfb
    source_sha256: fe7809f0495a67c65e4b6ac03764cefd5a2425b910ff164e922bd83028258200
    source_bytes: 1780
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionRepository.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 452678c22ceb193fc676e2737313ce9d83db3395e3c16c018d1a41b31984c2df
    source_bytes: 6292
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionSettings.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 296f78af35af8c5da9596e4281e6a9985deac6b2bbdb0a1fc136886967ed3544
    source_bytes: 541
  - path: app/src/main/resources/application.yaml
    status: tracked / committed at 03ffcfb
    source_sha256: f1e0eab0b46278405f80d76c2f5fdab1df49fbc80099320acdff63432e761358
    source_bytes: 6866
repo_head: 03ffcfb
generated_utc: 2026-11-27T12:57:15Z
note: sources are tracked and committed at 03ffcfb (the platform/crypto package, RealDebridAccess,
  the connections repository/settings, V1 and application.yaml). Each sha is this doc's snapshot —
  re-hash (`shasum -a 256`) and compare before trusting; a mismatch means the code moved and this
  doc may be stale.
---

# Thread 4 — Credentials & encryption

`~10 min read.` **How a connection's secret is stored so a DB dump yields nothing, and renewed so two
concurrent renewals can't collide.** Scope: the shared AEAD `CredentialCodec` (Google Tink), the
serialized credentials blob that lands in `service_connection.credentials`, and the single-flight
**refresh lease** that fences concurrent token renewal. This is the **`platform/crypto`** module — a
platform primitive shared by every connector, not Real-Debrid-specific. The `service_connection`
columns (`credentials`, `authorization_generation`, `refresh_lease_id/until`, the paired `CHECK`) are
[T1](T1-data-model.md)'s; the *read* that first finds an expired token and triggers a refresh is
[T6](T6-connections-and-reads.md)'s; the device flow that first writes a blob is
[T3](T3-connect-an-account.md)'s; the Real-Debrid HTTP calls (token/refresh) are
[T5](T5-provider-adapters.md)'s. All cross-referenced, not re-explained here.

**Related:** [T1 — Data Model](T1-data-model.md) · [T3 — Connect a Real-Debrid account](T3-connect-an-account.md) ·
[T5 — Provider adapters](T5-provider-adapters.md) · [T6 — Connections & reads](T6-connections-and-reads.md).
The codec lives in **`platform/crypto`** (package `vault.medialibrary.credentials`); the refresh
*logic* lives in **`connectors/real-debrid`** (`RealDebridAccess`) over the **`features/connections`**
repository.

## Concepts first (the vocabulary this flow assumes)

**`authorized()` — the single entry point for an authenticated provider call.**
- A caller ([T6](T6-connections-and-reads.md)) invokes `RealDebridAccess.authorized(connection, operation)`,
  passing an `operation` lambda that receives a valid access token and makes the actual API call.
- `authorized()` decodes the stored blob, hands the token to `operation`, and owns the refresh decision
  — the caller never sees tokens or expiry. `refresh()`, the single-flight path below, is what it calls
  when renewal is needed; everything else in this doc is what it does internally.

**`CredentialCodec` — the one AEAD gate for every stored secret.**
- A `@Component` in `platform/crypto` that serializes any object to JSON bytes, then encrypts with a
  Google Tink `Aead` primitive; `decode` reverses it. `encode(state)` and `decode(bytes, type)` are
  the only entry points, so no secret reaches a column un-encrypted.
- AEAD is *authenticated* encryption: the ciphertext carries an auth tag, so a tampered or truncated
  blob fails to decrypt rather than yielding garbage plaintext — a flipped byte in the DB is caught
  and surfaced as an opaque `IllegalStateException`, never silently used.
- Both entry points accept optional `associatedData` (default empty) — associated data that is
  authenticated but not encrypted, so a blob can be cryptographically bound to its context if a caller
  chooses; today's callers use the empty default.
- Shared, not debrid-specific: the same codec encrypts the in-flight device-login `state`
  ([T3](T3-connect-an-account.md)) and the durable connection `credentials` here. This module is its
  home; other modules depend on it.

**Tink `Aead` + a JSON keyset — a library primitive with built-in key rotation.**
- `CryptoConfiguration` exposes one `@Bean credentialAead`: it parses `app.credentials.encryption-key`
  as a **Tink AEAD JSON keyset** (`TinkJsonProtoKeysetFormat.parseKeyset`) and hands back the keyset's
  primitive. `AeadConfig.register()` runs once in the config's companion `init`.
- A Tink *keyset* is a set of keys with one **primary**: `encrypt` always uses the primary, while
  `decrypt` tries every key whose id matches the ciphertext prefix. That is what lets a new key be
  rolled in as primary while old ciphertext still decrypts under the retired keys — rotation without a
  re-encrypt migration.
- Each key carries its own AEAD type and parameters (e.g. AES-GCM / AES-GCM-SIV), so the algorithm is a
  property of the keyset, not hard-coded in the app. Tink owns IV generation, tagging and key-id
  framing; no cipher is hand-assembled here.
- *Trade-off:* the key material is a JSON keyset blob, heavier to provision than a bare 32-byte string
  — but it buys multi-key rotation and algorithm agility for free, and a malformed keyset fails fast
  at bean construction (`IllegalArgumentException`, "must be a valid Tink AEAD JSON keyset").

**The encryption key — `app.credentials.encryption-key`, out of the database.**
- `CredentialSettings` binds `app.credentials.encryption-key` (`@NotBlank`), sourced from env
  `CONNECTION_ENCRYPTION_KEY` (`application.yaml`). It lives in the app process's environment, never in
  PostgreSQL.
- That separation is the whole point: a database dump contains only ciphertext and no means to read
  it — not from a DBA, a backup, or a dumped volume.

**The credentials blob (`RealDebridCredentials`) — one opaque column, any provider shape.**
- The stored secret is a `RealDebridCredentials` object — `client` (the per-attempt OAuth
  `client_id`/`client_secret`), `tokens` (`access_token`/`refresh_token` + raw lifetime/type), and a
  computed `expiresAt` — serialized to JSON and encrypted into the single `credentials` `bytea`.
- One encrypted column fits every provider's differently-shaped secret (OAuth here; a future API-key
  provider would store `{key}`), which is why the schema avoids per-provider typed columns — see the
  blob rationale in [T1](T1-data-model.md).
- Persisted JSON field names (`client`, `tokens`, `expiresAt`) are stable; Kotlin package/class names
  aren't stored, so the blob survives refactors. Secret-bearing wire types omit `toString()`, so a raw
  token can't leak into a log line.

**Access token vs refresh token — and why renewal is dangerous.**
- The `access_token` is short-lived (`expiresAt` = `now + expires_in` at issue); the `refresh_token`
  buys a new one without re-approval.
- *Unstated premise:* Real-Debrid rotates the refresh token on redemption — each successful refresh
  returns a **new** `refresh_token` and invalidates the old, so a refresh token is effectively single-use.
- Therefore two refreshes firing with the *same* stored refresh token race: the provider rotates once
  and rejects the other, stranding a token the app then tries to persist, and the connection would need
  a full reconnect. That collision is exactly what the lease prevents.

**The refresh lease — single-flight renewal across pods.**
- *Unstated premise:* the app runs as several instances (pods) and [T6](T6-connections-and-reads.md)
  reads fire concurrently — so two expired-token reads on different pods can both decide to refresh the
  same connection at the same instant.
- A *lease* is a timed "I'm refreshing this connection until T" claim, held in `refresh_lease_id` /
  `refresh_lease_until` on `service_connection`. At most one holder refreshes; a loser then re-reads and
  either reuses the winner's freshly-stored result, raises `ConnectionReauthorizationRequired` (the
  connection was reconnected meanwhile — see `authorization_generation` below), or gets `ConnectionBusy`
  (a refresh is in flight and no newer credentials are visible yet) and retries. No in-process waiting.
- `app.connections.refresh-lease` (default 60s, `ConnectionSettings`, validated `≥ 1s`) bounds the
  claim. A refresher that crashes mid-flight leaves a lease that expires on its own, so the next caller
  reclaims — the fence self-heals without a janitor.

**The ciphertext-equality fence — compare-and-swap on the exact bytes read.**
- Every lease operation carries `credentials = <the bytes I read>` as a predicate. Because Tink
  encryption produces a fresh IV per call, the stored bytes act as a per-write version stamp: if
  anyone refreshed or reauthorized since this caller read the row, the column no longer matches and the
  write is refused.
- It fences two distinct events at once — a concurrent refresh (new tokens) and a concurrent
  reauthorization ([T3](T3-connect-an-account.md) overwrites `credentials`) — without a separate
  version column.

**`authorization_generation` — the credential version, orthogonal to refresh.**
- A `uuidv7` on `service_connection` that rotates on **reconnect/reauthorization** and is left
  untouched by ordinary token refresh. It is a property of the *credentials*, not of a scan — its home
  and full rationale are [T1](T1-data-model.md)'s.
- Refresh preserves it (same authorization, newer access token); reconnect bumps it (a new
  authorization) and thereby invalidates in-flight work that captured the old value. The refresh path
  reads it to tell "someone refreshed" (same generation, new ciphertext → reusable) from "someone
  reconnected" (generation changed → the held credentials are superseded).

**The paired lease `CHECK` — no half-set lease.**
- `CHECK ((refresh_lease_id IS NULL) = (refresh_lease_until IS NULL))` forces both lease fields set or
  cleared together; an id without an expiry (or vice-versa) is meaningless and can't be stored. Its
  home with the other `service_connection` constraints is [T1](T1-data-model.md).

## Flow — single-flight refresh under two concurrent reads

```mermaid
sequenceDiagram
    participant A as RealDebridAccess.refresh() — call A
    participant B as RealDebridAccess.refresh() — call B
    participant DB as PostgreSQL (service_connection)
    participant RD as Real-Debrid API (T5)

    Note over A,B: two concurrent expired-token reads (T6), both decoded c0, saw expiresAt ≤ now

    A->>DB: claimRefresh (SET lease WHERE credentials = c0 AND lease free)
    B->>DB: claimRefresh (same predicate)
    DB-->>A: 1 row — lease won (lease_id L1)
    DB-->>B: null — lease already held

    A->>RD: refresh(client, refresh_token_0)
    RD-->>A: new access/refresh tokens
    A->>DB: saveRefreshed (SET credentials = c1, clear lease WHERE lease_id = L1 AND lease_until > now AND credentials = c0)
    DB-->>A: 1 row changed → ok

    B->>DB: re-read current row
    DB-->>B: credentials = c1, same authorization_generation
    Note over B: c1 ≠ c0 and token not expired → reuse winner's result, no RD call
```

Call A and call B are two concurrent invocations of `RealDebridAccess.refresh()` (one per read). The
`refresh(client, refresh_token)` HTTP call lands on Real-Debrid's adapter
([T5](T5-provider-adapters.md)). On any failure after a successful claim, the winner's
`withLeaseCleanup` wrapper (run the body, release the lease on any thrown failure) calls
`releaseRefresh` so the connection isn't stranded under a live lease until the TTL; a provider
`RealDebridAuthorizationRejected` is surfaced as `ConnectionReauthorizationRequired` instead.

## The credentials blob — `RealDebridCredentials` field usage & why

Serialized to JSON, then AEAD-encrypted into `service_connection.credentials`. The `client` and
`tokens` JSON objects are the `DeviceCredentials` and `RealDebridTokens` wire types from
`RealDebridModels`.

| Field | Usage | Why |
|---|---|---|
| `client.clientId` / `client.clientSecret` | the per-attempt OAuth client Real-Debrid minted for this connection | needed to redeem the refresh token; minted unique per connection during the device flow ([T3](T3-connect-an-account.md)) |
| `tokens.accessToken` | the bearer token for Real-Debrid API calls | handed to the `operation` lambda by `authorized()` |
| `tokens.refreshToken` | renews the access token without re-approval | rotates on each refresh → renewal must be single-flight |
| `tokens.expiresIn` / `tokens.tokenType` | the provider's raw token lifetime + type | `expiresIn` feeds the computed `expiresAt`; a non-`Bearer` type is rejected at the adapter ([T5](T5-provider-adapters.md)) |
| `expiresAt` | `Instant` = issue time + `expires_in` | the app's own expiry clock; `authorized()` compares it to `now` to decide whether to refresh pre-emptively |

**The blob is opaque to SQL; only the app, holding the keyset, can read or shape it.**

## The refresh-lease methods — what each fences on

`ConnectionRepository` (`features/connections`), keyed off the `ServiceConnectionRecord` the caller
already read. `uuidv7()` and timestamps are generated by PostgreSQL in the statement.

| Method | SQL guard (beyond `id` / `user_id`) | Why |
|---|---|---|
| `claimRefresh` | `credentials = c0` **and** (`refresh_lease_until IS NULL OR <= now`) → sets `lease_id = uuidv7()`, `lease_until = now + refresh-lease`; `RETURNING *` | wins the lease only if unleased/expired *and* the credentials haven't changed under it; returns the locked row or null |
| `saveRefreshed` | `lease_id = L1` **and** `lease_until > now` **and** `credentials = c0` → writes new `credentials`, clears lease | the winner commits only while it still holds a live lease over the same bytes it refreshed; otherwise `ConnectionBusy` |
| `releaseRefresh` | `lease_id = L1` → clears lease | failure cleanup; scoped to the holder's own id so it can't clear someone else's lease |

**None of these touch `authorization_generation` — refresh is not reauthorization.**

## Example flow (concrete values)

UUIDs are real; Real-Debrid token strings keep the provider's formats. Decoded blobs are shown in
plaintext for illustration — on disk `credentials` is ciphertext. Inline `//` notes mark
**generated / PK / FK**.

**Step 1 — a linked connection with a valid token (the receipt of [T3](T3-connect-an-account.md)).**

`service_connection` (credential columns; full table in [T1](T1-data-model.md))
```json
{
  "id": "2184ed74-771a-4649-9d53-3e9a4c7f28d8",             // PK · generated (uuidv7)
  "credentials": "<AEAD ciphertext c0>",                     // encrypted RealDebridCredentials
  "authorization_generation": "a6f687a0-2cc9-4a58-9f02-dfce0db2741b", // generated; rotates on reconnect only
  "refresh_lease_id": null,
  "refresh_lease_until": null
}
```
decoded `c0` (never stored in the clear)
```json
{
  "client":  { "clientId": "ABCDEF0123456789", "clientSecret": "s3cr3t-device-secret-0" },
  "tokens":  { "accessToken": "RD-ACCESS-0", "refreshToken": "RD-REFRESH-0", "expiresIn": 3600, "tokenType": "Bearer" },
  "expiresAt": "2026-11-27T15:00:00Z"
}
```

**Step 2 — two reads see the token expired and both call `refresh()`; one wins the lease.**

`service_connection` after the winning `claimRefresh`
```json
{
  "id": "2184ed74-771a-4649-9d53-3e9a4c7f28d8",             // PK
  "credentials": "<AEAD ciphertext c0>",                     // unchanged — fenced on in the claim
  "authorization_generation": "a6f687a0-2cc9-4a58-9f02-dfce0db2741b", // unchanged
  "refresh_lease_id": "369cffe3-874d-443d-a8b2-6d1e1e66fe38", // generated (uuidv7) on claim
  "refresh_lease_until": "2026-11-27T15:04:30Z"             // now (≈15:03:30Z) + refresh-lease (configured 60s)
}
```
→ the loser's `claimRefresh` matches no free lease and returns null.

**Step 3 — the winner refreshes at Real-Debrid and commits new ciphertext.**

decoded new credentials `c1` (refresh token rotated)
```json
{
  "client":  { "clientId": "ABCDEF0123456789", "clientSecret": "s3cr3t-device-secret-0" },
  "tokens":  { "accessToken": "RD-ACCESS-1", "refreshToken": "RD-REFRESH-1", "expiresIn": 3600, "tokenType": "Bearer" },
  "expiresAt": "2026-11-27T16:03:30Z"
}
```
`service_connection` after `saveRefreshed`
```json
{
  "id": "2184ed74-771a-4649-9d53-3e9a4c7f28d8",             // PK
  "credentials": "<AEAD ciphertext c1>",                     // new bytes (new tokens + fresh IV)
  "authorization_generation": "a6f687a0-2cc9-4a58-9f02-dfce0db2741b", // UNCHANGED — refresh ≠ reauthorization
  "refresh_lease_id": null,                                 // lease released in the same write
  "refresh_lease_until": null
}
```

**Step 4 — the loser re-reads and reuses the winner's result, hitting no provider.**

The loser's `refresh()` re-reads the row: `authorization_generation` is unchanged (so not a reconnect)
but `credentials` is now `c1 ≠ c0` and decodes to a token whose `expiresAt` is in the future → it
returns `c1` directly. Had the generation instead changed, it would raise
`ConnectionReauthorizationRequired`; had nothing changed, `ConnectionBusy`.

**Step 5 (contrast) — a reconnect bumps the generation and fences in-flight work.**

If the user reconnected instead of the token merely expiring, `connectDebrid`
([T3](T3-connect-an-account.md) / [T6](T6-connections-and-reads.md)) overwrites `credentials` **and**
rotates `authorization_generation` → `27c3f6b2-c42d-4137-a32d-bad7a3a2ec34`. Any refresh or scan still
carrying `a6f687a0-…` is now fenced out — the authorization it was built on is gone.

## Design notes

1. **Why the ciphertext is the fence, not a version column.** `credentials` changing *is* the signal
   that someone refreshed or reauthorized, and Tink's per-call random IV makes each stored blob a
   unique compare-and-swap token — so no separate version column is needed.
   `authorization_generation` then tells the two apart: refresh keeps it, reconnect bumps it.
2. **Why a Tink keyset, not a bare key or DB encryption.** A keyset gives multi-key rotation and
   algorithm agility inside a library-owned primitive — a new primary key decrypts old ciphertext
   under retired keys, no migration. Holding that keyset only in the app's environment keeps plaintext
   out of PostgreSQL entirely; a DB-native scheme would place key material next to the data it protects.
3. **Lease vs. token expiry are different clocks.** `refresh_lease_until` fences *concurrent
   refreshers* (seconds, self-expiring); `expiresAt` inside the blob is the *access token's* life (an
   hour). A freed/expired lease lets the next caller refresh; a passed `expiresAt` is what makes a read
   decide to refresh at all.
4. **Pre-emptive vs. reactive refresh.** `authorized()` refreshes up front when `expiresAt ≤ now`, and
   also reactively if a live call returns `RealDebridAuthorizationRejected` (the provider revoked the
   token early). Both funnel through the same single-flight `refresh()`.
5. **Secrets never log.** Secret-bearing wire types omit `toString()`, and the only on-disk form is
   AEAD ciphertext. Combined with the shared redaction serializer (project logging rule), a token has
   no path into a log line.

## Source files (where this lives in the code)

**Encryption (the shared codec + its keyset)** — module `platform/crypto`, package `vault.medialibrary.credentials`
- [`platform/crypto/src/main/kotlin/vault/medialibrary/credentials/CredentialCodec.kt`](../../platform/crypto/src/main/kotlin/vault/medialibrary/credentials/CredentialCodec.kt) — AEAD encode/decode over JSON (optional associated data).
- [`platform/crypto/src/main/kotlin/vault/medialibrary/credentials/CryptoConfiguration.kt`](../../platform/crypto/src/main/kotlin/vault/medialibrary/credentials/CryptoConfiguration.kt) — parses the Tink JSON keyset into the `Aead` bean.
- [`platform/crypto/src/main/kotlin/vault/medialibrary/credentials/CredentialSettings.kt`](../../platform/crypto/src/main/kotlin/vault/medialibrary/credentials/CredentialSettings.kt) — binds `app.credentials.encryption-key`.
- [`app/src/main/resources/application.yaml`](../../app/src/main/resources/application.yaml) — `app.credentials.encryption-key` (env `CONNECTION_ENCRYPTION_KEY`), `app.connections.refresh-lease`.

**The stored blob (what gets encrypted)** — module `connectors/real-debrid`
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridCredentials.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridCredentials.kt) — the persisted shape.
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridModels.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridModels.kt) — `DeviceCredentials` / `RealDebridTokens` sub-objects.

**The refresh lease (single-flight renewal)**
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/RealDebridAccess.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/RealDebridAccess.kt) — `authorized()` / `refresh()` orchestration ([T6](T6-connections-and-reads.md)).
- [`features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionRepository.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionRepository.kt) — `claimRefresh` / `saveRefreshed` / `releaseRefresh` (and `connectDebrid`, the reconnect bump).
- [`features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionSettings.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionSettings.kt) — `app.connections.refresh-lease`, the lease duration.

**Schema (columns, constraints)**
- [`platform/persistence/src/main/resources/db/migration/V1__create_application.sql`](../../platform/persistence/src/main/resources/db/migration/V1__create_application.sql) — `service_connection.credentials` / `authorization_generation` / `refresh_lease_id` / `refresh_lease_until` and the paired `CHECK` ([T1](T1-data-model.md)).
</content>
