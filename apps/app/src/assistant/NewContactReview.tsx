// spec/app/contacts/index.md, "A new contact the agent proposed opens the form holding what the owner gave"
import type { DeviceOperation } from "@elizaos/agent";
import { cn, focusRing } from "@repo/ui";
import { UserPlus } from "lucide-react";
import { callerInitials, displayNumber } from "../comms/index.vibe";

type NewContactOperation = Extract<DeviceOperation, { type: "contact_create" }>;

export interface NewContactReviewProps {
  review: string;
  contact: NewContactOperation["contact"];
  canSave: boolean;
  disabled?: boolean;
  onSave?: () => void;
  onEdit?: () => void;
  onDecline?: () => void;
}

/**
 * Clean inline New Contact approval card embedded directly in Ask Alpha chat:
 * shows initials avatar, full name, formatted phone numbers and email addresses,
 * with 1-tap Save, Edit (opens Alpha's New contact sheet prefilled) and Decline.
 */
export function NewContactReview({
  review,
  contact,
  canSave,
  disabled = false,
  onSave,
  onEdit,
  onDecline,
}: NewContactReviewProps) {
  const name = (contact.displayName ?? "").trim();
  const phones = (contact.phoneNumbers ?? []).filter((value) => value.trim() !== "");
  const emails = (contact.emailAddresses ?? []).filter((value) => value.trim() !== "");
  const primary = name || (phones[0] !== undefined ? displayNumber(phones[0]) : emails[0] ?? "New contact");
  const secondaryLines = [
    ...(name !== "" ? phones.map(displayNumber) : phones.slice(1).map(displayNumber)),
    ...(name !== "" || phones.length > 0 ? emails : emails.slice(1)),
  ];
  const actionBtn = cn(
    focusRing,
    "inline-flex min-h-9 shrink-0 items-center rounded-full px-4 text-sm font-semibold transition-colors duration-fast ease-standard disabled:cursor-default disabled:opacity-50",
  );
  return (
    <section
      aria-label={`New contact ${primary}`}
      data-screen-withheld=""
      data-alpha-contact-create=""
      data-alpha-review={review}
      className="overflow-hidden rounded-tile bg-secondary text-foreground"
    >
      <div className="px-4 pt-3.5 pb-3 text-left">
        <div className="flex items-center gap-2">
          <UserPlus aria-hidden className="size-4 shrink-0 text-alpha" />
          <div className="text-sm font-semibold">New contact</div>
        </div>
        <div className="mt-2 flex items-center gap-3 rounded-sm bg-background px-3 py-2.5 ring-1 ring-border ring-inset">
          <span
            aria-hidden
            className="flex size-10 shrink-0 items-center justify-center rounded-full bg-secondary text-sm font-bold text-foreground whitespace-nowrap"
          >
            {callerInitials(primary)}
          </span>
          <span className="flex min-w-0 flex-1 flex-col gap-0.5">
            <span className="truncate text-md font-semibold text-foreground">{primary}</span>
            {secondaryLines.map((line) => (
              <span key={line} className="text-sm text-muted-foreground tabular-nums wrap-anywhere">
                {line}
              </span>
            ))}
          </span>
        </div>
      </div>
      {onDecline || onEdit || (canSave && onSave) ? (
        <div className="flex items-center justify-end gap-2 border-t border-border/60 px-4 py-2.5">
          {onDecline ? (
            <button
              type="button"
              disabled={disabled}
              className={cn(actionBtn, "bg-accent text-secondary-foreground hover:bg-accent/80 active:bg-accent/70")}
              onClick={onDecline}
            >
              Decline
            </button>
          ) : null}
          {onEdit ? (
            <button
              type="button"
              disabled={disabled}
              className={cn(actionBtn, "bg-accent text-secondary-foreground hover:bg-accent/80 active:bg-accent/70")}
              onClick={onEdit}
            >
              Edit
            </button>
          ) : null}
          {canSave && onSave ? (
            <button
              type="button"
              data-alpha-review-send=""
              disabled={disabled}
              className={cn(actionBtn, "bg-alpha text-alpha-foreground hover:bg-alpha/90 active:bg-alpha/80")}
              onClick={onSave}
            >
              Save
            </button>
          ) : null}
        </div>
      ) : null}
    </section>
  );
}
