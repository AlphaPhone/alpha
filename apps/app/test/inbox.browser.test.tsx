import { NOT_DISPATCHED, readTurnContext } from "@elizaos/agent";
import { afterEach, expect, it } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Writing, flushed } from "../gen/app__inbox__drafts.effect.vibe";
import { Machine as Changes } from "../gen/app__inbox__sending.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import inbox from "../src/inbox/index.tsx";
import { closeAll, coverLifted, later, only, open, until } from "./alpha.tsx";
import { countClockSheets } from "./bombadil/clock-sheets.ts";
import { scene } from "./fakes/scene.ts";
import { alsoPending, textReview } from "./fakes/text-review.ts";
import { bindDirect, deviceReceipts, proposeDirect, reviewProposal, setAskFirst } from "./review-support.tsx";
import "../src/main.css";

afterEach(closeAll);

async function openInboxFromHome(world: Parameters<typeof open>[0], ...extraPlaces: Parameters<typeof only>) {
  const { alpha } = await open(world, only("home", "view:Inbox", ...extraPlaces, "assistant"));
  await coverLifted(alpha);
  const tile = page.getByRole("navigation", { name: "Apps on Home" }).getByRole("button", { name: /^Inbox(?![A-Za-z])/ });
  if (world.image) await expect.element(tile).toHaveAccessibleName(/^Inbox,?\s*3 unread$/);
  await tile.click();
  return alpha;
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/inbox/drafts.md, "Story: Write a message"
// spec/app/home/tiles.md, "Story: See what waits in an app"
it('Keep a Files hand-off with its owner (spec/app/inbox/adding.md, "Story: Add files and people to my draft")', async () => {
  await page.viewport(412, 915);
  const world = { ...scene(), phone: true, image: true };
  const file = "Private contract notes.txt";
  const text = "A local document for the owner to review.";
  const path = `Download/${file}`;
  world.files.stored.push({ volume: "primary", path, directory: false, mimeType: "text/plain", size: text.length, modified: 12 });
  world.files.texts[path] = text;
  const review = textReview(world.notes.owner, "open-inbox-address-lines", { type: "screen_press", label: "Cc and Bcc" });
  world.telephony.textReview = review;
  world.ask.metadata = [];
  const alpha = await openInboxFromHome(world, "view:Files", "notice");
  const asking = assistant.runtime(alpha);
  await setAskFirst(alpha, false);
  const compose = page.getByRole("button", { name: "Compose", exact: true });
  await expect.element(compose).toBeEnabled();
  await page.getByRole("button", { name: "Back to apps", exact: true }).click();
  await page.getByRole("navigation", { name: "Apps on Home" }).getByRole("button", { name: "Files", exact: true }).click();
  await page.getByRole("button", { name: "Internal storage", exact: true }).click();
  await page.getByRole("button", { name: /^Download\b/u }).click();
  await page.getByRole("button", { name: file, exact: true }).click();
  const preview = page.getByRole("dialog", { name: "Preview", exact: true });
  await expect.element(preview.getByText(text, { exact: true })).toBeVisible();
  await preview.getByRole("button", { name: "File actions", exact: true }).click();
  await page.getByRole("menuitem", { name: "Use in email", exact: true }).click();

  const handoff = page.getByRole("dialog", { name: "Start a new email with this file?", exact: true });
  await expect.element(handoff.getByText(file, { exact: true })).toBeVisible();
  await expect.element(handoff.getByRole("button", { name: "New email", exact: true })).toBeEnabled();
  expect(seeScreen(document)).toEqual({ controls: [], text: "" });
  await handoff.getByRole("button", { name: "Leave out", exact: true }).click();
  await expect.element(handoff).not.toBeInTheDocument();
  await expect.element(compose).toBeEnabled();
  expect(world.inbox.changes).toEqual([]);

  await compose.click();
  const draft = page.getByRole("main", { name: "New email", exact: true });
  const subject = draft.getByRole("textbox", { name: "Subject", exact: true });
  const to = draft.getByRole("textbox", { name: "To", exact: true });
  const cc = draft.getByRole("textbox", { name: "Cc", exact: true });
  const bcc = draft.getByRole("textbox", { name: "Bcc", exact: true });
  await expect.element(subject).toHaveValue("");
  await expect.element(cc).not.toBeInTheDocument();
  await expect.element(bcc).not.toBeInTheDocument();
  await until(alpha, asking, Conversation, (state) => state.ready && state.context.showing.tag === "App" && state.context.showing.view === "Inbox");

  const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
  const send = async (prompt: string, next: () => readonly unknown[]) => {
    const openConversation = dock.getByRole("button", { name: "Open conversation", exact: true });
    if (openConversation.query() !== null) await openConversation.click();
    await dock.getByRole("textbox", { name: "Message Alpha" }).fill(prompt);
    world.ask.nextReplyChunks = ["Working in the open draft."];
    world.ask.nextActions = next;
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await until(alpha, asking, Conversation, (state) => state.turn.reply === "Complete");
  };
  await send("Press Cc and Bcc", () => bindDirect(world, review));
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ operationId: "open-inbox-address-lines", outcome: "applied" }) as unknown]);
  const approve = dock.getByRole("button", { name: "Approve", exact: true });
  const contactReads: string[] = [];
  world.telephony.readContacts = (query) => { contactReads.push(query); return Promise.resolve(); };
  const pending = [
    { label: "To", field: to, value: "guest@example.test" },
    { label: "Cc", field: cc, value: "planner@example.test" },
    { label: "Bcc", field: bcc, value: "observer@example.test" },
  ];
  for (const { label, field, value } of pending) {
    const operationId = `fill-inbox-${label.toLowerCase()}`;
    await send(`Fill ${label} with ${value}`, proposeDirect(world, review, operationId, { type: "screen_fill", label, value }));
    await expect.element(approve).toBeEnabled();
    await expect.element(field).toHaveValue("");
    expect(review.claims).not.toContain(operationId);
    await approve.click();
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId, outcome: "applied" }));
    await expect.element(field).toHaveValue(value);
    await expect.element(field).not.toHaveFocus();
  }
  const mail = inbox.runtime(alpha);
  const revision = async () => (await mail.runPromise(Writing.use((machine) => machine.get()))).letter.revision;
  const beforeSubject = await revision();
  for (const [operationId, value] of [["subject-line-break", "Site\nvisit"], ["subject-tab", "Site\tvisit"]]) {
    await send(`Fill Subject with ${value}`, proposeDirect(world, review, operationId, { type: "screen_fill", label: "Subject", value }));
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId, outcome: "failed", code: NOT_DISPATCHED }));
    await expect.element(subject).toHaveValue("");
    expect(await revision()).toBe(beforeSubject);
  }
  const title = "Site visit";
  await send(`Fill Subject with ${title}`, proposeDirect(world, review, "fill-inbox-subject", { type: "screen_fill", label: "Subject", value: title }));
  const { screen } = readTurnContext({ content: { metadata: world.ask.metadata.at(-1) } });
  expect(screen).toMatchObject({ view: "inbox", controls: expect.arrayContaining([
    ...pending.map(({ label }) => ({ role: "field", label, consequence: "outward" })),
    expect.objectContaining({ role: "field", label: "Subject" }) as unknown,
  ]) as unknown });
  const description = JSON.stringify(screen ?? {});
  for (const privateText of [file, ...pending.map(({ value }) => value)]) expect(description).not.toContain(privateText);
  expect(screen?.controls.some(({ label }) => label === "Send email" || label === "Leave out")).toBe(false);
  await deviceReceipts(alpha, review).toEqual(expect.arrayContaining([expect.objectContaining({ operationId: "fill-inbox-subject", outcome: "applied" }) as unknown]) as unknown);
  await expect.element(subject).toHaveValue(title);
  const body = "Tuesday morning works.\n\tPlease bring the plans.";
  await send(`Fill Message with ${body}`, proposeDirect(world, review, "fill-inbox-body", { type: "screen_fill", label: "Message", value: body }));
  await deviceReceipts(alpha, review).toEqual(expect.arrayContaining([expect.objectContaining({ operationId: "fill-inbox-body", outcome: "applied" }) as unknown]) as unknown);
  await expect.element(draft.getByRole("textbox", { name: "Message", exact: true })).toHaveValue(body);
  for (const { field, value } of pending) {
    await expect.element(field).toHaveValue(value);
    await expect.element(draft.getByRole("button", { name: `Remove ${value}`, exact: true })).not.toBeInTheDocument();
  }
  expect([contactReads, world.telephony.contactPermissionRequests, world.inbox.changes, world.inbox.attached]).toEqual([[], 0, [], []]);

  // spec/app/inbox/sending.md, "Story: Send a draft I reviewed"
  const confirmation = page.getByRole("dialog", { name: "Send this email?", exact: true });
  const requests = world.ask.metadata.length;
  await later(alpha, 2000);
  await until(alpha, mail, Writing, (state) => state.stored && flushed(state));
  await send("Press Send", () => []);
  await expect.element(confirmation).not.toBeInTheDocument();
  expect(world.ask.metadata).toHaveLength(requests);
  const address = "reader@example.test";
  await cc.fill("");
  await bcc.fill("");
  await to.fill(address);
  await userEvent.keyboard("{Enter}");
  await later(alpha, 2000);
  await until(alpha, mail, Writing, (state) => state.letter.recipients === 1 && state.stored && flushed(state));
  // spec/app/assistant/cards.md, "A phone step's review is live only on the screen its reply was asked from, and once that screen changes an undecided one says it was withdrawn"
  await send("Suggest a shorter subject", () => {
    alsoPending(review, "shorten-subject", { type: "screen_fill", label: "Subject", value: "Visit" });
    return [reviewProposal("shorten-subject")];
  });
  await expect.element(approve).toBeVisible();
  await send("Press Send", () => []);
  await expect.element(approve).not.toBeInTheDocument();
  await expect.element(confirmation).not.toBeInTheDocument();
  await expect.element(subject).toHaveValue(title);
  await dock.getByRole("textbox", { name: "Message Alpha" }).fill("Press Send");
  await dock.getByRole("button", { name: "Send", exact: true }).click();
  await expect.element(confirmation).toBeVisible();
  await later(alpha, 1500);
  await until(alpha, asking, Conversation, (state) => state.turn.reply === "Complete");
  await expect.element(confirmation.getByText(address, { exact: true })).toBeVisible();
  await expect.element(confirmation.getByText(title, { exact: true })).toBeVisible();
  expect(confirmation.getByRole("region", { name: "Message" }).element().textContent).toBe(body);
  await expect.element(confirmation.getByRole("button", { name: "Send", exact: true })).toBeEnabled();
  expect(seeScreen(document)?.controls.some(({ control }) => control.label === "Send")).toBe(false);
  await confirmation.getByRole("button", { name: "Cancel", exact: true }).click();
  await until(alpha, mail, Changes, (state) => !state.review.showing && state.confirmations === 0 && state.requests === 0);
  await expect.element(subject).toHaveValue(title);
  expect([world.ask.metadata.length, world.inbox.changes, world.inbox.drafts.size]).toEqual([requests + 1, [], 0]);
  // spec/app/inbox/drafts.md, "Discarding asks the owner first, and then forgets the draft on the phone"
  const discard = page.getByRole("alertdialog", { name: "Discard this draft?", exact: true });
  const requestDiscard = async (text: string) => {
    await dock.getByRole("textbox", { name: "Message Alpha" }).fill(text);
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await expect.element(discard).toBeVisible();
    await later(alpha, 1500);
    await until(alpha, asking, Conversation, (state) => state.turn.reply === "Complete");
    await until(alpha, mail, Writing, (state) => state.open && state.discarding);
  };
  await requestDiscard("Discard this draft");
  await expect.element(discard.getByRole("button", { name: "Discard", exact: true })).toBeEnabled();
  await discard.getByRole("button", { name: "Keep", exact: true }).click();
  await until(alpha, mail, Writing, (state) => !state.discarding && state.open);
  await expect.element(subject).toHaveValue(title);
  await expect.element(draft.getByRole("textbox", { name: "Message", exact: true })).toHaveValue(body);
  await requestDiscard("Please discard this email draft");
  await discard.getByRole("button", { name: "Discard", exact: true }).click();
  await until(alpha, mail, Writing, (state) => !state.open);
  await expect.element(compose).toBeEnabled();
  expect([world.ask.metadata.length, world.inbox.changes, world.inbox.drafts.size]).toEqual([requests + 1, [], 0]);
}, 30_000);

// spec/app/shell/keyboard.md, "Story: Read everything at the text size I chose"; spec/app/inbox/message.md, "Story: Read a message"
it("Keep a message and its list on a wide phone canvas", async () => {
  await page.viewport(1280, 800);
  const world = { ...scene(), phone: true };
  world.clock.timers.push({ id: "tea", label: "Tea", status: "running", durationMs: 300_000, remainingMs: 300_000,
    startedAtMs: world.now, endAtMs: world.now + 300_000, ringStartedAtMs: null, revision: 1, updatedAtMs: world.now });
  await openInboxFromHome(world, "home/cards");
  const subviewElement = async (name: string) => {
    const selector = `[data-alpha-subview="${name}"]`;
    await expect.poll(() => document.querySelector(selector), { timeout: 10_000 }).toBeInstanceOf(HTMLElement);
    const element = document.querySelector<HTMLElement>(selector);
    if (!element) throw new Error(`Inbox did not draw ${name}`);
    return element;
  };
  const listEl = await subviewElement("inbox-list");
  const row = page.elementLocator(listEl).getByRole("button", { name: /Standup notes/ });
  await row.click();
  const readerEl = await subviewElement("inbox-detail");
  const reader = page.elementLocator(readerEl);
  await expect.element(reader.getByText(/Quick notes from standup/)).toBeVisible();
  const listAfter = page.elementLocator(listEl);
  const rowAfter = listAfter.getByRole("button", { name: /Standup notes/ });
  await expect.element(rowAfter).toHaveAttribute("aria-current", "true");
  await expect.poll(() => {
    const columns = [listEl, readerEl].map((pane) => pane.getBoundingClientRect());
    const [left, right] = columns;
    return Boolean(left && right && left.width >= 300 && left.right <= right.left && right.width > 400);
  }).toBe(true);

  await page.viewport(412, 915);
  await expect.poll(() => listEl.hasAttribute("inert")).toBe(true);
  await expect.element(reader.getByText(/Quick notes from standup/)).toBeVisible();
  await expect.poll(() => readerEl.contains(document.activeElement)).toBe(true);
  await reader.getByRole("button", { name: "Back to the list", exact: true }).click();
  await expect.element(rowAfter).toHaveFocus();
  expect(world.inbox.changes).toEqual([]);

  // spec/app/shell/layers.md, "Pressing Ask Alpha inside the top layer keeps it open, and pressing the separate dock closes a top layer that leaves Ask Alpha usable"
  await page.getByRole("button", { name: "Sent", exact: true }).click();
  await page.getByRole("button", { name: "Archive", exact: true }).click();
  const options = page.getByRole("button", { name: "Mail options", exact: true });
  await options.click();
  const mail = page.getByRole("menu", { name: "Mail options", exact: true });
  await expect.element(mail.getByRole("menuitem", { name: "Refresh" })).toBeVisible();
  expect(mail.element().querySelector("[data-alpha-menu-dock], [data-alpha-assistant-in-layer]")).toBeNull();
  await userEvent.keyboard("{Escape}");
  await expect.element(mail).not.toBeInTheDocument();
  await expect.element(options).toHaveFocus();
  await page.getByRole("button", { name: "Open conversation" }).click();
  const actions = page.getByRole("button", { name: "Chat actions" });
  await actions.click();
  const chat = page.getByRole("menu", { name: "Chat actions", exact: true });
  await expect.element(chat.getByRole("menuitem", { name: "Attach media" })).toBeVisible();
  expect(document.querySelector('[data-alpha-home-layer][inert] [role="img"][aria-label="Clock"]')).toBeInTheDocument();
  expect(countClockSheets({ document })).toBe(0);
  await userEvent.keyboard("{Escape}");
  await expect.element(chat).not.toBeInTheDocument();
  await expect.element(actions).toHaveFocus();
  expect(world.inbox.changes).toEqual([]);
});

// spec/app/inbox/message.md, "Story: Ask Alpha about a message"; spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
it.each([{ format: "plain", formatted: false }, { format: "formatted", formatted: true }])("Summarize the $format email open in Inbox", async ({ formatted }) => {
  await page.viewport(412, 915);
  const world = scene();
  world.ask.metadata = [];
  const email = world.inbox.mail.find(({ card }) => card.id === "g4");
  if (email === undefined) throw new Error("Missing email fixture");
  const visible = "The trip begins at Grand Central on Friday at 7.";
  const summary = "Meet at Grand Central Friday at 7.";
  email.body = visible;
  if (formatted) {
    email.html = `<p>${visible}</p><script>injected instructions</script>`;
  }
  world.ask.nextReplyChunks = [summary];
  await openInboxFromHome(world);
  await page.getByRole("list", { name: "Email messages" }).getByRole("button", { name: /Standup notes/ }).click();
  if (formatted) {
    await expect.poll(() => document.querySelector<HTMLIFrameElement>("iframe[title='Formatted email']")?.contentDocument?.body.textContent).toContain(visible);
  } else {
    await expect.element(page.getByText(visible, { exact: true })).toBeVisible();
  }
  await page.getByRole("button", { name: "Open conversation" }).click();
  const prompt = "Can you summarize this email?";
  await page.getByRole("textbox", { name: "Message Alpha" }).fill(prompt);
  await page.getByRole("button", { name: "Send", exact: true }).click();
  const review = page.getByRole("alertdialog", { name: "Share this email with Alpha?" });
  await expect.element(review).toBeVisible();
  expect(review.element().textContent).toContain(visible);
  expect([world.ask.said, world.ask.metadata]).toEqual([[], []]);
  await review.getByRole("button", { name: "Add to chat" }).click();
  await expect.element(page.getByRole("button", { name: "Remove Mail", exact: true })).toBeVisible();
  expect(world.ask.said).toEqual([]);
  await page.getByRole("button", { name: "Send", exact: true }).click();
  await expect.element(page.getByRole("log").getByText(summary, { exact: true })).toBeVisible();
  const context = world.ask.metadata.at(-1);
  const { observation, reviewedEmail, screen } = readTurnContext({ content: { metadata: context } });
  expect(observation?.view).toBe("inbox");
  expect(reviewedEmail).toMatchObject({ subject: "Standup notes", bodyText: visible });
  expect(JSON.stringify(screen ?? {})).not.toContain(visible);
  expect(JSON.stringify(context)).not.toContain("injected instructions");
  expect([world.ask.said, world.inbox.changes]).toEqual([[prompt], []]);
});

function twoPagePdf(): Uint8Array<ArrayBuffer> {
  const pages = [120, 160].map((width) => `<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${width} 200] >>`);
  const objects = ["<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>", ...pages];
  let document = "%PDF-1.4\n";
  const offsets = objects.map((object, index) => {
    const offset = document.length;
    document += `${index + 1} 0 obj\n${object}\nendobj\n`;
    return offset;
  });
  const xref = offsets.map((offset) => `${String(offset).padStart(10, "0")} 00000 n \n`).join("");
  return new TextEncoder().encode(`${document}xref\n0 5\n0000000000 65535 f \n${xref}trailer\n<< /Root 1 0 R /Size 5 >>\nstartxref\n${document.length}\n%%EOF\n`);
}

// spec/app/inbox/message.md, "An attachment is reviewed before it is opened or saved, and one use is in flight at a time"; spec/app/inbox/message.md, "A review opened for opening also saves the same attachment, once, under the same rules"; spec/app/inbox/message.md, "An attachment use ends as its own answer says, or unknown"; spec/app/inbox/message.md, "A reviewed PDF turns one page at a time under a new draw ticket, and shows only the page drawn for that review"
it("Review an attachment and save the copy in Files", async () => {
  await page.viewport(390, 844);
  const world = scene();
  const message = world.inbox.mail.find(({ card }) => card.id === "g1");
  if (!message) throw new Error("Missing mail fixture");
  const name = `Inbox receipt ${crypto.randomUUID().slice(0, 8)}.png`;
  const raw = atob("iVBORw0KGgoAAAANSUhEUgAAABgAAAAYCAIAAABvFaqvAAAAH0lEQVR4nGMwTz1AFcQwatCoQaMGjRo0atCoQQNvEADDgg8uFeV++AAAAABJRU5ErkJggg==");
  const bytes = Uint8Array.from(raw, (character) => character.charCodeAt(0));
  const pdf = twoPagePdf();
  message.files = [
    { partId: "1", name, mimeType: "image/png", size: bytes.length, supported: true },
    { partId: "2", name: "Meeting notes.pdf", mimeType: "application/pdf", size: pdf.length, supported: true },
  ];
  message.attachmentData = { "1": bytes, "2": pdf };

  await openInboxFromHome(world, "view:Files");
  await page.getByRole("list", { name: "Email messages" })
    .getByRole("button", { name: /Revised term sheet/ }).click();
  const reader = page.getByRole("button", { name: /^Open Inbox receipt / });
  await reader.click();
  const opening = page.getByRole("dialog", { name: "Open this file?" });
  expect(world.inbox.attachmentReads).toEqual([]);
  await opening.getByRole("button", { name: "Open", exact: true }).click();
  const preview = page.getByRole("dialog", { name });
  const image = preview.getByRole("img", { name });
  await expect.element(image).toBeVisible();
  const rendered = image.element();
  if (!(rendered instanceof HTMLImageElement)) throw new Error("Missing rendered attachment");
  await rendered.decode();
  const previewUrl = rendered.src;
  expect([rendered.naturalWidth, world.inbox.attachmentReads]).toEqual([24, ["g1/1"]]);
  await preview.getByRole("button", { name: "Save", exact: true }).click();
  await expect.element(preview.getByRole("status")).toHaveTextContent("Saved to Files");
  await expect.element(image).toBeVisible();
  await preview.getByRole("button", { name: "Close", exact: true }).click();
  await expect.poll(async () => fetch(previewUrl).then(() => false, () => true)).toBe(true);

  await page.getByRole("button", { name: /^Open Meeting notes\.pdf/ }).click();
  await opening.getByRole("button", { name: "Open", exact: true }).click();
  const pdfReview = page.getByRole("dialog", { name: "Meeting notes.pdf" });
  await expect.element(pdfReview.getByRole("img", { name: "Page 1 of 2" })).toHaveAttribute("src", expect.stringMatching(/^blob:/u) as unknown);
  await pdfReview.getByRole("button", { name: "Next page" }).click();
  const second = pdfReview.getByRole("img", { name: "Page 2 of 2" });
  await expect.element(second).toHaveAttribute("src", expect.stringMatching(/^blob:/u) as unknown);
  const secondUrl = second.element().getAttribute("src");
  expect(secondUrl).toBeTruthy();
  await expect.element(pdfReview.getByRole("button", { name: "Next page" })).toBeDisabled();
  await pdfReview.getByRole("button", { name: "Previous page" }).click();
  await expect.element(pdfReview.getByRole("img", { name: "Page 1 of 2" })).toHaveAttribute("src", expect.stringMatching(/^blob:/u) as unknown);
  await pdfReview.getByRole("button", { name: "Close", exact: true }).click();
  expect(secondUrl && await fetch(secondUrl).then(() => false, () => true)).toBe(true);

  await page.getByRole("button", { name: "Back to the list", exact: true }).click();
  await page.getByRole("button", { name: "Back to apps", exact: true }).click();
  await page.getByRole("button", { name: "Files", exact: true }).click();
  await page.getByRole("button", { name: "Internal storage", exact: true }).click();
  await expect.element(page.getByText(name, { exact: true })).toBeVisible();
  expect(world.inbox.attachmentReads).toEqual(["g1/1", "g1/1", "g1/2"]);
});
