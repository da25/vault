"use client";

import { useSyncExternalStore } from "react";
import { ArrowUpRight } from "lucide-react";
import {
  buildCommitUrl,
  formatShortBuildSha,
  getBackendBuildSha,
  getFrontendBuildSha,
  subscribeBackendBuildSha,
} from "@/lib/http";
import { DockRightControls } from "../shell/DockRightControls";
import { DockBackButton, VaultDock } from "../shell/ShelfControls";
import { VaultPageTransition } from "../ui/VaultViewTransition";

const REPO_URL = "https://github.com/da25/vault";

function BuildRow({ label, sha }: { label: string; sha: string | null }) {
  const shortSha = sha ? formatShortBuildSha(sha) : null;
  const href = sha ? buildCommitUrl(sha) : null;

  if (!shortSha || !href) {
    return (
      <div className="flex items-center justify-between py-3.5 text-[13.5px]">
        <span className="text-white/55">{label}</span>
        <span className="font-mono text-[13px] text-white/45">—</span>
      </div>
    );
  }

  return (
    <a
      href={href}
      target="_blank"
      rel="noreferrer"
      className="flex items-center justify-between py-3.5 text-[13.5px] no-underline transition-colors hover:text-white"
    >
      <span className="text-white/55">{label}</span>
      <span className="inline-flex items-center gap-1 font-mono text-[13px] text-white/80">
        {shortSha}
        <ArrowUpRight size={12} className="text-white/40" aria-hidden="true" />
      </span>
    </a>
  );
}

/** `/about` route view: minimal editorial hairline rows for build metadata and attribution. */
export function AboutPage() {
  const frontendBuildSha = getFrontendBuildSha();
  const backendBuildSha = useSyncExternalStore(
    subscribeBackendBuildSha,
    getBackendBuildSha,
    () => null,
  );

  return (
    <div className="vault-app">
      <VaultDock left={<DockBackButton />} right={<DockRightControls />} />

      <VaultPageTransition>
        <main className="vault-container pb-16 pt-10 sm:pt-12">
          <div className="mx-auto flex max-w-[600px] flex-col gap-8">
            <h1 className="m-0 text-[28px] font-semibold tracking-[-0.03em] text-white">Vault</h1>

            <div className="divide-y divide-white/[0.07] border-y border-white/[0.07]">
              <BuildRow label="Web" sha={frontendBuildSha} />
              <BuildRow label="API" sha={backendBuildSha} />
              <a
                href={REPO_URL}
                target="_blank"
                rel="noreferrer"
                className="flex items-center justify-between py-3.5 text-[13.5px] no-underline transition-colors hover:text-white"
              >
                <span className="text-white/55">Source</span>
                <span className="inline-flex items-center gap-1 text-[13px] text-white/80">
                  da25/vault
                  <ArrowUpRight size={12} className="text-white/40" aria-hidden="true" />
                </span>
              </a>
            </div>

            <p className="m-0 text-[12.5px] leading-relaxed text-white/35">
              Metadata by TMDB and Simkl. Uses the TMDB API but is not endorsed or certified by
              TMDB.
            </p>
          </div>
        </main>
      </VaultPageTransition>
    </div>
  );
}
