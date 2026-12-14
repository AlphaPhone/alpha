import type { Page } from "playwright";
import { voicemailTone } from "../../fakes/phone.ts";
import type { AreaFlows, Capture, Json, PhoneWorld } from "../flow.ts";
import { accountPerUser, awayAndBack, keepSecrets, launch, standalone } from "../steps.ts";

/** A call as Telecom reports it to the capture: connected `ago` milliseconds before the report, or not yet. */
export type Live = { id: string; state: "dialing" | "ringing" | "active" | "held"; ago: number | null };

const recents = 'spec/app/phone/index.md, "Story: See my recent calls"' as const;
const access = 'spec/app/phone/index.md, "Story: Give Alpha the call log"' as const;
const typing = 'spec/app/phone/index.md, "Story: Type a number"' as const;
const calling = 'spec/app/phone/index.md, "Story: Call a number"' as const;
const live = 'spec/app/phone/index.md, "Story: Know when a call is live"' as const;
const missedHome = 'spec/app/phone/index.md, "Story: See missed calls on Home"' as const;
const voicemail = 'spec/app/phone/voicemail.md, "Story: See my voicemail"' as const;
const listen = 'spec/app/phone/voicemail.md, "Story: Listen to a voicemail"' as const;
const said = 'spec/app/phone/voicemail.md, "Story: Read what was said"' as const;
const answer = 'spec/app/phone/voicemail.md, "Story: Answer a voicemail"' as const;
const remove = 'spec/app/phone/voicemail.md, "Story: Delete a voicemail"' as const;
const strip = 'spec/app/phone/call.md, "Story: See my live call over every view"' as const;
const bar = 'spec/app/phone/comms.md, "Story: Address the person or Alpha from one bar"' as const;
const stage = 'spec/app/phone/comms.md, "Story: See what Alpha is acting on"' as const;
const end = 'spec/app/phone/comms.md, "Story: Never lose End"' as const;
const ring = 'spec/app/phone/comms.md, "Story: Answer or decline a call while I talk to Alpha"' as const;
const brief = 'spec/app/phone/comms.md, "Story: Hear what Alpha knows when I open it"' as const;
const keep = 'spec/app/phone/comms.md, "Story: Keep what I was asking Alpha"' as const;
const details = 'spec/app/phone/details.md, "Story: See my SIM, carrier and number on the image"' as const;
const roles = 'spec/app/phone/details.md, "Story: Keep Alpha as my phone and SMS app"' as const;

/** Phone opened from its tile on Home, once its tabs are drawn. */
async function openPhone({ page }: Capture) {
  await launch(page, "Phone");
  await page.getByRole("tablist", { name: "Phone" }).waitFor();
}

const tab = (page: Page, name: string) => page.getByRole("tab", { name }).click();

async function voicemails(capture: Capture) {
  await openPhone(capture);
  await tab(capture.page, "Voicemail");
}

async function voicemailsListed(capture: Capture) {
  await voicemails(capture);
  await capture.page.getByRole("button", { name: /^Voicemail from Maya Chen/ }).waitFor();
}

async function voicemailOpened(capture: Capture, name: string) {
  await voicemails(capture);
  await openVoicemail(capture.page, name);
}

async function voicemailShows(capture: Capture, name: string, text: string, label: string) {
  await voicemailOpened(capture, name);
  await capture.page.getByText(text).waitFor();
  await capture.shot(label);
}

/** Each key of `digits` pressed on the keypad. */
async function dial(page: Page, digits: string) {
  const pad = page.getByRole("group", { name: "Keypad" });
  for (const key of digits) await pad.getByRole("button", { name: key, exact: true }).click();
}

/** Telecom's report of `calls`, pushed as the in-call service does, with whether the live one may be an emergency call. */
export const report = (capture: Capture, calls: readonly Live[], emergency: boolean | null = false) =>
  capture.onPhone((world, argument) => {
    const told = argument as { calls: { id: string; state: "dialing" | "ringing" | "active" | "held"; ago: number | null }[]; emergency: boolean | null };
    world.telephony.live = told.calls.map((one) => ({ id: one.id, state: one.state, connectedAt: one.ago === null ? null : Date.now() - one.ago }));
    world.telephony.emergency = told.emergency;
    world.telephony.report();
  }, { calls: [...calls], emergency });

export const onCall: Live = { id: "c1", state: "active", ago: 83_000 };

/** The conversation with Alpha opened from the bar. */
async function ask(page: Page) {
  await page.getByRole("button", { name: "Open Alpha" }).click();
  await page.getByRole("textbox", { name: "Ask Alpha" }).waitFor();
}

/** `name` opened from Home in `app`, a conversation of Messages or a contact's card, with Alpha closed over it. */
async function opened(capture: Capture, app: "Messages" | "Contacts", name: string) {
  const { page } = capture;
  const minimize = page.getByRole("button", { name: "Minimize chat", exact: true });
  if (await minimize.isVisible()) {
    await minimize.click();
    await minimize.waitFor({ state: "hidden" });
  }
  await capture.press("home");
  await page.locator("[data-alpha-home-layer]:not([inert])").first().waitFor();
  await launch(page, app);
  const row = (app === "Messages" ? page.getByRole("list", { name: "Conversations" }) : page.locator("body")).getByRole("button", { name, exact: true }).first();
  if (!(await row.waitFor({ timeout: 8_000 }).then(() => true, () => false))) {
    await capture.press("back");
    await row.waitFor();
  }
  await row.click();
  await page.waitForTimeout(1200);
}

/** Alpha opened over `name` in `app`. */
async function askOver(capture: Capture, app: "Messages" | "Contacts", name: string) {
  await opened(capture, app, name);
  await ask(capture.page);
}

/** The voicemail from `caller` opened from the list. */
const openVoicemail = (page: Page, caller: string) => page.getByRole("button", { name: new RegExp(`^Voicemail from ${caller}`) }).click();

/** The Phone card on Home's row of cards, brought into view by a finger's scroll and tapped. */
async function phoneCard(page: Page) {
  const row = page.getByRole("region", { name: "Your day" });
  const card = row.getByRole("button", { name: /^Phone,/ });
  const box = await row.boundingBox();
  if (box === null) throw new Error("Home draws no row of cards");
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  for (let step = 0; step < 10; step += 1) {
    const at = await card.boundingBox();
    if (at !== null && at.x >= 0 && at.x + at.width <= 390) break;
    await page.mouse.wheel(300, 0);
    await page.waitForTimeout(300);
  }
  return card;
}

/** Settings → General → Phone. */
async function phoneDetails({ page }: Capture) {
  await launch(page, "Settings");
  await page.getByRole("button", { name: "General", exact: true }).click();
  await page.getByRole("button", { name: "Phone", exact: true }).click();
  await page.getByRole("region", { name: "Phone details" }).or(page.getByLabel("Phone details")).first().waitFor();
}

/** A plugin method's answer written by a flow: given the call's options, the fake phone's own answer and its world. */
export type Answer = (options: Record<string, unknown>, fake: () => Promise<unknown>, world: PhoneWorld) => Promise<unknown>;

function rewire() {
  type AnswerOverride = (options: unknown, fake: () => Promise<unknown>, world: unknown) => Promise<unknown>;
  const page = globalThis as unknown as {
    Capacitor: { nativePromise: (name: string, method: string, options: unknown) => Promise<unknown> };
    alphaCapture: { world: unknown };
    alphaNative?: { answers: Record<string, AnswerOverride> };
  };
  if (page.alphaNative !== undefined) return;
  const native = { answers: {} as Record<string, AnswerOverride> };
  page.alphaNative = native;
  const promise = page.Capacitor.nativePromise;
  page.Capacitor.nativePromise = (name, method, options) => {
    const own = native.answers[`${name}.${method}`];
    const fake = () => promise(name, method, options);
    return own === undefined ? fake() : own(options ?? {}, fake, page.alphaCapture.world);
  };
}

/** `method` of a plugin of the fake phone (`"ElizaTelephony.dial"`) answered by `reply` from now on, in the page. */
export async function respond(capture: Capture, method: string, reply: Answer) {
  await capture.onPhone(rewire);
  await capture.page.evaluate(`globalThis.alphaNative.answers[${JSON.stringify(method)}] = ${reply.toString()};`);
}

/** Check the sibling request at the phone boundary. Opening the task is distinct from the receiving editor's receipt. */
export async function addressText(capture: Capture, from: "Phone" | "Contacts", to: string) {
  await capture.onPhone(({ launcher }) => { launcher.standalone = true; });
  await respond(capture, "AlphaDevice.launchSiblingApp", async (options, fake) => {
    if (options.targetPackage !== "Messages" || options.uri !== "alpha://messages/compose" || typeof options.extrasJson !== "string"
      || JSON.stringify(options.extras) !== options.extrasJson) throw new Error("Wrong message handoff");
    const destination = JSON.parse(options.extrasJson) as Record<string, unknown>;
    if (destination.view !== "Messages" || destination.action !== "compose" || Object.keys(destination).length !== 4
      || (destination.from !== "Contacts" && destination.from !== "Phone") || typeof destination.to !== "string") {
      throw new Error("The address handoff includes an unexpected field");
    }
    const result = await fake();
    const host = globalThis as unknown as { addressed?: { from: string; to: string } };
    host.addressed = { from: destination.from, to: destination.to };
    return result;
  });
  await capture.page.getByRole("button", { name: from === "Phone" ? "Message" : `Message ${to}`, exact: true }).click();
  await capture.page.waitForFunction(({ from, to }) => {
    const host = globalThis as unknown as { addressed?: { from: string; to: string } };
    return host.addressed?.from === from && host.addressed.to === to;
  }, { from, to });
  await capture.onPhone(({ launcher, telephony }) => {
    if (launcher.siblings.length !== 1 || launcher.siblings[0] !== "Messages" || launcher.finishedTasks || telephony.sent.length) {
      throw new Error("Addressing one message must leave the source open without sending");
    }
  });
}

/** The answer a flow's `respond` held back, given now. */
const release = (page: Page) => page.evaluate(() => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease(); });

const tone: Answer = voicemailTone;

/** The phone's lines as Android reports them in `phoneInfo`, with whether Alpha may read phone state and the device's identifiers. */
type Lines = { phoneState: "granted" | "prompt" | "denied"; identifiers: boolean; lines: Record<string, Json>[] };

/** One line of the phone, as `phoneInfo` reports it, with `over` changed. */
const line = (over: Record<string, Json>): Record<string, Json> => ({
  subscriptionId: 1, slot: 0, displayName: "Carrier", carrierName: "Carrier", number: "+14155550199", countryIso: "us", networkType: "5g",
  roaming: false, signalLevel: 3, embedded: false, iccid: null, imei: null, ...over,
});

/** The phone's state access and lines answered from `globalThis.alphaLines`, which a flow sets before each visit to Settings → Phone. */
export async function lines(capture: Capture, shown: Lines) {
  await capture.page.evaluate((given: string) => { (globalThis as unknown as { alphaLines: unknown }).alphaLines = JSON.parse(given); }, JSON.stringify(shown));
  await respond(capture, "ElizaTelephony.status", (_options, fake) => fake().then((status) => {
    const held = (globalThis as unknown as { alphaLines: { phoneState: string } }).alphaLines;
    const read = status as { permissions: Record<string, string> };
    const granted = held.phoneState === "granted";
    return { ...read, permissions: { ...read.permissions, phoneState: held.phoneState }, ...(granted ? {} : { sendMode: "handoff", mmsSend: false, subscriptions: null, defaultSmsSubscriptionId: null }) };
  }));
  await respond(capture, "ElizaTelephony.requestAccess", (options, fake) => {
    const held = (globalThis as unknown as { alphaLines: { phoneState: string } }).alphaLines;
    if (options.access === "phoneState" && held.phoneState === "prompt") held.phoneState = "granted";
    return fake();
  });
  await respond(capture, "ElizaTelephony.phoneInfo", () => {
    const held = (globalThis as unknown as { alphaLines: { phoneState: string; identifiers: boolean; lines: Record<string, unknown>[] } }).alphaLines;
    const granted = held.phoneState === "granted";
    return Promise.resolve({ access: { phoneState: granted, phoneNumbers: granted, deviceIdentifiers: granted && held.identifiers }, lines: granted ? held.lines : [] });
  });
}

export const phone: AreaFlows = {
  area: "phone",
  flows: [
    {
      id: "recents",
      title: "Recent calls, searched",
      stories: [recents],
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await page.getByRole("group", { name: "Recent calls" }).waitFor();
        await shot("recent calls, missed ones in red");
        if (standalone(page, "Phone")) {
          const maya = page.getByRole("group", { name: "Recent calls" }).getByRole("button", { name: /Maya Chen/ });
          await maya.waitFor();
          await tab(page, "Keypad");
          await page.getByRole("group", { name: "Keypad" }).waitFor();
          await tab(page, "Recents");
          await maya.waitFor();
          await shot("Calls retained after returning to Recents");
          return;
        }
        const field = page.getByRole("textbox", { name: "Call or ask" });
        await field.fill("Maya");
        await shot("searching the log for Maya");
        await field.fill("415");
        await shot("searching the log by digits");
        await field.fill("Zed");
        await shot("no matching calls");
        await field.fill("");
        await shot("search cleared, every call again");
      },
    },
    {
      id: "recents-empty",
      title: "No recent calls",
      stories: [recents],
      phone: (world) => {
        world.telephony.calls = [];
      },
      async run(capture) {
        await openPhone(capture);
        await capture.page.getByText("No recent calls").waitFor();
        await capture.shot("no recent calls");
      },
    },
    {
      id: "recents-failed",
      title: "The call log could not be read, then Retry",
      stories: [recents],
      phone: (world) => {
        Object.assign(globalThis, { alphaCaptureCalls: world.telephony.calls });
        world.telephony.calls = null as never;
      },
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await page.getByText("Couldn’t load").waitFor();
        await shot("call history couldn't load, Retry offered");
        await capture.onPhone((world) => { world.telephony.calls = (globalThis as unknown as { alphaCaptureCalls: typeof world.telephony.calls }).alphaCaptureCalls; });
        await page.getByRole("button", { name: "Retry call history" }).click();
        await page.getByRole("group", { name: "Recent calls" }).waitFor();
        await shot("after Retry, the calls");
      },
    },
    {
      id: "call-log-access",
      title: "Give Alpha the call log",
      stories: [access, recents],
      phone: (world) => {
        world.telephony.callLog = "denied";
      },
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await page.getByRole("button", { name: "Allow", exact: true }).waitFor();
        await shot("call log off, Allow offered");
        await page.getByRole("button", { name: "Allow", exact: true }).click();
        await page.getByRole("group", { name: "Recent calls" }).waitFor();
        await shot("access given, the calls read");
        await capture.onPhone((world) => { world.telephony.callLog = "denied"; });
        await tab(page, "Keypad");
        await tab(page, "Recents");
        await page.getByRole("button", { name: "Open Settings" }).waitFor();
        await shot("access taken away in Android: the calls forgotten, Open Settings offered");
      },
    },
    {
      id: "call-log-refused",
      title: "Call log refused: Alpha sends me to Settings",
      stories: [access],
      phone: (world) => {
        Object.defineProperty(world.telephony, "callLog", { get: () => "denied", set: () => {}, configurable: true });
      },
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await page.getByRole("button", { name: "Allow", exact: true }).click();
        await page.getByRole("button", { name: "Open Settings" }).waitFor();
        await shot("Android refused, Open Settings offered");
        await page.getByRole("button", { name: "Open Settings" }).click();
        await shot("Open Settings handed to Android: Recents unchanged until access returns");
      },
    },
    {
      id: "missed-on-home",
      requiresLauncher: "Opens the missed call and voicemail cards on Home.",
      title: "Missed calls on Home, then unheard voicemail",
      stories: [missedHome, recents, voicemail],
      async run(capture) {
        const { page, shot, press } = capture;
        const card = await phoneCard(page);
        await shot("Home's card for missed calls");
        await card.click();
        await page.getByRole("button", { name: "Show all calls" }).waitFor();
        await shot("Recents with the missed calls");
        await page.getByRole("button", { name: "Show all calls" }).click();
        await page.getByRole("group", { name: "Recent calls" }).waitFor();
        await shot("all calls again");
        await press("home");
        await capture.onPhone((world) => { world.telephony.calls = world.telephony.calls.filter((one) => one.type !== "missed"); });
        const after = await phoneCard(page);
        await shot("Home's card once the missed calls were seen");
        await after.click();
        await page.getByRole("button", { name: /^Voicemail from/ }).first().waitFor();
        await shot("the card opens the unheard voicemail");
      },
    },
    {
      id: "keypad",
      title: "Type a number, see the contact, take a digit back",
      stories: [typing, calling],
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await tab(page, "Keypad");
        await page.getByRole("group", { name: "Keypad" }).waitFor();
        await shot("blank keypad");
        await dial(page, "4");
        await shot("a partial number, Call off");
        await dial(page, "155550132");
        await page.getByRole("button", { name: "Call Maya Chen" }).waitFor();
        await shot("the number matches Maya Chen");
        await page.getByRole("button", { name: "Delete digit" }).click();
        await shot("a digit taken back, Maya still matches the prefix");
        await dial(page, "2");
        await page.getByRole("button", { name: "Call", exact: true }).click();
        await shot("Call placed through Telecom, keypad cleared");
        await report(capture, [{ id: "c1", state: "dialing", ago: null }]);
        await page.getByRole("button", { name: /^Return to call, Calling/ }).waitFor();
        await shot("Calling… over the keypad");
      },
    },
    {
      id: "keypad-contact",
      title: "Call the contact the keypad found",
      stories: [typing, calling],
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await tab(page, "Keypad");
        await dial(page, "41555501");
        await page.getByRole("button", { name: "Call Maya Chen" }).or(page.getByRole("button", { name: /^Call / }).nth(0)).first().waitFor();
        await shot("a few digits, the contact they match");
        await page.getByRole("button", { name: /^Call (?!$)/ }).first().click();
        await shot("the contact's full number handed over");
      },
    },
    {
      id: "call-recent",
      title: "Call back from Recents",
      stories: [calling, live, strip],
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await page.getByRole("button", { name: "Call Jordan Park" }).click();
        await shot("Jordan's number handed to Telecom");
        await report(capture, [{ id: "c1", state: "dialing", ago: null }]);
        await page.getByRole("button", { name: /^Return to call, Calling/ }).waitFor();
        await shot("Calling…");
        await report(capture, [{ id: "c1", state: "active", ago: 4_000 }]);
        await page.getByRole("button", { name: /^Return to call, On call/ }).waitFor();
        await shot("on call, the clock counting");
      },
    },
    {
      id: "call-no-role",
      title: "Without the phone role, the dial screen opens",
      stories: [calling],
      phone: (world) => {
        world.telephony.dialer = false;
      },
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await tab(page, "Keypad");
        await dial(page, "2125550187");
        await shot("a number typed, Alpha is not the phone app");
        await page.getByRole("button", { name: "Call", exact: true }).click();
        await shot("handed to the dial screen");
      },
    },
    {
      id: "call-no-service",
      title: "No service: only emergency numbers",
      stories: [calling, typing],
      phone: (world) => {
        world.telephony.mobileService = false;
      },
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await tab(page, "Keypad");
        await dial(page, "2125550187");
        await page.getByText("Emergency calls only").waitFor();
        await shot("an ordinary number with no service");
        for (let key = 0; key < 10; key += 1) await page.getByRole("button", { name: "Delete digit" }).click();
        await dial(page, "911");
        await shot("911 with no service, Call offered");
        await page.getByRole("button", { name: "Call", exact: true }).click();
        await shot("911 handed to the dial screen");
      },
    },
    {
      id: "call-unsure",
      title: "Telecom never answered",
      stories: [calling],
      phone: (world) => {
        world.telephony.placed = null as never;
      },
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await page.getByRole("button", { name: "Call Jordan Park" }).click();
        await page.getByRole("note").filter({ hasText: "Call status unconfirmed" }).waitFor();
        await shot("Alpha cannot tell whether the call started");
      },
    },
    {
      id: "call-dial-failed",
      title: "The dial screen could not be opened",
      stories: [calling],
      phone: (world) => {
        world.telephony.dialer = false;
      },
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaTelephony.ownerDialScreen", () => Promise.resolve({ status: "failed", target: "dialer", handler: null, message: "No app can open the dialer." }));
        await openPhone(capture);
        await tab(page, "Keypad");
        await dial(page, "2125550187");
        await page.getByRole("button", { name: "Call", exact: true }).click();
        await page.getByText("Couldn’t open dialer").waitFor();
        await shot("Couldn't open the dialer, the number kept");
      },
    },
    {
      id: "voicemail",
      title: "Voicemail: list, listen, read what was said",
      stories: [voicemail, listen, said],
      async run(capture) {
        const { page, shot } = capture;
        await voicemailsListed(capture);
        await shot("voicemail list, the unheard one marked");
        await openVoicemail(page, "Maya Chen");
        await page.getByRole("region", { name: "Open voicemail" }).or(page.locator("[data-alpha-phone-voicemail-open]")).first().waitFor();
        await shot("Maya's voicemail open, the carrier's transcript");
        await page.getByRole("button", { name: "Play" }).click();
        await page.waitForTimeout(1500);
        await shot("Play tapped, marked heard");
        await openVoicemail(page, "Dad");
        await shot("another voicemail replaces it");
        await page.getByRole("button", { name: /^Voicemail from Dad/ }).click();
        await shot("closed, back to the list");
      },
    },
    {
      id: "voicemail-empty",
      title: "No voicemail",
      stories: [voicemail],
      phone: (world) => {
        world.telephony.voicemails = [];
      },
      async run(capture) {
        await openPhone(capture);
        await tab(capture.page, "Voicemail");
        await capture.page.waitForTimeout(1500);
        await capture.shot("an empty voicemail list");
      },
    },
    {
      id: "voicemail-failed",
      title: "Voicemail could not be read",
      stories: [voicemail],
      async run(capture) {
        const { page, shot } = capture;
        await voicemailsListed(capture);
        await capture.onPhone((world) => { world.telephony.voicemails = null as never; });
        await tab(page, "Recents");
        await tab(page, "Voicemail");
        await page.waitForTimeout(1500);
        await shot("the list read again and failed");
      },
    },
    {
      id: "voicemail-no-carrier",
      title: "No visual voicemail from the carrier",
      stories: [voicemail],
      phone: (world) => {
        world.telephony.carrier = "unconfigured";
      },
      async run(capture) {
        await openPhone(capture);
        await capture.page.getByRole("group", { name: "Recent calls" }).waitFor();
        await capture.shot("Phone without a Voicemail tab");
      },
    },
    {
      id: "voicemail-arrives",
      title: "A new voicemail arrives while the list is open",
      stories: [voicemail],
      async run(capture) {
        const { page, shot } = capture;
        await voicemailsListed(capture);
        await shot("three voicemails listed");
        await capture.onPhone((world) => {
          world.telephony.voicemails.unshift({ id: 14, number: "+16505550144", date: Date.now() - 30_000, heard: false, deleted: false, seconds: 12, transcript: "Hey, it's Priya. Lunch moved to 1:30, same place." });
        });
        await capture.onPhone((world) => { world.telephony.voicemailChanged(); });
        await page.getByRole("button", { name: /^Voicemail from Priya Nair/ }).waitFor();
        await shot("the carrier's notice: Priya's new voicemail on top, unheard");
      },
    },
    {
      id: "voicemail-playing",
      title: "Play and pause a voicemail",
      stories: [listen],
      phone: (world) => {
        world.telephony.voicemails = world.telephony.voicemails.map((one) => (one.id === 12 ? { ...one, seconds: 6 } : one));
      },
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaTelephony.voicemailAudio", tone);
        await voicemailOpened(capture, "Dad");
        await page.getByRole("button", { name: "Play" }).waitFor();
        await shot("Dad's voicemail ready, 0:00 of 0:06");
        await page.getByRole("button", { name: "Play" }).click();
        await page.getByRole("button", { name: "Pause" }).waitFor();
        await page.waitForTimeout(750);
        await capture.onPhone((world) => { world.telephony.voicemailChanged(); });
        await page.getByText(/^0:0[2-4] \/ 0:06$/).waitFor({ timeout: 60_000 });
        await shot("playing: Pause offered, the position moved on from the start");
        await page.getByRole("button", { name: "Pause" }).click();
        await page.getByRole("button", { name: "Play" }).waitFor();
        await page.waitForTimeout(2500);
        await shot("paused by me: the place held, not back at the start");
        await page.getByRole("button", { name: "Play" }).click();
        await page.getByRole("button", { name: "Pause" }).waitFor();
        await page.getByRole("button", { name: "Play" }).waitFor({ timeout: 60_000 });
        await shot("the audio reached its end: stopped, Play offered again");
        await page.getByRole("button", { name: "Play" }).click();
        await page.getByText(/^0:0[1-4] \/ 0:06$/).waitFor({ timeout: 60_000 });
        await shot("replayed from the start");
        await page.getByRole("button", { name: /^Voicemail from Maya Chen/ }).click();
        await page.getByRole("button", { name: "Play" }).waitFor();
        await page.waitForTimeout(800);
        await shot("another voicemail opened: the one that played stopped");
        await openVoicemail(page, "Maya Chen");
        await page.getByRole("region", { name: "Open voicemail" }).waitFor({ state: "detached" });
        await page.waitForTimeout(1500);
        await shot("the voicemail closed, back to the list");
      },
    },
    {
      id: "voicemail-transcript",
      title: "A voicemail with no carrier transcript",
      stories: [said, listen],
      phone: (world) => {
        world.telephony.voicemails = world.telephony.voicemails.map((one) => ({ ...one, transcript: undefined }));
      },
      async run(capture) {
        await voicemailShows(capture, "Maya Chen", "No words detected", "no carrier transcript, the phone's recognizer heard no words");
      },
    },
    {
      id: "voicemail-transcribed",
      title: "A transcript made on the phone, while it is made and once it is",
      stories: [said],
      phone: (world) => {
        world.telephony.voicemails = world.telephony.voicemails.map((one) => ({ ...one, transcript: undefined }));
        world.voice.voicemailTranscription = (id) => new Promise((done) => {
          (globalThis as unknown as { alphaHeard: () => void }).alphaHeard = () => done(id === "12" ? "Hi kiddo, just checking in. Mom wants to know if you're coming up for the weekend." : "Hey, it's Maya. Can we push the review to 3:30?");
        });
      },
      async run(capture) {
        const { page, shot } = capture;
        await voicemailOpened(capture, "Dad");
        await page.getByRole("status", { name: "Transcribing" }).waitFor();
        await shot("the phone transcribing, a bar where the words will be");
        await page.evaluate(() => { (globalThis as unknown as { alphaHeard: () => void }).alphaHeard(); });
        await page.getByText(/^Hi kiddo/).waitFor();
        await shot("what Dad said, transcribed on the phone");
      },
    },
    {
      id: "voicemail-no-recognizer",
      title: "No recognizer on this phone",
      stories: [said],
      phone: (world) => {
        world.voice.onDevice = false;
        world.telephony.voicemails = world.telephony.voicemails.map((one) => ({ ...one, transcript: undefined }));
      },
      async run(capture) {
        await voicemailShows(capture, "Maya Chen", "Transcript unavailable", "no carrier transcript and no recognizer: none available on this phone");
      },
    },
    {
      id: "voicemail-audio-failed",
      title: "Voicemail audio failed, then Try again",
      stories: [listen],
      async run(capture) {
        const { page, shot } = capture;
        await voicemailsListed(capture);
        await capture.onPhone((world) => { const one = world.telephony.voicemails.find((each) => each.id === 11); if (one) one.deleted = true; });
        await respond(capture, "ElizaTelephony.voicemailAudio", (_options, fake) => new Promise((done) => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease = () => done(fake()); }));
        await openVoicemail(page, "Maya Chen");
        await page.getByRole("status", { name: "Loading audio" }).waitFor();
        await shot("the audio on its way");
        await release(page);
        await respond(capture, "ElizaTelephony.voicemailAudio", (_options, fake) => fake());
        await page.getByRole("button", { name: "Try again" }).waitFor();
        await shot("audio failed, Try again");
        await capture.onPhone((world) => { const one = world.telephony.voicemails.find((each) => each.id === 11); if (one) one.deleted = false; });
        await page.getByRole("button", { name: "Try again" }).click();
        await page.getByRole("button", { name: "Play" }).waitFor();
        await shot("audio arrived");
      },
    },
    {
      id: "voicemail-during-call",
      title: "A call starts while a voicemail plays",
      stories: [listen, live],
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaTelephony.voicemailAudio", tone);
        await voicemailOpened(capture, "Maya Chen");
        await page.getByRole("button", { name: "Play" }).click();
        await page.getByText(/^0:0[1-5] \/ /).waitFor({ timeout: 60_000 });
        await shot("Maya's voicemail playing");
        await report(capture, [onCall]);
        await page.getByText("Paused during call").waitFor();
        await shot("the call paused it, Play waits");
        await report(capture, []);
        await page.getByText("Paused during call").waitFor({ state: "detached" });
        await page.getByRole("button", { name: /^Return to call/ }).or(page.getByText("Call ended")).first().waitFor({ state: "detached" });
        await page.waitForTimeout(800);
        await shot("the call over: paused at its place, Play offered");
        await page.getByRole("button", { name: "Play" }).click();
        await page.getByRole("button", { name: "Pause" }).waitFor();
        await page.waitForTimeout(1500);
        await shot("played on from its place");
      },
    },
    {
      id: "voicemail-answer",
      title: "Call back or message the caller",
      stories: [answer],
      async run(capture) {
        const { page, shot, press } = capture;
        await voicemailOpened(capture, "Dr. Patel");
        await shot("the office's voicemail open");
        await page.getByRole("button", { name: "Call back" }).click();
        await shot("Call back handed to Telecom, spent for this showing");
        if (standalone(page, "Phone")) {
          await addressText(capture, "Phone", "+12125550100");
          await page.getByRole("button", { name: "Message", exact: true }).waitFor();
          await shot("the office number handed to Messages with the voicemail still open");
          return;
        }
        await page.getByRole("button", { name: "Message" }).click();
        await page.waitForTimeout(1500);
        await shot("Message opens Messages with the number");
        await press("back");
        await shot("back from Messages");
      },
    },
    {
      id: "voicemail-delete",
      title: "Delete a voicemail, Keep first",
      stories: [remove],
      async run(capture) {
        const { page, shot } = capture;
        await voicemailOpened(capture, "Dad");
        await page.getByRole("button", { name: "Delete", exact: true }).click();
        await shot("asked first: Keep or Delete");
        await page.getByRole("button", { name: "Keep" }).click();
        await shot("kept, the question closed");
        await page.getByRole("button", { name: "Delete", exact: true }).click();
        await page.getByRole("group", { name: "Delete voicemail" }).getByRole("button", { name: "Delete", exact: true }).click();
        await shot("deleting");
        await page.waitForTimeout(2500);
        await shot("deleted, the list without it");
      },
    },
    {
      id: "voicemail-undo",
      title: "Undo a voicemail deletion",
      stories: [remove],
      phone: (world) => {
        world.telephony.holdVoicemailDeletion = true;
      },
      async run(capture) {
        const { page, shot } = capture;
        await voicemailOpened(capture, "Dad");
        await page.getByRole("button", { name: "Delete", exact: true }).click();
        await page.getByRole("group", { name: "Delete voicemail" }).getByRole("button", { name: "Delete", exact: true }).click();
        await page.getByRole("button", { name: "Undo" }).waitFor();
        await shot("deletion queued, Undo offered");
        await page.getByRole("button", { name: "Undo" }).click();
        await shot("after Undo");
        await page.waitForTimeout(2000);
        await shot("Undo settled");
      },
    },
    {
      id: "voicemail-delete-states",
      title: "Deleting, refused, keeping and an Undo Alpha could not confirm",
      stories: [remove],
      async run(capture) {
        const { page, shot } = capture;
        const confirm = async (caller: string) => {
          const opened = page.getByRole("region", { name: "Open voicemail" }).getByRole("button", { name: new RegExp(`^Voicemail from ${caller}`) });
          if ((await opened.count()) === 0) await openVoicemail(page, caller);
          await page.getByRole("button", { name: "Delete", exact: true }).click();
          await page.getByRole("group", { name: "Delete voicemail" }).getByRole("button", { name: "Delete", exact: true }).click();
        };
        await respond(capture, "ElizaTelephony.deleteVoicemail", (_options, fake) => new Promise((done) => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease = () => done(fake()); }));
        await voicemails(capture);
        await confirm("Dr. Patel");
        await page.getByText("Deleting…").waitFor();
        await shot("Deleting voicemail… while Android stages it");
        await release(page);
        await page.getByText("Deleting…").waitFor({ state: "detached", timeout: 15_000 });
        await respond(capture, "ElizaTelephony.deleteVoicemail", () => Promise.reject(Object.assign(new Error("Alpha may not delete voicemail"), { code: "permission-required" })));
        await confirm("Maya Chen");
        await page.getByText("Not deleted").waitFor();
        await shot("the phone refused: the voicemail was not deleted");
        await capture.onPhone((world) => { world.telephony.holdVoicemailDeletion = true; });
        await respond(capture, "ElizaTelephony.deleteVoicemail", (_options, fake) => fake());
        await respond(capture, "ElizaActionJournal.undo", (_options, fake) => new Promise((done) => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease = () => done(fake()); }));
        await confirm("Dad");
        await page.getByRole("button", { name: "Undo" }).click();
        await page.getByText("Keeping…").waitFor();
        await shot("Keeping voicemail… while Android answers the Undo");
        await release(page);
        await page.getByText("Voicemail kept").waitFor({ timeout: 15_000 });
        await shot("Voicemail kept");
        await respond(capture, "ElizaActionJournal.undo", () => Promise.reject(new Error("The undo answer was lost")));
        await confirm("Dad");
        await page.getByRole("button", { name: "Undo" }).click();
        await page.getByText("Undo unconfirmed").waitFor();
        await shot("Couldn't confirm Undo");
      },
    },
    {
      id: "voicemail-delete-emergency",
      title: "Delete waits while a call may be an emergency call",
      stories: [remove, live],
      async run(capture) {
        const { page, shot } = capture;
        await voicemails(capture);
        await report(capture, [onCall], null);
        await openVoicemail(page, "Dad");
        await page.waitForTimeout(800);
        await shot("a possible emergency call: Delete held back");
        const ask = page.getByRole("button", { name: "Delete", exact: true });
        if ((await ask.count()) > 0 && (await ask.isEnabled())) {
          await ask.click();
          await page.waitForTimeout(800);
          await shot("asked, but the confirming Delete stays off during the call");
        }
      },
    },
    {
      id: "voicemail-unknown",
      title: "Android's answer to Delete lost on its way: Alpha cannot tell whether it was deleted",
      stories: [remove],
      phone: (world) => {
        world.telephony.deletionReply = "lost";
        world.telephony.holdVoicemailDeletion = true;
      },
      async run(capture) {
        const { page, shot } = capture;
        await voicemailOpened(capture, "Maya Chen");
        await page.getByRole("button", { name: "Delete", exact: true }).click();
        await page.getByRole("group", { name: "Delete voicemail" }).getByRole("button", { name: "Delete", exact: true }).click();
        await page.getByText("Deletion unconfirmed").waitFor();
        await shot("the answer lost: the outcome is unknown");
      },
    },
    {
      id: "live-call",
      requiresLauncher: "Checks the call strip across Home and different apps.",
      launcherRoute: ["Home", "Notes", "Calendar"],
      title: "A live call's strip over every view",
      stories: [strip, live],
      async run(capture) {
        const { page, shot, press } = capture;
        await report(capture, [onCall]);
        await page.getByRole("button", { name: /^Return to call, On call/ }).waitFor();
        await shot("on call, the strip over Home");
        await launch(page, "Notes");
        await page.waitForTimeout(1500);
        await shot("the strip over Notes");
        await press("home");
        await launch(page, "Calendar");
        await page.getByText("7 AM").first().waitFor();
        await shot("the strip over Calendar");
        await report(capture, [{ ...onCall, state: "held" }]);
        await page.getByRole("button", { name: "Return to call, On hold" }).waitFor();
        await shot("on hold");
        await page.getByRole("button", { name: "Return to call, On hold" }).click();
        await shot("Return brings the call screen forward");
        await report(capture, [onCall]);
        await page.getByRole("region", { name: "Ongoing call" }).getByRole("button", { name: "End call" }).click();
        await page.getByRole("button", { name: "Call ended" }).waitFor();
        await shot("call ended, the strip holds its place");
        await page.getByRole("region", { name: "Ongoing call" }).waitFor({ state: "detached" });
        await shot("the strip gone");
      },
    },
    {
      id: "ringing",
      title: "A ringing call is Android's to present",
      stories: [strip, live],
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await report(capture, [{ id: "c1", state: "ringing", ago: null }]);
        await page.waitForTimeout(1500);
        await shot("ringing: no strip, Android's alert alone");
        await report(capture, [{ id: "c1", state: "active", ago: 2_000 }]);
        await page.getByRole("button", { name: /^Return to call, On call/ }).waitFor();
        await shot("answered: the strip over Phone");
      },
    },
    {
      id: "emergency-call",
      requiresLauncher: "Checks the call strip across Home and different apps.",
      title: "A call that may be an emergency call",
      stories: [live, end, strip],
      async run(capture) {
        const { page, shot, press } = capture;
        await openPhone(capture);
        await report(capture, [onCall], null);
        await page.getByRole("region", { name: "Ongoing call" }).waitFor();
        await shot("a possible emergency call over Phone");
        await report(capture, [onCall], true);
        await page.waitForTimeout(1500);
        await shot("an emergency call over Phone");
        await press("home");
        await launch(page, "Notes");
        await page.waitForTimeout(1500);
        await shot("an emergency call over Notes");
      },
    },
    {
      id: "comms-bar",
      requiresLauncher: "Moves the launcher Ask Alpha sheet between Phone, Messages and Contacts.",
      title: "One bar: the person or Alpha",
      stories: [bar],
      async run(capture) {
        const { page, shot, press } = capture;
        await openPhone(capture);
        await shot("Phone: Call or ask");
        await ask(page);
        await shot("Phone with Alpha open: Ask Alpha");
        await press("back");
        await press("home");
        await launch(page, "Messages");
        await page.getByRole("list", { name: "Conversations" }).getByRole("button", { name: "Maya Chen" }).click();
        await page.waitForTimeout(1500);
        await shot("a conversation: Text Maya");
        await ask(page);
        await shot("Alpha open over the conversation, Maya one tap away");
        await press("back");
        await press("home");
        await launch(page, "Contacts");
        await page.getByRole("button", { name: "Maya Chen" }).first().click();
        await page.waitForTimeout(1500);
        await shot("a contact: Ask about Maya");
        await ask(page);
        await shot("Alpha open over Maya's card");
      },
    },
    {
      id: "comms-ring-draft",
      requiresLauncher: "Checks the shared Ask Alpha sheet over the Phone stage, which the standalone Phone web surface does not host.",
      title: "Answer or decline without losing the Ask Alpha draft",
      stories: [ring],
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await ask(page);
        await page.getByRole("textbox", { name: "Ask Alpha" }).fill("Remind me to return this call");
        await report(capture, [{ id: "first", state: "ringing", ago: null }]);
        const card = page.getByRole("group", { name: "Incoming call" });
        await card.waitFor();
        await shot("the current ring above the draft");
        await card.getByRole("button", { name: "Decline" }).click();
        await card.waitFor({ state: "hidden" });
        await shot("declined with the draft still open");
        await report(capture, [{ id: "second", state: "ringing", ago: null }]);
        await card.getByRole("button", { name: "Answer" }).click();
        await page.getByRole("button", { name: "End call" }).waitFor();
        await shot("answered with the draft still open");
      },
    },
    {
      id: "comms-stage",
      requiresLauncher: "Moves the launcher Ask Alpha sheet between Phone, Messages and Contacts.",
      title: "The stage above the conversation, and Back",
      stories: [stage],
      async run(capture) {
        const { page, shot, press } = capture;
        await openPhone(capture);
        await ask(page);
        await shot("Recents on stage above the conversation");
        await tab(page, "Keypad");
        await shot("the keypad on stage, the sheet holds its height");
        await tab(page, "Contacts");
        await page.waitForTimeout(1200);
        await shot("Contacts on stage");
        await page.getByRole("button", { name: "Expand chat" }).click();
        await shot("the conversation full");
        await page.getByRole("button", { name: "Shrink chat" }).click();
        await shot("back to open");
        await press("back");
        await page.waitForTimeout(1200);
        await shot("Back returns the stage to Phone");
        await press("back");
        await page.waitForTimeout(1200);
        await shot("Back again closes the conversation");
      },
    },
    {
      id: "comms-end",
      requiresLauncher: "Checks the shared Ask Alpha sheet over the Phone stage, which the standalone Phone web surface does not host.",
      title: "End at every sheet height",
      stories: [end, strip],
      async run(capture) {
        const { page, shot, press } = capture;
        await openPhone(capture);
        await report(capture, [onCall]);
        await page.getByRole("button", { name: "End call" }).first().waitFor();
        await shot("closed: End on the strip above Phone");
        await ask(page);
        await shot("open: End in the call card");
        const handle = await page.getByRole("button", { name: "Resize chat" }).boundingBox();
        if (handle === null) throw new Error("The sheet draws no handle");
        const at = { x: handle.x + handle.width / 2, y: handle.y + handle.height / 2 };
        await page.mouse.move(at.x, at.y);
        await page.mouse.down();
        await page.mouse.move(at.x, at.y - 60, { steps: 6 });
        await page.mouse.move(at.x, at.y - 140, { steps: 8 });
        await page.waitForTimeout(400);
        await shot("the sheet held mid-drag: End still in the call card");
        await page.mouse.move(at.x, at.y, { steps: 8 });
        await page.waitForTimeout(400);
        await page.mouse.up();
        await page.waitForTimeout(800);
        await page.getByRole("button", { name: "Expand chat" }).click();
        await shot("full: End in the strip");
        await page.getByRole("button", { name: "Shrink chat" }).click();
        await page.waitForTimeout(800);
        await report(capture, [onCall], true);
        await page.waitForTimeout(1200);
        await shot("an emergency call with Alpha open: End in the call card");
        await page.getByRole("button", { name: "Expand chat" }).click();
        await page.waitForTimeout(1200);
        await shot("an emergency call after Expand chat: what full height does to End");
        await report(capture, [onCall]);
        if (await page.getByRole("button", { name: "Expand chat" }).isVisible()) await page.getByRole("button", { name: "Expand chat" }).click();
        await page.waitForTimeout(800);
        await report(capture, [onCall], true);
        await page.waitForTimeout(1500);
        await shot("the call turns into an emergency call while Alpha is full: what height it leaves End at");
        await report(capture, [onCall]);
        if (await page.getByRole("button", { name: "Shrink chat" }).isVisible()) await page.getByRole("button", { name: "Shrink chat" }).click();
        await page.waitForTimeout(800);
        await press("back");
        await page.getByRole("button", { name: "Talk" }).click();
        await shot("Talk during a call does nothing");
      },
    },
    {
      id: "comms-end-voice",
      requiresLauncher: "Starts a voice turn on the launcher bar and checks that a call pauses it.",
      title: "A call during a voice turn: the voice turn pauses",
      stories: [end],
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await page.getByRole("button", { name: "Talk" }).first().click();
        await page.getByRole("button", { name: "Stop voice conversation" }).first().waitFor();
        await page.waitForTimeout(800);
        await shot("talking to Alpha over Phone");
        for (const stop of ["AlphaVoiceCloud.stopLiveCapture", "ElizaCloudSpeech.stopCloudSpeech"]) await respond(capture, stop, (_options, fake) => new Promise((done) => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease = () => done(fake()); }));
        await report(capture, [onCall]);
        await page.getByRole("region", { name: "Voice conversation" }).getByRole("button", { name: "End call" }).waitFor();
        await shot("a call goes live while the phone still releases the microphone: End on the voice panel");
        await page.waitForTimeout(400);
        await release(page);
        await page.getByRole("region", { name: "Voice conversation" }).waitFor({ state: "detached" });
        await page.getByRole("button", { name: "End call" }).first().waitFor();
        await page.waitForTimeout(800);
        await shot("a call goes live during the voice turn: voice paused, End on the strip, not the voice panel");
      },
    },
    {
      id: "comms-ring",
      requiresLauncher: "Checks the shared Ask Alpha sheet over the Phone stage, which the standalone Phone web surface does not host.",
      title: "A call rings while I talk to Alpha",
      stories: [keep],
      async run(capture) {
        const { page, shot } = capture;
        await openPhone(capture);
        await ask(page);
        await page.getByRole("textbox", { name: "Ask Alpha" }).fill("Who called me this morning?");
        await shot("a request typed to Alpha");
        await report(capture, [{ id: "c1", state: "ringing", ago: null }]);
        await page.waitForTimeout(2000);
        await shot("a call rings while Alpha is open");
        await report(capture, []);
        await page.waitForTimeout(1500);
        await shot("the ring gone: the stage and the request");
      },
    },
    {
      id: "comms-brief",
      requiresLauncher: "Checks the shared Ask Alpha sheet over the Phone stage, which the standalone Phone web surface does not host.",
      title: "What Alpha knows when I open it",
      stories: [brief],
      async run(capture) {
        const { page, shot, press } = capture;
        await openPhone(capture);
        await page.getByRole("group", { name: "Recent calls" }).waitFor();
        await ask(page);
        await page.waitForTimeout(2000);
        await shot("Alpha's facts about missed calls and voicemail");
        await press("back");
        await ask(page);
        await page.waitForTimeout(1500);
        await shot("opened again: not repeated");
      },
    },
    {
      id: "comms-keep",
      requiresLauncher: "Checks a launcher Ask Alpha request over Messages across a restart or account change.",
      launcherRoute: ["Messages"],
      title: "My request to Alpha kept apart from my text",
      stories: [keep, bar],
      phone: keepSecrets,
      async run(capture) {
        const { page, shot } = capture;
        await launch(page, "Messages");
        await page.getByRole("list", { name: "Conversations" }).getByRole("button", { name: "Maya Chen" }).click();
        await page.getByRole("textbox", { name: /^Text Maya/ }).fill("On my way");
        await shot("a text to Maya, unsent");
        await ask(page);
        await page.getByRole("textbox", { name: "Ask Alpha" }).fill("What did Maya ask me yesterday?");
        await shot("a request to Alpha, unsent");
        await page.getByRole("button", { name: /^Back to texting/ }).click();
        await page.waitForTimeout(1200);
        await shot("back to Maya: the text kept");
        await ask(page);
        await shot("back to Alpha: the request kept");
        await page.waitForTimeout(1200);
        await page.reload({ waitUntil: "domcontentloaded", timeout: 180_000 });
        const skip = page.getByRole("button", { name: "Skip", exact: true });
        const conversation = page.getByRole("textbox", { name: /^Text Maya/ });
        const list = page.getByRole("list", { name: "Conversations" });
        await conversation.or(page.getByRole("textbox", { name: "Ask Alpha" })).or(list).or(page.locator("[data-alpha-home-layer]:not([inert])")).or(skip).first().waitFor({ timeout: 120_000 });
        await page.waitForTimeout(1500);
        if (await skip.isVisible()) await capture.home();
        await shot("after a restart: Messages in front again");
        if (!(await conversation.isVisible()) && !(await page.getByRole("textbox", { name: "Ask Alpha" }).isVisible())) {
          if (!(await list.isVisible())) await launch(page, "Messages");
          await list.getByRole("button", { name: "Maya Chen" }).click();
        }
        if (!(await page.getByRole("textbox", { name: "Ask Alpha" }).isVisible())) await ask(page);
        await page.waitForTimeout(800);
        await shot("after a restart: the request to Alpha still kept");
        await page.getByRole("button", { name: /^Back to texting/ }).click();
        await conversation.waitFor();
        await page.waitForTimeout(1500);
        await shot("after a restart: the text to Maya in her composer");
        await ask(page);
        await page.getByRole("textbox", { name: "Ask Alpha" }).press("Enter");
        await page.waitForTimeout(3000);
        await shot("the request sent to Alpha, the text to Maya untouched");
        await page.getByRole("button", { name: /^Back to texting/ }).click();
        await conversation.waitFor();
        await ask(page);
        await page.waitForTimeout(800);
        await shot("Alpha again: the request cleared by its send");
      },
    },
    {
      id: "comms-keep-subjects",
      requiresLauncher: "Moves the launcher Ask Alpha sheet between Phone, Messages and Contacts.",
      launcherRoute: ["Messages", "Contacts", "Messages", "Contacts"],
      title: "Each conversation and contact keeps its own request to Alpha",
      stories: [keep, bar],
      async run(capture) {
        const { page, shot } = capture;
        const field = page.getByRole("textbox", { name: "Ask Alpha" });
        await askOver(capture, "Messages", "Maya Chen");
        await field.fill("What did Maya ask me yesterday?");
        await page.waitForTimeout(1200);
        await shot("a request about Maya's conversation, unsent");
        await askOver(capture, "Messages", "Jordan Park");
        await page.waitForTimeout(800);
        await shot("Jordan's conversation: its own Ask Alpha, Maya's request not here");
        await field.fill("When is Jordan free on Friday?");
        await page.waitForTimeout(1200);
        await shot("a request about Jordan's conversation");
        await askOver(capture, "Messages", "Maya Chen");
        await page.waitForTimeout(800);
        await shot("Maya's conversation again: her request back unchanged");
        await askOver(capture, "Contacts", "Maya Chen");
        await page.waitForTimeout(800);
        await shot("Maya's contact card: a subject of its own, its field empty");
        await field.fill("When is Maya's birthday?");
        await page.waitForTimeout(1200);
        await shot("a request about Maya's card, unsent");
        await page.getByRole("button", { name: /^Back to / }).first().click();
        await page.waitForTimeout(1000);
        await shot("left the card for the contact list: Alpha over Contacts, a subject of its own, the card's request not shown");
        await askOver(capture, "Contacts", "Ana Torres");
        await page.waitForTimeout(800);
        await shot("another contact's card: nothing of Maya's request");
        await askOver(capture, "Messages", "Maya Chen");
        await page.waitForTimeout(800);
        await shot("Maya's conversation: its own request, not the card's");
        await askOver(capture, "Contacts", "Maya Chen");
        await page.waitForTimeout(800);
        await shot("back on Maya's card: the card's request kept");
      },
    },
    {
      id: "comms-end-elsewhere",
      requiresLauncher: "Moves the launcher Ask Alpha sheet between Phone, Messages and Contacts.",
      launcherRoute: ["Messages", "Contacts"],
      title: "End over a Messages conversation and over a contact's card",
      stories: [end, strip],
      async run(capture) {
        const { page, shot } = capture;
        const ending = page.getByRole("button", { name: "End call" }).first();
        await report(capture, [onCall]);
        await page.getByRole("button", { name: /^Return to call, On call/ }).waitFor();
        await opened(capture, "Messages", "Maya Chen");
        await ending.waitFor();
        await page.waitForTimeout(1000);
        await shot("on call over Maya's conversation, Alpha closed: End above the view");
        await ask(page);
        await ending.waitFor();
        await page.waitForTimeout(800);
        await shot("Alpha open over the conversation: End on the call strip above the stage");
        await opened(capture, "Contacts", "Maya Chen");
        await ending.waitFor();
        await page.waitForTimeout(1000);
        await shot("on call over Maya's card, Alpha closed: End above the view");
        await ask(page);
        await ending.waitFor();
        await page.waitForTimeout(800);
        await shot("Alpha open over Maya's card: End on the call strip above the stage");
      },
    },
    {
      id: "comms-keep-damaged",
      requiresLauncher: "Checks a launcher Ask Alpha request over Messages across a restart or account change.",
      launcherRoute: ["Messages"],
      title: "What I was asking Alpha, when its saved record can no longer be read",
      stories: [keep],
      async run(capture) {
        const { page, shot } = capture;
        const field = page.getByRole("textbox", { name: "Ask Alpha" });
        const overMaya = async () => {
          await launch(page, "Messages");
          await page.getByRole("list", { name: "Conversations" }).getByRole("button", { name: "Maya Chen" }).click();
          await ask(page);
          await page.waitForTimeout(1200);
        };
        await overMaya();
        await field.fill("Is the review still at three?");
        await page.waitForTimeout(1500);
        await shot("a request to Alpha, kept");
        const damaged = await page.evaluate(() => {
          const keys = Object.keys(localStorage).filter((key) => key.endsWith("app/phone/comms@1"));
          for (const key of keys) localStorage.setItem(key, "{damaged");
          return keys.length;
        });
        if (damaged !== 1) throw new Error(`${String(damaged)} records of the stage are kept`);
        await page.reload({ waitUntil: "domcontentloaded", timeout: 180_000 });
        const skip = page.getByRole("button", { name: "Skip", exact: true });
        const homeward = page.locator("[data-alpha-home-layer]").or(skip);
        await homeward.first().waitFor({ state: "attached", timeout: 120_000 });
        await page.waitForTimeout(2500);
        if (await skip.isVisible()) await capture.home();
        await capture.press("home");
        await page.waitForTimeout(800);
        await overMaya();
        await shot("after a restart with the record damaged: Alpha opens, the request gone, nothing moved in its place");
        await field.fill("Asked afresh");
        await page.waitForTimeout(1200);
        await shot("a new request written and kept");
      },
    },
    {
      id: "comms-keep-account",
      requiresLauncher: "Checks a launcher Ask Alpha request over Messages across a restart or account change.",
      launcherRoute: ["Messages"],
      title: "What I was asking Alpha, signed out, then as the account that signs in, then as another account",
      stories: [keep],
      phone: accountPerUser,
      async run(capture) {
        const { page, shot, world, onPhone } = capture;
        const field = page.getByRole("textbox", { name: "Ask Alpha" });
        const overMaya = async () => {
          const text = page.getByRole("textbox", { name: /^Text Maya/ });
          const list = page.getByRole("list", { name: "Conversations" });
          if (!(await field.isVisible()) && !(await text.isVisible())) {
            if (!(await list.isVisible())) await launch(page, "Messages");
            await list.getByRole("button", { name: "Maya Chen" }).click();
            await text.waitFor();
          }
          if (!(await field.isVisible())) await ask(page);
          await page.waitForTimeout(1200);
        };
        const signedInAs = async (user: string) => {
          world.signedIn = true;
          await page.evaluate((one) => sessionStorage.setItem("alpha-capture-user", one), user);
          await page.reload({ waitUntil: "domcontentloaded", timeout: 180_000 });
          const skip = page.getByRole("button", { name: "Skip", exact: true });
          const drawn = page.locator("[data-alpha-home-layer]:not([inert])").or(page.getByRole("list", { name: "Conversations" })).or(skip);
          await drawn.first().waitFor({ timeout: 120_000 });
          await page.waitForTimeout(1500);
          if (await skip.isVisible()) await capture.home();
          await overMaya();
        };
        world.signedIn = false;
        await onPhone((phone) => { phone.signedIn = false; });
        await awayAndBack(page, 800);
        await overMaya();
        await field.fill("Asked while signed out");
        await page.waitForTimeout(1500);
        await shot("the sign-in ended: a request to Alpha written signed out");
        await signedInAs("user-1");
        await shot("the first account signed in: the request is its own");
        await signedInAs("user-2");
        await shot("another account signed in: the request written before is still here");
        await field.fill("The second account's own request");
        await page.waitForTimeout(1500);
        await shot("the second account's own request, written over it");
        await signedInAs("user-1");
        await shot("the first account again: the second account's request, its own one gone");
      },
    },
    {
      id: "details",
      requiresLauncher: "Inspects Phone details on the Settings screen.",
      launcherRoute: ["Settings"],
      title: "Settings → Phone: SIM, carrier and number",
      stories: [details, roles],
      async run(capture) {
        await phoneDetails(capture);
        await capture.page.getByText("Carrier", { exact: true }).first().waitFor();
        await capture.shot("Phone details: the line, and the apps that handle calls and texts");
      },
    },
    {
      id: "details-lines",
      requiresLauncher: "Inspects Phone details on the Settings screen.",
      launcherRoute: ["Settings"],
      title: "Settings → Phone: access to the SIMs, two lines, an eSIM, roaming, no service, no SIM",
      stories: [details],
      async run(capture) {
        const { page, shot, press } = capture;
        const again = async () => {
          await press("back");
          await page.getByRole("button", { name: "Phone", exact: true }).click();
          await page.getByRole("region", { name: "Phone details" }).or(page.getByLabel("Phone details")).first().waitFor();
          await page.waitForTimeout(800);
        };
        const two = [
          line({ displayName: "Personal", carrierName: "T-Mobile", networkType: "4g", roaming: true, signalLevel: 2 }),
          line({ subscriptionId: 2, slot: 1, displayName: "Work", carrierName: "Verizon", number: "+12125550160", networkType: "none", signalLevel: null, embedded: true }),
        ];
        await lines(capture, { phoneState: "prompt", identifiers: false, lines: two });
        await phoneDetails(capture);
        await page.getByRole("button", { name: "Allow", exact: true }).waitFor();
        await shot("SIMs unread: Alpha asks for phone state access");
        await page.getByRole("button", { name: "Allow", exact: true }).click();
        await page.getByText("Verizon", { exact: true }).first().waitFor();
        await shot("two lines: a roaming SIM named apart from its carrier, an eSIM with no service");
        await page.mouse.move(195, 500);
        await page.mouse.wheel(0, 500);
        await page.waitForTimeout(400);
        await shot("the eSIM line and the apps below");
        await lines(capture, { phoneState: "denied", identifiers: false, lines: two });
        await again();
        await shot("phone access refused: Open Settings offered");
        await lines(capture, { phoneState: "granted", identifiers: false, lines: [] });
        await again();
        await page.getByText("No SIM", { exact: true }).waitFor();
        await shot("No SIM");
      },
    },
    {
      id: "details-role",
      requiresLauncher: "Inspects Phone details on the Settings screen.",
      launcherRoute: ["Settings"],
      title: "Make Alpha the phone app again",
      stories: [roles, details],
      phone: (world) => {
        world.telephony.dialer = false;
        world.telephony.defaultSms = false;
      },
      async run(capture) {
        const { page, shot } = capture;
        await phoneDetails(capture);
        const row = page.getByRole("button", { name: /Set as default phone app/ });
        await row.scrollIntoViewIfNeeded();
        await shot("another app handles calls, Alpha offered back");
        await row.click();
        await row.waitFor({ state: "hidden" });
        await page.getByRole("region", { name: "Phone details" }).getByText("Alpha", { exact: true }).first().waitFor();
        await shot("Alpha handles calls again");
        const sms = page.getByRole("button", { name: /Set as default SMS app/ });
        await sms.click();
        await sms.waitFor({ state: "hidden" });
        await page.getByRole("region", { name: "Phone details" }).getByText("Alpha", { exact: true }).nth(1).waitFor();
        await shot("Alpha handles texts again");
      },
    },
  ],
  unreachable: [],
};
