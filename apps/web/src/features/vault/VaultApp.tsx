"use client";

import "./styles/vault.css";
import { useCallback, useEffect, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { MotionConfig } from "motion/react";
import { LoaderCircle } from "lucide-react";
import { api, logout, requireSuccess } from "@/lib/client";
import { ConnectFlow } from "./components/ConnectFlow";
import { SignInGate } from "./components/SignInGate";
import { warmFeedback } from "./lib/feedback";
import { saveSound, useSavedSound } from "./lib/preferences";
import { connectionsQuery, currentUserQuery, queryKeys, type Sync } from "./lib/queries";
import { VaultShelf } from "./VaultShelf";

export function VaultApp() {
  const client = useQueryClient();
  const [connectMode, setConnectMode] = useState<{ open: boolean; reconnectId?: string }>({ open: false });
  const sound = useSavedSound();
  const [loginFailed] = useState(() => {
    if (typeof window === "undefined") return false;
    return new URLSearchParams(window.location.search).get("login") === "failed";
  });

  // Pre-decode soundcn buffers once on first user interaction.
  useEffect(() => {
    const warm = () => warmFeedback();
    window.addEventListener("pointerdown", warm, { once: true, passive: true });
    return () => window.removeEventListener("pointerdown", warm);
  }, []);

  useEffect(() => {
    if (!loginFailed) return;
    const params = new URLSearchParams(window.location.search);
    if (params.get("login") === "failed") {
      params.delete("login");
      const query = params.toString();
      window.history.replaceState(null, "", query ? `${window.location.pathname}?${query}` : window.location.pathname);
    }
  }, [loginFailed]);

  const toggleSound = useCallback(() => {
    saveSound(!sound);
  }, [sound]);

  const me = useQuery(currentUserQuery());
  const connections = useQuery(connectionsQuery(Boolean(me.data)));

  const refreshAuth = useCallback(() => {
    setConnectMode({ open: false });
    client.setQueryData(queryKeys.auth, null);
    void client.cancelQueries({ queryKey: queryKeys.connections });
    client.removeQueries({ queryKey: queryKeys.media });
    client.removeQueries({ queryKey: queryKeys.sync });
    client.removeQueries({ queryKey: queryKeys.connections });
    client.removeQueries({ queryKey: queryKeys.providers });
    void client.invalidateQueries({ queryKey: queryKeys.auth });
  }, [client]);

  const refreshConnections = useCallback(
    (startedSyncs?: Sync[]) => {
      setConnectMode({ open: false });
      client.removeQueries({ queryKey: queryKeys.media });
      if (startedSyncs && startedSyncs.length > 0) {
        client.setQueryData<Sync[]>(queryKeys.sync, startedSyncs);
        for (const sync of startedSyncs) {
          client.setQueryData(queryKeys.syncById(sync.id), sync);
        }
      } else {
        client.removeQueries({ queryKey: queryKeys.sync });
      }
      void client.invalidateQueries({ queryKey: queryKeys.connections });
    },
    [client],
  );

  const signOut = useMutation({
    mutationFn: logout,
    onSuccess: refreshAuth,
  });

  const disconnect = useMutation({
    mutationFn: async (id: string) =>
      requireSuccess(await api.DELETE("/api/connections/{id}", { params: { path: { id } } })),
    onSuccess: () => refreshConnections(),
  });

  const activeConnections = connections.data ?? [];

  let content: React.ReactNode;
  if (me.isPending) {
    content = (
      <div className="vault-app">
        <main className="vault-gate" role="status" aria-label="Opening Vault">
          <LoaderCircle size={18} className="text-zinc-500 motion-safe:animate-spin [animation-duration:1.8s]" aria-hidden="true" />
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
          <LoaderCircle size={18} className="text-zinc-500 motion-safe:animate-spin [animation-duration:1.8s]" aria-hidden="true" />
        </main>
      </div>
    );
  } else if (connections.error) {
    content = (
      <div className="vault-app">
        <main className="vault-gate">
          <div className="vault-gate-card">
            <p className="vault-gate-error" role="alert">
              {connections.error instanceof Error ? connections.error.message : "Could not connect to Vault."}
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
        onDisconnect={(id) => disconnect.mutate(id)}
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
