import { Suspense } from "react";
import { LoginPage } from "@/features/vault/shell/LoginPage";
import { VaultGateStage } from "@/features/vault/shell/VaultGateStage";

export default function Page() {
  return (
    <Suspense fallback={<VaultGateStage mode="loading" label="Opening Vault" />}>
      <LoginPage />
    </Suspense>
  );
}
