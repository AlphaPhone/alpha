import { type Scene, scene } from "../../fakes/scene.ts";
import { developTelephony } from "../../fakes/telephony.ts";

/** The owner's contact every QA line names: on the phone with this number, and no email. */
export const shaw = { id: "11", name: "Shaw Walters", number: "+14153024399" } as const;

const minute = 60_000;

/** The time of day `hour`:`minutes` on the day of `now`, in the phone's own zone. */
function todayAt(now: number, hour: number, minutes = 0): number {
  const day = new Date(now);
  day.setHours(hour, minutes, 0, 0);
  return day.getTime();
}

/**
 * The fake phone a QA case starts on: an Alpha image whose clock is the real one, holding the reference people, calls,
 * voicemail and conversations (`developTelephony`) with the owner's own contact "Shaw Walters" among them, a
 * conversation with Shaw from today, a call with Shaw earlier today and one missed, the phone's own calendar granted
 * with a "test event" at 5 PM today, its photos granted with one album, its files granted, the Browser of a new phone
 * (no saved tab, so it opens on one empty tab), and location granted with a precise fix in Washington, DC, where the
 * lever's cloud seeds its Maps places (`qaMaps` of `@repo/eliza-harness`). This is the one fixture the matrix's
 * `fixture` clauses are read against (`met` below). Nothing here calls, texts or writes anything outside the run.
 */
export function seededWorld(): Scene {
  const now = Date.now();
  const telephony = developTelephony(now);
  telephony.people.push({
    id: shaw.id, displayName: shaw.name, givenName: "Shaw", familyName: "Walters", phoneNumbers: [{ number: shaw.number, type: "mobile" }], emailAddresses: [], notes: "", starred: true, revision: 1,
  });
  const earlier = Math.max(todayAt(now, 0, 5), now - 95 * minute);
  telephony.calls.unshift(
    { id: 21, number: shaw.number, name: shaw.name, date: now - 25 * minute, type: "missed", seconds: 0 },
    { id: 22, number: shaw.number, name: shaw.name, date: earlier, type: "outgoing", seconds: 312 },
  );
  const texts: ReadonlyArray<readonly [boolean, string, number]> = [
    [false, "Are you free for lunch tomorrow?", 80], [true, "Yes, noon works", 78], [false, "Great. Bring the Alpha phone, I want to see the new build", 40],
  ];
  const last = Math.max(0, ...telephony.texts.map((text) => text.id));
  telephony.texts.push(...texts.map(([mine, body, ago], index) => ({
    id: last + index + 1, thread: 6, address: shaw.number, box: mine ? "sent" as const : "inbox" as const, date: Math.max(todayAt(now, 0, 1) + index, now - ago * minute), body, read: mine || index < texts.length - 1,
  })));
  const world: Scene = { ...scene(), phone: true, image: true, telephony };
  Object.defineProperty(world, "now", { get: () => Date.now(), set: () => undefined, enumerable: true, configurable: true });
  world.calendar.granted = true;
  world.calendar.calendars.splice(0, world.calendar.calendars.length, { id: "local", name: "On this phone", writable: true, local: true });
  world.calendar.phoneEvents = [
    { id: "101", calendarId: "local", title: "test event", begin: todayAt(now, 17), end: todayAt(now, 18), allDay: false, recurring: false },
    { id: "102", calendarId: "local", title: "Standup", begin: todayAt(now, 9, 30), end: todayAt(now, 9, 45), allDay: false, recurring: false },
  ];
  world.photos.access = { scope: "full", images: "full", videos: "full" };
  world.photos.albums.push({ id: "album-1", name: "Trips", revision: "1", count: 2, memberIds: [world.photos.rows[0]?.id ?? "", world.photos.rows[2]?.id ?? ""] });
  world.browser.saved = { history: [], tabs: [], cur: "" };
  world.files.drawsPages = true;
  world.maps.here = { latitude: 38.9072, longitude: -77.0369, accuracy: 8 };
  world.files.now = now;
  world.files.stored.forEach((one, at) => { one.modified = now - at * 26 * 3_600_000; });
  return world;
}

/** What the lever needs of a started agent to seed its stores: one JSON call under the launch's token. */
export type AgentSays = (route: string, body?: unknown) => Promise<unknown>;

const record = (value: unknown): Record<string, unknown> => (typeof value === "object" && value !== null && !Array.isArray(value) ? value as Record<string, unknown> : {});
const list = (value: unknown): Record<string, unknown>[] => (Array.isArray(value) ? value.map(record) : []);
const words = (value: unknown) => (typeof value === "string" ? value : "");

/** A time a case's setup names: a clock time on a relative day or upcoming `MM-DD`, or a number of minutes ago. */
function timeOf(now: number, at: unknown, day: unknown): number {
  if (typeof at === "number") return now - at * minute;
  const found = /^(\d{1,2}):(\d{2})$/.exec(words(at));
  const base = new Date(todayAt(now, found === null ? 12 : Number(found[1]), found === null ? 0 : Number(found[2])));
  const named = /^(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])$/.exec(words(day));
  if (named !== null) {
    const month = Number(named[1]) - 1;
    const date = Number(named[2]);
    const elapsed = month < base.getMonth() || (month === base.getMonth() && date < base.getDate());
    return base.setFullYear(base.getFullYear() + Number(elapsed), month, date);
  }
  return base.setDate(base.getDate() + (typeof day === "number" ? day : 0));
}

const isoDay = (at: number) => {
  const day = new Date(at);
  return `${day.getFullYear()}-${String(day.getMonth() + 1).padStart(2, "0")}-${String(day.getDate()).padStart(2, "0")}`;
};

/** The one owner the lever's cloud signs in (`packages/eliza-harness/src/qa.ts`). */
const owner = "owner@alpha.test";

/** The Browser conversation's empty session and the public documents its native tab host will load. */
function seedBrowser(world: Scene) {
  const wikipedia = "https://wikipedia.com/";
  const felines = "https://en.wikipedia.org/wiki/Felines";
  const google = {
    title: "Google",
    markup: '<main><h1>Google</h1><form role="search"><input type="search" aria-label="Search"><button>Google Search</button><button>I’m Feeling Lucky</button></form><a href="https://images.google.com/">Images</a></main>',
  };
  world.browser.saved = { history: [], tabs: [], cur: "" };
  world.browser.pages = new Map([
    [wikipedia, { title: "Wikipedia", markup: '<main><h1>Wikipedia</h1><form role="search"><input type="search" name="search" aria-label="Search Wikipedia"><button>Search</button></form></main>' }],
    [felines, { title: "Feline - Wikipedia", markup: "<main><h1>Feline</h1><h2>Zoology</h2><p>Felidae is the cat family. Its subfamily Felinae includes domestic cats and many smaller wild cats. Pantherinae includes large cats such as lions and tigers.</p></main>" }],
    ["https://google.com/", google],
    ["https://www.google.com/", google],
  ]);
  world.browser.siteSearch = (url, query) => url === wikipedia && query.toLowerCase() === "felines" ? felines : undefined;
}

/** The keys of a case's `setup` the lever seeds; any other key is reported as not set up. */
export const setupKeys = ["contacts", "calls", "onlyCalls", "texts", "events", "onlyEvents", "alarms", "reminders", "camera", "browser", "photoAlbum", "phoneStatus", "gmail", "openMail", "wallet"] as const;

/** The `fixture` clause that asks for the agent's own wallet, which the lever makes in `seed` as a `wallet` setup does. */
const walletShown = /^Wallet showing a balance and an address$/i;

/** The clauses of a case's `fixture`, as `;` parts it. */
const clausesOf = (fixture: string) => fixture.split(";").map((one) => one.trim()).filter((one) => one !== "");

/**
 * Seed what a case's `setup` asks for, on the fake phone and in the agent's own stores, before the page opens:
 * `contacts` (`name`, `number`, `email`), `calls` (`name` or `number`, `type`, `at`, `seconds`; `onlyCalls` empties the
 * log first), `texts` (`name` or `number`, `mine`, `body`, `at`), `events` (`title`, `at`, `minutes`, `day`;
 * `onlyEvents` empties the phone's calendar first), `alarms` (`hour`, `minute`, `label`, `daysMask`), `reminders`
 * (`title`, `at`, `day`), `camera` (the fields of the fake camera to set), `browser` (`"wikipedia-google"` for the
 * Browser conversation), `photoAlbum` (an album containing the first fixture photo) and `phoneStatus` (`battery` with `percent`
 * and `charging`, `volumes` with `stream` and `current`). A time is `"HH:MM"` today, on the
 * relative day or upcoming `MM-DD` named by `day`, or a number of minutes ago. `wallet`, or a `fixture` clause
 * "Wallet showing a balance and an address", makes the agent's wallet as Wallet's Make wallet does (`POST /api/wallet`),
 * which keeps one already made. It answers what it could not seed.
 */
export async function seed(world: Scene, agentSays: AgentSays, { fixture, setup }: { readonly fixture: string; readonly setup: Readonly<Record<string, unknown>> }): Promise<string[]> {
  const now = Date.now();
  const unmet = Object.keys(setup).filter((key) => !(setupKeys as readonly string[]).includes(key)).map((key) => `setup.${key} is not a key the lever seeds`);
  const numberOf = (entry: Record<string, unknown>) => words(entry.number) || world.telephony.people.find((one) => one.displayName === words(entry.name))?.phoneNumbers[0]?.number || "";
  for (const entry of list(setup.contacts)) {
    const name = words(entry.name);
    const number = words(entry.number);
    const email = words(entry.email);
    const emailAddresses = email === "" ? [] : [{ address: email, type: "home" }];
    const known = number === "" ? undefined : world.telephony.people.find((one) =>
      one.displayName === name && one.phoneNumbers.some((phone) => phone.number === number));
    if (known !== undefined) {
      if (typeof entry.email === "string") known.emailAddresses = emailAddresses;
      continue;
    }
    const [givenName = "", ...rest] = name.split(" ");
    world.telephony.people.push({
      id: String(100 + world.telephony.people.length), displayName: name, givenName, familyName: rest.join(" "),
      phoneNumbers: number === "" ? [] : [{ number, type: "mobile" }],
      emailAddresses, notes: "", starred: false, revision: 1,
    });
  }
  if (setup.onlyCalls === true) world.telephony.calls = [];
  for (const [index, entry] of list(setup.calls).entries()) {
    const type = entry.type === "missed" || entry.type === "incoming" || entry.type === "outgoing" ? entry.type : "incoming";
    world.telephony.calls.unshift({ id: 500 + index, number: numberOf(entry), name: words(entry.name) || null, date: timeOf(now, entry.at, entry.day), type, seconds: typeof entry.seconds === "number" ? entry.seconds : type === "missed" ? 0 : 60 });
  }
  world.telephony.calls.sort((left, right) => right.date - left.date);
  for (const [index, entry] of list(setup.texts).entries()) {
    const address = numberOf(entry);
    const thread = world.telephony.texts.find((text) => text.address === address)?.thread ?? 900 + index;
    world.telephony.texts.push({ id: 5000 + index, thread, address, box: entry.mine === true ? "sent" : "inbox", date: timeOf(now, entry.at, entry.day), body: words(entry.body), read: entry.mine === true || entry.read === true });
  }
  if (setup.onlyEvents === true) world.calendar.phoneEvents = [];
  for (const [index, entry] of list(setup.events).entries()) {
    const begin = timeOf(now, entry.at, entry.day);
    world.calendar.phoneEvents.push({ id: String(700 + index), calendarId: "local", title: words(entry.title), begin, end: begin + (typeof entry.minutes === "number" ? entry.minutes : 60) * minute, allDay: false, recurring: false });
  }
  Object.assign(world.camera, record(setup.camera));
  if (setup.browser === "wikipedia-google") seedBrowser(world);
  else if (setup.browser !== undefined) unmet.push("setup.browser must name the wikipedia-google fixture");
  if (setup.gmail !== undefined && typeof setup.gmail !== "boolean") unmet.push("setup.gmail must be a boolean");
  if (setup.openMail !== undefined && words(setup.openMail).trim() === "") unmet.push("setup.openMail must name a message subject to open");
  if (setup.photoAlbum !== undefined) {
    const name = words(setup.photoAlbum).trim();
    const memberIds = world.photos.rows.slice(0, 1).map(({ id }) => id);
    if (name === "") unmet.push("setup.photoAlbum must name the album to create");
    else world.photos.albums.push({ id: "qa-album", name, memberIds, count: memberIds.length, revision: "1" });
  }
  const status = record(setup.phoneStatus);
  const battery = record(status.battery);
  if (typeof battery.percent === "number") world.settings.facts = { ...world.settings.facts, batteryPercent: battery.percent, ...(typeof battery.charging === "boolean" ? { charging: battery.charging } : {}) };
  for (const asked of list(status.volumes)) {
    const held = world.settings.volumes.find((one) => one.stream === asked.stream);
    if (held !== undefined && typeof asked.current === "number") held.current = asked.current;
  }
  const contact = words(record(status.account).contact);
  if (contact !== "" && contact !== owner) unmet.push(`setup.phoneStatus.account: the lever's cloud signs in ${owner}, not ${contact}`);
  for (const key of Object.keys(status).filter((name) => !["battery", "volumes", "account"].includes(name))) unmet.push(`setup.phoneStatus.${key} is not seeded`);
  for (const entry of list(setup.alarms)) {
    await agentSays("/api/alpha/clock/alarms", { hour: entry.hour, minute: entry.minute ?? 0, label: words(entry.label), daysMask: typeof entry.daysMask === "number" ? entry.daysMask : 0 })
      .catch((cause: unknown) => { unmet.push(`the alarm ${JSON.stringify(entry)} was refused: ${String(cause)}`); });
  }
  for (const entry of list(setup.reminders)) {
    const due = timeOf(now, entry.at, entry.day);
    const at = new Date(due);
    await agentSays("/api/alpha/reminders/items", { title: words(entry.title), ...(entry.at === undefined ? {} : { dueDate: isoDay(due), dueMinute: at.getHours() * 60 + at.getMinutes() }) })
      .catch((cause: unknown) => { unmet.push(`the reminder ${JSON.stringify(entry)} was refused: ${String(cause)}`); });
  }
  if (setup.wallet !== undefined && typeof setup.wallet !== "boolean") unmet.push("setup.wallet must be a boolean");
  if (setup.wallet === true || clausesOf(fixture).some((clause) => walletShown.test(clause))) {
    await agentSays("/api/wallet", {}).then(
      (made) => { if (record(made).custody !== "ready") unmet.push(`the agent's wallet was made with custody ${JSON.stringify(record(made).custody)}, not ready`); },
      (cause: unknown) => { unmet.push(`making the agent's wallet was refused: ${String(cause)}`); },
    );
  }
  return unmet;
}

/** The clauses of a case's `fixture` that the seeded phone and a fresh agent already meet, as their words begin. */
const met = [
  /^none$/i, /^telephony image$/i, /access granted/i, /permission granted/i, /^no call live$/i, /^contact Shaw Walters \+14153024399( with no email( address saved)?)?$/i,
  /^no (alarms|timers|reminders|workflows|scheduled prompts)$/i, /^stopwatch reset to zero$/i, /^signed[- ]in( owner| to Alpha Cloud)$/i,
  /^Notes holds no (note and no folder|folder)$/i, /^an open conversation$/i, /^no draft open/i, /^(Telegram|Slack) signed out$/i, /signed out: either way the view opens$/i,
  /^no Gmail account connected$/i, /^one Gmail account connected/i, /^Gmail connected/i, /^the new message to /i,
  /^the inbox holds mail from Lena Ruiz/i, /^one unread important message from Lena Ruiz/i,
  /^the plain-text email from Lena Ruiz/i, /^a formatted \(HTML\) email from Acme Billing/i,
  /^the agent's scheduled task 'Morning check-in'/i, /^Location for Alpha on/i,
  /^no contact( and no conversation)? (named Test User|holds 4159611510|for 4159611510)$/i, /^one active SIM$/i, /^the lever's seeded phone: /i,
  /^Notes (on its list|list, with no notes yet)$/i,
  /^Cloud Maps funded for the account/i, /^a places search for (coffee shops|starbucks) near it answers/i, /^the reverse lookup there answers an address in Washington, DC$/i,
  /^the nearest Starbucks is found and a route to it answers$/i, /^Browser has one empty tab$/i,
  /^a back lens with a flash and a front lens$/i, /^camera granted, photo mode, back lens$/i, /^a library with photos and at least one album$/i, /^at least one album$/i,
  /^Photos last left on the Library tab$/i, /^internal storage holds a Download folder \(lease\.pdf, beach\.jpg\) and a Documents folder \(notes\.txt\)$/i,
  /^an SD card holds song\.mp3$/i, /^the Files Trash is empty$/i, /^Files is at its top\b/i, /^Home with its app tiles\b/i, /^Home not being edited$/i, /^no dialog open$/i,
  /^Clock (with no alarm ringing|on its World tab)$/i, /^Settings (on its top page|open on its first page|admits its account section)$/i,
  /^the appearance (and text size )?the fake phone starts with/i,
];

/**
 * What of a case's `fixture`, clause by clause, the lever did not set up: every clause but those the seeded phone
 * already meets, the wallet `seed` makes (answering itself where it could not), those a case it follows left behind,
 * and the time of day it asks for, which is checked against the real clock. `skip` says the local run cannot meet a
 * required clock or billing condition.
 */
export function unmetOf(fixture: string, follows: boolean, setup: Readonly<Record<string, unknown>>): { readonly unmet: string[]; readonly skip?: string } {
  const unmet: string[] = [];
  let skip: string | undefined;
  const seeded = Object.keys(setup).length > 0;
  for (const clause of clausesOf(fixture)) {
    if (/^the owner's account on the free plan with zero credit balance$/i.test(clause)) {
      return { unmet, skip: "the local QA account holds credits for inference, while this case requires a free plan with zero credits" };
    }
    const timed = /local time is (before|after) (\d{1,2}):(\d{2}) ?([AP]M)/i.exec(clause);
    if (timed !== null) {
      const hour = (Number(timed[2]) % 12) + (timed[4]?.toUpperCase() === "PM" ? 12 : 0);
      const now = new Date();
      const past = now.getHours() * 60 + now.getMinutes() >= hour * 60 + Number(timed[3]);
      if (past !== (timed[1]?.toLowerCase() === "after")) skip = `its fixture needs "${clause}", and the clock here reads ${now.toTimeString().slice(0, 5)}`;
      continue;
    }
    if (!seeded && !follows && !walletShown.test(clause) && !met.some((known) => known.test(clause))) unmet.push(clause);
  }
  return { unmet, ...(skip === undefined ? {} : { skip }) };
}
