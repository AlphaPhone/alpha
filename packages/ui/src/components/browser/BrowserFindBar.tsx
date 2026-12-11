import { type RefCallback, useCallback } from "react";
import { ChevronDown, ChevronUp, X } from "lucide-react";
import { Button } from "../Button.tsx";

export type BrowserFindBarProps = {
  /** What is being found. */
  value: string;
  /** Told each change of what is being found. */
  onValueChange: (value: string) => void;
  /** Where the search stands: the match shown and how many there are, or none found; empty before anything is typed. */
  status: string;
  /** The match before; absent while there is none. */
  onPrevious?: () => void;
  /** The match after; absent while there is none. */
  onNext?: () => void;
  /** Ends finding and clears the search. */
  onClose: () => void;
  /** The available Ask Alpha controls of the current standalone Browser search. */
  thin?: {
    readonly revision: number;
    readonly fieldRef: RefCallback<HTMLInputElement>;
    readonly closeRef: RefCallback<HTMLButtonElement>;
    readonly previousRef?: RefCallback<HTMLButtonElement>;
    readonly nextRef?: RefCallback<HTMLButtonElement>;
  };
};

/**
 * Find in page: a floating field under the Browser's bar, where the matches stand, and a step to each.
 * As v119 (Alpha 45f6bed30 apps/app/src/prototype/template.html:1727-1734): 98px down on the launcher and 50px off it,
 * the menu's place under the bar (BrowserMenu), 10px sides, 52px tall,
 * 26px corners, 44px controls with 18px icons.
 */
export function BrowserFindBar({ value, onValueChange, status, onPrevious, onNext, onClose, thin }: BrowserFindBarProps) {
  const fieldRef = thin?.fieldRef;
  const attachInput = useCallback((input: HTMLInputElement | null) => {
    if (input && input.dataset.focused === undefined) {
      input.dataset.focused = "";
      input.focus({ preventScroll: true });
    }
    if (input !== null) return fieldRef?.(input);
  }, [fieldRef]);
  return (
    <div role="search" aria-label="Find in page" data-alpha-draft-revision={thin?.revision} className="absolute top-12.5 right-2.5 left-2.5 z-20 flex min-h-13 items-center gap-1 rounded-group bg-popover py-1 pr-1 pl-3.5 text-popover-foreground shadow-dock-compact ring-1 ring-border has-[>input:focus-visible]:outline-solid has-[>input:focus-visible]:outline-focus has-[>input:focus-visible]:outline-offset-focus has-[>input:focus-visible]:outline-ring in-data-[alpha-launcher]:top-24.5 dark:shadow-dock-compact-dark">
      <input
        ref={attachInput}
        data-alpha-thin-control={thin === undefined ? undefined : ""} data-screen-value-withheld={thin === undefined ? undefined : ""}
        type="search" aria-label="Find in page" placeholder="Find in page" value={value}
        onChange={(event) => onValueChange(event.target.value)}
        onKeyDown={(event) => { if (event.key === "Enter") { event.preventDefault(); (event.shiftKey ? onPrevious : onNext)?.(); } else if (event.key === "Escape") onClose(); }}
        className="min-h-11 min-w-0 flex-1 border-0 bg-transparent text-body text-foreground outline-none placeholder:text-muted-foreground"
      />
      <span role="status" aria-live="polite" className="text-meta leading-plain whitespace-nowrap text-muted-foreground">{status}</span>
      <Button ref={thin?.previousRef} data-alpha-thin-control={thin?.previousRef === undefined ? undefined : ""}
        variant="ghost" size="icon" aria-label="Previous match" disabled={onPrevious === undefined} onClick={onPrevious}>
        <ChevronUp aria-hidden className="size-4.5" />
      </Button>
      <Button ref={thin?.nextRef} data-alpha-thin-control={thin?.nextRef === undefined ? undefined : ""}
        variant="ghost" size="icon" aria-label="Next match" disabled={onNext === undefined} onClick={onNext}>
        <ChevronDown aria-hidden className="size-4.5" />
      </Button>
      <Button ref={thin?.closeRef} variant="ghost" size="icon" aria-label="Close find in page" onClick={onClose}
        data-alpha-thin-control={thin === undefined ? undefined : "browser-page"}><X aria-hidden className="size-4.5" /></Button>
    </div>
  );
}
