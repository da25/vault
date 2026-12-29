"use client";

import { AnimatePresence, m } from "motion/react";
import { AlertCircle, Check, Copy, X } from "lucide-react";
import { useCopyFeedback } from "../lib/useCopyFeedback";

export function ErrorToast({
  message,
  diagnostics,
  actionLabel = "Retry",
  onRetry,
  onDismiss,
}: {
  message: string | null;
  diagnostics?: string | null;
  actionLabel?: string;
  onRetry?: () => void;
  onDismiss: () => void;
}) {
  const { copied, copy } = useCopyFeedback();

  return (
    <div className="pointer-events-none fixed inset-x-0 bottom-5 z-[70] flex justify-center px-4">
      <AnimatePresence>
        {message && (
          <m.div
            key="error-toast"
            role="alert"
            initial={{ opacity: 0, y: 12, scale: 0.96 }}
            animate={{ opacity: 1, y: 0, scale: 1 }}
            exit={{ opacity: 0, y: 8, scale: 0.96 }}
            transition={{ duration: 0.18, ease: "easeOut" }}
            className="vault-toast pointer-events-auto"
          >
            <AlertCircle size={14} className="vault-toast-icon" aria-hidden="true" />
            <span className="vault-toast-text">{message}</span>
            {diagnostics && (
              <button
                type="button"
                className="vault-toast-close"
                aria-label="Copy error diagnostics"
                title={`Copy diagnostics (${diagnostics})`}
                onClick={() => void copy(`${message}\n${diagnostics}`)}
              >
                {copied ? (
                  <Check size={12} aria-hidden="true" />
                ) : (
                  <Copy size={12} aria-hidden="true" />
                )}
              </button>
            )}
            {onRetry && (
              <button type="button" className="vault-toast-retry" onClick={onRetry}>
                {actionLabel}
              </button>
            )}
            <button
              type="button"
              className="vault-toast-close"
              aria-label="Dismiss error"
              onClick={onDismiss}
            >
              <X size={12} aria-hidden="true" />
            </button>
          </m.div>
        )}
      </AnimatePresence>
    </div>
  );
}
