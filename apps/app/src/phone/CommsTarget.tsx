// spec/app/phone/comms.md, "Story: Address the person or Alpha from one bar"; spec/app/phone/comms.md, "The sheet is closed, open or full, and full never compacts an emergency call"; spec/app/phone/comms.md, "Story: Never lose End"
import { Button } from "@repo/ui";
import { Effect, type ManagedRuntime, Option } from "effect";
import { Phone } from "lucide-react";
import type { Machine as CallMachine } from "../../gen/app__phone__call.effect.vibe";
import { useMachine as useCall } from "../../gen/app__phone__call.react.ts";
import { barDrawn, shownCall } from "../../gen/app__phone__call.ts";
import type { Machine as CommsMachine } from "../../gen/app__phone__comms.effect.vibe";
import { useMachine as useComms } from "../../gen/app__phone__comms.react.ts";
import { endPlace } from "../../gen/app__phone__comms.ts";
import type { Machine as MessagesMachine } from "../../gen/app__messages.effect.vibe";
import { useMachine as useMessages } from "../../gen/app__messages.react.ts";
import type { Machine as ContactsMachine } from "../../gen/app__contacts.effect.vibe";
import { useMachine as useContacts } from "../../gen/app__contacts.react.ts";
import type { Machine as ShellMachine } from "../../gen/app__shell.effect.vibe";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { Rows } from "../contacts/contacts.vibe";
import { Conversations, Inbox, titleOf } from "../messages/messages.vibe";
import { useNewRecipientTitle } from "../messages/new-recipient.ts";
import { useCommsDock } from "./CommsBar.tsx";
import { CallAvatar } from "./CallAvatar.tsx";
import { Handset, hangupButton } from "./icons.ts";

/** The current subject of the Phone, Contacts or Messages stage. */
export type CommsTargetServices = CallMachine | CommsMachine | MessagesMachine | ContactsMachine | ShellMachine | Rows | Conversations | Inbox;

export function VoiceEnd({ runtime }: { runtime: ManagedRuntime.ManagedRuntime<CallMachine | CommsMachine, unknown> }) {
  const comms = useComms(runtime).state;
  const calls = useCall(runtime);
  const end = { type: "endAsked", callId: calls.state ? shownCall(calls.state.calls).id : "" } as const;
  if (!comms || endPlace(comms) !== "EndOnVoicePanel" || !calls.can(end)) return null;
  return <Button size="icon" className={hangupButton} aria-label="End call" onClick={() => void calls.send(end)}><Handset aria-hidden className="size-5 rotate-135" /></Button>;
}

/** The other target beside Ask Alpha, or its reduced view when Ask Alpha is full. */
export function CommsTarget({ runtime, placement }: {
  runtime: ManagedRuntime.ManagedRuntime<CommsTargetServices, unknown>;
  placement: "composer" | "strip" | "context";
}) {
  const shell = useShell(runtime);
  const calls = useCall(runtime);
  const comms = useComms(runtime).state;
  const messages = useMessages(runtime).state;
  const contacts = useContacts(runtime).state;
  const dock = useCommsDock(runtime);
  const view = shell.state?.trail.at(-1);
  const newDraft = view === "Messages" && messages?.front && messages.pane === "New" ? messages.newDraft : undefined;
  const recipient = useNewRecipientTitle(runtime, newDraft, messages?.book.grant === "Granted").title;
  if (view !== "Phone" && view !== "Messages" && view !== "Contacts") return null;
  const call = calls.state && barDrawn(calls.state) === "LiveBar" ? shownCall(calls.state.calls) : undefined;
  const current = view === "Messages" && messages?.pane === "Conversation"
    ? Option.getOrUndefined(runtime.runSync(Effect.flatMap(Conversations, (list) => list.get(messages.thread))))
    : undefined;
  const person = current ? titleOf(current.addresses, runtime.runSync(Effect.flatMap(Inbox, (held) => held.get())).names)
    : view === "Contacts" && contacts?.opened ? runtime.runSync(Effect.flatMap(Rows, (held) => held.get())).card?.displayName ?? ""
    : view === "Messages" ? recipient : "";
  const shouldShowCall = call !== undefined && (view === "Phone" || placement === "strip");
  if (placement === "context") return <>{call !== undefined && view === "Phone" ? "Call" : person === "" ? view : `${person} · ${view}`}</>;
  if (placement === "composer") {
    if (!shouldShowCall && person === "") return null;
    return (
      <Button size="icon" variant="ghost" className="size-11 shrink-0 bg-accent" aria-label={shouldShowCall ? "Back to the call" : `Back to ${view === "Messages" ? "texting " : ""}${person}`} onClick={dock.close}>
        {shouldShowCall ? <Phone /> : <CallAvatar name={person} />}
      </Button>
    );
  }
  const lower = { type: "goBack" } as const;
  const end = { type: "endAsked", callId: call?.id ?? "" } as const;
  return (
    <div aria-label="Current view" className="flex h-[calc(var(--alpha-safe-top,0px)+3.25rem)] items-center gap-1 border-b border-border bg-background px-3 pt-[var(--alpha-safe-top)]">
      <Button variant="ghost" className="min-w-0 flex-1 justify-start" disabled={!shell.can(lower)} onClick={() => { if (shell.can(lower)) void shell.send(lower); }}>
        {shouldShowCall ? <Phone /> : person === "" ? null : <CallAvatar name={person} />}
        <span className="min-w-0 flex-1 truncate text-left">{shouldShowCall ? "Ongoing call" : person === "" ? view : `${person} · ${view}`}</span>
      </Button>
      {shouldShowCall && calls.can(end) && (!comms || endPlace(comms) !== "EndOnVoicePanel") && <Button size="icon" data-alpha-strip-action="" className={hangupButton} aria-label="End call" onClick={() => void calls.send(end)}><Handset aria-hidden className="size-5 rotate-135" /></Button>}
    </div>
  );
}
