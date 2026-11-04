/**
 * api.ts — typed API functions backed by openapi-fetch.
 *
 * All types are derived from the auto-generated schema.d.ts.
 * To regenerate after backend changes: npm run generate:api
 * To check for drift:                  npm run check:api-drift
 */
import { apiClient } from "./client";
import type { MovieRead, SyncStatus, TMDBDetail, ConnectionStatus, DeviceCodeResponse, PollResponse } from "@/types/movies";

// ── Auth ──────────────────────────────────────────────────────────────────────

export async function getRDStatus(): Promise<ConnectionStatus> {
  const { data, error } = await apiClient.GET("/api/auth/rd/me", {});
  if (error) throw new Error(JSON.stringify(error));
  return data as ConnectionStatus;
}

export async function initiateRDConnect(): Promise<DeviceCodeResponse> {
  const { data, error } = await apiClient.POST("/api/auth/rd", {});
  if (error) throw new Error(JSON.stringify(error));
  return data as DeviceCodeResponse;
}

export async function pollRDStatus(deviceCode: string): Promise<PollResponse> {
  const { data, error } = await apiClient.GET("/api/auth/rd/status", {
    params: { query: { device_code: deviceCode } },
  });
  if (error) throw new Error(JSON.stringify(error));
  return data as PollResponse;
}

export async function disconnectRD(): Promise<{ ok: boolean }> {
  const { data, error } = await apiClient.DELETE("/api/auth/rd", {});
  if (error) throw new Error(JSON.stringify(error));
  return data as { ok: boolean };
}

// ── Movies ────────────────────────────────────────────────────────────────────

export async function fetchMovies(sort: "added" | "title" = "added"): Promise<MovieRead[]> {
  const { data, error } = await apiClient.GET("/api/movies", {
    params: { query: { sort } },
  });
  if (error) throw new Error(JSON.stringify(error));
  return (data ?? []) as MovieRead[];
}

export async function play(req: { items: Array<{ title: string; url: string }> }): Promise<{ ok: boolean; playlist_url: string; count: number }> {
  const { data, error } = await apiClient.POST("/api/play", { body: req as never });
  if (error) throw new Error(JSON.stringify(error));
  return data as { ok: boolean; playlist_url: string; count: number };
}

// ── Sync ──────────────────────────────────────────────────────────────────────

export async function triggerSync(): Promise<{ ok: boolean; message: string }> {
  const { data, error } = await apiClient.POST("/api/sync", {});
  if (error) throw new Error(JSON.stringify(error));
  return data as { ok: boolean; message: string };
}

export async function getSyncStatus(): Promise<SyncStatus> {
  const { data, error } = await apiClient.GET("/api/sync/status", {});
  if (error) throw new Error(JSON.stringify(error));
  return data as SyncStatus;
}

// ── TMDB ──────────────────────────────────────────────────────────────────────

export async function fetchTMDBDetail(tmdbId: number): Promise<TMDBDetail> {
  const { data, error } = await apiClient.GET("/api/tmdb/{tmdb_id}", {
    params: { path: { tmdb_id: tmdbId } },
  });
  if (error) throw new Error(JSON.stringify(error));
  return data as TMDBDetail;
}

// ── Versions ──────────────────────────────────────────────────────────────────

export async function fetchVersions(movieId: number) {
  const r = await fetch(`/api/movies/versions/${movieId}`);
  if (!r.ok) throw new Error("Failed to load versions");
  return r.json() as Promise<Array<{
    entry_id: number;
    priority: number | null;
    file_size: number;
    quality: string | null;
    codec: string | null;
    edition: string | null;
    folder_name: string;
    stream_url: string;
    rd_link_available: boolean;
  }>>;
}
