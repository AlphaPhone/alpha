// spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/assistant/dock.md, "While voice owns Ask Alpha nothing drags it, a drag under way is let go, and it is dragged again once voice ends"
import { Effect, type Layer } from "effect";
import { memo, useCallback, useMemo, useRef } from "react";
import { Machine as Dock } from "../../gen/app__assistant__dock.effect.vibe";
import { useMachine as useComposer } from "../../gen/app__assistant__composer.react.ts";
import { enabled as composerAllows } from "../../gen/app__assistant__composer.ts";
import { useMachine as useInbox } from "../../gen/app__inbox.react.ts";
import { useMachine as useDrafts } from "../../gen/app__inbox__drafts.react.ts";
import { free as draftsFree } from "../../gen/app__inbox__drafts.ts";
import { useMachine as usePhone } from "../../gen/app__phone.react.ts";
import { Machine as Voice, type Voice as VoiceState } from "../../gen/app__voice.effect.vibe";
import { useMachine as useVoice } from "../../gen/app__voice.react.ts";
import { quiet } from "../../gen/app__voice.ts";
import { useMachine as useSpeaker } from "../../gen/app__voice__output.react.ts";
import { reading } from "../../gen/app__voice__output.ts";
import { voiceArea } from "../messages/dictation.vibe";
import { VoiceBridge, registered } from "../platform/index.vibe";
import { VoiceEnd } from "../comms/ui.tsx";
import { area, type Resident, shallow, type Shown } from "../runtime/ui.tsx";
import { applying, following, together, untimed } from "../runtime/index.vibe";
import { keyboardVoice } from "../shell/index.vibe";
import { voiceReported } from "../update/activity.vibe";
import { TalkControls } from "../voice/TalkControls.tsx";
import { VoiceInterim } from "../voice/VoiceInterim.tsx";
import { interimLiveness } from "../voice/voice.vibe";
import { DictationControls } from "../voice/DictationControls.tsx";
import type { DictationKeyboard } from "../voice/useTalkKeyboard.ts";
import { Assistant, type AssistantProps } from "./Assistant.tsx";
import { InferenceNotice } from "./InferenceNotice.tsx";
import type { MessageActions } from "./history.tsx";
import { assistantBack, assisting, spokenScreen } from "./assistant.vibe";
import { copyMessage, emailDestination, emailMessage } from "./message-actions.vibe";
import { dictate } from "./dictation.vibe";
import { openingHandedDrafts } from "../inbox/handed-drafts.vibe";
import { aloud, readTranscript, stopMessage } from "./read-aloud.vibe";
import { screenshotIntake } from "./screenshot-intake.vibe";
import { beginTalk, commsVoicePanel, overlayEvents, spokenReviewNotice, talkFromComms } from "./voice-entry.vibe";

const voiceOwnsComposer = (state: VoiceState) => !quiet(state) || state.recorder.stage !== "Closed";
const editAny = { type: "edit", blank: false, long: false } as const;
/** Whether the owner may write in the composer now: dictation writes there too. */
const composerFree = (writing: ReturnType<typeof useComposer>["state"]) => writing !== undefined && writing.away === "Free" && composerAllows(writing, editAny);
const telecomOf = (phone: ReturnType<typeof usePhone>["state"]) => phone?.telecom;
type Mailbox = ReturnType<typeof useInbox>["state"];
type Letters = ReturnType<typeof useDrafts>["state"];
const whole = <T,>(state: T) => state;
/** Whether two mailboxes read the same to `emailDestination`: the fields it reads, so a read or a page of mail draws nothing here. */
const sameMailbox = (a: Mailbox, b: Mailbox) => a === b || (a !== undefined && b !== undefined && a.signedIn === b.signedIn
  && a.accounts.status === b.accounts.status && a.failure === b.failure && a.selected.account === b.selected.account && a.connected === b.connected);
/** Whether two Inbox composers read the same to `emailDestination`: the fields it reads, so typing in Inbox draws nothing here. */
const sameLetters = (a: Letters, b: Letters) => a === b || (a !== undefined && b !== undefined && a.open === b.open
  && a.letter.account === b.letter.account && a.letter.id === b.letter.id && a.session === b.session && draftsFree(a) === draftsFree(b));
const speakerSeen = (speaker: ReturnType<typeof useSpeaker>["state"]) => speaker === undefined ? undefined : {
  stage: speaker.stage, retiring: speaker.retiring, latched: speaker.latched, text: speaker.text, item: speaker.item, ticket: speaker.ticket, reading: reading(speaker),
};
/** Ask Alpha drawn again only when what it is handed changes, never for a change in Inbox, the phone or the speaker it does not show. */
const ShownAssistant = memo(Assistant);
const summarizeSelectedEmail = /^(?:(?:can you|please) )?summari[sz]e this e-?mail[?.]?$/iu;

const screens = together(
  assisting, voiceArea, voiceReported("assistant"), aloud, talkFromComms, commsVoicePanel, spokenScreen, spokenReviewNotice, overlayEvents, screenshotIntake, interimLiveness, openingHandedDrafts,
  following(Voice, voiceOwnsComposer, Dock, (on) => ({ type: "voicing", on, now: untimed } as const)),
  applying(Voice, voiceOwnsComposer, keyboardVoice),
);

/** The conversation with Talk, the system clipboard and Inbox's current review destination. */
function LiveAssistant({ runtime, alpha }: Shown<Layer.Success<typeof screens> | Resident>) {
  const destination = emailDestination(useInbox(runtime, whole, sameMailbox).state, useDrafts(runtime, whole, sameLetters).state);
  const voice = useVoice(runtime);
  const speaker = useSpeaker(runtime, speakerSeen, shallow).state;
  const writable = useComposer(runtime, composerFree).state;
  const telecom = usePhone(runtime, telecomOf).state;
  const { available, canRead } = useMemo(() => {
    const bridge = runtime.runSync(VoiceBridge);
    return { available: runtime.runSync(bridge.available()), canRead: runtime.runSync(bridge.canRead()) };
  }, [runtime]);
  const audioFree = speaker !== undefined && speaker.stage === "Silent" && !speaker.retiring;
  const noCall = telecom !== "OrdinaryCall" && telecom !== "MaybeEmergencyCall";
  const talk = { type: "startTalking", now: untimed } as const;
  const canTalk = available && noCall && audioFree && voice.can(talk);
  const canDictate = available && noCall && audioFree && writable && voice.can({ type: "openRecorder", target: "ComposerField" });
  const recorder = voice.state?.recorder;
  const dictating = recorder !== undefined && recorder.stage !== "Closed" && recorder.field === "ComposerField";
  const previewing = dictating && recorder.stage === "Review" && noCall && speaker !== undefined && !speaker.latched && canRead;
  const previewPlaying = previewing && speaker.text === "Transcript" && speaker.item === recorder.ticket && speaker.stage !== "Silent";
  const readingAllowed = noCall && speaker !== undefined && !speaker.latched && voice.state !== undefined && quiet(voice.state) && recorder?.stage === "Closed" && canRead;
  const talking = voice.state !== undefined && !quiet(voice.state);
  const network = voice.state?.network === true;
  const [account, draft, session] = [destination?.account, destination?.draft, destination?.session];
  const readingMessage = speaker?.text === "Message" && speaker.reading ? speaker.item : undefined;
  const readingTicket = speaker?.ticket;
  const openingMailReviewRef = useRef(false);
  const reviewSelectedEmail = useCallback<NonNullable<AssistantProps["reviewSelectedEmail"]>>(({ route, text }) => {
    if (!summarizeSelectedEmail.test(text.trim())) return false;
    if (openingMailReviewRef.current) return true;
    openingMailReviewRef.current = true;
    void runtime.runPromiseExit(Effect.tryPromise(async (signal) => {
      const [{ default: inbox }, { offerSelectedMailSummary }] = await Promise.all([import("../inbox/index.tsx"), import("../inbox/message.vibe")]);
      if (!signal.aborted) await inbox.runtime(alpha).runPromise(offerSelectedMailSummary(route), { signal });
    })).finally(() => { openingMailReviewRef.current = false; });
    return true;
  }, [alpha, runtime]);
  const openLink = useMemo(() => registered("AlphaBrowser") ? (href: string) => void runtime.runPromiseExit(Effect.tryPromise(async (signal) => {
    const [{ default: browser }, { openMessageLink }] = await Promise.all([import("../browser/index.tsx"), import("../browser/browser.vibe")]);
    if (signal.aborted) return false;
    return browser.runtime(alpha).runPromise(openMessageLink(href, "Ask Alpha"), { signal });
  })) : undefined, [alpha, runtime]);
  const messageActions = useMemo<MessageActions>(() => {
    const email = account === undefined || draft === undefined || session === undefined ? undefined
      : (selection: Parameters<typeof emailMessage>[0]) => void runtime.runPromise(emailMessage(selection, { account, draft, session }));
    return {
      copy: (selection) => void runtime.runPromise(copyMessage(selection)),
      useInEmail: email,
      reading: readingMessage === undefined || readingTicket === undefined ? undefined
        : { message: readingMessage, stop: () => void runtime.runPromise(stopMessage(readingTicket)) },
      openLink,
    };
  }, [account, draft, openLink, readingMessage, readingTicket, runtime, session]);
  const onBack = useCallback(() => void alpha.back(), [alpha]);
  const calendarReview = alpha.slot("assistant/calendar");
  const contactReview = alpha.slot("assistant/contacts");
  const availabilityReview = alpha.slot("assistant/availability");
  const messagingDrafts = alpha.slot("assistant/messaging");
  const interim = useMemo(() => <VoiceInterim runtime={runtime} />, [runtime]);
  const speech = useMemo(() => {
    const playback = previewing ? { playing: previewPlaying, toggle: (ticket: number) => void runtime.runPromise(readTranscript(ticket)) } : undefined;
    return {
      showUnavailableTalk: !available,
      voicePanel: dictating ? (onKeyboard: DictationKeyboard) => <DictationControls runtime={runtime} onKeyboard={onKeyboard} playback={playback} /> : undefined,
      interim,
      onTalk: canTalk ? () => void runtime.runPromise(beginTalk()) : undefined,
      onDictate: canDictate ? () => void runtime.runPromise(dictate()) : undefined,
      voice: ({ compactDock, atBar }: { compactDock: boolean; atBar: boolean }) => talking
        ? <TalkControls runtime={runtime} compact={compactDock || (atBar && !network)} trailing={<VoiceEnd runtime={runtime} />} />
        : undefined,
    };
  }, [available, canDictate, canTalk, dictating, interim, network, previewPlaying, previewing, runtime, talking]);
  return <ShownAssistant
    runtime={runtime}
    inferenceNotice={<InferenceNotice runtime={alpha.runtime} />}
    canReadAloud={readingAllowed}
    onBack={onBack}
    messageActions={messageActions}
    calendarReview={calendarReview}
    contactReview={contactReview}
    availabilityReview={availabilityReview}
    messagingDrafts={messagingDrafts}
    reviewSelectedEmail={reviewSelectedEmail}
    speech={speech}
  />;
}

/** Ask Alpha in full, over Home and every app (areas.ts): its machines live from the screen's first load. */
export default area(screens, LiveAssistant, { back: assistantBack });
