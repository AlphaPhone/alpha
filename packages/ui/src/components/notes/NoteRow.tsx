import type { ComponentProps } from "react";
import { AudioLines, Check } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";

export type NoteRowProps = Omit<ComponentProps<"button">, "title"> & {
  /** The note's title, cut to one line. */
  title: string;
  /** When the note last changed, in the owner's words, before the preview. */
  date: string;
  /** The first words of the note, cut to two lines. */
  preview: string;
  /** Marks a voice note with its waveform. */
  voice?: boolean;
  /** A short note at the row's end, such as the days a deleted note has left; an empty one keeps its place. */
  aside?: string;
  /** Row layout for the standard list, or card layout for the 2-column grid. */
  variant?: "row" | "card";
};

/** One note in the Notes list: its title, then its date and the first two lines of what it holds. */
export function NoteRow({ title, date, preview, voice = false, aside, variant = "row", className, ...props }: NoteRowProps) {
  const chosen = props["aria-pressed"];
  if (variant === "card") {
    return (
      <button
        type="button"
        data-notes-card=""
        className={cn(focusRing, "flex h-full w-full flex-col items-start gap-1.5 rounded-tile border border-border bg-card p-3 text-left text-foreground focus-visible:-outline-offset-focus active:bg-accent", className)}
        {...props}
      >
        <span className="flex w-full items-start gap-2">
          {typeof chosen === "boolean" && <span aria-hidden className={cn("mt-0.5 grid size-5.5 shrink-0 place-items-center rounded-check", chosen ? "bg-alpha text-alpha-foreground" : "inset-ring-[1.5px] inset-ring-muted-foreground")}>
            {chosen && <Check className="size-3.5" />}
          </span>}
          {voice && <AudioLines aria-hidden className="mt-0.5 size-4 shrink-0 text-primary" />}
          <span className="line-clamp-2 min-w-0 flex-1 text-body leading-row font-semibold">{title}</span>
        </span>
        {preview !== "" && (
          <span className="line-clamp-3 w-full text-sm leading-normal whitespace-pre-line text-muted-foreground">
            {preview}
          </span>
        )}
        <span className="mt-auto flex w-full items-center justify-between gap-2 pt-1 text-caption text-muted-foreground">
          <span className="truncate text-foreground/80">{date}</span>
          {aside !== undefined && <span aria-hidden className="shrink-0 tabular-nums">{aside}</span>}
        </span>
      </button>
    );
  }
  return (
    <button
      type="button"
      className={cn(focusRing, "flex w-full items-start gap-3 border-b border-border px-2 py-3 text-left text-foreground focus-visible:-outline-offset-focus active:bg-accent", className)}
      {...props}
    >
      {typeof chosen === "boolean" && <span aria-hidden className={cn("mt-0.5 grid size-6 shrink-0 place-items-center rounded-check", chosen ? "bg-alpha text-alpha-foreground" : "inset-ring-[1.5px] inset-ring-muted-foreground")}>
        {chosen && <Check className="size-3.75" />}
      </span>}
      {voice && <AudioLines aria-hidden className="mt-0.5 size-4.5 shrink-0 text-primary" />}
      <span className="block min-w-0 flex-auto">
        <span className="block truncate text-body leading-row font-semibold">{title}</span>
        <span className="mt-0.5 line-clamp-2 text-sm leading-normal whitespace-pre-line text-muted-foreground">
          <span className="text-foreground">{date}</span>
          {`  ${preview}`}
        </span>
      </span>
      {aside !== undefined && <span aria-hidden className="shrink-0 pt-0.5 text-meta text-muted-foreground tabular-nums">{aside}</span>}
    </button>
  );
}
