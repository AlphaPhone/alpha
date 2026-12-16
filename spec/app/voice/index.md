# Voice

Talking with Alpha, and speaking instead of typing. The owner holds a
spoken conversation with Alpha in Ask Alpha, or dictates into a field with
the [recorder](./dictation.md). Both use the one microphone, so this
machine holds the conversation, the recorder, the microphone permission and
[where speech goes](./route.md). Reading aloud is [speech out
loud](./output.md); the always-on listener of an Alpha image is
[the listener](./listener.md). The shell owns navigation and how far Ask
Alpha is raised; voice asks it to move and hears where it went.

## Story: Hold a spoken conversation

> As the owner, I want to talk with Alpha hands-free: it listens, sends what
> I said when I finish, answers aloud, and listens again. If I dictate
> into a draft, quote or edit, changing apps keeps my words unsent.
> I can stop Read aloud without feeding the reply into the microphone.

### Voice holds the conversation's phase, its session and turn, the microphone, what was heard, the reply being spoken, and the recorder, permission and route it shares

The conversation is idle, starting, listening, transcribing, thinking,
speaking, stopping, or failed. A session counts conversations and a
turn counts what was said in one. Capture events name the current session,
and reply and playback events also name the turn. Events for an earlier
session or turn are refused. The microphone is off,
asked for, opening, on or closing. Voice also tracks whether the speech
pipeline has been prewarmed for the current foreground and account, whether
the native speech engine is held open for the active conversation, and
whether an agent action is waiting for the owner's review in chat while
voice keeps listening. It also remembers whether the microphone's capture
cancels Alpha's own voice out of what it hears: what the capture reported
the last time a microphone opened, or not when one that could not was
closed again because Alpha was speaking. The answer is kept while the
microphone is closed and into later conversations, until a restart, and it
decides whether the microphone may reopen while Alpha speaks.

```quint
import dictation as D from "./dictation"
import route as R from "./route"
import permission as P from "../../kit/permission"

type Phase = Idle | Starting | Listening | Transcribing | Thinking | Speaking | Stopping | Failed
type CallNotice = NoCallNotice | AwaitingCallCause | CallNoticeOnReturn
type Mic = Off | Asking | Opening | On | Closing
type Output = SpeakerUnknown | SpeakerChecking | SpeakerUnavailable | SpeakerOn | SpeakerMuting | SpeakerOff | SpeakerUnmuting

type Voice = {
  phase: Phase, session: int, turn: int, sent: int, mic: Mic, muted: bool, heard: bool, duplex: bool,
  speaker: Output, speakerTicket: int,
  network: bool, disclosing: bool, retries: int, retryAt: int,
  queued: int, played: int, replied: bool, playing: int,
  failure: D::Failure, latched: bool, claim: int, claimRoute: int, followed: int,
  warmed: bool, engineHeld: bool, reviewPending: bool, callNotice: CallNotice,
  prompting: bool, recorder: D::Recorder, permission: P::Permission, route: R::Route,
}

pure val initial: Voice = {
  phase: Idle, session: 0, turn: 0, sent: 0, mic: Off, muted: false, heard: false, duplex: false,
  speaker: SpeakerUnknown, speakerTicket: 0,
  network: false, disclosing: false, retries: 0, retryAt: 0,
  queued: 0, played: 0, replied: false, playing: 0,
  failure: D::NoFailure, latched: false, claim: 0, claimRoute: 0, followed: 0,
  warmed: false, engineHeld: false, reviewPending: false, callNotice: NoCallNotice,
  prompting: false, recorder: D::initial, permission: P::unasked, route: R::signedOut,
}

pure val sessionValues = Set(1, 2, 3, 4, 5)
pure val speakerTicketValues = Set(1, 2, 3, 4)
pure val turnValues = Set(1, 2, 3, 4, 5)
pure val playedValues = Set(0, 1, 2)
pure val placeValues = Set(1, 2)
pure val sourceRouteValues = Set(0, 1, 2)
pure val arrivedRouteValues = Set(1, 2, 3)
pure val keyValues = Set(0, 1, 2)
pure val nowValues = Set(0, 30000, 90000, 700000)
pure val waitValues = Set(0, 20000, 120000)
pure val weight_micOpened = 15
pure val weight_speechHeard = 10
pure val weight_turnEnded = 10
pure val weight_sendTurn = 6
pure val weight_micClosed = 15
pure val weight_sentence = 10
pure val weight_sentencePlayed = 8
pure val weight_replyEnds = 8
pure val weight_stopped = 6
pure val weight_answerPrompt = 10
pure val weight_startTalking = 6
pure val weight_prewarm = 6
pure val weight_returned = 4
pure val weight_reviewSettled = 8
pure val weight_claimReleased = 4
pure val weight_speechFailed = 4
pure val weight_retryDue = 6
pure val weight_startRecording = 5
pure val weight_recordingStarted = 8
pure val weight_stopRecording = 6
pure val weight_transcribed = 8
pure val weight_agentNavigates = 6
pure val weight_refusedForFunds = 4
pure val weight_answerDisclosure = 5
pure val weight_openRecorder = 3
```

### What voice asks the phone and the voice service to do

Prewarm speech output and status without opening the microphone, hold or
release the native speech engine across an active conversation, ask for the
microphone, open app settings, listen or record, close the microphone, send
a turn, play a sentence of the reply, set the speaker output, hush the reply,
carry the conversation from the network service onto the phone, keeping the
speaker as the owner set it, shut the conversation down, ask again after a
while whether a stop that could not be confirmed has gone quiet, open a
screen, check whether recognition is ready for Ask Alpha's recorder,
transcribe a clip, abandon a recording, or fill a field with dictated text.

The network flag on this bridge names Alpha Cloud only. An answer about
a provider key, even one restored with consent, never permits Cloud to
warm its speech relay, open the microphone or speak a reply. The phone
transcribes dictation locally even when Talk uses Cloud. Until a separate
direct speech service is connected, a provider
choice keeps speech on the phone. If local speech is unavailable, Talk
ends without opening a different service. The agent's text provider is
chosen separately.

```quint
type Effect =
  | Prewarm({ network: bool })
  | HoldEngine
  | ReleaseEngineHold
  | AskMicrophone
  | OpenSettings
  | Listen({ session: int, network: bool })
  | CloseMicrophone({ session: int, keep: bool })
  | Send({ session: int, turn: int, network: bool })
  | Play({ session: int, turn: int })
  | SetSpeakerOutput({ session: int, speakerTicket: int, muted: bool })
  | Hush({ turn: int })
  | ToPhone({ session: int, muted: bool })
  | Shut({ session: int, keyboard: bool })
  | Release({ afterMs: int })
  | Navigate({ session: int, turn: int, place: int, sourceRoute: int })
  | CheckDictation({ ticket: int })
  | Record({ ticket: int })
  | Transcribe({ ticket: int, network: bool, automatic: bool })
  | Abandon({ recording: int })
  | Fill({ field: D::Field, filling: int })

type Change = { state: Voice, out: List[Effect] }

pure def quiet(v: Voice): bool = v.phase == Idle or v.phase == Failed

pure def talking(v: Voice): bool = not(quiet(v)) and v.phase != Stopping

pure def opened(m: Mic): bool = m == Opening or m == On

pure def alphaResponds(v: Voice): bool = v.phase == Transcribing or v.phase == Thinking or v.phase == Speaking

pure def hearsOverAlpha(v: Voice): bool = v.duplex

pure def mayListen(v: Voice): bool = v.phase == Listening or ((v.phase == Speaking or v.phase == Thinking) and hearsOverAlpha(v))

pure def closedMic(m: Mic): Mic = if (opened(m)) Closing else if (m == Asking) Off else m

pure def closeOut(v: Voice, keep: bool): List[Effect] =
  if (opened(v.mic)) List(CloseMicrophone({ session: v.session, keep: keep })) else List()

pure def holdOut(v: Voice): List[Effect] =
  if (v.engineHeld) List() else List(HoldEngine)

pure def releaseOut(v: Voice): List[Effect] =
  if (v.engineHeld) List(ReleaseEngineHold) else List()

pure def relayConsent(r: R::Route): bool =
  r.account == R::CloudAccount and r.key > 0 and r.consent and not(r.declined)

pure def onNetwork(r: R::Route, now: int): bool =
  relayConsent(r) and R::way(r, now) == R::ViaCloud
```

### On-device Talk audio stays in the current owner's native capture and resident recognizer

When Talk asks to stream microphone audio to the resident on this phone, Android
checks that its native speech engine and resident route are available.
An unavailable route ends the start quietly without opening the microphone.
The native worker binds the capture to the calling phone's signed-in owner
and to the resident's current launch epoch. The resident reports its
actual owner and engine readiness before the worker sends any audio. Every batch and receipt must
still belong to that account and launch. Only the transcript returns to
the conversation. Stop discards or drains the worker's outstanding audio
under the same authority, and a stopped or replaced owner gets no late
transcript. The on-device speech route needs no network for capture. The transcript
is sent to the agent as a text turn using its configured backend, or, in
Local Voice + Cloud LLM mode when no resident-agent tool, review or screen
context is needed, streamed directly through the unified Cloud LLM turn
endpoint (`tts: false`) and spoken by the phone's own speech output.

The native overlay can also record one clip for recognition on this
phone, including when continuing a recording from another app or when
the resident stream is unavailable. This is a separate local decoder.
Before opening that microphone, the overlay requires a fresh confirmation
that this phone can transcribe. A playback-only response, a timeout,
a refusal or a missing receipt leaves the recorder closed. Only the
current request for the same unlocked owner may use the confirmation.
A recording bound to a resident launch still requires that launch.
Stopping, losing microphone permission or changing owner cancels the
start. The phone never sends the clip to a different service. A fresh
recording uses the resident stream again when eligible and ready.

```quint
pure def alwaysIdleVoiceHoldsNoMicrophone(v: Voice): bool =
  v.phase == Idle implies v.mic == Off

pure def nativeCaptureAdmitted(
  engineReady: bool, residentRouteReady: bool, sameOwner: bool, sameEpoch: bool, captureActive: bool
): bool =
  engineReady and residentRouteReady and sameOwner and sameEpoch and captureActive

pure def nativeTranscriptAdmitted(sameOwner: bool, sameEpoch: bool, captureActive: bool): bool =
  sameOwner and sameEpoch and captureActive

pure def lawNativeTalkRequiresCurrentOwnerEpochAndReadiness(
  engineReady: bool, residentRouteReady: bool, sameOwner: bool, sameEpoch: bool, captureActive: bool
): bool =
  (not(engineReady) or not(residentRouteReady) or not(sameOwner) or not(sameEpoch) or not(captureActive))
    implies not(nativeCaptureAdmitted(engineReady, residentRouteReady, sameOwner, sameEpoch, captureActive))

pure def nativeClipAdmitted(
  deviceDecoderReady: bool, microphoneGranted: bool, sameOwner: bool, launchBound: bool, sameEpoch: bool, requestCurrent: bool
): bool =
  deviceDecoderReady and microphoneGranted and sameOwner and (not(launchBound) or sameEpoch) and requestCurrent

pure def lawNativeClipsRequireDeviceRecognitionAndCurrentAuthority(
  deviceDecoderReady: bool, microphoneGranted: bool, sameOwner: bool, launchBound: bool, sameEpoch: bool, requestCurrent: bool
): bool =
  val allowed = nativeClipAdmitted(deviceDecoderReady, microphoneGranted, sameOwner, launchBound, sameEpoch, requestCurrent)
  (allowed implies (deviceDecoderReady and microphoneGranted and sameOwner and requestCurrent))
    and ((launchBound and not(sameEpoch)) implies not(allowed))
    and nativeClipAdmitted(true, true, true, false, false, true)
    and not(nativeCaptureAdmitted(true, false, true, false, true))
```

### The floating pill respects the sheet's draft and the active reading

The sheet hands off the words it heard and whether they must stay a
draft. Core also checks the destination composer. A quote, edit or draft
at the source stays private to that sheet. A busy composer at either end
keeps the words unsent. With an idle composer, a verified prefix and new
speech, the pill can send. The normal account, recording and session
checks apply before either an edit or a send.

If Core never claims a recording, the sheet may append the final words
or the last interim words as an unsent draft in the unchanged editor.
It checks the same conversation, unlocked owner, resident session and
microphone access. Stop, a new recording, an interruption or any change
to the editor cancels this recovery. Core discards a queued recording
when a protected screen, setup, device lock or owner change interrupts
the handoff. An ordinary refusal can return the unsent words. Resuming
a paused microphone also requires the same owner and current voice access.

Read aloud is unavailable while the sheet is requesting permission,
listening, paused or recognizing. Each new reading owns a distinct
playback ticket. Completion or failure releases only that ticket.

```quint
type SheetSpeechResult = IgnoreSheetWords | KeepSheetDraft | PostSheetWords
pure def sheetSpeechResult(
  sameCapture: bool, hasWords: bool, draftOnly: bool, busyDestination: bool, verifiedPrefix: bool, newSpeech: bool
): SheetSpeechResult =
  if (not(sameCapture and hasWords)) IgnoreSheetWords
  else if (draftOnly or busyDestination or not(verifiedPrefix and newSpeech)) KeepSheetDraft
  else PostSheetWords
pure def lawSheetDraftSurvivesHandoff(
  sameCapture: bool, hasWords: bool, draftOnly: bool, busyDestination: bool, verifiedPrefix: bool, newSpeech: bool
): bool =
  val delivery = sheetSpeechResult(sameCapture, hasWords, draftOnly, busyDestination, verifiedPrefix, newSpeech)
  ((not(sameCapture) or not(hasWords)) implies delivery == IgnoreSheetWords) and
    ((sameCapture and hasWords and (draftOnly or busyDestination)) implies delivery == KeepSheetDraft) and
    ((delivery == PostSheetWords) == (sameCapture and hasWords and not(draftOnly or busyDestination) and verifiedPrefix and newSpeech))

```

### The speech pipeline warms on startup, foreground return and account readiness without opening the microphone

Warming prepares on-device speech output and cached status probes, and the
network route when consented, without prompting for or opening the
microphone. On a phone with the Cloud speech relay, warming the network
route also has the relay open its connection to Cloud speech, so the first
conversation starts on a warm connection; like the rest of the warm-up it
shows nothing and its failure is ignored. Warming is of speech only: the
agent's model, which a spoken turn of the enrolled phone plans with as a
typed one does, is
warmed by Ask Alpha's warm-up alone ([assistant](../assistant/index.md)),
with this phone's headers and only while the agent can answer, so speech
never asks the agent for a warm-up of its own. Once warm, redundant prewarm requests are refused until Alpha
returns to the foreground or the account changes. Warming belongs to the
account and speech choice that requested it. A late preference read cannot
restore the previous choice or let an old request warm a new account.
A local reply waits up
to ten seconds for any speech readiness probe already in flight, so
warming cannot win the speaker request slot from its first sentence.
Microphone capture and Cloud playback do not wait for the local probe.
After the wait only the current session and turn may play, at the
speaker's current gain.

```quint
pure def canPrewarm(v: Voice, now: int): bool = not(v.warmed) and not(v.latched) and not(v.prompting)

pure def prewarm(v: Voice, now: int): Change =
  { state: { ...v, warmed: true }, out: List(Prewarm({ network: onNetwork(v.route, now) })) }

pure def canReturned(v: Voice): bool = (quiet(v) and (v.warmed or v.latched)) or v.callNotice != NoCallNotice

pure def returned(v: Voice): Change =
  { state: { ...v, warmed: if (quiet(v)) false else v.warmed, callNotice: NoCallNotice },
    out: if (v.latched) List(Release({ afterMs: 0 })) else List() }

pure def stepPrewarmNeverOpensTheMicrophone(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  via == "prewarm" implies (after.mic == before.mic and after.prompting == before.prompting and after.phase == before.phase)

pure def sometimesWarmedBeforeTalking(v: Voice): bool = quiet(v) and v.warmed and v.mic == Off
```

### Starting asks for the microphone the first time, opens it once it is allowed, and holds the speech engine while talking

A conversation starts only when no other voice is running: the recorder is
closed, no stop is left unconfirmed, and Android's prompt is not showing.
Nor does one start while a stop made while Alpha was hidden waits to be
explained: after Alpha's hiding, or a call while it was hidden, ended a
conversation, Talk starts again only once Alpha shows again or the phone
reports the call while Alpha is in the foreground. Each start is a new
session and a new turn, with the microphone unmuted. If the microphone was
already asked for and is still denied, Talk ends without asking again. Holding
the speech engine while talking keeps models warm across turns until the
conversation stops or fails. Speaking to Alpha and hearing its reply are the
owner's use of the phone, so the phone holds the screen on with the engine
and lets its sleep timeout run again when the hold is released.

```quint
pure def begin(network: bool, v: Voice): Change =
  if (v.muted)
    { state: { ...v, phase: Listening, network: network, mic: Off, engineHeld: true }, out: holdOut(v) }
  else if (P::allows(v.permission))
    { state: { ...v, network: network, mic: Opening, engineHeld: true },
      out: holdOut(v).concat(List(Listen({ session: v.session, network: network }))) }
  else if (P::canAsk(v.permission))
    { state: { ...v, network: network, mic: Asking, prompting: true, permission: P::ask(v.permission) }, out: List(AskMicrophone) }
  else
    { state: { ...v, phase: Failed, failure: D::Denied, network: false, mic: Off, speaker: SpeakerUnknown, engineHeld: false, reviewPending: false, claim: 0, claimRoute: 0 },
      out: releaseOut(v) }

pure def canStartTalking(v: Voice, now: int): bool =
  quiet(v) and v.recorder.stage == D::Closed and not(v.latched) and not(v.prompting) and v.callNotice == NoCallNotice

pure def startTalking(v: Voice, now: int): Change =
  val fresh = { ...v, phase: Starting, session: v.session + 1, turn: v.turn + 1, heard: false, muted: false,
    failure: D::NoFailure, retries: 0, retryAt: 0, followed: 0, network: false, reviewPending: false }
  if (R::asksConsent(v.route, now)) { state: { ...fresh, disclosing: true }, out: List() }
  else begin(onNetwork(v.route, now), fresh)

pure def alwaysEngineHeldOnlyWhileTalking(v: Voice): bool =
  v.engineHeld implies talking(v)

pure def stepEngineHoldIsBalanced(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  out.every(e => match e {
    | HoldEngine => not(before.engineHeld) and after.engineHeld
    | ReleaseEngineHold => before.engineHeld and not(after.engineHeld)
    | _ => true
  })
    and ((not(before.engineHeld) and after.engineHeld) implies out.includes(HoldEngine))
    and ((before.engineHeld and not(after.engineHeld) and via != "restart") implies out.includes(ReleaseEngineHold))

pure def sometimesEngineHeldWhileListening(v: Voice): bool = v.phase == Listening and v.engineHeld and v.mic == On
```

### Talk started from the bar or the pill stays there with speech on the phone; with Cloud speech or while typing it brings up the sheet

As in Alpha's Sunday demo build, the bar and the pill draw Talk's small
controls while speech runs on the phone. An open sheet or full view stays
as it is. A hold on a communications bar brings up the sheet before Talk
starts.

```quint
pure def talkRaisesTheSheet(typing: bool, resting: bool, network: bool): bool = typing or (resting and network)

pure def lawSpeechOnThePhoneKeepsTheBar(typing: bool): bool = talkRaisesTheSheet(typing, true, false) == typing
```

### Before audio first leaves the phone, the owner is shown what is sent and where, and decides

Agreeing uses the network service; declining keeps this conversation, and
later ones on that account, on the phone. An Alpha Cloud account has
answered when it signed in, so only an account that has not is asked here.
For an unanswered provider choice the phone offers on-device speech or
Cancel Talk. Cancel leaves the choice unanswered. Accepting speech on
the phone declines the network service. A restored answer for the
provider cannot be changed into an agreement to use Cloud.

```quint
pure def canAnswerDisclosure(v: Voice, agree: bool, now: int): bool =
  v.disclosing and v.phase == Starting and (not(agree) or (v.route.account == R::CloudAccount and v.route.key > 0))

pure def answerDisclosure(v: Voice, agree: bool, now: int): Change =
  val route = R::decide(v.route, agree)
  begin(onNetwork(route, now), { ...v, disclosing: false, route: route })
```

### Android's answer to the prompt opens the microphone, or ends the start quietly when it was denied

The prompt is answered for whichever is waiting on it: the conversation or
the recorder.

```quint
pure def canAnswerPrompt(v: Voice, granted: bool): bool = v.prompting

pure def answerPrompt(v: Voice, granted: bool): Change =
  val base = { ...v, prompting: false, permission: P::observe(v.permission, if (granted) P::Granted else P::Denied) }
  if (v.mic == Asking)
    (if (granted)
      { state: { ...base, mic: Opening, engineHeld: true },
        out: holdOut(v).concat(List(Listen({ session: v.session, network: v.network }))) }
     else
      { state: { ...base, phase: Failed, failure: D::Denied, network: false, mic: Off, speaker: SpeakerUnknown, engineHeld: false, reviewPending: false },
        out: releaseOut(v) })
  else if (v.recorder.stage == D::Starting)
    (if (granted) { state: base, out: List(Record({ ticket: v.recorder.ticket })) }
     else { state: { ...base, recorder: D::recordingFailed(v.recorder, v.recorder.ticket, D::Denied) }, out: List() })
  else { state: base, out: List() }

pure def canPermissionChanged(v: Voice, grant: P::Grant): bool = not(v.prompting)

pure def permissionChanged(v: Voice, grant: P::Grant): Voice = { ...v, permission: P::observe(v.permission, grant) }
```

### The prompt hiding Alpha does not end a start that waits on it

Discovered in the existing app: the first grant of the microphone could
fail, because the pause the prompt causes cancelled the start. Hiding
Alpha otherwise ends the conversation.

```quint
pure def canPageHidden(v: Voice): bool = talking(v)

pure def pageHidden(v: Voice): Change =
  if (v.mic == Asking) { state: v, out: List() }
  else shutDown(D::NoFailure, false, { ...v, callNotice: AwaitingCallCause })

pure def stepThePromptSurvivesHiding(before: Voice, via: str, after: Voice): bool =
  (via == "pageHidden" and before.mic == Asking) implies after == before

pure def sometimesListeningAfterTheFirstGrant(v: Voice): bool =
  v.phase == Listening and v.mic == On and v.permission.asked and v.permission.grant == P::Granted
```

### The microphone opens for the current session only, and a microphone that cannot open fails the conversation

The microphone says, as it opens, whether its capture cancels Alpha's own
voice: the phone's echo canceller is on for it, on the phone's own
recognizer and on the Cloud speech relay alike. On the network route,
local microphone capture opens immediately and ring-buffers captured audio until
the cloud speech connection settles, so Talk enters Listening without
waiting on network readiness. On Android a connection failure then reaches
`speechFailed`, which can move Talk to on-device speech or retry quietly
after dropping the buffered audio. A page can recover an idle connection
through its own relay as described below. A microphone that opens
without echo cancellation while Alpha thinks or speaks is closed again until Alpha has finished.
A microphone that cannot open while Alpha thinks fails only itself: Alpha's
reply to the turn already sent still comes.

On Android the Cloud microphone belongs to the session and sign-in that
requested it. If either changes while Alpha reads a credential or attaches a
listener, the old request cannot start capture or close the new microphone.

```quint
pure def canMicOpened(v: Voice, session: int, duplex: bool): bool = v.mic == Opening and session == v.session and talking(v)

pure def micOpened(v: Voice, session: int, duplex: bool): Change =
  val listening = { ...v, mic: On, duplex: duplex, phase: if (v.phase == Starting) Listening else v.phase }
  val ticket = v.speakerTicket + 1
  if ((v.phase == Speaking or v.phase == Thinking) and not(duplex))
    { state: { ...v, mic: Closing, duplex: false }, out: List(CloseMicrophone({ session: v.session, keep: false })) }
  else if (v.speaker != SpeakerUnknown) { state: listening, out: List() }
  else
    { state: { ...listening, speaker: SpeakerChecking, speakerTicket: ticket },
      out: List(SetSpeakerOutput({ session: session, speakerTicket: ticket, muted: false })) }

pure def canMicFailed(v: Voice, session: int): bool = v.mic == Opening and session == v.session and talking(v)

pure def micFailed(v: Voice, session: int): Change =
  if (v.phase == Starting)
    { state: { ...v, phase: Failed, failure: D::NoMicrophone, network: false, mic: Off, speaker: SpeakerUnknown, engineHeld: false, reviewPending: false },
      out: releaseOut(v) }
  else if (v.phase == Thinking) { state: { ...v, mic: Off }, out: List() }
  else shutDown(D::NoMicrophone, false, v)
```

### What the owner says is shown as it is heard

In the open conversation, the listening microphone can show the current
capture's interim words as “Heard so far, not sent”. The words come from
that capture's admitted relay or resident stream. On-device previews are
displayed only for the current utterance and follow its event sequence.
The final reported by the microphone still controls sending. While Talk
listens, the preview stays out of drafts and history. It clears when the
capture, owner, chat or screen context changes, the microphone is muted,
or Talk leaves Listening. Only the guarded Android handoff recovery
described above may keep unverified words as an unsent draft. Those
words never trigger a send.

Android's native capture reports when speech starts, before the final
words arrive. In Assistant and the overlay, a local stream may return
blank final words even after showing a preview. If the recording passed
the microphone signal check, Android closes that stream and tries the
complete recording once on the phone, just as when streaming is
unavailable. This needs the original capture and owner to remain current.
It neither reopens the microphone nor promotes a preview to a final.
If a preview is still queued or running when recording ends, Android
cancels that preview and uses the same whole recording path without
waiting for preview text. The private decoder releases its resources
after the pending work returns. This does not extend the handoff
deadline or allow a late result to reach the conversation.

A completed utterance without words clears what was heard,
returns to Listening if automatic endpointing committed before anything was said,
and leaves the number of sent turns unchanged.

```quint
pure def canSpeechHeard(v: Voice, session: int): bool = v.phase == Listening and v.mic == On and session == v.session

pure def speechHeard(v: Voice, session: int): Voice = { ...v, heard: true }

pure def canUtteranceEmpty(v: Voice, session: int): bool =
  not(v.muted) and session == v.session
    and ((v.phase == Listening and v.heard and v.mic == On)
      or (v.phase == Transcribing and v.mic == Closing))

pure def utteranceEmpty(v: Voice, session: int): Change =
  { state: { ...v, phase: Listening, heard: false }, out: List() }

pure def stepAnEmptyUtteranceSendsNothing(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  via == "utteranceEmpty" implies (after.sent == before.sent and not(after.heard) and after.phase == Listening
    and out.every(e => match e { | Send(_) => false | _ => true }))
```

### When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically

Over Cloud streaming speech, the owner has finished speaking once the
end-of-speech pause passes after the relay's final words with no new
speech, or immediately when automatic audio endpointing commits the turn. Speech that starts
again before the pause ends continues the same turn: its words join the
ones before, so a pause inside a sentence never sends half of it. Speech
on the phone keeps its own timing. On the unified streaming route, a sent
turn streams the LLM reply text first and TTS audio chunks immediately on
the same connection.

Before a turn is sent, the owner can discard unsent words by pressing Mute
or cancel the conversation at once by pressing Stop. The relay drops the
words it holds, and speech after Unmute starts a new turn.
A gap that ends while the microphone is still closing ends the turn as
it closes, and one that ends while it is still opening ends the
turn as soon as it is open. An unexpected relay capture end within the gap
sends nothing, as the Sunday demo build's voice session dropped an
utterance whose capture ended (voice-assistant-session.ts:786-797).

The turn's own capture has closed before it is sent on non-duplex and
on-device routes; a microphone opened after the send is a new capture that
hears the owner over Alpha's thinking. On a full-duplex echo-cancelled
network capture (`network` and `duplex` with `mic == On`), `turnEnded`
sends the turn directly (`Listening -> Thinking` with `Send`) while keeping
the microphone open (`mic == On`), avoiding close/reopen churn and keeping
barge-in active without a deaf window.

```quint
pure def canTurnEnded(v: Voice, session: int): bool =
  v.phase == Listening and v.heard and session == v.session
    and (v.mic == On or (v.network and v.mic == Closing))

pure def turnEndWaits(v: Voice, session: int): bool =
  v.phase == Listening and v.heard and session == v.session and v.network and not(v.muted) and v.mic == Opening

pure def turnEnded(v: Voice, session: int): Change =
  if (v.network and hearsOverAlpha(v) and v.mic == On)
    { state: { ...v, phase: Thinking, sent: v.turn, heard: false },
      out: List(Send({ session: v.session, turn: v.turn, network: v.network })) }
  else if (v.mic == On)
    { state: { ...v, phase: Transcribing, mic: Closing }, out: List(CloseMicrophone({ session: v.session, keep: false })) }
  else { state: { ...v, phase: Transcribing }, out: List() }

pure def canMicClosed(v: Voice, session: int): bool = v.mic == Closing and session == v.session and talking(v)

pure def micClosed(v: Voice, session: int): Change =
  val reopen = hearsOverAlpha(v) and not(v.muted)
  if (v.phase == Transcribing)
    { state: { ...v, phase: Thinking, mic: if (reopen) Opening else Off, sent: v.turn, heard: false },
      out: List(Send({ session: v.session, turn: v.turn, network: v.network }))
        .concat(if (reopen) List(Listen({ session: v.session, network: v.network })) else List()) }
  else if (mayListen(v) and not(v.muted))
    { state: { ...v, mic: Opening }, out: List(Listen({ session: v.session, network: v.network })) }
  else { state: { ...v, mic: Off }, out: List() }

pure def stepATurnIsSentOnlyOnceTheMicrophoneHasClosed(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  out.every(e => match e {
    | Send(x) =>
        ((via == "micClosed" and before.phase == Transcribing
          and ((after.mic == Off and out.length() == 1)
            or (before.duplex and after.mic == Opening and out.length() == 2
              and out[1] == Listen({ session: before.session, network: before.network }))))
        or (via == "turnEnded" and before.phase == Listening and before.network and before.duplex and before.mic == On
          and after.mic == On and out.length() == 1))
        and x.session == before.session and x.turn == before.turn and after.sent == before.turn
    | _ => true
  })

pure val signedInListener: Voice = { ...initial, phase: Listening, session: 1, turn: 1, heard: true, network: true,
  mic: On, engineHeld: true, permission: { grant: P::Granted, asked: true },
  route: { ...R::signedOut, account: R::CloudAccount, key: 1, consent: true } }

pure def lawDuplexNetworkTurnEndsDirectlyWithoutClosingMicrophone(session: int): bool =
  val listening = { ...signedInListener, session: session, duplex: true }
  val ended = turnEnded(listening, session)
  canTurnEnded(listening, session) and ended.state.phase == Thinking and ended.state.mic == On
    and ended.state.sent == 1 and not(ended.state.heard)
    and ended.out == List(Send({ session: session, turn: 1, network: true }))

pure def lawAGapThatEndsWhileTheMicrophoneOpensEndsTheTurnOnceItIsOpen(session: int): bool =
  val reopening = { ...signedInListener, session: session, mic: Opening }
  turnEndWaits(reopening, session) and not(canTurnEnded(reopening, session))
    and canTurnEnded(micOpened(reopening, session, false).state, session)

pure def lawAGapThatEndsWhileTheMicrophoneClosesEndsTheTurnAsItCloses(session: int): bool =
  val closing = { ...signedInListener, session: session, mic: Closing }
  val ended = turnEnded(closing, session).state
  canTurnEnded(closing, session) and ended.phase == Transcribing
    and micClosed(ended, session).out == List(Send({ session: session, turn: 1, network: true }))
```

### Automatic audio endpointing while listening commits what was captured at once without waiting for silence

While Talk is listening with an unmuted, open microphone (`mic == On`),
Talk offers Stop (to cancel immediately) without a separate Send button beside it;
automatic audio endpointing (`audioEndpoint`, or pressing Enter on a hardware keyboard)
commits and sends captured speech immediately through `sendTurn`. It waits while the
microphone is still opening (`mic == Opening`) so it never interrupts an in-flight capture
or WebSocket open, and closes the turn's capture while keeping its captured audio or words
so the bridge flushes them with zero trailing silence wait; if nothing was said, an empty
utterance returns cleanly to Listening and reopens the microphone.

```quint
pure def canSendTurn(v: Voice): bool =
  v.phase == Listening and not(v.muted) and v.mic == On

pure def sendTurn(v: Voice): Change =
  { state: { ...v, phase: Transcribing, mic: Closing },
    out: List(CloseMicrophone({ session: v.session, keep: true })) }

pure def stepSendTurnCommitsImmediately(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  via == "sendTurn" implies
    (after.phase == Transcribing and after.mic == Closing and after.sent == before.sent
      and out == List(CloseMicrophone({ session: before.session, keep: true })))

pure def lawSendTurnWithoutSpeechReturnsToListening(session: int): bool =
  val listening = { ...initial, phase: Listening, session: session, turn: 1, mic: On }
  val sent = sendTurn(listening)
  val empty = utteranceEmpty(sent.state, session)
  canSendTurn(listening) and sent.state.phase == Transcribing and sent.state.mic == Closing
    and sent.out == List(CloseMicrophone({ session: session, keep: true }))
    and canUtteranceEmpty(sent.state, session) and empty.state.phase == Listening and not(empty.state.heard)
    and micClosed(empty.state, session).out == List(Listen({ session: session, network: false }))

pure def lawSendTurnWithAudioSendsOnceClosed(session: int): bool =
  val listening = { ...signedInListener, session: session }
  val sent = sendTurn(listening)
  val closed = micClosed(sent.state, session)
  canSendTurn(listening) and sent.state.phase == Transcribing
    and closed.state.phase == Thinking and closed.state.sent == 1
    and closed.out == List(Send({ session: session, turn: 1, network: true }))

pure val eval_witness_canSendTurn = (
  ("startTalking", 0), ("answerPrompt", true), ("micOpened", 1, false), "sendTurn"
)
```

### What the owner said shows at once as their message, with Alpha's working dots and then its reply under it, until the conversation records it

When the owner finishes speaking, the words heard for that turn stay in the
open conversation as the owner's own message, and three dots under it show
Alpha at work. An acknowledgment or a narrated step replaces the dots
as soon as the opening receipt or a fresh progress snapshot arrives and Talk prepares it for speech. The
reply takes that line's place as soon as its words are ready. Words and reply go the
moment the recorded message and reply take their place, the turn ends
unsent, or Talk leaves it. They are not a draft and not history: only the
recorded rows are kept.

```quint
pure def showsWhatWasSaid(v: Voice, session: int, turn: int): bool =
  alphaResponds(v) and session == v.session and turn == v.turn
```

### A microphone that cannot be closed sends nothing, and shuts the conversation down

```quint
pure def canMicCloseFailed(v: Voice, session: int): bool = v.mic == Closing and session == v.session and talking(v)

pure def micCloseFailed(v: Voice, session: int): Change = shutDown(D::NoMicrophone, false, v)
```

### Alpha's reply is spoken a sentence at a time, sentences streamed before the reply is complete included, and only for the current turn

Hearing Alpha speak shows the voice service works again, so the quiet
retries start over. A sentence is said without the agent's turn tag
([reply](../assistant/reply.md), "The agent's turn tag is never drawn,
copied, quoted, emailed or spoken, and a reply still being written holds
back what may become one"), and a streamed reply that ends in what may
become one is not said past it until the next words decide.

Where the microphone's capture cancels Alpha's own voice, the microphone
opens again once the turn is sent, or at the latest with the first
sentence, while Talk continues with its microphone unmuted. The owner
speaking over Alpha then
interrupts it, as the Sunday demo build kept the phone's microphone open
through the reply (v119 apps/app/src/prototype/voice-adapter.ts:885-889).
This holds on the phone's own recognizer and on the Cloud speech relay
alike: the relay hears the owner while it plays the reply, and says when
speech starts. Discovered on the owner's Pixel: the relay's microphone was
held closed through every reply, so speaking over Alpha never stopped it.
Where the capture does not cancel Alpha's voice, the microphone stays
closed until the whole reply has been heard, as v119 held its Cloud
streaming input closed through the reply (voice-adapter.ts:889 and
984-986), so Alpha's own voice never reaches it. On the unified streaming
route, continuous TTS audio for a turn is tracked as a single playback unit
(`queued == 1`) from its first audio chunk until audio drain completes or
`Hush` silences it; `Hush` cuts local playback immediately and cancels both
in-flight LLM generation and TTS streaming on the server.

```quint
pure def canSentence(v: Voice, session: int, turn: int): bool =
  (v.phase == Thinking or v.phase == Speaking) and session == v.session and turn == v.turn and not(v.replied)

pure def sentence(v: Voice, session: int, turn: int): Change =
  val reopen = not(v.muted) and v.mic == Off and hearsOverAlpha(v)
  { state: { ...v, phase: Speaking, queued: v.queued + 1, playing: v.turn, retries: 0, mic: if (reopen) Opening else v.mic },
    out: List(Play({ session: v.session, turn: v.turn }))
      .concat(if (reopen) List(Listen({ session: v.session, network: v.network })) else List()) }

pure def stepPlaybackFollowsTheCurrentTurn(before: Voice, after: Voice, out: List[Effect]): bool =
  out.every(e => match e { | Play(p) => p.session == after.session and p.turn == after.turn | _ => true })
```

### A spoken reply says a written date, clock time, range and percentage in words

A capitalised weekday and month, in full or shortened ("Mon", "Sept."),
with a day of the month is said in full with the day as an ordinal: "Mon,
Nov 23" is "Monday, November twenty-third". A clock time is said in words:
"3:30 pm" is "three thirty P M", "9:05" is "nine oh five", "7:00" is "seven
o'clock" and "14:30" is "two thirty P M"; twelve with no minutes is "noon"
in the afternoon and "midnight" in the morning ("12 pm", "0:00"). A range
of clock times or short numbers joins its ends with "to" ("2-3 p.m.",
"09:05–10:00", "5–10 minutes"), at the end of a sentence too ("Pages
10-20."), and "%" is "percent". A range never joins two lines: a time or
number that ends one line and a list item that starts the next with a dash
stay apart. A line that ends in a
colon, such as the Calendar heading "Sun, Nov 22:", ends a sentence, and a
colon after a word inside a line is a pause. Digits in an ISO date, a phone
number or an offset such as "UTC+01:00" keep their groups, and a month name
written in lower case ("you may 3") is left as written. Only what is said
changes: the reply written in the chat is never changed.

```quint
type Meridiem = NoMeridiem | Morning | Afternoon
type ClockWords = NoonWord | MidnightWord | HourAndMinutes | HourOClock | HourAlone

pure def meridiemOf(hour: int, written: Meridiem): Meridiem =
  if (written != NoMeridiem) written else if (hour >= 13) Afternoon else if (hour == 0) Morning else NoMeridiem

pure def twelveHour(hour: int): int = if (hour % 12 == 0) 12 else hour % 12

pure def clockWords(hour: int, minute: int, written: Meridiem, minutesWritten: bool): ClockWords =
  if (minute == 0 and twelveHour(hour) == 12 and meridiemOf(hour, written) == Afternoon) NoonWord
  else if (minute == 0 and twelveHour(hour) == 12 and meridiemOf(hour, written) == Morning) MidnightWord
  else if (minute != 0) HourAndMinutes
  else if (minutesWritten and meridiemOf(hour, written) == NoMeridiem) HourOClock
  else HourAlone

pure val hourValues = Set(0, 1, 9, 11, 12, 13, 23)
pure val minuteValues = Set(0, 5, 30)
pure val writtenValues = Set(NoMeridiem, Morning, Afternoon)

pure def lawTwelveInTheAfternoonIsNoon(minutesWritten: bool): bool = clockWords(12, 0, Afternoon, minutesWritten) == NoonWord

pure def lawTwelveInTheMorningIsMidnight(minutesWritten: bool): bool =
  clockWords(12, 0, Morning, minutesWritten) == MidnightWord and clockWords(0, 0, NoMeridiem, minutesWritten) == MidnightWord

pure def lawALateClockIsAfternoon(hour: int): bool = (hour >= 13 and hour <= 23) implies meridiemOf(hour, NoMeridiem) == Afternoon

pure def lawTheHourIsSaidOnATwelveHourClock(hour: int): bool = (hour >= 0 and hour <= 23) implies (twelveHour(hour) >= 1 and twelveHour(hour) <= 12)

pure def lawMinutesAreAlwaysSaid(hour: int, minute: int, written: Meridiem): bool =
  minute != 0 implies clockWords(hour, minute, written, true) == HourAndMinutes
```

### When the whole reply has been heard, Alpha listens for the next turn

On the Cloud speech relay, the microphone reopens on the conversation's own
relay stream under the same owner when it was closed during the reply.

```quint
pure def nextTurn(heard: bool, v: Voice): Change =
  val reopen = not(v.muted) and v.mic == Off
  { state: { ...v, phase: Listening, turn: v.turn + 1, heard: heard, queued: 0, played: 0, replied: false, playing: 0,
      mic: if (reopen) Opening else v.mic },
    out: if (reopen) List(Listen({ session: v.session, network: v.network })) else List() }

pure def canSentencePlayed(v: Voice, session: int, turn: int): bool =
  v.phase == Speaking and session == v.session and turn == v.turn and v.played < v.queued

pure def sentencePlayed(v: Voice, session: int, turn: int): Change =
  val heardOne = { ...v, played: v.played + 1 }
  if (v.replied and heardOne.played == v.queued) nextTurn(false, heardOne) else { state: heardOne, out: List() }
```

### A reply that needs the owner's review in chat keeps voice listening with the microphone open

Talk takes a proposal from the agent's completed action result and the
phone's matching current enrollment, request and review target, as well as
any pending Email draft, Calendar approval, Telegram send proposal, or Slack
send draft filed by the reply (never Wallet transfers, which remain tap-only).
An admitted review shows in Ask Alpha. If Talk is on the bar, it brings up
the sheet for the review. The reply's prose creates no review. The owner
reviews and decides in chat or by voice. Any pre-review reply speech is hushed.
Talk returns to listening with the microphone open when unmuted. While Talk
listens, its notice follows any matching pending review still shown, including
while the decision is being confirmed. When that review settles or leaves this
chat, the notice clears without stopping Talk. A turn that asked Files
directly and ran its Files step says that step's result even beside the
page's card it shows ([Files](../files/index.md)), as v119 never hushed a
direct turn. The result is said in full. Talk then listens and the notice
still follows that card.

The owner's words are never matched against a phrase regex to approve or
decline a review. Silence decides nothing. While non-sensitive pending
reviews are shown in Ask Alpha (excluding Wallet transfers), the turn
carries their structured summaries (`pendingReviews`) to the agent so the
model reads what the owner means and may return a structured
`DECIDE_PENDING_REVIEW` decision for a review that was already pending
before the turn began. The phone refuses any `DECIDE_PENDING_REVIEW` that
does not match a review captured before the turn (preventing same-turn
self-approval) and executes admitted decisions through the exact same
guarded path as a tap. When the agent neither decides a pending spoken text
review nor proposes the same pending text again unchanged, that spoken text
review leaves; otherwise it stays shown with its Send and Decline while Talk
listens.

Whether a spoken turn asks for a text is the model's to read. Talk never
infers a text action from a phrase. A text review works from
any non-sensitive screen (using Messages' chosen SIM on Messages or the
phone's default texting SIM away from Messages) and names the recipient the
agent proposed, for the owner to check before Send: by the contact's name
with its number where Messages names that number, as v119's review did, and
by its number otherwise. A spoken
turn from another screen such as Messages keeps the session's capabilities
and non-Files review cards even when direct Files actions are allowed, and
a direct Files result from Messages is still spoken aloud.

What Talk says of a reply that claims a phone step follows what that step
did, never what the reply says of it. A reply claims a step when it
proposed a text to send for review or a step to run at once; any other
reply, one with a review card Talk did not show included, is said as
before, except for a view's opening notice as described below. A step
that ran here, a direct Files filter or open or a page the
owner asked for, lets the reply be said, and a direct Files step says its
own result. A review shown as a card is decided there, so the reply beside
it is not said. A claimed step Talk neither showed as a card nor ran, such
as a text whose review Talk cannot show (for example, a mismatched or
unavailable SIM or missing SMS permission) or a step the agent marked to
run at once that nothing here runs, means the reply speaks of something that
did not happen: the turn ends quietly without setting the review notice,
any queued speech is hushed, and Talk says nothing of its own about it. The
chat still shows the reply as written.

```quint
pure def canReplyEnds(v: Voice, session: int, turn: int, asks: bool, says: bool): bool =
  (v.phase == Thinking or v.phase == Speaking) and session == v.session and turn == v.turn and not(v.replied)

pure def replyEnds(v: Voice, session: int, turn: int, asks: bool, says: bool): Change =
  val kept = { ...v, reviewPending: v.reviewPending or asks }
  val listening = nextTurn(false, kept)
  if (not(says))
    { state: listening.state, out: List(Hush({ turn: v.turn })).concat(listening.out) }
  else if (v.queued == v.played) listening
  else { state: { ...kept, replied: true }, out: List() }

pure def lawAReviewSaidBesideIsNeverHushed(session: int, played: int): bool =
  val ended = replyEnds({ ...initial, phase: Speaking, mic: Off, session: session, turn: 1, queued: 2, played: played }, session, 1, true, true)
  ended.out.every(e => match e { | Hush(_) => false | _ => true }) and ended.state.reviewPending

pure def lawAQuietEndingHushesWithoutAReviewNotice(session: int, played: int): bool =
  val ended = replyEnds({ ...initial, phase: Speaking, mic: Off, session: session, turn: 1, queued: 2, played: played }, session, 1, false, false)
  ended.out.includes(Hush({ turn: 1 })) and not(ended.state.reviewPending) and ended.state.phase == Listening

pure def replySaid(claimed: bool, shown: bool, ran: bool, reported: bool): bool =
  reported or (not(shown) and (not(claimed) or ran))

pure def lawAStepThatNeitherShowedNorRanIsNeverClaimed(reported: bool): bool =
  replySaid(true, false, false, reported) == reported

pure def lawAReplyWithNoClaimOrAStepThatRanIsSaid(claimed: bool, ran: bool): bool =
  (not(claimed) or ran) implies replySaid(claimed, false, ran, false)

pure def lawAShownReviewSaysOnlyAStepResult(claimed: bool, ran: bool, reported: bool): bool =
  replySaid(claimed, true, ran, reported) == reported

pure def canReviewSettled(v: Voice): bool = talking(v) and v.reviewPending

pure def reviewSettled(v: Voice): Voice = { ...v, reviewPending: false }

pure def stepReviewKeepsVoiceAndMicrophoneOpen(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  ((via == "replyEnds" and after.reviewPending and not(after.replied)) implies
    (after.phase == Listening and talking(after)
      and out.every(e => match e { | CloseMicrophone(_) => false | Shut(_) => false | _ => true })
      and (not(after.muted) implies (opened(after.mic) or after.mic == Closing))))
    and (via == "reviewSettled" implies (talking(after) and after.phase == before.phase and after.mic == before.mic and not(after.reviewPending)))
```

### A turn Cloud refuses because the account is out of funds ends voice quietly, as Stop does

Cloud's own code for an account with no plan allowance and no credits
left decides it, never the owner's words, whether Cloud refuses a spoken
turn or the start or stream of real-time Talk. Nothing of the turn is
spoken, voice shows no text of its own about it, and it does not listen
again or fall back to another route: the conversation shuts down as Stop
shuts it. The only word of it is the conversation's one fixed line for
out of funds, with Manage plan, left once in the conversation showing as
for a refused reply, with Ask Alpha raised to its sheet when it was lower;
the next turn there clears it.

```quint
pure def canRefusedForFunds(v: Voice, session: int, turn: int): bool =
  talking(v) and v.mic != Asking and not(v.disclosing) and session == v.session and turn == v.turn and not(v.replied)

pure def refusedForFunds(v: Voice, session: int, turn: int): Change = shutDown(D::NoFailure, false, v)

pure def stepAFundingRefusalEndsVoiceQuietly(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  via == "refusedForFunds" implies
    (after.phase == Stopping and after.failure == D::NoFailure and after.queued == 0
      and out.every(e => match e { | Play(_) => false | Listen(_) => false | Send(_) => false | _ => true }))
```

### The conversation can be answered aloud, keep listening while review is pending, and listen again

```quint
pure def sometimesSpeaking(v: Voice): bool = v.phase == Speaking and v.mic == On

pure def sometimesListeningWithReviewPending(v: Voice): bool = v.phase == Listening and v.reviewPending and v.mic == On and v.sent >= 1

pure def sometimesListeningAgain(v: Voice): bool = v.phase == Listening and v.sent >= 1
```

### The microphone is off while Alpha transcribes or is stopping, and while it thinks unless its capture cancels Alpha's voice

```quint
pure def alwaysTheMicrophoneIsClosedWhileAlphaWorks(v: Voice): bool =
  ((v.phase == Transcribing or v.phase == Stopping) or (v.phase == Thinking and not(hearsOverAlpha(v))))
    implies not(opened(v.mic) or v.mic == Asking)
```

### Only the conversation's own start waits on Android's prompt

```quint
pure def alwaysTheMicrophoneIsAskedForOnlyWhileStarting(v: Voice): bool =
  (v.mic == Asking implies (v.phase == Starting and not(v.disclosing)))
    and (v.disclosing implies (v.phase == Starting and v.mic == Off))
    and (talking(v) implies (v.prompting == (v.mic == Asking)))
    and (opened(v.mic) implies (v.phase == Starting or v.phase == Listening or v.phase == Speaking
      or (v.phase == Thinking and hearsOverAlpha(v))))
```

### A quiet or stopping conversation holds nothing: no disclosure, no speech, no engine hold, no review notice and no claim, and a quiet one no microphone

Nor does it hold a quiet retry waiting.

```quint
pure def alwaysAQuietConversationHoldsNothing(v: Voice): bool =
  (quiet(v) implies v.mic == Off)
    and ((quiet(v) or v.phase == Stopping) implies
      (not(v.disclosing) and v.retryAt == 0 and v.queued == 0 and v.playing == 0 and v.claim == 0
        and not(v.engineHeld) and not(v.reviewPending)))
```

### Talk keeps what it sends in the selected Ask Alpha conversation

Starting Talk leaves the selected conversation and typed draft alone.
Every turn Talk counts or sends, and every running conversation, belongs to
a session that has started. A
first accepted utterance uses the owner's selected conversation. From a
blank chat, the first utterance may ask Chats to make one conversation
while the editor is empty and no other send is in hand. An unsent draft
keeps its own slot. Typed and spoken turns take the same exclusive posting
place while either may still reach the agent. The recorded user and reply
rows appear under the identities the agent confirms, on the latest page
of that conversation; conversational turns answered on the unified
streaming fast path record client-local rows on that latest page
(`settleUnified`) and carry unsynced recent voice turns (`recentVoiceTurns`)
to the resident agent on subsequent agent-handled turns so follow-ups keep
full context. Opening older history keeps its place. An explicit
voice mode command uses that same posting place and the active
owner. Its phone-handled answer is spoken and appears with the utterance
on the latest page of the selected conversation on this phone. A command
that changes the voice ends Talk, and its answer is read once Talk has
stopped, while that conversation still shows.

A final spoken command to open one available built-in app uses that same
place and owner. Talk gives the acknowledgment time to play, keeps it as
the answer and opens the app through the current turn's route claim. It
checks the source screen, conversation and pending reviews again after
speech. A changed screen or stopped turn cancels the move. An interim
transcript alone cannot take this shortcut. Success needs no second line.

```quint
pure def alwaysSentTurnsBelongToASession(v: Voice): bool =
  (v.sent > 0 or v.turn > 0 or talking(v)) implies v.session > 0

pure def talkCreatesBlankConversation(
  hasSelectedChat: bool, editorEmpty: bool, sendInFlight: bool
): bool =
  not(hasSelectedChat) and editorEmpty and not(sendInFlight)

pure def talkTurnCanPost(sendInFlight: bool): bool = not(sendInFlight)

pure def lawTalkRespectsSelectedChatAndExclusivePostSlot(
  hasSelectedChat: bool, editorEmpty: bool, sendInFlight: bool
): bool =
  (hasSelectedChat implies not(talkCreatesBlankConversation(hasSelectedChat, editorEmpty, sendInFlight)))
    and (sendInFlight implies not(talkTurnCanPost(sendInFlight)))
```

### A heard turn waits for the send in hand, is sent once after it, and is given up quietly only after 30 s

What the owner finished saying is never dropped because another send
still holds the posting place: a typed message on its way to the agent,
its attachments still being stored included, a typed message waiting for
the conversation Chats is making for it, a request about a subject, or the
turn the owner spoke over or stopped still letting go of the agent. The
heard turn takes the posting place only once none of these is in hand, so
the send it waited for is never refused because of it, and it is then sent
once, after that send, in the selected conversation. Only a send still in
hand 30 s after the owner's turn ended gives the turn up, and then quietly,
as a turn that ends unsent: nothing is said or shown, the turn is never
sent later. Alpha listens again, or Talk ends if Stop made this its final
turn. A turn that has taken the posting
place is no longer given up for the wait: making its conversation and
asking for its reply go on as any turn's do.

```quint
pure val spokenTurnWaitMs = 30000

pure val waitedMsValues = Set(0, 29999, 30000, 60000)

pure def heardTurnPosts(sendInHand: bool, decided: bool): bool = talkTurnCanPost(sendInHand) and not(decided)

pure def heardTurnWaits(sendInHand: bool, waitedMs: int, decided: bool): bool =
  sendInHand and waitedMs < spokenTurnWaitMs and not(decided)

pure def heardTurnGivenUp(sendInHand: bool, waitedMs: int, decided: bool): bool =
  sendInHand and waitedMs >= spokenTurnWaitMs and not(decided)

pure def lawAHeardTurnIsPostedOnceAfterTheSendInHandOrGivenUpOnlyAfterTheWait(sendInHand: bool, waitedMs: int, decided: bool): bool =
  val posts = heardTurnPosts(sendInHand, decided)
  val waits = heardTurnWaits(sendInHand, waitedMs, decided)
  val givenUp = heardTurnGivenUp(sendInHand, waitedMs, decided)
  (decided implies not(posts or waits or givenUp))
    and (not(decided) implies (posts or waits or givenUp))
    and not(posts and waits) and not(posts and givenUp) and not(waits and givenUp)
    and (posts implies not(sendInHand))
    and (givenUp implies waitedMs >= spokenTurnWaitMs)
```

### What was heard but not sent is never counted as sent

The owner sees it as "Heard so far, not sent". A turn still being heard,
transcribed has not been sent.

```quint
pure def alwaysHeardSpeechIsNotSent(v: Voice): bool =
  v.sent <= v.turn and (v.heard implies v.sent < v.turn) and v.session >= 0 and v.turn >= 0
    and ((v.phase == Starting or v.phase == Listening or v.phase == Transcribing) implies v.sent < v.turn)

pure def sometimesHeardButNotSent(v: Voice): bool = v.phase == Transcribing and v.heard and v.sent < v.turn
```

### Alpha is speaking exactly while sentences of the current turn are queued

So what Alpha is saying, streamed or not, is always known while it speaks.

```quint
pure def alwaysPlaybackIsTheCurrentTurns(v: Voice): bool =
  (v.phase == Speaking iff v.queued > 0)
    and (v.playing != 0 implies (v.playing == v.turn and v.phase == Speaking))
    and (v.phase == Speaking implies v.playing == v.turn)
    and 0 <= v.played and v.played <= v.queued
    and (v.replied implies v.phase == Speaking)
```

## Story: Mute, interrupt and stop

> As the owner, I want to mute the microphone, cut Alpha off when it is
> talking, and end the conversation at any time.

### Mute turns the microphone off and discards what was said and not yet sent, and unmuting opens it again only where Alpha listens

The microphone control acts while Alpha listens, and whenever the
microphone is open while Alpha answers. While Talk connects it waits,
dimmed and unconfirmed. While Alpha answers a turn (transcribing, thinking
or speaking) with the microphone really closed, it waits, dimmed, and shows
the microphone paused, as the Sunday demo build held it ("Microphone paused
while Alpha responds" only while its input was held closed, v119
apps/app/src/prototype/voice-adapter.ts:1116-1118 and 1631-1633,
phone.css:920; demo frames v89-064, v89-072, v89-076). Where the
microphone's capture does not cancel Alpha's voice that is the whole reply.
Where the microphone opens again while Alpha thinks or speaks, so that speaking over
Alpha interrupts it, the control shows it open and mutes it, as v119 kept the phone's
microphone open through the reply and offered Mute there
(voice-adapter.ts:885-889, 1117 and 1631). The control never shows the
microphone paused or off while it is open. Stop and the speaker stay
available. Mute while Alpha listens discards what the owner said that
has not been sent.

```quint
pure def canMute(v: Voice): bool =
  talking(v) and not(v.muted) and v.mic != Asking and (v.phase == Listening or (alphaResponds(v) and opened(v.mic)))

pure def micHeld(v: Voice): bool = alphaResponds(v) and not(v.muted) and (v.mic == Off or v.mic == Closing)

pure def mute(v: Voice): Change =
  { state: { ...v, muted: true, mic: closedMic(v.mic), heard: false }, out: closeOut(v, false) }

pure def canUnmute(v: Voice): bool = talking(v) and v.muted

pure def unmute(v: Voice): Change =
  if (mayListen(v) and v.mic == Off)
    { state: { ...v, muted: false, mic: Opening }, out: List(Listen({ session: v.session, network: v.network })) }
  else { state: { ...v, muted: false }, out: List() }

pure def alwaysMutedMeansTheMicrophoneIsOff(v: Voice): bool = v.muted implies (v.mic == Off or v.mic == Closing)

pure def alwaysMutedMeansNothingHeardWaitsToBeSent(v: Voice): bool = v.muted implies not(v.heard)

pure def sometimesMutedWhileListening(v: Voice): bool = v.muted and v.phase == Listening

pure def alwaysAnOpenMicrophoneCanBeShut(v: Voice): bool =
  (alphaResponds(v) and not(v.muted) and opened(v.mic)) implies (canMute(v) and not(micHeld(v)))

pure def alwaysAMicrophoneThatHearsAlphaIsClosedWhileItSpeaks(v: Voice): bool =
  ((v.phase == Speaking or v.phase == Thinking) and not(hearsOverAlpha(v))) implies not(opened(v.mic) or v.mic == Asking)
```

### Speaker mute is offered after the current speech bridge confirms gain control

The owner can silence Alpha without changing the microphone or interrupting
the answer. The button waits for a receipt owned by the current session and
request. While Talk connects and while that first receipt is awaited, the
speaker control stands in its place, dimmed, as the Sunday demo build drew it
(v119 apps/app/src/prototype/voice-adapter.ts:1121, the control disabled
while starting or pending). The receipt says which gain the bridge confirmed. The phone retires
its Talk gain before another conversation or reading can use local playback.

```quint
pure def canSetSpeakerMuted(v: Voice, muted: bool): bool =
  talking(v)
    and (if (muted) v.speaker == SpeakerOn else v.speaker == SpeakerOff)

pure def setSpeakerMuted(v: Voice, muted: bool): Change =
  val ticket = v.speakerTicket + 1
  { state: { ...v, speaker: if (muted) SpeakerMuting else SpeakerUnmuting, speakerTicket: ticket },
    out: List(SetSpeakerOutput({ session: v.session, speakerTicket: ticket, muted: muted })) }

pure def canSpeakerSet(v: Voice, session: int, speakerTicket: int, muted: bool, confirmed: bool): bool =
  talking(v) and v.session == session and v.speakerTicket == speakerTicket
    and (if (muted) v.speaker == SpeakerMuting else v.speaker == SpeakerUnmuting or v.speaker == SpeakerChecking)

pure def speakerSet(v: Voice, session: int, speakerTicket: int, muted: bool, confirmed: bool): Voice =
  { ...v, speaker: if (not(confirmed)) SpeakerUnavailable else if (muted) SpeakerOff else SpeakerOn }

pure def alwaysSpeakerControlsBelongToTalk(v: Voice): bool =
  v.speaker == SpeakerUnknown or talking(v)

pure def stepChangingOutputKeepsTheMicrophone(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  (via == "setSpeakerMuted" or via == "speakerSet") implies (before.mic == after.mic and before.muted == after.muted)
```

### Only admitted speech interrupts Alpha's thinking or spoken reply

Recognized words admitted by the current capture hush playback or give
up the reply Alpha is thinking about. Those words start the next turn.
Alpha's recent spoken words, including streamed sentences, are the
reference for detecting echo. Discovered in the existing app: during streamed
playback that reference was empty, so Alpha's own reply could interrupt it.
A hush silences the whole reply, the sentences still waiting to be spoken
included. Discovered on the owner's Pixel: a hush asked the phone to stop
only the newest sentence, which was still waiting behind the one being
spoken, so the phone ignored it and Alpha talked on for about ten seconds.
Discovered on the owner's Pixel: Alpha sometimes heard its own reply and
answered it, again and again. The phone's echo canceller does not promise
to take all of Alpha's voice out of the microphone, and the last of a reply
can still sound as the microphone reopens. So words that began while Alpha
spoke, or within a moment of its last audio, that are mostly Alpha's own
words in order, with at least three matching a consecutive run (allowing minor
recognition errors), are its echo. The voice service classifies what it hears
before Talk can accept it as a turn. Alpha's echo never interrupts it or
becomes a turn, even when its final transcript arrives after Alpha has stopped
speaking. Heard words are compared only with what Alpha was sounding when they
began: the sentence sounding then, the one before it, and those it has sounded
since; a sentence Alpha has queued but not yet sounded is never its echo. Two
words are echo only when Alpha sounded them together. One word is echo only
while Alpha is still sounding it, or, once heard whole, when it is one of the
first words of Alpha's reply and began within two seconds of that reply
starting to sound, where the echo canceller is still adapting, so the
owner's short "no", "wait" or "yes" still interrupts or answers. Discovered
on the owner's Pixel: one word was echo only when it was the whole reply, so
the "sure" of "Sure, taking you home" came back as the owner's next turn; and
the owner's "No." heard over the first sentence of a story was taken for
Alpha's echo because a sentence still queued said "no one", so Alpha stopped
only at the final, 1.4 seconds after the owner spoke. When they began is when
the speech started, not when the recognizer's final arrived after its
end-of-speech silence. A capture that cannot cancel Alpha's voice keeps the
microphone closed while Alpha speaks. On a full-duplex echo-cancelled capture
(on-device recognizer or Cloud/unified speech), sustained user voice
onset (`VoiceDetected` — echo-cancelled and filtered speech activity,
distinct from brief clicks, ambient noise without voice, or identified echo)
interrupts Alpha immediately while it is Speaking or Thinking, hushing
playback at once and starting the owner's next turn (`heard: true`) so the
interrupting words are captured without waiting for a full transcript; if
recognition later reports no words, `utteranceEmpty` clears `heard` without
sending. Transcript-based interruption over the Cloud speech relay still
compares recognized words against Alpha's spoken echo reference. When classifying recognized transcripts (`heardOf`), the phone's
own recognizer and the Cloud speech relay weigh words the same way. A sound
with no recognized words, a recognizer's sound tag such as [Music] or
(coughs), an empty transcript, and identified echo cannot interrupt or
become a turn. Interim previews show only speech eligible to become a
turn. A filler such as um or hmm can hush Alpha while it speaks. An interim
filler leaves the preview unchanged. A filler never starts a turn or gives
up a reply Alpha is still thinking about. The owner's words while Alpha
thinks give up that reply and are the next turn. One word, fillers aside,
heard over Alpha's voice or within a moment of it, and two words that
began while Alpha's voice was sounding, interrupt Alpha only when the
first is one of the owner's interrupt words, or the second is a word that
asks it to stop. The words that ask it to stop are stop, wait, no, nope,
pause, hold, hang, shush, quiet, enough and cancel; the other interrupt
words, yes, yep, hey, sorry, actually, alpha, what, never, go, thanks and
thank, count only first, so "okay stop" and "Captain wait" interrupt Alpha
and "That's what" does not. Any other such word or pair is
neither an interruption nor a turn, even when its final arrives after
Alpha has finished, and even after the owner's words have interrupted
Alpha. Two words begun once Alpha's voice has ended, such as "And Friday"
asked right after a reply, are the owner's turn, and words heard away from
Alpha's voice are the owner's turn however few; while Alpha thinks they
give up that reply. Discovered on the owner's Pixel: both recognizers wrote a single
word for about one sound in sixteen, "Yeah." for breathing or footsteps,
"Oh" for a keyboard, "Okay." for breathing and "Have." for hmm, and once
"Yeah." for Alpha's own voice; the phone's recognizer wrote "And very" and
"I can" for a door knock, and "That's what" over Alpha's story where no
one spoke to the phone; and once the owner's "Stop" had hushed Alpha, the
last of Alpha's voice came back as "Long anyone." and was sent as a second
turn that gave up the reply to "Stop". Known limits: the Cloud speech relay
writes hmm as "Have.", so a hmm heard over Alpha on that relay does not stop
it; an owner's one- or two-word answer outside the interrupt words, such as
"okay" or "sounds good" said as Alpha stops, is dropped; and a sound written
as words while Alpha thinks, away from its voice, gives up the reply.

How loud the words were never decides whether they are the owner's. Discovered
on the owner's Pixel with the voice QA harness, on the phone's recognizer:
while Alpha speaks, the level of what is heard is set by Alpha's own echo
and the echo canceller, so the owner's "Wait, what time is it?", "No." and
"Wait" were heard at -40 to -46 dBFS, below the -38 dBFS a near voice had to
reach, and never interrupted Alpha; a television's words, played 15 dB
quieter, were heard at -43 to -48.5 dBFS, in the same band. The owner chose
words interrupting Alpha as a requirement and a television not interrupting
it as best effort, so words from a television or across the room that are
not Alpha's echo and are more than a stray word or pair do interrupt it; the
voice QA harness reports how often.

Once the owner's words have interrupted Alpha, that segment is theirs, on
either recognizer: Talk removes a matching run of at least three words
from its start, or one or two matching recent words before the owner's
first interrupt word. The owner's last words are always kept. Discovered on the owner's Pixel: "Wait, what time is it?" over Alpha's
story was sent as "Captain Wait, what time? Is it?". Discovered on the
owner's Pixel: a cough, a clap or the room stopped Alpha mid-sentence,
because the phone's voice detector alone hushed it; and over the Cloud
speech relay an empty transcript of what was heard so far hushed Alpha.

```quint
type Heard = Words | VoiceDetected | Filler | Stray | NoWords | Echo

type Hearing = { words: int, fillers: int, first: str, second: str, echo: bool, overAlpha: bool, duringAlpha: bool }

pure val stopWords = Set(
  "stop", "wait", "no", "nope", "pause", "hold", "hang", "shush", "quiet", "enough", "cancel")

pure val leadWords = Set(
  "yes", "yep", "hey", "sorry", "actually", "alpha", "what", "never", "go", "thanks", "thank")

pure def interruptWord(word: str): bool = stopWords.contains(word) or leadWords.contains(word)

pure def interruptHeard(h: Hearing): bool = interruptWord(h.first) or stopWords.contains(h.second)

pure def shortStray(h: Hearing): bool =
  h.overAlpha and not(interruptHeard(h)) and (h.words == 1 or (h.words == 2 and h.duringAlpha))

pure def heardOf(h: Hearing): Heard =
  if (h.words + h.fillers <= 0) NoWords
  else if (h.overAlpha and h.echo) Echo
  else if (h.words <= 0) Filler
  else if (shortStray(h)) Stray
  else Words

pure def makesATurn(heard: Heard): bool = heard == Words

pure def interrupts(phase: Phase, heard: Heard): bool =
  (phase == Speaking and (heard == Words or heard == VoiceDetected or heard == Filler))
    or (phase == Thinking and (heard == Words or heard == VoiceDetected))

pure def canBargeIn(v: Voice, session: int, heard: Heard): bool =
  v.mic == On and v.duplex and not(v.muted) and session == v.session and interrupts(v.phase, heard)

pure def bargeIn(v: Voice, session: int, heard: Heard): Change =
  val n = nextTurn(heard == Words or heard == VoiceDetected, v)
  { state: n.state, out: List(Hush({ turn: v.turn })).concat(n.out) }

pure def answering(phase: Phase, session: int): Voice =
  { ...initial, phase: phase, mic: On, duplex: true, session: session, turn: 1, sent: 1,
    queued: if (phase == Speaking) 1 else 0, playing: if (phase == Speaking) 1 else 0 }

pure def oneWord(word: str): Hearing = { words: 1, fillers: 0, first: word, second: "", echo: false, overAlpha: true, duringAlpha: true }

pure val hearingValues = Set(
  { words: 0, fillers: 0, first: "", second: "", echo: false, overAlpha: true, duringAlpha: true },
  { words: 0, fillers: 1, first: "", second: "", echo: false, overAlpha: true, duringAlpha: true },
  { words: 0, fillers: 1, first: "", second: "", echo: false, overAlpha: false, duringAlpha: false },
  { words: 3, fillers: 0, first: "", second: "", echo: true, overAlpha: true, duringAlpha: true },
  { words: 3, fillers: 0, first: "", second: "", echo: true, overAlpha: false, duringAlpha: false },
  { words: 2, fillers: 0, first: "", second: "", echo: false, overAlpha: true, duringAlpha: true },
  { words: 2, fillers: 0, first: "", second: "", echo: false, overAlpha: false, duringAlpha: false },
  { words: 2, fillers: 1, first: "", second: "", echo: false, overAlpha: true, duringAlpha: true },
  { words: 1, fillers: 0, first: "yeah", second: "", echo: false, overAlpha: true, duringAlpha: true },
  { words: 1, fillers: 0, first: "okay", second: "", echo: false, overAlpha: false, duringAlpha: false },
  { words: 1, fillers: 1, first: "oh", second: "", echo: false, overAlpha: true, duringAlpha: true },
  { words: 1, fillers: 0, first: "stop", second: "", echo: false, overAlpha: true, duringAlpha: true },
  { words: 1, fillers: 0, first: "yes", second: "", echo: false, overAlpha: true, duringAlpha: true },
  { words: 1, fillers: 0, first: "wait", second: "", echo: true, overAlpha: true, duringAlpha: true },
  { words: 2, fillers: 0, first: "long", second: "anyone", echo: false, overAlpha: true, duringAlpha: true },
  { words: 2, fillers: 0, first: "and", second: "very", echo: false, overAlpha: false, duringAlpha: false },
  { words: 2, fillers: 0, first: "captain", second: "wait", echo: false, overAlpha: true, duringAlpha: true },
  { words: 3, fillers: 0, first: "tell", second: "me", echo: false, overAlpha: true, duringAlpha: true },
  { words: 2, fillers: 0, first: "and", second: "friday", echo: false, overAlpha: true, duringAlpha: false },
  { words: 2, fillers: 0, first: "that's", second: "what", echo: false, overAlpha: true, duringAlpha: true },
  { words: 2, fillers: 0, first: "okay", second: "stop", echo: false, overAlpha: true, duringAlpha: true })

pure val wordValues = Set("stop", "wait", "no", "yes", "yep", "what", "um", "yeah", "okay", "oh", "have", "you", "")

pure def lawASoundWithoutWordsNeverInterruptsAlphaOrBecomesATurn(hearing: Hearing, phase: Phase, session: int): bool =
  (hearing.words + hearing.fillers <= 0)
    implies (not(makesATurn(heardOf(hearing))) and not(canBargeIn(answering(phase, session), session, heardOf(hearing))))

pure def lawAlphasEchoNeverInterruptsItOrBecomesATurn(hearing: Hearing, phase: Phase, session: int): bool =
  (hearing.overAlpha and hearing.echo)
    implies (not(makesATurn(heardOf(hearing))) and not(canBargeIn(answering(phase, session), session, heardOf(hearing))))

pure def lawAStrayWordOrPairOverAlphaNeverInterruptsItNorBecomesATurn(hearing: Hearing, phase: Phase, session: int): bool =
  shortStray(hearing)
    implies (not(makesATurn(heardOf(hearing))) and not(canBargeIn(answering(phase, session), session, heardOf(hearing))))

pure def lawAFewWordsAwayFromAlphaAreTheOwnersTurn(word: str): bool =
  heardOf({ words: 1, fillers: 0, first: word, second: "", echo: false, overAlpha: false, duringAlpha: false }) == Words
    and heardOf({ words: 2, fillers: 0, first: word, second: word, echo: false, overAlpha: false, duringAlpha: false }) == Words

pure def lawTwoWordsBegunAfterAlphasVoiceEndedAreTheOwnersTurn(word: str): bool =
  heardOf({ words: 2, fillers: 0, first: word, second: word, echo: false, overAlpha: true, duringAlpha: false }) == Words

pure def lawThreeWordsOverAlphaThatAreNotItsEchoInterruptIt(session: int): bool =
  canBargeIn(answering(Speaking, session), session,
    heardOf({ words: 3, fillers: 0, first: "tell", second: "me", echo: false, overAlpha: true, duringAlpha: true }))

pure def pairOverAlpha(first: str, second: str): Heard =
  heardOf({ words: 2, fillers: 0, first: first, second: second, echo: false, overAlpha: true, duringAlpha: true })

pure def lawAStopWordInterruptsAlphaAfterAnyWordButOtherInterruptWordsOnlyFirst(word: str, session: int): bool =
  (stopWords.contains(word) implies canBargeIn(answering(Speaking, session), session, pairOverAlpha("okay", word)))
    and (leadWords.contains(word) implies pairOverAlpha("that's", word) == Stray)

pure def lawShortInterruptWordsInterruptAlpha(word: str, session: int): bool =
  interruptWord(word)
    implies (canBargeIn(answering(Speaking, session), session, heardOf(oneWord(word)))
      and canBargeIn(answering(Thinking, session), session, heardOf(oneWord(word))))

pure def lawAFillerStopsAlphaSpeakingButIsNeverSentNorGivesUpAReply(session: int): bool =
  canBargeIn(answering(Speaking, session), session, Filler)
    and not(bargeIn(answering(Speaking, session), session, Filler).state.heard)
    and not(canBargeIn(answering(Thinking, session), session, Filler))
    and not(makesATurn(Filler))

pure def lawTheOwnersWordsInterruptAlphaThinkingOrSpeaking(session: int): bool =
  canBargeIn(answering(Speaking, session), session, Words) and canBargeIn(answering(Thinking, session), session, Words)
    and bargeIn(answering(Thinking, session), session, Words).out.includes(Hush({ turn: 1 }))

pure def lawSustainedVoiceOverAlphaInterruptsImmediately(session: int): bool =
  canBargeIn(answering(Speaking, session), session, VoiceDetected)
    and canBargeIn(answering(Thinking, session), session, VoiceDetected)
    and bargeIn(answering(Speaking, session), session, VoiceDetected).state.phase == Listening
    and bargeIn(answering(Speaking, session), session, VoiceDetected).state.heard
    and bargeIn(answering(Speaking, session), session, VoiceDetected).out.includes(Hush({ turn: 1 }))

pure def lawAlphasOwnVoiceNeverInterruptsIt(session: int, heard: Heard): bool =
  not(canBargeIn({ ...answering(Speaking, session), duplex: false }, session, heard))

pure def sometimesInterruptedBySpeech(v: Voice): bool = v.phase == Listening and v.heard and v.sent >= 1 and v.mic == On

pure def sometimesListeningWhileAlphaThinks(v: Voice): bool = v.phase == Thinking and v.mic == On

pure val eval_witness_sometimesListeningWhileAlphaThinks = (
  ("startTalking", 0), ("answerPrompt", true), ("micOpened", 1, true), ("speechHeard", 1),
  ("turnEnded", 1), ("micClosed", 1), ("micOpened", 1, true)
)
```

### Interrupt stops Alpha speaking and listens for the next turn

The conversation bar announces the current phase. Only during a spoken
reply does the waveform offer **Interrupt and listen**. Each button has
at least 48 dp of touch space in each direction. The bar can wrap on a
narrow screen. With reduced motion the bars stay still.

In the native chat overlay, Interrupt belongs to the reply the owner
heard. Stop or a replacement reply retires the control. An open microphone
keeps its capture. If a new recording is needed, the overlay waits for
playback to stop before opening it. It leaves the microphone closed when
that stop fails or the owner changes. Late playback callbacks cannot start
a second recording or replace words still being transcribed.

```quint
pure def canInterrupt(v: Voice): bool = v.phase == Speaking

pure def interrupt(v: Voice): Change =
  val n = nextTurn(false, v)
  { state: n.state, out: List(Hush({ turn: v.turn })).concat(n.out) }

pure def stepInterruptKeepsTheSessionAndHushesBeforeListening(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  via == "interrupt" implies (
    before.phase == Speaking and after.phase == Listening and after.session == before.session and after.turn == before.turn + 1
    and (if (before.mic == Off and not(before.muted))
      after.mic == Opening and out == List(Hush({ turn: before.turn }), Listen({ session: before.session, network: before.network }))
    else after.mic == before.mic and out == List(Hush({ turn: before.turn }))))
```

### Stop shuts the conversation down, and a stop asked for the keyboard then hands it over

Stop always cancels immediately: it discards any unsent audio or words,
closes the microphone, hushes playback, aborts any turn in flight, and
shuts the conversation down. Automatic endpointing commits and sends captured speech without a separate
Send button beside Stop. A stop is settled once
the microphone and speech are confirmed off. Only
what could go on listening or making sound counts: the agent acknowledging
that it closed its side of the speech session, a Cloud speech session the
relay was never asked to start or refused to start, and the speaker's volume
being set back do not. Talk's
controls offer Stop (cancel) without a separate Send button beside it, and no keyboard switch.
Stop sends one shutdown request for the current session. Its only other
request is to release the speech engine if this conversation held it.

```quint
pure def shutDown(failure: D::Failure, keyboard: bool, v: Voice): Change =
  { state: { ...v, phase: Stopping, failure: failure, mic: closedMic(v.mic), heard: false, disclosing: false, retryAt: 0,
      queued: 0, played: 0, replied: false, playing: 0, claim: 0, claimRoute: 0, engineHeld: false, reviewPending: false, speaker: SpeakerUnknown },
    out: List(Shut({ session: v.session, keyboard: keyboard })).concat(releaseOut(v)) }

pure def canStop(v: Voice, keyboard: bool): bool = talking(v)

pure def stop(v: Voice, keyboard: bool): Change = shutDown(D::NoFailure, keyboard, v)

pure def stepStopAlwaysShutsDown(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  via == "stop" implies
    (after.phase == Stopping and not(after.heard) and after.sent == before.sent
      and (out == List(Shut({ session: before.session, keyboard: false })).concat(releaseOut(before))
        or out == List(Shut({ session: before.session, keyboard: true })).concat(releaseOut(before))))

pure def canStopped(v: Voice, confirmed: bool): bool = v.phase == Stopping

pure def stopped(v: Voice, confirmed: bool): Change =
  { state: { ...v, phase: if (v.failure == D::NoFailure) Idle else Failed, mic: Off, network: false, latched: v.latched or not(confirmed) },
    out: if (confirmed) List() else List(Release({ afterMs: releaseAgainMs })) }

pure val fair_stopped = "weak"

pure def leadsToAStopSettles(v: Voice, later: Voice): bool = v.phase == Stopping implies later.phase != Stopping

pure def canDismiss(v: Voice): bool = v.phase == Failed

pure def dismiss(v: Voice): Voice = { ...v, phase: Idle, failure: D::NoFailure }
```

### A stop that could not be confirmed keeps voice closed until the microphone and speech are confirmed off

The microphone or speech may still be running, so neither a conversation
nor dictation starts, and no words are shown. Alpha asks again whether they
are off two seconds after the stop, then, while they are still not, after
twice as long each time, up to every thirty seconds, and at once each time
it returns to the foreground; once they are, voice opens again and Talk is
offered, with no restart.

For native live capture the microphone and the transcription connection
end separately. The pinned speech bridge returns a positive duration for
the matching capture only after the recorder has stopped and released its
resources. A zero duration with an unconfirmed close cannot establish
release. A local release alone never authorizes using the transcript or
starting a queued capture. Both require the matching server close.

```quint
pure val releaseAgainMs = 2000

pure val releaseAgainMostMs = 30000

pure val afterMsValues = Set(0, 2000, 16000, 30000)

pure def againAfter(afterMs: int): int =
  if (afterMs < releaseAgainMs) releaseAgainMs
  else if (afterMs * 2 > releaseAgainMostMs) releaseAgainMostMs
  else afterMs * 2

pure def alwaysAnUnconfirmedStopKeepsVoiceClosed(v: Voice): bool =
  v.latched implies (quiet(v) and v.recorder.stage == D::Closed)

pure def canReleased(v: Voice, confirmed: bool, afterMs: int): bool = v.latched

pure def released(v: Voice, confirmed: bool, afterMs: int): Change =
  { state: { ...v, latched: not(confirmed) },
    out: if (confirmed) List() else List(Release({ afterMs: againAfter(afterMs) })) }

pure def stepAnUnconfirmedStopIsAskedAgain(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  ((after.latched and not(before.latched)) implies out.includes(Release({ afterMs: releaseAgainMs })))
    and ((via == "released" and after.latched) implies not(out.every(e => match e { | Release(_) => false | _ => true })))

pure def sometimesStopUnconfirmed(v: Voice): bool = v.latched
```

### A failed conversation ends quietly: why it failed is kept only until voice returns to idle, and nothing is shown

As in the existing app, a conversation that could not start or went on
failing shows no words: voice returns to idle at once, and Talk is offered
again. Talk asked for during a call or while speech is unavailable, from
Ask Alpha or the communications bar, does nothing and shows no words, and
speech that cannot be played ends the turn the same way, with no words.

```quint
pure def alwaysAFailureIsKeptOnlyOnceStopped(v: Voice): bool =
  (v.phase == Failed implies v.failure != D::NoFailure)
    and (v.failure != D::NoFailure implies (v.phase == Failed or v.phase == Stopping))
    and (v.failure == D::NoFailure or v.failure == D::Denied or v.failure == D::NoMicrophone or v.failure == D::Recognition)

pure def canOpenSettings(v: Voice): bool = v.failure == D::Denied or D::offersSettings(v.recorder)

pure def openSettings(v: Voice): Change = { state: v, out: List(OpenSettings) }

pure def sometimesDenied(v: Voice): bool = v.phase == Failed and v.failure == D::Denied
```

## Story: Pause for a phone call

> As the owner, I want a call to end Talk and release the microphone and
> speaker. After the call, I can choose to start Talk again.

### A phone call ends Talk quietly, and only the owner starts it again

Talk releases its audio and retires its in-flight turn under the normal
confirmed stop, and shows no words: no toast, popup, banner or status
line, then or when Alpha shows again. A call reported by the phone or a
matching native speech request can identify this stop. If the activity
hid during Talk, remember whether a call was observed until Alpha shows
again; a plain app switch clears the pending cause the same way. Only an
explicit Talk request starts a new conversation after the call. A call
state the phone has not told is not a call, and does not keep Talk from
starting.

```quint
pure def canCallInterrupted(v: Voice, session: int, foreground: bool): bool =
  session == v.session and (talking(v) or v.callNotice == AwaitingCallCause)

pure def callInterrupted(v: Voice, session: int, foreground: bool): Change =
  val ended = if (talking(v)) shutDown(D::NoFailure, false, v) else { state: v, out: List() }
  { state: { ...ended.state, callNotice: if (foreground) NoCallNotice else CallNoticeOnReturn }, out: ended.out }

pure def stepACallStopsTalk(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  (via == "callInterrupted") implies (not(talking(after)) and
    out.every(e => match e { | Listen(_) => false | _ => true }))

pure def sometimesCallNoticeOnReturn(v: Voice): bool = v.callNotice == CallNoticeOnReturn
```

## Story: Keep talking when speech fails

> As the owner, I want a failing network service not to end my
> conversation: carry on on the phone, wait out a brief refusal, and only
> tell me when nothing works.

### A network failure moves the conversation to the phone at once: a turn not yet sent is not sent again, and a reply under way finishes in the phone's voice

The phone's speech must be ready; the route then holds the network off. A
failure with the phone's speech unavailable holds nothing. A failure of the
microphone opened while Alpha thinks is not a failure of the turn, which
was already sent: see "A microphone that fails while Alpha thinks loses only
itself, and Alpha's reply still comes".
Otherwise, once the owner's turn is sent, the conversation keeps its session
and turn: the reply goes on in the phone's own voice, the sentence the
network cut off said again from its start, the speaker kept as the owner set
it, and Alpha then listens on the phone. Discovered on the owner's Pixel:
Cloud speech that failed while Alpha spoke cut the reply off mid-sentence
and dropped the rest of it.

```quint
pure def canSpeechFailed(v: Voice, session: int, fault: R::Fault, wait: int, deviceReady: bool, now: int): bool =
  talking(v) and session == v.session and v.mic != Asking and not(v.disclosing) and v.retryAt == 0
    and now >= 0

pure def speechFailed(v: Voice, session: int, fault: R::Fault, wait: int, deviceReady: bool, now: int): Change =
  val route = if (not(v.network)) v.route
    else if (deviceReady) R::noteFailure(v.route, fault, wait, now) else R::clearHold(v.route)
  val transient = fault == R::Brief or fault == R::RateLimited
  val base = { ...v, route: route, queued: 0, played: 0, replied: false, playing: 0, claim: 0, claimRoute: 0, speaker: SpeakerUnknown }
  val shut = List(Shut({ session: v.session, keyboard: false }))
  val onPhone = begin(false, { ...base, phase: Starting, session: v.session + 1, turn: v.turn + 1, heard: false, mic: Off })
  val replying = v.phase == Thinking or v.phase == Speaking
  if (v.phase == Thinking and opened(v.mic)) { state: { ...v, mic: Off }, out: List() }
  else if (v.network and R::fallsBack(fault) and deviceReady and replying)
    { state: { ...v, route: route, network: false, mic: Off, duplex: false },
      out: List(ToPhone({ session: v.session, muted: v.speaker == SpeakerOff or v.speaker == SpeakerMuting })) }
  else if (v.network and R::fallsBack(fault) and v.played == 0 and v.queued == 0 and deviceReady)
    { state: onPhone.state, out: shut.concat(onPhone.out) }
  else if (transient and v.retries < 2 and wait <= 30000)
    { state: { ...base, phase: Starting, mic: Off, turn: v.turn + 1, heard: false, retries: v.retries + 1,
        retryAt: now + (if (wait > 0) wait else 2000) }, out: shut }
  else shutDown(if (transient) D::NoFailure else D::Recognition, false, { ...v, route: route })

pure def sometimesFellBackToThePhone(v: Voice): bool = v.phase == Listening and not(v.network) and v.route.holdUntil > 0 and v.session >= 2

pure def sometimesAReplyFinishesOnThePhone(v: Voice): bool = v.phase == Speaking and not(v.network) and v.route.holdUntil > 0 and v.session == 1

pure val eval_witness_sometimesAReplyFinishesOnThePhone = (
  ("accountChanged", R::CloudAccount, 1), ("startTalking", 0), ("answerPrompt", true), ("micOpened", 1, false),
  ("speechHeard", 1), ("turnEnded", 1), ("micClosed", 1), ("sentence", 1, 1), ("speechFailed", 1, R::Brief, 0, true, 0)
)

pure def stepAReplyUnderWayKeepsItsTurn(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  (via == "speechFailed" and before.network and not(after.network) and (before.phase == Thinking or before.phase == Speaking) and talking(after))
    implies (after.session == before.session and after.turn == before.turn and after.phase == before.phase
      and after.queued == before.queued and after.played == before.played and after.replied == before.replied
      and out.every(e => match e { | Shut(_) => false | _ => true }))
```

### A microphone that fails while Alpha thinks loses only itself, and Alpha's reply still comes

If the microphone opened to hear the owner over Alpha's thinking reports
a fault, only that microphone closes. The turn sent stays in hand and the
reply can continue. Alpha can reopen the microphone with the reply or once
it has been heard. The Cloud speech relay carries Alpha's
voice too, so a relay that failed is not used again: the reply is said in
the phone's own voice, and the next microphone opens a new relay.
Discovered in review: with the
microphone open while Alpha thinks, the Cloud relay refusing to start or
falling silent, as it did every few minutes on the owner's Pixel, moved
the conversation to the phone or ended it, and the turn already sent was
given up without a word.

```quint
pure def stepAFailedMicrophoneWhileAlphaThinksKeepsItsReply(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  ((via == "speechFailed" or via == "micFailed") and before.phase == Thinking and opened(before.mic))
    implies (after.phase == Thinking and after.session == before.session and after.turn == before.turn
      and after.sent == before.sent and after.mic == Off and out.length() == 0)

pure def sometimesAlphaThinksOnAfterItsMicrophoneFailed(v: Voice): bool =
  v.phase == Thinking and v.duplex and not(v.muted) and v.mic == Off

pure val eval_witness_sometimesAlphaThinksOnAfterItsMicrophoneFailed = (
  ("startTalking", 0), ("answerPrompt", true), ("micOpened", 1, true), ("speechHeard", 1),
  ("turnEnded", 1), ("micClosed", 1), ("micFailed", 1)
)
```

### A brief refusal is retried quietly after the server's wait, at most twice; a long wait or a third refusal ends voice calmly

Discovered by the proof: the time of a retry is never before the start of
time, so a conversation with no retry waiting holds none.

```quint
pure def canRetryDue(v: Voice, now: int): bool = v.phase == Starting and v.retryAt > 0 and now >= v.retryAt

pure def retryDue(v: Voice, now: int): Change =
  begin(onNetwork(v.route, now), { ...v, session: v.session + 1, retryAt: 0 })

pure def alwaysAtMostTwoQuietRetries(v: Voice): bool =
  0 <= v.retries and v.retries <= 2 and v.retryAt >= 0
    and (v.retryAt > 0 implies (v.phase == Starting and v.retries > 0 and v.mic == Off and not(v.disclosing)))

pure def sometimesSecondQuietRetry(v: Voice): bool = v.retries == 2 and v.retryAt > 0
```

## Story: Go where the conversation takes me

> As the owner, I want Alpha to open the screen it is talking about and
> keep talking there, and to keep talking when I go somewhere else myself.
> If I ask for Messages, I want to hear the acknowledgment first and see
> Messages as soon as it is ready.

### An active voice conversation may ask the shell to open Home or any admitted screen

Place 1 names Home and every higher place names an admitted app. A
stored or completed reply moves the shell only by what its actions prepared, a view,
a page or directions, never by the words of the reply. The launcher opens
the prepared directions in Maps and waits for the owner's Start.
A streaming preview cannot move the shell. An admitted navigation
belongs to the current voice turn and the source route that it was sent
from. Once admitted, its claim remains until the shell's route is observed
or the shell declines to move.

```quint
pure def canAgentNavigates(v: Voice, session: int, turn: int, place: int, sourceRoute: int): bool =
  canSentence(v, session, turn) and v.claim == 0 and place > 0 and sourceRoute >= 0

pure def agentNavigates(v: Voice, session: int, turn: int, place: int, sourceRoute: int): Change =
  { state: { ...v, claim: place, claimRoute: sourceRoute + 1 }, out: List(Navigate({ session: session, turn: turn, place: place, sourceRoute: sourceRoute })) }

pure def stepNavigationBelongsToItsTurn(before: Voice, after: Voice, out: List[Effect]): bool =
  out.every(e => match e {
    | Navigate(n) => before.claim == 0 and after.claim == n.place and after.claimRoute == n.sourceRoute + 1
      and canSentence(before, n.session, n.turn)
    | _ => true
  })
```

### A stored reply for one app can open it before the stream ends

A stored reply with just one root view prepared for this screen can open that
app or Home while the agent finishes delivery. This applies only to a
current, nonsensitive screen with no pending review or attachment. Pages,
subviews and replies with other steps wait for the terminal result. Both
paths use the same claim. Even a declined claim is never tried again on
the final frame. A preview, acknowledgment or tool name cannot open a view.

When the entire reply is the opening notice for that one app or Home, it
stays in chat. The visible switch confirms it. If the view cannot open on
the same screen, Talk reports that instead. Talk keeps every substantive
answer, including extra information alongside a view.

```quint
pure def opensAtReady(singleRoot: bool, currentScreen: bool, pendingReview: bool, attached: bool): bool =
  singleRoot and currentScreen and not(pendingReview) and not(attached)

pure def lawAStoredViewCannotDisplaceReviewOrAnAttachment(pendingReview: bool, attached: bool): bool =
  (pendingReview or attached) implies not(opensAtReady(true, true, pendingReview, attached))

pure def lawOnlyOnePreparedViewOnTheCurrentScreenCanOpenEarly(singleRoot: bool, currentScreen: bool): bool =
  opensAtReady(singleRoot, currentScreen, false, false) == (singleRoot and currentScreen)

type ViewSpeech = SayAnswer | SayCouldNotOpen | NoViewSpeech

pure def viewSpeech(statusOnly: bool, switched: bool, sameSource: bool): ViewSpeech =
  if (not(statusOnly)) SayAnswer
  else if (switched or not(sameSource)) NoViewSpeech
  else SayCouldNotOpen

pure def lawAVisibleSwitchNeedsNoSpokenNotice(sameSource: bool): bool =
  viewSpeech(true, true, sameSource) == NoViewSpeech

pure def lawARefusedViewIsReportedOnlyOnItsOwnScreen(sameSource: bool): bool =
  viewSpeech(true, false, sameSource) == (if (sameSource) SayCouldNotOpen else NoViewSpeech)

pure def lawAnAnswerBesideAViewIsStillSpoken(switched: bool, sameSource: bool): bool =
  viewSpeech(false, switched, sameSource) == SayAnswer
```

### An exact spoken Files request may follow its own leased navigation once

After its reply finishes, the agent's one direct filter, or open by path,
can open Files from another screen when the same voice turn, source and
direct-action permission still hold; the turn keeps its words for the
phone's result only once the agent proposes a Files action. A result
position only refers to an existing Files listing. It uses the same spoken
navigation claim. Stop and the owner's navigation can retire the request
before the file action.

```quint
pure def alwaysNavigationClaimRequiresTalking(v: Voice): bool =
  v.claim != 0 implies talking(v)

pure def spokenFilesNavigationAdmitted(
  sameVoiceTurn: bool, sameSourceScreen: bool, directActionPermitted: bool,
  retiredByOwnerOrStop: bool, alreadyFollowed: bool
): bool =
  sameVoiceTurn and sameSourceScreen and directActionPermitted
    and not(retiredByOwnerOrStop) and not(alreadyFollowed)

pure def lawSpokenFilesNavigationRunsAtMostOnceWhileActive(
  sameVoiceTurn: bool, sameSourceScreen: bool, directActionPermitted: bool
): bool =
  not(spokenFilesNavigationAdmitted(sameVoiceTurn, sameSourceScreen, directActionPermitted, true, false))
    and not(spokenFilesNavigationAdmitted(sameVoiceTurn, sameSourceScreen, directActionPermitted, false, true))
```

### A navigation claim is released when the shell does not open its destination

```quint
pure def canClaimReleased(v: Voice, session: int): bool =
  talking(v) and session == v.session and v.claim != 0

pure def claimReleased(v: Voice, session: int): Voice =
  { ...v, claim: 0, claimRoute: 0 }
```

### Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for

The shell names the exact route and whether Talk wrote it. Switching apps,
going Home or a screen an app opens for the agent never ends Talk: the
owner stops it with Stop. Only the spoken move Talk claimed counts
as followed; any other navigation, the owner's arriving at the requested
destination by hand included, releases a claim still waiting, so that spoken
move can no longer open anything.

Across native activities only a live Talk session with its microphone
unmuted may pass the selected conversation and interim transcript to Core.
The speaker setting is independent. Once Core accepts the handoff, a muted
speaker stays muted in either app. A missing setting leaves Core’s speaker
as it was. A malformed setting rejects the handoff. A stale handoff cannot
change the volume or start recording. A denied prompt,
a manually typed draft or a stopped session cannot reopen the microphone.
The receiving service must still be serving the same owner and launch.
A delayed recognition callback cannot send another turn after Stop.
Replacing the foreground service while another instance already hosts
the same conversation preserves voice for the same owner and resident.
A retired service cannot update its notification. Losing the last host
ends capture and playback and cancels any pending handoff. Restarting
the service does not reopen that microphone or discard the conversation.
Destroying the original activity after a successful handoff does not cancel
the final words already requested by Core. If the next recording contains
no speech, the final words are available to review as an unsent draft.

If Core never claims the handoff, the Assistant app may put the final
words, or the last interim words if recognition returned nothing, in
the still empty editor. It checks the same unlocked owner, resident
session, thread, microphone access and unchanged editor before doing
so. This never sends a message. Stop, a new capture, an edit, a changed
attachment or a changed session prevents that recovery. The unedited
words do not follow the owner through recreation or reconnection.

A local PCM16 recording spanning at most 16 sample steps is treated as
silence before loading recognition. A short quiet ending above that range
still goes to the recognizer. If that recording yields no final words,
the first part of the handoff remains unverified even when the recognizer
reported no speech onset or preview. Core keeps any continuation as an
unsent draft. Confirmed silence without an earlier preview still allows
new speech to be sent under the usual handoff rules.

```quint
pure val signalSpanValues = Set(0, 1, 16, 17, 65535)

type FirstClip = VerifiedWords | VerifiedQuiet | UnresolvedAudio

pure def firstClip(signalSpan: int, previewOrOnset: bool, answered: bool, wordsReturned: bool): FirstClip =
  if (not(answered) or signalSpan < 0) UnresolvedAudio
  else if (signalSpan > 16) (if (wordsReturned) VerifiedWords else UnresolvedAudio)
  else if (previewOrOnset) UnresolvedAudio else VerifiedQuiet

pure def handoffDraftOnly(liveClaim: bool, signalSpan: int, previewOrOnset: bool, answered: bool, wordsReturned: bool): bool =
  liveClaim and firstClip(signalSpan, previewOrOnset, answered, wordsReturned) == UnresolvedAudio

pure def lawASignalWithoutFinalWordsKeepsTheContinuationInReview(signalSpan: int, previewOrOnset: bool, answered: bool): bool =
  (signalSpan > 16 or previewOrOnset or not(answered)) implies
    handoffDraftOnly(true, signalSpan, previewOrOnset, answered, false)

pure def lawConfirmedSilenceEndsAtSixteenSteps(signalSpan: int): bool =
  (firstClip(signalSpan, false, true, false) == VerifiedQuiet) iff (0 <= signalSpan and signalSpan <= 16)

pure def speakerMutedAfterHandoff(coreMuted: bool, sourceMuted: bool, accepted: bool): bool =
  coreMuted or (accepted and sourceMuted)

pure def lawHandoffNeverTurnsTheSpeakerBackOn(coreMuted: bool, sourceMuted: bool, accepted: bool): bool =
  val muted = speakerMutedAfterHandoff(coreMuted, sourceMuted, accepted)
  (coreMuted implies muted) and ((accepted and sourceMuted) implies muted) and
    (not(accepted) implies muted == coreMuted)

pure def canNavigated(v: Voice, place: int, arrivedRoute: int, spoken: bool): bool =
  place > 0 and arrivedRoute > 0

pure def navigated(v: Voice, place: int, arrivedRoute: int, spoken: bool): Change =
  if (not(talking(v))) { state: v, out: List() }
  else if (spoken and v.claim != 0 and place == v.claim and v.claimRoute == arrivedRoute)
    { state: { ...v, claim: 0, claimRoute: 0, followed: place }, out: List() }
  else { state: { ...v, claim: 0, claimRoute: 0 }, out: List() }

pure def stepVoiceFollowsOnlyItsOwnNavigation(before: Voice, via: str, after: Voice): bool =
  via == "navigated" implies (talking(after) == talking(before) and after.phase == before.phase and after.mic == before.mic
    and (talking(before) implies after.claim == 0)
    and (after.followed != before.followed implies (before.claim != 0 and after.followed == before.claim)))

pure def alwaysAClaimBelongsToAnActiveConversation(v: Voice): bool =
  (v.claim != 0 implies (v.phase == Listening or v.phase == Transcribing or v.phase == Thinking or v.phase == Speaking))
    and v.claim >= 0 and v.claimRoute >= 0 and ((v.claim == 0) == (v.claimRoute == 0))

pure def sometimesFollowedItsNavigation(v: Voice): bool = v.followed != 0 and talking(v)

pure val eval_witness_sometimesFollowedItsNavigation = (
  ("startTalking", 0), ("answerPrompt", true), ("micOpened", 1, false), ("speechHeard", 1),
  ("turnEnded", 1), ("micClosed", 1), ("agentNavigates", 1, 1, 1, 0), ("navigated", 1, 1, true)
)

pure def sometimesFollowedAgentNavigationWhileListening(v: Voice): bool = v.phase == Listening and v.followed != 0 and v.mic == On

pure val eval_witness_sometimesFollowedAgentNavigationWhileListening = (
  ("startTalking", 0), ("answerPrompt", true), ("micOpened", 1, false), ("speechHeard", 1),
  ("turnEnded", 1), ("micClosed", 1), ("agentNavigates", 1, 1, 1, 0), ("navigated", 1, 1, true),
  ("replyEnds", 1, 1, false, false), ("micOpened", 1, false)
)
```

## Story: Choose where my speech goes

> As the owner, I want my account, its limits and my answer to the
> disclosure to decide where speech is processed.

### Signing in, out or to another account changes the route, invalidates warmup, and ends a running conversation

An account or provider key is told with its key, and signing out with none.
Signing in to Alpha Cloud is the owner's agreement to have speech processed
there, as it was in the existing app: Talk asks nothing more.
If a provider key is selected when the phone changes accounts, Alpha
ends the old conversation and retires its permission to use that key.
The provider choice remains separate from Cloud. Reading the same owner
again, or failing to read it, cannot grant permission.

Changing accounts also closes dictation. A live recording, an unfinished
transcription and a clip held for retry or review belong to the previous
account. Alpha discards them and refuses any late result, even if the new
account uses the same speech service. On-device speech reports no Cloud
route. A confirmed change of the phone's sign-in still ends local Talk
and closes dictation. Reading the same sign-in again leaves both alone.
A confirmed replacement retires the previous session before waiting for
the speech bridge. A phone reporting the previous organization, user or
credential cannot restore Cloud speech for the replacement. The native
sign-in must agree with the session before Cloud speech can resume.

```quint
pure def retireDictation(v: Voice): Change =
  val busy = v.recorder.stage == D::Starting or v.recorder.stage == D::Recording or v.recorder.clip
  { state: { ...v, recorder: D::closeRecorder(v.recorder) },
    out: if (busy) List(Abandon({ recording: v.recorder.ticket })) else List() }

pure def canAccountChanged(v: Voice, account: R::Account, key: int): bool =
  if (account == R::SignedOut) key == 0 else key > 0

pure def accountChanged(v: Voice, account: R::Account, key: int): Change =
  val changed = R::changeAccount(v.route, account, key)
  val signedIn = { ...v, warmed: false, route: if (account == R::CloudAccount) R::decide(changed, true) else changed }
  if (talking(v)) shutDown(D::NoFailure, false, signedIn)
  else if (D::canCloseRecorder(signedIn.recorder)) retireDictation(signedIn)
  else { state: signedIn, out: List() }

pure def stepChangingAccountsDiscardsDictation(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  (via == "accountChanged" and D::canCloseRecorder(before.recorder)) implies
    (after.recorder == D::closeRecorder(before.recorder)
      and (if (before.recorder.stage == D::Starting or before.recorder.stage == D::Recording or before.recorder.clip)
        out == List(Abandon({ recording: before.recorder.ticket })) else out == List()))
```

### Cloud's plan and rate limits are recorded on the route

The current speech request supplies the refusal. A plan name or balance
alone cannot tell whether Cloud will serve speech. A refused account
holds the relay for ten minutes and a rate limit for the server's wait,
up to an hour, with a minute as the default. Those holds apply when
the phone can take over, as in [Route](./route.md). A sign-in refusal
has no hold. A funding refusal ends the turn as Stop does. A failure
on the phone leaves the route alone.

```quint
pure def stepSpeechLimitsFollowTheCurrentRelay(before: Voice, via: str, after: Voice): bool =
  via == "speechFailed" implies
    ((not(before.network) implies after.route == before.route)
      and ((after.route.holdUntil > 0 and after.route.holdUntil != before.route.holdUntil) implies
        (before.network and after.route.holdKey == before.route.key and after.route.key == before.route.key
          and not(onNetwork(after.route, after.route.holdUntil - 1)))))
```

### The owner can agree to network speech, or withdraw, in Settings while no conversation runs

The Voice picker waits until Talk has released the microphone and the
recorder has closed, so changing routes cannot discard a dictation clip.
Choosing the phone withdraws Cloud speech. Choosing Cloud saves a preference,
including while signed out. Only a matching, verified Cloud sign-in can
authorize that relay. A saved preference cannot turn a provider key into
a Cloud grant. A spoken command during Talk follows the separate voice
command path.

```quint
pure def canChooseNetworkSpeech(v: Voice, agree: bool): bool =
  quiet(v) and not(v.latched) and not(v.prompting) and v.recorder.stage == D::Closed
    and (not(agree) or (v.route.account == R::CloudAccount and v.route.key > 0))

pure def chooseNetworkSpeech(v: Voice, agree: bool): Voice = { ...v, warmed: false, route: R::decide(v.route, agree) }

pure def stepSettingsCannotGrantAnotherRoute(before: Voice, via: str, after: Voice): bool =
  via == "chooseNetworkSpeech" implies
    (quiet(before) and not(before.latched) and not(before.prompting) and before.recorder.stage == D::Closed
      and before.route.key == after.route.key and before.route.account == after.route.account
      and (after.route.consent implies relayConsent(after.route)))
```

### Audio leaves the phone only on a route the owner agreed to

```quint
pure def stepAudioLeavesOnlyWithConsent(before: Voice, after: Voice, out: List[Effect]): bool =
  val authorized = relayConsent(after.route) and before.route.account == after.route.account and before.route.key == after.route.key
  out.every(e => match e {
    | Prewarm(x) => x.network implies authorized
    | Listen(x) => x.network implies authorized
    | Send(x) => x.network implies authorized
    | Transcribe(x) => not(x.network)
    | _ => true
  })

pure def alwaysANetworkConversationHasConsent(v: Voice): bool =
  (talking(v) and v.network) implies relayConsent(v.route)

pure def sometimesTalkingOverTheNetwork(v: Voice): bool = v.phase == Listening and v.network and v.mic == On

pure def sometimesDisclosureShown(v: Voice): bool = v.disclosing
```

### A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk

Talk in such a page uses the browser's microphone and the relay at the
server's own /cloud path, whose server holds the account's key: the page
never holds one. A page that names no relay, or any path but /cloud, offers
no Talk.

The page can keep the connection while Talk listens again in the same
session. Stopping or replacing the session retires its connection, pending
turn, buffered audio and context. A late transcript, refusal or close from
the old session cannot affect the next one, even when a message carries
no turn identifier or the next session uses the same identifier.

Closing the page runtime stops capture. If the microphone arrives late or
audio setup fails, the page releases every track it acquired. A stopped
request cannot start a relay session after consent returns. If the server
has already created one, the page requests revocation of that session
without connecting it.

The page requires a live audio track when capture starts and after audio
setup. If that track ends, Talk releases the microphone and reports the
interruption. A microphone that fails to open or is lost while listening
ends that capture without a network retry or a route change. Only the
owner can start Talk again. An event from an old track cannot stop a
new recording.
If the streaming connection fails before it is ready or between turns,
the page can continue listening through the same server's speech relay.
A failed audio write or a break during speech or an unfinished turn
ends capture instead. Talk never joins a partial recording to speech
on the replacement connection.

```quint
pure val pageSpeechPath = "/cloud"

pure def relaysPageSpeech(named: str): bool = named == pageSpeechPath

pure def lawOnlyTheOwnRelayCarriesPageSpeech(named: str): bool = relaysPageSpeech(named) iff named == "/cloud"

pure def pageCanResumeListening(trackLive: bool, interrupted: bool, speechSent: bool): bool =
  trackLive and not(interrupted) and not(speechSent)

pure def lawPageNeverSplitsSpeech(trackLive: bool, interrupted: bool, speechSent: bool): bool =
  val resumes = pageCanResumeListening(trackLive, interrupted, speechSent)
  (resumes implies trackLive) and ((interrupted or speechSent) implies not(resumes))
    and ((trackLive and not(interrupted) and not(speechSent)) implies resumes)
```

### After a restart only the account and the owner's answer to the disclosure remain

The account keeps its key and disclosure answer. A restart clears Cloud's last reported limit, the hold after a network failure, any unconfirmed stop and anything in flight. Android retains the microphone permission.
Earlier versions could keep a conversation marked as using the network
under an account without a Cloud relay grant. A restart ends that
conversation. It keeps the owner's route, answer and permission without
starting the microphone or sending audio.

```quint
pure def restart(v: Voice): Voice = { ...initial, permission: v.permission, route: R::limit(R::clearHold(v.route), false) }

pure def stepARestartKeepsOnlyWhatIsStored(before: Voice, via: str, after: Voice): bool =
  via == "restart" implies
    (after.route.consent == before.route.consent and after.route.account == before.route.account
      and after.route.key == before.route.key and after.route.declined == before.route.declined
      and not(after.route.limited) and after.route.holdUntil == 0 and quiet(after) and not(after.latched))
```

## Story: Dictate into a field

> As the owner, I want to dictate into Notes, the composer or a messaging
> bar and get text I can review and edit myself.

The Ask Alpha composer and Messages share a recorder. Native Notes
binds its own local review to the original note and editor visit.
Only the editor that supplied the fill action receives text. A dedicated
Phone or Contacts bar has its own field identifier. Opening the composer
or Messages from another app uses the destination's identifier.

### The recorder opens only while no conversation is running, and a conversation starts only while the recorder is closed

So the microphone serves one of them at a time.

```quint
pure def canOpenRecorder(v: Voice, target: D::Field): bool =
  quiet(v) and not(v.latched) and D::canOpenRecorder(v.recorder)

pure def openRecorder(v: Voice, target: D::Field): Change =
  val opened = D::openRecorder(v.recorder, target)
  { state: { ...v, recorder: opened },
    out: if (target == D::ComposerField) List(CheckDictation({ ticket: opened.ticket })) else List() }

pure def alwaysOneVoiceAtATime(v: Voice): bool = v.recorder.stage != D::Closed implies quiet(v)
```

### Only the current Ask Alpha recorder takes the answer to its recognition check

```quint
pure def canRecognitionChecked(v: Voice, ticket: int, ready: bool): bool = D::canRecognitionChecked(v.recorder, ticket, ready)

pure def recognitionChecked(v: Voice, ticket: int, ready: bool): Voice =
  { ...v, recorder: D::recognitionChecked(v.recorder, ticket, ready) }
```

### Recording asks for the microphone the first time, like a conversation

```quint
pure def canStartRecording(v: Voice): bool = not(v.prompting) and D::canStartRecording(v.recorder)

pure def startRecording(v: Voice): Change =
  val r = D::startRecording(v.recorder)
  if (P::allows(v.permission)) { state: { ...v, recorder: r }, out: List(Record({ ticket: r.ticket })) }
  else if (P::canAsk(v.permission))
    { state: { ...v, recorder: r, prompting: true, permission: P::ask(v.permission) }, out: List(AskMicrophone) }
  else { state: { ...v, recorder: D::recordingFailed(r, r.ticket, D::Denied) }, out: List() }

pure def canRecordingStarted(v: Voice, ticket: int): bool = not(v.prompting) and D::canRecordingStarted(v.recorder, ticket)

pure def recordingStarted(v: Voice, ticket: int): Voice = { ...v, recorder: D::recordingStarted(v.recorder, ticket) }

pure def canRecordingFailed(v: Voice, ticket: int, failure: D::Failure): bool =
  not(v.prompting) and D::canRecordingFailed(v.recorder, ticket, failure)

pure def recordingFailed(v: Voice, ticket: int, failure: D::Failure): Voice =
  { ...v, recorder: D::recordingFailed(v.recorder, ticket, failure) }
```

### The phone transcribes dictation clips locally, including retries

The recorder uses the phone's recognizer even with permission for Cloud
Talk. An unavailable recognizer never sends a clip to another service.
When Android finalizes the current recording, the recorder takes that exact
clip as stopped. Automatic transcription runs while the phone and its
recording's screen are in front. Otherwise the finished clip waits for the
owner to retry. An unconfirmed manual stop has no clip to transcribe or
retry. Late answers and duplicate stops have no effect.

```quint
pure def canStopRecording(v: Voice, now: int): bool = D::canStopRecording(v.recorder)

pure def transcribingDictation(now: int, automatic: bool, v: Voice): Change =
  { state: { ...v, recorder: D::stopRecording(v.recorder) },
    out: List(Transcribe({ ticket: v.recorder.ticket, network: false, automatic: automatic })) }

pure def stopRecording(v: Voice, now: int): Change = transcribingDictation(now, false, v)

pure def canRecordingStopped(v: Voice, ticket: int, showing: bool, now: int): bool =
  not(v.prompting) and D::acceptsNativeStop(v.recorder, ticket)

pure def recordingStopped(v: Voice, ticket: int, showing: bool, now: int): Change =
  if (showing) transcribingDictation(now, true, v)
  else { state: { ...v, recorder: D::transcribed(D::stopRecording(v.recorder), ticket, D::AgentUnavailable) }, out: List() }

pure def canTranscribed(v: Voice, ticket: int, failure: D::Failure): bool = D::canTranscribed(v.recorder, ticket, failure)

pure def transcribed(v: Voice, ticket: int, failure: D::Failure): Voice =
  { ...v, recorder: D::transcribed(v.recorder, ticket, failure) }

pure def canClipLost(v: Voice, ticket: int): bool = D::canClipLost(v.recorder, ticket)

pure def clipLost(v: Voice, ticket: int): Voice = { ...v, recorder: D::clipLost(v.recorder, ticket) }

pure def stepHiddenNativeStopKeepsTheClipWithoutAsking(before: Voice, via: str, after: Voice, out: List[Effect]): bool =
  (via == "recordingStopped" and after.recorder.stage == D::Recorded) implies
    (out == List() and after.recorder.clip and after.recorder.ticket == before.recorder.ticket)

pure def stepMissingClipOffersNoRetry(before: Voice, via: str, after: Voice): bool =
  via == "clipLost" implies (after.recorder.stage == D::Ready and not(D::canTranscribeAgain(after.recorder)))

pure def canTranscribeAgain(v: Voice, now: int): bool = D::canTranscribeAgain(v.recorder)

pure def transcribeAgain(v: Voice, now: int): Change =
  val r = D::transcribeAgain(v.recorder)
  { state: { ...v, recorder: r }, out: List(Transcribe({ ticket: r.ticket, network: false, automatic: false })) }

pure def canRecordAgain(v: Voice): bool = D::canRecordAgain(v.recorder)

pure def recordAgain(v: Voice): Change =
  { state: { ...v, recorder: D::recordAgain(v.recorder) }, out: List(Abandon({ recording: v.recorder.ticket })) }

pure def canEdit(v: Voice, words: bool): bool = D::canEdit(v.recorder, words)

pure def edit(v: Voice, words: bool): Voice = { ...v, recorder: D::edit(v.recorder, words) }
```

### Ask Alpha can review typed words for the clip that recognition could not transcribe

```quint
pure def canTypeTranscript(v: Voice, ticket: int): bool = D::canTypeTranscript(v.recorder, ticket)

pure def typeTranscript(v: Voice, ticket: int): Voice = { ...v, recorder: D::typeTranscript(v.recorder, ticket) }
```

### Using the transcript fills the field dictation started in, and dictation never sends

A messaging bar's dictation fills that bar, never Ask Alpha. The fill names
its own number, so a late delivery cannot fill the field of a newer recording.
Dictation asked for on a phone without speech does not start, and shows
no words. A transcript goes into the field whole, as Sunday's v119 put it
there, even past the longest text the phone sends: the owner shortens the
text before it can be sent, and nothing dictated is lost. A call state the phone has not told does not keep dictation from
starting. A messaging bar's recorder shows no words: its stage, a failed
transcription included, is said only to a screen reader, and its retry,
discard and stop controls stay.
In a Messages conversation, stopping a recording puts a successful transcript
straight into that conversation's editable draft. Leaving the conversation
before it arrives discards it.

In native Notes the owner can dictate into the body of an ordinary note.
The owner chooses Dictate text, then starts the phone's local recognizer.
A private review shows the final words. Only Add to note appends them to
the unchanged body, as an ordinary edit. The owner can edit that text.
No transcript goes to Ask Alpha, a message or a saved audio recording on
completion. Leaving the editor, changing the account or the note, a call
or a locked phone discards the result. An imported private note, a
checklist and a saved voice note do not offer this action.

Dictate text is available only while the running resident confirms the
owner, including for a note stored on this phone. Leaving that session
discards capture and review. Reconnecting as the same owner requires a
fresh start. A visit identifies one live connection. Zero means none.
Transcription stays on this phone. Reading and editing a
device note by hand remain available while the resident is stopped.

Notes and the signed Alpha Core recognizer both need microphone access.
Notes requests temporary audio focus before capture. Losing focus during
capture, muting the microphone or losing microphone access discards the
dictation. Focus returns when speech ends, even if decoding continues.
Only the final result of one live request reaches review. There is no clip
to retry after a failure. The owner can start over.
[Saved voice notes](../notes/recording.md) keep their separate controls.

```quint
pure val startVisitValues = Set(0, 1, 2)
pure val currentVisitValues = startVisitValues

pure def mayAppendNote(startVisit: int, currentVisit: int, sameEditor: bool, unchangedNote: bool,
    stillEligible: bool, reviewed: bool, finalWords: bool): bool =
  startVisit > 0 and startVisit == currentVisit and sameEditor and unchangedNote and stillEligible and reviewed and finalWords

pure def lawReconnectingCannotReviveADictation(startVisit: int, currentVisit: int): bool =
  mayAppendNote(startVisit, currentVisit, true, true, true, true, true) iff
    (startVisit > 0 and currentVisit == startVisit)

pure def lawOnlyFinalReviewedWordsCanChangeTheOriginalNote(
    sameEditor: bool, unchangedNote: bool, stillEligible: bool, reviewed: bool, finalWords: bool): bool =
  mayAppendNote(1, 1, sameEditor, unchangedNote, stillEligible, reviewed, finalWords) implies
    (sameEditor and unchangedNote and stillEligible and reviewed and finalWords)

pure def canFill(v: Voice): bool = D::canFill(v.recorder)

pure def fill(v: Voice): Change =
  val filled = D::fill(v.recorder)
  { state: { ...v, recorder: filled }, out: List(Fill({ field: v.recorder.field, filling: filled.filled }), Abandon({ recording: v.recorder.ticket })) }

pure def stepDictationFillsItsOwnField(before: Voice, after: Voice, out: List[Effect]): bool =
  out.every(e => match e { | Fill(f) => f.field == before.recorder.field and before.recorder.stage == D::Review and f.filling == after.recorder.filled and f.filling == before.recorder.filled + 1 | _ => true })
```

### Closing the recorder abandons any recording or transcription it was waiting for

A clip kept for a recognition retry or review is also discarded when the recorder closes.
Switch to keyboard does the same for Ask Alpha dictation. While the recorder
has starting, live or kept audio, the keyboard waits for their cancellation
to settle. Focus returns to the same draft only if it still owns that field.

```quint
pure def canCloseRecorder(v: Voice): bool = D::canCloseRecorder(v.recorder)

pure def closeRecorder(v: Voice): Change = retireDictation(v)
```

### The recorder Voice holds keeps the recorder's own rules

```quint
pure def alwaysTheRecorderKeepsItsRules(v: Voice): bool =
  D::alwaysAClipIsKeptOnlyAfterRecording(v.recorder) and D::alwaysWordsOnlyInReview(v.recorder)
    and D::alwaysAFailureWaitsInItsStage(v.recorder) and D::alwaysTicketsAreCounted(v.recorder)

pure def sometimesDictationUnderReview(v: Voice): bool = v.recorder.stage == D::Review and v.recorder.field == D::PhoneBar

pure def sometimesRecordingAfterTheFirstGrant(v: Voice): bool =
  v.recorder.stage == D::Recording and v.permission.asked and v.permission.grant == P::Granted
```
