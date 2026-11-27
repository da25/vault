---
repo_head: 03ffcfb
generated_utc: 2026-11-27T12:57:06Z
note: >-
  Multi-module build; from this doc a source path is `../../<module>/src/...`. All sources below
  are tracked and committed at 03ffcfb — each sha is a snapshot. Re-hash (`shasum -a 256 <f>`)
  and re-check `git ls-files --error-unmatch <f>` before trusting; a mismatch means the code moved
  and this doc may be stale. The route list and the advice scoping were read fresh at the sha below.
sources:
  - path: app/src/main/kotlin/vault/medialibrary/web/ApiExceptionHandler.kt
    status: tracked / committed at 03ffcfb
    source_sha256: b0ea04787c90ce8a74ce8ac2b642eb19b847d2f7638c50c44e436047abfb1549
    source_bytes: 2313
  - path: features/sync/src/main/kotlin/vault/medialibrary/web/SyncExceptionHandler.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 03745d15fd49961588ad15bc97762379f9eba931e2798ae1bd9605d9cd5584dd
    source_bytes: 3477
  - path: features/identity/src/main/kotlin/vault/medialibrary/web/AuthController.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 9cf7ba77837fafab83f88ee799dc51e9efdc3a192cd868f14ff6c10cde811f9a
    source_bytes: 333
  - path: features/identity/src/main/kotlin/vault/medialibrary/identity/IdentityController.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 8fc9b8f569c7a6df3d3e3138e3a84d840160c3a53cf1efd33c67f0493d4980dc
    source_bytes: 667
  - path: features/identity/src/main/kotlin/vault/medialibrary/security/SecurityConfiguration.kt
    status: tracked / committed at 03ffcfb
    source_sha256: b6071934b5e74755977adc6f969d33f2a4b9f74f118439817dfffcad556cfd6d
    source_bytes: 2433
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/ConnectionAuthorizationController.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 83dac0a3e1e777e96fe692da0335ac5f8997696af5116a9f86930c8b735a4e2e
    source_bytes: 3019
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionController.kt
    status: tracked / committed at 03ffcfb
    source_sha256: ba1e6ae65e253ba8b93fcef6fe44e74e9b54fcf1b3142c92c9b6ee6befe9570b
    source_bytes: 1100
  - path: features/media/src/main/kotlin/vault/medialibrary/media/MediaController.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 3b3856559737a6aadac52c2f3fcdcc0bcf0ad33748a1446bbe1b68a62f46bc91
    source_bytes: 2272
  - path: features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackController.kt
    status: tracked / committed at 03ffcfb
    source_sha256: fe71ba1f2aeb34871b60971742676756048f1c5e75b598002c0bbaf1defe5eb9
    source_bytes: 3367
  - path: features/sync/src/main/kotlin/vault/medialibrary/sync/SyncController.kt
    status: tracked / committed at 03ffcfb
    source_sha256: b148c83efc09b2e5193ac41291701d47310f5bdbfc6c74d51cb1c591d4427ef0
    source_bytes: 1858
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionFailure.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 39e1958403ab9d479c175ea114e065f439f71fcf0cd0a36c72406c3964080314
    source_bytes: 784
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationFailure.kt
    status: tracked / committed at 03ffcfb
    source_sha256: f24f45be31566f64c8aca738e6c2840b5326f4b9884301980fcc6e9611ecdf77
    source_bytes: 374
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridFailure.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 1fedb57dc24a5037a61628eeeb3825a204c25a77b1c24c51acd0b7f31b58fca7
    source_bytes: 282
  - path: platform/common/src/main/kotlin/vault/medialibrary/DomainException.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 715511d7812a223c114936fa11abdd9501b7fd17a74cfbd77955e5e8239b77bb
    source_bytes: 2256
  - path: platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 416df946716cfedcb0974778b4a63b0b05e53bb6659e075d0e5c8821fdab3448
    source_bytes: 963
---

# Thread 10 — HTTP API & Error Handling

`~9 min read.` The **outer edge**: every route the outside world can reach, and how any exception
thrown behind it becomes a clean, non-leaky `application/problem+json` response. Each *mechanism*
(sign-in, account-linking, connection reads, the scan, playback) lives in its home thread — this
thread owns only the HTTP skin, the route inventory, and the exception→status mapping. Cross-refs
point home.

**Related:** [A1 — Module Architecture](A1-module-architecture.md) · [T2 — Identity & Security](T2-identity-and-security.md) · [T3 — Connect an Account](T3-connect-an-account.md) · [T5 — Provider Adapters](T5-provider-adapters.md) · [T6 — Connections & Reads](T6-connections-and-reads.md) · [T8 — The Scan](T8-the-scan.md) · [T11 — Playback](T11-playback.md).

## Concepts first (the vocabulary this edge assumes)

**`ProblemDetail` / RFC 9457** — Spring's value type for a machine-readable error body (RFC 9457, the successor to 7807).
- Fields: `type` (a URI naming the error class), `title` (human label, defaulted from the status), `status`, `detail` (human sentence), `instance` (the offending URI).
- Rendered as `application/problem+json` so a client branches on `type`, not scraped prose.
- Enabled repo-wide by `spring.mvc.problemdetails.enabled: true` (in [`app/src/main/resources/application.yaml`](../../app/src/main/resources/application.yaml)) — this is what makes Spring's *own* built-in failures (bean-validation 400, no-handler 404, wrong-method 405, unreadable body, a thrown `ResponseStatusException`) emit a `ProblemDetail` with **zero** custom code.

**The error status lives on the exception, not in the advice** — the central design choice of this edge.
- Every domain error extends `DomainException(status, message, problemType?, retryAfterSeconds?)` — the HTTP semantics are authored *at the throw site*, in the feature that owns the rule.
- The global advice is then a **thin, generic mapper**: it reads those four fields off any `DomainException` and builds the response. There is no per-exception translation table to keep in sync.
- *Why:* a new domain failure in any feature gets its status/`type`/retry simply by setting constructor args — no edit to a central switch, no advice churn, no risk of two advices fighting over it.

**Two advices, deliberately different shapes** — one global-generic, one narrow-specific.
- `ApiExceptionHandler` (app module) is an **unscoped** `@RestControllerAdvice` at `@Order(HIGHEST_PRECEDENCE)` — it applies to *every* controller and handles the generic `DomainException`, `AccessDeniedException`, and the provider/transport pair.
- `SyncExceptionHandler` (sync feature) is `@RestControllerAdvice(assignableTypes = [SyncController])` — scoped to one controller because it translates **Temporal gRPC** exceptions that only the scan raises, and those carry no portable `DomainException` status.
- The two register **disjoint** exception types (domain/provider vs. Temporal gRPC), so highest-precedence on the global one only fixes search order — there is no real contest for the same throwable.

**Redaction discipline at the boundary** — provider errors must never leak URLs, response bodies, tokens or secrets.
- A raw transport failure (`RestClientException`) can carry the full request URL and upstream body — both credential-bearing. It is mapped to a single **fixed** sentence; its own message is discarded.
- A `DebridProviderFailure` (incl. its `RealDebridFailure` subtypes) carries a **curated constant** authored in code (`DebridContracts` states: "safe public messages only; never raw upstream bodies"), so *its* message is surfaced verbatim.
- *Trade-off:* the client loses upstream diagnostic detail — that detail lives in private, redacted logs (the shared log-redaction serializer), never in the HTTP body.

**`type` URN scheme** — stable identifiers for the errors a client handles programmatically.
- Shape `urn:media-library:<slug>` (e.g. `connection-busy`, `sync-active`). A client keys retry/UX logic off this, not off `detail`.
- Only errors a client *acts on* set a URN; the rest keep the `ProblemDetail` default `type` of `about:blank`.

**`Retry-After`, two distinct roles** — same header, opposite situations.
- *Success-path poll hint:* a `202 Accepted` from an account-link `complete` carries `Retry-After` = the provider's polling interval ("not done, ask again in N s") — not an error at all (→ [T3](T3-connect-an-account.md)).
- *Error-path backoff:* a `409 ConnectionBusy` carries `Retry-After: 1` — a credential-refresh / authorization-generation guard rejected a live read; try again in ~1 s (→ [T6](T6-connections-and-reads.md)).

## Request → response flow

```mermaid
sequenceDiagram
    actor C as Client
    participant F as SecurityFilterChain
    participant K as Controller
    participant A as ApiExceptionHandler (global)
    participant S as SyncExceptionHandler (sync-only)
    participant D as Spring defaults (ProblemDetail)

    C->>F: HTTP request + session cookie (or ticket on playback paths)
    alt unauthenticated / not allowlisted (→ T2)
        F-->>C: 401 / 403 — never reaches a controller
    else passes the filter chain
        F->>K: dispatch to handler
        alt handler throws DomainException / provider / AccessDenied
            K-->>A: exception bubbles
            A-->>C: ProblemDetail — status+type+Retry-After read off the exception
        else SyncController throws a Temporal gRPC exception
            K-->>S: exception bubbles
            S-->>C: ProblemDetail — urn:media-library:<slug>
        else bean-validation / unreadable body / no handler / ResponseStatusException
            K-->>D: MethodArgumentNotValidException, etc.
            D-->>C: 400 / 403 / 404 / 405 problem+json
        else success
            K-->>C: 2xx body (or 202 + Retry-After, or 307 redirect)
        end
    end
```

Authn/authz for the *request-URL* gate (`401` for no session, the allowlist's `403`) is resolved in
the `SecurityFilterChain` **before** any controller runs — not an `@ExceptionHandler` concern. The
`AccessDeniedException` row in the global advice below is the *other* 403: one raised *after* dispatch
(e.g. method-level security inside a handler), which does bubble to the advice. Both the filter and
the login it fronts are defined in [T2](T2-identity-and-security.md).

## Endpoint surface (the whole outside world)

Sign-in is **Google OIDC**, driven entirely by Spring Security (there is no login controller). The
only non-authenticated endpoints are the OIDC handshake, `/api/auth/csrf`, and the two playback
**ticket** paths — which carry their own encrypted bearer instead of a session (→ [T11](T11-playback.md)).
`{id}`/`{runId}` are `UUID`; query params and bodies are bean-validated (`@Min`/`@Max`/`@Size`/`@Pattern`/`@Valid`) → a violation is Spring's own `400`.

| Method · Route | Auth scope | Success | Usage / notes |
|---|---|---|---|
| `GET /oauth2/authorization/google` | pre-auth | `302` → Google | Spring-generated OIDC start; the SPA links here to sign in (→ [T2](T2-identity-and-security.md)) |
| `GET /login/oauth2/code/google` | pre-auth | `302` → `/` | Spring-generated callback; `AppOidcUserService` upserts the `AppUser`, then redirect to `/` (or `/?login=failed`) |
| `POST /logout` | session | `204` | Spring logout; `HttpStatusReturningLogoutSuccessHandler` returns no content |
| `GET /api/auth/csrf` | pre-auth | `200` | hand out the CSRF token; the SPA primes it before the first mutating call (→ [T2](T2-identity-and-security.md)) |
| `GET /api/me` | authenticated | `200` | current `AppUser`; a missing user throws `ResponseStatusException(403)` so a stale session can't probe (no `404` id oracle) |
| `GET /api/connections` | authenticated | `200` | list the user's connections, owner-scoped by `principal.userId` (→ [T6](T6-connections-and-reads.md)) |
| `DELETE /api/connections/{id}` | authenticated | `204` | disconnect; `deleteOwned` silently no-ops if not the owner (→ [T6](T6-connections-and-reads.md)) |
| `POST /api/connections/real-debrid/authorizations` | authenticated | `201` + `Location` | begin linking an RD account; returns `DeviceAuthorization` (user-code + verification URL) (→ [T3](T3-connect-an-account.md)) |
| `POST /api/connections/real-debrid/authorizations/{id}/complete` | authenticated | `200` or `202` | `200` + `ConnectionSummary` on success, else `202` + `Retry-After` while the user is still approving (→ [T3](T3-connect-an-account.md)) |
| `DELETE /api/connections/real-debrid/authorizations/{id}` | authenticated | `204` | abandon the link attempt |
| `GET /api/media?type&sort&search&cursor&limit` | authenticated | `200` | identified library; `type` is `@Pattern("movie")`, `search ≤ 150`, `cursor ≤ 512`, `limit 1..100`; cursor-paginated `CursorPage<MediaSummary>` |
| `GET /api/media/{id}/entries?cursor&limit` | authenticated | `200` | entries behind one media; `CursorPage<EntrySummary>` |
| `GET /api/entries/unlinked?cursor&limit` | authenticated | `200` | not-yet-identified entries; `CursorPage<EntrySummary>` |
| `GET /api/media/{id}/entry-sizes` | authenticated | `200` | per-entry video byte sizes (best-effort provider probe) (→ [T11](T11-playback.md)) |
| `POST /api/playback` | authenticated | `200` | resolve a playable stream; body `@Valid PlayRequest{entryId, fileId?}`; returns `PlayResult` (`Ready` or `ChooseFile`) (→ [T11](T11-playback.md)) |
| `GET /api/playback/playlists/{ticket}.m3u8` | ticket | `200` | M3U8 playlist; bearer is the encrypted ticket, not a session (→ [T11](T11-playback.md)) |
| `GET,HEAD /api/playback/streams/{ticket}` | ticket | `307` → provider | redirect to the provider's direct download URL; the URL never crosses the JSON surface (→ [T11](T11-playback.md)) |
| `POST /api/sync` | authenticated | `202` | start a scan; body `@Valid StartSyncRequest` (1..100 connection ids); returns `SyncStarted{runId}` (→ [T8](T8-the-scan.md)) |
| `POST /api/sync/{runId}/cancel` | authenticated | `202` | cancel a run (→ [T8](T8-the-scan.md)) |
| `GET /api/sync/current?runId?` | authenticated | `200` | poll run status; `SyncStatus{runId, status: SyncState, result?}` — `status` is the app's own lifecycle enum, translated from Temporal's wire state, not per-entry identification (→ [T8](T8-the-scan.md)) |

The `SecurityFilterChain` allowlist (`permitAll`) is exactly: `/error`, `/actuator/health`,
`/api/auth/csrf`, `/api/playback/playlists/*`, `/api/playback/streams/*`. Everything else is
`authenticated`.

**Takeaway: every mutating / provider-touching route is owner-scoped and bean-validated at the edge; the only unauthenticated routes are the OIDC handshake, the CSRF primer, and the two ticket-gated playback paths.**

## Exception → status mapping

### `ApiExceptionHandler` — global, `@Order(HIGHEST_PRECEDENCE)`

It handles three cases; the first is generic over *all* `DomainException` subclasses, which carry
their own status/`type`/`Retry-After`. The rows below enumerate the live subclasses (raised in their
home threads) so the resulting response is visible in one place.

| Thrown exception | Status | `type` · `Retry-After` | Home |
|---|---|---|---|
| `ConnectionNotFound` | `404` | `about:blank` | owner-scoped miss — same response for "absent" and "not yours" so the id space isn't an oracle (→ [T6](T6-connections-and-reads.md)) |
| `ConnectionBusy` | `409` | `urn:…:connection-busy` · **`Retry-After: 1`** | a refresh / generation guard rejected a live read (→ [T6](T6-connections-and-reads.md)) |
| `ConnectionReauthorizationRequired` | `409` | `urn:…:connection-reauthorization-required` | no retry helps — the user must re-link (→ [T3](T3-connect-an-account.md)) |
| `DeviceAuthorizationExpired` | `410` | `about:blank` | the link attempt's device code expired (→ [T3](T3-connect-an-account.md)) |
| `DeviceAuthorizationConflict` | `409` | `about:blank` | the link attempt changed under the user (→ [T3](T3-connect-an-account.md)) |
| `PlaybackEntryNotFound` | `404` | `about:blank` | the entry is gone / not owned (→ [T11](T11-playback.md)) |
| `PlaybackUnavailable` | `409` | `about:blank` | provider gave no usable video/link (→ [T11](T11-playback.md)) |
| `InvalidPlaybackTicket` | `410` | `about:blank` | ticket expired, forged, or its connection moved (→ [T11](T11-playback.md)) |
| `AccessDeniedException` | `403` | `about:blank` | Spring Security's *post-dispatch* denial (method security), distinct from the filter-chain `403` |
| `DebridProviderFailure` (incl. `RealDebridFailure`, `RealDebridAuthorizationRejected`) | `502` | `about:blank` | curated message surfaced verbatim — a code constant, carries no secret (→ [T5](T5-provider-adapters.md)) |
| `RestClientException` | `502` | `about:blank` | a **fixed** sentence (`"Debrid provider request failed; retry shortly"`) — the raw message/URL/body is discarded (redaction) |

A `DomainException` with no `problemType` keeps `about:blank`; its `detail` is the exception's message
(fallback `"Request could not be completed"`). `instance`/`title` are left to `ProblemDetail` defaults.

### `SyncExceptionHandler` — scope: `SyncController` only · unordered · every row sets `type urn:media-library:<slug>`

| Trigger | Status | `type` slug · detail |
|---|---|---|
| `WorkflowExecutionAlreadyStarted` | `409` | `sync-active` — "A sync is already running; inspect `/api/sync/current`" |
| `WorkflowNotFoundException` (plain) | `404` | `sync-not-found` — no retained execution |
| `WorkflowNotFoundException` whose gRPC cause is `NamespaceNotFoundFailure` | `503` | `temporal-unavailable` — the namespace itself is gone, not the run |
| `TimeoutException` | `503` | `temporal-unavailable` — result not ready in time |
| `WorkflowServiceException` / `StatusRuntimeException`, gRPC code ∉ {`UNAVAILABLE`,`DEADLINE_EXCEEDED`,`RESOURCE_EXHAUSTED`,`CANCELLED`,`UNKNOWN`,`NOT_FOUND`} | `500` | `sync-error` — a genuine fault, not transient |
| …same, transient code, **POST** | `503` | `sync-operation-unconfirmed` — "Temporal could not confirm the operation; inspect `/api/sync/current` before retrying" |
| …same, transient code, **GET** | `503` | `temporal-unavailable` — safe to just poll again |

**Takeaway: the POST-vs-GET split on a transient Temporal fault is the only method-aware branch — a
write whose outcome is unknown must *not* be blind-retried (it might have started), so the client is
told to re-read current state first. This is the HTTP face of the scan's at-least-once semantics (→ [T8](T8-the-scan.md)).**

## Example — a non-leaky response

A client calls `POST /api/playback` for an entry whose connection's credential refresh is in flight
(the generation guard rejects the live provider read → `ConnectionBusy`):

```http
POST /api/playback
Content-Type: application/json

{ "entryId": "7ad97569-1c69-4e68-bb21-6faa73bf1162" }
```

The generic advice reads `status=409`, `problemType=urn:…:connection-busy`, `retryAfterSeconds=1`
straight off the thrown `ConnectionBusy` and emits:

```http
HTTP/1.1 409 Conflict
Content-Type: application/problem+json
Retry-After: 1
```
```json
{
  "type": "urn:media-library:connection-busy",
  "title": "Conflict",
  "status": 409,
  "detail": "Connection credentials changed or are being refreshed; retry shortly"
}
```

Contrast the transport-failure case: the *same* call, but the upstream RD request throws
`RestClientException` (which internally holds `https://api.real-debrid.com/...` and the response
body). The client sees only `502` with `detail: "Debrid provider request failed; retry shortly"` —
the URL and body never cross the boundary.

## Design notes

1. **Why status-on-the-exception, not a translation table in the advice?** A central switch has to be edited in lockstep with every feature that adds a failure, and two advices can start fighting over who maps what. Carrying `status`/`problemType`/`retryAfterSeconds` on `DomainException` makes the feature that *owns the rule* also own its HTTP face; the global advice stays a tiny generic reader. New failures cost one constructor call.
2. **Why is the global advice safe to make unscoped?** It only handles `DomainException` (feature-authored, safe messages), `AccessDeniedException`, and the provider/transport pair — none of which a plain read like `/api/me` or `/api/media` raises accidentally. Those reads fall through to Spring's defaults (still `ProblemDetail`, because the flag is on). The one controller with its *own* exception family that needs bespoke status — `SyncController`'s Temporal gRPC errors — gets a narrowly scoped advice instead.
3. **Why `502` for provider faults, not `503`/`500`?** A `DebridProviderFailure`/`RestClientException` means *our upstream* (Real-Debrid) failed us — `502 Bad Gateway` is the honest semantic. `503` is reserved for *our own* unavailable dependency (Temporal); `500` only for a genuine, non-transient internal fault.
4. **Why surface domain messages but gag transport ones?** The `DomainException` / `DebridProviderFailure` messages are constants authored in code and reviewed for safety; echoing them helps the user. A `RestClientException` message is attacker-influenced upstream data — fixed string only. This asymmetry *is* the redaction policy at the HTTP layer; private, redacted logging keeps the full detail out of the client's hands.
5. **OpenAPI.** The `springdoc-openapi-starter-webmvc-ui` dependency (in `app/build.gradle.kts`) auto-generates the API docs + Swagger UI from the controllers and their validation annotations; there is no springdoc config block and no `OpenAPI` bean — it runs on defaults (`/v3/api-docs`, `/swagger-ui.html`). The two playback ticket routes are `@Hidden` (internal redirectors, not part of the documented contract). The security allowlist (→ [T2](T2-identity-and-security.md)) governs whether the doc paths are reachable.

## Source files (by role)

- **Exception advices (this thread's core):** [`app/src/main/kotlin/vault/medialibrary/web/ApiExceptionHandler.kt`](../../app/src/main/kotlin/vault/medialibrary/web/ApiExceptionHandler.kt) (global, generic, highest precedence), [`features/sync/src/main/kotlin/vault/medialibrary/web/SyncExceptionHandler.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/web/SyncExceptionHandler.kt) (sync-only Temporal gRPC translation).
- **Controllers (the surface):** [`features/identity/src/main/kotlin/vault/medialibrary/web/AuthController.kt`](../../features/identity/src/main/kotlin/vault/medialibrary/web/AuthController.kt), [`features/identity/src/main/kotlin/vault/medialibrary/identity/IdentityController.kt`](../../features/identity/src/main/kotlin/vault/medialibrary/identity/IdentityController.kt), [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/ConnectionAuthorizationController.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/ConnectionAuthorizationController.kt), [`features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionController.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionController.kt), [`features/media/src/main/kotlin/vault/medialibrary/media/MediaController.kt`](../../features/media/src/main/kotlin/vault/medialibrary/media/MediaController.kt), [`features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackController.kt`](../../features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackController.kt), [`features/sync/src/main/kotlin/vault/medialibrary/sync/SyncController.kt`](../../features/sync/src/main/kotlin/vault/medialibrary/sync/SyncController.kt).
- **Login / allowlist (not an `@ExceptionHandler` concern):** [`features/identity/src/main/kotlin/vault/medialibrary/security/SecurityConfiguration.kt`](../../features/identity/src/main/kotlin/vault/medialibrary/security/SecurityConfiguration.kt) — the OIDC `oauth2Login`, the `permitAll` set, and the `401` entry point → [T2](T2-identity-and-security.md).
- **Mapped exceptions (raised in their home threads):** [`features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionFailure.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/ConnectionFailure.kt) (`ConnectionNotFound`/`Busy`/`ReauthorizationRequired`), [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationFailure.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/authorization/DeviceAuthorizationFailure.kt) (`Expired`/`Conflict`), [`connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridFailure.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/provider/realdebrid/RealDebridFailure.kt) (extends `DebridProviderFailure`), and the playback failures in [T11](T11-playback.md).
- **Base types:** [`platform/common/src/main/kotlin/vault/medialibrary/DomainException.kt`](../../platform/common/src/main/kotlin/vault/medialibrary/DomainException.kt) (the `status`/`problemType`/`retryAfterSeconds` carrier) and [`platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt`](../../platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt) (`DebridProviderFailure`, "safe public messages only").
- **Config:** [`app/src/main/resources/application.yaml`](../../app/src/main/resources/application.yaml) (`spring.mvc.problemdetails.enabled`); OpenAPI via the `springdoc` dependency in `app/build.gradle.kts` (no config block).

*(Provenance — per-file sha + tracked status — is in the frontmatter; all sources are committed at 03ffcfb.)*
