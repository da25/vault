# Project rules

See [README.md](README.md) for setup, configuration and checks.

- Keep listeners loopback-only. Never commit credentials, databases, logs or private source data.
  Use synthetic upstreams and credentials in tests; database tests must use disposable schemas.
- FastAPI routes translate HTTP; typed clients validate provider responses; repositories own
  short atomic PostgreSQL transactions. Keep external API/model calls outside write transactions.
- Alembic owns the schema. PostgreSQL generates UUIDv7 entity IDs. Keep models and migrations aligned.
- Temporal Workflows are deterministic; I/O belongs in Activities. Effects are at least once:
  preserve idempotency, epoch/attempt/generation guards and successful-scan-only deletion.
  Keep accepted associations immutable. An interrupted identification attempt starts fresh.
- Use LLM tools for unstructured media identification. Preserve source names; do not introduce
  title regexes, normalizers, similarity thresholds or main-file guesses from filenames.
- Log whole flow objects under named keys with concise messages. Use the shared redaction
  serializer, including before logging is configured. Logs remain private despite redaction.
- Prefer existing framework/library behavior over custom infrastructure. Do not add hosting,
  queues, caches or compatibility layers without an agreed need.
- Preserve product behavior before removing code. Keep changes scoped; batch checks instead of
  restarting services after each small edit. No live sync/reset or commit without authorization.
- Optional skill sources are in README. Ignored playground notes are not runtime dependencies.
