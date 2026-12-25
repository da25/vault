"use client";

import { Popover } from "@base-ui/react/popover";

/** Shared Base UI popover sheet wrapper for dock menus and filters. */
export function PopoverSheet({
  open,
  onOpenChange,
  align = "end",
  triggerClassName,
  triggerAriaLabel,
  triggerTitle,
  trigger,
  children,
}: {
  open: boolean;
  onOpenChange: (next: boolean) => void;
  align?: "start" | "center" | "end";
  triggerClassName: string;
  triggerAriaLabel: string;
  triggerTitle?: string;
  trigger: React.ReactNode;
  children: React.ReactNode;
}) {
  return (
    <Popover.Root open={open} onOpenChange={onOpenChange}>
      <Popover.Trigger
        className={triggerClassName}
        aria-label={triggerAriaLabel}
        title={triggerTitle}
      >
        {trigger}
      </Popover.Trigger>
      <Popover.Portal>
        <Popover.Positioner align={align} sideOffset={6} className="vault-menu-positioner">
          <Popover.Popup className="vault-sheet-popup">{children}</Popover.Popup>
        </Popover.Positioner>
      </Popover.Portal>
    </Popover.Root>
  );
}
