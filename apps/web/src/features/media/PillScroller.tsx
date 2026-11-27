"use client";

import { useLayoutEffect, useRef, useState } from "react";

/** Horizontal scroller with mouse-wheel translation and zero-churn edge fades. */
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
      const nextLeft = el.scrollLeft > 4;
      const nextRight = maxScroll > 4 && el.scrollLeft < maxScroll - 4;
      setFade((prev) =>
        prev.left === nextLeft && prev.right === nextRight ? prev : { left: nextLeft, right: nextRight },
      );
    }

    update();
    el.addEventListener("scroll", update, { passive: true });
    const observer = new ResizeObserver(update);
    observer.observe(el);
    return () => {
      el.removeEventListener("scroll", update);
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
      onWheel={(e) => {
        const el = ref.current;
        if (!el || el.scrollWidth <= el.clientWidth) return;
        if (Math.abs(e.deltaY) > Math.abs(e.deltaX)) {
          e.preventDefault();
          el.scrollLeft += e.deltaY;
        }
      }}
    >
      {children}
    </div>
  );
}
