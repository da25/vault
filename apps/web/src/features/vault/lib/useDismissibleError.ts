import { useState } from "react";

/**
 * Dismissible error state keyed by occurrence (`errorKey`, e.g. TanStack Query's `errorUpdatedAt`),
 * so dismissing an error never permanently suppresses a later recurrence with the same message.
 */
export function useDismissibleError(message: string | null, errorKey?: string | number | null) {
  const [dismissedToken, setDismissedToken] = useState<string | null>(null);
  const currentToken = message ? `${message}::${errorKey ?? ""}` : null;
  const visibleMessage = currentToken && currentToken !== dismissedToken ? message : null;

  return {
    visibleMessage,
    dismiss: () => setDismissedToken(currentToken),
    reset: () => setDismissedToken(null),
  };
}
