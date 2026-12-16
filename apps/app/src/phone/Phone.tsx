// spec/app/phone/index.md, "Story: See my recent calls"; spec/app/phone/index.md, "Story: Give Alpha the call log"; spec/app/phone/index.md, "Story: Type a number"; spec/app/phone/index.md, "Story: Call a number"; spec/app/phone/voicemail.md, "Story: Listen to a voicemail"; spec/app/phone/voicemail.md, "Story: Delete a voicemail"
import type { TelephonyCallLogEntry } from "@elizaos/os-bridges";
import { Alert, Banner, Button, Chip, EmptyState, Input, Spinner, Tabs, TabsContent, cn, dockClearance, focusRing } from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import { History, Phone as Handset } from "lucide-react";
import { memo, use, useCallback, useMemo, useRef } from "react";
import { Machine as PhoneMachine, type Tab } from "../../gen/app__phone.effect.vibe";
import { type Phone as PhoneState, canPickTab, dialable, historyFailed, logNeeded, noCalls, noMatchingCalls } from "../../gen/app__phone.ts";
import { useMachine as usePhone } from "../../gen/app__phone.react.ts";
import { Machine as VoicemailMachine } from "../../gen/app__phone__voicemail.effect.vibe";
import { type Voicemail as VoicemailState, canShow, show } from "../../gen/app__phone__voicemail.ts";
import { useMachine as useVoicemail } from "../../gen/app__phone__voicemail.react.ts";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { type Shell, enabled } from "../../gen/app__shell.ts";
import { type Alpha, shallow, useStore, useTyped } from "../runtime/ui.tsx";
import { useFirstPageBack } from "../shell/ui.tsx";
import { StandaloneView } from "../surface.ts";
import { suiteScreenDestination } from "../assistant/suite-web-screen.ts";
import { screenFullyVisible } from "../assistant/screen-dom.ts";
import { Time } from "../runtime/index.vibe";
import { Dialer, type Dialing, keypadDigits } from "./phone.vibe";
import type { Player, Voicemails } from "./voicemail.vibe";
import { callerTitle, displayNumber, judge, shortWhen } from "./words.ts";
import { CommsBar, type CommsServices } from "./CommsBar.tsx";
import { CallAvatar } from "./CallAvatar.tsx";
import { PhoneTabs } from "./PhoneTabs.tsx";
import { VoicemailTab, voicemailPlaybackReady } from "./VoicemailTab.tsx";
import { CallIn, CallOut, EraseDigit } from "./icons.ts";

export interface PhoneProps {
  runtime: ManagedRuntime.ManagedRuntime<PhoneMachine | VoicemailMachine | Dialer | Voicemails | Player | CommsServices | Time, unknown>;
  alpha: Alpha;
}

const keys = [["1", ""], ["2", "ABC"], ["3", "DEF"], ["4", "GHI"], ["5", "JKL"], ["6", "MNO"], ["7", "PQRS"], ["8", "TUV"], ["9", "WXYZ"], ["*", ""], ["0", "+"], ["#", ""]] as const;
const missed = new Set(["missed", "rejected", "blocked"]);
const contacts = { type: "openView", view: "Contacts" } as const;
const stagedContacts = { type: "openCommsView", view: "Contacts" } as const;
const shellOf = (shell: Shell | undefined) => shell && { sheet: shell.assistant === "Sheet", contacts: enabled(shell, contacts) };
const idlePhone = (state: PhoneState) =>
  state.front && state.telecom === "NoCall" && !state.dialled && state.dial.status !== "Loading";
const preCallKeypad = (state: PhoneState) => idlePhone(state) && state.tab === "Keypad";

// spec/app/phone/index.md, "The Voicemail tab is offered only while the carrier's visual voicemail is ready"
function voicemailTab(runtime: PhoneProps["runtime"], phone: PhoneState, voice: VoicemailState, digits: string) {
  const ready = (state: VoicemailState) => canShow(state) && !state.confirming && state.removal.outcome !== "Sent";
  if (!idlePhone(phone) || !canPickTab(phone, "Voicemail") || !ready(voice) || phone.digits !== digits.length) return undefined;
  const expected = show(voice).state.list.ticket;
  const visit = JSON.stringify([phone.tab, phone.lookup.ticket, phone.recents.ticket, phone.dial.ticket, voice.list.ticket, voice.audio.ticket]);
  return (button: HTMLButtonElement | null) => {
    if (!button) return;
    return suiteScreenDestination(button, () => {
      const root = button.closest("[data-alpha-phone]");
      const readPhone = () => runtime.runSync(Effect.flatMap(PhoneMachine, (machine) => machine.get()));
      const readVoice = () => runtime.runSync(Effect.flatMap(VoicemailMachine, (machine) => machine.get()));
      const samePhone = (state: PhoneState) => idlePhone(state) && state.voicemail && state.lookup.ticket === phone.lookup.ticket
        && state.recents.ticket === phone.recents.ticket && state.dial.ticket === phone.dial.ticket
        && state.digits === phone.digits && runtime.runSync(Effect.flatMap(Dialer, (held) => held.get())).digits === digits;
      const before = readPhone();
      const source = readVoice();
      if (!root || !samePhone(before) || before.tab !== phone.tab || !ready(source) || source.list.ticket !== voice.list.ticket
        || source.audio.ticket !== voice.audio.ticket || button.getAttribute("aria-selected") !== "false" || !screenFullyVisible(button)
        || (before.tab === "Keypad" && root.querySelector<HTMLInputElement>("[data-alpha-phone-number]")?.value !== digits)) return undefined;
      return (anchor) => {
        const after = readPhone();
        const shown = readVoice();
        const pane = root.querySelector("[data-alpha-phone-voicemail][data-state='active']");
        return root === anchor && root.contains(button) && button.getAttribute("aria-selected") === "true"
          && samePhone(after) && after.tab === "Voicemail" && shown.front && !shown.open && shown.playback === "Stopped"
          && shown.audio.ticket === voice.audio.ticket && shown.list.status === "Loaded" && shown.list.ticket === expected
          && pane !== null && pane.id === button.getAttribute("aria-controls") && screenFullyVisible(pane)
          && pane.querySelector("[data-alpha-voicemail-list]")?.getAttribute("data-alpha-voicemail-list") === String(expected);
      };
    }, visit, "read");
  };
}

const RecentRow = memo(function RecentRow({ row, date, enabled, call, first }: {
  row: TelephonyCallLogEntry;
  date: string;
  enabled: boolean;
  call: (number: string) => void;
  first: boolean;
}) {
  const title = callerTitle(row.number, row.cachedName);
  const took = missed.has(row.type);
  const outgoing = row.type === "outgoing";
  const Icon = outgoing ? CallOut : CallIn;
  const direction = took ? "missed" : outgoing ? "outgoing" : "incoming";
  const label = `${row.number ? "Call " : ""}${title}`;
  return (
    <button type="button" disabled={!enabled} aria-label={label} aria-description={`${direction} ${date}`} data-alpha-stage-last={first || undefined}
      className={cn(focusRing, "flex min-h-16 w-full items-center gap-3 px-5 py-2 text-left [contain-intrinsic-size:auto_4rem] [content-visibility:auto] focus-visible:-outline-offset-focus disabled:cursor-default")}
      onClick={() => call(row.number)}>
      <CallAvatar name={title} />
      <span className="flex min-w-0 flex-1 flex-col gap-0.5">
        <span className={cn("truncate text-md font-semibold", took && "text-hangup")}>{title}</span>
        <span className="flex items-center gap-1 text-sm text-muted-foreground"><Icon aria-hidden className="size-3.5" />{date}</span>
      </span>
    </button>
  );
});

/** Phone's icon tabs, recent calls and the owner's dial keypad. Calls are accepted by Android. @model spec/app/phone/index.md */
export function Phone({ runtime, alpha }: PhoneProps) {
  const phone = usePhone(runtime);
  const shell = useShell(runtime, shellOf, shallow);
  const firstPageBack = useFirstPageBack(alpha);
  const standalone = use(StandaloneView) === "Phone";
  const voicemail = useVoicemail(runtime).state;
  const zeroDownRef = useRef<number | undefined>(undefined);
  const longZeroRef = useRef(false);
  const dialRecent = useCallback((number: string) => {
    void runtime.runPromiseExit(Effect.flatMap(PhoneMachine, (machine) => machine.send({ type: "dialRecent", number })));
  }, [runtime]);
  const { state, can, send } = phone;
  const dialer = useStore(useMemo(() => runtime.runSync(Effect.map(Dialer, (held) => held.dialing)), [runtime]));
  const enteredDigits = () => runtime.runSync(Effect.flatMap(Dialer, (held) => held.get())).digits;
  const set = (change: Partial<Dialing>) => runtime.runSync(Effect.flatMap(Dialer, (held) => held.set(change)));
  const edit = (digits: string) => {
    const event = { type: "editNumber", digits: digits.length, typed: judge(digits) } as const;
    if (!can(event)) return;
    set({ digits });
    return send(event);
  };
  const [typedDigits, typeDigits] = useTyped(dialer.digits, edit);
  if (phone.cause) return <Alert variant="destructive" className="m-4">Couldn’t open Phone</Alert>;
  if (!state) return null;
  const now = runtime.runSync(Effect.flatMap(Time, (time) => time.latest()));
  const changeDigit = (key?: string) => {
    const current = enteredDigits();
    const digits = key === undefined ? current.slice(0, -1) : current + key;
    const event = { type: key === undefined ? "takeBack" : "press", typed: judge(digits) } as const;
    if (can(event)) {
      set({ digits });
      void send(event);
    }
  };
  const thinKeypad = standalone && preCallKeypad(state) && typedDigits === dialer.digits && state.digits === typedDigits.length;
  const keyReadiness = thinKeypad ? String(state.lookup.ticket + 1) : undefined;
  const confirmDigit = (element: HTMLButtonElement, key?: string) => suiteScreenDestination(element, () => {
    const anchor = element.closest("[data-alpha-phone]");
    const number = anchor?.querySelector<HTMLInputElement>("[data-alpha-phone-number]");
    const current = enteredDigits();
    const latest = runtime.runSync(Effect.flatMap(PhoneMachine, (machine) => machine.get()));
    if (!anchor || !number || zeroDownRef.current !== undefined || !preCallKeypad(latest)
      || latest.lookup.ticket !== state.lookup.ticket || latest.digits !== current.length
      || current !== typedDigits || number.value !== current) return undefined;
    const expected = key === undefined ? current.slice(0, -1) : current + key;
    return (drawn) => drawn === anchor && anchor.contains(number) && number.value === expected && enteredDigits() === expected;
  });
  const select = (tab: string) => {
    if (tab === "Contacts") {
      if (shell.can(stagedContacts)) void shell.send(stagedContacts);
      else if (shell.can(contacts)) void shell.send(contacts);
      return;
    }
    const event = { type: "pickTab", tab: tab as Tab } as const;
    if (can(event)) void send(event);
  };
  const clearSearch = () => {
    const event = { type: "search", typed: false } as const;
    if (can(event)) {
      set({ sought: "", filterLabel: "" });
      void send(event);
    }
  };
  const match = { type: "dialMatched", number: dialer.matchedNumber } as const;
  const waiting = state.dial.status === "Loading";
  const sheet = shell.state?.sheet ?? false;
  const rows = state.rows > 0 ? dialer.rows : [];
  const voicemailPlayback = standalone && voicemail !== undefined && voicemailPlaybackReady(state, voicemail);
  return (
    <section aria-label="Phone" data-alpha-phone="" data-alpha-suite-layer={state.front && !voicemailPlayback ? thinKeypad ? "phone-keypad" : "phone-tabs" : undefined}
      data-alpha-suite-ready={thinKeypad ? String(state.lookup.ticket) : undefined} className="flex min-h-0 flex-1 flex-col">
      <Tabs value={state.tab} onValueChange={select} className="min-h-0 flex-1 gap-0">
        <PhoneTabs title={state.tab} contacts={shell.state?.contacts ?? false} voicemail={state.voicemail} unheard={(voicemail?.unheard ?? 0) > 0} thinNavigation={state.front}
          thinVoicemail={standalone && voicemail && typedDigits === dialer.digits ? voicemailTab(runtime, state, voicemail, typedDigits) : undefined}
          onBack={firstPageBack ? () => void alpha.back() : undefined} />
        {state.failedDial && <Banner variant="destructive" className="mx-4 mb-2">Couldn’t open dialer</Banner>}
        {state.unsureDial && <Banner variant="warn" className="mx-4 mb-2">Call status unconfirmed</Banner>}
        <TabsContent value="Recents" data-alpha-phone-recents="" className={cn("min-h-0 flex-1 overflow-y-auto rounded-none", dockClearance)}>
          {state.sought && dialer.filterLabel !== "" && <div className="px-4 pb-2"><Chip onClear={clearSearch} clearLabel={`Clear filter ${dialer.filterLabel}`} clearConsequence="none">{dialer.filterLabel}</Chip></div>}
          {state.recents.status === "Loading" && rows.length === 0 && <div className="flex justify-center p-5"><Spinner label="Reading recent calls" /></div>}
          {logNeeded(state) && state.recents.status !== "Loading" && (
            <EmptyState icon={<History />} title="Call log off">
              {can({ type: "allow" }) ? <Button className="h-13 bg-foreground px-7 text-lg text-background hover:bg-foreground/90" onClick={() => void send({ type: "allow" })}>Allow</Button> : can({ type: "goToSettings" }) && <Button variant="outline" onClick={() => void send({ type: "goToSettings" })}>Open Settings</Button>}
            </EmptyState>
          )}
          {historyFailed(state) && (
            <EmptyState icon={<History />} title="Couldn’t load calls">
              {can({ type: "retry" }) && <Button variant="outline" onClick={() => void send({ type: "retry" })}>Retry call history</Button>}
            </EmptyState>
          )}
          {noCalls(state) && <EmptyState icon={<History />} title={noMatchingCalls(state) ? "No matching calls" : state.chip === "MissedCalls" ? "No missed calls" : "No recent calls"} />}
          {state.chip === "MissedCalls" && can({ type: "pickChip", chip: "AllCalls" }) && <div className="px-4 pb-2"><Chip clearLabel="Show all calls" clearConsequence="none" onClear={() => void send({ type: "pickChip", chip: "AllCalls" })}>Missed</Chip></div>}
          {rows.length > 0 && <div role="group" aria-label="Recent calls" data-screen-withheld="">{rows.map((row, index) => <RecentRow key={row.id} row={row}
            date={shortWhen(row.date, now)} enabled={can({ type: "dialRecent", number: row.number })} call={dialRecent} first={index === 0} />)}</div>}
        </TabsContent>
        <TabsContent value="Keypad" data-alpha-phone-keypad="" data-screen-withheld={thinKeypad ? undefined : ""}
          className={cn("min-h-0 flex-1 overflow-y-auto rounded-none", sheet && "touch-pan-y overscroll-contain")}>
          <div className={cn("mx-auto flex min-h-full max-w-103 flex-col [--dial-key:clamp(3rem,18.93vw,4.875rem)]", sheet ? "h-full pb-5" : "justify-center pb-3.5")}>
            <div data-screen-withheld="" className={cn("flex flex-none flex-col items-center justify-center gap-1.5 px-6 py-1", sheet ? "min-h-18" : "min-h-20")}>
              <Input type="tel" inputMode="none" autoComplete="off" aria-label="Phone number" data-alpha-phone-number=""
                value={typedDigits} onChange={(event) => {
                  const raw = event.currentTarget.value;
                  const next = keypadDigits(raw);
                  if (!next && raw && event.nativeEvent instanceof InputEvent && event.nativeEvent.data?.length === 1) return;
                  typeDigits(next);
                }} disabled={waiting}
                className="h-11 rounded-none border-0 bg-transparent px-0.5 py-px text-center text-keypad-number font-medium tabular-nums shadow-none" />
              {state.matched && dialer.matched !== "" && (
                <Button size="icon" variant="secondary" className="w-auto max-w-full gap-2 px-3.5 text-base font-normal" aria-label={`Call ${dialer.matched}`}
                  disabled={!can(match)} onClick={() => void send(match)}>
                  <span className="truncate font-semibold">{dialer.matched}</span><span className="shrink-0 text-muted-foreground tabular-nums">{displayNumber(dialer.matchedNumber)}</span>
                </Button>
              )}
              {state.carrier === "CarrierUnavailable" && state.numberKind === "OrdinaryNumber" && (
                <p role="status" className="text-center text-sm text-muted-foreground">Emergency calls only</p>
              )}
            </div>
            <div className={sheet ? "flex min-h-[calc(264px_+_1rem)] flex-1 flex-col justify-end [container-type:size] [--dial-key:clamp(48px,min(18.93vw,calc((100cqh_-_1rem)/5.5)),4.875rem)]" : "contents"}>
              <div role="group" aria-label="Keypad" className="grid shrink-0 grid-cols-3 justify-items-center gap-x-[min(5.825vw,1.5rem)] gap-y-[calc(var(--dial-key)*.15)] px-[min(10.68vw,2.75rem)]">
                {keys.map(([key, letters]) => {
                  const symbol = key === "*" || key === "#";
                  const readiness = symbol ? undefined : keyReadiness;
                  return (
                    <Button key={key} variant="secondary" size="icon" aria-label={key} data-screen-withheld={symbol ? "" : undefined}
                      data-alpha-suite-control={readiness === undefined ? undefined : "phone-keypad"} data-alpha-suite-ready={readiness}
                      ref={readiness === undefined ? undefined : (element) => element ? confirmDigit(element, key) : undefined}
                      className="size-(--dial-key) flex-col gap-px" disabled={waiting || !can({ type: "press", typed: judge(dialer.digits + key) })}
                      onPointerDown={key === "0" ? (event) => {
                        if (!event.isTrusted) return;
                        zeroDownRef.current = event.timeStamp;
                        longZeroRef.current = false;
                      } : undefined}
                      onPointerUp={key === "0" ? (event) => {
                        if (!event.isTrusted) return;
                        const began = zeroDownRef.current;
                        zeroDownRef.current = undefined;
                        if (began === undefined || event.timeStamp - began < 500 || dialer.digits !== "") return;
                        longZeroRef.current = true;
                        changeDigit("+");
                      } : undefined}
                      onPointerLeave={key === "0" ? (event) => {
                        if (event.isTrusted && !event.currentTarget.hasPointerCapture(event.pointerId)) zeroDownRef.current = undefined;
                      } : undefined}
                      onPointerCancel={key === "0" ? (event) => {
                        if (!event.isTrusted) return;
                        zeroDownRef.current = undefined;
                        longZeroRef.current = false;
                      } : undefined}
                      onContextMenu={key === "0" ? (event) => event.preventDefault() : undefined}
                      onClick={(event) => {
                        if (key === "0" && longZeroRef.current && event.detail !== 0) { longZeroRef.current = false; return; }
                        changeDigit(key);
                      }}>
                      <span className="text-keypad-digit font-medium">{key}</span>
                      <span aria-hidden className="h-3 text-keypad-letters font-semibold text-muted-foreground">{letters}</span>
                    </Button>
                  );
                })}
              </div>
              <div className="grid shrink-0 grid-cols-3 items-center justify-items-center gap-x-[min(5.825vw,1.5rem)] px-[min(10.68vw,2.75rem)] pt-[min(3.88vw,1rem)]">
                <Button className="col-start-2 size-(--dial-key) bg-dial text-dial-foreground hover:bg-dial/90 active:bg-dial/80"
                  size="icon" data-alpha-phone-call="" data-screen-withheld="" aria-label="Call" disabled={!can({ type: "dialTyped" }) || !dialable(state)}
                  onClick={() => void send({ type: "dialTyped" })}><Handset className="size-7.5" /></Button>
                {dialer.digits !== "" && <Button variant="ghost" size="icon" aria-label="Delete digit" className="col-start-3 size-14 rounded-none"
                  data-alpha-suite-control={keyReadiness === undefined ? undefined : "phone-keypad"} data-alpha-suite-ready={keyReadiness}
                  data-consequence={keyReadiness === undefined ? undefined : "none"}
                  ref={keyReadiness === undefined ? undefined : (element) => element ? confirmDigit(element) : undefined}
                  disabled={waiting || !can({ type: "takeBack", typed: judge(dialer.digits.slice(0, -1)) })} onClick={() => changeDigit()}><EraseDigit className="size-6.5" /></Button>}
              </div>
            </div>
          </div>
        </TabsContent>
        <TabsContent value="Voicemail" data-alpha-phone-voicemail="" data-screen-withheld={voicemailPlayback ? undefined : ""}
          className={cn("min-h-0 flex-1 overflow-y-auto rounded-none", dockClearance)}>
          <VoicemailTab runtime={runtime} now={now} thinPlayback={voicemailPlayback} />
        </TabsContent>
      </Tabs>
      <CommsBar runtime={runtime} />
    </section>
  );
}
