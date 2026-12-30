import { Suspense } from "react";
import { VaultShellProvider } from "@/features/vault/shell/VaultShellContext";
import { VaultSmoothScroll } from "@/features/vault/shell/VaultSmoothScroll";

export default function VaultLayout({ children }: { children: React.ReactNode }) {
  return (
    <Suspense>
      <VaultShellProvider>
        <VaultSmoothScroll />
        {children}
      </VaultShellProvider>
    </Suspense>
  );
}
