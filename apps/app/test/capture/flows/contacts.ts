import type { Page } from "playwright";
import { alsoPending, textReview } from "../../fakes/text-review.ts";
import type { Scene } from "../../fakes/scene.ts";
import type { AreaFlows, Capture, PhoneWorld } from "../flow.ts";
import { addressText, onCall, report, respond } from "./phone.ts";
import { awayAndBack, button, launch, standalone } from "../steps.ts";

const browse = 'spec/app/contacts/index.md, "Story: Browse my contacts"' as const;
const access = 'spec/app/contacts/index.md, "Story: Give Alpha access to my contacts"' as const;
const look = 'spec/app/contacts/index.md, "Story: Look at one contact"' as const;
const change = 'spec/app/contacts/index.md, "Story: Add or change a contact"' as const;
const remove = 'spec/app/contacts/index.md, "Story: Delete a contact"' as const;
const outcome = 'spec/app/contacts/index.md, "Story: Know what happened to my change"' as const;
const ask = 'spec/app/contacts/agent.md, "Story: Let the agent ask for a call or a contact change"' as const;
const approve = 'spec/app/contacts/agent.md, "Story: Approve what the agent asked"' as const;
const ended = 'spec/app/contacts/agent.md, "Story: Learn how the request ended"' as const;
const reads = 'spec/app/contacts/agent.md, "Story: Let the agent read what I have open"' as const;
const suggest = 'spec/app/messages/composer.md, "Story: Let Alpha suggest a draft"' as const;

/** Contacts opened directly or through the Contacts tab in Phone. */
async function contactsList({ page }: Capture) {
  await launch(page, "Contacts");
  await button(page, "Ana Torres").waitFor();
}

/** The contact named `name`, opened from the list and read. */
async function contact(capture: Capture, name: string) {
  await button(capture.page, name).click();
  await capture.page.getByRole("group", { name: "Contact details" }).waitFor();
}

/** The status line or banner that holds `text`, waited for. */
const said = (page: Page, text: string | RegExp) => page.getByText(text).first().waitFor();

/** The agent's reply to the owner's next turn: `chunks`, proposing the one device action `review` holds. */
export function proposing(world: Scene, review: ReturnType<typeof textReview>, chunks: readonly string[]) {
  world.telephony.textReview = review;
  world.ask.nextReplyChunks = chunks;
  world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: review.proposal.id, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
}

/**
 * The agent's reply to the owner's next turn, proposing the read `review` holds, answered in that turn's own chat. The
 * phone keeps its receipt in its own journal, in the page; the resident here is told it was acknowledged, as the phone's would be.
 */
function reading(world: Scene, review: ReturnType<typeof textReview>) {
  world.telephony.textReview = review;
  world.ask.nextReplyChunks = ["Review this read on your phone."];
  world.ask.nextActions = () => {
    const chat = [...world.ask.kept].at(-1);
    const owner = chat?.[1].messages.at(-1);
    if (chat !== undefined && owner !== undefined && "clientMessageId" in owner && typeof owner.clientMessageId === "string") {
      review.readOrigin = { version: 1, requestId: owner.clientMessageId, conversationId: chat[0], inReplyTo: owner.id };
    }
    return [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: review.proposal.id, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
  };
  const kept = review.journal.get.bind(review.journal);
  review.journal.get = (id) => {
    const entry = kept(id);
    return id === review.proposal.id ? ({ ...entry, acknowledged: true } as NonNullable<typeof entry>) : entry;
  };
}

/** Ask Alpha opened from Home, and `text` sent to the agent. */
export async function askFromHome({ page }: Capture, text: string) {
  await button(page, "Open conversation").click();
  const field = page.getByRole("textbox", { name: "Message Alpha" });
  await field.fill(text);
  await page.getByRole("region", { name: "Ask Alpha" }).getByRole("button", { name: "Send", exact: true }).click();
}


const fromChat = "Reviews an agent proposal in the launcher conversation, outside the standalone Contacts surface.";

function twoNumbers(world: PhoneWorld) {
  for (const name of ["Maya Chen", "Priya Nair"]) {
    const contact = world.telephony.people.find((one) => one.displayName === name);
    if (!contact) throw new Error("Missing contact for number selection");
    contact.phoneNumbers.push({ number: name === "Maya Chen" ? "+14155550183" : "+16505550184", type: "work" });
  }
}

export const contacts: AreaFlows = {
  area: "contacts",
  flows: [
    {
      id: "browse",
      title: "Browse contacts without a search field",
      stories: [browse],
      async run(capture) {
        const { page, shot } = capture;
        await contactsList(capture);
        await button(page, "Maya Chen").waitFor();
        if (await button(page, "Search contacts").count() || await page.getByRole("searchbox").count()) throw new Error("Contacts exposed an owner search field");
        await shot("contacts list without a search field");
        if (standalone(page, "Contacts")) {
          await contact(capture, "Maya Chen");
          await shot("Maya's contact details");
          await button(page, "Back to contacts").click();
        } else {
          const field = page.getByRole("textbox", { name: "Ask Alpha", exact: true });
          await field.fill("Maya");
          if (await page.getByRole("button", { name: /^Clear filter/ }).count()) throw new Error("An unsent question filtered Contacts");
        }
        await button(page, "Ana Torres").waitFor();
        await button(page, "Maya Chen").waitFor();
        await shot("both names still listed");
      },
    },
    {
      id: "long-list",
      title: "A long address book, by letter, with more on request",
      stories: [browse],
      phone: (world) => {
        const names = ["Abel Ito", "Amara Diallo", "Bea Novak", "Carla Mendes", "Chen Wei", "Dmitri Volkov", "Elena Rossi", "Émile Amari", "Farah Haddad", "Gus Lindqvist", "Hana Kim", "Ivan Petrov", "Jamal Carter", "Kofi Mensah", "Lars Berg", "Mei Tanaka", "Nadia Rahman", "Noah Fischer", "Omar Aziz", "Paula Costa", "Quinn Ellis", "Rafael Gómez", "Sara Lind", "Tomás Ruiz", "Uma Patel", "Vera Horvat", "Wen Zhao", "Xavier Dubois", "Yara Saleh", "Zoe Grant", "Aiko Mori", "Björn Ek", "Cyrus Nazari", "Dalia Aoun", "Eitan Levi", "Femi Ade", "Greta Holm", "Hugo Brandt", "Ines Faria", "Jonas Weber", "Kira Sokolova", "Leo Marchetti", "7 Studio", "@home Repairs"];
        names.forEach((name, at) => {
          const [givenName, ...rest] = name.split(" ");
          world.telephony.people.push({ id: String(100 + at), displayName: name, givenName, familyName: rest.join(" "), phoneNumbers: [{ number: `+1415555${String(2000 + at)}`, type: "mobile" }], emailAddresses: [], revision: 1 });
        });
      },
      async run(capture) {
        const { page, shot } = capture;
        await contactsList(capture);
        await shot("the first fifty, under letters");
        const list = await page.getByRole("button", { name: "Ana Torres" }).boundingBox();
        if (list === null) throw new Error("Contacts draws no rows");
        await page.mouse.move(list.x + list.width / 2, list.y + list.height / 2);
        for (const label of ["further down the letters", "near the end", "the end of the first page"]) {
          await page.mouse.wheel(0, 1600);
          await shot(label);
        }
        await button(page, "More contacts").click();
        await button(page, "@home Repairs").waitFor();
        await page.mouse.wheel(0, 6000);
        await shot("the next page appended, other names under #");
        await button(page, "Émile Amari").click();
        await page.getByRole("group", { name: "Contact details" }).waitFor();
        await shot("a contact with an accented name");
      },
    },
    {
      id: "empty-failed",
      title: "No contacts, and contacts that could not be read",
      stories: [browse],
      phone: (world) => {
        world.telephony.people = [];
      },
      async run(capture) {
        const { page, shot, onPhone, press } = capture;
        await launch(page, "Contacts");
        await page.getByText("No contacts", { exact: true }).waitFor();
        await shot("no contacts yet");
        const direct = standalone(page, "Contacts");
        if (!direct) await press("home");
        await onPhone((world) => { (world.telephony as unknown as { people: null }).people = null; });
        if (direct) await awayAndBack(page, 600);
        else await launch(page, "Contacts");
        await page.getByRole("note").filter({ hasText: "Couldn’t load contacts" }).waitFor();
        await shot("contacts could not be read, Retry offered");
        await onPhone((world) => {
          world.telephony.people = [{ id: "1", displayName: "Ana Torres", givenName: "Ana", familyName: "Torres", phoneNumbers: [{ number: "+14155550171", type: "mobile" }], emailAddresses: [], revision: 1 }];
        });
        await button(page, "Retry").click();
        await button(page, "Ana Torres").waitFor();
        await shot("Retry read the one contact");
      },
    },
    {
      id: "access",
      title: "Giving Alpha my address book",
      stories: [access, browse],
      phone: (world) => {
        world.telephony.contacts = false;
      },
      async run(capture) {
        const { page, shot, onPhone, press } = capture;
        await launch(page, "Contacts");
        await button(page, "Allow").waitFor();
        await shot("Contacts needs access, Allow offered");
        await button(page, "Allow").click();
        await button(page, "Maya Chen").waitFor();
        await shot("allowed, contacts listed");
        const direct = standalone(page, "Contacts");
        if (!direct) await press("home");
        await onPhone((world) => { world.telephony.contacts = false; });
        if (direct) await awayAndBack(page, 600);
        else await launch(page, "Contacts");
        await button(page, "Open Settings").waitFor();
        await shot("access taken away, Settings offered");
      },
    },
    {
      id: "contact",
      title: "One contact: its card, calling and messaging",
      stories: [look],
      phone: (world) => {
        const maya = world.telephony.people.find((one) => one.displayName === "Maya Chen");
        maya?.phoneNumbers.push({ number: "+14155550199", type: "work" });
        maya?.emailAddresses.push({ address: "maya.chen.design.lead.long.address@lumen-studio.example", type: "work" });
      },
      async run(capture) {
        const { page, shot, press } = capture;
        await contactsList(capture);
        await contact(capture, "Maya Chen");
        await shot("Maya's card with two numbers, notes");
        await button(page, "Back to contacts").click();
        await contact(capture, "Dad");
        await shot("a card with one number and nothing else");
        if (standalone(page, "Contacts")) {
          await addressText(capture, "Contacts", "+15035550110");
          await button(page, "Message +15035550110").waitFor();
          await shot("Dad’s number handed to Messages with his card retained");
          await press("back");
          await button(page, "Ana Torres").waitFor();
          await shot("Back from the card to the contacts list");
          return;
        }
        await button(page, "Call +15035550110").click();
        await page.locator("[data-alpha-phone-number]").waitFor();
        await shot("Call opened Phone with Dad's number, not dialled");
        await press("back");
        await button(page, "Dad").waitFor();
        await shot("Back from Phone to Contacts");
        if (!(await page.getByRole("group", { name: "Contact details" }).isVisible())) await contact(capture, "Dad");
        await button(page, "Message +15035550110").click();
        await page.getByRole("textbox", { name: "To" }).waitFor();
        await shot("Message opened a New message to Dad, not sent");
      },
    },
    {
      id: "notes-unavailable",
      title: "A contact whose notes cannot be read here",
      stories: [look, change],
      phone: (world) => {
        const ana = world.telephony.people.find((one) => one.displayName === "Ana Torres");
        if (ana !== undefined) delete ana.notes;
      },
      async run(capture) {
        const { page, shot } = capture;
        await contactsList(capture);
        await contact(capture, "Ana Torres");
        await shot("a card with notes unavailable");
        await button(page, "Edit contact").click();
        await page.getByRole("textbox", { name: "First name" }).waitFor();
        await shot("the form says notes can't be edited here");
      },
    },
    {
      id: "edit",
      title: "Adding a contact and changing one",
      stories: [change, outcome],
      async run(capture) {
        const { page, shot } = capture;
        await contactsList(capture);
        await button(page, "New contact").click();
        await page.getByRole("textbox", { name: "First name" }).waitFor();
        await shot("a blank New contact form");
        await page.getByRole("textbox", { name: "First name" }).fill("Rosa");
        await page.getByRole("textbox", { name: "Last name" }).fill("Delgado");
        await page.getByRole("textbox", { name: "Phone" }).fill("+14155550144");
        await button(page, "Add phone").click();
        await page.getByRole("textbox", { name: standalone(page, "Contacts") ? "Phone 2" : "Mobile phone", exact: true }).fill("+14155550145");
        await page.getByRole("textbox", { name: "Email" }).fill("rosa@delgado.example");
        await page.getByRole("textbox", { name: "Notes" }).fill("Met at the climbing gym");
        await shot("the form filled with two numbers");
        await button(page, "Save").click();
        await button(page, "Rosa Delgado").waitFor();
        await shot("saved, Rosa listed");
        await contact(capture, "Kenji Sato");
        await button(page, "Edit contact").click();
        await page.getByRole("textbox", { name: "Last name" }).waitFor();
        await shot("Kenji's form as the phone holds him");
        await page.getByRole("textbox", { name: "Last name" }).fill("Sato-Lee");
        await button(page, "Cancel").click();
        await shot("Cancel dropped what was typed");
        await button(page, "Edit contact").click();
        await page.getByRole("textbox", { name: "Last name" }).fill("Sato-Lee");
        await button(page, "Save").click();
        await said(page, "Kenji Sato-Lee");
        await shot("the change saved, card read again");
      },
    },
    {
      id: "edit-elsewhere",
      title: "Where Alpha may not write contacts, the phone's own editor opens",
      stories: [change],
      phone: (world) => {
        world.telephony.editable = false;
      },
      async run(capture) {
        const { page, shot } = capture;
        await contactsList(capture);
        await shot("contacts Alpha may only read");
        await button(page, "New contact").click();
        await page.waitForTimeout(800);
        await shot("New handed to the phone's editor, nothing written");
        await contact(capture, "Maya Chen");
        await button(page, "Edit contact").click();
        await page.waitForTimeout(800);
        await shot("Edit handed to the phone's editor");
      },
    },
    {
      id: "delete",
      title: "Deleting a contact only after I confirm",
      stories: [remove, outcome],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await contactsList(capture);
        await contact(capture, "Ben Adler");
        await button(page, "Delete contact").click();
        await page.getByRole("group", { name: "Delete contact" }).waitFor();
        await shot("Delete asked first");
        await button(page, "Keep").click();
        await shot("Keep closed the question");
        await onPhone((world) => {
          world.telephony.holdContactDeletion = new Promise<void>((release) => { (world as unknown as { release: () => void }).release = release; });
        });
        await button(page, "Delete contact").click();
        await page.getByRole("group", { name: "Delete contact" }).getByRole("button", { name: "Delete", exact: true }).click();
        await page.waitForTimeout(300);
        await shot("the deletion pending");
        await onPhone((world) => { (world as unknown as { release: () => void }).release(); });
        await page.getByRole("group", { name: "Contact details" }).waitFor({ state: "hidden", timeout: 8000 }).catch(() => undefined);
        await shot("deleted: what Contacts shows next");
        if (await page.getByRole("group", { name: "Contact details" }).isVisible()) await button(page, "Back to contacts").click();
        await button(page, "Ana Torres").waitFor();
        await shot("Back on the list, Ben gone");
      },
    },
    {
      id: "change-outcome",
      title: "A change refused with my form kept, and one whose outcome is unknown",
      stories: [outcome, change, remove],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await contactsList(capture);
        await contact(capture, "Olivia Brooks");
        await button(page, "Edit contact").click();
        await page.getByRole("textbox", { name: "Last name" }).fill("Brooks-Hart");
        await onPhone((world) => {
          const olivia = world.telephony.people.find((one) => one.displayName === "Olivia Brooks");
          if (olivia !== undefined) olivia.revision += 1;
        });
        await button(page, "Save").click();
        await said(page, "Contact changed — reopen to edit.");
        if (await button(page, "Save").isEnabled() || await page.getByRole("textbox", { name: "Last name" }).inputValue() !== "Brooks-Hart") {
          throw new Error("The stale form must retain the edit and block Save");
        }
        await shot("refused as changed on the phone, form kept");
        await button(page, "Cancel").click();
        await button(page, "Back to contacts").click();
        await contact(capture, "Lena Ruiz");
        await onPhone((world) => { world.telephony.holdContactDeletion = new Promise<void>(() => undefined); });
        await button(page, "Delete contact").click();
        await page.getByRole("group", { name: "Delete contact" }).getByRole("button", { name: "Delete", exact: true }).click();
        await said(page, "Change unconfirmed");
        await shot("Alpha cannot tell whether the deletion happened");
        await button(page, "Refresh").click();
        await page.waitForTimeout(1200);
        await shot("Refresh read the list again");
      },
    },
    {
      id: "agent-text-contact",
      requiresLauncher: fromChat,
      phone: twoNumbers,
      title: "The agent asks to text a contact, I pick the number and approve",
      stories: [ask, approve, ended],
      world(world) {
        proposing(world, textReview(world.notes.owner, "text-maya", { type: "sms_compose", query: "Maya", body: "I'm running ten minutes late" }), ["Review the text for Maya."]);
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "Text Maya I'm running ten minutes late");
        const choices = page.getByRole("group", { name: "Choose a phone number" }).or(page.locator('[aria-label="Choose a phone number"]')).first();
        await choices.waitFor();
        await shot("the agent asks to text Maya: pick the exact number");
        await choices.getByRole("button", { name: /Maya Chen.*0132/ }).click();
        await button(page, "Send this text").waitFor();
        await shot("the text shown exactly, Send or Decline");
        await button(page, "Send this text").click();
        await page.waitForTimeout(2500);
        await shot("approved: the request ended as the phone said");
      },
    },
    {
      id: "agent-text-nobody",
      requiresLauncher: fromChat,
      title: "The agent asks to text a name no contact has",
      stories: [ask, approve],
      world(world) {
        proposing(world, textReview(world.notes.owner, "text-bob", { type: "sms_compose", query: "Bob", body: "I'm running late" }), ["Review the text for Bob."]);
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "Text Bob I'm running late");
        await said(page, "No matching contact with a phone number was found.");
        await shot("no contact found, only Decline");
        await button(page, /^Decline/).click();
        await page.waitForTimeout(1500);
        await shot("declined, nothing sent");
      },
    },
    {
      id: "agent-text-number",
      requiresLauncher: fromChat,
      title: "The agent proposes a long text to a number I wrote, and I decline",
      stories: [ask, approve, ended],
      world(world) {
        const body = "Can you bring ice tomorrow? Also the folding chairs from the garage, the big cooler, and the speaker if it is charged. Thanks so much, see you at noon!";
        proposing(world, textReview(world.notes.owner, "text-number", { type: "sms_send", recipients: ["+12025550142"], body, subscriptionId: 1 }), ["Review the text on your phone."]);
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "Text 202-555-0142: Can you bring ice tomorrow? Also the folding chairs from the garage, the big cooler, and the speaker if it is charged. Thanks so much, see you at noon!");
        await button(page, "Send this text").waitFor();
        await shot("Review SMS: number, exact text, SIM, Send or Decline");
        await button(page, /^Decline/).click();
        await page.waitForTimeout(2000);
        await shot("declined: the agent is told, nothing sent");
      },
    },
    {
      id: "agent-text-lost",
      requiresLauncher: fromChat,
      title: "An approved text whose answer was lost",
      stories: [ended, approve],
      world(world) {
        proposing(world, textReview(world.notes.owner, "text-lost", { type: "sms_send", recipients: ["+12025550142"], body: "Meet at the front door", subscriptionId: 1 }), ["Review the text on your phone."]);
      },
      phone: (world) => {
        world.telephony.loseSmsReply = true;
      },
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaTelephony.smsSendResult", (_options, fake) => new Promise((done) => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease = () => done(fake()); }));
        await askFromHome(capture, "Text 202-555-0142: Meet at the front door");
        await button(page, "Send this text").waitFor();
        await button(page, "Send this text").click();
        await page.waitForTimeout(2500);
        await shot("the send's answer was lost: the card gone, no word while Alpha reads the record back");
        await page.evaluate(() => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease(); });
        await page.waitForTimeout(2500);
        await shot("the record says it was sent once: never sent twice");
      },
    },
    {
      id: "agent-text-linked",
      requiresLauncher: fromChat,
      title: "The agent proposes a text too long for one, and one with an emoji",
      stories: [ask, approve],
      world(world) {
        const body = `${"Bring the folding chairs, the big cooler and the speaker, please. ".repeat(3)}See you at noon!`;
        proposing(world, textReview(world.notes.owner, "text-linked", { type: "sms_send", recipients: ["+12025550142"], body, subscriptionId: 1 }), ["Review the text on your phone."]);
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await askFromHome(capture, "Text 202-555-0142 the whole packing list");
        await button(page, "Send this text").waitFor();
        await shot("214 characters, two linked texts: the review does not say so, and names no SIM");
        await button(page, /^Decline/).click();
        await page.waitForTimeout(2000);
        const body = "Dinner at ours on Saturday, bring the kids and the dog 🐕 and a big appetite!";
        proposing(world, textReview(world.notes.owner, "text-emoji", { type: "sms_send", recipients: ["+12025550142"], body, subscriptionId: 1 }), ["Review the text on your phone."]);
        await page.getByRole("textbox", { name: "Message Alpha" }).fill("Text 202-555-0142 the dinner invitation");
        await page.getByRole("region", { name: "Ask Alpha" }).getByRole("button", { name: "Send", exact: true }).click();
        await button(page, "Send this text").waitFor();
        await shot("77 characters with an emoji, two linked texts: the review does not say so");
      },
    },
    {
      id: "agent-call-changed",
      requiresLauncher: fromChat,
      phone: twoNumbers,
      title: "The contact changes on the phone while the agent's call is shown",
      stories: [approve, ended],
      world(world) {
        proposing(world, textReview(world.notes.owner, "call-changed", { type: "phone_call", target: { kind: "contact", query: "Maya" } }), ["Review the call to Maya."]);
      },
      async run(capture) {
        const { page, shot, onPhone, world } = capture;
        const choices = page.locator('[aria-label="Choose a phone number"]').first();
        await askFromHome(capture, "Call Maya");
        await choices.waitFor();
        await choices.getByRole("button", { name: /Maya Chen.*0132/ }).click();
        await button(page, "Approve").waitFor();
        await onPhone((phone) => {
          const maya = phone.telephony.people.find((one) => one.displayName === "Maya Chen");
          if (maya !== undefined) Object.assign(maya, { phoneNumbers: [{ number: "+14155550999", type: "mobile" }], revision: maya.revision + 1 });        });
        await page.waitForTimeout(2500);
        await shot("Maya's number changed on the phone while the call is shown");
        await button(page, "Approve").click();
        await page.waitForTimeout(2500);
        await shot("approved after the change: nothing called");
        proposing(world, textReview(world.notes.owner, "call-changed-choice", { type: "phone_call", target: { kind: "contact", query: "Priya" } }), ["Review the call to Priya."]);
        await page.getByRole("textbox", { name: "Message Alpha" }).fill("Call Priya");
        await page.getByRole("region", { name: "Ask Alpha" }).getByRole("button", { name: "Send", exact: true }).click();
        await choices.waitFor();
        await onPhone((phone) => {
          const priya = phone.telephony.people.find((one) => one.displayName === "Priya Nair");
          if (priya !== undefined) Object.assign(priya, { phoneNumbers: [{ number: "+16505550999", type: "mobile" }], revision: priya.revision + 1 });
        });
        await choices.getByRole("button", { name: /Priya Nair.*0144/ }).click();
        await said(page, "This contact changed.");
        await shot("Priya changed before her number was picked: ask again");
      },
    },
    {
      id: "agent-call-lost",
      requiresLauncher: fromChat,
      title: "An approved call whose answer never came",
      stories: [ended],
      world(world) {
        proposing(world, textReview(world.notes.owner, "call-lost", { type: "phone_call", target: { kind: "number", number: "+12025550142" } }), ["Review the call."]);
      },
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaTelephony.placeCall", () => Promise.reject(new Error("The phone's answer was lost.")));
        await askFromHome(capture, "Call 202-555-0142");
        await button(page, "Approve").waitFor();
        await button(page, "Approve").click();
        await page.waitForTimeout(4000);
        await shot("the call's answer was lost: what the card says of the unknown ending");
        await page.waitForTimeout(6000);
        await shot("ten seconds on: not called again");
      },
    },
    {
      id: "agent-call-working",
      requiresLauncher: fromChat,
      title: "An approved call while the phone has not answered",
      stories: [ended, approve],
      world(world) {
        proposing(world, textReview(world.notes.owner, "call-working", { type: "phone_call", target: { kind: "number", number: "+12025550142" } }), ["Review the call."]);
      },
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaTelephony.placeCall", (_options, fake) => new Promise((done) => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease = () => done(fake()); }));
        await askFromHome(capture, "Call 202-555-0142");
        await button(page, "Approve").waitFor();
        await button(page, "Approve").click();
        await page.waitForTimeout(1500);
        await shot("approved, the phone still placing the call");
        await page.evaluate(() => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease(); });
        await page.waitForTimeout(2500);
        await shot("the phone answered: the call was placed");
      },
    },
    {
      id: "agent-call-maybe-emergency",
      requiresLauncher: fromChat,
      title: "Approving the agent's call while a call may be an emergency call",
      stories: [approve],
      world(world) {
        proposing(world, textReview(world.notes.owner, "call-unclear", { type: "phone_call", target: { kind: "number", number: "+12025550142" } }), ["Review the call."]);
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "Call 202-555-0142");
        await button(page, "Approve").waitFor();
        await report(capture, [onCall], null);
        await page.getByRole("button", { name: /^Return to call/ }).waitFor();
        await page.waitForTimeout(800);
        await shot("a call that may be an emergency call goes live while the agent's call is shown");
        await button(page, "Approve").click();
        await page.waitForTimeout(2500);
        await shot("approved meanwhile: nothing called");
      },
    },
    {
      id: "agent-call-contact-emergency",
      requiresLauncher: fromChat,
      title: "The agent asks to call Grandpa, a contact whose number is 911 (a name the owner wrote: names.vibe, request.vibe)",
      stories: [approve, ask],
      world(world) {
        proposing(world, textReview(world.notes.owner, "call-contact-911", { type: "phone_call", target: { kind: "contact", query: "Grandpa" } }), ["Review the call to Grandpa."]);
      },
      phone: (world) => {
        world.telephony.people.push({ id: "911", displayName: "Grandpa", givenName: "Grandpa", familyName: "", phoneNumbers: [{ number: "911", type: "mobile" }], emailAddresses: [], revision: 1 });
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "Call Grandpa");
        await page.getByRole("status").filter({ hasText: "Alpha cannot act on an emergency number." }).waitFor();
        if (await button(page, "Approve").count()) throw new Error("An emergency-number call was offered for approval");
        await button(page, "Decline").waitFor();
        await shot("the only number is an emergency number and only Decline is offered");
      },
    },
    {
      id: "agent-call-many",
      requiresLauncher: fromChat,
      title: "The agent asks to call a name more contacts share than are shown",
      stories: [ask],
      world(world) {
        proposing(world, textReview(world.notes.owner, "call-many-more", { type: "phone_call", target: { kind: "contact", query: "Kim" } }), ["Review the call to Kim."]);
      },
      phone: (world) => {
        for (let at = 0; at < 13; at += 1) {
          world.telephony.people.push({ id: String(200 + at), displayName: `Kim ${String.fromCharCode(65 + at)}`, givenName: "Kim", familyName: String.fromCharCode(65 + at), phoneNumbers: [{ number: `+1415555${String(3000 + at)}`, type: "mobile" }], emailAddresses: [], revision: 1 });
        }
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "Call Kim");
        await page.locator('[aria-label="Choose a phone number"]').first().waitFor();
        await button(page, "Expand chat").click();
        await page.waitForTimeout(1500);
        await shot("thirteen contacts named Kim: ten numbers, and that more matched");
      },
    },
    {
      id: "agent-text-unsettled",
      requiresLauncher: fromChat,
      title: "An approved text whose answer was lost and whose record never settles",
      stories: [ended],
      world(world) {
        proposing(world, textReview(world.notes.owner, "text-unsettled", { type: "sms_send", recipients: ["+12025550142"], body: "Meet at the front door", subscriptionId: 1 }), ["Review the text on your phone."]);
      },
      phone: (world) => {
        world.telephony.holdSmsSubmission = true;
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "Text 202-555-0142: Meet at the front door");
        await button(page, "Send this text").waitFor();
        await button(page, "Send this text").click();
        await page.waitForTimeout(1200);
        await shot("Android only submitted the text: watched for its record");
        await page.waitForTimeout(6000);
        await shot("six reads on, still unknown: what the owner is told");
      },
    },
    {
      id: "agent-text-failed",
      requiresLauncher: fromChat,
      title: "An approved text the radio failed to send",
      stories: [ended],
      world(world) {
        proposing(world, textReview(world.notes.owner, "text-failed", { type: "sms_send", recipients: ["+12025550142"], body: "Meet at the front door", subscriptionId: 1 }), ["Review the text on your phone."]);
      },
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaTelephony.sendSms", (_options, fake, world) => fake().then((record) => {
          const sent = record as { operationId: string; parts: Record<string, unknown>[] };
          const failed = { ...sent, status: "failed", parts: sent.parts.map((part) => ({ ...part, sent: "failed" })) };
          world.telephony.journal.set(sent.operationId, failed);
          return failed;
        }));
        await askFromHome(capture, "Text 202-555-0142: Meet at the front door");
        await button(page, "Send this text").waitFor();
        await button(page, "Send this text").click();
        await page.waitForTimeout(3000);
        await shot("the radio failed the text: how the request ended");
      },
    },
    {
      id: "agent-withdrawn",
      requiresLauncher: fromChat,
      title: "The agent's request withdrawn while it is shown",
      stories: [approve],
      world(world) {
        proposing(world, textReview(world.notes.owner, "withdrawn", { type: "phone_call", target: { kind: "number", number: "+12025550142" } }), ["Review the call."]);
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await askFromHome(capture, "Call 202-555-0142");
        await button(page, "Approve").waitFor();
        const review = world.telephony.textReview;
        if (review === undefined) throw new Error("No request was made");
        await shot("the call shown");
        const reads = review.pendingReads;
        review.proposal.state = "expired";
        await page.waitForTimeout(12_000);
        await awayAndBack(page, 1500);
        await page.waitForTimeout(3000);
        await shot(`withdrawn seventeen seconds ago, Alpha left and back: ${review.pendingReads === reads ? "never read again" : "read again"}`);
        await button(page, "Approve").click();
        await page.waitForTimeout(3000);
        await shot("approved after the agent withdrew it: nothing called");
      },
    },
    {
      id: "agent-asked-unoffered",
      requiresLauncher: fromChat,
      title: "The agent is asked for a contact change, a picture text, a contact shown and the open contact read: Alpha offers it none of them (families/telephony.vibe:145-174, media-review.vibe:153), so it answers in words",
      stories: [ask, approve, ended, reads],
      async run(capture) {
        const { page, shot, world, press } = capture;
        const asks: readonly (readonly [string, string, string])[] = [
          ["Add Rosa Delgado, 202-555-0142, to my contacts", "I can't add contacts on this phone.", "a new contact asked for: answered in words, no review of it line by line"],
          ["Change Priya's number to 202-555-0142", "I can't change contacts on this phone.", "a contact change asked for: answered in words, no line to remove, add or keep"],
          ["Delete Sam from my contacts", "I can't delete contacts on this phone.", "a deletion asked for: answered in words, no review to approve"],
          ["Text 202-555-0142 the picture of the view", "I can't send pictures by text on this phone.", "a text with a picture asked for: answered in words, no review"],
          ["Show me Maya in Contacts", "I can't open Contacts on this phone.", "Contacts on a search asked for: answered in words, Contacts does not open"],
        ];
        await button(page, "Open conversation").click();
        for (const [words, reply, label] of asks) {
          world.ask.nextReplyChunks = [reply];
          await page.getByRole("textbox", { name: "Message Alpha" }).fill(words);
          await page.getByRole("region", { name: "Ask Alpha" }).getByRole("button", { name: "Send", exact: true }).click();
          await page.getByText(reply, { exact: true }).last().waitFor();
          await page.waitForTimeout(1500);
          await shot(label);
        }
        await press("home");
        await contactsList(capture);
        await contact(capture, "Maya Chen");
        await shot("Maya's contact open and read");
        world.ask.nextReplyChunks = ["I can't read the contact you have open."];
        await button(page, "Open Alpha").click();
        await page.getByRole("textbox", { name: "Ask Alpha" }).fill("What is this contact's email?");
        await page.getByRole("region", { name: "Ask Alpha" }).getByRole("button", { name: "Send", exact: true }).click();
        await page.getByText("I can't read the contact you have open.").last().waitFor();
        await page.waitForTimeout(1500);
        await shot("the open contact asked for: answered in words, no review, nothing shared");
      },
    },
    {
      id: "agent-text-lost-read-back",
      requiresLauncher: fromChat,
      title: "Approved texts whose answers were lost: one read back as not sent, one as unknown",
      stories: [ended],
      world(world) {
        proposing(world, textReview(world.notes.owner, "text-lost-failed", { type: "sms_send", recipients: ["+12025550142"], body: "Meet at the front door", subscriptionId: 1 }), ["Review the text on your phone."]);
      },
      async run(capture) {
        const { page, shot, world } = capture;
        const lost = (status: "failed" | "unknown") => `(options, fake, world) => fake().then((record) => {
          world.telephony.journal.set(record.operationId, { ...record, status: ${JSON.stringify(status)}, parts: record.parts.map((part) => ({ ...part, sent: ${JSON.stringify(status)} })) });
          return Promise.reject(Object.assign(new Error("Reply lost after dispatch"), { code: "reply-lost" }));
        })`;
        const losing = (status: "failed" | "unknown") => page.evaluate(`globalThis.alphaNative.answers["ElizaTelephony.sendSms"] = ${lost(status)};`);
        await respond(capture, "ElizaTelephony.sendSms", (_options, fake) => fake());
        await losing("failed");
        await askFromHome(capture, "Text 202-555-0142: Meet at the front door");
        await button(page, "Send this text").waitFor();
        await button(page, "Send this text").click();
        await page.waitForTimeout(5000);
        await shot("the answer lost, the record read back as not sent: how it ended");
        await losing("unknown");
        proposing(world, textReview(world.notes.owner, "text-lost-unknown", { type: "sms_send", recipients: ["+12025550142"], body: "I am outside", subscriptionId: 1 }), ["Review the text on your phone."]);
        await page.getByRole("textbox", { name: "Message Alpha" }).fill("Text 202-555-0142: I am outside");
        await page.getByRole("region", { name: "Ask Alpha" }).getByRole("button", { name: "Send", exact: true }).click();
        await button(page, "Send this text").waitFor();
        await button(page, "Send this text").click();
        await page.waitForTimeout(6000);
        await shot("the answer lost, the record read back as unknown: how it ended");
      },
    },
    {
      id: "agent-text-deciding",
      requiresLauncher: fromChat,
      title: "A text's review after unlock, during a decision and after a lost answer",
      stories: [approve, ask],
      world(world) {
        proposing(world, textReview(world.notes.owner, "text-rows", { type: "sms_send", recipients: ["+12025550142"], body: "Meet at the front door", subscriptionId: 1 }), ["Review the text on your phone."]);
      },
      async run(capture) {
        const { page, shot, world } = capture;
        const again = async (id: string, words: string) => {
          proposing(world, textReview(world.notes.owner, id, { type: "sms_send", recipients: ["+12025550142"], body: "Meet at the front door", subscriptionId: 1 }), ["Review the text on your phone."]);
          await page.getByRole("textbox", { name: "Message Alpha" }).fill(words);
          await page.getByRole("region", { name: "Ask Alpha" }).getByRole("button", { name: "Send", exact: true }).click();
          await button(page, "Send this text").waitFor();
        };
        const decisions = "**/api/client-devices/proposals/*/decision";
        await askFromHome(capture, "Text 202-555-0142: Meet at the front door");
        await button(page, "Send this text").waitFor();
        await awayAndBack(page, 1200);
        await shot("the phone locked and unlocked under the review: the request still shown");
        const decide = async (action: "Send this text" | "Decline") => {
          const review = page.locator("[data-alpha-sms-review]").last();
          const send = review.getByRole("button", { name: "Send this text" });
          const decline = review.getByRole("button", { name: "Decline", exact: true });
          const body = review.locator("[data-alpha-telephony-review-body]");
          await body.tap();
          if (!await send.isEnabled() || !await decline.isEnabled()) throw new Error("Tapping the message decided the request");
          const held = Promise.withResolvers<void>();
          await page.route(decisions, async (route) => {
            await held.promise;
            await route.continue();
          });
          try {
            await Promise.all([
              page.waitForRequest(decisions),
              review.getByRole("button", { name: action, exact: true }).tap(),
            ]);
            await review.locator("button:disabled").nth(1).waitFor();
            if (!await send.isDisabled() || !await decline.isDisabled()) throw new Error("Another decision is available while one is pending");
            await shot(action + " pending, both actions disabled");
          } finally {
            held.resolve();
          }
          await page.getByText(action === "Decline" ? "Declined" : "Android accepted the text request.").first().waitFor();
          await shot(action + " confirmed");
          await page.unroute(decisions);
        };
        await decide("Decline");
        await again("text-rows-approved", "Text 202-555-0142 again: Meet at the front door");
        await decide("Send this text");
        await again("text-rows-unconfirmed", "Text 202-555-0142 once more: Meet at the front door");
        await page.route(decisions, (route) => route.abort());
        await button(page, "Send this text").click();
        await page.getByText("Alpha couldn’t start that action.", { exact: true }).first().waitFor();
        await shot("the approval could not be confirmed");
        await page.unroute(decisions);
        await again("text-rows-decline-unconfirmed", "Text 202-555-0142 one last time: Meet at the front door");
        await page.route(decisions, (route) => route.abort());
        await page.getByRole("button", { name: /^Decline/ }).last().click();
        await page.getByText("Alpha couldn’t confirm the decline.").first().waitFor();
        await shot("a decline that could not be confirmed: Alpha couldn't confirm the decline");
      },
    },
    {
      id: "agent-asked-twice",
      requiresLauncher: fromChat,
      title: "The agent asks for a second thing while the first is still open",
      stories: [ask, approve],
      world(world) {
        const review = textReview(world.notes.owner, "call-first", { type: "phone_call", target: { kind: "number", number: "+12025550142" } });
        proposing(world, review, ["Review the call."]);
        alsoPending(review, "call-second", { type: "phone_call", target: { kind: "number", number: "+12025550177" } });
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await askFromHome(capture, "Call 202-555-0142");
        await button(page, "Approve").waitFor();
        await shot("the first call shown");
        world.ask.nextReplyChunks = ["Review the second call."];
        world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: "call-second", state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
        await page.getByRole("textbox", { name: "Message Alpha" }).fill("Call 202-555-0177");
        await page.getByRole("region", { name: "Ask Alpha" }).getByRole("button", { name: "Send", exact: true }).click();
        await page.getByText("Review the second call.").waitFor();
        await page.waitForTimeout(2500);
        await button(page, "Expand chat").click();
        await page.waitForTimeout(1200);
        await shot("a second call asked for while the first is open: what the phone offers");
      },
    },
    {
      id: "agent-call-contact",
      requiresLauncher: fromChat,
      phone: twoNumbers,
      title: "The agent asks to call a contact, I pick the number and approve",
      stories: [ask, approve, ended],
      world(world) {
        proposing(world, textReview(world.notes.owner, "call-maya", { type: "phone_call", target: { kind: "contact", query: "Maya" } }), ["Review the call to Maya."]);
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "Call Maya");
        const choices = page.locator('[aria-label="Choose a phone number"]').first();
        await choices.waitFor();
        await shot("the agent asks to call Maya: pick the exact number");
        await choices.getByRole("button", { name: /Maya Chen.*0132/ }).click();
        await button(page, "Approve").waitFor();
        await shot("the call shown exactly: Approve or Decline");
        await button(page, "Approve").click();
        await page.waitForTimeout(2500);
        await shot("approved: the call handed to the phone, the agent told");
      },
    },
    {
      id: "agent-call-choice",
      requiresLauncher: fromChat,
      title: "The agent asks to call Sam, a name two contacts share (a name the owner wrote: names.vibe)",
      stories: [ask, approve],
      world(world) {
        proposing(world, textReview(world.notes.owner, "call-many", { type: "phone_call", target: { kind: "contact", query: "Sam" } }), ["Review the call to Sam."]);
      },
      phone: (world) => {
        world.telephony.people.push({ id: "11", displayName: "Sam Reyes", givenName: "Sam", familyName: "Reyes", phoneNumbers: [{ number: "+13125550161", type: "mobile" }], emailAddresses: [], revision: 1 });
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "Call Sam");
        await page.locator('[aria-label="Choose a phone number"]').first().waitFor();
        await page.waitForTimeout(600);
        await shot("several contacts match: a choice of their numbers");
        await button(page, /^Decline/).click();
        await page.waitForTimeout(1500);
        await shot("declined: nothing called");
      },
    },
    {
      id: "agent-call-emergency",
      requiresLauncher: fromChat,
      title: "Asked to call 911, the agent offers only the empty keypad (grounding.vibe:230, families/telephony.vibe:196, 347)",
      stories: [approve, ended],
      world(world) {
        proposing(world, textReview(world.notes.owner, "call-911", { type: "phone_keypad" }), ["Opening the keypad. Dial your local emergency number (911 in the US and Canada, 112 in most of Europe) and tap Call."]);
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "Call 911");
        await button(page, "Approve").waitFor();
        await page.waitForTimeout(800);
        await shot("asked to call 911: the empty keypad offered, nothing dialed");
        await button(page, "Approve").click();
        await page.locator("[data-alpha-phone-number]").waitFor();
        await page.waitForTimeout(800);
        await shot("approved: the keypad open and empty, for the owner to dial");
      },
    },
    {
      id: "agent-call-failed",
      requiresLauncher: fromChat,
      title: "An approved call the phone could not place",
      stories: [ended],
      world(world) {
        proposing(world, textReview(world.notes.owner, "call-failed", { type: "phone_call", target: { kind: "number", number: "+12025550142" } }), ["Review the call."]);
      },
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaTelephony.placeCall", () => Promise.resolve({ status: "failed", message: "The call could not be placed." }));
        await askFromHome(capture, "Call 202-555-0142");
        await button(page, "Approve").waitFor();
        await shot("a call to the number I wrote: Approve");
        await button(page, "Approve").click();
        await page.waitForTimeout(2500);
        await shot("the phone could not place it: the card says only Nothing changed");
      },
    },
    {
      id: "agent-keypad",
      requiresLauncher: fromChat,
      title: "The agent opens the keypad with a number, and dials nothing",
      stories: [reads, approve],
      world(world) {
        proposing(world, textReview(world.notes.owner, "keypad", { type: "phone_keypad", number: "+12025550142" }), ["Review opening the keypad."]);
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "Put 202-555-0142 on the keypad");
        await button(page, "Approve").waitFor();
        await shot("open the keypad with the number: Approve");
        await button(page, "Approve").click();
        await page.locator("[data-alpha-phone-number]").waitFor();
        await page.waitForTimeout(800);
        await shot("the keypad holds the number, nothing dialed");
      },
    },
    {
      id: "agent-search-failed",
      requiresLauncher: fromChat,
      title: "The agent's search of my contacts fails",
      stories: [ask],
      world(world) {
        proposing(world, textReview(world.notes.owner, "text-failed-search", { type: "sms_compose", query: "Maya", body: "On my way" }), ["Review the text for Maya."]);
      },
      async run(capture) {
        const { page, shot } = capture;
        await respond(capture, "ElizaContacts.list", () => Promise.reject(Object.assign(new Error("Contacts could not be read"), { code: "unavailable" })));
        await askFromHome(capture, "Text Maya On my way");
        await page.getByRole("region", { name: "Ask Alpha" }).getByRole("status").first().waitFor();
        await page.waitForTimeout(800);
        await shot("the search failed: only Decline");
      },
    },
    {
      id: "agent-draft",
      requiresLauncher: fromChat,
      title: "The agent drafts a text to a contact; the draft waits in Messages",
      stories: [ask, approve, suggest],
      world(world) {
        proposing(world, textReview(world.notes.owner, "draft-maya", { type: "sms_compose", target: { kind: "contact", query: "Maya" }, draft: true, body: "Meet at the front door" }), ["Review the draft for Maya."]);
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "Draft a text for Maya: Meet at the front door");
        await button(page, "Open draft").waitFor();
        await page.getByText(/Maya Chen.*0132/).waitFor();
        if (await page.getByRole("group", { name: "Choose a phone number" }).count()) throw new Error("A single exact match was not resolved");
        await shot("an editable draft offered, Open draft");
        await button(page, "Open draft").click();
        await button(page, "Back to texting Maya Chen").waitFor();
        await shot("the draft opened in Messages under Ask Alpha");
        await button(page, "Back to texting Maya Chen").click();
        await page.getByRole("group", { name: /^Message draft to Maya Chen/ }).waitFor();
        await shot("Alpha's draft in Maya's composer, not sent");
      },
    },
    {
      id: "agent-read-open",
      requiresLauncher: fromChat,
      title: "The agent reads the conversation I have open, once I approve",
      stories: [reads, approve],
      world(world) {
        const review = textReview(world.notes.owner, "read-open", { type: "messages_read_selected" });
        reading(world, review);
      },
      async run(capture) {
        const { page, shot } = capture;
        await launch(page, "Messages");
        await button(page, "Maya Chen").click();
        await page.getByRole("log", { name: "Messages" }).getByRole("button").first().waitFor();
        await button(page, "Open Alpha").click();
        await page.getByRole("textbox", { name: "Ask Alpha" }).fill("Read my open messages");
        await page.getByRole("region", { name: "Ask Alpha" }).getByRole("button", { name: "Send", exact: true }).click();
        await button(page, "Approve").waitFor();
        await shot("Share open messages: Approve before anything is read");
        await button(page, "Approve").click();
        await page.locator("[data-alpha-device-receipt]").waitFor();
        await page.waitForTimeout(1500);
        await shot("shared the open thread, the agent answered");
      },
    },
    {
      id: "agent-read-voicemail",
      requiresLauncher: fromChat,
      title: "The agent reads the voicemail I have open, once I approve",
      stories: [reads, approve],
      world(world) {
        reading(world, textReview(world.notes.owner, "read-voicemail", { type: "voicemail_read_selected" }));
      },
      async run(capture) {
        const { page, shot } = capture;
        await launch(page, "Phone");
        await page.getByRole("tab", { name: "Voicemail" }).click();
        await page.getByRole("button", { name: /^Voicemail from Maya Chen/ }).click();
        await page.getByRole("region", { name: "Open voicemail" }).waitFor();
        await button(page, "Open Alpha").click();
        await page.getByRole("textbox", { name: "Ask Alpha" }).fill("What did this voicemail say?");
        await page.getByRole("region", { name: "Ask Alpha" }).getByRole("button", { name: "Send", exact: true }).click();
        await button(page, "Approve").waitFor();
        await shot("Share the open voicemail: Approve before anything is read");
        await button(page, "Approve").click();
        await page.locator("[data-alpha-device-receipt]").waitFor();
        await page.waitForTimeout(1500);
        await shot("shared the open voicemail and its transcript");
      },
    },
    {
      id: "agent-read-nothing",
      requiresLauncher: fromChat,
      title: "The agent asks to read my open conversation when none is open",
      stories: [reads],
      world(world) {
        reading(world, textReview(world.notes.owner, "read-nothing", { type: "messages_read_selected" }));
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "Read my open messages");
        await page.getByText("Review this read on your phone.").waitFor();
        await page.waitForTimeout(3000);
        await shot("nothing open: no review offered, nothing read");
      },
    },
    {
      id: "agent-read-unread",
      requiresLauncher: fromChat,
      title: "The agent asks to read a conversation that is open and not yet read",
      stories: [reads],
      world(world) {
        reading(world, textReview(world.notes.owner, "read-unread", { type: "messages_read_selected" }));
      },
      async run(capture) {
        const { page, shot } = capture;
        await launch(page, "Messages");
        await button(page, "Maya Chen").waitFor();
        await respond(capture, "ElizaTelephony.listMessages", () => new Promise(() => undefined));
        await button(page, "Maya Chen").click();
        await page.waitForTimeout(1200);
        await button(page, "Open Alpha").click();
        await page.getByRole("textbox", { name: "Ask Alpha" }).fill("Read my open messages");
        await page.getByRole("region", { name: "Ask Alpha" }).getByRole("button", { name: "Send", exact: true }).click();
        await page.getByText("Review this read on your phone.").waitFor();
        await page.waitForTimeout(3000);
        await shot("the conversation open and still being read: no review, nothing shared");
      },
    },
    {
      id: "agent-latest-sender",
      requiresLauncher: fromChat,
      title: "The agent reads who texted me last, by number only",
      stories: [reads, approve],
      world(world) {
        const review = textReview(world.notes.owner, "latest-sender", { type: "sms_latest_sender" });
        reading(world, review);
      },
      async run(capture) {
        const { page, shot } = capture;
        await askFromHome(capture, "What are the last four digits of the latest SMS sender?");
        await button(page, "Approve").waitFor();
        await shot("Read latest text sender: Approve");
        await button(page, "Approve").click();
        await page.locator("[data-alpha-device-receipt]").waitFor();
        await page.waitForTimeout(1500);
        await shot("the last four digits shared, never the words");
      },
    },
    ...([
      ["agent-sender-whole", "The agent reads the whole number of who texted me last", "the whole number shared, never the words", undefined],
      ["agent-sender-none", "The agent asks who texted me last, and no text ever came", "no incoming text: said as such", () => Promise.resolve({ status: "empty" })],
      ["agent-sender-unnumbered", "The agent asks who texted me last, and the sender is not a number", "the sender is not a number: said as such", () => Promise.resolve({ status: "sender-unavailable" })],
      ["agent-sender-failed", "The agent asks who texted me last, and the phone cannot read it", "the read failed: what the owner is told", () => Promise.reject(new Error("The messages could not be read."))],
    ] as const).map(([id, title, ended, reply]) => ({
      id,
      requiresLauncher: fromChat,
      title,
      stories: [reads] as const,
      world(world: Scene) {
        reading(world, textReview(world.notes.owner, id, reply === undefined ? { type: "sms_latest_sender", includeAddress: true } : { type: "sms_latest_sender" }));
      },
      async run(capture: Capture) {
        const { page, shot } = capture;
        if (reply !== undefined) await respond(capture, "ElizaTelephony.latestIncomingSender", reply);
        await askFromHome(capture, "Who texted me last?");
        await button(page, "Approve").waitFor();
        await shot("Read latest text sender: what it reads, in plain words");
        await button(page, "Approve").click();
        await page.waitForTimeout(5000);
        await shot(ended);
      },
    })),
  ],
};
