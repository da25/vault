"use client";

import { AnimatePresence, m } from "motion/react";
import { ArrowRight } from "lucide-react";
import { usePrefersReducedMotion } from "../lib/usePrefersReducedMotion";
import { GoogleLogo } from "../ui/BrandLogos";

const EASE_OUT_EXPO: [number, number, number, number] = [0.22, 1, 0.36, 1];

/**
 * Unified darkroom gate shared by cold-start loading (`mode="loading"`)
 * and signed-out authentication (`mode="signin"`), so resolving from cold-start to Sign-In
 * smoothly glides `Vault` up -24px inside the exact same centered halo with zero jump.
 */
export function VaultGateStage({
  mode,
  label = "Opening Vault",
  href = "/oauth2/authorization/google",
  error,
  onRetry,
}: {
  mode: "loading" | "signin" | "error";
  label?: string;
  href?: string;
  error?: string | null;
  onRetry?: () => void;
}) {
  const reducedMotion = usePrefersReducedMotion();
  const isLoading = mode === "loading";
  const isSignIn = mode === "signin";

  return (
    <div className="vault-app">
      <main
        className="vault-gate relative overflow-hidden"
        role={isLoading ? "status" : undefined}
        aria-label={isLoading ? label : undefined}
      >
        <div
          aria-hidden="true"
          className={`vault-gate-halo ${
            mode !== "error" ? "vault-gate-halo-breathing" : "opacity-[0.78]"
          }`}
        />

        {mode === "error" ? (
          <div className="vault-gate-card relative z-10">
            <p className="vault-gate-error" role="alert">
              {error ?? "Could not connect to Vault."}
            </p>
            {onRetry && (
              <button type="button" className="sym-pill" onClick={onRetry}>
                Retry
              </button>
            )}
          </div>
        ) : (
          <m.div
            initial={isSignIn && !reducedMotion ? { y: 0 } : false}
            animate={{ y: isSignIn ? -24 : 0 }}
            transition={{ duration: reducedMotion ? 0 : 0.42, ease: EASE_OUT_EXPO }}
            className="relative z-10 flex items-center justify-center"
          >
            <h1
              style={{ color: "color(display-p3 1 1 1)" }}
              className={`m-0 text-[44px] leading-none font-semibold tracking-[-0.045em] text-white transition-opacity duration-250 ease-out ${
                isLoading ? "vault-gate-wordmark-breathing" : ""
              }`}
            >
              Vault
            </h1>

            <AnimatePresence>
              {isSignIn && (
                <m.div
                  key="signin-controls"
                  initial={reducedMotion ? false : { opacity: 0, y: 12, filter: "blur(4px)" }}
                  animate={{ opacity: 1, y: 0, filter: "blur(0px)" }}
                  exit={{ opacity: 0, y: 4 }}
                  transition={{
                    duration: reducedMotion ? 0 : 0.38,
                    delay: reducedMotion ? 0 : 0.06,
                    ease: EASE_OUT_EXPO,
                  }}
                  className="absolute top-[calc(100%+26px)] flex flex-col items-center gap-4"
                >
                  <a
                    className="vault-gate-cta group inline-flex items-center justify-center gap-2 rounded-full border border-white/[0.16] bg-[#0d0d11] text-white/80 no-underline transition-[background-color,border-color,color,transform] duration-150 hover:border-white/[0.34] hover:bg-[#17171e] hover:text-white active:scale-[0.96]"
                    href={href}
                    aria-label="Sign in with Google"
                    title="Sign in with Google"
                  >
                    <GoogleLogo size={16} />
                    <ArrowRight
                      size={13}
                      aria-hidden="true"
                      className="transition-transform duration-150 group-hover:translate-x-0.5"
                    />
                  </a>
                  {error && (
                    <p className="vault-gate-error whitespace-nowrap" role="alert">
                      {error}
                    </p>
                  )}
                </m.div>
              )}
            </AnimatePresence>
          </m.div>
        )}
      </main>
    </div>
  );
}
