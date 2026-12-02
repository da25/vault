# Vault

A personal media library with horizontal artwork, card-anchored YouTube trailers, AI-assisted title identification, and direct Real-Debrid playback.

Built with **Kotlin 2.4 / Spring Boot 4.2 (Java 25)**, **Next.js 16**, **PostgreSQL 18**, **Temporal**, and **Spring AI (Vertex AI / OpenAI)**.

> Currently supports movies; TV playback and collections are planned.

---

## Repository Layout

- `apps/media-library/` — Kotlin/Spring Boot backend, Temporal sync & identification workflows, Flyway migrations, jOOQ persistence, and OpenAPI spec ([backend setup](apps/media-library/README.md)).
- `apps/web/` — Next.js frontend and same-origin API/OAuth2 proxy.
- `infra/terraform/` — Declarative GCP Infrastructure as Code (APIs, Artifact Registry, IAM, Temporal Serverless Worker invoker, keyless GitHub OIDC WIF, billing budget).
- `.github/` — Gated CI/CD (`Checks & Deploy`), Dependabot, and `CODEOWNERS`.

---

## Production Architecture (Scale-to-Zero)

- **Frontend (`apps/web`):** Deployed on **Vercel** (proxies `/api/*` and `/oauth2/*` to the backend via `VAULT_BACKEND_URL`).
- **Backend API & Workers (`apps/media-library`):** Single multi-stage layered Java 25 (G1GC) container running on **Google Cloud Run Gen2** (HTTP API service) and **Cloud Run Worker Pools** (scaled `0 → N → 0` by **Temporal Cloud** Serverless Workers).
- **Database:** **AlloyDB Express** (PostgreSQL 18, scale-to-zero) connected via passwordless IAM authentication through the AlloyDB Auth Proxy sidecar.
- **CI/CD:** Pull requests and pushes to `main` are gated by `frontend-checks`, `backend-checks`, and `security` (`gitleaks` + `npm audit` + PR dependency review). Production deploys use keyless GitHub OIDC Workload Identity Federation, GitHub Environment secrets, and SLSA build provenance attestations.

See [infra/terraform/README.md](infra/terraform/README.md) to provision a new environment from scratch.

---

## Local Development

Requires **Java 25**, **Node.js 24** (see `.nvmrc`), and **Docker Compose**.

1. Configure and start the backend following [apps/media-library/README.md](apps/media-library/README.md).
2. Install dependencies and start the web app:

```sh
npm --prefix apps/web ci
npm --prefix apps/web run dev
```

Open [http://127.0.0.1:3000](http://127.0.0.1:3000), sign in with Google, and connect your Real-Debrid account. All local listeners bind to loopback (`127.0.0.1`).

---

## Checks

### Backend (`apps/media-library`)

```sh
./gradlew spotlessCheck detekt test
```

Export the OpenAPI specification without starting a server:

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

Regenerate TypeScript API types from `apps/media-library/openapi.json` with:

```sh
npm --prefix apps/web run generate:api
```

---

*This product uses the TMDB API and is not endorsed or certified by TMDB.*
