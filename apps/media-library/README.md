# Media Library backend

Independent Kotlin/Spring Boot backend. Requires Java 25 and Docker for local
PostgreSQL 18. It does not start the Python backend or the shared frontend.

## Local configuration

Real-Debrid is the initial application identity. No Google, Supabase, new OAuth
application registration, or personal API token is required. We use the
[open-source device flow documented by Real-Debrid](https://api.real-debrid.com/#section/Authentication).
Its published public client ID is a configurable default, not a private credential.

The local profile also reads `.local/application-secrets.yaml` from this
project's working directory through Spring Boot's configuration import. This file
is ignored by Git and should be readable only by its owner. Keep it across restarts.
Environment variables can still override its values.

Create that private file with the following structure, replacing the placeholder
with a key generated once using `openssl rand -base64 32`:

```yaml
app:
  real-debrid:
    encryption-key: "<base64-encoded 32-byte key>"
    allowed-account-ids: []
```

Keep the same key across restarts. Losing or replacing it makes saved connections
and pending logins unreadable. All replicas using one database need the same key.
Key rotation is not implemented. Keep this file owner-readable only (`chmod 600`).

The allowlist contains numeric Real-Debrid account IDs. Empty denies everyone.
After approval, an unlisted account receives a 403 naming its own account ID; the
operator can add that ID and restart, then retry completion.

Spring's standard environment overrides also work, including
`APP_REALDEBRID_ENCRYPTIONKEY`, `APP_REALDEBRID_ALLOWEDACCOUNTIDS` (comma-separated),
and `APP_REALDEBRID_CLIENTID`. These names follow Spring's relaxed-binding rule:
replace dots with underscores, remove hyphens, and uppercase. The earlier aliases
`CONNECTION_ENCRYPTION_KEY` and `REAL_DEBRID_ALLOWED_ACCOUNT_IDS` are no longer used.

The allowlist uses provider account IDs, not email addresses or usernames. Existing
sessions are checked against the current allowlist on each protected request.
Never put real credentials in Git, shell history, HTTP request files, or logs.
There is no automatic `.env` loading.

Shared runtime defaults live in `src/main/resources/application.yaml`; local
datasource, Compose, and cookie overrides live in `application-local.yaml`.
`spring.http.clients` controls outbound connect/read timeouts and redirects through
Boot's configured `RestClient.Builder`. `app.real-debrid.login-lease` controls the
database polling lease as a duration, for example `60s`. The OAuth URL and public
client ID are configured in YAML and bound through validated configuration properties.
Ordinary REST calls use Spring's declarative `RealDebridApi`, registered through
`@ImportHttpServices`. Its base URL is `spring.http.serviceclient.realdebrid.base-url`
(environment override: `SPRING_HTTP_SERVICECLIENT_REALDEBRID_BASEURL`), replacing
`app.real-debrid.rest-url`. The client group inherits the global timeouts and redirect
policy. OAuth's special pending-approval response remains explicit in `RealDebridClient`.

## Build and database setup

From this directory, start the local development database before building:

```sh
docker compose up -d --wait postgres
./gradlew build
./gradlew bootRun
```

We use the **official jOOQ and Flyway Gradle plugins**. Compilation depends on
`jooqCodegen`, which depends on `flywayMigrate`:

```text
Running development/build PostgreSQL → Flyway migrations → jOOQ generation → compilation
```

`./gradlew jooqCodegen` applies pending migrations to the configured build database,
then generates Kotlin sources under `build/generated-sources/jooq`. A running PostgreSQL
18 database is a developer prerequisite; it does not need to be manually migrated first.
Gradle does not start or stop Docker. Spring Boot's Compose support starts local services
when the application starts, but cannot start the database before the initial compilation.
Generated sources remain uncommitted. Do not hand-edit them or edit applied migrations.

By default, build tools use the same local database as `application-local.yaml`:
`127.0.0.1:${POSTGRES_PORT:-64345}/mydatabase`, with public local development credentials
`myuser` / `secret`. For a separate build database, set:

| Environment variable | Purpose |
|---|---|
| `CODEGEN_JDBC_URL` | JDBC URL of the development/build database |
| `CODEGEN_JDBC_USER` | Database username |
| `CODEGEN_JDBC_PASSWORD` | Database password |

These are build-tool settings, not Spring application properties. Gradle does not load
Spring's YAML or private authentication configuration. `SPRING_DATASOURCE_*` selects the
application's runtime database and deliberately does not redirect build migrations.
Never point `CODEGEN_JDBC_*` at a production database. The PostgreSQL driver is managed
by Spring Boot's BOM for both generation and runtime; there is no separate driver pin.
The Flyway Gradle plugin version currently matches Boot's managed Flyway engine version;
keep these aligned when upgrading. The jOOQ plugin and runtime versions should likewise
remain aligned, including Flyway's PostgreSQL module on the Gradle plugin classpath.
Flyway clean is disabled.

This intentionally favors the official plugins and a documented database prerequisite
over a custom Java generator or automatic disposable code-generation database. Testcontainers
remains in integration tests. Migration files are generation inputs; Flyway checks the target
database on each invocation, while unchanged generation inputs can reuse generated sources.
Use `./gradlew jooqCodegen --rerun-tasks` if the build database was manually changed.

The current Flyway plugin emits a Gradle API deprecation warning on Gradle 9.7.
The build works on this version; revisit plugin compatibility before upgrading to Gradle 10.

### Packaging, deployment, and upgrades

A release build generates and compiles jOOQ classes against a controlled build database
at the target migration version. The application jar contains the compiled classes and
Flyway SQL migrations; it requires neither jOOQ generation nor Testcontainers at runtime.

Currently, Spring Boot runs Flyway against the runtime datasource during startup, before
the application is ready. A migration failure prevents startup. For upgrades, add new
versioned migration files and preserve compatibility with any application versions that
may overlap during deployment. A separate deployment migration job and restricted runtime
database role can be introduced when we design deployment; they are not implemented here.

References: [official jOOQ Gradle plugin](https://www.jooq.org/doc/latest/manual/code-generation/codegen-execution/codegen-gradle/),
[jOOQ migration task ordering](https://www.jooq.org/doc/latest/manual/code-generation/codegen-execution/codegen-gradle/codegen-gradle-data-change-management/),
[Flyway Gradle plugin](https://documentation.red-gate.com/fd/gradle-task-277579364.html).

## Code boundaries

- `provider.realdebrid` owns provider HTTP contracts, wire models, response validation and
  authorization failure classification. Services call named authorize/refresh operations and
  handle typed provider failures instead of interpreting HTTP codes or grant parameters.
  It does not depend on login, connection orchestration, encryption, controllers or persistence.
- `login` owns device-login state and orchestration; `connection` owns saved-connection access
  and refresh. `credentials` owns shared encrypted JSON and the persisted credential shape.
- `security` owns session admission; `identity` owns local identities; `web` translates feature
  and provider failures into HTTP ProblemDetails. Root application configuration wires the clients.

Configuration types live with their consumers. Existing `app.real-debrid.*` keys are retained,
including the encryption key and allowlist, so local files and environment overrides stay valid.
The provider settings bind only the public client ID and OAuth URL. Credentials, admission,
login leases and refresh leases have separate settings. Spring's property scanning registers them.

Test-only ArchUnit rules enforce acyclic feature packages and the provider's outbound boundary.
No runtime module framework or extra gateway interface is introduced. Integration tests are grouped
into login, connection and session-persistence suites sharing one cached Spring context and
Spring-managed test resources. Provider calls still cross the synthetic HTTP boundary.

## Developer workflow

Formatting uses Spotless with ktlint's IntelliJ style: four-space Kotlin indentation,
120 columns, LF line endings and explicit imports. `.editorconfig` supplies shared
IDE settings; YAML keeps two-space indentation. Only this backend's Kotlin source and
Gradle scripts are formatted; generated sources and legacy applications are excluded.

```sh
./gradlew spotlessApply  # Format source and Gradle scripts; no database needed
./gradlew spotlessCheck  # Check formatting; also included in ./gradlew check/build
```

Run these same tasks from IntelliJ's Gradle tool window. IntelliJ reads `.editorconfig`
automatically; ktlint remains the authoritative check because its full rules are not
identical to the IDE formatter. No IDE plugin or settings change is required to run
these commands. DevTools, Compose support and the existing HTTP request walkthroughs
remain available. Integration tests continue to use disposable PostgreSQL and a synthetic
provider; batch checks after a coherent change rather than restarting after each edit.

## Temporal foundation (opt-in)

The official `temporal-spring-boot-starter` supplies connection/client lifecycle and
worker registration. No custom Temporal configuration class or worker launcher is needed.
The ordinary local profile still needs only PostgreSQL. To also start the local Temporal
development service and enable its client, use:

```sh
docker compose --profile temporal up -d --wait
./gradlew bootRun --args='--spring.profiles.active=local,temporal'
```

Temporal listens on loopback port 7233 and its UI on
[http://localhost:8233](http://localhost:8233). `TEMPORAL_PORT` and `TEMPORAL_UI_PORT`
override the host ports. The optional `temporal` Spring profile selects the matching
Compose profile; settings live in `src/main/resources/application-temporal.yaml`.
Use the native `SPRING_TEMPORAL_CONNECTION_TARGET` and `SPRING_TEMPORAL_NAMESPACE`
properties to select another service/namespace. Activating `temporal` alone does not
activate `local`; use both for the documented Compose/database setup.

The development service uses a SQLite file on the `temporal-data` Docker volume, so
ordinary container restarts retain history. `docker compose down` retains that volume;
`down -v` destroys it. This single-node development server is not a production deployment.
Its history is separate from application PostgreSQL and Flyway migrations.

This foundation does not yet register production Workflows/Activities, start inventory
sync, or add a sync endpoint. No background scan begins on startup. The next inventory
slice must define connection-scoped ownership, idempotent writes and fencing before
enabling deletion after a successful full scan. Workflow history should contain compact
identifiers/progress, never provider credentials or full inventory pages.

Tests use Temporal's embedded test environment, exercising the starter's Spring wiring,
an Activity retry and replay without repeating the Activity. The synthetic smoke workflow
exists only in test sources. The embedded test server is excluded from the runtime
starter dependency and added explicitly to the test classpath. These tests do not prove
process-crash recovery of the future inventory scan; that requires its own integration tests.

References: [Spring integration](https://docs.temporal.io/develop/java/integrations/spring-boot-integration),
[local server and persistence](https://docs.temporal.io/cli/setup-cli).

## Device sign-in API

This is a backend slice. The existing React app is not wired to these endpoints yet.
An IntelliJ HTTP Client walkthrough lives in `requests/device-login.http`.
Run its requests individually, pausing for browser approval after Start. Its status
assertions report failures in IntelliJ's Tests tab; a 202 response is pending, not
a successful sign-in. Logout and cancellation live in separate `requests/logout.http`
and `requests/cancel-login.http` files, so running the login walkthrough does not
also log out or cancel the attempt.

1. `GET /api/auth/csrf` establishes a browser session and returns `headerName` and
   `token`. Send that header and the session cookie on all modifying requests.
2. `POST /api/auth/real-debrid/start` returns `userCode`, `verificationUrl`,
   `expiresAt`, and polling `interval` in seconds. Repeating it in the same browser
   reuses an active attempt. The device code remains on the backend.
3. Open the returned Real-Debrid URL, enter the code, and approve the application.
4. `POST /api/auth/real-debrid/complete` returns **202** with `Retry-After` while
   pending or throttled, **410** when the attempt is absent/expired, **403** for an
   account outside the operator's allowlist, or **200** with the local user on success.
5. After success, use `GET /api/me`. Keep the new session cookie returned at login.
   Fetch `/api/auth/csrf` again before further writes because login rotates CSRF tokens.
6. `POST /logout`, with the current CSRF token, returns **204** and invalidates the
   application session. It does not delete the saved Real-Debrid connection or revoke
   authorization at Real-Debrid.

`DELETE /api/auth/real-debrid` cancels this browser's pending attempt, returning 204.
Use it before starting over after a provider error. It does not revoke upstream approval.
Sign-in endpoints admit anonymous sessions only; log out before changing accounts.

The application session uses Spring Session JDBC. Its HttpOnly, SameSite=Lax cookie
is persistent; the default lifetime/inactivity timeout is seven days, configurable
with `SPRING_SESSION_TIMEOUT`. The cookie max age references that same setting.
After session expiry or logout, authorizing the same
Real-Debrid account signs in to the same local user. Merely closing and reopening
an app does not disconnect Real-Debrid.

## Read a saved connection's torrents

`GET /api/connections/{id}/torrents?page=1&limit=100` reads exactly one page from
Real-Debrid using the authenticated user's saved connection. Try `requests/torrents.http`
after signing in. `page` starts at 1; `limit` is 1–5000 (default 100). The response contains
`entries` and an optional `totalCount` from `X-Total-Count`. That count does not guarantee
a stable snapshot across pages. An empty page is returned as an empty `entries` array.

Entries retain the provider's ID, original filename, hash, byte size, host, progress,
status, added timestamp, and optional ended timestamp. Private download links, OAuth
credentials and tokens are excluded. Unknown/other-user connection IDs return the same
404 before credentials are decoded or any provider call is made. Invalid pagination
returns 400; anonymous callers receive 401.

This is a read-only inventory preview: it does not save torrents, perform a full scan,
delete rows, classify media, invoke an LLM, or start Temporal. The later sync will enforce
the downloaded-only invariant before writing inventory; this preview shows provider status.

Expired access tokens are refreshed before the read. A provider 401 on an apparently valid
token permits one refresh and one repeat of the read; there is no unbounded retry loop.
Real-Debrid's documented refresh uses its device grant with the refresh token in `code`.
Rotated access/refresh tokens and expiry are saved encrypted before the torrent request.

Refresh is serialized through expiring PostgreSQL lease columns on `debrid_connection`.
A lease ID fences expired workers; a ciphertext comparison also prevents an older refresh
from overwriting credentials saved by a concurrent sign-in. Provider calls happen outside
transactions. `app.real-debrid.refresh-lease` defaults to `60s`; keep it longer than the
configured HTTP request timeouts. A worker dying releases its claim through lease expiry.

A concurrent refresh or stale save returns 409 with `Retry-After: 1` and ProblemDetail type
`urn:media-library:connection-busy`. Rejected refresh credentials or a second resource 401
return 409 with type `urn:media-library:connection-reauthorization-required`; sign in again.
Temporary provider failures and malformed responses return sanitized 502 responses. Failed
refreshes preserve saved credentials and release the caller's lease. A crash after the
provider rotates a refresh token but before our database saves it can require reapproval;
the remote exchange and our commit cannot be made atomic. No persistent retry schedule is added.

Provider contract: [Real-Debrid API](https://api.real-debrid.com/) (GET `/torrents` and
"Get a new access token from a refresh token"). Tests use the synthetic provider only.

## Persistence and failure behavior

`GET /api/connections` returns only the signed-in user's saved connections, with
`id` (the local UUID), `accountId` (the Real-Debrid account ID), and `provider`
(`real_debrid`). It reads PostgreSQL without contacting Real-Debrid, decrypting
credentials, or exposing tokens. Ownership comes from the authenticated session;
clients cannot select another user. Anonymous requests receive 401. Try it after
sign-in with `requests/connections.http`. A saved connection is not a live check
of upstream token validity; the torrent-page endpoint refreshes credentials when needed.

- PostgreSQL generates local entity IDs as UUIDv7. Spring Session retains its own
  native framework schema/IDs.
- `app_user` stores the local user and provider identity (`issuer`, `subject`).
  The subject is the Real-Debrid account ID; email/display name are profile data.
- `debrid_connection` links that user to one Real-Debrid account and stores encrypted
  client credentials, access/refresh tokens, and access-token expiry.
- `debrid_login` holds encrypted, expiring device attempts. Only its ID is stored in
  the browser's server-side session. A short database lease prevents overlapping
  redemptions; stale lease holders cannot finish or overwrite a newer claim.
- Client credentials and issued tokens are checkpointed before the next provider
  call. A transient user-profile failure can retry without redeeming the code again.
  User/connection writes and the completion receipt commit atomically.
  Pending state uses stable named stages; attempts from before that format change must
  be canceled and restarted (410). Saved connection credentials are unchanged.
- Provider calls happen outside database transactions. Expired attempt rows are
  removed when a new attempt is created; completed attempts erase their secret state.
- A process dying after Real-Debrid issues a token but before PostgreSQL saves the
  response can require a new approval. We cannot make the remote exchange and our
  database commit one atomic transaction.

The encryption uses Spring Security's AES-256-GCM implementation with random IVs.
Secrets never appear in API responses or application principals. Keep transport,
logs, database backups, and the encryption key appropriately protected.

The login service owns provider exchange and database checkpoints. Its controller
handles HTTP results and the session-bound attempt ID. A focused security adapter
establishes the session using Spring's session-authentication strategy and context
repository. Controllers receive a typed principal containing local user/account IDs;
account admission is enforced by one policy during login and subsequent requests.
Sessions created before this typed-principal change must sign in again. Saved
connections remain intact. No custom servlet filter or password-based login is added.

## Other environments

Select an explicit profile (for example `SPRING_PROFILES_ACTIVE=production`) and
supply `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, and
`SPRING_DATASOURCE_PASSWORD`, plus the authentication settings above. Compose is
only enabled by the default local profile. Local cookies allow HTTP; other profiles
require HTTPS at the browser-facing endpoint. The server binds to loopback by
default; configure deployment routing deliberately.

## Verification and scope

```sh
./gradlew test
```

Tests use a synthetic loopback Real-Debrid service and disposable PostgreSQL. They
exercise actual HTTP contracts, CSRF/session rotation, encrypted storage, allowlist
checks, database leases, retries, logout, and restarts. They do not contact real
accounts. Docker is required for tests; compilation also requires the development/build
database described above.

`/media` remains an authenticated database demonstration, not a user-owned library.
React integration, private media ownership, inventory sync and playback are subsequent slices.

## Application logs

Application code uses `kotlin-logging` with file-level `KotlinLogging.logger {}`
loggers, lazy logging blocks and structured `payload` fields. SLF4J and Boot's Logback
backend remain underneath; no custom logging wrapper or compiler plugin is involved.
Logback-specific inspection stays in logging tests only.

Spring Boot writes structured JSON to the console. Device-login events include the
attempt ID, checkpoints, completion duration and failure category. Ordinary deferred
polls are DEBUG-level. Set `LOGGING_LEVEL_DEBRID=DEBUG` to see them.
Codes, tokens, credentials, cookies, profiles and provider exception details are not
logged. Keep framework HTTP/body/SQL-bind tracing disabled when using real accounts.
To also retain rotating local logs, set `LOGGING_FILE_NAME` to an ignored/private path.
