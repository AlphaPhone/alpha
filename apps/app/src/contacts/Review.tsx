// spec/app/contacts/agent.md, "Story: Approve what the agent asked"; spec/app/contacts/agent.md, "A change is shown line by line, and a removed value never reads as kept"; spec/app/contacts/agent.md, "The owner picks the exact number or the one contact, and that one is shown"; spec/app/contacts/agent.md, "A text's review says when it likely goes as several linked texts"
import { Banner, Button, Sheet, SheetContent, cn, focusRing } from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import { ChevronRight, MessageSquare, Phone as Call, Trash2, UserPen } from "lucide-react";
import type { Machine as AgentMachine } from "../../gen/app__contacts__agent.effect.vibe";
import { lineChange, maxMatches, reachesANumber } from "../../gen/app__contacts__agent.ts";
import { useMachine as useAgent } from "../../gen/app__contacts__agent.react.ts";
import type { Machine as PhoneMachine } from "../../gen/app__phone.effect.vibe";
import { clear } from "../../gen/app__phone.ts";
import { useMachine as usePhone } from "../../gen/app__phone.react.ts";
import type { Machine as ShellMachine } from "../../gen/app__shell.effect.vibe";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import type { Telephony } from "../platform/index.vibe";
import { callerInitials, displayNumber } from "../comms/index.vibe";
import { type Lines, Requested, afterOf, approveContact, chooseNumber, choicesOf, likelyTexts, linesOf, unchangedBy } from "./requests.vibe";
import { From } from "../runtime/index.vibe";

export interface ReviewProps {
  /** Provides the agent's requests, Phone's machine, for whether a call may be an emergency call, Shell for Ask Alpha placement, and what the phone found for the request. */
  runtime: ManagedRuntime.ManagedRuntime<AgentMachine | PhoneMachine | ShellMachine | Requested | Telephony, unknown>;
  /** Renders inline inside Ask Alpha when Ask Alpha is open; falls back to a bottom sheet overlay otherwise. */
  placement?: "inline" | "overlay";
  /** True when Ask Alpha has mounted the inline contacts slot so the overlay yields while Ask Alpha is open. */
  inlineAvailable?: boolean;
}

const asks = { Dial: "Call", Text: "Text", ChangeContact: "Change contact", DeleteContact: "Delete contact" } as const;
const words = { RemoveLine: "Remove ", AddLine: "Add ", KeepLine: "Keep " } as const;
const blank: Lines = { name: "", phones: [], emails: [] };

/** One line of a row: struck and quiet when the change removes it, strong when it adds it. */
interface Line { key?: string; text: string; struck?: boolean; added?: boolean }

interface ChoiceRowProps {
  label: string;
  name: string;
  lines: readonly Line[];
  disabled?: boolean;
  onChoose: () => void;
}

/** One tactile contact or number option the owner can pick before approving. */
function ChoiceRow({ label, name, lines, disabled, onChoose }: ChoiceRowProps) {
  return (
    <button
      type="button"
      aria-label={label}
      disabled={disabled}
      onClick={onChoose}
      className={cn(
        focusRing,
        "flex min-h-14 w-full items-center gap-3 rounded-action border border-border/80 bg-background px-3.5 py-2.5 text-left shadow-sm disabled:opacity-50",
      )}
    >
      <span aria-hidden className="flex size-9 shrink-0 items-center justify-center rounded-full bg-secondary text-xs font-bold text-foreground whitespace-nowrap">
        {callerInitials(name)}
      </span>
      <span className="flex min-w-0 flex-1 flex-col gap-0.5">
        <span className="truncate text-sm font-semibold text-foreground">{name}</span>
        {lines.map((line) => (
          <span key={line.key ?? line.text} className="text-xs text-muted-foreground tabular-nums wrap-anywhere">{line.text}</span>
        ))}
      </span>
      <ChevronRight aria-hidden className="size-4 shrink-0 text-muted-foreground" />
    </button>
  );
}

/** Each number and address of `before` and `after` on a line of its own, saying in words what the change does to it. */
function changeLines(before: Lines, after: Lines, removing: boolean, saved: ReadonlyMap<string, string>): Line[] {
  const beforePhones = new Set(before.phones);
  const afterPhones = new Set(after.phones);
  const beforeEmails = new Set(before.emails);
  const afterEmails = new Set(after.emails);
  const nameChange = !removing && before.name !== "" && after.name !== before.name
    ? [{ key: "name", text: after.name === "" ? `Remove ${before.name}` : `Rename from ${before.name}`, struck: true }]
    : [];
  const rows = [
    ...[...new Set([...beforePhones, ...afterPhones])].map((value) => ({ kind: "phone" as const, value, had: beforePhones.has(value), will: afterPhones.has(value) })),
    ...[...new Set([...beforeEmails, ...afterEmails])].map((value) => ({ kind: "email" as const, value, had: beforeEmails.has(value), will: afterEmails.has(value) })),
  ];
  return [...nameChange, ...rows.map(({ kind, value, had, will }) => {
    const change = removing ? "RemoveLine" : lineChange(had, will);
    const elsewhere = change === "AddLine" ? saved.get(value) : undefined;
    const text = `${words[change]}${kind === "phone" ? displayNumber(value) : value}`;
    return { key: `${kind}:${value}`, text: elsewhere === undefined || elsewhere === before.name ? text : `${text}, saved as ${elsewhere}`, struck: change === "RemoveLine", added: change === "AddLine" };
  })];
}

function askIcon(ask: keyof typeof asks) {
  switch (ask) {
    case "ChangeContact": return <UserPen aria-hidden className="size-4 shrink-0 text-alpha" />;
    case "DeleteContact": return <Trash2 aria-hidden className="size-4 shrink-0 text-hangup" />;
    case "Dial": return <Call aria-hidden className="size-4 shrink-0 text-call" />;
    case "Text": return <MessageSquare aria-hidden className="size-4 shrink-0 text-alpha" />;
  }
}

/**
 * What the agent asked of the phone, shown as Alpha's approval card: inline inside Ask Alpha when Ask Alpha is open,
 * or as a bottom sheet fallback when Ask Alpha is closed. Nothing happens without the owner's approval.
 * @model spec/app/contacts/agent.md
 */
export function Review({ runtime, placement = "overlay", inlineAvailable = false }: ReviewProps) {
  const { state, can, send } = useAgent(runtime);
  const phone = usePhone(runtime).state;
  const shell = useShell(runtime).state;
  const assistantOpen = shell?.assistant === "Sheet" || shell?.assistant === "Full";
  if (placement === "inline" && !assistantOpen) return null;
  if (placement === "overlay" && inlineAvailable && assistantOpen) return null;
  if (!state || !phone || (state.stage !== "Shown" && state.stage !== "Choosing")) return null;
  const held = runtime.runSync(Effect.flatMap(Requested, (requested) => requested.get()));
  if (held.request !== state.request) return null;
  const safe = clear(phone);
  const { request } = state;
  const approve = { type: "approve", request, shown: state.review.shown, clear: safe } as const;
  const showAgain = { type: "showAgain", request } as const;
  const decline = { type: "decline", request } as const;
  const approved = () => held.currentApproval === undefined
    ? void send(approve, From.owner) : void runtime.runPromise(approveContact(state, held));
  const target = held.matches.find((one) => one.id === state.contact);
  const before = target === undefined ? blank : linesOf(target);
  const after = afterOf(held.operation, before);
  const contactChange = state.ask === "ChangeContact" || state.ask === "DeleteContact";
  const reaching = state.stage === "Shown" && reachesANumber(state.ask);
  const title = reaching ? `${asks[state.ask]} ${target?.name ?? displayNumber(state.number)}` : asks[state.ask];
  const contactActionLabel = state.ask === "DeleteContact" ? `Delete ${before.name}` : `Save changes to ${before.name}`;
  const diffLines = state.stage === "Shown" && contactChange
    ? changeLines(before, after, state.ask === "DeleteContact", held.saved)
    : [];
  const primaryAction = state.stage === "Shown" ? (
    contactChange ? (
      <Button
        size={placement === "inline" ? "sm" : undefined}
        data-alpha-review-send=""
        aria-label={contactActionLabel}
        disabled={!can(approve, "Owner")}
        className={cn(state.ask === "DeleteContact" && "bg-hangup text-alpha-foreground hover:bg-hangup/90 active:bg-hangup/80")}
        onClick={approved}
      >
        {state.ask === "DeleteContact" ? "Delete" : "Save"}
      </Button>
    ) : reaching && can(approve, "Owner") ? (
      <Button
        size={placement === "inline" ? "sm" : undefined}
        data-alpha-review-send=""
        aria-label={state.ask === "Text" ? "Send this text" : `Call: ${title}`}
        className={cn(state.ask === "Dial" && "bg-call hover:bg-call/90 active:bg-call/80")}
        onClick={approved}
      >
        {state.ask === "Text" ? "Send" : "Call"}
      </Button>
    ) : null
  ) : null;
  const actionButtons = (
    <>
      {can(decline, "Owner") && (
        <Button
          variant="secondary"
          size={placement === "inline" ? "sm" : undefined}
          className={placement === "inline" ? "bg-accent hover:bg-accent/80" : undefined}
          onClick={() => void send(decline, From.owner)}
        >
          Decline
        </Button>
      )}
      {primaryAction}
    </>
  );
  const body = (
    <div className="flex flex-col gap-2.5">
      {state.stage === "Shown" && state.ask === "Text" && (
        <p className="m-0 rounded-sm bg-background px-3 py-2.5 text-base leading-details font-medium whitespace-pre-wrap text-foreground wrap-anywhere ring-1 ring-border ring-inset">
          {state.text}
        </p>
      )}
      {state.stage === "Shown" && state.ask === "Text" && likelyTexts(state.text) > 1 && (
        <p className="m-0 text-sm text-muted-foreground">It likely goes as {likelyTexts(state.text)} linked texts</p>
      )}
      {state.stage === "Choosing" && (
        <div role="group" aria-label={reachesANumber(state.ask) ? "Which number" : "Which contact"} className="flex flex-col gap-1.5">
          {state.more && <p className="m-0 mb-1 text-xs text-muted-foreground tabular-nums">First {maxMatches} matches shown</p>}
          {reachesANumber(state.ask)
            ? choicesOf(held.matches).map(({ contact, number }) => {
                const choose = { type: "choose", request, number, contact: contact.id, emergency: false, unchanged: false } as const;
                return (
                  <ChoiceRow
                    key={`${contact.id} ${number}`}
                    label={`${asks[state.ask]} ${contact.name} ${displayNumber(number)}`}
                    name={contact.name}
                    lines={[{ text: displayNumber(number) }]}
                    disabled={!can(choose, "Owner")}
                    onChoose={() => void runtime.runPromise(chooseNumber(state, held, contact.id, number))}
                  />
                );
              })
            : held.matches.map((contact) => {
                const choose = { type: "choose", request, number: "", contact: contact.id, emergency: false, unchanged: unchangedBy(held.operation, contact) } as const;
                const removing = state.ask === "DeleteContact";
                return (
                  <ChoiceRow
                    key={contact.id}
                    label={`${removing ? "Delete" : "Change"} ${contact.name}`}
                    name={contact.name}
                    lines={[...contact.phones.map(displayNumber), ...contact.emails].slice(0, 2).map((text) => ({ text }))}
                    disabled={!can(choose, "Owner")}
                    onChoose={() => void send(choose, From.owner)}
                  />
                );
              })}
        </div>
      )}
      {state.stage === "Shown" && contactChange && (
        <div role="group" aria-label="Contact" className="flex items-start gap-3 rounded-sm bg-background px-3 py-2.5 ring-1 ring-border ring-inset">
          <span aria-hidden className="flex size-10 shrink-0 items-center justify-center rounded-full bg-secondary text-sm font-bold text-foreground whitespace-nowrap">
            {callerInitials(after.name || before.name)}
          </span>
          <span className="flex min-w-0 flex-1 flex-col gap-0.5">
            <span className="truncate text-md font-semibold text-foreground">{after.name || before.name}</span>
            {diffLines.map((line) => (
              <span key={line.key ?? line.text} className={cn("text-sm tabular-nums wrap-anywhere", line.struck ? "text-muted-foreground line-through" : "text-foreground", line.added && "font-semibold")}>
                {line.text}
              </span>
            ))}
          </span>
        </div>
      )}
      {state.stage === "Shown" && !can(approve, "Owner") && can(showAgain, "Owner") && (
        <Banner variant="warn" action={<Button size="sm" onClick={() => void send(showAgain, From.owner)}>Show again</Button>}>Changed on phone</Banner>
      )}
      {state.stage === "Shown" && !safe && <Banner variant="warn">Unavailable during emergency call</Banner>}
    </div>
  );
  if (placement === "inline") {
    return (
      <section
        role="region"
        aria-label={asks[state.ask]}
        data-screen-withheld=""
        data-alpha-review={request}
        data-alpha-review-version={state.review.shown}
        className="overflow-hidden rounded-tile bg-secondary text-foreground"
      >
        <div className="px-4 pt-3.5 pb-3 text-left">
          <div className="flex items-center gap-2">
            {askIcon(state.ask)}
            <div className="text-sm font-semibold">{title}</div>
          </div>
          {reaching && <small className="mt-1 block text-meta text-muted-foreground tabular-nums wrap-anywhere">{displayNumber(state.number)}</small>}
          <div className="mt-2">{body}</div>
        </div>
        <div className="flex items-center justify-end gap-2 border-t border-border/60 px-4 py-2.5">
          {actionButtons}
        </div>
      </section>
    );
  }
  return (
    <Sheet open onOpenChange={(next) => { if (!next && can(decline, "Owner")) void send(decline, From.owner); }}>
      <SheetContent
        title={title}
        description={reaching ? <span className="text-sm text-muted-foreground tabular-nums wrap-anywhere">{displayNumber(state.number)}</span> : undefined}
        actions={actionButtons}
        data-alpha-review={request}
        data-alpha-review-version={state.review.shown}
        aria-label={asks[state.ask]}
      >
        {body}
      </SheetContent>
    </Sheet>
  );
}
