# Media Library backend

Kotlin 2.5.0, Spring Boot 4.2.0, Java 25, Gradle 9.9.3, PostgreSQL 18,
jOOQ, Spring Session JDBC and Temporal. This backend serves `../web`. See the [target architecture](docs/ARCHITECTURE.md).

## Build first

From `apps/media-library`, use JDK 25, the checked-in Gradle wrapper and a running
Docker engine with Compose v2. The first build needs network access for dependencies,
images and test tooling. No application secrets, Node.js or running application
database are required for backend checks.

```sh
./gradlew --version
docker compose version
docker info --format '{{.ServerVersion}}'
./gradlew build
```

This runs formatting checks, Detekt, compilation, tests and packaging. It starts
the build database on port 64346 and disposable test infrastructure. For the
executable jar alone run `./gradlew :app:bootJar`. See [Build and schema](#build-and-schema)
for database isolation and troubleshooting.

## Local setup

The web app requires Node.js 26 (see [the repository pin](../../.nvmrc)). Its
same-origin proxy at `http://127.0.0.1:3000` forwards API and authentication
requests to `127.0.0.1:8080`. For IntelliJ, open `apps/media-library` as a Gradle
project, use the wrapper and JDK 25, and run from this directory so local imports
and Compose resolve. Use Gradle for running tests.

Choose Google sign-in or the [local OIDC server](#local-oidc). The latter replaces
Google registration for development. Both need the encryption keyset, TMDB
and the selected AI provider when starting the application.

### Google sign-in

The default local profile uses **Google OIDC**. Following Google's
[Web application setup](https://developers.google.com/identity/protocols/oauth2/web-server#creatingcred),
create an OAuth client of type **Web application** and register this exact redirect
URI for the default local setup:

```text
http://127.0.0.1:3000/login/oauth2/code/google
```

Use the same hostname when opening the UI. If you use `localhost` or a different
web port, register that origin's callback instead. Configure any required consent
screen test users while the Google client is in testing mode. Real-Debrid approval
is a separate, subsequent account-linking step; it does not sign users into Vault.

### Application credentials

Generate a **Tink AEAD JSON keyset** once using the official
[Tinkey CLI](https://developers.google.com/tink/tinkey-overview). A raw Base64 key
from `openssl rand` is not a Tink keyset and will fail startup validation.

```sh
# macOS installation, if Tinkey is not already installed:
brew tap tink-crypto/tink-tinkey https://github.com/tink-crypto/tink-tinkey
brew install tinkey

# New installations only. Keep an existing keyset unchanged.
umask 077
mkdir -p .local/keys
key=.local/keys/app.crypto.keyset-json
if [ ! -e "$key" ]; then
  tinkey create-keyset --key-template AES256_GCM --out-format json --out "$key"
fi
```

The local profile uses a [Spring configuration tree](https://docs.spring.io/spring-boot/reference/features/external-config.html)
for `.local/keys/`. Keep only intended configuration files there. The filename is
the property name. Existing YAML keysets still work and take precedence over the
tree. Use one source for the keyset. Keep the same keys across restarts.

Create the ignored `.local/application-secrets.yaml` with the following values.
Omit the `security` section for local OIDC. The example assumes OpenAI.

```yaml
spring:
  security:
    oauth2:
      client:
        registration:
          google:
            client-id: "<Google Web application client ID>"
            client-secret: "<Google client secret>"
  ai:
    openai:
      api-key: "<OpenAI API key>"
app:
  tmdb:
    api-key: "<your TMDB API key>"
```

Use `chmod 600 .local/application-secrets.yaml .local/keys/app.crypto.keyset-json`.
Both files contain plaintext secret material; keep them private. Retain the keyset
across restarts: discarding its keys makes saved credentials and pending approvals
unreadable. For rotation, retain old decryption keys while adding a new primary key.

If YAML already supplies `app.crypto.keyset-json`, no key migration is needed.
The environment variable remains `CONNECTION_ENCRYPTION_KEY`. Credentials now
bind to the user and external account. Reconnect Simkl accounts linked before
this change, and Real-Debrid accounts created before account binding was added.
Restart any pending device approvals because each one now binds to its attempt ID.
Keep the original keyset for other encrypted data.

Environment alternatives are `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `TMDB_API_KEY`,
`OPENAI_API_KEY` and `CONNECTION_ENCRYPTION_KEY` (the entire JSON
keyset). There is no application-level account allowlist in the current code;
Google users with verified email can sign in when permitted by the Google client.
Never commit real credentials, account IDs, logs or source-library data.

```sh
# Default Google sign-in
docker compose up -d --wait postgres temporal
./gradlew :app:bootRun
```

### Local OIDC

To run locally without a Google OAuth client,
enable the opt-in `local-oidc` Compose and Spring profile. It starts a local
`mock-oauth2-server` on `127.0.0.1:8090` and exercises the exact same Spring
Security OIDC, JWKS, `AppOidcUserService`, and JDBC session flow:

```sh
docker compose --profile local-oidc up -d --wait postgres temporal oidc
SPRING_PROFILES_ACTIVE=local,local-oidc ./gradlew :app:bootRun
```

[application.yaml](app/src/main/resources/application.yaml) contains shared settings
and profile-specific documents. The default `local` profile enables Compose, local
secret imports and HTTP cookies. Use `local,local-oidc` for the local identity server.
Use `gcp` alone for cloud deployments with environment-supplied database and Temporal
settings, HTTPS cookies and disabled API documentation. Compose stores PostgreSQL 18 under the
named `postgres-data` volume at `/var/lib/postgresql`. Existing installations that used
an anonymous volume need deliberate data preservation before adopting this mount; do
not recreate a valued local database merely to pick up the Compose change. Spring reads the private YAML through
an optional local import. Standard Spring environment overrides work; `.env` is
not automatically loaded by the application.

Ordinary provider calls use Spring's declarative `RealDebridApi` HTTP interface.
Its base URL is `spring.http.serviceclient.realdebrid.base-url`. OAuth uses
`app.real-debrid.oauth-url`. Boot supplies outbound timeouts and disables redirects.
Real-Debrid's documented open-source device client ID is public and configurable;
no private Real-Debrid client registration or pasted personal API token is needed
to link a Real-Debrid account. The local OIDC profile uses its own development client credentials. Start the UI from the repository root with
`npm --prefix apps/web ci` and `npm --prefix apps/web run dev`, then open
`http://127.0.0.1:3000`.

## Build and schema

With Docker and Compose running, use `./gradlew build` directly. Gradle starts just the
`codegen` service when a task needs build migrations. It waits for PostgreSQL 18 to
accept connections before applying the migrations and generating Kotlin sources.

```text
startCodegenDatabase → flywayMigrate → jooqCodegen → compileKotlin
```

| Purpose | Compose service | Local default | Storage |
| --- | --- | --- | --- |
| Build and jOOQ | `codegen` | `127.0.0.1:64346/media_library_codegen` | Temporary, cleared on container stop |
| Running application | `postgres` | `127.0.0.1:64345/mydatabase` | Persistent volume |

The build database remains available between compilations. Stop it with
`docker compose stop codegen` to release memory or rebuild its schema from scratch.
The next compilation starts it again. Never reset the application volume to fix a build.

If you previously exported an override, run
`unset CODEGEN_JDBC_URL CODEGEN_JDBC_USER CODEGEN_JDBC_PASSWORD` to restore automatic startup.
Export `CODEGEN_POSTGRES_PORT` to choose a different, unused build port. The application uses
`POSTGRES_PORT` independently. The local build username and password are both `codegen`.

For an externally managed **disposable** database, set `CODEGEN_JDBC_URL`,
`CODEGEN_JDBC_USER` and `CODEGEN_JDBC_PASSWORD` together. Use `jdbc:postgresql://host:port/database` with a database name made of letters, digits, underscores or hyphens. An explicit URL bypasses Compose.
Flyway and jOOQ share that target. Never supply application or production credentials.
The build rejects the local application database name and independent `FLYWAY_URL` or
`flyway.url` overrides. Spring Boot applies runtime migrations separately on startup.

The Gradle wrapper distribution is SHA-256 pinned. `gradle.lockfile` locks resolved
application/build-tool configurations; `gradle/verification-metadata.xml` checks artifact
and metadata SHA-256 values, including build plugins. These are generated reviewable
build inputs, not hand-maintained dependency lists. For an intentional dependency update,
use `--write-locks --write-verification-metadata sha256` with the normal full build/check
command, review the changes, then run checks again without those flags. Initial hashes
bootstrap trust from the artifacts resolved from configured repositories; they are not
an independent signature audit. Never regenerate checksums just to silence a mismatch.

The verification file explicitly trusts source and Javadoc JARs, Gradle source
ZIPs and plugin marker POMs. Those exceptions do not cover ordinary dependency
binaries. Investigate missing entries separately from checksum mismatches.
Per-module lockfiles capture resolved configurations. Review all affected modules.

Generated Kotlin sources live under `platform/persistence/build/generated-sources/jooq` and are not
committed. PostgreSQL driver versions are BOM-managed for generation and runtime.
The persistence module generates tables, records and schema types. Feature repositories
use these directly. The app supplies the Spring Boot jOOQ and Flyway starters, PostgreSQL
driver and Flyway database support at runtime. The Gradle plugins resolve their own
build-time dependencies so generation works before the app is compiled.
Flyway clean is disabled. Boot applies packaged Flyway migrations before startup
readiness. The jar needs neither code generation nor Testcontainers at runtime.
Use `./gradlew build --warning-mode all` to inspect plugin deprecations. Recheck
Flyway's project property access before Gradle 10 and Kover's report and
configuration APIs before upgrading.

### Troubleshooting

- If Flyway reports port 64345, check shell and IDE overrides. The default build
  uses 64346. Check `docker compose ps codegen` and `docker compose logs codegen`.
- A checksum or schema conflict in the **application** database needs separate
  investigation. In particular, an older V5 can differ from this branch. Keep
  valuable data and use an isolated local project for a fresh run. In one shell
  export `COMPOSE_PROJECT_NAME=vault-review`, `POSTGRES_PORT=64355`,
  `CODEGEN_POSTGRES_PORT=64356`, `TEMPORAL_PORT=7243`, `TEMPORAL_UI_PORT=8243`
  and `OIDC_PORT=8091` before starting Compose and Gradle. Choose unused ports.
  Return to the original environment to access the original volumes.
- With `local-oidc`, wait for the discovery URL
  `http://127.0.0.1:8090/default/.well-known/openid-configuration` to respond
  before launching the backend. Substitute the actual OIDC port when overridden.


The development database uses ordered Flyway migrations from V1 onward. Build and
test against a disposable database. Preserve local data before any manual reset.

## Identity, accounts and library

- `app_user` owns an application account. `login_identity` maps verified issuer and
  subject pairs to a user. Email is profile information.
- `linked_account` stores the encrypted grant, refresh lease and generation. The
  unique key is `(user_id, provider, external_account_id)`. The PostgreSQL
  `service_provider` type supplies the generated jOOQ enum for Real-Debrid and
  Simkl. Set `SIMKL_CLIENT_ID` to advertise Simkl and enable device linking.
  For device-only linking, register a Simkl AUTH V2 **TV, devices & command line** client.
  Vault uses the public client ID and sends no client secret.
  Without it the app starts with the watchlist beans installed and linking unavailable.
  Device authorization requests `media:read media:write` by default via `SIMKL_SCOPE`.
  Existing read-only grants may require reconnection before a write succeeds.
  Real-Debrid permits multiple accounts. V12 restricts Simkl to one account per user.
  Before upgrading an existing database, check for duplicate Simkl accounts with
  `SELECT user_id, count(*) FROM linked_account WHERE provider = 'simkl' GROUP BY user_id HAVING count(*) > 1;`
  Resolve any duplicates explicitly before migration. The migration never chooses an account for you.
- `account_authorization` holds pending approvals and completed receipts. Reconnect
  pins the intended account and generation. Adding an account leaves this target empty.
- `inventory_sync` tracks an inventory account's scan progress. `inventory_entry`
  records the first observed source metadata and latest sighting. A completed scan
  hides missing copies. Reappearance before cleanup can revive the same snapshot.
- `media` is a global movie catalog. `media_external_id` maps source IDs to movies.
  V14 keeps normalized metadata by source in `media_metadata_sync`. Removing a
  user's last copy leaves movie details available for future matches.
  A conflicting Simkl match defers removals and cursor advancement until a clean refresh.
  `watch_status` and `watch_status_sync` are private to a linked account.
  V16 preserves statuses and requests one full import on the next refresh. Later checks use movie activity to fetch only changes and reconcile removals when needed.
  The watchlist shows planned movies, including those already in the library.
  A rejected grant hides the list until reconnection. A temporary outage leaves it readable.
  V17 records the published watch status revision so repeated checks can reuse existing pages.
  Reading the watchlist uses saved data. Login, linking, opening Library or Watchlist
  and returning to the tab trigger background checks. The default interval is 15 minutes
  (`SIMKL_ACTIVITIES_CHECK_INTERVAL`). Choose **Refresh** on Watchlist to
  check immediately. Rate limits still apply. Under `app.watchlist.metadata` in the
  runtime YAML, `recent`, `older` and `undated` control detail freshness. `missing`
  and `failed` set separate cooldowns for unavailable titles and temporary failures.
  See [watchlist lifecycle](docs/ARCHITECTURE.md#account-policy-and-watchlist-lifecycle).
- `entry_identification` stores one accepted movie per item. A newer decision version
  can replace it. Reuse requires visible original decisions from this owner that agree
  on one movie. `identification_observation` stores processing outcomes and
  `identification_lease` fences concurrent attempts.
- Spring Session owns JDBC sessions. Credentials use Tink AEAD with a JSON keyset.
  Remote requests occur outside short database transactions. The inventory write
  lock order is linked account → inventory sync → entry → identification lease.

## HTTP walkthrough

Use the web origin for every step. If you set `VAULT_BACKEND_URL`, supply a bare
loopback HTTP origin in development or an HTTPS origin in production.

**Cost warning.** The web UI requests a sync after inventory authorization.
That can trigger paid identification even with local OIDC. To avoid charges,
use isolated provider fixtures for the entire journey. A populated database
does not guarantee that every item can reuse an existing identification.

The canonical contract is
[`openapi.json`](openapi.json), exported offline with `./gradlew :app:exportOpenApi`.
The current flow, through the UI's same-origin proxy, is:

1. Navigate to `/oauth2/authorization/google`, complete Google sign-in, and return
   through `/login/oauth2/code/google`. Spring creates the application session.
2. `GET /api/me` reads the signed-in application user. `GET /api/auth/csrf` returns
   the CSRF token and header name; fetch it after sign-in and keep session cookies.
3. Read `GET /api/providers`. Send `{"provider":"real_debrid"}` to
   `POST /api/connection-authorizations`. Include `connectionId` only for reconnect.
   Read `id`, `expiresAt` and `flow`. Approve `flow.userCode` at `flow.verificationUrl`.
4. Respect `flow.pollIntervalSeconds` and POST to `/api/connection-authorizations/{id}/complete`.
   HTTP 202 supplies `Retry-After` while pending. HTTP 200 returns the receipt.
   Cancel via `DELETE /api/connection-authorizations/{id}`.
5. `GET /api/connections` lists owned accounts. Linking leaves login identities unchanged.
6. If you linked Simkl through the same device flow, `POST /api/watchlist/refresh`
   checks for changes. Read the saved page with `GET /api/watchlist`.
7. For a manual inventory sync, `POST /api/syncs` accepts `{"connectionIds":["<account UUID>"]}`. Check both response arrays.
   `items` contains accepted executions. Poll `GET /api/syncs/{id}?connectionId={connectionId}`.
   Each entry in `failures` identifies a requested account and a reason. Reconnect for
   `REAUTHORIZATION_REQUIRED`. For `UNCONFIRMED`, check history before retrying because
   Temporal may have received the request. Page history with `GET /api/syncs`.
   A foreign or missing account rejects the entire request before submission.
8. `GET /api/library/movies` lists identified movies. Optional filters are `type=movie`,
   `sort=RECENT|TITLE`, `watched=ALL|WATCHED|UNWATCHED` and literal title `search`.
   `GET /api/library/movies/{id}` returns one visible movie or 404.
   `GET /api/library/movies/{id}/copies` lists the copies behind it in playback preference order.
   Both lists accept repeated inventory `connectionId`, `limit` (1–100) and `cursor`.
   Follow `nextCursor` until null, keeping the same filters and sort. Use a copy's `id` for playback.
9. `GET /api/media/{id}` reads catalog details even for movies outside the library.
   Only the current owner's copies and watch status are included. Use
   `GET /api/media/{id}/enrichment` for cast and related titles and
   `POST /api/media/resolve` for exact Simkl, IMDb or TMDB movie IDs.
   `PUT /api/media/{id}/watch-status` accepts `PLAN_TO_WATCH`, `WATCHED` or `NONE`
   in the JSON `status` field. Dropped movies are imported but cannot be set here.
10. `POST /api/playbacks` accepts `{"copyId":"<owned copy UUID>","intent":"PLAY"}`
   (use `COPY` to skip the best-effort Simkl check-in) and returns
   `streamUrl` and `expiresAt`. Use the relative URL on the same origin. Treat the
   URL as a secret. A player can use GET or HEAD repeatedly for 15 minutes by
   default. Each request checks current access before redirecting to the provider.
   Request a fresh link for each new playback. `POST /logout` ends the browser session.

**Unlinking is destructive.** Only use `DELETE /api/connections/{id}` to
disconnect an account and remove its private inventory. Signing out does not
require unlinking.

Mutations require CSRF. Sessions and pending approvals survive process restarts.
`account_authorization` holds expiring approval attempts and completion receipts
for account linking; `login_identity` holds durable OIDC issuer/subject mappings.
Authorization completion writes the connection receipt and clears the lease atomically.
PostgreSQL determines when a pending approval can be polled. The owner of the
current lease can update the interval or record a terminal outcome. Failed polls
preserve the original error if cleanup also fails.

The Simkl approval lease (`SIMKL_AUTHORIZATION_LEASE`, default `60s`) must exceed
twice `SIMKL_REQUEST_TIMEOUT` plus the HTTP connect, read and Simkl rate-limit
wait timeouts. This gives the token request and profile lookup separate budgets.
The Real-Debrid approval lease must exceed the longer of the OAuth and profile
request budgets. The shared refresh lease must exceed the Real-Debrid OAuth
budget and, when Simkl is configured, twice the Simkl OAuth timeout.
Startup checks include named Spring HTTP service overrides for Real-Debrid and
Simkl. Keep redirects disabled, use timeouts of at least one millisecond and
supply HTTP(S) base URLs without credentials, query strings or fragments.
These are minimum startup checks. A slow provider or
additional network calls can still outlast a lease.

Leases and checkpoints fence local writes and reduce repeated exchanges, but cannot guarantee
exactly-once token redemption at Real-Debrid across a crash or lease expiry.
Provider exceptions are translated into safe ProblemDetails without upstream bodies
or credential-bearing URLs. Protected APIs enforce authentication and connection ownership.

Spring Security owns authentication context, session fixation protection, CSRF and logout;
Spring Session JDBC owns browser-session persistence. The Real-Debrid adapter handles its
device credential polling and nonstandard token/refresh exchange. Spring OAuth2 Client can
be extended for this protocol, but its default authorized-client persistence does not supply
our connection ownership, authorization-generation or lease/deadline checks. Retain those
guarantees when evaluating a future provider integration; encryption alone is not a reason
to bypass Spring's authorized-client abstractions.

## Temporal and identification

Temporal is a required dependency. The official Spring Boot starter creates its client
and registers workers from `application.yaml`; missing client configuration prevents
startup. `app.sync` holds the shared worker task queue and connection concurrency.
There is no disabled gateway, optional-client lookup or separate Temporal activation profile.

The local profile starts both PostgreSQL and Temporal through Compose. Run normally:

```sh
./gradlew :app:bootRun
```

Use `SPRING_TEMPORAL_CONNECTION_TARGET` and `SPRING_TEMPORAL_NAMESPACE` to select another
server/namespace. The development server's persisted volume survives ordinary restarts;
`docker compose down -v` destroys volumes. Boot does not automatically submit a sync.
Tests use the native embedded Temporal server and explicitly control worker startup.

One executable serves HTTP and runs workers by default. Set `TEMPORAL_START_WORKERS=false`
on an API-only instance. Keep another worker-enabled instance on the same namespace
and queues to process jobs. That instance still serves HTTP. On GCP set both
`TEMPORAL_DEPLOYMENT_NAME` and `TEMPORAL_BUILD_ID` to enable pinned worker versions,
or leave both unset. The worker reconciles maintenance schedules on startup and
retries temporary scheduling failures after a minute. A worker still needs its
Temporal connection to start. No change to these settings is required for local use.

Each selected account has its own Temporal workflow. Repeat requests during a pass
coalesce into one follow-up if that pass succeeds. A failed run needs a manual restart.
Each pass reads the current grant and processing policies, allocates a new
epoch, runs a scan child and then runs identification. Every returned source ID counts
toward pagination, including unfinished torrents. Only downloaded copies enter staging.
A successful full scan publishes that account's membership in one transaction. Until
commit, the library and playback use the previous snapshot. Failure leaves it intact.
A successful empty scan hides all copies for that account. Identification runs separately.
A detached cancellation scope closes write access and clears pending work. Maintenance
later purges stale entries. Duplicate IDs and inconsistent counts fail the scan, but
equal totals cannot prove that a paginated provider snapshot was stable.

All Real-Debrid REST and OAuth requests share process-local request-start pacing under
`app.real-debrid.request-interval` (300ms), with a bounded admission wait under
`app.real-debrid.request-wait-timeout` (5s). These are provider settings, not per-scanner
budgets. Multiple deployed replicas would need a deliberately coordinated rate budget.
Pacing does not add HTTP retries; Temporal owns scan retries. Ordinary token refresh
retains authorization generation; reauthorization invalidates both HTTP access and writes.

`POST /api/syncs/{id}/cancel?connectionId={connectionId}` requests cancellation of that user's specified run
and returns 202. Poll for completion of cancellation and cleanup. Published inventory
and completed identifications remain available. A run ID is
required so a stale browser action cannot cancel a replacement execution. Invoke
cancellation deliberately rather than as a background health check. Result retrieval is bounded to
five seconds. Application database sessions use a 30s statement timeout, 5s lock timeout
and 5s pool acquisition/connect limits through standard Hikari/pgJDBC configuration.

After an account scan finishes successfully, its identification child pages eligible
entries. Identification workflows bound concurrent
Activities and use Temporal retries. Operational failures remain eligible on
the next sync. Current-version accepted and unresolved decisions are skipped. Children can Continue-As-New
at a settled batch boundary without rescanning inventory or losing their cursor or totals.
Completed executions expose `result: {identified, unresolved, failed, skipped, removed}` on
`GET /api/syncs/{id}?connectionId={connectionId}`. Before the first pass completes,
the summary is null. During a follow-up or after interruption it can reflect earlier
completed passes. Counts accumulate across passes, so a retried item can contribute twice. A newer decision version may select previously accepted entries. A committed result recovered
after a lost Activity acknowledgment is counted once. Per-entry failures are recorded
through a short, retried Activity before the workflow counts them; inability to persist
that observation fails the workflow instead of pretending it completed normally.

Identification is required for every sync. It has no enable flag, activation profile or
nullable workflow policy. The application requires TMDB credentials and a Spring AI
`ChatModel` at startup; timing validation also runs at startup. Configure the TMDB key
in the private YAML shown above or set `TMDB_API_KEY`.

OpenAI Responses is the default provider, using `gpt-6-luna`, low reasoning effort,
low text verbosity and Standard processing. Supply `OPENAI_API_KEY` through the environment.
For local development, the `local` document in `application.yaml` also imports the ignored file
`.local/openai-secrets.properties`, where the same property name can be stored privately.
No key or personal account/project identifier belongs in checked-in configuration.

Provider selection uses Spring AI's standard `spring.ai.model.chat` setting, supplied by
`APP_AI_PROVIDER` in the checked-in YAML. **OpenAI and Gemini** are installed; Ollama is
not included in the current build. There is no application provider registry or optional
identification path. `app.identification.model` (environment `IDENTIFICATION_MODEL`)
is the single model name used by provider options and frozen Temporal policy.
The selected provider must be configured and available; there is no automatic fallback.
Changing provider/model while old workflows remain active can reject their frozen policy;
finish or deliberately cancel old work before switching.

Gemini uses the official `spring-ai-starter-model-google-genai` and Google's GenAI Java SDK.
Choose `spring.ai.model.chat=google-genai` and a Gemini model ID through
`app.identification.model`; OpenAI remains the checked-in default. Supply `GEMINI_API_KEY`
through the environment, or add the following to the ignored `.local/application-secrets.yaml`:

```yaml
spring:
  ai:
    google:
      genai:
        api-key: "<your Gemini API key>"
```

For example, after configuring that key, select Gemini for one local run:

```sh
APP_AI_PROVIDER=google-genai IDENTIFICATION_MODEL="your-supported-Gemini-model-ID" ./gradlew :app:bootRun
```

Use a model available to your account and supported by the Gemini `generateContent` API;
choose its current ID from your provider account. This integration uses
Gemini Developer API authentication, not Vertex AI/Cloud IAM or Google user sign-in.
Unused Gemini configuration does not require a key or initialize its SDK client.

`app.gemini.base-url` selects the Developer API endpoint and `request-timeout` defaults
to 60s, strictly below the identification heartbeat timeout. The small SDK client bean
exists because the pinned Spring AI auto-configuration does not expose these HTTP
settings: it bounds the whole call, disables SDK retries and redirects, and leaves chat
model creation to Spring AI. The shared Spring retry policy also performs no internal
retries. Temporal owns transient 408/409/429/5xx and SDK I/O retries; ordinary client/key
errors are permanent. Wrapped SDK exceptions are classified without persisting their
messages, bodies or causes. The SDK does not expose Retry-After through these exceptions.

The same tools, prompt, grounding checks and persistence path serve both providers.
Spring AI preserves Gemini thought signatures on their original message parts between
tool turns. Thought parts remain in memory; they are not logged or placed in Temporal
history. Each model response is checked through Spring AI's tool-execution eligibility
hook before tools run: filtered, truncated and malformed/unknown finishes cannot yield
a terminal decision. Explicit remote context caching and built-in Google Search are not
enabled. Google's free and paid API tiers have different data-use terms; review the
[Gemini pricing/terms](https://aistudio.google.com/docs/pricing) before sending private data.

OpenAI uses the native `spring-ai-starter-model-openai` and
`spring.ai.openai.chat.api=responses`, with controls under `spring.ai.openai.responses`.
The shared HTTP timeout is `spring.ai.openai.timeout` (60s), and `max-retries=0` leaves
whole-attempt retries to Temporal. Startup validation checks the effective native timeout,
including a responses-level override, against the identification heartbeat timeout.
Timeouts must be positive. OpenAI credentials are required only when OpenAI is selected.
Unused embedding/image/audio/moderation/decision capabilities are not activated.

Spring AI 2.1's Responses model sends `store=false` and preserves encrypted reasoning,
ordered tool items and assistant phases within the in-memory tool loop. Each attempt
starts fresh; there is no server-side conversation or transcript persisted by this app.
This is not Zero Data Retention: OpenAI account operational and cache-retention policies
still apply. Source names and relevant evidence are sent to the selected model; credentials
and download links are excluded. Raw prompts and reasoning are not written to logs or
Temporal history. Native usage metadata exposes input/output and cache read/write counts;
reasoning counts remain available through native usage. No cost or accuracy claim is
made without measuring actual model/tool usage.

OpenAI parallel tool requests are disabled because evidence and terminal decisions are ordered.
For every provider, the shared tool manager executes callbacks in their supplied order.
Generated optional tool schemas remain non-strict on OpenAI, with existing local schema
and factual-grounding checks retained. Strict schema conversion would require a deliberate
contract change. Incomplete/refused responses cannot yield an accepted decision; SDK
transport and transient 408/409/429/5xx failures retry through Temporal, while authentication,
invalid requests and exhausted billing quota are permanent. Only safe failure categories
enter Temporal history; upstream bodies and secrets are discarded at that boundary.

Spring AI owns the bounded tool loop. All seven tools use `@Tool` and Spring-generated
schemas. Terminal decisions use `returnDirect`. A shared guard validates
arguments, checks the current attempt, and propagates provider failures/cancellation to
Temporal instead of feeding infrastructure errors back to the model.

`IdentificationChat` clones Spring's configured `ChatClient.Builder` per attempt, retaining
customizers and observations. It copies the native advisor configuration and supplies
an observed, policy-bounded tool manager. Tool state and conversation never cross attempts.
Limit-aborted turns are rejected even if a tool recorded a partial decision before the
limit was reached. The internal terminal tool arguments are `tmdbId`, `evidenceSummary` and optional
`videoResolution`; omit unknown resolution. There is no redundant media-type argument:
the chosen TMDB movie ID must appear in a search without a year filter and have
its details inspected during this attempt. The prompt/tool contract is version 5.
Source details and inspected movies are cached per attempt. Source-detail tools
are bound to the current owned entry and omit private download links. The original
source name is never normalized or matched with handwritten similarity thresholds.
After inspection, the verified TMDB movie ID can reuse a current catalog snapshot
with a title and backdrop. A miss triggers a separate TMDB
details request and, when configured, a supplemental Simkl lookup outside the acceptance transaction. A metadata
hit preserves the fresh model decision and its evidence. Existence/grounding checks cannot prove semantic correctness;
a weaker model can still select the wrong plausible searched work.

Gemini's whole-call timeout is bounded by `app.gemini.request-timeout` and must stay
below the identification heartbeat timeout. For the pinned Spring AI 2.1.0,
`spring.ai.retry.max-attempts: 0` means no *internal* retries (it maps to Spring's
`maxRetries`); Temporal owns retries. HTTP 408/429/5xx are transient; authentication
and other ordinary client rejections are permanent. Recheck this version-specific
property mapping when upgrading Spring AI. Native Spring AI exceptions do not retain
`Retry-After`; direct REST failures retain it when provided.

TMDB query values are encoded as values, including literal braces, plus signs and Unicode.
Malformed search results, invalid movie IDs and missing detail titles fail validation.
Malformed optional dates, trailers and artwork can be omitted. TV and person
results help disambiguation and can never qualify as movie candidates.

A retry starts the entire identification Activity afresh. Only transient request/database
failures retry; no conversation, parsed-title checkpoint or persistent retry schedule
is stored. Temporal history contains IDs, policies and safe failure categories rather
than prompts or provider bodies. Private explanations stay in PostgreSQL. The `vault.identification.decisions`
counter groups completed writes by outcome, path and reason category. Generation, epoch, attempt, lease deadline and source snapshot
checks prevent obsolete Activities from accepting results. Activity failure logs correlate
workflow ID, run ID, activity ID/type and attempt without raw exception bodies. Micrometer's
`media.library.activity` timer counts/durations attempts with only bounded `activity` and
`outcome` tags; user/entry/workflow IDs never become metric labels. Actuator security
exposure remains unchanged. Boot's `spring-boot-starter-opentelemetry` supplies the
tracing auto-configuration and log correlation. Trace export is disabled by default;
`OTEL_EXPORTER_ENABLED=true` opts in through `management.tracing.export.otlp.enabled`.
OTLP metrics and log export stay disabled; no collector is required for local spans
and log correlation. Exporters/dashboards are a later operational choice.

## Checks and current scope

```sh
./gradlew spotlessApply
./gradlew spotlessCheck detekt
./gradlew check bootJar
```

Spotless/ktlint use the IntelliJ-compatible ktlint layout in `.editorconfig`, with explicit
chain/constructor wrapping. Every `if`/`else` branch uses braces and a multiline body,
including early returns and conditional expressions; `else if` chains stay joined.
Detekt's `BracesOnIfStatements` rule requires braces, while ktlint checks their multiline
layout. Both run through `check`; generated sources and playground clones are excluded.
Detekt 2.0.0-alpha.7 is a prerelease built for the current Kotlin/Gradle/JDK generation;
its tool compiler stays at 2.4.10 independently of application Kotlin 2.5.0. The [Detekt rules](config/detekt/detekt.yaml) also check empty blocks, potential bugs and unused declarations. IntelliJ reads the matching EditorConfig settings.
Formatting changes do not imply architectural
changes; configuration, HTTP receipts and orchestration stay separate for concrete reasons.

JUnit Jupiter runs the tests. AssertJ and Spring's `MockMvcTester` provide assertions
and HTTP checks; Kotlin's contract-aware null/type and exception helpers remain where
useful. MockK covers isolated collaborators. WireMock provides the synthetic provider's
HTTP transport, while a small stateful fixture models device approval and token rotation.
Testcontainers supplies disposable PostgreSQL, and Temporal's native harness covers
retries, cancellation, child workflows and replay. Kotest property tests generate source
text and attempt sequences to exercise encryption/tamper and write-fencing invariants.
Failed property checks report a seed for reproduction. Transport regression tests cover
Gemini and OpenAI request counts/retry classification, OpenAI reasoning/tool replay,
provider options and TMDB encoding/shape validation. Public-title
and adversarial evaluation seeds live in
`features/identification/src/test/resources/identification/evaluation-cases.json`;
these rubrics are for a later opt-in model evaluation, not automated semantic-quality claims. No personal credentials or live
provider/model calls are needed.

The app tests verify `openapi.json` as a Gradle input. Only run
`./gradlew :app:exportOpenApi` when intentionally updating the contract, then
review the diff, regenerate the web client and run the checks again.

Coverage is opt-in. Generate local app reports with

```sh
./gradlew :app:koverHtmlReport :app:koverXmlReport
```

Reports are under `app/build/reports/kover/`; generated jOOQ bindings are excluded.
Coverage is diagnostic; no arbitrary percentage gate is imposed.

Google sign-in, Real-Debrid connections, scan/identification, private media reads and
stateless playback are implemented and connected to the React UI. Python is no longer
a tracked backend. Automatic cross-user identification reuse, account-sharing grants,
TV support and production deployment remain outside the implemented scope.

References: [Real-Debrid API](https://api.real-debrid.com/),
[jOOQ Gradle plugin](https://www.jooq.org/doc/latest/manual/code-generation/codegen-execution/codegen-gradle/),
[Spring AI tools](https://docs.spring.io/spring-ai/reference/api/tools.html),
[Temporal Java testing](https://docs.temporal.io/develop/java/testing-suite).

## Responsibility boundaries

`features/identity` owns application sign-in. Spring Security and
`AppOidcUserService` establish the session. `AppPrincipal` carries the local
user ID and OIDC identity. Disconnecting every service leaves the user and
session intact.

`features/connections` owns linked accounts, reconnect targets and approval
receipts. A connection's local `id` differs from the provider's
`externalAccountId`. The Real-Debrid and Simkl connectors implement their
own approval and token protocols. Shared encryption lives in
`platform/infrastructure` under `credentials`. See the
[module dependency map](docs/ARCHITECTURE.md#bottom-up-module-dependencies)
for the direction of each dependency.

A model tool records a decision; only the validated database transaction accepts a
media association. Temporal execution status describes orchestration completion and
does not guarantee that every entry was identified. Unsupported or ambiguous works remain
unresolved with an explanatory reason. Exhausted failures have a safe fixed explanation;
sanitized diagnostics remain in Temporal history and correlated logs. Provider error bodies
never enter the processing read model. Only processing failures automatically return on the next sync.
An unresolved decision is eligible again when the operator increases
`IDENTIFICATION_VERSION`. This also reopens older accepted decisions. Changing
the model, prompt or `IDENTIFICATION_METADATA_VERSION` alone leaves both intact. The current public API exposes accepted media and copies, not an unlinked-entry endpoint.

The library exposes `backdropUrl`. The watchlist can also fall back to a poster.
For a local database with incompatible migration history, follow the
[isolated setup instructions](#build-and-schema). Finish or cancel active
workflows before replacing workers with incompatible workflow definitions.
