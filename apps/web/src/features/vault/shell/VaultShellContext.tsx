"use client";

import "../styles/vault.css";
import { createContext, useContext, useEffect, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { parseAsString, useQueryState } from "nuqs";
import { logout } from "@/lib/http";
import {
  getGetCurrentUserQueryKey,
  getListConnectionsQueryKey,
  getListMediaInfiniteQueryKey,
  getListProvidersQueryKey,
  getListSyncsQueryKey,
} from "@/lib/api/vault";
import { usePlayerPreference, useSoundPreference, type PlayerId } from "../lib/preferences";
import { currentUserQuery, type AppUser, type Provider, type Sync } from "../lib/queries";
import { useVaultConnections, type ConnectedAccount } from "../lib/useVaultConnections";
import { GateStatus } from "../ui/GateStatus";
import { SignInGate } from "./SignInGate";

const LOGIN_QUERY_PARAM = "login";
const LOGIN_FAILED_VALUE = "failed";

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
  onSignOut,
  signOutError,
  children,
}: {
  user: AppUser;
  onSignOut: () => void;
  signOutError: string | null;
  children: React.ReactNode;
}) {
  const [sound, setSound] = useSoundPreference();
  const [player, setPlayer] = usePlayerPreference();
  const conn = useVaultConnections();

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
  const [loginParam, setLoginParam] = useQueryState(LOGIN_QUERY_PARAM, parseAsString);
  const [loginFailed] = useState(() => loginParam === LOGIN_FAILED_VALUE);

  useEffect(() => {
    if (loginParam === LOGIN_FAILED_VALUE) {
      void setLoginParam(null, { history: "replace" });
    }
  }, [loginParam, setLoginParam]);

  const me = useQuery(currentUserQuery());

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
      onSignOut={() => signOut.mutate()}
      signOutError={signOut.error instanceof Error ? signOut.error.message : null}
    >
      {children}
    </VaultAuthenticatedShell>
  );
}
