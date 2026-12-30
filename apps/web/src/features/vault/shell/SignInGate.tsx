"use client";

import { VaultGateStage } from "./VaultGateStage";

export function SignInGate({
  href = "/oauth2/authorization/google",
  error,
}: {
  href?: string;
  error?: string;
}) {
  return <VaultGateStage mode="signin" href={href} error={error} />;
}
