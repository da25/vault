"use client";

import { ArrowRight } from "lucide-react";

export function SignInGate({
  href = "/oauth2/authorization/google",
  error,
  onDemoSignIn,
}: {
  href?: string;
  error?: string;
  onDemoSignIn?: () => void;
}) {
  return (
    <main className="next-gate">
      <div className="next-gate-glow" aria-hidden="true" />
      <div className="next-gate-card">
        <h1 className="next-gate-title">Vault</h1>
        {onDemoSignIn ? (
          <button type="button" className="sym-play-primary next-gate-cta" onClick={onDemoSignIn}>
            <span>Continue with Google</span>
            <ArrowRight size={13} aria-hidden="true" />
          </button>
        ) : (
          <a className="sym-play-primary next-gate-cta" href={href}>
            <span>Continue with Google</span>
            <ArrowRight size={13} aria-hidden="true" />
          </a>
        )}
        {error && (
          <p className="next-gate-error" role="alert">
            {error}
          </p>
        )}
      </div>
    </main>
  );
}
