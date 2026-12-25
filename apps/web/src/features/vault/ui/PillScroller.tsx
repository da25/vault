"use client";

import { useLayoutEffect, useRef, useState } from "react";

const EDGE_FADE_THRESHOLD_PX = 4;

/** Horizontal scroller with non-passive mouse-wheel translation and zero-churn edge fades. */
export function PillScroller({
  children,
  itemCount,
  className = "",
  label,
}: {
  children: React.ReactNode;
  itemCount: number;
  className?: string;
  label: string;
}) {
  const ref = useRef<HTMLDivElement>(null);
  const [fade, setFade] = useState({ left: false, right: false });

  useLayoutEffect(() => {
    const el = ref.current;
    if (!el) return;

    function update() {
      if (!el) return;
      const maxScroll = el.scrollWidth - el.clientWidth;
      const nextLeft = el.scrollLeft > EDGE_FADE_THRESHOLD_PX;
      const nextRight =
        maxScroll > EDGE_FADE_THRESHOLD_PX && el.scrollLeft < maxScroll - EDGE_FADE_THRESHOLD_PX;
      setFade((prev) =>
        prev.left === nextLeft && prev.right === nextRight
          ? prev
          : { left: nextLeft, right: nextRight },
      );
    }

    function onWheel(event: WheelEvent) {
      if (!el || el.scrollWidth <= el.clientWidth) return;
      if (Math.abs(event.deltaY) > Math.abs(event.deltaX)) {
        event.preventDefault();
        el.scrollLeft += event.deltaY;
      }
    }

    update();
    el.addEventListener("scroll", update, { passive: true });
    el.addEventListener("wheel", onWheel, { passive: false });
    const observer = new ResizeObserver(update);
    observer.observe(el);
    return () => {
      el.removeEventListener("scroll", update);
      el.removeEventListener("wheel", onWheel);
      observer.disconnect();
    };
  }, [itemCount]);

  return (
    <div
      ref={ref}
      role="region"
      aria-label={label}
      className={`sym-pill-scroller ${className}`}
      data-fade-left={fade.left || undefined}
      data-fade-right={fade.right || undefined}
    >
      {children}
    </div>
  );
}
