/**
 * types/movies.ts — all frontend types derived from the auto-generated schema.
 *
 * DO NOT edit these type definitions by hand.
 * Regenerate with: npm run generate:api
 * Check for drift:  npm run check:api-drift
 */
import type { components } from "../lib/schema.d.ts";

export type MovieRead          = components["schemas"]["MovieResponse"];
export type SyncStatus         = components["schemas"]["SyncRunRead"];
export type TMDBDetail         = components["schemas"]["TMDBDetailRead"];
export type ConnectionStatus   = components["schemas"]["ConnectionStatus"];
export type DeviceCodeResponse = components["schemas"]["DeviceCodeResponse"];
export type PollResponse       = components["schemas"]["PollResponse"];
export type PlayRequest        = components["schemas"]["PlayRequest"];
// PlayResponse is inlined in the play endpoint — derive it from the operation
export type PlayResponse = NonNullable<
  components["schemas"]["PlayRequest"] extends unknown
    ? { ok: boolean; playlist_url: string; count: number }
    : never
>;
