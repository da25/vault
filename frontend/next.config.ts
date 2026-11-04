import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  async rewrites() {
    return [
      {
        source: "/api/auth/:path*",
        destination: "http://localhost:8766/api/auth/:path*",
      },
      {
        source: "/api/stream/:path*",
        destination: "http://localhost:8766/api/stream/:path*",
      },
      {
        source: "/api/tmdb/:path*",
        destination: "http://localhost:8766/api/tmdb/:path*",
      },
      {
        source: "/api/:path*",
        destination: "http://localhost:8766/api/:path*",
      },
      {
        source: "/playlist.m3u8",
        destination: "http://localhost:8766/playlist.m3u8",
      },
    ];
  },
  images: {
    remotePatterns: [
      {
        protocol: "https",
        hostname: "image.tmdb.org",
        pathname: "/t/p/**",
      },
      {
        protocol: "https",
        hostname: "img.youtube.com",
        pathname: "/vi/**",
      },
      {
        protocol: "https",
        hostname: "assets.fanart.tv",
        pathname: "/fanart/**",
      },
    ],
  },
};

export default nextConfig;
