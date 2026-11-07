"use client";

import { RequestError } from "@/features/RequestError";
import { useCallback, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { api, unwrap } from "@/lib/client";
import { MediaLibrary } from "./media/MediaLibrary";
import { mediaKey, syncKey } from "./media/queries";
import { ConnectView } from "./connection/ConnectView";

export function Vault() {
  const client = useQueryClient();
  const [adding, setAdding] = useState(false);
  const connection = useQuery({
    queryKey: ["connection"],
    queryFn: async ({ signal }) => unwrap(await api.GET("/api/connections", { signal })),
  });
  const refreshConnection = useCallback(() => {
    setAdding(false);
    client.removeQueries({ queryKey: mediaKey });
    client.removeQueries({ queryKey: syncKey });
    void client.invalidateQueries({ queryKey: ["connection"] });
  }, [client]);

  if (connection.isPending) return <main className="p-8 muted" role="status">Opening Vault…</main>;
  if (connection.error) return (
    <main className="space-y-3 p-8">
      <RequestError className="error" error={connection.error} />
      <button className="action" onClick={() => connection.refetch()}>Retry connection</button>
    </main>
  );
  return connection.data.length && !adding
    ? <MediaLibrary key={connection.data.map((c) => c.id).join()} connections={connection.data}
        onDisconnected={refreshConnection} onAddConnection={() => setAdding(true)} />
    : <ConnectView onConnected={refreshConnection} onBack={connection.data.length ? () => setAdding(false) : undefined} />;
}
