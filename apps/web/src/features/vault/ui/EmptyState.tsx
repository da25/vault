"use client";

/** Centered empty/no-match shelf state with an optional primary or pill action. */
export function EmptyState({ message, action }: { message: string; action?: React.ReactNode }) {
  return (
    <main className="vault-empty-state">
      <p className="vault-empty-copy">{message}</p>
      {action}
    </main>
  );
}
