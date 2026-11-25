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
database polling lease as a duration, for example `60s`. Provider URLs and the public
client ID are configured in YAML and bound through validated configuration properties.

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

## Persistence and failure behavior

`GET /api/connections` returns only the signed-in user's saved connections, with
`id` (the local UUID), `accountId` (the Real-Debrid account ID), and `provider`
(`real_debrid`). It reads PostgreSQL without contacting Real-Debrid, decrypting
credentials, or exposing tokens. Ownership comes from the authenticated session;
clients cannot select another user. Anonymous requests receive 401. Try it after
sign-in with `requests/connections.http`. A saved connection is not a live check
of upstream token validity; refresh and provider health checks are later slices.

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
React integration, private media ownership, inventory sync, playback, and automatic
refresh of saved credentials during provider operations are subsequent slices.

## Application logs

Spring Boot writes structured JSON to the console. Device-login events include the
attempt ID, checkpoints, completion duration and failure category. Ordinary deferred
polls are DEBUG-level. Set `LOGGING_LEVEL_VAULT_MEDIALIBRARY_REALDEBRID=DEBUG` to see them.
Codes, tokens, credentials, cookies, profiles and provider exception details are not
logged. Keep framework HTTP/body/SQL-bind tracing disabled when using real accounts.
To also retain rotating local logs, set `LOGGING_FILE_NAME` to an ignored/private path.
