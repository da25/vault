---
repo_head: 03ffcfb
generated_utc: 2026-11-27T12:55:51Z
paths_relative_to: apps/media-library/
sources:
  - path: build.gradle.kts                  # root: plugins, shared convention, gates, locking
    status: tracked / committed at 03ffcfb
    sha256: 0f8426de08a634f0175943f68aee9f5162beae09e188554ee6f24171454bfefc
    bytes: 4704
  - path: settings.gradle.kts               # the 14 included modules
    status: tracked / committed at 03ffcfb
    sha256: 75b0ef888100d6cbbdcd37ea07930b21c5b522cc7c70bf77a0c2dd410a57ab30
    bytes: 400
  - path: gradle/libs.versions.toml         # the version catalog (libs.*)
    status: tracked / committed at 03ffcfb
    sha256: 6666d9ead6095bdeab8de85d136b9e48970a7dd56e6b46d546d74b32dea3b6b3
    bytes: 6481
  - path: platform/persistence/build.gradle.kts  # Flyway→jOOQ codegen lives here
    status: tracked / committed at 03ffcfb
    sha256: 7fffb2c6505a8d8146c8c3a3e1def8c9ac15ddf6887d99bc728c3536ee875896
    bytes: 2758
  - path: app/build.gradle.kts              # bootJar + kover config
    status: tracked / committed at 03ffcfb
    sha256: 3041563a93d7c5ab026cf5191b95e82c8fe6d66faab46d8d6522de62b0b55e53
    bytes: 2653
  - path: config/detekt/detekt.yaml         # the detekt ruleset
    status: tracked / committed at 03ffcfb
    sha256: 70c715530a59d0c48d9a8ec3a6707a8e2c3dcd4438c7c83f3ef9a998ec8c2bc4
    bytes: 1274
  - path: .editorconfig                     # ktlint/IntelliJ style contract
    status: tracked / committed at 03ffcfb
    sha256: 0f6fc78f0df3cc528ee58fc3b3be551fd10be0d0fcad8c286331d933c7a742a7
    bytes: 796
  - path: compose.yaml                      # the build/dev Postgres (+ Temporal)
    status: tracked / committed at 03ffcfb
    sha256: e6484c3ee802f73b1ce850b275f2f7c0568f605c02b4400cda6bd4f377521608
    bytes: 1157
  - path: gradle/wrapper/gradle-wrapper.properties  # pinned Gradle distribution
    status: tracked / committed at 03ffcfb
    sha256: 657c012357c5e4253e8c4f9341617644e4477ee74868b898950bb2904a075277
    bytes: 368
note: tracked status computed with `git ls-files --error-unmatch`; shas with
  `shasum -a 256`. The build is a multi-module Gradle project under active edit —
  these are committed at 03ffcfb. Each sha is a snapshot; re-hash
  and compare before trusting. A mismatch means the build changed and this doc may
  be stale. Per-module `gradle.lockfile` files and `gradle/verification-metadata.xml`
  are referenced but not individually hashed here.
---

# Thread X2 — Build & codegen pipeline (multi-module Gradle)

`~9 min read.` How a clean checkout of a **14-module** build (13 libraries + the `app` executable) turns
the migrated schema into typed Kotlin and compiles, where each module gets its shared settings, and how
versions, style, coverage and the dependency supply chain are pinned. Scope: the Gradle build only. The
module graph those edges describe is [A1 — Module Architecture](A1-module-architecture.md)'s; the schema
the generated types mirror is [T1 — Data Model](T1-data-model.md)'s.

**Related:** [A1 — Module Architecture](A1-module-architecture.md) (the modules this build wires) · [T1 — Data Model](T1-data-model.md) (the schema jOOQ generates from).

## Concepts first (the vocabulary this build assumes)

**Version catalog — one file names every dependency and version.** [`gradle/libs.versions.toml`](../../gradle/libs.versions.toml)
declares `[versions]`, `[libraries]` and `[plugins]`; build scripts reference them type-safely as
`libs.*` (`libs.plugins.spring.boot`, `libs.spring.boot.starter.webmvc`, `libs.versions.ktlint`).
- The intent is a single source of version truth across all 14 modules — no module hard-codes a coordinate or a number.
- Spring Boot and Spring AI versions are pinned once as BOMs (`spring-boot-dependencies`, `spring-ai-bom`); most starters then carry **no** version — the BOM supplies it.
- Only genuinely out-of-BOM libraries (Temporal, Tink, Resilience4j, WireMock, MockK, Kotest, ArchUnit, …) get an explicit `version.ref`.

**No `buildSrc`/`build-logic` — convention is applied inline in the root script.** The root
[`build.gradle.kts`](../../build.gradle.kts) `subprojects {}` block configures all 14 leaf modules in one place.
- It applies `kotlin.jvm`, `kotlin.plugin.spring` and `io.spring.dependency-management` to each leaf, plus `java-library` to every module except `app`.
- It sets the **Java 25** toolchain (`libs.versions.java`), imports both BOMs, turns on `javaParameters` (Spring AI tools read reflection parameter names) and `-Xjsr305=strict`, and adds the shared Kotlin/Jackson/test dependencies.
- The guard `if (childProjects.isNotEmpty()) return@subprojects` skips the implicit `platform`/`connectors`/`features` grouping projects (which have no build logic of their own), configuring only the 14 real leaves.
- *Trade-off:* a plain `subprojects {}` block is simpler than a convention plugin but is **not** reusable across builds and couples all modules to the root script's lifecycle — acceptable for one monolith, not for a many-repo org.

**Flyway migrate → jOOQ codegen → compile, scoped to one module.** Only
[`platform/persistence/build.gradle.kts`](../../platform/persistence/build.gradle.kts) applies the Flyway and jOOQ
plugins; it is the single module that generates typed SQL, and every other module reaches those types
through its `api` dependency on `platform:persistence`.
- `flywayMigrate` applies [`platform/persistence/src/main/resources/db/migration/V1__create_application.sql`](../../platform/persistence/src/main/resources/db/migration/V1__create_application.sql) to the build database, producing the catalog [T1 — Data Model](T1-data-model.md) describes.
- It runs under a dedicated `flywayMigration` configuration carrying **only the Postgres driver**, not the module's own classes — those classes depend on the jOOQ code generated in the *next* step, so loading them to migrate would be circular. `cleanDisabled = true` removes Flyway's destructive `clean`.
- `jooqCodegen` connects to the just-migrated DB and **introspects its live catalog**, emitting typed Kotlin into `build/generated-sources/jooq` (package `vault.medialibrary.jooq`). `includes` is an explicit allowlist of exactly the T1 tables + the `service_provider` enum; `isPojos` + `isKotlinNotNullPojoAttributes` make non-null Kotlin POJOs.
- The chain is declared as `compileKotlin dependsOn jooqCodegen dependsOn flywayMigrate`, and the migration directory is a `jooqCodegen` input (unchanged migrations ⇒ task up-to-date).

**Generated from the live schema, not parsed SQL.** jOOQ introspects the real `information_schema`/`pg_catalog`
rather than re-parsing the `.sql`, so the types are byte-for-byte what the migration *produced* — the
Postgres `service_provider` enum becomes a generated `ServiceProvider` with no hand-written enum to drift.

**Style gate — ktlint via Spotless, plus Detekt, run from the root.** The `spotless` and `detekt` plugins
are applied at the root (not `apply false`), aggregating across every module's sources.
- **Spotless/ktlint** (`libs.versions.ktlint` = `1.8.0`) owns formatting/layout, reading [`.editorconfig`](../../.editorconfig) (IntelliJ style, 120-col, chain + constructor wrapping, forced multiline if/else). Its `target` globs reach `app/`, `platform/*`, `connectors/*`, `features/*` sources and all `*.gradle.kts`.
- **Detekt** (`config/detekt/detekt.yaml`, `buildUponDefaultConfig = false`) runs a curated ruleset — `empty-blocks`, two `potential-bugs` rules, and a `style` group whose `BracesOnIfStatements` requires braces on every branch (ktlint then enforces their multiline layout); the rest flag unused imports/params/privates/variables. `source.setFrom(...)` lists each module's `main`/`test`/`testFixtures` trees; generated sources are excluded.

**Kover coverage — per module, diagnostic not a gate.** The `kover` plugin is applied in
[`app/build.gradle.kts`](../../app/build.gradle.kts) (not root), and its report **excludes `vault.medialibrary.jooq.*`**
— generated bindings are not behavior under test. No percentage threshold is imposed.

**Dependency locking + supply-chain pinning.** `allprojects { dependencyLocking { lockAllConfigurations() } }`
locks resolved versions for every configuration in every module.
- Each module writes its own `gradle.lockfile` (root + 14 modules); regenerate only via an intentional `./gradlew ... --write-locks` pass, never to silence a mismatch.
- `gradle/verification-metadata.xml` pins the **sha256 of every resolved artifact** (`verify-metadata = true`); the Gradle distribution itself is sha256-pinned in [`gradle/wrapper/gradle-wrapper.properties`](../../gradle/wrapper/gradle-wrapper.properties) (`gradle-9.7.0`).

## Pipeline (what a clean build does, and where)

```mermaid
flowchart LR
    db[("Postgres 18 (build DB)<br/>CODEGEN_JDBC_* · compose.yaml<br/>disposable, never prod")]
    subgraph persistence["platform/persistence (only module with Flyway+jOOQ)"]
      migrate["flywayMigrate<br/>applies V1__create_application.sql<br/>config = flywayMigration (driver only)"]
      codegen["jooqCodegen<br/>introspects live catalog<br/>→ build/generated-sources/jooq"]
      pcompile["compileKotlin (persistence)<br/>+ generated srcDir"]
    end
    others["other modules compileKotlin<br/>(depend on :platform:persistence api)"]
    gates["root: spotlessCheck · detekt"]
    cover["app: test → kover<br/>(jooq.* excluded)"]
    jar["app: bootJar<br/>runtime artifact"]

    db --> migrate --> codegen --> pcompile --> others
    others --> gates
    others --> cover
    gates --> jar
    cover --> jar
```
Arrows read downstream (produces / enables). The real Gradle wiring in `platform/persistence` is declared
in the opposite direction (`compileKotlin dependsOn jooqCodegen dependsOn flywayMigrate`), so each stage
can't start until the one to its left finished. The `db` node is a precondition the build does **not**
create — you start it (`docker compose up -d --wait`), then build.

## Plugins — role & why

| Plugin (catalog accessor) | Applied where | Role |
|---|---|---|
| `libs.plugins.kotlin.jvm` | each leaf (via `subprojects`) | Kotlin/JVM compile, Java 25 toolchain |
| `libs.plugins.kotlin.spring` | each leaf | opens Spring-managed classes (`final` by default) |
| `libs.plugins.spring.dependency.management` | each leaf | imports the two BOMs — one version source |
| `libs.plugins.spring.boot` | `app` only | `bootJar`/`bootRun` packaging + run |
| `libs.plugins.jooq.codegen` | `platform/persistence` only | the `jooqCodegen` task |
| `libs.plugins.flyway` | `platform/persistence` only | the `flywayMigrate` task (driver via dedicated config) |
| `libs.plugins.spotless` | root | ktlint format gate across all modules |
| `libs.plugins.detekt` | root | static analysis across all modules |
| `libs.plugins.kover` | `app` | coverage report (diagnostic) |

The root `buildscript {}` additionally loads `flyway-database-postgresql` onto the Gradle plugin
classpath (reading its version out of the catalog by regex), because Flyway loads its Postgres dialect
from the plugin classloader. **Codegen + Flyway are confined to `platform/persistence`; everything else is
packaging, shared convention, or gates.**

## Build databases — env & defaults

Resolved in `platform/persistence/build.gradle.kts` via `providers.environmentVariable(...)` with defaults:

| Variable | Default | Role |
|---|---|---|
| `POSTGRES_PORT` | `64345` | host port of the build Postgres (loopback, per `compose.yaml`) |
| `CODEGEN_JDBC_URL` | `jdbc:postgresql://127.0.0.1:${POSTGRES_PORT}/mydatabase` | Flyway + jOOQ connection |
| `CODEGEN_JDBC_USER` | `myuser` | build DB user |
| `CODEGEN_JDBC_PASSWORD` | `secret` | build DB password |
| `SPRING_DATASOURCE_*` | (runtime) | the **deployed app's** DB — deliberately unrelated to the above |

**`CODEGEN_JDBC_*` is a separate, disposable build database; never point build migrations at production.**
The `compose.yaml` Postgres service carries the matching `mydatabase`/`myuser`/`secret` defaults, binds
only `127.0.0.1`, and sets `org.springframework.boot.ignore: true` so the app's own config owns the
runtime connection.

## Worked example (a clean checkout, first `./gradlew build`)

1. **Start the build DB.** `docker compose up -d --wait` → Postgres 18 on `127.0.0.1:64345`, db `mydatabase`. Without it, step 3 fails at connect; Gradle never starts it for you.
2. **`:platform:persistence:flywayMigrate`** connects with `CODEGEN_JDBC_*`, applies `V1__create_application.sql`. The build DB now holds the T1 tables, sequence and `service_provider` enum.
3. **`:platform:persistence:jooqCodegen`** introspects that migrated catalog and writes Kotlin into `platform/persistence/build/generated-sources/jooq` — `ServiceProvider` from the enum and non-null POJOs/records for exactly the `includes` allowlist.
4. **`compileKotlin`** compiles `platform/persistence` with the generated srcDir; then every module that `api`-depends on `:platform:persistence` (identity, connections, inventory, …) compiles against those types.
5. **`check`** runs root `spotlessCheck` + `detekt` and `app`'s `test` → kover (`jooq.*` excluded); **`:app:bootJar`** packages the runnable artifact.

A second build with an unchanged migration directory skips regeneration — `jooqCodegen` declares that
directory as an input, so it stays up-to-date unless a migration changes.

## Design notes

1. **Why pin Detekt's compiler separately?** Detekt `2.0.0-alpha.6` embeds its own Kotlin compiler at `libs.versions.detekt.kotlin` = `2.4.10`. A `resolutionStrategy` on the `detekt` configuration holds every `org.jetbrains.kotlin` dependency at that version, so the app's own Kotlin `2.4.21` can't force-upgrade (and break) Detekt's internal toolchain.
2. **The honest trade-off — a DB is still a hard build input.** Because codegen introspects a *live* migrated schema rather than parsing SQL, a clean checkout **cannot compile offline**: `platform/persistence` must reach a running Postgres before anything downstream of it builds. That is the deliberate cost of types that are byte-for-byte what the migrations actually produced instead of a guess, and it is confined to the one module — modules that don't change still rebuild from the already-generated sources.
3. **Why the odd dependency configurations in `platform/persistence`?** `flywayMigration` (driver only) keeps application classes off the migration classpath; `jooqCodegen(libs.postgresql)` gives the codegen task its driver; `runtimeOnly(libs.postgresql)` ships the driver in the app. Three separate needs, three scoped declarations.

## Source files (where this lives in the code)

- **Root build, convention, gates, locking:** [`build.gradle.kts`](../../build.gradle.kts) (the `buildscript {}`, `subprojects {}`, `spotless {}`, `detekt {}`, `configurations.named("detekt")`, and `dependencyLocking` blocks) and [`settings.gradle.kts`](../../settings.gradle.kts) (the 14 `include(...)` modules).
- **Version catalog:** [`gradle/libs.versions.toml`](../../gradle/libs.versions.toml) (`[versions]`/`[libraries]`/`[plugins]`, referenced as `libs.*`).
- **Codegen pipeline:** [`platform/persistence/build.gradle.kts`](../../platform/persistence/build.gradle.kts) (the `flyway {}`, `jooq {}`, `tasks.named("jooqCodegen"/"compileKotlin")` wiring) generating from [`platform/persistence/src/main/resources/db/migration/V1__create_application.sql`](../../platform/persistence/src/main/resources/db/migration/V1__create_application.sql) — see **Related:** [T1 — Data Model](T1-data-model.md).
- **Packaging & coverage:** [`app/build.gradle.kts`](../../app/build.gradle.kts) (`bootJar`, `bootRun` working dir, `kover` exclusion).
- **Style contract:** [`.editorconfig`](../../.editorconfig) (ktlint/IntelliJ) and [`config/detekt/detekt.yaml`](../../config/detekt/detekt.yaml) (the active ruleset).
- **Build/dev databases:** [`compose.yaml`](../../compose.yaml) (the Postgres service the build migrates against; also Temporal for runtime).
- **Pinned toolchain & supply chain:** [`gradle/wrapper/gradle-wrapper.properties`](../../gradle/wrapper/gradle-wrapper.properties), plus the per-module `gradle.lockfile` files and `gradle/verification-metadata.xml` (not read in full here).

*(Provenance — per-file sha / tracked status — is in the frontmatter; several sources are committed at 03ffcfb.)*
