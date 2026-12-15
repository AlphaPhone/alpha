import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import type { Page } from "playwright";
import type { ThinWebScreenBridge } from "../../../src/assistant/thin-web-screen.ts";
import { letter } from "../../fakes/inbox.ts";
import type { Scene } from "../../fakes/scene.ts";
import type { AreaFlows, Capture, Flow, PhoneWorld } from "../flow.ts";
import { awayAndBack, launch, selectPicture, standalone } from "../steps.ts";

const list = (page: Page) => page.locator("ul[aria-label='Email messages']");
const row = (page: Page, subject: string) => list(page).locator("button").filter({ has: page.locator("[data-inbox-subject]", { hasText: subject }) }).first();
const dialog = (page: Page) => page.locator("[role=dialog], [role=alertdialog]").last();
const named = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: typeof name === "string" }).first();

/** Inbox opened from its tile on Home, with its first page drawn. */
async function openInbox({ page }: Capture, drawn = true) {
  page.setDefaultTimeout(120_000);
  await launch(page, "Inbox");
  if (drawn) await list(page).locator("button").first().waitFor();
}

/** `item` chosen from the menu `trigger` opens. */
async function menu(page: Page, trigger: string | RegExp, item: string) {
  await named(page, trigger).click();
  await page.getByRole("menuitem", { name: item, exact: true }).or(page.getByRole("menuitemradio", { name: item, exact: true })).first().click();
}

const confirm = (page: Page, name: string) => dialog(page).getByRole("button", { name, exact: true }).last().click();

/** A folder chosen by tapping its chip or its entry under More. */
async function pick(page: Page, name: string) {
  const chip = page.getByRole("group", { name: "Folder" }).getByRole("button", { name, exact: true });
  if (await chip.first().isVisible()) await chip.first().click();
  else await menu(page, /more folders$/i, name);
}

/** A folder chosen, and its first page read. */
async function folder(page: Page, name: string) {
  await pick(page, name);
  await settle(page);
}

/** Requests to `pattern` held at the network until the returned release lets them through. */
async function hold(page: Page, pattern: string | RegExp) {
  let release = () => undefined as void;
  const gate = new Promise<void>((done) => { release = done; });
  await page.route(pattern, async (route) => {
    await gate;
    await route.fallback().catch(() => undefined);
  });
  return async () => {
    release();
    await page.waitForTimeout(500);
    await page.unroute(pattern);
  };
}

/** Gmail's record of an operation refused by Google, as the cloud's wireReceipt answers it (cloud-worker/src/services/google/mail-operations.vibe: rejectionCode "refused"). */
const receipt = (requestId: string, kind: string, state: string) => ({
  version: 1, providerExactlyOnce: false,
  receipt: { requestId, kind, reviewDigest: "a".repeat(64), state, providerResult: null, rejectionCode: "refused", createdAt: "2026-11-01T00:00:00.000Z", dispatchedAt: "2026-11-01T00:00:01.000Z", finishedAt: "2026-11-01T00:00:02.000Z" },
});

/** The next dispatched operation answered by Gmail as `state`, once. */
async function answerNext(page: Page, kind: string, state: string) {
  const pattern = "**/inbox-v1/operations/*/dispatch";
  await page.route(pattern, async (route) => {
    const requestId = /operations\/([^/]+)\/dispatch/u.exec(route.request().url())?.[1] ?? "";
    await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(receipt(requestId, kind, state)) });
    await page.unroute(pattern);
  });
}

/** Gmail's reads of a message and its thread answered with `status` and `error`, or let through again. */
async function failReads(page: Page, failure?: { status: number; error: string }) {
  for (const pattern of ["**/gmail/read**", "**/inbox-v1/thread**"]) {
    await page.unroute(pattern);
    if (failure !== undefined) await page.route(pattern, (route) => route.fulfill({ status: failure.status, contentType: "application/json", body: JSON.stringify({ error: failure.error }) }));
  }
}

/** Settings, Privacy, Inbox, with Load images switched off, then back on Home. */
async function imagesOff(capture: Capture) {
  const { page } = capture;
  await capture.open("Settings");
  for (const title of ["Privacy", "Inbox"]) {
    await page.locator("section[aria-label='Settings'] [data-settings-page]:not([inert]):not([aria-hidden='true'])").last()
      .getByRole("button", { name: new RegExp(`^${title}`) }).first().click();
    await page.waitForTimeout(700);
  }
  const images = page.getByRole("switch", { name: /^Load images/ }).filter({ visible: true }).first();
  await page.getByRole("switch", { name: /^Load images/, checked: true }).waitFor();
  await images.click();
  await page.getByRole("switch", { name: /^Load images/, checked: false }).waitFor();
  await capture.shot("Settings: Load images switched off");
  await homeAgain(capture);
}

/** The accounts Gmail answers, the connected one and a work account beside it. */
async function twoAccounts(page: Page) {
  await page.route("**/eliza/google/accounts**", async (route) => {
    const answer = await route.fetch();
    const [linked] = (await answer.json()) as [{ identity: { email: string }; connectionId: string }];
    await route.fulfill({ response: answer, json: [linked, { ...linked, identity: { email: "work@northpoint.example" }, connectionId: "grant-9" }] });
  });
}

/** A minimal PDF of `pages` pages, each saying its number. */
function pdf(pages: number): Uint8Array<ArrayBuffer> {
  const objects = ["<< /Type /Catalog /Pages 2 0 R >>", `<< /Type /Pages /Kids [${Array.from({ length: pages }, (_, at) => `${String(3 + at * 2)} 0 R`).join(" ")}] /Count ${String(pages)} >>`];
  for (let at = 0; at < pages; at += 1) {
    const stream = `BT /F1 36 Tf 72 700 Td (Term sheet page ${String(at + 1)}) Tj ET`;
    objects.push(`<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 ${String(3 + pages * 2)} 0 R >> >> /Contents ${String(4 + at * 2)} 0 R >>`);
    objects.push(`<< /Length ${String(stream.length)} >>\nstream\n${stream}\nendstream`);
  }
  objects.push("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
  let body = "%PDF-1.4\n";
  const offsets = objects.map((object, at) => {
    const offset = body.length;
    body += `${String(at + 1)} 0 obj\n${object}\nendobj\n`;
    return offset;
  });
  const xref = body.length;
  body += `xref\n0 ${String(objects.length + 1)}\n0000000000 65535 f \n${offsets.map((offset) => `${String(offset).padStart(10, "0")} 00000 n \n`).join("")}`;
  body += `trailer\n<< /Size ${String(objects.length + 1)} /Root 1 0 R >>\nstartxref\n${String(xref)}\n%%EOF\n`;
  return new TextEncoder().encode(body);
}

/** `text` on screen, past any copy of it a layer behind hides. */
const seen = (page: Page, text: string) => page.getByText(text).filter({ visible: true }).first().waitFor();

/** Past the list's loading state. */
async function settle(page: Page) {
  await page.waitForTimeout(600);
  await page.getByText(/^Loading /).first().waitFor({ state: "hidden" });
}

/** The messages named chosen in selection mode. */
async function choose(page: Page, ...subjects: string[]) {
  await menu(page, "Mail options", "Select emails");
  for (const subject of subjects) await row(page, subject).click();
}

/** A left swipe across the row of `subject`, as a finger draws it. */
async function swipe(page: Page, subject: string) {
  const box = await row(page, subject).boundingBox();
  if (box === null) throw new Error(`no row ${subject}`);
  const y = box.y + box.height / 2;
  await page.mouse.move(box.x + box.width - 30, y);
  await page.mouse.down();
  await page.mouse.move(box.x + box.width - 200, y, { steps: 10 });
  await page.mouse.up();
}

/** A new message open in the composer, its words typed in, and kept on the phone. */
async function compose(page: Page, words: { to?: string; subject?: string; text?: string }) {
  await named(page, "Compose").click();
  if (words.to !== undefined) {
    await page.getByRole("textbox", { name: "To" }).fill(words.to);
    await page.keyboard.press("Enter");
  }
  if (words.subject !== undefined) await page.getByRole("textbox", { name: "Subject" }).fill(words.subject);
  if (words.text !== undefined) await page.getByRole("textbox", { name: "Message", exact: true }).fill(words.text);
  await page.waitForTimeout(2600);
}

/** Gmail's requests lost on the way, as when the phone is offline, or let through again. */
async function offline(page: Page, lost: boolean) {
  if (lost) await page.route("**/eliza/google/**", (route) => route.abort("internetdisconnected"));
  else await page.unroute("**/eliza/google/**");
}

/** Back on Home, past the screen open. */
async function homeAgain({ press, page }: Capture) {
  await press("home");
  await page.waitForTimeout(1500);
}

/** Reopening Inbox and foregrounding its standalone task both cause a fresh account check. */
async function reopenInbox(capture: Capture, drawn = true) {
  if (standalone(capture.page, "Inbox")) await awayAndBack(capture.page, 1500);
  else await homeAgain(capture);
  await openInbox(capture, drawn);
}

const inboxCard = (page: Page) => page.getByRole("region", { name: "Your day" }).getByRole("button", { name: /^Inbox, \d+\+? unread/ });

/** Home's row of cards turned until the mail card is on screen. */
async function mailCard(page: Page) {
  const box = await page.getByRole("region", { name: "Your day" }).boundingBox();
  if (box === null) throw new Error("Home draws no row of cards");
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  const card = inboxCard(page);
  for (let turn = 0; turn < 8; turn += 1) {
    const at = await card.boundingBox();
    if (at !== null && at.x >= 0 && at.x + at.width <= 392) return;
    await page.mouse.wheel(300, 0);
    await page.waitForTimeout(400);
  }
}

/** Home's row of cards turned to its end, past every card it draws. */
async function cardsEnd(page: Page) {
  const box = await page.getByRole("region", { name: "Your day" }).boundingBox();
  if (box === null) throw new Error("Home draws no row of cards");
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  for (let turn = 0; turn < 8; turn += 1) {
    await page.mouse.wheel(400, 0);
    await page.waitForTimeout(250);
  }
  await page.waitForTimeout(600);
}

/** The Android notice of a message tapped, as the native Gmail worker hands it over once it has checked it. */
const tap = (onPhone: Capture["onPhone"], notice: { token: string; messageId: string; threadId: string; question?: boolean }) => onPhone((world, tapped) => {
  const notices = world.inbox.notices;
  if (notices?.selection === undefined || notices.enter === undefined || typeof tapped !== "object" || tapped === null || Array.isArray(tapped)) throw new Error("no mail watch");
  notices.enter({ ...notices.selection, generation: "capture", ...(tapped as { token: string; messageId: string; threadId: string }) });
}, notice);

const text = (body: string) => new TextEncoder().encode(body);
const agenda = "Agenda for Friday\n\n1. Term sheet changes\n2. Board seat\n3. Next steps";
const fullGrant = ["google.basic_identity", "google.gmail.triage", "google.gmail.send", "google.gmail.manage"] as const;

const workMail = [
  letter(81, "All hands moved to Thursday", ["INBOX", "UNREAD"], "The all hands is on Thursday at 10 this week.", "Priya Nair <priya@northpoint.example>", Date.now() - 600_000),
  letter(82, "Expense report approved", ["INBOX"], "Your October expenses were approved.", "Finance <finance@northpoint.example>", Date.now() - 1_200_000),
];

/** Two accounts connected, the work account with mail of its own. */
async function twoMailboxes(page: Page) {
  await twoAccounts(page);
  await page.route(/gmail\/search/u, (route) => {
    const grant = new URL(route.request().url()).searchParams.get("grantId");
    return grant === "grant-9"
      ? route.fulfill({ json: { messages: workMail.map(({ card }) => ({ ...card, hasAttachments: false })), nextPageToken: null, syncedAt: "2026-11-01T00:00:00Z", mailboxHistoryId: "1", supportsSpamTrash: true } })
      : route.fallback();
  });
}

/** One method of a native plugin left unanswered until the returned release lets its calls through. */
async function holdNative(page: Page, plugin: string, method: string) {
  await page.evaluate(([name, asked]) => {
    const held = globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> }; captureRelease: () => void };
    const before = held.Capacitor.nativePromise;
    const gate = new Promise<void>((done) => { held.captureRelease = done; });
    held.Capacitor.nativePromise = (one, call, options) => (one === name && call === asked ? gate.then(() => before(one, call, options)) : before(one, call, options));
  }, [plugin, method] as const);
  return () => page.evaluate(() => { (globalThis as unknown as { captureRelease: () => void }).captureRelease(); });
}

/** The phone's storage refusing to write drafts, as when it has no room for them, or writing them again. */
const refuseDrafts = (page: Page, refuse: boolean) => page.evaluate((refusing) => {
  const held = globalThis as unknown as { captureRefusing?: boolean };
  const write = Object.getOwnPropertyDescriptor(Storage.prototype, "setItem")?.value as (this: Storage, key: string, value: string) => void;
  if (held.captureRefusing === undefined) {
    Storage.prototype.setItem = function refused(this: Storage, key: string, value: string) {
      if (held.captureRefusing === true && key.startsWith("alpha/inbox/letter")) throw new DOMException("full", "QuotaExceededError");
      write.call(this, key, value);
    };
  }
  held.captureRefusing = refusing;
}, refuse);

/** Alpha opened again from what the phone kept, as after a restart. */
async function restarted(page: Page) {
  await page.reload({ waitUntil: "domcontentloaded", timeout: 300_000 });
  await list(page).or(page.getByRole("textbox", { name: "Message" })).filter({ visible: true }).first().waitFor();
}

/** Ask Alpha's last reply offered into an email. */
async function offerReply(page: Page, asked: string) {
  await named(page, "Open conversation").click();
  await page.getByRole("textbox", { name: "Message Alpha" }).fill(asked);
  await named(page, "Send").click();
  await page.waitForTimeout(6000);
  await page.locator("article[aria-label='Alpha'] [data-alpha-message-text]").last().click({ position: { x: 20, y: 12 } });
  await page.waitForTimeout(800);
  await page.getByRole("menuitem", { name: "Use in email" }).click();
  await dialog(page).waitFor();
}

const file = (name: string, mib: number) => ({ name, mimeType: "application/octet-stream", buffer: Buffer.alloc(mib * 1024 * 1024) });

/** The page's file picker opened from the composer, waiting for the owner to choose. */
async function picker(page: Page) {
  const chooser = page.waitForEvent("filechooser");
  await named(page, "Attach file").click();
  return chooser;
}

/** A photo on the phone that can be attached, its picture as the gallery gives it. */
const photoForEmail = (world: Parameters<NonNullable<Flow["phone"]>>[0]) => {
  const pixel = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jP1sAAAAASUVORK5CYII=";
  world.photos.selectedPicture = (picture) => {
    const found = world.photos.rows.find((one) => one.id === picture.id);
    return Promise.resolve({ name: found?.name ?? "Photo.png", mimeType: "image/png", size: 68, dataBase64: pixel });
  };
  world.photos.rows.unshift({ ...world.photos.rows[0], id: "m:external_primary:i:99", name: "Site visit.png", owned: true, kind: "image", image: `data:image/png;base64,${pixel}`, date: Date.now() - 60_000, width: 1200, height: 800, size: 240_000, revision: "rev-image-99", mutationRevision: "rev-image-99" });
};

/** The photo handed from Photos to Inbox. */
async function handPhoto(capture: Capture) {
  const { page } = capture;
  await homeAgain(capture);
  await capture.open("Photos");
  const back = page.getByRole("button", { name: "Site visit.png" }).first();
  if (await back.isVisible()) await back.click();
  await named(page, "Photo actions").or(back).first().waitFor();
  if (await back.isVisible()) await back.click();
  await named(page, "Photo actions").click();
  await page.getByRole("menuitem", { name: "Email", exact: true }).click();
  await dialog(page).waitFor();
}

const serveBanner = (page: Page) => page.route("https://images.mail.test/**", (route) => route.fulfill({ status: 200, contentType: "image/svg+xml", body: '<svg xmlns="http://www.w3.org/2000/svg" width="320" height="80"><rect width="320" height="80" fill="#1d4ed8"/><text x="20" y="50" fill="#fff" font-size="28">Bank</text></svg>' }));

async function openFormatted(capture: Capture) {
  await openInbox(capture);
  await row(capture.page, "Your account needs attention").click();
  await capture.page.locator("iframe[title='Formatted email']").waitFor();
  await capture.page.waitForTimeout(1500);
}

async function openCompose(capture: Capture) {
  await openInbox(capture);
  await named(capture.page, "Compose").click();
  await capture.page.getByRole("textbox", { name: "Subject" }).waitFor();
}

async function reviewBetaSend(capture: Capture, waitDialog = true) {
  await openInbox(capture);
  await compose(capture.page, { to: "sam@okafor.example", subject: "Beta build notes", text: "Build 0.9 goes out Thursday." });
  await named(capture.page, "Send email").click();
  if (waitDialog) await dialog(capture.page).waitFor();
}

async function refuseBetaSend(capture: Capture) {
  await reviewBetaSend(capture);
  await answerNext(capture.page, "send", "rejected");
  await confirm(capture.page, "Send");
}

async function saveOnboardingDraft(capture: Capture) {
  await openInbox(capture);
  await compose(capture.page, { to: "maya@lumen.example", subject: "Onboarding copy", text: "First pass at the onboarding copy." });
  await menu(capture.page, "Draft actions", "Save to Gmail");
}

async function holdOnboardingSave(capture: Capture) {
  await saveOnboardingDraft(capture);
  const release = await hold(capture.page, "**/inbox-v1/operations/*/dispatch");
  await confirm(capture.page, "Save");
  await seen(capture.page, "Saving to Gmail");
  await capture.shot("the save in flight: Saving to Gmail");
  return release;
}

async function clashGmailDraft({ page, world }: Capture) {
  const [id, saved] = [...world.inbox.drafts.entries()][0] ?? [];
  if (id === undefined || saved === undefined) throw new Error("no Gmail draft");
  world.inbox.drafts.set(id, { ...saved, providerDigest: "e".repeat(64), content: { ...saved.content, bodyText: "Maya changed this in Gmail on her laptop." } });
  await menu(page, "Draft actions", "Check Gmail copy");
  await page.waitForTimeout(2500);
}

const remoteDrafts = (world: Scene) => {
  world.inbox.drafts.set("remote-1", { id: "remote-1", messageId: "remote-message-1", providerDigest: "a".repeat(64), content: { to: ["guest@example.test"], cc: [], bcc: [], subject: "Speaker invitation", bodyText: "Would you speak at our March meetup?", plainText: true, threaded: false, attachmentCount: 0 } });
  world.inbox.drafts.set("remote-2", { id: "remote-2", messageId: "remote-message-2", providerDigest: "b".repeat(64), content: { to: ["team@example.test"], cc: [], bcc: [], subject: "Formatted newsletter", bodyText: "Rich text Alpha cannot open whole", plainText: false, threaded: false, attachmentCount: 2 } });
};

async function swipeToUndo(page: Page, subject: string) {
  await swipe(page, subject);
  await dialog(page).waitFor();
  await confirm(page, "Yes");
  await named(page, "Undo").waitFor();
}

const consentPending = (world: Scene) => {
  world.inbox.google = undefined;
  world.inbox.consent = { authUrl: "https://accounts.google.com/o/oauth2/v2/auth?state=alpha-capture", requests: [], opened: [] };
};

const consentPhone = (world: PhoneWorld) => {
  world.inbox.consent = { authUrl: "https://accounts.google.com/o/oauth2/v2/auth?state=alpha-capture", requests: [], opened: [] };
};

async function openDisconnected(capture: Capture) {
  await openInbox(capture, false);
  await seen(capture.page, "Google will ask for access");
}

async function openTermSheet(capture: Capture) {
  await openInbox(capture);
  await row(capture.page, "Revised term sheet").click();
  await seen(capture.page, "Need your eyes by Friday");
}

async function saveTermSheetOffline(capture: Capture) {
  const { page } = capture;
  await openTermSheet(capture);
  await page.waitForTimeout(1500);
  await named(page, "Back to the list").click();
  await offline(page, true);
  await menu(page, "Mail options", "Refresh");
}

function longTermSheet(world: Scene, read = false) {
  world.inbox.threadPageSize = 2;
  const sheet = world.inbox.mail.find(({ card }) => card.id === "g1");
  if (sheet === undefined) throw new Error("no term sheet");
  if (read) sheet.card = { ...sheet.card, labels: ["INBOX"], isUnread: false };
  const at = Date.parse(sheet.card.receivedAt);
  [["Could you send the revised version before Friday?", "You <you@gmail.example>"], ["Sending it over this afternoon.", "Jordan Park <jordan@northpoint.example>"], ["Counsel wants the board language first.", "You <you@gmail.example>"], ["Understood, board language attached first.", "Jordan Park <jordan@northpoint.example>"]]
    .forEach(([body = "", from = ""], step) => {
      const earlier = letter(60 + step, "Revised term sheet", ["INBOX"], body, from, at - (4 - step) * 3_600_000);
      world.inbox.mail.push({ ...earlier, card: { ...earlier.card, threadId: "t1" } });
    });
}

async function breakDraftStorage(capture: Capture, clock = false) {
  const { page } = capture;
  await openInbox(capture);
  await compose(page, { to: "sam@okafor.example", subject: "Notes for Monday", text: "Three things for Monday." });
  await page.waitForTimeout(1500);
  const ids = await page.evaluate(() => {
    const kept = localStorage.getItem("alpha/inbox/letter-ids");
    localStorage.setItem("alpha/inbox/letter-ids", "{");
    return kept;
  });
  if (ids === null) throw new Error("no drafts kept");
  if (clock) await page.clock.install();
  await page.reload({ waitUntil: "domcontentloaded", timeout: 300_000 });
  await seen(page, "Local draft storage unavailable");
  return ids;
}

const flows: Flow[] = [
  {
    id: "list",
    title: "The Inbox list, every folder, and reading further back",
    stories: ['spec/app/inbox/index.md, "Story: See my mail"', 'spec/app/inbox/index.md, "Story: Read further back"'],
    world(world) {
      for (let at = 10; at <= 30; at += 1) world.inbox.mail.push(letter(at, `Weekly digest ${String(at)}`, ["INBOX"], `Highlights of week ${String(at)} from the team, with links and notes.`, "Northpoint Digest <digest@northpoint.example>", Date.UTC(2026, 9, at)));
      world.inbox.mail.push(letter(40, "A very long subject line that keeps going well past the width of a phone screen to see how it is cut", ["INBOX", "STARRED"], "Body", "Someone With A Remarkably Long Display Name <long.name@a-very-long-domain-name.example>", Date.UTC(2026, 9, 9)));
    },
    async run(capture) {
      const { page, shot } = capture;
      await page.route("**/gmail/search**pageToken=**", async (route) => {
        const answer = await route.fetch();
        await route.fulfill({ response: answer, json: { ...((await answer.json()) as object), mailboxHistoryId: "999" } });
      });
      await openInbox(capture);
      await shot("Inbox, newest first, unread in bold, paperclips on two");
      const box = await list(page).boundingBox();
      if (box === null) throw new Error("no list");
      await page.mouse.move(box.x + box.width / 2, box.y + 200);
      await page.mouse.wheel(0, 900);
      await shot("further down the first page");
      await page.mouse.wheel(0, 3000);
      await named(page, "Load more").waitFor();
      await shot("the end of the first page, Load more offered");
      await named(page, "Load more").click();
      await page.waitForTimeout(2000);
      await page.mouse.wheel(0, 3000);
      await shot("the second page read, newer mail not yet shown");
      await page.mouse.wheel(0, -8000);
      await shot("back at the top: newer mail may be missing");
      for (const name of ["Sent", "Archive", "Starred", "All mail", "Drafts", "Spam", "Trash", "Inbox"]) {
        await folder(page, name);
        await shot(`${name} folder`);
      }
      await named(page, /more folders$/i).click();
      await shot("the More folders menu");
      await page.keyboard.press("Escape");
    },
  },
  {
    id: "search",
    title: "Search mail, a search with no match, emptied, kept through a restart, and Back",
    stories: ['spec/app/inbox/index.md, "Story: See my mail"'],
    async run(capture) {
      const { page, shot, press } = capture;
      const field = page.getByRole("searchbox", { name: "Search mail" }).or(page.getByRole("textbox", { name: "Search mail" })).first();
      await openInbox(capture);
      await named(page, "Search email").click();
      await shot("search open, keyboard ready");
      await field.fill("tacos");
      await shot("a search typed, not yet asked");
      await page.keyboard.press("Enter");
      await row(page, "Dinner Friday?").waitFor();
      await shot("one message matches tacos");
      await field.fill("");
      await settle(page);
      await row(page, "Standup notes").waitFor();
      await shot("the search emptied: Inbox read without it, the field still open");
      await field.fill("quarterly forecast");
      await page.keyboard.press("Enter");
      await seen(page, "No messages match this search");
      await shot("no message matches");
      await press("back");
      await page.waitForTimeout(1500);
      await shot("Back shows Inbox without the search");
      await folder(page, "Spam");
      await named(page, "Search email").click();
      await page.getByRole("searchbox", { name: "Search mail" }).or(page.getByRole("textbox", { name: "Search mail" })).first().fill("prize");
      await page.keyboard.press("Enter");
      await row(page, "Win a prize").waitFor();
      await shot("searching Spam");
      await restarted(page);
      await page.waitForTimeout(2500);
      await shot("after a restart: Spam still searched for prize, the field open with its words");
      await field.fill("");
      await settle(page);
      await page.waitForTimeout(1000);
      await shot("the kept search emptied: Spam without it");
    },
  },
  {
    id: "read",
    title: "Read a message, its thread, a link and its attachments",
    stories: ['spec/app/inbox/message.md, "Story: Read a message"', 'spec/app/inbox/marking.md, "Story: Mark mail read or unread"', 'spec/app/inbox/message.md, "Story: Stay safe with what a message carries"'],
    world(world) {
      const sheet = world.inbox.mail.find(({ card }) => card.id === "g1");
      if (sheet === undefined) throw new Error("no term sheet");
      sheet.body += "\n\nThe data room is at https://northpoint.test/room";
      sheet.files = [...sheet.files, { partId: "2", name: "agenda.txt", mimeType: "text/plain", size: text(agenda).byteLength, supported: true }];
      sheet.attachmentData = { "2": text(agenda) };
      const earlier = letter(0, "Revised term sheet", ["SENT"], "Could you send the revised version before Friday?", "You <you@gmail.example>", Date.parse(sheet.card.receivedAt) - 3_600_000);
      world.inbox.mail.push({ ...earlier, card: { ...earlier.card, threadId: "t1" } });
    },
    phone: (world) => {
      world.inbox.pickerCancels = 1;
    },
    async run(capture) {
      const { page, shot } = capture;
      await openTermSheet(capture);
      await shot("the term sheet open, last of a thread of two");
      await page.mouse.wheel(0, 600);
      await shot("the end of the message: link and attachments");
      const earlier = page.locator("[aria-label='Conversation'] button").filter({ hasText: "Could you send" }).first();
      if ((await earlier.count()) > 0) {
        await earlier.click();
        await seen(page, "Could you send the revised version");
        await shot("the earlier message of the thread");
        await page.locator("[aria-label='Conversation'] button").filter({ hasText: "Attached is the revised" }).first().click();
        await page.waitForTimeout(1500);
      }
      await named(page, "https://northpoint.test/room").click();
      await shot("the link reviewed before it opens");
      await page.keyboard.press("Escape");
      await named(page, /agenda\.txt/).click();
      await shot("opening agenda.txt reviewed first");
      await confirm(page, "Open");
      await page.getByLabel("Attachment contents").waitFor();
      await shot("agenda.txt open");
      await confirm(page, "Save as…");
      await page.waitForTimeout(1500);
      await shot("saving cancelled in the picker");
      await confirm(page, "Save as…");
      await dialog(page).getByText("Saved.").waitFor();
      await shot("agenda.txt saved");
      await confirm(page, "Close");
      await named(page, /Term sheet v3\.pdf/).click();
      await confirm(page, "Open");
      await page.waitForTimeout(2500);
      await shot("a PDF Gmail cannot give: the open fails");
      await page.keyboard.press("Escape");
      await menu(page, "More actions", "Mark unread");
      await page.waitForTimeout(1500);
      await shot("marked unread");
      await named(page, "Back to the list").click();
      await page.waitForTimeout(1500);
      await shot("back in the list, the term sheet unread again");
    },
  },
  {
    id: "carries",
    title: "A formatted email: images held back and a link that lies",
    stories: ['spec/app/inbox/message.md, "Story: Stay safe with what a message carries"'],
    world(world) {
      const html = letter(50, "Your account needs attention", ["INBOX", "UNREAD"], "Your account needs attention. Sign in at bank.example/login", "Bank Security <security@bank-alerts.example>", Date.now() - 60_000);
      html.html = '<div style="font-family:sans-serif"><h2>Your account needs attention</h2><p><img src="https://images.mail.test/banner.png" width="320" height="80" alt="Bank banner"></p><p>We noticed a sign-in from a new device. Please confirm it at <a href="https://evil.test/steal">bank.example/login</a>.</p><p>Or visit <a href="http://plain.example/help">our help page</a>.</p><p>Thanks,<br>Security team</p></div>';
      world.inbox.mail.push(html);
    },
    async run(capture) {
      const { page, shot } = capture;
      await serveBanner(page);
      await openFormatted(capture);
      await shot("the formatted email as it opens");
      const images = named(page, "Show images");
      if ((await images.count()) > 0) {
        await images.click();
        await page.waitForTimeout(1500);
        await shot("images shown");
      }
      await page.mouse.move(195, 420);
      await page.mouse.wheel(0, 800);
      await shot("the end of the formatted email");
      await page.frameLocator("iframe[title='Formatted email']").getByRole("link", { name: "bank.example/login" }).click();
      await page.waitForTimeout(1000);
      await shot("the link's words and its address differ: warned");
      await page.keyboard.press("Escape");
      await page.waitForTimeout(800);
      await page.frameLocator("iframe[title='Formatted email']").getByText("our help page").click();
      await page.waitForTimeout(1000);
      await shot("a plain http link stays text");
    },
  },
  {
    id: "ask-alpha",
    title: "Ask Alpha about the message on screen",
    stories: ['spec/app/inbox/message.md, "Story: Ask Alpha about a message"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await row(page, "Dinner Friday?").click();
      await seen(page, "tacos at ours");
      const ask = async () => {
        const direct = page.getByRole("toolbar", { name: "Message" }).getByRole("button", { name: "Ask Alpha" });
        if ((await direct.count()) > 0) await direct.click();
        else await menu(page, "More actions", "Ask Alpha");
      };
      if (standalone(page, "Inbox")) {
        await capture.onPhone((phone) => { phone.launcher.overlay = { opened: false, requests: [] }; });
        await shot("The selected message in standalone Inbox");
        await ask();
        await dialog(page).getByRole("button", { name: "Open chat" }).waitFor();
        await shot("Inbox offers system chat without sharing the message");
        await confirm(page, "Cancel");
        await dialog(page).waitFor({ state: "hidden" });
        await capture.onPhone((phone) => {
          if (phone.launcher.overlay?.requests.length !== 0) throw new Error("Cancellation opened chat");
        });
        await ask();
        await confirm(page, "Open chat");
        await dialog(page).getByRole("button", { name: "Try again" }).waitFor();
        await shot("The overlay is unavailable and can be retried");
        await capture.onPhone((phone) => {
          if (phone.launcher.overlay?.requests.length !== 1) throw new Error("Expected one system chat request");
          phone.launcher.overlay.opened = true;
        });
        await confirm(page, "Try again");
        await dialog(page).waitFor({ state: "hidden" });
        await capture.onPhone((phone) => {
          const calls = phone.launcher.overlay?.requests;
          if (calls?.length !== 2 || !calls.every((call) => typeof call === "object" && call !== null
            && "entrySource" in call && call.entrySource === "inbox" && "startVoice" in call && call.startVoice === false
            && Object.keys(call).length === 2)) throw new Error("System chat must open without a query, voice, or mail data");
        });
        if (capture.world.ask.said.length) throw new Error("The thin app sent a chat turn");
        await seen(page, "tacos at ours");
        await shot("The system accepted the request and the email stays in Inbox");
        return;
      }
      await ask();
      await dialog(page).getByText("Share this email with Alpha?").waitFor();
      await shot("asked first: share this email with Alpha?");
      await confirm(page, "Cancel");
      await page.waitForTimeout(1200);
      await shot("cancelled: nothing shared");
      await capture.press("back");
      await page.waitForTimeout(1200);
      await ask();
      await confirm(page, "Add to chat");
      await page.getByRole("textbox", { name: "Message Alpha" }).waitFor();
      await shot("the email in the chat, ready for a question");
      await page.getByRole("textbox", { name: "Message Alpha" }).fill("Should I bring anything on Friday?");
      await named(page, "Send").click();
      await page.waitForTimeout(4000);
      await shot("Alpha answers about the email");
    },
  },
  {
    id: "choose",
    title: "Choose messages, star them and mark them read",
    stories: ['spec/app/inbox/index.md, "Story: Choose messages"', 'spec/app/inbox/sending.md, "Story: Change the stars or read state of selected mail"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await menu(page, "Mail options", "Select emails");
      await shot("selection mode, nothing chosen");
      await row(page, "Notes for the 3:00 review").click();
      await row(page, "Dinner Friday?").click();
      await shot("two chosen");
      await named(page, "Mail options").click();
      await shot("what can be done with them");
      await page.getByRole("menuitem", { name: "Select all shown" }).click();
      await shot("every message shown chosen");
      await menu(page, "Mail options", "Deselect all");
      await row(page, "Notes for the 3:00 review").click();
      await row(page, "Dinner Friday?").click();
      await menu(page, "Mail options", "Star");
      await shot("starring two, reviewed first");
      await confirm(page, "Yes");
      await page.waitForTimeout(2500);
      await shot("starred");
      await folder(page, "Starred");
      await shot("Starred holds them");
      await choose(page, "Notes for the 3:00 review", "Dinner Friday?");
      await menu(page, "Mail options", "Mark as read");
      await shot("marking two read, reviewed first");
      await confirm(page, "Yes");
      await page.waitForTimeout(2500);
      await shot("marked read");
    },
  },
  {
    id: "archive-undo",
    title: "Swipe to archive, Undo, Trash, and restore",
    stories: ['spec/app/inbox/sending.md, "Story: Archive or trash mail, with Undo"', 'spec/app/inbox/sending.md, "Story: Restore mail I archived or trashed"', 'spec/app/inbox/index.md, "Story: Choose messages"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await swipe(page, "Standup notes");
      await dialog(page).waitFor();
      await shot("a left swipe asks to archive that one message");
      await confirm(page, "Yes");
      await page.waitForTimeout(800);
      await shot("archived, held with Undo");
      await named(page, "Undo").click();
      await page.waitForTimeout(1500);
      await shot("undone: back in Inbox, nothing sent");
      await choose(page, "Dinner Friday?");
      await menu(page, "Mail options", "Move to Trash");
      await shot("moving one to Trash, reviewed first");
      await confirm(page, "Yes");
      await page.waitForTimeout(11_500);
      await shot("the undo window passed: moved to Trash");
      await folder(page, "Trash");
      await shot("Trash holds it");
      await choose(page, "Dinner Friday?");
      await menu(page, "Mail options", "Restore from Trash");
      await shot("restoring from Trash, reviewed first");
      await confirm(page, "Yes");
      await page.waitForTimeout(2500);
      await shot("restored from Trash");
      await folder(page, "Inbox");
      await swipe(page, "Standup notes");
      await confirm(page, "Yes");
      await page.waitForTimeout(11_500);
      await shot("archived for good, Restore offered");
      await folder(page, "Archive");
      await choose(page, "Standup notes");
      await menu(page, "Mail options", "Restore to Inbox");
      await confirm(page, "Yes");
      await page.waitForTimeout(2500);
      await shot("restored to Inbox from Archive");
    },
  },
  {
    id: "change-unknown",
    title: "An archive whose answer is lost: the list may be out of date",
    stories: ['spec/app/inbox/sending.md, "Story: Archive or trash mail, with Undo"', 'spec/app/inbox/index.md, "Story: Choose messages"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await page.route("**/inbox-v1/operations/*/dispatch", (route) => route.abort("connectionreset"));
      await swipe(page, "Standup notes");
      await confirm(page, "Yes");
      const release = await hold(page, "**/gmail/search**");
      await page.waitForTimeout(12_000);
      await shot("the archive's answer never came: unknown, Dismiss, the list may be out of date");
      await page.unroute("**/inbox-v1/operations/*/dispatch");
      const dismiss = named(page, "Dismiss");
      if ((await dismiss.count()) > 0) await dismiss.click();
      await page.waitForTimeout(800);
      await shot("dismissed: the list still says it may be out of date");
      await release();
      await page.waitForTimeout(2500);
      await shot("the list read again: the notice gone");
    },
  },
  {
    id: "compose-send",
    title: "Write a new email with people and a file, review it, send it",
    stories: [
      'spec/app/inbox/drafts.md, "Story: Write a message"', 'spec/app/inbox/letter.md, "Story: Begin a draft"', 'spec/app/inbox/letter.md, "Story: Change a draft"',
      'spec/app/inbox/adding.md, "Story: Add files and people to my draft"', 'spec/app/inbox/sending.md, "Story: Send a draft I reviewed"',
      'spec/app/inbox/drafts.md, "Story: Hand a draft to an operation and hear how it ended"', 'spec/app/inbox/access.md, "Story: Tell who acts"',
    ],
    async run(capture) {
      const { page, shot } = capture;
      await openCompose(capture);
      await shot("a new email, empty");
      await page.getByRole("textbox", { name: "To" }).fill("sam@");
      await page.keyboard.press("Enter");
      await page.waitForTimeout(800);
      await shot("an address Gmail would not accept, marked");
      const remove = page.getByRole("button", { name: "Remove invalid address sam@" });
      if ((await remove.count()) > 0) await remove.first().click();
      await named(page, "Choose contacts").click();
      await page.waitForTimeout(2000);
      await shot("the phone's contacts with their addresses");
      await page.locator("[aria-label='Contact addresses'] button").first().click();
      await page.waitForTimeout(800);
      await page.getByRole("textbox", { name: "To" }).fill("lena@ruiz.example");
      await page.keyboard.press("Enter");
      await named(page, "Cc and Bcc").click();
      await page.waitForTimeout(500);
      await shot("two people on To, Cc and Bcc open");
      await page.getByRole("textbox", { name: "Subject" }).fill("Friday plans and the agenda");
      await page.getByRole("textbox", { name: "Message" }).fill("Hi both,\n\nHere is the agenda for Friday. Tacos after, at Lena's.\n\nSee you then.");
      const chooser = page.waitForEvent("filechooser");
      await named(page, "Attach file").click();
      await (await chooser).setFiles({ name: "agenda.txt", mimeType: "text/plain", buffer: Buffer.from(agenda) });
      await page.waitForTimeout(2800);
      await shot("written, a file attached, kept on the phone");
      await named(page, "Draft actions").click();
      await shot("the draft's own actions");
      await page.keyboard.press("Escape");
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await shot("the send reviewed: exactly what goes, to whom");
      await confirm(page, "Send");
      await page.waitForTimeout(3000);
      await shot("sent: the draft is cleared");
      await folder(page, "Sent");
      await shot("Sent holds it");
    },
  },
  {
    id: "reply-forward",
    title: "Reply, reply to all, and forward with its file",
    stories: ['spec/app/inbox/letter.md, "Story: Begin a draft"', 'spec/app/inbox/letter.md, "Story: Know what was sent"', 'spec/app/inbox/drafts.md, "Story: Set a draft aside or discard it"', 'spec/app/inbox/drafts.md, "Story: Write a message"'],
    world(world) {
      const standup = world.inbox.mail.find(({ card }) => card.id === "g4");
      if (standup === undefined) throw new Error("no standup notes");
      standup.card = { ...standup.card, cc: ["Maya Chen <maya@lumen.example>", "Jordan Park <jordan@northpoint.example>"], hasAttachments: true };
      standup.files = [{ partId: "1", name: "actions.txt", mimeType: "text/plain", size: text("Meeting actions").byteLength, supported: true }];
      standup.attachmentData = { "1": text("Meeting actions") };
    },
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await row(page, "Standup notes").click();
      await seen(page, "Quick notes from standup");
      await shot("Standup notes, sent to several, with a file");
      const reply = page.getByRole("toolbar", { name: "Message" }).getByRole("button", { name: "Reply", exact: true });
      if ((await reply.count()) > 0) await reply.click();
      else await menu(page, "More actions", "Reply");
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await shot("a reply to Sam");
      await page.getByRole("textbox", { name: "Message" }).fill("Thanks Sam, all clear.");
      await page.waitForTimeout(2600);
      await named(page, "Back from draft").click();
      await page.waitForTimeout(1500);
      await shot("the reply set aside");
      await menu(page, "More actions", "Reply all");
      await page.waitForTimeout(1500);
      await shot("a reply to all: Sam, Maya and Jordan");
      await menu(page, "Draft actions", "Discard");
      await shot("discarding asks first");
      await confirm(page, "Discard");
      await page.waitForTimeout(1200);
      await menu(page, "More actions", "Forward");
      await page.waitForTimeout(1500);
      await shot("a forward carrying actions.txt");
      await page.getByRole("textbox", { name: "To" }).fill("reader@example.test");
      await page.keyboard.press("Enter");
      await page.waitForTimeout(2600);
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await shot("the forward reviewed with its file");
      await confirm(page, "Send");
      await page.waitForTimeout(3000);
      await shot("forwarded");
      await named(page, "Back to the list").click();
      await page.waitForTimeout(1200);
      await shot("the list after forwarding");
      await folder(page, "Drafts");
      await shot("Drafts: the reply set aside");
      await row(page, "Re: Standup notes").click();
      await page.waitForTimeout(1500);
      await shot("the reply back, exactly as it was left");
    },
  },
  {
    id: "send-unknown",
    title: "A send whose answer is lost, refused or fails",
    stories: ['spec/app/inbox/drafts.md, "Story: Find out whether a send went"', 'spec/app/inbox/drafts.md, "Story: Hand a draft to an operation and hear how it ended"', 'spec/app/inbox/sending.md, "Story: Send a draft I reviewed"', 'spec/app/inbox/letter.md, "Story: Know what was sent"'],
    async run(capture) {
      const { page, shot, world } = capture;
      await reviewBetaSend(capture, false);
      world.inbox.loseSendReply = true;
      await confirm(page, "Send");
      await named(page, "Check Sent").waitFor();
      await shot("the answer was lost: Alpha cannot tell");
      await named(page, "Check Sent").click();
      await page.waitForTimeout(2500);
      await shot("checked Sent: it was sent");
      await compose(page, { to: "lena@ruiz.example", subject: "About Friday", text: "Count me in." });
      await named(page, "Send email").click();
      world.inbox.loseSendReply = "rejected";
      await confirm(page, "Send");
      await named(page, "Check Sent").waitFor();
      await named(page, "Check Sent").click();
      await page.waitForTimeout(2500);
      await shot("checked Sent: it was not sent");
      await page.route("**/inbox-v1/operations/*/dispatch", (route) => route.fulfill({ status: 403, contentType: "application/json", body: JSON.stringify({ error: "google_reauth_required" }) }));
      await named(page, "Send email").click();
      await confirm(page, "Send");
      await page.waitForTimeout(3000);
      await shot("Google asks to sign in again mid-send: Alpha cannot tell whether it was sent");
      await page.unroute("**/inbox-v1/operations/*/dispatch");
      await page.route("**/inbox-v1/operations", (route) => route.fulfill({ status: 503, body: "" }));
      const again = named(page, "Send email");
      if (await again.isEnabled()) {
        await again.click();
        await page.waitForTimeout(3000);
        await shot("the review could not be prepared");
      }
    },
  },
  {
    id: "gmail-copy",
    title: "Save a draft to Gmail, a clash, an unsure save, and deleting it there",
    stories: [
      'spec/app/inbox/drafts.md, "Story: Save my draft to Gmail and recover from a clash"', 'spec/app/inbox/letter.md, "Story: Save a draft to Gmail"',
      'spec/app/inbox/sending.md, "Story: Save my draft to Gmail, or delete it there, knowingly"',
    ],
    async run(capture) {
      const { page, shot, world } = capture;
      await saveOnboardingDraft(capture);
      await shot("saving to Gmail, reviewed first");
      await confirm(page, "Save");
      await page.waitForTimeout(2500);
      await shot("saved to Gmail");
      await page.getByRole("textbox", { name: "Message" }).fill("Second pass at the onboarding copy, shorter.");
      await page.waitForTimeout(2600);
      await shot("edited since: not saved to Gmail");
      await clashGmailDraft(capture);
      await shot("Gmail's copy changed elsewhere: a clash");
      const latest = named(page, "Use latest saved draft");
      if ((await latest.count()) > 0) {
        await latest.click();
        await page.waitForTimeout(1500);
        await shot("Gmail's copy taken");
      }
      await page.getByRole("textbox", { name: "Message" }).fill("Third pass, after Maya's changes.");
      await page.waitForTimeout(2600);
      await menu(page, "Draft actions", "Check Gmail copy");
      await page.waitForTimeout(2500);
      await menu(page, "Draft actions", "Save to Gmail");
      await shot("saving over Gmail's copy, reviewed first");
      world.inbox.loseDraftReply = true;
      await confirm(page, "Replace");
      await page.waitForTimeout(2500);
      await shot("the save's answer lost: unsure of Gmail's copy");
      await named(page, "Check Gmail copy").click();
      await page.waitForTimeout(2500);
      await shot("checked: the save reached Gmail");
      await menu(page, "Draft actions", "Delete Gmail copy");
      await shot("deleting Gmail's copy, reviewed first");
      await confirm(page, "Delete");
      await page.waitForTimeout(2500);
      await shot("Gmail's copy deleted, the draft closed with it");
    },
  },
  {
    id: "gmail-drafts",
    title: "Open and edit a draft saved in Gmail",
    stories: ['spec/app/inbox/drafts.md, "Story: Edit a draft saved in Gmail"', 'spec/app/inbox/drafts.md, "Story: Set a draft aside or discard it"'],
    world: remoteDrafts,
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await folder(page, "Drafts");
      await shot("Gmail's drafts");
      await page.route("**/inbox-v1/draft?**", (route) => route.abort("internetdisconnected"));
      await row(page, "Speaker invitation").click();
      await page.waitForTimeout(3000);
      await shot("offline, a Gmail draft tapped: nothing opens, nothing said");
      await page.unroute("**/inbox-v1/draft?**");
      await row(page, "Speaker invitation").click();
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await shot("a Gmail draft open to edit");
      await page.getByRole("textbox", { name: "Message" }).fill("Would you speak at our March meetup? Thirty minutes, any topic.");
      await page.waitForTimeout(2600);
      await shot("edited: Gmail's copy no longer matches");
      await menu(page, "Draft actions", "Check Gmail copy");
      await page.waitForTimeout(2500);
      await shot("Gmail's copy checked before saving over it");
      await menu(page, "Draft actions", "Save to Gmail");
      await shot("saving over Gmail's copy, reviewed");
      await confirm(page, "Replace");
      await page.waitForTimeout(2500);
      await shot("saved over Gmail's copy");
      await menu(page, "Draft actions", "Discard");
      await shot("discard here keeps Gmail's copy");
      await confirm(page, "Discard");
      await page.waitForTimeout(1500);
      await row(page, "Formatted newsletter").click();
      await page.waitForTimeout(2000);
      await shot("a draft Alpha cannot open whole: Open in Gmail");
    },
  },
  {
    id: "shelf",
    title: "Drafts set aside, kept through a restart, deleted together",
    device: "browser",
    stories: ['spec/app/inbox/shelf.md, "Story: Keep drafts set aside"', 'spec/app/inbox/drafts.md, "Story: Keep my draft on the phone"', 'spec/app/inbox/drafts.md, "Story: Set a draft aside or discard it"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await compose(page, { to: "sam@okafor.example", subject: "Notes for Monday", text: "Three things for Monday." });
      await shot("a draft being written");
      await named(page, "Back from draft").click();
      await page.waitForTimeout(1200);
      await compose(page, { subject: "Dinner arrangements", text: "Table for six?" });
      await named(page, "Back from draft").click();
      await page.waitForTimeout(1200);
      await shot("two drafts set aside: kept in Drafts, the list unchanged");
      await compose(page, { to: "unfinished@", text: "Keep these words." });
      await shot("a third, still open");
      await page.reload({ waitUntil: "domcontentloaded", timeout: 300_000 });
      await list(page).or(page.getByRole("textbox", { name: "Message" })).filter({ visible: true }).first().waitFor();
      await page.waitForTimeout(2000);
      await shot("after a restart: back where it was left");
      const back = named(page, "Back from draft");
      if (await back.isVisible()) await back.click();
      await page.waitForTimeout(1200);
      await shot("after a restart: the list");
      await folder(page, "Drafts");
      await shot("Drafts shows the drafts kept on the phone");
      await menu(page, "Mail options", "Select drafts");
      await menu(page, "Mail options", "Select all shown");
      await shot("every draft chosen");
      await menu(page, "Mail options", "Delete drafts");
      await shot("deleting them, reviewed first");
      await confirm(page, "Delete");
      await page.waitForTimeout(1500);
      await shot("no drafts left");
    },
  },
  {
    id: "restart",
    title: "An archive under way when Alpha restarts goes out once",
    device: "browser",
    stories: ['spec/app/inbox/sending.md, "Story: Start over"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await swipe(page, "Standup notes");
      await confirm(page, "Yes");
      await page.waitForTimeout(800);
      await shot("archive held with Undo");
      await page.waitForTimeout(1500);
      await page.clock.setFixedTime(Date.now());
      await page.reload({ waitUntil: "domcontentloaded", timeout: 300_000 });
      await list(page).locator("button").first().waitFor();
      await page.waitForTimeout(3000);
      await shot("after the restart, inside the undo window: Standup notes still set aside, with Undo");
      await page.clock.setFixedTime(Date.now() + 15_000);
      await named(page, "Restore").waitFor();
      await page.waitForTimeout(1500);
      await shot("the undo window past: the archive went out, Restore offered");
      await folder(page, "Archive");
      await row(page, "Standup notes").waitFor();
      await shot("Archive holds Standup notes, archived once");
    },
  },
  {
    id: "restart-undo",
    title: "An archive held when Alpha restarts, undone after it, and one whose window ran out meanwhile",
    device: "browser",
    stories: ['spec/app/inbox/sending.md, "Story: Archive or trash mail, with Undo"', 'spec/app/inbox/sending.md, "Story: Start over"'],
    async run(capture) {
      const { page, shot, world } = capture;
      await openInbox(capture);
      await swipeToUndo(page, "Standup notes");
      await page.waitForTimeout(1500);
      await page.clock.setFixedTime(Date.now());
      await restarted(page);
      await named(page, "Undo").click();
      await row(page, "Standup notes").waitFor();
      await shot("undone after the restart: Standup notes back in Inbox");
      if (world.inbox.changes.length > 0) throw new Error("an undone archive went out");
      await page.clock.setFixedTime(Date.now());
      await swipeToUndo(page, "Dinner Friday?");
      await page.waitForTimeout(1500);
      await page.clock.setFixedTime(Date.now() + 60_000);
      await restarted(page);
      await page.waitForTimeout(20_000);
      await shot(world.inbox.changes.length > 0 ? "opened after the undo window: the archive went out once" : "opened after the undo window: the held archive never went out, the message back in Inbox");
    },
  },
  {
    id: "list-trouble",
    title: "A read that fails, with and without a list; Spam and Trash always offered (cloud-worker google-read.vibe:427 answers supportsSpamTrash: true)",
    stories: ['spec/app/inbox/index.md, "Story: See my mail"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await named(page, /more folders$/i).click();
      await page.waitForTimeout(600);
      await shot("Spam and Trash offered, as the cloud always answers");
      await page.keyboard.press("Escape");
      await page.route("**/gmail/search**", (route) => route.abort("internetdisconnected"));
      await folder(page, "Sent");
      await named(page, "Try again").waitFor();
      await shot("Sent's first read failed: nothing to show, Try again");
      await page.unroute("**/gmail/search**");
      await named(page, "Try again").click();
      await list(page).locator("button").first().waitFor();
      await shot("read again");
      await folder(page, "Inbox");
      await page.route("**/gmail/search**", (route) => route.fulfill({ status: 502, body: "" }));
      await menu(page, "Mail options", "Refresh");
      await page.waitForTimeout(2500);
      await shot("a refresh failed: the list kept, said why");
    },
  },
  {
    id: "accounts",
    title: "Two Gmail accounts: choose one, then switch",
    stories: ['spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"'],
    async run(capture) {
      const { page, shot } = capture;
      await twoAccounts(page);
      await openInbox(capture, false);
      await page.waitForTimeout(3000);
      await shot("two accounts connected: choose one");
      await page.getByRole("button", { name: "you@gmail.example" }).first().click();
      await list(page).locator("button").first().waitFor();
      await shot("you@gmail.example chosen");
      await page.getByRole("button", { name: "work@northpoint.example" }).first().click();
      await page.waitForTimeout(2500);
      await shot("switched to the work account");
      await page.unroute("**/eliza/google/accounts**");
      await reopenInbox(capture, false);
      await page.waitForTimeout(4000);
      await shot("the work account no longer connected: you@gmail.example, the one left, chosen in its place");
    },
  },
  {
    id: "signed-out",
    requiresLauncher: "Checks that Home has no Inbox card while signed out.",
    title: "Inbox while signed out of Eliza Cloud",
    stories: ['spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"'],
    async run(capture) {
      const { page, shot, world, onPhone } = capture;
      world.signedIn = false;
      await onPhone((phone) => {
        phone.signedIn = false;
      });
      await openInbox(capture, false);
      await page.waitForTimeout(3000);
      await named(page, "Sign in").waitFor();
      await shot("signed out of Alpha");
      await homeAgain(capture);
      await cardsEnd(page);
      await shot("Home signed out: no mail card in the row");
      await openInbox(capture, false);
      await page.waitForTimeout(1500);
      await named(page, "Search email").click();
      await shot("search while signed out");
      await page.getByRole("searchbox", { name: "Search mail" }).or(page.getByRole("textbox", { name: "Search mail" })).first().fill("standup");
      await page.keyboard.press("Enter");
      await page.waitForTimeout(2000);
      await shot("a search asks to sign in first");
      await page.keyboard.press("Escape");
      await page.waitForTimeout(1000);
      await shot("back in Inbox, the search kept");
    },
  },
  {
    id: "connect",
    title: "Connect Gmail, a grant without read, and Give access",
    stories: ['spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"', 'spec/app/inbox/access.md, "Story: Do only what the grant allows"'],
    world: consentPending,
    phone: consentPhone,
    async run(capture) {
      const { page, shot, world } = capture;
      await openDisconnected(capture);
      await shot("no Gmail connected: Connect Gmail");
      await named(page, "Connect Gmail").click();
      await page.waitForTimeout(1500);
      await shot("Google's consent opened in the phone's browser, Inbox waits");
      const opened = await page.evaluate(() => (globalThis as unknown as { alphaCapture: { world: { inbox: { consent?: { opened: string[] } } } } }).alphaCapture.world.inbox.consent?.opened.length ?? 0);
      if (opened === 0) throw new Error("Google's consent was not opened");
      world.inbox.google = { email: "owner@gmail.test", connection: "grant-2", capabilities: ["google.basic_identity", "google.calendar.read"] };
      await reopenInbox(capture, false);
      await page.waitForTimeout(3000);
      await shot("back from Google: the account, without mail access");
      const account = page.getByRole("button", { name: "owner@gmail.test" });
      if ((await account.count()) > 0) {
        await account.first().focus();
        await page.keyboard.press("Enter");
        await page.waitForTimeout(1500);
      }
      await shot("Alpha cannot read this mail: Give access");
      await named(page, "Give access").click();
      await page.waitForTimeout(1200);
      world.inbox.google = { email: "owner@gmail.test", connection: "grant-2", capabilities: [...fullGrant] };
      await reopenInbox(capture, false);
      await list(page).locator("button").first().waitFor();
      await shot("access given: the mail is read");
    },
  },
  {
    id: "grant-limits",
    title: "A grant that reads but cannot send or change mail",
    stories: ['spec/app/inbox/access.md, "Story: Do only what the grant allows"', 'spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"'],
    world(world) {
      world.inbox.consent = { authUrl: "https://accounts.google.com/o/oauth2/v2/auth?state=alpha-capture", requests: [], opened: [] };
      world.inbox.google = { email: "you@gmail.example", connection: "grant-1", capabilities: ["google.basic_identity", "google.gmail.triage"] };
    },
    async run(capture) {
      const { page, shot, world } = capture;
      await openInbox(capture);
      await shot("read only: the list");
      await named(page, "Mail options").click();
      await shot("read only: no changes offered");
      await page.keyboard.press("Escape");
      await row(page, "Standup notes").click();
      await seen(page, "Quick notes from standup");
      await shot("read only: a message without Reply or Archive");
      await named(page, "Back to the list").click();
      await compose(page, { subject: "Kept while authorizing sending" });
      await shot("composing without consent to send: Turn on");
      await named(page, "Turn on").click();
      await page.waitForTimeout(1200);
      world.inbox.google = { email: "you@gmail.example", connection: "grant-1", capabilities: [...fullGrant] };
      await awayAndBack(page, 2500);
      const turnOn = named(page, "Turn on");
      const on = await turnOn.waitFor({ state: "hidden", timeout: 30_000 }).then(() => true, () => false);
      await shot(on ? "back from Google: the draft kept, sending on" : "back from Google: the draft kept, sending still off");
      if (!on) {
        await reopenInbox(capture, false);
        await turnOn.waitFor({ state: "hidden" });
        await page.waitForTimeout(1500);
        await shot("Inbox opened again: sending on");
      }
      await named(page, "Back from draft").click();
      world.inbox.revoked = true;
      await menu(page, "Mail options", "Refresh");
      await page.waitForTimeout(3000);
      await shot("Google withdrew access: nothing of the account shown");
    },
  },
  {
    id: "accounts-stalled",
    title: "Checking Gmail access while Google does not answer",
    stories: ['spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"'],
    world(world) {
      world.inbox.stalled = true;
    },
    async run(capture) {
      const { page, shot, world } = capture;
      const checks: (() => void)[] = [];
      await page.route(/\/google\/accounts(\?|$)/u, async (route) => {
        await new Promise<void>((release) => { checks.push(release); });
        await route.fallback().catch(() => undefined);
      });
      world.inbox.stalled = false;
      await page.reload({ waitUntil: "domcontentloaded", timeout: 300_000 });
      await capture.home();
      await openInbox(capture, false);
      await page.waitForTimeout(4000);
      await shot("the check of Gmail access never answers: Checking…");
      const before = checks.length;
      await reopenInbox(capture, false);
      await page.waitForTimeout(4000);
      if (before === 0 || checks.length <= before) throw new Error(`${String(before)} checks were out, and ${String(checks.length)} once Inbox was opened again`);
      await shot("opened again: checked again while the first is out");
      checks.at(-1)?.();
      await list(page).locator("button").first().waitFor();
      await page.waitForTimeout(1000);
      await shot("the newest check answers first: the list");
      for (const release of checks) release();
      await page.waitForTimeout(3000);
      await shot("the earlier checks answer late: the list as it was");
    },
  },
  {
    id: "accounts-failed",
    title: "The check of Gmail access fails, then Try again",
    stories: ['spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"'],
    world(world) {
      world.inbox.offline = true;
    },
    async run(capture) {
      const { page, shot, world } = capture;
      await openInbox(capture, false);
      await named(page, "Try again").waitFor();
      await shot("the check failed: mail could not be read, Try again");
      world.inbox.offline = false;
      await named(page, "Try again").click();
      await list(page).locator("button").first().waitFor();
      await shot("checked again: the list");
    },
  },
  {
    id: "mail-lease",
    title: "Without the phone's mail lease: one more sign-in",
    stories: ['spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"'],
    phone: (world) => {
      world.mailLease.held = false;
    },
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture, false);
      await page.waitForTimeout(4000);
      await shot("without the phone's mail lease: sign in once more");
      await named(page, /Connect Eliza Cloud|Reconnect Gmail/).click();
      await list(page).locator("button").first().waitFor();
      await shot("signed in for mail: the list is read");
    },
  },
  {
    id: "offline",
    title: "Offline: the last list kept, saved and marked",
    device: "browser",
    stories: ['spec/app/inbox/index.md, "Story: See my last list when offline"', 'spec/app/inbox/message.md, "Story: Read a saved message offline"', 'spec/app/inbox/index.md, "Story: Choose messages"'],
    async run(capture) {
      const { page, shot } = capture;
      await saveTermSheetOffline(capture);
      await page.waitForTimeout(2500);
      await shot("offline: the list kept on screen, You are offline");
      await page.reload({ waitUntil: "domcontentloaded", timeout: 300_000 });
      await list(page).locator("button").first().waitFor();
      await page.waitForTimeout(2500);
      await shot("after a restart while offline: Saved list");
      await named(page, "Mail options").click();
      await shot("a saved list cannot be changed: Select emails is off");
      await page.keyboard.press("Escape");
      await row(page, "Revised term sheet").click();
      await page.waitForTimeout(2500);
      await shot("a message read before, opened from the phone: its plain text, marked saved");
      await named(page, "Back to the list").click();
      await row(page, "Dinner Friday?").click();
      await page.waitForTimeout(2500);
      await shot("a message not kept on the phone, opened offline");
      await offline(page, false);
      await named(page, "Back to the list").click();
      await page.waitForTimeout(800);
      const refresh = named(page, "Refresh");
      if (await refresh.isEnabled()) await refresh.click();
      await page.waitForTimeout(2500);
      await shot("back online: the list read afresh");
    },
  },
  {
    id: "saved-body",
    title: "A message opened while Gmail cannot be reached, without a restart",
    stories: ['spec/app/inbox/message.md, "Story: Read a message"', 'spec/app/inbox/index.md, "Story: See my last list when offline"'],
    phone: (world) => {
      world.slots.add("inbox-saved-bodies");
    },
    async run(capture) {
      const { page, shot } = capture;
      await saveTermSheetOffline(capture);
      await page.waitForTimeout(2000);
      await folder(page, "Sent");
      await folder(page, "Inbox");
      await page.waitForTimeout(2000);
      await shot("offline: Inbox's list kept, You are offline");
      await row(page, "Revised term sheet").click();
      await page.waitForTimeout(2500);
      await shot("opened while Gmail cannot be reached: could not be read, Retry");
    },
  },
  {
    id: "home-card",
    requiresLauncher: "Opens Inbox from the mail card on Home and checks its updates.",
    title: "Home's mail card: unread, updating, could not be read",
    stories: ['spec/app/inbox/index.md, "Story: Tell Home what needs attention"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await homeAgain(capture);
      await mailCard(page);
      await shot("Home's mail card: three unread, senders and subjects");
      const release = await hold(page, "**/gmail/search**");
      await inboxCard(page).click();
      await page.waitForTimeout(1500);
      await menu(page, "Mail options", "Refresh");
      await page.waitForTimeout(600);
      await homeAgain(capture);
      await mailCard(page);
      await shot("the mail card while Inbox reads again: updating email");
      await release();
      await offline(page, true);
      await openInbox(capture);
      await menu(page, "Mail options", "Refresh");
      await page.waitForTimeout(2500);
      await homeAgain(capture);
      await mailCard(page);
      await shot("the last read failed: Open to retry");
      await offline(page, false);
      await inboxCard(page).click();
      await page.waitForTimeout(2500);
      await shot("the card opens Inbox, read again");
      await homeAgain(capture);
      await mailCard(page);
      await shot("the card up to date again");
    },
  },
  {
    id: "notice",
    requiresLauncher: "Starts on Home and adds a reviewed notice email to the launcher conversation.",
    title: "Open, or ask about, the message an Android notice names",
    stories: ['spec/app/inbox/notices.md, "Story: Open my message from a notice"'],
    phone: (world) => {
      world.inbox.notices = { spent: [], released: [] };
    },
    async run(capture) {
      const { page, shot, onPhone } = capture;
      await openInbox(capture);
      await page.waitForFunction(() => (globalThis as unknown as { alphaCapture: { world: { inbox: { notices?: { selection?: unknown } } } } }).alphaCapture.world.inbox.notices?.selection !== undefined, undefined, { timeout: 60_000 });
      await homeAgain(capture);
      await shot("Home, before the notice is tapped");
      await tap(onPhone, { token: "open-1", messageId: "g1", threadId: "t1" });
      await seen(page, "Need your eyes by Friday");
      await shot("the tapped notice opens that message");
      await homeAgain(capture);
      await tap(onPhone, { token: "ask-1", messageId: "g3", threadId: "t3", question: true });
      await dialog(page).waitFor();
      await shot("Ask Alpha from a notice: the email shown before it is shared");
      await confirm(page, "Cancel");
      await page.waitForTimeout(1500);
      await shot("cancelled: nothing shared");
      await tap(onPhone, { token: "ask-2", messageId: "g3", threadId: "t3", question: true });
      await dialog(page).waitFor();
      await confirm(page, "Add to chat");
      await page.waitForTimeout(2000);
      await shot("shared: the email in Ask Alpha");
    },
  },
  {
    id: "suggestion",
    requiresLauncher: "Starts in the launcher conversation and offers a reply to Inbox.",
    title: "Alpha's words offered into an email, reviewed, added once",
    stories: ['spec/app/inbox/suggestion.md, "Story: Review what is offered into my email"', 'spec/app/inbox/access.md, "Story: Tell who acts"'],
    async run(capture) {
      const { page, shot } = capture;
      await named(page, "Open conversation").click();
      await page.getByRole("textbox", { name: "Message Alpha" }).fill("Write two lines thanking Lena for dinner.");
      await named(page, "Send").click();
      await page.waitForTimeout(5000);
      await shot("Alpha's reply");
      const reply = page.locator("article[aria-label='Alpha'] [data-alpha-message-text]").last();
      await reply.click();
      await page.waitForTimeout(600);
      if ((await page.getByRole("menuitem", { name: "Use in email" }).count()) === 0) {
        const box = await reply.boundingBox();
        if (box === null) throw new Error("no reply");
        await page.mouse.move(box.x + 20, box.y + box.height / 2);
        await page.mouse.down();
        await page.waitForTimeout(800);
        await page.mouse.up();
      }
      await shot("the reply's actions");
      await page.getByRole("menuitem", { name: "Use in email" }).click();
      await page.waitForTimeout(2500);
      await shot("offered into a new email, reviewed: exactly what goes in");
      const review = named(page, "Review email suggestion");
      if ((await review.count()) > 0) {
        await review.click();
        await shot("the suggestion reviewed again");
      }
      await dialog(page).waitFor();
      await confirm(page, "New email");
      await page.waitForTimeout(2500);
      await shot("a new email holding Alpha's words, nothing sent");
      const add = dialog(page).getByRole("button", { name: "Add", exact: true });
      if ((await add.count()) > 0) {
        await add.click();
        await page.waitForTimeout(2000);
        await shot("added once, by the owner");
      }
    },
  },
  {
    id: "earlier-drafts",
    title: "After the update nothing the earlier Alpha kept comes in: AlphaConnectionPlugin.java is registered nowhere (MainActivity.java), so earlierSlot fails (platform/adoption.vibe:71) as an empty slot does",
    stories: ['spec/app/inbox/drafts.md, "Story: Keep the drafts the earlier Alpha kept"', 'spec/app/inbox/letter.md, "Story: Know what was sent"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await page.waitForTimeout(3000);
      await shot("after the update: no earlier draft set aside, no earlier send taken in, nothing said");
      await folder(page, "Drafts");
      await shot("Drafts: none of the drafts the earlier Alpha kept");
    },
  },
  {
    id: "list-loading",
    title: "A folder's first read and a Refresh, while Gmail is still answering",
    stories: ['spec/app/inbox/index.md, "Story: See my mail"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      let release = await hold(page, "**/gmail/search**");
      await pick(page, "Sent");
      await page.waitForTimeout(1200);
      await shot("Sent's first read in flight: loading, nothing to show yet");
      await release();
      await list(page).locator("button").first().waitFor();
      await pick(page, "Inbox");
      await settle(page);
      release = await hold(page, "**/gmail/search**");
      await menu(page, "Mail options", "Refresh");
      await page.waitForTimeout(1200);
      await shot("a Refresh in flight: the list kept on screen while it reads");
      await release();
      await page.waitForTimeout(1500);
      await shot("the Refresh answered");
    },
  },
  {
    id: "choose-changed",
    title: "Chosen messages that change under review: select them again",
    stories: ['spec/app/inbox/index.md, "Story: Choose messages"', 'spec/app/inbox/sending.md, "Story: Archive or trash mail, with Undo"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      const release = await hold(page, "**/gmail/search**");
      await menu(page, "Mail options", "Refresh");
      await page.waitForTimeout(600);
      await choose(page, "Standup notes", "Dinner Friday?");
      await menu(page, "Mail options", "Archive");
      await dialog(page).waitFor();
      await shot("archiving two, reviewed, while the list is read again");
      await release();
      await page.waitForTimeout(2000);
      await shot("the list read again under the review: the review closes, the choice cleared, nothing says why");
    },
  },
  {
    id: "restore-refused",
    title: "A restore Gmail refuses because the message changed since",
    stories: ['spec/app/inbox/sending.md, "Story: Restore mail I archived or trashed"'],
    world(world) {
      const standup = world.inbox.mail.find(({ card }) => card.id === "g4");
      if (standup === undefined) throw new Error("no standup notes");
      standup.card = { ...standup.card, labels: ["TRASH"] };
    },
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await folder(page, "Trash");
      await choose(page, "Standup notes");
      await menu(page, "Mail options", "Restore from Trash");
      await answerNext(page, "untrash", "rejected");
      await confirm(page, "Yes");
      await page.waitForTimeout(2500);
      await shot("Gmail refused the restore: the message changed since, out of date");
    },
  },
  {
    id: "read-trouble",
    title: "A message that cannot be read, changed in Gmail, or is too large",
    stories: ['spec/app/inbox/message.md, "Story: Read a message"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      const attempt = async (subject: string, failure: { status: number; error: string }, label: string) => {
        await failReads(page, failure);
        await row(page, subject).click();
        await page.waitForTimeout(2500);
        await shot(label);
        await failReads(page);
      };
      await attempt("Standup notes", { status: 503, error: "provider_issue" }, "the read failed: Message could not be read, Retry");
      await named(page, "Retry").click();
      await seen(page, "Quick notes from standup");
      await shot("Retry read it");
      await named(page, "Back to the list").click();
      await attempt("Table for 2 at 1:00", { status: 409, error: "stale_revision" }, "the message changed in Gmail: Retry");
      await named(page, "Back to the list").click();
      await attempt("Reservation confirmed · Oct 2", { status: 413, error: "content_too_large" }, "too large to show here: Open in Gmail");
    },
  },
  {
    id: "thread-pages",
    title: "A long unread conversation: More answered 409 stale_revision once Alpha's mark as read moved it on, then Reopen",
    stories: ['spec/app/inbox/message.md, "Story: Read a message"'],
    world: (world) => longTermSheet(world),
    async run(capture) {
      const { page, shot } = capture;
      await openTermSheet(capture);
      await page.waitForTimeout(2000);
      await shot("the newest of five, the conversation a page at a time");
      await page.getByRole("button", { name: "More messages" }).first().click();
      await page.waitForTimeout(2500);
      await seen(page, "This conversation changed");
      await shot("More refused: This conversation changed, by Alpha's own mark as read");
      await named(page, "Reopen").click();
      await seen(page, "Need your eyes by Friday");
      await page.waitForTimeout(2000);
      await shot("reopened at its newest message");
    },
  },
  {
    id: "images-and-files",
    requiresLauncher: "Turns off Load images in Settings before opening mail.",
    title: "Images held back until Show images, files Gmail must open, a PDF a page at a time, a save that ends unknown",
    stories: ['spec/app/inbox/message.md, "Story: Stay safe with what a message carries"'],
    world(world) {
      const html = letter(50, "Your account needs attention", ["INBOX", "UNREAD"], "Your account needs attention.", "Bank Security <security@bank-alerts.example>", Date.now() - 60_000);
      html.html = '<div style="font-family:sans-serif"><h2>Your account needs attention</h2><p><img src="https://images.mail.test/banner.png" width="320" height="80" alt="Bank banner"></p><p>We noticed a sign-in from a new device.</p></div>';
      world.inbox.mail.push(html);
      const sheet = world.inbox.mail.find(({ card }) => card.id === "g1");
      if (sheet === undefined) throw new Error("no term sheet");
      const document = pdf(3);
      sheet.files = [
        { partId: "1", name: "Term sheet v3.pdf", mimeType: "application/pdf", size: document.byteLength, supported: true },
        { partId: "2", name: "Cap table.numbers", mimeType: "application/x-iwork-numbers-sffnumbers", size: 12_000_000, supported: false },
        { partId: "3", name: "Board consent.docx", mimeType: "application/vnd.openxmlformats-officedocument.wordprocessingml.document", size: text(agenda).byteLength, supported: true },
      ];
      sheet.attachmentData = { "1": document, "3": text(agenda) };
    },
    phone: (world) => {
      const failing = { set: () => { throw new Error("the picker did not answer"); } };
      Object.defineProperty(world.inbox, "savedAttachments", { value: failing, writable: true, configurable: true });
    },
    async run(capture) {
      const { page, shot } = capture;
      await serveBanner(page);
      await imagesOff(capture);
      await openFormatted(capture);
      await named(page, "Show images").waitFor();
      await shot("remote images held back: Images are hidden, Show images");
      await named(page, "Show images").click();
      await named(page, "Show images").waitFor({ state: "hidden" });
      await shot("Show images: the banner loads");
      await named(page, "Back to the list").click();
      await row(page, "Revised term sheet").click();
      await seen(page, "Need your eyes by Friday");
      await page.mouse.move(195, 420);
      await page.mouse.wheel(0, 900);
      await page.waitForTimeout(600);
      await shot("three attachments: a PDF, one Alpha cannot handle, a document to save");
      await named(page, /Cap table\.numbers/).click();
      await page.waitForTimeout(1200);
      await shot("an attachment Alpha can neither show nor save: Open in Gmail");
      await named(page, /Term sheet v3\.pdf/).click();
      await confirm(page, "Open");
      await page.waitForTimeout(5000);
      await shot("the PDF open at page 1 of 3");
      const next = dialog(page).getByRole("button", { name: "Next page" });
      if ((await next.count()) > 0) {
        await next.first().click();
        await page.waitForTimeout(4000);
        await shot("the PDF turned to page 2");
      }
      await confirm(page, "Close");
      await page.waitForTimeout(800);
      await named(page, /Board consent\.docx/).click();
      await page.waitForTimeout(800);
      await shot("saving Board consent.docx, reviewed first");
      await confirm(page, "Save as…");
      await page.waitForTimeout(3000);
      await shot("the picker never said: the save ends unknown");
      await confirm(page, "Close");
      await page.waitForTimeout(800);
      await shot("closed: the save still marked unsure, not offered again");
    },
  },
  {
    id: "ask-refused",
    requiresLauncher: "Rechecks an email attached to the launcher conversation when sending.",
    title: "Ask Alpha refuses an email too long to send whole, or one that changed",
    stories: ['spec/app/inbox/message.md, "Story: Ask Alpha about a message"'],
    world(world) {
      world.inbox.mail.push(letter(70, "Full board minutes", ["INBOX", "UNREAD"], `Minutes of the full board meeting.\n\n${"The board discussed the term sheet, the option pool and the timeline at length. ".repeat(6000)}`, "Board Secretary <secretary@northpoint.example>", Date.now() - 120_000));
    },
    async run(capture) {
      const { page, shot, world } = capture;
      await openInbox(capture);
      await row(page, "Full board minutes").click();
      await seen(page, "Minutes of the full board meeting");
      await menu(page, "More actions", "Ask Alpha");
      await page.waitForTimeout(2500);
      await shot("an email too long to send whole: refused");
      await page.keyboard.press("Escape");
      await capture.press("back");
      await page.waitForTimeout(1200);
      if (await named(page, "Back to the list").isVisible()) await named(page, "Back to the list").click();
      await row(page, "Dinner Friday?").click();
      await seen(page, "tacos at ours");
      await menu(page, "More actions", "Ask Alpha");
      await confirm(page, "Add to chat");
      await page.getByRole("textbox", { name: "Message Alpha" }).waitFor();
      const dinner = world.inbox.mail.find(({ card }) => card.id === "g3");
      if (dinner === undefined) throw new Error("no dinner");
      dinner.card = { ...dinner.card, subject: "Dinner Friday? (moved to Saturday)", metadata: { historyId: "900" } };
      dinner.body = "Change of plan: Saturday at 7 instead.";
      await page.getByRole("textbox", { name: "Message Alpha" }).fill("Should I bring anything?");
      await named(page, "Send").click();
      await page.waitForTimeout(4000);
      await shot("the email changed in Gmail since it was shown: refused");
    },
  },
  {
    id: "mark-trouble",
    title: "Mark unread from the menu, a mark still in flight, and one not confirmed",
    stories: ['spec/app/inbox/marking.md, "Story: Mark mail read or unread"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await row(page, "Standup notes").click();
      await seen(page, "Quick notes from standup");
      await named(page, "More actions").click();
      await shot("the message's menu: Mark unread");
      await page.getByRole("menuitem", { name: "Mark unread", exact: true }).click();
      await page.waitForTimeout(1500);
      await shot("marked unread");
      await named(page, "Back to the list").click();
      await page.waitForTimeout(1200);
      await shot("the list: Standup notes unread again");
      const dispatch = "**/inbox-v1/operations/*/dispatch";
      const release = await hold(page, dispatch);
      await row(page, "Standup notes").click();
      await seen(page, "Quick notes from standup");
      await Promise.all([page.waitForRequest(dispatch), menu(page, "More actions", "Mark read")]);
      await named(page, "Back to the list").click();
      await row(page, "Table for 2 at 1:00").click();
      await seen(page, "Table for 2 under your name");
      await menu(page, "More actions", "Mark unread");
      await seen(page, "Still marking another message");
      await shot("another mark still in flight: still marking");
      await release();
      await page.waitForTimeout(1500);
      for (const pattern of ["**/inbox-v1/operations/*/dispatch", "**/inbox-v1/operations/*"]) await page.route(pattern, (route) => route.abort("connectionreset"));
      await menu(page, "More actions", "Mark unread");
      await seen(page, "Not sure it was marked. Refresh first.");
      await shot("the mark's answer lost: not sure it was marked, Refresh first");
    },
  },
  {
    id: "from-accounts",
    title: "Two Gmail accounts: choose one, then write from either",
    stories: ['spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"', 'spec/app/inbox/drafts.md, "Story: Write a message"', 'spec/app/inbox/letter.md, "Story: Change a draft"'],
    world(world) {
      world.inbox.offline = true;
    },
    async run(capture) {
      const { page, shot, world } = capture;
      await twoAccounts(page);
      world.inbox.offline = false;
      await openInbox(capture, false);
      await page.waitForTimeout(4000);
      const retry = named(page, "Try again");
      if (await retry.isVisible()) {
        await retry.click();
        await page.waitForTimeout(3000);
      }
      await shot("two accounts and none chosen yet: choose one");
      await page.getByRole("button", { name: "work@northpoint.example" }).first().click();
      await page.waitForTimeout(3000);
      await shot("the work account chosen");
      await compose(page, { to: "sam@okafor.example", subject: "From which account?", text: "Sent from the work account." });
      await shot("a new email, From the work account");
      await page.getByRole("combobox", { name: "From account" }).selectOption({ label: "you@gmail.example" });
      await page.waitForTimeout(2600);
      await shot("From changed to you@gmail.example");
      await page.getByRole("textbox", { name: "To" }).fill("lena@ru");
      await page.waitForTimeout(3000);
      await shot("an address half typed: From cannot change");
      await page.getByRole("textbox", { name: "To" }).fill("");
      await page.waitForTimeout(3000);
      await named(page, "Back from draft").click();
      await page.waitForTimeout(1500);
      await row(page, "Standup notes").click();
      await seen(page, "Quick notes from standup");
      await menu(page, "More actions", "Reply");
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await page.waitForTimeout(1500);
      await shot("a reply keeps the account the message came to");
    },
  },
  {
    id: "begin-variants",
    title: "A reply to a Reply-To address, a reply with no address, a forward reduced to text",
    stories: ['spec/app/inbox/letter.md, "Story: Begin a draft"', 'spec/app/inbox/drafts.md, "Story: Write a message"'],
    world(world) {
      const list = letter(71, "Volunteers for Saturday", ["INBOX", "UNREAD"], "Reply to the list address to sign up.", "Dana Ortiz <dana@club.example>", Date.now() - 300_000);
      world.inbox.mail.push({ ...list, card: { ...list.card, replyTo: "signups@club.example" } });
      world.inbox.mail.push(letter(72, "Delivery status notification", ["INBOX"], "Your message could not be delivered.", "Mail Delivery Subsystem", Date.now() - 400_000));
      const big = letter(73, "Site photos", ["INBOX"], "All the photos from the site visit.", "Sam Okafor <sam@okafor.example>", Date.now() - 500_000);
      world.inbox.mail.push({ ...big, card: { ...big.card, hasAttachments: true }, files: [{ partId: "1", name: "site-photos.zip", mimeType: "application/zip", size: 48_000_000, supported: true }] });
    },
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await row(page, "Volunteers for Saturday").click();
      await seen(page, "Reply to the list address");
      await shot("a message whose Reply-To differs from its sender");
      await menu(page, "More actions", "Reply");
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await page.waitForTimeout(1000);
      await shot("the reply goes to the Reply-To address");
      await menu(page, "Draft actions", "Discard");
      await confirm(page, "Discard");
      await page.waitForTimeout(1200);
      await named(page, "Back to the list").click();
      await row(page, "Delivery status notification").click();
      await seen(page, "could not be delivered");
      await menu(page, "More actions", "Reply");
      await page.waitForTimeout(1500);
      await shot("Reply on a message with no address: nothing opens, nothing said");
      if (await named(page, "Back from draft").isVisible()) await named(page, "Back from draft").click();
      await named(page, "Back to the list").click();
      await row(page, "Site photos").click();
      await seen(page, "photos from the site visit");
      await menu(page, "More actions", "Forward");
      await page.waitForTimeout(1500);
      await shot("a forward too large to carry its file: forwarded as text");
      await page.getByRole("textbox", { name: "Message" }).click();
      await page.mouse.wheel(0, 600);
      await page.waitForTimeout(600);
      await shot("the forwarded words quoted below");
    },
  },
  {
    id: "handed-over",
    requiresLauncher: "Starts in Photos and offers a picture to a new email.",
    title: "A photo handed to Inbox, a file too large, and Contacts not allowed",
    stories: ['spec/app/inbox/adding.md, "Story: Add files and people to my draft"', 'spec/app/inbox/drafts.md, "Story: Write a message"'],
    phone: (world) => {
      Object.defineProperty(world.telephony, "contacts", { get: () => false, set: () => undefined, configurable: true });
      const pixel = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jP1sAAAAASUVORK5CYII=";
      world.photos.rows.unshift({ ...world.photos.rows[0], id: "m:external_primary:i:99", name: "Site visit.png", owned: true, kind: "image", image: pixel, date: Date.now() - 60_000, width: 1200, height: 800, size: 240_000, revision: "rev-image-99", mutationRevision: "rev-image-99" });
    },
    async run(capture) {
      const { page, shot } = capture;
      await capture.onPhone(selectPicture);
      await capture.open("Photos");
      await page.getByRole("button", { name: "Site visit.png" }).first().click();
      await named(page, "Photo actions").click();
      await page.getByRole("menuitem", { name: "Email", exact: true }).click();
      await page.waitForTimeout(1500);
      await shot("a photo handed to Inbox, waiting to be seen: start a new email?");
      await dialog(page).getByRole("button", { name: "New email", exact: true }).click();
      await page.waitForTimeout(2500);
      await shot("a new email begun from the photo");
      const chooser = page.waitForEvent("filechooser");
      await named(page, "Attach file").click();
      await (await chooser).setFiles({ name: "site-video.mov", mimeType: "video/quicktime", buffer: Buffer.alloc(30 * 1024 * 1024) });
      await page.waitForTimeout(2500);
      await shot("a file too large for the draft: refused, said so");
      await named(page, "Choose contacts").click();
      await page.waitForTimeout(2000);
      await shot("Contacts not allowed: allow Contacts in Settings");
    },
  },
  {
    id: "storage-full",
    title: "A draft the phone has no room to keep, kept again once there is room",
    device: "browser",
    stories: ['spec/app/inbox/drafts.md, "Story: Keep my draft on the phone"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await named(page, "Compose").click();
      await page.getByRole("textbox", { name: "Subject" }).fill("Packing list");
      await page.waitForTimeout(2600);
      await page.evaluate(() => {
        let size = 256 * 1024;
        for (let at = 0; size >= 1; at += 1) {
          try { localStorage.setItem(`capture-filler-${String(at)}`, "x".repeat(size)); } catch { size = Math.floor(size / 2); }
        }
      });
      await page.getByRole("textbox", { name: "Message" }).fill("Rain jacket, charger, passport, and the long list of everything else for the trip.");
      await page.waitForTimeout(3500);
      await shot("the phone's storage is full: Not kept on this phone, Retry");
      await page.evaluate(() => {
        for (const key of Object.keys(localStorage)) if (key.startsWith("capture-filler-")) localStorage.removeItem(key);
      });
      const retry = named(page, "Retry");
      if ((await retry.count()) > 0) await retry.click();
      await page.waitForTimeout(2500);
      await shot("room again: Retry keeps the draft on the phone");
    },
  },
  {
    id: "send-outcomes",
    title: "A send refused, in flight, edited while it went, and sent again knowingly",
    stories: [
      'spec/app/inbox/drafts.md, "Story: Hand a draft to an operation and hear how it ended"', 'spec/app/inbox/sending.md, "Story: Send a draft I reviewed"',
      'spec/app/inbox/letter.md, "Story: Change a draft"', 'spec/app/inbox/letter.md, "Story: Know what was sent"',
    ],
    async run(capture) {
      const { page, shot } = capture;
      await refuseBetaSend(capture);
      await page.waitForTimeout(2500);
      await shot("Gmail refused the send: not sent, the draft kept to review again");
      const dismiss = named(page, "Dismiss");
      if ((await dismiss.count()) > 0) await dismiss.click();
      await page.waitForTimeout(800);
      const release = await hold(page, "**/inbox-v1/operations/*/dispatch");
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await confirm(page, "Send");
      await page.waitForTimeout(1500);
      await shot("handed over: the draft waits while the send is in flight");
      await page.getByRole("textbox", { name: "Message" }).fill("Build 0.9 goes out Thursday. Release notes to follow.");
      await page.waitForTimeout(800);
      await release();
      await page.waitForTimeout(3500);
      await shot("sent, then edited while it went: kept, Earlier version sent");
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await shot("sending again, knowingly: the review says it went before");
      await confirm(page, "Send");
      await page.waitForTimeout(3000);
      await shot("sent again");
    },
  },
  {
    id: "send-consent-lost",
    title: "A send stopped because the account lost consent to send",
    stories: ['spec/app/inbox/sending.md, "Story: Send a draft I reviewed"'],
    async run(capture) {
      const { page, shot, world } = capture;
      await openInbox(capture);
      await compose(page, { to: "lena@ruiz.example", subject: "About Friday", text: "Count me in." });
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await shot("the send under review");
      world.inbox.google = { email: "you@gmail.example", connection: "grant-1", capabilities: ["google.basic_identity", "google.gmail.triage", "google.gmail.manage"] };
      await reopenInbox(capture, false);
      await page.waitForTimeout(3000);
      await shot("consent to send withdrawn: the send stopped, Turn on");
    },
  },
  {
    id: "gmail-copy-more",
    title: "Restore my edits at a clash, a lost save not found, a copy gone and saved anew, a save refused",
    stories: ['spec/app/inbox/drafts.md, "Story: Save my draft to Gmail and recover from a clash"', 'spec/app/inbox/letter.md, "Story: Save a draft to Gmail"', 'spec/app/inbox/letter.md, "Story: Change a draft"'],
    async run(capture) {
      const { page, shot, world } = capture;
      await saveOnboardingDraft(capture);
      await confirm(page, "Save");
      await page.waitForTimeout(2500);
      await page.getByRole("textbox", { name: "Message" }).fill("Second pass, mine.");
      await page.waitForTimeout(2600);
      await clashGmailDraft(capture);
      await shot("a clash: Restore my edits or Use latest saved draft");
      await named(page, "Restore my edits").click();
      await page.waitForTimeout(1500);
      await shot("Restore my edits: your edits are kept");
      await menu(page, "Draft actions", "Check Gmail copy");
      await page.waitForTimeout(2500);
      await menu(page, "Draft actions", "Save to Gmail");
      world.inbox.rejectDraftReply = true;
      await confirm(page, "Replace");
      await page.waitForTimeout(2500);
      await shot("the save's answer lost again: unsure of Gmail's copy");
      await named(page, "Check Gmail copy").click();
      await page.waitForTimeout(2500);
      await shot("checked: the save did not reach Gmail");
      world.inbox.drafts.clear();
      await menu(page, "Draft actions", "Check Gmail copy");
      await page.waitForTimeout(2500);
      await shot("Gmail's copy is gone: the draft is only on the phone");
      await menu(page, "Draft actions", "Save to Gmail");
      await shot("saved anew to Gmail, reviewed first");
      await answerNext(page, "draft-create", "rejected");
      await confirm(page, "Save");
      await page.waitForTimeout(2500);
      await shot("Gmail refused the save: the draft left as it was, the earlier notice still up");
    },
  },
  {
    id: "gmail-clash-restart",
    title: "A clash with Gmail's copy kept through a restart",
    device: "browser",
    stories: ['spec/app/inbox/drafts.md, "Story: Save my draft to Gmail and recover from a clash"'],
    async run(capture) {
      const { page, shot, world } = capture;
      await openInbox(capture);
      await compose(page, { to: "maya@lumen.example", subject: "Launch email", text: "Draft one." });
      await menu(page, "Draft actions", "Save to Gmail");
      await confirm(page, "Save");
      await page.waitForTimeout(2500);
      await page.getByRole("textbox", { name: "Message" }).fill("Draft two, mine.");
      await page.waitForTimeout(2600);
      const [id, saved] = [...world.inbox.drafts.entries()][0] ?? [];
      if (id === undefined || saved === undefined) throw new Error("no Gmail draft");
      world.inbox.drafts.set(id, { ...saved, providerDigest: "e".repeat(64), content: { ...saved.content, bodyText: "Maya's version from Gmail." } });
      await menu(page, "Draft actions", "Check Gmail copy");
      await page.waitForTimeout(2500);
      await shot("a clash with Gmail's copy");
      await page.reload({ waitUntil: "domcontentloaded", timeout: 300_000 });
      await list(page).or(page.getByRole("textbox", { name: "Message" })).filter({ visible: true }).first().waitFor();
      await page.waitForTimeout(3000);
      await shot("after a restart: the clash still waits for the owner");
    },
  },
  {
    id: "gmail-draft-held",
    title: "A Gmail draft already held by a draft on the phone is not opened twice",
    stories: ['spec/app/inbox/drafts.md, "Story: Edit a draft saved in Gmail"'],
    world(world) {
      world.inbox.drafts.set("remote-1", { id: "remote-1", messageId: "remote-message-1", providerDigest: "a".repeat(64), content: { to: ["guest@example.test"], cc: [], bcc: [], subject: "Speaker invitation", bodyText: "Would you speak at our March meetup?", plainText: true, threaded: false, attachmentCount: 0 } });
    },
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await folder(page, "Drafts");
      await row(page, "Speaker invitation").click();
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await page.getByRole("textbox", { name: "Message" }).fill("Would you speak at our March meetup? Thirty minutes.");
      await page.waitForTimeout(2600);
      await named(page, "Back from draft").click();
      await page.waitForTimeout(1500);
      await shot("Drafts: the Gmail draft and the phone's draft that holds it");
      await list(page).locator("button").filter({ hasText: "Speaker invitation" }).last().click();
      await page.waitForTimeout(2000);
      await shot("tapping the Gmail draft brings back the phone's draft that holds it, not a second copy");
    },
  },
  {
    id: "suggestion-into-draft",
    requiresLauncher: "Returns to the launcher conversation to offer replies to an open draft.",
    title: "Alpha's words offered into the draft open: add, replace, or too long",
    stories: ['spec/app/inbox/suggestion.md, "Story: Review what is offered into my email"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await compose(page, { to: "lena@ruiz.example", subject: "Thanks for dinner", text: "Hi Lena," });
      const body = page.getByRole("textbox", { name: "Message", exact: true });
      const offer = async (asked: string, answer: string) => {
        await homeAgain(capture);
        const input = page.getByRole("textbox", { name: "Message Alpha", exact: true });
        if (!(await input.isVisible())) await named(page, "Open conversation").click();
        capture.world.ask.nextReplyChunks = [answer];
        await input.fill(asked);
        await named(page, "Send").click();
        const reply = page.locator("article[aria-label='Alpha'] [data-alpha-message-text]").filter({ hasText: answer });
        await reply.click();
        await page.getByRole("menuitem", { name: "Use in email" }).click();
        const review = named(page, "Review email suggestion");
        await dialog(page).or(review).first().waitFor();
        if (await review.isVisible()) await review.click();
        await dialog(page).getByRole("button", { name: "Add", exact: true }).waitFor();
      };
      const thanks = "Thank you for dinner. It was wonderful to see you.";
      await offer("Write two lines thanking Lena for dinner.", thanks);
      await shot("offered into the draft open: Add or Replace");
      await confirm(page, "Add");
      if (await body.inputValue() !== `Hi Lena,\n\n${thanks}`) throw new Error("the suggestion was not appended exactly once");
      await shot("added below the draft's words");
      const almostFull = "Hi Lena,\n\n".padEnd(99_999, "Thank you again for a wonderful evening. ");
      await body.fill(almostFull);
      await offer("One more line about dessert.", "The apple pie was delicious.");
      await confirm(page, "Add");
      await dialog(page).getByRole("note").waitFor();
      await dialog(page).getByRole("button", { name: "Replace", exact: true }).waitFor();
      await shot("too long to add to this draft: refused whole, Replace still offered");
      await confirm(page, "Dismiss");
      if (await body.inputValue() !== almostFull) throw new Error("the oversized addition changed the draft");
      const shorter = "Thanks again for a lovely dinner, Lena.";
      await offer("Make the whole note shorter.", shorter);
      await confirm(page, "Replace");
      if (await body.inputValue() !== shorter || capture.world.inbox.changes.length !== 0) throw new Error("replacement changed more than the local draft");
      await shot("the replacement alone in the draft, nothing sent");
    },
  },
  {
    id: "home-card-standing",
    requiresLauncher: "Inspects the cards on Home while Gmail access changes.",
    title: "Home while mail is being checked, cannot be read, or has no account",
    stories: ['spec/app/inbox/index.md, "Story: Tell Home what needs attention"'],
    world(world) {
      world.inbox.stalled = true;
    },
    async run(capture) {
      const { page, shot, world } = capture;
      await page.waitForTimeout(2500);
      await cardsEnd(page);
      await shot("Home while Gmail access is still being checked: no mail card in the row");
      world.inbox.stalled = false;
      world.inbox.offline = true;
      await openInbox(capture, false);
      await named(page, "Try again").waitFor();
      await homeAgain(capture);
      await cardsEnd(page);
      await shot("Home when mail could not be read: no mail card in the row");
      world.inbox.offline = false;
      world.inbox.google = undefined;
      await openInbox(capture, false);
      await page.waitForTimeout(3000);
      await homeAgain(capture);
      await cardsEnd(page);
      await shot("Home with no Gmail account: no mail card in the row");
    },
  },
  {
    id: "session-ends",
    title: "Signing out closes a review open and shows nothing of the session before",
    stories: ['spec/app/inbox/sending.md, "Story: Start over"'],
    async run(capture) {
      const { page, shot, world, onPhone } = capture;
      await openInbox(capture);
      await choose(page, "Standup notes");
      await menu(page, "Mail options", "Archive");
      await dialog(page).waitFor();
      await shot("archiving Standup notes, under review");
      world.signedIn = false;
      await onPhone((phone) => {
        phone.signedIn = false;
      });
      await reopenInbox(capture, false);
      await page.waitForTimeout(3000);
      await shot("signed out: the review closed, nothing of the session shown");
    },
  },
  {
    id: "mail-lease-kept",
    title: "The mail lease lost after the list was read: the list kept, one more sign-in",
    stories: ['spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"'],
    async run(capture) {
      const { page, shot, onPhone } = capture;
      await openInbox(capture);
      await onPhone((world) => {
        world.mailLease.held = false;
      });
      await reopenInbox(capture, false);
      await page.waitForTimeout(4000);
      await shot("the mail lease is needed: the list kept, sign in once more");
    },
  },
  {
    id: "two-mailboxes",
    title: "Two accounts with mail of their own: a list read for one is never shown for the other",
    stories: ['spec/app/inbox/index.md, "Story: See my mail"', 'spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"'],
    async run(capture) {
      const { page, shot } = capture;
      await twoMailboxes(page);
      await openInbox(capture, false);
      await page.getByRole("button", { name: /^you@gmail\.example(?: Connected)?$/u }).click();
      await row(page, "Standup notes").waitFor();
      await shot("you@gmail.example's mail");
      let release = await hold(page, /gmail\/search.*grantId=grant-9/u);
      await named(page, "work@northpoint.example").click();
      await row(page, "Standup notes").waitFor({ state: "hidden" });
      await shot("the work account chosen, its first read still out: nothing of the other account's mail");
      await release();
      await row(page, "All hands moved to Thursday").waitFor();
      await shot("the work account's own mail");
      release = await hold(page, /gmail\/search.*grantId=grant-1(?!\d)/u);
      await named(page, "you@gmail.example").click();
      await page.waitForTimeout(1200);
      await named(page, "work@northpoint.example").click();
      await row(page, "All hands moved to Thursday").waitFor();
      await release();
      await page.waitForTimeout(3000);
      if (await row(page, "Standup notes").isVisible() || !(await row(page, "All hands moved to Thursday").isVisible())) {
        throw new Error("The earlier mailbox replaced the active account's mail");
      }
      await shot("the other account's late answer refused: the work account's mail stays");
    },
  },
  {
    id: "earlier-choice",
    title: "The account chosen in the earlier Alpha is chosen once",
    stories: ['spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"'],
    phone: () => {
      localStorage.setItem(`alpha.gmail.account-choice.v1:${JSON.stringify(["production", "user-1", "org-1"])}`, JSON.stringify("grant-9"));
    },
    world(world) {
      world.inbox.offline = true;
    },
    async run(capture) {
      const { page, shot, world } = capture;
      await twoMailboxes(page);
      world.inbox.offline = false;
      await openInbox(capture, false);
      await page.waitForTimeout(4000);
      const asked = named(page, "Try again");
      if (await asked.isVisible()) await asked.click();
      await row(page, "All hands moved to Thursday").waitFor();
      await shot("two accounts, the one the earlier Alpha chose already shown");
    },
  },
  {
    id: "connect-more",
    title: "Google's consent cannot be opened, and the account is connected anew",
    stories: ['spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"'],
    world: consentPending,
    phone: consentPhone,
    async run(capture) {
      const { page, shot, world } = capture;
      await openDisconnected(capture);
      await page.route("**/connect/initiate**", (route) => route.fulfill({ status: 503, body: "" }));
      await named(page, "Connect Gmail").click();
      await seen(page, "Gmail authorization could not be opened");
      await shot("Google's consent could not be opened: said so");
      await page.unroute("**/connect/initiate**");
      world.inbox.google = { email: "you@gmail.example", connection: "grant-1", capabilities: [...fullGrant] };
      await reopenInbox(capture);
      await shot("connected: the list");
      const release = await hold(page, "**/gmail/search**");
      world.inbox.google = { email: "you@gmail.example", connection: "grant-7", capabilities: [...fullGrant] };
      await reopenInbox(capture, false);
      await page.waitForTimeout(4000);
      await shot("the account connected under a new credential: its old list is gone, its mail being read");
      await release();
      await list(page).locator("button").first().waitFor();
      await shot("the list read under the new credential");
    },
  },
  {
    id: "thread-more",
    title: "A long conversation: More and Earlier, a page at a time",
    stories: ['spec/app/inbox/message.md, "Story: Read a message"'],
    world: (world) => longTermSheet(world, true),
    async run(capture) {
      const { page, shot } = capture;
      await openTermSheet(capture);
      const more = page.getByRole("button", { name: "More messages" }).first();
      const earlier = page.getByRole("button", { name: "Earlier messages" }).first();
      await more.waitFor();
      await shot("the newest of five, the first page of its conversation: More offered");
      await more.click();
      await seen(page, "Counsel wants the board language first");
      await page.waitForTimeout(800);
      await shot("More: the next page of the conversation, Earlier and More offered");
      await more.click();
      await page.waitForTimeout(3000);
      await shot("More again: the conversation's last page");
      await earlier.click();
      await page.waitForTimeout(3000);
      await shot("Earlier: the page before");
      await page.locator("[aria-label='Conversation'] button").filter({ hasText: "Understood" }).first().click();
      await seen(page, "Counsel wants the board language first");
      await page.waitForTimeout(1500);
      await shot("another message of the page opened in its place");
    },
  },
  {
    id: "read-closes",
    title: "A message still being read, gone from Gmail, or whose access was withdrawn as it was read",
    stories: ['spec/app/inbox/message.md, "Story: Read a message"'],
    async run(capture) {
      const { page, shot, onPhone } = capture;
      await openInbox(capture);
      const release = await hold(page, "**/gmail/read**");
      await row(page, "Standup notes").click();
      await page.waitForTimeout(1500);
      await shot("the message open, its words still being read");
      await release();
      await seen(page, "Quick notes from standup");
      await named(page, "Back to the list").click();
      await failReads(page, { status: 404, error: "not_found" });
      await row(page, "Table for 2 at 1:00").click();
      await page.waitForTimeout(4000);
      await shot("no longer in Gmail: the message closes, the list read again");
      await failReads(page, { status: 403, error: "google_reauth_required" });
      await row(page, "Your trip to Portland").click();
      await page.waitForTimeout(4000);
      await shot("access withdrawn as it was read: the message closes, the list checks the account again");
      await failReads(page);
      const release2 = await hold(page, "**/gmail/search**");
      await release2();
      await onPhone((world) => {
        world.mailLease.held = false;
      });
      await row(page, "Reservation confirmed · Oct 2").click();
      await page.waitForTimeout(4000);
      await shot("the mail lease needed for the read: the message closes, the list asks for the sign-in");
    },
  },
  {
    id: "storage-unavailable",
    title: "The drafts kept on the phone cannot be read back after a restart, then can",
    device: "browser",
    stories: ['spec/app/inbox/drafts.md, "Story: Keep my draft on the phone"', 'spec/app/inbox/drafts.md, "Story: Write a message"'],
    async run(capture) {
      const { page, shot } = capture;
      const ids = await breakDraftStorage(capture);
      await shot("after a restart the phone's drafts cannot be read: Local draft storage unavailable, Try again");
      await named(page, "Try again").click();
      await page.waitForTimeout(1500);
      await shot("tried again: still unavailable");
      await named(page, "Send email").click();
      await page.waitForTimeout(2000);
      await shot("Send email still answers a tap while the drafts cannot be read");
      if (await page.getByText("Send this email?").isVisible()) await confirm(page, "Cancel");
      await page.waitForTimeout(1200);
      await page.evaluate((kept) => { localStorage.setItem("alpha/inbox/letter-ids", kept); }, ids);
      await named(page, "Try again").click();
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await shot("readable again: the draft as it was kept");
    },
  },
  {
    id: "drafts-checking",
    title: "The drafts kept on the phone being read again, with the page's timers held at that moment",
    device: "browser",
    stories: ['spec/app/inbox/drafts.md, "Story: Keep my draft on the phone"', 'spec/app/inbox/drafts.md, "Story: Write a message"'],
    async run(capture) {
      const { page, shot } = capture;
      const ids = await breakDraftStorage(capture, true);
      await shot("the phone's drafts cannot be read: Local draft storage unavailable, Try again");
      await page.clock.pauseAt((await page.evaluate(() => Date.now())) + 2_000);
      await named(page, "Try again").click();
      await seen(page, "Checking local draft…");
      await shot("read again on Try again: Checking local draft…");
      await page.evaluate((kept) => { localStorage.setItem("alpha/inbox/letter-ids", kept); }, ids);
      await page.clock.resume();
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await page.waitForTimeout(1000);
      await shot("the phone has answered: the draft as it was kept");
    },
  },
  {
    id: "send-stopped",
    title: "A send confirmed but not yet out, stopped by an edit or by losing consent",
    stories: ['spec/app/inbox/drafts.md, "Story: Hand a draft to an operation and hear how it ended"', 'spec/app/inbox/sending.md, "Story: Send a draft I reviewed"', 'spec/app/inbox/letter.md, "Story: Change a draft"'],
    async run(capture) {
      const { page, shot, world } = capture;
      await reviewBetaSend(capture);
      await refuseDrafts(page, true);
      await confirm(page, "Send");
      await page.waitForTimeout(2500);
      await shot("confirmed, the hand-over not written to the phone: nothing sent yet");
      await page.getByRole("textbox", { name: "Message" }).fill("Build 0.9 goes out Friday instead.");
      await page.waitForTimeout(2500);
      await shot("edited before it went: the send stopped, yet it still says Sending");
      await refuseDrafts(page, false);
      await named(page, "Retry").click();
      await page.waitForTimeout(3000);
      if (world.inbox.changes.length > 0) throw new Error("a stopped send went out");
      await shot("kept on the phone again: never sent, still says Sending");
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await shot("looked at again: the new words under review");
      await refuseDrafts(page, true);
      await confirm(page, "Send");
      await page.waitForTimeout(2500);
      world.inbox.google = { email: "you@gmail.example", connection: "grant-1", capabilities: ["google.basic_identity", "google.gmail.triage", "google.gmail.manage"] };
      await reopenInbox(capture, false);
      await page.getByRole("button", { name: "Turn on" }).waitFor();
      await page.waitForTimeout(1500);
      await shot("consent to send lost before it went: stopped, Turn on, yet it still says Sending");
      if (world.inbox.changes.some((one) => one.startsWith("send"))) throw new Error("a stopped send went out");
      await refuseDrafts(page, false);
    },
  },
  {
    id: "edit-under-review",
    title: "The draft changes under an open review: a file chosen before, a contact chosen before",
    stories: ['spec/app/inbox/letter.md, "Story: Change a draft"', 'spec/app/inbox/sending.md, "Story: Send a draft I reviewed"'],
    phone: (world) => {
      const maya = world.telephony.people[0];
      if (maya !== undefined) maya.emailAddresses = [{ address: "maya@example.test", type: "home" }];
    },
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await compose(page, { to: "sam@okafor.example", subject: "Beta build notes", text: "Build 0.9 goes out Thursday." });
      const choosing = await picker(page);
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await shot("the send under review while the file picker is still out");
      await choosing.setFiles({ name: "agenda.txt", mimeType: "text/plain", buffer: Buffer.from(agenda) });
      await page.getByText("agenda.txt").first().waitFor();
      await page.waitForTimeout(1200);
      await shot("the file joined the draft under the review: the review closed, nothing says to look again");
      await page.waitForTimeout(2600);
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await shot("reviewed afresh, with the file");
      await confirm(page, "Cancel");
      await page.waitForTimeout(800);
      await named(page, "Choose contacts").click();
      await page.locator("[aria-label='Contact addresses'] button").first().waitFor();
      const release = await holdNative(page, "ElizaTelephony", "status");
      await page.locator("[aria-label='Contact addresses'] button").first().click();
      await page.waitForTimeout(600);
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await shot("the send under review while the contact chosen is still being checked");
      await release();
      await page.getByRole("button", { name: "Remove maya@example.test" }).waitFor();
      await page.waitForTimeout(1200);
      await shot("the contact joined under the review: the review closed, nothing says to look again");
    },
  },
  {
    id: "resend-found",
    title: "A resend under review while the check finds the first send went",
    stories: ['spec/app/inbox/sending.md, "Story: Send a draft I reviewed"', 'spec/app/inbox/drafts.md, "Story: Find out whether a send went"', 'spec/app/inbox/letter.md, "Story: Know what was sent"'],
    async run(capture) {
      const { page, shot, world } = capture;
      await reviewBetaSend(capture);
      world.inbox.loseSendReply = true;
      await confirm(page, "Send");
      await named(page, "Check Sent").waitFor();
      await page.getByRole("textbox", { name: "Message" }).fill("Build 0.9 goes out Thursday. Notes attached later.");
      await page.waitForTimeout(3000);
      const release = await hold(page, /inbox-v1\/operations\/[^/]+$/u);
      await named(page, "Check Sent").click();
      await page.waitForTimeout(1000);
      await shot("Check Sent still out");
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await shot("sending again under review meanwhile: it may already have gone");
      await release();
      await page.waitForTimeout(3000);
      await shot("the check found it was sent: the resend's review closed");
      await named(page, "Send again").click();
      await dialog(page).waitFor();
      await shot("sending the edited draft again, reviewed afresh: it may already have gone");
    },
  },
  {
    id: "recipient-wait",
    title: "A send that waits for a recipient, and a draft kept on leaving",
    stories: ['spec/app/inbox/sending.md, "Story: Send a draft I reviewed"', 'spec/app/inbox/drafts.md, "Story: Write a message"', 'spec/app/inbox/drafts.md, "Story: Keep my draft on the phone"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await compose(page, { subject: "Beta build notes", text: "Build 0.9 goes out Thursday." });
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await shot("no recipient: the review asks for one, Send is off");
      await confirm(page, "Cancel");
      await page.waitForTimeout(800);
      await page.getByRole("textbox", { name: "To" }).fill("sam@");
      await page.keyboard.press("Enter");
      await page.waitForTimeout(3000);
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await shot("an address Gmail does not accept: the review asks for a recipient");
      await confirm(page, "Cancel");
      await page.waitForTimeout(800);
      await named(page, "Remove invalid address sam@").click();
      await page.getByRole("textbox", { name: "To" }).fill("sam@okaf");
      await page.waitForTimeout(3000);
      await shot("an address half typed: Send is off");
      await page.getByRole("textbox", { name: "To" }).fill("sam@okafor.example");
      await page.keyboard.press("Enter");
      await page.getByRole("textbox", { name: "Message" }).fill("Build 0.9 goes out Thursday. Left right after typing this.");
      await reopenInbox(capture, false);
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await page.waitForTimeout(2500);
      await shot("Alpha left at once and Inbox opened again: the draft in front, every word kept");
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await shot("with a recipient Gmail accepts: Send is on");
    },
  },
  {
    id: "send-refused-again",
    title: "A refused send reviewed again, sent, and sent again knowingly: both in Sent",
    stories: ['spec/app/inbox/sending.md, "Story: Send a draft I reviewed"', 'spec/app/inbox/letter.md, "Story: Know what was sent"'],
    async run(capture) {
      const { page, shot } = capture;
      await refuseBetaSend(capture);
      await seen(page, "Not sent. Nothing went out.");
      await page.waitForTimeout(1500);
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await shot("the refused send under review again");
      const release = await hold(page, "**/inbox-v1/operations/*/dispatch");
      await confirm(page, "Send");
      await seen(page, "Sending");
      await page.getByRole("textbox", { name: "Message" }).fill("Build 0.9 goes out Thursday. Release notes to follow.");
      await page.waitForTimeout(800);
      await release();
      await seen(page, "Earlier version sent");
      await page.waitForTimeout(3000);
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await seen(page, "It may already have gone");
      await shot("sent again knowingly: the review says it may already have gone");
      await confirm(page, "Send");
      await list(page).locator("button").first().waitFor();
      await folder(page, "Sent");
      await page.getByText("Beta build notes").nth(1).waitFor();
      await shot("Sent: both went, the draft cleared");
    },
  },
  {
    id: "gmail-copy-gone",
    title: "Saving in flight, Gmail's copy gone and saved anew, a check that fails, a save refused",
    stories: ['spec/app/inbox/letter.md, "Story: Save a draft to Gmail"', 'spec/app/inbox/drafts.md, "Story: Save my draft to Gmail and recover from a clash"'],
    async run(capture) {
      const { page, shot, world } = capture;
      const text = page.getByRole("textbox", { name: "Message" });
      let release = await holdOnboardingSave(capture);
      await release();
      await seen(page, "Saved to Gmail");
      await text.fill("Second pass at the onboarding copy.");
      await page.waitForTimeout(3000);
      await page.route("**/inbox-v1/draft?**", (route) => route.fulfill({ status: 503, body: "" }));
      await menu(page, "Draft actions", "Check Gmail copy");
      await seen(page, "Gmail could not be reached");
      await shot("the check failed: Gmail could not be reached");
      await page.unroute("**/inbox-v1/draft?**");
      world.inbox.drafts.clear();
      release = await hold(page, "**/inbox-v1/draft?**");
      await menu(page, "Draft actions", "Check Gmail copy");
      await seen(page, "Checking Gmail's copy");
      await shot("Checking Gmail's copy");
      await release();
      await page.getByText("Not saved to Gmail").first().waitFor({ state: "hidden" });
      await page.waitForTimeout(1500);
      await shot("the copy was deleted in Gmail: the draft is the phone's only, nothing says the copy is gone");
      await menu(page, "Draft actions", "Save to Gmail");
      await dialog(page).getByText("Save to Gmail Drafts?").waitFor();
      await shot("saved anew: a new copy reviewed, not a replacement");
      await confirm(page, "Save");
      await seen(page, "Saved to Gmail");
      await page.waitForTimeout(1000);
      await shot("saved anew to Gmail");
      await text.fill("Third pass at the onboarding copy.");
      await page.waitForTimeout(3000);
      await menu(page, "Draft actions", "Check Gmail copy");
      await page.getByText("Checking Gmail's copy").first().waitFor({ state: "hidden" });
      await page.waitForTimeout(3000);
      await menu(page, "Draft actions", "Save to Gmail");
      await dialog(page).getByText("This cannot be undone").waitFor();
      await answerNext(page, "draft-replace", "rejected");
      await confirm(page, "Replace");
      await page.waitForTimeout(4000);
      await shot("Gmail refused the replacement: still Not saved to Gmail, nothing says it was refused");
      await named(page, "Back from draft").click();
      await page.waitForTimeout(1500);
      await compose(page, { to: "sam@okafor.example", subject: "A save refused", text: "Never saved before." });
      await menu(page, "Draft actions", "Save to Gmail");
      await answerNext(page, "draft-create", "rejected");
      await confirm(page, "Save");
      await page.waitForTimeout(4000);
      await shot("Gmail refused a first save: the draft as it was, nothing says it was refused");
    },
  },
  {
    id: "gmail-copy-pending",
    title: "A lost save whose receipt is still pending, a clash Alpha cannot show, a lost deletion",
    stories: ['spec/app/inbox/letter.md, "Story: Save a draft to Gmail"', 'spec/app/inbox/letter.md, "Story: Change a draft"', 'spec/app/inbox/drafts.md, "Story: Save my draft to Gmail and recover from a clash"'],
    async run(capture) {
      const { page, shot, world } = capture;
      await saveOnboardingDraft(capture);
      world.inbox.loseDraftReply = true;
      await confirm(page, "Save");
      await seen(page, "Alpha cannot confirm what happened to Gmail's copy");
      await page.waitForTimeout(2000);
      await page.route(/inbox-v1\/operations\/[^/]+$/u, (route) => route.fulfill({ status: 404, json: { error: "not_found" } }));
      await named(page, "Check Gmail copy").click();
      await page.waitForTimeout(3000);
      await shot("the receipt is still pending: the draft stays unsure of Gmail's copy");
      await page.unroute(/inbox-v1\/operations\/[^/]+$/u);
      await page.waitForTimeout(500);
      await named(page, "Check Gmail copy").click();
      await seen(page, "Your save reached Gmail");
      await page.getByRole("textbox", { name: "Message" }).fill("Second pass, mine.");
      await page.waitForTimeout(3000);
      const [id, saved] = [...world.inbox.drafts.entries()][0] ?? [];
      if (id === undefined || saved === undefined) throw new Error("no Gmail draft");
      world.inbox.drafts.set(id, { ...saved, providerDigest: "e".repeat(64), content: { ...saved.content, plainText: false, attachmentCount: 1, bodyText: "A formatted copy." } });
      await menu(page, "Draft actions", "Check Gmail copy");
      await named(page, "Restore my edits").waitFor();
      await shot("a clash with a copy Alpha cannot edit whole: only Restore my edits");
      await named(page, "Restore my edits").click();
      await seen(page, "Your edits are kept");
      await page.waitForTimeout(2500);
      await menu(page, "Draft actions", "Delete Gmail copy");
      world.inbox.rejectDraftReply = true;
      await confirm(page, "Delete");
      await seen(page, "Alpha cannot confirm what happened to Gmail's copy");
      await page.waitForTimeout(2000);
      await shot("the deletion's answer lost: unsure of Gmail's copy");
      await named(page, "Check Gmail copy").click();
      await seen(page, "Gmail's copy was not deleted");
      await shot("checked: Gmail's copy was not deleted");
      await page.waitForTimeout(2500);
      await menu(page, "Draft actions", "Delete Gmail copy");
      await answerNext(page, "draft-delete", "rejected");
      await confirm(page, "Delete");
      await page.waitForTimeout(4000);
      await shot("Gmail refused the deletion of its copy: the draft as it was");
      await menu(page, "Draft actions", "Delete Gmail copy");
      world.inbox.loseDraftReply = true;
      await confirm(page, "Delete");
      await seen(page, "Alpha cannot confirm what happened to Gmail's copy");
      await page.waitForTimeout(2000);
      await named(page, "Check Gmail copy").click();
      await seen(page, "Gmail's copy was deleted");
      await shot("checked: Gmail's copy was deleted, the draft is on this phone");
    },
  },
  {
    id: "shelf-owner",
    title: "Someone else signs in: none of the drafts set aside are shown",
    device: "browser",
    stories: ['spec/app/inbox/shelf.md, "Story: Keep drafts set aside"', 'spec/app/inbox/drafts.md, "Story: Keep my draft on the phone"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await compose(page, { to: "sam@okafor.example", subject: "Notes for Monday", text: "Three things for Monday." });
      await named(page, "Back from draft").click();
      await page.waitForTimeout(1500);
      await compose(page, { to: "lena@ruiz.example", subject: "Dinner arrangements", text: "Table for six?" });
      await named(page, "Back from draft").click();
      await page.waitForTimeout(1500);
      await folder(page, "Drafts");
      await row(page, "Dinner arrangements").waitFor();
      await shot("the owner's two drafts, set aside");
      await page.route(/\/api\/v1\/user$/u, (route) => route.fulfill({ json: { success: true, data: { id: "user-2", email: "someone-else@alpha.test", phone: "", name: "someone else", organization_id: "org-2", organization: { id: "org-2", name: "someone else" } } } }));
      await page.reload({ waitUntil: "domcontentloaded", timeout: 300_000 });
      await list(page).locator("button").first().waitFor();
      await page.waitForTimeout(3000);
      await folder(page, "Drafts");
      await page.waitForTimeout(1500);
      await shot("someone else signed in: Drafts shows none of them");
    },
  },
  {
    id: "shelf-full",
    title: "Fifty drafts set aside one by one: no more until one leaves",
    stories: ['spec/app/inbox/shelf.md, "Story: Keep drafts set aside"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      for (let at = 1; at <= 50; at += 1) {
        await compose(page, { subject: `Idea ${String(at)}`, text: "To write up." });
        await named(page, "Back from draft").click();
        await list(page).waitFor();
        await page.waitForTimeout(400);
      }
      await folder(page, "Drafts");
      await row(page, "Idea 50").waitFor();
      await shot("fifty drafts set aside");
      await compose(page, { to: "sam@okafor.example", subject: "One more", text: "The fifty-first." });
      await page.waitForTimeout(1500);
      await shot("a draft open beside fifty on the shelf: it cannot be set aside");
      const back = named(page, "Back from draft");
      if (await back.isEnabled()) {
        await back.click();
        await page.waitForTimeout(1500);
      }
      await shot("Back: the draft stays open, nothing says the shelf is full");
    },
  },
  {
    id: "contacts-asked",
    title: "Contacts asked for once, read, searched, read further, and not readable",
    stories: ['spec/app/inbox/adding.md, "Story: Add files and people to my draft"'],
    phone: (world) => {
      world.telephony.contacts = false;
      world.telephony.people = Array.from({ length: 60 }, (_, at) => ({ id: String(100 + at), displayName: `Contact ${String(at + 1)}`, givenName: "Contact", familyName: String(at + 1), phoneNumbers: [], emailAddresses: [{ address: `contact${String(at + 1)}@example.test`, type: "home" }], revision: 1 }));
    },
    async run(capture) {
      const { page, shot } = capture;
      const addresses = page.locator("[aria-label='Contact addresses'] button");
      await openInbox(capture);
      await named(page, "Compose").click();
      await named(page, "Choose contacts").waitFor();
      await shot("the draft before choosing contacts");
      const answer = await holdNative(page, "ElizaContacts", "requestPermissions");
      await named(page, "Choose contacts").click();
      await seen(page, "Reading contacts…");
      await shot("Android asks for Contacts, once: the draft waits behind it");
      await answer();
      await addresses.first().waitFor();
      await page.waitForTimeout(500);
      await shot("allowed: the phone's contacts");
      await named(page, "More contacts").click();
      await addresses.nth(55).waitFor();
      await addresses.nth(55).scrollIntoViewIfNeeded();
      await shot("More contacts: the next page");
      await page.getByRole("textbox", { name: "To" }).fill("contact 42");
      await page.waitForTimeout(2000);
      await shot("contacts searched");
      await page.getByRole("textbox", { name: "To" }).fill("nobody");
      await seen(page, "No matching contacts");
      await shot("No matching contacts");
      await page.getByRole("textbox", { name: "To" }).fill("");
      await named(page, "Choose contacts").click();
      await page.waitForTimeout(1000);
      await capture.onPhone((world) => {
        Object.defineProperty(world.telephony, "people", { get: () => { throw new Error("the address book did not answer"); }, configurable: true });
      });
      await named(page, "Choose contacts").click();
      await seen(page, "Couldn’t read contacts");
      await shot("the contacts could not be read");
    },
  },
  {
    id: "contacts-denied",
    title: "Contacts refused, then sent to Settings",
    stories: ['spec/app/inbox/adding.md, "Story: Add files and people to my draft"'],
    phone: (world) => {
      Object.defineProperty(world.telephony, "contacts", { get: () => false, set: () => undefined, configurable: true });
    },
    async run(capture) {
      const { page, shot } = capture;
      const settings = () => page.evaluate(() => (globalThis as unknown as { alphaCapture: { world: { settings: { opened: string[] } } } }).alphaCapture.world.settings.opened);
      await openInbox(capture);
      await named(page, "Compose").click();
      await named(page, "Choose contacts").waitFor();
      await shot("the draft before choosing contacts");
      await named(page, "Choose contacts").click();
      await seen(page, "Allow Contacts in Settings");
      await shot("Android refused Contacts: Allow Contacts in Settings, no Settings button");
      const before = (await settings()).length;
      await named(page, "Choose contacts").click();
      await page.waitForTimeout(2500);
      const opened = (await settings()).slice(before);
      await shot(opened.length > 0 ? `asked again: sent to Android's Settings (${opened.join(", ")})` : "asked again: Android's Settings were not opened");
    },
  },
  {
    id: "contacts-missing",
    title: "A phone without Alpha's contacts",
    device: "browser",
    stories: ['spec/app/inbox/adding.md, "Story: Add files and people to my draft"'],
    async run(capture) {
      const { page, shot } = capture;
      await openCompose(capture);
      await page.waitForTimeout(1000);
      await shot("no contacts on this phone: nothing is asked, no way to choose any, nothing says so");
    },
  },
  {
    id: "files-in",
    requiresLauncher: "Switches to Photos to offer a picture to the open draft.",
    title: "Files refused for want of room or unreadable, one removed, a photo offered to the draft open",
    stories: ['spec/app/inbox/adding.md, "Story: Add files and people to my draft"', 'spec/app/inbox/drafts.md, "Story: Write a message"', 'spec/app/inbox/letter.md, "Story: Change a draft"'],
    phone: photoForEmail,
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await compose(page, { to: "sam@okafor.example", subject: "Site visit", text: "The files from the visit." });
      await (await picker(page)).setFiles(file("floor-plan.bin", 3));
      await seen(page, "floor-plan.bin");
      await page.waitForTimeout(1500);
      await shot("a file that fits, attached");
      await (await picker(page)).setFiles(file("survey.bin", 3));
      await seen(page, "No room for that file");
      await shot("a file there is no room for: refused and said so");
      const unreadable = path.join(fs.mkdtempSync(path.join(os.tmpdir(), "alpha-capture-")), "locked.txt");
      fs.writeFileSync(unreadable, "locked");
      fs.chmodSync(unreadable, 0o000);
      await (await picker(page)).setFiles(unreadable);
      await page.waitForTimeout(3000);
      await shot("a file that cannot be read: refused and said so");
      await named(page, "Remove floor-plan.bin").click();
      await page.waitForTimeout(3000);
      await shot("the file removed, its room free again");
      await handPhoto(capture);
      await shot("a photo handed to the draft open: Attach to your draft?");
      await dialog(page).getByRole("button", { name: "Leave out", exact: true }).click();
      await page.waitForTimeout(1200);
      await shot("left out: the draft as it was");
      await handPhoto(capture);
      await dialog(page).getByRole("button", { name: "Attach", exact: true }).click();
      await seen(page, "Site visit.png");
      await page.waitForTimeout(1500);
      await shot("attached once the owner saw it");
      await (await picker(page)).setFiles(file("survey.bin", 4));
      await seen(page, "survey.bin");
      await page.waitForTimeout(3000);
      await handPhoto(capture);
      await dialog(page).getByRole("button", { name: "Attach", exact: true }).click();
      await page.waitForTimeout(2000);
      await shot("a photo handed over with no room for it: refused and said so");
    },
  },
  {
    id: "handed-no-room",
    requiresLauncher: "Offers a picture from Photos to an existing forward.",
    title: "A photo offered to a forward that has no room for it",
    stories: ['spec/app/inbox/adding.md, "Story: Add files and people to my draft"'],
    world(world) {
      const site = letter(74, "Site survey", ["INBOX"], "The survey from the visit.", "Sam Okafor <sam@okafor.example>", Date.now() - 500_000);
      world.inbox.mail.push({ ...site, card: { ...site.card, hasAttachments: true }, files: [{ partId: "1", name: "survey.zip", mimeType: "application/zip", size: 5_000_000, supported: true }] });
    },
    phone: photoForEmail,
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await row(page, "Site survey").click();
      await seen(page, "The survey from the visit");
      await menu(page, "More actions", "Forward");
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await page.waitForTimeout(3000);
      await shot("a forward whose file fills the account's room");
      await handPhoto(capture);
      await shot("the photo offered to the forward");
      await dialog(page).getByRole("button", { name: "Attach", exact: true }).click();
      await page.waitForTimeout(2000);
      await shot("no room for it: left out");
    },
  },
  {
    id: "suggestion-more",
    requiresLauncher: "Offers replies from the launcher conversation to a draft under review.",
    title: "Text offered into an email: put away, too long for a new email, the draft changed under it",
    stories: ['spec/app/inbox/suggestion.md, "Story: Review what is offered into my email"'],
    world(world) {
      world.ask.nextReplyChunks = ["Thank you for dinner, Lena. ".repeat(3800)];
    },
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await homeAgain(capture);
      await offerReply(page, "Write a very long thank you to Lena.");
      const dismiss = async () => {
        const button = dialog(page).getByRole("button", { name: "Dismiss", exact: true });
        await button.click();
        await button.waitFor({ state: "hidden" });
        const minimize = named(page, "Minimize chat");
        if (await minimize.isVisible()) await minimize.click();
        await minimize.waitFor({ state: "hidden" });
        if (capture.world.inbox.changes.length !== 0) throw new Error("dismissing an offer changed Gmail");
      };
      await confirm(page, "New email");
      await dialog(page).getByText("Too long to add", { exact: true }).scrollIntoViewIfNeeded();
      await shot("too long for a new email: refused whole, the offer stays");
      await dismiss();
      await named(page, "Compose").waitFor();
      await shot("put away: nothing begun, nothing sent");
      await compose(page, { to: "lena@ruiz.example", subject: "Thanks for dinner", text: "Hi Lena," });
      const choosing = await picker(page);
      await homeAgain(capture);
      await offerReply(page, "Write two lines thanking Lena for dinner.");
      const add = dialog(page).getByRole("button", { name: "Add", exact: true });
      const replace = dialog(page).getByRole("button", { name: "Replace", exact: true });
      await add.waitFor();
      await replace.waitFor();
      await shot("offered into the draft open, the file picker still out");
      await choosing.setFiles({ name: "agenda.txt", mimeType: "text/plain", buffer: Buffer.from(agenda) });
      await add.waitFor({ state: "hidden" });
      await replace.waitFor({ state: "hidden" });
      await dialog(page).getByRole("button", { name: "Dismiss", exact: true }).waitFor();
      await shot("the draft changed under the offer: Add and Replace are no longer offered");
      await dismiss();
      await named(page, "Remove agenda.txt").waitFor();
      if (await page.getByRole("textbox", { name: "Message", exact: true }).inputValue() !== "Hi Lena,") throw new Error("the suggestion changed the original draft");
      await shot("put away: the draft untouched by it");
    },
  },
  {
    id: "gmail-draft-beside",
    title: "A Gmail draft opened with another draft being written: neither takes the other's place",
    stories: ['spec/app/inbox/drafts.md, "Story: Edit a draft saved in Gmail"', 'spec/app/inbox/drafts.md, "Story: Set a draft aside or discard it"'],
    world: remoteDrafts,
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await compose(page, { to: "sam@okafor.example", subject: "Notes for Monday", text: "Three things for Monday." });
      await reopenInbox(capture, false);
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await page.waitForTimeout(2500);
      await shot("a draft being written stays in front: the list, and Gmail's drafts in it, cannot be tapped");
      await named(page, "Back from draft").click();
      await page.waitForTimeout(1500);
      await folder(page, "Drafts");
      await row(page, "Speaker invitation").waitFor();
      await shot("set aside first: the phone's draft beside Gmail's");
      await row(page, "Speaker invitation").click();
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await page.waitForTimeout(1500);
      await shot("the Gmail draft open");
      await named(page, "Back from draft").click();
      await page.waitForTimeout(1500);
      await row(page, "Notes for Monday").waitFor();
      await shot("both in Drafts, each its own");
      await row(page, "Notes for Monday").click();
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await page.waitForTimeout(1000);
      await shot("the draft that was being written, exactly as it was");
      await named(page, "Back from draft").click();
      await page.waitForTimeout(1500);
      await row(page, "Formatted newsletter").click();
      await seen(page, "Alpha cannot edit this draft safely");
      await shot("one Alpha cannot edit safely: Open in Gmail");
    },
  },
  {
    id: "restart-in-flight",
    title: "An archive and a send in flight when Alpha restarts: left unknown, never sent twice",
    device: "browser",
    stories: ['spec/app/inbox/sending.md, "Story: Start over"', 'spec/app/inbox/sending.md, "Story: Archive or trash mail, with Undo"', 'spec/app/inbox/drafts.md, "Story: Hand a draft to an operation and hear how it ended"'],
    async run(capture) {
      const { page, shot } = capture;
      const dispatch = "**/inbox-v1/operations/*/dispatch";
      await openInbox(capture);
      await choose(page, "Standup notes");
      await menu(page, "Mail options", "Archive");
      await dialog(page).waitFor();
      await shot("a review open as Alpha restarts");
      await restarted(page);
      await page.waitForTimeout(2500);
      await shot("after the restart: the review forgotten, nothing changed");
      const dispatches: string[] = [];
      const dispatched = () => dispatches.length;
      await page.route(dispatch, (route) => { dispatches.push(route.request().url()); });
      await swipe(page, "Standup notes");
      await dialog(page).waitFor();
      await confirm(page, "Yes");
      await page.waitForTimeout(15_000);
      if (dispatched() !== 1) throw new Error(`the archive was asked ${String(dispatched())} times`);
      await shot("the archive in flight, its answer still out");
      await restarted(page);
      await page.waitForTimeout(3000);
      await seen(page, "Not sure 1 email was changed.");
      await shot("after the restart: the archive's outcome unknown, Dismiss");
      await named(page, "Dismiss").click();
      await compose(page, { to: "sam@okafor.example", subject: "Beta build notes", text: "Build 0.9 goes out Thursday." });
      await named(page, "Send email").click();
      await dialog(page).waitFor();
      await confirm(page, "Send");
      await seen(page, "Sending");
      await page.waitForTimeout(2500);
      await shot("the send in flight, its answer still out");
      await restarted(page);
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await page.waitForTimeout(3000);
      if (dispatched() !== 2) throw new Error(`dispatched ${String(dispatched())} times`);
      const body = page.getByRole("textbox", { name: "Message", exact: true });
      if (await body.inputValue() !== "Build 0.9 goes out Thursday.") throw new Error("the interrupted send lost its draft");
      const unknown = page.getByRole("note").filter({ has: named(page, "Send again") }).filter({ has: named(page, "Dismiss") });
      const check = named(page, "Check Sent");
      await unknown.waitFor();
      await check.waitFor();
      if (await named(page, "Send email").isEnabled()) throw new Error("the original send became available while its outcome was unknown");
      await shot("after restart, the original draft is back with Check Sent");
      await check.click();
      await check.waitFor({ state: "hidden" });
      const request = new URL(dispatches[1] ?? "").pathname.split("/").at(-2);
      const reads = capture.world.inbox.receiptReads;
      if (!request || reads.length !== 1 || reads[0] !== request) throw new Error("Check Sent did not read exactly the interrupted send's receipt");
      await unknown.waitFor();
      if (await named(page, "Send email").isEnabled() || await check.isVisible()) throw new Error("the missing receipt enabled another send or check");
      await unknown.getByRole("button", { name: "Dismiss", exact: true }).click();
      if (!(await named(page, "Back from draft").isEnabled())) throw new Error("the interrupted send still holds the draft");
      await shot("dismissed, the draft can be set aside or discarded");
      await menu(page, "Draft actions", "Discard");
      await dialog(page).getByRole("button", { name: "Discard", exact: true }).waitFor();
      await dialog(page).getByText("This email may already have been sent. Discarding the draft cannot recall it.", { exact: true }).waitFor();
      await shot("discarding the local draft warns that the email may have gone");
      await confirm(page, "Discard");
      await body.waitFor({ state: "hidden" });
      await list(page).waitFor();
      if (dispatched() !== 2 || reads.length !== 1 || capture.world.inbox.changes.length !== 0) throw new Error("the send was repeated or its receipt read twice");
      await shot("the owner discarded the draft on the phone, neither request repeated");
    },
  },
  {
    id: "session-held",
    title: "Signing out stops an archive held with Undo, and a request in flight tells nothing",
    stories: ['spec/app/inbox/sending.md, "Story: Start over"', 'spec/app/inbox/sending.md, "Story: Archive or trash mail, with Undo"'],
    async run(capture) {
      const { page, shot, world, onPhone } = capture;
      const signed = async (into: boolean) => {
        world.signedIn = into;
        await onPhone((phone, now) => {
          phone.signedIn = now === true;
        }, into);
        await reopenInbox(capture, false);
        if (into) await list(page).locator("button").first().waitFor();
        else await named(page, "Sign in").waitFor();
      };
      await openInbox(capture);
      await swipeToUndo(page, "Standup notes");
      await shot("the archive recorded, held with Undo");
      await signed(false);
      await shot("signed out: nothing of the session, no Undo");
      await page.waitForTimeout(11_000);
      await signed(true);
      await row(page, "Standup notes").waitFor();
      if (world.inbox.changes.length > 0) throw new Error("the held archive went out after signing out");
      await shot("signed in again after the window: Standup notes still in Inbox, the archive never went out");
      const release = await hold(page, "**/inbox-v1/operations/*/dispatch");
      await swipe(page, "Dinner Friday?");
      await dialog(page).waitFor();
      await confirm(page, "Yes");
      await page.waitForTimeout(14_000);
      await shot("another archive in flight");
      await signed(false);
      await release();
      await page.waitForTimeout(2000);
      await shot("signed out while it was in flight: its answer tells nothing");
      await signed(true);
      await page.waitForTimeout(2500);
      await shot("signed in again: the list as Gmail has it, no notice of the session before");
    },
  },
  {
    id: "archive-refused",
    title: "An archive Gmail refuses: the message back in the list, said so",
    stories: ['spec/app/inbox/sending.md, "Story: Archive or trash mail, with Undo"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await swipe(page, "Standup notes");
      await dialog(page).waitFor();
      await shot("the swipe's review");
      await confirm(page, "No");
      await page.waitForTimeout(1200);
      await shot("No: nothing chosen, nothing changed");
      await swipe(page, "Standup notes");
      await dialog(page).waitFor();
      await answerNext(page, "archive", "rejected");
      await confirm(page, "Yes");
      await named(page, "Undo").waitFor();
      await named(page, "Undo").waitFor({ state: "hidden" });
      await row(page, "Standup notes").waitFor();
      await page.waitForTimeout(800);
      await shot("the archive refused by Gmail once its window passed");
    },
  },
  {
    id: "archive-consent-lost",
    title: "An archive held with Undo, stopped because the account lost consent to change mail",
    stories: ['spec/app/inbox/sending.md, "Story: Archive or trash mail, with Undo"', 'spec/app/inbox/access.md, "Story: Do only what the grant allows"'],
    async run(capture) {
      const { page, shot, world } = capture;
      await openInbox(capture);
      await swipeToUndo(page, "Standup notes");
      world.inbox.google = { email: "you@gmail.example", connection: "grant-1", capabilities: ["google.basic_identity", "google.gmail.triage", "google.gmail.send"] };
      await reopenInbox(capture);
      await page.waitForTimeout(13_000);
      await shot("consent to change mail lost under the Undo: Standup notes back, the archive never went out");
      if (world.inbox.changes.length > 0) throw new Error("the archive went out without consent");
    },
  },
];


const speaker = { id: "remote-1", messageId: "remote-message-1", providerDigest: "a".repeat(64), content: { to: ["guest@example.test"], cc: [], bcc: [], subject: "Speaker invitation", bodyText: "Would you speak at our March meetup?", plainText: true, threaded: false, attachmentCount: 0 } };

/** Alpha opened again from what the phone kept, wherever it was left. */
async function reopened(page: Page) {
  await page.reload({ waitUntil: "domcontentloaded", timeout: 300_000 });
  await page.locator("[data-alpha-home-layer]").first().waitFor({ state: "attached" });
  await page.waitForTimeout(6000);
}

const more: Flow[] = [
  {
    id: "connect-popup-blocked",
    title: "Connect Gmail in a browser that blocks the pop-up: window.open answers null (authorization.vibe gmailAuthorizationWindow)",
    device: "browser",
    stories: ['spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"'],
    world(world) {
      world.inbox.google = undefined;
      world.inbox.consent = { authUrl: "https://accounts.google.com/o/oauth2/v2/auth?state=alpha-capture", requests: [], opened: [] };
    },
    async run(capture) {
      const { page, shot } = capture;
      await openDisconnected(capture);
      await page.evaluate(() => { window.open = () => null; });
      await named(page, "Connect Gmail").click();
      await seen(page, "Allow pop-ups to connect Gmail");
      await shot("the pop-up blocked: Allow pop-ups to connect Gmail");
    },
  },
  {
    id: "read-open-closes",
    title: "A message open and read when Alpha restarts, loses read access, or is signed out: it closes",
    stories: ['spec/app/inbox/message.md, "Story: Read a message"'],
    async run(capture) {
      const { page, shot, world, onPhone } = capture;
      const opened = async () => {
        await row(page, "Standup notes").click();
        await seen(page, "Quick notes from standup");
        await page.waitForTimeout(1000);
      };
      await openInbox(capture);
      await opened();
      await shot("Standup notes open and read");
      await restarted(page);
      await page.waitForTimeout(2500);
      await shot("after a restart: nothing open, the list");
      await opened();
      world.inbox.google = { email: "you@gmail.example", connection: "grant-1", capabilities: ["google.basic_identity", "google.calendar.read"] };
      await awayAndBack(page, 2500);
      await page.waitForTimeout(2500);
      await shot("read access withdrawn with the message open: it closes");
      world.inbox.google = { email: "you@gmail.example", connection: "grant-1", capabilities: [...fullGrant] };
      await awayAndBack(page, 2500);
      await list(page).locator("button").first().waitFor();
      await opened();
      world.signedIn = false;
      await onPhone((phone) => { phone.signedIn = false; });
      await awayAndBack(page, 2500);
      await page.waitForTimeout(2500);
      await shot("signed out with the message open: it closes");
    },
  },
  {
    id: "gmail-copy-restart",
    title: "A save to Gmail, then a deletion of its copy, each in flight when Alpha restarts",
    stories: ['spec/app/inbox/drafts.md, "Story: Hand a draft to an operation and hear how it ended"', 'spec/app/inbox/drafts.md, "Story: Write a message"', 'spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"'],
    async run(capture) {
      const { page, shot, world } = capture;
      const replies: string[] = [];
      const onlyCopyStatus = async (status: "saving" | "saved" | "deleting" | "unknown") => {
        if (!standalone(page, "Inbox")) return;
        const response = await page.evaluate(() => {
          const host: Window & { alphaThinScreen?: ThinWebScreenBridge } = window;
          return host.alphaThinScreen?.read();
        });
        const offer = response?.offer;
        if (!offer || offer.view !== "inbox" || offer.layer !== `inbox-copy-${status}` || offer.controls.length !== 0
          || response?.reviewOffer || response?.labels || Object.keys(offer).some((key) => !["protocol", "view", "layer", "revision", "controls"].includes(key))) {
          throw new Error(`Expected only the visible Gmail copy status (${status})`);
        }
      };
      async function interrupt(action: "Save" | "Delete") {
        const saving = action === "Save";
        const dispatch = "**/inbox-v1/operations/*/dispatch";
        const gate = Promise.withResolvers<void>();
        const completed = Promise.withResolvers<boolean>();
        await page.route(dispatch, async (route) => {
          const response = await route.fetch().catch(() => undefined);
          completed.resolve(response?.ok() === true);
          await gate.promise;
          if (response) await route.fulfill({ response }).catch(() => undefined);
        }, { times: 1 });
        try {
          const [request] = await Promise.all([page.waitForRequest(dispatch), confirm(page, action)]);
          const id = new URL(request.url()).pathname.split("/").at(-2);
          if (!id || !(await completed.promise) || world.inbox.drafts.size !== (saving ? 1 : 0)) throw new Error("Gmail did not complete the reviewed draft operation");
          replies.push(id);
          await seen(page, saving ? "Saving to Gmail" : "Deleting Gmail copy");
          await onlyCopyStatus(saving ? "saving" : "deleting");
          await shot(saving ? "save in flight, Gmail has the draft" : "deletion in flight, Gmail has removed the copy");
          await restarted(page);
        } finally {
          gate.resolve();
        }
        const check = named(page, "Check Gmail copy");
        await check.waitFor();
        await onlyCopyStatus("unknown");
        await shot(saving ? "after restart, the save needs checking" : "after restart, the deletion needs checking");
        await check.click();
        await seen(page, saving ? "Your save reached Gmail" : "Gmail's copy was deleted. Your draft is on this phone.");
        if (saving) await onlyCopyStatus("saved");
        if (await page.getByRole("textbox", { name: "Message", exact: true }).inputValue() !== "First pass at the onboarding copy.") throw new Error("the local draft was lost");
        const kinds = world.inbox.changes.map((one) => one.split(" ")[0]).join(",");
        if (kinds !== (saving ? "draft-create" : "draft-create,draft-delete") || world.inbox.receiptReads.join(",") !== replies.join(",")) throw new Error("the operation was repeated or its receipt was not checked exactly once");
        await shot(saving ? "the original save reached Gmail" : "the original deletion reached Gmail, the local draft remains");
      }
      await saveOnboardingDraft(capture);
      await interrupt("Save");
      await menu(page, "Draft actions", "Delete Gmail copy");
      await interrupt("Delete");
    },
  },
  {
    id: "offer-restart",
    requiresLauncher: "Restarts with offers from Photos and the launcher conversation.",
    title: "A photo offered to the draft open, and an offer of Alpha's words under review, when Alpha restarts",
    stories: ['spec/app/inbox/adding.md, "Story: Add files and people to my draft"', 'spec/app/inbox/suggestion.md, "Story: Review what is offered into my email"'],
    phone: photoForEmail,
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await compose(page, { to: "sam@okafor.example", subject: "Site visit", text: "The files from the visit." });
      await handPhoto(capture);
      await shot("a photo handed to the draft open: Attach to your draft?");
      await reopened(page);
      await shot("after a restart: no offer of the photo");
      await reopenInbox(capture, false);
      await page.waitForTimeout(2500);
      await shot("Inbox after the restart: the draft as last kept, the photo not in it");
      await homeAgain(capture);
      await offerReply(page, "Write two lines thanking Lena for dinner.");
      await shot("Alpha's words offered into an email, under review");
      await reopened(page);
      await shot("after a restart: the offer gone, nothing begun");
    },
  },
  {
    id: "gmail-draft-send",
    title: "Send a draft saved in Gmail: the app sends its draftId with the send, which the cloud refuses as invalid_request (mail-operations.vibe:359, operations.vibe:76)",
    stories: ['spec/app/inbox/sending.md, "Story: Send a draft I reviewed"'],
    world(world) {
      world.inbox.drafts.set("remote-1", speaker);
    },
    async run(capture) {
      const { page, shot } = capture;
      await page.route(/inbox-v1\/operations$/u, async (route) => {
        const asked = route.request().postDataJSON() as { proposal?: { kind?: string; draftId?: string } };
        if (asked.proposal?.kind === "send" && asked.proposal.draftId !== undefined) await route.fulfill({ status: 400, json: { error: "invalid_request" } });
        else await route.fallback();
      });
      await openInbox(capture);
      await folder(page, "Drafts");
      await row(page, "Speaker invitation").click();
      await page.getByRole("textbox", { name: "Message" }).waitFor();
      await page.waitForTimeout(2000);
      await shot("the Gmail draft open, Send offered");
      await named(page, "Send email").click();
      await page.waitForTimeout(4000);
      await shot("Send: the cloud refuses a send that names the Gmail draft");
      if (await dialog(page).isVisible()) {
        await shot("what the review shows");
        const send = dialog(page).getByRole("button", { name: "Send", exact: true });
        if (await send.isEnabled()) {
          await send.click();
          await page.waitForTimeout(4000);
          await shot("after Send in the review");
        }
      }
      await named(page, "Back from draft").click();
      await page.waitForTimeout(1500);
      await folder(page, "Drafts");
      await shot("Drafts: Gmail's copy still there, nothing sent");
    },
  },
  {
    id: "one-at-a-time",
    title: "One change at a time: a second swipe under an archive's Undo, and Send off while its outcome is unknown and unseen",
    stories: ['spec/app/inbox/sending.md, "Story: Archive or trash mail, with Undo"', 'spec/app/inbox/sending.md, "Story: Send a draft I reviewed"'],
    async run(capture) {
      const { page, shot } = capture;
      await openInbox(capture);
      await compose(page, { to: "sam@okafor.example", subject: "Friday agenda", text: "Three items for Friday." });
      await named(page, "Back from draft").click();
      await list(page).waitFor();
      await page.waitForTimeout(1200);
      let dispatches = 0;
      await page.route("**/inbox-v1/operations/*/dispatch", (route) => {
        dispatches += 1;
        return route.abort("connectionreset");
      });
      await swipe(page, "Standup notes");
      await confirm(page, "Yes");
      await named(page, "Undo").waitFor();
      await swipe(page, "Dinner Friday?");
      await page.waitForTimeout(600);
      if (!(await row(page, "Dinner Friday?").isVisible()) || await dialog(page).isVisible()
        || capture.world.inbox.changes.length > 0) throw new Error("An unavailable swipe opened or changed a message");
      await shot("a second swipe while the archive is held with Undo: nothing offered");
      await page.waitForTimeout(12_000);
      await seen(page, "Dismiss");
      await shot("the archive's outcome unknown, not yet seen");
      await folder(page, "Drafts");
      await row(page, "Friday agenda").click();
      await page.getByRole("textbox", { name: "Message", exact: true }).waitFor();
      const send = named(page, "Send email");
      const explanation = page.getByText("Dismiss this notice before sending.");
      await explanation.waitFor();
      if (await send.isEnabled()) throw new Error("An unseen archive result did not block sending");
      await shot("the notice explains why Send is unavailable");
      await named(page, "Dismiss").click();
      await explanation.waitFor({ state: "hidden" });
      if (!(await send.isEnabled()) || dispatches !== 1 || capture.world.inbox.changes.length > 0) throw new Error("Dismiss should only restore Send");
      await shot("the owner acknowledged the archive outcome, Send is available and nothing was sent");
    },
  },
];

export const inbox: AreaFlows = { area: "inbox", flows: [...flows, ...more] };
