// spec/app/messages/index.md, "Story: Start a new message"; spec/app/messages/composer.md, "The owner's New message uses the same send and never takes another draft's place"
import { MMS_ATTACHMENT_TYPES, MMS_MAX_ATTACHMENTS, MMS_MAX_BODY } from "@elizaos/os-bridges";
import type { TelephonySubscription } from "@elizaos/os-bridges";
import { Button, cn, Input, MessageAttachmentsMenu, MessagePictureChip, Spinner, Textarea } from "@repo/ui";
import { Effect } from "effect";
import { ArrowUp, Mic, RefreshCw, Square, X } from "lucide-react";
import { use, useCallback, useMemo, useRef, useState, type RefCallback, type RefObject } from "react";
import type { NewDraft } from "../../gen/app__messages.ts";
import { useMachine as useComposer } from "../../gen/app__messages__composer.react.ts";
import { busy, uncertain } from "../../gen/app__messages__sending.ts";
import { useMachine as usePhone } from "../../gen/app__phone.react.ts";
import { useMachine as useVoice } from "../../gen/app__voice.react.ts";
import { CommsBar } from "../comms/ui.tsx";
import { addressees, callerInitials, writingTo } from "../comms/index.vibe";
import { shallow } from "../runtime/ui.tsx";
import { StandaloneView } from "../surface.ts";
import { phoneLook, recorderEvents, recorderLook } from "./bar.ts";
import { Drafts, attachNewPictures, editNewMessage, handOffNewMessage, messageRecipients, newDraftHeld, requestNewAccess, sameSubscription, sendNewMessage, supported, type NewMessageDraft } from "./composer.vibe";
import { dictateNewMessage } from "./dictation.vibe";
import { useNewRecipientTitle } from "./new-recipient.ts";
import type { MessagesProps } from "./Messages.tsx";

const textAction = "min-h-11 underline focus-visible:outline-2 focus-visible:outline-ring";

interface NewMessageDockProps {
  readonly runtime: MessagesProps["runtime"];
  readonly scope: NewDraft;
  readonly contactsAllowed: boolean;
  readonly draft: NewMessageDraft;
  readonly textarea: RefObject<HTMLTextAreaElement | null>;
  readonly screenBody?: RefCallback<HTMLTextAreaElement> | undefined;
  readonly labels: ReadonlyArray<string>;
  readonly body: string;
  readonly saveStatus: "Saving" | "Failed" | undefined;
  readonly textIsSaved: () => boolean;
  readonly onBody: (body: string) => void;
  readonly onFocus: () => void;
  readonly closeContacts: () => Promise<unknown>;
  readonly addressing: boolean;
  readonly onRetrySave: () => void;
}

export function NewMessageDock({ runtime, scope, contactsAllowed, draft, textarea, screenBody, labels, body, saveStatus, textIsSaved, onBody, onFocus, closeContacts, addressing, onRetrySave }: NewMessageDockProps) {
  const standalone = use(StandaloneView) === "Messages";
  const composer = useComposer(runtime);
  const phone = usePhone(runtime, phoneLook, shallow);
  const voice = useVoice(runtime, recorderLook, shallow);
  const [selected, setSelected] = useState<TelephonySubscription>();
  const picturesRef = useRef<HTMLInputElement>(null);
  const cameraRef = useRef<HTMLInputElement>(null);
  const chooserRevisionRef = useRef<number | undefined>(undefined);
  const state = composer.state;
  const { title } = useNewRecipientTitle(runtime, scope, contactsAllowed);
  const chooseFile = useCallback((input: HTMLInputElement | null) => {
    if (!textIsSaved()) return;
    chooserRevisionRef.current = scope.revision;
    input?.click();
  }, [textIsSaved, scope.revision]);
  const media = useMemo(() => ({ camera: () => chooseFile(cameraRef.current), files: () => chooseFile(picturesRef.current) }), [chooseFile]);
  if (!state || !phone.state) return <CommsBar runtime={runtime} />;

  const { visit, recipient, revision, picking } = scope;
  const addresses = messageRecipients(draft.recipients);
  const label = writingTo(labels);
  const editable = !newDraftHeld(state, revision);
  const hasContent = Boolean(body.trim()) || draft.pictures.length > 0;
  const saved = saveStatus === undefined && draft.revision === revision && body === draft.body;
  const thinBody = screenBody !== undefined && saved && editable && phone.state.clear && !phone.state.live;
  const sending = state.newSend.revision === revision && busy(state.outgoing);
  const checking = state.newSend.revision === revision && uncertain(state.outgoing);
  const supportedSend = runtime.runSync(supported(addresses.length, draft.pictures.length));
  const canPicture = editable && saved && !picking && draft.pictures.length < MMS_MAX_ATTACHMENTS && runtime.runSync(supported(1, 1));
  const canSend = saved && hasContent && !addressing && body.length <= MMS_MAX_BODY && (checking || state.sims <= 1 || selected !== undefined)
    && composer.can({ type: "sendNew", thread: recipient, recipients: addresses.length, visit, revision, supported: supportedSend, clear: phone.state.clear });
  const subscriptions = runtime.runSync(Effect.flatMap(Drafts, (store) => store.subscriptions()));
  const recorder = voice.state?.recorder;
  const recording = recorder?.field === "MessagesBar" && recorder.stage !== "Closed";
  const { retry, discard: dismiss, stop } = recorderEvents;
  return <>
    <div data-alpha-messages-accessories className={cn("flex shrink-0 flex-wrap items-center gap-x-2 gap-y-1 px-3 text-caption text-muted-foreground empty:hidden", draft.pictures.length > 0 && "pb-1.5")}>
      {(saveStatus === "Saving" || saveStatus === undefined && !saved) && <div className="flex basis-full items-center gap-1.5"><Spinner size="sm" label="Saving draft" /><span>Saving</span></div>}
      {saveStatus === "Failed" && <p role="status" className="basis-full">Draft not saved <button type="button" className={textAction} onClick={onRetrySave}>Retry save</button></p>}
      {sending && <div className="flex basis-full items-center gap-1.5"><Spinner size="sm" label="Sending" /><span>Sending</span></div>}
      {checking && <p role="status" className="basis-full">Send status unconfirmed</p>}
      {state.pendingClear.source === "NewMessageDraft" && state.pendingClear.revision === revision && composer.can({ type: "clearSentDraft" }) && <button
        type="button" className={textAction} onClick={() => void composer.send({ type: "clearSentDraft" })}>Clear saved draft</button>}
      {state.newSend.revision === revision && state.outgoing.denied && <p role="status" className="basis-full">Not sent</p>}
      {(["SendAccess", "SimAccess"] as const).map((need) => {
        if (need === "SimAccess" && state.sims <= 1) return null;
        const allow = composer.can({ type: "allowNew", need });
        const settings = composer.can({ type: "settingsNew", need });
        if (!allow && !settings) return null;
        const access = need === "SendAccess" ? "SMS send" : "SIM";
        return <button key={need} type="button" className={textAction} onClick={() => void runtime.runPromise(requestNewAccess(visit, need, settings))}>
          {`${settings ? "Open Settings for" : "Allow"} ${access} access`}
        </button>;
      })}
      {editable && saved && !picking && !supportedSend && recipient > 0 && draft.body.trim() && draft.pictures.length === 0 && <button type="button" className={textAction}
        onClick={() => { if (textIsSaved()) void runtime.runPromise(handOffNewMessage(visit, revision)); }}>Review in messaging app</button>}
      {(state.sims > 1 || selected !== undefined && state.sims === 1) && <div role="group" aria-label="SIM" className="flex flex-wrap gap-1.5">
        {subscriptions.map((sim) => <Button key={sim.id} variant="secondary" aria-pressed={selected !== undefined && sameSubscription(selected, sim)}
          disabled={!editable || state.simInfo.grant !== "Granted"} onClick={() => setSelected(sim)}>{sim.displayName || `SIM ${sim.slot + 1}`}</Button>)}
      </div>}
      {draft.pictures.map((picture) => <MessagePictureChip key={picture.name} name={picture.name} disabled={!editable || !saved}
        onRemove={() => { if (textIsSaved()) void runtime.runPromise(editNewMessage(visit, { pictures: draft.pictures.filter((one) => one !== picture) }, { revision })); }} />)}
    </div>
    <CommsBar runtime={runtime} messageDraft {...(title ? { person: { label: title, initials: callerInitials(title) } } : {})} closed={recording ? (
      <div data-alpha-composer data-alpha-bar-recorder="" aria-label="Message dictation" role="group" className="flex min-w-0 flex-1 items-center gap-2">
        <span className="min-w-0 flex-1"><span role="status" className="sr-only">{recorder.stage === "Recording" ? "Recording" : recorder.stage === "Recorded" ? "Couldn’t transcribe" : recorder.stage === "Transcribing" ? "Transcribing" : "Starting microphone"}</span></span>
        {voice.state?.retry && <Button variant="ghost" size="icon" aria-label="Try transcription again" onClick={() => void voice.send(retry)}><RefreshCw /></Button>}
        {voice.state?.discard && <Button variant="ghost" size="icon" aria-label="Discard transcription" onClick={() => void voice.send(dismiss)}><X /></Button>}
        {voice.state?.stop && <Button size="icon" aria-label="Stop recording" onClick={() => void voice.send(stop)}><Square fill="currentColor" /></Button>}
      </div>
    ) : (
      <div data-alpha-composer data-alpha-messages-composer className="flex min-w-0 flex-1 items-center gap-1">
        <MessageAttachmentsMenu media={canPicture ? media : undefined} />
        <Textarea ref={thinBody ? screenBody : textarea} rows={1} aria-label={label} placeholder={label} value={body} maxLength={MMS_MAX_BODY} readOnly={!editable}
          data-screen-value-withheld={standalone ? "" : undefined} data-alpha-thin-control={thinBody ? "" : undefined}
          onChange={(event) => onBody(event.currentTarget.value)} onFocus={onFocus}
          className="max-h-[min(10.5rem,28dvh)] min-h-11 min-w-0 flex-1 overflow-y-auto rounded-none border-0 bg-transparent py-2.75 pr-0.5 pl-2 text-body leading-field shadow-none focus-visible:outline-none" />
        {([["Attach a picture", picturesRef, false], ["Take a picture", cameraRef, true]] as const).map(([name, input, capture]) => <Input
          key={name} ref={input} type="file" hidden className="hidden" aria-label={name} multiple={!capture} capture={capture ? "environment" : undefined}
          accept={MMS_ATTACHMENT_TYPES.join(",")} disabled={!canPicture} onChange={(event) => {
            const files = [...(event.currentTarget.files ?? [])];
            event.currentTarget.value = "";
            const picked = chooserRevisionRef.current;
            chooserRevisionRef.current = undefined;
            if (picked !== undefined && files.length > 0) void runtime.runPromise(attachNewPictures(visit, picked, files));
          }} />)}
        {hasContent && <Button size="icon" className="disabled:opacity-100" aria-label={checking ? "Check send status" : "Send"} data-alpha-bar-send data-screen-withheld="" disabled={!canSend}
          onClick={(event) => {
            const trusted = event.nativeEvent.isTrusted;
            if (textIsSaved()) void closeContacts().then(() => runtime.runPromise(sendNewMessage(visit, revision, selected, trusted)));
          }}>{checking ? <RefreshCw /> : <ArrowUp />}</Button>}
        {editable && !phone.state.live && voice.state?.dictate && <Button variant="ghost" size="icon"
          aria-label={`Dictate a text to ${addressees(labels) || "them"}`} disabled={!saved} onClick={() => { if (textIsSaved()) void runtime.runPromise(dictateNewMessage(visit, revision)); }}><Mic /></Button>}
      </div>
    )} />
  </>;
}
