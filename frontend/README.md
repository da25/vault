# Vault frontend

Next.js App Router with TanStack Query and a generated FastAPI client. See the [project README](../README.md) for startup and verification.

Canonical UI components live in `src/features/media`: `MediaLibrary`, `MediaCard`, and `DebridEntryPicker`. The media API accepts only `type=movie`. Unlinked entries are read-only; manual association controls have been removed. All pages load automatically, with ID deduplication during sync and refresh on completion.
