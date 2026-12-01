# Vault

A local media library with horizontal artwork, card-anchored YouTube trailers and
direct Real-Debrid playback. Kotlin/Spring Boot, Next.js, PostgreSQL 18, Temporal and Spring AI.
Currently supports movies; TV playback and collections are deferred.

## Layout

- `apps/media-library/`: Kotlin/Spring Boot backend, Temporal workflows, migrations and OpenAPI spec; see its [setup guide](apps/media-library/README.md).
- `apps/web/`: Next.js Vault UI.
- Root: repo rules and CI.
- `.playground/`: ignored reference codebases, notes, experiments and helper scripts shared by
  the repository. Keep helpers in `.playground/scripts/`; application builds must not depend on it.

## Setup

Requires Java 25, Node.js 22+ and Docker Compose.

1. Configure and start the backend following [apps/media-library/README.md](apps/media-library/README.md).
2. Install and start the web app:

```sh
npm --prefix apps/web ci
npm --prefix apps/web run dev
```

Open [Vault](http://127.0.0.1:3000), sign in and connect your Real-Debrid account.
All listeners bind to loopback (`127.0.0.1`).

## Checks

### Backend (`apps/media-library`)

```sh
./gradlew spotlessCheck detekt test
```

Export the OpenAPI specification cleanly without starting a server:

```sh
./gradlew :app:exportOpenApi
```

### Frontend (`apps/web`)

```sh
npm --prefix apps/web run check:api-drift
npm --prefix apps/web run typecheck
npm --prefix apps/web run lint
npm --prefix apps/web test
npm --prefix apps/web run build
```

Regenerate API types from `apps/media-library/openapi.json` with `npm --prefix apps/web run generate:api` (no running backend required).

## Optional agent skills

Install only as needed, scoped to this project. Bundles and registrations are Git-ignored.

- [temporal-developer](https://github.com/temporalio/skill-temporal-developer)
- [frontend-design](https://github.com/anthropics/skills/tree/main/skills/frontend-design)
- [apple-design-principles](https://github.com/gowthamoleti/principlesofgreatdesign) — community skill
- [tanstack-query](https://github.com/tanstack-skills/tanstack-skills) — community skill

This product uses the TMDB API and is not endorsed or certified by TMDB.
