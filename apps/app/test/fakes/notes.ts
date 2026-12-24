// spec/app/notes/index.md, "Story: See my notes"; spec/app/notes/index.md, "The agent opens the one note the owner named, as the list last read it, once for the owner's current request, and is told whether it opened"
import { CleanupReceipt, TrashErase, parseNoteFormat, recordingIdPattern } from "@elizaos/plugin-notes-client";
import type { NotesSnapshot, NotesTrashRecordingCleanup, StickyNote } from "@elizaos/plugin-notes-client";
import { Schema } from "effect";
import { type Faked, rejection } from "./phone.ts";
import { type Route, servedUnder } from "./routes.ts";

/** The recording Android's Notes recorder holds, as its `status` reports it. */
export interface Tape {
  state: "idle" | "recording" | "paused" | "stopped";
  recordingId?: string;
  binding?: { readonly ownerDigest: string; readonly folderId: string | null };
  stopReason?: string;
  /** The audio heard so far; a journey moves it on as the microphone hears. */
  durationMs: number;
  segments: { readonly segmentId: string; readonly durationMs: number }[];
}

/** The agent's notes store as the fake agent holds it; a journey changes it between steps. */
export interface NotesScene {
  notes: StickyNote[];
  revision: number;
  owner: string;
  ownerIdentity: string;
  trash: NonNullable<NotesSnapshot["trash"]>;
  creations: Map<string, string>;
  /** The recordings of notes erased for good that their phone has not confirmed gone, as the agent keeps them. */
  recordingCleanup?: NotesTrashRecordingCleanup[];
  /** The recordings the phone has kept, by id. An erased one leaves what the phone knows of it, under the operation that erased it, as `RecordingStore` does. */
  readonly audio: Map<string, { readonly noteId: string; readonly durationMs: number; readonly erased?: string }>;
  /** Android's Notes recorder: the tape it holds across restarts of Alpha, and each start or command it was given, in order. */
  tape: Tape;
  readonly told: string[];
  /** Each text Android's note documents picker wrote to the file the owner picked, in order, where the scene has no `documents`. */
  readonly saved: { readonly handle: string; readonly text: string }[];
  /** Reports the tape as it is now, as Android's recorder does when it changes by itself. */
  tapeChanged: () => void;
  /** The owner presses Pause or Resume in the recording's notification, which Android carries out without Alpha. */
  notification: (action: "Pause" | "Resume", publish?: boolean) => void;
  /** Android's recorder hears `heardMs` more and closes the segment being written, as it does every 27 s while recording, also with Alpha closed. */
  rollover: (heardMs: number) => void;
  playing?: { readonly audioId: string; readonly noteId: string; readonly offsetMs: number };
  playGate?: Promise<void>;
  preparingPlayback?: boolean;
  tellPlaybackStarted?: () => void;
  /** Whether a read of the store fails, as an agent without its notes answers. */
  failing: boolean;
  /** Number of initial /api/auth/me probes to fail with 503 before answering. */
  authMeFailures?: number;
  beforeOwnerAuth?: () => Promise<void>;
  beforeOwnerCapabilities?: () => Promise<void>;
  /** Whether a write to the store fails while reads still answer, as an agent that cannot change its notes answers. */
  refusing: boolean;
  deleteAtRevision?: boolean;
  refuseDiscardId?: string;
  deleteRequests?: Array<{ readonly id: string; readonly expectedRevision: number | undefined }>;
  /** The note a claim of a prepared saved-note editor names, as eliza's view host hands it to the renderer it is bound to. */
  target?: string;
  restoreRequests?: string[];
  updateRequests?: string[];
  interactGate?: Promise<void>;
  interactions?: string[];
  /** Holds each command Android's recorder is given until it settles, as a phone that has not yet carried it out. */
  commandGate?: Promise<void>;
  statusGate?: Promise<void>;
  /** Holds each deletion sent to the store, in place of `interactGate`, until it settles. */
  discardGate?: Promise<void>;
  /** Holds each read of the store until it settles. */
  stateGate?: Promise<void>;
  viewClaimGate?: Promise<void>;
  viewClaimRefused?: boolean;
  /** Whether Android fails to confirm that playback stopped, as a player that did not answer its halt. */
  haltRefused?: boolean;
  haltGate?: Promise<void>;
  /** Each claim and result a renderer sent eliza's views routes, in order. */
  readonly views: { readonly path: "claim" | "result"; readonly body: Record<string, unknown> }[];
  /** Android's microphone and a recorder that runs on the wall clock, where a capture records on the phone; without it the microphone is granted and `tape` is the recorder. */
  microphone?: PhoneMicrophone;
  /** The notes this phone kept before Alpha's agent kept them, where it has any. */
  previous?: PreviousStore;
  /** What Android's document picker answers, where a capture sets it; without it the owner picks a new file at once. */
  documents?: PhoneDocuments;
  /** Whether Android confirms each erasure of a recording asked of it; otherwise it refuses them. */
  purges?: boolean;
  /** Tells the page what the recorder holds now, as Android does when the owner uses the recording's notification. */
  tellRecorder?: () => void;
  /** Ends the recording that plays, as one played to its end. */
  endPlaying?: () => void;
}

/** A note of the phone's old store, as its JSON holds it. */
export interface OldNote {
  readonly id: string;
  readonly kind: "text" | "list" | "voice" | "link";
  readonly title: string;
  readonly body?: string;
  readonly items?: readonly { readonly t: string; readonly done?: boolean }[];
  readonly lines?: readonly { readonly t: string }[];
  readonly url?: string;
}

/** The phone's old notes and their old Recently deleted, null where the phone has no such store; a failing read rejects both. */
export interface PreviousStore {
  records: readonly OldNote[] | null;
  trash: readonly OldNote[] | null;
  failing: boolean;
}

type Grant = "prompt" | "granted" | "denied";

/** The microphone grant Android reports, its prompt while open, how often its Settings were opened, and the one tape it records. */
export interface PhoneMicrophone {
  grant: Grant;
  /** Answers Android's open prompt; a journey calls it as the person would tap Allow or Don't allow. */
  answer?: (grant: Exclude<Grant, "prompt">) => void;
  prompts: number;
  settings: number;
  tape?: { readonly recordingId: string; readonly ownerDigest: string; readonly folderId: string | null; state: "recording" | "paused" | "stopped"; heldMs: number; since: number; stopReason?: string; /** How long each segment is that was closed before the recorder was last stopped. */ segments?: number[]; /** Whether Alpha had already handed this recording to the store. */ saving?: boolean };
  /** Holds a recording's start until it settles, as a microphone slow to open. */
  startGate?: Promise<void>;
}

/** What the picker answers: at once, or held open until a journey calls `answer`; and each text written to a picked file. */
export interface PhoneDocuments {
  held: boolean;
  next: { readonly status: "picked" | "cancelled" | "unreadable"; readonly text?: string; readonly handle?: string };
  answer?: (result: PhoneDocuments["next"]) => void;
  readonly picks: { readonly importing: boolean; readonly title: string }[];
  readonly written: { readonly handle: string; readonly text: string }[];
  /** What Android answers a write to a picked file with, where it is not "exported". */
  wrote?: "failed" | "unverified";
}

/** What a VIEWS action that prepared a navigation for `clientId` hands back in a reply (`.eliza/packages/agent/src/views/show-action.vibe`). */
export function prepared(clientId: string, viewId: string, saved: boolean) {
  const navigationBinding = { requestId: `request-${viewId}`, clientId, viewId, viewType: "gui", installationId: "alpha" };
  return { action: "VIEWS", data: { actionName: "VIEWS", values: { mode: "show", viewId, ...(saved ? { subview: "saved-note-v1" } : {}), completedActionDelivered: false, completedActionHandoffId: navigationBinding.requestId, navigationPrepared: true, navigationBinding } } };
}

const hour = 3_600_000;
const day = 24 * hour;
const iso = (at: number) => new Date(Math.floor(at / 1000) * 1000).toISOString();

/** A note of the store, made and last changed at `at`. */
/** The recording the dev server's "Design sync" keeps, on the agent and on the fake phone alike, so it plays. */
export const developedRecording = { noteId: "sync", audioId: "sync-recording", durationMs: 408_000 } as const;

export function note(id: string, title: string, body: string, at: number, format?: StickyNote["format"]): StickyNote {
  return { id, title, body, color: "yellow", ...(format === undefined ? {} : { format }), createdAt: iso(at), updatedAt: iso(at) };
}

/** The reference phone's notes, newest first as its list shows them, with the times placed back from `now`. */
export function notesScene(now = Date.now()): NotesScene {
  const lastYear = new Date(now).getMonth() < 8 ? 1 : 0;
  const september = new Date(new Date(now).getFullYear() - lastYear, 8, 22, 18, 30).getTime();
  return {
    revision: 6,
    failing: false,
    refusing: false,
    views: [],
    owner: "agent-owner",
    ownerIdentity: "cloud-owner",
    trash: [],
    creations: new Map(),
    audio: new Map(),
    tape: { state: "idle", durationMs: 0, segments: [] },
    told: [],
    saved: [],
    tapeChanged: () => {},
    notification: () => {},
    rollover: () => {},
    notes: [
      note("enclave", "Enclave launch", "Confirm attestation flow\nShip the keys-on-device doc\nDry run Friday", now - 20 * 60_000, { kind: "text", data: { pinned: true } }),
      note("sync", "Design sync", "", now - hour, {
        kind: "voice",
        data: {
          audio: { durationMs: 408_000 },
          lines: [
            { s: "Maya Chen", t: "Okay, lock screen first. Notifications stay as icons until you unlock.", at: 0 },
            { s: "me", t: "Agreed. Voice still works locked, but the answers stay vague.", at: 42 },
            { s: "Sam Okafor", t: "What about the chat over other apps?", at: 90 },
            { s: "Maya Chen", t: "Four heights. Pill, input, half, full. You drag between them.", at: 125 },
            { s: "me", t: "Let's cut the mark button from the recorder. Nobody used it.", at: 190 },
            { s: "Sam Okafor", t: "I'll wire the new recorder into Notes by Thursday.", at: 242 },
            { s: "Maya Chen", t: "I'll send the prototype to the team tonight.", at: 315 },
            { s: "me", t: "And I'll book a review with Jordan for next week.", at: 390 },
          ],
          summary: ["Notifications stay as icons until unlock", "Voice works while locked; answers stay vague", "Chat has four heights: pill, input, half, full", "The recorder drops the mark button"],
          actions: [{ t: "Sam · wire the recorder into Notes by Thursday", done: false }, { t: "Maya · send the prototype to the team tonight", done: true }, { t: "Book a review with Jordan next week", done: false }],
        },
      }),
      note("groceries", "Groceries", "", now - 2 * hour, {
        kind: "list",
        data: { items: [{ t: "Oat milk", done: true }, { t: "Espresso beans", done: false }, { t: "Lemons", done: false }, { t: "Sourdough from Tartine", done: false }] },
      }),
      note("agents", "The case for on-device agents", "", now - 3 * day, {
        kind: "link",
        data: {
          url: "https://news.example/on-device-agents",
          domain: "news.example",
          clips: ["Keys held on the device change what an assistant can be trusted with.", "Latency drops below the threshold where talking feels like thinking.", "The phone becomes the agent's body, not just its screen."],
        },
      }),
      note("gifts", "Gift ideas · Priya", "Film camera, ceramics class.\nShe mentioned the print show at SFMOMA.", now - 4 * day),
      note("landlord", "Radiator", "Call the landlord Friday. Bedroom radiator clanks all night.", september),
    ],
  };
}

/** About what `AlphaNoteRecorder.SEGMENT_BYTES` holds of 64 kbit/s audio. */
const segmentMs = 22_000;

type PhoneTape = NonNullable<PhoneMicrophone["tape"]>;

/** How long `tape` has recorded, its pauses left out. */
const durationOf = (tape: PhoneTape) => tape.heldMs + (tape.state === "recording" ? Date.now() - tape.since : 0);

const total = (segments: readonly number[]) => segments.reduce((sum, one) => sum + one, 0);

/** The segments `tape` has finished, and how long the one being written is. */
function cut(tape: PhoneTape) {
  const closed = tape.segments ?? [];
  const since = durationOf(tape) - total(closed);
  const full = Math.floor(since / segmentMs);
  return { segments: [...closed, ...Array.from({ length: full }, () => segmentMs)], writing: since - full * segmentMs };
}

/** The recorder stopped writing: the segment being written is closed into the tape, or lost with it. */
function stopWriting(tape: PhoneTape, kept: boolean) {
  const { segments, writing } = cut(tape);
  tape.segments = kept && writing > 0 ? [...segments, writing] : segments;
  Object.assign(tape, { heldMs: total(tape.segments), since: Date.now() });
}

/** A recording a previous process left comes back paused with its finished segments, as `AlphaNoteRecorder.recover` finds it; one with none does not. */
function recover(mic: PhoneMicrophone) {
  if (mic.tape === undefined) return;
  Object.assign(mic.tape, { heldMs: durationOf(mic.tape), since: Date.now(), state: "paused" });
  delete mic.tape.stopReason;
  stopWriting(mic.tape, false);
  if (mic.tape.heldMs === 0) delete mic.tape;
}

/** The tape Android reports for `mic`'s recording, in segments as `AlphaNoteRecorder` cuts them: a pause or a stop closes the one being written, and a microphone that failed loses it. */
function tapeOf(mic: PhoneMicrophone) {
  const tape = mic.tape;
  if (tape === undefined) return { state: "idle" };
  if (tape.state !== "recording") stopWriting(tape, tape.state !== "stopped" || tape.stopReason !== "error");
  const durationMs = durationOf(tape);
  const segments = cut(tape).segments.map((one, at) => ({ segmentId: `${tape.recordingId}-s${at}`, durationMs: one }));
  const peak = tape.state === "recording" ? 0.35 + 0.3 * Math.abs(Math.sin(Date.now() / 170)) : 0;
  return { state: tape.state, recordingId: tape.recordingId, binding: { ownerDigest: tape.ownerDigest, folderId: tape.folderId }, durationMs, segments, peak, ...(tape.state === "stopped" ? { stopReason: tape.stopReason ?? "user" } : {}), ...(tape.saving === true ? { canonicalSavePending: true } : {}) };
}

/** Android's microphone prompt and recorder, as `AlphaNotes` answers for them: `publish` tells the page what the recorder holds after each change, before the call that made it answers. */
function recorder(mic: PhoneMicrophone, audio: NotesScene["audio"], publish: () => void) {
  recover(mic);
  const published = () => {
    publish();
    return tapeOf(mic);
  };
  return {
    permission: () => Promise.resolve({ grant: mic.grant }),
    requestMicrophone: () => {
      mic.prompts += 1;
      if (mic.grant !== "prompt") return Promise.resolve({ grant: mic.grant });
      return new Promise<{ grant: Grant }>((resolve) => {
        mic.answer = (grant) => {
          mic.grant = grant;
          delete mic.answer;
          resolve({ grant });
        };
      });
    },
    settings: () => {
      mic.settings += 1;
      return Promise.resolve();
    },
    status: () => Promise.resolve(tapeOf(mic)),
    start: async ({ ownerDigest, folderId }: { ownerDigest: string; folderId?: string }) => {
      await mic.startGate;
      if (mic.grant !== "granted" || (mic.tape !== undefined && mic.tape.state !== "stopped")) throw rejection("The recorder is busy");
      mic.tape = { recordingId: `phone-recording-${Date.now()}`, ownerDigest, folderId: folderId ?? null, state: "recording", heldMs: 0, since: Date.now() };
      return published();
    },
    command: ({ recordingId, command }: { recordingId: string; command: "Pause" | "Resume" | "End" }) => {
      const tape = mic.tape;
      if (tape?.recordingId !== recordingId) return Promise.reject(rejection("No such recording"));
      if (command === "Resume" && (tape.saving === true || mic.grant !== "granted")) return Promise.reject(rejection("The recording is unavailable"));
      const running = tape.state === "recording";
      if (command === "Pause" ? !running : command === "Resume" && running) return Promise.resolve(tapeOf(mic));
      if (running) stopWriting(tape, true);
      else tapeOf(mic);
      if (command === "Resume") delete tape.stopReason;
      Object.assign(tape, { since: Date.now(), state: command === "Pause" ? "paused" : command === "Resume" ? "recording" : "stopped" });
      return Promise.resolve(published());
    },
    retain: ({ recordingId, noteId }: { recordingId: string; noteId: string }) => {
      const tape = mic.tape;
      if (tape?.recordingId !== recordingId || audio.get(recordingId)?.erased !== undefined) return Promise.reject(rejection("No such recording"));
      const durationMs = durationOf(tape);
      audio.set(recordingId, { noteId, durationMs });
      return Promise.resolve({ audioId: recordingId, noteId, durationMs });
    },
    discard: ({ recordingId }: { recordingId: string }) => {
      if (mic.tape?.recordingId !== recordingId) return Promise.reject(rejection("The recording changed"));
      delete mic.tape;
      publish();
      return Promise.resolve();
    },
  };
}

/** The phone's old stores as Android reads them: the records under the version 1 envelope of version 2 records, the trash as version 1 entries. */
function previousOf(scene: NotesScene) {
  return {
    previousExists: () => Promise.resolve({ present: scene.previous !== undefined }),
    readPrevious: ({ area }: { area: "records" | "trash" | "folders" }) => {
      const store = scene.previous;
      if (store === undefined) return Promise.resolve({ text: null });
      if (store.failing) return Promise.reject(rejection("The notes from before couldn't be read"));
      const text = area === "records" && store.records !== null
        ? JSON.stringify({ version: 1, currentRaw: JSON.stringify({ version: 2, records: store.records }) })
        : area === "trash" && store.trash !== null ? JSON.stringify({ version: 1, entries: store.trash.map((one) => ({ note: one })) }) : null;
      return Promise.resolve({ text });
    },
  };
}

/** Android's note documents picker (`AlphaNoteDocumentsPlugin.java`): as the scene's `documents` answer, or, without them, the owner picks a new file at once and `write` keeps the text in `saved` and answers exported. */
export function alphaNoteDocuments(scene: NotesScene): Faked {
  return () => ({
    pick: ({ importing, title }: { importing: boolean; title: string }) => {
      const documents = scene.documents;
      if (documents === undefined) return Promise.resolve(importing ? { status: "cancelled" } : { status: "picked", handle: `content://documents/${encodeURIComponent(title)}.txt` });
      documents.picks.push({ importing, title });
      if (!documents.held) return Promise.resolve(documents.next);
      return new Promise<PhoneDocuments["next"]>((resolve) => {
        documents.answer = (result) => {
          delete documents.answer;
          resolve(result);
        };
      });
    },
    write: ({ handle, text }: { handle: string; text: string }) => {
      (scene.documents?.written ?? scene.saved).push({ handle, text });
      return Promise.resolve({ status: scene.documents?.wrote ?? "exported" });
    },
  });
}

/** What the phone's agent says of a recording's cleanup, as `ResidentDigestChannel.recordingCleanup` asks it. */
async function cleaned(phase: "prepare" | "confirm", { operationId, noteId, audioId, deletedAt }: NotesTrashRecordingCleanup): Promise<unknown> {
  const answer = await servedUnder("/agent")(new Request(`http://agent.phone${nativeCleanup}`, {
    method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ phase, receipt: { operationId, noteId, audioId, deletedAt } }),
  }));
  return ((await answer.json()) as { status?: unknown }).status;
}

/** A deletion operation's identity, as `RecordingStore.operation` admits it. */
const operation = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

/**
 * The retained Notes recordings as the Android host reports them. As `AlphaNoteRecorder.java` does, it refuses a Start
 * while a recording is open, until that one is discarded (line 136), and reports each change it makes to the tape before
 * answering (`publish()` at lines 146, 221, 231, 237 and 268, sent on by `AlphaNotesPlugin.java` line 84); it discards
 * only the recording it holds (`AlphaNotesPlugin.java` line 165). The notification's Pause pauses a recording that is
 * recording, and its Resume goes on with a paused one only while no call holds the phone's audio
 * (`AlphaNoteRecordingService.java` lines 82-86 and 101-104, `AlphaNotesPlugin.java` lines 67-72), each through the
 * recorder's own pause or resume, which writes the segment so far on a pause and reports the change
 * (`AlphaNoteRecorder.java` lines 221 and 229-231). The fake's phone is unlocked, has the microphone granted, holds the
 * notification for the recording it shows and has no save of it unconfirmed, so the service's other checks pass. A
 * rollover closes the segment being written only while recording and reports it (`AlphaNoteRecorder.java` lines 169-176),
 * and the recorder and its notification outlive Alpha, so what they do while Alpha is closed is reported to no one. Where
 * the scene has a `microphone`, its prompt and recorder answer in place of `tape`.
 */
export function alphaNotes(scene: NotesScene, calling: () => boolean): Faked {
  return (emit, onUnplug) => {
    let finish: ((result: { ok: boolean }) => void) | undefined;
    let plugged = true;
    const reading = () => scene.tape.state === "idle" ? { state: "idle" } : structuredClone(scene.tape);
    const changed = () => {
      if (plugged) emit("recordingChanged", scene.microphone === undefined ? reading() : tapeOf(scene.microphone));
    };
    const written = () => {
      const heard = scene.tape.durationMs - scene.tape.segments.reduce((sum, one) => sum + one.durationMs, 0);
      if (heard > 0) scene.tape.segments.push({ segmentId: `${scene.tape.recordingId}-${scene.tape.segments.length + 1}`, durationMs: heard });
    };
    const told = (recordingId: string, command: string, change: () => void) => {
      const carry = () => {
        if (recordingId !== scene.tape.recordingId || scene.tape.state === "idle") return Promise.reject(rejection("No such recording"));
        scene.told.push(command);
        const before = scene.tape.state;
        change();
        if (command === "End" || scene.tape.state !== before) changed();
        return Promise.resolve(reading());
      };
      return scene.commandGate === undefined ? carry() : scene.commandGate.then(carry);
    };
    const notified = (action: "Pause" | "Resume", publish = true) => {
      if (scene.tape.state !== (action === "Pause" ? "recording" : "paused") || action === "Resume" && calling()) return;
      if (action === "Pause") written();
      scene.tape.state = action === "Pause" ? "paused" : "recording";
      if (publish) changed();
    };
    const rolled = (heardMs: number) => {
      if (scene.tape.state !== "recording") return;
      scene.tape.durationMs += heardMs;
      written();
      changed();
    };
    let playbackTurn = 0;
    const ended = (ok: boolean) => {
      delete scene.playing;
      finish?.({ ok });
      finish = undefined;
    };
    scene.tapeChanged = changed;
    scene.tellRecorder = changed;
    scene.notification = notified;
    scene.rollover = rolled;
    scene.endPlaying = () => { ended(true); };
    onUnplug?.(() => {
      plugged = false;
    });
    return {
      /** As `AlphaNotesPlugin.purge` does it: the agent must hold the receipt, the phone the note's own recording, not erased by another operation, and the agent take the phone's word that it is gone. */
      purge: async (receipt: NotesTrashRecordingCleanup) => {
        if (scene.purges !== true || (await cleaned("prepare", receipt)) !== "pending") throw rejection("The recording was not erased");
        const { audioId, noteId, operationId } = receipt;
        if (scene.playing?.audioId === audioId) ended(false);
        const kept = scene.audio.get(audioId);
        if (!operation.test(operationId) || kept?.noteId !== noteId || (kept.erased ?? operationId) !== operationId) throw rejection("The recording was not erased");
        scene.audio.set(audioId, { ...kept, erased: operationId });
        if ((await cleaned("confirm", receipt)) !== "confirmed") throw rejection("The recording was not erased");
        return { status: "purged", audioId, noteId, operationId };
      },
      permission: () => Promise.resolve({ grant: "granted" }),
      requestMicrophone: () => Promise.resolve({ grant: "granted" }),
      settings: () => Promise.resolve(),
      status: () => scene.statusGate === undefined ? Promise.resolve(reading()) : scene.statusGate.then(reading),
      start: ({ ownerDigest, folderId }: { ownerDigest: string; folderId?: string }) => {
        if (scene.tape.state !== "idle") return Promise.reject(rejection("A recording is already open"));
        scene.told.push("Start");
        scene.tape = { state: "recording", recordingId: `recording-${scene.told.length}`, binding: { ownerDigest, folderId: folderId ?? null }, durationMs: 0, segments: [] };
        changed();
        return Promise.resolve(reading());
      },
      command: ({ recordingId, command }: { recordingId: string; command: "Pause" | "Resume" | "End" }) => told(recordingId, command, () => {
        if (command !== "Resume") written();
        scene.tape.state = command === "Pause" ? "paused" : command === "Resume" ? "recording" : "stopped";
        if (command === "End") scene.tape.stopReason = "user";
      }),
      retain: ({ recordingId, noteId }: { recordingId: string; noteId: string }) => {
        if (recordingId !== scene.tape.recordingId) return Promise.reject(rejection("No such recording"));
        scene.audio.set(recordingId, { noteId, durationMs: scene.tape.durationMs });
        return Promise.resolve({ audioId: recordingId, noteId, durationMs: scene.tape.durationMs });
      },
      discard: ({ recordingId }: { recordingId: string }) => {
        if (recordingId !== scene.tape.recordingId) return Promise.reject(rejection("The recording changed"));
        scene.tape = { state: "idle", durationMs: 0, segments: [] };
        changed();
        return Promise.resolve();
      },
      consumeOpen: () => Promise.resolve({ open: false }),
      ...previousOf(scene),
      ...(scene.microphone === undefined ? {} : recorder(scene.microphone, scene.audio, changed)),
      describe: ({ audioId }: { audioId: string }) => {
        const recording = scene.audio.get(audioId);
        return recording === undefined ? Promise.reject(rejection("No such recording")) : Promise.resolve({ ...recording, audioId });
      },
      play: async ({ audioId, noteId, offsetMs, requestId }: NonNullable<NotesScene["playing"]> & { requestId?: string }) => {
        const turn = ++playbackTurn;
        const kept = scene.audio.get(audioId);
        if (kept?.noteId !== noteId || kept.erased !== undefined) return { ok: false };
        if (scene.playGate !== undefined) {
          scene.preparingPlayback = true;
          await scene.playGate;
          if (turn !== playbackTurn) return { ok: false };
          delete scene.preparingPlayback;
        }
        finish?.({ ok: false });
        scene.playing = { audioId, noteId, offsetMs };
        return new Promise<{ ok: boolean }>((resolve) => {
          finish = resolve;
          if (requestId !== undefined) {
            scene.tellPlaybackStarted = () => emit("playbackStarted", { requestId });
            scene.tellPlaybackStarted();
          }
        });
      },
      halt: async () => {
        if (scene.haltGate !== undefined) await scene.haltGate;
        if (scene.haltRefused === true) return { ok: false };
        playbackTurn += 1;
        delete scene.preparingPlayback;
        ended(true);
        return { ok: true };
      },
    };
  };
}

const Interact = Schema.Struct({
  capability: Schema.Literals(["create-note", "update-note", "delete-note", "restore-note"]),
  params: Schema.Struct({
    id: Schema.optionalKey(Schema.String),
    content: Schema.optionalKey(Schema.String),
    format: Schema.optionalKey(Schema.Unknown),
    expectedRevision: Schema.optionalKey(Schema.Int),
    creationId: Schema.optionalKey(Schema.String),
    deletedAt: Schema.optionalKey(Schema.String),
  }),
});
const decoded = Schema.decodeUnknownOption(Interact);
/** A body eliza's schemas check names nothing they do not. They make it themselves: outside Vitest eliza has its own copy of Effect, and this file's decoders refuse its schemas. */
const strict = { parseOptions: { onExcessProperty: "error" } } as const;
type Erasing = Parameters<typeof TrashErase.makeOption>[0];
type Receipt = Parameters<typeof CleanupReceipt.makeOption>[0];

function snapshot(scene: NotesScene): NotesSnapshot {
  return { notes: scene.notes, revision: scene.revision, trash: scene.trash };
}

function result(scene: NotesScene, row: StickyNote) {
  return Response.json({ requestId: "notes-fake", success: true, result: { success: true, text: row.title, state: snapshot(scene), data: { note: row } } });
}

function refused(status: number) {
  return Response.json({ error: "The Notes operation was refused" }, { status });
}

/** The recordings a note names, and the one it names for certain: null where it has a recording and none is certain, as eliza's `recordingReference` reads it. */
function recordingOf({ id, format }: StickyNote): { readonly named: readonly unknown[]; readonly exact: string | null | undefined } {
  if (format?.kind !== "voice") return { named: [], exact: undefined };
  const { audio, audioId, recordingId } = format.data;
  const nested = typeof audio === "object" && audio !== null && !Array.isArray(audio) ? audio.audioId : undefined;
  const named = [audioId, nested, recordingId];
  if (audio === undefined && audioId === undefined) return { named, exact: undefined };
  const selected = audio === undefined ? audioId : nested;
  const agreed = audio === undefined ? recordingId === undefined || recordingId === selected : recordingId === selected && (audioId === undefined || audioId === selected);
  return { named, exact: agreed && typeof selected === "string" && recordingIdPattern.test(selected) && recordingIdPattern.test(id) ? selected : null };
}

const no = (status: number, code: string) => Response.json({ success: false, error: { code, message: "The Notes operation was refused" } }, { status });

/** The store's erasure for good, as eliza's `eraseIn` does it: a voice note leaves a receipt for its phone to purge, and one whose recording is uncertain or shared is refused. */
function erase(scene: NotesScene, body: Erasing): Response {
  const asked = TrashErase.makeOption(body, strict);
  if (asked._tag === "None") return no(400, "NOTES_VALIDATION_FAILED");
  const review = asked.value;
  if (scene.failing) return no(503, "NOTES_STORE_UNAVAILABLE");
  if (review.expectedRevision !== scene.revision) return no(409, "NOTES_EDIT_CONFLICT");
  const gone = scene.trash.filter((entry) => review.scope === "all" || (entry.note.id === review.id && entry.deletedAt === review.deletedAt));
  if (review.scope === "entry" && gone.length === 0) return no(404, "NOTES_NOT_FOUND");
  const pending = scene.recordingCleanup ?? [];
  const uses = (audioId: string) => [...scene.notes, ...scene.trash.map((entry) => entry.note)].filter((one) => recordingOf(one).named.includes(audioId)).length;
  const added: NotesTrashRecordingCleanup[] = [];
  for (const { note: { id: noteId, ...rest }, deletedAt: at } of gone) {
    const audioId = recordingOf({ id: noteId, ...rest }).exact;
    if (audioId === null || pending.some((one) => one.noteId === noteId || one.audioId === audioId) || (audioId !== undefined && uses(audioId) !== 1)) return no(409, "NOTES_TRASH_RECORDING_UNAVAILABLE");
    if (audioId !== undefined) added.push({ operationId: crypto.randomUUID(), noteId, audioId, deletedAt: at });
  }
  if (gone.length > 0) {
    if (scene.refusing) return no(503, "NOTES_STORE_UNAVAILABLE");
    scene.trash = scene.trash.filter((entry) => !gone.includes(entry));
    scene.recordingCleanup = [...pending, ...added];
    for (const [creation, made] of scene.creations) if (gone.some((entry) => entry.note.id === made)) scene.creations.delete(creation);
    scene.revision += 1;
  }
  return Response.json({ success: true, data: { erased: gone.length, recordingCleanup: added, state: snapshot(scene) } });
}

const nativeCleanup = "/api/alpha-runtime/notes-recording-cleanup";

/** Where the store stands on exactly this receipt, as eliza's `admittedCleanup` finds it: not held, still used by a note, or pending. */
function cleanupOf(scene: NotesScene, receipt: NotesTrashRecordingCleanup): "absent" | "used" | "pending" {
  const same = ({ operationId, noteId, audioId, deletedAt }: NotesTrashRecordingCleanup) =>
    operationId === receipt.operationId && noteId === receipt.noteId && audioId === receipt.audioId && deletedAt === receipt.deletedAt;
  if (!(scene.recordingCleanup ?? []).some(same)) return "absent";
  const uses = (one: StickyNote) => one.id === receipt.noteId || recordingOf(one).named.includes(receipt.audioId);
  return [...scene.notes, ...scene.trash.map((entry) => entry.note)].some(uses) ? "used" : "pending";
}

/** The agent's answer to its phone, as `notes-cleanup.vibe` gives it: the receipt is pending, or let go of once the phone confirms the erasure. */
function nativeCleaned(scene: NotesScene, { phase, receipt: sent }: { phase: "prepare" | "confirm"; receipt: Receipt }): Response {
  const asked = CleanupReceipt.makeOption(sent, strict);
  if (asked._tag === "None") return Response.json({ status: "invalid" }, { status: 400 });
  const receipt = asked.value;
  if (scene.failing || cleanupOf(scene, receipt) !== "pending" || (phase === "confirm" && scene.refusing)) return Response.json({ status: "unavailable" }, { status: 409 });
  if (phase === "prepare") return Response.json({ status: "pending" });
  scene.recordingCleanup = scene.recordingCleanup?.filter((one) => one.operationId !== receipt.operationId);
  return Response.json({ status: "confirmed" });
}

function contentOf(text: string): Pick<StickyNote, "title" | "body"> {
  const line = text.indexOf("\n");
  return line < 0 ? { title: text, body: "" } : { title: text.slice(0, line), body: text.slice(line) };
}

function interact(scene: NotesScene, input: unknown, now: () => number): Response {
  const found = decoded(input);
  if (found._tag === "None") return refused(400);
  const { capability, params } = found.value;
  if (scene.failing || scene.refusing) return refused(503);
  if (params.expectedRevision !== undefined && params.expectedRevision !== scene.revision) return refused(409);
  const at = Date.now();
  const format = parseNoteFormat(params.format);
  if (capability === "create-note") {
    const oldId = params.creationId === undefined ? undefined : scene.creations.get(params.creationId);
    const old = scene.notes.find((item) => item.id === oldId);
    if (old !== undefined) return result(scene, old);
    const words = contentOf(params.content ?? "");
    const made = note(`fake-note-${scene.revision + 1}`, words.title, words.body, at, format);
    if (params.creationId !== undefined) scene.creations.set(params.creationId, made.id);
    scene.notes.unshift(made);
    scene.revision += 1;
    return result(scene, made);
  }
  const present = scene.notes.find((item) => item.id === params.id);
  if (capability === "restore-note") {
    const row = scene.trash.find((entry) => entry.note.id === params.id && entry.deletedAt === params.deletedAt);
    if (row === undefined) return refused(404);
    scene.notes.unshift(row.note);
    scene.trash = scene.trash.filter((entry) => entry !== row);
    scene.revision += 1;
    return result(scene, row.note);
  }
  if (present === undefined) return refused(404);
  if (capability === "delete-note") {
    scene.deleteRequests?.push({ id: present.id, expectedRevision: params.expectedRevision });
    if (present.id === scene.refuseDiscardId) return refused(409);
    scene.notes = scene.notes.filter((item) => item !== present);
    /** The store and the phone share one clock, as the resident agent does on the device: a deletion is stamped at the world's time. */
    const deletedAt = iso(now());
    scene.trash.push({ note: present, deletedAt });
    scene.revision += 1;
    return result(scene, present);
  }
  const edited: StickyNote = {
    ...present,
    ...(params.content === undefined ? {} : contentOf(params.content)),
    ...(format === undefined ? {} : { format }),
    updatedAt: iso(at),
  };
  scene.notes = scene.notes.map((item) => item === present ? edited : item);
  scene.revision += 1;
  return result(scene, edited);
}

/** The resident agent's Notes and owner routes. */
export function notesRoutes(scene: NotesScene, now: () => number): Route[] {
  return [
    (request, url) => {
      if (request.method === "GET" && url.pathname === "/api/auth/me") {
        if ((scene.authMeFailures ?? 0) > 0) {
          scene.authMeFailures = (scene.authMeFailures ?? 0) - 1;
          return refused(503);
        }
        const answer = () => Response.json({ identity: { kind: "owner", id: scene.owner }, access: { role: "OWNER", mode: "local" } });
        return scene.beforeOwnerAuth === undefined ? answer() : scene.beforeOwnerAuth().then(answer);
      }
      if (request.method === "GET" && url.pathname === "/api/client-devices/capabilities") {
        const answer = () => Response.json({ protocol: 1, agentId: scene.owner, identityId: scene.ownerIdentity,
          deviceActions: { protocol: 1, capabilities: [] } });
        return scene.beforeOwnerCapabilities === undefined ? answer() : scene.beforeOwnerCapabilities().then(answer);
      }
      if (request.method === "GET" && url.pathname === "/api/notes/state") {
        const answer = () => {
          const advertised = scene.deleteAtRevision === false ? {} : { deleteAtRevision: true };
          return scene.failing ? refused(503) : Response.json({ success: true, data: { ...snapshot(scene), ...advertised } });
        };
        return scene.stateGate === undefined ? answer() : scene.stateGate.then(answer);
      }
      if (request.method === "GET" && url.pathname === "/api/notes/trash/recordings") return scene.failing ? no(503, "NOTES_STORE_UNAVAILABLE") : Response.json({ success: true, data: scene.recordingCleanup ?? [] });
      if (request.method === "POST" && url.pathname === "/api/notes/trash/recordings/complete") {
        return request.json().then((body: Receipt) => {
          const receipt = CleanupReceipt.makeOption(body, strict);
          if (receipt._tag === "None") return no(400, "NOTES_VALIDATION_FAILED");
          if (scene.failing) return no(503, "NOTES_STORE_UNAVAILABLE");
          return cleanupOf(scene, receipt.value) === "absent" ? Response.json({ success: true, data: { acknowledged: false } }) : no(409, "NOTES_TRASH_RECORDING_UNAVAILABLE");
        });
      }
      if (request.method === "POST" && url.pathname === nativeCleanup) return request.json().then((body: Parameters<typeof nativeCleaned>[1]) => nativeCleaned(scene, body));
      if (request.method === "POST" && url.pathname === "/api/notes/trash/erase") return request.json().then((body: Erasing) => erase(scene, body));
      if (request.method === "POST" && url.pathname === "/api/notes/interact") {
        return request.json().then((body: unknown) => {
          const found = decoded(body);
          if (found._tag === "Some") {
            scene.interactions?.push(found.value.capability);
            if (found.value.capability === "update-note") scene.updateRequests?.push(found.value.params.id ?? "");
            if (found.value.capability === "restore-note") scene.restoreRequests?.push(found.value.params.id ?? "");
          }
          const gate = scene.discardGate !== undefined && found._tag === "Some" && found.value.capability === "delete-note" ? scene.discardGate : scene.interactGate;
          return gate === undefined ? interact(scene, body, now) : gate.then(() => interact(scene, body, now));
        });
      }
      if (request.method === "POST" && url.pathname === "/api/views/interact-claim") {
        return request.json().then(async (body: Record<string, unknown>) => {
          const gate = scene.viewClaimGate;
          const claimId = `claim-${scene.views.length + 1}`;
          scene.views.push({ path: "claim", body });
          await gate;
          if (scene.viewClaimRefused) return Response.json({ error: "No current request" }, { status: 409 });
          const saved = body.targetProtocol === "saved-note-v1" && scene.target !== undefined;
          return Response.json({ claimId, ...(saved ? { target: { kind: "saved-note", noteId: scene.target } } : {}) });
        });
      }
      if (request.method === "POST" && url.pathname === "/api/views/interact-result") {
        return request.json().then((body: Record<string, unknown>) => {
          scene.views.push({ path: "result", body });
          return Response.json({ ok: true, accepted: true });
        });
      }
      return undefined;
    },
  ];
}
