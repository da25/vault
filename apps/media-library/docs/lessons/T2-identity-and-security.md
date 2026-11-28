---
repo_head: 03ffcfb
generated_utc: 2026-11-27T12:57:06Z
note: >-
  Every source below is tracked and committed at 03ffcfb. Each sha is a snapshot — re-hash
  (`shasum -a 256`) and re-check `git ls-files --error-unmatch` before trusting.
sources:
  - path: features/identity/src/main/kotlin/vault/medialibrary/security/SecurityConfiguration.kt
    status: tracked / committed at 03ffcfb
    source_sha256: b6071934b5e74755977adc6f969d33f2a4b9f74f118439817dfffcad556cfd6d
    source_bytes: 2433
  - path: features/identity/src/main/kotlin/vault/medialibrary/security/AppOidcUserService.kt
    status: tracked / committed at 03ffcfb
    source_sha256: b08bf5c7540294ba42702037363c27ed364562ed2552422a94ba0676b768c330
    source_bytes: 1829
  - path: features/identity/src/main/kotlin/vault/medialibrary/security/IdentitySettings.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 5e04db57a2aa5d0bb428bdb51b8affe97b0f8a4894706bad2b10f2a1056eb130
    source_bytes: 607
  - path: features/identity/src/main/kotlin/vault/medialibrary/identity/AppPrincipal.kt
    status: tracked / committed at 03ffcfb
    source_sha256: ec7c780c785338994ee090f20d5fbeaf61534713f02cadbeb41d042798b61bac
    source_bytes: 588
  - path: features/identity/src/main/kotlin/vault/medialibrary/identity/AppUser.kt
    status: tracked / committed at 03ffcfb
    source_sha256: bcb97f6d8fef4b2e54ebcebeac329170be82fa2a7bfb2fedda8ad00e8f2eaead
    source_bytes: 153
  - path: features/identity/src/main/kotlin/vault/medialibrary/identity/IdentityController.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 8fc9b8f569c7a6df3d3e3138e3a84d840160c3a53cf1efd33c67f0493d4980dc
    source_bytes: 667
  - path: features/identity/src/main/kotlin/vault/medialibrary/identity/UserRepository.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 83a749e08568758830bed9bcc7252dd065325180aaba965731c730a6df2b9cb6
    source_bytes: 3039
  - path: features/identity/src/main/kotlin/vault/medialibrary/web/AuthController.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 9cf7ba77837fafab83f88ee799dc51e9efdc3a192cd868f14ff6c10cde811f9a
    source_bytes: 333
  - path: app/src/main/resources/application.yaml
    status: tracked / committed at 03ffcfb
    source_sha256: f1e0eab0b46278405f80d76c2f5fdab1df49fbc80099320acdff63432e761358
    source_bytes: 6866
  - path: app/src/main/resources/application-local.yaml
    status: tracked / committed at 03ffcfb
    source_sha256: 5fedabdbcde45d4397eb8409e1119d2e0962bffb9e0c3266b7f18985fee3cd18
    source_bytes: 454
  - path: platform/persistence/src/main/resources/db/migration/V1__create_application.sql
    status: tracked / committed at 03ffcfb
    source_sha256: 68ef7a398013ea2bd01b1056d0e50fdde43525ffa0f759ff9a123f12e7f94edb
    source_bytes: 6866
---

# Thread 2 — Identity & Security

`~6 min read.` Axiom: **"Who is making this request, and are they allowed?"** Covers how a browser
becomes an authenticated `AppPrincipal` through **Google OIDC** (`oauth2Login`), how a verified
identity maps to a local `app_user`, how Spring Session JDBC keeps the browser signed in, CSRF, and
exactly what the authorization rules let through. **Deferred:** `app_user` / `login_identity` column
mechanics — UUIDv7, checks, cascades (→ [T1](T1-data-model.md)); the Real-Debrid *resource* a user
links **after** sign-in (→ [T3](T3-connect-an-account.md)); the full HTTP/error surface
(→ [T10](T10-api-and-errors.md)). `SPRING_SESSION*` are framework tables, documented here only for
the fields security touches.

**Related:** [A1 — Module Architecture](A1-module-architecture.md) · [T1 — Data Model](T1-data-model.md) · [T3 — Connect an Account](T3-connect-an-account.md) · [T10 — API & Errors](T10-api-and-errors.md).

## Concepts first

**Google OIDC is the app login — nothing else.** Signing in means proving a Google identity.
- The only client registration is `google` (`spring.security.oauth2.client.registration.google`),
  requesting scopes `openid, email, profile`.
- There is no username/password, no app-local credential, no provider device-login as identity.
  Real-Debrid is a *resource you connect after you are signed in* (→ [T3](T3-connect-an-account.md)),
  never the thing that authenticates you.

**`oauth2Login` — the canonical Spring Security login filter does the whole dance.** No custom
sign-in code exists; the framework owns the redirect, the code exchange, and session creation.
- Sign-in starts at `/oauth2/authorization/google` (Spring's default authorization-request URL); the
  provider redirects back to `/login/oauth2/code/google` (the default callback). Both are framework
  defaults, not routes the app declares.
- On a successful callback the filter exchanges the code for tokens, invokes the configured
  `oidcUserService` (below) to resolve the principal, then **establishes the authenticated session
  itself** — applying Spring Security's default session-fixation protection (new session id) and CSRF
  rotation. We rely on those defaults rather than hand-rolling session setup.
- Three URLs steer the browser: `loginPage` (`/`), `defaultSuccessUrl("/", true)` (every completed
  login lands on `/`), and `failureUrl` (`/?login=failed`). All three are validated by `IdentitySettings`
  as **relative app paths** (`requireRelativeAppPath`) so a misconfigured value can't become an open
  redirect off-site.

**`AppOidcUserService` — maps a *verified* OIDC identity to a local user.** This is the one hook where
a Google token becomes an `app_user`.
- It implements `OAuth2UserService<OidcUserRequest, OidcUser>` and **delegates to Spring's stock
  `OidcUserService`** to do the userinfo call and claim parsing — we only add the local-mapping step
  on top, never reimplement OIDC.
- It enforces **verified email**: `issuer`, `subject`, `email` must all be non-blank **and**
  `email_verified == true`, else it throws `OAuth2AuthenticationException("unverified_email", …)` and
  login fails. An unverified or email-less Google account is rejected. (The `email` columns are
  schema-nullable for a later manually-linked identity; the OIDC sign-in path always supplies one.)
- On success it calls `UserRepository.upsert(issuer, subject, email, fullName)` and returns
  `AppPrincipal(user.id, oidc)`. The provider userinfo call completes **before** the local write
  transaction, keeping the network I/O outside the DB transaction.

**`AppPrincipal` — the identity carried on every authenticated request.** It is both the OIDC user
and the local-user pointer in one object.
- `class AppPrincipal(val userId: UUID, oidcUser) : DefaultOidcUser(…)` — it **extends**
  `DefaultOidcUser`, so it keeps the full OIDC claims/authorities, and adds `userId` = `app_user.id`.
- `getName()` returns `userId.toString()`, **not** the Google subject. Spring Session's default
  principal-name resolver records this as `PRINCIPAL_NAME`, keyed to the local user (see the
  `SPRING_SESSION` grid for what that buys).
- It is serialized into the session store, so it declares a fixed `serialVersionUID = 1L` to keep
  stored `SecurityContext` bytes deserializable across restarts/redeploys.

**`UserRepository.upsert` — first sign-in provisions; repeat sign-in refreshes.** Identity is keyed on
the OIDC pair, and the profile is kept current without ever merging accounts.
- The natural key is `login_identity (issuer, subject)` — a unique constraint. `upsert` looks it up;
  if absent it inserts a new `app_user` (the *candidate*) and the identity row, then refreshes the
  profile (`email`, `display_name`) from the provider claims.
- **First-sign-in race:** two concurrent first logins both insert a candidate `app_user`, but the
  `ON CONFLICT (issuer, subject)` on `login_identity` lets exactly one win. The loser detects
  `id != candidate` and deletes **only its own** unused candidate `app_user`, so there are no orphans.
- Matching emails **never** merge distinct `(issuer, subject)` pairs — email is a refreshed attribute,
  not an identity key. The whole method is `@Transactional`, so its inserts commit or roll back as one
  unit: a failure inside `upsert` leaves no `app_user` / `login_identity` rows, and it joins an outer
  transaction if one is already open.

**Server-side session + the `SESSION` cookie — how the browser stays signed in.** The authenticated
`SecurityContext` lives server-side; the browser holds only an opaque handle.
- The `SecurityContext` (holding an `OAuth2AuthenticationToken` whose principal is the `AppPrincipal`)
  is serialized into the session store. The browser's `SESSION` cookie is just an opaque id — no token
  or identity sits in the cookie.
- **Spring Session JDBC** backs the HTTP session with two Postgres tables, so a restart or a second
  instance doesn't sign everyone out. `spring.session.jdbc.initialize-schema: never` because **Flyway
  `V1` owns those tables**; `spring.session.timeout: 7d` sets `MAX_INACTIVE_INTERVAL`.

**CSRF, stored in the session.** Stops a third-party page from acting as the signed-in browser.
- `HttpSessionCsrfTokenRepository` keeps the expected token as a session attribute; a mutating request
  must echo it in the `X-CSRF-TOKEN` header, which a cross-site page cannot read.
- `GET /api/auth/csrf` (`AuthController`) returns the current `CsrfToken`; it is `permitAll` because a
  fresh browser needs the token *before* it can make any mutating or authenticated call.

**The authorization rule — authenticated, and nothing more.**
- Public (`permitAll`): `/error`, `/actuator/health`, `/api/auth/csrf`, and the playback
  `/api/playback/playlists/*` + `/api/playback/streams/*` endpoints (those carry their own short-lived
  signed ticket in the URL path, authorized outside the session — see [T10](T10-api-and-errors.md)).
- Everything else: `authenticated`. There are **no roles and no allowlist** — the OIDC authorities on
  the principal exist but are not consulted. Authentication *is* the authorization.

**API-first error surface — no server-rendered login page.** The SPA, not Spring, decides what a
signed-out user sees.
- `HttpStatusEntryPoint(401)` returns a bare `401` for an unauthenticated API call instead of
  redirecting to a login page; the SPA then sends the user to `/oauth2/authorization/google`.
- `NullRequestCache` disables "save the request and replay after login" (pointless for an SPA that
  re-issues its own calls). Logout returns `204` (`HttpStatusReturningLogoutSuccessHandler`).
- `server.request.header.forwarded.strategy: framework` makes Spring honor `X-Forwarded-*` from the same-origin
  reverse proxy, so the OAuth2 `redirect_uri` Google sees matches the public URL, not the loopback one.

## Diagrams

### OIDC sign-in — browser to authenticated session

```mermaid
sequenceDiagram
    actor B as Browser
    participant FC as SecurityFilterChain (oauth2Login)
    participant G as Google (OIDC provider)
    participant OUS as AppOidcUserService
    participant DB as UserRepository / Postgres
    participant SS as Spring Session (JDBC)

    Note over B,SS: Unauthenticated — the SPA kicks off sign-in
    B->>FC: GET /api/me (no session)
    FC-->>B: 401 (HttpStatusEntryPoint)
    B->>FC: GET /oauth2/authorization/google
    FC-->>B: 302 → Google authorize (scope openid email profile)

    Note over B,SS: Google authenticates the human, redirects back
    B->>G: sign in + consent
    G-->>B: 302 → /login/oauth2/code/google?code=…
    B->>FC: GET /login/oauth2/code/google?code=…
    FC->>G: exchange code → id_token + access_token
    FC->>OUS: loadUser(request)
    OUS->>G: delegate OidcUserService → userinfo claims
    OUS->>OUS: require issuer + subject + email & email_verified == true
    OUS->>DB: upsert(issuer, subject, email, name) → AppUser
    OUS-->>FC: AppPrincipal(userId, oidc)

    Note over B,SS: Spring establishes the session (framework defaults)
    FC->>FC: new session id (anti-fixation) + rotate CSRF token
    FC->>SS: save SecurityContext( OAuth2AuthenticationToken(AppPrincipal) )
    FC-->>B: 302 → / (Set-Cookie: SESSION)

    Note over B,SS: Now authenticated
    B->>FC: GET /api/me (SESSION cookie)
    FC->>SS: load SecurityContext → AppPrincipal
    FC-->>B: 200 AppUser (anyRequest = authenticated)
```

### Identity & session tables (what security reads/writes)

```mermaid
erDiagram
    app_user ||--o{ login_identity : "1 : N — a user may hold many verified identities"
    SPRING_SESSION ||--o{ SPRING_SESSION_ATTRIBUTES : "1 : N — stores attribute rows"

    app_user {
        uuid id PK "uuidv7; = AppPrincipal.userId"
        text email "refreshed from claims"
        text display_name "nullable"
    }
    login_identity {
        uuid id PK "uuidv7"
        uuid user_id FK "→ app_user.id; ON DELETE CASCADE"
        text issuer "OIDC iss, e.g. https://accounts.google.com"
        text subject "OIDC sub (natural key with issuer)"
        text email "nullable; refreshed"
    }
    SPRING_SESSION {
        char PRIMARY_ID PK "internal row id"
        char SESSION_ID UK "opaque value behind the SESSION cookie"
        int MAX_INACTIVE_INTERVAL "seconds; = 7d"
        bigint EXPIRY_TIME "absolute expiry"
        varchar PRINCIPAL_NAME "= app_user.id as string"
    }
    SPRING_SESSION_ATTRIBUTES {
        char SESSION_PRIMARY_ID PK "FK → SPRING_SESSION.PRIMARY_ID"
        varchar ATTRIBUTE_NAME PK
        bytea ATTRIBUTE_BYTES "serialized SecurityContext / CSRF token"
    }
```
`||--o{` = 1:many. `login_identity` has `UNIQUE (issuer, subject)` — the natural identity key.
`SPRING_SESSION_ATTRIBUTES` FK is `ON DELETE CASCADE`. `PRINCIPAL_NAME` *mirrors* `app_user.id` as a
string for session-by-principal lookups but is **not** a foreign key — the session store and the
domain schema stay decoupled. Column mechanics (UUIDv7 defaults, checks) live in [T1](T1-data-model.md).

## Route rules — who may reach what

Declared in `securityFilterChain`; first match wins, `anyRequest` last.

| Path | Rule | Why |
|---|---|---|
| `/error`, `/actuator/health` | `permitAll` | framework error dispatch and the health probe must never need a session |
| `/api/auth/csrf` | `permitAll` | a fresh browser needs the CSRF token *before* any authenticated or mutating call |
| `/api/playback/playlists/*`, `/api/playback/streams/*` | `permitAll` | authorized by a signed playback ticket in the path, not by the session (→ [T10](T10-api-and-errors.md)) |
| `anyRequest` | `authenticated` | a valid Spring Session is required — no roles, no allowlist (see Design note 2) |

## `SPRING_SESSION` — fields security depends on

Framework-owned table; only the security-relevant columns carry a "why".

| Column | Usage | Why |
|---|---|---|
| `PRIMARY_ID` | PK, internal row id | stable key for attribute rows even when `SESSION_ID` rotates on sign-in |
| `SESSION_ID` | the value behind the `SESSION` cookie | replaced with a new id by Spring's default session-fixation protection at login |
| `MAX_INACTIVE_INTERVAL` | idle lifetime, seconds | fed by `spring.session.timeout: 7d` |
| `EXPIRY_TIME` | absolute expiry | lets the store reap dead sessions without loading them |
| `PRINCIPAL_NAME` | `AppPrincipal.getName()` = `app_user.id` | lets the store find/evict all of a user's sessions at once |

**One `app_user` can own many sessions; `PRINCIPAL_NAME` is the index that ties them together.**

## Cookie flags (`server.servlet.session.cookie`)

| Flag | Value | Why |
|---|---|---|
| `http-only` | `true` | JS can't read the session cookie → XSS can't exfiltrate it |
| `secure` | `true` (set `false` in `application-local.yaml`) | HTTPS-only in real deployments; plain `http://localhost` dev needs it off |
| `same-site` | `lax` | the browser won't attach the cookie to cross-site POSTs — a second layer under CSRF tokens |
| `max-age` | `${spring.session.timeout}` = `7d` | cookie lifetime tracks the session timeout |

## Example flow (concrete values)

UUIDs are real; `PRIMARY_ID` / `SESSION_ID` are `CHAR(36)` UUIDs. Inline `//` notes mark
**generated / PK / FK**. A first-time verified Google user signs in, then reads `/api/me`.

**Step 1 — a brand-new browser fetches the CSRF token.** `GET /api/auth/csrf` (`permitAll`). An
anonymous session row is created and the `SESSION` cookie is set.

`SPRING_SESSION`
```json
{
  "PRIMARY_ID": "1a9a10e6-7e56-4dd3-b904-37bd409d1d12", // PK · generated by the store
  "SESSION_ID": "6d4934c4-23de-4a2a-ac7f-39f4fd22d787", // value behind the SESSION cookie
  "MAX_INACTIVE_INTERVAL": 604800,                      // 7d
  "PRINCIPAL_NAME": null                                // still anonymous
}
```

**Step 2 — Google sign-in completes and `AppOidcUserService` runs.** The callback hits
`/login/oauth2/code/google`; claims arrive as `iss = https://accounts.google.com`, `sub = 11822…`,
`email = alice@gmail.com`, `email_verified = true`. Verification passes, so `upsert` provisions a new
local user and identity (first sign-in).

`app_user`
```json
{
  "id": "06c77cf0-ec99-4fa6-bd7c-f39334ea46b2", // PK · generated (uuidv7)
  "email": "alice@gmail.com",
  "display_name": "Alice"
}
```
`login_identity`
```json
{
  "id": "8df3c927-49c3-4f70-87dd-ec5e2da3d865",   // PK · generated (uuidv7)
  "user_id": "06c77cf0-ec99-4fa6-bd7c-f39334ea46b2", // FK → app_user.id
  "issuer": "https://accounts.google.com",
  "subject": "11822034456719034587",              // OIDC sub — the natural key with issuer
  "email": "alice@gmail.com"
}
```

**Step 3 — Spring establishes the session.** Still under `PRIMARY_ID` `1a9a10e6-…`, the session id
rotates (anti-fixation), the CSRF token is replaced, and the authenticated `SecurityContext` is
serialized in.

`SPRING_SESSION` (rotated)
```json
{
  "PRIMARY_ID": "1a9a10e6-7e56-4dd3-b904-37bd409d1d12",     // PK · unchanged from step 1 (stable)
  "SESSION_ID": "a68d3d23-d054-4ec5-b3d3-751e899077a0",     // new SESSION cookie value (rotated)
  "MAX_INACTIVE_INTERVAL": 604800,
  "PRINCIPAL_NAME": "06c77cf0-ec99-4fa6-bd7c-f39334ea46b2"  // = AppPrincipal.getName() = app_user.id
}
```
`SPRING_SESSION_ATTRIBUTES` (the stored security context)
```json
{
  "SESSION_PRIMARY_ID": "1a9a10e6-7e56-4dd3-b904-37bd409d1d12", // PK · FK → SPRING_SESSION.PRIMARY_ID
  "ATTRIBUTE_NAME": "SPRING_SECURITY_CONTEXT",
  "ATTRIBUTE_BYTES": "<serialized SecurityContext → OAuth2AuthenticationToken → AppPrincipal(06c77cf0-…)>"
}
```

**Step 4 — an authenticated request.** `GET /api/me` with the `SESSION` cookie. The session loads an
`AppPrincipal(userId = 06c77cf0-…)`; `anyRequest = authenticated` permits; `IdentityController` calls
`users.find(06c77cf0-…)`:
```json
{
  "id": "06c77cf0-ec99-4fa6-bd7c-f39334ea46b2",
  "email": "alice@gmail.com",
  "displayName": "Alice"
}
```
Any **other** verified Google account signing in would be auto-provisioned the same way and admitted —
there is no further gate (see Design note 2).

## Design notes

1. **Why server-side sessions, not a stateless JWT?** The browser holds an opaque cookie, never a
   token; revocation is deleting a `SPRING_SESSION` row, and no credential leaves the server.
   Persisting to Postgres (not memory) survives restarts and lets a second instance serve the cookie.
2. **No admission control — intentional interim, not a bug.** `anyRequest = authenticated` means *any*
   verified Google account can sign in and auto-provision an `app_user` on first login. This is a
   single-operator deployment behind a **private GCP OAuth consent app** whose test-user list is the
   real gate (at Google, not in this service). When the app goes multi-user, admission belongs in an
   `AuthorizationManager` on `anyRequest` (an allowlist or membership check) — the one place this
   design reserves for it. Documenting it here so the absence is deliberate and visible.
3. **Why key identity on `(issuer, subject)` and refresh email, never merge on it?** The OIDC pair is
   the only stable identity; email and display name are mutable claims. Keying on the pair means a user
   who changes their Google display name keeps the same `app_user`, and two different Google accounts
   that happen to share an email stay distinct. `login_identity` is 1:N under `app_user` precisely so a
   future "link another identity to my account" flow can add a row without a new user.
4. **Why `AppPrincipal extends DefaultOidcUser` instead of a bare id holder?** Keeping the OIDC claims
   on the principal lets downstream code read verified profile data, while `getName()` overriding to
   the local `userId` keeps the session keyed to `app_user.id` (stable) rather than the provider
   subject. The fixed `serialVersionUID` keeps already-stored sessions loadable after a redeploy.
5. **CSRF *and* `SameSite=lax`?** Overlapping defenses: the token blocks forged mutations even on the
   same-site top-level navigations `lax` would allow, and `lax` blocks most cross-site sends before the
   token is even checked.

## Source files (where this lives in the code)

**Security & OIDC login**
- [`features/identity/src/main/kotlin/vault/medialibrary/security/SecurityConfiguration.kt`](../../features/identity/src/main/kotlin/vault/medialibrary/security/SecurityConfiguration.kt) — filter chain, `oauth2Login`, CSRF, route authorization, error surface
- [`features/identity/src/main/kotlin/vault/medialibrary/security/AppOidcUserService.kt`](../../features/identity/src/main/kotlin/vault/medialibrary/security/AppOidcUserService.kt) — verified-email enforcement + OIDC-to-local-user mapping
- [`features/identity/src/main/kotlin/vault/medialibrary/security/IdentitySettings.kt`](../../features/identity/src/main/kotlin/vault/medialibrary/security/IdentitySettings.kt) — login/success/failure URLs, validated as relative app paths

**Principal & identity**
- [`features/identity/src/main/kotlin/vault/medialibrary/identity/AppPrincipal.kt`](../../features/identity/src/main/kotlin/vault/medialibrary/identity/AppPrincipal.kt) — the authenticated OIDC principal bound to a local `userId`
- [`features/identity/src/main/kotlin/vault/medialibrary/identity/UserRepository.kt`](../../features/identity/src/main/kotlin/vault/medialibrary/identity/UserRepository.kt) — `upsert` (provision/refresh + first-sign-in race) and `find`
- [`features/identity/src/main/kotlin/vault/medialibrary/identity/IdentityController.kt`](../../features/identity/src/main/kotlin/vault/medialibrary/identity/IdentityController.kt) + [`AppUser.kt`](../../features/identity/src/main/kotlin/vault/medialibrary/identity/AppUser.kt) — `GET /api/me`
- [`features/identity/src/main/kotlin/vault/medialibrary/web/AuthController.kt`](../../features/identity/src/main/kotlin/vault/medialibrary/web/AuthController.kt) — `GET /api/auth/csrf`

**Config & schema**
- [`app/src/main/resources/application.yaml`](../../app/src/main/resources/application.yaml) — Google client registration, session, cookie, forward-headers (+ [`application-local.yaml`](../../app/src/main/resources/application-local.yaml) cookie override)
- [`platform/persistence/src/main/resources/db/migration/V1__create_application.sql`](../../platform/persistence/src/main/resources/db/migration/V1__create_application.sql) — `app_user`, `login_identity`, `SPRING_SESSION*`

*(Per-file sha + status is in the frontmatter; every source is currently committed at 03ffcfb.)*
</content>
</invoke>
