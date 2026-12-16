// spec/app/phone/voicemail.md, "Story: See my voicemail"; spec/app/phone/voicemail.md, "Story: Listen to a voicemail"; spec/app/phone/voicemail.md, "Story: Read what was said"; spec/app/phone/voicemail.md, "Story: Answer a voicemail"; spec/app/phone/voicemail.md, "Story: Delete a voicemail"
import type { ListedVoicemail } from "@elizaos/os-bridges";
import { Banner, Button, EmptyState, Slider, Spinner, cn, focusRing } from "@repo/ui";
import { Effect, Exit } from "effect";
import { Phone as Handset, Play, Trash2, Voicemail } from "lucide-react";
import { memo, useCallback, useMemo, useRef, useSyncExternalStore } from "react";
import { Machine as PhoneMachine } from "../../gen/app__phone.effect.vibe";
import { useMachine as usePhone } from "../../gen/app__phone.react.ts";
import { clear, type Phone as PhoneState } from "../../gen/app__phone.ts";
import { Machine as VoicemailMachine } from "../../gen/app__phone__voicemail.effect.vibe";
import { type Event, type Voicemail as VoicemailState } from "../../gen/app__phone__voicemail.ts";
import { useMachine as useVoicemail } from "../../gen/app__phone__voicemail.react.ts";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import type { Shell } from "../../gen/app__shell.ts";
import type { PhoneProps } from "./Phone.tsx";
import { suiteScreenDestination } from "../assistant/suite-web-screen.ts";
import { CallAvatar } from "./CallAvatar.tsx";
import { type Heard, Player, Voicemails, askVoicemailDeletion } from "./voicemail.vibe";
import { useStore } from "../runtime/ui.tsx";
import { callerTitle, clockLength, shortWhen } from "./words.ts";
import { Bubble, Close, PauseGlyph, RetryGlyph } from "./icons.ts";

type Props = Pick<PhoneProps, "runtime"> & { now: number; thinPlayback: boolean };
type PlaybackEvent = Extract<Event, { type: "play" | "pause" }>;
type PlaybackSource = (state: VoicemailState) => boolean;
const playbackLayer = "phone-voicemail-playback";

export function voicemailPlaybackReady(phone: PhoneState, voice: VoicemailState): boolean {
  return phone.front && phone.tab === "Voicemail" && phone.voicemail && phone.telecom === "NoCall"
    && !phone.dialled && phone.dial.status !== "Loading"
    && voice.front && voice.open && voice.heard && voice.audio.status === "Loaded" && voice.list.status === "Loaded"
    && !voice.confirming && voice.removal.outcome !== "Sent";
}

function bindVoicemailPlayback(button: HTMLButtonElement | null, runtime: Props["runtime"], row: ListedVoicemail,
  voice: VoicemailState, event: PlaybackEvent, prepare: (source: PlaybackSource) => void) {
  if (button === null) return undefined;
  return suiteScreenDestination(button, () => {
    const pane = button.closest(`[data-alpha-suite-layer='${playbackLayer}']`);
    if (pane === null) return undefined;
    const audio = runtime.runSync(Effect.flatMap(Player, (player) => player.element()));
    const currentVoice = () => runtime.runSync(Effect.flatMap(VoicemailMachine, (machine) => machine.get()));
    const stored = () => runtime.runSync(Effect.flatMap(Voicemails, (store) => store.get()));
    const clip = stored().audio;
    const playing = event.type === "play";
    const label = playing ? "Play" : "Pause";
    const sameClip = (latest: VoicemailState) => {
      const phone = runtime.runSync(Effect.flatMap(PhoneMachine, (machine) => machine.get()));
      const held = stored();
      return voicemailPlaybackReady(phone, latest) && latest.list.ticket === voice.list.ticket
        && latest.audio.ticket === voice.audio.ticket && held.open === row.id && held.audio === clip
        && held.rows.some((entry) => entry.id === row.id && entry.heard)
        && pane.contains(button) && audio.getAttribute("src") === clip && !audio.ended;
    };
    const source = (latest: VoicemailState) => sameClip(latest) && latest.playback === voice.playback
      && button.getAttribute("aria-label") === label && audio.paused === playing;
    if (clip === "" || !source(currentVoice())) return undefined;
    const position = audio.currentTime;
    prepare(source);
    return (anchor) => {
      const latest = currentVoice();
      if (anchor !== pane || !sameClip(latest) || button.getAttribute("aria-label") !== (playing ? "Pause" : "Play")) return false;
      return playing
        ? latest.playback === "Playing" && !audio.paused && audio.currentTime > position
        : latest.playback === "Paused" && audio.paused && audio.currentTime >= position;
    };
  }, JSON.stringify([row.id, voice.list.ticket, voice.audio.ticket, voice.playback]));
}

const playbackPlaceholder = "size-11 shrink-0 rounded-full bg-accent motion-safe:animate-pulse";
const action = "flex-1 bg-background hover:bg-accent";
const routeOf = (shell: Shell | undefined) => shell?.route;
const transcriptOf = (heard: Heard) => heard.transcript;

/** The voicemails behind Voicemail's counts, as the screens read them: told of each change. */
function useHeard(runtime: Props["runtime"]) {
  return useMemo(() => runtime.runSync(Effect.map(Voicemails, (store) => store.heard)), [runtime]);
}

function Position({ runtime, length, enabled }: Pick<Props, "runtime"> & { length: number; enabled: boolean }) {
  const player = useMemo(() => runtime.runSync(Effect.flatMap(Player, (service) => service.controls())), [runtime]);
  const position = useSyncExternalStore(player.subscribe, player.position, () => 0);
  return (
    <>
      <Slider variant="playback" aria-label="Position" aria-valuetext={clockLength(position)} className="min-w-0 flex-1"
        min={0} max={Math.max(1, length)} value={Math.min(position, length)} disabled={!enabled || length === 0} onValueChange={(value) => player.seek(value)} />
      <span className="shrink-0 text-sm text-muted-foreground tabular-nums">{clockLength(position)} / {clockLength(length)}</span>
    </>
  );
}

function OpenVoicemail({ runtime, thinPlayback, row, label, title, date }: Pick<Props, "runtime" | "thinPlayback"> & {
  row: ListedVoicemail;
  label: string;
  title: string;
  date: string;
}) {
  const { state, can, send } = useVoicemail(runtime);
  const phone = usePhone(runtime);
  const route = useShell(runtime, routeOf).state;
  const transcript = useStore(useHeard(runtime), transcriptOf);
  const pendingPlaybackRef = useRef<PlaybackSource | undefined>(undefined);
  if (!state || !phone.state) return null;
  const busy = state.removal.outcome === "Sent";
  const live = phone.state.telecom === "OrdinaryCall" || phone.state.telecom === "MaybeEmergencyCall";
  const play = { type: "play", live } as const;
  const pause = { type: "pause" } as const;
  const playback = can(pause) ? pause : play;
  const playbackVisit = thinPlayback && row.heard ? String(state.audio.ticket) : undefined;
  const togglePlayback = () => {
    const source = pendingPlaybackRef.current;
    pendingPlaybackRef.current = undefined;
    void runtime.runPromiseExit(Effect.flatMap(VoicemailMachine, (machine) => machine.send(playback, source)));
  };
  const message = { type: "reach", how: "Message" } as const;
  const call = { type: "reach", how: "CallBack" } as const;
  const isClear = clear(phone.state);
  const canCall = phone.can({ type: "dialVoicemail", number: row.number });
  return (
    <section aria-label="Open voicemail" data-alpha-phone-voicemail-open=""
      data-alpha-suite-layer={playbackVisit === undefined ? undefined : playbackLayer} data-alpha-suite-ready={playbackVisit}
      data-screen-withheld={playbackVisit === undefined ? "" : undefined} className="mx-4 my-2 flex flex-col gap-3.5 rounded-panel bg-secondary p-3.5">
      <button type="button" aria-label={label} aria-expanded="true" className={cn(focusRing, "flex min-h-11 items-center gap-3 text-left")}
        data-screen-withheld="" disabled={!can({ type: "close" }) || busy} onClick={() => void send({ type: "close" })}>
        <CallAvatar name={title} raised />
        <span className="min-w-0 flex-1 truncate text-md font-bold">{title}</span>
        <span className="shrink-0 text-sm text-muted-foreground">{date}</span>
      </button>
      {state.carrierText && row.carrierTranscript !== null && <p className="text-lg leading-transcript wrap-anywhere" data-alpha-phone-transcript="" data-screen-withheld="">{row.carrierTranscript}</p>}
      {state.transcript.status === "Loaded" && transcript !== "" && <p className="text-lg leading-transcript wrap-anywhere" data-alpha-phone-transcript="" data-screen-withheld="">{transcript}</p>}
      {state.transcript.status === "Loading" && <div role="status" aria-label="Transcribing" className="h-4 w-3/5 rounded-full bg-accent motion-safe:animate-pulse" />}
      {state.transcript.status === "Failed" && <p className="text-sm text-muted-foreground">No words detected</p>}
      {state.noRecognizer && <p className="text-sm text-muted-foreground">Transcript unavailable</p>}
      <div className="flex items-center gap-3">
        {state.audio.status === "Loading" && <div role="status" aria-label="Loading audio" className={playbackPlaceholder} />}
        {can({ type: "retryAudio" }) && <Button size="icon" variant="ghost" className="bg-background" aria-label="Try again" onClick={() => void send({ type: "retryAudio" })}><RetryGlyph className="size-5" /></Button>}
        {state.audio.status === "Loaded" && (
          <Button size="icon" className={cn("bg-foreground text-background hover:bg-foreground/90 active:bg-foreground/80", state.confirming && "disabled:opacity-100")} data-alpha-phone-play=""
            aria-label={state.playback === "Playing" ? "Pause" : "Play"} disabled={!can(pause) && !can(play)}
            data-alpha-suite-control={playbackVisit === undefined ? undefined : playbackLayer} data-alpha-suite-ready={playbackVisit}
            ref={playbackVisit === undefined ? undefined : (button) => bindVoicemailPlayback(button, runtime, row, state, playback, (source) => { pendingPlaybackRef.current = source; })}
            onClick={togglePlayback}>
            {state.playback === "Playing" ? <PauseGlyph className="size-4.5" /> : <Play className="size-4.5" />}
          </Button>
        )}
        <div data-screen-withheld="" className="contents">
          <Position runtime={runtime} length={row.durationSeconds} enabled={state.audio.status === "Loaded" && !state.confirming && !busy} />
        </div>
      </div>
      {live && <p role="status" className="text-sm text-muted-foreground">Paused during call</p>}
      {state.confirming ? (
        <div role="group" aria-label="Delete voicemail" className="flex gap-2">
          <Button variant="ghost" size="icon" className={cn(action, "w-auto basis-0")} disabled={!can({ type: "keep" }) || busy}
            aria-label="Keep" onClick={() => void send({ type: "keep" })}><Close className="size-5" /></Button>
          <Button className="h-11 flex-2 basis-0 bg-hangup px-0 text-md font-semibold text-alpha-foreground hover:bg-hangup/90 active:bg-hangup/80" disabled={!can({ type: "confirmDelete", clear: isClear }) || busy}
            data-alpha-phone-voicemail-confirm="" onClick={() => void send({ type: "confirmDelete", clear: isClear })}>Delete</Button>
        </div>
      ) : (
        <div data-screen-withheld="" className="flex gap-2">
          {row.number !== "" && can(call) && <Button variant="ghost" size="icon" className={cn(action, "w-auto")} aria-label="Call back" disabled={!canCall} onClick={() => void send(call)}><Handset className="size-5" /></Button>}
          {row.number !== "" && can(message) && <Button variant="ghost" size="icon" className={cn(action, "w-auto")} aria-label="Message" onClick={() => {
            if (route === undefined) return;
            runtime.runSync(Effect.flatMap(Voicemails, (store) => store.set({ message: { route, id: row.id, opening: state.audio.ticket, number: row.number } })));
            void send(message);
          }}><Bubble className="size-5" /></Button>}
          {can({ type: "askDelete" }) && <Button variant="ghost" size="icon" className={cn(action, "w-auto text-hangup")} aria-label="Delete"
            data-alpha-phone-voicemail-delete="" onClick={() => void runtime.runPromise(askVoicemailDeletion(row.id))}><Trash2 className="size-5" /></Button>}
        </div>
      )}
    </section>
  );
}

/** The carrier's list and its one expanded voicemail, with a player and inline delete confirmation. @model spec/app/phone/voicemail.md */
export function VoicemailTab({ runtime, now, thinPlayback }: Props) {
  const { state, can, send } = useVoicemail(runtime);
  const open = useCallback(async (row: ListedVoicemail) => {
    const opening = { type: "open", carrierText: row.carrierTranscript !== null } as const;
    if (!can(opening)) return;
    const { open: was, audio, transcript } = runtime.runSync(Effect.flatMap(Voicemails, (store) => store.get()));
    runtime.runSync(Effect.flatMap(Voicemails, (store) => store.set({ open: row.id, audio: "", transcript: "" })));
    const result = await send(opening);
    if (Exit.isFailure(result)) runtime.runSync(Effect.flatMap(Voicemails, (store) => store.set({ open: was, audio, transcript })));
  }, [runtime, can, send]);
  const held = useStore(useHeard(runtime));
  if (!state) return null;
  const rows = state.items > 0 ? held.rows : [];
  return (
    <div data-alpha-voicemail-list={state.front && !state.open && state.list.status === "Loaded" && rows.length === state.items ? state.list.ticket : undefined}>
      {state.list.status === "Loading" && rows.length === 0 && <div className="flex justify-center p-5"><Spinner label="Reading voicemail" /></div>}
      {state.list.status === "Failed" && <Banner variant="destructive" className="mx-4">Couldn’t load voicemail</Banner>}
      {state.list.status === "Loaded" && rows.length === 0 && <EmptyState icon={<Voicemail />} title="No voicemails" />}
      {state.removal.outcome === "Sent" && (
        <Banner className="mx-4" action={can({ type: "undoRemoval" }) && <Button size="sm" onClick={() => void send({ type: "undoRemoval" })}>Undo</Button>}>
          {state.undo === "CanUndo" ? "Deletion queued" : state.undo === "Undoing" ? "Keeping…" : state.undo === "KeepUnconfirmed" ? "Undo unconfirmed" : "Deleting…"}
        </Banner>
      )}
      {state.undo === "Kept" && <Banner className="mx-4">Voicemail kept</Banner>}
      {state.removal.outcome === "Unknown" && <Banner variant="warn" className="mx-4">Deletion unconfirmed</Banner>}
      {state.removal.outcome === "Refused" && state.undo !== "Kept" && state.open && <Banner variant="destructive" className="mx-4">Not deleted</Banner>}
      {rows.map((row) => {
        const title = callerTitle(row.number, row.cachedName);
        const date = shortWhen(row.date, now);
        const current = row.id === held.open && state.open;
        const unread = !row.heard && !(current && state.heard);
        const label = `Voicemail from ${title}, ${date}${unread ? ", new" : ""}`;
        if (current) return <OpenVoicemail key={row.id} runtime={runtime} thinPlayback={thinPlayback} row={row} label={label} title={title} date={date} />;
        return <VoicemailRow key={row.id} row={row} label={label} title={title} date={date} unread={unread} enabled={can({ type: "open", carrierText: row.carrierTranscript !== null })} open={open} />;
      })}
    </div>
  );
}

/** One closed voicemail in the list, drawn again only when what it shows changes. */
const VoicemailRow = memo(function VoicemailRow({ row, label, title, date, unread, enabled, open }: { row: ListedVoicemail; label: string; title: string; date: string; unread: boolean; enabled: boolean; open: (row: ListedVoicemail) => Promise<void> }) {
  return (
    <button type="button" aria-label={label} aria-expanded="false" data-screen-withheld="" onClick={() => void open(row)} disabled={!enabled}
      className={cn(focusRing, "flex min-h-16 w-full items-start gap-3 px-5 py-2.5 text-left [contain-intrinsic-size:auto_4rem] [content-visibility:auto] focus-visible:-outline-offset-focus")}>
      <CallAvatar name={title} />
      <span className="flex min-w-0 flex-1 flex-col gap-0.5">
        <span className="flex items-center gap-1.5">
          {unread && <span aria-hidden className="size-2 shrink-0 rounded-full bg-primary" />}
          <span className={cn("min-w-0 flex-1 truncate text-md", unread ? "font-bold" : "font-semibold")}>{title}</span>
          <span className="shrink-0 text-sm text-muted-foreground">{date}</span>
        </span>
        {row.carrierTranscript !== null && <span className="line-clamp-2 text-base text-muted-foreground">{row.carrierTranscript}</span>}
      </span>
      <span className="shrink-0 text-caption text-muted-foreground tabular-nums">{clockLength(row.durationSeconds)}</span>
    </button>
  );
});
