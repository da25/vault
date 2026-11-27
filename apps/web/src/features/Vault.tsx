"use client";

import { RequestError } from "@/features/RequestError";
import { useCallback, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { logout } from "@/lib/client";
import { MediaLibrary } from "./media/MediaLibrary";
import {
  authKey,
  connectionsKey,
  connectionsQuery,
  currentUserQuery,
  mediaKey,
  syncKey,
} from "./media/queries";
import { ConnectView } from "./connection/ConnectView";

function SignInView() {
  const loginFailed =
    typeof window !== "undefined" &&
    new URLSearchParams(window.location.search).get("login") === "failed";

  return (
    <main className="mx-auto grid min-h-dvh max-w-lg place-content-center px-6 text-center">
      <p className="eyebrow">Personal media library</p>
      <h1 className="mt-3 text-4xl font-semibold tracking-tight">Real Debrid Vault</h1>
      <div className="mt-7 space-y-5">
        <p className="muted">Sign in with Google to connect your debrid accounts and browse your media.</p>
        <a className="action primary" href="/oauth2/authorization/google">Sign in with Google</a>
      </div>
      {loginFailed && <RequestError className="error mt-5" error="Sign-in failed. Make sure your Google account has a verified email and try again." />}
    </main>
  );
}

export function Vault() {
  const client = useQueryClient();
  const [adding, setAdding] = useState(false);

  const me = useQuery(currentUserQuery());
  const connections = useQuery(connectionsQuery(Boolean(me.data)));

  const refreshAuth = useCallback(() => {
    setAdding(false);
    client.removeQueries({ queryKey: mediaKey });
    client.removeQueries({ queryKey: syncKey });
    client.removeQueries({ queryKey: connectionsKey });
    void client.invalidateQueries({ queryKey: authKey });
  }, [client]);

  const refreshConnections = useCallback(() => {
    setAdding(false);
    client.removeQueries({ queryKey: mediaKey });
    client.removeQueries({ queryKey: syncKey });
    void client.invalidateQueries({ queryKey: connectionsKey });
  }, [client]);

  const signOut = useMutation({
    mutationFn: logout,
    onSuccess: refreshAuth,
  });

  if (me.isPending) return <main className="p-8 muted" role="status">Opening Vault…</main>;
  if (me.error) return (
    <main className="space-y-3 p-8">
      <RequestError className="error" error={me.error} />
      <button className="action" onClick={() => me.refetch()}>Retry connection</button>
    </main>
  );

  if (!me.data) {
    return <SignInView />;
  }

  if (connections.isPending) return <main className="p-8 muted" role="status">Opening Vault…</main>;
  if (connections.error) return (
    <main className="space-y-3 p-8">
      <RequestError className="error" error={connections.error} />
      <button className="action" onClick={() => connections.refetch()}>Retry connection</button>
    </main>
  );

  return connections.data.length && !adding
    ? (
      <MediaLibrary
        key={connections.data.map((c) => c.id).join()}
        user={me.data}
        connections={connections.data}
        onDisconnected={refreshConnections}
        onSignedOut={refreshAuth}
        onAddConnection={() => setAdding(true)}
      />
    )
    : (
      <ConnectView
        onConnected={refreshConnections}
        onBack={connections.data.length ? () => setAdding(false) : undefined}
        onSignOut={() => signOut.mutate()}
      />
    );
}
