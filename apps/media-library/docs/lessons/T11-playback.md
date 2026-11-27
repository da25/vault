---
repo_head: 03ffcfb
generated_utc: 2026-11-27T12:57:06Z
note: >-
  Multi-module build; from this doc a source path is `../../<module>/src/...`. All sources below
  are tracked and committed at 03ffcfb — each sha is a snapshot. Re-hash (`shasum -a 256 <f>`)
  and re-check `git ls-files --error-unmatch <f>` before trusting; a mismatch means the code moved
  and this doc may be stale. There is no playback table in the schema; see "Where playback state lives".
sources:
  - path: features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackController.kt
    status: tracked / committed at 03ffcfb
    source_sha256: fe71ba1f2aeb34871b60971742676756048f1c5e75b598002c0bbaf1defe5eb9
    source_bytes: 3367
  - path: features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackService.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 778bbb1ca1559715b235a4e7bd3fd2d9c0fa2ee6206a14e0af7bbf77e83e7e28
    source_bytes: 6153
  - path: features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackTicketService.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 539da98c5d041a2cd90f95df11a162cda6870a06a14366818a91b7123aed9798
    source_bytes: 2574
  - path: features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackRepository.kt
    status: tracked / committed at 03ffcfb
    source_sha256: c56a4c05fc0c40de02512ffd3a69c375c00eb82c70153a94fcf9441590258a63
    source_bytes: 3604
  - path: features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackModels.kt
    status: tracked / committed at 03ffcfb
    source_sha256: a149e6973fb77858d9f7c46c6b0427cd74c572474f9629fbfacfa64dd3ab9c78
    source_bytes: 1510
  - path: features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackSettings.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 8ce97f78f3852cb785aa89d4eef240da1883f5b42c89f7c008fe526b895a0c6d
    source_bytes: 1666
  - path: features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 2c2e5db3fa93538518937f5487444bafbb8d2fe468c322595e04611357fd0b68
    source_bytes: 2473
  - path: platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt
    status: tracked / committed at 03ffcfb
    source_sha256: 416df946716cfedcb0974778b4a63b0b05e53bb6659e075d0e5c8821fdab3448
    source_bytes: 963
  - path: platform/persistence/src/main/resources/db/migration/V1__create_application.sql
    status: tracked / committed at 03ffcfb
    source_sha256: 68ef7a398013ea2bd01b1056d0e50fdde43525ffa0f759ff9a123f12e7f94edb
    source_bytes: 6866
---

# Thread 11 — Playback

`~9 min read.` **Axiom: how does the app hand a client a playable stream without ever exposing the
provider credentials — or even the credentialed stream URL — to that client?** The answer is a
**stateless, encrypted, short-lived ticket**: the credentialed download URL is sealed inside a blob
the client carries but cannot read or forge, redeemed through app-owned endpoints that re-check
liveness and 307-redirect to the provider. This thread owns that ticket model and the playback
routes; the provider read itself lives in [T5](T5-provider-adapters.md), the fence it rides on in [T6](T6-connections-and-reads.md).

**Related:** [A1 — Module Architecture](A1-module-architecture.md) · [T1 — Data Model](T1-data-model.md) · [T2 — Identity & Security](T2-identity-and-security.md) · [T5 — Provider Adapters](T5-provider-adapters.md) · [T6 — Connections & Reads](T6-connections-and-reads.md) · [T10 — HTTP API & Errors](T10-api-and-errors.md).

## The situation this thread solves

A browser media player (or an external app like VLC) needs a URL it can `GET` to stream video. The
only real stream lives behind the debrid provider, reachable through an **unrestrict** call that
requires the account's OAuth token. Two hard constraints collide:

- The token must **never** leave the connector module, let alone reach the client.
- A player cannot carry the app's session cookie or CSRF token — it just follows URLs. So the
  stream endpoint has to be reachable **without** a session, yet still be authorized to *this* user's
  *this* entry, and not become an open proxy.

The resolution is to split the problem: `POST /api/playback` runs **authenticated** (session + CSRF),
does all the owner-scoped work, and hands back two opaque URLs. Those URLs are reachable without a
session because the opaque segment **is** the credential — an encrypted ticket.

## Concepts first (the vocabulary this thread introduces)

**Playback ticket** — a self-contained, encrypted, URL-safe string that authorizes one redeem.
- It encodes a `PlaybackTicketPayload`: `entryId`, `connectionId`, `authorizationGeneration`, `purpose` (`PLAYLIST`/`STREAM`), `title`, `url` (the credentialed provider download URL), `expiresAt`.
- It is produced by sealing that payload with the shared Tink **AEAD** codec (`CredentialCodec`) and base64url-encoding the result — the same encryption used for stored provider credentials (→ [T2](T2-identity-and-security.md)).
- *Why a ticket at all:* it lets the stream endpoint be `permitAll` (no session) while still being a bearer the client cannot read, tamper with, or mint — the ciphertext is the authorization.

**Purpose binding (AEAD associated data)** — the ticket's purpose is cryptographically fused to it.
- `issue` passes `purpose.name` as the AEAD **associated data**; `validate(expected, …)` passes the expected purpose's name. Decryption fails if they differ, and the decoded `purpose` field is re-checked too.
- *Why:* a `PLAYLIST` ticket cannot be replayed at the `STREAM` endpoint (or vice-versa) — the two redeem paths are isolated even though both accept "a ticket".

**Liveness re-derivation (`isActive`)** — expiry is necessary but not sufficient; the ticket is re-validated against the live database at redeem.
- `PlaybackRepository.isActive(entryId, connectionId, authorizationGeneration)` checks the entry still exists, is still identified, and the connection's `authorization_generation` still matches.
- *Why:* if the account was reconnected (credentials rotated → new generation) or the entry deleted after the ticket was minted, a still-unexpired ticket must go dead. This is the **generation fence** from [T6](T6-connections-and-reads.md) applied at playback time.

**`PlayResult` (sealed)** — the two shapes `POST /api/playback` can return, discriminated by a `status` field.
- `Ready{playlistUrl, streamUrl}` — resolution succeeded; the two app-relative ticket URLs are ready to hand to a player.
- `ChooseFile{files: List<FileChoice>}` — the entry holds several selected videos and the caller sent no `fileId`; the client must pick one and call again.
- Jackson writes the discriminator as `"status": "ready"` / `"choose_file"` (`@JsonTypeInfo`), so the SPA branches on one field.

**The provider playback seam (`PlaybackSource` port, `PlayableSource` payload)** — the one path to the credentialed world. Mind the one-letter names:
- **`PlaybackSource`** is the app-facing *port* interface (declared in the connections feature). `playableSource(userId, connectionId, authorizationGeneration, sourceId)` returns a `PlayableSource`; `resolveStream(…, link)` returns a `ResolvedStream{filename, downloadUrl}`.
- **`PlayableSource`** is the *data class* it returns — the entry's `PlayableFile`s plus the per-file unrestrict `links`. (Same word stem, different thing: one is the port, one is its payload.)
- **`ProviderPlaybackSource`** is the Real-Debrid *implementation* of that port, living in the connector. It receives an ownership- and generation-fenced connection, injects the decrypted token *inside* the call, and hands back only the sanitized `PlayableSource`/`ResolvedStream` — the token never surfaces in this thread (→ [T5](T5-provider-adapters.md)).

## Where playback state lives

There is **no playback table, no playback session row, and no cache** — [`platform/persistence/src/main/resources/db/migration/V1__create_application.sql`](../../platform/persistence/src/main/resources/db/migration/V1__create_application.sql)
has nothing playback-specific, and `PlaybackTicketService` is explicitly documented as *stateless*.
Playback "state" is split across exactly two places that already exist:

1. **Inside the ticket** — the transient, request-specific facts (which entry, which generation, the
   resolved provider URL, when it expires) ride *in the encrypted blob the client holds*. The server
   keeps no copy. This is what makes playback multi-instance-safe: any instance can mint a ticket and
   any other can redeem it, because the only shared secret is the Tink key (→ [T2](T2-identity-and-security.md)), not a sticky session.
2. **Derived from the durable domain tables at redeem** — ownership, existence, and currency are
   re-read live from `debrid_entry` ⋈ `entry_identification` ⋈ `service_connection` via `isActive`.
   The ticket asserts nothing the DB can't still confirm.

So the design is **short-lived signed (encrypted) ticket + live liveness check**, not server-side
session state. The ticket is deliberately *not* a durable record: it expires (default 15 min), it is
never looked up, and losing it costs nothing — the client just calls `POST /api/playback` again.

```mermaid
sequenceDiagram
    actor P as Player (no session)
    actor C as SPA (session + CSRF)
    participant K as PlaybackController
    participant S as PlaybackService
    participant T as PlaybackTicketService
    participant R as PlaybackRepository (DB)
    participant PR as PlaybackSource port → ProviderPlaybackSource (holds token)

    C->>K: POST /api/playback {entryId, fileId?}
    K->>S: resolve(userId, entryId, fileId)
    S->>R: findOwnedEntry + isActive (ownership + generation fence)
    S->>PR: playableSource / resolveStream(link)  -- token injected here only
    PR-->>S: ResolvedStream{filename, downloadUrl}
    S->>T: issue(PLAYLIST), issue(STREAM)  -- seal downloadUrl in ticket
    S-->>C: PlayResult.Ready{playlistUrl, streamUrl}
    P->>K: GET /playlists/{ticket}.m3u8  (no session)
    K->>S: renderPlaylist(ticket, origin)
    S->>T: validate(PLAYLIST, ticket)
    S->>R: isActive(...)  -- re-check liveness
    S->>T: issueStreamFrom(payload)  -- fresh STREAM ticket
    S-->>P: #EXTM3U ... /streams/{streamTicket}
    P->>K: GET /streams/{streamTicket}
    K->>S: resolveStream(ticket)
    S->>T: validate(STREAM, ticket)
    S->>R: isActive(...)
    S-->>P: 307 redirect → provider downloadUrl (no-store, no-referrer)
```

## Routes

| Method · Route | Auth | Returns | Why it is shaped this way |
|---|---|---|---|
| `GET /api/media/{id}/entry-sizes` | session | `List<EntrySize>` | best-effort per-entry video byte size (so the SPA can show sizes before play); a provider failure yields `bytes = null`, logged and swallowed, never a `502` |
| `POST /api/playback` | session + CSRF | `PlayResult` | the only authenticated, owner-scoped step; does the provider read and mints the tickets |
| `GET /api/playback/playlists/{ticket}.m3u8` | ticket | `audio/x-mpegurl` body | `@Hidden`, `permitAll`; returns a one-entry M3U8 pointing at a freshly-minted stream ticket; `no-store`, `Referrer-Policy: no-referrer`, `Content-Disposition: attachment` |
| `GET,HEAD /api/playback/streams/{ticket}` | ticket | `307` → provider | `@Hidden`, `permitAll`; redirects to the credentialed `downloadUrl`; `HEAD` supported so players can probe; `no-store`, `no-referrer` |

**The playlist indirection is deliberate:** the `Ready` result gives the client *both* a playlist and
a direct stream URL, but the playlist, when fetched, mints a **new** stream ticket (`issueStreamFrom`)
rather than embedding the one from the POST. That keeps each stream ticket's clock fresh at the moment
a player actually starts, and re-asserts liveness at playlist-fetch time.

## The `resolve` decision path

`PlaybackService.resolve` is where "an entry" becomes "a playable link", and it refuses to guess:

1. **Own it or 404.** `findOwnedEntry` joins through `service_connection.user_id`; a miss throws `PlaybackEntryNotFound` (`404`) — "absent" and "not yours" are indistinguishable, so the id space isn't an oracle.
2. **Ask the provider.** `playableSource` returns selected files + their unrestrict links. If the counts disagree (`selected.size != links.size`) → `PlaybackUnavailable` (`409`) — the provider's own view is inconsistent.
3. **Find the videos.** Keep only *selected* files whose extension is in `app.playback.video-suffixes`. None → `PlaybackUnavailable`. (Format-only: it never guesses "the main file" or skips a `sample` by name — the project rule against inventing filename heuristics holds here too.)
4. **Disambiguate.** Several videos and no `fileId` → return `ChooseFile` (after an `isActive` re-check). Otherwise pick the sole video, or the one matching `fileId` (unknown id → `PlaybackUnavailable`).
5. **Unrestrict + sanity-check.** `resolveStream` turns the chosen link into a `ResolvedStream`; for a multi-file entry it verifies the returned `filename` matches the chosen file's basename, else `PlaybackUnavailable` ("a link for a different file").
6. **Fence, then mint.** A final `ensureActive`, then `issue` a `PLAYLIST` and a `STREAM` ticket over the resolved URL, and return `Ready`. The log records only `entryId` — never the URL.

## Example — resolving and redeeming

A signed-in user (`8d020a9e-89b8-4f02-856e-bf27009fddb6`) plays a single-video entry
`7ad97569-1c69-4e68-bb21-6faa73bf1162`, on connection `408b74e2-bb67-4676-b576-647a716f4c51`
at authorization generation `3bacfa0e-a554-4a56-b572-43e19bad24ef`.

Request:

```http
POST /api/playback
{ "entryId": "7ad97569-1c69-4e68-bb21-6faa73bf1162" }
```

One video, so no `ChooseFile`. The provider unrestrict yields a `downloadUrl` the client must never
see; it is sealed into two tickets and only the opaque URLs come back:

```json
{
  "status": "ready",
  "playlistUrl": "/api/playback/playlists/qZ3...PLAYLIST-ciphertext...x9.m3u8",
  "streamUrl":   "/api/playback/streams/aF7...STREAM-ciphertext...k2"
}
```

The `PLAYLIST` ticket's cleartext payload (which only the server, holding the Tink key, can read):

```json
{
  "entryId": "7ad97569-1c69-4e68-bb21-6faa73bf1162",          // FK → debrid_entry
  "connectionId": "408b74e2-bb67-4676-b576-647a716f4c51",     // FK → service_connection
  "authorizationGeneration": "3bacfa0e-a554-4a56-b572-43e19bad24ef", // the fence value at mint time
  "purpose": "PLAYLIST",                                      // bound as AEAD associated data
  "title": "entry display name",
  "url": "https://<provider-download-host>/...",              // credentialed; never leaves the server as JSON
  "expiresAt": "2026-11-27T13:12:06Z"                         // mint + app.playback.ticket-lifetime (15m)
}
```

The player fetches the playlist (no session). `validate(PLAYLIST, …)` decrypts and checks expiry +
purpose; `isActive(entry, connection, 3bacfa0e-…)` re-confirms the generation still matches; a fresh
`STREAM` ticket is minted and emitted:

```
#EXTM3U
#EXTINF:-1,entry display name
https://vault.example/api/playback/streams/bK9...fresh-STREAM...p4
```

The player then `GET`s that stream URL → `307` to the provider `downloadUrl`. If the user had meanwhile
reconnected the account (generation → some new UUID), `isActive` would fail and both redeems would
return `InvalidPlaybackTicket` (`410`), even though the ticket had not yet expired.

## Design notes

1. **Why encrypt the ticket instead of signing (HMAC) it?** The payload *contains a secret* — the credentialed provider `url`. A signed-but-plaintext token would expose it to anyone who holds the URL. AEAD gives confidentiality **and** integrity in one primitive, reusing the existing Tink key and `CredentialCodec` (→ [T2](T2-identity-and-security.md)); no new secret-management surface.
2. **Why no playback table?** A ticket is intrinsically ephemeral and single-redeem; persisting it would add a row to write, index, expire, and clean up for no gain. All the durable truth it would reference already lives in `debrid_entry` / `service_connection`, and `isActive` reads it live. Statelessness is also what lets any instance redeem any instance's ticket.
3. **Why `permitAll` on the ticket paths — isn't that an open door?** The ticket itself is the bearer credential: encrypted (unforgeable), purpose-bound, expiring, and liveness-fenced to one user's one entry. A session cookie would be *weaker* here, because a media player can't send one. The allowlist entries (`/api/playback/playlists/*`, `/api/playback/streams/*` in [T2](T2-identity-and-security.md)) exist precisely so the player can reach them cookieless.
4. **Why re-mint the stream ticket from the playlist (`issueStreamFrom`) instead of reusing the POST's?** It resets expiry to when playback truly begins and forces a fresh `isActive` check at that moment — a user may open the playlist minutes after resolving. Each redeem independently re-proves liveness.
5. **Hardening touches.** The M3U8 `title` has newlines collapsed to spaces so a crafted entry name can't inject playlist directives; responses are `no-store` and `Referrer-Policy: no-referrer` so the credentialed redirect target isn't cached or leaked via `Referer`; `entry-sizes` swallows provider errors to `null` rather than failing the whole list.

## Source files (by role)

- **Routes:** [`features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackController.kt`](../../features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackController.kt) — `POST /api/playback`, `entry-sizes`, and the two `@Hidden` ticket redeemers.
- **Orchestration:** [`features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackService.kt`](../../features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackService.kt) — the `resolve` decision path, `renderPlaylist`, `resolveStream`, `ensureActive`, video-format test.
- **Tickets:** [`features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackTicketService.kt`](../../features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackTicketService.kt) — stateless AEAD issue/validate, purpose binding, `issueStreamFrom`.
- **Reads + liveness:** [`features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackRepository.kt`](../../features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackRepository.kt) — owner-scoped entry lookups and `isActive` (the generation fence).
- **Models:** [`features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackModels.kt`](../../features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackModels.kt) — `PlayRequest`, `EntrySize`, `FileChoice`, the sealed `PlayResult`, `PlayableEntry`, and the three `DomainException` failures (`PlaybackEntryNotFound` 404, `PlaybackUnavailable` 409, `InvalidPlaybackTicket` 410 — mapped in [T10](T10-api-and-errors.md)).
- **Settings:** [`features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackSettings.kt`](../../features/playback/src/main/kotlin/vault/medialibrary/playback/PlaybackSettings.kt) — `ticketLifetime` (15m default), `maxTicketLength`, `playlistFilename`, `videoSuffixes`.
- **Provider seam:** the `PlaybackSource` port and its `ProviderPlaybackSource` implementation are both declared in [`features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt`](../../features/connections/src/main/kotlin/vault/medialibrary/connection/CapabilityPorts.kt), producing the `PlayableSource`/`ResolvedStream` payloads from [`platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt`](../../platform/common/src/main/kotlin/vault/medialibrary/provider/DebridContracts.kt); the RD implementation (unrestrict-link) lives in [T5](T5-provider-adapters.md).
- **Schema (evidence there is no playback table):** [`platform/persistence/src/main/resources/db/migration/V1__create_application.sql`](../../platform/persistence/src/main/resources/db/migration/V1__create_application.sql) — the single migration; playback rides on `debrid_entry` ⋈ `entry_identification` ⋈ `service_connection` only (→ [T1](T1-data-model.md)).

*(Provenance — per-file sha + tracked status — is in the frontmatter; all sources are committed at 03ffcfb.)*
