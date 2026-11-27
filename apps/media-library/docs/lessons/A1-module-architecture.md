---
repo_head: 03ffcfb
generated_utc: 2026-11-27T12:55:51Z
paths_relative_to: apps/media-library/
sources:
  - path: settings.gradle.kts               # the module list (the slices)
    status: tracked / committed at 03ffcfb
    sha256: 75b0ef888100d6cbbdcd37ea07930b21c5b522cc7c70bf77a0c2dd410a57ab30
    bytes: 400
  - path: build.gradle.kts                   # root: shared convention + gates
    status: tracked / committed at 03ffcfb
    sha256: 0f8426de08a634f0175943f68aee9f5162beae09e188554ee6f24171454bfefc
    bytes: 4704
  - path: platform/common/build.gradle.kts
    status: tracked / committed at 03ffcfb
    sha256: 48f5071f726a19f8
    bytes: 116
  - path: platform/crypto/build.gradle.kts
    status: tracked / committed at 03ffcfb
    sha256: 4e878da4adbb8afe
    bytes: 217
  - path: platform/persistence/build.gradle.kts
    status: tracked / committed at 03ffcfb
    sha256: 7fffb2c6505a8d81
    bytes: 2758
  - path: connectors/http/build.gradle.kts
    status: tracked / committed at 03ffcfb
    sha256: d13480780ffb5abc
    bytes: 117
  - path: connectors/real-debrid/build.gradle.kts
    status: tracked / committed at 03ffcfb
    sha256: ecb25056c5da4f8a
    bytes: 829
  - path: connectors/tmdb/build.gradle.kts
    status: tracked / committed at 03ffcfb
    sha256: d20558281ee6b37f
    bytes: 273
  - path: features/identity/build.gradle.kts
    status: tracked / committed at 03ffcfb
    sha256: 2577d2a64cec436c
    bytes: 341
  - path: features/connections/build.gradle.kts
    status: tracked / committed at 03ffcfb
    sha256: 2e8663441c4a7a32
    bytes: 380
  - path: features/inventory/build.gradle.kts
    status: tracked / committed at 03ffcfb
    sha256: 7e029d17f191ff09
    bytes: 287
  - path: features/identification/build.gradle.kts
    status: tracked / committed at 03ffcfb
    sha256: 3c97526441cc465e
    bytes: 850
  - path: features/media/build.gradle.kts
    status: tracked / committed at 03ffcfb
    sha256: 4348644277093ede
    bytes: 265
  - path: features/playback/build.gradle.kts
    status: tracked / committed at 03ffcfb
    sha256: 114098aa5e04384a
    bytes: 463
  - path: features/sync/build.gradle.kts
    status: tracked / committed at 03ffcfb
    sha256: 983a55909499db56
    bytes: 1125
  - path: platform/common/src/main/kotlin/vault/medialibrary/DomainException.kt
    status: tracked / committed at 03ffcfb
    sha256: 715511d7812a223c114936fa11abdd9501b7fd17a74cfbd77955e5e8239b77bb
    bytes: 2256
  - path: platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt
    status: tracked / committed at 03ffcfb
    sha256: 416df946716cfedcb0974778b4a63b0b05e53bb6659e075d0e5c8821fdab3448
    bytes: 963
  - path: platform/common/src/main/kotlin/vault/medialibrary/provider/tmdb/MediaCatalog.kt
    status: tracked / committed at 03ffcfb
    sha256: 0dbc777565fe7e4ba2d6e2480395e25878d3a29bc3be55378dc35c9184a0b5a5
    bytes: 901
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt
    status: tracked / committed at 03ffcfb
    sha256: 2c2e5db3fa93538518937f5487444bafbb8d2fe468c322595e04611357fd0b68
    bytes: 2473
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityRouting.kt
    status: tracked / committed at 03ffcfb
    sha256: e4c13308e95b20ffcf6a005d3453deb60b6eca6a8633e2219d2beff7dc9d75d6
    bytes: 3766
  - path: connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/RealDebridCapabilityAdapters.kt
    status: tracked / committed at 03ffcfb
    sha256: 4915fc054303661358391e75cba0aa76d167e6414914f6b7cdb1721045abcd31
    bytes: 3908
  - path: connectors/tmdb/src/main/kotlin/vault/medialibrary/provider/tmdb/TmdbClient.kt
    status: tracked / committed at 03ffcfb
    sha256: 9c17798b305fe9556bb3a48bdccdbc9ff94692653a2cf12e2445341830a0fefa
    bytes: 4919
  - path: app/src/main/kotlin/vault/medialibrary/MediaLibraryApplication.kt
    status: tracked / committed at 03ffcfb
    sha256: 7aae42e13ac565387b7c41b2303134d1b5e18989a92dabc752c10797d99947e2
    bytes: 870
  - path: app/src/test/kotlin/vault/medialibrary/ArchitectureTests.kt
    status: tracked / committed at 03ffcfb
    sha256: 1141059586f3d4f290daa5ec524c139f6aca473a159ac4e74e1623b71c0d16dc
    bytes: 4283
note: tracked status computed with `git ls-files --error-unmatch`; shas with
  `shasum -a 256` (module build files abbreviated to 16 hex). The tree is committed at
  `03ffcfb` — each sha is a snapshot. Re-hash
  before trusting; a mismatch means the layout moved and this doc may be stale.
---

# Thread A1 — Module architecture

`~8 min read.` **Axiom: how is this codebase organized, and what may depend on what?** Read this right
after [LEARNING_MAP](../LEARNING_MAP.md) and before the numbered threads — they each live inside one of
the slices described here. Scope: the Gradle module graph and the one seam that lets features stay
ignorant of providers; the build mechanics that produce the typed SQL every module shares are [X2 — Build & Codegen](X2-build-and-codegen.md)'s.

**Related:** [X2 — Build & Codegen](X2-build-and-codegen.md) (how these modules build, and the `libs.*` catalog that versions them) · [T1 — Data Model](T1-data-model.md) (the schema `platform/persistence` generates bindings from) · [T5 — Provider Adapters](T5-provider-adapters.md) and [T6 — Connections & Reads](T6-connections-and-reads.md) (where the capability ports and the Real-Debrid adapter are taught in depth).

## Concepts first (the vocabulary this layout assumes)

**The situation: one deployable, many bounded slices.** This is a single Spring Boot process (a modular
monolith), but the source is split into **14 Gradle subprojects** (13 libraries + the `app` executable)
listed in [`settings.gradle.kts`](../../settings.gradle.kts).
The intent is that each slice compiles against only what it is allowed to see, so a careless
`import` can't quietly couple identification to Real-Debrid. A Gradle module edge is a *compile-time*
wall: if a module doesn't declare a dependency, its code literally cannot name the other module's types.

**Three layers, bottom to top.** Every *library* subproject belongs to exactly one of three tiers, and
the tiers stack in one direction; `app` sits above all three as the composition root.
- **`platform/{common,crypto,persistence}`** — the shared foundation. `common` holds provider-neutral
  domain types and the error base; `crypto` wraps Tink envelope encryption; `persistence` owns the
  generated jOOQ bindings and Flyway migrations. No platform module knows any feature or provider.
- **`connectors/{http,real-debrid,tmdb}`** — the outside world. `http` is the shared RestClient/WebClient
  base; `real-debrid` and `tmdb` are typed clients plus the *adapters* that satisfy capability ports.
- **`features/{identity,connections,inventory,identification,media,playback,sync}`** — the application's
  own behavior, one slice per bounded concern, each a package tree under `vault.medialibrary`.

**The composition root: `app`.** The intent of a composition root is to have exactly one place that
knows every concrete piece. `app` depends on all 13 library modules, carries [`MediaLibraryApplication.kt`](../../app/src/main/kotlin/vault/medialibrary/MediaLibraryApplication.kt)
(the `@SpringBootApplication` + `@ImportHttpServices` wiring), and is the only module built as a Spring
Boot executable rather than a `java-library`. Beans declared across the slices are discovered here at
startup; nothing below `app` references `app`.

**Capability port.** A capability port is an interface a feature needs *fulfilled* ("list this account's
inventory", "resolve a canonical movie") stated without naming who fulfills it. The debrid ports live in
[`CapabilityPorts.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt)
(`InventorySource`, `SourceDetailsReader`, `PlaybackSource`, plus their `Provider*` per-provider halves);
the catalog port is [`MediaCatalog.kt`](../../platform/common/src/main/kotlin/vault/medialibrary/provider/tmdb/MediaCatalog.kt).
The provider-neutral *data* they exchange (`DebridInventoryPage`, `PlayableSource`, …) lives in
[`DebridContracts.kt`](../../platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt).
A feature imports the port; it never imports the connector.

**Adapter.** An adapter is the concrete class that implements a port against one real provider.
[`RealDebridCapabilityAdapters.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/RealDebridCapabilityAdapters.kt)
implements the three `Provider*` debrid ports for `ServiceProvider.real_debrid`; the TMDB (The Movie
Database) `MediaCatalog` adapter lives in [`TmdbClient.kt`](../../connectors/tmdb/src/main/kotlin/vault/medialibrary/provider/tmdb/TmdbClient.kt).
The adapter module depends on the port; the port's module never depends on the adapter. **Real-Debrid is
just one connector implementing the capability ports — adding a second debrid provider is a new connector
module, not a change to any feature.**

## The module graph

Arrows mean *compiles against* (a declared `api`/`implementation` project dependency). Read top-down:
`app` composes everything; features sit on platform + the capability ports; connectors sit on platform
(and, for debrid, on the `connections` feature that declares its ports). **No feature depends on any
connector** — that invariant is the whole point.

```mermaid
graph TD
  subgraph app_t["app — composition root (bootJar)"]
    A[app]
  end
  subgraph features_t["features/*"]
    IDN[identity]
    CON[connections]
    INV[inventory]
    IDF[identification]
    MED[media]
    PBK[playback]
    SYN[sync]
  end
  subgraph connectors_t["connectors/*"]
    HTTP[http]
    RD[real-debrid]
    TMDB[tmdb]
  end
  subgraph platform_t["platform/* — shared foundation"]
    COM[common]
    CRY[crypto]
    PER[persistence]
  end

  A --> IDN & CON & INV & IDF & MED & PBK & SYN
  A --> HTTP & RD & TMDB
  A --> COM & CRY & PER

  CRY --> COM
  TMDB --> COM & HTTP
  RD --> COM & CRY & PER & HTTP & IDN & CON

  IDN --> COM & PER
  CON --> COM & PER & IDN
  INV --> COM & PER & CON
  IDF --> COM & PER & INV & CON
  MED --> COM & PER & IDN
  PBK --> COM & CRY & PER & IDN & CON
  SYN --> COM & INV & IDF & IDN & CON
```

Legend: `persistence` and `http` have **no** project dependencies (pure leaves of the foundation).
`common` is the module every other module reaches — directly or transitively — *except* those two pure
leaves, which depend on nothing in the tree.

**The one edge that looks backwards.** `real-debrid` depends on the `connections` *feature* (and on
`identity`). That is not a feature→connector edge — it's the adapter module reaching **up to where its
ports are declared**. The debrid ports live in `features/connections`, so the connector that implements
them must see that module. The TMDB connector needs no such edge because its `MediaCatalog` port lives
down in `platform/common`. Either way the invariant holds: no `features/*` module lists a `connectors/*`
module as a dependency.

## Dependency direction — why it points this way

1. **Platform depends on nothing feature-specific.** The foundation must be reusable by every slice and
   by both connectors, so it cannot reach up. `common` carries only JVM + Spring/Jackson types; a
   provider name or a feature concept in `platform` would invert the stack.
2. **Connectors depend on contracts, not on features' internals.** A connector needs the port it
   implements and the neutral data types it returns — nothing more. `tmdb` therefore touches only
   `platform/common` + `connectors/http`; `real-debrid` additionally needs `connections`/`identity`
   because the debrid ports and the ownership-fenced `ServiceConnectionRecord` live there.
3. **Features depend on platform + the capability ports, never on a connector.** `inventory`,
   `identification`, `playback` and `sync` call `InventorySource`/`SourceDetailsReader`/`PlaybackSource`
   and `MediaCatalog` — all declared in `platform` or `connections`. A feature that imported
   `RealDebridClient` would hard-wire itself to one provider; the module edge makes that import fail
   to compile.
4. **`app` wires it all.** Because only the composition root sees every concrete class, swapping or
   adding a provider is a change confined to a connector module plus `app`'s dependency list.

## The capability-port seam — how a feature stays provider-blind

Story: `inventory` must list the torrents on *this* connection, but it must not know Real-Debrid exists.
The affordance is a pair of interfaces and a router.

- **App-facing port** (`InventorySource`, `SourceDetailsReader`, `PlaybackSource`): takes `userId` +
  `connectionId` + an optional `authorizationGeneration` fence. This is what features call.
- **Provider-facing half** (`ProviderInventorySource`, …): exposes `val provider: ServiceProvider` and a
  method that receives an already-resolved, ownership- and generation-checked `ServiceConnectionRecord`.
  This is what a connector implements.
- **The router** (`RoutingInventorySource` et al. in [`CapabilityRouting.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityRouting.kt)):
  a `@Primary @Component` that Spring injects with `List<ProviderInventorySource>`, indexes them by
  `provider` (failing fast on a duplicate), resolves + fences the connection once, then dispatches to the
  adapter whose `provider` matches `connection.provider`. An unknown provider becomes `ConnectionNotFound`.

```mermaid
graph LR
  F["feature slice<br/>(inventory / identification /<br/>playback / sync)"]
  P["InventorySource<br/>(app-facing port)"]
  R["RoutingInventorySource<br/>@Primary, indexes by provider"]
  PP["ProviderInventorySource<br/>(provider-facing port)"]
  RD["RealDebridInventorySource<br/>provider = real_debrid"]
  X["(next debrid provider)<br/>provider = ..."]

  F -->|calls| P
  P -. implemented by .-> R
  R -->|dispatch by ServiceProvider| PP
  PP -. implemented by .-> RD
  PP -. implemented by .-> X
```

Because the router injects a *list*, a new debrid provider registers another `Provider*` bean in its own
connector module and routing picks it up with zero feature edits — **the seam is why Real-Debrid is one
connector among potentially many, not a baked-in assumption.** Depth on the adapter internals and the
ownership/generation fences is [T5 — Provider Adapters](T5-provider-adapters.md) and [T6 — Connections & Reads](T6-connections-and-reads.md).

## How the boundaries are enforced

Gradle module edges stop *cross-module* coupling at compile time, but every module shares the root
package `vault.medialibrary`, so packages are **not** 1:1 with modules — e.g. `RealDebridCapabilityAdapters`
sits in package `vault.medialibrary.connection`, the same root as `features/connections`, and the
cross-cutting `vault.medialibrary.web` package (HTTP controllers + exception handlers) spans `app`,
`identity` and `sync`. Package-level rules therefore need a second enforcer: **ArchUnit**, running on the
merged `app` classpath in [`ArchitectureTests.kt`](../../app/src/test/kotlin/vault/medialibrary/ArchitectureTests.kt).
Five rules, each naming *packages* rather than modules:

| Rule (test name) | What it forbids | Why |
|---|---|---|
| `feature packages remain acyclic` | dependency cycles between `vault.medialibrary.*` slices | slices must stack, not knot |
| `provider adapters do not depend on application features or persistence` | `provider..` → `connection`/`identity`/`inventory`/`sync`/`jooq`/`org.jooq`/`spring.jdbc` | a typed client stays a client, not a back-door into app state |
| `feature slices depend on capability ports rather than concrete provider packages or clients` | `inventory`/`identification`/`playback`/`sync`/`web` → `provider.realdebrid..`, `TmdbClient`, or `RealDebridAccess` (the RD connector's internal token-authorizing helper) | enforces the seam above at the class level |
| `read-only feature slices do not mutate database tables directly` | `media`/`playback` calling `DSLContext.insertInto/update/deleteFrom/delete/execute` | read models never write |
| `workflow implementations do not access Spring HTTP or database infrastructure` | `*WorkflowImpl` → Spring, jOOQ, `java.net`, `java.sql`, `connection`, `credentials`, or any `*Repository` | Temporal (the workflow engine orchestrating scans — see T7) keeps workflow code deterministic: I/O belongs in Activities |

**Together the two enforcers are belt-and-suspenders: Gradle blocks the module import, ArchUnit blocks the
same coupling expressed through the shared package namespace.** The workflow-determinism rule is covered
functionally in [T7 — Temporal Foundations](T7-temporal-foundations.md); the whole suite's mechanics are
[X3 — Testing](X3-testing.md).

## Worked example — a playback request crosses every layer

A browser asks `playback` to resolve a stream for one entry on a Real-Debrid connection:

1. **`app`** has already wired the graph at startup: `MediaLibraryApplication` component-scans every
   slice, Spring finds `RealDebridPlaybackSource` (a `ProviderPlaybackSource`) and the `@Primary`
   `RoutingPlaybackSource`, and injects the former into the latter's list.
2. **`features/playback`** holds a `PlaybackSource` (the app-facing port) and calls
   `resolveStream(userId, connectionId, authorizationGeneration, link)`. It has no compile-time knowledge
   that Real-Debrid exists — its build file lists `platform/*`, `features/identity` and
   `features/connections`, no connector.
3. **`features/connections`** `RoutingPlaybackSource` resolves the owned connection, checks the
   generation fence, reads `connection.provider == real_debrid`, and dispatches to the matching adapter.
4. **`connectors/real-debrid`** `RealDebridPlaybackSource` calls `RealDebridClient` (via `connectors/http`),
   decrypts the token through `platform/crypto`, and returns a neutral `ResolvedStream` from
   `platform/common`.
5. The `ResolvedStream` travels back up through the same ports. **Replace Real-Debrid with another debrid
   provider and only step 4's module changes; steps 1–3 and 5 are untouched.**

## Source files (where this lives in the code)

- **Module list & edges:** [`settings.gradle.kts`](../../settings.gradle.kts) (the 15 slices) and each module's `build.gradle.kts` (the `project(...)` dependencies that are the graph's arrows). Shared convention for every subproject is in the root [`build.gradle.kts`](../../build.gradle.kts) `subprojects {}` block — see [X2 — Build & Codegen](X2-build-and-codegen.md).
- **Platform foundation:** [`platform/common/src/main/kotlin/vault/medialibrary/DomainException.kt`](../../platform/common/src/main/kotlin/vault/medialibrary/DomainException.kt) (the HTTP-aware error base every slice throws) and [`DebridContracts.kt`](../../platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt) (provider-neutral data).
- **The capability-port seam:** [`CapabilityPorts.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt) + [`CapabilityRouting.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityRouting.kt) (debrid ports + router) and [`MediaCatalog.kt`](../../platform/common/src/main/kotlin/vault/medialibrary/provider/tmdb/MediaCatalog.kt) (the TMDB port).
- **The adapters:** [`RealDebridCapabilityAdapters.kt`](../../connectors/real-debrid/src/main/kotlin/vault/medialibrary/connection/RealDebridCapabilityAdapters.kt) and [`TmdbClient.kt`](../../connectors/tmdb/src/main/kotlin/vault/medialibrary/provider/tmdb/TmdbClient.kt).
- **Composition root:** [`app/src/main/kotlin/vault/medialibrary/MediaLibraryApplication.kt`](../../app/src/main/kotlin/vault/medialibrary/MediaLibraryApplication.kt).
- **Boundary enforcement:** [`app/src/test/kotlin/vault/medialibrary/ArchitectureTests.kt`](../../app/src/test/kotlin/vault/medialibrary/ArchitectureTests.kt).

*(Provenance — per-file sha / tracked status — is in the frontmatter; most sources are committed at 03ffcfb.)*
