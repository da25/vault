"use client";

import { useRef, useState } from "react";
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
  const dragStartY = useRef<number | null>(null);
  const [dragY, setDragY] = useState(0);
  const [dragging, setDragging] = useState(false);

  return (
    <div className="pointer-events-none fixed inset-x-0 bottom-5 z-[70] flex justify-center px-4">
      <AnimatePresence>
        {message && (
          <m.div
            key="error-toast"
            role="alert"
            initial={{ opacity: 0, y: 12, scale: 0.96 }}
            animate={{
              opacity: Math.max(0.25, 1 - dragY / 72),
              y: dragY,
              scale: 1,
            }}
            exit={{ opacity: 0, y: 14, scale: 0.96 }}
            transition={{ duration: dragging ? 0 : 0.18, ease: "easeOut" }}
            onPointerDown={(e) => {
              if ((e.target as HTMLElement).closest("button")) return;
              dragStartY.current = e.clientY;
              setDragging(true);
              e.currentTarget.setPointerCapture(e.pointerId);
            }}
            onPointerMove={(e) => {
              if (dragStartY.current === null) return;
              const dy = Math.max(0, e.clientY - dragStartY.current);
              setDragY(dy);
            }}
            onPointerUp={() => {
              if (dragStartY.current === null) return;
              const shouldDismiss = dragY > 26;
              dragStartY.current = null;
              setDragging(false);
              setDragY(0);
              if (shouldDismiss) onDismiss();
            }}
            onPointerCancel={() => {
              dragStartY.current = null;
              setDragging(false);
              setDragY(0);
            }}
            className="vault-toast pointer-events-auto touch-none select-none"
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
