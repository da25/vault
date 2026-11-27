---
source:
  - platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt                            # tracked · 416df946716cfedc
  - platform/common/src/main/kotlin/vault/medialibrary/provider/tmdb/MediaCatalog.kt                          # tracked · 0dbc777565fe7e4b
  - connectors/http/src/main/kotlin/vault/medialibrary/provider/OutboundHttpConfiguration.kt                  # tracked · b6d076f3f64e14c6
  - connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridClient.kt         # tracked · 3a653787b6967c11
  - connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridApi.kt            # tracked · b639d38e6a7c6197
  - connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridModels.kt         # tracked · fe7809f0495a67c6
  - connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridTorrent.kt        # tracked · fba959ec6d91f0c3
  - connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridCredentials.kt    # tracked · adb30c7b2069cca6
  - connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridFailure.kt        # tracked · 1fedb57dc24a5037
  - connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridRequestPacing.kt  # tracked · 3034455a9aef1a7e
  - connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridHttpConfiguration.kt # tracked · ac6deb1008c921b6
  - connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridSettings.kt       # tracked · 57e38d7223e86fac
  - connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/RealDebridCapabilityAdapters.kt      # tracked · 4915fc0543036613
  - connectors/tmdb/src/main/kotlin/vault/medialibrary/provider/tmdb/TmdbClient.kt                            # tracked · 9c17798b305fe955
  - connectors/tmdb/src/main/kotlin/vault/medialibrary/provider/tmdb/TmdbSettings.kt                          # tracked · 5103456d7ccf79b5
  - features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt                     # tracked · 2c2e5db3fa935385
  - app/src/main/kotlin/vault/medialibrary/MediaLibraryApplication.kt                                         # tracked · 7aae42e13ac56538
  - app/src/main/resources/application.yaml                                                                   # tracked · f1e0eab0b4627840
status: tracked / committed at 03ffcfb
repo_head: 03ffcfb
source_sha256:
  combined: see per-file 16-char prefixes above (first 16 hex of each file's `shasum -a 256`)
source_bytes: 40867  # sum across the 18 sources
generated_utc: 2026-11-27T12:57:18Z
note: every source here is tracked and committed at 03ffcfb. Each sha is a snapshot — re-hash (`shasum -a 256 <file>`) and re-check tracked status (`git ls-files --error-unmatch <file>`) before trusting; a mismatch means the connector or a port moved and this doc may be stale.
---

# Thread 5 — Provider adapters (Real-Debrid & TMDB)

`~10 min read.` **Axiom: how do we talk to an untrusted external API without its shape leaking into
the domain?** The answer is now structural, not conventional. A feature never imports a provider;
it depends on a **capability port** (an interface), and a **connector** (its own Gradle module)
implements that port. Real-Debrid is just *one connector implementing those ports*, TMDB is another.
Scope: the connector modules (`connectors/real-debrid`, `connectors/tmdb`), the shared outbound HTTP
module (`connectors/http`), and the neutral contracts/ports they speak. The device-login
*orchestration* (polling, leases, persistence) is deferred to
[T3 — Connect an Account](T3-connect-an-account.md); how a *feature* routes to the right connector and
re-authorizes under contention is deferred to [T6 — Connections & Reads](T6-connections-and-reads.md).
The module-level view across the whole app is [A1 — Module Architecture](A1-module-architecture.md).

## Concepts first (the vocabulary this boundary assumes)

**Anti-corruption boundary, now a module boundary** — the rule that an external API's wire format and
failures must not leak inward, enforced by the Gradle module graph rather than by discipline.
- A feature module (`features/inventory`, `features/identification`, `features/playback`) depends on
  `platform:common` + `features:connections` — the contracts and ports — and has **no** dependency on
  `connectors:real-debrid`.
- So a feature *cannot* import `RealDebridClient` or a wire DTO even by accident: the symbol isn't on
  its compile classpath. The old "holds by convention; a stray `org.springframework.web.client.*`
  import stands out in review" is replaced by a compiler error.

**Capability port** — an interface that names *what a provider can do* in provider-neutral terms, with
no Real-Debrid vocabulary in its signature.
- Debrid ports live in `features/connections` (`InventorySource`, `SourceDetailsReader`,
  `PlaybackSource`, each with a provider-facing `Provider*Source` SPI (service-provider interface)
  twin); the catalog port
  `MediaCatalog` lives in `platform/common`.
- They trade only in **neutral contracts** (`DebridContracts`: `DebridInventoryPage`, `PlayableSource`,
  `ResolvedStream`; and `MovieMetadata`) — never a `RealDebridTorrent`, never a raw `JsonNode` body.
- *Why two homes:* catalog metadata is a cross-feature primitive (platform), while the debrid pull/read
  capabilities are the connections feature's own SPI (feature) — a connector plugs into whichever it
  implements.

**Connector** — a self-contained module that owns one provider's wire shape and implements the ports.
- `connectors/real-debrid` holds the RD wire layer (`provider/realdebrid/*`) plus the adapter
  (`RealDebridCapabilityAdapters`) that implements the `Provider*Source` SPI by translating RD wire
  types into neutral contracts; `connectors/tmdb`'s `TmdbClient` implements `MediaCatalog` directly.
- Spring injects the implementing bean where a feature asks for the port — classic dependency
  inversion, so swapping or adding a provider is adding a module, not editing a feature.

**Declarative client (`@HttpExchange`)** — a Kotlin interface whose methods carry the verb + path;
Spring generates the calling code against a registered group `RestClient`.
- `RealDebridApi` declares the mechanical authenticated REST surface — `/user`, `/torrents`,
  `/torrents/info/{id}`, and even the `/unrestrict/link` **form POST** — and
  `@ImportHttpServices(group = "realdebrid", …)` on the application class registers the backing client.
- Fits any call whose request→response mapping is mechanical, *including* a form POST.

**Hand-written client (`RestClient.exchange{}`)** — explicit imperative calls on Spring's `RestClient`
fluent API, used **only** where a declarative signature cannot express the semantics.
- The device-grant half of `RealDebridClient` builds its own `oauth` `RestClient`: `.exchange{}` to
  read a raw status, `.onStatus{}` to map rejections, custom URL assertions on the response.
- This is the correct split — mechanical reads stay declarative; only the device-grant concerns drop
  to imperative code: a pending-`403` read as a value, the `token_type` assertion, and the
  `verification_url` allowlist on `start()`. (`unrestrictLink`'s download-URL check is also an SSRF
  guard, but it runs *after* a declarative call, so it does not force the imperative style.)

**Validation = translation** — a wire object is accepted only once it passes its constraints;
acceptance *is* the conversion to a usable type.
- Typed models carry Jakarta Bean Validation annotations; `checked()` runs the `Validator` and rejects
  non-conforming bodies.
- Loosely-typed `JsonNode` responses (torrent detail, TMDB bodies) are walked and structurally
  asserted by hand; a failed assertion throws a provider failure, so a half-valid body never escapes.

**Provider failure, not HTTP** — `DebridProviderFailure` (the neutral base in `platform/common`),
subclassed by `RealDebridFailure` and `RealDebridAuthorizationRejected`; TMDB's `TmdbInvalidResponse`.
- Spring throws `HttpClientErrorException.Unauthorized` on a `401`; the client catches it and rethrows
  `RealDebridAuthorizationRejected` so callers branch on *meaning* ("credentials dead → re-authorize"),
  not on a status code. The old `ProviderFailure` type is gone; the neutral base is now
  `DebridProviderFailure`, so a feature can catch the provider-agnostic type without knowing RD.

**SSRF (server-side request forgery) / token-exfiltration guards** — two explicit URL allowlists, plus
a global redirect ban.
- A bearer token rides every RD request, so `redirects: dont-follow` stops a silent `3xx` from
  carrying it off-host.
- `start()` allowlists the returned `verification_url` (scheme `https`, host ∈
  {`real-debrid.com`, `www.real-debrid.com`}); `unrestrictLink()` asserts the returned download URL is
  `https`, has a host, and carries **no** `userInfo` — a provider-supplied URL is treated as untrusted.

**Request pacing (one budget, shared)** — a single process-wide rate on *request starts* to any
Real-Debrid endpoint, backed by a Resilience4j `RateLimiter`.
- RD rate-limits per account, so REST scanning and OAuth refresh must share one budget rather than each
  spend a full one.
- `RealDebridRequestPacing` is a `ClientHttpRequestInterceptor`: `limitForPeriod = 1` per
  `request-interval`, blocking up to `request-wait-timeout`; it is attached to the declarative group
  clients (by `RealDebridHttpConfiguration`) *and* to the hand-built `oauth` client (by
  `RealDebridClient`). Metrics are bound to Micrometer.
- *Premise (Temporal):* a scan/identification runs inside an Activity that must heartbeat; an unbounded
  wait would strand it between heartbeats, so on `RequestNotPermitted` the interceptor fails fast with
  `RealDebridFailure("… budget is busy")` instead of blocking forever.

**Shared outbound connection pool** — one reactor-netty pool for *all* outbound provider clients.
- `connectors/http`'s `OutboundHttpConfiguration` builds a `ConnectionProvider` with a bounded
  `max-idle-time` and the request-factory every `RestClient` is built from.
- *Why eviction matters:* providers silently close idle keep-alive sockets (RD within a device-poll
  interval); reusing a dead one fails with "Connection prematurely closed BEFORE response", so idle
  sockets are evicted first.

## Diagram — the capability-port seam (who depends on whom)

```mermaid
flowchart LR
    subgraph feat["a feature module<br/>(T8 scan · T9 identify · playback)"]
        F["depends on the capability,<br/>never on a provider"]
    end
    subgraph common["platform/common — neutral contracts"]
        DTO["DebridContracts<br/>DebridInventoryPage · PlayableSource · ResolvedStream<br/>DebridProviderFailure (base)"]
        MC["MediaCatalog port<br/>+ MovieMetadata"]
    end
    subgraph conns["features/connections — debrid capability ports"]
        PORTS["InventorySource · SourceDetailsReader · PlaybackSource<br/>+ Provider*Source SPI twins"]
    end
    subgraph rd["connectors/real-debrid"]
        ADPT["RealDebridCapabilityAdapters<br/>implements Provider*Source"]
        RDC["RealDebridClient · RealDebridApi · wire models"]
    end
    subgraph tm["connectors/tmdb"]
        TC["TmdbClient<br/>implements MediaCatalog"]
    end
    subgraph http["connectors/http"]
        POOL["OutboundHttpConfiguration<br/>shared reactor-netty pool + factory"]
    end

    F -->|"1 : 1 — uses"| PORTS
    F -->|"1 : 1 — uses"| MC
    PORTS -. "0..1 — implemented by" .-> ADPT
    MC -. "0..1 — implemented by" .-> TC
    ADPT -->|"1 : 1 — delegates to"| RDC
    ADPT -->|"1 : N — translates into"| DTO
    PORTS -->|"1 : N — speaks"| DTO
    RDC -->|"1 : 1 — built from"| POOL
    TC -->|"1 : 1 — built from"| POOL
```
Read the dotted edges as dependency inversion: a feature compiles against the **port**; the connector
supplies the implementing bean at runtime. The feature module has no edge to any `connectors/*` module.

## `RealDebridClient` — one facade, two call styles

The facade injects the generated `api` (declarative REST) **and** builds its own `oauth` `RestClient`
for the device grant. Every row returns a domain type or throws a provider failure. The adapter
(`RealDebridCapabilityAdapters`) is the only in-repo caller; it maps each result to a neutral contract.

| Method | Call style | Translates to / guards | Feeds (via adapter) |
|---|---|---|---|
| `start()` | bespoke GET `device/code` | `DeviceCode`; **SSRF allowlist** on `verification_url` (`https` + host ∈ {real-debrid.com, www.real-debrid.com}) | [T3](T3-connect-an-account.md) device login |
| `credentials(code)` | bespoke `.exchange{}` GET `device/credentials` | `DeviceCredentials?` — **`403` → `null`** (approval pending), other errors → `RealDebridFailure` | [T3](T3-connect-an-account.md) polling |
| `authorize(creds, deviceCode)` | bespoke form POST `token` | `RealDebridTokens`; `token_type` must be `Bearer`; `400/401/403` → `RealDebridAuthorizationRejected` | [T3](T3-connect-an-account.md) first grant |
| `refresh(creds, refreshToken)` | same form POST `token` (refresh token in `code`) | `RealDebridTokens`; same rejection mapping | [T4 — Credentials & Encryption](T4-credentials-and-encryption.md) refresh |
| `user(accessToken)` | declarative `/user` | validated `RealDebridUser` | [T3](T3-connect-an-account.md) identity capture |
| `torrents(accessToken, page, limit)` | declarative `/torrents` | `TorrentPage`; `204`→empty; page-size + duplicate-id guard; `X-Total-Count` parsed; `401` → `RealDebridAuthorizationRejected` | **T8 scan** → `DebridInventoryPage` |
| `torrentInfo(accessToken, id)` | declarative `/torrents/info/{id}` → `JsonNode` | structurally validated (`id` echoes, `filename`/`files[].path`/`bytes≥0`); `401` → rejected | **T9 identification** → sanitized `JsonNode` |
| `torrentPlayback(accessToken, id)` | built on `torrentInfo` | `TorrentPlayback`; validates `links` non-blank + per-file `id`/`selected` | playback → `PlayableSource` |
| `unrestrictLink(accessToken, link)` | declarative POST `/unrestrict/link` (form) | `UnrestrictedLink`; **SSRF** check on download URL (`https`, host present, no `userInfo`); `401` → rejected | playback → `ResolvedStream` |

**The device grant is the hand-written half for a reason:** a `@GetExchange`/`@PostExchange` signature
cannot say "`403` is a normal pending state", cannot assert the returned `token_type`, and cannot run
the `verification_url` allowlist — so those four calls use `.exchange{}`/`.onStatus{}`. The mechanical
reads *and* the `/unrestrict/link` form POST stay declarative; the SSRF assertion for `unrestrictLink`
runs in the facade *after* the declarative call returns. Note `403` means **opposite** things by
endpoint: on `device/credentials` it is "not approved yet" (→ `null`); on `token` it is a dead grant
(→ `RealDebridAuthorizationRejected`) — which is exactly why each is handled by hand, not shared.

## The adapter — RD wire translated into neutral contracts

`RealDebridCapabilityAdapters` holds three `internal` `@Component`s, each implementing a provider SPI
port and tagging itself `ServiceProvider.real_debrid`. They receive an already ownership- and
generation-fenced `ServiceConnectionRecord` (the fencing is T6's `RealDebridAccess.authorized{}`), call
the facade with the resolved bearer token, and map the result outward.

| Port (SPI, in `features/connections`) | Adapter component | RD wire in → neutral contract out |
|---|---|---|
| `ProviderInventorySource` | `RealDebridInventorySource` | `TorrentPage` → `DebridInventoryPage` (`RealDebridTorrent` → `DebridInventoryEntry`) |
| `ProviderSourceDetailsReader` | `RealDebridSourceDetailsReader` | `torrentInfo` `JsonNode` → a **re-projected** `JsonNode` carrying only `filename` / `original_filename` / `files[].{path,bytes}` — links and credentials never enter model context |
| `ProviderPlaybackSource` | `RealDebridPlaybackSource` | `TorrentPlayback` → `PlayableSource`; `UnrestrictedLink` → `ResolvedStream` |

**Takeaway: the neutral contract is the only thing that leaves the connector — a `RealDebridTorrent`
never reaches a feature, and the details reader hand-builds a minimal `JsonNode` rather than forwarding
the provider's.**

## `TmdbClient` — the catalog connector, hand-written, unpaced, injection-guarded

`TmdbClient` *is* the `MediaCatalog` implementation (no separate adapter needed — the port is already
neutral). Entirely `RestClient`, not in the `realdebrid` group, **no pacing**. Invalid shapes throw
`TmdbInvalidResponse`.

| Method | Usage | Why |
|---|---|---|
| `searchMovies` / `searchTv` / `searchMulti` | `get("search/…", args)` returning validated `JsonNode` | `search/*` responses get a results-array assertion (each element an object with a positive `id`) |
| `movieDetails(id, args)` | `movie/{id}` with a default `append_to_response` | confirms the returned `id` echoes the request |
| `canonicalMovie(id)` | `movie/{id}?append_to_response=videos` → `MovieMetadata` | `id` echo; derives `backdropUrl` (via `TmdbSettings.backdropUrl`) + `youtubeTrailerKey`; parses `release_date` → year |

Every value flows through `UriComponentsBuilder` `{placeholders}` + `buildAndExpand` — **a
model-supplied title is a *value*, never a URI template**, closing a template-injection hole.
`MovieMetadata` exposes only `tmdbId / imdbId / title / year / backdropUrl / youtubeTrailerKey`; raw
TMDB fields never reach the domain or the LLM context. **Feeds T9 identification** via the
`MediaCatalog` port.

## Validated wire models — the Real-Debrid scan payload

`RealDebridTorrent` is the per-torrent record the scan upserts into `debrid_entry`
([T1 — Data Model](T1-data-model.md)); the adapter maps it to a neutral `DebridInventoryEntry` first.
Constraints live as annotations; `checked()` enforces them.

| Column | Usage | Why |
|---|---|---|
| `id` | provider torrent id | `@NotBlank`; the scan's upsert key (`source_id`) and the duplicate-id guard's basis |
| `filename` | the torrent's name | `@NotBlank`; stored **verbatim** — `AGENTS.md` (the repo's project rules) forbids normalizers/regexes so the LLM (T9) sees the real name |
| `hash` | infohash | `@NotBlank`; content identity independent of filename |
| `bytes` | size | `@PositiveOrZero` |
| `host` | provider host | `@NotBlank` |
| `progress` | download percent | `@Min(0) @Max(100)` — out-of-range = provider fault |
| `status` | download state | `@NotBlank`; the scan keeps only `downloaded` |
| `added` / `ended` | provider timestamps | `ended` nullable (not yet finished) |

**Other wire models** (`RealDebridModels.kt`): `DeviceCode`, `DeviceCredentials`, `RealDebridTokens`,
`RealDebridUser`, `UnrestrictedLink` are plain `class`es (no `data class`) so they generate **no
`toString()`** — a secret-bearing object can't be logged by accident; JSON names are pinned with
`@JsonProperty` so a Kotlin rename can't silently break the wire mapping. `TorrentPlayback(File)` are
`data class`es (no secrets). `RealDebridCredentials` (the persisted `{client, tokens, expiresAt}`
wrapper) is a storage concern owned by [T4](T4-credentials-and-encryption.md); it lives in this module
only because it bundles these models.

**Takeaway: no raw `JsonNode` and no secret-bearing model is handed outward un-asserted — validation is
the conversion.**

## Config knobs (where Spring fits, and where base URLs come from)

| Setting | Usage | Why |
|---|---|---|
| `spring.http.clients.connect-timeout` / `read-timeout` | 5s / 10s on **every** `RestClient` from the shared builder | a provider must never hang a request (and, transitively, a Temporal Activity) indefinitely |
| `spring.http.clients.redirects: dont-follow` | disables auto-redirect for all clients | token-exfiltration guard — a `3xx` off-host would carry the bearer token |
| `spring.http.serviceclient.realdebrid.base-url` | `https://api.real-debrid.com/rest/1.0/` | base URL for the **declarative** group only; supplied by Spring's service-client config |
| `app.http.outbound.pool-name` / `max-idle-time` | `OutboundHttpSettings` → the shared reactor-netty pool (2s idle) | one pool for all outbound clients; evicts idle sockets before a provider silently drops them |
| `app.real-debrid.oauth-url` | `.../oauth/v2/` → `RealDebridSettings.oauthUrl` | base URL for the **hand-built** OAuth client — a different host path, its own property |
| `app.real-debrid.request-interval` / `request-wait-timeout` | 300ms / 5s → pacing | min gap between request starts; max wait for the shared budget (`init{}` asserts `wait ≥ interval ≥ 1ms`) |
| `app.tmdb.base-url` / `api-key` / `image-base-url` / `backdrop-size` | `TmdbSettings` | `init{}` (`requireHttpBaseUri`) rejects a non-absolute / non-HTTP(S) URL or one carrying credentials/query/fragment; `backdrop-size` must be a single path segment |

**What Spring provides free:** the `@HttpExchange`/`RestClient` machinery, group registration via
`@ImportHttpServices`, the `spring.http.clients` timeout/redirect policy, and Resilience4j/Micrometer
wiring — no custom HTTP infrastructure (AGENTS: prefer framework behavior). **Where it stops:**
declarative clients can't model the device grant's pending-`403` / `token_type` / SSRF semantics, and
the shared pool + per-host base-URL split are ours — hence the hand-written half and `connectors/http`.

## Example flow (concrete values)

A scan (Thread T8 — inventory sync; it stamps these into `debrid_entry`,
[T1 — Data Model](T1-data-model.md)) asks the `InventorySource` capability for a page of connection
`f724c293-f380-4ed3-b1d8-3b39ecd52d56` (owner `0363c1d9-f897-4099-a5d1-1e7d7a7987b3`, authorization
generation `60145754-1d56-47c1-8f25-a2d67d108724`). [T6](T6-connections-and-reads.md) resolves and
fences those into a bearer token, hands the connection to `RealDebridInventorySource`, which calls
`client.torrents(token, 1, 100)`.

**Wire response** — `GET /torrents?page=1&limit=100` → `200`, header `X-Total-Count: 2`:
```json
[
  {
    "id": "QKZ7X3M2N8ABCD",                 // @NotBlank → DebridInventoryEntry.sourceId → debrid_entry.source_id
    "filename": "Some.Movie.2021.1080p.BluRay-GRP", // kept verbatim (no normalizer)
    "hash": "2b66a9e4f1c08d3b7e5a0c9d4f21e8b6a7c3d012",
    "bytes": 8589934592,                     // @PositiveOrZero
    "host": "real-debrid.com",
    "progress": 100,                          // @Min(0) @Max(100)
    "status": "downloaded",                   // scan keeps only this
    "added": "2024-03-11T09:21:44Z",
    "ended": "2024-03-11T09:23:10Z"           // nullable
  }
  // … second entry …
]
```
→ each element passes `checked()`; `entries.size (2) ≤ limit (100)`; ids are distinct; `X-Total-Count`
parses to `2`. `RealDebridClient` returns `TorrentPage(entries, totalCount = 2)`; the adapter maps it
to `DebridInventoryPage` of `DebridInventoryEntry`. The raw JSON, the `ResponseEntity` and any
`HttpClientErrorException` never leave `connectors/real-debrid` — the feature only ever sees the
neutral page.

**Pending-approval branch** — during [T3](T3-connect-an-account.md) polling, `GET /device/credentials`
returns `403`:
```json
// HTTP 403 — Real-Debrid's way of saying "user hasn't approved yet"
{ "error": "..." }
```
→ `credentials(code)` returns `null` (not an exception); T3's poller retries next interval. A `401` on a
*scan* read, by contrast, becomes `RealDebridAuthorizationRejected`, which
[T6](T6-connections-and-reads.md) maps to `ConnectionReauthorizationRequired`.

## Design notes

1. **Why a module per provider, not a package?** A package boundary is advisory — nothing stops a
   feature importing a wire type. A module boundary is enforced by the compile classpath: the
   anti-corruption rule becomes a build error, not a review comment.
2. **Why split the ports across `platform/common` and `features/connections`?** `MediaCatalog` and the
   neutral DTOs are cross-feature primitives (platform). The debrid pull/read/playback capabilities are
   the connections feature's own SPI, so they live with the feature that owns connection state and
   fencing — the connector depends *up* into whichever it implements.
3. **Why split one provider across two client styles?** The mechanical reads (`/user`, `/torrents`,
   `/torrents/info`, and the `/unrestrict/link` form POST) are a clean fit for `@HttpExchange` — less
   code, Spring owns the plumbing. The device grant is not: pending-`403`, `token_type` and the SSRF
   allowlist need imperative control. Each call stays in the simplest style that expresses it.
4. **Why one pacing budget shared by REST *and* OAuth?** RD rate-limits the account, not the endpoint.
   One Resilience4j limiter (attached to the group client by `RealDebridHttpConfiguration` and to the
   OAuth client by `RealDebridClient`) means a refresh storm and a scan can't each spend the full
   budget. Per AGENTS it holds no DB transaction — pacing is pure in-memory timing, and it fails fast
   rather than block a heartbeating Activity forever.
5. **Why is TMDB unpaced and adapter-free?** TMDB's limits are generous and its calls are low-volume
   (one per identified movie), so it takes the shared pool/timeouts but not the RD budget; and because
   `MediaCatalog` is already neutral, `TmdbClient` implements it directly — no translation layer to add
   infrastructure without an agreed need.
6. **Why `JsonNode` for `torrentInfo`/TMDB but typed models elsewhere?** Those responses are large and
   only a few fields are consumed; mapping the whole shape would couple us to fields we ignore. They are
   still asserted field-by-field (and the details reader re-projects to a minimal node), so the boundary
   guarantee holds — the looseness is in representation, not in validation.

## Source files

**Neutral contracts & ports (what features depend on):**
- [`platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt`](../../platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt) — neutral DTOs + `DebridProviderFailure` base.
- [`platform/common/src/main/kotlin/vault/medialibrary/provider/tmdb/MediaCatalog.kt`](../../platform/common/src/main/kotlin/vault/medialibrary/provider/tmdb/MediaCatalog.kt) — the `MediaCatalog` capability port + `MovieMetadata`.
- [`features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt) — debrid capability ports + `Provider*Source` SPI (routing is [T6](T6-connections-and-reads.md)).

**Real-Debrid connector (`connectors/real-debrid`):**
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/RealDebridCapabilityAdapters.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/RealDebridCapabilityAdapters.kt) — the three adapters that implement the SPI ports and translate wire → neutral.
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridClient.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridClient.kt) — facade; declarative `api` + hand-built OAuth; runs `checked()` and the SSRF guards.
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridApi.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridApi.kt) — the `@HttpExchange` interface (`/user`, `/torrents`, `/torrents/info/{id}`, `/unrestrict/link`).
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridModels.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridModels.kt), [`RealDebridTorrent.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridTorrent.kt) — wire models + constraints + `TorrentPage`.
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridFailure.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridFailure.kt) — `RealDebridFailure` / `RealDebridAuthorizationRejected` (extend the neutral `DebridProviderFailure`).
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridCredentials.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridCredentials.kt) — persisted `{client, tokens, expiresAt}` wrapper (storage concern, see [T4](T4-credentials-and-encryption.md)).
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridRequestPacing.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridRequestPacing.kt) — Resilience4j-backed request-start budget interceptor.
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridHttpConfiguration.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridHttpConfiguration.kt) — attaches pacing to the `realdebrid` group clients.
- [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridSettings.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridSettings.kt) — `app.real-debrid.*`, validated in `init{}`.

**TMDB connector (`connectors/tmdb`):**
- [`connectors/tmdb/src/main/kotlin/vault/medialibrary/provider/tmdb/TmdbClient.kt`](../../connectors/tmdb/src/main/kotlin/vault/medialibrary/provider/tmdb/TmdbClient.kt), [`TmdbSettings.kt`](../../connectors/tmdb/src/main/kotlin/vault/medialibrary/provider/tmdb/TmdbSettings.kt) — `MediaCatalog` impl + sanitised base URL.

**Shared outbound HTTP (`connectors/http`) & wiring:**
- [`connectors/http/src/main/kotlin/vault/medialibrary/provider/OutboundHttpConfiguration.kt`](../../connectors/http/src/main/kotlin/vault/medialibrary/provider/OutboundHttpConfiguration.kt) — shared reactor-netty pool + request factory.
- [`app/src/main/kotlin/vault/medialibrary/MediaLibraryApplication.kt`](../../app/src/main/kotlin/vault/medialibrary/MediaLibraryApplication.kt) — `@ImportHttpServices(group = "realdebrid", types = [RealDebridApi::class])`.
- [`app/src/main/resources/application.yaml`](../../app/src/main/resources/application.yaml) — `spring.http.clients`, `spring.http.serviceclient.realdebrid.base-url`, `app.http.outbound.*`, `app.real-debrid.*`, `app.tmdb.*`.

**Related:** [A1 — Module Architecture](A1-module-architecture.md) · [T1 — Data Model](T1-data-model.md) (the `debrid_entry` these feed),
[T4 — Credentials & Encryption](T4-credentials-and-encryption.md) (token refresh + storage),
[T6 — Connections & Reads](T6-connections-and-reads.md) (ownership/generation fencing and how a
feature routes to a connector), [T8 — The Scan](T8-the-scan.md) and
[T9 — Identification](T9-identification.md) (the consumers of `torrents` / `torrentInfo` /
`canonicalMovie`). The app-wide module view is [A1 — Module Architecture](A1-module-architecture.md).
</content>
</invoke>
