"use client";

import { useState } from "react";
import dynamic from "next/dynamic";
import Link from "next/link";
import { AnimatePresence, m } from "motion/react";
import {
  ArrowRight,
  ArrowUpRight,
  Bookmark,
  ChevronRight,
  LoaderCircle,
  LogOut,
  Plus,
  RefreshCw,
  Unlink,
} from "lucide-react";
import { useDeleteConnection } from "@/lib/api/vault";
import { feedback } from "../lib/feedback";
import type { Provider } from "../lib/queries";
import type { ConnectedAccount } from "../lib/linkedAccounts";
import { DockRightControls } from "../shell/DockRightControls";
import { DockBackButton, FilmFilledIcon, VaultDock } from "../shell/ShelfControls";
import { useVaultShell } from "../shell/VaultShellContext";
import { ProviderLogo } from "../ui/BrandLogos";
import { ConfirmDialog } from "../ui/ConfirmDialog";
import { GateStatus } from "../ui/GateStatus";
import { VaultPageTransition } from "../ui/VaultViewTransition";
import { WarmTooltip } from "../ui/WarmTooltip";
import { useProviderAuthorization } from "./useProviderAuthorization";

const PairingDialog = dynamic(() => import("./PairingDialog").then((mod) => mod.PairingDialog), {
  ssr: false,
});

const REAUTH_REQUIRED_STATUS = "REAUTHORIZATION_REQUIRED";
const ROW_MOTION_EASE: [number, number, number, number] = [0.22, 1, 0.36, 1];

function formatRelativeSyncTime(iso?: string | null): string | null {
  if (!iso) return null;
  const timestamp = Date.parse(iso);
  if (!Number.isFinite(timestamp)) return null;

  const elapsedSeconds = Math.max(0, Math.floor((Date.now() - timestamp) / 1000));
  if (elapsedSeconds < 60) return "Synced just now";
  const elapsedMinutes = Math.floor(elapsedSeconds / 60);
  if (elapsedMinutes < 60) return `Synced ${elapsedMinutes}m ago`;
  const elapsedHours = Math.floor(elapsedMinutes / 60);
  if (elapsedHours < 24) return `Synced ${elapsedHours}h ago`;
  const elapsedDays = Math.floor(elapsedHours / 24);
  if (elapsedDays < 7) return `Synced ${elapsedDays}d ago`;

  const formatted = new Intl.DateTimeFormat(undefined, {
    month: "short",
    day: "numeric",
  }).format(new Date(timestamp));
  return `Synced ${formatted}`;
}

function AccountRow({
  account,
  sound,
  isDisconnecting,
  onReconnect,
  onDisconnect,
}: {
  account: ConnectedAccount;
  sound: boolean;
  isDisconnecting: boolean;
  onReconnect: (account: ConnectedAccount) => void;
  onDisconnect: (account: ConnectedAccount) => void;
}) {
  const unavailable = account.capabilities.length === 0;
  const reconnect = !unavailable && account.status === REAUTH_REQUIRED_STATUS;
  const needsAttention = unavailable || reconnect;
  const syncLabel = formatRelativeSyncTime(account.lastSyncedAt);

  return (
    <div
      className={`flex flex-wrap items-center justify-between gap-3 rounded-xl border px-4 py-3.5 transition-colors ${
        needsAttention
          ? "border-red-400/25 bg-red-500/[0.04]"
          : "border-white/[0.07] bg-white/[0.025] hover:border-white/[0.13]"
      } ${isDisconnecting ? "opacity-55" : ""}`}
    >
      <div className="flex min-w-0 items-center gap-3.5">
        <div className="shrink-0">
          <ProviderLogo logoUrl={account.logoUrl} label={account.providerLabel} size={20} />
        </div>
        <div className="flex min-w-0 flex-col gap-0.5">
          <div className="flex items-center gap-2">
            <span className="truncate text-[13.5px] font-medium tracking-[-0.01em] text-white/92">
              {account.providerLabel}
            </span>
            {account.accountUrl && !isDisconnecting ? (
              <WarmTooltip label={`Open ${account.providerLabel}`}>
                <a
                  href={account.accountUrl}
                  target="_blank"
                  rel="noreferrer"
                  aria-label={`Open ${account.providerLabel} #${account.accountName}`}
                  onClick={() => feedback(sound, "open")}
                  className="group inline-flex shrink-0 items-center gap-1 rounded-md px-1.5 py-0.5 font-mono text-[11.5px] text-white/45 no-underline transition-colors hover:bg-white/[0.07] hover:text-white/90 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-white/50"
                >
                  <span>#{account.accountName}</span>
                  <ArrowUpRight
                    size={10.5}
                    aria-hidden="true"
                    className="text-white/35 transition-transform duration-150 group-hover:translate-x-[1px] group-hover:-translate-y-[1px] group-hover:text-white/85"
                  />
                </a>
              </WarmTooltip>
            ) : (
              <span className="shrink-0 font-mono text-[11.5px] text-white/45">
                #{account.accountName}
              </span>
            )}
          </div>
          <span className="inline-flex items-center gap-1.5 text-[12px]">
            <span
              className={`h-1.5 w-1.5 rounded-full ${
                needsAttention
                  ? "bg-red-400 shadow-[0_0_8px_rgba(248,113,113,0.7)]"
                  : "bg-emerald-300"
              }`}
              aria-hidden="true"
            />
            <span className={needsAttention ? "font-medium text-red-300" : "text-emerald-300/90"}>
              {unavailable
                ? "Service unavailable on this installation"
                : reconnect
                  ? "Reconnect required"
                  : "Connected"}
            </span>
            {syncLabel && (
              <>
                <span className="text-white/25" aria-hidden="true">
                  ·
                </span>
                <span className="text-white/45">{syncLabel}</span>
              </>
            )}
          </span>
        </div>
      </div>

      <div className="flex shrink-0 items-center gap-2">
        {reconnect && !isDisconnecting && (
          <button
            type="button"
            onClick={() => {
              feedback(sound, "open");
              onReconnect(account);
            }}
            className="inline-flex h-8 cursor-pointer items-center gap-1.5 rounded-full bg-white px-3.5 text-[12px] font-semibold text-zinc-950 shadow-[0_6px_20px_rgba(0,0,0,0.45)] transition-transform hover:scale-[1.02] active:scale-[0.97]"
          >
            <RefreshCw size={12} aria-hidden="true" />
            <span>Reconnect</span>
          </button>
        )}
        <WarmTooltip label={isDisconnecting ? "Disconnecting…" : "Disconnect"}>
          <button
            type="button"
            disabled={isDisconnecting}
            aria-label={
              isDisconnecting
                ? `Disconnecting ${account.providerLabel} #${account.accountName}`
                : `Disconnect ${account.providerLabel} #${account.accountName}`
            }
            onClick={() => {
              feedback(sound, "close");
              onDisconnect(account);
            }}
            className="dock-icon-btn hover:!border-red-400/35 hover:!bg-red-500/15 hover:!text-red-300"
          >
            {isDisconnecting ? (
              <LoaderCircle size={13} className="motion-safe:animate-spin" aria-hidden="true" />
            ) : (
              <Unlink size={13} aria-hidden="true" />
            )}
          </button>
        </WarmTooltip>
      </div>
    </div>
  );
}

function EmptyProviderRow({
  provider,
  sound,
  pending,
  onConnect,
}: {
  provider: Provider;
  sound: boolean;
  pending: boolean;
  onConnect: (providerId: Provider["id"]) => void;
}) {
  return (
    <div className="flex items-center justify-between gap-4 rounded-xl border border-white/[0.08] bg-white/[0.025] px-4 py-3.5">
      <div className="flex min-w-0 items-center gap-3.5">
        <div className="shrink-0">
          <ProviderLogo logoUrl={provider.logoUrl} label={provider.displayName} size={20} />
        </div>
        <span className="truncate text-[13.5px] font-medium tracking-[-0.01em] text-white/85">
          {provider.displayName}
        </span>
      </div>
      <button
        type="button"
        disabled={pending}
        onClick={() => {
          feedback(sound, "open");
          onConnect(provider.id);
        }}
        className="inline-flex h-8 shrink-0 cursor-pointer items-center gap-1.5 rounded-full bg-white px-3.5 text-[12px] font-semibold text-zinc-950 transition-transform hover:scale-[1.02] active:scale-[0.97] disabled:cursor-not-allowed disabled:opacity-50"
      >
        <span>Connect</span>
        <ArrowRight size={12} aria-hidden="true" />
      </button>
    </div>
  );
}

/** `/account` route view: centered 720px profile header + capability-first connections column. */
export function AccountsPage() {
  const {
    user,
    userName,
    sound,
    allAccounts,
    inventoryAccounts,
    watchlistAccount,
    isConnectionsPending,
    connectionsError,
    refetchConnections,
    refreshConnections,
    onSignOut,
    signOutError,
  } = useVaultShell();
  const [pendingDisconnect, setPendingDisconnect] = useState<ConnectedAccount | null>(null);
  const [disconnectingId, setDisconnectingId] = useState<string | null>(null);
  const [startedFromEmpty, setStartedFromEmpty] = useState(false);

  const auth = useProviderAuthorization({
    onConnected: (startedSyncs) => {
      void refreshConnections(startedSyncs);
    },
  });

  function handleStartConnect(providerId: Provider["id"]) {
    if (allAccounts.length === 0) {
      setStartedFromEmpty(true);
    }
    auth.startConnect(providerId);
  }

  const disconnect = useDeleteConnection({
    mutation: {
      onSuccess: () => refreshConnections(),
      onSettled: () => setDisconnectingId(null),
    },
  });

  if (isConnectionsPending) {
    return <GateStatus loading label="Loading accounts" />;
  }

  if (connectionsError) {
    return (
      <GateStatus
        error={
          connectionsError instanceof Error ? connectionsError.message : "Could not load accounts."
        }
        onRetry={refetchConnections}
      />
    );
  }

  const hasConnections = allAccounts.length > 0;
  const libraryProviders = auth.providers.filter((p) => p.capabilities.includes("INVENTORY"));
  const watchlistProviders = auth.providers.filter((p) => p.capabilities.includes("WATCHLIST"));
  const otherAccounts = allAccounts.filter(
    (a) => !inventoryAccounts.includes(a) && a.id !== watchlistAccount?.id,
  );

  const [pairingMounted, setPairingMounted] = useState(false);
  const pairingOpen = Boolean(auth.device || auth.isStarting || (auth.target && auth.error));
  if (pairingOpen && !pairingMounted) {
    setPairingMounted(true);
  }
  const pageError =
    (disconnect.error instanceof Error ? disconnect.error.message : undefined) ??
    signOutError ??
    (!pairingOpen ? auth.error : undefined);

  const disconnectIsWatchlist =
    pendingDisconnect !== null && pendingDisconnect.id === watchlistAccount?.id;

  return (
    <div className="vault-app">
      {hasConnections ? (
        <VaultDock left={<DockBackButton />} right={<DockRightControls />} />
      ) : (
        <VaultDock
          right={
            <WarmTooltip label="Sign out">
              <button
                type="button"
                className="dock-icon-btn"
                aria-label="Sign out"
                onClick={() => {
                  feedback(sound, "close");
                  onSignOut();
                }}
              >
                <LogOut size={14} aria-hidden="true" />
              </button>
            </WarmTooltip>
          }
        />
      )}

      <VaultPageTransition>
        <main className="vault-container pb-16 pt-10 sm:pt-12">
          <div className="mx-auto flex max-w-[720px] flex-col gap-9">
            <header className="flex items-center justify-between gap-4 pr-[17px]">
              <div className="min-w-0">
                <h1 className="m-0 truncate text-[28px] font-semibold tracking-[-0.03em] text-white">
                  {userName || "Account"}
                </h1>
                {user.email && user.email !== userName && (
                  <p className="m-0 mt-0.5 truncate text-[13px] text-white/45">{user.email}</p>
                )}
              </div>
              <div className="flex shrink-0 items-center gap-2">
                {startedFromEmpty && hasConnections && (
                  <Link
                    href="/"
                    transitionTypes={["page-fade"]}
                    onClick={() => feedback(sound, "open")}
                    className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-full bg-white px-3.5 text-[12px] font-semibold text-zinc-950 no-underline transition-transform hover:scale-[1.02] active:scale-[0.97]"
                  >
                    <span>Enter Vault</span>
                    <ArrowRight size={12} aria-hidden="true" />
                  </Link>
                )}
                <WarmTooltip label="Sign out">
                  <button
                    type="button"
                    aria-label="Sign out"
                    onClick={() => {
                      feedback(sound, "close");
                      onSignOut();
                    }}
                    className="inline-flex h-8 w-8 cursor-pointer items-center justify-center rounded-full border border-white/[0.1] bg-white/[0.03] text-white/60 transition-colors hover:border-red-400/30 hover:bg-red-500/15 hover:text-red-300"
                  >
                    <LogOut size={13} aria-hidden="true" />
                  </button>
                </WarmTooltip>
              </div>
            </header>

            {pageError && (
              <p className="vault-gate-error !m-0" role="alert">
                {pageError}
              </p>
            )}

            {/* Library */}
            <section className="flex flex-col gap-3.5" aria-labelledby="accounts-library-heading">
              <div className="flex min-h-[30px] items-center justify-between gap-3 pr-[17px]">
                <div className="flex items-center gap-2">
                  <FilmFilledIcon size={15} className="text-white/80" />
                  <h2
                    id="accounts-library-heading"
                    className="m-0 text-[15.5px] font-semibold tracking-[-0.015em] text-white"
                  >
                    Library
                  </h2>
                </div>
                {inventoryAccounts.length > 0 &&
                  libraryProviders.map((provider) => (
                    <WarmTooltip key={provider.id} label={`Add ${provider.displayName} account`}>
                      <button
                        type="button"
                        disabled={auth.isPending}
                        aria-label={`Add ${provider.displayName} account`}
                        onClick={() => {
                          feedback(sound, "open");
                          handleStartConnect(provider.id);
                        }}
                        className="dock-icon-btn"
                      >
                        <Plus size={14} aria-hidden="true" />
                      </button>
                    </WarmTooltip>
                  ))}
              </div>

              {inventoryAccounts.length > 0 ? (
                <div className="flex flex-col gap-2">
                  <AnimatePresence initial={false}>
                    {inventoryAccounts.map((acc) => (
                      <m.div
                        key={acc.id}
                        initial={{ opacity: 0, y: -4, scale: 0.99 }}
                        animate={{ opacity: 1, y: 0, scale: 1 }}
                        exit={{ opacity: 0, y: -4, scale: 0.99 }}
                        transition={{ duration: 0.18, ease: ROW_MOTION_EASE }}
                      >
                        <AccountRow
                          account={acc}
                          sound={sound}
                          isDisconnecting={disconnectingId === acc.id}
                          onReconnect={auth.startReconnect}
                          onDisconnect={setPendingDisconnect}
                        />
                      </m.div>
                    ))}
                  </AnimatePresence>
                </div>
              ) : (
                <div className="flex flex-col gap-2">
                  {libraryProviders.map((provider) => (
                    <EmptyProviderRow
                      key={provider.id}
                      provider={provider}
                      sound={sound}
                      pending={auth.isPending}
                      onConnect={handleStartConnect}
                    />
                  ))}
                </div>
              )}
            </section>

            {/* Watchlist */}
            {(watchlistAccount || watchlistProviders.length > 0) && (
              <section
                className="flex flex-col gap-3.5"
                aria-labelledby="accounts-watchlist-heading"
              >
                <div className="flex min-h-[30px] items-center justify-between gap-3 pr-[17px]">
                  <div className="flex items-center gap-2">
                    <Bookmark
                      size={15}
                      fill="currentColor"
                      strokeWidth={1.6}
                      className="text-white/80"
                      aria-hidden="true"
                    />
                    <h2
                      id="accounts-watchlist-heading"
                      className="m-0 text-[15.5px] font-semibold tracking-[-0.015em] text-white"
                    >
                      Watchlist
                    </h2>
                  </div>
                </div>

                {watchlistAccount ? (
                  <div className="flex flex-col gap-2">
                    <AnimatePresence initial={false}>
                      <m.div
                        key={watchlistAccount.id}
                        initial={{ opacity: 0, y: -4, scale: 0.99 }}
                        animate={{ opacity: 1, y: 0, scale: 1 }}
                        exit={{ opacity: 0, y: -4, scale: 0.99 }}
                        transition={{ duration: 0.18, ease: ROW_MOTION_EASE }}
                      >
                        <AccountRow
                          account={watchlistAccount}
                          sound={sound}
                          isDisconnecting={disconnectingId === watchlistAccount.id}
                          onReconnect={auth.startReconnect}
                          onDisconnect={setPendingDisconnect}
                        />
                      </m.div>
                    </AnimatePresence>
                  </div>
                ) : (
                  <div className="flex flex-col gap-2">
                    {watchlistProviders.map((provider) => (
                      <EmptyProviderRow
                        key={provider.id}
                        provider={provider}
                        sound={sound}
                        pending={auth.isPending}
                        onConnect={handleStartConnect}
                      />
                    ))}
                  </div>
                )}
              </section>
            )}
            {otherAccounts.length > 0 && (
              <section className="flex flex-col gap-3.5" aria-label="Other linked accounts">
                <h2 className="text-[15.5px] font-semibold text-white">Other linked accounts</h2>
                {otherAccounts.map((account) => (
                  <AccountRow
                    key={account.id}
                    account={account}
                    sound={sound}
                    isDisconnecting={disconnectingId === account.id}
                    onReconnect={auth.startReconnect}
                    onDisconnect={setPendingDisconnect}
                  />
                ))}
              </section>
            )}

            <footer className="pt-4">
              <Link
                href="/about"
                transitionTypes={["page-fade"]}
                onClick={() => feedback(sound, "open")}
                className="inline-flex items-center gap-1 text-[12.5px] text-white/40 no-underline transition-colors hover:text-white/80"
              >
                <span>About Vault</span>
                <ChevronRight size={12} aria-hidden="true" />
              </Link>
            </footer>
          </div>
        </main>
      </VaultPageTransition>

      {pairingMounted && (
        <PairingDialog
          open={pairingOpen}
          sound={sound}
          device={auth.device}
          target={auth.target}
          starting={auth.isStarting}
          error={auth.error}
          onClose={auth.cancelAuth}
        />
      )}

      <ConfirmDialog
        open={pendingDisconnect !== null}
        title={
          pendingDisconnect
            ? `Disconnect ${pendingDisconnect.providerLabel} (#${pendingDisconnect.accountName})?`
            : "Disconnect account?"
        }
        description={
          pendingDisconnect?.capabilities.length === 0
            ? "Vault will delete this link and its saved local data. The service is unavailable, so revoke Vault’s access on the provider’s website if needed."
            : disconnectIsWatchlist
              ? "Vault will remove this account’s saved watchlist and watch statuses. Your lists on the provider will stay intact."
              : "Vault will remove this account’s copies and identifications. Reconnecting requires a new sync and may incur AI charges. Your files on the provider will stay intact."
        }
        confirmLabel="Disconnect"
        onConfirm={() => {
          feedback(sound, "close");
          if (pendingDisconnect) {
            setDisconnectingId(pendingDisconnect.id);
            disconnect.mutate({ id: pendingDisconnect.id });
          }
          setPendingDisconnect(null);
        }}
        onCancel={() => {
          feedback(sound, "close");
          setPendingDisconnect(null);
        }}
      />
    </div>
  );
}
