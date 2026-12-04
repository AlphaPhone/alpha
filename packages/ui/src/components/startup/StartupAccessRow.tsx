import type { ReactNode } from "react";
import { Bell, Calendar, Camera, ChevronRight, Folder, Images, MapPin, Mic } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Button } from "../Button.tsx";
import { Spinner } from "../Spinner.tsx";
import type { StatusDotProps } from "../StatusDot.tsx";
import { SettingsReading } from "../settings/SettingsReading.tsx";
import type { StartupAccess, StartupAccessAction, StartupAccessWord } from "./vocabulary.ts";

export type StartupAccessRowProps = {
  /** Which access the row is about. */
  access: StartupAccess;
  /** What Android reports of it, in the words Steps gives. */
  word: StartupAccessWord;
  /** The step being asked: its row says what the access is for and carries the action. */
  current?: boolean;
  /** Whether this row is an upcoming step after the current walkthrough step. */
  upcoming?: boolean;
  /** Whether to draw the bottom divider beneath an inactive row. */
  divider?: boolean;
  /** Use the Android copy where its feature carries a different rationale or permission scope. */
  native?: boolean;
  /** The one action the row offers; its button is pressable only with `onAct`. */
  action?: StartupAccessAction;
  /** Android's prompt or the owner's request is still unanswered; the button refuses presses. */
  busy?: boolean;
  /** Presses the action; given exactly when the machine allows it. */
  onAct?: () => void;
  /** Reopens an earlier row during the walkthrough so the owner can review or change it. */
  onReview?: () => void;
};

const names: Record<StartupAccess, { title: string; reason: string; icon: ReactNode }> = {
  Notifications: { title: "Notifications", reason: "Reminders and updates", icon: <Bell /> },
  Microphone: { title: "Microphone", reason: "Voice notes and talk", icon: <Mic /> },
  Camera: { title: "Camera", reason: "Photos and text scans", icon: <Camera /> },
  Location: { title: "Location", reason: "Nearby places, directions", icon: <MapPin /> },
  Calendar: { title: "Calendar", reason: "Read; add after review", icon: <Calendar /> },
  Photos: { title: "Photos", reason: "Photos you allow", icon: <Images /> },
  Files: { title: "Files", reason: "Shared storage files", icon: <Folder /> },
};

const words: Record<StartupAccessWord, { label: string; status: StatusDotProps["status"] }> = {
  Allowed: { label: "Allowed", status: "ok" },
  Precise: { label: "Precise", status: "ok" },
  Approximate: { label: "Approximate", status: "ok" },
  AllPhotos: { label: "All photos", status: "ok" },
  SelectedPhotos: { label: "Selected photos", status: "ok" },
  Limited: { label: "Limited", status: "ok" },
  Off: { label: "Off", status: "off" },
  AskFirst: { label: "Ask", status: "off" },
  Reading: { label: "Checking", status: "busy" },
  CouldNotCheck: { label: "Couldn’t check", status: "warn" },
};

function labelOf(access: StartupAccess, word: StartupAccessWord, native: boolean): string {
  if (word === "Precise") return native ? "Precise · while using" : "Precise";
  if (word === "Approximate") return native ? "Approximate · while using" : "Approximate";
  if (word === "Allowed") {
    if (access === "Files") return "All files";
    if (native && (access === "Microphone" || access === "Camera")) return "Only while using";
    if (native && access === "Calendar") return "Read & write";
  }
  return words[word].label;
}

/**
 * One access and where it stands. The step being asked, while it lacks access, also says what the access is for and
 * carries its one action, Allow, Settings, Check or Try again, which is then the word for where it stands.
 * @model spec/app/startup/access.md
 */
export function StartupAccessRow({ access, word, current = false, upcoming = false, divider = true, native = false, action, busy = false, onAct, onReview }: StartupAccessRowProps) {
  const { title, reason, icon } = names[access];
  const { status } = words[word];
  const label = labelOf(access, word, native);
  const rationale = native && access === "Location" ? "Alpha chat, nearby places and directions" : reason;
  const checking = current && (word === "Reading" || busy);
  const reading = (!checking && !action) || status === "ok" ? (
    <span
      role={current && status === "ok" ? "status" : undefined}
      className={cn(
        "shrink-0 text-right text-sm",
        current && status === "ok"
          ? "font-medium text-foreground"
          : upcoming
            ? "text-muted-foreground/75"
            : "text-muted-foreground/97 dark:text-muted-foreground",
      )}
    >
      {status === "busy" ? <Spinner size="sm" label={label} /> : <SettingsReading reading={{ word: "reported", value: label, status }} />}
    </span>
  ) : null;
  if (onReview && !current && !action && !checking) {
    return (
      <li className={cn(divider && "border-b border-border/70")}>
        <button
          type="button"
          onClick={onReview}
          className={cn(focusRing, "flex min-h-14.25 w-full items-center gap-3.5 rounded-sm text-left transition-colors")}
        >
          <span aria-hidden className="grid size-9 shrink-0 place-items-center rounded-full bg-secondary text-foreground [&>svg]:size-5">{icon}</span>
          <span className="min-w-0 flex-1 leading-chat wrap-anywhere">
            <span className="block text-foreground">{title}</span>
          </span>
          {reading}
          <ChevronRight aria-hidden className="size-4 shrink-0 text-muted-foreground" />
        </button>
      </li>
    );
  }
  return (
    <li
      className={cn(
        "flex items-center gap-3.5 transition-colors",
        current
          ? "relative z-10 -mx-3 my-1 min-h-15.5 rounded-action bg-alpha/8 px-3 py-2.5 ring-1 ring-alpha/25 dark:bg-alpha/12 dark:ring-alpha/35"
          : cn("min-h-14.25", divider && "border-b border-border/70"),
      )}
      aria-current={current ? "step" : undefined}
    >
      <span
        aria-hidden
        className={cn(
          "grid size-9 shrink-0 place-items-center rounded-full [&>svg]:size-5",
          current
            ? "bg-alpha text-alpha-foreground"
            : upcoming
              ? "bg-secondary/70 text-muted-foreground"
              : "bg-secondary text-foreground",
        )}
      >
        {icon}
      </span>
      <span className="min-w-0 flex-1 leading-chat wrap-anywhere">
        <span className={cn("block", current ? "font-semibold text-foreground" : upcoming ? "text-muted-foreground" : "text-foreground")}>{title}</span>
        {current ? <span className="block text-caption leading-chat text-muted-foreground/97 dark:text-muted-foreground">{rationale}</span> : null}
      </span>
      {reading}
      {action || checking ? (
        <Button size="sm" className="bg-primary font-normal text-primary-foreground hover:bg-primary active:bg-primary"
          loading={checking} disabled={checking || !onAct} aria-label={checking ? "Checking" : undefined} onClick={onAct}>
          {checking ? null : action}
        </Button>
      ) : null}
    </li>
  );
}
