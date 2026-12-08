"use client";

import "./styles/vault.css";
import { useEffect, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { parseAsString, useQueryState } from "nuqs";
import { MotionConfig } from "motion/react";
import { LoaderCircle } from "lucide-react";
import { logout } from "@/lib/http";
import {
  getGetCurrentUserQueryKey,
  getGetSyncQueryKey,
  getListConnectionsQueryKey,
  getListMediaInfiniteQueryKey,
  getListProvidersQueryKey,
  getListSyncsQueryKey,
  useDeleteConnection,
  useListConnections,
} from "@/lib/api/vault";
import type { CursorPageSync } from "@/lib/api/vault.schemas";
import { ConnectFlow } from "./components/ConnectFlow";
import { SignInGate } from "./components/SignInGate";
import { warmFeedback } from "./lib/feedback";
import { useSoundPreference } from "./lib/preferences";
import { currentUserQuery, LATEST_SYNCS_PARAMS, type Sync } from "./lib/queries";
import { VaultShelf } from "./VaultShelf";

const LOGIN_QUERY_PARAM = "login";
const LOGIN_FAILED_VALUE = "failed";
const CONNECTIONS_STALE_TIME_MS = 60_000;

export function VaultApp() {
  const client = useQueryClient();
  const [connectMode, setConnectMode] = useState<{ open: boolean; reconnectId?: string }>({
    open: false,
  });
  const [sound, setSound] = useSoundPreference();
  const [loginParam, setLoginParam] = useQueryState(LOGIN_QUERY_PARAM, parseAsString);
  const [loginFailed] = useState(() => loginParam === LOGIN_FAILED_VALUE);

  // Pre-decode soundcn buffers once on first user interaction.
  useEffect(() => {
    const warm = () => warmFeedback();
    window.addEventListener("pointerdown", warm, { once: true, passive: true });
    return () => window.removeEventListener("pointerdown", warm);
  }, []);

  useEffect(() => {
    if (loginParam === LOGIN_FAILED_VALUE) {
      void setLoginParam(null, { history: "replace" });
    }
  }, [loginParam, setLoginParam]);

  function toggleSound() {
    setSound((prev) => !prev);
  }

  const me = useQuery(currentUserQuery());
  const connections = useListConnections({
    query: {
      enabled: Boolean(me.data),
      staleTime: CONNECTIONS_STALE_TIME_MS,
      select: (res) => res.items,
    },
  });

  function refreshAuth() {
    setConnectMode({ open: false });
    client.setQueryData(getGetCurrentUserQueryKey(), null);
    void client.cancelQueries({ queryKey: getListConnectionsQueryKey() });
    client.removeQueries({ queryKey: getListMediaInfiniteQueryKey() });
    client.removeQueries({ queryKey: getListSyncsQueryKey() });
    client.removeQueries({ queryKey: getListConnectionsQueryKey() });
    client.removeQueries({ queryKey: getListProvidersQueryKey() });
    void client.invalidateQueries({ queryKey: getGetCurrentUserQueryKey() });
  }

  function refreshConnections(startedSyncs?: Sync[]) {
    setConnectMode({ open: false });
    client.removeQueries({ queryKey: getListMediaInfiniteQueryKey() });
    if (startedSyncs && startedSyncs.length > 0) {
      client.setQueryData<CursorPageSync>(getListSyncsQueryKey(LATEST_SYNCS_PARAMS), {
        items: startedSyncs,
        nextCursor: null,
      });
      for (const sync of startedSyncs) {
        client.setQueryData(getGetSyncQueryKey(sync.id), sync);
      }
    } else {
      client.removeQueries({ queryKey: getListSyncsQueryKey() });
    }
    void client.invalidateQueries({ queryKey: getListConnectionsQueryKey() });
  }

  const signOut = useMutation({
    mutationFn: logout,
    onSuccess: refreshAuth,
  });

  const disconnect = useDeleteConnection({
    mutation: {
      onSuccess: () => refreshConnections(),
    },
  });

  const activeConnections = connections.data ?? [];

  let content: React.ReactNode;
  if (me.isPending) {
    content = (
      <div className="vault-app">
        <main className="vault-gate" role="status" aria-label="Opening Vault">
          <LoaderCircle
            size={18}
            className="text-zinc-500 motion-safe:animate-spin [animation-duration:1.8s]"
            aria-hidden="true"
          />
        </main>
      </div>
    );
  } else if (me.error) {
    content = (
      <div className="vault-app">
        <main className="vault-gate">
          <div className="vault-gate-card">
            <p className="vault-gate-error" role="alert">
              {me.error instanceof Error ? me.error.message : "Could not connect to Vault."}
            </p>
            <button type="button" className="sym-pill" onClick={() => void me.refetch()}>
              Retry
            </button>
          </div>
        </main>
      </div>
    );
  } else if (!me.data) {
    content = (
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
  } else if (connections.isPending) {
    content = (
      <div className="vault-app">
        <main className="vault-gate" role="status" aria-label="Opening Vault">
          <LoaderCircle
            size={18}
            className="text-zinc-500 motion-safe:animate-spin [animation-duration:1.8s]"
            aria-hidden="true"
          />
        </main>
      </div>
    );
  } else if (connections.error) {
    content = (
      <div className="vault-app">
        <main className="vault-gate">
          <div className="vault-gate-card">
            <p className="vault-gate-error" role="alert">
              {connections.error instanceof Error
                ? connections.error.message
                : "Could not connect to Vault."}
            </p>
            <button type="button" className="sym-pill" onClick={() => void connections.refetch()}>
              Retry
            </button>
          </div>
        </main>
      </div>
    );
  } else if (activeConnections.length === 0 || connectMode.open) {
    content = (
      <div className="vault-app">
        <ConnectFlow
          sound={sound}
          reconnectConnectionId={connectMode.reconnectId}
          onConnected={refreshConnections}
          onBack={activeConnections.length > 0 ? () => setConnectMode({ open: false }) : undefined}
          onSignOut={() => signOut.mutate()}
        />
      </div>
    );
  } else {
    content = (
      <VaultShelf
        key={activeConnections.map((c) => `${c.id}:${c.status}`).join()}
        user={me.data}
        connections={activeConnections}
        sound={sound}
        onSoundToggle={toggleSound}
        onAddAccount={() => setConnectMode({ open: true })}
        onReconnectAccount={(id) => setConnectMode({ open: true, reconnectId: id })}
        onDisconnect={(id) => disconnect.mutate({ id })}
        onSignOut={() => signOut.mutate()}
        accountError={
          (disconnect.error instanceof Error ? disconnect.error.message : null) ??
          (signOut.error instanceof Error ? signOut.error.message : null)
        }
      />
    );
  }

  return <MotionConfig reducedMotion="user">{content}</MotionConfig>;
}
