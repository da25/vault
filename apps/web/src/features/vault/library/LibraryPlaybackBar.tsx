"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { VaultError } from "@/lib/http";
import { getListConnectionsQueryKey, useCreatePlayback } from "@/lib/api/vault";
import { feedback } from "../lib/feedback";
import { extractReleaseBadges, formatBytes, launchInPlayer } from "../lib/preferences";
import { mediaEntriesQuery } from "../lib/queries";
import { useCopyFeedback } from "../lib/useCopyFeedback";
import { useVaultShell } from "../shell/VaultShellContext";
import { ProviderLogo } from "../ui/BrandLogos";
import { PillScroller } from "../ui/PillScroller";

/** Library playback footer for `TrailerStage`; mounts Debrid entry + playback hooks only for Library items. */
export function LibraryPlaybackBar({
  mediaId,
  connectionIds,
}: {
  mediaId: string;
  connectionIds: string[];
}) {
  const client = useQueryClient();
  const { debridAccounts, player, sound } = useVaultShell();
  const { copiedKey, markCopied } = useCopyFeedback<string>();

  const entries = useQuery(mediaEntriesQuery(mediaId, connectionIds));
  const play = useCreatePlayback({
    mutation: {
      onSuccess: (result, { data: { entryId } }) => {
        void launchInPlayer(player, result.streamUrl)
          .then((outcome) => {
            if (outcome === "copied") {
              markCopied(entryId);
            }
          })
          .catch(() => {});
      },
      onError: (err) => {
        if (err instanceof VaultError && err.status === 409) {
          void client.invalidateQueries({ queryKey: getListConnectionsQueryKey() });
        }
      },
    },
  });

  const list = entries.data ?? [];

  return (
    <>
      {entries.error && (
        <button type="button" className="sym-pill" onClick={() => void entries.refetch()}>
          Retry
        </button>
      )}
      {play.error && (
        <p className="vault-gate-error" role="alert">
          {play.error instanceof Error ? play.error.message : "Could not start playback."}
        </p>
      )}
      {list.length > 0 && (
        <PillScroller label="Available copies" itemCount={list.length} className="w-full">
          {list.map((entry, index) => {
            const size = entry.sizeBytes > 0 ? formatBytes(entry.sizeBytes) : null;
            const badges = extractReleaseBadges(entry.name);
            const opening = play.isPending && play.variables?.data.entryId === entry.id;
            const copied = copiedKey === entry.id;
            const account = debridAccounts.find((a) => a.id === entry.connectionId);
            const accountLabel = account ? account.accountName : undefined;
            const tooltip = accountLabel ? `${entry.name} · ${accountLabel}` : entry.name;
            return (
              <button
                key={entry.id}
                type="button"
                className="sym-pill"
                title={tooltip}
                aria-label={`Play ${tooltip}`}
                disabled={play.isPending}
                onClick={() => {
                  feedback(sound, "play");
                  play.mutate({ data: { entryId: entry.id } });
                }}
              >
                {account && (
                  <ProviderLogo logoUrl={account.logoUrl} label={account.providerLabel} size={13} />
                )}
                {opening ? (
                  <span>…</span>
                ) : copied ? (
                  <span>Copied</span>
                ) : (
                  <>
                    {entry.videoResolution && <span>{entry.videoResolution}</span>}
                    {badges.map((badge) => (
                      <span key={badge} className="text-white/75">
                        {badge}
                      </span>
                    ))}
                    {size && <span className="text-white/55">{size}</span>}
                    {!entry.videoResolution && badges.length === 0 && !size && (
                      <span>{index + 1}</span>
                    )}
                  </>
                )}
              </button>
            );
          })}
        </PillScroller>
      )}
    </>
  );
}
