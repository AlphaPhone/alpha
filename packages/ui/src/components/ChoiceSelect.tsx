import { type KeyboardEvent, useRef } from "react";
import { Check, ChevronDown } from "lucide-react";
import { cn } from "../lib/cn.ts";
import { choiceField, floatingRow } from "../lib/styles.ts";
import { Dialog, DialogClose, DialogContent, DialogTitle, DialogTrigger } from "./Dialog.tsx";

interface Choice {
  readonly value: string;
  readonly label: string;
  readonly disabled?: boolean;
}

export interface ChoiceSelectProps {
  readonly id?: string;
  readonly label: string;
  readonly value: string;
  readonly choices: readonly Choice[];
  readonly onValueChange: (value: string) => void;
  readonly className?: string;
}

interface Typeahead {
  readonly text: string;
  readonly at: number;
}

function keyText(event: KeyboardEvent, previous: Typeahead): Typeahead | undefined {
  const continued = previous.text !== "" && event.timeStamp - previous.at <= 650;
  if (event.key.length !== 1 || (event.key === " " && !continued) || event.ctrlKey || event.altKey || event.metaKey || event.nativeEvent.isComposing) return undefined;
  return { text: continued ? previous.text + event.key : event.key, at: event.timeStamp };
}

function match(choices: readonly Choice[], current: number, { text }: Typeahead): number {
  const first = text.charAt(0);
  const query = (Array.from(text).every((letter) => letter === first) ? first : text).toLocaleLowerCase();
  const start = query.length === 1 ? current + 1 : Math.max(0, current);
  const matches = (choice: Choice) => choice.label.toLocaleLowerCase().startsWith(query);
  const next = choices.findIndex((choice, index) => index >= start && matches(choice));
  return next < 0 ? choices.findIndex(matches) : next;
}

function focus(option: HTMLButtonElement | undefined) {
  if (!option) return;
  option.focus({ preventScroll: true });
  option.scrollIntoView({ block: "nearest" });
}

/** A named choice that opens its own dialog and can offer the current Ask Alpha composer beside the options. */
export function ChoiceSelect({ id, label, value, choices, onValueChange, className }: ChoiceSelectProps) {
  const listRef = useRef<HTMLDivElement>(null);
  const typedRef = useRef({ text: "", at: 0 });
  const selected = choices.find((choice) => choice.value === value);
  const available = choices.filter((choice) => !choice.disabled);
  const first = selected && !selected.disabled ? selected : available[0];
  const enabledButtons = () => Array.from(listRef.current?.querySelectorAll<HTMLButtonElement>("button[role='option']:not(:disabled)") ?? []);
  const choose = (choice: Choice) => { if (choice.value !== value) onValueChange(choice.value); };
  const readKeys = (event: KeyboardEvent) => {
    const next = keyText(event, typedRef.current);
    if (next !== undefined) typedRef.current = next;
    return next;
  };
  const triggerKeys = (event: KeyboardEvent<HTMLButtonElement>) => {
    if (event.nativeEvent.isComposing) return;
    if (event.key === "ArrowDown" || event.key === "ArrowUp") {
      event.preventDefault();
      event.currentTarget.click();
      return;
    }
    const next = readKeys(event);
    if (next === undefined) return;
    const choice = available[match(available, available.findIndex((option) => option === selected), next)];
    if (!choice) return;
    event.preventDefault();
    choose(choice);
  };
  const optionKeys = (event: KeyboardEvent<HTMLDivElement>) => {
    const options = enabledButtons();
    const current = options.findIndex((option) => option === event.target);
    if (event.key === "Home" || event.key === "End" || event.key === "ArrowDown" || event.key === "ArrowUp") {
      event.preventDefault();
      const next = event.key === "Home" ? 0 : event.key === "End" ? options.length - 1 : current + (event.key === "ArrowDown" ? 1 : -1);
      focus(options[next]);
      return;
    }
    const next = readKeys(event);
    if (next === undefined) return;
    event.preventDefault();
    focus(options[match(available, current, next)]);
  };
  return (
    <Dialog onOpenChange={() => { typedRef.current = { text: "", at: 0 }; }}>
      <DialogTrigger asChild>
        <button id={id} type="button" role="combobox" aria-label={label} onKeyDown={triggerKeys}
          className={cn(choiceField, "flex h-12 items-center justify-between gap-2 text-left", className)}>
          <span className="truncate">{selected?.label}</span>
          <ChevronDown aria-hidden className="size-5 shrink-0 text-muted-foreground" />
        </button>
      </DialogTrigger>
      <DialogContent withAskAlpha aria-describedby={undefined} closeLabel={`Close ${label}`} data-alpha-choice-dialog=""
        className="overflow-hidden"
        onOpenAutoFocus={(event) => {
          const start = enabledButtons()[available.findIndex((choice) => choice === first)];
          if (!start) return;
          event.preventDefault();
          focus(start);
        }}>
        <DialogTitle className="shrink-0">{label}</DialogTitle>
        <div ref={listRef} role="listbox" aria-label={`${label} options`} data-alpha-choice-list="" onKeyDown={optionKeys}
          className="min-h-0 flex-1 overflow-y-auto overscroll-contain">
          {choices.map((choice) => (
            <DialogClose key={choice.value} asChild>
              <button type="button" role="option" aria-selected={choice.value === value} disabled={choice.disabled}
                tabIndex={choice === first ? 0 : -1}
                className={cn(floatingRow, "w-full justify-between text-left focus:bg-accent disabled:opacity-50")}
                onClick={() => choose(choice)}>
                {choice.label}
                {choice.value === value ? <Check aria-hidden className="size-5 shrink-0 text-primary" /> : null}
              </button>
            </DialogClose>
          ))}
        </div>
      </DialogContent>
    </Dialog>
  );
}
