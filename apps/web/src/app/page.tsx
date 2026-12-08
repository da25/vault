import { Suspense } from "react";
import { VaultApp } from "@/features/vault/VaultApp";

export default function Page() {
  return (
    <Suspense>
      <VaultApp />
    </Suspense>
  );
}
