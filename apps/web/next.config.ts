import type { NextConfig } from "next";

const isProd = process.env.NODE_ENV === "production";
const backend = new URL(
  process.env.VAULT_BACKEND_URL ?? `http://127.0.0.1:${process.env.SERVER_PORT ?? 8080}`,
);

if (isProd) {
  if (
    (backend.protocol !== "https:" && !["localhost", "127.0.0.1"].includes(backend.hostname)) ||
    backend.username ||
    backend.password
  ) {
    throw new Error(
      "VAULT_BACKEND_URL must be an HTTPS origin in production (or loopback HTTP for local prod builds)",
    );
  }
} else if (
  !["localhost", "127.0.0.1"].includes(backend.hostname) ||
  backend.protocol !== "http:" ||
  backend.username ||
  backend.password ||
  backend.port === "0"
) {
  throw new Error("VAULT_BACKEND_URL must point to a loopback HTTP origin in development");
}

const securityHeaders = [
  { key: "Strict-Transport-Security", value: "max-age=63072000; includeSubDomains; preload" },
  { key: "X-Content-Type-Options", value: "nosniff" },
  { key: "X-Frame-Options", value: "DENY" },
  { key: "Referrer-Policy", value: "strict-origin-when-cross-origin" },
  { key: "Permissions-Policy", value: "camera=(), microphone=(), geolocation=()" },
];

const config: NextConfig = {
  reactCompiler: true,
  poweredByHeader: false,
  devIndicators: false,
  experimental: {
    optimizePackageImports: ["@base-ui/react"],
  },
  env: {
    NEXT_PUBLIC_GIT_SHA: process.env.VERCEL_GIT_COMMIT_SHA ?? process.env.GITHUB_SHA ?? "dev",
    NEXT_PUBLIC_VERCEL_DEPLOYMENT_ID: process.env.VERCEL_DEPLOYMENT_ID ?? "",
  },
  outputFileTracingRoot: process.cwd(),
  turbopack: { root: process.cwd() },
  async headers() {
    return [
      {
        source: "/:path*",
        headers: securityHeaders,
      },
      {
        source: "/logos/:path*",
        headers: [
          {
            key: "Cache-Control",
            value: "public, max-age=2592000, stale-while-revalidate=86400",
          },
        ],
      },
    ];
  },
  async rewrites() {
    return [
      { source: "/api/:path*", destination: `${backend.origin}/api/:path*` },
      { source: "/oauth2/:path*", destination: `${backend.origin}/oauth2/:path*` },
      { source: "/login/oauth2/:path*", destination: `${backend.origin}/login/oauth2/:path*` },
      { source: "/logout", destination: `${backend.origin}/logout` },
    ];
  },
  images: {
    minimumCacheTTL: 2678400, // 31 days — TMDB/Simkl artwork are immutable CDN assets
    remotePatterns: [
      { protocol: "https", hostname: "image.tmdb.org", pathname: "/t/p/**" },
      { protocol: "https", hostname: "simkl.in", pathname: "/**" },
    ],
  },
};

export default config;
