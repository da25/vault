"use client";

import { ArrowUpRight, Check, Copy, LoaderCircle, Play } from "lucide-react";
import type { LibraryCopy } from "@/lib/api/vault.schemas";
import { supportsPlayback, type ConnectedAccount } from "../lib/linkedAccounts";
import { ProviderLogo } from "../ui/BrandLogos";
import { ReleaseSpecGlyphs, type SpecColumnMask } from "./MediaSpecGlyphs";

export interface EntryWithBadges {
  entry: LibraryCopy;
  badges: string[];
  sizeLabel: string;
}

export function MediaCopiesSection({
  title,
  entriesWithBadges,
  hasOverviewOrDirector,
  accountById,
  specColumns,
  longestSizeLabel,
  imdbId,
  isPlaybackPending,
  pendingAction,
  copiedKey,
  onPlayCopy,
  onCopyLink,
}: {
  title: string;
  entriesWithBadges: EntryWithBadges[];
  hasOverviewOrDirector: boolean;
  accountById: Map<string, ConnectedAccount>;
  specColumns: SpecColumnMask;
  longestSizeLabel: string;
  imdbId?: string | null;
  isPlaybackPending: boolean;
  pendingAction: { entryId: string; mode: "play" | "copy" } | null;
  copiedKey: string | null;
  onPlayCopy: (entry: LibraryCopy) => void;
  onCopyLink: (entry: LibraryCopy) => void;
}) {
  if (entriesWithBadges.length === 0 && !imdbId) return null;

  return (
    <section
      aria-label="Copies"
      className={`flex flex-col gap-2.5 ${
        entriesWithBadges.length > 0 && hasOverviewOrDirector ? "min-w-0" : "max-w-[660px]"
      }`}
    >
      {entriesWithBadges.map(({ entry, badges, sizeLabel }) => {
        const account = accountById.get(entry.connectionId);
        if (!supportsPlayback(account)) {
          return (
            <div
              key={entry.id}
              className="flex items-center gap-3 rounded-xl border border-white/[0.06] px-3 py-3"
            >
              <span className="min-w-0 flex-1 truncate text-sm" title={entry.name}>
                {entry.name}
              </span>
              <span className="text-xs text-white/60">Playback unavailable</span>
            </div>
          );
        }
        const isOpening =
          isPlaybackPending && pendingAction?.entryId === entry.id && pendingAction.mode === "play";
        const isCopying =
          isPlaybackPending && pendingAction?.entryId === entry.id && pendingAction.mode === "copy";
        const playCopied = copiedKey === `play:${entry.id}`;
        const copied = copiedKey === `copy:${entry.id}`;
        const tooltip = account ? `${entry.name} · ${account.accountName}` : entry.name;

        return (
          <div
            key={entry.id}
            className="group flex items-center justify-between gap-3 rounded-xl border border-white/[0.06] bg-transparent px-2.5 py-2 transition-[background-color,border-color] duration-150 hover:border-white/[0.15] hover:bg-white/[0.045]"
          >
            <button
              type="button"
              disabled={isPlaybackPending}
              onClick={() => onPlayCopy(entry)}
              title={tooltip}
              aria-label={`Play ${tooltip}`}
              className="flex min-w-0 flex-1 cursor-pointer items-center gap-3 text-left disabled:opacity-60"
            >
              <span className="grid h-8 w-8 shrink-0 place-items-center rounded-full bg-white/[0.09] text-white/85 transition-[transform,background-color,color] duration-150 group-hover:scale-[1.04] group-hover:bg-white group-hover:text-zinc-950">
                {isOpening ? (
                  <LoaderCircle size={13} className="animate-spin" aria-hidden="true" />
                ) : playCopied ? (
                  <Check size={13} aria-hidden="true" />
                ) : (
                  <Play
                    size={12}
                    fill="currentColor"
                    className="translate-x-[1px]"
                    aria-hidden="true"
                  />
                )}
              </span>

              <div className="flex min-w-0 flex-1 items-center gap-3">
                <ReleaseSpecGlyphs
                  resolution={entry.videoResolution}
                  badges={badges}
                  columns={specColumns}
                />
                {longestSizeLabel && (
                  <span className="inline-grid shrink-0 text-[12px] tabular-nums text-white/60">
                    <span
                      aria-hidden="true"
                      className="invisible col-start-1 row-start-1 select-none whitespace-nowrap"
                    >
                      {longestSizeLabel}
                    </span>
                    <span className="col-start-1 row-start-1 whitespace-nowrap text-right">
                      {sizeLabel}
                    </span>
                  </span>
                )}
                <span className="min-w-0 flex-1 truncate text-[12.5px] text-white/50 transition-colors group-hover:text-white/75">
                  {entry.name}
                </span>
              </div>

              {account && (
                <span
                  title={`${account.providerLabel} · ${account.accountName}`}
                  className="inline-flex shrink-0 opacity-70 transition-opacity group-hover:opacity-95"
                >
                  <ProviderLogo logoUrl={account.logoUrl} label={account.providerLabel} size={14} />
                </span>
              )}
            </button>

            <button
              type="button"
              disabled={isPlaybackPending}
              aria-label="Copy stream URL"
              title={copied ? "Copied stream URL" : "Copy stream URL"}
              onClick={() => onCopyLink(entry)}
              className="grid h-8 w-8 shrink-0 cursor-pointer place-items-center rounded-full text-white/55 transition-[background-color,color,transform] duration-150 hover:bg-white/[0.1] hover:text-white active:scale-[0.94] disabled:opacity-50"
            >
              {isCopying ? (
                <LoaderCircle size={13} className="animate-spin" aria-hidden="true" />
              ) : (
                <span className="inline-grid place-items-center">
                  <Copy
                    size={13}
                    aria-hidden="true"
                    className={`col-start-1 row-start-1 transition-[opacity,transform] duration-[180ms] ease-[cubic-bezier(0.22,1,0.36,1)] ${
                      copied ? "scale-75 opacity-0" : "scale-100 opacity-100"
                    }`}
                  />
                  <Check
                    size={13}
                    aria-hidden="true"
                    className={`col-start-1 row-start-1 text-emerald-300 transition-[opacity,transform] duration-[180ms] ease-[cubic-bezier(0.22,1,0.36,1)] ${
                      copied ? "scale-100 opacity-100" : "scale-75 opacity-0"
                    }`}
                  />
                </span>
              )}
            </button>
          </div>
        );
      })}

      {imdbId && (
        <div className={entriesWithBadges.length > 0 ? "pt-2" : ""}>
          <a
            href={`https://debridmediamanager.com/movie/${imdbId}`}
            target="_blank"
            rel="noreferrer"
            aria-label={`Open ${title} on Debrid Media Manager`}
            title="Open in Debrid Media Manager"
            className="group inline-flex h-9 items-center gap-2 rounded-full border border-white/[0.10] bg-white/[0.03] px-3.5 no-underline transition-[background-color,border-color] duration-150 hover:border-white/[0.24] hover:bg-white/[0.08]"
          >
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <img
              src="/logos/dmm.svg"
              alt="DMM"
              width={15}
              height={15}
              className="opacity-80 transition-opacity duration-150 group-hover:opacity-100"
            />
            <ArrowUpRight
              size={13}
              aria-hidden="true"
              className="text-white/55 transition-[transform,color] duration-150 group-hover:translate-x-[1px] group-hover:-translate-y-[1px] group-hover:text-white/90"
            />
          </a>
        </div>
      )}
    </section>
  );
}
