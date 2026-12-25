import { useCallback, useEffect, useRef, useState } from "react";

const DEFAULT_COPY_FEEDBACK_MS = 1_800;

/**
 * Clipboard helper with automatic timeout cleanup on unmount.
 * Supports either boolean feedback (`copy(text)`) or keyed feedback (`copy(text, id)`).
 */
export function useCopyFeedback<K = true>(durationMs = DEFAULT_COPY_FEEDBACK_MS) {
  const [copiedKey, setCopiedKey] = useState<K | null>(null);
  const timerRef = useRef<number | null>(null);

  useEffect(() => {
    return () => {
      if (timerRef.current !== null) {
        window.clearTimeout(timerRef.current);
      }
    };
  }, []);

  const copy = useCallback(
    async (text: string, key: K = true as K): Promise<boolean> => {
      if (!navigator.clipboard?.writeText) return false;
      try {
        await navigator.clipboard.writeText(text);
        setCopiedKey(key);
        if (timerRef.current !== null) {
          window.clearTimeout(timerRef.current);
        }
        timerRef.current = window.setTimeout(() => {
          setCopiedKey((prev) => (prev === key ? null : prev));
        }, durationMs);
        return true;
      } catch {
        return false;
      }
    },
    [durationMs],
  );

  const markCopied = useCallback(
    (key: K = true as K) => {
      setCopiedKey(key);
      if (timerRef.current !== null) {
        window.clearTimeout(timerRef.current);
      }
      timerRef.current = window.setTimeout(() => {
        setCopiedKey((prev) => (prev === key ? null : prev));
      }, durationMs);
    },
    [durationMs],
  );

  return {
    copied: copiedKey !== null,
    copiedKey,
    copy,
    markCopied,
  };
}
