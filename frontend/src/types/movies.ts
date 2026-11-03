export interface MovieRead {
  entry_id: number;
  folder_name: string;
  stream_url: string;
  rd_modified_at: string; // "2026-11-03 16:46:15"
  file_size: number; // bytes
  display_title: string;
  title: string;
  year: string;
  poster: string; // full TMDB URL or ""
  tmdb_id: number | null;
  overview: string | null;
  is_primary: boolean;
  is_deleted: boolean;
}

export interface SyncStatus {
  id: number;
  status: "running" | "completed" | "failed";
  started_at: string;
  finished_at: string | null;
  added: number;
  updated: number;
  restored: number;
  soft_deleted: number;
  total_active: number;
  error: string | null;
}

export interface PlayRequest {
  items: Array<{ title: string; url: string }>;
}

export interface PlayResponse {
  ok: boolean;
  playlist_url: string;
  count: number;
}
