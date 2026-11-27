---
repo_head: 03ffcfb
generated_utc: 2026-11-27T12:59:47Z
note: >-
  Every source below is tracked and committed at 03ffcfb. The sha/bytes pairs are a snapshot — re-hash
  (`shasum -a 256 <file>`) and re-check tracking (`git ls-files --error-unmatch <file>`) before
  trusting this doc. A mismatch means the capability-routing layer moved and this doc may be stale.
sources:
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 2c2e5db3fa93538518937f5487444bafbb8d2fe468c322595e04611357fd0b68
    source_bytes: 2473
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityRouting.kt
    status: tracked / committed at 03ffcfb
    source_sha256: e4c13308e95b20ffcf6a005d3453deb60b6eca6a8633e2219d2beff7dc9d75d6
    source_bytes: 3766
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionController.kt
    status: tracked / committed at 03ffcfb
    source_sha256: ba1e6ae65e253ba8b93fcef6fe44e74e9b54fcf1b3142c92c9b6ee6befe9570b
    source_bytes: 1100
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionRepository.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 452678c22ceb193fc676e2737313ce9d83db3395e3c16c018d1a41b31984c2df
    source_bytes: 6292
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionFailure.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 39e1958403ab9d479c175ea114e065f439f71fcf0cd0a36c72406c3964080314
    source_bytes: 784
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionSettings.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 296f78af35af8c5da9596e4281e6a9985deac6b2bbdb0a1fc136886967ed3544
    source_bytes: 541
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/RealDebridCapabilityAdapters.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 4915fc054303661358391e75cba0aa76d167e6414914f6b7cdb1721045abcd31
    source_bytes: 3908
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/RealDebridAccess.kt
    status: tracked / committed at 03ffcfb
    source_sha256: ca188cec545709fd0f1b6c3446cabc55592701799f3bff8c98828f0eb6ad4c0d
    source_bytes: 4511
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/ConnectionTorrentsService.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 6cb8a0122eb9728a5904feaffb09a25fbd92cd2ebb9d59e7134e3309d12bdfba
    source_bytes: 1221
  - path: platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 416df946716cfedcb0974778b4a63b0b05e53bb6659e075d0e5c8821fdab3448
    source_bytes: 963
  - path: app/src/main/kotlin/vault/medialibrary/web/ApiExceptionHandler.kt
    status: tracked / committed at 03ffcfb
    source_sha256: b0ea04787c90ce8a74ce8ac2b642eb19b847d2f7638c50c44e436047abfb1549
    source_bytes: 2313
  - path: platform/persistence/src/main/resources/db/migration/V1__create_application.sql
    status: tracked / committed at 03ffcfb
    source_sha256: 68ef7a398013ea2bd01b1056d0e50fdde43525ffa0f759ff9a123f12e7f94edb
    source_bytes: 6866
---

# Thread 6 — Connections & reads (capability routing)

`~11 min read.` Axiom: **"What is a *generic* connection versus its *provider* adapter — and how does a
torrent read refresh an expired token under concurrency without leaking another user's data?"** This
module (`apps/media-library`) is now the home of the **capability-routing** layer: features call a
provider-neutral capability (list inventory, read source details, resolve playback), and
`CapabilityRouting` resolves the owning connection, fences it, and dispatches by `provider` to the
registered connector adapter — so `features/*` never imports Real-Debrid. Scope: the capability ports
and router (`features/connections`), the ownership-scoped repository and many-to-many `connect`, the
two HTTP routes, and the Real-Debrid token read + **single-flight refresh lease**
(`connectors/real-debrid`).

**Deferred:** the `service_connection`/`debrid_connection` *columns* themselves (→
[T1](T1-data-model.md)); the AES-GCM `CredentialCodec` and the exact lease SQL mechanics (→
[T4](T4-credentials-and-encryption.md)); the Real-Debrid HTTP client's validation/pacing/`401` mapping
(→ [T5](T5-provider-adapters.md)); who the principal is and the allowlist gate that already ran at HTTP
(→ [T2](T2-identity-and-security.md)); how an account first gets linked — the device grant,
`ConnectionAuthorizationController`, and `connectDebrid` (→ [T3](T3-connect-an-account.md)); the scan
that *consumes* the inventory capability (→ [T8](T8-the-scan.md)). The module-graph view of this
ports/adapters split — which Gradle module depends on which — is [A1 — Module Architecture](A1-module-architecture.md); this
thread owns the runtime behaviour, not the build graph.

**Related:** [A1 — Module Architecture](A1-module-architecture.md) · [T1 — Data Model](T1-data-model.md) · [T2 — Identity & Security](T2-identity-and-security.md) · [T3 — Connect an Account](T3-connect-an-account.md) · [T4 — Credentials & Encryption](T4-credentials-and-encryption.md) · [T5 — Provider Adapters](T5-provider-adapters.md) · [T8 — The Scan](T8-the-scan.md).

## Concepts first (the vocabulary this layer assumes)

**Capability port — a provider-neutral interface a feature depends on, never a concrete provider.**
- *Premise:* the scan (T8), identification (T9) and playback all need to "list inventory", "read source
  details", "resolve a stream" from *a* connected debrid account. If each imported `RealDebridClient`
  directly, adding a second provider — or testing a feature — would mean touching every feature.
- So `features/connections` declares the capabilities as interfaces in `CapabilityPorts.kt`, in two
  tiers: a **feature-facing** port the features call (`InventorySource`, `SourceDetailsReader`,
  `PlaybackSource`, `ExpiredAuthorizationCleaner`) and a **provider-facing** port a connector
  implements (`ProviderInventorySource`, `ProviderSourceDetailsReader`, `ProviderPlaybackSource`). The
  payload types (`DebridInventoryPage`, `PlayableSource`, `ResolvedStream`) live in `platform/common`
  so neither side owns a provider shape.
- The two tiers differ by *what they take*. A feature-facing port takes **identity** (`userId`,
  `connectionId`, optional `authorizationGeneration`) because it must resolve and fence ownership
  first. A provider-facing port takes an already-resolved `ServiceConnectionRecord` — the connector
  never sees a `userId` or does an ownership check; it is handed a fenced row and a token problem.

**`CapabilityRouting` — the `@Primary` implementation of every feature-facing port.**
- One `Routing*` class per capability (`RoutingInventorySource`, `RoutingSourceDetailsReader`,
  `RoutingPlaybackSource`), each `@Primary @Component`, so a feature that injects `InventorySource`
  gets the router, not an adapter.
- Spring injects `ConnectionRepository` plus a `List<ProviderInventorySource>` (all connector adapter
  beans). At construction `indexByProvider` builds a `Map<ServiceProvider, adapter>` and `check(...)`s
  that no two adapters claim the same `provider` — a duplicate is a **startup** `IllegalStateException`,
  not a runtime surprise.
- Each call does the same three steps: **resolve** (`findOwned(userId, connectionId)` or
  `ConnectionNotFound`), **fence** (if a non-null `authorizationGeneration` no longer matches →
  `ConnectionReauthorizationRequired`), **dispatch** (`byProvider[connection.provider]` → the adapter,
  passing the loaded record; an unknown provider is also `ConnectionNotFound`). Ownership and fencing
  happen **once, centrally**, before any provider code runs.

**Ports & adapters (hexagonal), wired by Spring DI.** The feature holds the ports; the connector holds
the adapters *and* depends on the feature's port interfaces — the compile arrow points inward
(`connectors/real-debrid` → `features/connections`), never outward. This is the dependency inversion
that keeps `features/*` free of any `provider/realdebrid` import. (Module graph: [A1 — Module Architecture](A1-module-architecture.md).)

**Many-to-many ownership — a connection belongs to a `(user, provider, account)` triple, not an account.**
- `service_connection` is `UNIQUE (user_id, provider, external_account_id)`. `connectDebrid` upserts on
  that key: `onConflict(user_id, provider, external_account_id) doUpdate` the credentials and rotate
  `authorization_generation`. **This replaced one-owner-per-account** (the former key omitted
  `user_id`, so only a single app user could ever hold a given Real-Debrid account).
- Now **several users may link one account** (each gets their own row and their own encrypted
  credentials) and **one user may link several accounts**. Relinking an account a user already owns
  replaces *that user's* credentials only — it never touches another user's row for the same account.
- Every read/write is still scoped by `user_id`, so the many-to-many is invisible across users: a
  connection id you don't own returns no row (see below).

**Ownership-scoped queries — a user only ever sees their own connections.**
- `ConnectionRepository` carries `user_id` in every `WHERE`: `findByUserId` lists,
  `findOwned(userId, id)` loads one, `deleteOwned(userId, id)` removes one. `user_id` is
  `principal.userId` from the authenticated `AppPrincipal` (→ [T2](T2-identity-and-security.md)).
- A foreign/unknown id returns **no row**, surfacing as `ConnectionNotFound` (`404`) — identical to a
  nonexistent id. The id space is not an existence oracle, and there is no "exists but forbidden"
  signal. The list projection `ConnectionSummary(id, externalAccountId, provider)` omits the
  `credentials` blob, so listing can never spill a secret.

**`RealDebridAccess.authorized { token -> … }` — the connector's guarded read + refresh wrapper.**
- The single choke point for "run this operation with a valid Real-Debrid access token." Two overloads:
  one takes `(userId, connectionId, generation?)` and resolves+fences itself (used by the direct
  `ConnectionTorrentsService` read); one takes an already-resolved `ServiceConnectionRecord` (used by
  the capability adapters, since the router already resolved and fenced it).
- In order: reject if `provider != real_debrid` (`ConnectionNotFound` — the generic table can hold
  other providers); decrypt `credentials` via the shared codec (→ [T4](T4-credentials-and-encryption.md));
  then either refresh-first-or-run.

**Two refresh triggers — proactive expiry and reactive `401`.**
- *Proactive:* if the decrypted `expiresAt` is not after `now`, refresh first, then run with the new
  token. Avoids a guaranteed-to-fail call.
- *Reactive:* the token looked valid but the provider still answered `401`. `RealDebridClient` maps
  that to `RealDebridAuthorizationRejected` (→ [T5](T5-provider-adapters.md)); `authorized` catches it,
  refreshes **once**, and retries. A `401` on that retry becomes `ConnectionReauthorizationRequired` —
  the app does not loop on a token the provider keeps rejecting.

**Single-flight refresh lease — at most one refresh per connection at a time.** *(bespoke, and correct)*
- *Premise:* the app runs as several instances behind a load balancer, and a client (or a scan page
  loop) may fire several reads at once — so two requests, possibly on different pods, can observe the
  same expired token in the same instant.
- Real-Debrid's refresh **rotates** the refresh token: redeeming it invalidates the old one. Two
  concurrent refreshes mean the second redeems an already-rotated token and fails → that request errors
  and the connection is knocked into forced reauthorization.
- So refresh is *single-flight*: a request must first **claim a lease** (`refresh_lease_id` /
  `refresh_lease_until` on `service_connection`, duration `app.connections.refresh-lease`) before it
  may call the provider; only the holder writes the new credentials. The column definitions and paired
  `CHECK` are [T1](T1-data-model.md)'s; the claim/save/release SQL and its fences are detailed in
  [T4](T4-credentials-and-encryption.md). This thread owns *when and why* a read takes the lease — a
  deliberate bit of bespoke concurrency control, not a reach for a generic cache or queue.
- A loser of the race does not call the provider. It re-reads the row and either **piggybacks** on the
  winner's result (the credentials blob already rotated to a still-valid token → reuse it) or gives up
  with `ConnectionBusy` (winner still in flight) / `ConnectionReauthorizationRequired` (generation
  changed under it).

**`ConnectionBusy` vs `ConnectionReauthorizationRequired` — two different "try again".**
- `ConnectionBusy` (`409` + `Retry-After: 1`, type `…connection-busy`) = *transient*: someone else
  holds the refresh lease and hasn't published a token yet, or the blob shifted mid-write. The same
  call likely succeeds in a second.
- `ConnectionReauthorizationRequired` (`409`, type `…connection-reauthorization-required`) = *terminal
  for these credentials*: the provider rejected the refresh/retry, or the pinned generation changed. No
  retry helps; the user must link the account again (→ [T3](T3-connect-an-account.md)).

## Diagram — capability dispatch (features never touch Real-Debrid)

```mermaid
flowchart LR
    subgraph feats["features/* (provider-agnostic callers)"]
        SCAN["InventoryScanner · T8"]
        IDENT["EntryIdentifier · T9"]
        PLAY["PlaybackService"]
    end
    subgraph conn["features/connections (ports + router)"]
        PORTS["Capability ports<br/>InventorySource · SourceDetailsReader · PlaybackSource"]
        ROUTER["CapabilityRouting @Primary<br/>resolve ⟶ fence ⟶ dispatch by provider"]
        REPO["ConnectionRepository<br/>findOwned · lease SQL"]
    end
    subgraph rd["connectors/real-debrid (adapter)"]
        ADPT["RealDebridCapabilityAdapters<br/>provider = real_debrid"]
        ACC["RealDebridAccess<br/>token read + refresh"]
    end
    SCAN --> PORTS
    IDENT --> PORTS
    PLAY --> PORTS
    PORTS -. implemented by .-> ROUTER
    ROUTER --> REPO
    ROUTER -->|provider enum| ADPT
    ADPT --> ACC
    ACC --> REPO
```
The compile-time dependency runs *inward*: `connectors/real-debrid` implements the
`Provider*` interfaces declared in `features/connections`, so the feature module has no knowledge of
the connector. Swapping or adding a provider is a new adapter bean with a distinct `provider` value —
no feature changes.

## Diagram — the inventory read + refresh under contention

```mermaid
sequenceDiagram
    participant SCAN as InventoryScanner (T8)
    participant RT as RoutingInventorySource
    participant REPO as ConnectionRepository (PostgreSQL)
    participant ADPT as RealDebridInventorySource
    participant ACC as RealDebridAccess
    participant RD as Real-Debrid (T5)

    SCAN->>RT: listPage(userId, connId, page, limit, generation)
    RT->>REPO: findOwned(userId, connId)
    REPO-->>RT: ServiceConnectionRecord (or null → ConnectionNotFound 404)
    Note over RT: generation mismatch → ConnectionReauthorizationRequired 409
    Note over RT,ADPT: dispatched by connection.provider
    RT->>ADPT: listPage(connection, page, limit)
    ADPT->>ACC: authorized(connection) { token -> client.torrents(token,…) }
    Note over ACC: decrypt credentials (T4), expiresAt ≤ now → refresh first
    ACC->>REPO: claimRefresh(connection)  (UPDATE … WHERE lease free AND credentials = old)
    alt claim won (I hold the lease)
        REPO-->>ACC: row with refresh_lease_id set
        ACC->>RD: POST token (refresh grant, old refresh_token)
        RD-->>ACC: new access + refresh + expires_in
        ACC->>REPO: saveRefreshed(new credentials, clear lease)
        ACC->>RD: GET /torrents?page&limit  (new access token)
        RD-->>ACC: TorrentPage
        ACC-->>ADPT: TorrentPage → DebridInventoryPage
    else claim lost (another request/pod holds it)
        REPO-->>ACC: null → re-read current row
        alt generation changed under it
            ACC-->>ADPT: ConnectionReauthorizationRequired 409
        else winner already published a still-valid token
            Note over ACC: credentials rotated & not expired → piggyback, read with it
            ACC-->>ADPT: DebridInventoryPage
        else winner still in flight
            ACC-->>ADPT: ConnectionBusy → 409 + Retry-After: 1
        end
    end
```
A reactive refresh (token looked valid, provider returned `401`) enters the same `claimRefresh`
branch — the only difference is that the first `client.torrents` call threw
`RealDebridAuthorizationRejected` instead of the `expiresAt` check short-circuiting.

## Capability ports — feature-facing vs provider-facing

| Capability | Feature-facing port (what features inject) | Provider-facing port (what the connector implements) | Payload | Generation |
|---|---|---|---|---|
| Inventory (list torrents) | `InventorySource.listPage(userId, connId, page, limit, generation?)` | `ProviderInventorySource.listPage(connection, page, limit)` | `DebridInventoryPage` | optional |
| Source details (evidence for ID) | `SourceDetailsReader.readDetails(userId, connId, generation, sourceId)` | `ProviderSourceDetailsReader.readDetails(connection, sourceId)` | sanitized `JsonNode` (no links/creds) | required |
| Playback | `PlaybackSource.playableSource(…)` / `resolveStream(…)` | `ProviderPlaybackSource.playableSource(connection, sourceId)` / `resolveStream(connection, link)` | `PlayableSource` / `ResolvedStream` | required |
| Expired-auth cleanup | `ExpiredAuthorizationCleaner.deleteExpired()` | — (no routing; maintenance) | `Int` rows purged | — |

**Only `InventorySource` makes the generation optional** (a first/interactive list can run unpinned).
Details and playback demand a non-null generation, so the router always fences them — a read used as
*evidence* or to *hand out a stream* must be pinned to the credential version it was authorized under.

## Routing — resolve, fence, dispatch

| Router (`@Primary`) | Implements | Resolves & fences | Dispatches to |
|---|---|---|---|
| `RoutingInventorySource` | `InventorySource` | `findOwned` → `ConnectionNotFound`; generation guard → `ConnectionReauthorizationRequired` | `ProviderInventorySource` by `provider` (miss → `ConnectionNotFound`) |
| `RoutingSourceDetailsReader` | `SourceDetailsReader` | same | `ProviderSourceDetailsReader` by `provider` |
| `RoutingPlaybackSource` | `PlaybackSource` | same (per method) | `ProviderPlaybackSource` by `provider` |

The three share `resolveConnection(...)` and `indexByProvider(...)`; duplicate adapters for one provider
fail at construction, not on first request.

## HTTP routes — `ConnectionController`

Both routes take the authenticated `AppPrincipal` and delegate ownership to the repository.

| Route | Flow | Why |
|---|---|---|
| `GET /api/connections` | `findByUserId(principal.userId)` → `List<ConnectionSummary>` | ownership-scoped list; the summary omits `credentials`, so it can't leak a secret |
| `DELETE /api/connections/{id}` | `deleteOwned(principal.userId, id)` → `204` | scoped delete; a `0`-row delete throws `ConnectionNotFound` (`404`), so you can't delete — or confirm — another user's connection |

**There is no `GET …/torrents` HTTP route in this module.** The torrents read is a *capability*, not an
endpoint: `InventorySource.listPage` consumed internally by the T8 scan (→ [T8](T8-the-scan.md)).
`ConnectionTorrentsService` is a thin service variant that wraps the same `RealDebridAccess.authorized`
path and returns a raw `TorrentPage` (→ [T5](T5-provider-adapters.md)) for direct per-page reads; the
scan uses the provider-neutral `DebridInventoryPage` capability instead. The `POST` connect/relink and
device-grant routes live in `ConnectionAuthorizationController` (→ [T3](T3-connect-an-account.md)).

## The refresh lease — operations & fences

Usage only; the column definitions and `CHECK` are [T1](T1-data-model.md)'s, the SQL body and the
AES-GCM codec are [T4](T4-credentials-and-encryption.md)'s. Lease duration is
`app.connections.refresh-lease` (`ConnectionSettings`, `@DurationMin(1s)` — note it now lives with the
generic *connections* feature, not the Real-Debrid provider, because the lease is a connection concern).

| Operation | Guard it enforces | On failure |
|---|---|---|
| `claimRefresh(conn)` | takes the lease only if it's free/expired **and** `credentials` still equals what the caller read (`uuidv7()` lease id, `now + refresh-lease`) | returns null → caller re-reads (piggyback / `ConnectionBusy` / reauth) |
| `saveRefreshed(conn, new)` | writes new credentials + clears the lease only if the caller **still** holds the same `refresh_lease_id`, it hasn't expired, and `credentials` is unchanged | `≠1` row → `ConnectionBusy` |
| `releaseRefresh(conn)` | clears the lease if the caller still holds that `refresh_lease_id` | best-effort in `withLeaseCleanup`; a cleanup failure is attached as a suppressed exception |

**The `credentials = <what-I-read>` predicate on claim/save is also the reauthorization fence:** a
reconnect rewrites `credentials` and rotates `authorization_generation`, so a refresh racing a
reconnect can neither claim nor save — it is forced to re-read and re-evaluate.

## Failure surface → `ApiExceptionHandler` (global)

Failures flatten to a safe `ProblemDetail` in the **global** `@RestControllerAdvice`
(`@Order(HIGHEST_PRECEDENCE)`, `app/web`) — no longer a connection-scoped advice. Provider exceptions
can carry credential-bearing URLs or bodies, so their raw messages never reach the client (the mapping
mechanics are [T10](T10-api-and-errors.md)'s).

| Exception | Raised when | HTTP |
|---|---|---|
| `ConnectionNotFound` | id not owned, missing, or not a `real_debrid` connection (or no adapter for its provider) | `404` |
| `ConnectionBusy` | lease held by another refresh, or credentials shifted mid-write | `409` + `Retry-After: 1`, type `…connection-busy` |
| `ConnectionReauthorizationRequired` | provider rejected refresh/retry, or pinned generation changed | `409`, type `…connection-reauthorization-required` |
| `DebridProviderFailure` / `RestClientException` | provider misbehaved or the HTTP call failed | `502` (generic detail; never a raw provider body) |

## Example flow (concrete values)

UUIDs are real; `external_account_id` keeps Real-Debrid's numeric account id and the entry's
`sourceId` / `hash` keep RD's own formats. Inline `//` notes mark **generated / PK / FK**.

- **Alice** `191d88dd-05e4-409d-ad63-0b0b87ed1c3e` links RD account `12345678` → connection
  `88c59a0d-d49c-47b2-b598-8e41ea72194c`, generation `934147db-3564-45a7-82b4-0655d38e9285`.
- **Bob** `41019bb3-1e2d-4327-8dbc-0831889fbf0d` links **the same** account `12345678` → a *separate*
  connection `57a80178-21f0-4005-ba75-38835712db68`, generation
  `a2d7ebba-2897-4767-a8b7-0fb4ed3ea994`.
- **Mallory** `f098bbc5-282e-4248-8f9c-d742a8008931` links nothing.

**Step 0 — many-to-many.** Because `UNIQUE` is `(user_id, provider, external_account_id)`, Alice's and
Bob's rows coexist for account `12345678`, each with its own encrypted credentials. The old
one-owner-per-account key would have rejected the second link.

**Step 1 — list (ownership-scoped).** `GET /api/connections` as Alice → `findByUserId(191d88dd-…)`:

```json
[
  {
    "id": "88c59a0d-d49c-47b2-b598-8e41ea72194c",   // PK · Alice's connection
    "externalAccountId": "12345678",                 // RD account id
    "provider": "real_debrid"
  }
]
```
→ Bob's row `57a80178-…` never appears, though it points at the same RD account; no `credentials`
field.

**Step 2 — scan reads Alice's inventory; the stored token is expired.** `InventoryScanner` (T8) calls
`InventorySource.listPage(191d88dd-…, 88c59a0d-…, page=1, limit=100, generation=934147db-…)`.
`RoutingInventorySource` loads the owned row, the generation matches, and it dispatches to
`RealDebridInventorySource`, which calls `access.authorized(connection) { token -> client.torrents(…) }`.
`authorized` decrypts `credentials`, finds `expiresAt` in the past, and refreshes first. `claimRefresh`
wins the lease:

`service_connection` (lease now held)
```json
{
  "id": "88c59a0d-d49c-47b2-b598-8e41ea72194c",      // PK · shared by debrid_connection (T1)
  "user_id": "191d88dd-05e4-409d-ad63-0b0b87ed1c3e", // FK → app_user.id (scopes the claim)
  "provider": "real_debrid",
  "external_account_id": "12345678",
  "credentials": "<encrypted {client, tokens, expiresAt(past)}>", // unchanged — claim fenced on this exact blob
  "authorization_generation": "934147db-3564-45a7-82b4-0655d38e9285",
  "refresh_lease_id": "8d24f179-95a1-4f4b-8588-afcf910678c7",     // generated (uuidv7) on claim
  "refresh_lease_until": "2026-11-27T13:00:47Z"                   // now + app.connections.refresh-lease
}
```
→ any concurrent request now loses `claimRefresh` for this connection.

**Step 3 — refresh succeeds; token saved, lease cleared.** `provider.refresh(client, refreshToken)`
returns a new access/refresh pair; `saveRefreshed` writes it **only because** the caller still holds
`8d24f179-…` and the blob is unchanged.

`service_connection` (after save)
```json
{
  "id": "88c59a0d-d49c-47b2-b598-8e41ea72194c",      // PK
  "credentials": "<encrypted {client, tokens(new), expiresAt(now+expires_in)}>", // rotated
  "authorization_generation": "934147db-3564-45a7-82b4-0655d38e9285", // unchanged — refresh is not reauthorization
  "refresh_lease_id": null,                           // released
  "refresh_lease_until": null
}
```
Then `authorized` runs the operation with the new token; the adapter maps the RD `TorrentPage` to a
provider-neutral `DebridInventoryPage`:

```json
{
  "entries": [
    {
      "sourceId": "QKZ7X3M2N8ABCD",                   // RD source id → debrid_entry.source_id (T1/T8)
      "name": "Some.Movie.2021.1080p.BluRay-GRP",     // kept verbatim — no normalizer (AGENTS)
      "hash": "2b66a9e4f1c08d3b7e5a0c9d4f21e8b6a7c3d012",
      "sizeBytes": 8589934592,
      "status": "downloaded",
      "addedAt": "2024-03-11T09:21:44Z",
      "completedAt": "2024-03-11T09:23:10Z"
    }
  ],
  "totalCount": 1
}
```

**Step 4 — a concurrent second read during the refresh window.** A second request (possibly another
pod) saw the same expired token and called `claimRefresh` while `8d24f179-…` was held → it got null, so
it re-reads `88c59a0d-…`:
- If the generation changed under it (a reconnect): `ConnectionReauthorizationRequired` → `409`.
- Else if Step 3 already ran: the `credentials` blob differs and is not expired → it **piggybacks**,
  reading with the freshly saved token. No second refresh, no rotated-token failure.
- Else (winner still in flight): `ConnectionBusy` → `409 Retry-After: 1`. The client retries and then
  piggybacks.

**Step 5 — isolation holds across the many-to-many.** Mallory calls the inventory capability for
Alice's connection id: `findOwned(f098bbc5-…, 88c59a0d-…)` matches no row → `ConnectionNotFound` →
`404`. Even **Bob**, who legitimately owns account `12345678`, gets `404` for Alice's id `88c59a0d-…` —
he only ever reaches his own row `57a80178-…`. The shared account grants no cross-user access.

## Design notes

1. **Why a capability-routing layer at all?** It is the seam that lets `features/*` stay
   provider-agnostic. A feature injects `InventorySource` and gets ownership-scoping, generation
   fencing and provider dispatch for free; the connector supplies a bean that only knows its own wire
   protocol. The alternative — features importing `RealDebridClient` — would scatter ownership checks
   and make a second provider a cross-cutting edit. (Module-graph rationale: [A1 — Module Architecture](A1-module-architecture.md).)
2. **Why resolve + fence in the router, not in each adapter?** Ownership and generation are
   provider-independent invariants. Centralizing them means every capability enforces them identically
   and an adapter author cannot forget one; the adapter receives a record that is already *this user's*
   and *this generation's*.
3. **Why `404`, not `403`, for a foreign/unknown id?** Returning "forbidden" confirms existence.
   `findOwned` folds "not yours" and "not there" into one empty result, so the id space isn't an oracle
   — crucial now that the same RD account can back several users' rows. The allowlist gate (→
   [T2](T2-identity-and-security.md)) already decided *whether this user may use the app*; ownership
   scoping is the per-row layer below it.
4. **Why refresh inside the read path, not a background job?** A read needs a valid token *now*; a
   sweeper can't guarantee one isn't expiring between sweeps. Refreshing lazily — proactively on
   expiry, reactively on `401` — keeps the token fresh exactly when needed, and the lease makes "many
   reads at once" safe. This bespoke lease is the agreed exception to "prefer framework behavior": no
   off-the-shelf primitive gives per-row single-flight *fenced on the ciphertext* across pods.
5. **Why piggyback instead of always erroring on a lost claim?** Under concurrency the common case is
   "someone just refreshed." Reusing their still-valid token turns a race into a cache hit; only when no
   fresh token is visible yet does the loser fall back to `ConnectionBusy`. A burst of reads costs
   **one** provider refresh.
6. **Why does `saveRefreshed` re-check the blob and the lease it already claimed?** Between claim and
   save the app calls the provider (network I/O, no DB lock held). A reconnect could rotate credentials
   and generation in that gap; re-fencing on the held `refresh_lease_id` + unchanged blob means a
   refresh built on now-stale credentials is rejected (`ConnectionBusy`) rather than overwriting newer
   state.
7. **Why is the generation guard optional for inventory but required for details/playback?** An
   interactive or first list just wants current credentials; pinning would make it fail spuriously
   right after a legitimate reconnect. Evidence reads (T9) and stream handouts must be pinned to the
   credential version they were authorized under, so their ports make generation non-null (→
   [T1](T1-data-model.md)).

## Source files (by role)

- **Capability ports (provider-neutral):**
  [`features/connections/.../CapabilityPorts.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt)
  (feature-facing `InventorySource` / `SourceDetailsReader` / `PlaybackSource` /
  `ExpiredAuthorizationCleaner`; provider-facing `Provider*`);
  [`platform/common/.../DebridContracts.kt`](../../platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt)
  (`DebridInventoryPage`, `PlayableSource`, `ResolvedStream`, `DebridProviderFailure`).
- **Routing (resolve + fence + dispatch):**
  [`features/connections/.../CapabilityRouting.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityRouting.kt)
  (`@Primary` `Routing*`; `indexByProvider`; `resolveConnection`).
- **HTTP edge:**
  [`features/connections/.../ConnectionController.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionController.kt)
  (list / disconnect);
  [`app/.../web/ApiExceptionHandler.kt`](../../app/src/main/kotlin/vault/medialibrary/web/ApiExceptionHandler.kt)
  (global failure → `ProblemDetail`, → [T10](T10-api-and-errors.md)).
- **Ownership, many-to-many connect & lease persistence:**
  [`features/connections/.../ConnectionRepository.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionRepository.kt)
  (`findByUserId` / `findOwned` / `deleteOwned`; `connectDebrid` upsert on `UNIQUE(user_id, provider, external_account_id)`; `claimRefresh` / `saveRefreshed` / `releaseRefresh`);
  [`features/connections/.../ConnectionSettings.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionSettings.kt)
  (`app.connections.refresh-lease`);
  [`features/connections/.../ConnectionFailure.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionFailure.kt)
  (`ConnectionNotFound` / `ConnectionBusy` / `ConnectionReauthorizationRequired`).
- **Real-Debrid adapters + guarded read/refresh:**
  [`connectors/real-debrid/.../RealDebridCapabilityAdapters.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/RealDebridCapabilityAdapters.kt)
  (`RealDebridInventorySource` / `RealDebridSourceDetailsReader` / `RealDebridPlaybackSource`, each `provider = real_debrid`);
  [`connectors/real-debrid/.../RealDebridAccess.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/RealDebridAccess.kt)
  (`authorized`, proactive + reactive refresh, single-flight claim, piggyback);
  [`connectors/real-debrid/.../ConnectionTorrentsService.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/ConnectionTorrentsService.kt)
  (thin direct `TorrentPage` read over the same path).
- **Schema (→ [T1](T1-data-model.md)):**
  [`platform/persistence/.../V1__create_application.sql`](../../platform/persistence/src/main/resources/db/migration/V1__create_application.sql)
  (`service_connection` ownership + `UNIQUE(user_id, provider, external_account_id)` + `refresh_lease_*`
  + `CHECK`; `debrid_connection`).

**Related:** [T1 — Data Model](T1-data-model.md) (connection/lease columns and `authorization_generation`),
[T2 — Identity & Security](T2-identity-and-security.md) (the `AppPrincipal` and allowlist gate),
[T3 — Connect an Account](T3-connect-an-account.md) (device grant, `ConnectionAuthorizationController`,
`connectDebrid`), [T4 — Credentials & Encryption](T4-credentials-and-encryption.md) (AES-GCM codec +
the lease SQL mechanics), [T5 — Provider Adapters](T5-provider-adapters.md) (`RealDebridClient`
validation/pacing/`401` mapping, `TorrentPage`), [T8 — The Scan](T8-the-scan.md) (the consumer of the
inventory capability). Module-graph view of this ports/adapters split: [A1 — Module Architecture](A1-module-architecture.md).
</content>
</invoke>
