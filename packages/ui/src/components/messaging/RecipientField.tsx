import type { KeyboardEvent, Ref } from "react";
import { X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Avatar } from "../Avatar.tsx";

/** One recipient as a tag: a contact's name with their initials, or a number as it is read. */
export interface RecipientTag {
  /** The number the tag addresses, which also keys it. */
  readonly key: string;
  /** What the tag says: the contact's name, or the number. */
  readonly label: string;
  /** Whether a contact holds the number, which shows their initials. */
  readonly contact: boolean;
  /** The number, said after a contact's name to assistive technology. */
  readonly detail?: string;
}

export interface RecipientFieldProps {
  /** The recipients so far, in the order they were chosen. */
  tags: ReadonlyArray<RecipientTag>;
  /** The key of the tag selected for removal. */
  selected?: string | undefined;
  /** What is typed after the tags. */
  query: string;
  /** Shown while there are no tags and nothing is typed. */
  placeholder?: string;
  /** Whether the field can be changed. */
  readOnly?: boolean;
  /** The text input, for focusing it. */
  inputRef?: Ref<HTMLInputElement>;
  /** What is typed changed. */
  onQuery: (query: string) => void;
  /** A tag was selected, or the selection cleared. */
  onSelect: (key: string | undefined) => void;
  /** A tag's remove control was pressed, or Backspace pressed while it was selected. */
  onRemove: (key: string) => void;
  /** Enter, a comma or a semicolon confirmed what is typed, which may hold several entries separated by commas. */
  onCommit: (typed: string) => void;
  /** The text input took focus. */
  onFocus?: () => void;
  className?: string;
}

/** The To line of a new message: each recipient a tag, then a text input; Backspace in the empty input removes the selected tag, or selects the last one. */
export function RecipientField({ tags, selected, query, placeholder, readOnly, inputRef, onQuery, onSelect, onRemove, onCommit, onFocus, className }: RecipientFieldProps) {
  const keyDown = (event: KeyboardEvent<HTMLInputElement>) => {
    const last = tags.at(-1);
    if (event.key === "Backspace" && query === "" && last !== undefined) {
      event.preventDefault();
      if (selected !== undefined) onRemove(selected);
      else onSelect(last.key);
    } else if (event.key === "Enter") {
      event.preventDefault();
      onCommit(query);
    } else if (selected !== undefined) onSelect(undefined);
  };
  const typed = (value: string) => {
    if (/[,;]/u.test(value)) onCommit(value);
    else onQuery(value);
  };
  return (
    <div role="group" aria-label="Recipients" className={cn("flex min-h-11 min-w-0 flex-1 flex-wrap items-center gap-1.5 rounded-tile bg-secondary py-1.5 pr-3 pl-4", className)}>
      <span aria-hidden className="text-body text-muted-foreground">To</span>
      {tags.map((tag) => tag.key === selected ? (
        <span key={tag.key} className="inline-flex h-8 max-w-56 items-center gap-0.5 rounded-full bg-foreground pl-3 text-sm font-semibold text-background">
          <span className="truncate">{tag.label}</span>
          <button type="button" value={tag.key} aria-label={`Remove ${tag.label}`} disabled={readOnly} onClick={() => onRemove(tag.key)}
            className={cn(focusRing, "relative flex size-8 shrink-0 items-center justify-center rounded-full before:absolute before:-inset-1.5")}>
            <X aria-hidden className="size-4" />
          </button>
        </span>
      ) : (
        <button key={tag.key} type="button" value={tag.key} disabled={readOnly} onClick={() => onSelect(tag.key)}
          className={cn(focusRing, "relative inline-flex h-8 max-w-56 items-center gap-1.5 rounded-full bg-background text-sm font-semibold inset-ring inset-ring-border before:absolute before:inset-x-0 before:-inset-y-1.5", tag.contact ? "pr-3 pl-1" : "px-3 tabular-nums")}>
          {tag.contact && <Avatar name={tag.label} aria-hidden className="size-6 bg-accent text-2xs font-bold" />}
          <span className="truncate">{tag.label}</span>
          {tag.detail && <span className="sr-only">, {tag.detail}</span>}
        </button>
      ))}
      <input ref={inputRef} type="text" aria-label="To" value={query} placeholder={tags.length === 0 ? placeholder : undefined} readOnly={readOnly}
        autoComplete="off" autoCapitalize="none" autoCorrect="off" spellCheck={false} maxLength={230}
        onChange={(event) => typed(event.currentTarget.value)} onKeyDown={keyDown} onFocus={onFocus}
        className="h-8 min-w-24 flex-1 bg-transparent px-0.5 text-body leading-normal outline-none placeholder:text-muted-foreground" />
    </div>
  );
}
