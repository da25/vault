"use client";

import { ArrowRight } from "lucide-react";
import { GoogleLogo } from "../ui/BrandLogos";

export function SignInGate({
  href = "/oauth2/authorization/google",
  error,
}: {
  href?: string;
  error?: string;
}) {
  return (
    <main className="vault-gate">
      <div className="vault-gate-glow" aria-hidden="true" />
      <div className="vault-gate-card">
        <h1 className="vault-gate-title">Vault</h1>
        <a
          className="sym-play-primary vault-gate-cta"
          href={href}
          aria-label="Sign in with Google"
          title="Sign in with Google"
        >
          <GoogleLogo size={16} />
          <ArrowRight size={13} aria-hidden="true" />
        </a>
        {error && (
          <p className="vault-gate-error" role="alert">
            {error}
          </p>
        )}
      </div>
    </main>
  );
}
