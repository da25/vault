"use client";

import "../styles/vault.css";
import { createContext, use, useEffect, useState } from "react";
import { usePathname, useRouter } from "next/navigation";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { AnimatePresence, m } from "motion/react";
import { parseAsString, useQueryState } from "nuqs";
import { logout } from "@/lib/http";
import {
  getGetCurrentUserQueryKey,
  getGetMediaEnrichmentQueryOptions,
  getGetMediaQueryOptions,
  getListConnectionsQueryKey,
  getListMediaInfiniteQueryKey,
  getListMediaInfiniteQueryOptions,
  getListProvidersQueryKey,
  getListSyncsQueryKey,
} from "@/lib/api/vault";
import { playCrtShutdownSound, playZoomEntrySound } from "../lib/ceremonyAudio";
import { usePlayerPreference, useSoundPreference, type PlayerId } from "../lib/preferences";
import {
  currentUserQuery,
  PAGE_SIZE,
  type AppUser,
  type MediaSort,
  type MediaWatchedFilter,
  type Provider,
  type Sync,
} from "../lib/queries";
import { useVaultConnections, type ConnectedAccount } from "../lib/useVaultConnections";
import { watchlistInfiniteQueryOptions, type WatchlistSort } from "../lib/watchlist";
import { usePrefersReducedMotion } from "../lib/usePrefersReducedMotion";
import { VaultGateStage } from "./VaultGateStage";

const LOGIN_QUERY_PARAM = "login";
const LOGIN_FAILED_VALUE = "failed";
const ROUTE_PREFETCH_STALE_TIME_MS = 60_000;
const ENRICHMENT_PREFETCH_STALE_TIME_MS = 30 * 60_000;
const MEDIA_UUID_ROUTE_PATTERN =
  /^\/media\/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$/i;
const ENTRY_CEREMONY_STORAGE_KEY = "vault:entry-ceremony-shown";
const ENTRY_CEREMONY_DURATION_MS = 880;
const CRT_EXIT_DURATION_MS = 600;
const EASE_OUT_EXPO: [number, number, number, number] = [0.22, 1, 0.36, 1];

function parseLibrarySort(raw: string | null): MediaSort {
  return raw === "TITLE" ? "TITLE" : "RECENT";
}

function parseLibraryWatched(raw: string | null): MediaWatchedFilter {
  if (raw === "WATCHED" || raw === "UNWATCHED") return raw;
  return "ALL";
}

function parseWatchlistSort(raw: string | null): WatchlistSort {
  if (raw === "RECENT" || raw === "TITLE") return raw;
  return "RELEASED";
}

function hasShownEntryCeremony(): boolean {
  try {
    return window.sessionStorage.getItem(ENTRY_CEREMONY_STORAGE_KEY) === "1";
  } catch {
    return true;
  }
}

function markEntryCeremonyShown(): void {
  try {
    window.sessionStorage.setItem(ENTRY_CEREMONY_STORAGE_KEY, "1");
  } catch {
    // Ignore storage quota / privacy mode errors.
  }
}

function clearEntryCeremonyShown(): void {
  try {
    window.sessionStorage.removeItem(ENTRY_CEREMONY_STORAGE_KEY);
  } catch {
    // Ignore storage quota / privacy mode errors.
  }
}

export interface VaultShellValue {
  user: AppUser;
  userName: string;
  sound: boolean;
  onSoundToggle: () => void;
  player: PlayerId;
  onPlayerChange: (next: PlayerId) => void;
  providers: Provider[];
  providersById: Map<Provider["id"], Provider>;
  allAccounts: ConnectedAccount[];
  debridAccounts: ConnectedAccount[];
  watchlistAccounts: ConnectedAccount[];
  isConnectionsPending: boolean;
  connectionsError: unknown;
  refetchConnections: () => void;
  refreshConnections: (startedSyncs?: Sync[]) => Promise<void>;
  onSignOut: () => void;
  signOutError: string | null;
}

const VaultShellContext = createContext<VaultShellValue | null>(null);

export function useVaultShell(): VaultShellValue {
  const ctx = use(VaultShellContext);
  if (!ctx) {
    throw new Error("useVaultShell must be used within VaultShellProvider");
  }
  return ctx;
}

function VaultAuthenticatedShell({
  user,
  conn,
  pathname,
  signingOut,
  onSignOut,
  signOutError,
  children,
}: {
  user: AppUser;
  conn: ReturnType<typeof useVaultConnections>;
  pathname: string;
  signingOut: boolean;
  onSignOut: (soundEnabled: boolean) => void;
  signOutError: string | null;
  children: React.ReactNode;
}) {
  const [sound, setSound] = useSoundPreference();
  const [player, setPlayer] = usePlayerPreference();
  const reducedMotion = usePrefersReducedMotion();
  const [entryPending, setEntryPending] = useState(
    () => !reducedMotion && !hasShownEntryCeremony(),
  );
  // Wait until `/` (`VaultEntryRedirect`, which renders its own breathing `Vault` splash)
  // has navigated to `/library`, `/watchlist`, or `/accounts` so two `Vault` wordmarks never overlap.
  const entering = entryPending && !conn.isPending && pathname !== "/" && !reducedMotion;

  // Trigger the Zoom-Through cinema entry once per tab session once initial connections settle.
  useEffect(() => {
    if (!entering) return;
    markEntryCeremonyShown();
    playZoomEntrySound(sound);
    const timer = window.setTimeout(() => setEntryPending(false), ENTRY_CEREMONY_DURATION_MS);
    return () => window.clearTimeout(timer);
    // Intentionally fire once when the entry ceremony begins.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [entering]);

  const activeCeremony = signingOut || entering;
  const content = (
    <m.div
      initial={entering ? { opacity: 0, scale: 0.95, filter: "blur(6px)" } : false}
      animate={
        signingOut
          ? {
              scaleY: [1, 1, 0.005, 0.005, 0],
              scaleX: [1, 1.02, 1.04, 0.014, 0],
              opacity: [1, 1, 0.95, 0.85, 0],
            }
          : entering
            ? { opacity: 1, scale: 1, filter: "blur(0px)" }
            : { opacity: 1 }
      }
      transition={
        signingOut
          ? {
              duration: 0.56,
              times: [0, 0.14, 0.48, 0.82, 1],
              ease: EASE_OUT_EXPO,
            }
          : { duration: 0.72, delay: 0.12, ease: EASE_OUT_EXPO }
      }
      style={activeCeremony ? undefined : { transform: "none", filter: "none" }}
      className={activeCeremony ? "fixed inset-0 origin-center overflow-hidden" : undefined}
    >
      {children}
    </m.div>
  );

  return (
    <VaultShellContext
      value={{
        user,
        userName: user.displayName || user.email,
        sound,
        onSoundToggle: () => setSound((prev) => !prev),
        player,
        onPlayerChange: setPlayer,
        providers: conn.providers,
        providersById: conn.providersById,
        allAccounts: conn.allAccounts,
        debridAccounts: conn.debridAccounts,
        watchlistAccounts: conn.watchlistAccounts,
        isConnectionsPending: conn.isPending,
        connectionsError: conn.error,
        refetchConnections: conn.refetch,
        refreshConnections: conn.refreshConnections,
        onSignOut: () => onSignOut(sound),
        signOutError,
      }}
    >
      {content}

      {/* Zoom-Through Entry Overlay */}
      <AnimatePresence>
        {entering && (
          <m.div
            key="vault-entry-overlay"
            initial={{ opacity: 1 }}
            animate={{ opacity: 0 }}
            transition={{ duration: 0.55, delay: 0.28, ease: EASE_OUT_EXPO }}
            aria-hidden="true"
            className="pointer-events-none fixed inset-0 z-[90] flex items-center justify-center overflow-hidden bg-[#08080a]"
          >
            <m.div
              initial={{ scale: 1, opacity: 1, filter: "blur(0px)" }}
              animate={{
                scale: [1, 1.08, 4.2],
                opacity: [1, 1, 0],
                filter: ["blur(0px)", "blur(0px)", "blur(10px)"],
              }}
              transition={{ duration: 0.82, times: [0, 0.28, 1], ease: EASE_OUT_EXPO }}
              style={{ color: "color(display-p3 1 1 1)" }}
              className="text-[44px] leading-none font-semibold tracking-[-0.045em] text-white"
            >
              Vault
            </m.div>
          </m.div>
        )}
      </AnimatePresence>

      {/* CRT + Static Sign-Out Overlays (pure GPU transform + opacity) */}
      <AnimatePresence>
        {signingOut && (
          <div
            key="vault-crt-overlays"
            aria-hidden="true"
            className="pointer-events-none fixed inset-0 z-[90] flex items-center justify-center overflow-hidden"
          >
            <m.div
              initial={{ opacity: 0 }}
              animate={{ opacity: [0, 0.24, 0.14, 0] }}
              transition={{ duration: 0.22, times: [0, 0.25, 0.65, 1] }}
              className="absolute inset-0 mix-blend-screen"
              style={{
                backgroundImage:
                  "url(\"data:image/svg+xml,%3Csvg viewBox='0 0 180 180' xmlns='http://www.w3.org/2000/svg'%3E%3Cfilter id='s'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='0.95' numOctaves='2' stitchTiles='stitch'/%3E%3C/filter%3E%3Crect width='100%25' height='100%25' filter='url(%23s)'/%3E%3C/svg%3E\")",
              }}
            />
            <m.div
              initial={{ opacity: 0, scaleX: 1 }}
              animate={{ opacity: [0, 0.9, 1, 0], scaleX: [1, 1, 0.02, 0] }}
              transition={{ duration: 0.56, times: [0, 0.36, 0.78, 1], ease: EASE_OUT_EXPO }}
              className="absolute inset-x-0 h-[2px] bg-white shadow-[0_0_24px_4px_rgba(255,255,255,0.85)]"
            />
            <m.div
              initial={{ opacity: 0, scale: 0.4 }}
              animate={{ opacity: [0, 0, 0.95, 0], scale: [0.4, 0.8, 1.3, 0.2] }}
              transition={{ duration: 0.6, times: [0, 0.45, 0.78, 1], ease: "easeOut" }}
              className="absolute h-2.5 w-2.5 rounded-full bg-white shadow-[0_0_24px_8px_rgba(255,255,255,0.85)]"
            />
          </div>
        )}
      </AnimatePresence>
    </VaultShellContext>
  );
}

/**
 * Shared layout boundary for all Vault routes (`/`, `/library`, `/watchlist`, `/accounts`).
 * Owns authentication, preferences, cinema ceremonies, and connected account state once across route transitions.
 */
export function VaultShellProvider({ children }: { children: React.ReactNode }) {
  const client = useQueryClient();
  const pathname = usePathname();
  const router = useRouter();
  const reducedMotion = usePrefersReducedMotion();
  const [loginParam] = useQueryState(LOGIN_QUERY_PARAM, parseAsString);
  const [loginFailed] = useState(() => loginParam === LOGIN_FAILED_VALUE);
  const [signingOut, setSigningOut] = useState(false);

  // Fire auth, connections/providers, and the active route's initial shelf page in parallel
  // so cold loads don't chain 3 sequential round-trips before painting LCP artwork.
  const me = useQuery(currentUserQuery());
  const conn = useVaultConnections(me.isPending || Boolean(me.data));

  useEffect(() => {
    if (!me.isPending && !me.error && !me.data) {
      router.replace(loginFailed ? "/login?login=failed" : "/login");
    }
  }, [me.isPending, me.error, me.data, loginFailed, router]);

  useEffect(() => {
    const params = new URLSearchParams(window.location.search);
    if ((pathname === "/library" || pathname === "/") && !params.has("conn")) {
      const sort = pathname === "/" ? "RECENT" : parseLibrarySort(params.get("sort"));
      const watched = pathname === "/" ? "ALL" : parseLibraryWatched(params.get("watched"));
      const search = pathname === "/" ? "" : (params.get("q") ?? "").trim();
      void client.prefetchInfiniteQuery({
        ...getListMediaInfiniteQueryOptions(
          {
            type: "movie",
            sort,
            watched,
            search,
            connectionId: undefined,
            limit: PAGE_SIZE,
          },
          {
            query: {
              initialPageParam: undefined,
              getNextPageParam: (lastPage) => lastPage.nextCursor ?? undefined,
              staleTime: ROUTE_PREFETCH_STALE_TIME_MS,
            },
          },
        ),
        initialPageParam: undefined,
      });
    } else if (pathname === "/watchlist") {
      const sort = parseWatchlistSort(params.get("sort"));
      const search = (params.get("q") ?? "").trim();
      void client.prefetchInfiniteQuery(watchlistInfiniteQueryOptions({ sort, search }));
    } else {
      const mediaMatch = MEDIA_UUID_ROUTE_PATTERN.exec(pathname);
      if (mediaMatch?.[1]) {
        const mediaId = mediaMatch[1];
        void client.prefetchQuery(
          getGetMediaQueryOptions(mediaId, {
            query: { staleTime: ROUTE_PREFETCH_STALE_TIME_MS },
          }),
        );
        void client.prefetchQuery(
          getGetMediaEnrichmentQueryOptions(mediaId, {
            query: { staleTime: ENRICHMENT_PREFETCH_STALE_TIME_MS },
          }),
        );
      }
    }
    // Intentionally run once on cold mount; subsequent SPA transitions fetch directly in each view.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const signOut = useMutation({
    mutationFn: async () => {
      if (reducedMotion) {
        await logout();
        return;
      }
      await Promise.all([
        logout(),
        new Promise<void>((resolve) => {
          window.setTimeout(resolve, CRT_EXIT_DURATION_MS);
        }),
      ]);
    },
    onSuccess: () => {
      clearEntryCeremonyShown();
      // Keep `signingOut` true so the viewport stays pure obsidian `#08080a`
      // until `router.replace("/login")` unmounts `(vault)/layout.tsx` (zero Vault flash).
      client.setQueryData(getGetCurrentUserQueryKey(), null);
      void client.cancelQueries({ queryKey: getListConnectionsQueryKey() });
      client.removeQueries({ queryKey: getListMediaInfiniteQueryKey() });
      client.removeQueries({ queryKey: ["watchlist"] });
      client.removeQueries({ queryKey: getListSyncsQueryKey() });
      client.removeQueries({ queryKey: getListConnectionsQueryKey() });
      client.removeQueries({ queryKey: getListProvidersQueryKey() });
      router.replace("/login");
    },
    onError: () => {
      setSigningOut(false);
    },
  });

  function handleSignOut(soundEnabled: boolean) {
    if (signOut.isPending) return;
    if (!reducedMotion) {
      setSigningOut(true);
      playCrtShutdownSound(soundEnabled);
    }
    signOut.mutate();
  }

  if (signingOut && !me.data) {
    return <div className="vault-app min-h-dvh bg-[#08080a]" aria-hidden="true" />;
  }

  if (me.error) {
    return (
      <VaultGateStage
        mode="error"
        error={me.error instanceof Error ? me.error.message : "Could not connect to Vault."}
        onRetry={() => void me.refetch()}
      />
    );
  }

  if (me.isPending || !me.data || conn.isPending) {
    return <VaultGateStage mode="loading" label="Opening Vault" />;
  }

  return (
    <VaultAuthenticatedShell
      user={me.data}
      conn={conn}
      pathname={pathname}
      signingOut={signingOut}
      onSignOut={handleSignOut}
      signOutError={signOut.error instanceof Error ? signOut.error.message : null}
    >
      {children}
    </VaultAuthenticatedShell>
  );
}
