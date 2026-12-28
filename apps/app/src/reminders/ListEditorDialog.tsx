// spec/app/reminders/index.md, "Creating, renaming and deleting custom lists protects the default Reminders list and keeps every item in a valid list"
import type { ReminderListColor, ReminderListIcon, ReminderListRecord } from "@repo/launcher-records";
import { Button, Dialog, DialogContent, DialogDescription, DialogTitle, Input, Label, cn, focusRing } from "@repo/ui";
import { useMemo, useRef, useState } from "react";
import { flushSync } from "react-dom";
import type { DeleteMode } from "../../gen/app__reminders.ts";
import { bindScreenControlVisit } from "../assistant/screen-dom.ts";
import { suiteScreenDestination, suiteScreenReview } from "../assistant/suite-web-screen.ts";
import type { ReviewedReminderListResult } from "./reminders.vibe";
import { LIST_COLORS, LIST_ICONS, ListIcon, listColorBadgeClass, listColorLabel, listIconLabel } from "./visuals.tsx";

/** The signed overview behind an ordinary list editor, bound to its current read. */
export interface ListEditorReturn {
  readonly layer: "reminders-lists" | "reminders-items";
  readonly marker: string;
  readonly current: () => boolean;
  readonly save?: (name: string, color: ReminderListColor, icon: ReminderListIcon, current: () => Promise<boolean>) => Promise<ReviewedReminderListResult>;
}

/** Dialog for creating or renaming a custom reminder list with color and icon choices. */
export function ListEditorDialog({
  open,
  initial,
  canSubmit,
  returnTo,
  onClose,
  onSubmit,
}: {
  readonly open: boolean;
  readonly initial: ReminderListRecord | null;
  readonly canSubmit: boolean;
  readonly returnTo?: ListEditorReturn;
  readonly onClose: () => void;
  readonly onSubmit: (name: string, color: ReminderListColor, icon: ReminderListIcon) => Promise<boolean>;
}) {
  const [name, setName] = useState(initial?.name ?? "");
  const [color, setColor] = useState<ReminderListColor>(initial?.color ?? "blue");
  const [icon, setIcon] = useState<ReminderListIcon>(initial?.icon ?? "list");
  const [submitting, setSubmitting] = useState(false);
  const submittingRef = useRef(false);
  const dialogRef = useRef<HTMLDivElement>(null);
  const draft = useMemo(() => ({ name, color, icon, initial, layer: returnTo?.layer, marker: returnTo?.marker }), [name, color, icon, initial, returnTo?.layer, returnTo?.marker]);
  const mountedDraftRef = useRef<object | null>(null);
  const trimmed = name.trim();
  const saveLabel = initial ? "Save list" : "Create list";

  const bindClose = (button: HTMLButtonElement | null) => {
    if (button === null) return;
    if (returnTo === undefined || submitting) return bindScreenControlVisit(button, submitting ? false : draft);
    return suiteScreenDestination(button, () => {
      const dialog = dialogRef.current;
      const app = button.closest('main[data-alpha-view="Reminders"]');
      const list = app?.querySelector(`[data-alpha-suite-layer="${returnTo.layer}"]`);
      if (submittingRef.current || !returnTo.current() || !dialog?.contains(button) || dialog.dataset.state !== "open" || !list) return;
      return (anchor) => anchor === list && !dialog.isConnected && returnTo.current()
        && list.getAttribute("data-alpha-suite-ready") === returnTo.marker;
    }, draft);
  };
  const closeControl = returnTo === undefined || submitting ? { ref: bindClose } : { ref: bindClose, "data-alpha-suite-control": returnTo.layer };

  const bindSave = (button: HTMLButtonElement | null) => {
    if (button === null) return;
    if (returnTo === undefined) return bindScreenControlVisit(button, submitting ? false : draft);
    if (returnTo.save === undefined || trimmed === "") return;
    const { save, layer, current } = returnTo;
    mountedDraftRef.current = draft;
    const retire = suiteScreenReview(button, draft, () => {
      const dialog = dialogRef.current;
      const app = button.closest('main[data-alpha-view="Reminders"]');
      const list = app?.querySelector(`[data-alpha-suite-layer="${layer}"]`);
      if (submittingRef.current || !current() || !dialog?.contains(button) || !list) return Promise.resolve(undefined);
      const sameDraft = () => mountedDraftRef.current === draft && dialog.isConnected && dialog.contains(button);
      const action = initial ? `Save “${initial.name}” as “${trimmed}”.` : `Create “${trimmed}”.`;
      return Promise.resolve({
        title: saveLabel,
        detail: `${action} Color ${listColorLabel(color)}. Icon ${listIconLabel(icon)}.`,
        perform: async (approved) => {
          if (submittingRef.current) return "refused";
          submittingRef.current = true;
          setSubmitting(true);
          try {
            const result = await save(trimmed, color, icon, async () => sameDraft() && await approved());
            if (result.kind !== "applied") return result.kind;
            if (!sameDraft()) return "uncertain";
            // eslint-disable-next-line @eslint-react/dom-no-flush-sync -- the approval receipt must observe the actual returned list
            flushSync(onClose);
            const row = Array.from(list.querySelectorAll("[data-alpha-reminders-list]"))
              .find((candidate) => candidate.getAttribute("data-alpha-reminders-list") === result.record.id);
            const visibleName = layer === "reminders-items" ? list.querySelector("h1")?.textContent === trimmed
              : Array.from(row?.querySelectorAll('button[aria-label]') ?? []).some((control) => control.getAttribute("aria-label") === `Manage ${trimmed}`);
            return !dialog.isConnected && list.isConnected && visibleName ? "applied" : "uncertain";
          } finally {
            submittingRef.current = false;
            setSubmitting(false);
          }
        },
      });
    });
    return () => {
      retire();
      if (mountedDraftRef.current === draft) mountedDraftRef.current = null;
    };
  };

  async function handleSave() {
    if (submittingRef.current || !canSubmit || trimmed === "") return;
    submittingRef.current = true;
    setSubmitting(true);
    try {
      if (await onSubmit(trimmed, color, icon)) onClose();
    } finally {
      submittingRef.current = false;
      setSubmitting(false);
    }
  }

  return (
    <Dialog open={open} onOpenChange={(next) => { if (!next) onClose(); }}>
      <DialogContent ref={dialogRef} closeLabel="Close list editor" aria-describedby={undefined} withAskAlpha data-alpha-suite-layer="reminders-list-draft"
        closeButtonProps={closeControl}>
        <DialogTitle className="shrink-0">{initial ? "Edit list" : "New list"}</DialogTitle>
        <div data-screen-scrollport="" className="flex min-h-28 flex-col gap-4 overflow-y-auto scroll-pb-4 [&>*]:shrink-0">
          <div className="flex justify-center in-data-[alpha-covered]:hidden in-data-[alpha-native-keyboard=true]:hidden">
            <span className={cn("flex size-14 items-center justify-center rounded-full shadow-sm", listColorBadgeClass(color))}>
              <ListIcon icon={icon} className="size-7" />
            </span>
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor="reminder-list-name">Name</Label>
            <Input
              id="reminder-list-name"
              ref={returnTo === undefined ? undefined : (element) => element ? bindScreenControlVisit(element, submitting ? false : draft) : undefined}
              data-alpha-suite-control=""
              value={name}
              placeholder="List name"
              onChange={(event) => setName(event.target.value)}
              onKeyDown={(event) => { if (event.key === "Enter") void handleSave(); }}
            />
          </div>
          <div className="flex flex-col gap-2">
            <Label>Color</Label>
            <div className="flex flex-wrap gap-2">
              {LIST_COLORS.map((swatch) => (
                <button
                  key={swatch}
                  type="button"
                  aria-label={listColorLabel(swatch)}
                  data-alpha-suite-control=""
                  aria-pressed={color === swatch}
                  onClick={() => setColor(swatch)}
                  className={cn(
                    focusRing,
                    "flex size-11 items-center justify-center rounded-full p-1 transition-transform",
                  )}
                >
                  <span
                    className={cn(
                      "flex size-9 items-center justify-center rounded-full transition-transform",
                      listColorBadgeClass(swatch),
                      color === swatch && "ring-2 ring-ring ring-offset-2 ring-offset-popover scale-105",
                    )}
                  />
                </button>
              ))}
            </div>
          </div>
          <div className="flex flex-col gap-2">
            <Label>Icon</Label>
            <div className="grid grid-cols-4 gap-2">
              {LIST_ICONS.map((choice) => (
                <Button
                  key={choice}
                  type="button"
                  variant={icon === choice ? "primary" : "secondary"}
                  size="sm"
                  className="min-h-11"
                  aria-label={listIconLabel(choice)}
                  data-alpha-suite-control=""
                  aria-pressed={icon === choice}
                  onClick={() => setIcon(choice)}
                >
                  <ListIcon icon={choice} />
                </Button>
              ))}
            </div>
          </div>
          <div className="grid grid-cols-2 gap-2 pt-2">
            <Button type="button" variant="secondary" {...closeControl} onClick={onClose}>Cancel</Button>
            <Button type="button" ref={bindSave} data-alpha-suite-control="" data-consequence="outward" disabled={!canSubmit || submitting || trimmed === ""} onClick={() => { void handleSave(); }}>{saveLabel}</Button>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  );
}

/** Safe deletion dialog for a custom list offering either reassigning items to Reminders or deleting them. */
export function DeleteListDialog({
  list,
  itemCount,
  onClose,
  onDelete,
}: {
  readonly list: ReminderListRecord | null;
  readonly itemCount: number;
  readonly onClose: () => void;
  readonly onDelete: (listId: string, mode: DeleteMode) => void;
}) {
  if (list === null) return null;
  return (
    <Dialog open onOpenChange={(next) => { if (!next) onClose(); }}>
      <DialogContent closeLabel="Cancel delete list" data-screen-asks="" {...(itemCount === 0 ? { "aria-describedby": undefined } : {})}>
        <DialogTitle>Delete “{list.name}”?</DialogTitle>
        {itemCount > 0 ? (
          <DialogDescription>
            {`${itemCount} ${itemCount === 1 ? "reminder" : "reminders"}`}
          </DialogDescription>
        ) : null}
        <div className="flex flex-col gap-2 pt-2">
          {itemCount > 0 ? (
            <Button
              type="button"
              variant="secondary"
              consequence="destructive"
              onClick={() => {
                onDelete(list.id, "ReassignToDefault");
                onClose();
              }}
            >
              Move reminders to Reminders
            </Button>
          ) : null}
          <Button
            type="button"
            variant="destructive"
            onClick={() => {
              onDelete(list.id, itemCount > 0 ? "CascadeItems" : "ReassignToDefault");
              onClose();
            }}
          >
            {itemCount > 0 ? "Delete list and reminders" : "Delete list"}
          </Button>
          <Button type="button" variant="ghost" onClick={onClose}>Cancel</Button>
        </div>
      </DialogContent>
    </Dialog>
  );
}
