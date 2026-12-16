import type { ReactNode, Ref } from "react";
import { cn, focusRing } from "../../lib/cn.ts";
import { type ScreenShown, screenMark } from "../../lib/screen.ts";
import { Dialog, DialogClose, DialogContent, type DialogContentProps, DialogTitle } from "../Dialog.tsx";

type CancelBinding = { readonly ref: Ref<HTMLButtonElement>; readonly press?: (button: HTMLButtonElement) => void };

export type FilesCardProps = {
  /** Whether the card is showing; the parent keeps it. */
  open: boolean;
  /** How the agent's screen description takes the card: `asks` for a question about the owner's files, `withheld` to keep the card and its facts out of it, `draft` to admit draft fields while requiring review of its confirm action, and `reviewed`, the default, for facts and choices described as they draw. */
  screen?: ScreenShown | "draft";
  /** Offers Ask Alpha inside a card of facts with a fixed public label in place of its owner's title. */
  readOnlyScreen?: { readonly label: string; readonly ref?: Ref<HTMLDivElement> };
  /** The standalone draft's scope and the scope that Cancel returns to. */
  thinDraft?: { readonly layer: string; readonly back: string; readonly confirmRef?: Ref<HTMLButtonElement>;
    readonly cancel?: CancelBinding; readonly revision?: number; readonly withholdConfirm?: true };
  /** The standalone scope of a card that shows facts. */
  thinReadOnlyLayer?: string;
  /** The mounted Cancel of a standalone card that only offers dismissal. */
  thinReadOnlyCancel?: CancelBinding & { readonly destination: string };
  /** Called with `false` when Escape or a press on the dimmed page closes it. */
  onOpenChange: (open: boolean) => void;
  /** The card's heading and accessible name: what it asks or which item it is about. */
  title: string;
  /** A muted line under the heading, such as where an item came from or what going ahead does. */
  message?: ReactNode;
  /** The card's own content: a field, a list of folders or a list of facts. */
  children?: ReactNode;
  /** The words of the button that backs out; left out where `children` hold their own way out. */
  cancelLabel?: string;
  /** The words of the accent button that goes ahead, with `onConfirm`. */
  confirmLabel?: string;
  /** Leaves the accent button unpressable while what it would do cannot be done. */
  confirmDisabled?: boolean;
  /** Called by the accent button. */
  onConfirm?: () => void;
  /** What the accent button does that cannot be taken back, where the card asks before it: `destructive` deletes, `outward` keeps or sends something beyond the card. */
  consequence?: "outward" | "destructive";
  /** Custom initial focus when the card needs to preserve a text selection. */
  onOpenAutoFocus?: DialogContentProps["onOpenAutoFocus"];
  /** Returns focus to the control that opened a card without its own trigger. */
  onCloseAutoFocus?: DialogContentProps["onCloseAutoFocus"];
  className?: string;
};

/** The look of a pill a Files card goes ahead with: 44px, the accent filled. */
export const filesCardConfirm = cn(focusRing, "min-h-11 rounded-full bg-alpha px-4.5 text-base font-semibold text-alpha-foreground disabled:opacity-50");
/** The look of the plain words a Files card backs out with. */
export const filesCardCancel = cn(focusRing, "min-h-11 rounded-full px-4.5 text-base");

/**
 * A Files question or set of facts, as a `Dialog` card resting above Ask Alpha at the foot of the screen: a serif heading,
 * an optional muted line, its content, then Cancel and an accent pill at the end.
 */
export function FilesCard({ open, onOpenChange, screen = "reviewed", readOnlyScreen, thinDraft, thinReadOnlyLayer, thinReadOnlyCancel, title, message, children, cancelLabel, confirmLabel, confirmDisabled = false, onConfirm, consequence, onOpenAutoFocus, onCloseAutoFocus, className }: FilesCardProps) {
  const draft = screen === "draft";
  const thin = draft ? thinDraft : undefined;
  const facts = screen === "reviewed" ? readOnlyScreen : undefined;
  const readOnlyCancel = screen === "reviewed" && thinReadOnlyLayer !== undefined ? thinReadOnlyCancel : undefined;
  const cancel = thin?.cancel ?? readOnlyCancel;
  const pressCancel = cancel?.press;
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent withAskAlpha={draft || facts !== undefined} {...screenMark(draft ? "reviewed" : screen)} ref={facts?.ref} aria-label={facts?.label}
        data-alpha-suite-layer={screen === "withheld" ? undefined : thin?.layer ?? thinReadOnlyLayer}
        data-alpha-draft-revision={thin?.revision}
        aria-describedby={undefined} onOpenAutoFocus={onOpenAutoFocus} onCloseAutoFocus={onCloseAutoFocus} className={cn("gap-0", className)}>
        <DialogTitle data-screen-withheld={facts === undefined ? undefined : ""} className="mb-1.5 leading-field">{title}</DialogTitle>
        {message ? <p data-screen-withheld={facts === undefined ? undefined : ""} className="mb-3 text-base leading-chat wrap-anywhere text-muted-foreground">{message}</p> : null}
        {children}
        {cancelLabel || confirmLabel ? (
          <div className="mt-4.5 flex flex-wrap justify-end gap-2.5">
            {cancelLabel ? <DialogClose ref={cancel?.ref} data-consequence="none" className={filesCardCancel} data-alpha-suite-control={thin?.back ?? readOnlyCancel?.destination}
              data-screen-press-receipt={pressCancel === undefined ? undefined : ""} onClick={pressCancel === undefined ? undefined : (event) => {
                event.preventDefault();
                pressCancel(event.currentTarget);
              }}>{cancelLabel}</DialogClose> : null}
            {confirmLabel ? <button ref={thin?.confirmRef} type="button" className={filesCardConfirm} data-alpha-suite-control={thin && !thin.withholdConfirm ? "" : undefined}
              data-screen-withheld={facts !== undefined || thin?.withholdConfirm === true ? "" : undefined} data-consequence={consequence ?? (draft ? "outward" : undefined)}
              disabled={confirmDisabled} onClick={onConfirm}>{confirmLabel}</button> : null}
          </div>
        ) : null}
      </DialogContent>
    </Dialog>
  );
}
