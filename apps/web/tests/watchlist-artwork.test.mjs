import assert from "node:assert/strict";
import test from "node:test";
import { resolveArtworkSources } from "../src/features/vault/lib/artwork.ts";
import { watchlistQueryKey, watchlistToMedia } from "../src/features/vault/lib/watchlist.ts";

test("resolveArtworkSources wraps TMDB and Simkl HTTPS URLs through wsrv.nl with origin fallback", () => {
  const tmdb = "https://image.tmdb.org/t/p/w1280/abc.jpg";
  assert.deepEqual(resolveArtworkSources(tmdb), {
    primary: `https://wsrv.nl/?url=${encodeURIComponent(tmdb)}&w=960&we&output=webp&q=85&maxage=31d`,
    fallback: tmdb,
  });

  const simkl = "https://simkl.in/fanart/abc_mobile.webp";
  assert.deepEqual(resolveArtworkSources(simkl), {
    primary: `https://wsrv.nl/?url=${encodeURIComponent(simkl)}&w=960&we&output=webp&q=85&maxage=31d`,
    fallback: simkl,
  });

  const logo = "https://simkl.in/logos/abc_w.avif";
  assert.deepEqual(resolveArtworkSources(logo, { width: 480, trim: 10 }), {
    primary: `https://wsrv.nl/?url=${encodeURIComponent(logo)}&w=480&we&trim=10&output=webp&q=85&maxage=31d`,
    fallback: logo,
  });

  const cast = "https://image.tmdb.org/t/p/w300/face.jpg";
  assert.deepEqual(
    resolveArtworkSources(cast, {
      width: 240,
      height: 320,
      fit: "cover",
      align: "attention",
      quality: 82,
    }),
    {
      primary: `https://wsrv.nl/?url=${encodeURIComponent(cast)}&w=240&h=320&fit=cover&a=attention&we&output=webp&q=82&maxage=31d`,
      fallback: cast,
    },
  );
});

test("resolveArtworkSources emits responsive wsrv.nl srcSet when widths are provided", () => {
  const tmdb = "https://image.tmdb.org/t/p/w1280/abc.jpg";
  const resolved = resolveArtworkSources(tmdb, { width: 960, widths: [480, 720, 960] });
  assert.equal(
    resolved.srcSet,
    [
      `https://wsrv.nl/?url=${encodeURIComponent(tmdb)}&w=480&we&output=webp&q=85&maxage=31d 480w`,
      `https://wsrv.nl/?url=${encodeURIComponent(tmdb)}&w=720&we&output=webp&q=85&maxage=31d 720w`,
      `https://wsrv.nl/?url=${encodeURIComponent(tmdb)}&w=960&we&output=webp&q=85&maxage=31d 960w`,
    ].join(", "),
  );
  assert.equal(resolved.fallback, tmdb);

  const cast = "https://image.tmdb.org/t/p/w300/face.jpg";
  const castResolved = resolveArtworkSources(cast, {
    width: 240,
    widths: [120, 240],
    height: 320,
    fit: "cover",
    align: "attention",
    quality: 82,
  });
  assert.equal(
    castResolved.srcSet,
    [
      `https://wsrv.nl/?url=${encodeURIComponent(cast)}&w=120&h=160&fit=cover&a=attention&we&output=webp&q=82&maxage=31d 120w`,
      `https://wsrv.nl/?url=${encodeURIComponent(cast)}&w=240&h=320&fit=cover&a=attention&we&output=webp&q=82&maxage=31d 240w`,
    ].join(", "),
  );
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
    mediaId: "0194b8a0-0000-7000-8000-000000000042",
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
    id: "0194b8a0-0000-7000-8000-000000000042",
    type: "movie",
    title: "The Holdovers",
    backdropUrl: undefined,
    logoUrl: undefined,
    youtubeTrailerKey: "AhKLpJmHhIg",
    connectionIds: [],
    watchStatus: "PLAN_TO_WATCH",
    watched: false,
    releasedDate: "2023-10-27",
    runtimeMinutes: 133,
    genres: ["Comedy", "Drama"],
  });
});
