"use client";

import type { ButtonHTMLAttributes } from "react";

export type MediaControlTier = "primary" | "glass" | "ghost";

/**
 * Unified 3-tier circular media overlay control shared by TrailerStage and Movie Details Hero:
 * - `primary` (40px solid white): Play / primary action
 * - `glass` (36px frosted circular glass): persistent state actions (Watchlist, Watched)
 * - `ghost` (36px borderless symbol): ephemeral viewport chrome (Mute, Fullscreen, Close)
 */
export function MediaControlButton({
  tier = "glass",
  active = false,
  emerald = false,
  className = "",
  children,
  ...props
}: ButtonHTMLAttributes<HTMLButtonElement> & {
  tier?: MediaControlTier;
  active?: boolean;
  emerald?: boolean;
}) {
  let tierClasses: string;
  if (tier === "primary") {
    tierClasses =
      "grid h-10 w-10 shrink-0 cursor-pointer place-items-center rounded-full bg-white text-zinc-950 shadow-[0_6px_22px_rgba(0,0,0,0.45)] transition-transform duration-150 ease-out hover:scale-[1.06] active:scale-[0.95] disabled:opacity-50";
  } else if (tier === "ghost") {
    tierClasses =
      "grid h-9 w-9 shrink-0 cursor-pointer place-items-center rounded-full bg-transparent text-white/75 transition-[transform,background-color,color] duration-150 ease-out hover:bg-white/[0.14] hover:text-white active:scale-[0.94] disabled:opacity-50";
  } else {
    const state = emerald
      ? "border-emerald-400/45 bg-emerald-400/15 text-emerald-300"
      : active
        ? "border-white/30 bg-white/[0.2] text-white"
        : "border-white/[0.14] bg-black/45 text-white/80 hover:border-white/30 hover:bg-white/[0.16] hover:text-white";
    tierClasses = `grid h-9 w-9 shrink-0 cursor-pointer place-items-center rounded-full border backdrop-blur-md transition-[transform,background-color,border-color,color] duration-150 ease-out active:scale-[0.94] disabled:opacity-50 ${state}`;
  }

  return (
    <button type="button" className={`${tierClasses} ${className}`.trim()} {...props}>
      {children}
    </button>
  );
}
