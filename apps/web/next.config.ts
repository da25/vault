import type { NextConfig } from "next";

const isProd = process.env.NODE_ENV === "production";
const backend = new URL(process.env.VAULT_BACKEND_URL ?? `http://127.0.0.1:${process.env.SERVER_PORT ?? 8080}`);

if (isProd) {
  if ((backend.protocol !== "https:" && !["localhost", "127.0.0.1"].includes(backend.hostname)) || backend.username || backend.password) {
    throw new Error("VAULT_BACKEND_URL must be an HTTPS origin in production (or loopback HTTP for local prod builds)");
  }
} else if (!["localhost", "127.0.0.1"].includes(backend.hostname) || backend.protocol !== "http:" || backend.username || backend.password || backend.port === "0") {
  throw new Error("VAULT_BACKEND_URL must point to a loopback HTTP origin in development");
}

const config: NextConfig = {
  devIndicators: false,
  outputFileTracingRoot: process.cwd(),
  turbopack: { root: process.cwd() },
  async rewrites() {
    return [
      { source: "/api/:path*", destination: `${backend.origin}/api/:path*` },
      { source: "/oauth2/:path*", destination: `${backend.origin}/oauth2/:path*` },
      { source: "/login/oauth2/:path*", destination: `${backend.origin}/login/oauth2/:path*` },
      { source: "/logout", destination: `${backend.origin}/logout` },
    ];
  },
  images: {
    remotePatterns: [
      { protocol: "https", hostname: "image.tmdb.org", pathname: "/t/p/**" },
      { protocol: "https", hostname: "assets.fanart.tv", pathname: "/fanart/**" },
    ],
  },
};

export default config;
