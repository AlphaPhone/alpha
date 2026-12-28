import { type KeyboardEvent, type MouseEventHandler, type RefCallback, useCallback, useRef } from "react";
import { Check, ChevronDown } from "lucide-react";
import { cn } from "../lib/cn.ts";
import { choiceField, floatingRow } from "../lib/styles.ts";
import { Dialog, DialogClose, DialogContent, DialogTitle, DialogTrigger } from "./Dialog.tsx";

interface Choice {
  readonly value: string;
  readonly label: string;
  readonly disabled?: boolean;
}

interface ChoiceControl {
  readonly ref?: RefCallback<HTMLButtonElement>;
  readonly "data-alpha-suite-control"?: string;
  readonly "data-screen-observe-only"?: string;
}

interface OwnedChoice {
  readonly layer?: string;
  readonly trigger: ChoiceControl;
  readonly option: (choice: Choice) => ChoiceControl & {
    readonly "data-screen-press-receipt"?: string;
    readonly onClick?: MouseEventHandler<HTMLButtonElement>;
  };
}

export type ChoiceSelectProps = {
  readonly id?: string;
  readonly label: string;
  readonly value: string;
  readonly choices: readonly Choice[];
  readonly onValueChange: (value: string) => void;
  readonly className?: string;
} & (
  | { readonly thin?: { readonly layer: string; readonly returnLayer: string }; readonly owned?: never }
  | { readonly thin?: never; readonly owned: OwnedChoice; readonly "data-story": string; readonly "data-quint": string }
);

interface ChoiceField {
  readonly owner: object;
  readonly value: string;
  readonly choices: readonly Choice[];
  readonly choose: (choice: Choice) => void;
}

const choiceFields = new WeakMap<HTMLButtonElement, ChoiceField>();
const choiceReadbacks = new WeakMap<HTMLButtonElement, (anchor: Element) => boolean>();

const choiceWords = (label: string) => label.trim().replace(/\s+/g, " ").toLowerCase();

function choiceNamed(choices: readonly Choice[], label: string): Choice | undefined {
  const words = choiceWords(label);
  if (words === "") return undefined;
  const matches = choices.filter((choice) => choiceWords(choice.label) === words);
  const [choice] = matches;
  return choice !== undefined && matches.length === 1 && !choice.disabled
    && choices.filter(({ value }) => value === choice.value).length === 1 ? choice : undefined;
}

function choiceIsDrawn(trigger: HTMLButtonElement | null, owner: object, choice: Choice): boolean {
  if (trigger === null || !trigger.isConnected || trigger.getAttribute("aria-expanded") !== "false") return false;
  const drawn = choiceFields.get(trigger);
  return drawn?.owner === owner && drawn.value === choice.value && choiceNamed(drawn.choices, choice.label)?.value === choice.value;
}

/** Checks the chosen or retained value back in the original draft. @throws {never} */
export function choiceOptionReadback(element: HTMLElement): ((anchor: Element) => boolean) | undefined {
  return element instanceof HTMLButtonElement ? choiceReadbacks.get(element) : undefined;
}

/** Identifies a mounted chooser and verifies its own dialog came to the front after a press. @throws {never} */
export function closedChoice(element: HTMLElement) {
  if (!(element instanceof HTMLButtonElement) || !element.isConnected || element.disabled || element.getAttribute("aria-expanded") !== "false") return undefined;
  const field = choiceFields.get(element);
  if (field === undefined) return undefined;
  return {
    owner: field.owner,
    opened: (front: Element | undefined) => front !== undefined && front.isConnected && front.matches("[data-alpha-choice-dialog][data-state='open']")
      && element.isConnected && choiceFields.get(element)?.owner === field.owner && element.getAttribute("aria-expanded") === "true"
      && front.id !== "" && element.getAttribute("aria-controls") === front.id && element.ownerDocument.getElementById(front.id) === front,
  };
}

/** Prepares one enabled choice for its owner. Null refuses an invalid selection, undefined leaves other fields alone. @throws {never} */
export function prepareNamedChoice(element: HTMLElement, label: string) {
  if (!(element instanceof HTMLButtonElement)) return undefined;
  const field = choiceFields.get(element);
  if (field === undefined) return undefined;
  const choice = choiceNamed(field.choices, label);
  if (choice === undefined || !element.isConnected || element.disabled || element.getAttribute("aria-expanded") !== "false") return null;
  return {
    apply: () => field.choose(choice),
    confirmed: () => choiceIsDrawn(element, field.owner, choice),
    waitForReadback: true as const,
  };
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
export function ChoiceSelect({ id, label, value, choices, onValueChange, className, thin, owned, ...story }: ChoiceSelectProps) {
  const ownerRef = useRef({});
  const triggerRef = useRef<HTMLButtonElement>(null);
  const listRef = useRef<HTMLDivElement>(null);
  const typedRef = useRef({ text: "", at: 0 });
  const selected = choices.find((choice) => choice.value === value);
  const available = choices.filter((choice) => !choice.disabled);
  const first = selected && !selected.disabled ? selected : available[0];
  const enabledButtons = () => Array.from(listRef.current?.querySelectorAll<HTMLButtonElement>("button[role='option']:not(:disabled)") ?? []);
  const choose = useCallback((choice: Choice) => { if (choice.value !== value) onValueChange(choice.value); }, [value, onValueChange]);
  const register = useCallback((trigger: HTMLButtonElement | null) => {
    if (trigger === null) return undefined;
    const field = { owner: ownerRef, value, choices, choose };
    triggerRef.current = trigger;
    choiceFields.set(trigger, field);
    return () => {
      if (choiceFields.get(trigger) !== field) return;
      choiceFields.delete(trigger);
      if (triggerRef.current === trigger) triggerRef.current = null;
    };
  }, [ownerRef, value, choices, choose]);
  const returnControl = (choice: Choice | undefined) => thin && choice ? {
    "data-alpha-suite-control": thin.returnLayer,
    "data-screen-fully-visible": "",
    ref: (node: HTMLButtonElement | null) => {
      if (node === null) return;
      const readback = (anchor: Element) => anchor.contains(triggerRef.current) && choiceIsDrawn(triggerRef.current, ownerRef, choice);
      choiceReadbacks.set(node, readback);
      return () => { if (choiceReadbacks.get(node) === readback) choiceReadbacks.delete(node); };
    },
  } : undefined;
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
        <button {...story} id={id} type="button" role="combobox" aria-label={label} onKeyDown={triggerKeys}
          {...(owned?.trigger ?? { ref: register, "data-alpha-suite-control": thin === undefined ? undefined : "" })}
          className={cn(choiceField, "flex h-12 items-center justify-between gap-2 text-left", className)}>
          <span className="truncate">{selected?.label}</span>
          <ChevronDown aria-hidden className="size-5 shrink-0 text-muted-foreground" />
        </button>
      </DialogTrigger>
      <DialogContent withAskAlpha aria-describedby={undefined} closeLabel={`Close ${label}`} data-alpha-choice-dialog=""
        data-alpha-suite-layer={owned?.layer ?? thin?.layer}
        closeButtonProps={returnControl(selected)}
        className="overflow-hidden"
        onOpenAutoFocus={(event) => {
          const start = enabledButtons()[available.findIndex((choice) => choice === first)];
          if (!start) return;
          event.preventDefault();
          focus(start);
        }}>
        <DialogTitle className="shrink-0">{label}</DialogTitle>
        <div ref={listRef} role="listbox" aria-label={owned ? label : `${label} options`} data-alpha-choice-list="" data-screen-scrollport="" onKeyDown={optionKeys}
          className="-my-1 min-h-0 flex-1 overflow-y-auto overscroll-contain scroll-py-1 py-1">
          {choices.map((choice) => {
            const control = owned?.option(choice);
            return (
              <DialogClose key={choice.value} asChild>
                <button type="button" role="option" aria-selected={choice.value === value} disabled={choice.disabled}
                  data-state={choice.value === value ? "checked" : "unchecked"} data-screen-fully-visible=""
                  {...(control ?? returnControl(choice))}
                  tabIndex={choice === first ? 0 : -1}
                  className={cn(floatingRow, "w-full justify-between text-left focus:bg-accent disabled:opacity-50")}
                  onClick={(event) => {
                    control?.onClick?.(event);
                    if (!event.defaultPrevented) choose(choice);
                  }}>
                  {choice.label}
                  {choice.value === value ? <Check aria-hidden className="size-5 shrink-0 text-primary" /> : null}
                </button>
              </DialogClose>
            );
          })}
        </div>
      </DialogContent>
    </Dialog>
  );
}
