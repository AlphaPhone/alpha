// spec/app/messages/composer.md, "Story: Send a message"; spec/app/messages/index.md, "Story: Start a new message"
import { clear, liveCall, type Phone } from "../../gen/app__phone.ts";
import { enabled, type Voice } from "../../gen/app__voice.ts";
import { untimed } from "../runtime/index.vibe";

/** The recorder events Messages' bar offers, each sent exactly when the voice machine's look of it allows. */
export const recorderEvents = {
  dictate: { type: "openRecorder", target: "MessagesBar" },
  retry: { type: "transcribeAgain", now: untimed },
  discard: { type: "closeRecorder" },
  stop: { type: "stopRecording", now: untimed },
} as const;

/** What Messages' bar reads of Phone: whether no call that may be an emergency call is live, and whether any call is. */
export const phoneLook = (phone: Phone | undefined) => phone && { clear: clear(phone), live: liveCall(phone) };

/** What Messages' bar reads of the voice machine: its recorder, and which recorder events it allows now. */
export const recorderLook = (voice: Voice | undefined) => voice && {
  recorder: voice.recorder,
  dictate: enabled(voice, recorderEvents.dictate),
  retry: enabled(voice, recorderEvents.retry),
  discard: enabled(voice, recorderEvents.discard),
  stop: enabled(voice, recorderEvents.stop),
};
