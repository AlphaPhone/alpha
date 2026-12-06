import type { ComponentProps, ReactNode } from "react";
import { Link } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { type NoteViewBackProps, noteViewFrame } from "./view.tsx";

export type LinkNoteViewProps = Omit<ComponentProps<"section">, "title"> & NoteViewBackProps & {
  title: string;
  /** The site the page is on. */
  domain: string;
  /** The passages kept from the page. */
  clips?: string[];
  /** The note's actions: a `NoteMenu`. */
  menu?: ReactNode;
  /** A status or confirmation concerning this note. */
  feedback?: ReactNode;
  /** Withholds the linked source while the visible review is in front. */
  withholdSource?: boolean;
  /** Opens the page; offered only with it. */
  onVisit?: () => void;
  /** Leaves the note for the list. */
  onBack?: (button: HTMLButtonElement) => void;
};

/** An open link note: the page's title, its site to visit, and the passages kept from it. */
export function LinkNoteView({ title, domain, clips = [], menu, feedback, withholdSource, onVisit, onBack, className, ...props }: LinkNoteViewProps) {
  const withheld = withholdSource ? "" : undefined;
  return noteViewFrame({
    title,
    menu,
    onBack,
    className,
    ...props,
    children: (
      <>
        <h1 className="m-0 font-display text-headline font-light" data-screen-withheld={withheld}>{title}</h1>
        <button type="button" aria-label={`Open ${domain}`} data-screen-withheld={withheld} disabled={!onVisit} onClick={onVisit} className={cn(focusRing, "mt-3.5 inline-flex h-12 items-center gap-2 rounded-full bg-secondary px-4 text-sm text-primary disabled:opacity-50")}>
          <Link aria-hidden className="size-4" />
          {domain}
        </button>
        {feedback}
        <div className="mt-7 flex flex-col gap-5" data-screen-withheld={withheld}>
          {clips.map((clip) => (
            <div key={clip} className="flex gap-3.5">
              <span className="w-0.75 shrink-0 rounded-clip bg-alpha" />
              <div className="font-display text-quote font-light">{clip}</div>
            </div>
          ))}
        </div>
      </>
    ),
  });
}
