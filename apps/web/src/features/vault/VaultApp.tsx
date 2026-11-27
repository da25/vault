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
import { readSavedSound, saveSound } from "./lib/preferences";
import { connectionsQuery, currentUserQuery, queryKeys } from "./lib/queries";
import { VaultShelf } from "./VaultShelf";

export function VaultApp() {
  const client = useQueryClient();
  const [addingAccount, setAddingAccount] = useState(false);
  const [sound, setSound] = useState<boolean>(readSavedSound);
  const [loginFailed, setLoginFailed] = useState(false);

  // Pre-decode soundcn buffers once on first user interaction.
  useEffect(() => {
    const warm = () => warmFeedback();
    window.addEventListener("pointerdown", warm, { once: true, passive: true });
    return () => window.removeEventListener("pointerdown", warm);
  }, []);

  useEffect(() => {
    const params = new URLSearchParams(window.location.search);
    if (params.get("login") === "failed") {
      queueMicrotask(() => setLoginFailed(true));
      params.delete("login");
      const query = params.toString();
      window.history.replaceState(null, "", query ? `${window.location.pathname}?${query}` : window.location.pathname);
    }
  }, []);

  const toggleSound = useCallback(() => {
    setSound((prev) => {
      const next = !prev;
      saveSound(next);
      return next;
    });
  }, []);

  const me = useQuery(currentUserQuery());
  const connections = useQuery(connectionsQuery(Boolean(me.data)));

  const refreshAuth = useCallback(() => {
    setAddingAccount(false);
    client.removeQueries({ queryKey: queryKeys.media });
    client.removeQueries({ queryKey: queryKeys.sync });
    client.removeQueries({ queryKey: queryKeys.connections });
    void client.invalidateQueries({ queryKey: queryKeys.auth });
  }, [client]);

  const refreshConnections = useCallback(() => {
    setAddingAccount(false);
    client.removeQueries({ queryKey: queryKeys.media });
    client.removeQueries({ queryKey: queryKeys.sync });
    void client.invalidateQueries({ queryKey: queryKeys.connections });
  }, [client]);

  const signOut = useMutation({
    mutationFn: logout,
    onSuccess: refreshAuth,
  });

  const disconnect = useMutation({
    mutationFn: async (id: string) =>
      requireSuccess(await api.DELETE("/api/connections/{id}", { params: { path: { id } } })),
    onSuccess: refreshConnections,
  });

  const activeConnections = connections.data ?? [];

  let content: React.ReactNode;
  if (me.isPending || (me.data && connections.isPending)) {
    content = (
      <div className="vault-app">
        <main className="vault-gate" role="status" aria-label="Opening Vault">
          <LoaderCircle size={18} className="text-zinc-500 motion-safe:animate-spin [animation-duration:1.8s]" aria-hidden="true" />
        </main>
      </div>
    );
  } else if (me.error || connections.error) {
    const err = me.error ?? connections.error;
    const retry = me.error ? () => void me.refetch() : () => void connections.refetch();
    content = (
      <div className="vault-app">
        <main className="vault-gate">
          <div className="vault-gate-card">
            <p className="vault-gate-error" role="alert">
              {err instanceof Error ? err.message : "Could not connect to Vault."}
            </p>
            <button type="button" className="sym-pill" onClick={retry}>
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
  } else if (activeConnections.length === 0 || addingAccount) {
    content = (
      <div className="vault-app">
        <ConnectFlow
          sound={sound}
          onConnected={refreshConnections}
          onBack={activeConnections.length > 0 ? () => setAddingAccount(false) : undefined}
          onSignOut={() => signOut.mutate()}
        />
      </div>
    );
  } else {
    content = (
      <VaultShelf
        key={activeConnections.map((c) => c.id).join()}
        user={me.data}
        connections={activeConnections}
        sound={sound}
        onSoundToggle={toggleSound}
        onAddAccount={() => setAddingAccount(true)}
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
