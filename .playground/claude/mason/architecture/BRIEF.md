# Shared brief for analysis agents (read fully before starting)

## Context
"Vault" is a private movie library: a person links external services (Real-Debrid inventory, Simkl watchlist/watch status),
imports their inventory, an LLM identifies which movie each file is (TMDB for metadata), and the user browses a library,
picks a copy and plays it. Backend: Kotlin, Spring Boot 4.2, jOOQ + Flyway + Postgres 18, Temporal (kept), Spring AI.
Web: Next.js app in apps/web consuming a generated OpenAPI client. NOTHING IS IN PRODUCTION: API, DB schema, migrations,
names, structure may all change freely. The redesign is from first principles, with no loyalty to current names or structure.

## The code, as ONE analysis file
/Users/I533118/personal/code/github.com/da25/vault/apps/media-library/app/src/main/kotlin/vault/medialibrary/MediaLibrary.kt
(10,988 lines, 185 former files concatenated; each part starts with `// ===== FileName.kt =====`, package `vault.medialibrary`.)
Slice index: /Users/I533118/personal/code/github.com/da25/vault/.playground/claude/mason/architecture/slices.tsv
(columns: former module, file, start line, end line, lines). Read only YOUR slices, with Read offset/limit, or use rg -n.
Other inputs: db migrations in apps/media-library/app/src/main/resources/db/migration (V1..V18), config in
app/src/main/resources/application.yaml, apps/media-library/openapi.json, tests in apps/media-library/app/src/test/kotlin,
docs (partly stale) apps/media-library/docs/ARCHITECTURE.md (its "Write protocols" section lists correctness rules worth keeping),
web in apps/web/src. Dependency versions: apps/media-library/gradle/libs.versions.toml.

## What the owner wants (the lens for your analysis)
- Think at 10,000 feet: what data do we hold, what do we fetch, what are the real query patterns? Let structure follow from that.
- Semantics are the top priority: one precise, general name per concept. Today "service provider / provider / connection /
  linked account / capability / service" overlap and are placed ad hoc; capability ports live in `connections`; statuses and enums
  proliferate; many near-duplicate data classes, mappers and one-repository-per-noun patterns; no uniform data-access pattern;
  folders mix concepts. Reduce code and concept count. Prefer upstream statuses where they exist, otherwise few canonical own enums.
- Treat design patterns, typed/sealed models, functional and monoidal structure, and libraries (Arrow, Guava, Commons, kotlinx
  collections, MapStruct, jOOQ features...) as TOOLS that must earn their place by deleting code or removing a class of bugs. Do not
  over-engineer prematurely. (Lombok does not apply: this is Kotlin.)
- Decisions already made: keep Temporal; small role interfaces per integration role (inventory, watch status, playback), discovered by
  Spring, with ONE canonical registration/lookup; features that cost much code but may not be essential are PROPOSED as cuts with a cost
  estimate, never silently removed.
- Correctness rules in ARCHITECTURE.md (atomic inventory publication, grant generations, leases, owner-scoped identification, fenced
  watch writes, remote calls outside transactions) are behavior to PRESERVE even if names and structure change. Flag any you find.

## Rules
- READ-ONLY on the repo. Do not edit, build, run Docker/Gradle, or touch git. Your ONLY write is your output file named in your task.
- Be token-efficient and precise: cite `MediaLibrary.kt:LINE` or file:line; give counts. Do NOT paste code beyond ~5 lines; describe it.
- Be concrete and opinionated; when you recommend, say what disappears. Separate facts (cited) from judgments.
- Output markdown, at most ~450 lines. End with the three sections: `## Candidate cuts` (item, est. lines removed, risk),
  `## Invariants to preserve`, `## Open questions for the owner`.
