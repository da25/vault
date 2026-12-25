const WSRV_PROXIED_HOSTS = new Set(["assets.fanart.tv", "image.tmdb.org"]);

export interface ArtworkSources {
  primary: string;
  fallback: string | null;
}

/**
 * Resolves a raw artwork URL into a primary (wsrv.nl WebP) URL and an optional direct HTTPS
 * origin fallback so both pre-wrapped Simkl URLs and direct TMDB/Fanart URLs degrade gracefully.
 */
export function resolveArtworkSources(rawUrl: string): ArtworkSources {
  try {
    const parsed = new URL(rawUrl);
    if (parsed.protocol === "https:" && parsed.hostname === "wsrv.nl") {
      const origin = parsed.searchParams.get("url");
      if (origin) {
        const originParsed = new URL(origin);
        if (originParsed.protocol === "https:") {
          return { primary: rawUrl, fallback: origin };
        }
      }
      return { primary: rawUrl, fallback: null };
    }
    if (parsed.protocol === "https:" && WSRV_PROXIED_HOSTS.has(parsed.hostname)) {
      return {
        primary: `https://wsrv.nl/?url=${encodeURIComponent(rawUrl)}&w=960&we&output=webp&q=85`,
        fallback: rawUrl,
      };
    }
    return { primary: rawUrl, fallback: null };
  } catch {
    return { primary: rawUrl, fallback: null };
  }
}
