import { textReview } from "../../fakes/text-review.ts";
import type { AreaFlows, Capture, Flow, PhoneWorld } from "../flow.ts";
import { actionsOf, control, gate, openChat, releaseTurns, send, shows, tile, write } from "./assistant.ts";

/** A word heard by the Cloud speech relay of the conversation running now. */
async function heard(capture: Capture, event: { type: string; text?: string; final?: boolean; code?: string }) {
  await capture.onPhone((world, said) => {
    const voice = world.voice as unknown as { activeMicSession?: string; emitCloud?: (event: unknown) => void };
    voice.emitCloud?.({ ...(said as object), sessionId: voice.activeMicSession });
  }, event);
}

/** What the phone's own recognizer heard the owner finish saying. */
export async function said(capture: Capture, text: string) {
  await capture.onPhone((world, words) => {
    const voice = world.voice as unknown as { activeMicSession?: string; emitLocal?: (event: string, data: unknown) => void };
    voice.emitLocal?.("liveCaptureTranscript", { captureId: voice.activeMicSession, final: { turnId: `turn-${String(Date.now())}`, text: words, mode: "device" } });
  }, text);
}

/** Talk carried onto the phone's own recognizer and voice: Cloud speech failed on the network, so the conversation goes on on the phone. */
async function talkOnPhone(capture: Capture) {
  const { page } = capture;
  await talking(capture, 800);
  await heard(capture, { type: "error", code: "network_timeout" });
  await page.waitForTimeout(2000);
}

/** The owner says `text` and the agent answers `reply`, spoken while the phone's speaker holds it. */
async function turn(capture: Capture, text: string, reply: string) {
  capture.world.ask.nextReplyChunks = [reply];
  await said(capture, text);
  await shows(capture.page, reply.split(" ").slice(0, 4).join(" "));
  await capture.page.waitForTimeout(800);
}

/** The phone's voice still making the words it was asked to say, while `on`, as a long reply plays out; then said. */
const holdSpeech = (capture: Capture, on: boolean) => capture.onPhone((phone, held) => {
  const kept = globalThis as { speechReleased?: () => void };
  const scene = phone.voice as { synthesisGate?: () => Promise<void> };
  if (held === true) scene.synthesisGate = () => new Promise<void>((resolve) => { kept.speechReleased = resolve; });
  else {
    delete scene.synthesisGate;
    kept.speechReleased?.();
  }
}, on);

/** The owner speaking over Alpha, as the phone's recognizer hears it. */
const bargeIn = (capture: Capture) => capture.onPhone((phone) => {
  const voiceWorld = phone.voice as unknown as { activeMicSession?: string; emitLocal?: (event: string, data: unknown) => void };
  voiceWorld.emitLocal?.("liveCaptureBargeIn", { captureId: voiceWorld.activeMicSession });
});

/** Alpha hidden behind another app, or shown again, as Android tells its page. */
const seen = (capture: Capture, visible: boolean) => capture.page.evaluate((shown) => {
  Object.defineProperty(document, "visibilityState", { configurable: true, get: () => (shown ? "visible" : "hidden") });
  document.dispatchEvent(new Event("visibilitychange"));
}, visible);

/** The calls the phone reports live, one or none. */
const calls = (capture: Capture, live: boolean) => capture.onPhone((phone, one) => {
  const telephony = phone.telephony as unknown as { live: unknown[]; report: () => void };
  telephony.live = one === true ? [{ id: "talk-interrupted", state: "active", connectedAt: Date.now(), number: "+14155550100" }] : [];
  telephony.report();
}, live);

async function expectSpeechRoute(capture: Capture, expected: "local" | "cloud") {
  await capture.onPhone(({ voice }, route) => {
    if (!voice.activeMicSession || !voice.engineHeld) throw new Error("Talk is not listening");
    const local = voice.startLiveCaptureCalls > voice.stopLiveCaptureCalls;
    if (local !== (route === "local")) throw new Error("Talk opened the wrong speech route");
    if (!local && voice.cloudStarts.at(-1)?.credentialId !== voice.credentialId && voice.unifiedStarts.at(-1)?.credentialId !== voice.credentialId) {
      throw new Error("Talk did not use the current Cloud account");
    }
  }, expected);
}

async function stoppedOnPhone(capture: Capture) {
  const { page } = capture;
  await talkOnPhone(capture);
  await control(page, "Stop voice conversation").click();
  await control(page, "Talk").waitFor();
  await control(page, "Minimize chat").click().catch(() => capture.press("back"));
  await page.waitForTimeout(1500);
}

const noSpeechOnPhone = (world: PhoneWorld) => {
  world.voice.localReady = false;
  world.voice.recognitionReady = false;
  world.voice.liveCaptureAvailable = false;
};

/** Talk started from where Ask Alpha stands, listening. */
export async function talking({ page }: Capture, settle = 1500) {
  await control(page, "Talk").click();
  await control(page, "Stop voice conversation").waitFor();
  await page.waitForTimeout(settle);
}

/** Each on-device turn renews the capture once. Navigation keeps both the new capture and the engine hold. */
async function sameTalk(capture: Capture, step: "start" | "turn" | "move") {
  await control(capture.page, "Stop voice conversation").waitFor();
  await capture.onPhone(({ voice }, checkpoint) => {
    const { activeMicSession: mic, startLiveCaptureCalls: starts, stopLiveCaptureCalls: stops, holdEngineCalls: holds, releaseEngineHoldCalls: releases } = voice;
    if (!mic || !voice.engineHeld) throw new Error("Talk lost its microphone or speech engine");
    const now = { mic, starts, stops, holds, releases };
    const kept = globalThis as { lastTalkStep?: typeof now };
    const before = kept.lastTalkStep;
    if (checkpoint !== "start") {
      if (!before || holds !== before.holds || releases !== before.releases) throw new Error("Talk lost its engine hold");
      const sent = checkpoint === "turn";
      const renewals = sent ? 1 : 0;
      if (starts - before.starts !== renewals || stops - before.stops !== renewals || (mic !== before.mic) !== sent) {
        throw new Error(sent ? "On-device speech did not renew capture exactly once" : "Navigation restarted the microphone");
      }
    }
    kept.lastTalkStep = now;
  }, step);
}

async function talkFromChat(capture: Capture, settle = 1500) {
  await openChat(capture.page);
  await talking(capture, settle);
}

/** Speech held on the phone for ten minutes, Cloud having refused the account: Talk from the bar stays on it. */
export async function onThePhone(capture: Capture) {
  const { page } = capture;
  await talking(capture);
  await heard(capture, { type: "error", code: "forbidden" });
  await page.waitForTimeout(2000);
  await control(page, "Stop voice conversation").click();
  await control(page, "Talk").waitFor();
  await page.waitForTimeout(800);
  await control(page, "Minimize chat").click();
  await page.waitForTimeout(1500);
}

export async function talkingInChat(capture: Capture) {
  await onThePhone(capture);
  await talkFromChat(capture);
}

/** All the reply says of steps kept for review: eliza's own copy (agent-host `device-actions/proposal/action.vibe`), once, with no prose of the model's. */
export const reviewCopy = "Review this request on your phone before it can run.";

/** The next calls of a plugin's `method` answered as its Java may answer: rejected with `refusal`, or held where there is none. */
const native = (capture: Capture, plugin: string, method: string, refusal: string | null = null) => capture.onPhone((_phone, asked) => {
  const { to, named, message } = asked as { to: string; named: string; message: string | null };
  const bridge = (globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, input: unknown) => Promise<unknown> } }).Capacitor;
  const answered = bridge.nativePromise;
  bridge.nativePromise = (plugin, method, input) => plugin !== to || method !== named ? answered(plugin, method, input)
    : message === null ? new Promise(() => undefined) : Promise.reject(new Error(message));
}, { to: plugin, named: method, message: refusal });

/** The agent proposing `id` for the owner's review, or marked to run at once as the owner asked. */
const proposes = (id: string, direct: boolean) => () => [{ action: "PROPOSE_DEVICE_ACTION", data: direct
  ? { proposalId: id, state: "pending", executed: false, approvalRequired: false, awaitingDeviceExecution: true, directRequest: true }
  : { proposalId: id, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];

/** The view the agent prepared for the page that asked. */
const shown = (viewId: string) => (metadata: unknown) => {
  const clientId = typeof metadata === "object" && metadata !== null && "viewClientId" in metadata && typeof metadata.viewClientId === "string" ? metadata.viewClientId : "";
  return [{ action: "VIEWS", data: { values: { navigationBinding: { requestId: `req-${viewId}`, clientId, viewId, viewType: "gui", installationId: "inst-1" } } } }];
};

/** Ask Alpha's recorder, opened from its sheet while Android's microphone prompt, which Talk asked for, still waits; then allowed. */
async function composerRecorder(capture: Capture) {
  const { page } = capture;
  await openChat(page);
  await control(page, "Talk").click();
  await control(page, "Stop voice conversation").click();
  await page.waitForTimeout(1500);
  await control(page, "Dictate").click();
  await page.waitForTimeout(800);
  await capture.onPhone(() => { (globalThis as { promptAnswered?: () => void }).promptAnswered?.(); });
  await page.waitForTimeout(1200);
}

/** A phone whose microphone is not decided yet, its prompt up until the flow answers it. */
const promptHeld = (world: PhoneWorld) => {
  world.voice.permission = "prompt";
  world.voice.permissionGate = () => new Promise<void>((resolve) => { (globalThis as { promptAnswered?: () => void }).promptAnswered = resolve; });
};

/** What the fake phone holds under `name` in the page, let go. */
const letGo = (capture: Capture, name: "promptAnswered" | "probed" | "started" | "transcribed" | "cancelled") =>
  capture.onPhone((_phone, held) => { (globalThis as unknown as Record<string, (() => void) | undefined>)[held as string]?.(); }, name);

/** A clip recorded in Ask Alpha's recorder and stopped. */
async function recorded({ page }: Capture) {
  await control(page, "Start recording").click();
  await control(page, "Stop recording").waitFor();
  await page.waitForTimeout(1500);
  await control(page, "Stop recording").click();
  await page.waitForTimeout(1500);
}

/** Maya's conversation in Messages, its bar ready. */
async function mayasTexts({ page }: Capture) {
  await tile(page, "Messages");
  await page.waitForTimeout(1500);
  await page.getByRole("button", { name: /Maya Chen/ }).first().click();
  await control(page, /^Dictate a text to/).waitFor();
}

/** Until the page in Browser has drawn its own words. */
const pageLoaded = (page: Capture["page"]) => page.locator("[data-fake-browser-page]").filter({ hasNotText: "Loading page…" }).first().waitFor();

/** Settings' Privacy page. */
async function privacy(capture: Capture) {
  const { page } = capture;
  await capture.open("Settings");
  await control(page, "Privacy").click();
  await page.waitForTimeout(1500);
}

/** The Alpha image's listener on this phone, listening. */
async function readMessage(page: Capture["page"], text: string) {
  await send(page, text);
  await shows(page, `You said: ${text}`);
  await actionsOf(page, `You said: ${text}`);
  await control(page, "Read aloud", "menuitem").click();
}

const listens = (world: PhoneWorld) => {
  world.settings.listener = {
    status: { available: true, state: "LISTENING", label: "Listening", consented: true, listening: true, microphoneOpen: true },
    pauseReply: Promise.resolve({ available: true, state: "PAUSED_USER", label: "Paused", consented: true, listening: false, microphoneOpen: false, saved: true }),
    openSettings: true,
  } as unknown as NonNullable<typeof world.settings.listener>;
};

export const voice: AreaFlows = {
  area: "voice",
  flows: [
    {
      id: "talk-cloud",
      title: "Talk with Alpha over Cloud speech: listening, heard so far, working, answering",
      stories: [
        'spec/app/voice/index.md, "Story: Hold a spoken conversation"',
        'spec/app/voice/route.md, "Story: Choose where speech is processed"',
      ],
      async run(capture) {
        const { page, world } = capture;
        await talking(capture, 1000);
        await capture.shot("Talk opened the sheet, listening");
        await heard(capture, { type: "speech-start" });
        await heard(capture, { type: "transcript", text: "What's on my calendar", final: false });
        await page.waitForTimeout(500);
        await capture.shot("what was heard so far, not sent");
        const done = gate();
        world.ask.holdAfterTools = true;
        world.ask.nextReplyChunks = ["You have the design review at 3:00 PM and a 1:1 with Maya at 10."];
        world.ask.holdDoneAfterReady = done.held;
        await heard(capture, { type: "speech-end", text: "What's on my calendar today?" });
        await page.waitForTimeout(1500);
        await capture.shot("what I said with Alpha's working dots, the microphone paused");
        releaseTurns(world);
        await shows(page, "You have the design review");
        await capture.shot("Alpha's reply shown as it is spoken");
        done.release();
        await page.waitForTimeout(2000);
        await capture.shot("the turn recorded, listening again");
        await control(page, "Stop voice conversation").click();
        await page.waitForTimeout(1000);
        await capture.shot("Talk stopped, the conversation stays");
      },
    },
    {
      id: "mute-stop",
      title: "Mute the microphone, mute the speaker, stop",
      stories: ['spec/app/voice/index.md, "Story: Mute, interrupt and stop"'],
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await control(page, "Talk").click();
        await control(page, "Mute microphone").waitFor();
        await capture.shot("listening with Mute speaker, Mute microphone and Stop");
        await control(page, "Mute microphone").click();
        await page.waitForTimeout(800);
        await capture.shot("the microphone muted");
        await control(page, "Unmute microphone").click();
        await control(page, "Mute speaker").click();
        await page.waitForTimeout(800);
        await capture.shot("the speaker muted, still listening");
        await control(page, "Stop voice conversation").click();
        await page.waitForTimeout(1000);
        await capture.shot("stopped: Talk offered again");
      },
    },
    {
      id: "speaker-refused",
      title: "A speaker mute Cloud speech does not confirm (SpeechStreamBridgePlugin.java: \"Speaker could not change state\")",
      stories: ['spec/app/voice/index.md, "Story: Mute, interrupt and stop"'],
      async run(capture) {
        const { page } = capture;
        await talkFromChat(capture);
        await control(page, "Mute speaker").waitFor();
        await capture.shot("listening over Cloud, Mute speaker offered");
        await native(capture, "ElizaCloudSpeech", "setCloudSpeechOutputMuted", "Speaker could not change state");
        await control(page, "Mute speaker").click();
        await page.waitForTimeout(2000);
        await capture.shot("the mute not confirmed: the speaker control gone, Talk still listening");
      },
    },
    {
      id: "talk-on-phone",
      title: "Talk on the phone's own speech: a turn, Alpha speaking, stop speaking, barge-in",
      stories: [
        'spec/app/voice/index.md, "Story: Hold a spoken conversation"',
        'spec/app/voice/index.md, "Story: Mute, interrupt and stop"',
        'spec/app/voice/route.md, "Story: Choose where speech is processed"',
      ],
      async run(capture) {
        const { page } = capture;
        await talkOnPhone(capture);
        await capture.shot("Cloud speech failed: Talk goes on on the phone, in the sheet");
        await turn(capture, "What time is it?", "It is a quarter past ten.");
        await page.waitForTimeout(1500);
        await capture.shot("a turn heard by the phone's own recognizer, and Alpha's reply");
        await holdSpeech(capture, true);
        await turn(capture, "When is my next meeting?", "Your next meeting is the design review at 3:00 PM in Room 4. After that you are free until 6.");
        await capture.shot("Alpha speaking its reply, the microphone open to interrupt");
        await bargeIn(capture);
        await page.waitForTimeout(1500);
        await capture.shot("speaking over Alpha cut it off, listening again");
        await holdSpeech(capture, false);
        await control(page, "Stop voice conversation").click();
        await page.waitForTimeout(1000);
        await capture.shot("stopped: the conversation stays, the keyboard's composer back");
      },
    },
    {
      id: "controls-waiting",
      title: "Talk's controls dimmed while the phone has not answered",
      stories: ['spec/app/voice/index.md, "Story: Mute, interrupt and stop"'],
      phone: (world) => {
        world.voice.speakerGainGate = () => new Promise<void>(() => undefined);
      },
      async run(capture) {
        const { page } = capture;
        await talkOnPhone(capture);
        await openChat(page).catch(() => undefined);
        await page.waitForTimeout(1000);
        await capture.shot("the speaker control dimmed until the phone confirms its volume");
      },
    },
    {
      id: "connecting",
      title: "Talk connecting to Cloud speech: the microphone control waits",
      stories: ['spec/app/voice/index.md, "Story: Mute, interrupt and stop"', 'spec/app/voice/index.md, "Story: Hold a spoken conversation"'],
      phone: (world) => {
        world.voice.cloudStartGate = () => new Promise<void>(() => undefined);
      },
      async run(capture) {
        const { page } = capture;
        await control(page, "Talk").click();
        await page.waitForTimeout(1500);
        await openChat(page).catch(() => undefined);
        await page.waitForTimeout(800);
        await capture.shot("connecting: the microphone control dimmed");
      },
    },
    {
      id: "out-of-funds",
      title: "Cloud refuses Talk for spent funds: one line with Manage plan",
      stories: ['spec/app/voice/index.md, "Story: Hold a spoken conversation"', 'spec/app/voice/route.md, "Story: Choose where speech is processed"'],
      async run(capture) {
        const { page } = capture;
        await talkFromChat(capture, 800);
        await heard(capture, { type: "error", code: "insufficient_credits" });
        await page.waitForTimeout(2500);
        await capture.shot("Talk ended quietly: one funds line offering Manage plan");
      },
    },
    {
      id: "microphone-denied",
      title: "Talk with the microphone denied",
      stories: [
        'spec/app/voice/index.md, "Story: Hold a spoken conversation"',
        'spec/app/voice/index.md, "Story: Mute, interrupt and stop"',
      ],
      phone: (world) => {
        world.voice.permission = "prompt";
        world.voice.grantOnRequest = false;
      },
      async run(capture) {
        const { page } = capture;
        await capture.shot("Home before the microphone was asked for");
        await control(page, "Talk").click();
        await page.waitForTimeout(2500);
        await capture.shot("denied: Talk ends quietly and is offered again");
      },
    },
    {
      id: "phone-call",
      title: "A phone call pauses Talk",
      stories: ['spec/app/voice/index.md, "Story: Pause for a phone call"'],
      async run(capture) {
        const { page } = capture;
        await talkOnPhone(capture);
        await capture.shot("talking before the call");
        await capture.onPhone((phone) => {
          const telephony = phone.telephony as unknown as { live: unknown[]; report: () => void };
          telephony.live = [{ id: "talk-interrupted", state: "active", connectedAt: Date.now(), number: "+14155550100" }];
          telephony.report();
        });
        await page.waitForTimeout(300);
        await capture.shot("a call came in: Voice paused for a phone call");
        await page.waitForTimeout(2200);
        await capture.shot("during the call: Talk released the microphone");
        await capture.onPhone((phone) => {
          const telephony = phone.telephony as unknown as { live: unknown[]; report: () => void };
          telephony.live = [];
          telephony.report();
        });
        await page.waitForTimeout(2500);
        await capture.shot("after the call, Talk waits to be started again");
      },
    },
    {
      id: "speech-fails",
      title: "Cloud speech fails: the conversation carries on on the phone",
      stories: [
        'spec/app/voice/index.md, "Story: Keep talking when speech fails"',
        'spec/app/voice/route.md, "Story: Keep talking when the network fails"',
      ],
      async run(capture) {
        const { page } = capture;
        await talkFromChat(capture, 800);
        await capture.shot("talking over Cloud speech");
        await heard(capture, { type: "error", code: "network_timeout" });
        await page.waitForTimeout(2500);
        await capture.shot("the network failed: listening again on the phone");
        await turn(capture, "Is it going to rain?", "No rain today; it stays dry until Thursday.");
        await page.waitForTimeout(1500);
        await capture.shot("a turn heard and answered on the phone during the hold");
      },
    },
    {
      id: "refusals",
      title: "Cloud speech refused briefly with no speech on the phone: retried quietly twice, then voice ends",
      stories: ['spec/app/voice/index.md, "Story: Keep talking when speech fails"', 'spec/app/voice/route.md, "Story: Keep talking when the network fails"'],
      phone: noSpeechOnPhone,
      async run(capture) {
        const { page } = capture;
        await talkFromChat(capture);
        for (const refusal of [1, 2]) {
          await heard(capture, { type: "error", code: "rate_limited" });
          await capture.shot(`Cloud speech refused ${refusal === 1 ? "once" : "twice"}: connecting again quietly`);
          await page.waitForTimeout(3500);
          if (refusal === 1) await capture.shot("retried after the wait: listening again, nothing said about it");
        }
        await heard(capture, { type: "error", code: "rate_limited" });
        await page.waitForTimeout(2500);
        await capture.shot("a third refusal ended voice: Talk offered again");
      },
    },
    {
      id: "speech-gone",
      title: "Cloud speech refused with no speech on the phone to carry on with, or asking for a long wait: voice ends",
      stories: ['spec/app/voice/index.md, "Story: Keep talking when speech fails"', 'spec/app/voice/route.md, "Story: Keep talking when the network fails"'],
      phone: noSpeechOnPhone,
      async run(capture) {
        const { page } = capture;
        await talkFromChat(capture);
        await heard(capture, { type: "error", code: "forbidden" });
        await page.waitForTimeout(2500);
        await capture.shot("the account refused and no speech on the phone: voice ended, Talk offered again");
        await capture.onPhone((phone) => {
          (phone.voice as { cloudStartGate?: () => Promise<void> }).cloudStartGate = () => Promise.reject(Object.assign(new Error("rate limited"), { code: "rate_limited", retryAfterMs: 120_000 }));
        });
        await control(page, "Talk").click();
        await page.waitForTimeout(3500);
        await capture.shot("a start refused for two minutes: voice ended, nothing said");
      },
    },
    {
      id: "hold-lapses",
      title: "After a failure speech stays on the phone for a minute, then goes to Cloud again",
      stories: ['spec/app/voice/route.md, "Story: Keep talking when the network fails"', 'spec/app/voice/route.md, "Story: Choose where speech is processed"'],
      async run(capture) {
        const { page } = capture;
        await stoppedOnPhone(capture);
        await talking(capture);
        await expectSpeechRoute(capture, "local");
        await capture.shot("while the hold lasts Talk stays on the bar, on the phone's own speech");
        await control(page, "Stop voice conversation").click();
        await page.waitForTimeout(64_000);
        await talking(capture);
        await expectSpeechRoute(capture, "cloud");
        await capture.shot("the hold lapsed: Talk goes over Cloud again, but no sheet came up");
      },
    },
    {
      id: "account-changes",
      title: "Another account signs in: the hold was the other account's, and Talk running is ended",
      stories: [
        'spec/app/voice/route.md, "Story: Keep talking when the network fails"',
        'spec/app/voice/index.md, "Story: Choose where my speech goes"',
      ],
      async run(capture) {
        const { page } = capture;
        const signsIn = (credential: string) => capture.onPhone((phone, id) => {
          const scene = phone.voice as unknown as { credentialId: unknown; signedInHere?: () => void };
          scene.credentialId = id;
          scene.signedInHere?.();
        }, credential);
        await stoppedOnPhone(capture);
        await signsIn("cred-2");
        await page.waitForTimeout(1500);
        await talking(capture);
        await expectSpeechRoute(capture, "cloud");
        await capture.shot("another account holds nothing: Talk goes over Cloud, in the sheet");
        await signsIn("cred-3");
        await page.waitForTimeout(2500);
        const talk = control(page, "Talk");
        await talk.waitFor();
        if (!(await talk.isEnabled())) throw new Error("Talk did not become available after the account switch");
        await capture.onPhone(({ voice }) => {
          if (voice.activeMicSession !== undefined || voice.engineHeld) throw new Error("A replaced account still owns the microphone or speech engine");
        });
        await capture.shot("a third account signed in while talking: Talk ended and is offered again");
      },
    },
    {
      id: "own-key-disclosure",
      title: "A provider choice stays on the phone while direct speech is unavailable",
      stories: [
        'spec/app/voice/index.md, "Story: Hold a spoken conversation"',
        'spec/app/voice/index.md, "Story: Choose where my speech goes"',
        'spec/app/voice/route.md, "Story: Choose where speech is processed"',
      ],
      async run(capture) {
        const { page } = capture;
        const ownKey = (consent: boolean, declined: boolean) => page.evaluate(([agreed, refused]) => {
          const key = Object.keys(localStorage).filter((one) => /^alpha\/app\/voice\/index@\d+$/.test(one)).at(-1) ?? "";
          const kept = JSON.parse(localStorage.getItem(key) ?? "{}") as { route?: object };
          localStorage.setItem(key, JSON.stringify({ ...kept, route: { ...kept.route, account: "OwnKey", key: 7, consent: agreed, declined: refused, holdKey: 0, holdUntil: 0 } }));
        }, [consent, declined] as const);
        const reloaded = async () => {
          await capture.press("home");
          await page.waitForTimeout(1500);
          await page.reload();
          await capture.home();
          await page.waitForTimeout(1500);
        };
        await ownKey(false, false);
        await reloaded();
        await control(page, "Talk").click();
        await page.getByRole("button", { name: "Cancel Talk", exact: true }).waitFor();
        await capture.shot("Direct speech is unavailable. The owner can use on-device speech or cancel Talk.");
        await seen(capture, false);
        await seen(capture, true);
        await page.waitForTimeout(1500);
        await capture.shot("Alpha hidden while it asked: the question gone, Talk ended");
        await capture.press("home");
        await page.waitForTimeout(1500);
        await control(page, "Talk").click();
        await page.getByRole("button", { name: "Cancel Talk", exact: true }).waitFor();
        await capture.shot("Talk again: asked again, nothing was agreed");
        await page.getByRole("button", { name: "Use on-device speech", exact: true }).click();
        await control(page, "Stop voice conversation").waitFor();
        await page.waitForTimeout(1500);
        await expectSpeechRoute(capture, "local");
        await capture.shot("declined: Talk goes on on the phone");
        await control(page, "Stop voice conversation").click();
        await control(page, "Talk").waitFor();
        await control(page, "Minimize chat").click().catch(() => undefined);
        await page.waitForTimeout(1500);
        await talking(capture);
        await expectSpeechRoute(capture, "local");
        await capture.shot("not asked again: Talk stays on the bar, on the phone");
        await control(page, "Stop voice conversation").click();
        await control(page, "Talk").waitFor();
        await privacy(capture);
        await capture.shot("Privacy names the phone after the owner chooses on-device speech");
        await ownKey(true, false);
        await reloaded();
        await privacy(capture);
        await page.getByText("On this phone (direct speech unavailable)", { exact: true }).waitFor();
        await capture.shot("Privacy identifies the local fallback for a restored provider grant");
        await capture.press("home");
        await page.waitForTimeout(1500);
        await talking(capture);
        await expectSpeechRoute(capture, "local");
        await capture.shot("Talk can listen on this phone after restoring the provider choice");
      },
    },
    {
      id: "talk-bar",
      title: "Talk on the bar with the phone's own speech: muted, a turn answered, kept in the chat",
      stories: [
        'spec/app/voice/index.md, "Story: Hold a spoken conversation"',
        'spec/app/voice/index.md, "Story: Mute, interrupt and stop"',
        'spec/app/voice/route.md, "Story: Choose where speech is processed"',
      ],
      async run(capture) {
        const { page, world } = capture;
        await onThePhone(capture);
        await talking(capture);
        await capture.shot("Talk on the bar, over Home, listening");
        await control(page, "Mute microphone").click();
        await page.waitForTimeout(800);
        await capture.shot("muted on the bar");
        await control(page, "Unmute microphone").click();
        await page.waitForTimeout(800);
        await holdSpeech(capture, true);
        world.ask.nextReplyChunks = ["It is a quarter past ten. Your next meeting is at three."];
        await said(capture, "What time is it?");
        await page.waitForTimeout(2500);
        await capture.shot("Alpha answering on the bar");
        await control(page, "Open conversation").click();
        await shows(page, "It is a quarter past ten");
        await page.waitForTimeout(800);
        await capture.shot("the sheet raised while it speaks: what I said and the reply being spoken");
        await holdSpeech(capture, false);
        await page.waitForTimeout(1500);
        await control(page, "Stop voice conversation").click();
        await control(page, "Talk").waitFor();
        await capture.shot("stopped: what was said and answered is kept in the chat");
      },
    },
    {
      id: "talk-typing",
      title: "Talk started while typing, and from Phone's bar: the sheet comes up",
      stories: ['spec/app/voice/index.md, "Story: Hold a spoken conversation"'],
      async run(capture) {
        const { page } = capture;
        await onThePhone(capture);
        await control(page, "Message Alpha", "textbox").click();
        await page.waitForTimeout(1200);
        await capture.shot("typing on the bar, Talk beside it");
        await talking(capture);
        await capture.shot("Talk started while typing: the sheet came up");
        await control(page, "Stop voice conversation").click();
        await control(page, "Talk").waitFor();
        await control(page, "Minimize chat").click();
        await page.waitForTimeout(1200);
        await tile(page, "Phone");
        await page.waitForTimeout(2000);
        await capture.shot("Phone's bar with Talk");
        await talking(capture);
        await capture.shot("Talk from Phone's bar: the sheet came up before it");
      },
    },
    {
      id: "microphone-stuck",
      title: "The phone's microphone cannot be closed when I finish speaking: nothing sent, Talk ended",
      stories: ['spec/app/voice/index.md, "Story: Hold a spoken conversation"'],
      async run(capture) {
        const { page } = capture;
        await talkingInChat(capture);
        await capture.onPhone((phone) => {
          phone.voice.stopRefused = true;
        });
        await said(capture, "Remind me to call the landlord");
        await page.waitForTimeout(3000);
        await capture.shot("nothing sent, Talk ended with no word of it");
      },
    },
    {
      id: "text-away",
      title: "A text proposed in Talk away from Messages: no card, and Talk ends the turn quietly",
      stories: ['spec/app/voice/index.md, "Story: Hold a spoken conversation"'],
      world: (world) => {
        world.telephony.textReview = textReview(world.notes.owner, "away-text", { type: "sms_send", recipients: ["+14155550132"], body: "Meet upstairs.", subscriptionId: 1 });
      },
      async run(capture) {
        const { page, world } = capture;
        await talkingInChat(capture);
        world.ask.nextReplyChunks = [reviewCopy];
        world.ask.nextActions = proposes("away-text", false);
        await said(capture, "Text +1 415 555 0132: meet upstairs.");
        await page.waitForTimeout(4000);
        await capture.shot("the reply as written, no card for the text, Talk listening again");
      },
    },
    {
      id: "interrupt",
      title: "Interrupt Alpha by speaking over it",
      stories: ['spec/app/voice/index.md, "Story: Mute, interrupt and stop"'],
      async run(capture) {
        const { page } = capture;
        await talkingInChat(capture);
        await holdSpeech(capture, true);
        await turn(capture, "Read me the plan for Sunday", "Here is the plan for Sunday. A late breakfast, then the museum at noon.");
        await capture.shot("Alpha speaking, the speaker control there");
        await bargeIn(capture);
        await page.waitForTimeout(800);
        await holdSpeech(capture, false);
        await turn(capture, "Never mind, what about Monday?", "Monday is free.");
        await page.waitForTimeout(1200);
        await capture.shot("I spoke over it: that reply cut off, and what I said next answered");
      },
    },
    {
      id: "stop-unconfirmed",
      title: "A stop whose capture the agent does not confirm closed: voice closed until Alpha restarts",
      stories: ['spec/app/voice/index.md, "Story: Mute, interrupt and stop"'],
      async run(capture) {
        const { page } = capture;
        await talkingInChat(capture);
        await capture.shot("talking before the stop");
        await capture.onPhone((phone) => { phone.voice.stopRefused = true; });
        await control(page, "Stop voice conversation").click();
        await page.waitForTimeout(3000);
        await capture.shot("the stop was not confirmed: no Talk, and no word to restart Alpha");
        await page.reload();
        await capture.home();
        await openChat(page);
        await page.waitForTimeout(1000);
        await capture.shot("after a restart Talk is offered again");
      },
    },
    {
      id: "stopping",
      title: "Stop while the phone has not answered it",
      stories: ['spec/app/voice/index.md, "Story: Mute, interrupt and stop"'],
      async run(capture) {
        const { page } = capture;
        await talkingInChat(capture);
        await native(capture, "AlphaVoiceCloud", "stopLiveCapture");
        await control(page, "Stop voice conversation").click();
        await page.waitForTimeout(2000);
        await capture.shot("stopping: Stop and the microphone dimmed until the phone answers");
      },
    },
    {
      id: "spoken-unanswered",
      title: "A spoken turn the agent does not answer",
      stories: ['spec/app/voice/index.md, "Story: Hold a spoken conversation"'],
      async run(capture) {
        const { page, world } = capture;
        await talkingInChat(capture);
        await page.route("**/messages/stream", async (route) => {
          await page.waitForTimeout(3000);
          await route.fulfill({ status: 503, json: { error: "INFERENCE_UNAVAILABLE" } });
        });
        await said(capture, "What's on my calendar today?");
        await page.waitForTimeout(1500);
        await capture.shot("what I said, waiting for the agent");
        await page.waitForTimeout(4000);
        await capture.shot("the agent could not answer (503): my words gone from the chat, Talk listening, nothing said");
        await page.unroute("**/messages/stream");
        const sent = /\/messages(\/stream)?$/;
        await page.route(sent, (route) => route.request().method() === "POST" ? route.abort() : route.fallback());
        await said(capture, "What's on my calendar today?");
        await page.waitForTimeout(4000);
        await capture.shot("no connection to the agent: the same, Talk listening");
        await page.unroute(sent);
        world.ask.nextReplyChunks = ["You have the design review at 3:00 PM."];
        await said(capture, "And tomorrow?");
        await shows(page, "You have the design review");
        await page.waitForTimeout(1500);
        await capture.shot("the next turn answered");
      },
    },
    {
      id: "talk-full",
      title: "Talk in the full view",
      stories: ['spec/app/voice/index.md, "Story: Hold a spoken conversation"'],
      async run(capture) {
        const { page } = capture;
        await onThePhone(capture);
        await openChat(page);
        await control(page, "Expand chat").click();
        await page.waitForTimeout(1200);
        await capture.shot("the full view with Talk in its composer");
        await talking(capture);
        await capture.shot("Talk in the full view: its controls at the foot, the view kept");
        await turn(capture, "What time is it?", "It is a quarter past ten.");
        await page.waitForTimeout(1500);
        await capture.shot("a turn answered in the full view, listening again");
        await control(page, "Stop voice conversation").click();
        await control(page, "Talk").waitFor();
        await capture.shot("stopped: the full view stays, its composer back");
      },
    },
    {
      id: "talk-draft",
      title: "Talk started over an unsent draft",
      stories: ['spec/app/voice/index.md, "Story: Hold a spoken conversation"'],
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await write(page, "Ask Sam about the lease");
        await page.waitForTimeout(1500);
        await capture.shot("an unsent draft in the sheet: Send stands where Talk was");
        await control(page, "Minimize chat").click();
        await page.waitForTimeout(1500);
        await capture.shot("the bar with the draft unsent");
        await capture.open("Settings");
        await page.waitForTimeout(2000);
        await capture.shot("Settings, its pill offering Talk");
        await talking(capture);
        await capture.shot("Talk started over the draft: its controls in place of the composer");
        await control(page, "Stop voice conversation").click();
        await page.waitForTimeout(1500);
        await capture.shot("stopped: the draft is back in the field");
      },
    },
    {
      id: "speech-fails-speaking",
      title: "Speech fails after Alpha began speaking, and a reply the phone cannot play",
      stories: ['spec/app/voice/index.md, "Story: Keep talking when speech fails"'],
      async run(capture) {
        const { page, world } = capture;
        await talkFromChat(capture);
        await capture.onPhone((phone) => {
          const scene = phone.voice as unknown as { activeMicSession?: string; emitCloud?: (event: unknown) => void };
          const bridge = (globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, input: unknown) => Promise<unknown> } }).Capacitor;
          const answered = bridge.nativePromise;
          bridge.nativePromise = (plugin, method, input) => {
            if (plugin !== "ElizaCloudSpeech" || method !== "speakCloudSpeech") return answered(plugin, method, input);
            void Promise.resolve().then(() => scene.emitCloud?.({ sessionId: scene.activeMicSession, type: "audio-start", utteranceId: (input as { utteranceId?: string }).utteranceId }));
            return Promise.resolve({});
          };
        });
        world.ask.nextReplyChunks = ["You have the design review at 3:00 PM. After that you are free until six."];
        await heard(capture, { type: "speech-start" });
        await heard(capture, { type: "speech-end", text: "What's on my calendar today?" });
        await shows(page, "You have the design review");
        await page.waitForTimeout(1500);
        await capture.shot("Alpha speaking its reply over Cloud");
        await heard(capture, { type: "error", code: "network_timeout" });
        await page.waitForTimeout(800);
        await capture.shot("Cloud speech failed while Alpha spoke: the reply as written, no words, listening again");
        await page.waitForTimeout(3500);
        await capture.shot("a while later: still listening, nothing said about it");
        await heard(capture, { type: "error", code: "forbidden" });
        await page.waitForTimeout(2500);
        await native(capture, "AlphaVoiceCloud", "play", "Another app is using the speaker");
        world.ask.nextReplyChunks = ["It stays dry until Thursday."];
        await said(capture, "Is it going to rain?");
        await shows(page, "It stays dry");
        await page.waitForTimeout(2500);
        await capture.shot("a reply the phone could not play: shown as written, Talk listening again, no words");
      },
    },
    {
      id: "permission-prompt",
      title: "Talk the first time: Android's microphone prompt, hiding Alpha, then allowed",
      stories: ['spec/app/voice/index.md, "Story: Hold a spoken conversation"'],
      phone: promptHeld,
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await control(page, "Talk").click();
        await page.waitForTimeout(1500);
        await capture.shot("Android's prompt is up: Talk connecting, its microphone unconfirmed");
        await seen(capture, false);
        await seen(capture, true);
        await page.waitForTimeout(1000);
        await capture.shot("the prompt hiding Alpha did not end the start");
        await capture.onPhone(() => { (globalThis as { promptAnswered?: () => void }).promptAnswered?.(); });
        await page.waitForTimeout(1500);
        await capture.shot("allowed: listening");
      },
    },
    {
      id: "permission-refused",
      title: "Talk the first time, the microphone refused at Android's prompt",
      stories: ['spec/app/voice/index.md, "Story: Hold a spoken conversation"'],
      phone: promptHeld,
      async run(capture) {
        const { page } = capture;
        await capture.onPhone((phone) => { phone.voice.grantOnRequest = false; });
        await openChat(page);
        await control(page, "Talk").click();
        await page.waitForTimeout(1500);
        await capture.shot("Android's prompt is up: Talk connecting");
        await capture.onPhone(() => { (globalThis as { promptAnswered?: () => void }).promptAnswered?.(); });
        await page.waitForTimeout(2000);
        await capture.shot("refused: Talk ended with no words and is offered again");
        await control(page, "Talk").click();
        await page.waitForTimeout(2000);
        await capture.shot("Talk again with the microphone denied: ends at once, no words");
      },
    },
    {
      id: "call-while-hidden",
      title: "A phone call that hid Alpha while talking: told once on return",
      stories: ['spec/app/voice/index.md, "Story: Pause for a phone call"'],
      async run(capture) {
        const { page } = capture;
        await onThePhone(capture);
        await talking(capture);
        await capture.shot("talking before the call hid Alpha");
        await seen(capture, false);
        await page.waitForTimeout(800);
        await calls(capture, true);
        await page.waitForTimeout(800);
        await calls(capture, false);
        await page.waitForTimeout(800);
        await seen(capture, true);
        await page.waitForTimeout(400);
        await capture.shot("back in Alpha after the call: Voice paused for a phone call");
        await page.waitForTimeout(6000);
        await talking(capture);
        await capture.shot("only my own Talk started it again");
        await seen(capture, false);
        await page.waitForTimeout(800);
        await seen(capture, true);
        await page.waitForTimeout(1500);
        await capture.shot("a plain switch to another app and back: Talk ended, nothing said");
        await calls(capture, true);
        await page.waitForTimeout(1500);
        await capture.shot("Talk asked for during a call is not offered");
        await calls(capture, false);
      },
    },
    {
      id: "review-while-talking",
      title: "A review card in chat while Talk keeps listening",
      stories: ['spec/app/voice/index.md, "Story: Hold a spoken conversation"'],
      world: (world) => {
        world.telephony.textReview = textReview(world.notes.owner, "spoken-page", { type: "browser_navigate", url: "https://en.wikipedia.org/wiki/Golden_Gate_Bridge" });
      },
      async run(capture) {
        const { page, world } = capture;
        await onThePhone(capture);
        await talking(capture);
        world.ask.nextReplyChunks = [reviewCopy];
        world.ask.nextActions = proposes("spoken-page", false);
        await said(capture, "Open the Wikipedia article about the Golden Gate Bridge");
        await control(page, "Decline").waitFor();
        await page.waitForTimeout(1000);
        await capture.shot("the review raised the sheet, Talk still listening");
        await control(page, "Decline").click();
        await page.waitForTimeout(2500);
        await capture.shot("declined by touch: Talk still listening, the card gone");
      },
    },
    {
      id: "text-review-while-talking",
      title: "A text proposed in Talk over Messages: my yes sends nothing, asked again it is the same open proposal (eliza's spec/agent/deviceActions/index.md), sent only by my tap",
      stories: ['spec/app/voice/index.md, "Story: Hold a spoken conversation"', 'spec/app/contacts/agent.md, "Story: Approve what the agent asked"'],
      world: (world) => {
        world.telephony.textReview = textReview(world.notes.owner, "spoken-text", { type: "sms_send", recipients: ["+14155550132"], body: "Meet upstairs and bring the keys.", subscriptionId: 1 });
      },
      async run(capture) {
        const { page, world } = capture;
        await onThePhone(capture);
        await openChat(page);
        await send(page, "Start this chat");
        await shows(page, "You said: Start this chat");
        await page.waitForTimeout(1500);
        await capture.press("home");
        await page.waitForTimeout(1000);
        await mayasTexts(capture);
        await control(page, "Open Alpha").click();
        await page.waitForTimeout(1500);
        await talking(capture);
        await capture.shot("Talk in the sheet over a Messages chat");
        const asked = "Text +1 415 555 0132: meet upstairs and bring the keys.";
        world.ask.nextReplyChunks = [reviewCopy];
        world.ask.nextActions = proposes("spoken-text", false);
        await said(capture, asked);
        await page.waitForTimeout(4000);
        await capture.shot("the text's review: who it goes to by name and number, Talk still listening");
        world.ask.nextReplyChunks = ["Tap Send on the review to send it."];
        await said(capture, "Yes, send it");
        await shows(page, "Tap Send on the review");
        await page.waitForTimeout(2000);
        await capture.shot("my yes decided nothing: nothing sent, the model's own words, the review gone for this turn");
        world.ask.nextReplyChunks = [reviewCopy];
        world.ask.nextActions = proposes("spoken-text", false);
        await said(capture, asked);
        await page.waitForTimeout(4000);
        await capture.shot("asked again: the same pending text, its review drawn again for this turn");
        await page.getByRole("button", { name: /^Send this text/ }).filter({ visible: true }).first().click();
        await page.waitForTimeout(4000);
        await capture.shot("sent by my tap, Talk still listening");
      },
    },
    {
      id: "go-elsewhere",
      title: "The same Talk continues when I go Home and open another app",
      stories: ['spec/app/voice/index.md, "Story: Go where the conversation takes me"'],
      async run(capture) {
        const { page, world } = capture;
        await onThePhone(capture);
        await talking(capture);
        await sameTalk(capture, "start");
        world.ask.nextActions = shown("calendar");
        world.ask.nextReplyChunks = ["Opening Calendar."];
        await said(capture, "Open my calendar");
        await page.waitForTimeout(3500);
        await sameTalk(capture, "turn");
        await capture.shot("Alpha opened Calendar, Talk still on");
        await capture.press("home");
        await page.waitForTimeout(2000);
        await sameTalk(capture, "move");
        await capture.shot("Home by my own button, Talk still on");
        await tile(page, "Notes");
        await control(page, "Notes options").waitFor();
        await sameTalk(capture, "move");
        await capture.shot("I opened Notes, Talk still on");
        await control(page, "Stop voice conversation").click();
        await control(page, "Talk").waitFor();
        await capture.onPhone(({ voice }) => {
          if (voice.activeMicSession !== undefined) throw new Error("Stop left the microphone open");
        });
        await capture.shot("I stopped Talk from Notes");
      },
    },
    {
      id: "spoken-files",
      title: "An exact spoken Files request: a position with no listing stays where it is, a named filter opens Files",
      stories: ['spec/app/voice/index.md, "Story: Go where the conversation takes me"'],
      world: (world) => {
        world.telephony.textReview = textReview(world.notes.owner, "spoken-ordinal", { type: "files_open", shown: 1 });
      },
      async run(capture) {
        const { page, world } = capture;
        const review = world.telephony.textReview;
        if (review === undefined) throw new Error("no Files request");
        const speak = async (id: string, words: string) => {
          review.proposal.id = id;
          review.proposal.state = "pending";
          review.proposal.payload.requestMessageId = `m${String(world.ask.said.length + 1)}u`;
          world.ask.nextReplyChunks = ["There is a Files request."];
          world.ask.nextActions = proposes(id, true);
          await said(capture, words);
          await page.waitForTimeout(4500);
        };
        await onThePhone(capture);
        await talking(capture);
        await speak("spoken-ordinal", "Open result 1");
        await capture.shot("Open result 1 with no listing: Home stays, Talk still listening");
        (review.proposal.payload as { operation: unknown }).operation = { type: "files_filter", kind: "pdf", folder: "Download" };
        await speak("spoken-filter", "Show PDFs in Download");
        await capture.shot("a named filter: Files opened with it, Talk still on");
      },
    },
    {
      id: "browser-no-talk",
      title: "A page whose server names no speech relay offers no Talk",
      device: "browser",
      stories: ['spec/app/voice/index.md, "Story: Choose where my speech goes"'],
      async run(capture) {
        const { page } = capture;
        await capture.shot("in a browser: the Talk control dimmed");
        await openChat(page);
        await page.waitForTimeout(800);
        await capture.shot("in a browser: the sheet's Talk control dimmed");
      },
    },
    {
      id: "composer-dictation",
      title: "Ask Alpha's recorder: preparing, ready, recording, transcribing, the transcript reviewed and used",
      stories: [
        'spec/app/voice/dictation.md, "Story: Dictate instead of typing"',
        'spec/app/voice/index.md, "Story: Dictate into a field"',
        'spec/app/voice/output.md, "Story: Listen to a message, a note or a page"',
      ],
      phone: promptHeld,
      async run(capture) {
        const { page } = capture;
        await capture.onPhone((phone) => {
          const held = globalThis as { probed?: () => void; started?: () => void; transcribed?: () => void };
          phone.voice.recognitionProbeGate = () => new Promise<void>((resolve) => { held.probed = resolve; });
          phone.voice.recordingStartGate = () => new Promise<void>((resolve) => { held.started = resolve; });
          phone.voice.transcriptionGate = () => new Promise<void>((resolve) => { held.transcribed = resolve; });
        });
        await composerRecorder(capture);
        await capture.shot("the recorder open: preparing on-device speech");
        await letGo(capture, "probed");
        await control(page, "Start recording").waitFor();
        await page.waitForTimeout(800);
        await capture.shot("ready to record");
        await control(page, "Start recording").click();
        await page.waitForTimeout(1000);
        await capture.shot("starting the microphone");
        await letGo(capture, "started");
        await control(page, "Stop recording").waitFor();
        await page.waitForTimeout(2200);
        await capture.shot("recording, with its time");
        await control(page, "Stop recording").click();
        await page.waitForTimeout(1000);
        await capture.shot("transcribing, Cancel offered");
        await letGo(capture, "transcribed");
        await control(page, "Use in draft").waitFor();
        await capture.shot("the transcript under review, mine to edit");
        await control(page, "Review transcript", "textbox").fill("Dictated note, with my own correction");
        await holdSpeech(capture, true);
        await control(page, "Listen to transcript").click();
        await page.waitForTimeout(1000);
        await capture.shot("the reviewed words being read aloud, Stop audio offered");
        await control(page, "Review transcript", "textbox").fill("Dictated note, corrected once more");
        await page.waitForTimeout(1000);
        await capture.shot("editing the words stopped the reading");
        await holdSpeech(capture, false);
        await control(page, "Use in draft").click();
        await page.waitForTimeout(1500);
        await capture.shot("the words put in the Ask Alpha draft, not sent");
      },
    },
    {
      id: "composer-dictation-failed",
      title: "Ask Alpha's recorder when recognition fails or hears no speech: kept, retried, typed, discarded",
      stories: ['spec/app/voice/dictation.md, "Story: Dictate instead of typing"', 'spec/app/voice/index.md, "Story: Dictate into a field"'],
      phone: promptHeld,
      async run(capture) {
        const { page } = capture;
        await capture.onPhone((phone) => { phone.voice.transcriptionFailures = 1; });
        await composerRecorder(capture);
        await recorded(capture);
        await capture.shot("recognition failed: the clip kept, Type and Transcribe offered");
        await capture.onPhone((phone) => { phone.voice.transcript = ""; });
        await control(page, "Transcribe on this phone").click();
        await page.waitForTimeout(1500);
        await capture.shot("retried: no speech heard, the clip still kept");
        await control(page, "Type transcript instead").click();
        await page.waitForTimeout(800);
        await capture.shot("Type opened an empty review, Use in draft waiting for words");
        await control(page, "Review transcript", "textbox").fill("Typed instead");
        await page.waitForTimeout(500);
        await capture.shot("words typed: Use in draft offered");
        await control(page, "Discard transcription").click();
        await page.waitForTimeout(1500);
        await capture.shot("discarded: nothing put in the draft");
      },
    },
    {
      id: "composer-dictation-unavailable",
      title: "Ask Alpha's recorder with no recognition on the phone, and back to the keyboard",
      stories: ['spec/app/voice/dictation.md, "Story: Dictate instead of typing"', 'spec/app/voice/index.md, "Story: Dictate into a field"'],
      phone: promptHeld,
      async run(capture) {
        const { page } = capture;
        await capture.onPhone((phone) => { phone.voice.recognitionReady = false; });
        await composerRecorder(capture);
        await capture.shot("on-device speech unavailable: recording cannot start");
        await control(page, "Switch to keyboard").click();
        await page.waitForTimeout(1500);
        await capture.shot("back to the keyboard: the draft focused");
      },
    },
    {
      id: "composer-dictation-keyboard",
      title: "Ask Alpha's recorder: Switch to keyboard while recording waits for the recording to be cancelled",
      stories: ['spec/app/voice/dictation.md, "Story: Dictate instead of typing"', 'spec/app/voice/index.md, "Story: Dictate into a field"'],
      phone: promptHeld,
      async run(capture) {
        const { page } = capture;
        await capture.onPhone((phone) => {
          phone.voice.recordingCancelGate = () => new Promise<void>((resolve) => { (globalThis as { cancelled?: () => void }).cancelled = resolve; });
        });
        await composerRecorder(capture);
        await control(page, "Start recording").click();
        await control(page, "Stop recording").waitFor();
        await page.waitForTimeout(1200);
        await control(page, "Switch to keyboard").click();
        await page.waitForTimeout(800);
        await capture.shot("waiting for the recording to be cancelled: every control dimmed");
        await capture.onPhone(() => { (globalThis as { cancelled?: () => void }).cancelled?.(); });
        await page.waitForTimeout(1500);
        await capture.shot("cancelled: the draft focused again, nothing kept");
      },
    },
    {
      id: "composer-dictation-denied",
      title: "Ask Alpha's recorder with the microphone refused, and one Android cannot start",
      stories: ['spec/app/voice/dictation.md, "Story: Dictate instead of typing"', 'spec/app/voice/index.md, "Story: Dictate into a field"'],
      phone: promptHeld,
      async run(capture) {
        const { page } = capture;
        await capture.onPhone((phone) => { phone.voice.grantOnRequest = false; });
        await composerRecorder(capture);
        await capture.shot("the recorder open, the microphone refused at the prompt");
        await control(page, "Start recording").click();
        await page.waitForTimeout(1500);
        await capture.shot("closed quietly: no words, and no way to Android's settings");
      },
    },
    {
      id: "dictation-late",
      title: "Dictation in Messages: transcribing, leaving before it arrives, and a new message",
      stories: ['spec/app/voice/index.md, "Story: Dictate into a field"', 'spec/app/voice/dictation.md, "Story: Dictate instead of typing"'],
      phone: promptHeld,
      async run(capture) {
        const { page } = capture;
        await capture.onPhone((phone) => {
          phone.voice.transcriptionGate = () => new Promise<void>((resolve) => { (globalThis as { transcribed?: () => void }).transcribed = resolve; });
        });
        await mayasTexts(capture);
        await control(page, /^Dictate a text to/).click();
        await page.waitForTimeout(800);
        await capture.shot("the first recording waits on Android's microphone prompt: Starting microphone");
        await letGo(capture, "promptAnswered");
        await control(page, "Stop recording").click();
        await page.waitForTimeout(800);
        await capture.shot("transcribing in the bar");
        await page.getByRole("button", { name: "Back", exact: true }).filter({ visible: true }).first().click();
        await page.getByRole("log", { name: "Messages" }).waitFor({ state: "hidden" });
        await page.waitForTimeout(1200);
        await letGo(capture, "transcribed");
        await page.waitForTimeout(1200);
        await capture.shot("the list of conversations, the recording left behind");
        await page.getByRole("button", { name: /Maya Chen/ }).first().click();
        await control(page, /^Dictate a text to/).waitFor();
        await capture.shot("back in the conversation: the late transcript was not put in its draft");
      },
    },
    {
      id: "dictation-hidden",
      title: "Ask Alpha's recorder: Android ends the recording while Alpha is hidden",
      stories: ['spec/app/voice/index.md, "Story: Dictate into a field"', 'spec/app/voice/dictation.md, "Story: Dictate instead of typing"'],
      phone: promptHeld,
      async run(capture) {
        const { page } = capture;
        await composerRecorder(capture);
        await control(page, "Start recording").click();
        await control(page, "Stop recording").waitFor();
        await page.waitForTimeout(1500);
        await capture.shot("recording before Alpha was hidden");
        await seen(capture, false);
        await page.waitForTimeout(800);
        await capture.onPhone((phone) => {
          phone.voice.dictationInFront = false;
          phone.voice.finishRecording?.();
        });
        await page.waitForTimeout(1200);
        await capture.onPhone((phone) => { phone.voice.dictationInFront = true; });
        await seen(capture, true);
        await page.waitForTimeout(1500);
        await capture.shot("back in Alpha: the finished clip waits for me to transcribe or discard it");
        const retry = control(page, "Transcribe on this phone");
        if (!(await retry.isVisible())) return;
        await retry.click();
        await page.waitForTimeout(1500);
        await capture.shot("transcribed by my own tap");
      },
    },
    {
      id: "dictation-lost",
      title: "A recording the phone could not confirm stopped",
      stories: ['spec/app/voice/index.md, "Story: Dictate into a field"'],
      phone: (world) => { world.voice.refuseRecordingStop = true; },
      async run(capture) {
        const { page } = capture;
        await mayasTexts(capture);
        await control(page, /^Dictate a text to/).click();
        await control(page, "Stop recording").waitFor();
        await page.waitForTimeout(1500);
        await capture.shot("recording in the bar");
        await control(page, "Stop recording").click();
        await page.waitForTimeout(2000);
        await capture.shot("the stop was not confirmed: no clip to transcribe, the bar as it was, no words");
      },
    },
    {
      id: "dictation-denied",
      title: "Dictation in Messages with the microphone refused",
      stories: ['spec/app/voice/index.md, "Story: Dictate into a field"', 'spec/app/voice/dictation.md, "Story: Dictate instead of typing"'],
      phone: (world) => {
        world.voice.permission = "prompt";
        world.voice.grantOnRequest = false;
      },
      async run(capture) {
        const { page } = capture;
        await mayasTexts(capture);
        await control(page, /^Dictate a text to/).click();
        await page.waitForTimeout(2000);
        await capture.shot("refused: the bar as it was, no words");
      },
    },
    {
      id: "dictation-while-talking",
      title: "While Talk has the microphone nothing dictates, and a recording keeps Talk away",
      stories: ['spec/app/voice/index.md, "Story: Dictate into a field"'],
      async run(capture) {
        const { page } = capture;
        await mayasTexts(capture);
        await capture.shot("a conversation's bar: Dictate, no Talk");
        await control(page, "Open Alpha").click();
        await page.waitForTimeout(1500);
        await talking(capture);
        await capture.shot("Talk in Messages: its controls, no Dictate");
        await control(page, "Stop voice conversation").click();
        await page.waitForTimeout(1500);
        await capture.press("back");
        await page.waitForTimeout(1200);
        await control(page, /^Dictate a text to/).click();
        await control(page, "Stop recording").waitFor();
        await page.waitForTimeout(800);
        await capture.shot("recording in Messages: no Talk offered");
      },
    },
    {
      id: "go-where",
      title: "Talk stays on when Alpha opens a screen and I go Home",
      stories: ['spec/app/voice/index.md, "Story: Go where the conversation takes me"'],
      async run(capture) {
        const { page, world } = capture;
        await talkOnPhone(capture);
        await sameTalk(capture, "start");
        world.ask.nextActions = shown("calendar");
        await turn(capture, "Open my calendar", "Opening Calendar.");
        await page.waitForTimeout(2500);
        await sameTalk(capture, "turn");
        await capture.shot("Calendar opened by the conversation, Talk still on");
        await capture.press("home");
        await page.waitForTimeout(2000);
        await sameTalk(capture, "move");
        await capture.shot("Home by my own button, Talk still on");
      },
    },
    {
      id: "speech-route",
      title: "Where my speech goes, in Settings",
      stories: [
        'spec/app/voice/index.md, "Story: Choose where my speech goes"',
        'spec/app/voice/route.md, "Story: Choose where speech is processed"',
      ],
      async run(capture) {
        const { page } = capture;
        await capture.open("Settings");
        await control(page, "Privacy").click();
        await page.getByText("Talk uses Alpha Cloud. Dictation stays on this phone.", { exact: true }).waitFor();
        await capture.shot("Privacy distinguishes Cloud Talk from local dictation");
      },
    },
    {
      id: "speech-route-signed-out",
      title: "Signed out in a browser: speech stays in this app",
      device: "browser",
      stories: [
        'spec/app/voice/index.md, "Story: Choose where my speech goes"',
        'spec/app/voice/route.md, "Story: Choose where speech is processed"',
      ],
      world(world) {
        world.signedIn = false;
      },
      async run(capture) {
        const { page } = capture;
        await capture.open("Settings");
        await control(page, "Privacy").click();
        await page.waitForTimeout(1500);
        await capture.shot("signed out: Privacy says speech stays in this app");
      },
    },
    {
      id: "dictation",
      title: "Dictate a text in Messages: record, review, use",
      stories: [
        'spec/app/voice/dictation.md, "Story: Dictate instead of typing"',
        'spec/app/voice/index.md, "Story: Dictate into a field"',
      ],
      async run(capture) {
        const { page } = capture;
        await tile(page, "Messages");
        await page.waitForTimeout(1500);
        await page.getByRole("button", { name: /Maya Chen/ }).first().click();
        await page.waitForTimeout(1500);
        await capture.shot("a conversation in Messages with Dictate");
        await control(page, /^Dictate a text to/).click();
        await control(page, "Stop recording").waitFor();
        await page.waitForTimeout(1000);
        await capture.shot("Dictate started recording in the bar");
        await control(page, "Stop recording").click();
        await page.waitForTimeout(2000);
        await capture.shot("the transcript put in the draft");
      },
    },
    {
      id: "dictation-failed",
      title: "Dictation that could not be transcribed: kept, retried, discarded",
      stories: ['spec/app/voice/dictation.md, "Story: Dictate instead of typing"'],
      phone: (world) => {
        world.voice.transcriptionFailures = 2;
      },
      async run(capture) {
        const { page } = capture;
        await mayasTexts(capture);
        await control(page, /^Dictate a text to/).click();
        await control(page, "Stop recording").click();
        await page.waitForTimeout(2000);
        await capture.shot("a clip that could not be transcribed is kept");
        await control(page, "Try transcription again").click();
        await page.waitForTimeout(2000);
        await capture.shot("retried: recognition failed again, the clip still kept");
        await capture.onPhone((phone) => {
          phone.voice.transcriptionGate = () => new Promise<void>((resolve) => { (globalThis as { transcribed?: () => void }).transcribed = resolve; });
        });
        await control(page, "Try transcription again").click();
        await page.waitForTimeout(800);
        await capture.shot("retried once more: transcribing the kept clip");
        await capture.onPhone((phone) => {
          delete phone.voice.transcriptionGate;
          (globalThis as { transcribed?: () => void }).transcribed?.();
        });
        await page.waitForTimeout(1500);
        await capture.shot("recognized: the transcript in the draft");
        await capture.onPhone((phone) => { phone.voice.transcriptionFailures = 1; });
        await control(page, /^Dictate a text to/).click();
        await control(page, "Stop recording").click();
        await page.waitForTimeout(2000);
        await capture.shot("a second clip that could not be transcribed, Discard offered");
        await control(page, "Discard transcription").click();
        await page.waitForTimeout(1500);
        await capture.shot("a failed clip discarded: the bar as it was");
      },
    },
    {
      id: "listener",
      title: "See and control the always-on listener: listening, its settings, pausing",
      stories: ['spec/app/voice/listener.md, "Story: See and control the listener"'],
      phone: listens,
      async run(capture) {
        const { page } = capture;
        await capture.onPhone((phone) => {
          Object.assign(phone.settings.listener as object, { pauseReply: new Promise<never>(() => undefined), openSettings: false });
        });
        await privacy(capture);
        await capture.shot("Privacy shows the listener listening");
        await control(page, "Listening settings").click();
        await page.waitForTimeout(1500);
        await capture.shot("Listening settings asked of Android");
        await control(page, "Pause listening").click();
        await page.waitForTimeout(2500);
        await capture.shot("Pause unanswered: Listening shown saving, the earlier warning still up");
        await shows(page, "Stop unconfirmed");
        await control(page, /Microphone may be on/).waitFor();
        await control(page, "Turn off listening").waitFor();
        await capture.shot("the pause was never confirmed: the microphone may be on, Turn off listening offered");
        await capture.press("back");
        await page.waitForTimeout(1500);
        await capture.shot("Settings' first page warns that the microphone may be on");
        await control(page, /Microphone may be on/).click();
        await page.waitForTimeout(1500);
        await capture.shot("the warning opened Android's settings");
        await control(page, "Privacy").click();
        await page.waitForTimeout(1500);
        await control(page, "Turn off listening").click();
        await control(page, /Microphone may be on/).waitFor({ state: "hidden" });
        await control(page, /^Listening/, "switch").waitFor();
        await capture.shot("a later turn-off was confirmed: Off, the warning gone");
      },
    },
    {
      id: "listener-answers",
      title: "The listener paused, resumed in its own screen, turned off, and a turn-off Android could not confirm",
      stories: ['spec/app/voice/listener.md, "Story: See and control the listener"'],
      phone: listens,
      async run(capture) {
        const { page } = capture;
        await privacy(capture);
        await control(page, "Pause listening").click();
        await page.waitForTimeout(2000);
        await capture.shot("the pause confirmed: Paused");
        await control(page, "Listening settings").click();
        await page.waitForTimeout(1500);
        await capture.shot("its own screen opened to resume it: what Alpha shows does not change");
        await control(page, /^Listening/, "switch").click();
        await page.waitForTimeout(2000);
        await capture.shot("turned off from Alpha: Off");
        await control(page, /^Listening/, "switch").click();
        await page.waitForTimeout(1500);
        await capture.shot("the switch's on position asks Android for its own screen, still Off");
        await capture.onPhone((phone) => {
          const listener = phone.settings.listener as unknown as { status: unknown; turnOffReply?: Promise<unknown> };
          listener.status = { available: true, state: "LISTENING", label: "Listening", consented: true, listening: true, microphoneOpen: true };
          listener.turnOffReply = Promise.reject(new Error("Listener stopped answering"));
          listener.turnOffReply.catch(() => undefined);
        });
        await capture.press("back");
        await page.waitForTimeout(1000);
        await control(page, "Privacy").click();
        await page.waitForTimeout(1500);
        await control(page, /^Listening/, "switch").click();
        await page.waitForTimeout(2000);
        await capture.shot("a turn-off that failed: the microphone may be on");
      },
    },
    {
      id: "listener-opening",
      title: "Listening settings asked for and not answered yet",
      stories: ['spec/app/voice/listener.md, "Story: See and control the listener"'],
      phone: listens,
      async run(capture) {
        const { page } = capture;
        await privacy(capture);
        await native(capture, "ElizaSense", "openSettings");
        await control(page, "Listening settings").click();
        await page.waitForTimeout(1000);
        await capture.shot("Listening settings being opened: its row turns a spinner");
      },
    },
    {
      id: "listener-unknown",
      title: "The listener not read yet, and one holding the microphone without its indicator",
      stories: ['spec/app/voice/listener.md, "Story: See and control the listener"'],
      phone: listens,
      async run(capture) {
        const { page } = capture;
        await capture.onPhone((phone) => {
          const listener = phone.settings.listener as unknown as { status: unknown };
          listener.status = new Promise(() => undefined);
        });
        await capture.open("Settings");
        await control(page, "Privacy").click();
        await page.waitForTimeout(1200);
        await capture.shot("the listener's status not read yet: Checking");
        await page.waitForTimeout(5000);
        await capture.shot("no answer in time: Unavailable");
        await capture.press("back");
        await page.waitForTimeout(800);
        await capture.onPhone((phone) => {
          const listener = phone.settings.listener as unknown as { status: unknown };
          listener.status = { available: true, state: "INDICATOR_UNAVAILABLE", label: "Waiting", consented: true, listening: false, microphoneOpen: true };
        });
        await control(page, "Privacy").click();
        await page.waitForTimeout(1500);
        await capture.shot("it holds the microphone with no fresh indicator: the microphone may be on");
      },
    },
    {
      id: "listener-absent",
      title: "Stock Android, with no listener",
      stories: ['spec/app/voice/listener.md, "Story: See and control the listener"'],
      phone: (world) => { (world as { image: boolean }).image = false; },
      async run(capture) {
        await privacy(capture);
        await capture.shot("Privacy on stock Android shows no listener");
      },
    },
    ...([
      ["paused", "PAUSED_USER", "Paused", false],
      ["off", "OFF", "Off", false],
      ["waiting", "WAITING_FOR_UNLOCK", "Starts after you unlock", false],
      ["indicator-lost", "STOPPED_INDICATOR_LOST", "Stopped", false],
      ["unavailable", "OFF", "Unavailable", true],
    ] as const).map(([id, state, label, gone]): Flow => ({
      id: `listener-${id}`,
      title: `The listener ${label.toLowerCase()}`,
      stories: ['spec/app/voice/listener.md, "Story: See and control the listener"'],
      phone: listens,
      async run(capture) {
        const { page } = capture;
        await capture.onPhone((world, status) => {
          (world.settings.listener as unknown as { status: unknown }).status = status;
        }, { available: !gone, state, label, consented: state !== "OFF", listening: false, microphoneOpen: false });
        await privacy(capture);
        await capture.shot(`Privacy shows the listener ${label.toLowerCase()}`);
        const dismiss = control(page, "Dismiss indicator warning");
        if (await dismiss.isVisible()) {
          await dismiss.click();
          await page.waitForTimeout(1000);
          await capture.shot("the indicator warning acknowledged");
        }
      },
    })),
    {
      id: "read-aloud",
      title: "Listen to a message read aloud, another replacing it, stopped",
      stories: ['spec/app/voice/output.md, "Story: Listen to a message, a note or a page"'],
      phone: (world) => {
        world.voice.playbackHold = () => new Promise<void>(() => undefined);
      },
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await readMessage(page, "Read me something short");
        await page.waitForTimeout(1500);
        await capture.shot("the message being read aloud");
        await readMessage(page, "And another one");
        await page.waitForTimeout(1500);
        await capture.shot("another message read aloud in its place");
        await control(page, "Stop reading", "menuitem").click();
        await page.waitForTimeout(1200);
        await capture.shot("reading stopped: Talk offered again");
      },
    },
    {
      id: "read-aloud-fails",
      title: "A reading the phone cannot prepare",
      stories: ['spec/app/voice/output.md, "Story: Listen to a message, a note or a page"'],
      phone: (world) => {
        world.voice.synthesisGate = () => Promise.reject(new Error("Speech engine unavailable"));
      },
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await readMessage(page, "Read me something short");
        await page.waitForTimeout(2500);
        await capture.shot("the reading failed: nothing plays and nothing says so");
      },
    },
    {
      id: "read-page",
      title: "Listen to a web page read aloud",
      stories: ['spec/app/voice/output.md, "Story: Listen to a message, a note or a page"', 'spec/app/browser/reading.md, "Story: Hear the page read aloud"'],
      phone: (world) => {
        world.browser.reviewReading = () => Promise.resolve({ readingToken: "on-device-review" });
        world.voice.holdPagePlayback = true;
      },
      async run(capture) {
        const { page } = capture;
        await capture.open("Browser");
        await page.getByRole("button", { name: /^Edit address|^Search or type address/ }).first().click();
        await page.getByLabel("Address", { exact: true }).fill("news.example/on-device-agents");
        await page.getByLabel("Address", { exact: true }).press("Enter");
        await pageLoaded(page);
        const readsAloud = async () => {
          await page.getByRole("button", { name: "Menu", exact: true }).first().click();
          await page.getByRole("dialog", { name: "Browser menu" }).getByRole("button", { name: "Read aloud", exact: true }).click();
          await page.waitForTimeout(1500);
          await capture.onPhone(({ voice }) => {
            if (!voice.spokenPages.length || !voice.sounding.size) throw new Error("The reviewed page is not playing");
          });
        };
        await readsAloud();
        await capture.shot("Read aloud chosen on a page: no player shown, Talk withheld while it reads");
        await page.waitForTimeout(3000);
        await capture.shot("still reading: Talk still withheld");
        await capture.press("home");
        await control(page, "Talk").waitFor();
        await capture.shot("leaving the page stopped it: Talk offered on Home");
        await capture.open("Browser");
        await pageLoaded(page);
        await page.waitForTimeout(1500);
        await capture.shot("back on the page: it is not read, Talk offered");
        await readsAloud();
        await page.getByRole("button", { name: "Menu", exact: true }).first().click();
        await capture.onPhone(({ voice }) => {
          if (voice.spokenPages.length !== 2) throw new Error("Reopening the page did not require another reading");
        });
        await control(page, "Talk").waitFor();
        await capture.shot("the menu opened over the reading ended it: Talk is back");
      },
    },
    {
      id: "read-lost",
      title: "A reading stopped by closing the chat",
      stories: ['spec/app/voice/output.md, "Story: Listen to a message, a note or a page"'],
      async run(capture) {
        const { page } = capture;
        const reads = async () => {
          await actionsOf(page, "You said: Read me something short");
          await control(page, "Read aloud", "menuitem").click();
          await page.waitForTimeout(1500);
        };
        await openChat(page);
        await send(page, "Read me something short");
        await shows(page, "You said: Read me something short");
        await holdSpeech(capture, true);
        await reads();
        await capture.shot("being prepared: the message marked as read aloud");
        await capture.press("back");
        await page.getByRole("menu", { name: "Message actions" }).waitFor({ state: "hidden" });
        const minimize = control(page, "Minimize chat");
        if (await minimize.isVisible()) await minimize.click();
        await control(page, "Open conversation").waitFor();
        await holdSpeech(capture, false);
        await openChat(page);
        await actionsOf(page, "You said: Read me something short");
        await control(page, "Read aloud", "menuitem").waitFor();
        await capture.onPhone(({ voice }) => {
          if (voice.played.length) throw new Error("A late reading played after chat closed");
        });
        await capture.shot("the chat closed and opened again: nothing is read");
      },
    },
    {
      id: "read-unavailable",
      title: "No speech on the phone to read with",
      stories: ['spec/app/voice/output.md, "Story: Listen to a message, a note or a page"'],
      device: "browser",
      async run(capture) {
        const { page } = capture;
        await openChat(page);
        await send(page, "Read me something short");
        await shows(page, "You said: Read me something short");
        await actionsOf(page, "You said: Read me something short");
        await page.waitForTimeout(800);
        await capture.shot("the message's menu offers no Read aloud");
      },
    },
  ],
};
