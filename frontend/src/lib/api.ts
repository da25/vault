import type { MovieRead, PlayRequest, PlayResponse, SyncStatus } from "@/types/movies";

const BASE = "";

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(BASE + path, init);
  if (!res.ok) {
    const text = await res.text().catch(() => res.statusText);
    throw new Error(`${res.status} ${text}`);
  }
  return res.json() as Promise<T>;
}

export function fetchMovies(
  sort: "added" | "title" = "added",
  includeDeleted = false,
): Promise<MovieRead[]> {
  const params = new URLSearchParams({ sort, include_deleted: String(includeDeleted) });
  return request<MovieRead[]>(`/api/movies?${params}`);
}

export function play(req: PlayRequest): Promise<PlayResponse> {
  return request<PlayResponse>("/api/play", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(req),
  });
}

export function triggerSync(): Promise<{ ok: boolean; message: string }> {
  return request("/api/sync", { method: "POST" });
}

export function triggerExtract(): Promise<{ ok: boolean; message: string }> {
  return request("/api/sync/extract", { method: "POST" });
}

export function getSyncStatus(): Promise<SyncStatus> {
  return request<SyncStatus>("/api/sync/status");
}
