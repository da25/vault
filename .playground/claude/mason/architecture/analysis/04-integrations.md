# 04 - Integrations, account linking and role ports

Scope: features/connections, connectors/{real-debrid,simkl,tmdb}, the integration parts of app (InstalledServices, RealDebrid*Source, Simkl*Service, device auth),
and the ports in features/{inventory,playback,identification,watchlist}. All line numbers are `MediaLibrary.kt:LINE` unless stated.
Slice sizes: connections 947, real-debrid 913, simkl 1101, tmdb 209 = 3,170 lines, plus about 450 in app and watchlist that touch the same seams.

## 1. Facts: what exists today

### 1.1 Vocabulary collision (all refer to the same two things: a vendor, and a user's link to it)
- Vendor: `ServiceProvider` (jOOQ enum from PG enum `service_provider`, V1/V5), also called "provider", "service", "installed service", "capability adapter" (indexByProvider message, 6425).
- User's link: `LinkedAccount` (4738, snapshot with credentials), `Connection` (1386, API DTO), `AuthorizedAccount` (1324, owner+account+generation handle), `ActiveSimklConnection` (7380, Simkl-only handle), `ScanTarget` (3937), `ScanRequest.connection` (7164). Variable names say "connection", "account", "grant" interchangeably.
- Link flow: `ConnectionAuthorization` (API), `AccountAuthorization*` (DB), `DeviceAuthorization*` (RD), `SimklDeviceSession*`. The API path says connection-authorizations, the table says account_authorization, the RD classes say device authorization.
- "Capability": enum `ProviderCapability {INVENTORY, PLAYBACK, WATCHLIST}` (7322) is derived by `InstalledServices.capabilities` (3727) from which adapter beans exist, but WATCHLIST is derived from `simkl.configured` (3713), not from any bean.

### 1.2 Role ports (13 types for 5 jobs)
| Job | Types today | Impls |
|---|---|---|
| Inventory page | `InventorySource` (4200, userId+connectionId+generation), `ProviderInventorySource` (4211, takes `LinkedAccount`), `RoutingInventorySource` (4218) | RD only |
| Evidence for LLM | `SourceDetailsReader` (9174), `ProviderSourceDetailsReader` (9179), `RoutingSourceDetailsReader` (9186) | RD only; InstalledServices forces 1:1 with inventory (3716) |
| Playback resolve | `PlaybackSource` (6277, takes `AuthorizedAccount`, resolves the account itself); routing is inline in `PlaybackService` (6234) | RD only |
| Link / unlink | `ProviderAuthorizationHandler` (6350, start/find/complete/cancel); `ProviderConnectionRevoker` (585, optional) | RD and Simkl; revoker Simkl only |
| Watch status | no port. `SimklAccountAccess` (7375) is a Simkl-named interface; `SimklSyncClient`, `SimklWrites`, `SimklWatchRefresh`, `WatchStatusWriter` use Simkl types directly. `PlaybackCheckin` (6223) is a one-impl fun interface (`SimklPlaybackCheckin`, 8387) | Simkl only |
| Metadata | `MovieEnrichment` (2328, one impl `MovieLookup` 5814 = Simkl); `TmdbClient` injected as a concrete class in 4 places (2248, 3354, 5312, 5417) | |

Inconsistency in the account seam: Inventory and evidence routers load the account and check generation (`resolveConnection`, 354) BEFORE the vendor adapter, handing it raw `LinkedAccount` with ciphertext. Playback hands the adapter only `AuthorizedAccount` and the RD adapter resolves it itself, twice (6962, 6973). Simkl never goes through `AuthorizedAccount`: `getValidConnection(userId)` selects by user and provider (7630) and the fence is applied later at publication (`lockAccount`, 10312).

### 1.3 Lookup mechanisms: how many?
Counting distinct ways code finds "the thing for this vendor": **five** (four significant).
1. `indexByProvider` Map keyed by enum, duplicate-rejecting (6421). **9 call sites in 6 classes**: AccountDisconnectionService 596, ConnectionAuthorizationService 1547, InstalledServices 3711/3712/3716/3723 (four key-only indexes), RoutingInventorySource 4222, PlaybackService 6234, RoutingSourceDetailsReader 9190.
2. Derived capability sets, `InstalledServices` implementing `ServiceCatalog` (7336). Consumers: ProviderController (6400), `InventoryScanRepository` (3964, SQL `provider IN inventoryServices`), `WatchlistController.requireConfigured` (10591).
3. Hard-wired single-vendor injection, no registry: `SimklAccountAccess` (10444, 8885), `PlaybackCheckin`, `MovieEnrichment`, `TmdbClient`, and SQL literals `PROVIDER = simkl` (10270, 10317, 10693) plus a DB partial unique index `linked_account_single_simkl` (V12) that hard-codes Simkl cardinality next to the Kotlin `accountCardinality` `when` (7330).
4. Closed enum `when` tables: `accountCardinality` (7330), `accountUrl` (1395), `describe` display name (6383), logo file by `literal` (6408), PG enum check by `ServiceProviderSchemaVerifier` (7343, 31 lines to keep Kotlin and PG enums in sync).
5. Peripheral: Spring HTTP service group names `realdebrid`, `simkl-authed`, `simkl-public` bound by string in `filterByName` (6746, 7928, 7937) and in yaml; `FailureClassifier` list chain (2408, AI only).
Plus scattered "is it installed" flags: `simkl.configured` read at 1283, 3713, 5827, 5849, and `oauth.isConfigured()` 6 times in Simkl auth (7627, 7658, 7773, 7804).

### 1.4 End-to-end link flow (device grant), current
Common part (generic, in connections):
1. `POST /api/connection-authorizations {provider, connectionId?}` -> `ConnectionAuthorizationService.start` (1549). Looks up handler (`UnsupportedProviderException` otherwise). If `connectionId` given: `reconnectTarget` (4823) captures `(owner, account, authorizationGeneration)` for that exact provider. Else if provider cardinality SINGLE and an account exists: `AccountLimitException` (1554).
2. Vendor handler asks the vendor for a device code, encrypts vendor state with context `<vendor>:approval:<user>:<attempt>` and calls `AccountAuthorizationRepository.create` (418). Reconnect target is persisted only if the grant still equals the captured generation in the same INSERT...WHERE EXISTS (435-440), else `ReconnectMismatchException`. `poll_interval_seconds`, `next_poll_at`, `expires_at` use statement time.
3. `POST /{id}/complete` (1510). Service resolves the attempt provider by owner+id (`providerFor`, 461) and dispatches. Handler `claim` (469): single UPDATE sets `lease_id=uuidv7()`, `lease_until`, pushes `next_poll_at`; conditions: same user, same provider, `account_id IS NULL`, not expired, `next_poll_at <= now`, no live lease. If claim fails: return current view (202 with Retry-After). Throttling is therefore enforced in SQL, shared across replicas.
4. Poll the vendor OUTSIDE any transaction. Pending -> `updateNextPoll` (507, clears lease, may widen interval) or `release` (527). Denied/expired -> `terminatePoll` deletes row (560).
5. Approved -> fetch the remote profile (external account id) -> ONE transaction (`TransactionTemplate`): `lockReconnectTarget` (4884, FOR UPDATE on target row requiring owner, provider, **same external account id**, **same generation**, else `ReconnectMismatchException`) -> `linkAccount`/`linkInventoryAccount` upsert on (user, provider, external id) which rotates `authorization_generation` to a new uuidv7, wipes refresh lease, clears `reauthorization_required` (4862-4871) -> `complete` (542) fenced by lease id and `lease_until > now` which stores receipt `account_id`, nulls `state` and lease atomically. Retried `/complete` after receipt returns Completed idempotently (RD 2024-2031; Simkl via `find`).
6. `cancel` deletes only if `account_id IS NULL` (568). `deleteExpired` (578).
Note DB CHECKs (V9 26-28): `state IS NULL <=> account_id IS NOT NULL`; `lease_id IS NULL <=> lease_until IS NULL`; completed rows cannot hold a lease.

Vendor-specific part:
- **Real-Debrid** (`DeviceAuthorizationService`, 1976-2160, 191 lines; non-standard OAuth2 device flow). Three persisted stages (sealed `DeviceAuthorizationState`, 2170): AwaitingApproval(device) -> Approved(device + per-device client id/secret from `device/credentials`, which is single-use) -> Authorized(+tokens). Each stage is `checkpoint`ed (516 `checkpoint`: lease-fenced update of encrypted state) BEFORE the next remote call, so a crash after the single-use credentials call loses nothing. `403` from `device/credentials` means pending (6906). Then `client.user()` for the external id, then the link transaction. `RealDebridCredentials(client, tokens, expiresAt)` is stored encrypted, context `real-debrid:account:<user>:<rdUserId>` (6728). Also pre-checks `tokensExpireAt` (2087). `DeviceAuthorizationRepository` (1882, 125 lines) is a pure facade over `AccountAuthorizationRepository` that re-declares parallel types `DeviceAuthorizationAttempt`/`ClaimedDeviceAuthorizationAttempt` (1847, 1870) mirroring `AuthorizationAttempt` (371).
- **Simkl** (`SimklDeviceAuthService`, 7759-7899, 164 lines; RFC 8628 via Nimbus). One stage. `SimklDevicePollResult` (7445: Approved, Pending, SlowDown, Expired, Denied) is the RFC vocabulary; SlowDown adds 5 s. Link transaction additionally publishes `SimklLinked` (7848) which `SimklRefreshCoordinator.linked` (8473, AFTER_COMMIT) turns into a forced watchlist refresh.
- **Duplicated skeleton in both** (about 80 lines each): find/cancel/complete dispatch, claim-or-return-current, `releaseOnFailure` (7086) around the poll, pending/completed view builders (2138, 2151, 7855, 7873), link transaction (lock target -> link -> complete), vendor-named approval context, vendor-named lease property (`app.real-debrid.authorization-lease`, `app.simkl.authorization-lease`).

### 1.5 Refresh, reauthorization, revoke
- Grant vs credentials: `authorization_generation` (changes only at link/relink) fences ownership of work; `credentials` ciphertext rotates within a generation (refresh). Comment 4897: "Refresh rotates credentials without changing the grant generation".
- Refresh lease (`claimRefresh` 4952): single UPDATE compare-and-set on `credentials = ciphertext observed`, `authorization_generation`, `NOT reauthorization_required`, lease free; returns new snapshot with `refresh_lease_id`. `saveRefreshed` (4970) requires the same lease id, `lease_until > now` and unchanged ciphertext, else `ConnectionBusyException`. `releaseRefresh` (4989).
- `refreshOrReuse` (1766, generic, 24 lines): claim; on lost claim reload; unavailable if account gone, flagged, or generation changed; **throw Busy if ciphertext equals the rejected one** (never reuse the same rejected token); otherwise reuse the other worker's rotation. Used by both vendors.
- Vendor token logic, duplicated: `RealDebridAccess.authorized` (6467, 95 lines): flag check, decrypt (undecryptable -> mark reauth), refresh if expired, otherwise run op and on `RealDebridAuthorizationException` refresh once and retry once; second 401 -> mark reauth. `SimklConnectionService.getValidConnection` (7626): by user, 24 h leeway, `rejected` parameter forces refresh when the stored token equals the rejected one; refresh via `refreshWithLease` (7666). Simkl's 401 retry loop is written twice more: `SimklWatchRefresh.refresh` (8892) and `WatchStatusWriter.authorized` (10507). **Three 401-retry-once implementations.**
- Reauthorization marks: `markReauthorizationRequired` (4898) CAS on id, user, generation, ciphertext and lease (own lease if held, else no live lease). Rejection by the vendor's refresh endpoint (`invalid_grant` for Simkl 8272, 400/401/403 for RD 6857) marks it. Insufficient scope 403 on write marks it (10519).
- Revoke: `AccountDisconnectionService` (592): find owned; vendor revoker if any (Simkl RFC 7009 best effort, RD none); `deleteOwned` fenced by generation (4920) so a concurrent relink is never deleted. Remote call outside transaction. Simkl `revoke` swallows all failures (8288).

### 1.6 HTTP, rate limiting, retries, error translation per vendor
| Aspect | Real-Debrid | Simkl | TMDB |
|---|---|---|---|
| Client stack | Spring HTTP interface `RealDebridApi` (4 methods, 6553) in group `realdebrid`; OAuth via a second hand-built `RestClient` (6866) | 3 interface groups: `simkl-authed` (SyncApi 8564, WriteApi 8954, UsersApi 7391), `simkl-public` (CatalogApi 7463, RedirectApi 8442); OAuth via **Nimbus** `HTTPRequest` (own timeouts, own redirects, own error parse, RFC 8414 discovery cache, 7943-8383) | one hand-built `RestClient`, JsonNode, URI built by hand (9781); no interface |
| Auth | `Authorization` header param on every method; `"Bearer $x"` literal 4 times | same param on ~12 methods; `bearer()` helper duplicated in SimklSyncClient 8764 and SimklWrites 9155 plus literal in 7417; plus query `client_id`, `app-name`, `app-version`, UA via `SimklRequestInterceptor` (7945) | `api_key` query param (9783) |
| Pacing | Resilience4j limiter, 1 permit per 300 ms, wait 5 s; shared by REST and OAuth; throws `RealDebridException(retryable)` (7005) | R4j 1 per 110 ms on authed group only (7973); throws `SimklRateLimitException`; plus **second** process-local write limiter, lock+`Thread.sleep`, 1050 ms (9132); plus per-account post-429 cooldown cache in two places (`SimklRefreshCoordinator` 8464, `WatchStatusWriter` 10451, both Guava 25 h) | none |
| Retry | none inside client; Temporal retries activities; 401 -> one refresh | none inside client; 401 -> one refresh at 3 sites | none |
| Error translation | `authorizedResponse` (6669): null body -> retryable, 401 -> `RealDebridAuthorizationException`, 451/509 -> message-only `RealDebridException`, other statuses propagate raw | `simklRequest` (8534): 401 -> `SimklUnauthorizedException`, 429 -> `SimklRateLimitException` using Retry-After, else body `error` code, else midnight America/New_York reset, clamp 25 h; other 4xx rethrown raw; `RestClientException` -> retryable `SimklUpstreamException`; writes: 403 -> `SimklInsufficientScopeException`, 400 with "RATE_LIMIT" in body -> rate limit (9123); OAuth: `oauthFailure` code table (8296) | none; `TmdbInvalidResponseException` only. 404 from `/movie/{id}` becomes a raw `RestClientResponseException` -> 502 via `providerResponse` (1111) instead of not found |
| Body validation | Bean Validation (`Validator.checked`, 6844) plus hand JsonNode checks (6601) | hand null/blank checks | hand JsonNode checks (9730, 9775) |
| Config | `app.real-debrid.{client-id,oauth-url,request-interval,request-wait-timeout,authorization-lease}`, global `spring.http.clients.*` timeouts | `app.simkl.{issuer,client-id,scope,request-timeout,request-interval,request-wait-timeout,write-interval,write-lockout-duration,authorization-lease}` + `app.watchlist.token-refresh-leeway` | `app.tmdb.*` |
| Exceptions | `RealDebridException`, `...AuthorizationException`, `DeviceAuthorization{Expired,Conflict}Exception` | `SimklUnauthorized/OAuthRejected/RateLimit/Upstream/InsufficientScope/DeviceSessionExpired/AuthorizationDenied` (7) | `TmdbInvalidResponseException` |

Where classification happens: HTTP boundary `ApiExceptionHandler` has vendor-specific handlers for Simkl (1038-1043, 1079, 1082, 1096) plus generic for `RestClientResponseException`/`RestClientException`/`UpstreamServiceException` (1111, 1129). Temporal boundary `ActivityFailureTranslator` (723) classifies `RestClientResponseException` by status (`classifyHttpFailure` 2518), `UpstreamServiceException.retryable`, `ConnectionReauthorizationRequiredException` (AUTH_FAILED non-retryable), `ConnectionBusyException` (retryable). `SimklRateLimitException` extends `RuntimeException`, not `UpstreamServiceException`, so it falls to the default branch there (non-retryable, retry-after lost); harmless today only because Simkl calls are not in Temporal activities. Two translation tables, both mapping the same four ideas: unauthorized, rate limited with delay, retryable upstream, rejected.

AuthorizationTimeouts (1257-1314, 59 lines) cross-validates connect+read+limiter wait against refresh/authorization leases per vendor with special cases (Nimbus uses the same value for connect and read, 1285).

### 1.7 Duplication RD vs Simkl vs TMDB (cited)
- Pacing class pair 6440-6456 + 7001-7019 + 7973-7987 + `RateLimitingConfiguration` 6431: same shape, differ only by name, limiter id and thrown exception.
- Properties `requestInterval` + `requestWaitTimeout` + validation duplicated (6983-6999, 8399-8439).
- Device authorization skeleton (1.4). Token access skeleton (1.5). Bearer header building (3 forms). HTTPS-no-userinfo URL check in 4 places (6661, 6888, 8221, PlaybackTickets 6315). Per-account cooldown cache (2). Optional-field normalization `takeIf { it.isNotBlank() }` ~40 times in Simkl mapping. `Validator.checked` is RD-only while the others hand-roll.
- **Crypto context bug-in-waiting:** Simkl credentials are encrypted with `credentialContext(userId, accountId)` (7616, 7706, 7715), the function defined in the RD file (6728) whose string is `real-debrid:account:<user>:<externalId>`. The AEAD context does not include the provider. A Simkl row and an RD row of the same user with the same external id string share a context, so ciphertext swapped between them would authenticate and fail only at JSON mapping. Approval contexts are correctly vendor-prefixed (2198, 7898).

## 2. Judgments

1. The real structure is small: **a Service has Roles; a user has Accounts at a Service; an Account has a Grant (generation) and Credentials (rotating).** Everything else is plumbing that is currently written once per vendor and once per role.
2. Four of five registration/lookup mechanisms are one mechanism written differently. A single registry keyed by service with roles discovered by Spring replaces them. WATCHLIST should become a role like the others, not a `simkl.configured` boolean.
3. Raw `LinkedAccount` (with ciphertext) must not leave the accounts module. Adapters should receive a `Grant` handle and call `grant.withToken { token -> ... }`. This removes the three 401 loops and the resolve-twice code and makes it impossible for a new vendor to forget the generation check.
4. The vendor differences that are real: RD's three-stage checkpointed device flow and `credentials` pre-step; RD 403=pending; Simkl RFC 8628 plus discovery plus 24 h leeway and sliding refresh token; Simkl activities/delta and 400 `max_items` split import; Simkl write pacing and scope; TMDB shape. Everything else is generic.
5. Simkl's `SimklActivities` leaks into the generic watch table (`remote_cursor, movies_cursor, planned_cursor, completed_cursor, dropped_cursor, removed_cursor`, 10332-10339, 10370-10375). An opaque `cursor` string owned by the adapter is the correct seam.

## 3. Proposed minimal design

### 3.1 Names (one precise word each)
- **Service**: the external vendor, `enum Service(id, displayName, cardinality, accountUrl)` (Kotlin enum with properties; DB column TEXT + CHECK, or keep PG enum if the owner prefers; either way delete the three `when` tables and `ServiceProviderSchemaVerifier`).
- **Account**: a user's link to a Service (replaces Connection/LinkedAccount/ConnectionId/ProviderConnection). **Grant**: `authorization_generation`, one value per authorization; **Credentials**: encrypted rotating secrets inside one grant. **Link attempt**: the device-code flow (replaces ConnectionAuthorization/AccountAuthorization/DeviceAuthorization). **Role**: what a service can do. API: `/api/services`, `/api/accounts`, `/api/link-attempts` (owner decides; see questions).
- `GrantRef(owner, account, generation)` replaces `AuthorizedAccount`, `ActiveSimklConnection`, `ScanRequest.connection`, `OwnerId`, `LinkedAccountId`.

### 3.2 Roles (4 account-bound interfaces and 1 account-free)
All sealed under one marker so Spring discovery and the registry are uniform:
```
sealed interface ServiceRole { val service: Service }
interface InventoryRole  : ServiceRole { fun page(grant: Grant, page: Int, limit: Int): InventoryPage
                                         fun evidence(grant: Grant, sourceId: String): SourceEvidence }   // merges evidence
interface PlaybackRole   : ServiceRole { fun resolve(grant: Grant, sourceId: String): URI }
interface WatchStatusRole: ServiceRole { val canWrite: Boolean
                                         fun pull(grant: Grant, cursor: String?): WatchDelta   // items, nextCursor, authoritative membership?
                                         fun push(grant: Grant, write: WatchWrite) }           // plan / watched / remove / checkin
interface LinkRole       : ServiceRole { fun begin(): LinkChallenge
                                         fun advance(state: LinkState): LinkStep   // Pending, SlowDown, Checkpoint(state), Linked(identity, credentials), Denied, Expired
                                         fun refresh(credentials: Credentials): Credentials   // throws GrantRejected
                                         fun revoke(credentials: Credentials) {} }             // default no-op
fun interface MetadataRole { fun contribution(id: ExternalMovieId): MovieContribution? }       // account-free; Simkl implements; TMDB stays a concrete client
```
Merges: `SourceDetailsReader` into `InventoryRole` (InstalledServices already enforces 1:1, 3716) - removes 3 types. `PlaybackCheckin` becomes `WatchStatusRole.push(Checkin)` - removes a one-impl interface and `SimklPlaybackCheckin`. `SimklAccountAccess`/`ActiveSimklConnection` disappear into `Grant`. `LinkStep` vocabulary is RFC 8628 (Simkl's `SimklDevicePollResult` already is), RD maps its stages onto `Checkpoint`. TMDB is not a role: it is the identification authority and its search tools are LLM-shaped; keep `TmdbClient`, give it the shared HTTP base.

### 3.3 One registry
```
@Component class Services(roles: List<ServiceRole>)   // fails fast on duplicate (service, role-type)
  fun <R : ServiceRole> role(type: KClass<R>, service: Service): R     // throws ServiceNotInstalled
  fun roles(service): Set<RoleKind>                                      // computed: INVENTORY/PLAYBACK/WATCH_STATUS from `is`
  fun installed(): List<Service>                                         // those with a LinkRole
```
Installation = bean presence via `@ConditionalOnProperty(app.simkl.client-id)` on Simkl role beans. This deletes every `configured`/`isConfigured` check (1283, 3713, 5827, 5849, 7627, 7658, 7773, 7804) and `ServiceCatalog`, `InstalledServices`, `ProviderIndex`, `ProviderCapability`, the three `Routing*` classes and the four key-only indexes. Startup rule kept: every installed service must have a LinkRole, every InventoryRole/PlaybackRole/WatchStatusRole service must have one. A saved account whose Service is not installed stays listable and locally removable (ARCHITECTURE.md line 77): that needs only the static `Service` enum properties, never the registry.
Routing for account-bound calls is one function: `accounts.grant(ref)` (owner+generation fenced, throws StaleGrant/NotFound/ReauthRequired) then `services.role<R>(grant.service).…`. Callers never see credentials.

### 3.4 One authorization state machine
Account: `ACTIVE <-> NEEDS_RELINK` (boolean `reauthorization_required` is enough; keep the API enum `AccountStatus {ACTIVE, RELINK_REQUIRED}`), plus `generation` and `refresh lease`. Transitions are only these:
- link/relink (inside the link transaction): generation := new, lease := null, flag := false. Replaces `linkAccount` and `linkInventoryAccount` variants (RD additionally resets `inventory_sync.scan_open`, to become a listener or an `InventoryRole` hook run in the same transaction).
- refresh (lease-fenced CAS, credentials rotate, generation unchanged).
- reject (CAS on generation + ciphertext + own lease): flag := true.
- revoke/delete (fenced by generation).
Link attempt: `PENDING(state)` -> `LINKED(account receipt)` or deleted (cancel, deny, expire). One engine `LinkAttempts` (about 150 lines) implements start/find/complete/cancel, the claim loop (`claim` -> `advance` until Pending/Linked/Denied/Expired, persisting every `Checkpoint` under the lease), the link transaction (`lockTarget` -> upsert -> `complete` -> publish generic `AccountLinked(owner, service, account)` event), and view building. Vendor code is only `begin`, `advance`, `refresh`, `revoke` plus its state/credential data classes.
Token access is one `GrantAccess.withToken(grant, op)`: decode -> refresh if expired (with vendor leeway) via the existing `refreshOrReuse` -> run op -> on vendor `Unauthorized` refresh once (rejected ciphertext must not be reused) and retry once -> on second failure or `GrantRejected` mark reauth. Replaces `RealDebridAccess`, `SimklConnectionService`'s token half, and both Simkl retry loops.

### 3.5 One shared vendor HTTP base
`VendorHttp` (composition, not inheritance):
1. `HttpBudget(interval, waitTimeout, timeout)` one properties type bound per service under `app.services.<name>.http`; builds the Resilience4j limiter (replaces `RealDebridRequestPacing`, `SimklRequestPacing`, `RateLimitingInterceptor`, `RateLimitingConfiguration`, and the duplicated property validation) and exposes the worst-case exchange time so `AuthorizationTimeouts` (59 lines) becomes a loop over services.
2. `call(service) { ... }` wrapper mapping to ONE sealed `UpstreamFailure`: `Unauthorized`, `RateLimited(retryAfter)`, `Rejected(status)`, `Unavailable(retryable=true)`, `Invalid` (shape check failed). A per-vendor hook `classify(ex): UpstreamFailure?` holds the quirks (RD 451/509; Simkl 400 `max_items`/`RATE_LIMIT` body, NY midnight quota; TMDB 404 -> null). Both `ApiExceptionHandler` and `ActivityFailureTranslator` then map `UpstreamFailure` once to `FailureClassification` (they already share `classifyHttpFailure`); 7 Simkl exceptions and 4 RD exceptions collapse.
3. `Cooldown` keyed by (service, account) replacing the two Guava 25 h `retryAt` caches (8464, 10451) and the write slot lock if the owner accepts one limiter per account instead of a process-local sleep.
4. `HttpsUrl.require(...)` for the 4 URL checks; `bearer(token)` once; `Validator.checked` generic.
5. TMDB adopts 1 and 2 and moves its key from the query string to the `Authorization: Bearer` read token (a `ResourceAccessException` message embeds the full request URI including `api_key`; the current code never rewrites it). Medium-confidence note, verify against Spring 7 message formatting.
Simkl OAuth on Nimbus (218 lines, its own HTTP stack, timeouts, redirects, cache, error table, 8167-8384) could become three form POSTs on the shared client (device/code, token, revoke) with endpoints from config; loses RFC 8414 discovery. Optional.

### 3.6 Estimated lines removed (net of new code)
| Area | Current | Proposed | Net |
|---|---|---|---|
| Link flow (RD service 191 + repo 125 + state/codec/exc/props 58, Simkl service 164, connections service 33, handler port 15) = 586 | | engine 150 + RD role 70 + Simkl role 50 = 270 | -315 |
| Token access (RealDebridAccess 95, SimklConnectionService 161, SimklAccountAccess 14, 401 loops about 40, AccountDisconnection 22, CredentialRefresh 24) = 356 | | GrantAccess 110 + vendor refreshers 55 + disconnect 15 = 180 | -175 |
| Registry/routing/ports (InstalledServices 38, ServiceCatalog 22, ProviderIndex 10, Routing* + port pairs 90, AccountAccess 17, SchemaVerifier 31, 3 enum `when` about 35) = 243 | | Services 45 + role interfaces 40 = 85 | -155 |
| HTTP base (pacing 36+27, http configs 11+58, props about 60, Simkl request helper 34, exception classes about 45, ApiExceptionHandler vendor branches about 25, AuthorizationTimeouts 59) = 355 | | VendorHttp about 130 | -225 |
| Watch status role (cursor columns, `SimklAccountAccess` consumers, `SimklPlaybackCheckin` 14, renames) | | | -60 |
| **Total (before optional Nimbus replacement -90)** | | | **about -850 (about -940 with Nimbus)** |
New concepts removed: ProviderCapability, ServiceCatalog, InstalledServices, ProviderIndex, 3 Routing*, 3 Provider* ports, SimklAccountAccess, ActiveSimklConnection, AuthorizedAccount/OwnerId/LinkedAccountId, Device*Attempt types, ~14 exception classes.

## 4. Correctness invariants (precise; each currently protected, keep when restructuring)
1. **Grant generation changes on every (re)link, never on refresh.** Set by `uuidv7()` in the upsert (4868). All long-running work carries the generation it started with and checks it at EVERY remote call and at publish: scan pages (`RoutingInventorySource` 4231 re-resolves per page), evidence (9193), playback (6962/6973, then re-check before ticket 6242 and at redeem 6267), watch publication (`lockForPublication` 10283, `publishWrite` 10287; `lockAccount` also requires `REAUTHORIZATION_REQUIRED = false` and takes FOR UPDATE). The generic `grant(ref)` must keep the same check order: owner scope in the SQL, then generation, then `reauthorization_required`.
2. **Owner-scoped access.** Every account lookup has `user_id = owner` in the predicate (`findOwned` 4834, `reconnectTarget` 4823, attempts `find/claim/cancel` carry `user_id`). Attempts are located by owner+id first (`providerFor` 461) and only then dispatched; never load an attempt by id alone. `ScanTarget` selection checks all ids belong to the owner (3973).
3. **Reconnect target is captured before the vendor call and verified twice**: at attempt creation (INSERT...WHERE EXISTS with generation, 435) and at completion (FOR UPDATE with owner, provider, **same external account id**, generation; 4884). A different vendor account approved during reconnect must fail with `ReconnectMismatch`, not link a new account or overwrite.
4. **Lease semantics.** Attempt lease: claim sets `lease_id` and `next_poll_at` in ONE statement (shared throttle across replicas); `checkpoint`, `complete`, `updateNextPoll`, `terminatePoll` all require `lease_id = mine AND lease_until > now`; lease is cleared by every terminal write. Refresh lease: CAS includes ciphertext + generation + not-flagged; `saveRefreshed` requires lease id, unexpired, unchanged ciphertext. Lease expiry compared with DB time (`statement_timestamp()`/`clock_timestamp()`), never JVM clock (ARCHITECTURE.md 104). Lease duration must exceed the worst-case vendor exchange (`AuthorizationTimeouts`; keep as per-service budget check).
5. **Never reuse a rejected token.** `refreshOrReuse` throws Busy when the reloaded ciphertext equals the one just rejected (1781); Simkl passes `rejected` and compares access tokens (7640).
6. **Remote calls outside transactions.** Device polling, profile fetch, revoke, refresh run before/after the short link transaction; link transaction contains only SQL (`TransactionTemplate`; `lockReconnectTarget` is `Propagation.MANDATORY`).
7. **Secret hygiene.** State wiped atomically with the receipt (V9 CHECK); secret-bearing classes without `toString` (`LinkedAccount` 4748, `DeviceCode`, `SimklStoredToken`, `PlaybackTicket`); exception text for linking failures logs only class names (2053); never put provider response bodies in problems.
8. **Idempotent completion.** A retried `/complete` after receipt returns Completed without touching credentials; delete of an attempt requires `account_id IS NULL`.
9. **RD checkpoint-before-next-call.** Single-use `device/credentials` and token exchange results are persisted under the lease before the next remote step; resume from stored stage. In the generic engine this is exactly `Checkpoint` in `LinkStep`, persisted before the next `advance`.
10. **Not-configured is not rejected.** A missing installation setting yields `ProviderNotConfigured` and must never flip `reauthorization_required` (ARCHITECTURE.md 77). With conditional beans, the failure becomes `ServiceNotInstalled` at `role()` lookup, before any credential is decoded.
11. **Crypto contexts are purpose- and service-bound and stable.** Fix: account context must include the service (`account:<service>:<owner>:<externalId>`), approval context `link:<service>:<owner>:<attempt>`. Changing strings requires re-link (acceptable, nothing in production).
12. **Watch writes are fenced and serialized per account**: provider write then local publication under the same per-account lock, publication rejected if the generation changed (10501). A write that was not confirmed by the vendor must not publish locally (`confirmedMovies` 9108).
13. **Delta is not deletion**: only a complete membership permits deletes (8929-8936); keep inside the Simkl adapter/`WatchDelta.authoritative`.
14. Playback ticket is bound to the exact `AuthorizedAccount` including generation and is rechecked at redeem (6267); `PlaybackTickets.issue` enforces https and no userinfo (6315).

## Candidate cuts
| Item | Est. lines removed | Risk |
|---|---|---|
| Merge `SourceDetailsReader` + routing + provider port into `InventoryRole` | 75 | Low |
| Delete `InstalledServices`, `ServiceCatalog`, `ProviderIndex`, `ProviderCapability`; use `Services` registry + conditional beans | 110 | Low |
| Replace RD `DeviceAuthorizationRepository` facade and parallel attempt types with the shared repo | 125 | Low |
| Generic `LinkAttempts` engine; RD and Simkl reduced to `advance` | 190 net (on top of the repo cut) | Medium (RD 3-stage checkpoint resume must keep tests in realdebrid/DeviceAuthorizationServiceTests) |
| Generic `GrantAccess.withToken` replacing `RealDebridAccess`, Simkl token half, 3 retry loops | 175 | Medium (concurrency semantics; keep `refreshOrReuse` unchanged) |
| One `VendorHttp` (budget, call wrapper, cooldown); collapse 11 vendor exceptions and 5 vendor handlers in `ApiExceptionHandler` | 225 | Medium (changes HTTP error types; regenerate OpenAPI) |
| `Service` enum with properties instead of PG enum + 3 `when` tables + schema verifier + partial index literal | 70 | Low (DB change; no prod) |
| Move Simkl cursor columns to one opaque `cursor`; `WatchStatusRole` | 60 | Low-Medium |
| Drop `SimklPlaybackCheckin` + `PlaybackCheckin` (fold into `WatchStatusRole.push(Checkin)`) | 25 | Low |
| Optional: replace Nimbus OAuth client by shared RestClient form POSTs | 90 | Medium (loses RFC 8414 discovery, error parsing) |
| Optional: drop process-local Simkl write slot in favour of the single per-service limiter | 30 | Low-Medium (Simkl 1/s write guidance; needs `limitRefreshPeriod` 1050 ms for writes only) |
| Optional: Simkl `simkl-public` movie lookup/detail paths if the metadata feature is cut (related films, redirect lookup, enrichment) | about 330 (SimklCatalog* 119, SimklLookup 20, MovieLookup 53, SimklMovieEnrichment+Movies 114, redirect/DTOs) | Product decision; see questions |

## Invariants to preserve
See section 4 items 1-14 (grant generation, owner-scoped access, reconnect target double verification, lease fencing with DB time, never reuse rejected token, remote calls outside transactions, secret hygiene, idempotent completion, RD checkpoint-before-next-call, not-configured is not rejected, service-bound crypto contexts, per-account fenced watch writes, delta is not deletion, ticket bound to generation).

## Open questions for the owner
1. Rename now? Proposal: Service / Account / Grant / Role / Link attempt and API paths `/api/services`, `/api/accounts`, `/api/link-attempts` (web regenerates; `capabilities` becomes `roles`). Accept or choose other words?
2. Merge evidence into the inventory role (judgment: yes, they are 1:1 today and the evidence is always about an inventory entry)?
3. Should a second inventory service (not debrid) or second watch service be a stated goal? If not, the generic `LinkRole`/`WatchStatusRole` abstraction is justified mostly by deleting duplicated code (about 850 lines), not by extensibility; I still recommend it because two vendors already show the duplication.
4. PG enum versus TEXT+CHECK for the service column (and drop the partial unique index in favour of cardinality enforced in the link transaction)?
5. Is Simkl write support (watch/plan/checkin, write limiter, scope check, `WatchStatusWriter` 96 lines + `SimklWrites` 138 + `SimklWriteApi` 67) essential, or is read-only watch status enough for v1? About 300 lines.
6. Is Simkl as a public metadata/artwork/related-movies source essential next to TMDB (about 330 lines, plus the `SIMKL_*` metadata precedence in the catalog)? Slice 03 may interact.
7. TMDB key as bearer header: acceptable (v3 read access token) or keep `api_key`?
8. Should a generation mismatch be its own non-retryable `StaleGrant` problem instead of `ConnectionReauthorizationRequiredException` (`resolveConnection` 361 currently tells the user to reconnect even when they just did)?
9. Per-process pacing is not a fleet quota (ARCHITECTURE.md 125): with multiple replicas the RD 300 ms and Simkl 110 ms budgets multiply. Acceptable, or move pacing to the database/Temporal task queue rate limit?
