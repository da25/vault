"use client";

import { useEffect, useId, useRef } from "react";

const DIALOG_ACTION = {
  CANCEL: "cancel",
  CONFIRM: "confirm",
} as const;

export function ConfirmDialog({
  open,
  title,
  description,
  confirmLabel,
  onConfirm,
  onCancel,
}: {
  open: boolean;
  title: string;
  description: string;
  confirmLabel: string;
  onConfirm: () => void;
  onCancel: () => void;
}) {
  const dialogRef = useRef<HTMLDialogElement>(null);
  const titleId = useId();
  const descId = useId();

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog) return;
    if (open && !dialog.open) {
      dialog.showModal();
    } else if (!open && dialog.open) {
      dialog.close();
    }
  }, [open]);

  return (
    // oxlint-disable-next-line jsx-a11y/click-events-have-key-events, jsx-a11y/no-noninteractive-element-interactions -- native <dialog> handles Escape via onCancel
    <dialog
      ref={dialogRef}
      aria-labelledby={titleId}
      aria-describedby={descId}
      className="vault-dialog"
      onClick={(event) => {
        if (event.target === event.currentTarget) {
          event.currentTarget.close(DIALOG_ACTION.CANCEL);
        }
      }}
      onClose={(event) => {
        const dialog = event.currentTarget;
        const choice = dialog.returnValue;
        // Reset returnValue so Esc/dismiss never leaks a previous button's value.
        dialog.returnValue = "";
        if (choice === DIALOG_ACTION.CONFIRM) {
          onConfirm();
        } else {
          onCancel();
        }
      }}
    >
      <h1 id={titleId} className="vault-dialog-title">
        {title}
      </h1>
      <p id={descId} className="vault-dialog-desc">
        {description}
      </p>
      <form method="dialog" className="vault-dialog-actions">
        <button type="submit" value={DIALOG_ACTION.CANCEL} autoFocus className="sym-pill">
          Cancel
        </button>
        <button type="submit" value={DIALOG_ACTION.CONFIRM} className="vault-btn-danger">
          {confirmLabel}
        </button>
      </form>
    </dialog>
  );
}
