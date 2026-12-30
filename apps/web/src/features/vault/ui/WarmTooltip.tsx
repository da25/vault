"use client";

import { useEffect, useRef, useState } from "react";

const COLD_DELAY_MS = 380;
const WARM_WINDOW_MS = 650;

let lastClosedAt = 0;

/**
 * Warm Tooltip (macOS / Linear pattern):
 * First hover waits gently (380ms); moving across sibling dock icons while warm
 * reveals darkroom labels instantaneously (0ms). Dismisses immediately on press.
 */
export function WarmTooltip({
  label,
  side = "bottom",
  children,
}: {
  label: string;
  side?: "top" | "bottom";
  children: React.ReactNode;
}) {
  const [open, setOpen] = useState(false);
  const timerRef = useRef<number | null>(null);

  function clearTimer() {
    if (timerRef.current !== null) {
      window.clearTimeout(timerRef.current);
      timerRef.current = null;
    }
  }

  function handleOpen() {
    clearTimer();
    const isWarm = Date.now() - lastClosedAt < WARM_WINDOW_MS;
    if (isWarm) {
      setOpen(true);
    } else {
      timerRef.current = window.setTimeout(() => {
        setOpen(true);
      }, COLD_DELAY_MS);
    }
  }

  function handleClose() {
    clearTimer();
    if (open) {
      lastClosedAt = Date.now();
    }
    setOpen(false);
  }

  useEffect(() => () => clearTimer(), []);

  return (
    <span
      className="relative inline-flex"
      onPointerEnter={handleOpen}
      onPointerLeave={handleClose}
      onPointerDown={handleClose}
      onFocus={handleOpen}
      onBlur={handleClose}
    >
      {children}
      <span
        role="tooltip"
        aria-hidden={!open}
        className={`pointer-events-none absolute left-1/2 z-[65] -translate-x-1/2 whitespace-nowrap rounded-full border border-white/[0.12] bg-[rgb(18_18_22/0.96)] px-2.5 py-1 text-[11px] font-medium tracking-[-0.005em] text-white/90 shadow-[0_10px_28px_rgba(0,0,0,0.65)] backdrop-blur-md transition-[opacity,transform] duration-[130ms] ease-[cubic-bezier(0.22,1,0.36,1)] ${
          side === "bottom" ? "top-full mt-2" : "bottom-full mb-2"
        } ${
          open
            ? "translate-y-0 scale-100 opacity-100"
            : side === "bottom"
              ? "-translate-y-1 scale-[0.96] opacity-0"
              : "translate-y-1 scale-[0.96] opacity-0"
        }`}
      >
        {label}
      </span>
    </span>
  );
}
