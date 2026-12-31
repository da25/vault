# 06 - HTTP API, identity and the web client

Scope: all `*Controller` parts, identity/security, library/watchlist/playback query code, `app/api` error handling,
`apps/media-library/openapi.json`, and `apps/web/src`. Line refs are `MediaLibrary.kt:N` unless a file is named.
Facts are cited. Judgments are marked **(J)**.

## 1. Facts: the current API

### 1.1 Endpoint inventory (27 operations: 26 in openapi.json plus 1 hidden stream redirect)

Auth for every row except where noted: session cookie from OIDC login (`anyRequest().authenticated()`, 7323 region),
unauthenticated -> bare 401 with empty body. All mutating methods need the CSRF header. "Web" = used by apps/web.

| # | Method + path | Purpose | Request -> response | Web |
|---|---|---|---|---|
| 1 | GET `/api/auth/csrf` (permitAll, :1250) | hand out the session CSRF token | -> `CsrfHeaders{headerName,token}` | yes (raw fetch, http.ts) |
| 2 | GET `/api/me` (:3676) | current user; 403 if user row gone | -> `AppUser` | yes |
| 3 | GET `/api/providers` (:6394) | installed integrations + capabilities | -> `Items<Provider>` | yes |
| 4 | GET `/api/providers/{provider}/logo` (:6406) | SVG from classpath | -> image/svg+xml | yes, via `<img src=provider.logoUrl>` |
| 5 | GET `/api/connections` (:1580) | list connections | -> `Items<Connection>` | yes |
| 6 | GET `/api/connections/{id}` (:1586) | one connection | -> `Connection` | **no** |
| 7 | DELETE `/api/connections/{id}` (:1594) | disconnect | 204 | yes |
| 8 | POST `/api/connection-authorizations` (:1465) | start device-code flow; optional `connectionId` = reconnect | `{provider, connectionId?}` -> 201 `Pending` + Location | yes |
| 9 | GET `/api/connection-authorizations/{id}` (:1478) | read attempt | -> `ConnectionAuthorization` (oneOf) | **no** |
| 10 | POST `/api/connection-authorizations/{id}/complete` (:1486) | poll provider; 200 `Completed` or 202 `Pending` + Retry-After | -> union | yes (raw fetch, pollAuthorization.ts) |
| 11 | DELETE `/api/connection-authorizations/{id}` (:1528) | cancel | 204 | yes |
| 12 | POST `/api/syncs` (:9295) | start inventory sync for a set of connections (Temporal signalWithStart) | `{connectionIds[1..100]}` -> 202 `SyncSubmission{items,failures}` | yes |
| 13 | GET `/api/syncs` (:9305) | Temporal visibility list; filters `connectionId`,`status`; cursor | -> `CursorPage<Sync>` (limit 20/50) | yes (limit 20 only) |
| 14 | GET `/api/syncs/{id}?connectionId=` (:9322) | one run; `connectionId` REQUIRED because workflowId = f(user, connection) | -> `Sync` | yes (polled every 3 s) |
| 15 | POST `/api/syncs/{id}/cancel?connectionId=` (:9332) | cancel run | -> 202 `Sync` | yes |
| 16 | GET `/api/library/movies` (:4266) | owned, identified movies; `type,sort,watched,search,connectionId*,cursor,limit` | -> `CursorPage<LibraryMovie>` (48/100) | yes (infinite) |
| 17 | GET `/api/library/movies/{id}` (:4296) | one library movie | -> `LibraryMovie` | **no** |
| 18 | GET `/api/library/movies/{id}/copies` (:4304) | paged copies | -> `CursorPage<LibraryCopy>` | **no** |
| 19 | GET `/api/media/{id}` (:5215) | full detail incl. owned copies, externalIds, watchStatus | -> `MediaDetail` | yes |
| 20 | GET `/api/media/{id}/enrichment` (:5223) | TMDB cast + Simkl recommendations/similar, 12 h in-memory cache; no principal | -> `MediaEnrichment` | yes |
| 21 | POST `/api/media/resolve` (:5229) | external id (tmdb/simkl/imdb) -> catalog movie id; creates the movie if unknown; in-memory 20/min limit | `{provider:String,type:String,externalId:String}` -> `{mediaId}` | yes |
| 22 | PUT `/api/media/{id}/watch-status` (:5237) | write watch status to Simkl + local | `{status: NONE/PLAN_TO_WATCH/WATCHED}` -> 204 | yes |
| 23 | POST `/api/playbacks` (:6115) | mint stream ticket; `intent=PLAY` also does Simkl check-in | `{copyId,intent}` -> 201 `PlaybackLink{streamUrl,expiresAt}` | yes |
| 24 | GET/HEAD `/api/playback/streams/{ticket}` (:6133, permitAll, `@Hidden`) | redeem bearer ticket -> 307 to provider URL | -> redirect | yes (player opens it) |
| 25 | GET `/api/watchlist` (:10549) | planned movies of the Simkl connection; `sort,search,cursor,limit` | -> `WatchlistPage{state,revision,lastCheckedAt,items,nextCursor}` (18/36) | yes (infinite, hand-written) |
| 26 | POST `/api/watchlist/refresh?force=` (:10567) | refresh from Simkl; returns when done (CompletableFuture) | -> `WatchlistRefresh{revision,lastCheckedAt}` | yes (on every tab-visible) |
| 27 | POST `/api/watchlist/details` (:10578) | client sends ids of movies with `needsDetails`; server fetches Simkl detail | `{ids[1..36]}` -> bare JSON integer | yes |

Framework endpoints outside OpenAPI: `/oauth2/authorization/google`, `/login/oauth2/code/google`, `POST /logout` (204).

### 1.2 How much of the OpenAPI the web uses

- 22 of 26 documented operations are used (85%). Unused: #6, #9, #17, #18 (plus `CursorPageLibraryCopy`). #1 and #10 are called by
  raw `fetch` because the generated client cannot express them (csrf bootstrap; a POST that is 200-or-202).
- Generated client: `src/lib/api/vault.ts` 2,906 lines + `vault.schemas.ts` 620 = 3,526 generated lines for 26 operations
  (~135 lines/operation; every query emits 4 overloads + key + options + url). Only 13 `useX` hooks are imported; the rest
  of the hook surface is dead weight. Seven more operations are called imperatively, not through hooks (`getCurrentUser`, `listWatchlist`,
  `enrichWatchlist`, `refreshWatchlist`, `createSync`, `cancelSync`, `resolveMedia`).
- Schemas: 36 components. The `ServiceProvider` enum is inlined 6 times in the TS (`ConnectionProvider`, `CompletedProvider`,
  `PendingProvider`, `ConnectionAuthorizationProvider`, `CreateConnectionAuthorizationRequestProvider`, `ProviderId`) because
  the jOOQ enum is not a named component; `WatchStatus` is inlined 3 times (`LibraryMovieWatchStatus`, `MediaDetailWatchStatus`,
  `UpdateWatchStatusRequestStatus`); the `oneOf` authorization union generates intersection types that the web must cast.
- Response fields the web never reads: `LibraryMovie.watched` / `MediaDetail.watched` (derived getter at 4400, 5280),
  `MediaDetail.type`, `externalIds.simklSlug`, `posterUrl` (on MediaDetail), `SyncResult.unresolved/skipped`.
  `type: "movie"` is hard-coded by the web in 3 call sites; `MediaType` has one value (`enum class MediaType { movie, }`, :4397).

### 1.3 Resource-model and naming inconsistencies (facts)

- One concept, many names. A user's link to a provider account: `Connection` (API, `/api/connections`, `connectionId`),
  `LinkedAccount`/`LinkedAccountId`/`AuthorizedAccount` (domain, :1316-1326), `inventory_entry.account_id` / `ENTRY.ACCOUNT_ID`
  (DB, copies carry `ACCOUNT_ID` but API calls it `connectionId`, :4575), `InventoryAccountNotFoundException` AND
  `ConnectionNotFoundException` mapped to the same 404 (:1020-1024), web `ConnectedAccount` + routes `/accounts`, `/account`,
  `inventoryAccounts`, `watchlistAccount`. `externalAccountId`/`accountUrl` on `Connection`.
- Provider vs service: `ServiceProvider`, `ServiceCatalog`, `/api/providers`, message "This service is not configured" (:1608).
- Movie vs media vs title: `/api/library/movies` + `LibraryMovie`; `/api/media` + `MediaDetail` + `MediaEnrichment` +
  `MediaResolveResponse.mediaId`; `WatchlistMovie`; `RecommendedMovie`; `MediaType`. Same UUID is addressed through two
  prefixes with two different representations (#17 vs #19).
- Copy vs entry: API `LibraryCopy` + `/copies` + `copyId`, but `MediaDetail.entries`, DB `inventory_entry`, web `entry`.
- Sync identity: `Sync.id` is the Temporal runId, yet GET/cancel need `connectionId` in the query string because the
  workflow id is `f(user, connectionId)`: a sub-resource addressed as a top-level one (#14, #15).
- Path styles: noun-collections (`/syncs`, `/playbacks`), singular collection (`/watchlist`), two playback prefixes
  (`/api/playbacks` vs `/api/playback/streams`), verbs-as-subpaths (`/complete`, `/cancel`, `/refresh`, `/details`, `/resolve`,
  `/enrichment`), long compound noun (`connection-authorizations`).
- Casing: provider ids lowercase snake (`real_debrid`, jOOQ enum), every other enum UPPER_SNAKE, `MediaType.movie` lowercase.
- Query param name drift: API `search`, web URL `q`; `watched` (filter, values ALL/UNWATCHED/WATCHED) vs `watchStatus`
  (value, NONE/PLAN_TO_WATCH/WATCHED/DROPPED) vs `WatchStatusUpdate` (subset) vs `WatchedFilter`; `connectionId` repeated param
  on library but body array `connectionIds` on sync create.
- Status codes for the same pattern: create -> 201 + Location (authorization), 201 without Location (playback), 202 (sync),
  200 for an action (refresh), bare JSON integer body for `/watchlist/details`.
- `/api/me` throws 403 (not 401) when the session's user row is missing (:3678); `ResponseStatusException` is also used for
  400/429 in resolve (:5431, :5449).

### 1.4 DTO and enum duplication (facts)

- Movie summaries: `LibraryMovie` (10 fields), `WatchlistMovie` (9, + `needsDetails`, `year`), `MediaDetail` (17), `RecommendedMovie`
  (6), web `MoviePresentation`/`MovieHero = Omit<MediaDetail,...>` re-unify them client-side. They share
  id/title/backdropUrl/logoUrl/youtubeTrailerKey/runtimeMinutes/genres/watchStatus. `WatchlistReader` also does
  `backdropUrl ?: posterUrl` (:10950) so the backend, not a field, decides the artwork fallback.
- Envelopes: `Items<T>` (no paging, :6103), `CursorPage<T>`, `WatchlistPage` (own envelope + state/revision/lastCheckedAt),
  `SyncSubmission{items,failures}`; springdoc emits 5 generated wrapper schemas for them.
- Three cursor codecs, all base64url of pipe-joined text, hand-rolled: `LibraryCursor` (3 variants: recent|title|copy, :4323-4383),
  `WatchlistCursor` (scope|asOf|bucket|id|key, :10881-10918) and Temporal page token (:9558-9645). Three limit policies (48/100,
  18/36, 20/50) and three max cursor lengths (512, 4096, 512), each as separate controller constants (9 constants).
- Enums visible on the wire: 15 (`ServiceProvider`, `ProviderCapability`, `AccountCardinality`, `ConnectionStatus`,
  `ConnectionAuthorizationStatus`, `SyncState` (7 values), `SyncStartIssue`, `WatchStatus` (4), `WatchStatusUpdate` (3),
  `WatchedFilter`, `LibrarySort`, `WatchlistSort`, `WatchlistState`, `MediaType`, `PlaybackIntent`).
- Status vocabulary overlap: watchlist `state` (DISCONNECTED/RECONNECT_REQUIRED/PENDING/READY) restates
  Connection existence + `Connection.status` + "never synced"; the web then recombines both
  (`reconnect = refresh.reconnect || state === "RECONNECT_REQUIRED"`, WatchlistView.tsx:108). `SyncState` has 7 values; the web
  distinguishes 3 groups (active = RUNNING|PAUSED, error = FAILED|TIMED_OUT|TERMINATED, other).

### 1.5 Error model (facts)

- Mechanism: Spring `ProblemDetail` (RFC 9457) with `type = urn:media-library:<slug>`; helper `apiProblem` (:1140-1147),
  `ApiExceptionHandler` (128 lines, 21 exception classes -> 9 statuses), `SyncExceptionHandler` scoped to one controller
  (60 lines, 4 more slugs), hand-written OpenAPI customizer `ApiProblemDocumentation` (28 lines) adding a `default` response.
- Slugs in code: playback-link-invalid, playback-copy-unavailable, playback-unavailable, resource-not-found,
  authorization-expired, account-limit, reconnect-mismatch, authorization-conflict, unsupported-provider, invalid-cursor
  (reused for `InvalidSyncCursorException`), provider-not-configured, authorization-denied, provider-authorization-rejected,
  connection-busy (+`Retry-After: 1`), connection-reauthorization-required, provider-rate-limited (+Retry-After),
  access-denied, provider-unavailable, temporal-unavailable, sync-not-found, sync-error, sync-operation-unconfirmed = 22 slugs.
- Status overload: 409 carries 6 different slugs, 410 is "expired" for two unrelated things, 502 is one catch-all
  (`RestClientException`), `provider-authorization-rejected` is 401 though the *client's* session is fine (a caller-visible
  401 triggers the web's "sign in again" path).
- Not uniform: Spring Security 401/403 have empty bodies, CSRF failure is signalled by header `X-Vault-Csrf-Invalid: 1`
  (:7302-7308), `ResponseStatusException` yields default `about:blank` problems, bean-validation failures yield default
  `about:blank` with no per-field `errors`. `title` is never set; the web falls back to `detail`.
- What the web actually keys off: 4 slugs (`connection-busy`, `provider-unavailable`, `connection-reauthorization-required`,
  `playback-copy-unavailable`) plus HTTP status 401/403/410/429 and `Retry-After`. 18 of 22 slugs are consumed by nobody.

### 1.6 Where the web re-derives or works around backend shape (facts, with file:line)

| Workaround | Where | What backend shape it compensates for |
|---|---|---|
| Join connections x providers into `ConnectedAccount`, pick `watchlistAccount`/`inventoryAccounts` by capability | lib/linkedAccounts.ts (52 lines), useVaultConnections.ts | `Connection` carries no capabilities / display name |
| Hand-built CSRF fetch, in-flight promise cache, reset, one retry on `X-Vault-Csrf-Invalid` | lib/http.ts:100-127, 175-198 (~55 lines) | session CSRF token needs a bootstrap endpoint; empty-body 403 |
| Hand-parse 200-vs-202 + body discriminator + Retry-After | accounts/pollAuthorization.ts (38 lines) | two 2xx shapes on one operation, `oneOf` union |
| Track "observed runs", merge history + per-run GET polls (N `useQueries`, 3 s), "handled completion" set, `offersLibraryUpdate` interpreting `result.identified/removed`, cache-matrix `reconcileSync` | lib/useSyncState.ts (197), lib/syncCompletion.ts (54) | runs are addressed by (id, connectionId); no "current sync" on connection; no "library changed" signal |
| `["watchlist-revision", id]` cache + `reconcileWatchlist` page surgery comparing `revision`/`lastCheckedAt` | useWatchlistRefresh.ts, lib/watchlist.ts:88-118 | refresh and list are separate endpoints with a manual snapshot token |
| Fire `POST /watchlist/refresh` on every tab-visible event on /watchlist and /library | useWatchlistRefresh.ts:46-54 | server freshness gate is invoked as a poll by the client |
| Batch `POST /watchlist/details` in 36s, then reload the whole watchlist | lib/watchlist.ts:121-143 (useWatchlistDetails) | lazy detail hydration driven by the client (`needsDetails`) instead of by the refresh job |
| `effectiveWatchFilter`: drop the `watched` filter unless the watchlist account is ACTIVE | lib/queries.ts:13, LibraryView.tsx:94, VaultShellContext.tsx:299 | backend semantics of `watched` depend on a connection; the client knows the rule |
| De-dupe library items by id after paging | LibraryView.tsx:~108 | infinite refetch overlap |
| Regex-parse HDR/DV/Atmos/TrueHD/Remux from the release name | lib/preferences.ts:55-77, MediaDetailView.tsx:498 | quality attributes are identified only partly (resolution) server-side |
| Seed detail hero from cached library/watchlist item (`{...hit, watchStatus:"PLAN_TO_WATCH"}`) | media/mediaDetailHelpers.ts:20-45 | summary shapes differ, watchlist items carry no status |
| `resolveMedia` round trip to open a recommendation + `/media/[provider]/[type]/[id]` route | RelatedMoviesShelf.tsx:81, MediaExternalResolver.tsx | recommendations are external ids, not catalog movies |
| Absolute stream URL, player deep links | lib/playback.ts | `streamUrl` is returned relative |
| Hand-written `queryKey` regex `/^\/api\/media\/[^/]+$/` to invalidate details | lib/queries.ts:59 | key = URL leak of the generated client |
| Remove/reset 5 query families on connect/disconnect | useVaultConnections.ts:44-56 | no server-driven cache coherence; this is also correct behavior to keep, but it is a 4x hand-coded matrix |

Also: 9 sites in the web test `error.status === 4xx`; `LIBRARY_SORT_VALUES`/`WATCHED_FILTER_VALUES` mirror enums the
generated schema already has.

## 2. Identity, session, CSRF assessment (brief)

Facts: Google OIDC via `oauth2Login`, `AppOidcUserService` (:1176) maps verified `(issuer, subject)` to an app user, requires a
verified email, writes in its own transaction after the userinfo call (remote call outside a transaction: keep).
`AppPrincipal` extends `DefaultOidcUser` and name = userId (:1207); stored in Spring Session JDBC (7 d, HttpOnly, Secure,
SameSite=Lax). Same-origin only: Next rewrites `/api`, `/oauth2`, `/login/oauth2`, `/logout`; backend binds 127.0.0.1;
`proxy.ts` host allow-list. Every repository call takes `userId` from the principal (owner scoping holds across all
controllers I read). CSRF is the default session synchronizer token fetched from `/api/auth/csrf` (permitAll).
`/api/playback/streams/*` is permitAll: bearer ticket = AES-encrypted `StreamGrant(copyId, account+generation, target URL, exp)`,
revalidated against ownership and credential generation on every redeem (:6218-6273) and answered with 307 `no-store`.
Sign-in also kicks a background Simkl watchlist refresh (`@EventListener InteractiveAuthenticationSuccessEvent`, :8470).

Judgments **(J)**:
1. Sound: (issuer, subject) identity, verified-email gate, server-side sessions, ownership + generation revalidation on redeem,
   encrypted bearer ticket, same-origin deployment with SameSite=Lax. Do not weaken these.
2. `/api/auth/csrf` is anonymous and `HttpSessionCsrfTokenRepository` creates a JDBC session row per anonymous call (storage
   growth/DoS surface) and forces bespoke client code. Spring Security 7 (Boot 4) documents `csrf { spa() }` (cookie
   `XSRF-TOKEN` readable by same-origin JS + BREACH-safe handler); it deletes the endpoint, `CsrfHeaders`, the
   `X-Vault-Csrf-Invalid` header handler and ~55 web lines. Caveat from the docs: the cookie is cleared on login/logout and a
   fresh one must be produced afterwards; verify with the existing `SignInRoutingTests` flow before committing.
3. `AppPrincipal` serializes the whole OIDC `idToken`+`userInfo` into every session row (serialVersionUID coupling). A principal
   holding only `userId` + authorities would shrink sessions; the Google token is not used after sign-in.
4. `/api/me` returning 403 for "user row missing" should be 401 plus session invalidation; a deleted user keeps working until
   the 7 d session expires (every other endpoint trusts the userId blindly).
5. 17 handler methods repeat `@AuthenticationPrincipal principal: AppPrincipal` then `principal.userId`. A meta-annotation
   `@CurrentUserId` (`@AuthenticationPrincipal(expression = "userId")`) is the canonical Spring feature and removes ~35 lines
   and the `AppPrincipal` import from controllers.
6. `IdentityProperties` validates three config paths as relative URIs (21 lines) against operator-set config; low value (-15).
7. Security-failure bodies are empty while domain failures are problem+json; unify (section 4.5).
8. The only abuse limiter is the in-memory per-user window on `resolve` (`ConcurrentHashMap<UUID, MutableList<Instant>>`, :5419,
   unbounded keys). Provider endpoints that do remote I/O (device poll, sync start, refresh, playback mint) have only
   provider-side limits. Not a bug today (single-owner), but note it when adding a second limiter.

## 3. First-principles view of the data and query patterns

- Read paths the UI really needs: (a) "my movies" = movies with >=1 visible identified copy, filtered by watch status /
  search / connection, sorted by added/title; (b) "my plan to watch" = movies whose watch status is PLAN_TO_WATCH (owned or
  not), sorted by added/released/title; (c) one movie: metadata, my watch status, my copies; (d) connections with their health
  and last sync; (e) async work state: the current sync of a connection, a pending device authorization.
- (a) and (b) are the same query with two predicates (`owned`, `watchStatus`) over the same shape. Today they differ in
  controller, DTO, page envelope, cursor, limits, sort enum, and query class (`LibraryQueries` 307 lines, `WatchlistQueries`
  264 lines). The only genuine difference is hydration: watchlist rows can lack metadata (`needsDetails`).
- Sync is one long-lived Temporal workflow per (user, connection); runs are not user-facing history. The UI needs "current/latest
  run of this connection", never a history list (the web asks for `limit 20` only to discover running runs).
- Watchlist refresh is "bring this connection up to date" for a different connection type: same verb as inventory sync.

## 4. Proposal: one coherent API

### 4.1 Vocabulary (one name per concept)

- **Connection** = a user's link to one provider account. Delete "linked account", "account" (as a noun for this), "service".
  Rename `AuthorizedAccount`/`LinkedAccountId`/`ACCOUNT_ID` to `Connection*`/`connection_id` (coordinate with the data-model agent).
- **Provider** = an installed integration kind (`REAL_DEBRID`, `SIMKL`), with **capabilities** (INVENTORY, PLAYBACK, WATCH_STATUS;
  rename WATCHLIST, which is a UI notion, to the data it really is).
- **Movie** = catalog title; `/api/movies/*` only (drop `media`, `library`, `watchlist` prefixes; drop the one-valued `MediaType`).
- **Copy** = one playable file of a movie in a connection (API/web/DB all say copy; drop `entries`).
- **Device authorization** = the OAuth device grant attempt (the upstream RFC 8628 term), replacing `connection-authorization`.
- **Sync** = singleton sub-resource of a connection: "its latest/current run".
- Enums UPPER_SNAKE everywhere, each a named schema (one TS type each). Provider ids become `REAL_DEBRID`/`SIMKL` on the wire
  (map the DB literal once at the jOOQ boundary); this also fixes the 6x inlined enum.

### 4.2 Status vocabulary (few canonical)

- `ConnectionStatus`: `ACTIVE | REAUTHORIZATION_REQUIRED` (unchanged; it is the real state and what the web reads).
- `SyncState`: `RUNNING | COMPLETED | FAILED | CANCELED` (map Temporal PAUSED->RUNNING, TERMINATED/TIMED_OUT->FAILED; the
  web already collapses to three groups). Keep `SyncResult` counters; add `libraryChanged: Boolean` to the result so the
  client stops interpreting counters.
- `DeviceAuthorizationStatus`: `PENDING | COMPLETED`; failures are problems (410 expired, 403 denied), not statuses.
- `WatchStatus`: `NONE | PLAN_TO_WATCH | WATCHED | DROPPED` (Simkl's own); `PUT` rejects DROPPED (keep `WatchStatusUpdate`, it is
  a genuine write-subset).
- Delete `WatchlistState`, `SyncStartIssue`, `WatchedFilter`, `PlaybackIntent`, `MediaType`, `LibrarySort`+`WatchlistSort`
  (-> one `MovieSort`: `ADDED | RELEASED | TITLE`). 15 enums -> 9.

### 4.3 Resources and operations (27 -> 18)

```
IDENTITY    GET  /api/me                                  -> User            401 if no session / no user row
            POST /logout (framework)                      204        CSRF via csrf{spa()}: no endpoint
PROVIDERS   GET  /api/providers                           -> Page<Provider{id, capabilities, singleConnection}>   installed only
CONNECTIONS GET  /api/connections                         -> Page<Connection{id, provider, capabilities, externalAccountId,
                                                               profileUrl?, status, lastSyncedAt?, sync?: Sync}>
            DELETE /api/connections/{id}                  204
SYNC        POST   /api/connections/{id}/sync             202 Sync      (signalWithStart; also drives Simkl refresh)
            GET    /api/connections/{id}/sync             -> Sync       latest run (workflowId is deterministic)
            DELETE /api/connections/{id}/sync             202 Sync      cancel
DEVICE AUTH POST   /api/device-authorizations             {provider} -> 201 DeviceAuthorization + Location
            POST   /api/connections/{id}/device-authorizations  -> 201     reconnect (removes nullable connectionId)
            POST   /api/device-authorizations/{id}/poll   -> 200 DeviceAuthorization (always 200; Retry-After when PENDING)
            DELETE /api/device-authorizations/{id}        204
MOVIES      GET  /api/movies?owned&watchStatus*&q&connectionId*&sort&cursor&limit  -> Page<MovieSummary>
            GET  /api/movies/{id}                         -> MovieDetail (summary fields + overview, director, certification,
                                                               externalIds, copies[] (owned, ranked, unpaged: bounded by one title))
            GET  /api/movies/{id}/enrichment              -> {cast, recommendations, similar}   best-effort, never 5xx
            PUT  /api/movies/{id}/watch-status            204
            POST /api/movies/resolve                      {source: TMDB|SIMKL|IMDB, externalId} -> {movieId}   (Jackson enum, no string parsing)
PLAYBACK    POST /api/copies/{id}/playbacks               {checkIn=true} -> 201 {url (absolute), expiresAt}
            GET|HEAD /api/playbacks/{ticket}              307 (permitAll, hidden)
```

Mapping of old to new: library list + watchlist list -> `GET /api/movies` (library = `owned=true`; watchlist =
`watchStatus=PLAN_TO_WATCH`; web "unwatched" pill = `watchStatus=NONE,PLAN_TO_WATCH,DROPPED`); `/library/movies/{id}`,
`/copies`, `/connections/{id}`, `/connection-authorizations/{id}` GET deleted (unused); `/watchlist/refresh` folded into
`POST /connections/{simklId}/sync`; `/watchlist/details` deleted (see 4.6); `/api/auth/csrf` deleted; provider logo endpoint
deleted (logos ship with the web next to `public/logos/dmm.svg`; `Provider` loses `displayName`/`logoUrl`, those are UI copy);
`GET /syncs` list deleted; `POST /syncs` batch + `SyncSubmission{items,failures}` replaced by one POST per connection
(the web already fans out cancels with `Promise.all`; partial failures become per-request problems).

### 4.4 One pagination style

`Page<T>(items, nextCursor: String? = null)` for every collection (replaces `Items`, `CursorPage`, `WatchlistPage`,
`SyncSubmission`'s envelope). Parameters `cursor` and `limit` via one validated `PageQuery` binding (default 48, max 100;
cursor max 512). One `CursorCodec` encoding a typed key list (sort values + id) with the owning scope folded in; deletes the three
hand-rolled codecs and the `LibraryCursor.Copy` variant. Sync history paging disappears with the list endpoint.

### 4.5 One error format

RFC 9457 `application/problem+json` for EVERY failure, including Spring Security 401/403 and validation:
`{type, title, status, detail, instance?, errors?[{field,message}], retryAfterSeconds?}`. `type` is `urn:media-library:<slug>` from a
closed catalogue of ~11 slugs, each with a fixed status:

| slug | status | covers today |
|---|---|---|
| invalid-request | 400 | bad cursor, validation (`errors[]`), unsupported provider, bad external id |
| unauthenticated | 401 | empty-body 401 today |
| forbidden / csrf-invalid | 403 | access-denied, `X-Vault-Csrf-Invalid`, authorization-denied |
| not-found | 404 | connection/movie/copy/sync/authorization not found |
| conflict | 409 | account-limit, reconnect-mismatch, authorization-conflict, playback-unavailable, stale copy |
| reauthorization-required | 409 | `connection-reauthorization-required` (the web keys off it) |
| busy | 409 | `connection-busy` (+Retry-After) |
| expired | 410 | authorization-expired, playback-link-invalid |
| rate-limited | 429 | provider-rate-limited, resolve limiter (+Retry-After) |
| upstream-unavailable | 502 | provider-unavailable, provider-authorization-rejected (stop sending 401) |
| unavailable | 503 | provider-not-configured, Temporal unreachable, sync unconfirmed |

Mechanism: domain exceptions extend one `ApiException(slug, status, retryAfter?)` so the handler is one method, plus one for
`RestClientException`/`UpstreamServiceException` (message redacted, as today), one for Temporal gRPC, one for Security. This
deletes the two `when` ladders and the 21-class list (`ApiExceptionHandler` 128 + `SyncExceptionHandler` 60 + `ConnectionExceptions`
19 + `ApiProblem` 8 = 215 lines -> ~85). The `Retry-After` header and the redaction rule (never forward provider bodies/URLs) are kept.

### 4.6 Compositional changes worth their cost

- Sync as singleton + embedded `Connection.sync`: the web polls ONE query (`/api/connections`, only while some `sync.state==RUNNING`)
  instead of history list + N run queries + observed-run bookkeeping. Cost: connection list performs up to N Temporal
  `describe` calls; degrade to `sync=null` if Temporal is down. Alternative if that coupling is unwanted: keep `GET .../sync`
  per connection and let the web poll only running ones (needs one extra field `Connection.syncRunning` or similar).
- Watchlist = Simkl connection + `/api/movies?watchStatus=PLAN_TO_WATCH`. Page-level `state`/`revision`/`lastCheckedAt` die:
  DISCONNECTED = no connection with the capability, RECONNECT_REQUIRED = `Connection.status`, PENDING = `lastSyncedAt == null`,
  `lastCheckedAt` = `Connection.lastSyncedAt`. The refresh-on-visibility poll becomes `POST /connections/{id}/sync` (server keeps
  its freshness gate and returns the current state with 202/200).
- Hydrate watchlist metadata server-side inside the refresh job (the `SimklMovieEnrichment` with its semaphore and cool-downs
  already exists, :8053) and expose `MovieSummary` with all-nullable detail fields. `needsDetails`, `POST /details`, the
  bare-integer response, `WatchlistDetailsRequest` and web `useWatchlistDetails` all go. Cost: refresh takes longer, so run it
  in the background and let the list return what exists (the sync state tells the UI it is still hydrating).
- Replace `PlaybackIntent` enum with `checkIn: Boolean` (it names the one real effect: Simkl check-in).
- Add `capabilities` to `Connection` so clients need no join with `/providers`.
- Quality attributes (HDR/DV, audio, remux) extracted once at identification time and returned as `copy.quality`, replacing the
  web regexes (needs the identification agent's agreement; see open questions).
- `MovieSummary`/`MovieDetail` share one field set and one Kotlin mapper; web seed-from-cache becomes plain assignability.
- Flatten `ConnectionAuthorization` `oneOf` into one `DeviceAuthorization{id, provider, status, expiresAt, userCode?,
  verificationUrl?, pollIntervalSeconds?, connectionId?}`. The sealed union costs 12 lines of `@Schema` + 22 lines of `@ApiResponses`
  and produces intersection types the web casts; a flat DTO is generator-friendly. Sealed types stay only where they remove a class of
  bugs inside the domain.

### 4.7 Web changes implied

- `http.ts`: delete CSRF bootstrap/retry (~55 lines), keep build/request-id diagnostics; error class keyed on `problem.type`
  only (drop the status heuristics: 9 sites).
- `pollAuthorization.ts` (38) -> use the generated `usePollDeviceAuthorization`; poll cadence from `Retry-After`/`pollIntervalSeconds`.
- `useSyncState.ts` (197) + `syncCompletion.ts` (54) -> ~90 lines: one connections query with `refetchInterval` while running, one
  `libraryChanged` check; `mergeSyncs`, `recordSyncs`, observed-run state, per-run queries and `offersLibraryUpdate` go.
- `linkedAccounts.ts` (52) -> ~15 (capabilities on `Connection`); `ConnectedAccount` type disappears; rename `/accounts`
  route copy to "Connections" consistently.
- `watchlist.ts` (144): keep the infinite query (now `useListMovies({watchStatus:[PLAN_TO_WATCH]})` from the generated hook),
  delete `useWatchlistDetails`, `reconcileWatchlist`, `["watchlist-revision"]`, `watchlistRefreshMessage` shrinks to problem-type switch.
  `useWatchlistRefresh.ts` (66) -> ~30. Library and watchlist views share one hook (`orval` infinite for both).
- `effectiveWatchFilter`, `LIBRARY_SORT_VALUES`, `WATCHED_FILTER_VALUES`: use generated enums; drop the filter rule or let the
  server ignore `watchStatus` when no status provider is connected.
- Stop hard-coding `type: "movie"`; MediaExternalResolver sends `{source, externalId}`.
- Orval config: generate only what is used (the 4 dead operations disappear with the endpoints; named enums remove ~6 duplicated
  const blocks). Expect generated `vault.ts` to drop from 2,906 to roughly 1,900 lines (18 vs 26 ops, no union overloads) and
  `vault.schemas.ts` from 620 to ~420. That is generated output, not hand-maintained.
- Keep: the 3 s poll while running, `Retry-After` handling, the build-sha diagnostics, `X-Request-ID`.

## 5. Quantification

| Measure | Now | Proposed | Delta |
|---|---|---|---|
| Operations (incl. hidden stream) | 27 | 18 | -9 (-33%) |
| Operations unused by web | 4 (+2 raw-fetch) | 0 | |
| OpenAPI schemas | 36 | ~23 (Problem, User, Provider, Connection, Sync, SyncResult, DeviceAuthorization, CreateDeviceAuthorizationRequest, MovieSummary, MovieDetail, ExternalIds, Copy, Enrichment, CastMember, RecommendedMovie, UpdateWatchStatusRequest, ResolveRequest, ResolveResponse, CreatePlaybackRequest, Playback, PageMovieSummary, PageConnection, PageProvider) | -13 |
| Wire enums | 15 | 9 | -6 |
| Page/envelope shapes | 4 (`Items`, `CursorPage`, `WatchlistPage`, `SyncSubmission`) | 1 | -3 |
| Cursor codecs | 3 | 1 | -2 |
| Problem slugs / exception->status mappings | 22 / 21 classes | ~11 / 1 base class | -11 |
| Controllers | 10 (+2 advice) | 6 (+1 advice) | -4 |

Backend lines removable (HTTP layer + library/watchlist query code, estimate): see Candidate cuts, total about 600-700 lines
of ~1,300 in the slices I own (controllers 1,030 lines plus ~570 lines of query classes). Web hand-written lines removable:
about 400 (useSyncState+syncCompletion -160, watchlist/refresh hooks -90, linkedAccounts -35, http.ts CSRF -55, pollAuthorization -30,
misc -30). Plus ~1,100 generated lines.

## Candidate cuts

| Item | Est. lines removed | Risk |
|---|---|---|
| Delete 4 unused endpoints (`GET connection`, `GET authorization`, `GET library movie`, `GET /copies`) + `LibraryCursor.Copy` + `listCopies` + `CursorPageLibraryCopy` | ~90 backend | Low: 0 web callers; covered by `LibraryQueriesTests`/`ConnectionTests` to retarget |
| Merge `/library/movies` + `/watchlist` into `/movies` (controllers, `WatchlistReader`, `WatchlistPage`, `LibraryFilter`, `LibraryMovie`/`WatchlistMovie`, one query builder) | ~240 backend, ~90 web | Medium: keyset ordering for RELEASED/null-bucket (WatchlistCursor `bucket`, `asOf`) must be preserved; REPEATABLE_READ page consistency (comment at :4435) kept |
| Single `Page<T>` + single cursor codec + shared `PageQuery` | ~80 (incl. 9 controller constants) | Low |
| Sync as connection singleton; delete list, batch submission, `SyncStartFailure/Issue`, sync cursor | ~110 backend, ~150 web | Medium: Temporal describe on read path; verify runId-vs-workflowId semantics for "latest run" |
| Error model: `ApiException` base + 11 slugs; Security problem bodies; remove `SyncExceptionHandler` split | ~130 backend | Low-medium: update `ApiExceptionHandlerTests`, web checks 4 slugs |
| CSRF via `csrf { spa() }`; delete `/api/auth/csrf`, `CsrfHeaders`, access-denied header handler | ~25 backend, ~55 web | Medium: must verify token cookie refresh after OIDC login/logout; test in `SignInRoutingTests` |
| Flatten `ConnectionAuthorization` union; 200-only poll | ~45 backend, ~30 web, ~60 generated | Low |
| Delete `/watchlist/details` + client hydration; hydrate inside refresh | ~25 backend, ~45 web | Medium: refresh duration/latency; keep semaphore + cooldowns |
| Delete provider logo endpoint + `displayName`/`logoUrl`; ship SVG in web | ~25 backend | Low |
| `@CurrentUserId` meta-annotation, remove `principal.userId` boilerplate | ~35 | Low |
| Remove `MediaType`, `watched` getters, `type` request field, `type` param | ~20 backend, ~10 web | Low |
| `AppPrincipal` holding only userId (not the ID token) | ~0 lines, smaller sessions | Medium: Spring OIDC logout/refresh features that expect `OidcUser` |
| Drop `IdentityProperties` URI validation | ~15 | Low |
| Server-side quality badges instead of web regex | -30 web, +30 backend | Medium: needs identification change |
| Orval: restrict hook generation / fewer overloads | generated -1,100 | Low |

Totals: backend about -640 lines (HTTP layer + query merge), web about -400 hand-written, endpoints -9, DTO schemas -13.

## Invariants to preserve

1. Owner scoping: every read/write takes `userId` from the principal and filters by it (all repos, the `WATCH_STATUS` join through
   `LINKED_ACCOUNT.USER_ID`, playback `findOwnedCopy`). A `@CurrentUserId` rename must not weaken this.
2. Playback: re-validate ownership and credential generation (`AuthorizedAccount` equality) after provider I/O and again on redeem
   (:6218-6273); bearer ticket never in `toString`/logs, `no-store`, `Referrer-Policy: no-referrer`; `instance` URN override so
   Spring does not echo the bearer URL (:1016).
3. Page consistency: library list/copies/detail read under `REPEATABLE_READ` so account validation, title anchor and page see one
   publication (:4435, :4584, :4665). Keep for the merged query.
4. Keyset ties broken by `id`; title cursor stores only the id and re-derives the PostgreSQL ordering key (:4505-4519), keeping
   cursors small and collation-correct. The recent-sort optimisation "page before joining catalog" (:4472) only when search
   and watched filters are off.
5. Redaction: provider response bodies/URLs/headers are never forwarded in problems; only a parsed `Retry-After` (:1108).
6. Sync start: resolve ownership of the whole selection before side effects; an unconfirmed Temporal signal is reported as
   unconfirmed, never as failure (:9232); GET-after-POST reads must not claim "not found" when Temporal is unreachable.
7. Device authorization: provider poll under a lease, `ConnectionBusy` with `Retry-After`, reconnect target fenced by
   `authorizationGeneration`; web must keep retrying `busy`, 429 and 5xx during polling (`isTerminalPollError`).
8. Single-cardinality watch-status provider: library status subquery is a scalar subquery over the user's accounts
   (:4452-4460); introducing a second status provider breaks it. Keep `singleConnection` for Simkl or make the subquery explicit.
9. Watch writes are fenced and only NONE/PLAN_TO_WATCH/WATCHED are ever written (:10436).
10. Login must not fail because the background watchlist refresh could not be scheduled (:8481).
11. Same-origin deployment assumptions: SameSite=Lax cookies, loopback bind, host allow-list in `proxy.ts`.

## Open questions for the owner

1. May sync and watchlist refresh share `POST /api/connections/{id}/sync`, even though Simkl refresh is inline (CompletableFuture)
   and inventory sync is a Temporal workflow? Or must Simkl refresh also become a workflow (it would fit: one workflow per
   connection already exists)?
2. Is embedding `Connection.sync` (a Temporal describe per connection on every list read) acceptable, or do you prefer a separate
   `GET /connections/{id}/sync` that the web polls only while running?
3. Should the watchlist ever show non-owned movies together with owned ones in one list (the unified `/movies` allows it), and is
   "recent" for the watchlist the time added to Simkl or the newest copy time? Today they are different quantities under one
   sort name.
4. Do we want provider ids on the wire as `REAL_DEBRID`/`SIMKL` (consistent enum casing) rather than the DB literals
   (`real_debrid`, `simkl`)? This needs a one-time mapping at the jOOQ boundary.
5. Is it acceptable to move provider display names and logos entirely into the web (backend only advertises id + capabilities)?
6. Are release-quality badges (HDR/DV/Atmos/Remux) meant to be an identification output (LLM/parser) or UI-only decoration?
7. Should a deleted app user invalidate the session immediately (401 on next request) or is 7 d tolerance fine for a private app?
8. Do you want the OIDC token kept in the session at all (needed for RP-initiated logout or token refresh), or may `AppPrincipal`
   shrink to `userId`?
9. Is `GET /api/media/{id}` meant to expose any catalog movie (including ones the user never owned), as it does today (only
   owned copies are returned)? The proposal keeps that.
