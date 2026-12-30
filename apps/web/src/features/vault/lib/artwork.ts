const WSRV_PROXIED_HOSTS = new Set(["image.tmdb.org", "simkl.in"]);
const DEFAULT_ARTWORK_WIDTH = 960;
const DEFAULT_ARTWORK_QUALITY = 85;
const ARTWORK_CACHE_MAX_AGE = "31d";

export interface ArtworkSources {
  primary: string;
  srcSet?: string;
  fallback: string | null;
}

export interface ArtworkOptions {
  width?: number;
  widths?: readonly number[];
  height?: number;
  fit?: "cover" | "contain";
  align?: "attention" | "entropy" | "center";
  trim?: number;
  quality?: number;
}

function buildWsrvUrl(rawUrl: string, options: ArtworkOptions | undefined, width: number): string {
  const quality = options?.quality ?? DEFAULT_ARTWORK_QUALITY;
  const parts = [`url=${encodeURIComponent(rawUrl)}`, `w=${width}`];
  if (options?.height) {
    const baseWidth = options.width ?? DEFAULT_ARTWORK_WIDTH;
    const scaledHeight =
      width === baseWidth ? options.height : Math.round((options.height * width) / baseWidth);
    parts.push(`h=${scaledHeight}`);
  }
  if (options?.fit) parts.push(`fit=${options.fit}`);
  if (options?.align) parts.push(`a=${options.align}`);
  parts.push("we");
  if (options?.trim) parts.push(`trim=${options.trim}`);
  parts.push("output=webp", `q=${quality}`, `maxage=${ARTWORK_CACHE_MAX_AGE}`);
  return `https://wsrv.nl/?${parts.join("&")}`;
}

function buildSrcSet(rawUrl: string, options?: ArtworkOptions): string | undefined {
  if (!options?.widths || options.widths.length === 0) return undefined;
  return options.widths.map((w) => `${buildWsrvUrl(rawUrl, options, w)} ${w}w`).join(", ");
}

/**
 * Resolves a raw artwork URL into a primary (wsrv.nl WebP) URL, optional responsive `srcSet`,
 * and an optional direct HTTPS origin fallback so Simkl and TMDB URLs degrade gracefully.
 */
export function resolveArtworkSources(rawUrl: string, options?: ArtworkOptions): ArtworkSources {
  try {
    const parsed = new URL(rawUrl);
    if (parsed.protocol === "https:" && parsed.hostname === "wsrv.nl") {
      const origin = parsed.searchParams.get("url");
      if (origin) {
        const originParsed = new URL(origin);
        if (originParsed.protocol === "https:") {
          const srcSet = buildSrcSet(origin, options);
          return srcSet
            ? { primary: rawUrl, srcSet, fallback: origin }
            : { primary: rawUrl, fallback: origin };
        }
      }
      return { primary: rawUrl, fallback: null };
    }
    if (parsed.protocol === "https:" && WSRV_PROXIED_HOSTS.has(parsed.hostname)) {
      const width = options?.width ?? DEFAULT_ARTWORK_WIDTH;
      const primary = buildWsrvUrl(rawUrl, options, width);
      const srcSet = buildSrcSet(rawUrl, options);
      return srcSet ? { primary, srcSet, fallback: rawUrl } : { primary, fallback: rawUrl };
    }
    return { primary: rawUrl, fallback: null };
  } catch {
    return { primary: rawUrl, fallback: null };
  }
}
