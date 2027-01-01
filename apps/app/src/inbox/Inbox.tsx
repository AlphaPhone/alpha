// spec/app/inbox/index.md, "Story: See my mail"; spec/app/inbox/index.md, "Only a card with a positive attachment hint shows a paperclip"; spec/app/inbox/message.md, "Story: Read a message"; spec/app/inbox/marking.md, "Story: Mark mail read or unread"; spec/app/inbox/sending.md, "Story: Archive or trash mail, with Undo"
import {
  Alert, Button, ConfirmDialog, InboxAccountList, type InboxAttachmentPreview, InboxAttachmentReview, InboxChangeReview, InboxChangeToast, InboxDiscardDialog, type InboxFolder,
  InboxLinkReview, type InboxListRow, InboxListScreen, type InboxListStateKind, InboxMessageScreen, type InboxMessageFaultKind, InboxNotice,
  type InboxNoticeKind, InboxSendOutcome, ToastRegion, cn, dateFormat, dockClearance,
} from "@repo/ui";
import type { MailCard, MailMessage } from "@elizaos/cloud";
import { Effect, type ManagedRuntime } from "effect";
import { type ReactNode, type RefCallback, type RefObject, use, useCallback, useMemo, useRef, useState, useSyncExternalStore } from "react";
import { type Folder, type Mailbox, accessOf, chooseFolder, clearSearch, closeSearch as leaveSearch, loadMore, readable, refresh as readFirstPage, searchOpen, searchableIn, showsAttachment } from "../../gen/app__inbox.ts";
import { Machine as List } from "../../gen/app__inbox.effect.vibe";
import { useMachine as useList } from "../../gen/app__inbox.react.ts";
import type { Machine as Marks } from "../../gen/app__inbox__marking.effect.vibe";
import { useMachine as useMarks } from "../../gen/app__inbox__marking.react.ts";
import type { Event as Showing, Fault, Handling, MessageView } from "../../gen/app__inbox__message.ts";
import { Machine as Shown } from "../../gen/app__inbox__message.effect.vibe";
import { imagesLoad, open as readMessage } from "../../gen/app__inbox__message.ts";
import { useMachine as useMessage } from "../../gen/app__inbox__message.react.ts";
import { Machine as Changes } from "../../gen/app__inbox__sending.effect.vibe";
import { type Kind, type Operations, aside, checksSelection } from "../../gen/app__inbox__sending.ts";
import { useMachine as useChanges } from "../../gen/app__inbox__sending.react.ts";
import { Machine as Writing } from "../../gen/app__inbox__drafts.effect.vibe";
import { useMachine as useDrafts } from "../../gen/app__inbox__drafts.react.ts";
import { type Composer, deletableShelfDraft, type ShelfPick } from "../../gen/app__inbox__drafts.ts";
import { held } from "../../gen/app__inbox__shelf.ts";
import type { Machine as Shell } from "../../gen/app__shell.effect.vibe";
import { type Shell as ShellState, drawsAppBack } from "../../gen/app__shell.ts";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import type { Machine as Canvas } from "../../gen/app__shell__keyboard.effect.vibe";
import { useMachine as useCanvas } from "../../gen/app__shell__keyboard.react.ts";
import type { Canvas as CanvasState } from "../../gen/app__shell__keyboard.ts";
import type { Machine as Preferences } from "../../gen/app__settings__preferences.effect.vibe";
import { useMachine as usePreferences } from "../../gen/app__settings__preferences.react.ts";
import { loadsImages } from "../../gen/app__settings__preferences.ts";
import type { Alpha } from "../runtime/ui.tsx";
import { openInboxAccount } from "../account/profile.vibe";
import { bindScreenControlVisit, bindScreenFill, fillElement, isScreenTargetProtected, screenFullyVisible } from "../assistant/screen-dom.ts";
import { inboxResponseLayers, suiteScreenDestination, suiteScreenMenu } from "../assistant/suite-web-screen.ts";
import { shallow, useStore, useTimed } from "../runtime/ui.tsx";
import { useStandaloneAppSurface } from "../shell/ui.tsx";
import { StandaloneView } from "../surface.ts";
import type { Cloud } from "../platform/index.vibe";
import { untimed } from "../runtime/index.vibe";
import { Time } from "../runtime/index.vibe";
import { Compose, FileOffer, Suggested, inboxComposeLayer } from "./Compose.tsx";
import type { Offers } from "./suggestion.vibe";
import type { Machine as Offering } from "../../gen/app__inbox__suggestion.effect.vibe";
import type { ContactAddresses, Incoming } from "./adding.vibe";
import type { Machine as Adding } from "../../gen/app__inbox__adding.effect.vibe";
import { type Beginning, Letters, acceptable, addressOf, begin, openGmailDraft } from "./composer.vibe";
import { type Letter, Mail, revisionOf } from "./gmail.vibe";
import { gmailAuthorizationWindow } from "./authorization.vibe";
import { MailSignIn } from "./mailbox.vibe";
import { MailQuestions } from "./mail-context.vibe";
import { connectMailFrame, decodeHtmlEntities, frameDocument, prepareMessage } from "./mail-html.ts";
import { AttachmentPreviews, canPreviewAttachment, canSaveAttachment } from "./attachment.vibe";
import { InboxAttachmentFiles } from "../platform/index.vibe";
import type { Telephony } from "../platform/index.vibe";
import { ThreadPages } from "./thread.vibe";
import { From } from "../runtime/index.vibe";

export interface InboxProps {
  /** Provides the list, the message open and its marks, the changes, the shell, Mail, which holds what Gmail said, and the phone's sign-in for mail. */
  runtime: ManagedRuntime.ManagedRuntime<List | Shown | Marks | Changes | Writing | Adding | Incoming | ContactAddresses | Offering | Offers | Letters | Shell | Canvas | Mail | Time | Preferences | Cloud | AttachmentPreviews | InboxAttachmentFiles | MailSignIn | MailQuestions | Telephony | ThreadPages, unknown>;
}

type Runtime = InboxProps["runtime"];

const folderNames = {
  Incoming: "incoming", Starred: "starred", Sent: "sent", DraftsFolder: "drafts", AllMail: "allMail", Archived: "archived", Spam: "spam", Trashed: "trashed",
} as const satisfies Record<Folder, InboxFolder>;
const folderOf = Object.fromEntries(Object.entries(folderNames).map(([folder, name]) => [name, folder])) as Record<InboxFolder, Folder>;

const faultNames = { Unreachable: "unreachable", Stale: "changed", Moved: "conversationChanged", TooLarge: "tooLarge" } as const satisfies Partial<Record<Fault, InboxMessageFaultKind>>;

const markNotices = { Busy: "markBusy", NotMarked: "markFailed", Unconfirmed: "markUnconfirmed" } as const satisfies Record<string, InboxNoticeKind>;

const operationNames = {
  Archive: "archive", Trash: "trash", Unarchive: "unarchive", Untrash: "untrash",
  Star: "star", Unstar: "unstar", MarkRead: "markRead", MarkUnread: "markUnread",
} as const satisfies Partial<Record<Kind, string>>;
type Change = keyof typeof operationNames;
const isChange = (kind: Kind): kind is Change => kind in operationNames;

const mailTime = new Intl.DateTimeFormat(undefined, { hour: "numeric", minute: "2-digit" });
const mailDate = new Intl.DateTimeFormat(undefined, { month: "short", day: "numeric" });

/** When a message arrived, as the list words it: a time on Alpha's day, else a date. */
function arrived(receivedAt: string, today: string): string {
  const at = new Date(receivedAt);
  if (Number.isNaN(at.getTime())) return "";
  return (at.toDateString() === today ? mailTime : mailDate).format(at);
}

/** When a message arrived in full, as its details word it: weekday, date, time with seconds, and time zone. */
function arrivedFully(receivedAt: string): string {
  const at = new Date(receivedAt);
  if (Number.isNaN(at.getTime())) return "Date unavailable";
  return dateFormat({ weekday: "long", year: "numeric", month: "long", day: "numeric", hour: "numeric", minute: "2-digit", second: "2-digit", timeZoneName: "short" }).format(at).replace(/[\u202f\u00a0]/gu, " ");
}

const shellOf = (shell: ShellState | undefined) => shell && { route: shell.route, back: drawsAppBack(shell, false, "FirstPage"), launcherBack: drawsAppBack(shell, true, "FirstPage") };
const canvasOf = (canvas: CanvasState | undefined) => ({ launcher: canvas?.launcher ?? false, split: canvas?.split ?? false });
const whole = (composer: Composer | undefined) => composer;
/** Whether two states of the draft open differ only in its letter and the edit under way, which only Compose shows: typing there draws the list again in nothing. @throws {never} */
const besideTheLetter = (previous: Composer | undefined, next: Composer | undefined) =>
  previous === next || previous !== undefined && next !== undefined
    && shallow({ ...previous, letter: next.letter, pending: next.pending, burst: next.burst, clock: next.clock, due: next.due }, next);

/** The name a sender wrote, else the address. */
const senderName = (from: string) => from.replace(/<[^>]*>/u, "").replace(/"/gu, "").trim() || from;

/** Why the list has nothing to show, as the list's state says it, else that the accounts are being checked or could not be; none where it has rows to show or is reading. */
function emptyOf(s: Mailbox): InboxListStateKind | undefined {
  if (!s.signedIn) return "signedOut";
  if (s.failure === "LeaseNeeded") return "leaseNeeded";
  if (s.accounts.status === "Loaded" && s.selected.account === 0 && s.connected.length === 0) return "notConnected";
  if (s.accounts.status === "Loaded" && s.selected.account !== 0 && !readable(s)) return "needsAccess";
  if (readable(s) && !searchableIn(s.selected.folder, s)) return "unavailable";
  if (s.list.status === "Failed") return s.failure === "Offline" ? "offline" : "failed";
  if (s.list.status === "Loaded" && s.pages > 0 && s.total === 0) return s.selected.query === "" ? "empty" : "noResults";
  if (s.accounts.status === "Idle" || s.accounts.status === "Loading") return "checking";
  if (s.accounts.status === "Failed") return "failed";
  return undefined;
}

/** What the list tells the owner above its messages, most pressing first. */
function noticeOf(s: Mailbox): InboxNoticeKind | undefined {
  if (s.failure === "Revoked") return "reconnect";
  if (s.failure === "LeaseNeeded") return "leaseNeeded";
  if (s.list.status === "Failed" && s.pages > 0) return s.failure === "Offline" ? "offline" : "unreachable";
  if (s.saved) return "savedList";
  if (s.doubtful) return "listOutOfDate";
  if (s.moved) return "newerMailMissing";
  return undefined;
}

/** How the list opens `message`: the copy saved on the phone where the rules take it, else the message read from Gmail; none where neither is taken. */
function openingOf(list: Mailbox, message: number, remote: boolean, can: (event: Showing) => boolean): Showing | undefined {
  const account = list.selected.account;
  const saved = { type: "openSaved", account, message, checkingOrOffline: list.accounts.status === "Loading" || list.accounts.status === "Failed", kept: list.saved } as const;
  if (can(saved)) return saved;
  const open = { type: "open", access: accessOf(list, account), account, message, remote } as const;
  return can(open) ? open : undefined;
}

/** What a row of the list does when pressed, swiped, starred or chosen. */
interface RowActions {
  readonly open: (current?: (message: MessageView) => boolean) => void;
  readonly edit: () => void;
  readonly choose: (chosen: boolean) => void;
  readonly swipe: () => void;
  readonly star: () => void;
  readonly unstar: () => void;
}

/** A letter's row actions, each building its event from the machines as they are when it is pressed. */
function useRowActions({ runtime, remote, openingRowRef, onUnopened, list: { can, send }, shown, changes }: {
  runtime: Runtime; remote: boolean; openingRowRef: RefObject<number | undefined>; onUnopened: (account: number | undefined) => void;
  list: Pick<ReturnType<typeof useList>, "can" | "send">; shown: Pick<ReturnType<typeof useMessage>, "can" | "send">; changes: Pick<ReturnType<typeof useChanges>, "can" | "send">;
}) {
  const { can: openable, send: show } = shown;
  const { can: changeable, send: change } = changes;
  return useCallback((letter: Letter): RowActions => {
    const listed = () => runtime.runSync(Effect.flatMap(List, (list) => list.get()));
    const { message: number, card, draftId } = letter;
    const toggleStar = (kind: "Star" | "Unstar") => {
      const current = listed();
      const event = changeOf(current, kind, [number], revisionOf(card));
      if (!changeable(event, "Owner")) return;
      void change(event, From.owner).then((prepared) => {
        if (prepared._tag !== "Success") return;
        const confirm = { type: "confirm", revision: current.revision, access: accessOf(current, current.selected.account), now: untimed } as const;
        return change(confirm, From.owner).then((confirmed) => {
          if (confirmed._tag !== "Success") void change({ type: "cancel" }, From.owner);
        });
      });
    };
    return {
      open: (current) => {
        const opening = openingOf(listed(), number, remote, openable);
        if (!opening) return;
        openingRowRef.current = number;
        if (!current) void show(opening);
        else if (opening.type === "open") void runtime.runPromiseExit(Effect.flatMap(Shown, (machine) => machine.send(opening, current)));
      },
      edit: () => {
        if (draftId === undefined) return;
        const account = listed().selected.account;
        onUnopened(undefined);
        void runtime.runPromise(openGmailDraft(account, draftId)).then((opened) => {
          if (!opened) onUnopened(account);
        });
      },
      choose: (chosen) => {
        const event = chosen ? { type: "choose", message: number } as const : { type: "unchoose", message: number } as const;
        if (can(event)) void send(event);
      },
      swipe: () => void send({ type: "swipe", message: number }).then((applied) => {
        if (applied._tag !== "Success") return;
        const afterSwipe = applied.value.state;
        const archive = changeOf(afterSwipe, "Archive", [number], revisionOf(card));
        if (!changeable(archive, "Owner")) {
          void send({ type: "unchoose", message: number });
          return;
        }
        return change(archive, From.owner).then((prepared) => {
          if (prepared._tag !== "Success") {
            void send({ type: "unchoose", message: number });
            return;
          }
          const confirm = { type: "confirm", revision: afterSwipe.revision, access: accessOf(afterSwipe, afterSwipe.selected.account), now: untimed } as const;
          return change(confirm, From.owner).then((confirmed) => {
            if (confirmed._tag === "Success") {
              void send({ type: "held" });
            } else {
              void change({ type: "cancel" }, From.owner);
              void send({ type: "unchoose", message: number });
            }
          });
        });
      }),
      star: () => toggleStar("Star"),
      unstar: () => toggleStar("Unstar"),
    };
  }, [runtime, remote, openingRowRef, onUnopened, can, send, openable, show, changeable, change]);
}

const noLetters: ReadonlyArray<Letter> = [];

/** Archive, Trash or a restore of `messages` on the list's account, as the list's revision has them. */
function changeOf(list: Mailbox, kind: Change, messages: number[], history: number) {
  const account = list.selected.account;
  return {
    type: "prepareChange", kind, access: accessOf(list, account), account, messages, revision: list.revision, history, fresh: list.pages > 0 && !list.saved,
  } as const;
}

/** Reserve room under the panes for a persistent outcome so the folder bar and draft remain reachable. */
const outcomeRegion = cn(dockClearance, "static shrink-0 px-4 empty:pb-0");

/** The review of a change to messages, and the toast of how it stands: Undo while held, then how it ended. */
function ChangeReview({ runtime, list, cards, selecting = false }: { runtime: Runtime; list: Mailbox; cards: (message: number) => MailCard | undefined; selecting?: boolean }) {
  const { state, can, send } = useTimed(runtime, useChanges);
  const listed = useList(runtime);
  if (!state || !isChange(state.kind)) return null;
  const operation = operationNames[state.kind];
  const confirm = { type: "confirm", revision: list.revision, access: accessOf(list, state.account), now: untimed } as const;
  const undo = { type: "undo", now: untimed } as const;
  const cancel = { type: "cancel" } as const;
  const dismiss = { type: "dismissOutcome", attempt: state.attempt.id } as const;
  const restoring = () => {
    if (state.attempt.outcome !== "Confirmed" || (state.kind !== "Archive" && state.kind !== "Trash")) return undefined;
    const event = changeOf(list, state.kind === "Archive" ? "Unarchive" : "Untrash", state.messages, revisionOf(cards(state.messages[0] ?? 0)));
    return can(event, "Owner") ? () => void send(event, From.owner) : undefined;
  };
  return (
    <>
      <InboxChangeReview
        open={state.review.showing}
        operation={operation}
        messages={state.messages.map((message) => {
          const card = cards(message);
          return { id: String(message), sender: senderName(card?.from ?? ""), subject: card?.subject ?? "" };
        })}
        changed={state.changed}
        onConfirm={can(confirm, "Owner") ? () => void send(confirm, From.owner).then(() => {
          if (!checksSelection(state.kind) && listed.can({ type: "held" })) void listed.send({ type: "held" });
        }) : undefined}
        onCancel={() => {
          if (can(cancel, "Owner")) void send(cancel, From.owner);
          if (!selecting) {
            for (const message of state.messages) {
              if (listed.can({ type: "unchoose", message })) void listed.send({ type: "unchoose", message });
            }
          }
        }}
      />
      <ToastRegion className={outcomeRegion}>{toastOf(state, operation, can(undo, "Owner") ? () => void send(undo, From.owner) : restoring(), can(dismiss, "Owner") ? () => void send(dismiss, From.owner) : undefined)}</ToastRegion>
    </>
  );
}

function toastOf(state: Operations, operation: (typeof operationNames)[Change], onUndo: (() => void) | undefined, onDismiss: (() => void) | undefined): ReactNode {
  const count = state.messages.length;
  if (onUndo) return <InboxChangeToast operation={operation} count={count} phase={state.attempt.outcome === "Confirmed" ? "done" : "holding"} onUndo={onUndo} />;
  if (!state.noticed) {
    return (
      <div className="pointer-events-auto flex items-center gap-2">
        <InboxChangeToast operation={operation} count={count} phase="unknown" />
        {onDismiss ? <Button size="sm" variant="secondary" onClick={onDismiss}>Dismiss</Button> : null}
      </div>
    );
  }
  if (state.attempt.outcome === "Refused") return <InboxChangeToast operation={operation} count={count} phase={state.kind === "Unarchive" || state.kind === "Untrash" ? "outOfDate" : "refused"} />;
  return null;
}

// spec/app/inbox/sending.md, "An imported in-flight operation is taken in, is never sent again, and ends as Gmail's record of it says"
// spec/app/inbox/sending.md, "The answer to the request in flight ends it; a reply that does not match it, or none, leaves it unknown"
/** An imported send or an unacknowledged operation whose draft is no longer open. */
function OtherDraftOutcome({ runtime, open }: { runtime: Runtime; open: number }) {
  const { state, can, send } = useTimed(runtime, useChanges);
  if (!state || state.draft === 0 || state.draft === open || state.of !== state.session) return null;
  const dismiss = { type: "dismissOutcome", attempt: state.attempt.id } as const;
  const onDismiss = can(dismiss, "Owner") ? () => void send(dismiss, From.owner) : undefined;
  if (state.kind !== "Send" || state.draft > 0) {
    if (!onDismiss) return null;
    return (
      <ToastRegion className={outcomeRegion}>
        <div className="pointer-events-auto">
          <InboxNotice kind={state.kind === "Send" ? "previousSend" : "previousCopy"} onDismiss={onDismiss} />
        </div>
      </ToastRegion>
    );
  }
  const outcome = state.attempt.outcome;
  const told = outcome === "Sent" ? "sending" : outcome === "Confirmed" ? "sent" : outcome === "Refused" ? "refused" : outcome === "Unknown" && !state.noticed ? "unknown" : undefined;
  if (told === undefined) return null;
  return <InboxSendOutcome imported outcome={told} onDismiss={onDismiss} />;
}

type LinkReview = (at: number, facts: { readonly secure: boolean; readonly mismatch: boolean }) => void;

/** The body of a message with nothing able to run, its remote images only once they may load, and its links each reviewed. */
function Body({ text, contents, images, onReview }: { text: string; contents: ReturnType<typeof prepareMessage>; images: boolean; onReview: LinkReview }) {
  const { formatted, links } = contents;
  const document = useMemo(() => formatted ? frameDocument(formatted, images) : undefined, [formatted, images]);
  const frameRef = useCallback((node: HTMLIFrameElement | null) => node ? connectMailFrame(node, (at) => {
    const link = links[at - 1];
    if (link) onReview(at, { secure: link.secure, mismatch: link.mismatch });
  }) : undefined, [links, onReview]);
  const additional = links.flatMap((link, at) => formatted?.inline.has(link.url) ? [] : [{ ...link, at: at + 1 }]);
  const list = (
    <ul aria-label="Links" className={formatted ? "flex flex-col items-start gap-1" : "mt-5 flex flex-col items-start gap-1"}>
      {additional.map((link) => (
        <li key={link.url} className="min-w-0 max-w-full text-sm wrap-anywhere">
          {link.secure ? (
            <Button variant="ghost" size="sm" aria-label={link.mismatch ? link.label : link.url}
              className="h-auto min-h-11 min-w-0 justify-start rounded-sm px-0 text-left font-normal whitespace-normal text-primary hover:bg-transparent active:bg-transparent"
              onClick={() => onReview(link.at, { secure: link.secure, mismatch: link.mismatch })}>
              {link.mismatch ? link.label : URL.parse(link.url)?.hostname ?? link.label}
            </Button>
          ) : link.label}
        </li>
      ))}
    </ul>
  );
  return <>
    {document
      ? <iframe ref={frameRef} title="Formatted email" sandbox="allow-same-origin" referrerPolicy="no-referrer" className="block h-96 w-full border-0" srcDoc={document} />
      : <p className="whitespace-pre-wrap wrap-anywhere">{text || "No content"}</p>}
    {additional.length > 0
      ? formatted ? <details className="mt-4"><summary className="min-h-11 cursor-pointer content-center text-sm text-muted-foreground">Other links ({additional.length})</summary>{list}</details> : list
      : null}
  </>;
}

// spec/app/inbox/message.md, "Remote images load only after Show images, or when the owner turned on loading them in Settings"
/** Whether the owner turned on loading images in Inbox, as Settings last read it. */
function useRemote(runtime: Runtime): boolean {
  const preferences = usePreferences(runtime).state;
  return preferences !== undefined && loadsImages(preferences);
}

type InboxListVisit = { readonly pane: RefObject<HTMLDivElement | null>; readonly visit: string; readonly drafts: Pick<Composer, "session" | "made"> };

function listVisitOf(list: Mailbox, owner: number, generation: number): string {
  return JSON.stringify([owner, generation, list.selected.account, list.selected.folder, list.list.ticket]);
}

function ordinaryFolderAccess(list: Mailbox): boolean {
  const { account, folder } = list.selected;
  return account !== 0 && folder !== "DraftsFolder"
    && !list.saved && list.chosen.length === 0 && readable(list) && searchableIn(folder, list);
}

function searchReady(list: Mailbox): boolean {
  return ordinaryFolderAccess(list) && list.list.status === "Loaded"
    && (list.selected.query === "" || freshPage(list));
}

function freshPage(list: Mailbox): boolean {
  return list.accounts.status === "Loaded" && list.failure === "Fine" && list.pages > 0 && !list.further;
}

function freshFolderReady(list: Mailbox): boolean {
  return searchReady(list) && !searchOpen(list) && freshPage(list);
}

function retryableFolder(list: Mailbox): boolean {
  return ordinaryFolderAccess(list) && !searchOpen(list) && list.accounts.status === "Loaded"
    && list.list.status === "Failed" && list.failure === "Unreachable";
}

function listedMessageNodes(list: Element, accepted: ReadonlyArray<Letter>, drafts = false): Element[] | undefined {
  const rows = drafts ? Array.from(list.children).filter((row) => !row.getAttribute("data-inbox-row")?.startsWith("shelf:")) : Array.from(list.children);
  return rows.length === accepted.length && rows.every((row, index) => row.getAttribute("data-inbox-row") === String(accepted[index]?.message))
    ? rows : undefined;
}

function inboxOptionsOf(trigger: HTMLButtonElement): HTMLElement | undefined {
  const owned = trigger.getAttribute("aria-controls");
  if (owned === null || trigger.getAttribute("aria-expanded") !== "true") return undefined;
  const menu = trigger.ownerDocument.getElementById(owned);
  return menu?.matches("[data-alpha-suite-layer='inbox-options'][data-state='open']") ? menu : undefined;
}

function messageVisitOf({ account, message, body, revision, fromPhone }: MessageView, card: MailCard | undefined): string {
  return JSON.stringify([account, message, body.ticket, body.status, revision, fromPhone, card?.metadata.historyId]);
}

function ordinaryMessage({ link, attachment }: MessageView): boolean {
  return link === 0 && attachment === 0;
}

function openedAttachment(state: MessageView): boolean {
  return state.body.status === "Loaded" && !state.fromPhone && !state.images && state.link === 0 && state.unsupported === 0
    && state.attachment > 0 && state.handling === "Opening" && state.file.outcome === "Confirmed" && state.keep.outcome === "Planned";
}

// spec/app/inbox/message.md, "Story: Ask Alpha about a message"
function StandaloneChat({ runtime, state }: { runtime: Runtime; state: MessageView }) {
  const mail = useMemo(() => runtime.runSync(MailQuestions), [runtime]);
  const { chat } = useStore(mail);
  const [stage, setStage] = useState<"ready" | "opening" | "failed">("ready");
  if (!chat || chat.account !== state.account || chat.message !== state.message || chat.ticket !== state.body.ticket) return null;
  const close = () => {
    if (mail.snapshot().chat === chat) mail.show({});
    setStage("ready");
  };
  const open = async () => {
    if (stage === "opening" || mail.snapshot().chat !== chat) return;
    setStage("opening");
    const result = await runtime.runPromiseExit(chat.open());
    if (mail.snapshot().chat !== chat) return setStage("ready");
    if (result._tag === "Success" && result.value) close();
    else setStage("failed");
  };
  return (
    <ConfirmDialog open screen="withheld" title={stage === "failed" ? "Ask Alpha couldn’t open" : "Open chat without this email?"}
      confirmLabel={stage === "failed" ? "Try again" : "Open chat"} onConfirm={() => void open()} loading={stage === "opening"}
      onCancel={close}>
      This version of Inbox can’t attach email to chat. You can type a question in Ask Alpha.
    </ConfirmDialog>
  );
}

type ResponseKind = keyof typeof inboxResponseLayers;
type ResponsePress = { readonly kind: ResponseKind; readonly item: HTMLDivElement; accepted: boolean };
type ReaderProps = {
  readonly runtime: Runtime;
  readonly list: Mailbox;
  readonly onBegin: (beginning: Beginning) => (() => Promise<boolean>) | undefined;
  readonly thinList?: InboxListVisit;
};

function readerActions({ runtime, list, onBegin, thinList, readerRef, openingRef, state, mail, read, card, visit }: ReaderProps & {
  readonly readerRef: RefObject<HTMLDivElement | null>;
  readonly openingRef: RefObject<ResponsePress | undefined>;
  readonly state: MessageView;
  readonly mail: Effect.Success<typeof Mail>;
  readonly read: MailMessage | undefined;
  readonly card: MailCard | undefined;
  readonly visit: string | undefined;
}) {
  const searching = searchOpen(list);
  const currentReader = () => {
    const retained = thinList?.pane.current;
    const source = readerRef.current;
    if (!thinList || !visit || !source?.isConnected || !retained?.isConnected
      || retained.dataset.alphaSuiteReady !== thinList.visit || !mail.ownerConfirmed()) return undefined;
    const [current, selected, operations] = runtime.runSync(Effect.all([
      Effect.flatMap(Shown, (machine) => machine.get()),
      Effect.flatMap(List, (machine) => machine.get()),
      Effect.flatMap(Changes, (machine) => machine.get()),
    ]));
    const available = current.fromPhone ? mail.savedBody(selected, current.message) : mail.body(current.body.ticket);
    if (available === undefined || !ordinaryMessage(current) || operations.review.showing || searchOpen(selected) !== searching) return undefined;
    const currentCard = mail.card(current.message) ?? (typeof available === "string" ? undefined : available.message);
    const owner = mail.generation(), generation = mail.generation(current.account);
    if (messageVisitOf(current, currentCard) !== visit || listVisitOf(selected, owner, generation) !== thinList.visit) return undefined;
    return { source, retained, selected, owner, generation, available };
  };
  const bindBack = (button: HTMLButtonElement | null) => {
    if (button === null || thinList === undefined || visit === undefined) return;
    return suiteScreenDestination(button, () => {
      const reader = currentReader();
      if (!reader?.source.contains(button)) return undefined;
      const { source, retained, owner, generation } = reader;
      return (anchor) => (searching ? anchor.parentElement === retained && anchor.querySelector("input[type='search']") !== null : anchor === retained)
        && thinList.pane.current === retained
        && retained.dataset.alphaSuiteReady === thinList.visit && !retained.inert && !source.isConnected
        && mail.ownerConfirmed() && mail.generation() === owner && mail.generation(state.account) === generation;
    }, JSON.stringify([thinList.visit, visit]));
  };
  const original = read?.message;
  const replyTo = original && "replyTo" in original && typeof original.replyTo === "string" ? original.replyTo : undefined;
  const answered = original === undefined || read === undefined ? undefined : {
    id: original.id, from: original.from, replyTo, others: [...original.to, ...original.cc], subject: original.subject,
    body: read.bodyText, historyId: original.metadata.historyId, files: read.attachments,
  };
  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/inbox/letter.md, "Story: Begin a draft"
  const online = thinList && visit && answered && !state.fromPhone && !list.saved && list.signedIn && accessOf(list, state.account).grant.read && mail.ownerConfirmed()
    ? thinList : undefined;
  const writable = (drafts: Composer) => {
    if (!online || drafts.open || drafts.session !== online.drafts.session || drafts.made !== online.drafts.made) return false;
    const reader = currentReader();
    return reader !== undefined && reader.available === read && reader.selected.signedIn && !reader.selected.saved
      && accessOf(reader.selected, state.account).grant.read;
  };
  const response = (kind: ResponseKind) => {
    const open = read ? onBegin({ kind, account: state.account, message: answered, ...(online && { current: writable }) }) : undefined;
    if (!open) return undefined;
    return () => {
      const press = openingRef.current;
      openingRef.current = undefined;
      if (!press?.item.isConnected || press.kind !== kind) void open();
      else void open().then((accepted) => { press.accepted = accepted; });
    };
  };
  const onReply = response("Reply");
  const onReplyAll = new Set([...(card?.to ?? []), ...(card?.cc ?? [])].map((one) => one.toLowerCase())).size > 1 ? response("ReplyAll") : undefined;
  const onForward = response("Forward");
  const canReply = answered && (acceptable(answered.replyTo ?? "") || acceptable(addressOf(answered.from)));
  const canForward = onForward && answered?.files.length === 0;
  const messageActions = () => {
    if (!online || !(canReply && onReply) && !canForward) return undefined;
    const { made, session } = online.drafts;
    const source = JSON.stringify([online.visit, visit, session, made]);
    const writing = () => runtime.runSync(Effect.flatMap(Writing, (machine) => machine.get()));
    const menu = suiteScreenMenu({
      layer: "inbox-message-actions", source,
      current: (trigger) => readerRef.current?.contains(trigger) === true && writable(writing()),
    });
    const choice = (kind: ResponseKind) => {
      const ref = (item: HTMLDivElement | null) => {
        if (!item) return;
        return suiteScreenDestination(item, () => {
          const panel = item.closest("[data-alpha-suite-layer='inbox-message-actions'][data-state='open']");
          const opener = readerRef.current?.querySelector("[data-alpha-suite-control='inbox-message-actions']");
          if (!panel?.id || opener?.getAttribute("aria-controls") !== panel.id || opener.getAttribute("aria-expanded") !== "true"
            || !screenFullyVisible(item) || !writable(writing())) return undefined;
          const generation = mail.generation(state.account), owner = mail.generation();
          const press = { kind, item, accepted: false };
          openingRef.current = press;
          return (anchor) => {
            const after = writing();
            return press.accepted && !panel.isConnected && after.open && after.session === session && after.letter.kind === kind
              && after.letter.account === state.account && after.letter.id === made + 1
              && anchor.getAttribute("data-alpha-draft") === `${session}/${state.account}/${made + 1}/${generation}`
              && mail.ownerConfirmed() && mail.generation() === owner && mail.generation(state.account) === generation;
          };
        }, source, "local-draft");
      };
      return { ref, "data-alpha-suite-control": inboxResponseLayers[kind] };
    };
    return { ...menu, choices: {
      ...(canReply && onReply && { Reply: choice("Reply") }),
      ...(canReply && onReplyAll && { ReplyAll: choice("ReplyAll") }),
      ...(canForward && { Forward: choice("Forward") }),
    } };
  };
  const thinBack = visit === undefined ? undefined : { to: searching ? "inbox-search" : "inbox-list", bind: bindBack } as const;
  return { thinBack, thinActions: messageActions(), onReply, onReplyAll, onForward, replyTo };
}

/** The message open: its body, links and attachments each reviewed before use, its marks, Archive and Trash, Retry and Ask Alpha. */
function Opened(props: ReaderProps & { onRefresh: (() => void) | undefined }) {
  const { runtime, list, onRefresh, thinList } = props;
  const openingRef = useRef<ResponsePress | undefined>(undefined);
  const { state, can, send } = useMessage(runtime);
  const standalone = use(StandaloneView) === "Inbox";
  const readerRef = useRef<HTMLDivElement>(null);
  const closeGuardRef = useRef<((current: MessageView) => boolean) | undefined>(undefined);
  const marking = useMarks(runtime);
  const changes = useTimed(runtime, useChanges);
  const remote = useRemote(runtime);
  const today = new Date(runtime.runSync(Effect.flatMap(Time, (time) => time.latest()))).toDateString();
  const mail = runtime.runSync(Mail);
  const subscribeSaved = useCallback((listener: () => void) => mail.subscribeSavedBodies(listener), [mail]);
  const savedVersion = useCallback(() => mail.savedBodiesVersion(), [mail]);
  useSyncExternalStore(subscribeSaved, savedVersion, savedVersion);
  const read = state?.body.status === "Loaded" ? mail.body(state.body.ticket) : undefined;
  const reviewLink = useCallback<LinkReview>((at, { secure, mismatch }) => {
    const event = { type: "reviewLink", link: at, secure, mismatch } as const;
    if (can(event)) void send(event);
  }, [can, send]);
  if (!state || state.message === 0) return null;
  const access = accessOf(list, state.account);
  const card = mail.card(state.message) ?? read?.message;
  const loaded = state.body.status === "Loaded" && read !== undefined;
  const savedBody = state.fromPhone ? mail.savedBody(list, state.message) : undefined;
  const close = { type: "close" } as const;
  const visit = thinList !== undefined && (loaded || savedBody !== undefined) && ordinaryMessage(state)
    && changes.state?.review.showing === false && can(close) ? messageVisitOf(state, card) : undefined;
  const unread = card?.isUnread ?? false;
  const mark = { type: "mark", access, account: state.account, message: state.message, unread: !unread } as const;
  const retry = { type: "retry", access, remote } as const;
  const reopen = { type: "reopen", access, remote } as const;
  const earlier = { type: "earlier", access, remote } as const;
  const newer = { type: "newer", access, remote } as const;
  const history = revisionOf(card);
  const changing = (kind: Change) => {
    if (!loaded || list.selected.account !== state.account) return undefined;
    const event = changeOf(list, kind, [state.message], history);
    return changes.can(event, "Owner") ? () => void changes.send(event, From.owner) : undefined;
  };
  const fault = state.body.status === "Failed" && state.fault in faultNames ? faultNames[state.fault as keyof typeof faultNames] : undefined;
  // spec/app/inbox/access.md, "Story: Do only what the grant allows"
  const gmailId = fault === "tooLarge" && access.grant.read ? mail.gmailId(state.message, state.account) : undefined;
  const faultAction = gmailId ? () => {
    const account = mail.email(state.account);
    window.open(`https://mail.google.com/mail/?authuser=${encodeURIComponent(account)}#all/${encodeURIComponent(gmailId)}`, "_blank", "noopener,noreferrer");
  } : fault === "conversationChanged" ? (can(reopen) ? () => void send(reopen) : undefined) : can(retry) ? () => void send(retry) : undefined;
  const told = marking.state?.told;
  const notice = told !== undefined && told in markNotices ? markNotices[told as keyof typeof markNotices] : undefined;
  const files = loaded ? read.attachments : [];
  const destination = runtime.runSync(InboxAttachmentFiles).destination;
  const unsure = (attachment: number) => state.unsure.some((held) => held.account === state.account && held.message === state.message && held.attachment === attachment);
  const reviewing = (attachment: number, handling: Handling) => {
    const event = { type: "reviewAttachment", attachment, handling } as const;
    return can(event) ? () => void send(event) : undefined;
  };
  // spec/app/inbox/message.md, "An attachment Alpha can neither show nor save still answers a tap: it is to be opened in Gmail"
  const unsupported = (attachment: number) => {
    const event = { type: "unsupportedAttachment", attachment } as const;
    return can(event) ? () => void send(event) : undefined;
  };
  const file = files.at(state.attachment - 1);
  const previews = runtime.runSync(AttachmentPreviews);
  const outcome = state.file.outcome;
  const outcomeOf = (attempt: typeof state.file) => attempt.outcome === "Planned" ? undefined
    : attempt.outcome === "Recorded" || attempt.outcome === "Sent" ? "working" : attempt.outcome === "Confirmed" ? "done"
      : attempt.outcome === "Refused" ? (attempt.id === state.cancelled ? "cancelled" : "refused") : "unknown";
  const saveReviewed = { type: "saveReviewed", access } as const;
  const attachment = file && state.handling === "Opening" && outcome === "Confirmed"
    ? previews.read(state.file.id)
    : undefined;
  const turn = (page: number) => {
    const event = { type: "pdfPage", access, page } as const;
    return can(event) ? () => void send(event) : undefined;
  };
  const pdf = state.pdf;
  const preview: InboxAttachmentPreview | undefined = attachment?.kind !== "pdf" ? attachment : {
    kind: "pdf", digest: attachment.digest, page: pdf.page, pages: pdf.pages,
    drawing: pdf.drawing.status === "Loading" ? { kind: "loading" }
      : pdf.drawing.status === "Loaded" && attachment.page === pdf.page ? { kind: "rendered", url: attachment.url }
        : { kind: "failed", onRetry: turn(pdf.page) },
    onPrevious: turn(pdf.page - 1), onNext: turn(pdf.page + 1),
  };
  // spec/app/inbox/message.md, "Story: Stay safe with what a message carries"
  const closeAttachment = { type: "closeAttachment" } as const;
  const searching = searchOpen(list);
  const grant = mail.grant(state.account);
  const attachmentVisit = thinList !== undefined && loaded && openedAttachment(state)
    && mail.ownerConfirmed() && grant !== undefined && list.selected.account === state.account && access.grant.read
    && changes.state?.review.showing === false && file !== undefined && preview !== undefined
    && (preview.kind !== "pdf" || preview.drawing.kind === "rendered") && can(closeAttachment)
    ? JSON.stringify([thinList.visit, searching, list.revision, messageVisitOf(state, card), state.attachment, file.partId, state.file.id, state.keep.id, pdf.drawing.ticket])
    : undefined;
  const dismissAttachment = () => {
    const guard = closeGuardRef.current;
    closeGuardRef.current = undefined;
    if (guard !== undefined) void runtime.runPromiseExit(Effect.flatMap(Shown, (machine) => machine.send(closeAttachment, guard)));
    else if (can(closeAttachment)) void send(closeAttachment);
  };
  const bindAttachmentClose = (button: HTMLButtonElement | null) => {
    if (!button || !thinList || attachmentVisit === undefined) return undefined;
    return suiteScreenDestination(button, () => {
      const reader = readerRef.current;
      const pane = thinList.pane.current;
      const sheet = button.closest("[data-alpha-suite-layer='inbox-attachment'][data-state='open']");
      if (!reader?.isConnected || !pane?.isConnected || !sheet?.querySelector("[aria-label='Attachment contents']")) return undefined;
      const mailbox = runtime.runSync(List);
      const owner = mail.generation(), generation = mail.generation(state.account);
      const message = messageVisitOf(state, card);
      const sameMessage = (current: MessageView) => {
        const selected = Effect.runSync(mailbox.get());
        const held = mail.body(current.body.ticket);
        return readerRef.current === reader && reader.isConnected && thinList.pane.current === pane && pane.isConnected
          && pane.dataset.alphaSuiteReady === thinList.visit && listVisitOf(selected, owner, generation) === thinList.visit
          && mail.ownerConfirmed() && mail.generation() === owner && mail.generation(current.account) === generation
          && mail.grant(current.account) === grant && accessOf(selected, current.account).grant.read
          && held !== undefined && held === read && messageVisitOf(current, mail.card(current.message) ?? held.message) === message
          && searchOpen(selected) === searching && selected.revision === list.revision && selected.selected.query === list.selected.query;
      };
      const current = (next: MessageView) => sameMessage(next) && openedAttachment(next) && next.attachment === state.attachment
        && next.file.id === state.file.id && next.keep.id === state.keep.id && next.pdf.drawing.ticket === pdf.drawing.ticket
        && next.pdf.drawing.status === pdf.drawing.status && previews.read(next.file.id) === attachment;
      const readMessage = () => runtime.runSync(Effect.flatMap(Shown, (machine) => machine.get()));
      if (!current(readMessage())) return undefined;
      closeGuardRef.current = current;
      return (shown) => {
        const after = readMessage();
        return shown === reader && !sheet.isConnected
          && ordinaryMessage(after) && sameMessage(after) && previews.read(state.file.id) === undefined;
      };
    }, attachmentVisit);
  };
  const contents = loaded ? prepareMessage(read) : undefined;
  const link = state.link > 0 ? contents?.links.at(state.link - 1) : undefined;
  const original = read?.message;
  // spec/app/inbox/message.md, "A thread control selects an exact position from the message and thread currently shown"
  const conversation = loaded && state.thread > 1 && original
    ? runtime.runSync(ThreadPages).get({ account: state.account, generation: mail.generation(state.account), threadId: original.threadId })
    : undefined;
  const threadPage = conversation?.pages[0];
  const selectPosition = (position: number | null | undefined, paging: boolean) => {
    if (position === null || position === undefined) return undefined;
    const event = { type: "selectThreadPosition", ticket: state.body.ticket, access, thread: state.thread, position, paging, remote } as const;
    return can(event) ? () => void send(event) : undefined;
  };
  const threadRows = threadPage?.messages.flatMap(({ message }, at) => {
    if (message.id === original?.id) return [];
    const position = threadPage.offset + at;
    return [{ position, sender: senderName(message.from), date: arrived(message.receivedAt, today), snippet: decodeHtmlEntities(message.snippet), onOpen: selectPosition(position, false) }];
  });
  const from = addressOf(card?.from ?? "");
  const { replyTo, ...actions } = readerActions({ ...props, readerRef, openingRef, state, mail, read, card, visit });
  return (
    <>
      <InboxMessageScreen
        readerRef={readerRef}
        {...actions}
        subject={card?.subject || "(no subject)"}
        sender={senderName(card?.from ?? "")}
        address={from}
        to={card?.to.join(", ") ?? ""}
        cc={card?.cc.join(", ") || undefined}
        replyTo={replyTo && replyTo.toLowerCase() !== from.toLowerCase() ? replyTo : undefined}
        date={card ? arrived(card.receivedAt, today) : ""}
        fullDate={card ? arrivedFully(card.receivedAt) : undefined}
        place={Math.max(1, state.position + 1)}
        count={Math.max(state.thread, 1)}
        threadRows={threadRows}
        onOlder={threadPage ? selectPosition(conversation?.earlier.get(threadPage.offset), true) : can(earlier) ? () => void send(earlier) : undefined}
        onNewer={threadPage ? selectPosition(threadPage.nextOffset, true) : can(newer) ? () => void send(newer) : undefined}
        onClose={() => { if (can(close)) void send(close); }}
        reading={state.body.status === "Loading"}
        fault={fault}
        onFaultAction={faultAction}
        fromPhone={state.fromPhone}
        imagesHidden={!imagesLoad(state) && (contents?.formatted?.remoteImages ?? 0) > 0}
        hiddenImageCount={contents?.formatted?.remoteImages ?? 0}
        onShowImages={can({ type: "showImages" }) ? () => void send({ type: "showImages" }) : undefined}
        notice={notice ?? (state.unsupported > 0 ? "openInGmail" : undefined)}
        onNoticeAction={told === "Unconfirmed" && onRefresh ? onRefresh : undefined}
        attachments={files.map((one, at) => ({
          id: `${one.partId}:${at}`, name: one.name, size: sizeOf(one.size),
          onOpen: state.revision > 0 && canPreviewAttachment(one) ? reviewing(at + 1, "Opening") : undefined,
          onSave: state.revision > 0 && destination !== "unavailable" && !canPreviewAttachment(one) && canSaveAttachment(one) ? reviewing(at + 1, "Saving") : undefined,
          onUnsupported: !canPreviewAttachment(one) && (destination === "unavailable" || !canSaveAttachment(one)) ? unsupported(at + 1) : undefined,
          saveUnconfirmed: unsure(at + 1),
          browserDownload: destination === "download",
          picker: destination === "picker",
        }))}
        unread={unread}
        onToggleRead={loaded && marking.can(mark, "Owner") ? () => void marking.send(mark, From.owner) : undefined}
        onArchive={changing("Archive")}
        onTrash={changing("Trash")}
        onAskAlpha={can({ type: "askAlpha" }) ? () => void send({ type: "askAlpha" }) : undefined}
      >
        <div data-screen-withheld="" className="contents">
          {state.fromPhone ? <p className="whitespace-pre-wrap wrap-anywhere">{savedBody ?? "Not saved offline"}</p> : null}
          {loaded && contents ? (
            <Body text={read.bodyText} contents={contents} images={imagesLoad(state)} onReview={reviewLink} />
          ) : null}
        </div>
      </InboxMessageScreen>
      {standalone && loaded ? <StandaloneChat key={state.body.ticket} runtime={runtime} state={state} /> : null}
      <InboxLinkReview open={link !== undefined} destination={link?.url ?? ""} claimed={state.warning ? link?.label : undefined}
        onOpen={() => { if (can({ type: "openLink" })) void send({ type: "openLink" }); }}
        onClose={() => { if (can({ type: "closeLink" })) void send({ type: "closeLink" }); }} />
      <InboxAttachmentReview
        open={file !== undefined && state.attachment > 0}
        name={file?.name ?? ""}
        size={sizeOf(file?.size ?? 0)}
        handling={state.handling === "Saving" ? "save" : "open"}
        outcome={outcomeOf(state.file) ?? "review"}
        preview={preview}
        browserDownload={destination === "download"}
        picker={destination === "picker"}
        onConfirm={can({ type: "confirmAttachment", access }) ? () => void send({ type: "confirmAttachment", access }) : undefined}
        onSave={file && destination !== "unavailable" && canSaveAttachment(file) && can(saveReviewed) ? () => void send(saveReviewed) : undefined}
        saveOutcome={state.handling === "Opening" ? outcomeOf(state.keep) : undefined}
        screenPrivate={standalone}
        thinClose={attachmentVisit === undefined ? undefined : bindAttachmentClose}
        onClose={dismissAttachment}
      />
    </>
  );
}

const sizeOf = (bytes: number) => (bytes >= 1_000_000 ? `${(bytes / 1_000_000).toFixed(1)} MB` : bytes >= 1_000 ? `${Math.round(bytes / 1_000)} KB` : `${bytes} B`);

function useInboxPaneFocus({ readerOpen, split, covered }: { readerOpen: boolean; split: boolean; covered: boolean }) {
  const retainedListRef = useRef<HTMLDivElement>(null);
  const lastPaneRef = useRef<"list" | "reader">(undefined);
  const openingRowRef = useRef<number>(undefined);
  const wasReadingRef = useRef(false);
  const listPaneRef = useCallback((pane: HTMLDivElement | null) => {
    retainedListRef.current = pane;
    if (!pane || readerOpen || covered || !wasReadingRef.current) return;
    wasReadingRef.current = false;
    const focused = document.activeElement;
    if (focused !== document.body && !focused?.closest('[data-alpha-subview="inbox-detail"]')) return;
    const row = openingRowRef.current === undefined ? null : pane.querySelector<HTMLButtonElement>(`[data-inbox-row="${openingRowRef.current}"] button`);
    (row ?? pane).focus({ preventScroll: true });
  }, [covered, readerOpen]);
  const readerPaneRef = useCallback((pane: HTMLDivElement | null) => {
    if (!pane) return;
    wasReadingRef.current = true;
    const focused = document.activeElement;
    if (!split && lastPaneRef.current === "list" && (focused === document.body || focused?.closest('[data-alpha-subview="inbox-list"]'))) {
      pane.focus({ preventScroll: true });
    }
  }, [split]);
  return { lastPaneRef, openingRowRef, retainedListRef, listPaneRef, readerPaneRef };
}

type InboxFolderGuard = { readonly folder: Folder; readonly current: (current: Mailbox) => boolean };

type InboxThinInput = {
  readonly runtime: Runtime;
  readonly mail: Effect.Success<typeof Mail>;
  readonly state: Mailbox;
  readonly standaloneInbox: boolean;
  readonly launcher: boolean;
  readonly readerOpen: boolean;
  readonly covered: boolean;
  readonly selecting: boolean;
  readonly reviewShowing: boolean;
  readonly searching: boolean;
  readonly account: number;
  readonly folder: Folder;
  readonly listVisit: string | undefined;
  readonly hiddenCount: number;
  readonly canRefresh: boolean;
  readonly canLoadMore: boolean;
  readonly can: ReturnType<typeof useList>["can"];
  readonly send: ReturnType<typeof useList>["send"];
  readonly setSelection: (value: string | undefined) => void;
  readonly retainedListRef: RefObject<HTMLDivElement | null>;
};

function useInboxSearchActions({ runtime, can, send }: Pick<InboxThinInput, "runtime" | "can" | "send">) {
  type Action = Extract<Parameters<typeof send>[0], { type: "closeSearch" | "clearSearch" }>;
  const guardRef = useRef<{ readonly type: Action["type"]; readonly current: (now: Mailbox) => boolean } | undefined>(undefined);
  const dispatch = (event: Action) => {
    const guard = guardRef.current;
    guardRef.current = undefined;
    if (!can(event)) return;
    if (guard === undefined) void send(event);
    else if (guard.type === event.type) void runtime.runPromiseExit(Effect.flatMap(List, (machine) => machine.send(event, guard.current)));
  };
  return {
    searchGuardRef: guardRef,
    onCloseSearch: () => dispatch({ type: "closeSearch" }),
    onSearchChange: (text: string) => { if (text === "") dispatch({ type: "clearSearch" }); },
  };
}

function useInboxFolderActions({ runtime, can, send, setSelection }: Pick<InboxThinInput, "runtime" | "can" | "send" | "setSelection">) {
  const folderGuardRef = useRef<InboxFolderGuard | undefined>(undefined);
  const selectFolder = (name: InboxFolder) => {
    const event = { type: "chooseFolder", folder: folderOf[name] } as const;
    const guard = folderGuardRef.current;
    folderGuardRef.current = undefined;
    if (!can(event)) return;
    setSelection(undefined);
    if (guard === undefined) void send(event);
    else if (guard.folder === event.folder) void runtime.runPromiseExit(Effect.flatMap(List, (machine) => machine.send(event, guard.current)));
  };
  // spec/app/inbox/index.md, "Choosing a folder or a search reads its first page"
  const armFolder = (target: Folder, current: (now: Mailbox) => boolean) => {
    const machine = runtime.runSync(List);
    const before = runtime.runSync(machine.get());
    if (!current(before) || !can({ type: "chooseFolder", folder: target })) return undefined;
    const ticket = chooseFolder(before, target).state.list.ticket;
    folderGuardRef.current = { folder: target, current };
    return { machine, ticket };
  };
  return { selectFolder, armFolder };
}

// spec/app/inbox/message.md, "Opening a row reads the exact message chosen while its account may be read"
function messageRows(
  { runtime, mail, retainedListRef }: Pick<InboxThinInput, "runtime" | "mail" | "retainedListRef">,
  source: { readonly searchVisit: string | undefined },
  currentList: (state: Mailbox) => boolean,
) {
  return (letter: Letter, position: number, opening: Extract<Showing, { type: "open" }>, open: RowActions["open"]) => {
    if (position >= 999_999_999) return undefined;
    let approved: Parameters<RowActions["open"]>[0];
    const bind: RefCallback<HTMLButtonElement> = (button) => {
      if (!button) return;
      return suiteScreenDestination(button, () => {
        const pane = retainedListRef.current;
        const rows = button.closest("ul[aria-label='Email messages']");
        if (!pane || !rows) return undefined;
        const reader = runtime.runSync(Shown);
        const list = runtime.runSync(List);
        const before = runtime.runSync(reader.get());
        const current = (message: MessageView) => {
          const now = runtime.runSync(list.get());
          if (message !== before || message.message !== 0 || !currentList(now)
            || pane !== retainedListRef.current || pane.inert || !pane.contains(rows)
            || pane.dataset.inboxSearchVisit !== source.searchVisit || button.disabled || isScreenTargetProtected(button) || !screenFullyVisible(button)) return false;
          const shown = mail.shown(now);
          return shown[position] === letter && listedMessageNodes(rows, shown)?.[position]?.contains(button) === true;
        };
        if (!current(before)) return undefined;
        const ticket = readMessage(before, opening.access, opening.account, letter.message, opening.remote).state.body.ticket;
        approved = current;
        return (anchor) => {
          const after = runtime.runSync(reader.get());
          const selected = runtime.runSync(list.get());
          return pane === retainedListRef.current && !pane.hasAttribute("data-alpha-suite-layer") && pane.parentElement?.contains(anchor) === true
            && anchor.closest("[data-alpha-subview='inbox-detail']") !== null
            && currentList(selected) && after.account === opening.account && after.message === letter.message && ordinaryMessage(after)
            && after.body.ticket === ticket && after.body.status === "Loaded" && mail.body(ticket)?.message.id === letter.card.id;
        };
      }, source, "read");
    };
    return {
      thinOpen: { label: `Open email in position ${position + 1}`, bind },
      onOpen: () => {
        const guard = approved;
        approved = undefined;
        open(guard);
      },
    };
  };
}

function useInboxThinBindings({
  runtime, mail, state, standaloneInbox, launcher, readerOpen, covered, selecting, reviewShowing,
  searching, account, folder, listVisit, hiddenCount, canRefresh, canLoadMore, can, send, setSelection, retainedListRef,
}: InboxThinInput) {
  const refreshGuardRef = useRef<((current: Mailbox) => boolean) | undefined>(undefined);
  const pagingGuardRef = useRef<((current: Mailbox) => boolean) | undefined>(undefined);
  const { selectFolder, armFolder } = useInboxFolderActions({ runtime, can, send, setSelection });
  const { searchGuardRef, onCloseSearch, onSearchChange } = useInboxSearchActions({ runtime, can, send });
  const refreshEvent = { type: "refresh" } as const;
  const nextPage = { type: "loadMore" } as const;
  const refresh = canRefresh ? () => {
    const guard = refreshGuardRef.current;
    refreshGuardRef.current = undefined;
    if (guard === undefined) void send(refreshEvent);
    else void runtime.runPromiseExit(Effect.flatMap(List, (machine) => machine.send(refreshEvent, guard)));
  } : undefined;
  const requestNextPage = () => {
    const guard = pagingGuardRef.current;
    pagingGuardRef.current = undefined;
    if (guard !== undefined) void runtime.runPromiseExit(Effect.flatMap(List, (machine) => machine.send(nextPage, guard)));
    else if (canLoadMore) void send(nextPage);
  };
  const openSearch = { type: "openSearch" } as const;
  const closeSearch = { type: "closeSearch" } as const;
  const owner = mail.generation(), generation = mail.generation(account), grant = mail.grant(account);
  const ownsFolder = (current: Mailbox, currentFolder: Folder) => grant !== undefined && mail.ownerConfirmed()
    && mail.generation() === owner && mail.generation(account) === generation && mail.grant(account) === grant
    && current.selected.account === account && current.selected.folder === currentFolder;
  const submitted = state.selected.query !== "";
  const searchVisit = standaloneInbox && !launcher && !readerOpen && !covered && !selecting && !reviewShowing
    && searchReady(state) && can(searching ? closeSearch : openSearch)
    ? listVisitOf(state, owner, generation) : undefined;
  const searchSource = useMemo(() => ({ searchVisit, grant, revision: state.revision }), [searchVisit, grant, state.revision]);
  const searchIsCurrent = (open: boolean, current = runtime.runSync(Effect.flatMap(List, (machine) => machine.get()))) =>
    searchVisit !== undefined && ownsFolder(current, folder) && searchReady(current) && searchOpen(current) === open
      && current.selected.query === state.selected.query && current.revision === state.revision
      && listVisitOf(current, owner, generation) === searchVisit;
  const searchInput = "input[type='search'][data-alpha-suite-control]";
  const bindMessage = searchVisit && grant && hiddenCount === 0 && freshPage(state)
    ? messageRows({ runtime, mail, retainedListRef }, searchSource, (now) => searchIsCurrent(searching, now) && freshPage(now)) : undefined;
  const bindSearchVisit: RefCallback<HTMLButtonElement> = (button) => {
    if (button === null || searchVisit === undefined) return;
    return suiteScreenDestination(button, () => {
      const pane = retainedListRef.current;
      if (!pane) return undefined;
      const machine = runtime.runSync(List);
      const before = runtime.runSync(machine.get());
      const current = (now: Mailbox) => retainedListRef.current === pane && !pane.inert && pane.contains(button) && !button.disabled
        && pane.dataset.inboxSearchVisit === searchVisit && searchIsCurrent(searching, now);
      if (!current(before)) return undefined;
      const departed = searching ? pane.querySelector(searchInput) : button;
      if (departed === null) return undefined;
      if (submitted) {
        const ticket = leaveSearch(before).state.list.ticket;
        searchGuardRef.current = { type: "closeSearch", current };
        return (anchor) => anchor === pane && retainedListRef.current === pane && !pane.inert && !departed.isConnected
          && firstPageShown(pane, runtime.runSync(machine.get()), folder, ticket);
      }
      return (anchor) => retainedListRef.current === pane && pane.dataset.inboxSearchVisit === searchVisit
        && !pane.inert && !departed.isConnected && searchIsCurrent(!searching)
        && (searching ? anchor === pane && anchor.querySelector("button[data-alpha-suite-control='inbox-search']") !== null
          : anchor.parentElement === pane && anchor.querySelector(searchInput) !== null);
    }, searchSource, submitted ? "read" : undefined);
  };
  const bindSearchForm: RefCallback<HTMLDivElement> = (form) => {
    const input = form?.querySelector<HTMLInputElement>(searchInput);
    if (!input || !form) return;
    const current = () => form.parentElement === retainedListRef.current && input.isConnected && searchIsCurrent(true);
    const releaseVisit = bindScreenControlVisit(input, searchSource);
    const releaseFill = bindScreenFill(input, (value) => current() && (!submitted || value !== "") ? {
      apply: () => { fillElement(input, value); },
      confirmed: () => current() && input.value === value,
    } : undefined);
    return () => { releaseFill(); releaseVisit(); };
  };
  const bindSearchClear: RefCallback<HTMLButtonElement> = (button) => {
    if (!button || searchVisit === undefined) return;
    return suiteScreenDestination(button, () => {
      const screen = button.closest("[data-alpha-suite-layer='inbox-search']");
      const pane = retainedListRef.current;
      const form = button.closest("form");
      const input = form?.querySelector<HTMLInputElement>(searchInput);
      const revision = Number(input?.dataset.alphaDraftRevision);
      if (!screen || !pane || !form || !input?.value || !Number.isSafeInteger(revision)) return undefined;
      const mounted = () => retainedListRef.current === pane && !pane.inert && screen.parentElement === pane && screen.contains(form)
        && input.isConnected && form.contains(input) && form.contains(button) && !input.disabled && !button.disabled;
      const current = (now: Mailbox) => mounted() && pane.dataset.inboxSearchVisit === searchVisit && searchIsCurrent(true, now);
      const machine = runtime.runSync(List);
      const before = runtime.runSync(machine.get());
      if (!current(before)) return undefined;
      const cleared = (anchor: Element) => anchor === screen && mounted() && input.value === ""
        && input.dataset.alphaDraftRevision === String(revision + 1) && !button.hasAttribute("data-alpha-suite-control");
      if (!submitted) return (anchor) => cleared(anchor) && current(runtime.runSync(machine.get()));
      const ticket = clearSearch(before).state.list.ticket;
      searchGuardRef.current = { type: "clearSearch", current };
      return (anchor) => {
        const after = runtime.runSync(machine.get());
        return cleared(anchor) && ownsFolder(after, folder) && searchReady(after) && freshPage(after)
          && searchOpen(after) && after.selected.query === "" && pane.dataset.inboxSearchVisit === listVisitOf(after, owner, generation)
          && firstPageDrawn(pane, after, ticket);
      };
    }, searchSource, submitted ? "read" : undefined);
  };
  const ordinaryFolderVisit = !launcher && !readerOpen && !covered && !selecting && !reviewShowing
    && hiddenCount === 0 ? listVisit : undefined;
  const folderReadVisit = freshFolderReady(state) ? ordinaryFolderVisit : undefined;
  const failedListVisit = canRefresh && retryableFolder(state) ? ordinaryFolderVisit : undefined;
  const ownedFolder = (current: Mailbox, currentFolder: Folder) => ownsFolder(current, currentFolder) && freshFolderReady(current);
  const firstPageDrawn = (pane: HTMLElement, current: Mailbox, ticket: number) => {
    if (current.list.ticket !== ticket || current.pages !== 1) return false;
    const list = pane.querySelector("ul[aria-label='Email messages']");
    if (!list) return current.total === 0 && pane.querySelector("[data-inbox-empty]") !== null;
    if (current.total === 0 && (current.selected.folder !== "DraftsFolder" || !list.querySelector("[data-inbox-row^='shelf:']"))) return false;
    return listedMessageNodes(list, mail.shown(current), current.selected.folder === "DraftsFolder")?.length === current.total;
  };
  const firstPageShown = (pane: HTMLElement, current: Mailbox, target: Folder, ticket: number) => ownedFolder(current, target)
    && pane.dataset.alphaSuiteReady === listVisitOf(current, owner, generation) && firstPageDrawn(pane, current, ticket);
  const armRefresh = (current: (now: Mailbox) => boolean) => {
    const machine = runtime.runSync(List);
    const before = runtime.runSync(machine.get());
    if (!current(before)) return undefined;
    const ticket = readFirstPage(before).state.list.ticket;
    refreshGuardRef.current = current;
    return { machine, ticket };
  };
  const bindListRetry: RefCallback<HTMLButtonElement> = (button) => {
    if (!button || failedListVisit === undefined) return;
    return suiteScreenDestination(button, () => {
      const pane = retainedListRef.current;
      const notice = button.closest("[data-inbox-list-error]");
      if (!pane || !notice || !pane.contains(notice)) return undefined;
      const armed = armRefresh((now) => retainedListRef.current === pane && !pane.inert && pane.contains(button)
        && pane.dataset.alphaSuiteReady === failedListVisit && ownsFolder(now, folder) && retryableFolder(now)
        && listVisitOf(now, owner, generation) === failedListVisit && now.revision === state.revision);
      if (!armed) return undefined;
      return (anchor) => anchor === pane && retainedListRef.current === pane && !pane.inert
        && (!notice.isConnected || !notice.hasAttribute("data-inbox-list-error"))
        && firstPageShown(pane, runtime.runSync(armed.machine.get()), folder, armed.ticket);
    }, failedListVisit, "read");
  };
  const optionsVisit = folderReadVisit !== undefined && canRefresh ? JSON.stringify([folderReadVisit, state.revision]) : undefined;
  const optionsCurrent = (pane: HTMLElement, trigger: HTMLButtonElement, current: Mailbox) => retainedListRef.current === pane && !pane.inert
    && pane.contains(trigger) && ownedFolder(current, folder) && listVisitOf(current, owner, generation) === folderReadVisit && current.revision === state.revision;
  const bindOptions: RefCallback<HTMLButtonElement> = (button) => {
    if (!button || optionsVisit === undefined) return;
    return suiteScreenDestination(button, () => {
      const pane = retainedListRef.current;
      const machine = runtime.runSync(List);
      if (!pane || button.getAttribute("aria-expanded") !== "false" || !optionsCurrent(pane, button, runtime.runSync(machine.get()))) return undefined;
      return (anchor) => anchor === inboxOptionsOf(button) && optionsCurrent(pane, button, runtime.runSync(machine.get()));
    }, optionsVisit);
  };
  const bindRefresh: RefCallback<HTMLDivElement> = (item) => {
    if (!item || optionsVisit === undefined) return;
    return suiteScreenDestination(item, () => {
      const pane = retainedListRef.current;
      const button = pane?.querySelector<HTMLButtonElement>("button[aria-label='Mail options']");
      const menu = button && inboxOptionsOf(button);
      if (!pane || !button || !menu?.contains(item)) return undefined;
      const armed = armRefresh((now) => optionsCurrent(pane, button, now));
      if (!armed) return undefined;
      return (anchor) => anchor === pane && retainedListRef.current === pane && !pane.inert && pane.contains(button)
        && !menu.isConnected && button.getAttribute("aria-expanded") === "false"
        && firstPageShown(pane, runtime.runSync(armed.machine.get()), folder, armed.ticket);
    }, optionsVisit, "read");
  };
  const pagingVisit = folderReadVisit !== undefined && canLoadMore ? JSON.stringify([folderReadVisit, state.cursor, state.revision]) : undefined;
  const bindNextPage: RefCallback<HTMLButtonElement> = (button) => {
    if (!button || pagingVisit === undefined) return;
    return suiteScreenDestination(button, () => {
      const pane = retainedListRef.current;
      const viewport = pane?.querySelector("ul[aria-label='Email messages']");
      if (!pane?.contains(button) || !viewport || pane.inert || pane.dataset.alphaSuiteReady !== listVisit) return undefined;
      const machine = runtime.runSync(List);
      const before = runtime.runSync(machine.get());
      const sameFolder = (current: Mailbox) => retainedListRef.current === pane && !pane.inert && viewport.isConnected && pane.contains(viewport)
        && ownedFolder(current, folder);
      const original = listedMessageNodes(viewport, mail.shown(before));
      const current = (now: Mailbox) => sameFolder(now) && pane.contains(button) && !button.disabled
        && listVisitOf(now, owner, generation) === listVisit && now.cursor === state.cursor && now.revision === state.revision;
      if (!original || original.length === 0 || !current(before)) return undefined;
      const ticket = loadMore(before).state.list.ticket;
      pagingGuardRef.current = current;
      return (anchor) => {
        const after = runtime.runSync(machine.get());
        if (anchor !== pane || !sameFolder(after) || after.list.ticket !== ticket || !after.spent.includes(before.cursor)
          || after.pages !== before.pages + 1 || after.revision !== before.revision + 1 || after.total <= before.total
          || pane.dataset.alphaSuiteReady !== listVisitOf(after, owner, generation)) return false;
        const rows = listedMessageNodes(viewport, mail.shown(after));
        return rows !== undefined && rows.length > original.length && original.every((row) => rows.includes(row));
      };
    }, pagingVisit, "read");
  };
  const bindMenuFolder = (name: InboxFolder): RefCallback<HTMLDivElement> => (item) => {
    if (!item) return;
    const target = folderOf[name];
    const visit = listVisitOf(state, owner, generation);
    return suiteScreenDestination(item, () => {
      const pane = retainedListRef.current;
      const trigger = pane?.querySelector<HTMLButtonElement>("button[data-alpha-suite-control='inbox-folders']");
      const menu = item.closest("[data-alpha-suite-layer='inbox-folders'][data-state='open']");
      if (!pane || !trigger || !menu?.id || trigger.getAttribute("aria-controls") !== menu.id
        || trigger.getAttribute("aria-expanded") !== "true" || item.getAttribute("aria-checked") !== "false") return undefined;
      const mounted = () => retainedListRef.current === pane && !pane.inert && pane.contains(trigger);
      const current = (now: Mailbox) => mounted() && ownsFolder(now, folder) && !searchOpen(now)
        && now.revision === state.revision && listVisitOf(now, owner, generation) === visit;
      const armed = armFolder(target, current);
      if (!armed) return undefined;
      return (anchor) => {
        const after = runtime.runSync(armed.machine.get());
        return anchor === pane && mounted() && !menu.isConnected && trigger.getAttribute("aria-expanded") === "false"
          && ownsFolder(after, target) && !searchOpen(after) && after.list.status === "Loaded" && !after.saved && freshPage(after)
          && pane.dataset.alphaSuiteReady === listVisitOf(after, owner, generation) && firstPageDrawn(pane, after, armed.ticket);
      };
    }, JSON.stringify([visit, state.revision, target]), "read");
  };
  const bindFolder = (name: InboxFolder): RefCallback<HTMLButtonElement> | undefined => {
    const target = folderOf[name];
    if (folderReadVisit === undefined || !can({ type: "chooseFolder", folder: target })) return undefined;
    return (button) => {
      if (!button) return;
      return suiteScreenDestination(button, () => {
        const pane = retainedListRef.current;
        if (!pane?.contains(button) || pane.inert || pane.dataset.alphaSuiteReady !== folderReadVisit) return undefined;
        const mounted = () => retainedListRef.current === pane && !pane.inert && pane.contains(button) && !button.disabled;
        const current = (now: Mailbox) => mounted() && button.getAttribute("aria-pressed") === "false" && ownedFolder(now, folder)
          && listVisitOf(now, owner, generation) === folderReadVisit && now.revision === state.revision;
        const armed = armFolder(target, current);
        if (!armed) return undefined;
        return (anchor) => anchor === pane && mounted() && button.getAttribute("aria-pressed") === "true"
          && firstPageShown(pane, runtime.runSync(armed.machine.get()), target, armed.ticket);
      }, JSON.stringify([folderReadVisit, state.revision, target]), "read");
    };
  };
  return {
    refresh, requestNextPage, selectFolder,
    searchVisit, onCloseSearch, onSearchChange, bindSearchVisit, bindSearchForm, bindSearchClear, bindMessage,
    folderReadVisit, failedListVisit, bindListRetry, optionsVisit, bindOptions, bindRefresh,
    pagingVisit, bindNextPage, bindFolder, bindMenuFolder,
  };
}

/**
 * Inbox: the list of the account, folder and search chosen, saved on the phone while Gmail cannot be reached, and the
 * message opened from it, with the review and Undo of a change. Each control is offered exactly when its machine takes
 * its event.
 * @model spec/app/inbox/index.md
 */
export function Inbox({ runtime, alpha }: InboxProps & { alpha: Alpha }) {
  const standaloneInbox = use(StandaloneView) === "Inbox";
  const { state, cause, can, send } = useList(runtime);
  const message = useMessage(runtime);
  const changes = useTimed(runtime, useChanges);
  const drafts = useDrafts(runtime, whole, besideTheLetter);
  const shell = useShell(runtime, shellOf, shallow).state;
  const canvas = useCanvas(runtime, canvasOf, shallow).state;
  const standalone = useStandaloneAppSurface();
  // spec/app/shell/index.md, "On the launcher the first page of Settings and of Workflows draws no Back, and Android's Back still leaves it": Inbox draws Back only off the launcher.
  const firstPageBack = !standalone && shell && (canvas.launcher ? shell.launcherBack : shell.back) ? () => void alpha.back() : undefined;
  const remote = useRemote(runtime);
  const [selection, setSelection] = useState<string>();
  const [unopenedDraft, setUnopenedDraft] = useState<number>();
  const composingNow = drafts.state?.open === true;
  const openMessage = message.state?.account === state?.selected.account ? message.state?.message ?? 0 : 0;
  const readerOpen = !composingNow && openMessage !== 0;
  const split = readerOpen && canvas.split;
  const covered = composingNow || (readerOpen && !split);
  const { lastPaneRef, openingRowRef, retainedListRef, listPaneRef, readerPaneRef } = useInboxPaneFocus({ readerOpen, split, covered });
  const actionsFor = useRowActions({ runtime, remote, openingRowRef, onUnopened: setUnopenedDraft, list: { can, send }, shown: message, changes });
  const shownLetters = state === undefined ? noLetters : runtime.runSync(Mail).shown(state);
  const rowActions = useMemo(() => new Map(shownLetters.map((letter) => [letter, actionsFor(letter)] as const)), [shownLetters, actionsFor]);
  if (cause) return <Alert variant="destructive" className="m-4">Couldn't open Inbox</Alert>;
  if (!state || !message.state || !drafts.state) return null;
  const mail = runtime.runSync(Mail);
  const retryAccess = can({ type: "checkAccess" })
    ? () => void runtime.runPromise(Effect.flatMap(MailSignIn, (access) => access.retry()))
    : undefined;
  if (state.signedIn && !mail.ownerConfirmed()) {
    const waiting = state.accounts.status !== "Failed";
    return <InboxListScreen folder="incoming" rows={[]} search="" onSearchChange={() => undefined} loading={waiting}
      state={waiting ? undefined : "failed"} onStateAction={retryAccess}
      onBack={firstPageBack} />;
  }
  return <InboxReady runtime={runtime} alpha={alpha} state={state} can={can} send={send} message={message} changes={changes}
    drafts={drafts} draftsState={drafts.state} shell={shell} canvas={canvas} mail={mail} firstPageBack={firstPageBack}
    retryAccess={retryAccess} standaloneInbox={standaloneInbox} remote={remote} selection={selection} setSelection={setSelection}
    unopenedDraft={unopenedDraft} openMessage={openMessage} readerOpen={readerOpen} split={split} covered={covered}
    composingNow={composingNow} lastPaneRef={lastPaneRef} retainedListRef={retainedListRef} listPaneRef={listPaneRef}
    readerPaneRef={readerPaneRef} shownLetters={shownLetters} rowActions={rowActions} actionsFor={actionsFor} />;
}

function InboxReady({
  runtime, alpha, state, can, send, message, changes, drafts, draftsState, shell, canvas, mail, firstPageBack, retryAccess,
  standaloneInbox, remote, selection, setSelection, unopenedDraft, openMessage, readerOpen, split, covered, composingNow,
  lastPaneRef, retainedListRef, listPaneRef, readerPaneRef, shownLetters, rowActions, actionsFor,
}: InboxProps & {
  readonly alpha: Alpha;
  readonly state: Mailbox;
  readonly can: ReturnType<typeof useList>["can"];
  readonly send: ReturnType<typeof useList>["send"];
  readonly message: ReturnType<typeof useMessage>;
  readonly changes: ReturnType<typeof useChanges>;
  readonly drafts: ReturnType<typeof useDrafts>;
  readonly draftsState: Composer;
  readonly shell: ReturnType<typeof shellOf>;
  readonly canvas: ReturnType<typeof canvasOf>;
  readonly mail: Effect.Success<typeof Mail>;
  readonly firstPageBack: (() => void) | undefined;
  readonly retryAccess: (() => void) | undefined;
  readonly standaloneInbox: boolean;
  readonly remote: boolean;
  readonly selection: string | undefined;
  readonly setSelection: (value: string | undefined) => void;
  readonly unopenedDraft: number | undefined;
  readonly openMessage: number;
  readonly readerOpen: boolean;
  readonly split: boolean;
  readonly covered: boolean;
  readonly composingNow: boolean;
  readonly lastPaneRef: RefObject<"list" | "reader" | undefined>;
  readonly retainedListRef: RefObject<HTMLDivElement | null>;
  readonly listPaneRef: RefCallback<HTMLDivElement>;
  readonly readerPaneRef: RefCallback<HTMLDivElement>;
  readonly shownLetters: ReadonlyArray<Letter>;
  readonly rowActions: ReadonlyMap<Letter, ReturnType<ReturnType<typeof useRowActions>>>;
  readonly actionsFor: ReturnType<typeof useRowActions>;
}) {
  // spec/app/inbox/drafts.md, "A new message, a reply, a reply to all or a forward begins as [one draft](./letter.md) says; a reply to a message with no usable address is refused and the owner told"
  const onBegin = (beginning: Beginning) => {
    const event = { type: "compose", kind: beginning.kind, account: beginning.account, others: 0, files: 0, mib: 0 } as const;
    return beginning.account !== 0 && drafts.can({ ...event, replyTo: false, addressable: true, forwardable: false, policy: { files: 0, mib: 0 } }, "Owner")
      ? () => runtime.runPromise(begin(beginning)) : undefined;
  };
  const cards = (number: number) => mail.card(number);
  const canRefresh = can({ type: "refresh" });
  const route = shell?.route;
  const signIn = route === undefined ? undefined : () => void runtime.runPromise(Effect.flatMap(MailSignIn, (access) => access.signIn(() => alpha.runtime.runFork(openInboxAccount(route)))));
  const connectGmail = route === undefined ? undefined : () => void runtime.runPromise(Effect.flatMap(MailSignIn, (access) => access.consent({ kind: "Connect", route }, gmailAuthorizationWindow())));
  const addGoogleAccount = route === undefined || !state.signedIn || state.failure === "LeaseNeeded" || state.accounts.status !== "Loaded" || state.connected.length === 0 ? undefined : () => void runtime.runPromise(Effect.flatMap(MailSignIn, (access) => access.consent({ kind: "AddAccount", route }, gmailAuthorizationWindow())));
  const reconnect = state.failure === "Revoked" ? connectGmail : signIn;
  const hidden = new Set(changes.state ? aside(changes.state) : []);
  const letters = shownLetters.filter(({ message: number }) => !hidden.has(number));
  const { account, folder, query } = state.selected;
  const draftsFolder = folder === "DraftsFolder";
  const shelf = draftsState.shelfSelection;
  const selectingDrafts = draftsFolder && shelf.account === account && readable(state);
  const compose = selectingDrafts ? undefined : onBegin({ kind: "Fresh", account });
  const startDrafts = { type: "startShelfSelection", account } as const;
  const finishDrafts = { type: "endShelfSelection" } as const;
  const reviewDrafts = { type: "reviewShelfDiscard" } as const;
  const deleteDrafts = { type: "discardShelfSelection" } as const;
  const folderKey = `${account}/${folder}`;
  const searching = searchOpen(state); // spec/app/inbox/index.md, "Back from a search shows its folder without the search, before Back leaves Inbox"
  const selecting = !draftsFolder && selection === folderKey && !searching && readable(state) && !state.saved && state.pages > 0;
  const listVisit = standaloneInbox && !draftsFolder && account !== 0
    ? listVisitOf(state, mail.generation(), mail.generation(account)) : undefined;
  const chosenMessages = new Set(state.chosen);
  const today = new Date(runtime.runSync(Effect.flatMap(Time, (time) => time.latest()))).toDateString();
  const editable = draftsFolder && !selectingDrafts && !state.saved && readable(state);
  const swipeable = !selecting && !draftsFolder && folder !== "Archived" && folder !== "Trashed";
  const row = (letter: Letter, position: number): InboxListRow => {
    const { message: number, card, draftId } = letter;
    const actions = rowActions.get(letter) ?? actionsFor(letter);
    const chosen = chosenMessages.has(number);
    const toggle = chosen ? ({ type: "unchoose", message: number } as const) : ({ type: "choose", message: number } as const);
    const archivable = swipeable && can({ type: "swipe", message: number }) && changes.can(changeOf(state, "Archive", [number], revisionOf(card)), "Owner");
    const starred = !draftsFolder && card.labels.includes("STARRED");
    const starrable = !selecting && !draftsFolder && changes.can(changeOf(state, starred ? "Unstar" : "Star", [number], revisionOf(card)), "Owner");
    const opening = !draftsFolder && openingOf(state, number, remote, message.can);
    const thin = opening && opening.type === "open" && bindMessage?.(letter, position, opening, actions.open);
    return {
      id: String(number),
      sender: draftsFolder ? (card.to.length ? `Draft to ${card.to.join(", ")}` : "Draft (no recipients)")
        : folder === "Sent" ? `To: ${card.to.length ? card.to.join(", ") : "(no recipients)"}` : senderName(card.from),
      senderAddress: draftsFolder ? undefined : folder === "Sent" ? card.to[0] : card.from,
      initial: draftsFolder ? "D" : folder === "Sent" ? (card.to[0] ?? "?").slice(0, 1).toUpperCase() : undefined,
      subject: card.subject || "(no subject)", snippet: decodeHtmlEntities(card.snippet),
      time: arrived(card.receivedAt, today), unread: card.isUnread, starred, attachment: showsAttachment(card.hasAttachments === true), chosen, selecting, current: openMessage === number,
      onOpen: editable && draftId !== undefined ? actions.edit : opening ? actions.open : undefined,
      ...thin,
      onChosenChange: selecting && can(toggle) ? actions.choose : undefined,
      onSwipe: archivable ? actions.swipe : undefined,
      onToggleStar: starrable ? (starred ? actions.unstar : actions.star) : undefined,
    };
  };
  const chosenChange = (kind: Change) => {
    const event = changeOf(state, kind, [...state.chosen], revisionOf(cards(state.chosen[0] ?? 0)));
    return changes.can(event, "Owner") ? () => void changes.send(event, From.owner) : undefined;
  };
  const kind = letters.length === 0 ? emptyOf(state) : undefined;
  const asksSignIn = kind === "signedOut" || kind === "leaseNeeded";
  // spec/app/inbox/index.md, "Select all chooses every message the list shows, in one change"
  const chooseAll = { type: "chooseAll", shown: letters.map((letter) => letter.message) } as const;
  const canSearch = !draftsFolder && readable(state) && searchableIn(folder, state);
  const canOpenSearch = canSearch || (asksSignIn && signIn !== undefined);
  const openSearch = { type: "openSearch" } as const;
  const nextPage = { type: "loadMore" } as const;
  const canLoadMore = can(nextPage);
  const {
    refresh, requestNextPage, selectFolder, searchVisit, onCloseSearch, onSearchChange, bindSearchVisit, bindSearchForm, bindSearchClear, bindMessage,
    folderReadVisit, failedListVisit, bindListRetry, optionsVisit, bindOptions, bindRefresh, pagingVisit, bindNextPage, bindFolder, bindMenuFolder,
  } = useInboxThinBindings({
    runtime, mail, state, standaloneInbox, launcher: canvas.launcher, readerOpen, covered, selecting,
    reviewShowing: changes.state?.review.showing !== false, searching, account, folder, listVisit,
    hiddenCount: hidden.size, canRefresh, canLoadMore, can, send, setSelection, retainedListRef,
  });
  const retryList = canRefresh ? refresh : retryAccess;
  const clearSelection = () => { for (const message of chosenMessages) void send({ type: "unchoose", message }); };
  const finishSelection = () => { setSelection(undefined); clearSelection(); };
  const accounts = state.connected.map((linked) => ({ id: String(linked.account), email: mail.email(linked.account), grant: linked.grant }));
  const chooseAccount = (id: string) => {
    const event = { type: "chooseAccount", account: Number(id) } as const;
    if (can(event)) { setSelection(undefined); void send(event); }
  };
  // spec/app/inbox/shelf.md, "Story: Keep drafts set aside"
  const composing = draftsState;
  const localIds = composing.shelf.shelved.filter((id) => held(composing.shelf, id).account === account);
  const shelfPicks: ShelfPick[] = localIds.filter((id) => deletableShelfDraft(composing, account, id))
    .map((id) => ({ draft: id, revision: held(composing.shelf, id).revision }));
  const chooseLocal = { type: "pickAllShelfDrafts", picks: shelfPicks } as const;
  const clearLocal = { type: "pickAllShelfDrafts" as const, picks: [] };
  const allLocalChosen = shelfPicks.every(({ draft, revision }) => shelf.picks.some((pick) => pick.draft === draft && pick.revision === revision));
  const localLetters = runtime.runSync(Letters);
  const shelved: InboxListRow[] = localIds.map((id) => {
    const words = localLetters.words(id);
    const resume = { type: "resume", draft: id } as const;
    const pick = { type: "pickShelfDraft", draft: id } as const;
    return {
      id: `shelf:${id}`, sender: "Draft", initial: "D", subject: words.subject || "(No subject)", snippet: words.text.slice(0, 160), time: "Draft",
      selecting: selectingDrafts,
      chosen: shelf.picks.some(({ draft }) => draft === id),
      onChosenChange: selectingDrafts && drafts.can(pick, "Owner") ? () => void drafts.send(pick, From.owner) : undefined,
      onOpen: !selectingDrafts && drafts.can(resume, "Owner") ? () => void drafts.send(resume, From.owner) : undefined,
    };
  });
  const mustChoose = state.accounts.status === "Loaded" && account === 0 && state.connected.length > 0;
  const rows = draftsFolder ? [...shelved, ...letters.map(row)] : letters.map(row);
  const notice = asksSignIn && rows.length === 0 ? undefined : noticeOf(state);
  const loadingList = state.list.status === "Loading" && !state.further;
  const describeSignedOut = standaloneInbox && kind === "signedOut" && !searching && !readerOpen && !covered
    && account === 0 && accounts.length === 0 && rows.length === 0 && !loadingList;
  const describeSavedList = listVisit !== undefined && !readerOpen && !covered && changes.state?.review.showing === false
    && state.saved && state.accounts.status === "Failed" && state.failure === "Fine" && !readable(state) && rows.length > 0;
  const listLayer = searching || readerOpen ? undefined : describeSignedOut ? "inbox-signed-out" : failedListVisit === undefined ? "inbox-list" : "inbox-list-unreachable";
  return (
    <div className="flex h-full min-h-0 min-w-0 flex-col">
      <div className="flex min-h-0 min-w-0 flex-1">
        <div ref={listPaneRef} data-alpha-subview="inbox-list" data-alpha-suite-layer={listLayer} data-alpha-suite-ready={standaloneInbox && draftsFolder ? listVisitOf(state, mail.generation(), mail.generation(account)) : listVisit}
          data-inbox-search-visit={searchVisit}
          data-alpha-suite-describe={describeSignedOut || describeSavedList ? "" : undefined} tabIndex={-1} inert={covered}
          onFocusCapture={() => { lastPaneRef.current = "list"; }}
          className={covered ? "hidden" : split ? "h-full w-[clamp(300px,36%,400px)] shrink-0 border-r border-border" : "min-h-0 min-w-0 flex-1"}>
        <InboxListScreen
          onBack={firstPageBack} launcher={canvas.launcher}
          account={account === 0 ? undefined : mail.email(account)}
          folder={folderNames[folder]}
          unavailable={!state.searchable}
          onChooseFolder={readable(state) ? selectFolder : undefined}
          thinChooseFolder={folderReadVisit === undefined ? undefined : bindFolder}
          thinMenuChoice={standaloneInbox ? bindMenuFolder : undefined}
          searching={searching} search={query}
          onOpenSearch={canOpenSearch && can(openSearch) ? () => {
            finishSelection();
            void send(openSearch);
          } : undefined}
          onCloseSearch={onCloseSearch}
          thinSearch={searchVisit === undefined ? undefined : searching ? { to: "inbox-list", navigate: bindSearchVisit, form: bindSearchForm, clear: bindSearchClear }
            : { to: "inbox-search", navigate: bindSearchVisit }}
          onSearchChange={onSearchChange}
          onSearch={canSearch ? (text) => {
            const event = { type: "search", query: text } as const;
            if (can(event)) void send(event);
          } : asksSignIn && signIn ? (text) => {
            if (text !== "") signIn();
          } : undefined}
          notice={notice}
          onNoticeAction={notice === "reconnect" || notice === "leaseNeeded" ? reconnect : retryList}
          thinRetry={failedListVisit === undefined ? undefined : bindListRetry}
          state={mustChoose ? undefined : kind}
          onStateAction={kind === "offline" || kind === "failed" ? retryList : asksSignIn ? signIn : connectGmail}
          chosen={draftsFolder ? shelf.picks.length : state.chosen.length}
          onStartSelection={draftsFolder
            ? !state.saved && readable(state) && drafts.can(startDrafts, "Owner") ? () => void drafts.send(startDrafts, From.owner) : undefined
            : !selecting && can(chooseAll) ? () => setSelection(folderKey) : undefined}
          onFinishSelection={selectingDrafts ? () => void drafts.send(finishDrafts, From.owner) : selecting || chosenMessages.size > 0 ? finishSelection : undefined}
          onClearSelection={selectingDrafts
            ? shelf.picks.length > 0 && drafts.can(clearLocal, "Owner") ? () => void drafts.send(clearLocal, From.owner) : undefined
            : selecting && chosenMessages.size > 0 ? clearSelection : undefined}
          onChooseAll={draftsFolder
            ? selectingDrafts && !allLocalChosen && drafts.can(chooseLocal, "Owner") ? () => void drafts.send(chooseLocal, From.owner) : undefined
            : can(chooseAll) ? () => void send(chooseAll) : undefined}
          onDeleteDrafts={selectingDrafts && drafts.can(reviewDrafts, "Owner") ? () => void drafts.send(reviewDrafts, From.owner) : undefined}
          onArchive={state.selected.folder === "Archived" ? undefined : chosenChange("Archive")}
          onTrash={state.selected.folder === "Trashed" ? undefined : chosenChange("Trash")}
          onRestore={state.selected.folder === "Archived" ? chosenChange("Unarchive") : state.selected.folder === "Trashed" ? chosenChange("Untrash") : undefined}
          labelChanges={accessOf(state, account).grant.modify}
          onStar={chosenChange(state.selected.folder === "Starred" ? "Unstar" : "Star")}
          onMarkRead={chosenChange("MarkRead")}
          onMarkUnread={chosenChange("MarkUnread")}
          onRefresh={refresh}
          thinOptions={optionsVisit === undefined ? undefined : { open: bindOptions, refresh: bindRefresh }}
          onCompose={compose ? () => void compose() : undefined}
          composeLayer={readable(state) && !readerOpen && !selecting && !selectingDrafts ? inboxComposeLayer : undefined}
          accounts={accounts}
          onChooseAccount={chooseAccount}
          onAddAccount={addGoogleAccount}
          chooser={mustChoose ? <InboxAccountList surface="card" accounts={accounts} onChoose={chooseAccount} onAddAccount={addGoogleAccount} /> : undefined}
          aside={!draftsFolder && !can({ type: "chooseFolder", folder: "DraftsFolder" })
            ? shelved.flatMap(({ id, onOpen }) => onOpen ? [{ id, onOpen }] : []) : undefined}
          rows={rows}
          loading={loadingList}
          onLoadMore={can(nextPage) ? requestNextPage : undefined}
          thinLoadMore={pagingVisit === undefined ? undefined : bindNextPage}
          loadingMore={state.list.status === "Loading" && state.further}
        />
        </div>
        {readerOpen ? <div ref={readerPaneRef} data-alpha-subview="inbox-detail" tabIndex={-1}
          onFocusCapture={() => { lastPaneRef.current = "reader"; }} className="min-h-0 min-w-0 flex-1">
          <Opened runtime={runtime} list={state} onRefresh={refresh} onBegin={onBegin}
            thinList={listVisit === undefined || selecting || selectingDrafts ? undefined : { pane: retainedListRef, visit: listVisit, drafts: draftsState }} />
        </div> : null}
        {composingNow ? <Compose runtime={runtime} list={state} backLayer={openMessage === 0 ? "inbox-list" : undefined} /> : null}
      </div>
      <InboxDiscardDialog open={selectingDrafts && shelf.reviewing}
        drafts={shelf.picks.map(({ draft }) => ({ id: draft, subject: localLetters.words(draft).subject || "(No subject)" }))}
        gmailCopy={shelf.picks.some(({ draft }) => held(composing.shelf, draft).gmail !== 0)}
        onDiscard={drafts.can(deleteDrafts, "Owner") ? () => void drafts.send(deleteDrafts, From.owner) : undefined}
        onKeep={() => void drafts.send({ type: "closeShelfReview" }, From.owner)} />
      {draftsFolder && unopenedDraft === account && draftsState.notice === "NotEditable" ? (
        <InboxNotice kind="notEditable" onAction={() => {
          const email = mail.email(account);
          window.open(`https://mail.google.com/mail/?authuser=${encodeURIComponent(email)}#drafts`, "_blank", "noopener,noreferrer");
        }} />
      ) : null}
      <FileOffer runtime={runtime} />
      <Suggested runtime={runtime} />
      <OtherDraftOutcome runtime={runtime} open={composingNow ? draftsState.letter.id : 0} />
      <ChangeReview runtime={runtime} list={state} cards={cards} selecting={selecting} />
    </div>
  );
}
