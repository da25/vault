"use client";

import { RequestError } from "@/features/RequestError";
import { useCallback, useEffect, useState } from "react";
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
  const [loginFailed, setLoginFailed] = useState(false);

  useEffect(() => {
    if (new URLSearchParams(window.location.search).get("login") === "failed") {
      queueMicrotask(() => setLoginFailed(true));
    }
  }, []);

  return (
    <main className="vault-gate">
      <h1 className="vault-gate-title">Real Debrid Vault</h1>
      <p className="vault-gate-copy">Sign in with Google to connect your debrid accounts and browse your library.</p>
      <a className="sym-play-primary mt-1" href="/oauth2/authorization/google">Sign in with Google</a>
      {loginFailed && (
        <RequestError
          className="vault-gate-error"
          error="Sign-in failed. Make sure your Google account has a verified email and try again."
        />
      )}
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

  if (me.isPending) return <main className="vault-gate" role="status"><p className="vault-gate-copy">Opening Vault…</p></main>;
  if (me.error) return (
    <main className="vault-gate">
      <RequestError className="vault-gate-error" error={me.error} />
      <button type="button" className="sym-pill" onClick={() => me.refetch()}>Retry</button>
    </main>
  );

  if (!me.data) {
    return <SignInView />;
  }

  if (connections.isPending) return <main className="vault-gate" role="status"><p className="vault-gate-copy">Opening Vault…</p></main>;
  if (connections.error) return (
    <main className="vault-gate">
      <RequestError className="vault-gate-error" error={connections.error} />
      <button type="button" className="sym-pill" onClick={() => connections.refetch()}>Retry</button>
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
