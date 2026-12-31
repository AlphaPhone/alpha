// spec/app/assistant/index.md, "Story: Ask Alpha something"; spec/app/assistant/index.md, "Story: Stop a reply"; spec/app/assistant/chats.md, "Story: Find my conversations"; spec/app/assistant/composer.md, "Story: Send what I wrote"; spec/app/assistant/dock.md, "Focusing the composer on the bar raises Ask Alpha to typing"; spec/app/assistant/dock.md, "Sending from the bar opens the sheet, where the reply shows"; spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it"; spec/app/assistant/dock.md, "In the launcher, apps without their own bar use the compact pill except for the Browser, and Type or a swipe up raises Ask Alpha"; spec/app/assistant/search.md, "Story: Search my conversations"; spec/app/assistant/reply.md, "Story: Hear a brief acknowledgment and still get the whole answer"; spec/app/assistant/reply.md, "A recognized tool block outside a fence becomes its card; inside a fence every line stays code"; spec/app/assistant/dock.md, "Stowing leaves a small white pill wherever Ask Alpha draws its own dock"; spec/app/assistant/dock.md, "A tap of the stowed pill brings back Ask Alpha's resting form, and never opens the sheet"
import {
  Alert, Button, AssistantConversation, AssistantGrabber, AssistantNoticeCard, AssistantPhotoPreview, ConfirmDialog, cn,
  type AssistantAttachment, type AssistantComposerProps, type AssistantPull, type AssistantDraftNoticeProps, type AssistantText,
} from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import type * as KeyValueStore from "effect/persistence/KeyValueStore";
import { type ReactNode, type RefObject, memo, use, useCallback, useMemo, useRef } from "react";
import { Machine as ConversationMachine } from "../../gen/app__assistant.effect.vibe";
import { askable, inFlight } from "../../gen/app__assistant.ts";
import { useMachine as useConversation } from "../../gen/app__assistant.react.ts";
import { Machine as AttachmentMachine, canOpenPicker } from "../../gen/app__assistant__attachments.effect.vibe";
import { enabled as attachmentsAllow } from "../../gen/app__assistant__attachments.ts";
import { useMachine as useAttachments } from "../../gen/app__assistant__attachments.react.ts";
import type { Machine as ChatsMachine } from "../../gen/app__assistant__chats.effect.vibe";
import { useMachine as useChats } from "../../gen/app__assistant__chats.react.ts";
import { type Composer as Writing, Machine as ComposerMachine } from "../../gen/app__assistant__composer.effect.vibe";
import { enabled as composerAllows, maxFiles, sendsOnceSaved, textLimit } from "../../gen/app__assistant__composer.ts";
import { useMachine as useComposer } from "../../gen/app__assistant__composer.react.ts";
import type { Machine as VoiceMachine } from "../../gen/app__voice.effect.vibe";
import type { Machine as DockMachine } from "../../gen/app__assistant__dock.effect.vibe";
import { browserFieldPull, form as dockForm, isOpen as dockOpen, keyboardFloor, touched as dockTouched } from "../../gen/app__assistant__dock.ts";
import { useMachine as useDock } from "../../gen/app__assistant__dock.react.ts";
import type { Machine as ReplyMachine } from "../../gen/app__assistant__reply.effect.vibe";
import { useMachine as useReply } from "../../gen/app__assistant__reply.react.ts";
import { Machine as SearchMachine } from "../../gen/app__assistant__search.effect.vibe";
import { enabled as searchAllows } from "../../gen/app__assistant__search.ts";
import { useMachine as useSearch } from "../../gen/app__assistant__search.react.ts";
import { Machine as CommsMachine } from "../../gen/app__phone__comms.effect.vibe";
import { useMachine as useComms } from "../../gen/app__phone__comms.react.ts";
import type { Machine as PhoneMachine } from "../../gen/app__phone.effect.vibe";
import { useMachine as useContact } from "../../gen/app__contacts.react.ts";
import { Machine as ShellMachine } from "../../gen/app__shell.effect.vibe";
import type { Machine as LayersMachine } from "../../gen/app__shell__layers.effect.vibe";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import type { Machine as CanvasMachine } from "../../gen/app__shell__keyboard.effect.vibe";
import type { Canvas } from "../../gen/app__shell__keyboard.ts";
import { useMachineSelector as useCanvas } from "../../gen/app__shell__keyboard.react.ts";
import { untimed } from "../runtime/index.vibe";
import { shallow, useStore, useTyped } from "../runtime/ui.tsx";
import type { Machine as InboxMachine } from "../../gen/app__inbox.effect.vibe";
import type { Machine as DraftsMachine } from "../../gen/app__inbox__drafts.effect.vibe";
import { acceptMailReview, MailQuestions, type MailQuestion } from "../inbox/mail-context.vibe";
import type { Letters } from "../inbox/composer.vibe";
import type { Mail } from "../inbox/gmail.vibe";
import type { MessagingBridge } from "../messaging/bridge.vibe";
import { type Backs, home } from "../shell/index.vibe";
import { LayerAssistantTarget } from "../shell/ui.tsx";
import { isCommsView } from "../shell/views.tsx";
import type { MediaReview } from "./media-review.vibe";
import type { MediaHandoff } from "./handoff.vibe";
import type { Agent, CameraPort } from "../platform/index.vibe";
import { native, type Device } from "../platform/index.vibe";
import type { NoteStore } from "../platform/index.vibe";
import type { Machine as NotesMachine } from "../../gen/app__notes.effect.vibe";
import type { Documents } from "../platform/index.vibe";
import type { Telephony } from "../platform/index.vibe";
import { AttachmentSources, type AttachmentSourceRow } from "./AttachmentSources.tsx";
import { AttachmentPicker, choosePickerRow, clearPickerChoice, importPickerFiles, openAttachmentPicker, openContactAttachmentPicker, pickSystemDocument, selectPickerVolume, upPickerFolder } from "./attachment-picker.vibe";
import { askComms, draftCardOf, holdAndSend, openChatSearch, openDockSheet, restTyping, startAndSend, startConversation } from "./assistant.vibe";
import { contactChatActionsId } from "./contact-chat-id.ts";
import { acceptedFiles, acceptedPhotos, attachmentAuthority, pictureOf, previewFile, removeSubjectFile, removeFile, retireBrowserPage, retireTranscript, sameBinding } from "./attachments.vibe";
import { openChatCamera } from "./chat-camera.vibe";
import { chip, HistorySheets, type MessageActions, useSeen } from "./history.tsx";
import { ChatScrim, DragStrip, useSheetFollow } from "./follow.tsx";
import type { CalendarReviews } from "../calendar/reviews.vibe";
import { type Attached, type Board, type Line, type Seen, Talk } from "./talk.vibe";
import { back, LiveTranscript } from "./transcript.tsx";
import { CommsTarget, type CommsTargetServices } from "../comms/ui.tsx";
import { CommsBriefing, commsViewOf } from "../comms/index.vibe";
import { wordsOf } from "./words.ts";
import { type DictationKeyboard, useTalkKeyboard } from "../voice/useTalkKeyboard.ts";
import { From } from "../runtime/index.vibe";
import { currentSurface, drawnView } from "../surface.ts";

export interface AssistantProps {
  runtime: ManagedRuntime.ManagedRuntime<ConversationMachine | AttachmentMachine | ChatsMachine | ComposerMachine | SearchMachine | ReplyMachine | VoiceMachine | DockMachine | ShellMachine | CanvasMachine | CommsMachine | PhoneMachine | CommsTargetServices | CommsBriefing | CalendarReviews | Talk | MailQuestions | MessagingBridge | LayersMachine | MediaReview | MediaHandoff | CameraPort | Documents | AttachmentPicker | Agent | Device | KeyValueStore.KeyValueStore | NoteStore | NotesMachine | Backs | InboxMachine | DraftsMachine | Letters | Mail | Telephony, unknown>;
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
  /** Contacts' inline review card while Ask Alpha is open (contacts/assistantCard.tsx). */
  contactReview?: ReactNode;
  /** Calendar availability inline review card while Ask Alpha is open (calendar/availabilityInline.tsx). */
  availabilityReview?: ReactNode;
  /** Telegram and Slack inline send approval cards while Ask Alpha is open (assistant/MessagingDrafts.tsx). */
  messagingDrafts?: ReactNode;
  reviewSelectedEmail?: (request: { route: number; text: string }) => boolean;
}

function noticeOf(writing: Writing): AssistantDraftNoticeProps["status"] | undefined {
  if (writing.read.status === "Loading") return "opening";
  if (writing.long) return "long";
  return undefined;
}

function waiting(editor: Pick<Writing["editor"], "files" | "mail" | "transcript" | "shown">, files: readonly Attached[], transcriptTitle: string | undefined, pageLabel: string | undefined): AssistantAttachment[] {
  return [
    ...files.slice(0, editor.files).map(chip),
    ...(editor.mail ? [{ id: "mail", kind: "mail", name: "Mail" } as const] : []),
    ...(editor.transcript && transcriptTitle !== undefined ? [{ id: "transcript", kind: "transcript", name: transcriptTitle } as const] : []),
    ...(pageLabel !== undefined ? [{ id: "page", kind: "page", name: pageLabel } as const] : []),
    ...(editor.shown ? [{ id: "shown", kind: "image", name: "Photo" } as const] : []),
  ];
}

/** A preview may only open an attachment still in the current draft. */
function previewAttachment(files: readonly Attached[], preview: (file: Attached) => void) {
  return (id: string) => {
    const file = files.find((one) => one.id === id);
    if (file) preview(file);
  };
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
  board: Board;
  composerRef: RefObject<HTMLTextAreaElement | null>;
  route: number | undefined;
}

/** The board's words the picker shows: the photo open over the conversation and why files could not be attached. */
const pickerSeen = (seen: Seen) => ({ preview: seen.preview, notice: seen.attachmentNotice });

/** The picker of photos and documents and the photo open over the conversation, drawn again only when they change. */
const AssistantAttachments = memo(function AssistantAttachments({ runtime, board: talk, composerRef, route }: AssistantAttachmentsProps) {
  const attachments = useAttachments(runtime);
  const { preview: shownPreview, notice } = useSeen(talk, pickerSeen);
  const board = useMemo(() => runtime.runSync(AttachmentPicker).board, [runtime]);
  const view = useStore(board);
  const state = attachments.state;
  const preview = shownPreview?.ticket === state?.preview ? shownPreview?.file : undefined;
  const [typedQuery, typeQuery] = useTyped(state?.query ?? "", (query) => {
    const event = { type: "setQuery", query } as const;
    return attachments.can(event) ? attachments.send(event) : undefined;
  });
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
        query={typedQuery}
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
        onSearch={typeQuery}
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
});

interface MailReviewDialogsProps {
  runtime: AssistantProps["runtime"];
  board: Board;
  open: boolean;
  type: (text: string) => void;
  composerRef: RefObject<HTMLTextAreaElement | null>;
}

const nothing = () => undefined;
const mailFailureTitle = { tooLarge: "Email too long to share", changed: "Review email again", unselected: "Open an email first" };

/** The questions about the mail open in Inbox: shown only while Ask Alpha is open, and drawn again only when they change. */
const MailReviewDialogs = memo(function MailReviewDialogs({ runtime, board, open, type, composerRef }: MailReviewDialogsProps) {
  const composer = useComposer(runtime, nothing);
  const mail = useMemo(() => runtime.runSync(MailQuestions), [runtime]);
  const review = useStore(mail);
  const acceptingMailRef = useRef<MailQuestion | undefined>(undefined);
  const attach = () => {
    const offeredAt = runtime.runSyncExit(Effect.flatMap(ComposerMachine, (machine) => machine.get()));
    if (offeredAt._tag !== "Success") return;
    const question = mail.snapshot().question;
    const offer = { type: "offer", kind: "Mail", revision: offeredAt.value.offeredAt + 1 } as const;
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
  const dismiss = () => {
    if (acceptingMailRef.current) return;
    const notice = mail.snapshot().question?.notice;
    mail.show({});
    if (notice) void runtime.runPromise(notice.dismiss());
  };
  const source = review.question?.review.source;
  return (
    <>
      <ConfirmDialog open={open && source !== undefined} title="Share this email with Alpha?" confirmLabel="Add to chat" screen="withheld" onConfirm={attach} onCancel={dismiss}>
        {source && <span className="block max-h-72 overflow-y-auto whitespace-pre-wrap [overflow-wrap:anywhere]">
          {source.subject || "(no subject)"}{"\n"}{source.from}{"\n"}{source.to.join(", ")}{"\n\n"}{source.bodyText}
        </span>}
      </ConfirmDialog>
      <ConfirmDialog open={open && review.failure !== undefined} title={review.failure === undefined ? "" : mailFailureTitle[review.failure]}
        confirmLabel="OK" onConfirm={dismiss} onCancel={dismiss} />
    </>
  );
});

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
  attachments: Pick<ReturnType<typeof useAttachments>, "can">,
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
    const subject = route.image && isCommsView(route.trail.at(-1)) ? (yield* CommsMachine.use((machine) => machine.get())).key : undefined;
    return JSON.stringify([route.trail, route.assistant, subject, context.revision, draft.binding.owner, draft.binding.conversation, draft.read.ticket]);
  }));
  return held._tag === "Success" ? held.value : undefined;
}

function removeAttachmentById(
  id: string,
  runtime: AssistantProps["runtime"],
  composer: Pick<ReturnType<typeof useComposer>, "can" | "send">,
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

/**
 * The board's words Ask Alpha draws around the field, and the pages a quote is read from: never the reply being written
 * nor the text being typed, so neither a streamed token nor a keystroke draws Ask Alpha again. The field reads what is
 * typed itself.
 */
const composerSeen = (seen: Seen) => ({
  pages: seen.pages, subjectDraft: seen.subjectDraft, files: seen.files, filesBinding: seen.filesBinding,
  transcript: seen.transcript, page: seen.page, attachmentNotice: seen.attachmentNotice, titles: seen.titles,
});
/** Whether nothing is typed, which decides whether a pull may start on the field. */
const typedBlank = (seen: Seen) => seen.typed === "";
const edit = { type: "edit", blank: false, long: false } as const;
const attachOne = { type: "attach", count: 1 } as const;
const unquote = { type: "unquote" } as const;
const stopEditing = { type: "stopEditing" } as const;
const nestedSheetStyle = {
  height: `clamp(13rem, var(--alpha-viewport-height, 100dvh) * 0.45, ${keyboardFloor}px)`,
  maxHeight: "max(10rem, var(--radix-dropdown-menu-content-available-height, 100dvh) - 4rem)",
};
/**
 * What Ask Alpha draws of the composer, and which of its events the rules allow now: never the draft's counts of edits
 * and saves, so a keystroke, and the save it starts and lands, leave Ask Alpha as it was.
 */
const composerDrawn = (writing: Writing | undefined) => writing === undefined ? undefined : {
  binding: writing.binding, notice: noticeOf(writing), offeredAt: writing.offeredAt,
  files: writing.editor.files, mail: writing.editor.mail, transcript: writing.editor.transcript, shown: writing.editor.shown,
  quote: writing.editor.quote, editing: writing.editor.editing,
  sendsWhenAskable: sendsOnceSaved(writing, true), sendsWhenNot: sendsOnceSaved(writing, false),
  editable: composerAllows(writing, edit), attachable: composerAllows(writing, attachOne),
  unquotable: composerAllows(writing, unquote), stopsEditing: composerAllows(writing, stopEditing),
};
/** Whether the picker could show a file open now. */
const previewable = (picking: ReturnType<typeof useAttachments>["state"]) => picking !== undefined && attachmentsAllow(picking, { type: "preview", attachment: 1 });
/** Whether search over every conversation could open now. */
const searchable = (finding: ReturnType<typeof useSearch>["state"]) => finding === undefined ? undefined : searchAllows(finding, { type: "openSearch" });
/** The resting dock follows the view drawn on this surface. A nested conversation owns its own composer. */
function dockForView(shell: Parameters<typeof dockForm>[0] | undefined, stow: Parameters<typeof dockForm>[1], inLayer: boolean) {
  const currentView = shell === undefined ? undefined : drawnView(currentSurface(), shell);
  const form = inLayer || !shell ? undefined : dockForm({ ...shell, trail: currentView === undefined ? [] : [currentView] }, stow);
  return { currentView, onComms: shell?.image === true && isCommsView(currentView), compact: form === "CompactPill", stowed: form === "StowedPill", hidden: form === "HiddenDock" };
}
/** Active voice controls sit above the communications bar, leaving its input reachable. */
const voiceOverCommsBar = "mb-[calc(max(clamp(1.5rem,6.8vw,1.75rem),calc(var(--alpha-safe-bottom,env(safe-area-inset-bottom))_+_0.75rem))_+_clamp(4rem,18vw,4.625rem)_+_0.5rem)]";
const dockSeen = (dock: ReturnType<typeof useDock>["state"]) => dock === undefined ? undefined : { stow: dock.stow, voice: dock.voice, placed: dock.placed, kept: dock.kept };
const commsSeen = (comms: ReturnType<typeof useComms>["state"]) => comms === undefined ? undefined : { key: comms.key, briefed: comms.briefed, requests: comms.requests, stage: comms.stage };
/** Whether the keyboard covers the composer and the height it leaves, which a resting sheet is sized within. */
const keyboardSeen = (canvas: Canvas | undefined) => canvas === undefined ? undefined : { covered: canvas.covered, visible: canvas.visible };
const contactSeen = (contact: ReturnType<typeof useContact>["state"]) => contact === undefined ? undefined : { opened: contact.opened, form: contact.form, contact: contact.contact, card: contact.card.ticket };

function visibleSubjectDraft(draft: Seen["subjectDraft"], view: {
  subject: string | undefined;
  chosen: number;
  revision: number;
  selectedContact: string | undefined;
  card: number | undefined;
}) {
  if (!draft) return undefined;
  const { target } = draft;
  if (target.about !== view.subject || target.chosen !== view.chosen || target.revision !== view.revision) return undefined;
  if (target.kind === "Contact") return target.person === view.selectedContact && target.card === view.card ? draft : undefined;
  return view.selectedContact === undefined ? draft : undefined;
}

function revealComposerField(field: HTMLTextAreaElement | null, visible: boolean) {
  if (!field) return;
  field.hidden = !visible;
  field.classList.toggle("hidden", !visible);
  if (visible) field.focus();
  else field.blur();
}

function commsDraftText(runtime: AssistantProps["runtime"], subject: string): string {
  const state = runtime.runSyncExit(Effect.flatMap(CommsMachine, (machine) => machine.get()));
  return state._tag === "Success" ? (state.value.requests.find((draft) => draft.about === subject)?.request ?? "") : "";
}

/** @model spec/app/assistant/index.md */
export function Assistant({ runtime, messageActions, speech, canReadAloud = false, onBack, calendarReview, contactReview, availabilityReview, messagingDrafts, reviewSelectedEmail }: AssistantProps) {
  const inLayer = use(LayerAssistantTarget) !== undefined;
  const conversation = useConversation(runtime);
  const attachments = useAttachments(runtime, previewable);
  const chats = useChats(runtime);
  const composer = useComposer(runtime, composerDrawn, shallow);
  const reply = useReply(runtime, nothing);
  const search = useSearch(runtime, searchable);
  const shell = useShell(runtime);
  const dock = useDock(runtime, dockSeen, shallow);
  const canvas = useCanvas(runtime, keyboardSeen, shallow);
  const comms = useComms(runtime, commsSeen, shallow);
  const contact = useContact(runtime, contactSeen, shallow).state;
  const board = useMemo(() => runtime.runSync(Effect.map(Talk, (talk) => talk.board)), [runtime]);
  const seen = useSeen(board, composerSeen);
  const blank = useSeen(board, typedBlank);
  const typed = useMemo<AssistantText>(() => ({ subscribe: board.subscribe, snapshot: () => board.snapshot().typed }), [board]);
  const mail = useMemo(() => runtime.runSync(MailQuestions), [runtime]);
  const composerRef = useRef<HTMLTextAreaElement>(null);
  const focusOnRevealRef = useRef(false);
  const { voice: renderVoice, voicePanel: renderDictation, interim, ...speechProps } = speech ?? {};
  const keyboardOwner = useCallback(() => keyboardScope(runtime), [runtime]);
  const { onDictationKeyboard, takeFocus } = useTalkKeyboard(composerRef, keyboardOwner);
  const voicePanel = renderDictation?.(onDictationKeyboard);
  const { currentView, onComms, compact, stowed, hidden } = dockForView(shell.state, dock.state?.stow ?? "Resting", inLayer);
  const assistantDetent = shell.state?.assistant ?? "Bar";
  const voice = voicePanel ?? renderVoice?.({ compactDock: compact, atBar: assistantDetent === "Bar" });
  const voiceOverBar = hidden && Boolean(voice);
  const composerField = useCallback((element: HTMLTextAreaElement | null) => {
    composerRef.current = element;
    if (element && !compact && assistantDetent === "Typing" && focusOnRevealRef.current) {
      focusOnRevealRef.current = false;
      element.focus();
    }

    takeFocus(element);
  }, [assistantDetent, compact, takeFocus]);
  const { drawn: live, underlay, leaving, style: sheetStyle, ref: sheetRef, gesture, done } = useSheetFollow({
    send: dock.send, kept: dock.state?.kept ?? 0, canvas, detent: assistantDetent, pill: compact || stowed, comms: onComms, voice: dock.state?.voice ?? false,
    canLand: (detent) => detent === assistantDetent || shell.can({ type: "raise", detent }) || shell.can({ type: "goBack" }),
  });
  const [talking, shown, writing] = [conversation.state, chats.state, composer.state];
  const searchRoute = shell.state?.route;
  const beginSearch = searchRoute === undefined ? undefined : () => void runtime.runPromiseExit(openChatSearch(searchRoute));
  const returnSearchFocus = useCallback(() => {
    const finding = runtime.runSyncExit(Effect.flatMap(SearchMachine, (machine) => machine.get()));
    const origin = finding._tag === "Success" ? finding.value.origin : undefined;
    if (origin?.tag !== "ContactDock") focusChatActions(composerRef.current);
    else if (origin.route === searchRoute) document.getElementById(contactChatActionsId(origin.route, origin.person))?.focus();
  }, [runtime, searchRoute]);
  const searchHistory = beginSearch !== undefined && search.state === true ? beginSearch : undefined;
  const subject = onComms ? comms.state?.key : undefined;
  const priorStage = comms.state?.stage.at(-1);
  const returnTo = priorStage === undefined ? undefined : commsViewOf(priorStage.app);
  const open = dockOpen(assistantDetent);
  const canPreview = attachments.state;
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
    const current = subject === undefined ? board.snapshot().typed : commsDraftText(runtime, subject);
    type(current.trim() === "" ? board.lastSent : `${current}\n${board.lastSent}`);
  }, [board, runtime, subject, type]);
  const briefed = subject !== undefined && comms.state?.briefed === subject && currentView === "Phone";
  const briefing = useMemo(() => {
    const brief = subject !== undefined && briefed ? runtime.runSync(Effect.flatMap(CommsBriefing, (reading) => reading.forSubject(subject))) : "";
    return brief === "" ? undefined : <AssistantNoticeCard key={`briefing:${subject}`} title="Phone" detail={brief} />;
  }, [briefed, runtime, subject]);
  const quotedLine = shown && writing ? board.line(shown.chosen, writing.quote) : undefined;
  const quoted = quotedLine === undefined ? undefined : quotedWords(quotedLine);
  if (conversation.cause || chats.cause || composer.cause || reply.cause) return <Alert variant="destructive" className="m-4">Couldn’t open Ask Alpha</Alert>;
  if (!talking || !shown || !writing || search.state === undefined) return null;
  const startNew = startConversation(inFlight(talking.turn), false, 0);
  const newChat = shown.chosen === 0;
  const sends = askable(talking) ? writing.sendsWhenAskable : writing.sendsWhenNot;
  const request = subject === undefined ? "" : (comms.state?.requests.find((draft) => draft.about === subject)?.request ?? "");
  const selectedContact = currentView === "Contacts" && contact?.opened && contact.form === "Shut" ? contact.contact : undefined;
  const subjectDraft = visibleSubjectDraft(seen.subjectDraft, { subject, chosen: shown.chosen, revision: talking.context.revision, selectedContact, card: contact?.card });
  const subjectFiles = subjectDraft?.files ?? [];
  const sendable = subject !== undefined
    ? (request.trim() !== "" || subjectFiles.length > 0) && request.length <= textLimit && askable(talking) && (!newChat || chats.can(startNew))
    : newChat ? sends && chats.can(startNew) : sends;
  const notice = writing.notice;
  const draftFiles = sameBinding(seen.filesBinding, writing.binding) ? seen.files : [];
  const transcriptTitle = sameBinding(seen.transcript?.binding, writing.binding) ? seen.transcript?.offered.title : undefined;
  const pageLabel = sameBinding(seen.page?.binding, writing.binding) ? seen.page?.offered.label : undefined;

  const send = () => {
    if (currentView === "Inbox" && searchRoute !== undefined && writing.editing === 0 && !mail.attached()
      && reviewSelectedEmail?.({ route: searchRoute, text: board.snapshot().typed })) return;
    if (!open) openSheet();
    if (subject !== undefined) {
      const reviewed = subjectDraft !== undefined && searchRoute !== undefined ? { draft: subjectDraft, route: searchRoute } : undefined;
      void runtime.runPromise(askComms({ about: subject, text: request, reviewed }));
      return;
    }
    if (newChat) {
      void runtime.runPromise(startAndSend(startNew));
      return;
    }
    void runtime.runPromise(holdAndSend());
  };
  const view = talking.context.showing.tag === "App" ? talking.context.showing.view : "Home";
  const full = assistantDetent === "Full";
  const textAsk = shell.state?.textAsk.tag === "TextAskVisit";
  const raiseAll = (asks: ReturnType<typeof dockTouched>) => {
    for (const ask of asks) if (ask.tag === "Raise" && shell.can({ type: "raise", detent: ask.detent })) void shell.send({ type: "raise", detent: ask.detent });
  };
  const openSheet = () => { void runtime.runPromise(openDockSheet); };
  const draftDue = () => {
    if (onComms) return false;
    const current = runtime.runSyncExit(Effect.flatMap(ComposerMachine, (machine) => machine.get()));
    return current._tag === "Success" && draftCardOf(current.value, board.snapshot().mending) !== undefined;
  };
  const touchedAsks = () => dockTouched(assistantDetent, draftDue());
  const revealComposer = () => {
    if (draftDue()) {
      raiseAll(touchedAsks());
      return;
    }
    const typing = { type: "raise", detent: "Typing" } as const;
    if (!shell.can(typing)) return;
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
  const draftEditable = writing.editable;
  const pullFromField = shell.state && browserFieldPull(shell.state, blank, draftEditable);
  const handle = (variant: DockHandleProps["variant"]) => shell.state ? <DockHandle send={dock.send} variant={variant} gesture={gesture} done={done} /> : undefined;
  const grabber = handle(open ? "handle" : "mark");
  const scrim = !inLayer && !onComms && !live && !dock.state?.voice && currentView !== "Camera" && (assistantDetent === "Sheet" || assistantDetent === "Typing");

  return (
    <>
      <AssistantAttachments runtime={runtime} board={board} composerRef={composerRef} route={searchRoute} />
      {!inLayer && onComms && full && <DragStrip gesture={gesture}><CommsTarget runtime={runtime} placement="strip" /></DragStrip>}
      {scrim ? <ChatScrim typing={assistantDetent === "Typing"} field={composerRef} onLower={() => { if (shell.can(back)) void shell.send(back); }} /> : null}
      {(inLayer || !onComms || open || leaving || voiceOverBar) && <AssistantConversation
        ref={sheetRef}
        data-alpha-dragging={live ? "true" : undefined}
        data-alpha-typing={assistantDetent === "Typing" ? "" : undefined}
        voicePanel={voicePanel}
        detent={live && !onComms ? "sheet" : assistantDetent === "Full" ? "full" : assistantDetent === "Sheet" ? "sheet" : "bar"}
        underlay={underlay && !onComms && !inLayer ? currentView !== undefined && currentView !== "Browser" ? "pill" : "bar" : undefined}
        inert={leaving || undefined}
        barDrag={shell.state && !inLayer ? { onStart: gesture.onPress, onDrag: gesture.onDrag, onRelease: gesture.onRelease, onCancel: gesture.onCancel, from: compact || stowed ? "pill" : "bar",
          onLift: () => { void dock.send({ type: "press", detent: assistantDetent, now: untimed }).then(() => dock.send({ type: "lift", now: untimed })); } } : undefined}
        className={inLayer ? "relative min-h-0 w-full rounded-panel shadow-none" : onComms ? (full ? "relative w-full pt-1 in-data-[alpha-native]:pt-1" : "relative w-full") : open || live ? "fixed inset-x-0 bottom-0 mx-auto max-w-md" : compact || stowed ? "pointer-events-none sticky bottom-0" : "sticky bottom-0"}
        style={inLayer ? (open ? nestedSheetStyle : undefined) : onComms && !live && full ? { ...sheetStyle, height: "calc(var(--alpha-viewport-height, 100dvh) - var(--alpha-safe-top, 0px) - 52px)" } : sheetStyle}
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
          onResize: textAsk || inLayer ? undefined : assistantDetent === "Full"
            ? (shell.can(back) ? () => void shell.send(back) : undefined)
            : shell.can({ type: "raise", detent: "Full" }) ? () => void shell.send({ type: "raise", detent: "Full" }) : undefined,
          grabber: textAsk || inLayer ? undefined : open ? grabber : live ? handle("handle") : undefined,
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
        transcript={<LiveTranscript runtime={runtime} messageActions={messageActions} calendarReview={calendarReview}
          contactReview={contactReview} availabilityReview={availabilityReview} messagingDrafts={messagingDrafts} canReadAloud={canReadAloud}
          onPreview={canPreview ? preview : undefined} open={open} visible={open || (live && !leaving && !onComms)} interim={interim} retry={retryLastSent} briefing={briefing} draftCard={!onComms} />}
        composer={{
          ...speechProps,
          className: compact || stowed || voiceOverBar ? cn("[&>div]:pointer-events-auto [&>section]:pointer-events-auto", voiceOverBar && voiceOverCommsBar) : undefined,
          ...(live && !open ? { variant: "bar" as const } : {}),
          voice,
          onDictate: onComms || inFlight(talking.turn) || !speech?.onDictate ? undefined : () => {
            openSheet();
            speech.onDictate?.();
          },
          fieldRef: composerField,
          fieldPull: pullFromField && !inLayer ? {
            ...gesture,
            onLift: () => { void dock.send({ type: "fieldLift", now: untimed }); },
          } : undefined,
          value: subject === undefined ? typed : request,
          onValueChange: type,
          placeholder: onComms ? "Ask Alpha" : undefined,
          leading: onComms ? <CommsTarget runtime={runtime} placement="composer" /> : undefined,
          closed: subject === undefined && !draftEditable,
          notice: notice === undefined || onComms ? undefined : { status: notice },
          unavailable: !talking.ready ? "away" : talking.context.sensitive ? "sensitive" : undefined,
          attachments: onComms ? subjectFiles.map(chip) : waiting(writing, draftFiles, transcriptTitle, pageLabel),
          onPreviewAttachment: canPreview ? previewAttachment(onComms ? subjectFiles : draftFiles, preview) : undefined,
          quote: onComms ? undefined : quoted,
          editing: !onComms && writing.editing > 0,
          opener: !open ? grabber : undefined,
          onOpen: !open && !grabber ? openSheet : undefined,
          onType: compact ? revealComposer : undefined,
          onShow: stowed ? () => { void dock.send({ type: "show", now: untimed }); } : undefined,
          // spec/app/assistant/dock.md, "A bar or pill a drag left in place changes between them without an entrance until the sheet next opens"
          still: dock.state?.placed === true,
          onSend: sendable && !inFlight(talking.turn) ? send : undefined,
          onStop: conversation.can({ type: "stop" }) ? () => void conversation.send({ type: "stop" }) : undefined,
          stopping: talking.turn.stopping,
          onAttach: selectedContact !== undefined && searchRoute !== undefined && subjectFiles.length < maxFiles && !inFlight(talking.turn)
            ? () => { void runtime.runPromise(openContactAttachmentPicker(searchRoute, selectedContact)); }
            : !onComms && writing.attachable ? () => {
              openLiveAttachments(runtime, attachments, board);
            } : undefined,
          onTakePhoto: !onComms && !inLayer && !textAsk && writing.attachable ? () => {
            void runtime.runPromise(openChatCamera());
          } : undefined,
          onFocusField: () => raiseAll(touchedAsks()),
          onBlur: assistantDetent === "Typing" && !onComms ? (event) => {
            const next = event.relatedTarget;
            if (next instanceof Element && (event.currentTarget.contains(next) || next.closest("[role='menu'], [role='dialog'], [role='alertdialog']"))) return;
            void runtime.runPromise(restTyping);
          } : undefined,
          onSearch: searchHistory,
          onRemoveAttachment: onComms ? subjectDraft === undefined || inFlight(talking.turn) ? undefined : (id) => {
            void runtime.runPromise(removeSubjectFile(subjectDraft.target, id));
          } : (id) => removeAttachmentById(id, runtime, composer, mail),
          onUnquote: writing.unquotable ? () => void composer.send(unquote) : undefined,
          onStopEditing: writing.stopsEditing ? () => void composer.send(stopEditing) : undefined,
        }}
      />}
      <MailReviewDialogs runtime={runtime} board={board} open={!onComms && open} type={type} composerRef={composerRef} />
      <HistorySheets runtime={runtime} board={board} returnSearchFocus={returnSearchFocus} />
    </>
  );
}
