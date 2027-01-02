import type { Page } from "playwright";
import { textReview } from "../../fakes/text-review.ts";
import type { AreaFlows, Capture, Flow, PhoneWorld } from "../flow.ts";
import { askFromHome, proposing } from "./contacts.ts";
import { onCall, report, respond } from "./phone.ts";
import { button, keepSecrets, launch, standalone } from "../steps.ts";

const see = 'spec/app/messages/index.md, "Story: See my conversations"' as const;
const access = 'spec/app/messages/index.md, "Story: Give Alpha my messages and contacts"' as const;
const read = 'spec/app/messages/index.md, "Story: Read a conversation"' as const;
const act = 'spec/app/messages/index.md, "Story: Act on a message"' as const;
const start = 'spec/app/messages/index.md, "Story: Start a new message"' as const;
const keep = 'spec/app/messages/composer.md, "Story: Keep my draft"' as const;
const suggest = 'spec/app/messages/composer.md, "Story: Let Alpha suggest a draft"' as const;
const send = 'spec/app/messages/composer.md, "Story: Send a message"' as const;
const once = 'spec/app/messages/sending.md, "Story: Send a message once"' as const;
const arrived = 'spec/app/messages/sending.md, "Story: Know whether it arrived"' as const;

/** Messages opened from Home, its conversations listed. */
async function messagesList({ page }: Capture) {
  await launch(page, "Messages");
  await page.getByRole("list", { name: "Conversations" }).waitFor();
}

/** The conversation titled `name`, opened from the list and read. */
async function conversation(capture: Capture, name: string) {
  await button(capture.page, name).click();
  await capture.page.getByRole("log", { name: "Messages" }).getByRole("button").first().waitFor();
}

/** The open conversation's message whose text begins with `text`, tapped for its actions. */
async function actions(page: Page, text: string) {
  const menu = page.getByRole("menu", { name: "Message actions" });
  if (await menu.isVisible()) return;
  await page.getByRole("button", { name: new RegExp(`^Message actions: ${text}`) }).first().click();
  await menu.waitFor();
}

/** An item of the composer's attachment menu. */
async function attachments(page: Page, item: string) {
  await button(page, "Message attachments").click();
  await page.getByRole("menuitem", { name: item }).click();
}

/** `text` typed into the open conversation's composer for `first`. */
const write = (page: Page, first: string, text: string) => page.getByRole("textbox", { name: `Text ${first}` }).fill(text);

/** The status line that begins with `text`, waited for. */
const status = (page: Page, text: string | RegExp) => page.getByRole("status").filter({ hasText: text }).first().waitFor();

/** A one-pixel GIF named `name`, as the phone's picture picker hands it over. */
const picture = (name: string) => ({ name, mimeType: "image/gif", buffer: Buffer.from("R0lGODlhAQABAIAAAP8AAP///ywAAAAAAQABAAACAkQBADs=", "base64") });

/** The carrier's answer, as the phone's sent callback gives it, to every send it holds as submitted: sent, or failed. */
const carrier = (capture: Capture, sent: boolean) => capture.onPhone((world, ok) => {
  for (const [id, record] of world.telephony.journal) if ((record as { status?: string }).status === "submitted") world.telephony.settle(id, ok === true);
}, sent);

/** The phone's two SIMs: its own line and a travel line. */
function twoSims(world: PhoneWorld) {
  const [first] = world.telephony.subscriptions;
  world.telephony.subscriptions = [first, { id: 2, slot: 1, displayName: "Travel", carrierName: "Travel", defaultSms: false, defaultVoice: false }];
}

async function exposed(control: ReturnType<typeof button>) {
  await control.waitFor();
  await control.scrollIntoViewIfNeeded();
  if (!await control.evaluate((element) => {
    const box = element.getBoundingClientRect();
    return element.contains(document.elementFromPoint(box.x + box.width / 2, box.y + box.height / 2));
  })) throw new Error("The draft control is covered");
}

async function writeTo(capture: Capture, name: string, first: string, text: string) {
  await messagesList(capture);
  await conversation(capture, name);
  await write(capture.page, first, text);
}

async function deleteStillOn(page: Page) {
  await actions(page, "Still on for 3");
  await page.getByRole("menuitem", { name: "Delete", exact: true }).click();
  await page.getByRole("alertdialog", { name: "Delete message?" }).getByRole("button", { name: "Delete", exact: true }).click();
}

async function reopened(capture: Capture, name: string) {
  const { page } = capture;
  await page.reload({ waitUntil: "domcontentloaded", timeout: 180_000 });
  const skip = page.getByRole("button", { name: "Skip", exact: true });
  await page.getByRole("log", { name: "Messages" }).or(page.getByRole("list", { name: "Conversations" })).or(page.locator("[data-alpha-home-layer]:not([inert])")).or(skip).first().waitFor({ timeout: 120_000 });
  if (await skip.isVisible()) await capture.home();
  if (!(await page.getByRole("log", { name: "Messages" }).isVisible())) {
    if (!(await page.getByRole("list", { name: "Conversations" }).isVisible())) await messagesList(capture);
    await conversation(capture, name);
  }
}

const holdSend = (world: PhoneWorld) => {
  world.telephony.hold = new Promise<void>((release) => { (world as unknown as { release: () => void }).release = release; });
};

const holdSubmission = (world: PhoneWorld) => {
  world.telephony.holdSmsSubmission = true;
};

const draftVisit = "The owner reviews an agent draft in the launcher conversation before opening it in Messages.";

function reviewedText(edit: boolean): Flow {
  const body = "Yes, 3 works. Bring the prototype!";
  return {
    id: edit ? "suggest-edit" : "suggest",
    requiresLauncher: draftVisit,
    title: edit ? "Edit a draft from Ask Alpha" : "Undo a draft from Ask Alpha",
    stories: [suggest],
    world(world) {
      proposing(world, textReview(world.notes.owner, "suggest-maya", {
        type: "sms_compose", target: { kind: "contact", query: "Maya" }, draft: true, body,
      }), ["Review the draft for Maya."]);
    },
    async run(capture) {
      const { page, shot, onPhone } = capture;
      await askFromHome(capture, "Draft a text for Maya: " + body);
      await button(page, "Open draft").waitFor();
      await page.getByText(/Maya Chen.*0132/).waitFor();
      if (await button(page, "Send this text").count()) throw new Error("Draft review offered to send the text");
      await shot("The exact recipient and draft, awaiting review");
      await button(page, "Open draft").click();
      await button(page, "Back to texting Maya Chen").click();
      const bubble = page.getByRole("group", { name: /^Message draft to Maya Chen/ });
      await bubble.getByText(body, { exact: true }).waitFor();
      await shot("Alpha's draft, marked and not sent");
      await bubble.getByRole("button", { name: edit ? "Edit" : "Don’t send", exact: true }).click();
      await bubble.waitFor({ state: "hidden" });
      const field = page.getByRole("textbox", { name: "Text Maya" });
      await field.waitFor();
      if (edit) await field.fill("Yes, 3 works.");
      await page.waitForFunction((expected) => document.querySelector<HTMLTextAreaElement>("[data-alpha-messages-composer] textarea")?.value === expected,
        edit ? "Yes, 3 works." : "");
      await onPhone((world) => {
        if (world.telephony.sent.length !== 0) throw new Error("Reviewing a draft sent a message");
      });
      await shot(edit ? "Owner edits the draft without sending" : "Undo emptied the composer");
    },
  };
}

export const messages: AreaFlows = {
  area: "messages",
  flows: [
    {
      id: "list",
      title: "My conversations, searched and filtered",
      stories: [see],
      async run(capture) {
        const { page, shot, press } = capture;
        const singleResult = async (name: string) => {
          await button(page, "Maya Chen").waitFor({ state: "detached" });
          await page.locator("[data-alpha-messages-threads][data-alpha-messages-list-read] > ul > li:only-child")
            .getByRole("button", { name, exact: true }).waitFor();
        };
        await messagesList(capture);
        await shot("conversations, two unread marked");
        await button(page, "Search messages").click();
        await shot("search open, empty");
        await page.getByRole("searchbox", { name: "Search conversations" }).fill("Priya");
        await singleResult("Priya Nair");
        await shot("search matching Priya");
        await page.getByRole("searchbox", { name: "Search conversations" }).fill("zebra");
        await page.getByText("No matches", { exact: true }).waitFor();
        await shot("search matching nothing");
        await press("back");
        await page.getByRole("list", { name: "Conversations" }).waitFor();
        await shot("Back closed the search, whole list again");
        if (standalone(page, "Messages")) {
          await button(page, "Search messages").click();
          await page.getByRole("searchbox", { name: "Search conversations" }).fill("Jordan");
          await singleResult("Jordan Park");
          await button(page, "Clear search").click();
          await button(page, "Maya Chen").waitFor();
          await shot("Clear search restored all conversations");
          return;
        }
        await page.getByRole("textbox", { name: "Search or ask" }).fill("Jordan");
        await singleResult("Jordan Park");
        await shot("bar filtering the list");
        await page.getByRole("textbox", { name: "Search or ask" }).fill("");
        await press("home");
        await page.getByRole("region", { name: "Your day" }).getByRole("button", { name: /^Messages, \d+ unread/ }).click();
        await page.getByRole("button", { name: "Unread", pressed: true }).waitFor();
        await shot("Home's unread card opened the unread ones");
        await button(page, "All").click();
        await shot("filter cleared");
      },
    },
    {
      id: "list-one-unread",
      requiresLauncher: "Opens the one unread conversation from its Home card.",
      title: "One unread conversation, opened from Home",
      stories: [see, read],
      phone: (world) => {
        for (const text of world.telephony.texts) text.read = text.read || text.thread !== 1;
      },
      async run({ page, shot }) {
        await shot("Home's unread card for one conversation");
        await page.getByRole("region", { name: "Your day" }).getByRole("button", { name: /^Messages, 1 unread/ }).click();
        await page.getByRole("log", { name: "Messages" }).getByRole("button").first().waitFor();
        await shot("the one unread conversation opened");
      },
    },
    {
      id: "list-empty",
      title: "No conversations",
      stories: [see],
      phone: (world) => {
        world.telephony.texts = [];
      },
      async run({ page, shot }) {
        await launch(page, "Messages");
        await page.getByText("No conversations", { exact: true }).waitFor();
        await shot("no conversations");
      },
    },
    {
      id: "list-failed",
      title: "Conversations that could not be read, then read again",
      stories: [see, 'spec/app/assistant/dock.md, "Story: Keep the app\'s screen while Ask Alpha rests"'],
      phone: (world) => {
        const newest = world.telephony.texts.filter((one) => one.thread === 1).sort((x, y) => y.date - x.date)[0];
        newest.body = `${newest.body} `.repeat(8);
      },
      async run({ page, shot, onPhone }) {
        await launch(page, "Messages");
        await page.getByRole("note").filter({ hasText: "Couldn’t load conversations" }).waitFor();
        if (!standalone(page, "Messages")) {
          await page.getByRole("textbox", { name: "Search or ask", exact: true }).waitFor();
          if (await page.getByRole("region", { name: "Ask Alpha", exact: true }).isVisible()) throw new Error("A second Ask Alpha dock is showing above the Messages bar");
        }
        await shot("conversations could not be read, Retry offered");
        await onPhone((world) => {
          for (const one of world.telephony.texts) one.body = one.body.slice(0, 60).trim();
        });
        await button(page, "Retry").click();
        await page.getByRole("list", { name: "Conversations" }).waitFor();
        await shot("Retry read them");
      },
    },
    {
      id: "list-older",
      title: "Older conversations, and one Alpha cannot show",
      stories: [see],
      phone: (world) => { world.telephony.threadPageLimit = 3; },
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaTelephony.listThreads", async (options, fake) => {
          const read = await fake() as { threads: { id: string; date: number }[]; next: string | null };
          if (typeof options.cursor !== "string" || read.next !== null) return read;
          const oldest = read.threads.at(-1);
          if (!oldest) throw new Error("Expected a second conversation page");
          return { ...read, threads: [...read.threads, { id: "thread:77", date: oldest.date - 86_400_000, incomplete: true, reason: "too-many-addresses" }] };
        });
        await messagesList(capture);
        await button(page, "Older conversations").waitFor();
        await shot("the newest conversations, Older conversations offered");
        await button(page, "Older conversations").click();
        await button(page, "Unavailable").getByText("Open in messaging app", { exact: true }).waitFor();
        await page.mouse.move(195, 500);
        await page.mouse.wheel(0, 800);
        await page.waitForTimeout(500);
        await shot("older conversations read, one Alpha cannot show");
      },
    },
    {
      id: "conversation-older",
      title: "A conversation's earlier messages, a failed one, and one Alpha cannot show",
      stories: [read, act],
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaTelephony.listMessages", (options, fake) => fake().then((read) => {
          if (options.threadId !== "thread:1") return read;
          const { messages } = read as { messages: { id: string; date: number; body: string }[] };
          const marked = messages.map((one) => (one.body === "Design review is at 3" ? { ...one, status: "failed" } : one));
          if (typeof options.cursor === "string") return { messages: marked, next: null };
          const [newest, second] = marked;
          const unreadable = { id: "sms:99", kind: "sms", threadId: "thread:1", date: newest.date + 60_000, incomplete: true, reason: "body-too-long" };
          return { messages: [unreadable, newest, second], next: `${String(second.date)}:${second.id}` };
        }));
        await messagesList(capture);
        await capture.shot("the list before opening the incomplete conversation");
        await conversation(capture, "Maya Chen");
        await button(page, "Older messages").waitFor();
        await shot("the newest messages: a failed one, one Alpha cannot show, Older messages offered");
        await page.getByRole("button", { name: "Message actions: Open in messaging app" }).click();
        await button(page, "Open in messaging app").waitFor();
        await shot("the message Alpha cannot show: Open in messaging app");
        await button(page, "Open in messaging app").click();
        await page.waitForTimeout(1000);
        await shot("handed to the messaging app");
        await button(page, "Older messages").click();
        await page.getByRole("log", { name: "Messages" }).getByText("Pushed the new flows to Figma").waitFor();
        await page.waitForTimeout(600);
        await shot("earlier messages read in above");
      },
    },
    {
      id: "notification",
      requiresLauncher: "Returns to Home and checks that the system notification opens the right conversation.",
      title: "A message notification opens its conversation",
      stories: [read],
      async run(capture) {
        const { page, shot, onPhone, press } = capture;
        await messagesList(capture);
        await press("home");
        await page.locator("[data-alpha-home-layer]:not([inert])").first().waitFor();
        await shot("Home, a text arrives");
        await onPhone((world) => {
          world.telephony.smsNotice = { threadId: "thread:2", token: "7" };
          world.telephony.wakeSmsNotice();
        });
        await page.getByRole("log", { name: "Messages" }).getByRole("button").first().waitFor();
        await page.waitForTimeout(800);
        await shot("the notification opened Priya's conversation");
      },
    },
    {
      id: "stage-return",
      requiresLauncher: "Opens Phone on the launcher Ask Alpha stage and returns to Messages.",
      title: "Back from Phone to the conversation Ask Alpha held",
      stories: [read],
      async run(capture) {
        const { page, shot, press } = capture;
        await messagesList(capture);
        await conversation(capture, "Jordan Park");
        await button(page, "Open Alpha").click();
        await page.getByRole("textbox", { name: "Ask Alpha" }).waitFor();
        await shot("Jordan's conversation on the stage above Ask Alpha");
        await button(page, "Call Jordan Park").click();
        await page.locator("[data-alpha-phone-number]").waitFor();
        await shot("Call opened Phone on the stage");
        await press("back");
        await page.getByRole("log", { name: "Messages" }).getByRole("button").first().waitFor();
        await page.waitForTimeout(800);
        await shot("Back restored Jordan's conversation");
      },
    },
    {
      id: "access",
      title: "Giving Alpha my messages and contacts",
      stories: [access, see, start],
      phone: (world) => {
        world.telephony.sms = "denied";
        world.telephony.contacts = false;
      },
      async run({ page, shot, onPhone }) {
        await launch(page, "Messages");
        await button(page, "Allow SMS read access").waitFor();
        await shot("SMS access needed, Allow offered");
        await button(page, "Allow SMS read access").click();
        await page.getByRole("list", { name: "Conversations" }).waitFor();
        await shot("conversations, numbers only without contacts access");
        await button(page, "New message").click();
        await button(page, "Allow Contacts access").waitFor();
        await shot("New message asks for contacts access");
        await button(page, "Allow Contacts access").click();
        await page.getByRole("list", { name: "Contacts" }).waitFor();
        await shot("contacts to choose from once allowed");
        await button(page, "Back").click();
        await page.getByRole("list", { name: "Conversations" }).waitFor();
        await shot("conversations named once contacts are allowed");
        await onPhone((world) => {
          world.telephony.sms = "denied";
          world.telephony.changed();
        });
        await button(page, "Open Settings for SMS access").waitFor();
        await shot("SMS access taken away, Settings offered");
      },
    },
    {
      id: "conversation",
      title: "Reading a conversation: pictures, links, a new message",
      stories: [read],
      phone: (world) => {
        world.telephony.texts.push({ id: 90, thread: 3, address: world.telephony.texts.find((one) => one.thread === 3)?.address ?? "", box: "inbox", date: Date.now() - 60_000, body: "Agenda is at https://northpoint.example/agenda (page 2).", read: false });
      },
      async run(capture) {
        const { page, shot, press, onPhone } = capture;
        await messagesList(capture);
        await conversation(capture, "Priya Nair");
        await shot("Priya's conversation with pictures");
        await press("back");
        await page.getByRole("list", { name: "Conversations" }).waitFor();
        await shot("Back to the list, Priya read");
        await conversation(capture, "Jordan Park");
        await shot("a message with a link");
        await press("back");
        await conversation(capture, "Maya Chen");
        await shot("Maya's conversation");
        await onPhone((world) => {
          const maya = world.telephony.texts.find((one) => one.thread === 1);
          world.telephony.texts.push({ id: 91, thread: 1, address: maya?.address ?? "", box: "inbox", date: Date.now(), body: "Here now, by the front desk.", read: false });
          world.telephony.changed();
        });
        await page.getByRole("log", { name: "Messages" }).getByText("Here now, by the front desk.").waitFor();
        await shot("a new message arrived");
      },
    },
    {
      id: "conversation-failed",
      title: "A conversation that could not be read",
      stories: [read],
      phone: (world) => {
        const sam = world.telephony.texts.find((one) => one.thread === 4 && one.box === "inbox");
        if (sam !== undefined) sam.body = "Running late. ".repeat(160);
      },
      async run(capture) {
        await messagesList(capture);
        await capture.shot("the list before the conversation read fails");
        await button(capture.page, "Sam Okafor").click();
        await capture.page.getByRole("note").filter({ hasText: "Couldn’t load conversation" }).waitFor();
        await capture.shot("the conversation could not be read");
      },
    },
    {
      id: "act",
      title: "Copy, call and delete a message",
      stories: [act],
      async run(capture) {
        const { page, shot, onPhone, press } = capture;
        await messagesList(capture);
        await conversation(capture, "Maya Chen");
        await actions(page, "Still on for 3");
        await shot("a message's actions");
        await page.getByRole("menuitem", { name: "Copy" }).click();
        await page.getByRole("menuitem", { name: "Copied!" }).waitFor();
        await shot("copied");
        await onPhone((world) => { world.settings.refusesCopy = true; });
        await page.waitForTimeout(1600);
        await page.getByRole("menuitem", { name: "Copy" }).click();
        await status(page, "Copy failed");
        await shot("the phone refused the copy");
        await page.getByRole("button", { name: /^Message actions: Still on for 3/ }).first().click();
        await page.getByRole("menu", { name: "Message actions" }).waitFor({ state: "hidden" });
        await shot("a second tap closed the actions");
        await actions(page, "Still on for 3");
        await page.getByRole("menuitem", { name: "Delete" }).click();
        await page.getByRole("alertdialog").waitFor();
        await shot("Delete this message? asked");
        await page.getByRole("alertdialog").getByRole("button", { name: "Cancel" }).click();
        await shot("Cancel closed the question");
        await onPhone((world) => { world.telephony.holdMessageDeletion = true; });
        await deleteStillOn(page);
        await button(page, "Undo").waitFor();
        await shot("deleted, Undo offered");
        await button(page, "Undo").click();
        await shot("Undo kept the message");
        await onPhone((world) => { world.telephony.holdMessageDeletion = false; });
        await deleteStillOn(page);
        await page.getByRole("log", { name: "Messages" }).getByText("Still on for 3? I can bring the prototype.").waitFor({ state: "detached" });
        await shot("the message deleted");
        if (standalone(page, "Messages")) {
          await button(page, "Back").click();
          await page.getByRole("list", { name: "Conversations" }).waitFor();
          await shot("Back to the conversation list after deletion");
          return;
        }
        await button(page, "Call Maya Chen").click();
        await page.locator("[data-alpha-phone-number]").waitFor();
        await shot("Call opened Phone with Maya's number");
        await press("back");
        await page.getByRole("list", { name: "Conversations" }).waitFor();
        await shot("Back from Phone to Messages' list");
      },
    },
    {
      id: "act-gestures",
      title: "Hold a message for its actions, scroll past it, and one message's feedback leaving for another's",
      stories: [act],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const menu = page.getByRole("menu", { name: "Message actions" });
        const bubble = (text: string) => page.getByRole("button", { name: new RegExp(`^Message actions: ${text}`) }).first();
        const finger = await page.context().newCDPSession(page);
        const lift = () => finger.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
        const press = async (text: string, held: number, moved: number, across = 0.95) => {
          const box = await bubble(text).boundingBox();
          if (box === null) throw new Error(`No message ${text} is drawn`);
          const at = { x: box.x + box.width * across, y: box.y + box.height / 2 };
          await finger.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: [at] });
          for (let by = 12; by <= moved; by += 12) await finger.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: [{ x: at.x, y: at.y - by }] });
          await page.waitForTimeout(held);
        };
        await messagesList(capture);
        await conversation(capture, "Maya Chen");
        await press("Still on for 3", 900, 60);
        await lift();
        await page.waitForTimeout(600);
        await shot("a press that moved to scroll: no actions open");
        await press("Still on for 3", 1200, 0);
        await menu.waitFor();
        await shot("a stationary hold, the finger still down: the actions open");
        await lift();
        await page.waitForTimeout(600);
        await shot("the finger lifted: the actions stay open");
        await page.getByRole("menuitem", { name: "Copy" }).click();
        await page.getByRole("menuitem", { name: "Copied!" }).waitFor();
        await page.getByRole("menuitem", { name: "Copied!" }).waitFor({ state: "detached" });
        await shot("1.4 seconds after the copy: Copy again");
        await onPhone((world) => { world.settings.refusesCopy = true; });
        await page.getByRole("menuitem", { name: "Copy" }).click();
        await status(page, "Copy failed");
        await bubble("Design review is at 3").click();
        await page.waitForTimeout(800);
        await shot("another message tapped: the failed copy and its menu gone");
        if (!(await menu.isVisible())) await bubble("Design review is at 3").click();
        await menu.waitFor();
        await page.waitForTimeout(600);
        await shot("the other message's own actions, without the failed copy's words");
        await bubble("Design review is at 3").click();
        await menu.waitFor({ state: "hidden" });
        await press("Still on for 3", 1200, 0, 0.5);
        await menu.waitFor();
        await lift();
        await page.waitForTimeout(1000);
        await shot("a hold lifted in the middle of the message, where its actions rose under the finger");
      },
    },
    {
      id: "act-left-alone",
      title: "A press cancelled, words selected and a link followed leave a message's actions alone; one deletion at a time",
      stories: [act],
      phone: (world) => {
        world.telephony.texts = world.telephony.texts.map((one) => (one.body === "Pushed the new flows to Figma" ? { ...one, body: "The new flows: https://lumen.example/flows" } : one));
      },
      async run(capture) {
        const { page, shot, onPhone, press } = capture;
        const menu = page.getByRole("menu", { name: "Message actions" });
        const bubble = (text: string) => page.getByRole("button", { name: new RegExp(`^Message actions: ${text}`) }).first();
        const finger = await page.context().newCDPSession(page);
        await messagesList(capture);
        await conversation(capture, "Maya Chen");
        const last = await bubble("Still on for 3").boundingBox();
        if (last === null) throw new Error("Maya's last message is not drawn");
        await finger.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: [{ x: last.x + last.width / 2, y: last.y + 20 }] });
        await page.waitForTimeout(200);
        await finger.send("Input.dispatchTouchEvent", { type: "touchCancel", touchPoints: [] });
        await page.waitForTimeout(1200);
        await shot("a press Android cancelled: no actions open");
        await page.mouse.move(last.x + 24, last.y + 20);
        await page.mouse.down();
        await page.mouse.move(last.x + 200, last.y + 20, { steps: 10 });
        await page.mouse.up();
        await page.waitForTimeout(800);
        await shot("words of a message selected: no actions open");
        await page.mouse.click(195, 12);
        const link = page.getByRole("link", { name: "https://lumen.example/flows" });
        if (standalone(page, "Messages")) {
          await onPhone(({ launcher }) => { launcher.standalone = true; });
          await respond(capture, "AlphaDevice.launchSiblingApp", async (options, fake) => {
            const expected = { view: "Browser", action: "open_link", url: "https://lumen.example/flows", from: "Messages" };
            if (options.targetPackage !== "Browser" || options.uri !== "alpha://browser/open"
              || options.extrasJson !== JSON.stringify(expected) || JSON.stringify(options.extras) !== JSON.stringify(expected)) {
              throw new Error("Browser did not receive just the selected link");
            }
            return fake();
          });
          await link.click();
          await page.waitForFunction(() => (globalThis as unknown as { alphaCapture: { world: PhoneWorld } }).alphaCapture.world.launcher.siblings.length > 0);
          await onPhone(({ launcher }) => {
            if (launcher.siblings.length !== 1 || launcher.siblings[0] !== "Browser" || launcher.finishedTasks) {
              throw new Error("Following one link must open Browser once and keep the Messages task");
            }
          });
          if (await menu.isVisible()) throw new Error("Following a link opened the message menu");
          await shot("the link handed to Browser with the conversation retained");
        } else {
          await link.click();
          await page.waitForTimeout(3000);
          await shot("the link followed: its page in front, no actions opened");
        }
        for (let step = 0; step < 4 && !(await bubble("The new flows").isVisible()); step += 1) {
          await press("back");
          await page.waitForTimeout(1200);
          if (await page.getByRole("list", { name: "Conversations" }).isVisible()) await conversation(capture, "Maya Chen");
        }
        await bubble("The new flows").waitFor();
        await shot("back in the conversation: the message's actions still closed");
        await onPhone((world) => { world.telephony.holdMessageDeletion = true; });
        await respond(capture, "ElizaActionJournal.telephonyDeletionReceipt", (_options, fake) => new Promise((done) => {
          (globalThis as unknown as { releaseReceipt: () => void }).releaseReceipt = () => done(fake());
        }));
        await respond(capture, "ElizaActionJournal.undo", async ({ id }, fake, world) => {
          const row = world.telephony.staged.find((one) => one.kind === "message" && one.id === id);
          if (row?.phase !== "deleted") throw new Error("The late Undo did not target the deleted message");
          const result = await fake();
          (globalThis as unknown as { releaseReceipt: () => void }).releaseReceipt();
          return result;
        });
        await deleteStillOn(page);
        await button(page, "Undo").waitFor();
        await bubble("Design review is at 3").click();
        await menu.waitFor();
        await menu.getByRole("menuitem", { name: "Copy", exact: true }).waitFor();
        if (await menu.getByRole("menuitem", { name: "Delete" }).count()) throw new Error("A second deletion was offered");
        await shot("a deletion under way: another message offers Copy and no Delete");
        await onPhone((world) => {
          const [item, extra] = world.telephony.staged;
          if (!item || extra || item.kind !== "message" || item.phase !== "queued") throw new Error("Expected one pending message deletion");
          const target = world.telephony.texts.find((one) => `sms:${one.id}` === item.target.id);
          if (!target?.body.startsWith("Still on for 3")) throw new Error("The wrong message was queued");
          item.phase = "deleted";
          world.telephony.texts = world.telephony.texts.filter((one) => one !== target);
        });
        await button(page, "Undo").click();
        await button(page, "Undo").waitFor({ state: "hidden" });
        await bubble("Still on for 3").waitFor({ state: "detached" });
        await bubble("Design review is at 3").waitFor();
        await shot("Undo asked once Android had deleted it: the message stays gone");
      },
    },
    {
      id: "act-refused",
      title: "A deletion refused, then one Alpha cannot tell about",
      stories: [act],
      phone: (world) => {
        world.telephony.deletionReply = "refused";
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await messagesList(capture);
        await conversation(capture, "Dad");
        await shot("Dad's conversation before the deletion");
        await actions(page, "Ok. Love you");
        await page.getByRole("menuitem", { name: "Delete" }).click();
        await page.getByRole("alertdialog").getByRole("button", { name: "Delete" }).click();
        await status(page, "Not deleted");
        await page.waitForTimeout(1500);
        await shot("the phone refused the deletion");
        await button(page, "Back").click();
        await conversation(capture, "Dad");
        await shot("Dad's conversation opened again");
        await onPhone((world) => {
          world.telephony.deletionReply = "lost";
          world.telephony.holdMessageDeletion = true;
        });
        await actions(page, "Ok. Love you");
        await page.getByRole("menuitem", { name: "Delete" }).click();
        await page.getByRole("alertdialog").getByRole("button", { name: "Delete" }).click();
        await status(page, "Delete status unconfirmed");
        await page.waitForTimeout(1500);
        await shot("the deletion's answer was lost");
      },
    },
    {
      id: "act-picture",
      title: "A picture message without words: its actions hold Delete alone",
      stories: [act],
      async run(capture) {
        const { page, shot } = capture;
        await messagesList(capture);
        await conversation(capture, "Priya Nair");
        await capture.shot("the conversation before opening picture actions");
        await actions(page, "Picture$");
        await page.waitForTimeout(500);
        await shot("a picture message's actions: Delete, no Copy");
      },
    },
    {
      id: "act-not-sms-app",
      title: "Alpha not the phone's SMS app: Copy alone, and a picture message opens nothing (status roles.sms.held false, mmsSend false: TelephonyPlugin.java:214-219)",
      stories: [act],
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaTelephony.status", (_options, fake) => fake().then((status) => {
          const read = status as { roles: Record<string, unknown> };
          return { ...read, mmsSend: false, defaultSms: "com.google.android.apps.messaging", roles: { ...read.roles, sms: { available: true, held: false, eligible: true } } };
        }));
        await messagesList(capture);
        await conversation(capture, "Maya Chen");
        await capture.shot("the conversation before opening the message actions");
        await actions(page, "Still on for 3");
        await page.waitForTimeout(500);
        await shot("a message's actions while another app is the SMS app: Copy, no Delete");
        await button(page, "Back").click();
        await conversation(capture, "Priya Nair");
        const picture = page.getByRole("log", { name: "Messages" }).getByText("Picture", { exact: true }).first();
        await picture.waitFor();
        if (await picture.evaluate((element) => !!element.closest('[role="button"],[aria-haspopup="menu"],[tabindex="0"]'))) {
          throw new Error("A picture with no possible action was offered as a control");
        }
        await picture.click();
        if (await page.getByRole("menu", { name: "Message actions" }).isVisible()) throw new Error("An unavailable action menu opened");
        await shot("a picture message tapped while another app is the SMS app: nothing opens");
      },
    },
    {
      id: "new",
      title: "A new message to a contact and to a number",
      stories: [start, send],
      async run(capture) {
        const { page, shot, press } = capture;
        await messagesList(capture);
        await button(page, "New message").click();
        await page.getByRole("list", { name: "Contacts" }).waitFor();
        await shot("New message: contacts to choose");
        await page.getByRole("textbox", { name: "Message" }).fill("Are we still on for Saturday?");
        await shot("writing before choosing To");
        await button(page, "Kenji Sato").click();
        await page.getByRole("textbox", { name: "Text Kenji" }).waitFor();
        await shot("addressed to Kenji, text kept");
        await page.getByRole("list", { name: "Contacts" }).getByRole("button", { name: "Kenji Sato", pressed: true }).waitFor();
        await shot("adding another recipient");
        await press("back");
        await page.locator('[data-recipient-picker="closed"]').waitFor();
        await page.getByRole("textbox", { name: "Text Kenji" }).waitFor();
        await shot("Back closed only the picker");
        await press("back");
        await page.getByRole("list", { name: "Conversations" }).waitFor();
        await button(page, "New message").click();
        await page.getByRole("textbox", { name: "Text Kenji" }).waitFor();
        await shot("the unsent New draft came back");
        await page.getByRole("textbox", { name: "To" }).fill("+12025550142");
        await button(page, "Text (202) 555-0142").waitFor();
        await shot("a typed number");
        await page.getByRole("textbox", { name: "To" }).fill("+12065550148, +14155550126");
        await page.getByRole("textbox", { name: "Text Kenji & Olivia", exact: true }).waitFor();
        await shot("two recipients named");
        await button(page, "Send").click();
        await status(page, "Send status unconfirmed");
        await capture.onPhone(({ telephony }) => {
          const [request] = telephony.sent;
          if (telephony.sent.length !== 1 || !request || request.body !== "Are we still on for Saturday?"
            || request.recipients.length !== 2 || !request.recipients.includes("+12065550148") || !request.recipients.includes("+14155550126")) {
            throw new Error("The group send did not match the draft");
          }
          const record = telephony.journal.get(request.operationId);
          if (record?.kind !== "mms-send" || record.status !== "submitted") throw new Error("Missing submitted group message");
          telephony.settle(request.operationId, true);
        });
        await page.getByRole("log", { name: "Messages" }).getByText("Are we still on for Saturday?", { exact: true }).waitFor();
        await page.getByRole("textbox", { name: "Text Kenji & Olivia", exact: true }).waitFor();
        await shot("sent, the conversation with both recipients open");
        await press("back");
        await page.getByRole("list", { name: "Conversations" }).getByRole("button", { name: "Kenji Sato, Olivia Brooks", exact: true }).waitFor();
        await capture.onPhone(({ telephony }) => {
          if (telephony.sent.length !== 1 || telephony.mmsAttempts.length !== 1) throw new Error("The group message was attempted again");
        });
        await shot("sent once, back on the list");
      },
    },
    {
      id: "new-search",
      title: "Finding a recipient by name and typing an unknown number",
      stories: [start],
      async run(capture) {
        const { page, shot } = capture;
        await messagesList(capture);
        await button(page, "New message").click();
        await page.getByRole("list", { name: "Contacts" }).waitFor();
        await page.getByRole("textbox", { name: "To" }).fill("Ol");
        await shot("contacts matching Ol");
        await page.getByRole("textbox", { name: "To" }).fill("zzz");
        await shot("no contact matches");
        await page.getByRole("textbox", { name: "To" }).fill("+12025550142");
        await button(page, "Text (202) 555-0142").click();
        await page.getByRole("textbox", { name: "Text (202) 555-0142" }).waitFor();
        await shot("addressed to a number no contact holds");
      },
    },
    {
      id: "new-android",
      title: "A draft that could not be opened, and a text Android hands over",
      stories: [start],
      phone: (world) => {
        world.secrets.set("sms-draft:v2:new", "unreadable draft");
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await messagesList(capture);
        await button(page, "New message").click();
        await button(page, "Retry").waitFor();
        await shot("the New draft could not be opened, Retry offered");
        await onPhone((world) => { world.secrets.delete("sms-draft:v2:new"); });
        await button(page, "Retry").click();
        await page.getByRole("list", { name: "Contacts" }).waitFor();
        await shot("Retry opened New");
        await button(page, "Back").click();
        await page.getByRole("list", { name: "Conversations" }).waitFor();
        await onPhone((world) => {
          world.telephony.smsDraft = { token: "android-share", recipients: ["+14155550171"], body: "Sharing this from another app" };
          world.telephony.wakeSmsDraft();
        });
        await page.getByRole("textbox", { name: /^Text Ana/ }).waitFor();
        await shot("Android's text request filled New, not sent");
      },
    },
    {
      id: "draft",
      title: "Keeping my draft, through a failed save and a restart",
      stories: [keep],
      phone: keepSecrets,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await writeTo(capture, "Maya Chen", "Maya", "Running ten minutes late");
        await shot("a draft typed");
        await button(page, "Back").click();
        await page.getByRole("list", { name: "Conversations" }).waitFor();
        await shot("the list while a draft is kept");
        await conversation(capture, "Maya Chen");
        await shot("the draft brought back");
        await onPhone((world) => { (world as unknown as { full: boolean }).full = true; });
        await write(page, "Maya", "Running fifteen minutes late");
        await button(page, "Retry save").waitFor();
        await shot("the draft could not be saved, Retry offered");
        await onPhone((world) => { (world as unknown as { full: boolean }).full = false; });
        await exposed(button(page, "Retry save"));
        await button(page, "Retry save").click();
        await button(page, "Retry save").waitFor({ state: "detached" });
        await shot("Retry saved it");
        await page.waitForTimeout(800);
        await reopened(capture, "Maya Chen");
        await page.getByRole("textbox", { name: "Text Maya" }).waitFor();
        await shot("after a restart, the draft is still there");
      },
    },
    {
      id: "draft-conflict",
      title: "A draft saved elsewhere meanwhile",
      stories: [keep],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await writeTo(capture, "Maya Chen", "Maya", "First thought");
        await page.waitForTimeout(1500);
        await onPhone((world) => {
          const key = [...world.secrets.keys()].find((one) => one.startsWith("sms-draft") && !one.endsWith(":new"));
          if (key !== undefined) (world as unknown as { earlier: [string, string] }).earlier = [key, world.secrets.get(key) ?? ""];
        });
        await write(page, "Maya", "Second thought");
        await page.waitForTimeout(1500);
        await onPhone((world) => {
          const [key, value] = (world as unknown as { earlier: [string, string] }).earlier;
          world.secrets.set(key, value);
        });
        await write(page, "Maya", "Third thought");
        await page.getByRole("note").filter({ hasText: "Draft conflict" }).waitFor();
        await shot("another draft was saved meanwhile, choose one");
        await button(page, "Use saved").click();
        await page.waitForFunction(() => document.querySelector<HTMLTextAreaElement>("[data-alpha-messages-composer] textarea")?.value === "First thought");
        await shot("the saved draft taken");
      },
    },
    reviewedText(false),
    reviewedText(true),
    {
      id: "suggest-none",
      requiresLauncher: "Checks an Ask Alpha turn without a draft proposal on the launcher.",
      title: "An answer without a suggested draft",
      stories: [suggest],
      world(world) {
        world.ask.nextReplyChunks = ["I need more context to draft that reply."];
      },
      async run(capture) {
        const { page, shot, press } = capture;
        await askFromHome(capture, "Suggest a text to Jordan");
        await page.getByText("I need more context to draft that reply.", { exact: true }).waitFor();
        if (await button(page, "Open draft").count()) throw new Error("An answer without a proposal offered a draft");
        await shot("Alpha answered without a draft");
        await button(page, "Minimize chat").click();
        await press("home");
        await messagesList(capture);
        await conversation(capture, "Jordan Park");
        const field = page.getByRole("textbox", { name: "Text Jordan" });
        await field.waitFor();
        if (await field.inputValue() !== "" || await page.locator("[data-alpha-draft-bubble]").count()) throw new Error("An ordinary answer changed Jordan's draft");
        await shot("Jordan's composer remains empty");
      },
    },
    {
      id: "private-attachments",
      title: "Opening attachments does not request a reply from the agent",
      stories: [suggest, send],
      async run(capture) {
        const { page, shot } = capture;
        let requested = false;
        page.on("request", (request) => { if (new URL(request.url()).pathname.endsWith("/api/messages/reply-draft")) requested = true; });
        await messagesList(capture);
        await conversation(capture, "Maya Chen");
        await capture.shot("the ordinary conversation before attachments");
        await button(page, "Message attachments").click();
        const menu = page.locator('[data-alpha-attach-sheet="messages"]');
        await menu.getByRole("menuitem", { name: "Add media", exact: true }).waitFor();
        await menu.getByRole("menuitem", { name: "Camera", exact: true }).waitFor();
        if (await menu.getByRole("menuitem").count() !== 2) throw new Error("Unexpected action in Message attachments");
        await shot("Only media and camera, no conversation sent for a suggestion");
        await button(page, "Close message attachments").click();
        await menu.waitFor({ state: "hidden" });
        if (requested) throw new Error("Attachments requested an unsolicited draft");
      },
    },
    {
      id: "send",
      title: "Sending with a chosen SIM and pictures",
      stories: [send, once],
      phone: twoSims,
      async run(capture) {
        const { page, shot } = capture;
        await writeTo(capture, "Maya Chen", "Maya", "Here are the screens");
        await page.getByRole("group", { name: "SIM" }).waitFor();
        await shot("two SIMs to choose from");
        await button(page, "Travel").click();
        await shot("the travel SIM chosen");
        const chooser = page.waitForEvent("filechooser");
        await attachments(page, "Add media");
        await (await chooser).setFiles([picture("flows.gif"), picture("home.gif"), picture("settings.gif")]);
        await button(page, "Remove settings.gif").waitFor();
        await shot("three pictures attached");
        await button(page, "Remove home.gif").click();
        await shot("one picture removed");
        await button(page, "Send").click();
        await page.waitForTimeout(1500);
        await shot("the picture message submitted: waiting for the carrier");
        await carrier(capture, true);
        await status(page, /^Sent to Maya/);
        await shot("picture message sent");
      },
    },
    {
      id: "send-access",
      title: "Sending asks for SMS send and SIM access",
      stories: [send],
      phone: twoSims,
      async run(capture) {
        const { page, shot } = capture;
        await page.evaluate(() => { (globalThis as unknown as { alphaAccess: Record<string, string> }).alphaAccess = { sendSms: "prompt", phoneState: "prompt" }; });
        await respond(capture, "ElizaTelephony.status", (_options, fake) => fake().then((status) => {
          const read = status as { permissions: Record<string, string> };
          const access = (globalThis as unknown as { alphaAccess: Record<string, string> }).alphaAccess;
          const direct = access.sendSms === "granted" && access.phoneState === "granted";
          return { ...read, permissions: { ...read.permissions, ...access }, ...(direct ? {} : { sendMode: "handoff", mmsSend: false }), ...(access.phoneState === "granted" ? {} : { subscriptions: null, defaultSmsSubscriptionId: null }) };
        }));
        await respond(capture, "ElizaTelephony.requestAccess", (options, fake) => {
          const held = (globalThis as unknown as { alphaAccess: Record<string, string> }).alphaAccess;
          if (typeof options.access === "string" && options.access in held) held[options.access] = "granted";
          return fake();
        });
        await writeTo(capture, "Maya Chen", "Maya", "Landing at 6");
        await page.getByRole("button", { name: "Allow SMS send access" }).waitFor();
        await shot("Allow SMS send access and Allow SIM access offered");
        await page.getByRole("button", { name: "Allow SMS send access" }).click();
        await page.getByRole("button", { name: "Allow SMS send access" }).waitFor({ state: "detached" });
        await shot("send access given, SIM access still asked");
        await page.getByRole("button", { name: "Allow SIM access" }).click();
        await page.getByRole("button", { name: "Allow SIM access" }).waitFor({ state: "detached" });
        await shot("both given: the SIMs to choose, but only Review in messaging app until the conversation is read again");
      },
    },
    {
      id: "send-handoff",
      title: "What Alpha cannot send goes to the messaging app",
      stories: [send],
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaTelephony.status", (_options, fake) => fake().then((status) => ({ ...(status as object), sendMode: "handoff", mmsSend: false })));
        await writeTo(capture, "Maya Chen", "Maya", "See you at 3");
        await page.getByRole("button", { name: "Review in messaging app" }).waitFor();
        await shot("Review in messaging app offered, no Send");
        await page.getByRole("button", { name: "Review in messaging app" }).click();
        await page.waitForTimeout(1200);
        await shot("handed to the messaging app");
      },
    },
    {
      id: "send-five-pictures",
      title: "At most five pictures to a message",
      stories: [send],
      async run(capture) {
        const { page, shot } = capture;
        await messagesList(capture);
        await conversation(capture, "Priya Nair");
        const chooser = page.waitForEvent("filechooser");
        await attachments(page, "Add media");
        await (await chooser).setFiles(["one", "two", "three", "four", "five", "six"].map((name) => picture(`${name}.gif`)));
        await page.waitForTimeout(1500);
        await shot("six pictures chosen: what five allows");
      },
    },
    {
      id: "send-emergency",
      title: "Send and Delete wait while a call may be an emergency call",
      stories: [send, act],
      async run(capture) {
        const { page, shot } = capture;
        await writeTo(capture, "Maya Chen", "Maya", "Call you back soon");
        await report(capture, [onCall], null);
        await page.getByRole("button", { name: /^Return to call/ }).waitFor();
        await page.waitForTimeout(800);
        if (await page.locator("[data-alpha-bar-send]:enabled,[data-alpha-draft-send]:enabled").count()) {
          throw new Error("Send is enabled during a possible emergency call");
        }
        await shot("a possible emergency call: Send held back");
        await actions(page, "Still on for 3");
        await shot("a message's actions during the call");
        await page.getByRole("menuitem", { name: "Delete" }).click();
        const dialog = page.getByRole("alertdialog");
        const confirm = dialog.getByRole("button", { name: "Delete", exact: true });
        await confirm.waitFor();
        if (!await confirm.isDisabled()) throw new Error("Delete is enabled during a possible emergency call");
        await shot("Delete is disabled while the call may be an emergency");
        await report(capture, []);
        await dialog.locator("button:enabled").nth(1).waitFor();
        if (!await confirm.isEnabled()) throw new Error("Delete did not recover after the call ended");
        await dialog.getByRole("button", { name: "Cancel" }).click();
        await dialog.waitFor({ state: "hidden" });
        await capture.onPhone(({ telephony }) => {
          if (telephony.sent.length || telephony.deletionAttempts.length) throw new Error("The call or its dismissal sent or deleted a message");
        });
        await shot("after the call, Delete cancelled and the original message retained");
      },
    },
    {
      id: "send-radio-failed",
      title: "A text the radio failed to send: submitted, then the sent callback says failed (SmsTelephony.java:152, 294-305)",
      stories: [once],
      phone: holdSubmission,
      async run(capture) {
        const { page, shot } = capture;
        await writeTo(capture, "Sam Okafor", "Sam", "Be there in five");
        await button(page, "Send").click();
        await page.waitForTimeout(1500);
        await shot("submitted: the text in the conversation, Sending");
        await carrier(capture, false);
        await page.getByRole("log", { name: "Messages" }).getByText("Not sent").first().waitFor();
        await page.waitForTimeout(800);
        await shot("the radio failed the send: the text marked Not sent");
      },
    },
    {
      id: "send-never-sent",
      title: "A lost answer the phone has no record of",
      stories: [once],
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaTelephony.sendSms", () => Promise.reject(Object.assign(new Error("Reply lost before dispatch"), { code: "reply-lost" })));
        await writeTo(capture, "Dad", "Dad", "Coming up Saturday");
        await button(page, "Send").click();
        await status(page, "Send status unconfirmed");
        await shot("the answer was lost: Check send status");
        await button(page, "Check send status").click();
        await page.waitForTimeout(2500);
        await shot("the phone holds no record of it: still waiting, nothing sent twice");
      },
    },
    {
      id: "send-read-back-failed",
      title: "A lost answer the phone's journal settles as never sent, then sent again (SmsTelephony.java:152, 294-305)",
      stories: [once],
      phone: (world) => {
        world.telephony.holdSmsSubmission = true;
        world.telephony.loseSmsReply = true;
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await writeTo(capture, "Dad", "Dad", "Coming up Saturday");
        await button(page, "Send").click();
        await status(page, "Send status unconfirmed");
        await shot("the answer was lost: Check send status");
        await onPhone((world) => { world.telephony.loseSmsReply = false; });
        await carrier(capture, false);
        await page.waitForTimeout(1500);
        const check = button(page, "Check send status");
        if (await check.isVisible()) await check.click();
        await page.getByRole("button", { name: "Check send status" }).waitFor({ state: "detached" });
        await page.getByRole("log", { name: "Messages" }).getByText("Not sent").first().waitFor();
        await page.waitForTimeout(800);
        await shot("the journal says no part was sent: the text marked Not sent, the draft kept and Send offered");
        await onPhone((world) => { world.telephony.holdSmsSubmission = false; });
        await button(page, "Send").click();
        await status(page, /^Sent to Dad/);
        await shot("sent again under a new number");
      },
    },
    {
      id: "send-part-failed",
      title: "A long text of two parts: submitted, then the radio sent one part and failed the other (SmsTelephony.java:152, 294-305)",
      stories: [once],
      phone: holdSubmission,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await messagesList(capture);
        await conversation(capture, "Sam Okafor");
        await write(page, "Sam", `${"The notes from standup, so you have them all in one place. ".repeat(3)}See you there.`);
        await button(page, "Send").click();
        await page.waitForTimeout(1500);
        await onPhone((world) => {
          for (const [id, record] of world.telephony.journal) {
            const parts = (record as { status?: string; parts?: Record<string, unknown>[] }).parts;
            if ((record as { status?: string }).status !== "submitted" || parts === undefined) continue;
            world.telephony.settle(id, false);
            const [part] = parts;
            world.telephony.journal.set(id, { ...world.telephony.journal.get(id), status: "failed", parts: [{ ...part, sent: "success" }, { ...part, index: 1, partIndex: 1, sent: "failed" }] });
          }
        });
        await page.getByRole("log", { name: "Messages" }).getByText("Not sent").first().waitFor();
        await page.waitForTimeout(800);
        await shot("one part sent, one failed: the text marked Not sent, the draft kept");
      },
    },
    {
      id: "send-group",
      title: "A message to a conversation of three: submitted, failed by the carrier, then sent (SmsTelephony.java:196-245)",
      stories: [once],
      phone: (world) => {
        const together = ["+14155550132", "+15105550199"];
        world.telephony.texts = world.telephony.texts.map((one) => (one.thread === 4 ? { ...one, group: together } : one));
      },
      async run(capture) {
        const { page, shot } = capture;
        await launch(page, "Messages");
        await button(page, "Maya Chen, Sam Okafor").waitFor();
        await shot("a conversation with 2 others in the list");
        await conversation(capture, "Maya Chen, Sam Okafor");
        await page.getByRole("textbox", { name: /^Text / }).fill("Standup moved to eleven");
        await page.waitForTimeout(800);
        await shot("a message to both, ready to send once");
        await button(page, "Send").click();
        await page.waitForTimeout(1500);
        await shot("submitted: Sending, Alpha waiting for the carrier");
        await carrier(capture, false);
        await page.getByRole("log", { name: "Messages" }).getByText("Not sent").first().waitFor();
        await page.waitForTimeout(800);
        await shot("the carrier failed it: the message marked Not sent, the draft kept");
        await button(page, "Send").click();
        await page.waitForTimeout(1500);
        await carrier(capture, true);
        await status(page, /^Sent to Maya/);
        await page.waitForTimeout(800);
        await shot("sent again under a new number, once to each");
      },
    },
    {
      id: "send-left",
      title: "Leaving the conversation while its message is still being sent",
      stories: [once],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await writeTo(capture, "Dad", "Dad", "On the train now");
        await onPhone(holdSend);
        await button(page, "Send").click();
        await page.waitForTimeout(800);
        await button(page, "Back").click();
        await page.getByRole("list", { name: "Conversations" }).waitFor();
        await page.waitForTimeout(800);
        await conversation(capture, "Dad");
        await page.waitForTimeout(1200);
        await shot("left while sending and back: Alpha stopped waiting, the outcome unknown, only Check send status");
        await onPhone((world) => { (world as unknown as { release: () => void }).release(); world.telephony.hold = undefined; });
        await page.waitForTimeout(2500);
        await shot("the phone answered late");
        const check = button(page, "Check send status");
        if (await check.isVisible()) {
          await check.click();
          await page.waitForTimeout(2500);
          await shot("the journal read back: sent once, never again");
        }
      },
    },
    {
      id: "send-restart",
      title: "Alpha restarted while a send is under way: the outcome unknown, read back from its receipt, never sent twice",
      stories: [once, keep],
      phone: (world) => {
        world.telephony.holdSmsSubmission = true;
        const kept = sessionStorage.getItem("alpha-capture-send");
        if (kept === null) return;
        const { journal, texts, secrets } = JSON.parse(kept) as { journal: [string, Record<string, unknown>][]; texts: typeof world.telephony.texts; secrets: [string, string][] };
        for (const [id, record] of journal) world.telephony.journal.set(id, record);
        world.telephony.texts = texts;
        for (const [key, value] of secrets) world.secrets.set(key, value);
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await writeTo(capture, "Dad", "Dad", "Leaving the office now");
        await button(page, "Send").click();
        await page.waitForTimeout(1500);
        await shot("submitted: Sending, Alpha waiting for the carrier");
        await onPhone((world) => {
          sessionStorage.setItem("alpha-capture-send", JSON.stringify({ journal: [...world.telephony.journal], texts: world.telephony.texts, secrets: [...world.secrets] }));
        });
        await reopened(capture, "Dad");
        await status(page, "Send status unconfirmed");
        await page.waitForTimeout(800);
        await shot("after a restart: the outcome unknown, only Check send status");
        await carrier(capture, true);
        await page.waitForTimeout(1500);
        const check = button(page, "Check send status");
        if (await check.isVisible()) await check.click();
        await status(page, /^Sent to Dad/);
        await page.waitForTimeout(800);
        const again = await page.evaluate(() => (globalThis as unknown as { alphaCapture: { world: { telephony: { sent: unknown[] } } } }).alphaCapture.world.telephony.sent.length);
        if (again !== 0) throw new Error("Restart submitted the same message again");
        await shot(`read back from its receipt as sent: sent ${String(again)} more times since the restart`);
      },
    },
    {
      id: "send-imported",
      title: "A stored pending send whose outcome is not yet known",
      stories: [once],
      phone: (world) => {
        world.platform.storedSlots.set("sms-draft:v1:thread:1", JSON.stringify({
          binding: "sms-draft:v1:thread:1", recipients: "+14155550132", body: "Sent from stored draft", origin: "owner", sim: "1", pictures: [],
          operation: { kind: "sms", id: "0b8f6c1e-3d2a-4c55-9a77-1f2e3d4c5b6a", recipients: ["+14155550132"], subscriptionId: 1 },
        }));
      },
      async run(capture) {
        const { page, shot } = capture;
        await messagesList(capture);
        await conversation(capture, "Maya Chen");
        await page.waitForTimeout(4000);
        await shot("the stored send still unknown: no composer, nothing sent again");
        const open = button(page, "Open saved draft");
        if (await open.isVisible()) {
          await exposed(open);
          await open.click();
          await page.waitForTimeout(3500);
          await shot("Open saved draft read the journal back: still no record of it");
        }
        await page.evaluate(async () => {
          const operationId = "0b8f6c1e-3d2a-4c55-9a77-1f2e3d4c5b6a";
          const text = JSON.stringify({ body: "Sent from stored draft", recipients: ["+14155550132"], subscriptionId: 1, type: "sms_send" });
          const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
          const bindingHash = Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
          const { world } = (globalThis as unknown as { alphaCapture: { world: { telephony: { journal: Map<string, unknown> } } } }).alphaCapture;
          world.telephony.journal.set(operationId, {
            kind: "sms-send", operationId, subscriptionId: 1, bindingHash, status: "sent", createdAt: Date.now() - 60_000,
            parts: [{ index: 0, recipientIndex: 0, partIndex: 0, sent: "success", delivery: "unknown" }],
          });
        });
        if (await open.isVisible()) await open.click();
        else {
          await button(page, "Back").click();
          await conversation(capture, "Maya Chen");
        }
        await page.waitForTimeout(3500);
        await shot("the journal shows it was sent: the stored draft cleared, the composer open");
      },
    },
    {
      id: "send-denied",
      title: "A send the phone denied, sent again",
      stories: [send, once],
      phone: twoSims,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await writeTo(capture, "Jordan Park", "Jordan", "4:30 works");
        await button(page, "Travel").click();
        await onPhone((world) => {
          const [first, second] = world.telephony.subscriptions;
          world.telephony.subscriptions = [{ ...second, id: 9 }, first];
        });
        await button(page, "Send").click();
        await status(page, "Not sent");
        await shot("the phone did not send it, draft kept");
        await button(page, "Travel").click();
        await button(page, "Send").click();
        await status(page, /^Sent to Jordan/);
        await shot("sent again under a new number");
      },
    },
    {
      id: "send-journal-unreadable",
      title: "A send while the phone's earlier journal of sends cannot be read",
      stories: [once],
      async run(capture) {
        const { page, shot } = capture;
        for (const method of ["sendSms", "smsSendResult"]) {
          await respond(capture, `ElizaTelephony.${method}`, () => Promise.reject(Object.assign(new Error("The send record could not be read. Nothing was sent."), { code: "unavailable" })));
        }
        await writeTo(capture, "Jordan Park", "Jordan", "4:30 works");
        await button(page, "Send").click();
        await page.waitForTimeout(3000);
        await shot("the journal cannot be read: what the send ends in");
        const check = button(page, "Check send status");
        if (!(await check.isVisible())) return;
        await check.click();
        await page.waitForTimeout(3000);
        await shot("its status checked while the journal still cannot be read");
        for (const method of ["sendSms", "smsSendResult"]) await respond(capture, `ElizaTelephony.${method}`, (_options, fake) => fake());
        if (await check.isVisible()) await check.click();
        await page.waitForTimeout(3000);
        await shot("the journal read again, with no record of the send");
      },
    },
    {
      id: "send-once",
      title: "Sent once, and an answer that was lost",
      stories: [once, arrived, send],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await writeTo(capture, "Maya Chen", "Maya", "On my way");
        await shot("ready to send");
        await onPhone(holdSend);
        await button(page, "Send").click();
        await page.waitForTimeout(600);
        await shot("sending");
        await onPhone((world) => { (world as unknown as { release: () => void }).release(); world.telephony.hold = undefined; });
        await status(page, /^Sent to Maya/);
        await shot("sent to Maya");
        await onPhone((world) => { world.telephony.loseSmsReply = true; });
        await write(page, "Maya", "Parking now");
        await button(page, "Send").click();
        await status(page, "Send status unconfirmed");
        await shot("the answer was lost, Check send status offered");
        await onPhone((world) => { world.telephony.loseSmsReply = false; });
        await button(page, "Check send status").click();
        await status(page, /^Sent to Maya/);
        await onPhone((world) => {
          if (world.telephony.sent.length !== 2) throw new Error("Expected one operation for each message");
        });
        await shot("the journal said it was sent, nothing sent twice");
      },
    },
    {
      id: "send-submitted",
      title: "A text Android submitted and has not confirmed",
      stories: [arrived, once],
      phone: holdSubmission,
      async run(capture) {
        const { page, shot } = capture;
        await writeTo(capture, "Sam Okafor", "Sam", "See you at standup");
        await button(page, "Send").click();
        await page.waitForTimeout(2500);
        await shot("submitted, waiting for the carrier");
      },
    },
  ],
};
