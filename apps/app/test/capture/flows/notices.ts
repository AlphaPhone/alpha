import type { Page } from "playwright";
import type { AreaFlows, Capture, Flow, PhoneWorld } from "../flow.ts";
import { pull } from "./home.ts";
import { away } from "./shell.ts";

/** Home's own layer, as a person can reach it. */
const homeOf = (page: Page) => page.locator("[data-alpha-home-layer]:not([inert])");

/** The toast region, wherever it shows. */
const toastOf = (page: Page) => page.locator("[data-alpha-toast-region]").filter({ hasText: /\S/ }).first();

/** An event of the agent's calendar opened in Calendar, its actions chosen and, when `confirm`, its Delete review confirmed. */
async function deleteEvent(page: Page, title: RegExp, confirm: boolean) {
  await page.getByRole("button", { name: title }).first().click();
  await page.getByRole("button", { name: "Event actions" }).click();
  await page.getByRole("menuitem", { name: "Delete", exact: true }).click();
  await page.getByRole("button", { name: /^(Keep it|No)$/ }).waitFor();
  if (confirm) await page.getByRole("button", { name: /^(Delete|Yes)$/ }).click();
}

/** Alpha started again, as after a restart, and taken back to Home from the app it kept open. */
async function restart({ page, press }: Capture) {
  await page.reload({ waitUntil: "domcontentloaded" });
  await page.getByRole("button", { name: "Open conversation" }).first().waitFor({ timeout: 60_000 });
  if (await page.evaluate(() => "alphaCapture" in globalThis)) await press("home");
  for (let step = 0; step < 4 && !(await homeOf(page).first().isVisible()); step += 1) await page.getByRole("button", { name: "Back", exact: true }).first().click();
  await homeOf(page).first().waitFor();
}

/** Settings' Notifications page. */
async function notificationSettings(page: Page) {
  await page.getByRole("button", { name: /^General/ }).first().click();
  await page.waitForTimeout(800);
  await page.getByRole("button", { name: /^Notifications/ }).first().click();
  await page.waitForTimeout(1200);
}

/** The agent's approvals with their deadlines moved half an hour past now: the fake keeps the journeys' clock, which starts at 0. */
async function unexpired(page: Page) {
  const deadline = Date.now() + 1_800_000;
  await page.route((url) => url.pathname.startsWith("/agent/api/workflow/executions/"), async (route) => {
    const response = await route.fetch();
    const text = await response.text();
    const renewed = text.startsWith("{") ? JSON.stringify(JSON.parse(text, (key, value: unknown) => (key === "expiresAt" && typeof value === "number" && value < 1e12 ? deadline : value))) : text;
    await route.fulfill({ response, body: renewed });
  });
}

/** Monthly statement with four runs, each waiting for an approval of its own, as the agent lists them. */
async function fourRunsWaiting(page: Page) {
  const expiresAt = Date.now() + 1_800_000;
  const own = (at: number) => ({ workflowId: "monthly-statement", workflowVersionId: "monthly-statement-v3", runId: `monthly-statement-r${String(at)}` });
  const run = (at: number) => ({ id: own(at).runId, workflowId: own(at).workflowId, workflowVersionId: own(at).workflowVersionId, status: "waiting-approval", startedAt: new Date(Date.UTC(2026, 10, 28 - at, 7, 0)).toISOString(), finished: false, output: "" });
  const asked = (at: number) => ({
    ...own(at), nodeId: "preview", iteration: 0, requestDigest: String(at).repeat(64), status: "pending", expiresAt, title: `Review the statement preview of run ${String(at)}`,
    operation: "Show preview", summary: "Review this month's statement preview.", target: "Monthly statement", account: "This phone", supported: true,
  });
  await page.route((url) => /^\/agent\/api\/workflow\/(workflows\/monthly-statement\/executions|executions\/.*)$/.test(url.pathname), (route) => {
    const { pathname } = new URL(route.request().url());
    if (route.request().method() !== "GET") return route.fallback();
    const at = Number(/-r(\d)(?:\/|$)/.exec(pathname)?.[1] ?? 0);
    if (pathname.endsWith("/monthly-statement/executions")) return route.fulfill({ json: { executions: [1, 2, 3, 4].map(run) } });
    if (pathname.endsWith("/approvals")) return route.fulfill({ json: { runId: own(at).runId, workflowId: own(at).workflowId, workflowVersionId: own(at).workflowVersionId, finished: false, cancellationRequested: false, approvals: [asked(at)] } });
    return at > 0 && pathname.endsWith(`-r${String(at)}`) ? route.fulfill({ json: { execution: run(at) } }) : route.fallback();
  });
}

/** Answers Alpha's reads of one run waiting for approval, and opens that run's approval in Workflows, so that Alpha keeps its notice. */
async function waitingRun({ page, open }: Capture) {
  await unexpired(page);
  await open("Workflows");
  await page.getByRole("list", { name: "Workflows" }).getByRole("button", { name: /^Monthly statement/ }).click();
  await page.getByRole("button", { name: "Waiting for approval execution" }).click();
  await page.getByRole("region", { name: "Workflow approval" }).waitFor();
  await page.getByRole("list", { name: "Notices" }).waitFor({ timeout: 60_000 });
}

/** An agent whose Monthly statement has a run waiting for the owner's approval. */
function runWaits(world: Capture["world"]) {
  world.workflows.run = true;
  world.workflows.stage = "Waiting";
}

/** The fake phone with Alpha's own Workflow notices, as an Alpha image's notification plugin keeps them. */
function workflowNotices(world: PhoneWorld) {
  world.workflows.nativeNotices = { posted: [], results: [], consumed: [], withdrawn: [], tap() {}, tapResult() {} };
}

/** Home saved with the phone's own Clock on it, which Android refuses to open; Alpha is the launcher, whose shade Android cannot open. */
function clockOnHome(world: PhoneWorld) {
  localStorage.setItem("alpha.home.tiles", JSON.stringify({ version: 1, tiles: [{ tag: "Own", view: "Notes" }, { tag: "Installed", app: "org.fixture.clock/org.fixture.clock.Main" }] }));
  world.launcher.refusing.set("org.fixture.clock", "disabled");
  world.settings.roles = world.settings.roles.map((role) => role.role === "home" ? { ...role, held: true, holders: ["ai.alphacompute.alphaphone"] } : role);
  world.launcher.shade = "unsupported";
}

/** Android's refusal of Clock said in a toast, toasts asked to stay `percent` of their time, with the page's clock stopped at the moment it shows; the answer lets that many milliseconds pass. */
async function frozenToast({ page, home: toHome, onPhone }: Capture, percent = 100) {
  await page.clock.install();
  await page.reload({ waitUntil: "domcontentloaded" });
  await toHome();
  const tile = page.locator('[data-home-tile="app:org.fixture.clock/org.fixture.clock.Main"]');
  await tile.waitFor();
  await onPhone((world, scale) => { world.settings.timeoutScalePercent = scale as number; }, percent);
  await away(page);
  await page.waitForTimeout(2000);
  await page.clock.pauseAt(await page.evaluate(() => Date.now()) + 20_000);
  const pass = (ms: number) => page.clock.runFor(ms);
  await tile.click();
  for (let step = 0; step < 100 && !(await toastOf(page).isVisible()); step += 1) await pass(30);
  await toastOf(page).waitFor();
  return pass;
}

/** The phone's own notification policy and history, which Android keeps through a restart of Alpha, put back as the page starts. */
function keptByAndroid(world: PhoneWorld) {
  const saved = localStorage.getItem("capture.mirror");
  if (saved === null) return;
  const { mirror, history } = JSON.parse(saved) as { mirror: PhoneWorld["settings"]["mirror"]; history: PhoneWorld["settings"]["mirrorHistory"] };
  world.settings.mirror = mirror;
  world.settings.mirrorHistory.push(...history);
}

/** What Android keeps of the policy and its history now, held for the next start of the page. */
const keepWithAndroid = ({ onPhone }: Capture) => onPhone((world) => {
  localStorage.setItem("capture.mirror", JSON.stringify({ mirror: world.settings.mirror, history: world.settings.mirrorHistory }));
});

/** The phone's policy as Android reports it from now on, read again as Alpha comes back to the front. */
async function policyNow({ page, onPhone }: Capture, change: Record<string, string | number | boolean | readonly { readonly [key: string]: string | boolean }[]>) {
  await onPhone((world, given) => { Object.assign(world.settings.mirror, given as object); }, change);
  await away(page);
  await page.waitForTimeout(1500);
}

/** Home's saved tiles unreadable, which Alpha says in a toast as it starts; Android asks toasts to stay four times as long; and a problem in the log to clear. */
function slowToastAndAProblem(world: PhoneWorld) {
  localStorage.setItem("alpha.home.tiles", "{not a record");
  world.settings.timeoutScalePercent = 2400;
  world.settings.crashes = [{ at: Date.now() - 60_000, source: "renderer", kind: "render", errorClass: "TypeError" }];
}

/** The row titled `title` on the Settings page showing, tapped. */
async function settingsRow(page: Page, title: string) {
  const row = page.locator("section[aria-label='Settings'] [data-settings-page]:not([inert]):not([aria-hidden='true'])").last()
    .getByRole("button", { name: new RegExp(`^${title}`) }).first();
  await row.waitFor();
  await row.scrollIntoViewIfNeeded();
  await row.click();
}

/** `flow`, begun only once Home has drawn Ask Alpha's bar, so that a slow first page is not taken for a missing control. */
const steady = (flow: Flow): Flow => ({
  ...flow,
  async run(capture) {
    if (flow.from !== "launch") await capture.page.getByRole("button", { name: "Open conversation" }).waitFor({ timeout: 240_000 });
    await flow.run(capture);
  },
});

export const notices: AreaFlows = {
  area: "notices",
  flows: ([
    {
      id: "toast",
      title: "A toast stays long enough to read, then goes",
      stories: ['spec/app/notices/toasts.md, "Story: Read a toast before it goes"'],
      phone: () => {
        localStorage.setItem("alpha.home.tiles", "{not a record");
      },
      async run({ page, shot }) {
        await toastOf(page).waitFor();
        await shot("a toast as Home starts");
        await page.waitForTimeout(300);
        await shot("a moment later");
        await page.waitForTimeout(5700);
        await shot("gone once its time is up");
      },
    },
    {
      id: "toast-longer",
      title: "Android asks toasts to stay six times longer",
      stories: ['spec/app/notices/toasts.md, "Story: Read a toast before it goes"'],
      phone: clockOnHome,
      async run(capture) {
        const { shot } = capture;
        const pass = await frozenToast(capture, 600);
        await shot("a toast as it shows, Android asking six times the time");
        await pass(13_000);
        await shot("thirteen seconds on: still there, past the twelve a toast stays at most on its own");
        await pass(2_000);
        await shot("fifteen seconds on: gone");
      },
    },
    {
      id: "toast-time",
      title: "A toast's least time, and a long toast's own",
      stories: ['spec/app/notices/toasts.md, "Story: Read a toast before it goes"'],
      phone: clockOnHome,
      async run(capture) {
        const { page, shot } = capture;
        const pass = await frozenToast(capture);
        await shot("a short toast as it shows");
        await pass(2_200);
        await shot("two seconds on: still there");
        await pass(1_000);
        await shot("three seconds on: gone");
        await pull(page);
        for (let step = 0; step < 40 && !(await toastOf(page).isVisible()); step += 1) await pass(50);
        await shot("a long toast as it shows");
        await pass(4_500);
        await shot("four and a half seconds on: the long one still there");
        await pass(2_000);
        await shot("six and a half seconds on: the long one gone too");
      },
    },
    {
      id: "undo-queue",
      title: "An Undo waits its turn behind another, and goes once its change can no longer be undone",
      stories: ['spec/app/notices/toasts.md, "Story: Keep an Undo in reach"'],
      phone: (world) => {
        world.settings.timeoutScalePercent = 600;
      },
      async run(capture) {
        const { page, shot, open, press } = capture;
        const undo = page.getByRole("button", { name: "Undo" }).filter({ visible: true });
        const deleteNote = async (title: string) => {
          await page.getByRole("button", { name: "Notes options" }).filter({ visible: true }).first().click();
          await page.getByRole("menuitem", { name: "Select" }).last().click();
          await page.getByRole("button", { name: `Select ${title}` }).or(page.getByRole("checkbox", { name: `Select ${title}` })).first().click();
          await page.getByRole("button", { name: "Delete selected notes" }).click();
          await page.getByRole("alertdialog").or(page.getByRole("dialog")).getByRole("button", { name: "Delete", exact: true }).click();
          await undo.first().waitFor();
        };
        await open("Notes");
        await page.getByRole("button", { name: /Groceries/ }).first().waitFor();
        await deleteNote("Groceries");
        await shot("Groceries deleted: its Undo shows");
        await press("home");
        await open("Calendar");
        await page.waitForTimeout(2000);
        await deleteEvent(page, /Design review/, true);
        await page.waitForTimeout(1000);
        await shot("Design review deleted too: its Undo waits behind the note's, which still shows");
        await undo.first().click();
        await toastOf(page).filter({ hasText: "Design review deleted" }).first().waitFor();
        await page.waitForTimeout(600);
        await shot("the note's Undo tapped: the event's Undo, which waited, shows");
        await undo.first().click();
        await page.waitForTimeout(1500);
        await shot("tapped in turn: Design review is back, nothing left to show");
        await press("home");
        await open("Notes");
        await page.waitForTimeout(1500);
        await deleteNote("Enclave launch");
        await shot("Enclave launch deleted: Undo for a minute, as Android asks");
        const began = Date.now();
        await undo.first().waitFor({ state: "hidden", timeout: 150_000 });
        await page.waitForTimeout(600);
        await shot(`${String(Math.round((Date.now() - began) / 1000))} seconds on: it can no longer be undone, its Undo withdrawn`);
      },
    },
    {
      id: "kept-full",
      title: "Three notices kept, and a fourth pushes out the oldest: Alpha posts each as it reads the run's approval (native-approval.vibe:71)",
      stories: ['spec/app/notices/toasts.md, "Story: Keep what I must not miss"'],
      world: runWaits,
      phone: workflowNotices,
      async run(capture) {
        const { page, shot, open, press, onPhone } = capture;
        await fourRunsWaiting(page);
        const list = page.getByRole("list", { name: "Workflows" });
        const kept = page.getByRole("list", { name: "Notices" }).getByRole("listitem");
        const waiting = page.getByRole("button", { name: "Waiting for approval execution" });
        await open("Workflows");
        await list.waitFor({ timeout: 60_000 });
        for (let at = 0; at < 4; at += 1) {
          for (let step = 0; step < 4 && !(await list.isVisible()); step += 1) {
            await press("back");
            await page.waitForTimeout(800);
          }
          await list.getByRole("button", { name: /^Monthly statement/ }).focus();
          await page.keyboard.press("Enter");
          await waiting.nth(at).waitFor();
          await page.waitForTimeout(600);
          await waiting.nth(at).focus();
          await page.keyboard.press("Enter");
          await page.getByRole("region", { name: "Workflow approval" }).waitFor();
          await page.waitForTimeout(2000);
          await shot(`run ${String(at + 1)} waits for my approval: ${String(await kept.count())} kept`);
          for (let step = 0; step < 4 && !(await list.isVisible()); step += 1) {
            await press("back");
            await page.waitForTimeout(800);
          }
          await onPhone((world, index) => {
            const which = Number(index);
            const notices = world.workflows.nativeNotices;
            const one = notices?.posted[which];
            if (notices === undefined || one === undefined) return;
            notices.tap(one);
            if (notices.pending !== undefined) notices.pending = { ...notices.pending, token: `tap-${String(which)}` };
          }, at);
          await page.getByRole("region", { name: "Workflow approval" }).waitFor({ timeout: 15_000 }).catch(() => undefined);
          await page.waitForTimeout(2000);
          const posted = await page.evaluate(() => {
            const { nativeNotices } = (globalThis as unknown as { alphaCapture: { world: PhoneWorld } }).alphaCapture.world.workflows;
            return `${String(nativeNotices?.posted.length)} posted, ${String(nativeNotices?.consumed.length)} taps taken`;
          });
          await shot(`its notice tapped in Android (${posted}): ${String(await kept.count())} kept`);
        }
        await press("home");
        await homeOf(page).first().waitFor();
        await page.waitForTimeout(6000);
        await shot(`over Home: ${String(await kept.count())} listed, the first pushed out`);
      },
    },
    {
      id: "undo",
      title: "Delete an event, with Undo in reach",
      stories: [
        'spec/app/notices/toasts.md, "Story: Keep an Undo in reach"',
        'spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"',
        'spec/kit/undo.md, "Story: Take it back"',
        'spec/kit/review.md, "Story: Confirm what was shown"',
        'spec/kit/attempt.md, "Story: Do something outside, once"',
      ],
      async run({ page, shot, open }) {
        await open("Calendar");
        await page.waitForTimeout(2000);
        await shot("Calendar with Design review");
        await deleteEvent(page, /Design review/, false);
        await shot("Delete asks first: what goes, from where");
        await page.getByRole("button", { name: "Delete", exact: true }).click();
        await page.getByRole("button", { name: "Undo" }).waitFor();
        await shot("deleted, with Undo");
        await page.waitForTimeout(5000);
        await shot("five seconds on, Undo still there");
        await page.getByRole("button", { name: "Undo" }).click();
        await page.waitForTimeout(1500);
        await shot("Undo: Design review is back");
      },
    },
    {
      id: "deletions",
      title: "Two of Calendar's deletions, one after the other",
      stories: [
        'spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"',
        'spec/app/notices/toasts.md, "Story: Keep an Undo in reach"',
      ],
      async run({ page, shot, open }) {
        await open("Calendar");
        await page.waitForTimeout(2000);
        await deleteEvent(page, /Design review/, true);
        await page.getByRole("button", { name: "Undo" }).waitFor();
        await shot("the first deletion with its Undo");
        await deleteEvent(page, /Deep work/, true);
        await page.getByRole("button", { name: "Undo" }).waitFor();
        await shot("a second deletion: its Undo shows");
        await page.waitForTimeout(12_000);
        await shot("twelve seconds on: the window has closed, Undo has not been withdrawn");
        const began = Date.now();
        const hidden = await page.getByRole("button", { name: "Undo" }).waitFor({ state: "hidden", timeout: 45_000 }).then(() => true, () => false);
        await shot(hidden ? `${String(12 + Math.round((Date.now() - began) / 1000))} seconds on: Undo gone, both deleted` : "57 seconds on: Undo still shows for a deletion long sent");
      },
    },
    {
      id: "deletion-restart",
      title: "A restart while one of Calendar's deletions waits",
      stories: ['spec/app/calendar/deletions.md, "Story: Undo a deletion before it is sent"'],
      async run(capture) {
        const { page, shot, open } = capture;
        await open("Calendar");
        await page.waitForTimeout(2000);
        await deleteEvent(page, /Design review/, true);
        await page.getByRole("button", { name: "Undo" }).waitFor();
        await shot("Design review deleted, Undo showing");
        await restart(capture);
        await capture.open("Calendar");
        await page.waitForTimeout(2500);
        await shot("after the restart: no Undo, asked to keep or delete Design review");
      },
    },
    {
      id: "toast-in-dialog",
      title: "Copy a note's text from its share sheet",
      stories: ['spec/app/notices/toasts.md, "Story: Read a toast before it goes"'],
      async run({ page, shot, open }) {
        await open("Notes");
        await page.getByRole("button", { name: /Enclave launch/ }).first().click();
        await page.getByRole("button", { name: "More" }).click();
        await page.getByRole("menuitem", { name: "Share" }).click();
        await page.waitForTimeout(800);
        await shot("the share sheet");
        await page.getByRole("button", { name: "Copy text" }).click();
        await toastOf(page).waitFor();
        await shot("copied: the sheet closes and the toast shows over the page");
      },
    },
    {
      id: "browser-alerts",
      title: "Browser alerts on and off, kept across a reload",
      device: "browser",
      stories: ['spec/app/notices/browserAlerts.md, "Story: Choose whether Alpha shows browser alerts"'],
      async run(capture) {
        const { page, shot, open } = capture;
        await open("Settings");
        await page.waitForTimeout(1200);
        await notificationSettings(page);
        await shot("Notifications in a browser");
        const alerts = page.getByRole("switch").first();
        await alerts.click();
        await page.waitForTimeout(800);
        await shot("browser alerts turned off");
        await restart(capture);
        await open("Settings");
        await page.waitForTimeout(1200);
        await notificationSettings(page);
        await shot("after a reload the choice is kept");
      },
    },
    {
      id: "collection",
      title: "Let Alpha read other apps' notifications, from Settings",
      stories: [
        'spec/app/notices/collection.md, "Story: Manage collection in Settings"',
        'spec/app/notices/collection.md, "Story: Let Alpha see my notifications"',
        'spec/app/notices/collection.md, "Story: Change owner or restart while collecting"',
      ],
      phone: keptByAndroid,
      async run(capture) {
        const { page, shot, open, onPhone } = capture;
        const showHistory = async (label: string) => {
          await page.getByRole("button", { name: "View local metadata history" }).click();
          await page.waitForTimeout(1200);
          await page.mouse.move(195, 420);
          await page.mouse.wheel(0, 1200);
          await page.waitForTimeout(600);
          await shot(label);
        };
        await open("Settings");
        await page.waitForTimeout(1200);
        await notificationSettings(page);
        await shot("Notifications: other apps off");
        await page.getByRole("switch", { name: /Other apps/ }).click();
        await page.getByRole("alertdialog").or(page.getByRole("dialog")).first().waitFor();
        await shot("review: read notifications from other apps?");
        await page.getByRole("button", { name: "Turn on" }).click();
        await page.waitForTimeout(1200);
        await page.mouse.move(195, 420);
        await page.mouse.wheel(0, 400);
        await page.waitForTimeout(600);
        await shot("collection on, no app chosen: Choose apps under Android access, no app listed");
        await page.getByRole("button", { name: "Choose notification apps" }).click();
        await shot("app choices");
        await page.getByRole("button", { name: /^Add / }).first().click();
        await page.waitForTimeout(1200);
        await shot("News reader chosen, previews off");
        await page.getByRole("switch", { name: /News reader/ }).click();
        await page.getByRole("button", { name: "Allow" }).waitFor();
        await shot("review: allow previews?");
        await page.getByRole("button", { name: "Allow" }).click();
        await page.waitForTimeout(1200);
        await page.getByRole("switch", { name: /History/ }).click();
        await page.getByRole("button", { name: "Turn on" }).waitFor();
        await shot("review: keep notification history?");
        await page.getByRole("button", { name: "Turn on" }).click();
        await page.waitForTimeout(1200);
        await shot("previews and history on");
        await onPhone((world) => {
          world.settings.mirrorHistory.push(
            { id: "h1", appLabel: "News reader", at: Date.now() - 6 * 60_000, state: "posted" },
            { id: "h2", appLabel: "News reader", at: Date.now() - 2 * 60_000, state: "removed" },
          );
        });
        await keepWithAndroid(capture);
        await restart(capture);
        await open("Settings");
        await page.waitForTimeout(1200);
        await notificationSettings(page);
        await shot("after a restart the consent is kept: on, News reader with previews, history on");
        await showHistory("after a restart the history is kept");
        await onPhone((world) => {
          world.voice.organizationId = "org-2";
          world.settings.mirror = { ...world.settings.mirror, revision: "policy-org-2", enabled: false, paused: false, history: false, apps: [] };
          world.settings.mirrorHistory.splice(0);
          (world.voice as unknown as { signedInHere?: () => void }).signedInHere?.();
        });
        await page.waitForTimeout(3500);
        await page.mouse.move(195, 420);
        await page.mouse.wheel(0, -2000);
        await page.waitForTimeout(600);
        await shot("another owner signed in here: the consent, the app and the history are gone, theirs to give");
      },
    },
    {
      id: "collection-states",
      title: "What Settings says of collection as Android changes what it allows",
      stories: [
        'spec/app/notices/collection.md, "Story: Let Alpha see my notifications"',
        'spec/app/notices/collection.md, "Story: Manage collection in Settings"',
      ],
      phone: (world) => {
        world.settings.mirror = { ...world.settings.mirror, enabled: true, history: true, apps: [{ packageName: "example.reader", label: "News reader", preview: true, available: true }] };
        world.settings.mirrorHistory.push({ id: "h1", appLabel: "News reader", at: Date.now() - 20 * 60_000, state: "posted" });
      },
      async run(capture) {
        const { page, shot, open, onPhone } = capture;
        const reader = { packageName: "example.reader", label: "News reader", preview: true, available: true };
        await open("Settings");
        await page.waitForTimeout(1200);
        await notificationSettings(page);
        await shot("collection on, News reader with previews");
        await policyNow(capture, { connected: false });
        await shot("Android has not connected the listener: Waiting");
        await policyNow(capture, { connected: true, accessGranted: false });
        await shot("Android withdrew listener access: No access");
        await policyNow(capture, { accessGranted: true, apps: [{ ...reader, available: false }] });
        await shot("the app is no longer signed the same: Choose again");
        await policyNow(capture, { apps: [reader], historyUnavailable: true });
        await page.mouse.move(195, 420);
        await page.mouse.wheel(0, 1200);
        await page.waitForTimeout(600);
        await shot("the history cannot be read: History Unavailable");
        await policyNow(capture, { historyUnavailable: false });
        await page.getByRole("switch", { name: /Other apps/ }).click();
        await page.waitForTimeout(1500);
        await shot("turned off: collecting stops without asking");
        await onPhone(() => {
          const { Capacitor } = globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> } };
          const native = Capacitor.nativePromise;
          const page = globalThis as unknown as { captureRefuses: boolean; captureHolds?: Promise<void> };
          page.captureRefuses = true;
          Capacitor.nativePromise = (plugin, method, options) => (plugin === "ElizaNotifications" && method === "crossAppStatus"
            ? page.captureRefuses ? Promise.reject(new Error("Notification access status is unavailable. History may need clearing.")) : (page.captureHolds ?? Promise.resolve()).then(() => native(plugin, method, options))
            : native(plugin, method, options));
        });
        await away(page);
        await page.waitForTimeout(1500);
        await shot("Android could not say what it allows: Unavailable, Refresh offered");
        await onPhone(() => {
          const held = globalThis as unknown as { captureRefuses: boolean; captureHolds?: Promise<void>; captureAnswer: () => void };
          held.captureRefuses = false;
          held.captureHolds = new Promise((done) => { held.captureAnswer = done; });
        });
        await page.getByRole("button", { name: "Refresh" }).filter({ visible: true }).last().click();
        await page.waitForTimeout(800);
        await shot("read again: Checking");
        await onPhone(() => { (globalThis as unknown as { captureAnswer: () => void }).captureAnswer(); });
        await page.waitForTimeout(1500);
        await shot("read: collection off");
      },
    },
    {
      id: "listener-access",
      title: "Android withholds notification access",
      stories: ['spec/app/notices/collection.md, "Story: Let Alpha see my notifications"'],
      phone: (world) => {
        world.settings.mirror = { ...world.settings.mirror, accessGranted: false };
      },
      async run({ page, shot, open }) {
        await open("Settings");
        await page.waitForTimeout(1200);
        await notificationSettings(page);
        await shot("notification access is Android's to grant");
      },
    },
    {
      id: "reminder-new",
      title: "Add a reminder of my own in the Reminders app",
      stories: ['spec/app/reminders/editor.md, "Story: Create and edit a reminder safely"'],
      async run({ page, shot }) {
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        await page.getByRole("dialog", { name: "Apps" }).getByRole("button", { name: /Reminders/ }).first().click();
        await page.getByRole("button", { name: "New reminder" }).first().waitFor();
        await shot("no reminders yet");
        await page.getByRole("button", { name: "New reminder" }).first().click();
        await page.getByRole("textbox", { name: "Title" }).fill("Water the plants");
        await shot("a new reminder");
        await page.getByRole("button", { name: "Save" }).click();
        await page.waitForTimeout(1500);
        await shot("Water the plants saved");
      },
    },
    {
      id: "agent-reminders",
      title: "The Reminders app's own banner: one rings, snooze it, and a restart",
      stories: [
        'spec/app/reminders/alerts.md, "Story: Alert on due reminders and act from the banner"',
        'spec/app/reminders/index.md, "Story: Sync with the resident agent and recover across restarts"',
      ],
      world(world) {
        const now = Date.now();
        const today = new Date(now);
        const date = `${String(today.getFullYear())}-${String(today.getMonth() + 1).padStart(2, "0")}-${String(today.getDate()).padStart(2, "0")}`;
        const item = (id: string, title: string, minute: number | null) => ({
          id, listId: "default", title, notes: "", dueDate: minute === null ? null : date, dueMinute: minute, alertMinutes: minute === null ? null : 0,
          recurrence: "none" as const, priority: "none" as const, flagged: false, subtasks: [], completed: false, completedAtMs: null, snoozedUntilMs: null,
          notifiedAtMs: null, agentTaskId: null, revision: 1, createdAtMs: now, updatedAtMs: now,
        });
        world.reminders.items.push(item("rem-1", "Call the dentist", Math.max(0, today.getHours() * 60 + today.getMinutes() - 30)), item("rem-2", "Buy stamps", null));
        world.reminders.version = 1;
      },
      async run(capture) {
        const { page, shot, world } = capture;
        const banner = page.getByRole("alertdialog").first();
        await banner.waitFor();
        await shot("the overdue reminder rings over Home");
        await banner.getByRole("button", { name: "10m" }).click();
        await banner.waitFor({ state: "hidden" });
        await shot("snoozed ten minutes");
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        await page.getByRole("dialog", { name: "Apps" }).getByRole("button", { name: /Reminders/ }).first().click();
        await page.getByRole("button", { name: "New reminder" }).first().waitFor();
        await page.waitForTimeout(1000);
        await shot("the agent's reminders listed");
        const now = Date.now();
        world.reminders.items.push({
          id: "rem-3", listId: "default", title: "Renew the passport", notes: "", dueDate: null, dueMinute: null, alertMinutes: null, recurrence: "none", priority: "none",
          flagged: false, subtasks: [], completed: false, completedAtMs: null, snoozedUntilMs: null, notifiedAtMs: null, agentTaskId: null, revision: 1, createdAtMs: now, updatedAtMs: now,
        });
        world.reminders.version += 1;
        await restart(capture);
        await page.waitForTimeout(1500);
        await shot("after a restart Home again");
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        await page.getByRole("dialog", { name: "Apps" }).getByRole("button", { name: /Reminders/ }).first().click();
        await page.waitForTimeout(2000);
        await shot("after a restart: the one set in chat, the rest picked up");
      },
    },
    {
      id: "toast-over-dialog",
      title: "A toast showing as Clear the problem log? opens moves into the dialog",
      stories: [
        'spec/app/notices/toasts.md, "Story: See a toast over a dialog"',
        'spec/app/notices/toasts.md, "Story: Read a toast before it goes"',
      ],
      phone: slowToastAndAProblem,
      async run(capture) {
        const { page, shot, open } = capture;
        await page.goto(`${page.url().split("?")[0] ?? ""}?tools=1`);
        await capture.home();
        await toastOf(page).waitFor();
        await open("Settings");
        await settingsRow(page, "Developer");
        await settingsRow(page, "Problem log");
        await shot("the toast over the Problem log");
        await page.getByRole("button", { name: "Clear problem log" }).click();
        const dialog = page.getByRole("alertdialog").or(page.getByRole("dialog")).filter({ hasText: "Clear the problem log?" }).first();
        await dialog.locator("[data-alpha-toast-region]").filter({ hasText: /\S/ }).first().waitFor();
        await shot("Clear the problem log? opened: the toast shows inside it");
        await dialog.locator("[data-alpha-toast-region]").filter({ hasText: /\S/ }).first().waitFor({ state: "hidden", timeout: 120_000 });
        await shot("the toast gone, the dialog still open");
        await dialog.getByRole("button", { name: "Cancel" }).click();
        await dialog.waitFor({ state: "hidden" });
        await shot("the dialog closed");
      },
    },
    {
      id: "toast-queue",
      title: "A toast waits behind an Undo, then shows; a toast held while I read it",
      stories: [
        'spec/app/notices/toasts.md, "Story: Keep an Undo in reach"',
        'spec/app/notices/toasts.md, "Story: Read a toast before it goes"',
      ],
      phone: (world) => {
        world.settings.timeoutScalePercent = 600;
      },
      async run({ page, shot, open, press }) {
        await open("Calendar");
        await page.waitForTimeout(2000);
        await deleteEvent(page, /Design review/, true);
        await page.getByRole("button", { name: "Undo" }).waitFor();
        await press("home");
        await homeOf(page).first().waitFor();
        await open("Notes");
        const enclave = page.getByRole("button", { name: /Enclave launch/ }).first();
        await enclave.waitFor();
        await shot("Calendar's Undo toast over the first row of Notes");
        const row = await enclave.boundingBox();
        await enclave.click({ position: { x: 24, y: (row?.height ?? 60) - 6 } });
        await page.getByRole("button", { name: "More" }).click();
        await page.getByRole("menuitem", { name: /^Share/ }).waitFor();
        await shot("the Undo toast over the note's menu, on its Share");
        await page.keyboard.press("ArrowDown");
        await page.keyboard.press("Enter");
        await page.getByRole("button", { name: "Copy text" }).click();
        await page.waitForTimeout(600);
        await shot("Copied waits behind Calendar's Undo");
        await page.getByRole("button", { name: "Undo" }).click();
        await page.waitForTimeout(800);
        await shot("Undo tapped: the waiting toast shows");
        const card = toastOf(page);
        await card.waitFor();
        await card.hover();
        await page.waitForTimeout(16_000);
        await shot("held under my finger sixteen seconds on, past its eleven");
        await page.mouse.move(195, 500);
        await page.waitForTimeout(3000);
        await shot("let go three seconds ago: its whole time has started again");
        await card.waitFor({ state: "hidden", timeout: 60_000 });
        await shot("its time up: gone");
      },
    },
    {
      id: "collection-history",
      title: "Collection paused, resumed, its history viewed and cleared",
      stories: ['spec/app/notices/collection.md, "Story: Manage collection in Settings"'],
      phone: (world) => {
        world.settings.mirror = { ...world.settings.mirror, enabled: true, paused: true, history: true, apps: [{ packageName: "example.reader", label: "News reader", preview: false, available: true }] };
        world.settings.mirrorHistory.push(
          { id: "h1", appLabel: "News reader", at: Date.now() - 20 * 60_000, state: "posted" },
          { id: "h2", appLabel: "News reader", at: Date.now() - 3 * 3_600_000, state: "removed" },
        );
      },
      async run({ page, shot, open }) {
        await open("Settings");
        await page.waitForTimeout(1200);
        await notificationSettings(page);
        await shot("collection paused: Resume offered");
        await page.getByRole("button", { name: "Resume reading notifications" }).click();
        await page.getByRole("heading", { name: "Resume reading notifications?" }).waitFor();
        await shot("review: resume reading notifications?");
        await page.getByRole("button", { name: "Resume", exact: true }).click();
        await page.waitForTimeout(1500);
        await shot("resumed: collection on");
        await page.getByRole("button", { name: "View local metadata history" }).click();
        await page.waitForTimeout(1500);
        await page.mouse.move(195, 420);
        await page.mouse.wheel(0, 1200);
        await page.waitForTimeout(600);
        await shot("the history kept on the phone, listed under Clear");
        await page.getByRole("button", { name: "Clear local metadata history" }).click();
        await page.getByRole("heading", { name: "Clear notification history?" }).waitFor();
        await shot("review: clear notification history?");
        await page.getByRole("button", { name: "Clear", exact: true }).click();
        await page.waitForTimeout(1500);
        await shot("history cleared");
      },
    },
    {
      id: "toast-newer",
      title: "A newer plain toast takes the place of the plain one showing",
      stories: ['spec/app/notices/toasts.md, "Story: Keep an Undo in reach"'],
      phone: clockOnHome,
      async run(capture) {
        const { page, shot } = capture;
        const pass = await frozenToast(capture, 600);
        await shot("Android's refusal of Clock, said in a toast");
        await pull(page);
        for (let step = 0; step < 60 && !(await toastOf(page).filter({ hasText: /notifications/ }).first().isVisible()); step += 1) await pass(50);
        await toastOf(page).filter({ hasText: /notifications/ }).first().waitFor();
        await shot("a moment later Android could not open its shade: that toast takes its place");
      },
    },
    {
      id: "toast-undo-first",
      title: "An Undo takes the place of the plain toast showing",
      stories: ['spec/app/notices/toasts.md, "Story: Keep an Undo in reach"'],
      phone: slowToastAndAProblem,
      async run({ page, shot, open }) {
        await toastOf(page).waitFor();
        await open("Calendar");
        await page.waitForTimeout(2000);
        await shot("a plain toast showing over Calendar");
        await deleteEvent(page, /Design review/, true);
        await page.getByRole("button", { name: "Undo" }).waitFor();
        await page.waitForTimeout(500);
        await shot("Design review deleted: its Undo takes the toast's place");
      },
    },
    {
      id: "toast-waits-newer",
      title: "A plain toast waiting behind an Undo gives way to a newer one",
      stories: ['spec/app/notices/toasts.md, "Story: Keep an Undo in reach"'],
      phone: (world) => {
        localStorage.setItem("alpha.home.tiles", JSON.stringify({ version: 1, tiles: [{ tag: "Own", view: "Notes" }, { tag: "Own", view: "Calendar" }, { tag: "Installed", app: "org.fixture.clock/org.fixture.clock.Main" }] }));
        world.launcher.refusing.set("org.fixture.clock", "disabled");
        world.settings.timeoutScalePercent = 600;
      },
      async run({ page, shot, open, press }) {
        await open("Calendar");
        await page.waitForTimeout(2000);
        await deleteEvent(page, /Design review/, true);
        const undo = page.getByRole("button", { name: "Undo" });
        await undo.waitFor();
        await press("home");
        await homeOf(page).first().waitFor();
        await page.locator('[data-home-tile="app:org.fixture.clock/org.fixture.clock.Main"]').click();
        await page.waitForTimeout(1200);
        await shot("Clock refused: its toast waits behind Calendar's Undo");
        await open("Notes");
        const enclave = page.getByRole("button", { name: /Enclave launch/ }).first();
        const row = await enclave.boundingBox();
        await enclave.click({ position: { x: 24, y: (row?.height ?? 60) - 6 } });
        await page.getByRole("button", { name: "More" }).click();
        await page.getByRole("menuitem", { name: /^Share/ }).waitFor();
        await page.keyboard.press("ArrowDown");
        await page.keyboard.press("Enter");
        await page.getByRole("button", { name: "Copy text" }).click();
        await page.waitForTimeout(800);
        await shot("Copied waits too, in Clock's place");
        await undo.click();
        await toastOf(page).waitFor();
        await page.waitForTimeout(500);
        await shot("Undo tapped: only Copied shows");
        await toastOf(page).waitFor({ state: "hidden", timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot("its time up: Clock's toast never shows");
      },
    },
    {
      id: "kept-over-sheet",
      title: "A kept notice over an open sheet",
      stories: ['spec/app/notices/toasts.md, "Story: Keep what I must not miss"'],
      world: runWaits,
      phone: workflowNotices,
      async run(capture) {
        const { page, shot, press } = capture;
        await waitingRun(capture);
        await press("back");
        await press("back");
        await page.getByRole("button", { name: "Filter workflows" }).click();
        await page.getByRole("radio", { name: "Inactive", exact: true }).waitFor();
        await page.waitForTimeout(6000);
        const kept = page.locator("ul[aria-label='Notices']");
        await shot(`the filter sheet open, the kept notice listed ${await kept.evaluate((list) => list.closest("[role=dialog]") === null) ? "outside it" : "inside it"}, over its controls`);
        const dismiss = await kept.locator("button").first().boundingBox();
        if (dismiss === null) throw new Error("the kept notice draws no Dismiss");
        await page.mouse.click(dismiss.x + dismiss.width / 2, dismiss.y + dismiss.height / 2);
        await page.waitForTimeout(800);
        await shot("its Dismiss tapped over the open sheet: it stays");
      },
    },
    {
      id: "kept-restart",
      title: "A kept notice the owner never dismissed, after a restart",
      stories: ['spec/app/notices/toasts.md, "Story: Keep what I must not miss"'],
      world: runWaits,
      phone: workflowNotices,
      async run(capture) {
        const { page, shot, press } = capture;
        await waitingRun(capture);
        await press("home");
        await homeOf(page).first().waitFor();
        await page.waitForTimeout(6000);
        await shot("kept over Home");
        await restart(capture);
        await page.waitForTimeout(6000);
        await shot("after a restart the run still waits, and no notice is listed");
      },
    },
    {
      id: "collection-trouble",
      title: "A change of collection being applied, then one Android refused, and app choices and history it could not read (NotificationsHostPlugin.java:260-271)",
      stories: ['spec/app/notices/collection.md, "Story: Let Alpha see my notifications"'],
      phone: (world) => {
        world.settings.mirror = { ...world.settings.mirror, enabled: true, history: true, apps: [{ packageName: "example.reader", label: "News reader", preview: false, available: true }] };
      },
      async run(capture) {
        const { page, shot, open, onPhone } = capture;
        const failed = page.getByText("Couldn’t update notification collection");
        const answers = (method: string, refusal: string | null) => onPhone((_world, given) => {
          const [name, said] = given as readonly (string | null)[];
          const { Capacitor } = globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> } };
          const held = globalThis as unknown as { captureNative?: typeof Capacitor.nativePromise; captureLetGo?: () => void };
          const native = (held.captureNative ??= Capacitor.nativePromise.bind(Capacitor));
          Capacitor.nativePromise = async (plugin, asked, options) => {
            if (plugin !== "ElizaNotifications" || asked !== name) return native(plugin, asked, options);
            if (typeof said === "string") throw new Error(said);
            await new Promise<void>((done) => { held.captureLetGo = done; });
            return native(plugin, asked, options);
          };
        }, [method, refusal]);
        const letGo = () => onPhone(() => { (globalThis as unknown as { captureLetGo?: () => void }).captureLetGo?.(); });
        const atTop = async () => {
          await page.mouse.move(195, 420);
          await page.mouse.wheel(0, -2000);
          await page.waitForTimeout(600);
        };
        await open("Settings");
        await page.waitForTimeout(1200);
        await notificationSettings(page);
        await answers("setNotificationPolicy", null);
        await page.getByRole("button", { name: "Remove News reader" }).click();
        await page.waitForTimeout(1500);
        await shot("a change being applied: Other apps saving, the rest held");
        await letGo();
        await page.waitForTimeout(1500);
        await shot("applied: News reader removed");
        const again = async () => {
          await answers("", null);
          await page.getByRole("button", { name: /^Back/ }).filter({ visible: true }).last().click();
          await page.waitForTimeout(800);
          await page.getByRole("button", { name: /^Notifications/ }).filter({ visible: true }).first().click();
          await page.waitForTimeout(1500);
          if (await failed.isVisible()) throw new Error("the last failure is still said");
        };
        await answers("setNotificationPolicy", "Notification settings changed or could not be saved. Refresh Settings.");
        await page.getByRole("switch", { name: /History/ }).click();
        await failed.waitFor();
        await atTop();
        await shot("a change Android refused: Couldn't update notification collection");
        await again();
        await answers("notificationApps", "Notification app choices are unavailable");
        await page.getByRole("button", { name: "Choose notification apps" }).click();
        await failed.waitFor();
        await atTop();
        await shot("the app choices could not be read");
        await again();
        await answers("notificationHistory", "Local notification history is unavailable");
        await page.getByRole("button", { name: "View local metadata history" }).click();
        await failed.waitFor();
        await atTop();
        await shot("the history could not be read");
      },
    },
    {
      id: "collection-signed-out",
      title: "Signed out with nobody after: what Notifications says of collection",
      stories: ['spec/app/notices/collection.md, "Story: Change owner or restart while collecting"'],
      phone: (world) => {
        world.settings.mirror = { ...world.settings.mirror, enabled: true, history: true, apps: [{ packageName: "example.reader", label: "News reader", preview: true, available: true }] };
      },
      async run(capture) {
        const { page, shot, open, onPhone, world } = capture;
        await open("Settings");
        await page.waitForTimeout(1200);
        await notificationSettings(page);
        await shot("signed in: collection on, News reader with previews, history on");
        world.signedIn = false;
        world.residentAvailable = false;
        await onPhone((phone) => {
          phone.signedIn = false;
          phone.settings.mirror = { ...phone.settings.mirror, revision: "policy-signed-out", enabled: false, history: false, apps: [] };
        });
        await away(page);
        await page.waitForTimeout(6000);
        await page.mouse.move(195, 420);
        await page.mouse.wheel(0, 2000);
        await page.waitForTimeout(600);
        await shot("signed out, nobody after: Other apps Unavailable, nothing of the last owner, no word to sign in");
      },
    },
    {
      id: "kept",
      title: "A workflow waiting for approval stays listed until I dismiss it",
      stories: [
        'spec/app/notices/toasts.md, "Story: Keep what I must not miss"',
        'spec/app/workflows/approvals.md, "Story: Answer a run\'s approval on the phone"',
      ],
      world: runWaits,
      phone: workflowNotices,
      async run(capture) {
        const { page, shot, open, press } = capture;
        await waitingRun(capture);
        await shot("a run waits for my approval: its toast, and the notice kept");
        await away(page);
        const kept = page.getByRole("list", { name: "Notices" });
        await kept.waitFor({ timeout: 60_000 });
        await shot("back from another app: the notice still kept");
        await press("home");
        await page.waitForTimeout(8000);
        await shot("over Home, long after any toast would have gone");
        await open("Notes");
        await page.waitForTimeout(1000);
        await shot("still listed over Notes");
        await kept.getByRole("button", { name: /^Dismiss / }).first().click();
        await kept.waitFor({ state: "hidden" });
        await shot("dismissed: the notice is gone");
      },
    },
  ] satisfies Flow[]).map(steady),
  unreachable: [
    {
      story: 'spec/app/notices/collection.md, "Story: Act on another app\'s notification"',
      why: "The rows of other apps, with their Open, Dismiss and Clear all, are drawn only by the shade overlay of src/notices/Shade.tsx, and nothing opens it: openShade (src/notices/Shade.tsx:35) is re-exported by src/notices/index.tsx:7 and called nowhere in apps/app/src outside src/notices.",
    },
    {
      story: 'spec/app/notices/collection.md, "Story: See and dismiss Alpha\'s own notices"',
      why: "Alpha's own rows are drawn only in the same unopened shade overlay, and showOwnNotices (src/notices/collection.vibe:313) has no caller outside src/notices.",
    },
    {
      story: 'spec/app/notices/index.md, "Story: Open what I tapped"',
      why: "No Android notification tap reaches the tap desk: tapNotice (src/notices/notices.vibe:255) and openWaitingTap (:274) are called only by askAboutShadeRow inside the unopened shade, and ElizaReminders.pendingReminderTap is read nowhere in apps/app/src.",
    },
    {
      story: 'spec/app/notices/index.md, "Story: Ask Alpha about a notice"',
      why: "Its review opens only from askAboutShadeRow (src/notices/collection.vibe:365, reached only from src/notices/Shade.tsx:213) or askAboutWaitingTap (src/notices/notices.vibe:283), and neither the shade nor a desk tap is ever reached.",
    },
    {
      story: 'spec/app/notices/index.md, "Story: Change owner or restart with a tap in hand"',
      why: "No tap ever reaches the tap desk (see \"Open what I tapped\": src/notices/notices.vibe:255 has no caller outside src/notices), so there is never a tap in hand to carry over a restart or a change of owner.",
    },
    {
      story: 'spec/app/notices/posting.md, "Story: Be told by Alpha\'s own notices"',
      why: "Alpha never posts a notice of its own: queueNotice (src/notices/posting.vibe:162) and deliverNotice (:171) have no caller outside src/notices, so neither Android's shade nor the page's own rows ever show one.",
    },
    {
      story: 'spec/app/notices/posting.md, "Story: Change owner or restart with a notice out"',
      why: "Nothing queues a notice on the posting desk (queueNotice, src/notices/posting.vibe:162, has no caller outside src/notices), so there is never a notice out to withdraw.",
    },
    ...([
      'spec/app/notices/deletion.md, "Story: Undo a deletion"',
      'spec/app/notices/deletion.md, "Story: See how a deletion ended"',
      'spec/app/notices/deletion.md, "Story: Change owner or restart with a deletion pending"',
      'spec/app/notices/deletions.md, "Story: Delete several things, each with its own Undo"',
      'spec/app/notices/deletions.md, "Story: See how my deletions ended"',
      'spec/app/notices/deletions.md, "Story: Change owner or restart with deletions pending"',
    ] as const).map((story) => ({
      story,
      why: "No area queues a deletion on the notices desk: queueDeletion (src/notices/deletions.vibe:252), restartDeletions (:327), recoverDeletions (:335) and switchDeletionsOwner (:312) have no caller anywhere in apps/app/src, so the \"Deletion queued\" bar of src/notices/UndoBar.tsx:44 never draws. Calendar's deletions run on Calendar's own machine and raise their own Undo toast (src/calendar/deletions.vibe:60), shown under spec/app/calendar/deletions.md.",
    })),
    ...([
      'spec/app/notices/reminder.md, "Story: Have the agent set a reminder"',
      'spec/app/notices/reminder.md, "Story: Be reminded on time"',
      'spec/app/notices/reminder.md, "Story: Complete, snooze, reopen or remove"',
      'spec/app/notices/reminder.md, "Story: Pick up a reminder after a restart"',
      'spec/app/notices/reminders.md, "Story: See my reminders as they are"',
      'spec/app/notices/reminders.md, "Story: Have the agent set reminders"',
      'spec/app/notices/reminders.md, "Story: Act on my reminders"',
      'spec/app/notices/reminders.md, "Story: Pick up reminders after a restart"',
    ] as const).map((story) => ({
      story,
      why: "The notices reminder desk is provided (src/resident.vibe:108) but never driven: readNoticeReminders, createNoticeReminder, ringNoticeReminder, decideNoticeReminder and restartAndRecoverNoticeReminders (src/notices/reminders.vibe:200, :208, :242, :251, :274) have no caller outside that file and src/notices/index.tsx's re-exports. The banner, list and agent sync a person sees are the Reminders app's own (src/reminders/AlertBanner.tsx, spec/app/reminders/), shown by notices/agent-reminders and notices/reminder-new.",
    })),
  ],
};
