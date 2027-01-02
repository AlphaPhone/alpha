// spec/app/inbox/drafts.md, "Story: Write a message"; spec/app/inbox/drafts.md, "Story: Set a draft aside or discard it"; spec/app/inbox/sending.md, "Story: Send a draft I reviewed"
import { Button, InboxComposer, InboxDiscardDialog, InboxDraftReview, InboxFileOfferSheet, InboxSuggestionSheet, type InboxNoticeKind, type InboxSendOutcomeProps } from "@repo/ui";
import { Effect, Exit, type ManagedRuntime } from "effect";
import { use, useCallback, useMemo, useSyncExternalStore } from "react";
import { StandaloneView } from "../surface.ts";
import { type Mailbox, accessOf } from "../../gen/app__inbox.ts";
import { Machine as List } from "../../gen/app__inbox.effect.vibe";
import { Machine as Writing } from "../../gen/app__inbox__drafts.effect.vibe";
import { type Composer, flushed, ready } from "../../gen/app__inbox__drafts.ts";
import { useMachine as useDrafts } from "../../gen/app__inbox__drafts.react.ts";
import { blank, canAttach, mayHaveGone } from "../../gen/app__inbox__letter.ts";
import type { Machine as Adding } from "../../gen/app__inbox__adding.effect.vibe";
import type { Refusal } from "../../gen/app__inbox__adding.ts";
import { useMachine as useAdding } from "../../gen/app__inbox__adding.react.ts";
import { type Shell as ShellState, available } from "../../gen/app__shell.ts";
import type { Machine as Shell } from "../../gen/app__shell.effect.vibe";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import type { Machine as Offering } from "../../gen/app__inbox__suggestion.effect.vibe";
import { useMachine as useOffer } from "../../gen/app__inbox__suggestion.react.ts";
import { held } from "../../gen/app__inbox__shelf.ts";
import { Machine as Changes } from "../../gen/app__inbox__sending.effect.vibe";
import type { Event as SendingEvent, Operations } from "../../gen/app__inbox__sending.ts";
import { useMachine as useChanges } from "../../gen/app__inbox__sending.react.ts";
import { shallow, useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import type { Time } from "../runtime/index.vibe";
import type { Telephony } from "../platform/index.vibe";
import { ContactAddresses, Incoming, pickPeople } from "./adding.vibe";
import { Offers, fits } from "./suggestion.vibe";
import { Letters, type Words, acceptable, backFromDraft, choiceOf, mibOf, policy, restoreMyEdits, chooseLatestSavedDraft } from "./composer.vibe";
import { Mail } from "./gmail.vibe";
import { MailSignIn } from "./mailbox.vibe";
import { gmailAuthorizationWindow } from "./authorization.vibe";
import { From } from "../runtime/index.vibe";
import { bindInboxReview } from "../assistant/screen-control.vibe";
import { bindScreenControlVisit, bindScreenFill, isScreenTargetProtected, reportScreenPress } from "../assistant/screen-dom.ts";
import { inboxResponseLayers, suiteScreenConfirmation } from "../assistant/suite-web-screen.ts";

export interface ComposeProps {
  runtime: ManagedRuntime.ManagedRuntime<List | Writing | Changes | Adding | Incoming | ContactAddresses | Offering | Offers | Letters | Mail | Time | Shell | Telephony | MailSignIn, unknown>;
  list: Mailbox;
  backLayer?: "inbox-list";
}

export const inboxComposeLayer = "inbox-compose";

const titles = { Fresh: "new", Reply: "reply", ReplyAll: "replyAll", Forward: "forward", Saved: "saved" } as const;
type AddressLine = keyof NonNullable<Words["pending"]>;
const emptyAddressFields = { to: "", cc: "", bcc: "" } as const;

function correspondents(read: ReturnType<Mail.Shape["shown"]>): { name: string; email: string }[] {
  const addresses = new Map<string, { name: string; email: string }>();
  for (const { card } of read) {
    for (const person of [card.from, ...card.to, ...card.cc]) {
      const email = /<([^>]+)>/u.exec(person)?.[1] ?? person.trim();
      const key = email.toLowerCase();
      if (acceptable(email) && !addresses.has(key)) {
        addresses.set(key, { name: person.replace(/<[^>]*>/u, "").replace(/"/gu, "").trim() || email, email });
      }
    }
  }
  return [...addresses.values()];
}

/** How the last operation on `letter` stands, while it is worth telling. */
function outcomeOf(ops: Operations, state: Composer): InboxSendOutcomeProps["outcome"] | undefined {
  const { letter } = state;
  if (ops.draft === letter.id && ops.kind === "Send" && ops.of === ops.session) {
    const outcome = ops.attempt.outcome;
    if (outcome === "Recorded" || outcome === "Sent") return "sending";
    if ((outcome === "Unknown" || outcome === "Refused" || outcome === "Confirmed") && letter.doubt.attempt === 0 && state.checked.includes(ops.attempt.id)) {
      return letter.sent === 0 ? "notSent" : "foundSent";
    }
    if (outcome === "Confirmed") return "sent";
    if (outcome === "Refused") return ops.withdrawn ? "stopped" : "refused";
    if (outcome === "Unknown") return "unknown";
  }
  if (letter.doubt.attempt !== 0) return "unknown";
  if (state.check.status === "Loaded" && state.checked.length > 0 && letter.sent > 0) return "foundSent";
  if (state.check.status === "Loaded" && state.checked.length > 0 && letter.sent === 0) return "notSent";
  return undefined;
}

const refusals = { TooBig: "fileTooBig", NotReadable: "fileUnreadable", NoRoom: "noRoom" } as const satisfies Partial<Record<Refusal, InboxNoticeKind>>;
const notices: Partial<Record<Composer["notice"], InboxNoticeKind>> = {
  MineRestored: "mineRestored", SavedTaken: "savedTaken", SaveFound: "saveFound", SaveNotFound: "saveNotFound",
  CopyDeleted: "copyDeleted", CopyNotDeleted: "copyNotDeleted",
};

const shellOf = (shell: ShellState | undefined) => shell && { route: shell.route, contacts: available(shell, "Contacts") };

const keepingOf = (s: Composer) => (s.unkept ? (s.full ? "full" : "notKept") : s.write.status === "Loading" || s.pending ? "writing" : "kept");

function useLettersStore(runtime: ComposeProps["runtime"]) {
  const store = useMemo(() => runtime.runSync(Effect.flatMap(Letters, (all) => Effect.succeed(all))), [runtime]);
  const subscribe = useCallback((listener: () => void) => store.subscribe(listener), [store]);
  const version = useCallback(() => store.version(), [store]);
  useSyncExternalStore(subscribe, version, version);
  return store;
}

// spec/app/inbox/letter.md, "Story: Change a draft"
const write = { type: "write", now: untimed } as const;

function draftEdits({ runtime, state, words, mail, lettersStore, writable }: {
  runtime: ComposeProps["runtime"];
  state: Composer;
  words: Words;
  mail: Mail.Shape;
  lettersStore: Letters.Shape;
  writable: () => boolean;
}) {
  const { letter } = state;
  const draft = letter.id;
  const writeWords = (changed: Words, current?: (live: Composer) => boolean) => {
    if (!writable()) return;
    const before = lettersStore.words(draft);
    lettersStore.set(draft, changed);
    const guard = current && ((live: Composer) => lettersStore.words(draft) === changed && current(live));
    return runtime.runPromiseExit(Effect.flatMap(Writing, (machine) => machine.send(write, From.owner, guard))).then((outcome) => {
      if (Exit.isSuccess(outcome)) return changed;
      if (lettersStore.words(draft) === changed) lettersStore.set(draft, before);
      return undefined;
    });
  };
  const generation = mail.generation(letter.account);
  const draftField = (field: AddressLine | "subject" | "text") => (input: HTMLInputElement | HTMLTextAreaElement | null) => {
    if (!input) return;
    const release = bindScreenControlVisit(input, words);
    const unbind = bindScreenFill(input, (value) => {
      const current = (live: Composer, revision: number) => {
        const mailbox = runtime.runSync(Effect.flatMap(List, (machine) => machine.get()));
        return live.open && !live.leaving && !live.discarding && live.session === state.session
          && live.letter.id === draft && live.letter.account === letter.account && live.letter.revision === revision
          && mailbox.signedIn && mailbox.selected.account === letter.account && accessOf(mailbox, letter.account).grant.read
          && mail.ownerConfirmed() && mail.generation(letter.account) === generation && !isScreenTargetProtected(input);
      };
      const writing = () => runtime.runSync(Effect.flatMap(Writing, (machine) => machine.get()));
      const pending = words.pending ?? emptyAddressFields;
      const address = field !== "text" && field !== "subject";
      if (field !== "text" && /[\p{Cc}\p{Cs}\u2028\u2029]/u.test(value)) return undefined;
      if (address && value !== "") {
        if (value.length > 4_000 || !acceptable(value)) return undefined;
        const key = value.toLowerCase();
        const sameAddress = (other: string) => other.trim().toLowerCase() === key;
        if ([words.to, words.cc, words.bcc].some((line) => line.some(sameAddress))
          || Object.entries(pending).some(([name, other]) => name !== field && sameAddress(other))) return undefined;
      }
      const shown = address ? pending[field] : field === "text" ? words.text.replace(/\r\n?/gu, "\n") : words.subject;
      if (input.value !== shown || lettersStore.words(draft) !== words || !current(writing(), letter.revision)) return undefined;
      const next = address ? { ...words, pending: { ...pending, [field]: value } } : { ...words, [field]: value };
      let changed: Words | undefined;
      return {
        nextVisit: next,
        waitForReadback: true,
        retainedField: true,
        apply: () => {
          if (lettersStore.words(draft) !== words) return;
          void writeWords(next, (live) => current(live, letter.revision))?.then((written) => { changed = written; });
        },
        confirmed: () => changed === next && lettersStore.words(draft) === next && input.value === value
          && current(writing(), letter.revision + 1),
      };
    });
    return () => { unbind(); release(); };
  };
  const checkCopies = (button: HTMLButtonElement) => {
    const form = button.closest("[data-alpha-subview='inbox-composing']");
    const expanded = button.getAttribute("aria-expanded") === "true";
    return () => form?.contains(button) === true && button.isConnected && lettersStore.words(draft) === words
      && mail.generation(letter.account) === generation && button.getAttribute("aria-expanded") === String(!expanded)
      && form.querySelectorAll('input[type="email"]').length === (expanded ? 1 : 3);
  };
  const onCopies = (button: HTMLButtonElement) => reportScreenPress(button, Promise.resolve(checkCopies(button)));
  const copies = (button: HTMLButtonElement | null) => {
    if (!button) return;
    const release = bindScreenControlVisit(button, words);
    const visit = [state.session, letter.account, draft, generation, letter.revision, button.getAttribute("aria-expanded")].join("/");
    const unbind = suiteScreenConfirmation(button, visit, async (press) => {
      const confirmed = checkCopies(button);
      return lettersStore.words(draft) === words && mail.generation(letter.account) === generation && press(() => button.click()) && confirmed;
    });
    return () => { unbind(); release(); };
  };
  const change = (next: Partial<Words>) => { void writeWords({ ...lettersStore.words(draft), ...next }); };
  return { change, generation, draftField, copies, onCopies };
}

const requestDiscard = { type: "askDiscard" } as const;

// spec/app/inbox/drafts.md, "Discarding asks the owner first, and then forgets the draft on the phone"
// spec/app/inbox/sending.md, "Story: Send a draft I reviewed"
function draftReviewRef({ runtime, state, operations, words, canDiscard, sending }: {
  runtime: ComposeProps["runtime"];
  state: Composer;
  operations: Operations;
  words: Words;
  canDiscard: boolean;
  sending: (Extract<SendingEvent, { type: "prepare" }> & { kind: "Send"; again: false }) | undefined;
}) {
  const { letter } = state;
  const draft = letter.id;
  const mail = runtime.runSync(Mail);
  const lettersStore = runtime.runSync(Letters);
  const generation = mail.generation(letter.account);
  return (element: HTMLDivElement | null) => {
    if (!element || !(sending || canDiscard)) return;
    return bindInboxReview(element, (review, current) => {
      const matches = (writing: Composer, before: Operations) =>
        before.session === operations.session && before.attempts === operations.attempts && !before.review.showing
        && writing.open && !writing.leaving && !writing.discarding && writing.stored && flushed(writing)
        && writing.session === state.session && writing.letter.id === draft && writing.letter.account === letter.account
        && writing.letter.revision === letter.revision && lettersStore.words(draft) === words
        && mail.ownerConfirmed() && mail.generation(letter.account) === generation && current();
      if (review === "discard") {
        if (!canDiscard || letter.sending !== 0 || mayHaveGone(letter)) return Promise.resolve(false);
        return runtime.runPromiseExit(Effect.flatMap(Writing, (machine) => machine.send(requestDiscard, From.owner, (writing) =>
          matches(writing, runtime.runSync(Effect.flatMap(Changes, (held) => held.get())))
          && writing.letter.sending === 0 && !mayHaveGone(writing.letter)
        ))).then((result) => Exit.isSuccess(result) && result.value.state.discarding);
      }
      if (!sending) return Promise.resolve(false);
      return runtime.runPromiseExit(Effect.flatMap(Changes, (machine) => machine.send(sending, From.owner, (before) => {
        const writing = runtime.runSync(Effect.flatMap(Writing, (held) => held.get()));
        const mailbox = runtime.runSync(Effect.flatMap(List, (held) => held.get()));
        return matches(writing, before) && mailbox.signedIn && accessOf(mailbox, letter.account).grant.send && mail.canOperate(letter.account, "send");
      }))).then((result) => Exit.isSuccess(result) && result.value.state.review.showing && result.value.state.addressed);
    });
  };
}

/**
 * The draft open: its recipients, subject, text and files, kept on the phone as it is typed, and the review of its send.
 * Each control is offered exactly when its machine takes its event.
 * @model spec/app/inbox/drafts.md
 */
export function Compose({ runtime, list, backLayer }: ComposeProps) {
  const standalone = use(StandaloneView) === "Inbox";
  const { state, can, send } = useTimed(runtime, useDrafts);
  const ops = useTimed(runtime, useChanges);
  const adding = useAdding(runtime);
  const lettersStore = useLettersStore(runtime);
  const shell = useShell(runtime, shellOf, shallow).state;
  const mayUseContacts = shell?.contacts ?? false;
  const account = state?.letter.account;
  const recent = useMemo(() => list.selected.account === account
    ? correspondents(runtime.runSync(Mail).shown(list))
    : [], [account, list, runtime]);
  if (!state || !ops.state || !adding.state || !state.open) return null;
  const letter = state.letter;
  const draft = letter.id;
  const mail = runtime.runSync(Mail);
  const words = lettersStore.words(draft);
  const typing = words.pending ?? emptyAddressFields;
  const access = accessOf(list, letter.account);
  const from = mail.email(letter.account);
  const contactState = adding.state;
  const contactsOpen = contactState.contactDraft === draft;
  const contactTicket = contactState.people.ticket;
  const closeContacts = { type: "closePeople" } as const;
  const morePeople = { type: "morePeople", draft } as const;
  const { change, generation, draftField, copies, onCopies } = draftEdits({ runtime, state, words, mail, lettersStore, writable: () => can(write, "Owner") });
  const line = (name: AddressLine) => ({
    inputRef: layer ? draftField(name) : undefined,
    recipients: words[name].map((address) => ({ address, valid: acceptable(address) })),
    value: typing[name],
    onValueChange: (value: string) => {
      change({ pending: { ...typing, [name]: value } });
      const finding = { type: "findPeople", draft, query: value.trim().slice(0, 200) } as const;
      if (name === "to" && adding.can(finding)) void adding.send(finding);
    },
    onAdd: (address: string) => {
      const added = { type: "addRecipient", now: untimed, draft, valid: acceptable(address) } as const;
      if (address === "") return;
      const pending = { ...typing, [name]: "" };
      if (words[name].includes(address)) {
        change({ pending });
        return;
      }
      if (!can(added, "Owner")) return;
      const before = lettersStore.words(draft);
      lettersStore.set(draft, { ...before, [name]: [...words[name], address], pending });
      void send(added, From.owner).then((outcome) => {
        if (Exit.isFailure(outcome)) lettersStore.set(draft, before);
      });
    },
    onRemove: (address: string) => {
      const removed = { type: "removeRecipient", now: untimed, valid: acceptable(address) } as const;
      if (!can(removed, "Owner")) return;
      const before = lettersStore.words(draft);
      lettersStore.set(draft, { ...before, [name]: words[name].filter((one) => one !== address) });
      void send(removed, From.owner).then((outcome) => {
        if (Exit.isFailure(outcome)) lettersStore.set(draft, before);
      });
    },
  });
  const query = typing.to.trim().toLowerCase();
  const addressedTo = new Set(words.to.map((email) => email.toLowerCase()));
  const eligible = recent.filter(({ email }) => email.toLowerCase() !== from.toLowerCase() && !addressedTo.has(email.toLowerCase()));
  const suggested = query === "" ? (words.to.length === 0 ? eligible.slice(0, 3) : []) : eligible.filter(({ name, email }) => name.toLowerCase().includes(query) || email.toLowerCase().includes(query));
  const page = contactsOpen && contactState.people.status === "Loaded" ? runtime.runSync(ContactAddresses).current() : undefined;
  const choices = page?.ticket === contactTicket ? page.addresses.flatMap((person, at) => {
    const event = { type: "chooseContact", draft, ticket: contactTicket, address: at + 1 } as const;
    return addressedTo.has(person.email.toLowerCase()) || !adding.can(event) ? [] : [{ ...person, onChoose: () => void adding.send(event) }];
  }) : [];
  const contactsStatus = !contactsOpen ? undefined
    : contactState.contacts === "InSettings" ? "Allow Contacts in Settings"
      : contactState.contacts === "Asked" || contactState.people.status === "Loading" ? "Reading contacts…"
        : contactState.people.status === "Failed" ? "Couldn’t read contacts"
          : choices.length === 0 ? "No matching contacts" : undefined;
  const kept = state.stored && flushed(state);
  const addressed = Object.values(typing).every((value) => value.trim() === "");
  const changeFrom = (account: number) => ({ type: "changeFrom", account, access: accessOf(list, account), typing: !addressed }) as const;
  const accounts = [
    { id: String(letter.account), email: from, grant: access.grant },
    ...list.connected.filter(({ account }) => can(changeFrom(account), "Owner")).map(({ account, grant }) => ({ id: String(account), email: mail.email(account), grant })),
  ];
  const sending = { type: "prepare", kind: "Send", access, letter, kept: kept && addressed, again: false } as const;
  const sendingAgain = { ...sending, again: true } as const;
  // spec/app/inbox/sending.md, "While the account's grant lacks consent to send, nothing is sent, and Turn on opens Google authorization"
  const turnOn = { type: "turnOnSending", access, account: letter.account } as const;
  const onTurnOn = shell && ops.can(turnOn, "Owner") ? () => {
    const popup = gmailAuthorizationWindow();
    const intent = { kind: "Send", route: shell.route, account: letter.account, draft, session: state.session } as const;
    void runtime.runPromise(Effect.flatMap(MailSignIn, (signIn) => signIn.consent(intent, popup)));
  } : undefined;
  // spec/app/inbox/sending.md, "Story: Save my draft to Gmail, or delete it there, knowingly"
  // spec/app/inbox/letter.md, "Story: Save a draft to Gmail"
  const saving = { type: "prepare", kind: letter.gmail === 0 ? "SaveDraft" : "ReplaceDraft", access, letter, kept: kept && addressed, again: false } as const;
  const lookUp = { type: "lookUp", access } as const;
  const checkCopy = kept && addressed && can(lookUp, "Owner") ? () => void send(lookUp, From.owner) : undefined;
  const checkSent = { type: "checkSent", draft, access } as const;
  const clash = letter.draft.sync === "Conflicted";
  const copy = clash ? lettersStore.copy(letter.gmail) : undefined;
  const latest = choiceOf(copy);
  const deletingCopy = letter.sending !== 0 && letter.use === "ToDelete";
  const gmail = deletingCopy ? "deleting" : clash ? "clash" : letter.draft.sync === "Saving" ? "saving"
    : letter.gmail === 0 || letter.unsure ? "none" : letter.draft.sync === "Edited" ? "unsaved" : "saved";
  const deleting = { type: "prepare", kind: "DeleteDraft", access, letter, kept, again: false } as const;
  const confirm = { type: "confirm", revision: letter.revision, access, now: untimed } as const;
  const reviewAgain = { type: "reviewAgain", letter, kept: kept && addressed } as const;
  const cancelReview = { type: "cancel" } as const;
  const dismissOutcome = { type: "dismissOutcome", attempt: ops.state.attempt.id } as const;
  const discardDraft = { type: "discard", draft, revision: letter.revision } as const;
  const keepDraft = { type: "keepDraft" } as const;
  const reviewed = ops.state.kind === "Send" || ops.state.kind === "SaveDraft" || ops.state.kind === "ReplaceDraft" || ops.state.kind === "DeleteDraft";
  const reviewing = ops.state.review.showing && ops.state.draft === draft && reviewed;
  const confirming = ops.state.draft === draft && (ops.state.attempt.outcome === "Recorded" || ops.state.attempt.outcome === "Sent");
  const outcomeKind = outcomeOf(ops.state, state);
  const plainDraft = !clash && letter.sent === 0 && letter.doubt.revision === 0 && outcomeKind === undefined
    && words.files.length === 0 && !contactsOpen && contactState.picker.status !== "Loading" && contactState.thing === 0
    && !ops.state.review.showing && !state.leaving && state.lookup.status !== "Loading";
  const thinDraft = plainDraft && letter.gmail === 0 && !letter.unsure && letter.draft.sync !== "Saving"
    && letter.sending === 0 && !confirming && can(write, "Owner");
  const readable = !state.discarding && ready(state) && list.signedIn && list.selected.account === letter.account
    && mail.ownerConfirmed() && access.grant.read;
  const describeCopy = standalone && readable && letter.kind === "Fresh" && plainDraft && !thinDraft && (letter.sending === 0 || letter.use !== "ToSend");
  const layer = !thinDraft || !readable || letter.kind === "Saved" ? undefined
    : letter.kind === "Fresh" ? inboxComposeLayer : inboxResponseLayers[letter.kind];

  const checkingSent = state.checking === draft && state.check.status === "Loading";
  const outcomeProps: InboxSendOutcomeProps | undefined = outcomeKind === undefined ? undefined : {
    outcome: outcomeKind,
    checking: checkingSent,
    onCheckSent: checkingSent || (outcomeKind === "unknown" && can(checkSent, "Owner")) ? () => { if (!checkingSent) void send(checkSent, From.owner); } : undefined,
    onSendAgain: outcomeKind !== "sending" && outcomeKind !== "sent" && !checkingSent && ops.can(sendingAgain, "Owner") && !ops.can(sending, "Owner") ? () => void ops.send(sendingAgain, From.owner) : undefined,
    onDismiss: ops.state.kind === "Send" && ops.state.draft === draft && ops.can(dismissOutcome, "Owner")
      ? () => void ops.send(dismissOutcome, From.owner) : undefined,
  };
  const aside = { type: "setAside" } as const;
  // spec/app/inbox/adding.md, "A file is attached to the draft open only once the picker gives one that fits within the room its account leaves; one too large, unreadable or without room is refused and said so"
  const attach = { type: "attach", draft } as const;
  const refused = adding.state.draft === draft && adding.state.refused !== "Accepted" ? refusals[adding.state.refused] : undefined;
  const notice: InboxNoticeKind | undefined = state.lookup.status === "Loading" ? "checkingGmailCopy"
    : letter.unsure ? "gmailCopyUnknown"
    : state.lookup.status === "Failed" ? "unreachable"
    : deletingCopy || gmail === "saving" ? undefined : notices[state.notice] ?? (letter.textOnly ? "forwardTextOnly" : undefined);
  // spec/app/inbox/drafts.md, "A file joins the draft open only within its account's limits, and one is removed with its size"
  const detach = (id: string) => {
    const file = words.files[Number(id)];
    const event = { type: "detach", now: untimed, mib: mibOf(file?.size ?? 0) } as const;
    if (!file || !can(event, "Owner")) return undefined;
    return () => {
      const before = lettersStore.words(draft);
      lettersStore.set(draft, { ...before, files: before.files.filter((_, at) => at !== Number(id)) });
      void send(event, From.owner).then((outcome) => {
        if (Exit.isFailure(outcome)) lettersStore.set(draft, before);
      });
    };
  };
  const firstSend = ops.can(sending, "Owner");
  const sendAction = firstSend
    ? () => void ops.send(sending, From.owner)
    : mayHaveGone(letter) && outcomeProps?.onSendAgain === undefined && ops.can(sendingAgain, "Owner")
      ? () => void ops.send(sendingAgain, From.owner)
      : undefined;
  const canDiscard = can(requestDiscard, "Owner");
  const reviewable = firstSend && letter.recipients > 0 && letter.invalid === 0 && letter.sent === 0 && letter.doubt.revision === 0;
  const offerReview = contactsOpen || ops.state.review.showing || state.discarding || state.leaving ? undefined
    : draftReviewRef({ runtime, state, operations: ops.state, words, canDiscard, sending: reviewable ? sending : undefined });
  return (
    <div ref={offerReview} data-alpha-subview="inbox-composing" data-screen-withheld={standalone && contactsOpen ? "inbox-contacts" : undefined} data-alpha-suite-layer={layer}
      data-alpha-draft={`${state.session}/${letter.account}/${draft}/${generation}`}
      data-alpha-draft-revision={letter.revision} data-inbox-discarding={state.discarding ? "" : undefined} className="min-h-0 min-w-0 flex-1">
      <InboxComposer
        kind={titles[letter.kind]}
        thin={layer ? { backLayer: layer === inboxComposeLayer ? backLayer : undefined, copies, onCopies, subject: draftField("subject"), text: draftField("text") } : undefined}
        accounts={accounts}
        from={String(letter.account)}
        onFromChange={accounts.length > 1 ? (id) => {
          const event = changeFrom(Number(id));
          if (can(event, "Owner")) void send(event, From.owner);
        } : undefined}
        to={line("to")}
        suggestions={contactsOpen ? choices : suggested}
        contactsOpen={contactsOpen}
        contactsStatus={contactsStatus}
        onContacts={mayUseContacts ? () => {
          if (contactState.contacts !== "InSettings" && adding.can(closeContacts)) void adding.send(closeContacts);
          else void runtime.runPromise(pickPeople(draft));
        } : undefined}
        onMoreContacts={adding.can(morePeople) ? () => void adding.send(morePeople) : undefined}
        cc={line("cc")}
        bcc={line("bcc")}
        subject={words.subject}
        onSubjectChange={(subject) => change({ subject })}
        text={words.text}
        onTextChange={(text) => change({ text })}
        attachments={words.files.map((file, at) => ({ id: String(at), name: file.name }))}
        onRemoveAttachment={(id) => detach(id)?.()}
        onAttach={adding.can(attach) && canAttach(letter, policy, 1) ? () => void adding.send(attach) : undefined}
        notice={refused ?? notice}
        onNoticeAction={refused === undefined ? checkCopy : undefined}
        onTurnOnSending={onTurnOn}
        outcome={outcomeProps}
        storage={ready(state) ? undefined : state.load.status === "Failed" ? "unavailable" : "checking"}
        onReloadStorage={can({ type: "reload" }, "World") ? () => void send({ type: "reload" }, From.world) : undefined}
        keeping={keepingOf(state)}
        gmail={gmail}
        describeCopy={describeCopy && refused === undefined}
        clash={clash}
        onRestoreMine={copy?.seen && can({ type: "restoreMine" }, "Owner") ? () => void runtime.runPromise(restoreMyEdits()) : undefined}
        onUseSaved={latest && can(latest, "Owner") ? () => void runtime.runPromise(chooseLatestSavedDraft()) : undefined}
        sent={letter.sent !== 0 ? (letter.sent === letter.revision ? "already" : "earlier") : letter.doubt.attempt === 0 && letter.doubt.revision !== 0 ? "maybe" : "none"}
        onKeepAgain={can({ type: "keepAgain" }, "World") ? () => void send({ type: "keepAgain" }, From.world) : undefined}
        onSend={sendAction}
        onSaveToGmail={ops.can(saving, "Owner") ? () => void ops.send(saving, From.owner) : undefined}
        onCheckCopy={checkCopy}
        onDeleteGmailCopy={ops.can(deleting, "Owner") ? () => void ops.send(deleting, From.owner) : undefined}
        onSetAside={ready(state) && (can(aside, "Owner") || state.pending || state.unkept || state.write.status === "Loading") ? () => void runtime.runPromise(backFromDraft) : undefined}
        onDiscard={canDiscard ? () => void send(requestDiscard, From.owner) : undefined}
      />
      <InboxDraftReview
        open={reviewing}
        operation={ops.state.kind === "SaveDraft" ? "save" : ops.state.kind === "ReplaceDraft" ? "replace" : ops.state.kind === "DeleteDraft" ? "deleteCopy" : "send"}
        from={from}
        to={words.to.map((address) => ({ address, valid: acceptable(address) }))}
        cc={words.cc.map((address) => ({ address, valid: acceptable(address) }))}
        bcc={words.bcc.map((address) => ({ address, valid: acceptable(address) }))}
        subject={words.subject}
        text={words.text}
        attachments={words.files.map((file) => file.name)}
        repeat={ops.state.repeat}
        changed={ops.state.changed}
        confirming={confirming}
        onConfirm={ops.can(confirm, "Owner") ? () => void ops.send(confirm, From.owner) : undefined}
        onReviewAgain={ops.can(reviewAgain, "Owner") ? () => void ops.send(reviewAgain, From.owner) : undefined}
        onCancel={() => { if (ops.can(cancelReview, "Owner")) void ops.send(cancelReview, From.owner); }}
      />
      <InboxDiscardDialog
        open={state.discarding}
        gmailCopy={letter.gmail !== 0}
        uncertain={letter.doubt.revision !== 0 ? "send" : letter.unsure ? "copy" : undefined}
        onDiscard={can(discardDraft, "Owner") ? () => void send(discardDraft, From.owner) : undefined}
        onKeep={() => { if (can(keepDraft, "Owner")) void send(keepDraft, From.owner); }}
      />
    </div>
  );
}

/**
 * A file another part of Alpha handed to Inbox, shown before it joins the draft open or starts a new message.
 * @model spec/app/inbox/adding.md
 */
export function FileOffer({ runtime }: { runtime: ComposeProps["runtime"] }) {
  const { state, can, send } = useAdding(runtime);
  const drafts = useDrafts(runtime);
  if (!state || !drafts.state) return null;
  const held = runtime.runSync(Incoming).file();
  const open = state.thing !== 0 && held !== undefined && held.source !== "Picker";
  const room = state.into === 0 ? canAttach(blank, policy, state.mib) : (drafts.state.open && drafts.state.letter.id === state.into && canAttach(drafts.state.letter, policy, state.mib));
  const takeIn = { type: "takeIn", room } as const;
  return (
    <InboxFileOfferSheet
      open={open}
      name={held?.attached.name ?? ""}
      size={`${state.mib} MB`}
      source={held?.source === "Photos" ? "Photos" : "Files"}
      into={state.into === 0 ? "new" : "draft"}
      onTakeIn={() => {
        if (can(takeIn)) void send(takeIn);
      }}
      onLeaveOut={() => {
        if (can({ type: "leaveOut" })) void send({ type: "leaveOut" });
      }}
    />
  );
}

const targets = { ToDraft: "draft", NewReply: "newReply", NewEmail: "newEmail" } as const;

/**
 * Text offered into an email: Alpha's suggestion for a draft, or text handed over with "Use in email", shown against
 * the draft as it is now before it goes in, added or in place of its text.
 * @model spec/app/inbox/suggestion.md
 */
export function Suggested({ runtime }: { runtime: ComposeProps["runtime"] }) {
  const { state, can, send } = useOffer(runtime);
  const drafts = useDrafts(runtime);
  const lettersStore = useLettersStore(runtime);
  if (!state || !drafts.state || state.text === 0) return null;
  const composer = drafts.state;
  const letter = state.target !== "ToDraft" ? undefined : composer.open && composer.letter.id === state.draft ? composer.letter : held(composer.shelf, state.draft);
  const revision = letter?.revision ?? 0;
  const offers = runtime.runSync(Offers);
  const text = offers.text(state.text);
  const account = runtime.runSync(Mail).email(letter?.account ?? state.account);
  const before = letter === undefined ? "" : lettersStore.words(letter.id).text;
  const review = { type: "review", revision } as const;
  // spec/app/inbox/suggestion.md, "Only the owner puts it in, once, as it was last shown, into the draft as it still is, adding or replacing as the owner chooses; text that does not fit is refused whole and the offer stays"
  const using = (appends: boolean) => {
    const event = { type: "use", revision, appends, fits: fits(before, text, appends) } as const;
    return can(event, "Owner") ? () => void send(event, From.owner) : undefined;
  };
  if (!state.review.showing) {
    return can(review, "Owner") ? <Button variant="secondary" size="sm" className="m-4 self-start" onClick={() => void send(review, From.owner)}>Review email suggestion</Button> : null;
  }
  return (
    <InboxSuggestionSheet
      open
      text={text}
      from={state.from === "Agent" ? "alpha" : "owner"}
      source={offers.source(state.text)}
      account={account}
      target={targets[state.target]}
      tooLong={state.blocked}
      onAdd={state.target === "ToDraft" ? using(true) : using(false)}
      onReplace={state.target === "ToDraft" ? using(false) : undefined}
      onDismiss={() => { if (can({ type: "dismiss" }, "Owner")) void send({ type: "dismiss" }, From.owner); }}
    />
  );
}
