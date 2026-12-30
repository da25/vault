"use client";

import dynamic from "next/dynamic";

const Analytics = dynamic(() => import("@vercel/analytics/next").then((mod) => mod.Analytics), {
  ssr: false,
});

const SpeedInsights = dynamic(
  () => import("@vercel/speed-insights/next").then((mod) => mod.SpeedInsights),
  { ssr: false },
);

/** Defers non-critical Vercel telemetry scripts until after client hydration. */
export function DeferredTelemetry() {
  return (
    <>
      <Analytics />
      <SpeedInsights />
    </>
  );
}
