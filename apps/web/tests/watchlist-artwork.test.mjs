import assert from "node:assert/strict";
import test from "node:test";
import { resolveArtworkSources } from "../src/features/vault/lib/artwork.ts";
import { watchlistQueryKey, watchlistToMedia } from "../src/features/vault/lib/watchlist.ts";

test("resolveArtworkSources wraps TMDB, Fanart, and Simkl HTTPS URLs through wsrv.nl with origin fallback", () => {
  const tmdb = "https://image.tmdb.org/t/p/w1280/abc.jpg";
  assert.deepEqual(resolveArtworkSources(tmdb), {
    primary: `https://wsrv.nl/?url=${encodeURIComponent(tmdb)}&w=960&we&output=webp&q=85`,
    fallback: tmdb,
  });

  const fanart = "https://assets.fanart.tv/fanart/movies/123/moviebackground/bg.jpg";
  assert.deepEqual(resolveArtworkSources(fanart), {
    primary: `https://wsrv.nl/?url=${encodeURIComponent(fanart)}&w=960&we&output=webp&q=85`,
    fallback: fanart,
  });

  const simkl = "https://simkl.in/fanart/abc_mobile.webp";
  assert.deepEqual(resolveArtworkSources(simkl), {
    primary: `https://wsrv.nl/?url=${encodeURIComponent(simkl)}&w=960&we&output=webp&q=85`,
    fallback: simkl,
  });
});

test("resolveArtworkSources unwraps pre-proxied HTTPS wsrv.nl URLs (Simkl) for origin fallback", () => {
  const simklOrigin = "https://simkl.in/fanart/abc_mobile.webp";
  const proxied = `https://wsrv.nl/?url=${simklOrigin}&q=90`;
  assert.deepEqual(resolveArtworkSources(proxied), {
    primary: proxied,
    fallback: simklOrigin,
  });
});

test("resolveArtworkSources refuses non-HTTPS fallbacks inside wsrv.nl url parameter", () => {
  const httpFallback = "https://wsrv.nl/?url=http://simkl.in/fanart/abc.webp";
  assert.deepEqual(resolveArtworkSources(httpFallback), {
    primary: httpFallback,
    fallback: null,
  });

  const jsFallback = "https://wsrv.nl/?url=javascript:alert(1)";
  assert.deepEqual(resolveArtworkSources(jsFallback), {
    primary: jsFallback,
    fallback: null,
  });
});

test("resolveArtworkSources passes through other hosts and malformed URLs without fallback", () => {
  const other = "https://example.com/poster.webp";
  assert.deepEqual(resolveArtworkSources(other), { primary: other, fallback: null });

  const malformed = "not a valid url";
  assert.deepEqual(resolveArtworkSources(malformed), { primary: malformed, fallback: null });
});

test("watchlistQueryKey applies defaults and distinguishes sort and search", () => {
  assert.deepEqual(watchlistQueryKey(), ["watchlist", "RELEASED", ""]);
  assert.deepEqual(watchlistQueryKey({ sort: "TITLE", search: "dune" }), [
    "watchlist",
    "TITLE",
    "dune",
  ]);
});

test("watchlistToMedia normalizes nullable backdrop and trailer fields", () => {
  const mapped = watchlistToMedia({
    id: "simkl:42",
    simklId: 42,
    title: "The Holdovers",
    year: 2023,
    releasedDate: "2023-10-27",
    backdropUrl: null,
    logoUrl: null,
    youtubeTrailerKey: "AhKLpJmHhIg",
    simklUrl: "https://simkl.com/movies/42/the-holdovers",
    imdbId: "tt14849194",
    runtimeMinutes: 133,
    genres: ["Comedy", "Drama"],
  });

  assert.deepEqual(mapped, {
    id: "simkl:42",
    type: "movie",
    title: "The Holdovers",
    backdropUrl: undefined,
    logoUrl: undefined,
    youtubeTrailerKey: "AhKLpJmHhIg",
    connectionIds: [],
    watched: false,
    releasedDate: "2023-10-27",
    runtimeMinutes: 133,
    genres: ["Comedy", "Drama"],
  });
});
