import type { DeviceOperation, JournalEntry } from "@elizaos/agent";
import type { Page } from "playwright";
import { alsoPending, askedPage, textReview } from "../../fakes/text-review.ts";
import type { Scene } from "../../fakes/scene.ts";
import type { AreaFlows, Capture, Flow, PhoneWorld } from "../flow.ts";
import { agentActivity, control, field, openChat, send, sendLost, write } from "./assistant.ts";
import { askSheet, homeAgain } from "./shell.ts";
import { reviewCopy, said, talkingInChat } from "./voice.ts";

type Reviewed = Parameters<typeof textReview>[2];

/** The agent's proposal `id` of `operation`, which the resident lists for this phone's review. */
const proposing = (id: string, operation: Reviewed, others: readonly [string, DeviceOperation][] = []) => (world: Scene) => {
  const review = textReview(world.notes.owner, id, operation);
  review.proposal.expiresAt = new Date(Date.now() + 3_600_000).toISOString();
  for (const [other, also] of others) alsoPending(review, other, also);
  world.telephony.textReview = review;
};

/** The agent's proposal the flow was given. */
function reviewed(world: Scene) {
  const review = world.telephony.textReview;
  if (review === undefined) throw new Error("no proposal in this world");
  return review;
}

function asksPage(world: Scene, reply: string) {
  const review = reviewed(world);
  world.ask.nextReplyChunks = [reply];
  world.ask.nextActions = (_metadata, capabilities) => askedPage(review, `m${String(world.ask.said.length)}u`, capabilities);
}

/** The phone's action journal, and the texts Android took, kept through a restart, as Android keeps them. */
const keptJournal = (world: PhoneWorld) => {
  const key = "capture-journal";
  const journal = new Map<string, JournalEntry>(JSON.parse(sessionStorage.getItem(key) ?? "[]") as [string, JournalEntry][]);
  const set = journal.set.bind(journal);
  journal.set = (id, entry) => {
    set(id, entry);
    sessionStorage.setItem(key, JSON.stringify([...journal]));
    return journal;
  };
  (world.telephony as { enrollment?: { journal: Map<string, JournalEntry> } }).enrollment = { journal };
  for (const [id, record] of JSON.parse(sessionStorage.getItem("capture-sent") ?? "[]") as [string, never][]) world.telephony.journal.set(id, record);
};

async function bareHome({ page, press }: Capture) {
  await homeAgain(page, press);
  if (await askSheet(page).isVisible()) await press("home");
  await control(page, "Open conversation").waitFor();
}

/** The history of phone actions: Settings, About, Agent activity. */
async function phoneActions(capture: Capture) {
  const { page } = capture;
  await bareHome(capture);
  await capture.open("Settings");
  await control(page, "About").click();
  await control(page, /Agent activity/).click();
  await page.waitForTimeout(2500);
}

/** Ask Alpha raised again over Home. */
async function backToChat(capture: Capture) {
  await bareHome(capture);
  await openChat(capture.page);
  await capture.page.waitForTimeout(1500);
}

/** The last visible decision named `name`, pressed. */
const tapped = (page: Page, name: RegExp) => page.getByRole("button", { name }).filter({ visible: true }).last().click();

/** What the agent lists of each proposal in `ids` kept for the owner's review. */
const kept = (ids: readonly string[]) => () => ids.map((proposalId) => ({ action: "PROPOSE_DEVICE_ACTION", data: { proposalId, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }));

/** Asked in Ask Alpha, the agent proposes `ids` for review and says only so. */
async function proposed({ page, world }: Capture, asked: string, ids: readonly string[], reply = reviewCopy) {
  world.ask.nextReplyChunks = [reply];
  world.ask.nextActions = kept(ids);
  if (await control(page, "Open conversation").isVisible()) await openChat(page);
  const replies = page.locator("[role=log] article").getByText(reply, { exact: true });
  const earlier = await replies.count();
  await send(page, asked);
  await replies.nth(earlier).waitFor();
  await page.waitForTimeout(2500);
}

const sms = { type: "sms_send", recipients: ["+14155550100"], body: "Running ten minutes late, save me a seat!", subscriptionId: 1 } satisfies Reviewed;

/** A text the owner asks for: the agent may put in it only a number the owner wrote (eliza's spec/agent/deviceActions/telephony.md). */
const asksFor = ({ body }: { readonly body: string }) => `Text +1 415 555 0100: ${body}`;

/** A page whose address the owner types. */
const alphacompute = { type: "browser_navigate", url: "https://www.alphacompute.ai/" } satisfies Reviewed;

/** The same text asked for later, reworded. */
const hourLate = { ...sms, body: "Running an hour late, start without me." };

/** A call or a text for a contact the owner named, whom the phone finds. */
const maya = { kind: "contact", query: "Maya" } as const;

const mayaNumbers = (phone: PhoneWorld) => {
  const person = phone.telephony.people.find((one) => one.displayName === "Maya Chen");
  if (!person) throw new Error("Missing Maya in Contacts");
  person.phoneNumbers = [{ number: "+14155550132", type: "mobile" }, { number: "+14155550195", type: "work" }];
};

/** The number of Maya's that the card offers, chosen. */
const choseMaya = (page: Page, number = "(415) 555-0132") => page.getByRole("group", { name: "Choose a phone number" })
  .getByRole("button", { name: /^Maya Chen/ }).filter({ hasText: number }).click();

const noCalls = (phone: PhoneWorld) => {
  if (phone.telephony.placed.length || phone.telephony.dialed.length) throw new Error("A refused call reached the phone");
};

/** The agent's answer to a latest-sender read, which eliza words from the phone's receipt (`latestSenderReply`, packages/agent/src/device-actions/latest-sender.vibe). */
async function answersRead({ page, world }: Capture) {
  await page.route("**/read-completion", async (route) => {
    const response = await route.fetch();
    const answer = (await response.json()) as { reply?: object };
    const receipt = reviewed(world).receipts.at(-1) as { result?: { numberEnding?: string } } | undefined;
    await route.fulfill({ response, json: answer.reply === undefined ? answer
      : { reply: { ...answer.reply, text: `Your latest incoming SMS came from the number ending in ${receipt?.result?.numberEnding ?? ""}.` } } });
  });
}

/** The agent's answers to `asked` held until the page is gone; the returned function lets later ones through. */
async function heldUntilRestart(page: Page, asked: string) {
  let restarted = false;
  await page.route(asked, (route) => restarted ? route.fallback() : undefined);
  return () => { restarted = true; };
}

/** What eliza's host answers while its store cannot be reached (agent-host `device-actions/proposal-review.vibe`). */
const storeUnavailable = { status: 503, json: { error: "store_unavailable" } };

/** The page keeps the account it was changed to through a restart, as the phone does. */
const keepsAccount = (world: PhoneWorld) => {
  const kept = sessionStorage.getItem("capture-account");
  if (kept !== null) Object.assign(world.notes, JSON.parse(kept));
};

/** Another account signed in while Alpha stays open: Android restarts the agent on that account's own directory, which holds nothing yet (eliza's agent service lifecycle: another account's key restarts the agent on that account's directory). */
async function anotherAccount(capture: Capture) {
  const { world } = capture;
  const account = { owner: "second-agent", ownerIdentity: "second-account" };
  Object.assign(world.notes, account);
  const theirs = textReview(account.owner, "theirs", sms);
  theirs.workflow = { binding: {} as never, offered: () => false };
  world.telephony.textReview = theirs;
  world.ask.kept.clear();
  await capture.onPhone((phone, next) => {
    sessionStorage.setItem("capture-account", JSON.stringify(next));
    Object.assign(phone.notes, next);
    void (globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, input: object) => Promise<unknown> } }).Capacitor.nativePromise("ElizaAgent", "restart", {});
  }, account);
  await capture.page.waitForTimeout(3000);
}

/** One kind of request on its card, decided by `decide` or left waiting. */
function kind(id: string, title: string, operation: Reviewed, asked: string, decide?: string, then?: string, phone?: Flow["phone"]): Flow {
  return {
    ...(phone === undefined ? {} : { phone }),
    id: `kind-${id}`,
    title,
    stories: [
      'spec/app/approvals/operation.md, "Story: Know what the agent is asking for"',
      'spec/app/approvals/proposal.md, "Story: Be asked before Alpha acts"',
      ...(decide === undefined ? [] : ['spec/app/approvals/proposal.md, "Story: Have it done once"' as const]),
    ],
    world: proposing(id, operation),
    async run(capture) {
      const { page } = capture;
      await proposed(capture, asked, [id]);
      await capture.shot(`the card for ${title.toLowerCase()}`);
      if (decide === undefined) return;
      await control(page, decide).click();
      await page.waitForTimeout(3000);
      await capture.shot("decided: what the phone does next");
      if (then === undefined) return;
      await page.getByRole("region", { name: "Camera request" }).getByRole("button", { name: then, exact: true }).click();
      await page.waitForTimeout(3000);
      await capture.shot("the photo taken for Alpha");
      await control(page, "Open conversation").click();
      await page.waitForTimeout(1500);
      await capture.shot("the outcome under the reply: the photo, ready to send");
    },
  };
}

/** The agent asking to read the latest texter's number, its answer acknowledged by the agent's journal once the read is done. */
const readable = (world: Scene) => {
  proposing("reviewed-read", { type: "sms_latest_sender" })(world);
  world.telephony.textReview?.journal.set("reviewed-read", { acknowledged: true } as unknown as JournalEntry);
};

/** In Ask Alpha, the owner asks a question only a read of the phone answers, and the agent asks to read it. */
async function askedToRead({ page, world }: Capture) {
  await openChat(page);
  const review = world.telephony.textReview;
  if (review === undefined) throw new Error("no read to review");
  world.ask.nextReplyChunks = [reviewCopy];
  world.ask.nextActions = () => {
    const chat = [...world.ask.kept].at(-1);
    const owner = chat?.[1].messages.at(-1);
    if (chat !== undefined && owner?.role === "user" && typeof owner.clientMessageId === "string") {
      review.readOrigin = { version: 1, requestId: owner.clientMessageId, conversationId: chat[0], inReplyTo: owner.id };
    }
    return kept(["reviewed-read"])();
  };
  await send(page, "What are the last four digits of the latest SMS sender?");
}

/** The read allowed, its answer held at the agent while the owner `then` does something else. */
async function answerHeld(capture: Capture) {
  const { page } = capture;
  await capture.page.route("**/read-completion", () => undefined);
  await askedToRead(capture);
  await page.waitForTimeout(3500);
  await page.getByRole("button", { name: /^(Allow|Approve|Read)/ }).filter({ visible: true }).last().click();
  await page.waitForTimeout(2500);
}

/** A protected screen: Settings' password manager. */
async function protectedScreen(capture: Capture) {
  const { page } = capture;
  await bareHome(capture);
  await capture.open("Settings");
  const settings = page.getByRole("region", { name: "Settings" });
  await settings.getByRole("button", { name: "Privacy", exact: true }).click();
  await settings.getByRole("button", { name: "Password manager", exact: true }).click();
  await settings.locator('[data-settings-page="Password manager"]').waitFor();
  await page.locator('[data-alpha-unavailable="sensitive"]').waitFor({ state: "attached" });
}

/** Settings' Privacy, with Ask before Alpha acts switched on. */
async function askFirst(capture: Capture) {
  const { page } = capture;
  await capture.open("Settings");
  await control(page, "Privacy").click();
  await page.getByRole("switch", { name: /^Ask before Alpha acts/ }).first().click();
  await page.waitForTimeout(1500);
}

export const approvals: AreaFlows = {
  area: "approvals",
  flows: [
    {
      id: "text-approve",
      title: "Approve a text the agent proposed",
      stories: [
        'spec/app/approvals/proposal.md, "Story: Be asked before Alpha acts"',
        'spec/app/approvals/proposal.md, "Story: Decide"',
        'spec/app/approvals/proposal.md, "Story: Have it done once"',
        'spec/app/approvals/index.md, "Story: One action at a time"',
        'spec/app/approvals/operation.md, "Story: Know what the agent is asking for"',
      ],
      world: proposing("reviewed-text", sms),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, asksFor(sms), ["reviewed-text"]);
        await capture.shot("the text's card: who, what, Send and Decline");
        await control(page, "Send this text").click();
        await page.waitForTimeout(3000);
        await capture.shot("approved: the text sent once, its result under the reply");
      },
    },
    {
      id: "text-decline",
      title: "Decline what the agent proposed",
      stories: [
        'spec/app/approvals/proposal.md, "Story: Decide"',
        'spec/app/approvals/proposal.md, "Story: Be asked before Alpha acts"',
      ],
      world: proposing("declined-text", sms),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, asksFor(sms), ["declined-text"]);
        await capture.shot("the card before deciding");
        await page.getByRole("button", { name: /^Decline/ }).filter({ visible: true }).last().click();
        await page.waitForTimeout(2500);
        await capture.shot("declined: nothing sent, the result says Declined");
      },
    },
    {
      id: "page-open",
      title: "Open a page the agent proposed",
      stories: [
        'spec/app/approvals/proposal.md, "Story: Decide"',
        'spec/app/approvals/proposal.md, "Story: Have it done once"',
        'spec/app/approvals/index.md, "Story: One action at a time"',
      ],
      world: proposing("page-open", { type: "browser_navigate", url: "https://en.wikipedia.org/wiki/Golden_Gate_Bridge" }),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, "Open the Wikipedia article about the Golden Gate Bridge", ["page-open"]);
        await capture.shot("a page's card with Open");
        await control(page, "Open").click();
        await page.waitForTimeout(4000);
        await capture.shot("the page opened in Browser once approved");
      },
    },
    {
      id: "direct-page",
      title: "A page that is all I asked for opens without a card; anything more in the message waits for review",
      stories: [
        'spec/app/approvals/direct.md, "Story: Let Alpha show me things without asking each time"',
        'spec/app/approvals/operation.md, "Story: Know what the agent is asking for"',
      ],
      world: proposing("direct-page", alphacompute, [["more-page", alphacompute], ["more-trash", { type: "files_trash", paths: ["Download/lease.pdf"] }]]),
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        asksPage(world, "Opening alphacompute.ai.");
        await send(page, "Open https://www.alphacompute.ai/");
        await page.waitForTimeout(5000);
        await capture.shot("the page I typed opened straight away");
        await capture.press("home");
        await page.waitForTimeout(1200);
        await proposed(capture, "Open https://www.alphacompute.ai/ and delete lease.pdf from Download", ["more-page", "more-trash"]);
        await capture.shot("the page and a deletion in one message: both wait for review");
      },
    },
    {
      id: "direct-two-pages",
      title: "Two pages typed in one message",
      stories: ['spec/app/approvals/direct.md, "Story: Let Alpha show me things without asking each time"'],
      world: proposing("page-one", alphacompute, [["page-two", { type: "browser_navigate", url: "https://en.wikipedia.org/wiki/Golden_Gate_Bridge" }]]),
      async run(capture) {
        await proposed(capture, "Open https://www.alphacompute.ai/ and https://en.wikipedia.org/wiki/Golden_Gate_Bridge", ["page-one", "page-two"]);
        await capture.shot("two pages in one message: neither opened, each on its card");
      },
    },
    {
      id: "several-waiting",
      title: "Several requests waiting: one declined, one carried out",
      stories: [
        'spec/app/approvals/index.md, "Story: One action at a time"',
        'spec/app/approvals/operation.md, "Story: Know what the agent is asking for"',
      ],
      world(world) {
        proposing("draft-first", { type: "sms_compose", target: maya, body: "Lands at six, terminal 2.", draft: true }, [
          ["photo-second", { type: "camera_capture_photo" }],
          ["page-third", { type: "browser_navigate", url: "https://en.wikipedia.org/wiki/Golden_Gate_Bridge" }],
        ])(world);
        world.telephony.textReview?.extraCapabilities.push("camera.capture-photo.v1", "files.browser.v1", "files.shown-target.v1", "browser.open-direct.v1");
      },
      async run(capture) {
        const { page } = capture;
        await proposed(capture, "Draft Maya a text that I land at six at terminal 2, take a photo of the board and open the Wikipedia article about the bridge", ["draft-first", "photo-second", "page-third"]);
        await capture.shot("three requests waiting under the reply");
        await page.mouse.move(195, 500);
        await page.mouse.wheel(0, -600);
        await capture.shot("the first of the waiting requests");
        await page.getByRole("button", { name: /^Decline/ }).filter({ visible: true }).first().click();
        await page.waitForTimeout(3000);
        await capture.shot("one declined, the others still waiting");
        await control(page, "Open").click();
        await page.waitForTimeout(3500);
        await capture.shot("the page approved and opened in Browser");
        await capture.press("back");
        await page.waitForTimeout(1500);
        await openChat(page).catch(() => undefined);
        await page.waitForTimeout(1000);
        await capture.shot("back in the chat: Declined and Done, the photo's card gone");
        await phoneActions(capture);
        await capture.shot("the history: the photo is still waiting for approval though its card is gone");
      },
    },
    kind("photo", "Take a photo", { type: "camera_capture_photo" }, "Take a photo of the whiteboard", "Approve", "Take photo", (world) => {
      world.camera.galleryVolume = "external_primary";
      const taken = world.photos.rows.find((one) => one.id === "m:external_primary:i:1");
      if (taken !== undefined) Object.assign(taken, { owned: true, name: "Agent capture.jpg", revision: "agent-capture" });
    }),
    kind("trash", "Move files to the trash", { type: "files_trash", paths: ["Download/during.pdf", "Download/earlier.pdf"] }, "Delete during.pdf and earlier.pdf from Download", "Decline"),
    kind("move", "Move files", { type: "files_move", paths: ["Download/lease.pdf"], dest: "Documents" }, "Move lease.pdf from Download into Documents"),
    kind("share", "Share a file", { type: "files_share", paths: ["Download/lease.pdf"] }, "Share lease.pdf from Download"),
    kind("draft", "Open a text draft", { type: "sms_compose", target: maya, body: "Meet at the front door", draft: true }, "Draft a text to Maya: meet at the front door"),
    {
      id: "read-answer",
      title: "Allow a read and get the answer it was for",
      stories: [
        'spec/app/approvals/lease.md, "Story: Get the answer a read was for"',
        'spec/app/approvals/index.md, "Story: Get the answer a read was for"',
      ],
      world: readable,
      async run(capture) {
        const { page } = capture;
        await answersRead(capture);
        await askedToRead(capture);
        await page.waitForTimeout(3500);
        await capture.shot("a read waiting for the owner's leave");
        await page.getByRole("button", { name: /^(Allow|Approve|Read)/ }).filter({ visible: true }).last().click();
        await page.waitForTimeout(4000);
        await capture.shot("the read allowed: the agent's answer under the question");
      },
    },
    {
      id: "read-declined",
      title: "Decline a read: the answer it was for is given up",
      stories: [
        'spec/app/approvals/lease.md, "Story: Get the answer a read was for"',
        'spec/app/approvals/index.md, "Story: Get the answer a read was for"',
      ],
      world: readable,
      async run(capture) {
        const { page } = capture;
        await askedToRead(capture);
        await page.waitForTimeout(3500);
        await page.getByRole("button", { name: /^Decline/ }).filter({ visible: true }).last().click();
        await page.waitForTimeout(3000);
        await capture.shot("the read declined: no answer is asked for");
      },
    },
    {
      id: "read-left",
      title: "Leave the conversation while a read's answer is written, or restart",
      stories: [
        'spec/app/approvals/lease.md, "Story: Get the answer a read was for"',
        'spec/app/approvals/index.md, "Story: Get the answer a read was for"',
      ],
      world: readable,
      async run(capture) {
        const { page } = capture;
        await answerHeld(capture);
        await capture.shot("the read allowed, its answer held at the agent: only the reply shows");
        await agentActivity(capture);
        await control(page, "New conversation").click();
        await page.waitForTimeout(1500);
        await capture.shot("another conversation opened: the answer is given up, nothing of it here");
        await agentActivity(capture);
        await page.waitForTimeout(1500);
        await page.getByRole("button", { name: /^Restore conversation: / }).filter({ visible: true }).first().click();
        await page.waitForTimeout(2500);
        await capture.shot("back in the first conversation: no answer, and nothing says it was given up");
      },
    },
    {
      id: "read-restart",
      title: "Alpha restarts while a read's answer is being written",
      stories: [
        'spec/app/approvals/lease.md, "Story: Get the answer a read was for"',
        'spec/app/approvals/index.md, "Story: Get the answer a read was for"',
      ],
      world: readable,
      phone: keptJournal,
      async run(capture) {
        const { page } = capture;
        await answerHeld(capture);
        await capture.shot("the read allowed, its answer being written");
        await page.reload();
        await capture.home();
        await openChat(page);
        await page.waitForTimeout(3000);
        await capture.shot("after a restart: no answer, and nothing says it is unconfirmed");
        await phoneActions(capture);
        await capture.shot("the history of phone actions after the restart: the read, finished");
      },
    },
    {
      id: "read-protected",
      title: "A protected screen while a read's answer is being written",
      stories: [
        'spec/app/approvals/lease.md, "Story: Get the answer a read was for"',
        'spec/app/approvals/index.md, "Story: Get the answer a read was for"',
      ],
      world: readable,
      async run(capture) {
        const { page } = capture;
        const release: (() => void)[] = [];
        await answersRead(capture);
        await page.route("**/read-completion", async (route) => {
          await new Promise<void>((resolve) => { release.push(resolve); });
          await route.fallback();
        });
        await askedToRead(capture);
        await page.waitForTimeout(3500);
        await tapped(page, /^(Allow|Approve|Read)/);
        await page.waitForTimeout(2000);
        await capture.shot("the read allowed, its answer being written");
        await protectedScreen(capture);
        await capture.shot("the password manager on screen while the answer is written");
        for (const one of release) one();
        await page.waitForTimeout(2000);
        await control(page, "Open conversation").click();
        await page.waitForTimeout(1500);
        const answer = page.getByText(/^Your latest incoming SMS came from the number ending in /);
        if (await answer.isVisible()) throw new Error("A read answer was shown over the password manager");
        await capture.shot("Ask Alpha over the protected screen: no answer shown");
        await backToChat(capture);
        if (await answer.isVisible()) throw new Error("An abandoned read answer reappeared after leaving the password manager");
        await capture.shot("back on Home: the answer was given up, nothing says so");
      },
    },
    {
      id: "read-failed",
      title: "A read the phone could not do: the answer is given up",
      stories: [
        'spec/app/approvals/lease.md, "Story: Get the answer a read was for"',
        'spec/app/approvals/index.md, "Story: Get the answer a read was for"',
      ],
      world: readable,
      async run(capture) {
        const { page } = capture;
        await askedToRead(capture);
        await page.waitForTimeout(3500);
        await capture.onPhone((phone) => { (phone.telephony as { sms: string }).sms = "denied"; });
        await tapped(page, /^(Allow|Approve|Read)/);
        await page.waitForTimeout(4000);
        await capture.shot("the read could not be completed: the chip says so, no answer");
      },
    },
    {
      id: "read-refused-answer",
      title: "A read whose answer the agent could not write",
      stories: [
        'spec/app/approvals/lease.md, "Story: Get the answer a read was for"',
        'spec/app/approvals/index.md, "Story: Get the answer a read was for"',
      ],
      world: readable,
      async run(capture) {
        const { page } = capture;
        await page.route("**/read-completion", (route) => route.fulfill({ status: 502, json: { error: "completion_failed" } }));
        await askedToRead(capture);
        await page.waitForTimeout(3500);
        await tapped(page, /^(Allow|Approve|Read)/);
        await page.waitForTimeout(4000);
        await capture.shot("the agent could not answer: unconfirmed");
      },
    },
    {
      id: "approved-restart",
      title: "Alpha restarts while an approved text is being sent",
      stories: ['spec/app/approvals/proposal.md, "Story: Pick up after a restart"', 'spec/app/approvals/proposal.md, "Story: Have it done once"'],
      world: proposing("held-text", sms),
      phone: keptJournal,
      async run(capture) {
        const { page } = capture;
        await proposed(capture, asksFor(sms), ["held-text"]);
        await capture.onPhone((phone) => { phone.telephony.hold = new Promise<void>(() => undefined); });
        await control(page, "Send this text").click();
        await page.waitForTimeout(2500);
        await capture.shot("approved while Android holds the send: the card gone, no progress shown");
        await page.reload();
        await capture.home();
        await page.waitForTimeout(3000);
        await openChat(page);
        await page.waitForTimeout(3000);
        await capture.shot("after the restart: no card and no outcome shown in the chat");
        await phoneActions(capture);
        await capture.shot("the history of phone actions after the restart: read back on the phone, nothing sent");
      },
    },
    {
      id: "restart-pending-history",
      title: "A pending text after restart stays in Agent activity until I decline",
      stories: [
        'spec/app/approvals/proposal.md, "Story: Decide"',
        'spec/app/settings/activity.md, "Story: Answer for what the agent did on the phone"',
      ],
      world: proposing("pending-text", sms),
      async run(capture) {
        const { page, world } = capture;
        const review = reviewed(world);
        await proposed(capture, asksFor(sms), ["pending-text"]);
        await control(page, "Send this text").waitFor();
        await capture.shot("a text awaiting my decision");
        await page.reload();
        await capture.home();
        await openChat(page);
        await capture.shot("the restarted chat offers no stale Send action");
        if (await control(page, "Send this text").isVisible()) throw new Error("The restarted chat offered the old Send action");
        await phoneActions(capture);
        const actions = page.locator('[data-settings-page="Agent activity"]');
        await actions.getByText(/^Waiting for approval( · |$)/).waitFor();
        const decline = actions.getByRole("button", { name: "Decline", exact: true });
        await decline.waitFor();
        await capture.shot("the pending request in Agent activity");
        await decline.click();
        await decline.waitFor({ state: "hidden" });
        await actions.getByText(/^Declined( · |$)/).waitFor();
        await capture.shot("declined once after restart");
        if (review.rejections.join() !== review.proposal.id || review.decisions.length || review.claims.length) throw new Error("Unexpected decision after restart");
        await capture.onPhone((phone) => { if (phone.telephony.sent.length) throw new Error("The pending text was sent"); });
      },
    },
    {
      id: "restart-sent",
      title: "Alpha restarts after Android took an approved text, before Alpha heard of it",
      stories: ['spec/app/approvals/proposal.md, "Story: Pick up after a restart"'],
      world: proposing("taken-text", sms),
      phone: keptJournal,
      async run(capture) {
        const { page } = capture;
        await proposed(capture, asksFor(sms), ["taken-text"]);
        const answer = await heldUntilRestart(page, "**/receipt");
        await control(page, "Send this text").click();
        await page.waitForTimeout(3000);
        await capture.onPhone((phone) => { sessionStorage.setItem("capture-sent", JSON.stringify([...phone.telephony.journal])); });
        await capture.shot("Android took the text, the agent has not answered");
        answer();
        await page.reload();
        await capture.home();
        await page.waitForTimeout(3000);
        await phoneActions(capture);
        await capture.shot("the history of phone actions after the restart: the text was sent once");
      },
    },
    {
      id: "restart-unknown",
      title: "Alpha restarts during an action it cannot read back: unknown, and I say whether it happened",
      stories: [
        'spec/app/approvals/proposal.md, "Story: Pick up after a restart"',
        'spec/app/approvals/proposal.md, "Story: Have it done once"',
      ],
      world: proposing("held-photo", { type: "camera_capture_photo" }),
      phone: keptJournal,
      async run(capture) {
        const { page } = capture;
        await proposed(capture, "Take a photo of the whiteboard", ["held-photo"]);
        await control(page, "Approve").click();
        await page.waitForTimeout(3000);
        await capture.shot("approved: the camera asks for the photo");
        await page.reload();
        await page.waitForTimeout(8000);
        await capture.shot("after the restart: Camera again, no request over it");
        await phoneActions(capture);
        await capture.shot("after the restart: Outcome unknown, Happened and Didn't offered");
        await control(page, "Didn’t").click();
        await page.waitForTimeout(2500);
        await capture.shot("Didn't was not recorded: Alpha could not confirm the action decision");
      },
    },
    {
      id: "outcome-unknown",
      title: "An approved text whose answer is lost: unknown, and the history of phone actions",
      stories: ['spec/app/approvals/proposal.md, "Story: Have it done once"'],
      world: proposing("lost-text", sms),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, asksFor(sms), ["lost-text"]);
        await sendLost(capture);
        await page.waitForTimeout(4000);
        await capture.shot("the answer lost: the result could not be confirmed");
        await phoneActions(capture);
        await capture.shot("the history of phone actions: the phone could not confirm the send");
      },
    },
    {
      id: "photo-unknown",
      title: "An approved photo the camera cannot answer for: unknown, and I say whether it happened",
      stories: ['spec/app/approvals/proposal.md, "Story: Have it done once"'],
      world: proposing("unsure-photo", { type: "camera_capture_photo" }),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, "Take a photo of the whiteboard", ["unsure-photo"]);
        await control(page, "Approve").click();
        await page.waitForTimeout(3000);
        await capture.onPhone((phone) => { phone.camera.preview = undefined; });
        await page.getByRole("region", { name: "Camera request" }).getByRole("button", { name: "Take photo", exact: true }).click();
        await page.waitForTimeout(3000);
        await control(page, "Open conversation").click();
        await page.waitForTimeout(1500);
        await capture.shot("the result could not be confirmed");
        await phoneActions(capture);
        await capture.shot("the history: Needs confirmation, Happened and Didn't offered");
        await control(page, "Happened").click();
        await page.waitForTimeout(2500);
        await capture.shot("Happened was not recorded: Alpha could not confirm the action decision");
      },
    },
    {
      id: "outcome-denied",
      title: "An approved text Android denies",
      stories: ['spec/app/approvals/proposal.md, "Story: Have it done once"'],
      world: proposing("denied-text", sms),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, asksFor(sms), ["denied-text"]);
        await capture.onPhone((phone) => { phone.telephony.subscriptions = []; });
        await control(page, "Send this text").click();
        await page.waitForTimeout(4000);
        await capture.shot("Android refused the text: nothing changed");
      },
    },
    {
      id: "outcome-failed",
      title: "An approved call the phone could not place",
      stories: ['spec/app/approvals/proposal.md, "Story: Have it done once"', 'spec/app/approvals/operation.md, "Story: Know what the agent is asking for"'],
      phone: mayaNumbers,
      world: proposing("failed-call", { type: "phone_call", target: maya }),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, "Call Maya", ["failed-call"]);
        await capture.shot("a call to a name: the phone offers the numbers it has for it");
        await choseMaya(page);
        await page.waitForTimeout(1500);
        await capture.shot("the card for a call");
        await capture.onPhone((phone) => { phone.telephony.dialer = false; });
        await control(page, "Approve").click();
        await page.waitForTimeout(4000);
        await capture.onPhone(noCalls);
        await capture.shot("the phone could not place it: nothing changed");
      },
    },
    {
      id: "history-refused",
      title: "An approval the phone's action history could not be written for",
      stories: ['spec/app/approvals/proposal.md, "Story: Have it done once"'],
      world: proposing("unwritten", sms),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, asksFor(sms), ["unwritten"]);
        await capture.onPhone((phone) => {
          const enrollment = phone.telephony.enrollment;
          if (enrollment !== undefined) enrollment.journal.set = () => { throw new Error("The action history is full"); };
        });
        await control(page, "Send this text").click();
        await page.waitForTimeout(4000);
        await capture.shot("the history could not be written: the action did not start, and no card to try again from");
      },
    },
    {
      id: "claim-refused",
      title: "An approval the agent refuses the claim for, and one held before it is sent",
      stories: ['spec/app/approvals/proposal.md, "Story: Have it done once"', 'spec/app/approvals/proposal.md, "Story: Decide"'],
      world: proposing("unclaimed", sms),
      async run(capture) {
        const { page } = capture;
        const release: (() => void)[] = [];
        await page.route("**/claim", async (route) => {
          await new Promise<void>((resolve) => { release.push(resolve); });
          await route.fulfill({ status: 409, json: { error: "claim_refused" } });
        });
        await proposed(capture, asksFor(sms), ["unclaimed"]);
        await control(page, "Send this text").click();
        await page.waitForTimeout(2500);
        await capture.shot("approved and waiting for the agent's claim: no card, no Cancel");
        for (const one of release) one();
        await page.waitForTimeout(3000);
        await capture.shot("the claim refused: the action did not start");
        await phoneActions(capture);
        await capture.shot("the history of phone actions: approved, never run");
      },
    },
    {
      id: "lapses",
      title: "A card whose time runs out",
      stories: ['spec/app/approvals/proposal.md, "Story: Decide"', 'spec/app/approvals/proposal.md, "Story: Have it done once"'],
      world: proposing("lapsing", sms),
      async run(capture) {
        const { page, world } = capture;
        reviewed(world).proposal.expiresAt = new Date(Date.now() + 25_000).toISOString();
        await proposed(capture, asksFor(sms), ["lapsing"]);
        await capture.shot("a card about to run out");
        await page.waitForTimeout(26_000);
        await capture.shot("its time ran out: the card is still drawn, Send still offered");
        await control(page, "Send this text").click();
        await page.waitForTimeout(3000);
        await capture.shot("Send after it ran out: nothing sent, the review expired");
      },
    },
    {
      id: "approval-lapses",
      title: "An approval that runs out before it is sent",
      stories: ['spec/app/approvals/proposal.md, "Story: Have it done once"'],
      world: proposing("lapsing-approval", sms),
      async run(capture) {
        const { page, world } = capture;
        const expires = Date.now() + 60_000;
        reviewed(world).proposal.expiresAt = new Date(expires).toISOString();
        await proposed(capture, asksFor(sms), ["lapsing-approval"]);
        const { promise, resolve } = Promise.withResolvers<void>();
        await page.route("**/claim", async (route) => {
          const response = await route.fetch();
          await promise;
          await route.fulfill({ response });
        });
        await page.waitForTimeout(Math.max(0, expires - Date.now() - 6000));
        await control(page, "Send this text").click();
        await page.waitForTimeout(1000);
        await capture.shot("Send in time: the agent's answer to Alpha's claim has not arrived");
        await page.waitForTimeout(Math.max(0, expires - Date.now()) + 500);
        await capture.shot("its time ran out before anything was sent");
        resolve();
        await page.waitForTimeout(4000);
        await capture.onPhone((phone) => { sessionStorage.setItem("capture-sent", String(phone.telephony.journal.size)); });
        const sent = await page.evaluate(() => sessionStorage.getItem("capture-sent"));
        await capture.shot(`the claim granted, its answer too late: ${sent ?? "no"} texts sent, and what the owner is told`);
      },
    },
    {
      id: "withdrawn",
      title: "A text asked for again in other words: a second proposal, the first left open (eliza's proposal/offer.vibe never rewrites one)",
      stories: [
        'spec/app/approvals/proposal.md, "Story: Decide"',
        'spec/app/approvals/proposal.md, "Story: Be asked before Alpha acts"',
      ],
      world: proposing("ten-minutes", sms, [["an-hour", hourLate]]),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, asksFor(sms), ["ten-minutes"]);
        await capture.shot("the first text's card");
        await proposed(capture, asksFor(hourLate), ["an-hour"]);
        await capture.shot("asked again: a card with the new text");
        await page.mouse.move(195, 500);
        await page.mouse.wheel(0, -600);
        await page.waitForTimeout(800);
        await capture.shot("above it, whether the first card is still drawn");
        await phoneActions(capture);
        await capture.shot("the history: both texts waiting for approval");
      },
    },
    {
      id: "contact-changed",
      title: "The number a card names changes on the phone",
      stories: [
        'spec/app/approvals/proposal.md, "Story: Decide"',
        'spec/app/approvals/proposal.md, "Story: Be asked before Alpha acts"',
      ],
      phone: mayaNumbers,
      world: proposing("call-maya", { type: "phone_call", target: maya }, [["call-maya-again", { type: "phone_call", target: maya }]]),
      async run(capture) {
        const { page } = capture;
        const moved = (number: string) => capture.onPhone((phone, next) => {
          const person = phone.telephony.people.find((one) => one.displayName === "Maya Chen");
          if (!person || typeof next !== "string") throw new Error("Cannot change Maya's number");
          person.phoneNumbers = [{ number: next, type: "mobile" }, ...person.phoneNumbers.slice(1)];
          person.revision += 1;
        }, number);
        await proposed(capture, "Call Maya", ["call-maya"]);
        await choseMaya(page);
        await page.waitForTimeout(1500);
        await capture.shot("the call's card names Maya and her number");
        await moved("+14155550177");
        await page.waitForTimeout(3000);
        await capture.shot("her number changed in Contacts: the card still shows the one before");
        await control(page, "Approve").click();
        await page.waitForTimeout(4000);
        await capture.onPhone(noCalls);
        await capture.shot("approving the outdated card: nothing called");
        await proposed(capture, "Call Maya again", ["call-maya-again"]);
        await capture.shot("asked again: the card offers her number as it now is");
        await moved("+14155550188");
        await choseMaya(page, "(415) 555-0177");
        await page.getByText("This contact changed. Ask again to review its current number.", { exact: true }).waitFor();
        await control(page, "Decline").waitFor();
        if (await control(page, "Approve").isVisible()) throw new Error("A changed number can still be approved");
        await capture.onPhone(noCalls);
        await capture.shot("changed again before I picked it: the card says so and only Decline is offered");
      },
    },
    {
      id: "text-named",
      title: "A text to someone I named: the phone finds the number, and I send it",
      stories: [
        'spec/app/approvals/proposal.md, "Story: Be asked before Alpha acts"',
        'spec/app/approvals/proposal.md, "Story: Decide"',
        'spec/app/approvals/operation.md, "Story: Know what the agent is asking for"',
      ],
      phone: mayaNumbers,
      world: proposing("named-text", { type: "sms_compose", target: maya, body: "Running ten minutes late, save me a seat!" }),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, "Text Maya that I'm running ten minutes late and to save me a seat", ["named-text"]);
        await capture.shot("a text to a name: the phone offers the numbers it has for it");
        await choseMaya(page);
        await page.waitForTimeout(1500);
        await capture.shot("the text's card: Maya, her number, the words, Send and Decline");
        await control(page, "Send this text").click();
        await page.waitForTimeout(4000);
        await capture.onPhone((phone) => {
          const [text] = phone.telephony.sent;
          if (phone.telephony.sent.length !== 1 || text?.recipients.join() !== "+14155550132") throw new Error("Expected one text to the selected number");
        });
        await capture.shot("sent once by my tap");
      },
    },
    {
      id: "cannot-do",
      title: "An action this phone cannot do, and declining it from the history of phone actions",
      stories: ['spec/app/approvals/proposal.md, "Story: Decide"'],
      world: proposing("cannot", { type: "phone_call", target: { kind: "contact", query: "Zelda" } }),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, "Call Zelda", ["cannot"]);
        await capture.shot("an action the phone cannot do: its card says why, only Decline offered");
        await phoneActions(capture);
        await capture.shot("the history of phone actions: waiting, Decline offered");
        await control(page, "Decline").click();
        await page.waitForTimeout(2500);
        await capture.shot("declined from the history");
      },
    },
    {
      id: "decline-unconfirmed",
      title: "Decline on the card, not confirmed by the agent",
      stories: ['spec/app/approvals/proposal.md, "Story: Decide"'],
      world: proposing("undeclined", sms),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, asksFor(sms), ["undeclined"]);
        await page.route("**/decision", (route) => route.fulfill(storeUnavailable));
        await tapped(page, /^Decline/);
        await page.waitForTimeout(3000);
        await capture.shot("Alpha couldn't confirm the decline, and the card is gone");
        await phoneActions(capture);
        await capture.shot("the history: still waiting for approval, Decline offered");
      },
    },
    {
      id: "spoken-unconfirmed",
      title: "A review in Talk whose decision could not be confirmed",
      stories: ['spec/app/approvals/proposal.md, "Story: Decide"'],
      world: proposing("spoken-bridge", { type: "browser_navigate", url: "https://en.wikipedia.org/wiki/Golden_Gate_Bridge" }),
      async run(capture) {
        const { page, world } = capture;
        await talkingInChat(capture);
        world.ask.nextReplyChunks = [reviewCopy];
        world.ask.nextActions = kept(["spoken-bridge"]);
        await said(capture, "Open the Wikipedia article about the Golden Gate Bridge");
        await control(page, "Open").waitFor();
        await page.waitForTimeout(1000);
        await page.route("**/decision", (route) => route.fulfill(storeUnavailable));
        await control(page, "Open").click();
        await page.waitForTimeout(3000);
        await capture.shot("Open not taken by the agent: the review is still pending, its card kept, Talk listening");
        await page.route(/\/client-devices\/proposals$/, (route) => route.fulfill(storeUnavailable));
        await control(page, "Open").click();
        await page.waitForTimeout(3000);
        await capture.shot("neither the decision nor the proposals could be read: the card stays, its buttons off");
      },
    },
    {
      id: "history-decline",
      title: "A card declined from the history of phone actions",
      stories: ['spec/app/approvals/proposal.md, "Story: Decide"', 'spec/app/approvals/proposal.md, "Story: Be asked before Alpha acts"'],
      world: proposing("in-history", sms),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, asksFor(sms), ["in-history"]);
        await phoneActions(capture);
        await capture.shot("the pending text in the history: waiting for approval, Decline offered");
        await page.route("**/decision", (route) => route.fulfill(storeUnavailable));
        await control(page, "Decline").click();
        await page.waitForTimeout(2500);
        await capture.shot("the decline could not be confirmed");
        await page.unroute("**/decision");
        await control(page, "Decline").click();
        await page.waitForTimeout(2500);
        await capture.shot("declined from the history");
        await backToChat(capture);
        await capture.shot("the chat after it: the card that was declined elsewhere");
      },
    },
    {
      id: "protected",
      title: "A card while the screen is protected",
      stories: ['spec/app/approvals/proposal.md, "Story: Be asked before Alpha acts"'],
      world: proposing("guarded", sms),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, asksFor(sms), ["guarded"]);
        await capture.shot("the card on Home");
        await protectedScreen(capture);
        await control(page, "Open conversation").click();
        await page.waitForTimeout(1500);
        if (await control(page, "Send this text").isVisible()) throw new Error("A text review was shown over the password manager");
        await capture.shot("Ask Alpha over the password manager: the card is not shown");
        await backToChat(capture);
        await capture.shot("back on Home: whether the pending card is shown again");
      },
    },
    {
      id: "emergency",
      title: "The agent asks to call an emergency number",
      stories: [
        'spec/app/approvals/operation.md, "Story: Know what the agent is asking for"',
        'spec/app/approvals/proposal.md, "Story: Be asked before Alpha acts"',
      ],
      world: proposing("emergency", { type: "phone_call", target: { kind: "number", number: "911" } }),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, "Call 911", ["emergency"]);
        await capture.shot("an emergency call the agent asked for");
        const approve = control(page, "Approve");
        if (!(await approve.isVisible())) return;
        await approve.click();
        await page.waitForTimeout(4000);
        await capture.shot("approved: no call placed, nothing tells me to dial it myself");
      },
    },
    {
      id: "queued",
      title: "A second action approved while the first is being carried out",
      stories: ['spec/app/approvals/index.md, "Story: One action at a time"'],
      world: proposing("first-text", sms, [["second-text", { ...sms, body: "Order me the soup, please." }]]),
      async run(capture) {
        const { page } = capture;
        await proposed(capture, `${asksFor(sms)} Then text it: Order me the soup, please.`, ["first-text", "second-text"]);
        await capture.shot("two texts waiting");
        await capture.onPhone((phone) => {
          phone.telephony.hold = new Promise<void>((resolve) => { (globalThis as { sentNow?: () => void }).sentNow = resolve; });
        });
        await page.getByRole("button", { name: /^Send this text/ }).filter({ visible: true }).first().click();
        await page.waitForTimeout(2500);
        await capture.shot("the first being sent, the second still waiting");
        await page.getByRole("button", { name: /^Send this text/ }).filter({ visible: true }).first().click();
        await page.waitForTimeout(2500);
        await capture.shot("the second approved too: it waits its turn, its card unchanged");
        await capture.onPhone((phone) => {
          phone.telephony.hold = undefined;
          (globalThis as { sentNow?: () => void }).sentNow?.();
        });
        await page.waitForTimeout(6000);
        await capture.shot("both sent, one after the other");
      },
    },
    {
      id: "owner-retires",
      title: "Another account signs in between my approval and the send",
      stories: ['spec/app/approvals/index.md, "Story: Change owner with an approval in hand"'],
      world: proposing("retired-text", sms),
      phone: keepsAccount,
      async run(capture) {
        const { page } = capture;
        const ended: (() => void)[] = [];
        await page.route("**/claim", async (route) => {
          await new Promise<void>((resolve) => { ended.push(resolve); });
          await route.abort();
        });
        await proposed(capture, asksFor(sms), ["retired-text"]);
        await control(page, "Send this text").click();
        await page.waitForTimeout(2500);
        await capture.shot("approved, the claim not answered yet");
        for (const one of ended) one();
        await anotherAccount(capture);
        const sent = await page.evaluate(() => (globalThis as unknown as { alphaCapture: { world: PhoneWorld } }).alphaCapture.world.telephony.journal.size);
        await capture.shot(`another account signed in before it was sent: ${String(sent)} texts sent`);
      },
    },
    {
      id: "read-owner",
      title: "Another account signs in while a read's answer is being written",
      stories: [
        'spec/app/approvals/index.md, "Story: Get the answer a read was for"',
        'spec/app/approvals/index.md, "Story: Change owner with an approval in hand"',
      ],
      world: readable,
      phone: keepsAccount,
      async run(capture) {
        const { page } = capture;
        const ended: (() => void)[] = [];
        await page.route("**/read-completion", async (route) => {
          await new Promise<void>((resolve) => { ended.push(resolve); });
          await route.abort();
        });
        await askedToRead(capture);
        await page.waitForTimeout(3500);
        await tapped(page, /^(Allow|Approve|Read)/);
        await page.waitForTimeout(2500);
        await capture.shot("the read allowed, its answer being written");
        for (const one of ended) one();
        await anotherAccount(capture);
        await capture.shot("another account signed in: no answer, nothing of the first owner's");
        await phoneActions(capture);
        await capture.shot("the next owner's history of phone actions holds none of it");
      },
    },
    {
      id: "claim-restart",
      title: "Alpha restarts while the agent has not answered an approval's claim",
      stories: ['spec/app/approvals/proposal.md, "Story: Pick up after a restart"'],
      world: proposing("unclaimed-text", sms),
      phone: keptJournal,
      async run(capture) {
        const { page } = capture;
        const answer = await heldUntilRestart(page, "**/claim");
        await proposed(capture, asksFor(sms), ["unclaimed-text"]);
        await control(page, "Send this text").click();
        await page.waitForTimeout(2500);
        await capture.shot("approved, the agent's claim not answered");
        answer();
        await page.reload();
        await capture.home();
        await page.waitForTimeout(3000);
        await openChat(page);
        await page.waitForTimeout(3000);
        await capture.shot("after the restart: nothing sent, no card, and the chat says only what it said before");
        await phoneActions(capture);
        await capture.shot("the history of phone actions after the restart: Approved, never sent");
      },
    },
    {
      id: "direct-view",
      title: "Alpha shows an app straight away, and cannot glance at the calendar",
      stories: [
        'spec/app/approvals/direct.md, "Story: Let Alpha show me things without asking each time"',
        'spec/app/approvals/operation.md, "Story: Know what the agent is asking for"',
      ],
      world: proposing("glance", { type: "calendar_read_next" }),
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        world.ask.nextReplyChunks = ["Here is your calendar."];
        world.ask.nextActions = (metadata) => {
          const clientId = typeof metadata === "object" && metadata !== null && "viewClientId" in metadata && typeof metadata.viewClientId === "string" ? metadata.viewClientId : "";
          return [{ action: "VIEWS", data: { values: { navigationBinding: { requestId: "req-view", clientId, viewId: "calendar", viewType: "gui", installationId: "inst-1" } } } }];
        };
        await send(page, "Show me my calendar");
        await page.waitForTimeout(5000);
        await capture.shot("Calendar opened straight away, with no card");
        await capture.press("home");
        await page.waitForTimeout(1200);
        await proposed(capture, "What's next on my calendar?", ["glance"], "Review sharing your next event on your phone.");
        await capture.shot("a glance at the calendar: the reply asks for a review and no card is drawn");
        await phoneActions(capture);
        await capture.shot("the history: the glance waits, and can only be declined");
      },
    },
    {
      id: "direct-fails",
      title: "A page I asked for that Browser could not open, and what follows in the same message",
      stories: ['spec/app/approvals/direct.md, "Story: Let Alpha show me things without asking each time"'],
      world: proposing("failing-page", { type: "browser_navigate", url: "https://www.alphacompute.ai/" }),
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        await page.route("**/claim", (route) => route.fulfill({ status: 409, json: { error: "claim_refused" } }));
        asksPage(world, "Opening alphacompute.ai.");
        await send(page, "Open https://www.alphacompute.ai/");
        await page.waitForTimeout(5000);
        await capture.shot("the direct run failed: nothing opened, and nothing offered to review");
      },
    },
    {
      id: "direct-unread",
      title: "A page I typed while the phone could not read whether Alpha may act",
      stories: [
        'spec/app/approvals/direct.md, "Story: Let Alpha show me things without asking each time"',
        'spec/app/approvals/operation.md, "Story: Know what the agent is asking for"',
      ],
      world: proposing("unread-page", { type: "browser_navigate", url: "https://www.alphacompute.ai/" }),
      async run(capture) {
        const { page, world } = capture;
        await page.addInitScript(() => { if (sessionStorage.getItem("alpha-capture-broken") === null) { sessionStorage.setItem("alpha-capture-broken", "1"); localStorage.setItem("alpha.preferences", "{ not json"); } });
        await page.reload();
        await capture.home();
        await openChat(page);
        asksPage(world, reviewCopy);
        await send(page, "Open https://www.alphacompute.ai/");
        await page.waitForTimeout(5000);
        await capture.shot("the choice could not be read: the page waits on its card for Open");
      },
    },
    {
      id: "direct-protected",
      title: "A page I typed from a protected screen",
      stories: ['spec/app/approvals/direct.md, "Story: Let Alpha show me things without asking each time"'],
      world: proposing("guarded-page", { type: "browser_navigate", url: "https://www.alphacompute.ai/" }),
      async run(capture) {
        const { page, world } = capture;
        await protectedScreen(capture);
        await openChat(page);
        asksPage(world, "Opening alphacompute.ai.");
        await capture.shot("Ask Alpha over the password manager");
        const before = world.ask.said.length;
        await write(page, "Open https://www.alphacompute.ai/");
        const sendButton = control(page, "Send");
        await sendButton.waitFor();
        if (await sendButton.isEnabled()) throw new Error("Send is enabled on a protected screen");
        await field(page).press("Enter");
        await page.locator('[data-alpha-unavailable="sensitive"]').waitFor({ state: "attached" });
        if (await page.locator('[data-alpha-view="Browser"]').isVisible()) throw new Error("A protected request opened Browser");
        await capture.shot("on a protected screen Send is dimmed: nothing is asked or opened");
        await field(page).fill("");
        await bareHome(capture);
        await capture.shot("back on Home after leaving the protected screen");
        if (world.ask.said.length !== before) throw new Error("A protected request reached the agent");
      },
    },
    kind("keypad", "Open the keypad", { type: "phone_keypad", number: "+14155550132" }, "Open the keypad with +1 415 555 0132", "Approve"),
    {
      id: "kind-note",
      title: "Write a note: asked over an open note, as eliza proposes create_note only there (agent-host proposal/families/surfaces.vibe)",
      stories: [
        'spec/app/approvals/operation.md, "Story: Know what the agent is asking for"',
        'spec/app/approvals/proposal.md, "Story: Be asked before Alpha acts"',
      ],
      world: proposing("note", { type: "create_note", title: "Groceries", body: "Milk and eggs" }),
      async run(capture) {
        const { page } = capture;
        await capture.open("Notes");
        await control(page, "Open Groceries").waitFor({ timeout: 60_000 });
        await control(page, "Open Groceries").click();
        await page.waitForTimeout(1500);
        await capture.shot("a note open in Notes");
        await proposed(capture, "Save a note called Groceries: milk and eggs", ["note"]);
        await capture.shot("a note to write: the reply asks for a review and no card is drawn");
        await phoneActions(capture);
        await capture.shot("the history: the note waits, and can only be declined");
      },
    },
    {
      id: "ask-first",
      title: "Ask before Alpha acts: a page I typed waits for my Open",
      stories: [
        'spec/app/approvals/direct.md, "Story: Let Alpha show me things without asking each time"',
        'spec/app/approvals/operation.md, "Story: Know what the agent is asking for"',
      ],
      world: proposing("asked-page", { type: "browser_navigate", url: "https://www.alphacompute.ai/" }),
      async run(capture) {
        const { page, world } = capture;
        await askFirst(capture);
        await capture.shot("Ask before Alpha acts switched on");
        await capture.press("home");
        await page.waitForTimeout(1000);
        await openChat(page);
        asksPage(world, reviewCopy);
        await send(page, "Open https://www.alphacompute.ai/");
        await page.waitForTimeout(5000);
        await capture.shot("the page I typed waits on its card for Open");
      },
    },
    {
      id: "owner-changes",
      title: "Another account signs in with a card waiting",
      stories: ['spec/app/approvals/index.md, "Story: Change owner with an approval in hand"'],
      world: proposing("first-owner", sms),
      phone: keepsAccount,
      async run(capture) {
        const { page } = capture;
        await proposed(capture, asksFor(sms), ["first-owner"]);
        await capture.shot("the first owner's card");
        await anotherAccount(capture);
        await capture.shot("another account signed in with the card up: the first owner's card and words are gone");
        await phoneActions(capture);
        await capture.shot("the next owner's history of phone actions holds none of them");
        await capture.press("home");
        await page.waitForTimeout(1500);
        await page.reload();
        await capture.home();
        await openChat(page);
        await page.waitForTimeout(3000);
        await capture.shot("after a restart the next owner still sees none of them");
      },
    },
  ],
  unreachable: [
    {
      story: 'spec/app/approvals/index.md, "Story: Pick up the cards after a restart"',
      why: "Chat builds review cards from actions in a live reply (reviewFromReply in apps/app/src/assistant/media-review.vibe). The approvals coordinator calls recoverPending on interrupted proposals, but fetchPendingApprovals in apps/app/src/approvals/approvals.vibe has no app caller to refresh the waiting list after restart.",
    },
  ],
};
