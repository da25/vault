import type { Metadata, Viewport } from "next";
import type { ReactNode } from "react";
import { getFrontendBuildSha } from "@/lib/http";
import "./globals.css";
import { DeferredTelemetry } from "./DeferredTelemetry";
import { Providers } from "./providers";

export const viewport: Viewport = {
  themeColor: "#08080a",
};

export const metadata: Metadata = {
  title: "Vault",
  description: "Vault",
  other: {
    "vault-build": getFrontendBuildSha(),
  },
};

export default function RootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="en" data-scroll-behavior="smooth">
      <head>
        <link rel="preconnect" href="https://wsrv.nl" />
        <link rel="dns-prefetch" href="https://wsrv.nl" />
      </head>
      <body>
        <Providers>{children}</Providers>
        <DeferredTelemetry />
      </body>
    </html>
  );
}
