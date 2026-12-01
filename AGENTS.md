# Project rules

See [README.md](README.md) for setup, configuration and checks.

- Keep listeners loopback-only. Never commit credentials, databases, logs or private source data.
  Use synthetic upstreams and credentials in tests; database tests must use disposable schemas.
- HTTP controllers/routes translate HTTP; typed clients validate provider responses; repositories own
  short atomic PostgreSQL transactions. Keep external API/model calls outside write transactions.
- Kotlin uses Flyway and official jOOQ code generation. PostgreSQL generates
  UUIDv7 entity IDs. Keep models and migrations aligned; never edit generated jOOQ sources.
- Temporal Workflows are deterministic; I/O belongs in Activities. Effects are at least once:
  preserve idempotency, epoch/attempt/generation guards and successful-scan-only deletion.
  Keep accepted associations immutable. An interrupted identification attempt starts fresh.
- Imported source metadata is a first-observed snapshot; later scans update presence only.
  Each entry accepts exactly one media item. Identification observations are private read
  models, never execution queues; Temporal owns retries and final sync outcome totals.
- Use LLM tools for unstructured media identification. Preserve source names; do not introduce
  title regexes, normalizers, similarity thresholds or main-file guesses from filenames.
- Use structured, correlated logs with concise messages. Never log credentials, raw provider/model
  failure bodies or prompts. Kotlin uses Boot structured logging and safe boundary fields.
  Logs remain private despite redaction.
- The Kotlin backend requires Temporal and identification on every sync. Inject required clients/models
  directly and validate configuration at startup. Do not add enable flags, optional dependency
  lookups, disabled gateways or a scan-only mode. Tests supply synthetic required dependencies.
- Prefer existing framework/library behavior over custom infrastructure. Do not add hosting,
  queues, caches or compatibility layers without an agreed need.
- Use imports for types and functions in Kotlin code; use explicit import aliases for name collisions.
  Do not inline fully qualified package/class names. Leave required configuration strings and generated sources intact.
- Never stack multiple Kotlin annotations on one line; give each annotation its own line.
  Preserve annotation use-site targets and inline type-use annotations.
- Always use braces and multiline bodies for Kotlin if/else branches, including guards
  and conditional expressions. Keep else-if chains as `} else if (...) {`.
- Preserve product behavior before removing code. Keep changes scoped; batch checks instead of
  restarting services after each small edit. No live sync/reset or commit without authorization.
- Optional skill sources are in README. Ignored playground notes are not runtime dependencies.
- Keep scratch work, reference clones, downloaded archives, experiments and decision notes in
  the repository-root `.playground/`; do not create module-local playgrounds. Keep helper files
  together in `.playground/scripts/` without additional subfolders. Preserve playground contents
  unless the user approves the exact deletion scope.
