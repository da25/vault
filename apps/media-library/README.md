# Media Library backend

Kotlin 2.4.21, Spring Boot 4.2.0, Java 25, Gradle 9.7, PostgreSQL 18,
jOOQ, Spring Session JDBC and Temporal. This backend serves `../web`.

## Local setup

Run the commands below from `apps/media-library`. Java 25, Node.js 22+ and Docker
Compose are required. The web app runs at `http://127.0.0.1:3000`; its same-origin
proxy forwards API and authentication requests to the backend at `127.0.0.1:8080`.

App sign-in uses **Google OIDC**. Following Google's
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

Generate a **Tink AEAD JSON keyset** once using the official
[Tinkey CLI](https://developers.google.com/tink/tinkey-overview). A raw Base64 key
from `openssl rand` is not a Tink keyset and will fail startup validation.

```sh
# macOS installation, if Tinkey is not already installed:
brew tap tink-crypto/tink-tinkey https://github.com/tink-crypto/tink-tinkey
brew install tinkey

# Generate once, before storing any credentials. Do not overwrite an existing keyset.
umask 077
mkdir -p .local
tinkey create-keyset --key-template AES256_GCM --out-format json --out .local/credential-keyset.json
```

Create the ignored `.local/application-secrets.yaml` below. Replace the keyset
placeholder with the entire generated JSON, indented beneath the YAML block scalar.
The application reads that property, not `credential-keyset.json` directly.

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
  credentials:
    encryption-key: |-
      <entire Tink AEAD JSON keyset from .local/credential-keyset.json>
  tmdb:
    api-key: "<your TMDB API key>"
  fanart:
    api-key: "<your Fanart.tv API key>"
```

Use `chmod 600 .local/application-secrets.yaml .local/credential-keyset.json`.
Both files contain plaintext secret material; keep them private. Retain the keyset
across restarts: discarding its keys makes saved credentials and pending approvals
unreadable. For rotation, retain old decryption keys while adding a new primary key.
Google, TMDB, Fanart and the selected AI provider must be configured. Environment
alternatives are `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `TMDB_API_KEY`,
`FANART_API_KEY`, `OPENAI_API_KEY` and `CONNECTION_ENCRYPTION_KEY` (the entire JSON
keyset). There is no application-level account allowlist in the current code;
Google users with verified email can sign in when permitted by the Google client.
Never commit real credentials, account IDs, logs or source-library data.

```sh
docker compose up -d --wait
./gradlew build
./gradlew :app:bootRun
```

### Optional: zero-config local OIDC (`local-oidc` profile)

To run locally without a Google OAuth client (offline dev or multi-user testing),
enable the opt-in `local-oidc` Compose and Spring profile. It starts a local
`mock-oauth2-server` on `127.0.0.1:8090` and exercises the exact same Spring
Security OIDC, JWKS, `AppOidcUserService`, and JDBC session flow:

```sh
docker compose --profile local-oidc up -d --wait
SPRING_PROFILES_ACTIVE=local,local-oidc ./gradlew :app:bootRun
```

The default `local` profile enables Compose and local HTTP cookies. Shared runtime
settings live in `app/src/main/resources/application.yaml`; local datasource/Compose
settings live in `app/src/main/resources/application-local.yaml`. Compose stores PostgreSQL 18 under the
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
to link a Real-Debrid account. The Google Web client above is still required for
application sign-in. Start the UI from the repository root with
`npm --prefix apps/web ci` and `npm --prefix apps/web run dev`, then open
`http://127.0.0.1:3000`.

## Build and schema

The official Flyway and jOOQ Gradle plugins run in this order:

```text
Running build PostgreSQL → flywayMigrate → jooqCodegen → compileKotlin
```

A running PostgreSQL database is required before compilation. Gradle does not
start Compose. Build defaults use the public local development database at
`127.0.0.1:${POSTGRES_PORT:-64345}/mydatabase`, user `myuser`, password `secret`.
Use `CODEGEN_JDBC_URL`, `CODEGEN_JDBC_USER` and `CODEGEN_JDBC_PASSWORD` for a separate
build database. These are deliberately separate from runtime `SPRING_DATASOURCE_*`
settings. Never point build migrations at a production database.

The Gradle wrapper distribution is SHA-256 pinned. `gradle.lockfile` locks resolved
application/build-tool configurations; `gradle/verification-metadata.xml` checks artifact
and metadata SHA-256 values, including build plugins. These are generated reviewable
build inputs, not hand-maintained dependency lists. For an intentional dependency update,
use `--write-locks --write-verification-metadata sha256` with the normal full build/check
command, review the changes, then run checks again without those flags. Initial hashes
bootstrap trust from the artifacts resolved from configured repositories; they are not
an independent signature audit. Never regenerate checksums just to silence a mismatch.

IntelliJ also downloads dependency source JARs during Gradle import. Their checksums
are included in verification metadata. After dependency updates, include IDE source
downloads when updating verification metadata; a normal build alone may not request
them. Review missing checksum entries separately from actual checksum mismatches.

Generated Kotlin sources live under `platform/persistence/build/generated-sources/jooq` and are not
committed. PostgreSQL driver versions are BOM-managed for generation and runtime.
Table/record bindings and POJOs are generated; unused Spring DAOs are disabled.
Flyway clean is disabled. Boot applies packaged Flyway migrations before startup
readiness. The jar needs neither code generation nor Testcontainers at runtime.
The current Flyway plugin emits a Gradle API deprecation warning; revisit before
upgrading to Gradle 10.

**This project has never been deployed.** Its migrations have been consolidated
into `V1__create_application.sql`; old local migration histories are incompatible.
Do not run the new baseline against an old database expecting an upgrade. Recreate
a disposable/local database deliberately, after preserving anything needed. Tests
and verification use disposable PostgreSQL; the user's existing database has not
been reset or migrated as part of this change.

## Identity and connections

- `app_user` is the local application identity. `login_identity` stores verified
  issuer/subject mappings; email is not an identity key.
- `service_connection` stores ownership, provider, opaque `external_account_id`, encrypted
  credentials, `authorization_generation` and refresh fencing. A user can connect multiple
  accounts; several users may link the same external account through separate connections.
  Uniqueness is `(user_id, provider, external_account_id)`.
  Providers are restricted by the PostgreSQL `service_provider` enum, currently
  `real_debrid`. jOOQ generates `ServiceProvider` from that type; application queries
  and response models use it directly. There is no separately maintained Kotlin enum.
  Add an implemented provider through a schema migration and regenerate bindings.
  Capabilities remain separate from provider identity.
- `debrid_connection` is the per-connection scan-state extension; non-inventory
  services will not need that extension.
- `debrid_entry` is private per-connection inventory. Source metadata is a **first-observed
  snapshot**: subsequent scans update presence only, preserving the original name, hash,
  size and provider timestamps as identification evidence. A completed scan removes
  disappeared entries; a later reappearance creates a new snapshot and association opportunity.
- `media` is canonical public metadata, unique by `(type, tmdb_id)`; currently only
  `movie` is supported. Queries expose it only through the requesting user's entries.
- `entry_identification` stores exactly one private, immutable accepted media association
  per entry, including model/prompt provenance and evidence. Its non-null `media_id`
  references the global catalog; there is no speculative multi-media junction table.
- `identification_observation` stores the latest processing observation for entries that
  have no accepted association. It is an API read model, never a retry queue. Accepted
  associations remove that observation. `identification_lease` only fences writes;
  neither table stores conversations, prompts or retry schedules.
- Spring Session owns its JDBC session tables. All generated entity IDs use
  PostgreSQL UUIDv7; inherited primary/foreign keys reuse their parent's ID.

Credentials use Tink AEAD with the configured JSON keyset. Real-Debrid access shares one
bounded refresh path with a database lease and compare-and-set protection.
Database writes use short transactions; provider/model calls happen outside them.
Lock order is service connection → debrid scan state → entry → identification lease.

## HTTP walkthrough

Start with the web UI. The obsolete IntelliJ HTTP walkthroughs have been removed.
The canonical contract is
[`openapi.json`](openapi.json), exported offline with `./gradlew :app:exportOpenApi`.
The current flow, through the UI's same-origin proxy, is:

1. Navigate to `/oauth2/authorization/google`, complete Google sign-in, and return
   through `/login/oauth2/code/google`. Spring creates the application session.
2. `GET /api/me` reads the signed-in application user. `GET /api/auth/csrf` returns
   the CSRF token and header name; fetch it after sign-in and keep session cookies.
3. `POST /api/connections/real-debrid/authorizations` returns 201 with `id`,
   `userCode`, `verificationUrl`, `expiresAt` and `interval`. Open the URL and approve
   the device in Real-Debrid. The user must perform this approval in their browser.
4. `POST /api/connections/real-debrid/authorizations/{id}/complete` returns 202
   with `Retry-After` while pending, then 200 with the linked connection. Respect
   polling intervals. Cancel an attempt with
   `DELETE /api/connections/real-debrid/authorizations/{id}`.
5. `GET /api/connections` lists owned connections. Linking an account does not
   change the signed-in application user or register another login identity.
6. `DELETE /api/connections/{id}` removes only an owned connection and its private
   inventory. `GET /api/connections/{id}/torrents?page=1&limit=100` previews a page.
7. `POST /api/sync` takes no body, starts all active owned connections and returns
   a run-ID receipt. `GET /api/sync/current` reads native Temporal status; concurrent
   manual starts return 409.
   `POST /api/sync/{runId}/cancel` cancels that specific run.
8. `GET /api/media` accepts `type=movie`, `sort=RECENT|TITLE`, `search`, `cursor`
   and `limit` (1–100). `/api/media/{id}/entries` accepts `cursor` and `limit`.
   Both return `{items, nextCursor}`; follow the cursor until it is null.
9. `POST /api/playback` accepts `{"entryId":"<owned entry UUID>"}` and returns a
   `streamUrl` for an expiring encrypted ticket. The external player follows that
   URL's redirect to the provider. `POST /logout` ends the application session.

Mutations require CSRF. Sessions and pending approvals survive process restarts.
`real_debrid_device_authorization` holds expiring approval attempts and completion receipts
for account linking; `login_identity` holds durable Google issuer/subject mappings.
Authorization completion writes the connection receipt and clears the lease atomically.
Pending polls release their lease; failed polls preserve the original error if cleanup also fails.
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

Each user's parent Workflow starts selected connection scans in bounded windows.
The parent allocates one database epoch shared by its children; each scan has its own
attempt marker, validates pagination and
requires all entries to be downloaded. It upserts entries idempotently, then deletes
missing rows only after successful full pagination. Cleanup closes write permission
inside a detached cancellation scope; cancellation remains cancellation.
Inventory must remain stable during pagination; equal totals cannot prove it did.
An unfinished torrent still rejects the scan; this preserves the current product rule.
All Real-Debrid REST and OAuth requests share process-local request-start pacing under
`app.real-debrid.request-interval` (300ms), with a bounded admission wait under
`app.real-debrid.request-wait-timeout` (5s). These are provider settings, not per-scanner
budgets. Multiple deployed replicas would need a deliberately coordinated rate budget.
Pacing does not add HTTP retries; Temporal owns scan retries. Ordinary token refresh
retains authorization generation; reauthorization invalidates both HTTP access and writes.

`POST /api/sync/{runId}/cancel` requests cancellation of that user's specified run
and returns 202; poll its current status to observe cancellation/cleanup. A run ID is
required so a stale browser action cannot cancel a replacement execution. Invoke
cancellation deliberately rather than as a background health check. Result retrieval is bounded to
five seconds. Application database sessions use a 30s statement timeout, 5s lock timeout
and 5s pool acquisition/connect limits through standard Hikari/pgJDBC configuration.

After **all selected scans finish and close successfully**, the parent starts private
per-connection identification children. They page unlinked entries, bound concurrent
Activities and use Temporal retries. Each failed/unresolved entry is attempted again
on the next requested sync. Accepted entries are skipped. Children can Continue-As-New
at a settled batch boundary without rescanning inventory or losing their cursor or totals.
Completed executions expose `result: {identified, unresolved, failed, skipped, removed}` on
`GET /api/sync/current`; running/failed/canceled executions have `result: null`.
These counts describe entries selected for identification in that sync, not the total
library size. Already accepted entries are not selected. A committed result recovered
after a lost Activity acknowledgment is counted once. Per-entry failures are recorded
through a short, retried Activity before the workflow counts them; inability to persist
that observation fails the workflow instead of pretending it completed normally.

Identification is required for every sync. It has no enable flag, activation profile or
nullable workflow policy. The application requires TMDB credentials and a Spring AI
`ChatModel` at startup; timing validation also runs at startup. Configure the TMDB key
in the private YAML shown above or set `TMDB_API_KEY`.

OpenAI Responses is the default provider, using `gpt-6-luna`, low reasoning effort,
low text verbosity and Standard processing. Supply `OPENAI_API_KEY` through the environment.
For local development, `application-local.yaml` also imports the ignored file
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

Spring AI owns the bounded tool loop. Fixed tools use `@Tool`/`@ToolParam`, with
`returnDirect` for terminal decisions; Spring generates their schemas and handles typed
conversion and result serialization. TMDB movie/TV/multi search and detail tools use
`FunctionToolCallback` with the OpenAPI-derived schemas. A small shared guard validates
arguments, checks the current attempt, and propagates provider failures/cancellation to
Temporal instead of feeding infrastructure errors back to the model.

`IdentificationChat` clones Spring's configured `ChatClient.Builder` per attempt, retaining
customizers and observations. It copies the native advisor configuration and supplies
an observed, policy-bounded tool manager. Tool state and conversation never cross attempts.
Limit-aborted turns are rejected even if a tool recorded a partial decision before the
limit was reached. The internal terminal tool arguments are `tmdbId`, `evidenceSummary` and optional
`videoResolution`; omit unknown resolution. There is no redundant media-type argument:
only a searched and inspected movie can be accepted. The prompt/tool contract is version 4.
A final typed tool call must select a searched movie, after a yearless search and
inspection of its details; otherwise no association is saved. Source-detail tools
are bound to the current owned entry and omit private download links. The original
source name is never normalized or matched with handwritten similarity thresholds.
A separate authoritative TMDB fetch supplies canonical metadata before the sole atomic
acceptance transaction. Existence/grounding checks cannot prove semantic correctness;
a weaker model can still select the wrong plausible searched work.

Gemini's whole-call timeout is bounded by `app.gemini.request-timeout` and must stay
below the identification heartbeat timeout. For the pinned Spring AI 2.1.0,
`spring.ai.retry.max-attempts: 0` means no *internal* retries (it maps to Spring's
`maxRetries`); Temporal owns retries. HTTP 408/429/5xx are transient; authentication
and other ordinary client rejections are permanent. Recheck this version-specific
property mapping when upgrading Spring AI. Native Spring AI exceptions do not retain
`Retry-After`; direct REST failures retain it when provided.

TMDB query values are encoded as values, including literal braces, plus signs and Unicode.
Responses retain unknown fields, but malformed object/result/identity/metadata shapes
are rejected rather than silently coerced into evidence or an empty successful search.

A retry starts the entire identification Activity afresh. Only transient request/database
failures retry; no conversation, parsed-title checkpoint or persistent retry schedule
is stored. Temporal history contains IDs, policies and safe failure categories rather
than prompts or provider bodies. Unresolved factual reasons are logged with entry IDs;
logs remain private. Generation, epoch, attempt, lease deadline and source snapshot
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
Detekt 2.0.0-alpha.6 is a prerelease built for the current Kotlin/Gradle/JDK generation;
its tool compiler stays at 2.4.10 independently of application Kotlin 2.4.21. Only the
requested Detekt bracing rule is enabled. IntelliJ reads the matching EditorConfig settings.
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

Generate local coverage reports with:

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

`identity` owns the application user. `connection` owns links to external service
accounts; connection summaries expose `externalAccountId` separately from the local
connection `id`. Provider-specific credentials, tokens and failures belong to
`provider.realdebrid`; `credentials` supplies shared encryption only, configured under
`app.credentials`. The encryption key can also be supplied as `CONNECTION_ENCRYPTION_KEY`.

`authorization` owns the Real-Debrid device-approval process for linking accounts to
an already authenticated app user. Spring Security's OAuth2 login and `AppOidcUserService`
establish the Google-backed application session. `AppPrincipal` carries the local
`userId` together with the OIDC principal; no Real-Debrid credentials are stored in it.
Disconnecting every service connection does not delete the app identity or sign-in session.
There is no Real-Debrid login or operator allowlist. This is not a general multi-provider
OAuth engine; a second provider should add its concrete protocol integration first.

A model tool records a decision; only the validated database transaction accepts a
media association. Temporal execution status describes orchestration completion and
does not guarantee that every entry was identified. Unsupported or ambiguous works remain
unresolved with an explanatory reason. Exhausted failures have a safe fixed explanation;
sanitized diagnostics remain in Temporal history and correlated logs. Provider error bodies
never enter the processing read model. These private outcomes are re-evaluated on a later
sync. The current public API exposes accepted media and copies, not an unlinked-entry endpoint.

The canonical media response exposes `backdropUrl`, matching `media.backdrop_url`;
poster artwork is a different concept. Neither the old schema column names nor old
workflow return contracts are maintained as compatibility layers in this predeployment
baseline. Existing local databases/history need deliberate recreation or isolation before
running the revised application; the user's database/history has not been reset here.
