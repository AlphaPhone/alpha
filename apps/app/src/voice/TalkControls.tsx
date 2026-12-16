// spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"; spec/app/voice/index.md, "Story: Pause for a phone call"; spec/app/voice/index.md, "A failed conversation ends quietly: why it failed is kept only until voice returns to idle, and nothing is shown"; spec/app/voice/index.md, "Speaker mute is offered after the current speech bridge confirms gain control"; spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"; spec/app/voice/index.md, "Pressing Send while listening commits what was captured at once without waiting for silence"
import { Button, ConfirmDialog, cn } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { type ReactNode, useCallback, useRef } from "react";
import { ArrowUp, Mic, MicOff, Volume2, VolumeX } from "lucide-react";
import type { Machine as Shell } from "../../gen/app__shell.effect.vibe";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import type { Machine } from "../../gen/app__voice.effect.vibe";
import { useMachine } from "../../gen/app__voice.react.ts";
import { micHeld, type Phase } from "../../gen/app__voice.ts";
import { untimed } from "../runtime/index.vibe";
import { VoiceStopIcon } from "./VoiceStopIcon.tsx";
import { VoiceWaveform } from "./VoiceWaveform.tsx";

export interface TalkControlsProps {
  runtime: ManagedRuntime.ManagedRuntime<Machine | Shell, unknown>;
  trailing?: ReactNode;
  compact?: boolean;
}

const spoken: Record<Phase | "Muted", string> = {
  Idle: "", Starting: "Connecting to voice", Listening: "Listening", Transcribing: "Transcribing", Thinking: "Thinking",
  Speaking: "Speaking", Stopping: "Stopping voice", Failed: "", Muted: "Microphone muted",
};

const STOP_EVENT = { type: "stop", keyboard: false } as const;
const SEND_EVENT = { type: "sendTurn" } as const;

function isInteractiveTarget(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false;
  if (target.isContentEditable) return true;
  const tag = target.tagName;
  return tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || tag === "BUTTON" || tag === "A";
}

/**
 * The controls the Voice machine offers while Talk owns the composer: phase motion (or connecting ring while starting),
 * speaker mute/interrupt, microphone mute, Stop (which cancels immediately and exits Talk), and Send (shown while
 * starting, listening, or committing so the owner can commit captured speech right away, even in a loud room).
 */
export function TalkControls({ runtime, trailing, compact = false }: TalkControlsProps) {
  const { state, can, send } = useMachine(runtime);
  const shell = useShell(runtime);
  const keyActionsRef = useRef<{
    canSend: boolean;
    canStop: boolean;
    disclosing: boolean;
    send: typeof send;
  }>({ canSend: false, canStop: false, disclosing: false, send });
  const canSend = state !== undefined && can(SEND_EVENT);
  const canStop = state !== undefined && can(STOP_EVENT);
  keyActionsRef.current = { canSend, canStop, disclosing: state?.disclosing ?? false, send };
  const bindKeys = useCallback((section: HTMLElement | null) => {
    if (section === null) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.defaultPrevented || event.isComposing || event.metaKey || event.ctrlKey || event.altKey || event.shiftKey) return;
      const current = keyActionsRef.current;
      if (current.disclosing) return;
      if (event.key === "Escape" && current.canStop) {
        event.preventDefault();
        void current.send(STOP_EVENT);
      } else if (event.key === "Enter" && current.canSend && !isInteractiveTarget(event.target)) {
        event.preventDefault();
        void current.send(SEND_EVENT);
      }
    };
    document.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("keydown", onKeyDown);
    };
  }, []);
  if (!state || state.phase === "Idle" || state.phase === "Failed") return null;
  const decline = { type: "answerDisclosure", agree: false, now: untimed } as const;
  const allow = { ...decline, agree: true } as const;
  const mute = { type: state.muted ? "unmute" : "mute" } as const;
  const open = { type: "raise", detent: "Sheet" } as const;
  const connecting = state.phase === "Starting";
  const phase = state.muted ? "Muted" : state.phase;
  const canMute = can(mute);
  const showSend = connecting || state.phase === "Listening" || state.phase === "Transcribing" || canSend;
  const micUnconfirmed = connecting || state.phase === "Stopping";
  const speakerMuted = state.speaker === "SpeakerOff" || state.speaker === "SpeakerUnmuting";
  const speakerConfirmed = speakerMuted || state.speaker === "SpeakerOn" || state.speaker === "SpeakerMuting";
  const speakerWaits = !speakerConfirmed && (connecting || state.speaker === "SpeakerChecking");
  const off = state.muted;
  const held = !micUnconfirmed && !off && micHeld(state);
  const micLabel = micUnconfirmed ? "Microphone status unconfirmed"
    : canMute ? (state.muted ? "Unmute microphone" : "Mute microphone")
    : off ? "Microphone off"
    : held ? "Microphone paused while Alpha responds" : "Microphone control unavailable";
  const setSpeaker = { type: "setSpeakerMuted", muted: !speakerMuted } as const;
  const spinner = <span aria-hidden="true" className="size-4.5 shrink-0 rounded-full border-2 border-border border-t-alpha motion-safe:animate-spin" style={{ animationDuration: "900ms" }} />;
  const activity = <VoiceWaveform phase={phase} compact={compact} />;
  const review = state.reviewPending && state.phase === "Listening";
  const status = (
    <p role="status" aria-label={compact ? undefined : "Voice conversation status"} className="sr-only">
      {review ? "Review in chat" : spoken[phase]}
    </p>
  );
  return (
    <>
      <section ref={bindKeys} aria-label="Voice conversation" data-alpha-pill-voice={compact ? "" : undefined}
        className={cn("flex shrink-0 items-center bg-secondary",
          compact ? "gap-0.5 self-center rounded-dock-compact p-1.25 shadow-dock-compact dark:shadow-dock-compact-dark"
            : "min-h-17 gap-1 rounded-sheet py-1.5 pr-1.5 pl-4 [&>button]:size-11 sm:gap-1.5 sm:pl-5 sm:[&>button]:size-12")}>
        {compact && shell.can(open) && <Button variant="ghost" size="icon" aria-label="Open conversation" onClick={() => void shell.send(open)}>
          {connecting ? spinner : activity}
        </Button>}
        {compact ? status : (
          <div className="flex min-w-0 flex-1 flex-col justify-center gap-1">
            {status}
            {connecting ? spinner : activity}
          </div>
        )}
        {!speakerConfirmed && !speakerWaits && can({ type: "interrupt" }) && <Button variant="ghost" size="icon" aria-label="Stop speaking" onClick={() => void send({ type: "interrupt" })}><VolumeX /></Button>}
        {(speakerConfirmed || speakerWaits) && <Button variant="ghost" size="icon" className="disabled:opacity-35" disabled={speakerWaits || !can(setSpeaker)} aria-pressed={speakerMuted}
          data-story='spec/app/voice/index.md, "Story: Mute, interrupt and stop"' data-quint="setSpeakerMuted"
          aria-label={speakerMuted ? "Unmute speaker" : "Mute speaker"} onClick={() => void send(setSpeaker)}>
          {speakerMuted ? <VolumeX /> : <Volume2 />}
        </Button>}
        <Button variant="ghost" size="icon" className="disabled:opacity-35" disabled={!canMute} aria-pressed={micUnconfirmed ? "mixed" : off || held}
          aria-label={micLabel} onClick={() => void send(mute)}>
          {off || held ? <MicOff /> : <Mic />}
        </Button>
        <Button variant="outline" size="icon" className="disabled:opacity-35" disabled={!canStop} aria-label="Stop voice conversation" onClick={() => void send(STOP_EVENT)}
          data-story='spec/app/voice/index.md, "Story: Mute, interrupt and stop"' data-quint="stop">
          <VoiceStopIcon />
        </Button>
        {showSend && <Button variant="primary" size="icon" className="disabled:opacity-35" disabled={!canSend} aria-label="Send voice message" onClick={() => void send(SEND_EVENT)}
          data-story='spec/app/voice/index.md, "Story: Hold a spoken conversation"' data-quint="sendTurn">
          <ArrowUp aria-hidden />
        </Button>}
        {trailing}
      </section>
      {state.disclosing && (can(allow)
        ? <ConfirmDialog screen="observe-only" open title="Use cloud speech?" confirmLabel="Use cloud speech" cancelLabel="Use on-device speech"
            onConfirm={() => void (can(allow) && send(allow))} onCancel={() => void (can(decline) && send(decline))}>Alpha Cloud receives microphone audio and reply text during Talk. The phone transcribes dictation clips locally.</ConfirmDialog>
        : <ConfirmDialog screen="observe-only" open title="Use on-device speech?" confirmLabel="Use on-device speech" cancelLabel="Cancel Talk"
            onConfirm={() => void (can(decline) && send(decline))} onCancel={() => void (can(STOP_EVENT) && send(STOP_EVENT))}>
            Direct speech with your provider key is unavailable. This phone can transcribe your speech and read replies. Your chat provider stays the same.
          </ConfirmDialog>)}
    </>
  );
}
