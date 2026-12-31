// @vitest-environment happy-dom
// spec/app/inbox/drafts.md, "Story: Write a message"; spec/app/inbox/sending.md, "Story: Send a draft I reviewed"; spec/app/assistant/index.md, "Story: Ask Alpha something"
import { readTurnContext } from "@elizaos/agent";
import { Effect } from "effect";
import { act } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as Inbox } from "../gen/app__inbox.effect.vibe";
import { Machine as Drafts } from "../gen/app__inbox__drafts.effect.vibe";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import * as Prefs from "../gen/app__settings__preferences.effect.vibe";
import { Machine as Shell, showing } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { Mail } from "../src/inbox/gmail.vibe";
import { Letters, begin } from "../src/inbox/composer.vibe";
import { emailDraftIn } from "../src/inbox/handoff.vibe";
import type { Alpha } from "../src/runtime/area.tsx";
import { untimed } from "../src/runtime/reactor.vibe";
import { button, closeAll, drawn, fill, later, only, open, press, typeInto, underAct, until } from "./alpha.tsx";
import { scene, type Scene } from "./fakes/scene.ts";
import { textReview } from "./fakes/text-review.ts";
import * as From from "../src/runtime/senders.auth.vibe";

underAct();
afterEach(closeAll);

const mounts = only("home", "view:Inbox", "view:Settings", "assistant", "notice");

interface DraftFixture {
  readonly to: readonly string[];
  readonly contacts?: readonly string[];
  readonly subject: string;
  readonly body: string;
}

function composeActionResult(requestMessageId: string, draft: DraftFixture) {
  return {
    action: "INBOX_COMPOSE_EMAIL",
    data: {
      actionName: "INBOX_COMPOSE_EMAIL",
      values: {
        mode: "local-compose",
        targetId: "inbox",
        emailDraft: {
          version: 1,
          requestMessageId,
          to: [...draft.to],
          ...(draft.contacts === undefined ? {} : { contacts: [...draft.contacts] }),
          subject: draft.subject,
          body: draft.body,
        },
      },
    },
  };
}

async function askForEmailDraft(world: Scene, askFirst: boolean, prompt: string, replyText: string, draft: DraftFixture, before?: (alpha: Alpha) => Promise<unknown>) {
  world.ask.nextReplyChunks = [replyText];
  world.ask.nextActions = () => [composeActionResult("m1u", draft)];
  const { alpha, close } = await open(world, mounts);
  const chat = assistant.runtime(alpha);
  await until(alpha, chat, Composer, (state) => state.slot === "Open");
  await until(alpha, chat, Conversation, (state) => state.ready);
  await until(alpha, alpha.runtime, Prefs.Machine, (state) => state.document.read.status === "Loaded");
  const currentPrefs = await alpha.runtime.runPromise(Effect.flatMap(Prefs.Machine, (prefs) => prefs.get()));
  if (currentPrefs.askFirst !== askFirst) {
    await alpha.runtime.runPromise(Effect.flatMap(Prefs.Machine, (prefs) =>
      prefs.send({ type: "setAskFirst", askFirst, at: untimed }, From.owner)));
  }
  if (world.signedIn) {
    await until(alpha, alpha.runtime, Inbox, (state) => state.accounts.status === "Loaded" || state.accounts.status === "Failed");
  }
  await drawn(() => vi.waitFor(() => expect(document.querySelector("textarea[aria-label='Message Alpha']")).not.toBeNull()));
  await before?.(alpha);
  act(() => {
    const box = document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']");
    if (!box) throw new Error("no composer");
    typeInto(box, prompt);
  });
  await press("Send");
  return { alpha, chat, close };
}

/** Hold a blank draft open in Inbox with its discard question showing, so a handed draft cannot set it aside and its card waits on the owner. */
async function holdADraftOpen(alpha: Alpha) {
  const account = (await alpha.runtime.runPromise(Effect.flatMap(Inbox, (machine) => machine.get()))).selected.account;
  expect(await alpha.runtime.runPromise(begin({ kind: "Fresh", account }))).toBe(true);
  await alpha.runtime.runPromise(Effect.flatMap(Drafts, (machine) => machine.send({ type: "askDiscard" }, From.owner)));
}

async function expectNoDraftOrSend(alpha: Alpha, world: Scene) {
  const draftState = await alpha.runtime.runPromise(Effect.flatMap(Drafts, (machine) => machine.get()));
  expect(draftState.open).toBe(false);
  expect(world.inbox.changes).toEqual([]);
}

async function reopenSheet(world: Scene) {
  const reopened = await open(world, mounts);
  const reopenedChat = assistant.runtime(reopened.alpha);
  await until(reopened.alpha, reopenedChat, Composer, (state) => state.slot === "Open");
  await until(reopened.alpha, reopenedChat, Conversation, (state) => state.ready);
  await reopened.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "raise", detent: "Sheet" })));
  return reopened.alpha;
}

describe("emailDraftIn payload validation", () => {
  it("accepts wrapped and direct local-compose payloads bound to the turn and rejects invalid ones", () => {
    const wrapped = emailDraftIn([
      composeActionResult("M1U", { to: ["alice@example.com", "Alice@Example.com", "bob@example.com"], subject: "Hello", body: "See you at noon." }),
    ], "m1u");
    expect(wrapped).toEqual({
      version: 1,
      requestMessageId: "m1u",
      to: ["alice@example.com", "bob@example.com"],
      subject: "Hello",
      body: "See you at noon.",
    });

    const direct = emailDraftIn([
      {
        action: "INBOX_COMPOSE_EMAIL",
        data: {
          mode: "local-compose",
          targetId: "inbox",
          emailDraft: { version: 1, requestMessageId: "m2u", to: ["carol@example.com"], subject: "", body: "Ping" },
        },
      },
    ], "m2u");
    expect(direct?.to).toEqual(["carol@example.com"]);
    expect(direct?.subject).toBe("");

    for (const address of ["alice@localhost", "a,b@example.com"]) {
      expect(emailDraftIn([composeActionResult("m1u", { to: [address], subject: "", body: "Hi" })], "m1u")).toBeUndefined();
    }
    expect(emailDraftIn([composeActionResult("m9u", { to: ["a@b.co"], subject: "S", body: "B" })], "m1u")).toBeUndefined();
    expect(emailDraftIn([composeActionResult("m1u", { to: ["a@b.co"], subject: "Bad\r\nBcc: x@y.co", body: "B" })], "m1u")).toBeUndefined();
    expect(emailDraftIn([composeActionResult("m1u", { to: ["a@b.co\n"], subject: "Ok", body: "B" })], "m1u")).toBeUndefined();
    expect(emailDraftIn([
      composeActionResult("m1u", { to: ["a@b.co"], subject: "One", body: "First" }),
      composeActionResult("m1u", { to: ["c@d.co"], subject: "Two", body: "Second" }),
    ], "m1u")).toBeUndefined();
  });
});

async function readOpenedDraft(alpha: Alpha) {
  await until(alpha, alpha.runtime, Drafts, (state) => state.open && state.stored && !state.pending);
  // spec/app/shell/index.md, "Opening an app shows it on top, with Ask Alpha where it was unless the full screen would hide the app"
  await until(alpha, alpha.runtime, Shell, (state) => showing(state, "Inbox") && state.assistant !== "Full");
  const draftState = await alpha.runtime.runPromise(Effect.flatMap(Drafts, (machine) => machine.get()));
  const words = await alpha.runtime.runPromise(Effect.map(Letters, (letters) => letters.words(draftState.letter.id)));
  return { draftState, words };
}

describe("Ask Alpha inline email draft card", () => {
  it.each([
    { label: "approvals ON", askFirst: true },
    { label: "approvals OFF", askFirst: false },
  ])("opens the handed draft in Inbox's composer at once with $label, prefilled, and never sends (spec/app/inbox/drafts.md, \"A new message, a reply, a reply to all or a forward begins as [one draft](./letter.md) says; a reply to a message with no usable address is refused and the owner told\")", async ({ askFirst }) => {
    const world = scene();
    const { alpha } = await askForEmailDraft(
      world,
      askFirst,
      "Email alice@example.com and bob@example.com about Project sync",
      "I drafted an email to Alice and Bob for you to review.",
      { to: ["alice@example.com", "bob@example.com"], subject: "Project sync", body: "Hi both,\n\nAre we still on for 3 PM?" },
    );

    const { draftState, words } = await readOpenedDraft(alpha);
    expect([draftState.open, draftState.letter.recipients, draftState.letter.invalid]).toEqual([true, 2, 0]);
    expect({ to: words.to, subject: words.subject, text: words.text }).toEqual({
      to: ["alice@example.com", "bob@example.com"], subject: "Project sync", text: "Hi both,\n\nAre we still on for 3 PM?",
    });
    expect(world.inbox.changes).toEqual([]);
  });

  it("opens a new email holding only the address the owner gave, with no subject or text (spec/app/inbox/drafts.md, \"A new message, a reply, a reply to all or a forward begins as [one draft](./letter.md) says; a reply to a message with no usable address is refused and the owner told\")", async () => {
    const world = scene();
    const { alpha } = await askForEmailDraft(world, false, "Create a new email to lena@ruiz.example", "A new email is open for you.", { to: ["lena@ruiz.example"], subject: "", body: "" });
    const { words } = await readOpenedDraft(alpha);
    expect({ to: words.to, subject: words.subject, text: words.text }).toEqual({ to: ["lena@ruiz.example"], subject: "", text: "" });
    expect(world.inbox.changes).toEqual([]);
  });

  it('Changes a new draft’s title, exact text and rewritten text through Inbox without sending (spec/app/inbox/drafts.md, "Story: Write a message"; spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner\'s own tap and typing reach, and a consequential one only after its review or as the answer the owner\'s words chose to the question in front")', async () => {
    const world = { ...scene(), phone: true, image: true };
    const sender = world.inbox.google?.email;
    if (!sender) throw new Error("Missing Inbox sender fixture");
    const address = "shawmakesmagic@gmail.com";
    const title = "test input";
    const body = "Hey this is a test email";
    const rewritten = "Hello, I am sending this test email to confirm delivery.";
    const ownerSubject = "Delivery test";
    const ownerUpdate = "Please ignore this test message.";
    const steps = [
      { request: 'Edit the email title to be "test input"', label: "Subject", value: title, subject: title, text: "", approval: false },
      { request: 'Draft email text "Hey this is a test email"', label: "Message", value: body, subject: title, text: body, approval: false },
      { request: "Can you rewrite the email draft to be more professional", label: "Message", value: rewritten, subject: title, text: rewritten, approval: true },
      { request: "Suggest a second recipient", label: "To", value: "second@example.test", subject: ownerSubject, text: rewritten, approval: true, stale: { label: "Subject", value: ownerSubject } },
      { request: "Can you rewrite the email draft to be more professional", label: "Message", value: "This message is a test.", subject: ownerSubject, text: ownerUpdate, approval: true, stale: { label: "Message", value: ownerUpdate } },
    ].map((step, index) => ({
      ...step,
      review: textReview(world.notes.owner, `fill-inbox-${index}`, { type: "screen_fill", label: step.label, value: step.value }),
    }));
    const originalReview = steps[0]?.review;
    if (originalReview === undefined) throw new Error("Missing Inbox edit fixture");
    world.telephony.textReview = originalReview;
    const { alpha, chat } = await askForEmailDraft(world, false, `Create a new email to ${address}`, "I am opening the new draft.", { to: [address], subject: "", body: "" });
    // spec/app/shell/index.md, "Opening an app shows it on top, with Ask Alpha where it was unless the full screen would hide the app"
    await until(alpha, alpha.runtime, Shell, (state) => showing(state, "Inbox") && state.assistant !== "Full");
    const currentDraft = () => alpha.runtime.runPromise(Effect.flatMap(Drafts, (machine) => machine.get()));
    const draftId = (await currentDraft()).letter.id;
    expect(draftId).toBeGreaterThan(0);
    world.ask.metadata = [];

    for (const step of steps) {
      world.telephony.textReview = step.review;
      world.ask.nextReplyChunks = [step.approval ? "Review the suggested wording." : "I am updating your draft."];
      world.ask.nextActions = () => {
        step.review.proposal.payload.requestMessageId = step.approval ? undefined : `m${world.ask.said.length}u`;
        return [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: step.review.proposal.id, state: "pending",
          executed: false, ...(step.approval ? { approvalRequired: true, awaitingUserInput: true }
            : { approvalRequired: false, awaitingDeviceExecution: true, directRequest: true }) } }];
      };
      await drawn(() => alpha.runtime.runPromise(Effect.exit(Shell.use((shell) => shell.send({ type: "raise", detent: "Sheet" })))));
      await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Sheet");
      await vi.waitFor(async () => {
        const state = await chat.runPromise(Composer.use((machine) => machine.get()));
        expect({ slot: state.slot, away: state.away }, `Ask Alpha is ready for ${step.request}`).toEqual({ slot: "Open", away: "Free" });
      }, { timeout: 10_000 });
      await fill("Message Alpha", step.request);
      await press("Send");
      if (step.approval) {
        await vi.waitFor(() => expect(document.body.textContent).toContain(step.value), { timeout: 10_000 });
        const words = await alpha.runtime.runPromise(Effect.map(Letters, (letters) => letters.words(draftId)));
        expect({ text: words.text, decisions: step.review.decisions, claims: step.review.claims }).toEqual({ text: step.stale ? rewritten : body, decisions: [], claims: [] });
        if (step.stale) {
          const revision = (await currentDraft()).letter.revision;
          await fill(step.stale.label, step.stale.value);
          await vi.waitFor(async () => {
            const draft = await currentDraft();
            expect(draft.letter.revision).toBeGreaterThan(revision);
            expect(document.querySelector("[data-alpha-draft-revision]")?.getAttribute("data-alpha-draft-revision")).toBe(String(draft.letter.revision));
          }, { timeout: 10_000 });
        }
        await press("Approve");
      }
      if (step.stale) {
        await vi.waitFor(() => {
          expect(button("Approve")).toBeUndefined();
          expect(document.body.textContent).toContain("That review expired");
        }, { timeout: 10_000 });
        expect({ decisions: step.review.decisions, claims: step.review.claims, receipts: step.review.receipts }).toEqual({ decisions: [], claims: [], receipts: [] });
      } else {
        await vi.waitFor(() => {
          expect(step.review.claims, `The phone should claim ${step.label} from the completed reply`).toContain(step.review.proposal.id);
          const control = document.querySelector<HTMLInputElement | HTMLTextAreaElement>(`[aria-label="${step.label}"]`);
          expect(control?.value, `The phone should type in ${step.label} after claiming the screen step`).toBe(step.value);
        }, { timeout: 10_000 });
        await later(alpha, 150);
        await vi.waitFor(() => expect(step.review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: step.review.proposal.id })]), { timeout: 10_000 });
      }
      await vi.waitFor(async () => {
        const state = await chat.runPromise(Conversation.use((machine) => machine.get()));
        expect(state.turn.reply, `The reply completes after filling ${step.label}`).toBe("Complete");
      }, { timeout: 10_000 });
      const words = await alpha.runtime.runPromise(Effect.map(Letters, (letters) => letters.words(draftId)));
      expect({ id: (await currentDraft()).letter.id, to: words.to, pendingTo: words.pending?.to ?? "", subject: words.subject, text: words.text }).toEqual({
        id: draftId, to: [address], pendingTo: "", subject: step.subject, text: step.text,
      });
      expect(document.body.textContent).toContain(`From ${sender}`);
      expect(button(`Remove ${address}`)?.disabled).toBe(false);
      await drawn(() => alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "goBack" }))));
      await vi.waitFor(async () => {
        const state = await alpha.runtime.runPromise(Shell.use((shell) => shell.get()));
        expect({ inbox: showing(state, "Inbox"), assistant: state.assistant }, `The edited draft remains open after filling ${step.label}`).toEqual({ inbox: true, assistant: "Bar" });
      }, { timeout: 10_000 });
    }

    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    expect(world.ask.metadata).toHaveLength(steps.length);
    for (const metadata of world.ask.metadata) {
      const { screen } = readTurnContext({ content: { metadata } });
      expect(screen?.view).toBe("inbox");
      expect(screen?.controls.filter(({ label }) => ["To", "Subject", "Message"].includes(label))).toEqual([
        { role: "field", label: "To", consequence: "outward" }, { role: "field", label: "Subject" }, { role: "field", label: "Message" },
      ]);
      const description = JSON.stringify(screen);
      for (const privateText of [sender, address, title, body, rewritten, ownerSubject, ownerUpdate]) expect(description).not.toContain(privateText);
    }
    // spec/app/inbox/adding.md, "Story: Add files and people to my draft"
    await press("Attach file");
    await drawn(() => {
      const picker = document.querySelector("input[type=file]");
      if (!(picker instanceof HTMLInputElement)) throw new Error("Missing attachment picker");
      Object.defineProperty(picker, "files", { value: [new File(["Private"], "plans.txt", { type: "text/plain" })] });
      picker.dispatchEvent(new Event("change"));
    });
    await until(alpha, alpha.runtime, Drafts, (state) => state.letter.attachments === 1);
    await drawn(() => alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "raise", detent: "Sheet" }))));
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Sheet");
    world.ask.nextReplyChunks = ["You can edit the draft in Inbox."];
    world.ask.nextActions = () => [];
    await fill("Message Alpha", "How do I change my draft?");
    await press("Send");
    await vi.waitFor(() => expect(world.ask.metadata).toHaveLength(steps.length + 1));
    const { screen } = readTurnContext({ content: { metadata: world.ask.metadata.at(-1) } });
    expect(screen?.view).toBe("inbox");
    expect(screen?.controls.filter(({ role, disabled }) => role === "field" && !disabled)).toEqual([]);
    expect(JSON.stringify(screen)).not.toContain("plans.txt");
    expect(world.inbox.changes).toEqual([]);
  }, 180_000);

  it.each([
    { label: "one exact address", emails: ["maya@example.test"], to: ["maya@example.test"] },
    { label: "no saved address", emails: [], to: [] },
    { label: "two saved addresses", emails: ["maya@example.test", "maya@work.test"], to: [] },
    { label: "a partial name", emails: ["maya@example.test"], to: [], name: "Maya" },
    { label: "ambiguous exact names", emails: ["maya@example.test"], to: [], duplicate: true },
    { label: "Contacts denied", emails: ["maya@example.test"], to: [], permission: false },
  ])("fills the named email recipient only with one exact permitted match, for $label (spec/app/inbox/drafts.md, \"A new message, a reply, a reply to all or a forward begins as [one draft](./letter.md) says; a reply to a message with no usable address is refused and the owner told\")", async ({ emails, to, name, duplicate, permission }) => {
    const world = { ...scene(), phone: true, image: true };
    world.telephony.contacts = permission ?? true;
    const maya = world.telephony.people[0];
    if (!maya) throw new Error("Missing Android contact fixture");
    maya.emailAddresses = emails.map((address) => ({ address, type: "home" }));
    if (duplicate) world.telephony.people.push({ ...maya, id: "42", emailAddresses: [] });
    const contact = name ?? maya.displayName;
    const { alpha } = await askForEmailDraft(world, false, `Create a new email to my contact ${contact}`, "A new email is opening for you.", { to: [], contacts: [contact], subject: "", body: "" });
    // spec/app/shell/index.md, "Opening an app shows it on top, with Ask Alpha where it was unless the full screen would hide the app"
    await until(alpha, alpha.runtime, Shell, (state) => showing(state, "Inbox") && state.assistant !== "Full");
    await until(alpha, alpha.runtime, Drafts, (state) => state.open);
    const draftState = await alpha.runtime.runPromise(Effect.flatMap(Drafts, (machine) => machine.get()));
    const words = await alpha.runtime.runPromise(Effect.map(Letters, (letters) => letters.words(draftState.letter.id)));
    expect({ to: words.to, subject: words.subject, text: words.text, changes: world.inbox.changes }).toEqual({ to, subject: "", text: "", changes: [] });
  });

  it("sets the draft open aside in Drafts and opens the next new email asked for, to the named contact's saved address (spec/app/inbox/drafts.md, \"A new message, a reply, a reply to all or a forward begins as [one draft](./letter.md) says; a reply to a message with no usable address is refused and the owner told\"; spec/app/inbox/drafts.md, \"A draft is set aside only once it is wholly kept on the phone, and comes back exactly as it was set aside\")", async () => {
    const world = { ...scene(), phone: true, image: true };
    world.telephony.contacts = true;
    const contact = world.telephony.people[0];
    if (!contact) throw new Error("Missing Android contact fixture");
    contact.emailAddresses = [{ address: "shawmakesmagic@gmail.com", type: "home" }];
    const { alpha, chat } = await askForEmailDraft(world, false, "Create a new email to lena@ruiz.example", "Opening a new email in Inbox.", { to: ["lena@ruiz.example"], subject: "", body: "" });
    await until(alpha, alpha.runtime, Drafts, (state) => state.open && state.stored && !state.pending);
    const first = (await alpha.runtime.runPromise(Effect.flatMap(Drafts, (machine) => machine.get()))).letter.id;
    await until(alpha, chat, Conversation, (state) => state.turn.reply === "Complete" || state.turn.reply === "Silent");
    await fill("Subject", "Owner's own subject");

    world.ask.nextReplyChunks = ["Opening a new email in Inbox."];
    world.ask.nextActions = () => [composeActionResult(`m${world.ask.said.length}u`, { to: [], contacts: [contact.displayName], subject: "", body: "" })];
    await drawn(() => alpha.runtime.runPromise(Effect.exit(Effect.flatMap(Shell, (shell) => shell.send({ type: "raise", detent: "Sheet" })))));
    await fill("Message Alpha", `Create a new email to my contact ${contact.displayName}`);
    await press("Send");
    await until(alpha, alpha.runtime, Drafts, (state) => state.open && state.letter.id !== first && state.stored && !state.pending);
    await until(alpha, alpha.runtime, Shell, (state) => showing(state, "Inbox"));

    const drafts = await alpha.runtime.runPromise(Effect.flatMap(Drafts, (machine) => machine.get()));
    const [opened, aside] = await alpha.runtime.runPromise(Effect.map(Letters, (letters) => [letters.words(drafts.letter.id), letters.words(first)]));
    expect({ to: opened?.to, subject: opened?.subject, shelved: drafts.shelf.shelved.includes(first), aside: { to: aside?.to, subject: aside?.subject }, changes: world.inbox.changes }).toEqual({
      to: ["shawmakesmagic@gmail.com"], subject: "", shelved: true, aside: { to: ["lena@ruiz.example"], subject: "Owner's own subject" }, changes: [],
    });
  });

  it("keeps the offer pending when the phone cannot save the opened draft (spec/app/inbox/drafts.md, \"Story: Keep my draft on the phone\")", async () => {
    const world = scene();
    const setItem = localStorage.setItem.bind(localStorage);
    const full = vi.spyOn(localStorage, "setItem").mockImplementation((key, value) => {
      if (key.startsWith("alpha/inbox/letter/")) throw new DOMException("full", "QuotaExceededError");
      setItem(key, value);
    });
    try {
      const { alpha } = await askForEmailDraft(world, true, "Draft an email", "Here is your draft.", { to: ["lena@ruiz.example"], subject: "Lunch", body: "See you soon." });
      await until(alpha, alpha.runtime, Drafts, (state) => state.open && state.unkept && state.full);
    } finally {
      full.mockRestore();
    }
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-email-review='pending'] [data-alpha-email-open='inbox']")).not.toBeNull());
    expect(world.inbox.changes).toEqual([]);
  });

  it("declining settles the card cleanly without opening Inbox or sending, and survives reload", async () => {
    const world = scene();
    const { alpha, close } = await askForEmailDraft(
      world,
      true,
      "Email lena@ruiz.example about Friday tacos",
      "I drafted an email to Lena.",
      { to: ["lena@ruiz.example"], subject: "Friday tacos", body: "Count me in!" },
      holdADraftOpen,
    );

    await vi.waitFor(() => {
      expect(document.querySelector("[data-alpha-email-review='pending']")).not.toBeNull();
    }, { timeout: 10_000 });

    await press("Decline email draft");

    await vi.waitFor(() => {
      const settled = document.querySelector("[data-alpha-email-review='dismissed']");
      expect(settled).not.toBeNull();
      expect(settled?.textContent).toContain("Not sent.");
      expect(settled?.textContent).toContain("lena@ruiz.example");
      expect(settled?.textContent).toContain("Count me in!");
      expect(settled?.querySelector("button")).toBeNull();
    }, { timeout: 10_000 });

    const heldOpen = await alpha.runtime.runPromise(Effect.flatMap(Drafts, (machine) => machine.get()));
    expect([heldOpen.open, heldOpen.letter.recipients, world.inbox.changes]).toEqual([true, 0, []]);

    await close();
    world.inbox.google = { email: "next@gmail.example", connection: "next-grant", capabilities: ["google.basic_identity", "google.gmail.triage", "google.gmail.send"] };
    const reopened = await reopenSheet(world);
    const mail = await reopened.runtime.runPromise(Mail);
    await until(reopened, reopened.runtime, Inbox, (state) => state.selected.account > 0 && mail.email(state.selected.account) === "next@gmail.example");

    await vi.waitFor(() => {
      const restored = document.querySelector("[data-alpha-email-review='dismissed']");
      expect(restored).not.toBeNull();
      expect(restored?.textContent).toContain("Not sent.");
      expect(restored?.textContent).toContain("From: you@gmail.example");
      expect(restored?.textContent).toContain("lena@ruiz.example");
      expect(restored?.textContent).toContain("Count me in!");
    }, { timeout: 10_000 });
  });

  // spec/app/assistant/cards.md, "A pending phone-step review card stays anchored to the turn that offered it"
  it("keeps each declined email draft under its own reply after a third turn and a reload", async () => {
    const world = scene();
    const { alpha, chat, close } = await askForEmailDraft(
      world, true, "Draft an email to Lena", "Here is the email to Lena.",
      { to: ["lena@ruiz.example"], subject: "Friday", body: "Meet at noon." }, holdADraftOpen,
    );
    const decline = async (turn: number) => {
      await until(alpha, chat, Conversation, (s) => s.turn.send.id === turn && s.turn.reply === "Complete");
      await drawn(() => vi.waitFor(() => expect(document.querySelector("[data-alpha-email-review='pending']")).not.toBeNull()));
      await press("Decline email draft");
      await drawn(() => vi.waitFor(() => expect(document.querySelectorAll("[data-alpha-email-review='dismissed']")).toHaveLength(turn)));
    };
    const ask = async (prompt: string, reply: string) => {
      world.ask.nextReplyChunks = [reply];
      await until(alpha, chat, Composer, (s) => s.slot === "Open" && s.away === "Free");
      await fill("Message Alpha", prompt);
      await until(alpha, chat, Composer, (s) => s.draft.sync === "Kept" && s.editor.text && !s.long);
      await press("Send");
    };
    await decline(1);
    world.ask.nextActions = () => [composeActionResult("m2u", { to: ["maya@lumen.example"], subject: "Saturday", body: "Meet at five." })];
    await ask("Draft an email to Maya", "Here is the email to Maya.");
    await decline(2);
    await ask("What time is it?", "It is noon.");
    await until(alpha, chat, Conversation, (s) => s.turn.send.id === 3 && s.turn.reply === "Complete");
    const check = () => drawn(() => vi.waitFor(() => {
      const rows = [...document.querySelectorAll("[role=log] [data-alpha-message-id]")];
      const order = rows.map((row) => row.getAttribute("data-alpha-message-id"));
      expect(order.filter((id) => id?.startsWith("email draft ") || /^m[123][ua]$/.test(id ?? ""))).toEqual([
        "m1u", "m1a", "email draft m1u", "m2u", "m2a", "email draft m2u", "m3u", "m3a",
      ]);
      const bodies = [...document.querySelectorAll("[role=log] [data-alpha-email-review='dismissed'] [data-alpha-email-review-body]")];
      expect(bodies.map((node) => node.textContent)).toEqual(["Meet at noon.", "Meet at five."]);
    }, { timeout: 10_000 }));
    await check();
    await close();
    await reopenSheet(world);
    await check();
    expect(world.inbox.changes).toEqual([]);
  });

  it("keeps a draft whose reply drew no words with the request that asked for it, above the owner's later messages (spec/app/assistant/cards.md, \"A pending phone-step review card stays anchored to the turn that offered it\")", async () => {
    const world = scene();
    await askForEmailDraft(
      world,
      true,
      "Email lena@ruiz.example about Friday tacos",
      "",
      { to: ["lena@ruiz.example"], subject: "Friday tacos", body: "Count me in!" },
      holdADraftOpen,
    );
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-email-review='pending']")).not.toBeNull(), { timeout: 10_000 });
    await press("Decline email draft");
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-email-review='dismissed']")).not.toBeNull(), { timeout: 10_000 });

    world.ask.nextActions = () => [];
    world.ask.nextReplyChunks = ["It is noon."];
    act(() => {
      const box = document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']");
      if (!box) throw new Error("no composer");
      typeInto(box, "What time is it");
    });
    await press("Send");
    await vi.waitFor(() => expect(document.body.textContent).toContain("It is noon."), { timeout: 10_000 });

    const card = document.querySelector("[data-alpha-email-review='dismissed']");
    const later = [...document.querySelectorAll("*")].findLast((element) => element.textContent === "It is noon.");
    expect([card === null, later === undefined]).toEqual([false, false]);
    expect((card?.compareDocumentPosition(later as Node) ?? 0) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it.each([
    {
      label: "Gmail is disconnected",
      askFirst: false,
      setup: (world: Scene) => { world.inbox.google = undefined; },
      to: "sam@okafor.example",
      subject: "Standup",
      body: "Looks good!",
      notice: "Connect Gmail in Inbox to open and send this email.",
      openInbox: true,
    },
    {
      label: "Gmail accounts check fails",
      askFirst: true,
      setup: (world: Scene) => { world.inbox.offline = true; },
      to: "maya@lumen.example",
      subject: "Review",
      body: "Notes look great.",
      notice: "Gmail could not be reached right now. Open Inbox to retry or connect Gmail.",
      openInbox: false,
    },
  ])("shows honest notice and Open Inbox when $label, never claiming a draft opened", async ({ askFirst, setup, to, subject, body, notice, openInbox }) => {
    const world = scene();
    setup(world);
    const { alpha } = await askForEmailDraft(world, askFirst, `Email ${to}`, "I drafted an email.", { to: [to], subject, body });

    await vi.waitFor(() => {
      const card = document.querySelector("[data-alpha-email-review='pending']");
      expect(card).not.toBeNull();
      expect(card?.textContent).toContain(notice);
      expect(card?.querySelector("[data-alpha-email-open='inbox']")?.textContent).toBe("Open Inbox");
      expect(card?.querySelector("[data-alpha-email-open='draft']")).toBeNull();
    }, { timeout: 10_000 });

    if (openInbox) {
      await press("Open Inbox");
      // spec/app/shell/index.md, "Opening an app shows it on top, with Ask Alpha where it was unless the full screen would hide the app"
      await until(alpha, alpha.runtime, Shell, (state) => showing(state, "Inbox") && state.assistant !== "Full");
    }

    await expectNoDraftOrSend(alpha, world);
  });

  it("does not leak a persisted draft from an unmapped conversation into another conversation at slot 1", async () => {
    const world = scene();
    const { close } = await askForEmailDraft(
      world,
      true,
      "Email lena@ruiz.example",
      "I drafted an email to Lena.",
      { to: ["lena@ruiz.example"], subject: "Leak guard", body: "Belongs only to its own chat." },
      holdADraftOpen,
    );
    await vi.waitFor(() => {
      expect(document.querySelector("[data-alpha-email-review='pending']")).not.toBeNull();
    }, { timeout: 10_000 });
    await close();

    const draftsKey = Object.keys(localStorage).find((key) => key.startsWith("alpha/assistant/email-drafts-v1/"));
    expect(draftsKey).toBeDefined();
    if (draftsKey !== undefined) {
      const saved = JSON.parse(localStorage.getItem(draftsKey) ?? "[]") as { conversationId: string; conversation: number }[];
      localStorage.setItem(draftsKey, JSON.stringify(saved.map((item) => ({ ...item, conversationId: "c-pruned", conversation: 1 }))));
    }

    const reopenedAlpha = await reopenSheet(world);
    await drawn(() => undefined);

    expect(document.querySelector("[data-alpha-email-review]")).toBeNull();
    expect(world.inbox.changes).toEqual([]);
    expect((await reopenedAlpha.runtime.runPromise(Effect.flatMap(Drafts, (machine) => machine.get()))).letter.recipients).toBe(0);
  });
});
