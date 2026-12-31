---
repo_head: ad27304
generated_utc: 2026-12-30T08:38:21Z
paths_relative_to: apps/media-library/
sources:
  - path: build.gradle.kts
    sha256: 01cbadb6f5e4eb8f7f56fda59cdd94ff614326d311bf51b7647d6aba556ed55c
    bytes: 4168
  - path: settings.gradle.kts
    sha256: da58c5b7697ce95e7b7555f348c09b37f00a25d9ff1077153708b7c6bda98a96
    bytes: 439
  - path: gradle/libs.versions.toml
    sha256: 20faaca1ae6ae51ad827f6861a73224eaac55fe618d12b709ffe81014354fbf8
    bytes: 7094
  - path: platform/persistence/build.gradle.kts
    sha256: fe531081c8a0905340491cb4bc70d33e214a63cf241b630ae5caef5b936af2c9
    bytes: 4699
  - path: app/build.gradle.kts
    sha256: ab1f923f8c33399daa6212750972acefbf3a4d3c9e109e48533fa36320e4bed3
    bytes: 4526
  - path: config/detekt/detekt.yaml
    sha256: 70c715530a59d0c48d9a8ec3a6707a8e2c3dcd4438c7c83f3ef9a998ec8c2bc4
    bytes: 1274
  - path: .editorconfig
    sha256: 0f6fc78f0df3cc528ee58fc3b3be551fd10be0d0fcad8c286331d933c7a742a7
    bytes: 796
  - path: compose.yaml
    sha256: 49d54b3d834c74f5468d9e0463c562f41f672fef8f559c95df2b683a732e763a
    bytes: 2670
  - path: gradle/wrapper/gradle-wrapper.properties
    sha256: e0e1ce118e9872fe4222e76770a810bddb951a3eb40631ba09e78c4a3dc95447
    bytes: 368
note: Hashes describe working tree inputs at review time, including uncommitted changes.
---

# Thread X2 — Build & codegen pipeline (multi-module Gradle)

How a clean checkout of a **15-module** build (14 libraries + the `app` executable) turns
the migrated schema into typed Kotlin and compiles, where each module gets its shared settings, and how
versions, style, coverage and the dependency supply chain are pinned. Scope: the Gradle build only. The
module graph those edges describe is [A1 — Module Architecture](A1-module-architecture.md)'s; the schema
the generated types mirror is [T1 — Data Model](T1-data-model.md)'s.

**Related:** [A1 — Module Architecture](A1-module-architecture.md) (the modules this build wires) · [T1 — Data Model](T1-data-model.md) (the schema jOOQ generates from).

## Concepts first (the vocabulary this build assumes)

**Version catalog — one file names every dependency and version.** [`gradle/libs.versions.toml`](../../gradle/libs.versions.toml)
declares `[versions]`, `[libraries]` and `[plugins]`; build scripts reference them type-safely as
`libs.*` (`libs.plugins.spring.boot`, `libs.spring.boot.starter.webmvc`, `libs.versions.ktlint`).
- The intent is a single source of version truth across all 15 modules — no module hard-codes a coordinate or a number.
- Spring Boot and Spring AI versions are pinned once as BOMs (`spring-boot-dependencies`, `spring-ai-bom`); most starters then carry **no** version — the BOM supplies it.
- Only genuinely out-of-BOM libraries (Temporal, Tink, Resilience4j, WireMock, MockK, Kotest, ArchUnit, …) get an explicit `version.ref`.

**No `buildSrc`/`build-logic` — convention is applied inline in the root script.** The root
[`build.gradle.kts`](../../build.gradle.kts) `subprojects {}` block configures all 15 leaf modules in one place.
- It applies `kotlin.jvm` and `kotlin.plugin.spring` to each leaf, plus `java-library` to every module except `app`.
- It sets the **Java 25** toolchain (`libs.versions.java`), imports both BOMs with Gradle’s native platform dependencies, turns on `javaParameters` (Spring AI tools read reflection parameter names) and `-Xjsr305=strict`, and adds the shared Kotlin/Jackson/test dependencies.
- The guard `if (childProjects.isNotEmpty()) return@subprojects` skips the implicit `platform`/`connectors`/`features` grouping projects (which have no build logic of their own), configuring only the 15 real leaves.
- *Trade-off:* a plain `subprojects {}` block is simpler than a convention plugin but is **not** reusable across builds and couples all modules to the root script's lifecycle — acceptable for one monolith, not for a many-repo org.

**Flyway migrate → jOOQ codegen → compile, scoped to one module.** Only
[`platform/persistence/build.gradle.kts`](../../platform/persistence/build.gradle.kts) applies the Flyway and jOOQ
plugins; it is the single module that generates typed SQL, and consumers explicitly depend
on `platform:persistence` where they need these types.
- `flywayMigrate` applies the [ordered SQL migrations](../../platform/persistence/src/main/resources/db/migration) to the build database, producing the catalog [T1 — Data Model](T1-data-model.md) describes.
- It runs under a dedicated `flywayMigration` configuration carrying **only the Postgres driver**, not the module's own classes — those classes depend on the jOOQ code generated in the *next* step, so loading them to migrate would be circular. `cleanDisabled = true` removes Flyway's destructive `clean`.
- `jooqCodegen` connects to the just-migrated DB and **introspects its live catalog**, emitting typed Kotlin into `build/generated-sources/jooq` (package `vault.medialibrary.jooq`). `includes` is an explicit allowlist of exactly the T1 tables + the `service_provider` enum. Consumers use generated tables and records.
- The chain is declared as `compileKotlin dependsOn jooqCodegen dependsOn flywayMigrate`, and the migration directory is a `jooqCodegen` input (unchanged migrations ⇒ task up-to-date).

**Generated from the live schema, not parsed SQL.** jOOQ introspects the real `information_schema`/`pg_catalog`
rather than re-parsing the `.sql`, so the types are byte-for-byte what the migration *produced* — the
Postgres `service_provider` enum becomes a generated `ServiceProvider` with no hand-written enum to drift.

**Style gate — ktlint via Spotless, plus Detekt, run from the root.** The `spotless` and `detekt` plugins
are applied at the root (not `apply false`), aggregating across every module's sources.
- **Spotless/ktlint** (`libs.versions.ktlint` = `1.8.0`) owns formatting/layout, reading [`.editorconfig`](../../.editorconfig) (IntelliJ style, 120-col, chain + constructor wrapping, forced multiline if/else). Its `target` globs reach `app/`, `platform/*`, `connectors/*`, `features/*` sources and all `*.gradle.kts`.
- **Detekt** (`config/detekt/detekt.yaml`, `buildUponDefaultConfig = false`) runs a curated ruleset — `empty-blocks`, two `potential-bugs` rules, and a `style` group whose `BracesOnIfStatements` requires braces on every branch (ktlint then enforces their multiline layout); the rest flag unused imports/params/privates/variables. `source.setFrom(...)` lists each module's `main`/`test`/`testFixtures` trees; generated sources are excluded.

**Kover coverage — on demand in the app module.** The `kover` plugin is applied in
[`app/build.gradle.kts`](../../app/build.gradle.kts) (not root), and its report **excludes `vault.medialibrary.jooq.*`**
— generated bindings are not behavior under test. There is no threshold. Kover excludes the explicit OpenAPI export task from instrumentation so reports cannot rewrite the contract.

**Dependency locking + supply-chain pinning.** `allprojects { dependencyLocking { lockAllConfigurations() } }`
locks resolved versions for every configuration in every module.
- Each module writes its own `gradle.lockfile` (root + 15 modules); regenerate only via an intentional `./gradlew ... --write-locks` pass, never to silence a mismatch.
- `gradle/verification-metadata.xml` pins artifact and metadata SHA-256 checksums with explicit exceptions for sources, Javadoc, Gradle source distributions and plugin marker POMs. The [wrapper](../../gradle/wrapper/gradle-wrapper.properties) pins the Gradle distribution and its checksum.

## Pipeline (what a clean build does, and where)

```mermaid
flowchart LR
    db[("Postgres 18 (build DB)<br/>CODEGEN_JDBC_* · compose.yaml<br/>disposable, never prod")]
    subgraph persistence["platform/persistence (only module with Flyway+jOOQ)"]
      migrate["flywayMigrate<br/>applies ordered SQL migrations<br/>config = flywayMigration (driver only)"]
      codegen["jooqCodegen<br/>introspects live catalog<br/>→ build/generated-sources/jooq"]
      pcompile["compileKotlin (persistence)<br/>+ generated srcDir"]
    end
    others["other modules compileKotlin<br/>(schema consumers depend on persistence)"]
    gates["root: spotlessCheck · detekt"]
    cover["app: test checks openapi.json"]
    jar["app: bootJar<br/>runtime artifact"]

    db --> migrate --> codegen --> pcompile --> others
    others --> cover
    others --> jar
    cover --> build
    gates --> build
    jar --> build
```
Arrows read downstream (produces / enables). The real Gradle wiring in `platform/persistence` is declared
in the opposite direction (`compileKotlin dependsOn jooqCodegen dependsOn flywayMigrate`), so each stage
can't start until the one to its left finished. Gradle starts the isolated `codegen` service unless the caller supplies a build JDBC URL.

## Plugins — role & why

| Plugin (catalog accessor) | Applied where | Role |
|---|---|---|
| `libs.plugins.kotlin.jvm` | each leaf (via `subprojects`) | Kotlin/JVM compile, Java 25 toolchain |
| `libs.plugins.kotlin.spring` | each leaf | opens Spring-managed classes (`final` by default) |
| `libs.plugins.spring.boot` | `app` only | `bootJar`/`bootRun` packaging + run |
| `libs.plugins.jooq.codegen` | `platform/persistence` only | the `jooqCodegen` task |
| `libs.plugins.flyway` | `platform/persistence` only | the `flywayMigrate` task (driver via dedicated config) |
| `libs.plugins.spotless` | root | ktlint format gate across all modules |
| `libs.plugins.detekt` | root | static analysis across all modules |
| `libs.plugins.kover` | `app` | coverage report (diagnostic) |

`detekt.use.worker.api=true` isolates the compiler’s IntelliJ runtime from the Gradle daemon and other plugins. Keep this setting when verifying parallel clean builds.

The root `buildscript {}` additionally loads `flyway-database-postgresql` onto the Gradle plugin
classpath (using the catalog’s Flyway version), because Flyway loads its Postgres dialect
from the plugin classloader. **Codegen + Flyway are confined to `platform/persistence`; everything else is
packaging, shared convention, or gates.**

## Build databases — env & defaults

Resolved in `platform/persistence/build.gradle.kts` via `providers.environmentVariable(...)` with defaults:

| Variable | Default | Role |
|---|---|---|
| `CODEGEN_POSTGRES_PORT` | `64346` | host port of the build Postgres (loopback, per `compose.yaml`) |
| `CODEGEN_JDBC_URL` | `jdbc:postgresql://127.0.0.1:${CODEGEN_POSTGRES_PORT}/media_library_codegen` | Flyway + jOOQ connection |
| `CODEGEN_JDBC_USER` | `codegen` | build DB user |
| `CODEGEN_JDBC_PASSWORD` | `codegen` | build DB password |
| `SPRING_DATASOURCE_*` | (runtime) | the **deployed app's** DB — deliberately unrelated to the above |

The default Compose service has separate credentials and temporary storage. Its data
disappears when the container stops. An explicit `CODEGEN_JDBC_URL` skips startup and requires both build credentials.
Use only a disposable database. See the [build instructions](../../README.md#build-and-schema).

## Worked example (a clean checkout, first `./gradlew build`)

1. **`:platform:persistence:startCodegenDatabase`** starts only `codegen` and waits for PostgreSQL readiness.
2. **`:platform:persistence:flywayMigrate`** applies all pending SQL migrations to the build database.
3. **`:platform:persistence:jooqCodegen`** introspects that migrated catalog and writes Kotlin into `platform/persistence/build/generated-sources/jooq` — `ServiceProvider` from the enum and tables and records for exactly the `includes` allowlist.
4. **`compileKotlin`** compiles `platform/persistence` with the generated srcDir; then modules that use the schema compile against those types.
5. **`check`** runs root `spotlessCheck` + `detekt` and the module tests, including the app’s OpenAPI drift check; **`:app:bootJar`** packages the runnable artifact.

A second build with an unchanged migration directory skips regeneration — `jooqCodegen` declares that
directory as an input, so it stays up-to-date unless a migration changes.

## Design notes

1. **Why pin Detekt's compiler separately?** Detekt `2.0.0-alpha.7` embeds its own Kotlin compiler at `libs.versions.detekt.kotlin` = `2.4.10`. A `resolutionStrategy` on the `detekt` configuration holds every `org.jetbrains.kotlin` dependency at that version, so the app's own Kotlin `2.5.0` can't force-upgrade (and break) Detekt's internal toolchain.
2. **Why a build database?** A clean checkout needs PostgreSQL for schema introspection. Gradle can run offline when the required dependencies, tools and images are cached. The managed database still starts on demand.
3. **Why the odd dependency configurations in `platform/persistence`?** `flywayMigration` (driver only) keeps application classes off the migration classpath; `jooqCodegen(libs.postgresql)` gives the codegen task its driver; `runtimeOnly(libs.postgresql)` ships the driver in the app. Three separate needs, three scoped declarations.

## Source files (where this lives in the code)

- **Root build, convention, gates, locking:** [`build.gradle.kts`](../../build.gradle.kts) (the `buildscript {}`, `subprojects {}`, `spotless {}`, `detekt {}`, `configurations.named("detekt")`, and `dependencyLocking` blocks) and [`settings.gradle.kts`](../../settings.gradle.kts) (the 15 `include(...)` modules).
- **Version catalog:** [`gradle/libs.versions.toml`](../../gradle/libs.versions.toml) (`[versions]`/`[libraries]`/`[plugins]`, referenced as `libs.*`).
- **Codegen pipeline:** [`platform/persistence/build.gradle.kts`](../../platform/persistence/build.gradle.kts) (the `flyway {}`, `jooq {}`, `tasks.named("jooqCodegen"/"compileKotlin")` wiring) generating from [`platform/persistence/src/main/resources/db/migration`](../../platform/persistence/src/main/resources/db/migration) — see **Related:** [T1 — Data Model](T1-data-model.md).
- **Packaging & coverage:** [`app/build.gradle.kts`](../../app/build.gradle.kts) (`bootJar`, `bootRun` working dir, `kover` exclusion).
- **Style contract:** [`.editorconfig`](../../.editorconfig) (ktlint/IntelliJ) and [`config/detekt/detekt.yaml`](../../config/detekt/detekt.yaml) (the active ruleset).
- **Build/dev databases:** [`compose.yaml`](../../compose.yaml) (the codegen service and the separate runtime services).
- **Pinned toolchain & supply chain:** [`gradle/wrapper/gradle-wrapper.properties`](../../gradle/wrapper/gradle-wrapper.properties), plus the per-module `gradle.lockfile` files and `gradle/verification-metadata.xml` (not read in full here).
