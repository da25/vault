"use client";

import { useState } from "react";
import { Check, ListFilter } from "lucide-react";
import { feedback } from "../lib/feedback";
import type { ConnectedAccount } from "../lib/useVaultConnections";
import { ProviderLogo } from "../ui/BrandLogos";
import { PopoverSheet } from "../ui/PopoverSheet";

/** Multi-select connection filter popover positioned next to the sort dropdown. */
export function ConnectionFilterControl({
  accounts,
  selectedIds,
  sound,
  onChange,
}: {
  accounts: ConnectedAccount[];
  selectedIds: string[];
  sound: boolean;
  onChange: (nextIds: string[]) => void;
}) {
  const [open, setOpen] = useState(false);
  const allSelected = selectedIds.length === 0;

  const toggle = (id: string) => {
    feedback(sound, "open");
    if (allSelected) {
      onChange([id]);
      return;
    }
    const next = selectedIds.includes(id)
      ? selectedIds.filter((x) => x !== id)
      : [...selectedIds, id];
    onChange(next.length === 0 || next.length === accounts.length ? [] : next);
  };

  return (
    <PopoverSheet
      open={open}
      onOpenChange={(next) => {
        feedback(sound, next ? "open" : "close");
        setOpen(next);
      }}
      align="start"
      triggerClassName="dock-icon-btn relative"
      triggerAriaLabel={
        allSelected
          ? "Filter library by connection"
          : `Filtered to ${selectedIds.length} of ${accounts.length} connections`
      }
      triggerTitle={
        allSelected
          ? "Filter by connection"
          : `Filtered: ${selectedIds.length}/${accounts.length} connections`
      }
      trigger={
        <>
          <ListFilter size={14} aria-hidden="true" />
          {!allSelected && (
            <span className="vault-attention-dot vault-dock-dot" aria-hidden="true" />
          )}
        </>
      }
    >
      <button
        type="button"
        className="vault-menu-row"
        aria-pressed={allSelected}
        onClick={() => {
          feedback(sound, "open");
          onChange([]);
        }}
      >
        <span className="vault-menu-row-main">
          <span>All connections</span>
        </span>
        {allSelected && <Check size={13} aria-hidden="true" />}
      </button>
      <hr className="vault-menu-sep" />
      {accounts.map((acc) => {
        const checked = !allSelected && selectedIds.includes(acc.id);
        return (
          <button
            key={acc.id}
            type="button"
            className="vault-menu-row"
            aria-pressed={checked}
            onClick={() => toggle(acc.id)}
          >
            <span className="vault-menu-row-main min-w-0">
              <ProviderLogo logoUrl={acc.logoUrl} label={acc.providerLabel} size={14} />
              <span className="truncate">{acc.accountName}</span>
            </span>
            {checked && <Check size={13} className="shrink-0" aria-hidden="true" />}
          </button>
        );
      })}
    </PopoverSheet>
  );
}
