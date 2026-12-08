"use client";

import { useState } from "react";
import { AnimatePresence, motion } from "motion/react";
import { AlertCircle, Check, Copy, X } from "lucide-react";

const COPY_FEEDBACK_MS = 1_800;

export function ErrorToast({
  message,
  diagnostics,
  onRetry,
  onDismiss,
}: {
  message: string | null;
  diagnostics?: string | null;
  onRetry?: () => void;
  onDismiss: () => void;
}) {
  const [copied, setCopied] = useState(false);

  async function copyDiagnostics() {
    if (!diagnostics || !message) return;
    try {
      await navigator.clipboard.writeText(`${message}\n${diagnostics}`);
      setCopied(true);
      window.setTimeout(() => setCopied(false), COPY_FEEDBACK_MS);
    } catch {
      // Clipboard unavailable (e.g. insecure context).
    }
  }

  return (
    <AnimatePresence>
      {message && (
        <motion.div
          key="error-toast"
          role="alert"
          initial={{ opacity: 0, y: 12, scale: 0.96 }}
          animate={{ opacity: 1, y: 0, scale: 1 }}
          exit={{ opacity: 0, y: 8, scale: 0.96 }}
          transition={{ duration: 0.18, ease: "easeOut" }}
          className="vault-toast"
        >
          <AlertCircle size={14} className="vault-toast-icon" aria-hidden="true" />
          <span className="vault-toast-text">{message}</span>
          {diagnostics && (
            <button
              type="button"
              className="vault-toast-close"
              aria-label="Copy error diagnostics"
              title={`Copy diagnostics (${diagnostics})`}
              onClick={() => void copyDiagnostics()}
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
              Retry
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
        </motion.div>
      )}
    </AnimatePresence>
  );
}
