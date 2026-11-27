"use client";

import { AnimatePresence, motion } from "motion/react";
import { AlertCircle, X } from "lucide-react";

export function ErrorToast({
  message,
  onRetry,
  onDismiss,
}: {
  message: string | null;
  onRetry?: () => void;
  onDismiss: () => void;
}) {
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
