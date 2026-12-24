import { type ReactNode, useCallback } from "react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Toast } from "../Toast.tsx";
import { driveParts } from "./driveShared.tsx";

const DriveModalBackdrop = driveParts.ModalBackdrop;
import type { DriveUploadProgress } from "./driveTypes.ts";

export type DriveUploadToastProps = {
  /** Active upload transfer state, or null when idle. */
  upload: DriveUploadProgress | null;
  /** Whether the upload is paused rather than running. */
  paused?: boolean;
  /** Resumes a paused upload; the button renders only when provided. */
  onResume?: () => void;
  /** Cancels the upload. */
  onCancel?: () => void;
  /** Shifts upward to clear the Ask Alpha floating dock when active. */
  clearDock?: boolean;
  /** Additional classes for positioning. */
  className?: string;
};

/** Floating upload progress strip shown above Drive's FAB and bottom navigation. */
export function DriveUploadToast({ upload, paused = false, onResume, onCancel, clearDock = false, className }: DriveUploadToastProps) {
  if (!upload) return null;
  const pct = Math.min(100, Math.max(0, Math.round(upload.percent)));
  return (
    <div
      role="status"
      aria-live="polite"
      className={cn(
        "absolute inset-x-4 z-20 flex flex-col gap-1.75 rounded-list-icon border border-drive-border bg-drive-bg px-3.5 py-3 text-drive-fg shadow-md dark:shadow-md-dark",
        clearDock
          ? "bottom-[calc(--spacing(38)+var(--alpha-dock-overlap,0px)+var(--alpha-safe-bottom))]"
          : "bottom-[calc(--spacing(38)+var(--alpha-safe-bottom))]",
        className,
      )}
    >
      <div className="flex items-center justify-between gap-2 text-meta font-medium">
        <span className="min-w-0 flex-1 truncate">{paused ? "Paused" : "Uploading"} {upload.name}</span>
        {onResume ? (
          <button
            type="button"
            onClick={onResume}
            className={cn(focusRing, "min-h-7 shrink-0 rounded-full px-2.5 text-meta font-semibold text-drive-accent hover:bg-drive-accent/10")}
          >
            Resume
          </button>
        ) : null}
        {onCancel ? (
          <button
            type="button"
            onClick={onCancel}
            className={cn(focusRing, "min-h-7 shrink-0 rounded-full px-2.5 text-meta font-semibold text-drive-accent hover:bg-drive-accent/10")}
          >
            Cancel
          </button>
        ) : null}
      </div>
      <div className="h-1.5 w-full overflow-hidden rounded-full bg-drive-surface-high">
        <div className="h-full rounded-full bg-drive-accent transition-all duration-base ease-standard" style={{ width: `${pct}%` }} />
      </div>
    </div>
  );
}

export type DriveUndoToastProps = {
  /** Notice message, e.g. "Moved to trash". */
  message: string;
  /** Optional Undo callback; Undo button renders only when provided. */
  onUndo?: () => void;
  /** Custom Undo button label. */
  undoLabel?: string;
  /** Puts the notice away; the Dismiss button renders only when provided. */
  onDismiss?: () => void;
  /** Shifts upward to clear the Ask Alpha floating dock and Drive bottom nav when active. */
  clearDock?: boolean;
  /** Additional classes. */
  className?: string;
};

/** Drive confirmation / Trash undo toast built on Alpha's accessible Toast primitive. */
export function DriveUndoToast({ message, onUndo, undoLabel = "Undo", onDismiss, clearDock = false, className }: DriveUndoToastProps) {
  return (
    <div
      role="status"
      aria-live="polite"
      className={cn(
        "pointer-events-none absolute inset-x-4 z-toast flex justify-center",
        clearDock
          ? "bottom-[calc(--spacing(38)+var(--alpha-dock-overlap,0px)+var(--alpha-safe-bottom))]"
          : "bottom-[calc(--spacing(38)+var(--alpha-safe-bottom))]",
      )}
    >
      <Toast onUndo={onUndo} undoLabel={undoLabel} onDismiss={onDismiss} className={className}>
        {message}
      </Toast>
    </div>
  );
}

export type DriveTextPromptDialogProps = {
  /** Whether the dialog is open. */
  open: boolean;
  /** Dialog heading (e.g. "Rename" or "New folder"). */
  title: string;
  /** Accessible label for the text input. */
  inputLabel: string;
  /** Current text field value. */
  value: string;
  /** Confirm button label (e.g. "Rename" or "Create"). */
  confirmLabel: string;
  /** Updates the input draft. */
  onValueChange: (value: string) => void;
  /** Cancels and closes the dialog. */
  onCancel: () => void;
  /** Confirms the text prompt. */
  onConfirm: () => void;
};

/** Centered Material 3 text prompt dialog for Rename and New Folder flows. */
export function DriveTextPromptDialog({ open, title, inputLabel, value, confirmLabel, onValueChange, onCancel, onConfirm }: DriveTextPromptDialogProps) {
  const focusInput = useCallback((node: HTMLInputElement | null) => {
    node?.focus();
  }, []);

  if (!open) return null;
  return (
    <DriveModalBackdrop onCancel={onCancel}>
      <div
        role="dialog"
        data-screen-withheld-view=""
        aria-modal="true"
        aria-label={title}
        onClick={(event) => event.stopPropagation()}
        className="w-full max-w-84"
      >
        <form
          onSubmit={(event) => {
            event.preventDefault();
            if (value.trim()) onConfirm();
          }}
          className="flex w-full flex-col gap-3.5 rounded-panel bg-drive-bg p-5.5 text-drive-fg shadow-lg dark:shadow-md-dark"
        >
          <h2 className="text-xl font-medium">{title}</h2>
          <input
            ref={focusInput}
            type="text"
            aria-label={inputLabel}
            value={value}
            onChange={(event) => onValueChange(event.target.value)}
            className="min-h-11.5 w-full rounded-md border border-drive-border bg-transparent px-3.5 text-base text-drive-fg outline-none focus:border-drive-accent"
          />
          <div className="flex justify-end gap-1.5 pt-1">
            <button
              type="button"
              onClick={onCancel}
              className={cn(focusRing, "min-h-9 rounded-full px-3 text-meta font-semibold text-drive-accent hover:bg-drive-accent/10")}
            >
              Cancel
            </button>
            <button
              type="submit"
              disabled={!value.trim()}
              className={cn(focusRing, "min-h-9 rounded-full px-3 text-meta font-semibold text-drive-accent hover:bg-drive-accent/10 disabled:opacity-45")}
            >
              {confirmLabel}
            </button>
          </div>
        </form>
      </div>
    </DriveModalBackdrop>
  );
}

/** Named high-consequence Drive confirmation dialog variants. */
export type DriveConfirmVariant =
  | "deleteForever"
  | "emptyTrash"
  | "publicShare"
  | "abuseDownload"
  | "exportSizeFallback";

export type DriveConfirmDialogProps = {
  /** Whether the confirmation dialog is open. */
  open: boolean;
  /** Variant determining destructive styling or fallback messaging. */
  variant: DriveConfirmVariant;
  /** Dialog heading. */
  title: string;
  /** Explanatory body copy. */
  description: ReactNode;
  /** Confirm button label. */
  confirmLabel: string;
  /** Cancel button label. */
  cancelLabel?: string;
  /** Closes without confirming. */
  onCancel: () => void;
  /** Confirms the high-consequence action. */
  onConfirm: () => void;
};

/**
 * Centered Material 3 confirmation dialog for Delete forever, Empty trash, Public/External Share,
 * Abuse-warning Download, and Export >10 MiB fallback flows.
 */
export function DriveConfirmDialog({
  open,
  variant,
  title,
  description,
  confirmLabel,
  cancelLabel = "Cancel",
  onCancel,
  onConfirm,
}: DriveConfirmDialogProps) {
  const focusDialog = useCallback((node: HTMLDivElement | null) => {
    node?.focus();
  }, []);

  if (!open) return null;
  const destructive = variant === "deleteForever" || variant === "emptyTrash" || variant === "abuseDownload";
  const filledConfirm = variant === "publicShare" || variant === "exportSizeFallback";

  return (
    <DriveModalBackdrop onCancel={onCancel}>
      <div
        ref={focusDialog}
        tabIndex={-1}
        role="alertdialog"
        aria-modal="true"
        aria-label={title}
        onClick={(event) => event.stopPropagation()}
        className="flex w-full max-w-84 flex-col gap-3.5 rounded-panel bg-drive-bg p-5.5 text-drive-fg shadow-lg outline-none dark:shadow-md-dark"
      >
        <h2 className="text-xl font-medium">{title}</h2>
        <div className="text-sm leading-details text-drive-muted">{description}</div>
        <div className="flex justify-end gap-1.5 pt-1">
          <button
            type="button"
            onClick={onCancel}
            className={cn(focusRing, "min-h-9 rounded-full px-3 text-meta font-semibold text-drive-accent hover:bg-drive-accent/10")}
          >
            {cancelLabel}
          </button>
          <button
            type="button"
            onClick={onConfirm}
            className={cn(
              focusRing,
              filledConfirm
                ? "inline-flex min-h-9 items-center justify-center rounded-full bg-drive-accent px-4 text-meta font-semibold text-drive-on-accent"
                : cn("min-h-9 rounded-full px-3 text-meta font-semibold", destructive ? "text-drive-danger hover:bg-drive-danger/10" : "text-drive-accent hover:bg-drive-accent/10"),
            )}
          >
            {confirmLabel}
          </button>
        </div>
      </div>
    </DriveModalBackdrop>
  );
}
