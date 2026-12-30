"use client";

import "../styles/vault.css";
import { useEffect, useState } from "react";
import { useRouter } from "next/navigation";
import { useQuery } from "@tanstack/react-query";
import { parseAsString, useQueryState } from "nuqs";
import { currentUserQuery } from "../lib/queries";
import { VaultGateStage } from "./VaultGateStage";

const LOGIN_QUERY_PARAM = "login";
const LOGIN_FAILED_VALUE = "failed";

/** Dedicated `/login` route view: redirects authenticated users to `/` and shows the darkroom Sign-In gate otherwise. */
export function LoginPage() {
  const router = useRouter();
  const [loginParam, setLoginParam] = useQueryState(LOGIN_QUERY_PARAM, parseAsString);
  const [loginFailed] = useState(() => loginParam === LOGIN_FAILED_VALUE);
  const me = useQuery(currentUserQuery());

  useEffect(() => {
    if (loginParam === LOGIN_FAILED_VALUE) {
      void setLoginParam(null, { history: "replace" });
    }
  }, [loginParam, setLoginParam]);

  useEffect(() => {
    if (me.data) {
      router.replace("/");
    }
  }, [me.data, router]);

  if (me.isPending || me.data) {
    return <VaultGateStage mode="loading" label="Opening Vault" />;
  }

  if (me.error) {
    return (
      <VaultGateStage
        mode="error"
        error={me.error instanceof Error ? me.error.message : "Could not connect to Vault."}
        onRetry={() => void me.refetch()}
      />
    );
  }

  return (
    <VaultGateStage
      mode="signin"
      error={
        loginFailed
          ? "Sign-in failed. Make sure your Google account has a verified email and try again."
          : undefined
      }
    />
  );
}
