// spec/app/assistant/index.md, "Story: Ask Alpha something"; spec/app/assistant/index.md, "Story: Stop a reply"; spec/app/assistant/chats.md, "Story: Find my conversations"; spec/app/assistant/composer.md, "Story: Send what I wrote"; spec/app/assistant/dock.md, "Focusing the composer on the bar raises Ask Alpha to typing"; spec/app/assistant/dock.md, "Sending from the bar opens the sheet, where the reply shows"; spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it"; spec/app/assistant/dock.md, "Inside an app other than the Browser, Ask Alpha at rest is the pill; Type raises it to typing, where the whole bar shows, and a swipe up from it opens the sheet"; spec/app/assistant/search.md, "Story: Search my conversations"; spec/app/assistant/reply.md, "Story: Hear a brief acknowledgment and still get the whole answer"; spec/app/assistant/reply.md, "A recognized tool block outside a fence becomes its card; inside a fence every line stays code"
import {
  Alert, AssistantCardFrame, Button, AssistantConversation, AssistantGrabber, AssistantNoticeCard, AssistantPhotoPreview, ConfirmDialog,
  type AssistantAttachment, type AssistantComposerProps, type AssistantPull, type AssistantDraftNoticeProps,
} from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import type * as KeyValueStore from "effect/persistence/KeyValueStore";
import { FileWarning } from "lucide-react";
import { type ReactNode, type RefObject, useCallback, useMemo, useRef } from "react";
import { Machine as ConversationMachine } from "../../gen/app__assistant.effect.vibe";
import { askable, inFlight } from "../../gen/app__assistant.ts";
import { useMachine as useConversation } from "../../gen/app__assistant.react.ts";
import { Machine as AttachmentMachine, canOpenPicker } from "../../gen/app__assistant__attachments.effect.vibe";
import { useMachine as useAttachments } from "../../gen/app__assistant__attachments.react.ts";
import type { Machine as ChatsMachine } from "../../gen/app__assistant__chats.effect.vibe";
import { useMachine as useChats } from "../../gen/app__assistant__chats.react.ts";
import { type Composer as Writing, type Event as ComposerEvent, Machine as ComposerMachine } from "../../gen/app__assistant__composer.effect.vibe";
import { maxFiles, textLimit } from "../../gen/app__assistant__composer.ts";
import { useMachine as useComposer } from "../../gen/app__assistant__composer.react.ts";
import type { Machine as DockMachine } from "../../gen/app__assistant__dock.effect.vibe";
import { browserFieldPull, isOpen as dockOpen, pill as dockPill, touched as dockTouched } from "../../gen/app__assistant__dock.ts";
import { useMachine as useDock } from "../../gen/app__assistant__dock.react.ts";
import type { Machine as ReplyMachine } from "../../gen/app__assistant__reply.effect.vibe";
import { useMachine as useReply } from "../../gen/app__assistant__reply.react.ts";
import type { Machine as SearchMachine } from "../../gen/app__assistant__search.effect.vibe";
import { useMachine as useSearch } from "../../gen/app__assistant__search.react.ts";
import { Machine as CommsMachine } from "../../gen/app__phone__comms.effect.vibe";
import { useMachine as useComms } from "../../gen/app__phone__comms.react.ts";
import type { Machine as ContactMachine } from "../../gen/app__contacts.effect.vibe";
import { useMachine as useContact } from "../../gen/app__contacts.react.ts";
import { Machine as ShellMachine } from "../../gen/app__shell.effect.vibe";
import type { Machine as LayersMachine } from "../../gen/app__shell__layers.effect.vibe";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import type { Machine as CanvasMachine } from "../../gen/app__shell__keyboard.effect.vibe";
import type { Canvas } from "../../gen/app__shell__keyboard.ts";
import { useMachineSelector as useCanvas } from "../../gen/app__shell__keyboard.react.ts";
import { untimed } from "../runtime/index.vibe";
import { shallow, useStore } from "../runtime/ui.tsx";
import type { Machine as InboxMachine } from "../../gen/app__inbox.effect.vibe";
import type { Machine as DraftsMachine } from "../../gen/app__inbox__drafts.effect.vibe";
import { acceptMailReview, MailQuestions, type MailQuestion } from "../inbox/mail-context.vibe";
import type { Letters } from "../inbox/composer.vibe";
import type { Mail } from "../inbox/gmail.vibe";
import type { MessagingBridge } from "../messaging/bridge.vibe";
import { type Backs, home } from "../shell/index.vibe";
import { isCommsView } from "../shell/views.tsx";
import type { MediaReview } from "./media-review.vibe";
import type { Agent } from "../platform/index.vibe";
import { native, type Device } from "../platform/index.vibe";
import type { NoteStore } from "../platform/index.vibe";
import type { Machine as NotesMachine } from "../../gen/app__notes.effect.vibe";
import type { Documents } from "../platform/index.vibe";
import type { Telephony } from "../platform/index.vibe";
import { AttachmentSources, type AttachmentSourceRow } from "./AttachmentSources.tsx";
import { AttachmentPicker, choosePickerRow, clearPickerChoice, importPickerFiles, openAttachmentPicker, openContactAttachmentPicker, pickSystemDocument, selectPickerVolume, upPickerFolder } from "./attachment-picker.vibe";
import { askComms, checkAgain, damagedCopyKept, draftCardOf, freedom, holdAndSend, itWasSent, keepBoth, openChatSearch, openDockSheet, restTyping, startAndSend } from "./assistant.vibe";
import { contactChatActionsId } from "./contact-chat-id.ts";
import { acceptedFiles, acceptedPhotos, attachmentAuthority, pictureOf, previewFile, removeContactFile, removeFile, retireBrowserPage, retireTranscript, sameBinding } from "./attachments.vibe";
import { chip, HistorySheets, type MessageActions, useSeen } from "./history.tsx";
import { ChatScrim, DragStrip, useSheetFollow } from "./follow.tsx";
import { type Attached, type Board, type Line, type Seen, Talk } from "./talk.vibe";
import { back, LiveTranscript } from "./transcript.tsx";
import { CommsTarget, type CommsTargetServices } from "../comms/ui.tsx";
import { CommsBriefing, commsViewOf } from "../comms/index.vibe";
import { wordsOf } from "./words.ts";
import { type DictationKeyboard, useTalkKeyboard } from "../voice/useTalkKeyboard.ts";
import { From } from "../runtime/index.vibe";
import { currentSurface, drawnView } from "../surface.ts";

export interface AssistantProps {
  runtime: ManagedRuntime.ManagedRuntime<ConversationMachine | AttachmentMachine | ChatsMachine | ComposerMachine | SearchMachine | ReplyMachine | DockMachine | ShellMachine | CanvasMachine | CommsMachine | ContactMachine | CommsTargetServices | CommsBriefing | Talk | MailQuestions | MessagingBridge | LayersMachine | MediaReview | Documents | AttachmentPicker | Agent | Device | KeyValueStore.KeyValueStore | NoteStore | NotesMachine | Backs | InboxMachine | DraftsMachine | Letters | Mail | Telephony, unknown>;
  messageActions?: MessageActions;
  speech?: Pick<AssistantComposerProps, "onTalk" | "onDictate" | "showUnavailableTalk"> & {
    voicePanel?: (onKeyboard: DictationKeyboard) => ReactNode;
    interim?: ReactNode;
    voice?: (presentation: { compactDock: boolean; atBar: boolean }) => ReactNode;
  };
  canReadAloud?: boolean;
  onBack?: () => void;
  /** Calendar's card for a change a reply filed (calendar/sheet.tsx). */
  calendarReview?: ReactNode;
}

function noticeOf(writing: Writing): AssistantDraftNoticeProps["status"] | undefined {
  if (writing.read.status === "Loading") return "opening";
  if (writing.long) return "long";
  return undefined;
}

function waiting(writing: Writing, files: readonly Attached[], transcriptTitle: string | undefined, pageLabel: string | undefined): AssistantAttachment[] {
  const { editor } = writing;
  return [
    ...files.slice(0, editor.files).map(chip),
    ...(editor.mail ? [{ id: "mail", kind: "mail", name: "Mail" } as const] : []),
    ...(editor.transcript && transcriptTitle !== undefined ? [{ id: "transcript", kind: "transcript", name: transcriptTitle } as const] : []),
    ...(pageLabel !== undefined ? [{ id: "page", kind: "page", name: pageLabel } as const] : []),
    ...(editor.shown ? [{ id: "shown", kind: "image", name: "Photo" } as const] : []),
  ];
}

const detached = { mail: "Mail", shown: "Shown" } as const;

const quotes = new WeakMap<Line, { readonly text: string; readonly words: string }>();

/** The words of a quoted message, read again only when its text changes. @throws {never} */
function quotedWords(line: Line): string {
  const known = quotes.get(line);
  if (known?.text === line.text) return known.words;
  const words = wordsOf(line);
  quotes.set(line, { text: line.text, words });
  return words;
}

function focusChatActions(field: HTMLTextAreaElement | null) {
  const trigger = field?.parentElement?.querySelector<HTMLButtonElement>('button[aria-label="Chat actions"]');
  if (trigger && !trigger.disabled && !trigger.closest("[inert], [hidden]")) trigger.focus({ preventScroll: true });
}

interface AssistantAttachmentsProps {
  runtime: AssistantProps["runtime"];
  attachments: ReturnType<typeof useAttachments>;
  preview: Attached | undefined;
  notice: string;
  composerRef: RefObject<HTMLTextAreaElement | null>;
  route: number | undefined;
}

function AssistantAttachments({ runtime, attachments, preview, notice, composerRef, route }: AssistantAttachmentsProps) {
  const board = useMemo(() => runtime.runSync(AttachmentPicker).board, [runtime]);
  const view = useStore(board);
  const state = attachments.state;
  const visit = state?.visit;
  const rowsTicket = state?.rows.ticket;
  const choose = useCallback((id: string) => {
    if (visit !== undefined && rowsTicket !== undefined) void runtime.runPromise(choosePickerRow(id, visit, rowsTicket));
  }, [rowsTicket, runtime, visit]);
  const active = state?.open && view.visit === state.visit;
  const currentRows = active && state.rows.status === "Loaded" && view.ticket === state.rows.ticket;
  const chooseMore = { type: "choosePhotoItems" } as const;
  const request = { type: "requestAccess" } as const;
  const settings = { type: "openSettings" } as const;
  const retry = { type: "retryList" } as const;
  const refresh = { type: "refresh" } as const;
  const more = { type: "more" } as const;
  const attach = { type: "attachChosen" } as const;
  const cancel = { type: "cancel" } as const;
  const source = state?.tab === "Photos" ? "photos" : "files";
  const permission = active && view.availability === "available"
    ? attachments.can(chooseMore) ? { label: "Choose more photos", run: () => void attachments.send(chooseMore) }
      : attachments.can(request) ? { label: `Allow ${source} access`, run: () => void attachments.send(request) }
      : attachments.can(settings) ? { label: `Open ${source} settings`, run: () => void attachments.send(settings) }
      : undefined
    : undefined;
  const chosen = active ? new Set(view.selected.map((row) => row.id)) : undefined;
  const visible = currentRows ? view.rows : [];
  const imported = active ? view.selected.filter((row) => row.external && (state.tab === "Photos") === (row.kind === "photo")
    && row.name.toLowerCase().includes(state.query.trim().toLowerCase())) : [];
  const rows: AttachmentSourceRow[] = active ? [...visible, ...imported].map((row) => ({
    id: row.id,
    name: row.name,
    kind: row.kind,
    thumbnail: row.image,
    thumbnailFile: row.imageFile,
    bytes: row.bytes,
    selected: chosen?.has(row.id) === true,
    available: row.available !== false,
  })) : [];
  const location = currentRows && state.tab === "Documents" && view.location ? {
    label: view.location.name,
    onUp: view.location.up ? () => void runtime.runPromise(upPickerFolder(state.visit)) : undefined,
    volumes: view.volumes.length > 1 ? view.volumes.map((volume) => ({
      id: volume.id, name: volume.name, selected: view.location?.volume === volume.id,
      onPress: () => void runtime.runPromise(selectPickerVolume(volume.id, state.visit)),
    })) : undefined,
  } : undefined;
  const browsingNativePhotos = active && native() && state.tab === "Photos"
    && state.photos.grant === "Granted" && view.availability === "available" && state.rows.status !== "Failed";
  return (
    <>
      {preview !== undefined && <AssistantPhotoPreview
        open
        name={preview.name}
        src={pictureOf(preview)}
        onOpenChange={(open) => { if (!open && attachments.can({ type: "closePreview" })) void attachments.send({ type: "closePreview" }); }}
      />}
      {state?.open && <AttachmentSources
        tab={state.tab}
        room={state.room}
        accept={state.tab === "Photos" ? acceptedPhotos : acceptedFiles}
        query={state.query}
        rows={rows}
        onChoose={choose}
        selected={state.selected}
        reading={state.reading.outcome === "Sent" || (active && view.preparing) === true}
        status={!active || view.availability === "checking" ? "Loading" : view.availability === "failed" ? "Failed" : state.rows.status}
        problem={active ? view.problem ?? (state.refused > 0 ? (notice || "Couldn’t attach files") : undefined) : undefined}
        access={permission}
        location={location}
        truncated={currentRows && view.truncated}
        onClose={() => { if (attachments.can(cancel)) void attachments.send(cancel); }}
        onReturnFocus={() => {
          const origin = view.contact;
          if (origin === undefined || composerRef.current) focusChatActions(composerRef.current);
          else if (origin.route === route) document.getElementById(contactChatActionsId(origin.route, origin.person))?.focus();
        }}
        onTab={(tab) => { const event = { type: "switchTab", tab } as const; if (attachments.can(event)) void attachments.send(event); }}
        onSearch={(query) => { const event = { type: "setQuery", query } as const; if (attachments.can(event)) void attachments.send(event); }}
        onRetry={attachments.can(retry) ? () => void attachments.send(retry) : view.availability === "failed" && attachments.can(refresh) ? () => void attachments.send(refresh) : undefined}
        onMore={attachments.can(more) ? () => void attachments.send(more) : undefined}
        onClear={active && state.selected > 0 ? () => void runtime.runPromise(clearPickerChoice(state.visit)) : undefined}
        onAttach={active && attachments.can(attach) ? () => void attachments.send(attach) : undefined}
        onBrowse={active && state.tab === "Documents" && view.systemDocuments ? () => void runtime.runPromise(pickSystemDocument(state.visit)) : undefined}
        onImport={active && !browsingNativePhotos && (!view.systemDocuments || state.tab === "Photos") ? (files) => void runtime.runPromise(importPickerFiles(files, state.visit)) : undefined}
        importLabel={view.systemDocuments ? "Choose photos" : undefined}
      />}
    </>
  );
}

interface MailReviewDialogsProps {
  open: boolean;
  review: ReturnType<MailQuestions.Shape["snapshot"]>;
  attach: () => void;
  dismiss: () => void;
}

function MailReviewDialogs({ open, review, attach, dismiss }: MailReviewDialogsProps) {
  const source = review.question?.review.source;
  return (
    <>
      <ConfirmDialog open={open && source !== undefined} title="Share this email with Alpha?" confirmLabel="Add to chat" withheld onConfirm={attach} onCancel={dismiss}>
        {source && <span className="block max-h-72 overflow-y-auto whitespace-pre-wrap [overflow-wrap:anywhere]">
          {source.subject || "(no subject)"}{"\n"}{source.from}{"\n"}{source.to.join(", ")}{"\n\n"}{source.bodyText}
        </span>}
      </ConfirmDialog>
      <ConfirmDialog open={open && review.failure !== undefined} title={review.failure === "tooLarge" ? "Email too long to share" : "Review email again"}
        confirmLabel="OK" onConfirm={dismiss} onCancel={dismiss} />
    </>
  );
}

interface DockHandleProps {
  send: ReturnType<typeof useDock>["send"];
  /** Alpha's mark on the resting bar or pill, or the handle of a sheet that is open or following the finger. */
  variant: "mark" | "handle";
  /** The press, drag, release and cancel of the handle, which the sheet follows. */
  gesture: AssistantPull;
  /** The press ended without moving: the gesture is over. */
  done: () => void;
}

function DockHandle({ send, variant, gesture, done }: DockHandleProps) {
  return (
    <AssistantGrabber
      variant={variant}
      {...gesture}
      onLift={() => {
        done();
        void send({ type: "lift", now: untimed });
      }}
      onTap={() => { void send({ type: "click", now: untimed }); }}
    />
  );
}

function openLiveAttachments(
  runtime: AssistantProps["runtime"],
  attachments: ReturnType<typeof useAttachments>,
  board: { change: (patch: { attachmentNotice: string }) => void },
) {
  const initial = runtime.runSyncExit(Effect.flatMap(ComposerMachine, (machine) => machine.get()));
  if (initial._tag !== "Success") return;
  const initialRequest = { type: "openPicker", room: maxFiles - initial.value.editor.files } as const;
  if (!attachments.can(initialRequest)) return;
  void runtime.runPromise(attachmentAuthority()).then((authority) => {
    if (authority === undefined) {
      board.change({ attachmentNotice: "Couldn’t verify owner" });
      return;
    }
    const live = runtime.runSyncExit(Effect.gen(function* () {
      const comp = yield* Effect.flatMap(ComposerMachine, (machine) => machine.get());
      const conv = yield* Effect.flatMap(ConversationMachine, (machine) => machine.get());
      const picker = yield* Effect.flatMap(AttachmentMachine, (machine) => machine.get());
      return { comp, conv, picker };
    }));
    if (live._tag !== "Success") return;
    const room = maxFiles - live.value.comp.editor.files;
    if (room <= 0 || !canOpenPicker(live.value.picker, room)) return;
    void runtime.runPromise(openAttachmentPicker({ binding: live.value.comp.binding, slot: live.value.comp.read.ticket, revision: live.value.conv.context.revision, authority }, room));
  });
}

/** The route and draft that own the composer during a dictation-to-keyboard request. */
function keyboardScope(runtime: AssistantProps["runtime"]): string | undefined {
  const held = runtime.runSyncExit(Effect.gen(function* () {
    const route = yield* ShellMachine.use((machine) => machine.get());
    const draft = yield* ComposerMachine.use((machine) => machine.get());
    const { context } = yield* ConversationMachine.use((machine) => machine.get());
    const subject = isCommsView(route.trail.at(-1)) ? (yield* CommsMachine.use((machine) => machine.get())).key : undefined;
    return JSON.stringify([route.trail, route.assistant, subject, context.revision, draft.binding.owner, draft.binding.conversation, draft.read.ticket]);
  }));
  return held._tag === "Success" ? held.value : undefined;
}

// spec/app/assistant/composer.md, "A damaged slot is recovered on the owner's word"; spec/app/assistant/composer.md, "Retry writes the draft again after storage failed"; spec/app/assistant/composer.md, "The slot is opened when the composer is shown, and opened again after it could not be read"; spec/app/assistant/composer.md, "A message that may already have been sent is checked by itself, and what the read found settles it"
/** The one card the conversation shows about the draft once Alpha could not settle it by itself; never by the field. */
function draftCard(
  runtime: AssistantProps["runtime"],
  writing: Writing,
  seen: Pick<Seen, "saved" | "mending">,
  composer: ReturnType<typeof useComposer>,
  conversation: ReturnType<typeof useConversation>,
): ReactNode {
  const button = (label: string, onClick: () => void) => <Button key={label} variant="secondary" size="sm" onClick={onClick}>{label}</Button>;
  const small = (label: string, event: ComposerEvent) => composer.can(event) ? button(label, () => void composer.send(event)) : null;
  const card = (title: string, actions: ReactNode, children?: ReactNode) => (
    <AssistantCardFrame key="draft" icon={<FileWarning />} title={title} actions={actions}>{children}</AssistantCardFrame>
  );
  const due = draftCardOf(writing, seen.mending);
  if (due === "Damaged") {
    return card("Your saved draft is damaged", <>{damagedCopyKept() ? small("Keep a copy", { type: "recover", keep: true }) : null}{small("Discard", { type: "recover", keep: false })}</>);
  }
  if (due === "Unchecked") {
    return card("This may already have been sent", <>
      {conversation.state?.ready ? button("Check again", () => void runtime.runPromise(checkAgain())) : null}
      {composer.can({ type: "replaceSaved" }) ? button("It was sent", () => void runtime.runPromise(itWasSent())) : null}
      {composer.can({ type: "restoreSaved" }) ? button("Put back in the field", () => void runtime.runPromise(keepBoth())) : null}
    </>, seen.saved === "" ? undefined : <p className="line-clamp-3 break-words text-muted-foreground">{seen.saved}</p>);
  }
  if (due === "Unkept") return card("Alpha cannot keep your draft", small("Try again", { type: "retry" }));
  if (due === "Unread") return card("Alpha cannot open your draft", small("Try again", { type: "open" }));
  return undefined;
}

function removeAttachmentById(
  id: string,
  runtime: AssistantProps["runtime"],
  composer: ReturnType<typeof useComposer>,
  mail: MailQuestions.Shape,
) {
  if (id === "page") {
    void runtime.runPromise(retireBrowserPage());
  } else if (id === "transcript") {
    if (composer.can({ type: "detach", kind: "Transcript" })) void runtime.runPromise(retireTranscript());
  } else if (id === "mail" || id === "shown") {
    const event = { type: "detach", kind: detached[id] } as const;
    if (!composer.can(event)) return;
    void composer.send(event).then((outcome) => {
      if (outcome._tag === "Success" && id === "mail") mail.clear();
    });
  } else void runtime.runPromise(removeFile(id));
}

function useMailReview(runtime: AssistantProps["runtime"], board: Board, composer: ReturnType<typeof useComposer>, offeredAt: number | undefined,
  type: (text: string) => void, composerRef: RefObject<HTMLTextAreaElement | null>) {
  const mail = useMemo(() => runtime.runSync(MailQuestions), [runtime]);
  const reviewed = useStore(mail);
  const acceptingMailRef = useRef<MailQuestion | undefined>(undefined);
  const attachMail = () => {
    if (offeredAt === undefined) return;
    const question = mail.snapshot().question;
    const offer = { type: "offer", kind: "Mail", revision: offeredAt + 1 } as const;
    if (!question || acceptingMailRef.current || !composer.can(offer)) return;
    acceptingMailRef.current = question;
    void (async () => {
      const accepted = await runtime.runPromise(acceptMailReview(question));
      if (mail.snapshot().question !== question) return;
      if (!accepted || !composer.can(offer)) {
        mail.show({ failure: "changed" });
        return;
      }
      const outcome = await composer.send(offer);
      if (outcome._tag !== "Success" || mail.snapshot().question !== question) return;
      mail.attach(question);
      if (!board.snapshot().typed.trim()) type("Summarize this email");
      composerRef.current?.focus();
    })().finally(() => {
      acceptingMailRef.current = undefined;
    });
  };
  const dismissMail = () => {
    if (acceptingMailRef.current) return;
    const notice = mail.snapshot().question?.notice;
    mail.show({});
    if (notice) void runtime.runPromise(notice.dismiss());
  };
  return { mail, reviewed, attachMail, dismissMail };
}

/** The board's words the composer, the header and search show, and the pages a quote is read from: never the reply being written, so a streamed token leaves them alone. */
const composerSeen = (seen: Seen) => ({
  pages: seen.pages, typed: seen.typed, contactDraft: seen.contactDraft, saved: seen.saved, files: seen.files, filesBinding: seen.filesBinding,
  transcript: seen.transcript, page: seen.page, preview: seen.preview, attachmentNotice: seen.attachmentNotice, titles: seen.titles, hits: seen.hits, mending: seen.mending,
});
const nothing = () => undefined;
const dockSeen = (dock: ReturnType<typeof useDock>["state"]) => dock === undefined ? undefined : { tucked: dock.tucked, voice: dock.voice, placed: dock.placed, kept: dock.kept };
const commsSeen = (comms: ReturnType<typeof useComms>["state"]) => comms === undefined ? undefined : { key: comms.key, briefed: comms.briefed, requests: comms.requests, stage: comms.stage };
/** Whether the keyboard covers the composer and the height it leaves, which a resting sheet is sized within. */
const keyboardSeen = (canvas: Canvas | undefined) => canvas === undefined ? undefined : { covered: canvas.covered, visible: canvas.visible };
const contactSeen = (contact: ReturnType<typeof useContact>["state"]) => contact === undefined ? undefined : { opened: contact.opened, form: contact.form, contact: contact.contact, card: contact.card.ticket };

function revealComposerField(field: HTMLTextAreaElement | null, visible: boolean) {
  if (!field) return;
  field.hidden = !visible;
  field.classList.toggle("hidden", !visible);
  if (visible) field.focus();
  else field.blur();
}

/** @model spec/app/assistant/index.md */
export function Assistant({ runtime, messageActions, speech, canReadAloud = false, onBack, calendarReview }: AssistantProps) {
  const conversation = useConversation(runtime);
  const attachments = useAttachments(runtime);
  const chats = useChats(runtime);
  const composer = useComposer(runtime);
  const reply = useReply(runtime, nothing);
  const search = useSearch(runtime);
  const shell = useShell(runtime);
  const dock = useDock(runtime, dockSeen, shallow);
  const canvas = useCanvas(runtime, keyboardSeen, shallow);
  const comms = useComms(runtime, commsSeen, shallow);
  const contact = useContact(runtime, contactSeen, shallow).state;
  const board = useMemo(() => runtime.runSync(Effect.map(Talk, (talk) => talk.board)), [runtime]);
  const seen = useSeen(board, composerSeen);
  const composerRef = useRef<HTMLTextAreaElement>(null);
  const focusOnRevealRef = useRef(false);
  const { voice: renderVoice, voicePanel: renderDictation, interim, ...speechProps } = speech ?? {};
  const keyboardOwner = useCallback(() => keyboardScope(runtime), [runtime]);
  const { onDictationKeyboard, takeFocus } = useTalkKeyboard(composerRef, keyboardOwner);
  const voicePanel = renderDictation?.(onDictationKeyboard);
  const currentView = shell.state === undefined ? undefined : drawnView(currentSurface(), shell.state);
  const onComms = isCommsView(currentView);
  const assistantDetent = shell.state?.assistant ?? "Bar";
  const compact = shell.state !== undefined && !onComms && dockPill(shell.state, dock.state?.tucked ?? false);
  const composerField = useCallback((element: HTMLTextAreaElement | null) => {
    composerRef.current = element;
    if (element && !compact && assistantDetent === "Typing" && focusOnRevealRef.current) {
      focusOnRevealRef.current = false;
      element.focus();
    }

    takeFocus(element);
  }, [assistantDetent, compact, takeFocus]);
  const { drawn: live, underlay, leaving, style: sheetStyle, ref: sheetRef, gesture, done } = useSheetFollow({
    send: dock.send, kept: dock.state?.kept ?? 0, canvas, detent: assistantDetent, pill: compact, comms: onComms, voice: dock.state?.voice ?? false,
    canLand: (detent) => detent === assistantDetent || shell.can({ type: "raise", detent }) || shell.can({ type: "goBack" }),
  });
  const [talking, shown, writing, finding] = [conversation.state, chats.state, composer.state, search.state];
  const free = talking && shown && writing ? freedom(talking, writing, shown.chosen) : { replying: true, holding: true };
  const searchRoute = shell.state?.route;
  const beginSearch = searchRoute === undefined ? undefined : () => void runtime.runPromiseExit(openChatSearch(searchRoute));
  const returnChatFocus = () => focusChatActions(composerRef.current);
  const returnSearchFocus = () => {
    const origin = finding?.origin;
    if (origin?.tag !== "ContactDock") returnChatFocus();
    else if (origin.route === searchRoute) document.getElementById(contactChatActionsId(origin.route, origin.person))?.focus();
  };
  const searchHistory = beginSearch !== undefined && search.can({ type: "openSearch" }) ? beginSearch : undefined;
  const subject = onComms ? comms.state?.key : undefined;
  const priorStage = comms.state?.stage.at(-1);
  const returnTo = priorStage === undefined ? undefined : commsViewOf(priorStage.app);
  const open = dockOpen(assistantDetent);
  const canPreview = attachments.can({ type: "preview", attachment: 1 });
  const preview = useCallback((file: Attached) => void runtime.runPromise(previewFile(file)), [runtime]);
  const { send: sendComms } = comms;
  const { send: sendComposer } = composer;
  const type = useCallback((text: string) => {
    if (subject !== undefined) {
      void sendComms({ type: "requestTyped", about: subject, request: text }, From.owner);
      return;
    }
    board.type(text);
    void sendComposer({ type: "edit", blank: text.trim() === "", long: text.length > textLimit });
  }, [board, sendComms, sendComposer, subject]);
  const retryLastSent = useCallback(() => {
    if (board.lastSent === "") return;
    const current = subject === undefined
      ? board.snapshot().typed
      : (() => {
        const state = runtime.runSyncExit(Effect.flatMap(CommsMachine, (machine) => machine.get()));
        return state._tag === "Success" ? (state.value.requests.find((draft) => draft.about === subject)?.request ?? "") : "";
      })();
    type(current.trim() === "" ? board.lastSent : `${current}\n${board.lastSent}`);
  }, [board, runtime, subject, type]);
  const briefed = subject !== undefined && comms.state?.briefed === subject && currentView === "Phone";
  const briefing = useMemo(() => {
    const brief = subject !== undefined && briefed ? runtime.runSync(Effect.flatMap(CommsBriefing, (reading) => reading.forSubject(subject))) : "";
    return brief === "" ? undefined : <AssistantNoticeCard key={`briefing:${subject}`} title="Phone" detail={brief} />;
  }, [briefed, runtime, subject]);
  const quotedLine = shown && writing ? board.line(shown.chosen, writing.editor.quote) : undefined;
  const quoted = quotedLine === undefined ? undefined : quotedWords(quotedLine);
  const { mail, reviewed, attachMail, dismissMail } = useMailReview(runtime, board, composer, writing?.offeredAt, type, composerRef);
  if (conversation.cause || chats.cause || composer.cause || reply.cause) return <Alert variant="destructive" className="m-4">Couldn’t open Ask Alpha</Alert>;
  if (!talking || !shown || !writing || !finding) return null;
  const hold = { type: "hold", askable: askable(talking) } as const;
  const start = { type: "start", ...free } as const;
  const newChat = shown.chosen === 0;
  const request = subject === undefined ? "" : (comms.state?.requests.find((draft) => draft.about === subject)?.request ?? "");
  const selectedContact = currentView === "Contacts" && contact?.opened && contact.form === "Shut" ? contact.contact : undefined;
  const contactDraft = seen.contactDraft?.target.about === subject && seen.contactDraft?.target.person === selectedContact && seen.contactDraft?.target.card === contact?.card
    && seen.contactDraft?.target.revision === talking.context.revision ? seen.contactDraft : undefined;
  const contactFiles = contactDraft?.files ?? [];
  const sendable = subject !== undefined
    ? (request.trim() !== "" || contactFiles.length > 0) && request.length <= textLimit && askable(talking) && (!newChat || chats.can(start))
    : newChat ? composer.can(hold) && chats.can(start) : composer.can(hold);
  const notice = noticeOf(writing);
  const heldDraft = onComms ? undefined : draftCard(runtime, writing, seen, composer, conversation);
  const draftFiles = sameBinding(seen.filesBinding, writing.binding) ? seen.files : [];
  const transcriptTitle = sameBinding(seen.transcript?.binding, writing.binding) ? seen.transcript?.offered.title : undefined;
  const pageLabel = sameBinding(seen.page?.binding, writing.binding) ? seen.page?.offered.label : undefined;
  const previewed = seen.preview?.ticket === attachments.state?.preview ? seen.preview?.file : undefined;

  const send = () => {
    if (subject !== undefined) {
      const contact = contactDraft !== undefined && searchRoute !== undefined ? { draft: contactDraft, route: searchRoute } : undefined;
      void runtime.runPromise(askComms({ about: subject, text: request, contact }));
      return;
    }
    if (newChat) {
      void runtime.runPromise(startAndSend(start));
      return;
    }
    void runtime.runPromise(holdAndSend(hold));
  };
  const view = talking.context.showing.tag === "App" ? talking.context.showing.view : "Home";
  const full = assistantDetent === "Full";
  const textAsk = shell.state?.textAsk.tag === "TextAskVisit";
  const raiseAll = (asks: ReturnType<typeof dockTouched>) => {
    for (const ask of asks) if (ask.tag === "Raise" && shell.can({ type: "raise", detent: ask.detent })) void shell.send({ type: "raise", detent: ask.detent });
  };
  const openSheet = () => { void runtime.runPromise(openDockSheet); };
  const touchedAsks = () => dockTouched(assistantDetent, heldDraft !== undefined);
  const revealComposer = () => {
    if (heldDraft !== undefined) {
      raiseAll(touchedAsks());
      return;
    }
    const typing = { type: "raise", detent: "Typing" } as const;
    if (!shell.can(typing)) return;
    if (dock.state?.tucked) void dock.send({ type: "putAway", now: untimed });
    focusOnRevealRef.current = true;
    const field = composerRef.current;
    void shell.send(typing).then((sent) => {
      if (sent._tag === "Failure") {
        focusOnRevealRef.current = false;
        revealComposerField(field, false);
      }
    });
    revealComposerField(field, true);
  };
  const draftEditable = composer.can({ type: "edit", blank: false, long: false });
  const pullFromField = shell.state && browserFieldPull(shell.state, seen.typed === "", draftEditable);
  const handle = (variant: DockHandleProps["variant"]) => shell.state ? <DockHandle send={dock.send} variant={variant} gesture={gesture} done={done} /> : undefined;
  const grabber = handle(open ? "handle" : "mark");
  const scrim = !onComms && !live && !dock.state?.voice && currentView !== "Camera" && (assistantDetent === "Sheet" || assistantDetent === "Typing");

  return (
    <>
      <AssistantAttachments runtime={runtime} attachments={attachments} preview={previewed} notice={seen.attachmentNotice} composerRef={composerRef} route={searchRoute} />
      {onComms && full && <DragStrip gesture={gesture}><CommsTarget runtime={runtime} placement="strip" /></DragStrip>}
      {scrim ? <ChatScrim typing={assistantDetent === "Typing"} field={composerRef} onLower={() => { if (shell.can(back)) void shell.send(back); }} /> : null}
      {(!onComms || open || leaving) && <AssistantConversation
        ref={sheetRef}
        data-alpha-dragging={live ? "true" : undefined}
        data-alpha-typing={assistantDetent === "Typing" ? "" : undefined}
        voicePanel={voicePanel}
        detent={live && !onComms ? "sheet" : assistantDetent === "Full" ? "full" : assistantDetent === "Sheet" ? "sheet" : "bar"}
        underlay={underlay && !onComms ? currentView !== undefined && currentView !== "Browser" ? "pill" : "bar" : undefined}
        inert={leaving || undefined}
        barDrag={shell.state ? { onStart: gesture.onPress, onDrag: gesture.onDrag, onRelease: gesture.onRelease, onCancel: gesture.onCancel, from: compact ? "pill" : "bar",
          onLift: () => { void dock.send({ type: "press", detent: assistantDetent, now: untimed }).then(() => dock.send({ type: "lift", now: untimed })); } } : undefined}
        className={onComms ? (full ? "relative w-full pt-1 in-data-[alpha-native]:pt-1" : "relative w-full") : open || live ? "fixed inset-x-0 bottom-0 mx-auto max-w-md" : compact ? "pointer-events-none sticky bottom-0" : "sticky bottom-0"}
        style={onComms && !live && assistantDetent === "Full" ? { ...sheetStyle, height: "calc(var(--alpha-viewport-height, 100dvh) - var(--alpha-safe-top, 0px) - 52px)" } : sheetStyle}
        header={{
          title: seen.titles.get(shown.chosen) ?? "Ask Alpha",
          context: { view, sensitive: talking.context.sensitive },
          subtitle: onComms ? <CommsTarget runtime={runtime} placement="context" /> : undefined,
          returnOnClose: textAsk,
          onHome: textAsk ? onBack : () => void runtime.runPromise(home()),
          onClose: textAsk ? onBack : open || live ? () => {
            if (shell.can(back)) void shell.send(back).then((lowered) => { if (full && lowered._tag === "Success" && shell.can(back)) void shell.send(back); });
          } : undefined,
          expanded: assistantDetent === "Full",
          onResize: textAsk ? undefined : assistantDetent === "Full"
            ? (shell.can(back) ? () => void shell.send(back) : undefined)
            : shell.can({ type: "raise", detent: "Full" }) ? () => void shell.send({ type: "raise", detent: "Full" }) : undefined,
          grabber: textAsk ? undefined : open ? grabber : live ? handle("handle") : undefined,
        }}
        contextAction={onComms && assistantDetent === "Sheet" && onBack && returnTo !== undefined &&
          shell.can({ type: "returnCommsView", previous: returnTo }) ? (
            <div className="flex shrink-0 px-3 pb-1">
              <Button variant="secondary" className="h-11 gap-1 px-3.5 text-sm font-semibold"
                data-alpha-stage-return="" aria-label={`Return to ${returnTo}`} onClick={onBack}>
                {returnTo}
              </Button>
            </div>
          ) : undefined}
        attachmentNotice={onComms ? undefined : seen.attachmentNotice}
        transcript={<LiveTranscript runtime={runtime} messageActions={messageActions} calendarReview={calendarReview} canReadAloud={canReadAloud}
          onPreview={canPreview ? preview : undefined} open={open} interim={interim} retry={retryLastSent} briefing={briefing} standing={heldDraft} />}
        composer={{
          ...speechProps,
          className: compact ? "[&>div]:pointer-events-auto [&>section]:pointer-events-auto" : undefined,
          ...(live && !open ? { variant: "bar" as const } : {}),
          voice: voicePanel ?? renderVoice?.({ compactDock: compact, atBar: assistantDetent === "Bar" }),
          onDictate: onComms || inFlight(talking.turn) || !speech?.onDictate ? undefined : () => {
            openSheet();
            speech.onDictate?.();
          },
          fieldRef: composerField,
          fieldPull: pullFromField ? {
            ...gesture,
            onLift: () => { void dock.send({ type: "fieldLift", now: untimed }); },
          } : undefined,
          value: subject === undefined ? seen.typed : request,
          onValueChange: type,
          placeholder: onComms ? "Ask Alpha" : undefined,
          leading: onComms ? <CommsTarget runtime={runtime} placement="composer" /> : undefined,
          closed: subject === undefined && !draftEditable,
          notice: notice === undefined || onComms ? undefined : { status: notice },
          unavailable: !talking.ready ? "away" : talking.context.sensitive ? "sensitive" : undefined,
          attachments: onComms ? contactFiles.map(chip) : waiting(writing, draftFiles, transcriptTitle, pageLabel),
          onPreviewAttachment: canPreview ? (id) => {
            const file = (onComms ? contactFiles : draftFiles).find((one) => one.id === id);
            if (file) preview(file);
          } : undefined,
          quote: onComms ? undefined : quoted,
          editing: !onComms && writing.editor.editing > 0,
          opener: !open ? grabber : undefined,
          onOpen: !open && !grabber ? openSheet : undefined,
          onType: compact ? revealComposer : undefined,
          // spec/app/assistant/dock.md, "A bar or pill a drag left in place changes between them without an entrance until the sheet next opens"
          still: dock.state?.placed === true,
          onSend: sendable && !inFlight(talking.turn) ? () => {
            if (!open) openSheet();
            send();
          } : undefined,
          onStop: conversation.can({ type: "stop" }) ? () => void conversation.send({ type: "stop" }) : undefined,
          stopping: talking.turn.stopping,
          onAttach: selectedContact !== undefined && searchRoute !== undefined && contactFiles.length < maxFiles && !inFlight(talking.turn)
            ? () => { void runtime.runPromise(openContactAttachmentPicker(searchRoute, selectedContact)); }
            : !onComms && composer.can({ type: "attach", count: 1 }) ? () => {
              openLiveAttachments(runtime, attachments, board);
            } : undefined,
          onFocusField: () => raiseAll(touchedAsks()),
          onBlur: assistantDetent === "Typing" && !onComms ? (event) => {
            const next = event.relatedTarget;
            if (next instanceof Element && (event.currentTarget.contains(next) || next.closest("[role='menu'], [role='dialog'], [role='alertdialog']"))) return;
            void runtime.runPromise(restTyping);
          } : undefined,
          onSearch: searchHistory,
          onRemoveAttachment: onComms ? contactDraft === undefined || inFlight(talking.turn) ? undefined : (id) => {
            void runtime.runPromise(removeContactFile(contactDraft.target, id));
          } : (id) => removeAttachmentById(id, runtime, composer, mail),
          onUnquote: composer.can({ type: "unquote" }) ? () => void composer.send({ type: "unquote" }) : undefined,
          onStopEditing: composer.can({ type: "stopEditing" }) ? () => void composer.send({ type: "stopEditing" }) : undefined,
        }}
      />}
      <MailReviewDialogs open={!onComms && open} review={reviewed} attach={attachMail} dismiss={dismissMail} />
      <HistorySheets chats={chats} search={search} seen={seen} free={free} returnSearchFocus={returnSearchFocus} />
    </>
  );
}
