# Vault target architecture

This document describes the target and the rules for changing it. It is not a claim that every step in the migration checklist is complete. The product is a private movie library. A person can connect services, import their inventory and watch status, find a movie and choose a playable copy. The catalog can improve for everyone without sharing private inventory.

## The example every design must explain

Alice saves Arrival on Simkl and later imports two releases. Bob imports a third release. One movie can have three identified copies. Alice sees two, Bob sees one. Alice's watch status never becomes Bob's. A planned film with no owned copy has metadata but no playback action. Removing a link removes that link's private data. The movie survives. A session expiring does not revoke a grant. A new grant invalidates old work and tickets even if the external account is unchanged.

## Facts, identity and time

| Fact | Key or scope | Owner and rule |
|---|---|---|
| User | Local UUID | Identity resolves a verified issuer and subject. Email is profile data. |
| Login identity | Issuer + subject | Identifies one user. It grants no playback rights. |
| Service | Stable service ID | One linkable integration. Discovery describes available operations. |
| Linked account | User + service + remote account ID | An owned grant. The same external account can be linked independently by different users. |
| Link attempt | Owner + attempt ID | Expiring operation. Pending holds encrypted state. Completed holds a receipt and no secret state. |
| Grant generation | Linked account + generation | Reapproval changes generation. Refresh rotates tokens within a generation. |
| Inventory item | Linked account + remote item ID | Membership is observed by scanning. Only eligible downloads become inventory. |
| Identification | Inventory item + decision version | A revisable decision assigning one movie. Store evidence separately from operational outcomes. |
| Movie | Local UUID | Catalog owns canonical descriptive fields and external references. |
| External ID | Namespace + normalized remote ID | At most one ID per source per movie. Contradictory IDs require resolution before merging. |
| Watch status | Linked account + movie | Latest imported planned, watched or dropped state. Not an event history. |
| Copy | Visible identified inventory item | Query result. One item may contain several files. |
| Library | User + optional account filter | Distinct movies reachable through visible copies. |
| Watchlist | User's linked Simkl account | Planned movies keyed by canonical movie ID. |
| Playback | Copy + live grant generation | Resolve on demand. The encrypted short-lived ticket carries a single expiry. |

An identity provider, a linkable service, a catalog namespace, an artwork source and a model are different roles. Simkl fills more than one role. Google sign-in, TMDB lookup and model selection do not need rows in linked_account. Keep wire terms such as connectionId at the HTTP boundary where useful. Inside a feature prefer linkedAccountId for the local ID and externalAccountId for the remote one. A title, a file name and a movie ID are never interchangeable.

## System shape

One Spring Boot application, PostgreSQL and durable Temporal work. API and worker roles can scale separately. Use packages for related changes and Gradle boundaries where they enforce a dependency rule. Do not create a process, table or Gradle module per noun.

~~~mermaid
flowchart LR
  UI --> Identity
  UI --> Accounts
  UI --> Queries
  UI --> Playback
  Accounts --> Grants
  Grants --> Import
  Import --> Inventory
  Import --> WatchStatus
  Inventory --> Identification
  Identification --> Catalog
  WatchStatus --> Catalog
  Queries --> Inventory
  Queries --> WatchStatus
  Queries --> Catalog
  Playback --> Inventory
  Playback --> Grants
~~~

| Boundary | Owns | Must not own |
|---|---|---|
| identity | OIDC, verified principal, session, CSRF, user profile | Service grants |
| accounts | Service discovery, link attempts, reconnect, revoke, refresh, authorization | File selection, AI, watch queries |
| inventory | Page validation, publication, stale cleanup | Interpretation of a movie |
| identification | Evidence, model tools, decision, acceptance | Direct provider credentials |
| catalog | External IDs, field precedence, merge conflicts | Ownership |
| library | Movie cards, copy picker, visibility and watch filters | Provider writes |
| watchlist | Watch refresh and local planned-item queries | Login identity or playback permission |
| playback | Live copy check, file choice, issue and redemption | Long-lived download storage |
| sync | Workflow commands, status, history, activities, maintenance | Direct I/O in workflow implementations |
| integrations | Vendor wire protocols, authentication quirks, validation, error translation | Generic business decisions |
| app | Composition, HTTP advice, configuration and runtime roles | SQL or application rules |

Use packages such as accounts/linking, accounts/credentials, inventory/scan, identification/evidence, identification/inference, watchlist/refresh, watchlist/query, sync/workflows and sync/activities when files change together. A controller belongs with its feature. A repository belongs with its reads or writes. A concrete vendor binding can live in app when neither the feature nor the client should depend on the other. Avoid a second global controllers/services/repositories hierarchy. Shared primitives need a named responsibility such as HTTP, time or encryption.

## Service discovery and dispatch

Separate three questions. Which operations are installed for this service? Is the requested account owned and authorized? Is this particular copy available now? An affirmative answer to the first never proves either of the others.

Each consuming feature defines a small operation. Inventory needs pages, identification needs sanitized evidence, playback needs a resolved stream, and watch import needs changes and authoritative membership. The adapter translates a remote protocol. Index implementations by service and reject duplicate registrations. Keep ordinary cancellation and polling ownership in accounts. Resolve the attempt once by owner before dispatch. Reconnect checks the intended target and generation on completion. Add-account may create another link. Keep RD's intermediate checkpoints and Simkl's OAuth polling details private.

A saved link and an installed service answer different questions. The Accounts page lists every owned link, including a link whose service is no longer configured. Keep that link locally removable, suppress reconnect until configuration returns, and explain that the owner may need to revoke access on the provider's website. A missing installation setting produces a provider-not-configured problem on remote operations. It must never mark credentials as rejected. Local watchlist reads remain independent of the remote service.

Use advertised cardinality for new links and capabilities for actions. Inventory support alone permits browsing. It never implies playback or copying a stream URL. The backend enforces these rules again when the operation runs.

Derive public discovery from configured operations. Evidence is internal. An inventory import that requires evidence must have that binding. Watchlist support requires a configured watch importer. An outage affects freshness, not installation. Unknown services fail closed. The UI uses advertised support, never hard-coded service names as a substitute for authorization. Test a second inventory adapter with no playback. No library SQL should change.

## Read paths

| Action | Query | Cost and correctness boundary |
|---|---|---|
| Accounts | Public service descriptions plus private account summaries | No secret columns in response or summary query. Last inventory scan and last watch refresh have different meanings. |
| Library | Owner-scoped visible copies joined to identification, grouped by movie | Apply inventory filters before recency. Watched is independent of those filters. Absence of a watch record means no known watched state. |
| Movie details | Same projection restricted to one owned movie | A catalog row alone must not grant access. |
| Copies | Owned and identified inventory for one movie | Seek by size descending then ID ascending. Include supplying account. Fetch no download links. |
| Watchlist | Planned state plus catalog and owned availability | Display committed data without blocking on remote reconciliation. Indicate pending, stale and unavailable states separately. |
| Current sync | Owned account and run | Describe a known run. Keep it separate from history and avoid scanning accounts when the target is known. |
| Sync history | Temporal visibility | Use the continuation for exactly the page returned. Never insert extra records while retaining an upstream token. |
| Playback | Visible membership and live generation | Check ownership before remote calls and activity again before issue and at redemption. Never log the ticket. |

Build and runtime use the same migration files in separate PostgreSQL instances. Gradle starts a disposable Compose service for schema generation. Spring Boot migrates the application database at runtime. The [build instructions](../README.md#build-and-schema) document the defaults and the explicit build database override.

Use jOOQ for projections, joins, conflict writes and locks. Compose the visibility predicate once. Keep caller-specific owner and generation predicates explicit. An identification candidate need not be identified yet. A playable item must be. Read only needed columns under row locks. Keep generated records inside persistence operations. Use local projections instead of a second ORM or a generic repository superclass. Page with the same expressions used by the database for ordering. A stable ID breaks ties. Keysets alone cannot freeze mutable sorting across requests.

### Query and transaction boundaries

Library lists and copy pages use a read-only repeatable-read transaction. Validating selected accounts, resolving a title anchor and fetching rows see one snapshot. Watchlist pages apply the same rule to account state, planned movies and owned availability. Each HTTP request takes its own snapshot. A later page can see a newer scan. Single-statement detail and playback queries retain their own ownership filters.

Keep the transaction on the operation that publishes the result. Reconnect target locks, watchlist publication locks and current TMDB movie locks require an existing transaction. Device polling, model inference, artwork downloads and watchlist requests run outside those transactions. Use statement time for a common polling schedule and the PostgreSQL wall clock for lease expiry checks during writes.

Identification locks the grant and completed scan in shared mode, then locks the individual entry exclusively. Workers on different copies can proceed together. A grant replacement or new publication waits for the existing writes. Consuming the matching unexpired lease is the final write for both accepted and unresolved results. A missing or expired lease rolls back that transaction, including catalog changes.

## Write protocols

1. **Authorization.** Claim an unexpired attempt, verify owner and expected service, poll outside the transaction, publish the link and receipt together. A late claimant must not mutate a new grant. Refresh uses compare-and-set on the observed credentials and lease. Rejection is distinct from a transient upstream failure.
2. **Inventory.** Pin the account and grant generation. Count every provider row, reject duplicate IDs and inconsistent pagination, and stage downloaded copies only. Publish the full membership of one account in a single transaction after the final page. Identification runs separately. See section 06.
3. **Identification.** Pin model, policy and prompt versions per run. Reject unsuitable names conservatively. A reuse shortcut must preserve provenance and reject contradictory matches. Prefer owner-scoped reuse unless global use has explicit approval and trust rules. A yearless search and inspection of a returned movie precede a positive model decision. TV results remain evidence only. Validate tool inputs, bound calls and project only needed source facts. Verify lease, source snapshot, epoch and generation at write time. Never count a retry twice.
4. **Catalog.** Normalize IDs, reject contradictory evidence, acquire locks deterministically and resolve candidate rows. Merge complementary assertions only. Preserve stronger metadata, compatible watch facts and source versions. On conflict leave both movies intact. Prefer TMDB for title and core fields. Keep independent enrichment. No implicit last-writer-wins for identity. Lock ordering applies across a transaction, including batches.
5. **Watch status.** Fetch changes outside the transaction. A delta does not prove absence. Only a complete validated membership snapshot permits deletion. Malformed snapshots leave the previous cursor and rows intact. A valid snapshot with conflicting identities can update unambiguous rows while withholding removals and cursor advancement. Fence publication by account generation and previous revision. Commit statuses and cursor together. Enrich catalog independently. Target refresh after linking and on demand with bounded freshness. Avoid account-wide synchronization during GET.
6. **Playback.** Maintain order when pairing remote selected files with links. Check cardinality first. Choose the largest eligible video, validate the response, and issue a short-lived ticket. Reject an overlong or expired ticket. Return an uncached redirect only after the generation and copy are checked again.

## Kotlin, state and transformations

Translate protocol spelling at the adapter. Keep one stable stored representation of watch state. Derive public flags from the relevant fact. Use sealed alternatives for pending instructions versus completed receipts and match versus decline. A stale operation can be skipped without a model decision. An orchestration can complete despite failed items. Do not merge those distinct outcomes. Store only actual observation states. Derive interrupted and never-attempted from evidence at read time.

Use Kotlin constructors, named factories and immutable values. Use lists for ordered correspondence, sets for membership, duplicate-rejecting maps for dispatch. Keep deterministic iteration inside workflows. A sync summary is an additive value with an empty identity. Test identity and associativity, but remember addition is not idempotent. Metadata merges are order-sensitive. No generic functional framework is needed. Use a library where it eliminates real coordination or validation code. Never expose credentials through generated string output.

## Operational contracts and acceptance

Use database time for leases, the injected clock for application expiry, and workflow time for deterministic decisions. Keep remote calls outside transactions. Bound model and HTTP timeouts below heartbeat and activity deadlines. Classify retries once at the activity boundary. Keep provider-specific failures out of public responses and Temporal histories. Keep credentials, signed links, filenames and free-form model explanations out of metric labels. Measure provider calls, refresh age, DB lock waits, history pagination, queue delay and cost per verified match. Compare query plans before adding caches or indexes. Per-process pacing is not a fleet quota.

A change is complete when the relevant checks pass on an isolated database. Exercise two owners, multiple links, a reconnect during a poll, a disappearing and returning item, a stale purge racing a scan, invalid watch snapshots, conflicting IDs, TV/movie numeric collisions, a late visibility page, and expiry at the exact deadline. Verify serialized workflow commands and generated HTTP clients when contracts change. Do not silently wipe a local database to make an incompatible migration pass. Retire obsolete code only after moving its coverage to the production route.

## Implementation map and review order

### Bottom-up module dependencies

The system diagram above follows product behavior. This table follows the production Gradle declarations. Read each row as “this module needs these earlier modules”. Each dependency appears before its consumers. Independent modules can build in parallel. Short names refer to the last segment of each path.

An `api` dependency also reaches consumers on their compile classpath. An `implementation` dependency is available inside the declaring module and at runtime. This distinction helps spot accidental coupling when a public signature exposes a generated type. The table lists direct edges only.

| Module | Exposed via api | Used via implementation |
| --- | --- | --- |
| [`platform/infrastructure`](../platform/infrastructure/build.gradle.kts) | — | — |
| [`platform/persistence`](../platform/persistence/build.gradle.kts) | — | — |
| [`features/identity`](../features/identity/build.gradle.kts) | — | `persistence` |
| [`features/connections`](../features/connections/build.gradle.kts) | `persistence` | `infrastructure`, `identity` |
| [`connectors/real-debrid`](../connectors/real-debrid/build.gradle.kts) | `infrastructure` | `persistence`, `connections` |
| [`features/inventory`](../features/inventory/build.gradle.kts) | `connections` | `persistence` |
| [`features/catalog`](../features/catalog/build.gradle.kts) | — | `persistence` |
| [`connectors/tmdb`](../connectors/tmdb/build.gradle.kts) | — | `infrastructure` |
| [`features/identification`](../features/identification/build.gradle.kts) | `infrastructure`, `inventory` | `tmdb`, `catalog`, `persistence`, `connections` |
| [`features/sync`](../features/sync/build.gradle.kts) | `infrastructure`, `inventory`, `identification` | `identity`, `connections` |
| [`features/library`](../features/library/build.gradle.kts) | — | `infrastructure`, `persistence`, `inventory`, `identity` |
| [`features/playback`](../features/playback/build.gradle.kts) | — | `infrastructure`, `persistence`, `inventory`, `identity`, `connections` |
| [`connectors/simkl`](../connectors/simkl/build.gradle.kts) | `infrastructure` | — |
| [`features/watchlist`](../features/watchlist/build.gradle.kts) | — | `library`, `catalog`, `infrastructure`, `persistence`, `simkl`, `identity`, `connections` |
| [`app`](../app/build.gradle.kts) | — | All 14 modules above |

Connections exposes persistence because its public contracts use the generated ServiceProvider enum. Inventory exposes connections for account types. Identification exposes inventory for scan scope. Sync exposes inventory and identification for workflow contracts. Persistence remains reachable transitively. Architecture tests guard against using jOOQ in controllers or sync even when Gradle can resolve it.

App assembles the Temporal starter. Sync compiles against the SDK and worker annotations and loads Kotlin method reference support at runtime. Workflows schedule activities. Activities use the platform failure contract. Identification classifies model errors, applying provider rules before the Spring AI fallback. This keeps model SDK imports out of orchestration.

App tests consume identification fixtures, which use inventory fixtures internally. Sync tests need neither fixture project.

**How the pieces run together.** Gradle migrates the temporary build database and generates the jOOQ types in persistence. At runtime Spring assembles the features in app. For example, inventory defines `ProviderInventorySource`. The app's `RealDebridInventorySource` implements it using the Real-Debrid connector. The scanner can request a page without importing that connector. The connector supplies torrent data, the adapter translates it, and inventory owns publication.

**How to review a module.** Begin with the row above, then identify its callers, data ownership and package layout. Trace one successful call and one failure across the boundary. End with what changed, what proves it and what still needs a decision.

### Directory walkthrough

Paths are relative to the backend. In IntelliJ use Navigate → Class or Navigate → File for each entry point.

| Start here | Follow the call | What to review |
|---|---|---|
| 01 · `platform/infrastructure` | `crypto` → `http` → `concurrency` → `web` | Require an explicit encryption context. Check outbound timeouts, rate limits and retry signals. Cleanup preserves the original failure. Web types describe response shape only. |
| 02 · `platform/persistence` | Migrations → generated jOOQ schema → `DatabaseClock` | Review constraints and use of database wall time for leases. Feature modules own their write operations. |
| 03 · `features/identity` | `SecurityConfiguration` → `AppOidcUserService` → `UserRepository` → `AppPrincipal` | Which user owns this session? Follow the principal into the connection endpoints. |
| 04 · `features/connections` | `ConnectionAuthorizationController` → `ConnectionAuthorizationService` → provider handler | Resolve the owner and provider before requesting a code. Capture the target grant, verify it when saving the attempt, then lock and verify it again before rotating credentials. |
| 05 · `connectors/real-debrid` | `DeviceAuthorizationService` → `RealDebridAccess` → `RealDebridClient` | Follow device approval through the OAuth client. Follow inventory and playback through account access and the REST client. Connections supplies the account and ownership checks. |
| 06 · `features/inventory` | `InventoryScanner` → `ScanProgress` → `InventoryScanRepository` → `InventoryPublication` | Follow one downloaded and one unfinished copy through staging. Check publication, visibility and cleanup separately. |
| 07 · `features/catalog` | `MovieCatalog` → movie, references, metadata versions, watch associations | Lock external IDs in stable order. Reject ambiguous bridges before mutating either movie. In Simkl lists, defer the conflicting items and retain the cursor. |
| 08 · `connectors/tmdb` | `TmdbClient`, `TmdbMovie` | TMDB metadata and optional Simkl artwork. Identification combines their results after checking the exact TMDB ID in the catalog. |
| 09 · `features/identification` | `EntryIdentifier` → tools or owner-scoped reuse → `IdentificationRepository` | Two distinct movie IDs mean a cache miss. Only original decisions supply evidence. Reused decisions inherit model and prompt, never resolution. An entry lease and current version guard both write paths. |
| 10 · `features/sync` | `SyncService` → `ConnectionSyncWorkflowImpl` → scan then identification | One workflow per owner and account. Multiple requests can coalesce into another pass. A request for several accounts can partially start. Track run IDs independently. |
| 11 · `features/library` | `LibraryQueries` → shared movie projection and separate copy page | Restrict the owner before aggregation. Detail limits membership to one movie. The title cursor uses PostgreSQL's own ordering key. |
| 12 · `features/playback` | `PlaybackService` → `PlaybackSource` → ticket → redemption | Recheck private visibility and generation. Use one expiry for the ticket and response. |
| 13 · `connectors/simkl` | authorization/`SimklOAuthClient`, account/`SimklAccountClient`, sync/`SimklSyncClient`, catalog/`SimklCatalogClient` | Distinguish device approval from membership and activity responses. Follow missing and empty data into watchlist reconciliation. |
| 14 · `features/watchlist` | `WatchlistReader` (query), `SimklRefreshCoordinator` (sync), `SimklMovieEnrichment` (details) | Concurrent callers join one in-flight operation per user in the application process. Database generation and cursor checks protect across replicas. An empty authoritative list and an unparseable body have opposite effects. |
| 15 · `app` | `InstalledServices` → feature interfaces → `integrations/realdebrid` → connector | Inventory eligibility and discovery use the same installed sources. The app supplies the binding. Each router rejects duplicate services. A watch provider must be configured to be advertised. |

### Ownership of shared types

- Connections owns `AuthorizedAccount`. Its owner, linked account and authorization generation identify the exact grant a worker expects. The adapter checks current authorization before using it.
- Inventory and playback each define the data they consume. The app maps Real-Debrid responses into these contracts. The connector retains the raw provider statuses.
- Library owns `WatchStatus`. The watchlist translates Simkl's completed status into watched. Movie details supply the current user’s copies.
- Catalog distinguishes the source contributing metadata from the namespace of each identifier. A Simkl response can provide a TMDB ID. A slug locates a web page and cannot establish identity.

### Package layout inside a module

Use `platform/infrastructure` as an example of grouping by responsibility. Its `crypto`, `http`, `concurrency` and `web` packages each answer a distinct question. Choose names from the module's own vocabulary. Keep a small cohesive feature flat. Split a package when its files change for different reasons or have different callers. Keep related tests in matching packages.

For connections, review device authorization separately from durable account access and provider discovery. For inventory, keep shared SQL predicates under `inventory/persistence`. In app, keep Real-Debrid adapters under `integrations/realdebrid`. Before moving types, check visibility, Spring discovery, architecture rules and serialized names. Introduce a Gradle module only when a separate dependency boundary earns its cost.

### Naming and ownership

- Use `Exception` for thrown application errors and `Failure` for values describing outcomes. Preserve names defined by external libraries and protocols.
- Spring configuration holders use `Properties`. Spring bean declarations use `Configuration`. `ScanPolicy` and `IdentificationPolicy` also travel with workflow requests, so their names reflect the rules captured for that run.
- Use `require` for preconditions, `is` or `has` for predicates and `OrNull` for parsers that accept invalid input by returning null. Name files for the operation or concept they contain.
- Inventory owns `publishedEntries(ownerId)`, which joins accounts to the last complete inventory. Identification selection adds the grant, scan and decision policy. Library, playback and same-owner reuse share `identifiedCopies(ownerId)`, which also requires an accepted identification.

### Infrastructure contracts

- `UpstreamServiceException` carries a public-safe message for HTTP 502 responses. A connector must opt in to Temporal retries for a transient provider exception. HTTP status exceptions retain their own retry rules. Reauthorization requires user action.
- Spring creates one `EncryptedJson` instance. Each feature defines stable encryption contexts. Provider credentials bind to the user and external account. Approval checkpoints bind to the user and attempt ID. Playback uses a purpose-specific context so the server can open a ticket before it knows the owner. Changes to context strings require re-encryption or reauthorization.
- One Resilience4j registry per process binds to Micrometer once. The Real-Debrid OAuth and REST clients share a named budget. Authenticated Simkl calls have their own budget. The public Simkl client does not consume it. The connector settings own timing and validation. Multiple replicas would each have an independent budget.
- `CursorPage` describes the wire response. Media queries fetch one extra row, derive a typed position from the last returned row and encode it once. Sync forwards Temporal's continuation token. Clients treat both as opaque.

### Working with these boundaries

**Adding an inventory service.** Add an enum value in a new migration, regenerate jOOQ and implement authorization and refresh in the connector. Register page and evidence adapters at composition. Add playback only if the service supplies playable files. Supply display information and a logo. Check API discovery, the account picker, scan selection, credential renewal, unsupported playback, disconnect and reconnect. Today's inventory page still assumes torrent-shaped evidence. A genuinely different protocol should introduce a mapped input at that boundary rather than fabricating a hash.

**Changing identification.** Change the decision version when old acceptances need reconsideration. A prompt change alone records provenance but does not force reprocessing. Changes to metadata enrichment have a separate version. Check the same-owner evidence query and verify that conflicting sources cause a fresh decision. Cross-user reuse would require a separate trust and correction policy.

**Changing persistence.** V11 adds reconnect targets and match origin. Existing shortcut matches are marked by the previous fixed evidence text. Historical provenance cannot be reconstructed from that text. No existing personal database was inspected for duplicates or migrated during development. Test against a disposable PostgreSQL schema. Reconnect requires a fresh approval if the target generation changes. A deleted account cascades its targeted attempts.

### Eight phases of the refactor

Use this table to review each boundary. The choices below apply to the current providers.

| Phase | What to follow in the code | How to judge the result |
| --- | --- | --- |
| 1. Persistence boundaries | Follow a linked account from a jOOQ query into a connector. | Repositories return only the fields the operation needs. A connector cannot save or mutate a database record. |
| 2. Account ownership | Follow an app user linking a Real-Debrid account. | The user owns the account, the provider identifies the service, and a capability describes an operation such as listing inventory. Each has one meaning. |
| 3. Account cardinality | Link two Real-Debrid accounts and one Simkl account. | A second distinct Simkl account is rejected. Reconnecting the same one preserves its ID. |
| 4. Watchlist refresh | Follow a Simkl change through a background job into the local watchlist. | A GET reads the last successful snapshot even during an outage. The user can distinguish an initial sync from an empty list. |
| 5. Public contracts | Trace the same account ID through the HTTP request, Temporal workflow and React client. | Names have the same meaning at each boundary. Update the API description and callers together. |
| 6. Catalog consistency | Have two identification workers resolve the same movie concurrently. | One canonical movie survives, conflicting external IDs are rejected and expired workers cannot publish. |
| 7. Module boundaries | Follow a feature's dependencies from its Gradle file to the app. | Features own queries and business rules. Persistence owns migrations, generated bindings and the database clock. The app supplies runtime integrations. |
| 8. Verification | Start with an empty database and follow a complete sync. | Migrations, generation, tests, style checks and API export work from the documented setup. |

### Identity and the current user

Read the [identity module](../features/identity/src/main/kotlin/vault/medialibrary/identity) from storage to HTTP.

1. **Persistence.** The database assigns an app user ID. A unique issuer and subject pair in `login_identity` resolves to that ID. The email on the identity records the provider claim. The profile in `app_user` supplies the current email and display name for the UI.
2. **Local types.** `LoginIdentity` groups the stable key. `AppUser` contains the profile returned by `GET /api/me`. `UserRepository.recordSignIn` skips writes when the claims and profile match. During concurrent first sign-ins the unique constraint chooses the owner and each losing transaction removes only its own candidate. Changes to the email preserve the owner.
3. **Security.** Spring Security validates the ID token and processes UserInfo. `security/AppOidcUserService` takes issuer and subject from the ID token. The selected email must have a matching verification claim. A verification flag from UserInfo cannot authorize a different address. Provider calls finish before the local transaction starts.
4. **Session.** `AppPrincipal` retains the Spring OIDC principal and local ID. Its name is the local UUID. The app supplies Spring Session JDBC. Spring Security stores the expected CSRF token in the session using its default repository.
5. **HTTP.** `web/AuthController` serves the CSRF bootstrap token. `web/IdentityController` reads the current profile from PostgreSQL. Downstream controllers receive the authenticated principal. For example, `ConnectionController` uses its user ID to list only that user's linked accounts. No provider grant is required for sign-in.

Use `UserIdentityTests` for the database protocol, `OidcSignInTests` for the claims boundary and `MultipleConnectionTests` for user isolation. The claims tests supply synthetic tokens after the token verification step. They do not exercise a browser redirect or validate a real provider signature.

### Linked accounts from storage to HTTP

The [connections module](../features/connections/src/main/kotlin/vault/medialibrary/connection) imports the principal from identity, the generated schema from persistence and shared HTTP response types from infrastructure. Identity can authenticate a user with zero linked accounts.

| Read in order | Responsibility | Follow into |
| --- | --- | --- |
| `provider/ServiceCatalog.kt` | Lists capabilities and defines account limits. The app discovers installed adapters. | `InstalledServices`, `provider/ProviderIndex.kt` and `web/ProviderController.kt` |
| `LinkedAccountRepository.kt` | Reads owned accounts, rotates credentials, protects refresh leases and deletes the expected grant. | `AccountAccess.kt` checks ownership and the requested grant generation before invoking a capability. |
| `authorization/AccountAuthorizationRepository.kt` | Stores short-lived approvals, poll leases and completion receipts in one table across providers. | The maintenance activity purges expired attempts once per run. |
| `authorization/ConnectionAuthorizationService.kt` | Checks add versus reconnect and routes a user-owned attempt to its provider. | `ProviderAuthorizationHandler` is implemented by Real-Debrid and Simkl. |
| `AccountDisconnectionService.kt` | Checks ownership, invokes the provider's revoker when available and deletes the same grant generation. | Simkl revokes remotely. Real-Debrid currently disconnects locally. |
| `web/` | Exposes provider discovery, approval and linked account endpoints. | The authenticated principal determines the owner on every private route. |

**Reconnect during disconnect.** The service reads the owned grant, then calls the provider without holding a database transaction. If another approval replaces that grant before deletion, the generation check prevents the stale delete. The caller receives the existing 404 for the disappeared grant. This protects the local row. PostgreSQL cannot roll back a provider's remote revocation.

### Choosing an account representation

- Use `Connection` for the HTTP summary. Only list and detail views need display fields and the inventory sync timestamp.
- Use `ownedIds` for sync history and `requireOwned` for a single ownership check. Use `hasAccount` for the single-account limit. These queries omit credentials.
- Use `AuthorizedAccount` when work must apply to a particular grant. Reconnecting rotates its generation, so an older attempt cannot replace a newer grant.
- Use `LinkedAccount` inside operations that require the encrypted credentials. Keep it out of public responses and workflow payloads.

### Account policy and watchlist lifecycle

An app user signs in through OIDC. A linked account represents that user's grant to one external service. A capability says what that service does. Cardinality says how many grants the same user may hold for it. Each user can link multiple inventory accounts and at most one watchlist account in total. Simkl is the sole watchlist provider. Two users still have separate grants and independently scoped watch status.

The UI reads `accountCardinality` from provider discovery. Starting a second link returns HTTP 409. Explicit reconnect checks ownership, the original account and grant generation. Migration V12 enforces the limit across concurrent approvals. Resolve any existing duplicates with the owner before migration. No automatic deletion or replacement is safe.

| Event | Operation | Visible result |
| --- | --- | --- |
| Successful interactive login | Queue a freshness check using the authenticated principal | Login completes independently |
| Simkl grant committed | Queue an immediate refresh | A first import displays a syncing state |
| Enter Library or Watchlist, or return to the tab | POST /api/watchlist/refresh | Render saved data while the request completes |
| Choose Refresh watchlist | Same POST with force=true | Bypass freshness, respect provider backoff, retain current results |
| Search, sort or paginate | GET /api/watchlist | Local data only. No credential refresh or remote reconciliation |
| Missing or stale details on loaded cards | POST /api/watchlist/details with up to 36 IDs | Resolve eligible canonical movie IDs for this user's planned movies |

The synchronous operation checks movie activity and requests only the changes and membership required by section 13. The coordinator runs it on Spring's application executor. Clients can await the completion stage. Login and linking need no wait. A successful check records lastCheckedAt even when no movies changed. A missing response fails the check. A null lastCheckedAt means no completed check since initialization or checkpoint reset. Simkl activity timestamps can legitimately be null. A successful empty import is an empty list. Transient failures leave the last committed snapshot readable. Reauthorization hides the watchlist until access returns.

The automatic interval defaults to 15 minutes. No recurring timer runs for inactive users. In-flight deduplication and rate-limit backoff are per process. The database separately checks grant generation and the previously observed sync cursor before publication. Restarting a process can drop a pending refresh. The next visible trigger checks freshness again. Temporal continues to own durable inventory and identification jobs.

### Remaining decisions

- Before enabling another watchlist provider, extend the database uniqueness rule across all eligible providers and define how a user switches providers. V12 covers Simkl only.
- The public API and Temporal messages use connectionId to identify the linked account. Keep that meaning consistent across generated clients and workflow payloads. The database uses account_id. Avoid a second wire alias.
- A catalog conflict defers the affected movie. A persistent conflict can keep a Simkl cursor from advancing. There is no review queue. Concurrent batches may contend across movies. Measure transaction retries and query plans before introducing new indexes.
- Neither owner-scoped reuse nor a hash establishes that every file in a pack is the same movie. Multi-title assignment would change the one-decision-per-item rule and needs a file-level product design.

## 05 · Real-Debrid

[Connector sources](../connectors/real-debrid/src/main/kotlin/vault/medialibrary/realdebrid) have three responsibilities.

- **Provider protocol** in `client/`. `RealDebridOAuthClient` requests device codes, polls for client credentials and exchanges codes or refresh tokens. `RealDebridClient` validates the profile, torrents and playback data returned through `RealDebridApi`. Both clients share one request budget. The client package has no account or database dependencies.
- **Device approval** in `authorization/`. `DeviceAuthorizationService` implements the connections handler. `DeviceAuthorizationRepository` maps shared attempts into pending, claimed and completed work. The state codec protects provider checkpoints so a later poll can resume. Completion verifies the external account before saving the grant.
- **Account access** in `RealDebridAccess`. App adapters pass a resolved linked account and an operation. A valid token is tried once. Expiry or a 401 permits one refresh. A competing request can reuse rotated credentials only for the same approved grant. A refresh rejection (400, 401, 403) or a second token rejection requires reconnecting. A 403 while polling for device credentials means approval is still pending. Temporary failures such as 429 and 503 leave the grant eligible for a later attempt.

The persistence module supplies the generated provider enum. Connections owns the refresh claim, which checks the owner, grant generation, ciphertext, reauthorization flag and lease in one update. The connector performs the network request outside that update. App identity remains with the session and connections layers.

## 06 · Inventory

[Inventory sources](../features/inventory/src/main/kotlin/vault/medialibrary/inventory) define what can be listed. The app adapts Real-Debrid into that contract. The sync workflow supplies a scan number (epoch) and retries with a higher attempt number. Each linked account publishes independently.

1. **Read pages.** `scan/InventoryScanner` fetches outside database transactions. `ScanProgress` checks totals and page boundaries before filtering. It keeps source IDs in memory for duplicate detection, including skipped rows. Full metadata stays page-sized in memory.
2. **Stage downloaded copies.** `persistence/InventoryScanRepository` locks the linked account before its sync row and verifies the grant, scan, attempt and deadline. The current writer owns that account's rows in `inventory_scan_item`. A newer attempt or scan discards previous staging under the same locks. Closing an obsolete scope cannot clear newer work.
3. **Publish.** In one transaction, `InventoryPublication` merges staged copies into `inventory_entry`, preserving existing IDs, original metadata and identifications. The affected count must match the downloaded count. Entries still at the previous epoch are removals. The transaction clears staging and advances `completed_epoch` only if the lease remains valid. A failed transaction rolls back all of these writes. A confirmed empty scan publishes an empty account.
4. **Read and maintain.** `publishedEntries(ownerId)` matches an entry's epoch to the account's completed epoch exactly. Reappearing copies stay hidden until commit. `InventoryCleanup` skips locked rows and accounts with open scans so pending returns can keep their IDs. Purged copies must be identified again if they later return.

V18 stores the removal count on the locked inventory sync row in the publication transaction. A retry after a lost activity acknowledgement returns the same count without fetching pages again. The next epoch resets it. The count measures copies removed from published inventory, independent of later physical deletion. Pre-V18 counts cannot be reconstructed and default to zero.

Migration V13 removes the obsolete per-entry attempt marker. On an existing development database, a pre-V13 interrupted scan may have overwritten old sightings. The next successful full scan establishes a fresh snapshot. No database migration can reconstruct missing historical sightings from the old marker alone.

## 07 · Movie catalog

The library and watchlist share one movie record. Private inventory and watch status refer to that record. A movie survives the removal of its last private reference. A catalog match alone grants no access to a copy.

1. Identification and watchlist each submit a MovieContribution. The catalog depends on platform persistence. It makes no provider requests.
2. A local UUID identifies the movie. Exact TMDB movie, IMDb title or Simkl movie IDs can link records. A numeric match across namespaces, a title, a year or a slug cannot. Future series need their own identity scope.
3. MovieIdentityRepository locks identifiers in stable order and checks every candidate before a merge. A bridge between two distinct TMDB IDs is ambiguous even when IMDb agrees. Preserve both movies and their associations. Valid merges move identifications and retain compatible account histories.
4. Watch status belongs to a linked account. Different accounts can disagree. Within one account, adding to a list and watching are different events. Neither timestamp establishes a revision order for all statuses. Defer incompatible histories until evidence changes.
5. MovieMetadataRepository retains normalized fields per source in media_metadata_sync. V14 gives pre-existing fields a legacy fallback. Resolve each field from TMDB, Simkl details, Simkl list, then legacy. Missing values preserve known data. The media row contains the resolved result for reads.
6. A Simkl batch defers rows with repeated or contradictory IDs. Valid statuses can still update. Record the check time for throttling, retain the cursor and skip removals until a clean refresh. Database errors still roll back the transaction.

A repeat Simkl list import checks the locked movies in one batch. Reuse a row only if every supplied identifier maps to the same movie and the slug, schema version and effective list fields need no change. A changed or missing identifier still goes through reconciliation. Detail refreshes record freshness even when the fields stay the same.

A manual watch-status change goes to Simkl first. The local publication locks the linked account, verifies its authorization generation and rotates the revision without advancing the import cursor. A refresh that read an older revision cannot overwrite the change. A remote write and the local publication do not form one transaction. Refresh reconciles the two after failures.

## 08 · TMDB and supplemental artwork

TMDB supplies search evidence, details and cast. The app composes independent TMDB and Simkl clients in [media integrations](../app/src/main/kotlin/vault/medialibrary/integrations/media). Exact external identifiers can resolve a movie even when it has no owned copies. Only public enrichment is cached across owners. The detail query reads copies and status in an owner-scoped repeatable-read snapshot.

After an independent model decision, acceptIfCurrent checks the entry lease and the exact TMDB movie ID. A matching TMDB source snapshot must meet the requested metadata version and contain a title plus a backdrop. A catalog hit preserves the current evidence and resolution. The existing owner-scoped hash shortcut is independent. Filenames, search text and numeric TV or person IDs cannot qualify a movie for catalog reuse.

A miss ends the lookup transaction before fetching details and artwork. Acceptance rechecks the lease and commits the contribution and identification together. Missing optional data can be filled on later enrichment. An absent trailer alone never causes a refresh. There is no time-based expiration or background retry for artwork. Concurrent misses may each fetch remote details.

Artwork preference is English TMDB, neutral TMDB, default TMDB, then other available artwork. Trailer selection favors official YouTube trailers and then English. A malformed optional asset does not prevent acceptance. Invalid identity and missing movie title remain fatal.

### Follow-up · Reduce duplicate TMDB detail requests

Compare separate inspection and enrichment with an attempt-local cache keyed by TMDB movie ID. The [TMDB append mechanism](https://developer.themoviedb.org/docs/append-to-response) can include credits, alternate titles, release dates, images and videos together. Measure payload size and latency for rejected candidates and catalog hits as well as accepted movies. Avoid sending artwork to the model. Preserve independent evidence checks, retry isolation and catalog freshness.

## 09 · Identification

Each published inventory item can have at most one accepted movie. Inventory keeps its first-seen name, size and hash. Preserve those values across ordinary scans. The entry ID defines the lifetime of a decision. A purged item that is later imported as a new entry starts fresh.

1. **Select work.** IdentificationQueries excludes accepted and unresolved entries at or above the requested identification version. The write path checks eligibility again under the account and inventory locks. A replay of a completed attempt can recover its original outcome. Processing failures remain eligible for a future sync.
2. **Check same-owner reuse.** The repository verifies the current lease, looks for a valid hash in the owner's published inventory and records reuse within one transaction. Only original decisions qualify. Two different movies prevent reuse. Keep model and prompt provenance and leave resolution unknown.
3. **Gather evidence.** EntryIdentifier starts a fresh Spring AI tool conversation. Filename patterns cannot prove content type. Real-Debrid details remain on demand and successful reads are cached within the attempt. Repeated inspections of a TMDB movie reuse its compact details. Neither TV nor person results qualify. The chosen movie ID must itself occur in a yearless result and have an inspection.
4. **Decide.** The model identifies one movie or records UNSUPPORTED_CONTENT, MULTIPLE_MOVIES, AMBIGUOUS or NO_MATCH with a private explanation. V15 labels historical unclassified observations UNSPECIFIED. Tool and provider errors remain operational failures. No timed retry applies to unresolved items.
5. **Publish.** A current TMDB snapshot can satisfy a fresh model decision. Otherwise fetch metadata outside the write transaction. Revalidate ownership, scan, lease and source snapshot on publication. Resolution belongs to the copy. Normalize aliases such as 4K to 2160p and leave unknowns absent.

### Version controls

| Control | Effect |
|---|---|
| IDENTIFICATION_VERSION | Raising this makes older unresolved and accepted decisions eligible on the next sync. It does not delete the previous accepted movie in advance. |
| IDENTIFICATION_PROMPT_VERSION | Must agree with the bundled prompt and tool schema. The version is recorded for provenance. |
| IDENTIFICATION_METADATA_VERSION | Controls reuse of catalog snapshots during enrichment. It does not schedule a library-wide refresh. |

The module separates evidence, inference, persistence, provider integration and configuration packages. The same validated immutable policy is captured in workflow commands. Spring binding and Temporal deserialization share its constructor invariants. The external AI providers are implementation details within the module. Keep them together while identification remains their only inference consumer.

### Deferred

Revisit multiple distinct movies per inventory entry alongside file-level playback and library copy selection. Evaluate independent catalog refresh separately. Live model accuracy and cost comparisons require a labeled evaluation set and explicit opt-in. Synthetic provider tests verify the protocol and failure handling.

## 10 · Synchronization

The [sync module](../features/sync/src/main/kotlin/vault/medialibrary/sync) coordinates existing features. Identity supplies the caller. Connections owns account access. Inventory owns scan eligibility and atomic publication. Identification owns the decision for one inventory item. Infrastructure supplies shared failure classification and HTTP primitives. The app assembles the workers. Watchlist refresh remains independent.

### From a click to a published library

1. The UI requests sync explicitly. It also requests an initial sync after successfully linking an inventory account. There is no automatic backend trigger on application startup, login or account linking.
2. The controller passes the principal and selected account IDs to SyncCommands. Inventory checks ownership and inventory capability for the complete selection before any submission. A foreign, missing or unsupported ID rejects the request. For valid selections read both arrays in the response. Each account appears in accepted items or in failures. A blocked account needs reauthorization. An unconfirmed submission may have reached Temporal, so consult history before retrying.
3. Signal-With-Start targets one workflow ID per user and linked account. Concurrent signals during a pass coalesce into a single pending request. The next pass starts only after success. Failure or cancellation ends the run, including pending work. Request a fresh run explicitly.
4. InventoryActivities.preparePass reads the current authorization generation and policies and allocates an epoch. The workflow records this activity result for replay. Reconnection cannot change the permissions of an in-flight scan. Ordinary token refresh leaves its generation unchanged.
5. The scan child returns the removal count after cleanup. It retains its own cancellation boundary and detached cleanup. The identification child reuses the same scope, selects eligible IDs, and runs a bounded window of activities on the identification queue. It continues as new only between settled batches.
6. Cancellation stops new work and waits for in-flight activity cancellation. Cleanup removes unpublished staging. Already published inventory and committed decisions survive. An individual processing failure can be recorded while the run completes. A failed scan or inability to record an outcome fails the workflow.

### Operations and history

SyncQueries verifies ownership and addresses an exact account and run for detail and cancellation. A stale cancellation cannot target a replacement run. Cancellation acceptance does not establish terminal status. A history page uses exactly one Temporal visibility page and its cursor. Visibility can lag a newly accepted start. Use the returned execution identifiers to follow active work.

Temporal retention determines how long history is available. SyncResult adds processing outcomes across completed passes, including repeat attempts. A later pass can fail after an earlier summary was published. No progress table, permanent execution history or new workflow lifecycle state is needed.

### Library freshness after sync

The UI merges submissions, cancellation responses and direct lookups by Temporal run ID. Starting another account must preserve in-flight runs. A late start receipt cannot reopen a terminal run. The history page may lag a direct lookup.

A publication may restore an already identified copy with zero new identifications and zero removals. Cancellation or failure can also follow a commit. Once tracked runs settle, [sync completion](../../web/src/features/vault/lib/syncCompletion.ts) cancels stale reads and invalidates library pages, copy choices, watchlist availability and account summaries. A populated shelf with reported identifications or removals waits for the user to pull updates. Otherwise active queries refresh immediately. The web client makes this choice once per completion batch, before a first import repopulates an empty shelf.

Worker task-queue limits, per-pass identification concurrency and process-local provider request spacing apply at different levels. A workflow slot is not a global provider quota. Activity failures are sanitized before persistence using shared classifications and provider-specific classifiers. Timeouts, cancellation and retry options live under temporal. Maintenance owns the two cleanup schedules and preserves operator pause state.

The workflow command, pass preparation and scan child result changed during local development. Finish or stop existing local runs before replacing workers. Replay checks cover histories generated by the current code.

## 11 · Library

[Library](../features/library/src/main/kotlin/vault/medialibrary/library) answers which identified movies a person has and which copies they can choose. The catalog supplies shared movie data. Library membership is a query over private inventory. It needs no additional persisted list.

1. Identity provides the signed-in user. Persistence provides jOOQ tables. Inventory supplies the publication rule. Infrastructure supplies the HTTP page envelope.
2. [VisibleCopies](../features/library/src/main/kotlin/vault/medialibrary/library/query/VisibleCopies.kt) requires an owned inventory account, a published item and an accepted identification. Account filters are checked for ownership and inventory membership. An unknown, foreign or non-inventory selection yields 404. An account awaiting reconnection keeps its last publication.
3. [LibraryQueries](../features/library/src/main/kotlin/vault/medialibrary/library/query/LibraryQueries.kt) groups matching copies by movie. Recent uses the latest provider addition time within the selected accounts. Title search is a trimmed, literal case-insensitive substring. Watched means any of the user's linked watch accounts reports watched, independent of inventory filters.
4. [LibraryController](../features/library/src/main/kotlin/vault/medialibrary/library/api/LibraryController.kt) exposes the Library list, an owned movie and paginated copies. After the last copy disappears, the Library lookup returns 404 and the copies page is empty. [MediaController](../app/src/main/kotlin/vault/medialibrary/integrations/media/MediaController.kt) serves the separate catalog detail at `GET /api/media/{id}`. A planned movie can open there with zero copies.
5. Copies sort by active account first, then descending resolution and bytes, then ascending entry UUID. All sorts use UUID to break ties. Title cursors resolve the anchor's lowercase title in PostgreSQL to keep URLs bounded even for long titles. Pages reflect current data. Restart pagination if the title anchor disappears or filters change.

The React shelf shares presentation fields with watchlist items. Library and catalog detail responses derive `watched` from `watchStatus`. Simkl can report `DROPPED` on import. The update API accepts only `PLAN_TO_WATCH`, `WATCHED` and `NONE`. With no watchlist account, saved watch filters are ignored. The movie page can render cached artwork and title while detail loads. The detail response supplies the copies. A copy may still require reconnection or belong to a service without playback support. Playback remains responsible for authorization at request time. There is no separate unresolved-items screen in this slice.

The connection filter on `/library` narrows the movie list. Opening `/media/{movie UUID}` always shows every published copy of that movie belonging to the signed-in user. The movie detail endpoint reads the complete ordered set in one query inside its snapshot transaction. The paginated library copies API remains available for clients that need account filtering or bounded pages. Both use the same ordering and projection. A catalog movie can have zero owned copies even though it no longer appears in the Library.

To check query growth, compare a two-copy movie with one exceeding the 100-copy page size and a one-item Watchlist with a full 36-item page. Use an isolated fixture database and count application reads separately from session and monitoring queries. The detail request reads the movie, external IDs, watch status and all copies. A ready Watchlist reads account state and the planned page without querying inventory. Neither path should issue a query per result.

Recent pagination applies its cursor after grouping copies. With no search or watch filter, PostgreSQL can select the page of IDs and dates before reading movie details. This depends on the movie-only constraint and the identification foreign key. If another media type is added, apply type eligibility before the limit. Keep the final ordering explicit.

## 12 · Playback

[Playback](../features/playback/src/main/kotlin/vault/medialibrary/playback) resolves a chosen library copy for an external player. It keeps no playback sessions and never writes watch status. A copy ID is the identified inventory entry UUID returned by the library. The catalog movie ID alone cannot select a file or authorize access.

1. Identity supplies the signed-in owner for `POST /api/playbacks`. PlaybackQueries reads the owner's identified, published copy using inventory's shared join and jOOQ. Connections supplies the linked account ID and authorization generation. A reconnect flag independently blocks playback. The library still displays the copy.
2. PlaybackService chooses a PlaybackSource by provider. The [Real-Debrid adapter](../app/src/main/kotlin/vault/medialibrary/integrations/realdebrid/RealDebridPlaybackSource.kt) obtains current credentials for each remote operation, preserving the original grant. Selected files and links must correspond in count and order. VideoSelection returns the first largest supported file index. With several selected files the returned filename must match the selected basename. Resolve anew on every play request.
3. After remote I/O the service reads membership and authorization again. The infrastructure encryption service protects a ticket containing the copy, owner, account, grant generation, HTTPS target and one expiry. The controller constructs the relative path. A missing copy returns 404, reconnect and unplayable-copy problems return distinct 409 types, and upstream failures use the existing 502 handler.
4. The external player has no browser session. Each GET or HEAD validates the bearer ticket, expiry, publication, owner and grant before a 307 redirect with no-store and no-referrer. An unusable ticket returns 410 without echoing the ticket in the problem instance. Keep stream paths and redirect destinations out of proxy and access logs.
5. Repeated redemption supports probing and retries. The 15-minute default limits redemption through Vault. Once redirected, the provider independently controls the direct URL and ongoing stream. Browser logout alone does not disconnect the linked account.

The movie details page requests a fresh ticket for each play or copy action. Only play requests dispatch a best-effort Simkl check-in. This reports launch intent, not confirmed viewing. It does not mark the movie watched. A browser cannot confirm whether an external player actually started.

## 13 · Simkl

Start with [the connector](../connectors/simkl/src/main/kotlin/vault/medialibrary/simkl). Its Gradle project depends only on platform infrastructure among our modules. Spring HTTP service clients handle the REST calls. Nimbus handles the OAuth device grant, polling, refresh and revocation. The application always constructs these beans. A nonblank `SIMKL_CLIENT_ID` makes the watchlist capability discoverable. Linking is a choice for each user. Device approval requests `media:read media:write` by default. A rejected write scope requires reconnection.

- `authorization` obtains the grant. `account` resolves the approved Simkl identity. The Simkl adapter in app/integrations/simkl uses connections for encrypted storage and refresh leases. Only an invalid grant or a repeated access rejection calls for reconnecting. Client configuration failures and provider outages leave the grant intact.
- `http` identifies the application and paces authenticated requests. `catalog` looks up public movie details without a bearer token. `sync` reads private activities, movie changes and membership. The connector validates wire data before returning a batch.
- [MovieChanges](../features/watchlist/src/main/kotlin/vault/medialibrary/watchlist/sync/MovieChanges.kt) decides which data to fetch. [SimklWatchRefresh](../features/watchlist/src/main/kotlin/vault/medialibrary/watchlist/sync/SimklWatchRefresh.kt) makes remote calls before the publication transaction. [SimklWatchPublisher](../features/watchlist/src/main/kotlin/vault/medialibrary/watchlist/sync/SimklWatchPublisher.kt) locks the same grant and observed checkpoint, resolves catalog IDs and writes statuses and the checkpoint in one transaction. If any identity conflicts remain, it saves the valid statuses and defers removals and cursor advancement.

| Activity since last reconciliation | Fetch after `GET /sync/activities` | Can remove local rows? |
| --- | --- | --- |
| No checkpoint, or first list change without a usable cursor | All tracked movies | Yes, using the entire validated list |
| No relevant movie changes | Nothing | No |
| Planned, completed or dropped changed | Delta with the saved top-level `all` as `date_from` | No |
| Only removals | All current movie IDs | Yes |
| Both | Delta and all current movie IDs | Yes, if consistent |

V16 preserves watch statuses and resets freshness for one full import. An all-null activity snapshot is valid for an empty account. A missing required field, malformed timestamp, backwards checkpoint, contradictory membership or failed request leaves the saved snapshot intact. A complete empty array can remove rows. A catalog identity conflict allows other valid contributions while deferring removals and cursor advancement.

For `400 max_items`, split once by the three movie statuses. Preserve the delta cursor or ID-only projection. Check movie activity around the split, reject duplicates and abandon the batch if a bucket fails or the snapshot changes. A single oversized bucket stops reconciliation with a message identifying the affected status. PostgreSQL membership uses one array parameter. Concurrent publication checks the grant generation, reconnect flag and previous checkpoint under the account lock.

A manual watch-status change goes through `WatchStatusWriter`. It serializes writes per account in this process and publishes the local status only after Simkl acknowledges the movie. A successful HTTP status alone is insufficient. Publication checks the authorization generation and advances the revision so an older refresh cannot replace the edit. Shared pacing applies across accounts, while a write cooldown is specific to the affected linked account. Playback check-in is best effort and skips read-only grants. It does not mark the movie watched.

Movie detail includes the owner's copies and watch status. Invalidate it when inventory or watch status changes and discard it on account changes. Related movies cache the resolved ID separately so they read the same detail as the movie page. Public enrichment has its own cache lifetime.

The 15-minute interval is a freshness check on demand. Manual refresh skips freshness and respects per-account backoff. Shared request pacing still applies. When Simkl omits Retry-After, use a one-second delay for short rate limits and the next midnight in America/New_York for an exhausted daily allowance. Unknown limits use a one-minute delay. Backoff and in-flight work remain process-local. Use [SimklPublicationTests](../app/src/test/kotlin/vault/medialibrary/SimklPublicationTests.kt) to trace the offline HTTP and PostgreSQL integration test. See the [Simkl sync guide](https://api.simkl.org/guides/sync).

## 14 · Watchlist

1. [WatchlistController](../features/watchlist/src/main/kotlin/vault/medialibrary/watchlist/WatchlistController.kt) exposes the local read, status refresh and movie detail operations. Each gets the user from the authenticated principal.
2. [WatchlistReader](../features/watchlist/src/main/kotlin/vault/medialibrary/watchlist/query/WatchlistReader.kt) reads account state and planned movies from one repeatable-read snapshot. Disconnected and reconnect-required responses contain no items. Pending means no full reconciliation has completed. A ready list can be empty.
3. [WatchlistQueries](../features/watchlist/src/main/kotlin/vault/medialibrary/watchlist/query/WatchlistQueries.kt) pages by sort key and canonical UUID. Cursors are scoped to account, sort and trimmed search. The first page fixes the release ordering date for the rest of the traversal. A fresh query starts with today’s date. Released movies come first, newest first. Upcoming movies follow in ascending date order. Movies without an exact release date come last, ordered by year. Recently added uses the provider addition time with missing values last.
4. [SimklRefreshCoordinator](../features/watchlist/src/main/kotlin/vault/medialibrary/watchlist/sync/SimklRefreshCoordinator.kt) publishes the last check time and the V17 watch status revision. A freshness skip, unchanged activity or unrelated activity preserves the revision. The client compares cached pages with the returned revision so a login import can be picked up even if the subsequent check skips work.
5. [SimklMovieEnrichment](../features/watchlist/src/main/kotlin/vault/medialibrary/watchlist/enrichment/SimklMovieEnrichment.kt) accepts up to 36 canonical IDs. PostgreSQL resolves Simkl IDs only for the caller's active planned list. Detail requests share in-flight work by Simkl movie ID on the application executor. Missing details cool down for a day and failures for five minutes per process. A schema change makes details eligible immediately at the next read. The `app.watchlist.metadata` settings control the five time intervals. By default refresh after seven days for future releases or releases within 30 days, 90 days for older movies, and 30 days for unknown dates.
6. [WatchlistView](../../web/src/features/vault/watchlist/WatchlistView.tsx) keeps planned movies on the shelf when a copy appears. The expanded trailer stage uses the movie detail response to choose the icon based on whether the user owns any copies. There is no inventory lookup for every Watchlist page. A movie saved using its TMDB or IMDb ID can appear before its Simkl ID is imported. Simkl enrichment waits for that ID. Playback uses the same movie UUID as Library. Playing a movie never edits Simkl status. Completed and dropped remain synchronized outside this view.

For example, saving Arrival in Simkl creates a planned status for Alice. Importing an identified copy makes playback available in the movie details. If Simkl is temporarily unavailable, the card remains. If the grant is revoked, the screen requests reconnection and the saved status remains in PostgreSQL.

Recent watchlist pages use the existing account and status index order (date added descending with nulls last, then movie ID ascending). The cursor preserves the same null bucket and tie breaker. Replaying a status skips the physical update when the status and both nullable dates match. Refresh checkpoints and revisions remain the publisher’s responsibility.

## 15 · Application assembly

The application is the top of the module graph. The platform supplies the HTTP, crypto and database primitives. Features own operations and their contracts. Connectors know external protocols. The application wires those pieces into one executable. No feature imports an application adapter.

1. [MediaLibraryApplication](../app/src/main/kotlin/vault/medialibrary/MediaLibraryApplication.kt) discovers the components, configuration properties and UTC clock. [Runtime configuration](../app/src/main/resources/application.yaml) keeps shared defaults and separate local, local OIDC and GCP profile documents together. Environment variables select deployment settings. Keep real secrets outside source control.
2. [InstalledServices](../app/src/main/kotlin/vault/medialibrary/integrations/InstalledServices.kt) derives capabilities from the registered adapters and Simkl configuration. Startup rejects duplicate adapter registrations, advertised services without authorization and inventory sources without evidence readers. Provider configuration is checked locally. An ordinary movie read does not depend on a provider health probe.
3. [Real-Debrid adapters](../app/src/main/kotlin/vault/medialibrary/integrations/realdebrid) implement inventory, identification evidence and playback separately. Only the filename, original name, file paths and sizes cross into the source tool response. Playback retrieves private links independently.
4. [Simkl linking](../app/src/main/kotlin/vault/medialibrary/integrations/simkl/SimklDeviceAuthService.kt) saves a linked account and completion receipt together. A denied or expired poll can remove the pending attempt only while holding its current lease. Explicit cancellation belongs to the authenticated owner. A late token rejection cannot mark a newer credential as revoked. The database checks account ownership, grant generation, encrypted credential snapshot and lease in the same update.
5. [HTTP problems](../app/src/main/kotlin/vault/medialibrary/api/ApiExceptionHandler.kt) have stable types. For example, a Simkl denial ends polling with HTTP 403 and `urn:media-library:authorization-denied`. Expiry returns 410. Cancelling stops the local poll and requests deletion. The [web client](../../web/src/lib/http.ts) retries a mutation once only when Spring marks a CSRF rejection. Support details include validated build, status, problem type and request ID when available.
6. [Operations](../app/src/main/kotlin/vault/medialibrary/operations) shares a normalized commit identifier between the response header, startup log and Temporal identity. The API can submit work with workers disabled. Only worker-enabled instances reconcile maintenance schedules. Temporary RPC failures retry after one minute. Authentication and configuration failures remain visible. This retry covers schedule registration only.

For review, trace a Simkl approval from [ConnectFlow](../../web/src/features/vault/accounts/ConnectFlow.tsx) through the authorization controller, provider handler and account repository. Then examine a delayed denial after another worker acquires the lease. The old poll receives a busy response and cannot remove the current attempt.

[Credential refresh](../features/connections/src/main/kotlin/vault/medialibrary/connection/CredentialRefresh.kt) coordinates competing claims. A losing request can reuse changed credentials for the same grant. A different grant, revoked access or missing account goes back to the provider adapter to report unavailability. Token formats and expiration policies stay in the adapters. [Authorization timeout checks](../app/src/main/kotlin/vault/medialibrary/integrations/AuthorizationTimeouts.kt) use Spring Boot's HTTP settings and provider limits at startup. PostgreSQL decides poll eligibility and lease validity. Application clocks remain injectable for token and workflow timing.

## Serialized contracts

The checked-in OpenAPI contract is a Gradle input to app tests. Verification and coverage must leave it unchanged. Only the explicit `:app:exportOpenApi` task should write it. Review the contract diff before regenerating the web client.

Each feature owns its HTTP requests and responses. The application adds the shared problem response to the OpenAPI document. The web client uses generated operations and types from `src/lib/api`. The shared transport in `src/lib/http.ts` handles CSRF, response formats and errors. Security filters and proxies can return errors without a JSON body. Consumers should use the HTTP status and problem type for decisions, leaving the detail for display.

Starting device authorization returns 201 and a pending attempt. Polling the same attempt returns 202 with the next delay in Retry-After, or 200 with the linked account ID. The UI checks the attempt, provider and outcome before starting a sync. Device code is the only approval mechanism. Introduce a flow discriminator if a second mechanism needs different instructions.

In HTTP and Temporal, `connectionId` identifies a linked account. A sync ID identifies a Temporal run. History joins executions to the user's owned accounts by exact workflow ID. Only the result summary comes from memo for this projection. Running and paused runs both remain active in the client. Workflow inputs carry identifiers and frozen policy. Workers retrieve credentials and inventory evidence inside activities.

When changing an HTTP contract, run `./gradlew :app:exportOpenApi` in the backend, then `npm run generate:api` in the web project. Run backend tests separately from the export since both use the same build outputs. The application contract test compares the live MVC specification with `openapi.json`. Web drift checks compare the generated client with that file. Exercise status codes, headers and actual bodies separately.

## Cross-cutting policies

| Decision | Owner | Example |
| --- | --- | --- |
| Effective HTTP settings and lease checks | App integration configuration | A Simkl profile timeout override contributes to the approval lease. OAuth refresh uses its own timeout. |
| Provider protocol | Connector or model adapter | Real-Debrid device polling treats 403 as pending. An exhausted model credit balance is terminal even if the response is 429. |
| HTTP failure classification | Platform failure package | 408, 429 and 5xx are retryable in activities. Only model adapters opt into retry on 409. |
| Retry execution | Caller | Temporal schedules activity retries. Simkl refresh observes the linked account's backoff. The web app schedules its next approval poll. |
| Error presentation | MVC advice and platform web package | Both API and sync use the same problem type namespace. Only parsed retry delays and public details cross the boundary. |
| Diagnostics | RequestDiagnosticsFilter and activity interceptor | X-Request-ID uses the server span ID when available. Workflow and run IDs belong in structured logs. Metric tags stay bounded. |

A request ID identifies one HTTP exchange. It confers no access. The filter ignores inbound request IDs, preserves the server value across servlet redispatches and restores the previous logging context. Background work has its own execution identifiers. Never include a bearer path, request body or provider exception text in diagnostic labels.

Use the injected clock for application and provider deadlines. Preserve subsecond precision when comparing deadlines and round up when converting a remaining duration to HTTP seconds. Keep PostgreSQL time for database leases and Temporal time inside workflows.
