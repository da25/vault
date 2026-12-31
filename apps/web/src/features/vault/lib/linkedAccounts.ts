import type { Connection, Provider } from "../../../lib/api/vault.schemas.ts";

export interface ConnectedAccount {
  id: string;
  provider: Provider["id"];
  providerLabel: string;
  capabilities: Provider["capabilities"];
  logoUrl?: string;
  accountName: string;
  status: Connection["status"];
  lastSyncedAt?: string | null;
  accountUrl?: string | null;
}

function toConnectedAccount(
  connection: Connection,
  providersById: Map<Provider["id"], Provider>,
): ConnectedAccount {
  const provider = providersById.get(connection.provider);
  return {
    id: connection.id,
    provider: connection.provider,
    providerLabel: provider?.displayName ?? connection.provider,
    capabilities: provider?.capabilities ?? [],
    logoUrl: provider?.logoUrl,
    accountName: connection.externalAccountId,
    status: connection.status,
    lastSyncedAt: connection.lastSyncedAt,
    accountUrl: connection.accountUrl,
  };
}

export function linkedAccounts(connections: Connection[], providers: Provider[]) {
  const byId = new Map(providers.map((provider) => [provider.id, provider]));
  const allAccounts = connections.map((connection) => toConnectedAccount(connection, byId));
  return {
    providers,
    allAccounts,
    inventoryAccounts: allAccounts.filter((a) => a.capabilities.includes("INVENTORY")),
    watchlistAccount: allAccounts.find((a) => a.capabilities.includes("WATCHLIST")),
  };
}

export function canLink(provider: Provider, accounts: ConnectedAccount[]) {
  return (
    provider.accountCardinality === "MULTIPLE" || !accounts.some((a) => a.provider === provider.id)
  );
}

export function supportsPlayback(account?: ConnectedAccount) {
  return account?.capabilities.includes("PLAYBACK") ?? false;
}
