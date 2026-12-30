"use client";

import { DockRightControls } from "../shell/DockRightControls";
import { DockBackButton, VaultDock, VaultTabs } from "../shell/ShelfControls";
import { VaultPageTransition } from "../ui/VaultViewTransition";

export function DetailCopiesSynopsisSkeleton() {
  return (
    <div
      aria-hidden="true"
      className="grid grid-cols-1 gap-8 lg:grid-cols-2 lg:items-start lg:gap-12 xl:gap-16"
    >
      <div className="flex flex-col gap-2.5">
        <div className="h-[50px] w-full rounded-xl border border-white/[0.04] bg-[#141417]/75" />
        <div className="h-[50px] w-full rounded-xl border border-white/[0.04] bg-[#141417]/55" />
      </div>
      <div className="flex flex-col gap-2.5 lg:pt-1">
        <div className="h-3.5 w-full rounded-full bg-white/[0.06]" />
        <div className="h-3.5 w-[92%] rounded-full bg-white/[0.05]" />
        <div className="h-3.5 w-[74%] rounded-full bg-white/[0.04]" />
        <div className="mt-2 h-3 w-40 rounded-full bg-white/[0.05]" />
      </div>
    </div>
  );
}

export function DetailEnrichmentSkeleton() {
  return (
    <div aria-hidden="true" className="flex flex-col gap-12">
      <div>
        <div className="mb-4 h-4 w-12 rounded-full bg-white/[0.07]" />
        <div className="flex gap-4 overflow-hidden pb-2">
          {Array.from({ length: 8 }, (_, idx) => (
            <div key={idx} className="w-[118px] shrink-0">
              <div className="aspect-[3/4] w-full rounded-lg border border-white/[0.05] bg-[#141417]" />
              <div className="mt-2 h-3 w-20 rounded-full bg-white/[0.06]" />
              <div className="mt-1.5 h-2.5 w-14 rounded-full bg-white/[0.04]" />
            </div>
          ))}
        </div>
      </div>

      <div>
        <div className="mb-4 h-4 w-28 rounded-full bg-white/[0.07]" />
        <div className="grid grid-cols-1 gap-[var(--shelf-space)] sm:grid-cols-2 lg:grid-cols-3">
          {Array.from({ length: 3 }, (_, idx) => (
            <div
              key={idx}
              className="aspect-video w-full rounded-lg border border-white/[0.05] bg-[#141417]"
            />
          ))}
        </div>
      </div>
    </div>
  );
}

export function MediaDetailColdSkeleton() {
  return (
    <div
      className="vault-app relative min-h-dvh bg-[#08080a] text-white/90"
      aria-busy="true"
      aria-label="Loading title"
    >
      <VaultDock left={<DockBackButton />} center={<VaultTabs />} right={<DockRightControls />} />
      <VaultPageTransition>
        <main className="flex-1 pb-12">
          <section className="relative w-full overflow-hidden">
            <div className="relative h-[56vh] min-h-[400px] max-h-[580px] w-full overflow-hidden bg-[#0b0b0d]">
              <div className="absolute inset-x-0 bottom-0 z-10">
                <div className="vault-container flex items-end justify-between gap-6 pb-8">
                  <div className="flex flex-col gap-3">
                    <div className="h-12 w-64 rounded-lg bg-white/[0.07] sm:h-14 sm:w-80" />
                    <div className="h-3.5 w-52 rounded-full bg-white/[0.05]" />
                  </div>
                  <div className="flex items-center gap-2">
                    <div className="h-9 w-9 rounded-full border border-white/[0.08] bg-white/[0.05]" />
                    <div className="h-9 w-9 rounded-full border border-white/[0.08] bg-white/[0.05]" />
                  </div>
                </div>
              </div>
            </div>
          </section>

          <div className="vault-container flex flex-col gap-12 pt-4">
            <DetailCopiesSynopsisSkeleton />
            <DetailEnrichmentSkeleton />
          </div>
        </main>
      </VaultPageTransition>
    </div>
  );
}
