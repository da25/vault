"use client";

import "../styles/vault.css";
import { createContext, useContext, useEffect, useState } from "react";
import { usePathname } from "next/navigation";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { parseAsString, useQueryState } from "nuqs";
import { logout } from "@/lib/http";
import {
  getGetCurrentUserQueryKey,
  getListConnectionsQueryKey,
  getListMediaInfiniteQueryKey,
  getListMediaInfiniteQueryOptions,
  getListProvidersQueryKey,
  getListSyncsQueryKey,
} from "@/lib/api/vault";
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
import { GateStatus } from "../ui/GateStatus";
import { SignInGate } from "./SignInGate";

const LOGIN_QUERY_PARAM = "login";
const LOGIN_FAILED_VALUE = "failed";
const ROUTE_PREFETCH_STALE_TIME_MS = 60_000;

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
  const ctx = useContext(VaultShellContext);
  if (!ctx) {
    throw new Error("useVaultShell must be used within VaultShellProvider");
  }
  return ctx;
}

function VaultAuthenticatedShell({
  user,
  conn,
  onSignOut,
  signOutError,
  children,
}: {
  user: AppUser;
  conn: ReturnType<typeof useVaultConnections>;
  onSignOut: () => void;
  signOutError: string | null;
  children: React.ReactNode;
}) {
  const [sound, setSound] = useSoundPreference();
  const [player, setPlayer] = usePlayerPreference();

  return (
    <VaultShellContext.Provider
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
        onSignOut,
        signOutError,
      }}
    >
      {children}
    </VaultShellContext.Provider>
  );
}

/**
 * Shared layout boundary for all Vault routes (`/`, `/library`, `/watchlist`, `/accounts`).
 * Owns authentication, preferences, and connected account state once across route transitions.
 */
export function VaultShellProvider({ children }: { children: React.ReactNode }) {
  const client = useQueryClient();
  const pathname = usePathname();
  const [loginParam, setLoginParam] = useQueryState(LOGIN_QUERY_PARAM, parseAsString);
  const [loginFailed] = useState(() => loginParam === LOGIN_FAILED_VALUE);

  useEffect(() => {
    if (loginParam === LOGIN_FAILED_VALUE) {
      void setLoginParam(null, { history: "replace" });
    }
  }, [loginParam, setLoginParam]);

  // Fire auth, connections/providers, and the active route's initial shelf page in parallel
  // so cold loads don't chain 3 sequential round-trips before painting LCP artwork.
  const me = useQuery(currentUserQuery());
  const conn = useVaultConnections(me.isPending || Boolean(me.data));

  useEffect(() => {
    const params = new URLSearchParams(window.location.search);
    if (pathname === "/library" && !params.has("conn")) {
      const sort = parseLibrarySort(params.get("sort"));
      const watched = parseLibraryWatched(params.get("watched"));
      const search = (params.get("q") ?? "").trim();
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
    }
    // Intentionally run once on cold mount; subsequent SPA transitions fetch directly in each view.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const signOut = useMutation({
    mutationFn: logout,
    onSuccess: () => {
      client.setQueryData(getGetCurrentUserQueryKey(), null);
      void client.cancelQueries({ queryKey: getListConnectionsQueryKey() });
      client.removeQueries({ queryKey: getListMediaInfiniteQueryKey() });
      client.removeQueries({ queryKey: ["watchlist"] });
      client.removeQueries({ queryKey: getListSyncsQueryKey() });
      client.removeQueries({ queryKey: getListConnectionsQueryKey() });
      client.removeQueries({ queryKey: getListProvidersQueryKey() });
      void client.invalidateQueries({ queryKey: getGetCurrentUserQueryKey() });
    },
  });

  if (me.isPending) {
    return <GateStatus loading label="Opening Vault" />;
  }

  if (me.error) {
    return (
      <GateStatus
        error={me.error instanceof Error ? me.error.message : "Could not connect to Vault."}
        onRetry={() => void me.refetch()}
      />
    );
  }

  if (!me.data) {
    return (
      <div className="vault-app">
        <SignInGate
          error={
            loginFailed
              ? "Sign-in failed. Make sure your Google account has a verified email and try again."
              : undefined
          }
        />
      </div>
    );
  }

  return (
    <VaultAuthenticatedShell
      user={me.data}
      conn={conn}
      onSignOut={() => signOut.mutate()}
      signOutError={signOut.error instanceof Error ? signOut.error.message : null}
    >
      {children}
    </VaultAuthenticatedShell>
  );
}
