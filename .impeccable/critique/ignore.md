# Ignored Critique Findings (Confirmed Product Decisions)

These behaviors are intentional product choices confirmed by the owner and should be silently ignored in future critiques:

1. **TrailerStage Play button (`▶`) navigates to `/media/[id]`:** Intentional; do not flag as a navigation-vs-playback mismatch.
2. **Pure-symbol chrome (`VaultTabs`, DMM pill, release rows):** Intentional adherence to "symbols over sentences"; rely on native browser `title` / `aria-label` accessibility on hover/focus rather than adding text labels to tabs, DMM pill, or release rows.
3. **No keyboard shortcuts panel in `DockRightControls`:** Intentional to keep the Options popover minimal.
4. **Scoped `prefers-reduced-motion` handling:** Only suppress ambient hero trailer autoplay on Media Detail (providing the manual Play Trailer button); do not demand disabling smooth scrolling or micro-interactions elsewhere.
