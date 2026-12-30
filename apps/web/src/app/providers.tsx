"use client";

import { useEffect, useState } from "react";
import { MutationCache, QueryCache, QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { domAnimation, LazyMotion, MotionConfig } from "motion/react";
import { NuqsAdapter } from "nuqs/adapters/next/app";
import { getGetCurrentUserQueryKey } from "@/lib/api/vault";
import { warmFeedback } from "@/features/vault/lib/feedback";
import { readRawStorage } from "@/features/vault/lib/useLocalStorage";
import { VaultError } from "@/lib/http";

const DEFAULT_STALE_TIME_MS = 30_000;

export function Providers({ children }: { children: React.ReactNode }) {
  // Per-request instance — never a module-level singleton (prevents cross-request leaks)
  const [queryClient] = useState(() => {
    const meKey = getGetCurrentUserQueryKey();
    const client = new QueryClient({
      queryCache: new QueryCache({
        onError: (error, query) => {
          if (
            error instanceof VaultError &&
            error.status === 401 &&
            query.queryKey[0] !== meKey[0]
          ) {
            void client.invalidateQueries({ queryKey: meKey });
          }
        },
      }),
      mutationCache: new MutationCache({
        onError: (error) => {
          if (error instanceof VaultError && error.status === 401) {
            void client.invalidateQueries({ queryKey: meKey });
          }
        },
      }),
      defaultOptions: {
        queries: {
          staleTime: DEFAULT_STALE_TIME_MS,
          retry: (failureCount, error) => {
            if (error instanceof VaultError && (error.status === 401 || error.status === 403)) {
              return false;
            }
            return failureCount < 1;
          },
        },
      },
    });
    return client;
  });

  // Pre-decode soundcn buffers once after the first tap (deferred off the input event for INP).
  useEffect(() => {
    let timerId: number | null = null;
    const warm = () => {
      if (readRawStorage("vault.sound") === "false") return;
      timerId = window.setTimeout(() => {
        timerId = null;
        warmFeedback();
      }, 0);
    };
    window.addEventListener("pointerdown", warm, { once: true, passive: true });
    return () => {
      window.removeEventListener("pointerdown", warm);
      if (timerId !== null) window.clearTimeout(timerId);
    };
  }, []);

  return (
    <NuqsAdapter>
      <QueryClientProvider client={queryClient}>
        <LazyMotion features={domAnimation} strict>
          <MotionConfig reducedMotion="user">{children}</MotionConfig>
        </LazyMotion>
      </QueryClientProvider>
    </NuqsAdapter>
  );
}
