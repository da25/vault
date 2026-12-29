"use client";

import { useEffect } from "react";
import { useRouter } from "next/navigation";
import { useResolveMedia } from "@/lib/api/vault";
import { GateStatus } from "../ui/GateStatus";

export function MediaExternalResolver({
  provider,
  type,
  externalId,
}: {
  provider: string;
  type: string;
  externalId: string;
}) {
  const router = useRouter();

  const resolve = useResolveMedia({
    mutation: {
      onSuccess: (result) => {
        router.replace(`/media/${result.mediaId}`);
      },
    },
  });

  useEffect(() => {
    if (!provider || !externalId) return;
    resolve.mutate({
      data: {
        provider,
        type,
        externalId,
      },
    });
    // Trigger once per route parameter combination.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [provider, type, externalId]);

  if (resolve.error) {
    return (
      <GateStatus
        error={
          resolve.error instanceof Error ? resolve.error.message : "Could not open this title."
        }
        onRetry={() =>
          resolve.mutate({
            data: {
              provider,
              type,
              externalId,
            },
          })
        }
      />
    );
  }

  return <GateStatus loading label="Opening title" />;
}
