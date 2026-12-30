import { Suspense } from "react";
import { VaultShellProvider } from "@/features/vault/shell/VaultShellContext";

export default function VaultLayout({ children }: { children: React.ReactNode }) {
  return (
    <Suspense>
      <VaultShellProvider>{children}</VaultShellProvider>
    </Suspense>
  );
}
