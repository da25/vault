"use client";

import { useEffect, useState } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { domAnimation, LazyMotion, MotionConfig } from "motion/react";
import { NuqsAdapter } from "nuqs/adapters/next/app";
import { warmFeedback } from "@/features/vault/lib/feedback";
import { VaultError } from "@/lib/http";

const DEFAULT_STALE_TIME_MS = 30_000;

export function Providers({ children }: { children: React.ReactNode }) {
  // Per-request instance — never a module-level singleton (prevents cross-request leaks)
  const [queryClient] = useState(
    () =>
      new QueryClient({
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
      }),
  );

  // Pre-decode soundcn buffers once on first user interaction.
  useEffect(() => {
    const warm = () => warmFeedback();
    window.addEventListener("pointerdown", warm, { once: true, passive: true });
    return () => window.removeEventListener("pointerdown", warm);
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
