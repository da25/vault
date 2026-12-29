"use client";

import { Disc3 } from "lucide-react";

/**
 * Resolution glyph with deliberate visual prominence:
 * - 4K (2160p): solid high-contrast white fill (flagship beacon)
 * - HD (1080p) / SD: quiet hollow hairline frame (recedes behind 4K)
 */
export function ResolutionGlyph({ resolution }: { resolution?: string | null }) {
  if (!resolution) return null;
  const normalized = resolution.toLowerCase();
  const is4k = normalized.includes("2160") || normalized.includes("4k");
  const is1080 = normalized.includes("1080");
  const label = is4k ? "4K" : is1080 ? "HD" : resolution.replace(/p$/i, "");
  const title = is4k ? "4K Ultra HD (2160p)" : is1080 ? "Full HD (1080p)" : resolution;

  if (is4k) {
    return (
      <span title={title} aria-label={title} className="inline-flex shrink-0 items-center">
        <svg width="30" height="18" viewBox="0 0 30 18" fill="none" aria-hidden="true">
          <rect width="30" height="18" rx="4" fill="rgba(255,255,255,0.92)" />
          <text
            x="15"
            y="12.4"
            textAnchor="middle"
            fill="#08080a"
            fontSize="10"
            fontWeight="800"
            fontFamily="-apple-system, BlinkMacSystemFont, system-ui, sans-serif"
            letterSpacing="0.3"
          >
            4K
          </text>
        </svg>
      </span>
    );
  }

  return (
    <span
      title={title}
      aria-label={title}
      className="inline-flex shrink-0 items-center text-white/55"
    >
      <svg width="30" height="18" viewBox="0 0 30 18" fill="none" aria-hidden="true">
        <rect
          x="0.75"
          y="0.75"
          width="28.5"
          height="16.5"
          rx="3.5"
          stroke="currentColor"
          strokeWidth="1.15"
          strokeOpacity="0.45"
        />
        <text
          x="15"
          y="12.2"
          textAnchor="middle"
          fill="currentColor"
          fontSize="9.2"
          fontWeight="700"
          fontFamily="-apple-system, BlinkMacSystemFont, system-ui, sans-serif"
          letterSpacing="0.3"
        >
          {label}
        </text>
      </svg>
    </span>
  );
}

/** Lossless Blu-ray disc icon for Remux releases. */
export function RemuxGlyph() {
  return (
    <span
      title="Lossless Blu-ray Remux"
      aria-label="Lossless Blu-ray Remux"
      className="inline-flex shrink-0 items-center text-white/82"
    >
      <Disc3 size={16} strokeWidth={1.85} aria-hidden="true" />
    </span>
  );
}

/** Canonical Dolby Double-D facing semicircles mark for Dolby Vision (flagship HDR prominence). */
export function DolbyVisionGlyph() {
  return (
    <span
      title="Dolby Vision"
      aria-label="Dolby Vision"
      className="inline-flex shrink-0 items-center text-white/88"
    >
      <svg width="24" height="16" viewBox="0 0 24 16" fill="none" aria-hidden="true">
        <rect
          x="0.75"
          y="0.75"
          width="22.5"
          height="14.5"
          rx="3"
          fill="rgba(255,255,255,0.08)"
          stroke="currentColor"
          strokeWidth="1.15"
          strokeOpacity="0.55"
        />
        {/* Left D */}
        <path
          d="M4.6 3.9H7.1C9.35 3.9 10.8 5.5 10.8 8C10.8 10.5 9.35 12.1 7.1 12.1H4.6V3.9Z"
          fill="currentColor"
        />
        {/* Right D */}
        <path
          d="M19.4 3.9H16.9C14.65 3.9 13.2 5.5 13.2 8C13.2 10.5 14.65 12.1 16.9 12.1H19.4V3.9Z"
          fill="currentColor"
        />
      </svg>
    </span>
  );
}

/** Monochrome framed HDR / HDR10+ badge. */
export function HdrGlyph({ plus = false }: { plus?: boolean }) {
  const label = plus ? "HDR+" : "HDR";
  const title = plus ? "HDR10+" : "HDR";
  return (
    <span
      title={title}
      aria-label={title}
      className="inline-flex shrink-0 items-center text-white/60"
    >
      <svg
        width={plus ? "34" : "30"}
        height="16"
        viewBox={plus ? "0 0 34 16" : "0 0 30 16"}
        fill="none"
        aria-hidden="true"
      >
        <rect
          x="0.75"
          y="0.75"
          width={plus ? "32.5" : "28.5"}
          height="14.5"
          rx="3"
          stroke="currentColor"
          strokeWidth="1.15"
          strokeOpacity="0.45"
        />
        <text
          x={plus ? "17" : "15"}
          y="11"
          textAnchor="middle"
          fill="currentColor"
          fontSize="8.2"
          fontWeight="700"
          fontFamily="-apple-system, BlinkMacSystemFont, system-ui, sans-serif"
          letterSpacing="0.35"
        >
          {label}
        </text>
      </svg>
    </span>
  );
}

/** Spatial concentric dome sound-arcs symbol for Dolby Atmos. */
export function AtmosGlyph() {
  return (
    <span
      title="Dolby Atmos"
      aria-label="Dolby Atmos"
      className="inline-flex shrink-0 items-center text-white/82"
    >
      <svg width="20" height="16" viewBox="0 0 20 16" fill="none" aria-hidden="true">
        <path
          d="M2.4 12.4C3.5 7.2 6.5 4.2 10 4.2C13.5 4.2 16.5 7.2 17.6 12.4"
          stroke="currentColor"
          strokeWidth="1.45"
          strokeLinecap="round"
        />
        <path
          d="M5.3 12.4C6.1 9.1 7.9 7.2 10 7.2C12.1 7.2 13.9 9.1 14.7 12.4"
          stroke="currentColor"
          strokeWidth="1.45"
          strokeLinecap="round"
        />
        <circle cx="10" cy="12" r="1.6" fill="currentColor" />
      </svg>
    </span>
  );
}

/** Monochrome etched DTS-HD symbol. */
export function DtsHdGlyph() {
  return (
    <span
      title="DTS-HD Master Audio"
      aria-label="DTS-HD Master Audio"
      className="inline-flex shrink-0 items-center text-white/58"
    >
      <svg width="28" height="16" viewBox="0 0 28 16" fill="none" aria-hidden="true">
        <rect
          x="0.75"
          y="0.75"
          width="26.5"
          height="14.5"
          rx="3"
          stroke="currentColor"
          strokeWidth="1.15"
          strokeOpacity="0.4"
        />
        <text
          x="14"
          y="11"
          textAnchor="middle"
          fill="currentColor"
          fontSize="8.2"
          fontWeight="800"
          fontStyle="italic"
          fontFamily="-apple-system, BlinkMacSystemFont, system-ui, sans-serif"
          letterSpacing="0.4"
        >
          dts
        </text>
      </svg>
    </span>
  );
}

/** Monochrome etched Dolby TrueHD symbol. */
export function TrueHdGlyph() {
  return (
    <span
      title="Dolby TrueHD"
      aria-label="Dolby TrueHD"
      className="inline-flex shrink-0 items-center text-white/68"
    >
      <svg width="36" height="16" viewBox="0 0 36 16" fill="none" aria-hidden="true">
        <rect
          x="0.75"
          y="0.75"
          width="34.5"
          height="14.5"
          rx="3"
          stroke="currentColor"
          strokeWidth="1.15"
          strokeOpacity="0.45"
        />
        <text
          x="18"
          y="11"
          textAnchor="middle"
          fill="currentColor"
          fontSize="7.4"
          fontWeight="700"
          fontFamily="-apple-system, BlinkMacSystemFont, system-ui, sans-serif"
          letterSpacing="0.2"
        >
          TrueHD
        </text>
      </svg>
    </span>
  );
}

export interface SpecColumnMask {
  resolution: boolean;
  hdr: boolean;
  audio: boolean;
  remux: boolean;
}

const ALL_SPEC_COLUMNS: SpecColumnMask = {
  resolution: true,
  hdr: true,
  audio: true,
  remux: true,
};

/** Computes which spec columns have at least one value across all release rows. */
export function computeSpecColumns(
  rows: ReadonlyArray<{ videoResolution?: string | null; badges: readonly string[] }>,
): SpecColumnMask {
  let resolution = false;
  let hdr = false;
  let audio = false;
  let remux = false;
  for (const row of rows) {
    if (row.videoResolution) resolution = true;
    if (row.badges.includes("DV") || row.badges.includes("HDR10+") || row.badges.includes("HDR")) {
      hdr = true;
    }
    if (
      row.badges.includes("Atmos") ||
      row.badges.includes("TrueHD") ||
      row.badges.includes("DTS-HD")
    ) {
      audio = true;
    }
    if (row.badges.includes("Remux")) remux = true;
  }
  return { resolution, hdr, audio, remux };
}

/**
 * Compact semantic glyph grid rendering only columns active in at least one row,
 * keeping every badge and trailing filename vertically aligned across all rows:
 * Col 1 (Resolution) · Col 2 (Dynamic Range) · Col 3 (Audio) · Col 4 (Lossless Source)
 */
export function ReleaseSpecGlyphs({
  resolution,
  badges,
  columns = ALL_SPEC_COLUMNS,
}: {
  resolution?: string | null;
  badges: string[];
  columns?: SpecColumnMask;
}) {
  const tracks: string[] = [];
  if (columns.resolution) tracks.push("44px");
  if (columns.hdr) tracks.push("44px");
  if (columns.audio) tracks.push("44px");
  if (columns.remux) tracks.push("28px");
  if (tracks.length === 0) return null;

  const hasRemux = badges.includes("Remux");
  const hasDv = badges.includes("DV");
  const hasHdrPlus = badges.includes("HDR10+");
  const hasHdr = badges.includes("HDR");
  const hasAtmos = badges.includes("Atmos");
  const hasTrueHd = badges.includes("TrueHD");
  const hasDtsHd = badges.includes("DTS-HD");

  return (
    <span className="grid shrink-0 items-center" style={{ gridTemplateColumns: tracks.join(" ") }}>
      {columns.resolution && (
        <span className="flex items-center">
          <ResolutionGlyph resolution={resolution} />
        </span>
      )}

      {columns.hdr && (
        <span className="flex items-center">
          {hasDv ? (
            <DolbyVisionGlyph />
          ) : hasHdrPlus ? (
            <HdrGlyph plus />
          ) : hasHdr ? (
            <HdrGlyph />
          ) : null}
        </span>
      )}

      {columns.audio && (
        <span className="flex items-center">
          {hasAtmos ? (
            <AtmosGlyph />
          ) : hasTrueHd ? (
            <TrueHdGlyph />
          ) : hasDtsHd ? (
            <DtsHdGlyph />
          ) : null}
        </span>
      )}

      {columns.remux && (
        <span className="flex items-center">{hasRemux ? <RemuxGlyph /> : null}</span>
      )}
    </span>
  );
}
