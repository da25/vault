"use client";

import { useEffect, useRef } from "react";
import { usePathname } from "next/navigation";

const WHEEL_MULTIPLIER = 0.65;
const BASE_LERP_AT_60HZ = 0.14;
const STOP_EPSILON_PX = 0.35;
const FRAME_MS_60HZ = 1000 / 60;
const SCROLL_KEYS = new Set(["ArrowUp", "ArrowDown", "PageUp", "PageDown", "Home", "End", " "]);

function isInsideNestedVerticalScroller(target: EventTarget | null): boolean {
  let node = target instanceof HTMLElement ? target : null;
  while (node && node !== document.body && node !== document.documentElement) {
    if (
      node.tagName === "DIALOG" ||
      node.classList.contains("vault-select-popup") ||
      node.classList.contains("vault-sheet-popup")
    ) {
      return true;
    }
    const style = window.getComputedStyle(node);
    const overflowY = style.overflowY;
    if (
      (overflowY === "auto" || overflowY === "scroll" || overflowY === "overlay") &&
      node.scrollHeight > node.clientHeight + 1
    ) {
      return true;
    }
    node = node.parentElement;
  }
  return false;
}

/**
 * Weighted Cinema smooth scrolling (Mode 2: calm 0.65× wheel distance, frame-rate independent
 * 0.14 exponential damping at 60Hz/120Hz ProMotion).
 *
 * - Leaves touchscreens (`touchstart`/`touchmove`) 100% native.
 * - Never intercepts pinch-zoom, horizontal rails (Cast strip), dialogs, popovers, or nested scrollers.
 * - Cancels cleanly on route changes, keyboard scroll keys, scrollbar clicks, or `prefers-reduced-motion: reduce`.
 */
export function VaultSmoothScroll() {
  const pathname = usePathname();
  const rafRef = useRef<number | null>(null);
  const currentYRef = useRef(0);
  const targetYRef = useRef(0);
  const lastFrameTimeRef = useRef(0);

  useEffect(() => {
    const cancel = () => {
      if (rafRef.current !== null) {
        window.cancelAnimationFrame(rafRef.current);
        rafRef.current = null;
      }
      currentYRef.current = window.scrollY;
      targetYRef.current = window.scrollY;
    };

    cancel();

    const reducedMotionQuery = window.matchMedia("(prefers-reduced-motion: reduce)");
    if (reducedMotionQuery.matches) return;

    function tick(now: number) {
      const dt = lastFrameTimeRef.current
        ? Math.min(64, Math.max(4, now - lastFrameTimeRef.current))
        : FRAME_MS_60HZ;
      lastFrameTimeRef.current = now;

      const prev = currentYRef.current;
      const diff = targetYRef.current - prev;

      if (Math.abs(diff) < STOP_EPSILON_PX) {
        currentYRef.current = targetYRef.current;
        window.scrollTo(0, currentYRef.current);
        rafRef.current = null;
        lastFrameTimeRef.current = 0;
        return;
      }

      // Frame-rate independent exponential damping so 60Hz and 120Hz ProMotion feel identical
      const alpha = 1 - Math.pow(1 - BASE_LERP_AT_60HZ, dt / FRAME_MS_60HZ);
      currentYRef.current = prev + diff * alpha;
      window.scrollTo(0, currentYRef.current);
      rafRef.current = window.requestAnimationFrame(tick);
    }

    function onWheel(e: WheelEvent) {
      if (reducedMotionQuery.matches) return;
      if (e.ctrlKey || e.metaKey) return;
      if (Math.abs(e.deltaX) > Math.abs(e.deltaY)) return;
      if (document.fullscreenElement) return;
      if (isInsideNestedVerticalScroller(e.target)) return;

      e.preventDefault();

      if (rafRef.current === null) {
        currentYRef.current = window.scrollY;
        targetYRef.current = window.scrollY;
        lastFrameTimeRef.current = 0;
      }

      const maxScroll = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
      const normalizedDelta =
        e.deltaMode === 1
          ? e.deltaY * 32
          : e.deltaMode === 2
            ? e.deltaY * window.innerHeight
            : e.deltaY;

      targetYRef.current = Math.min(
        maxScroll,
        Math.max(0, targetYRef.current + normalizedDelta * WHEEL_MULTIPLIER),
      );

      if (rafRef.current === null) {
        rafRef.current = window.requestAnimationFrame(tick);
      }
    }

    function onKeyDown(e: KeyboardEvent) {
      if (SCROLL_KEYS.has(e.key)) cancel();
    }

    function onScroll() {
      if (rafRef.current === null) {
        currentYRef.current = window.scrollY;
        targetYRef.current = window.scrollY;
      }
    }

    window.addEventListener("wheel", onWheel, { passive: false });
    window.addEventListener("scroll", onScroll, { passive: true });
    window.addEventListener("keydown", onKeyDown, { passive: true });
    window.addEventListener("mousedown", cancel, { passive: true });

    return () => {
      cancel();
      window.removeEventListener("wheel", onWheel);
      window.removeEventListener("scroll", onScroll);
      window.removeEventListener("keydown", onKeyDown);
      window.removeEventListener("mousedown", cancel);
    };
  }, [pathname]);

  return null;
}
