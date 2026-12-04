// @vitest-environment happy-dom
// spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"
// spec/app/contacts/agent.md, "Only the owner approves, only what is shown as it is now, and only when the phone has ruled out an emergency call"
import { afterEach, describe, expect, it, vi } from "vitest";
import { Effect } from "effect";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import * as Prefs from "../gen/app__settings__preferences.effect.vibe";
import * as Shell from "../gen/app__shell.effect.vibe";
import * as Voice from "../gen/app__voice.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import {
  applyPendingReviewDecisions,
  capturePendingReviews,
  parsePendingReviewDecisions,
  type PendingReviewSummary,
} from "../src/assistant/pending-reviews.vibe";
import { Talk } from "../src/assistant/talk.vibe";
import { CalendarReviews } from "../src/calendar/reviews.vibe";
import { SlackDesk } from "../src/slack/desk.vibe";
import { TelegramDesk } from "../src/telegram/desk.vibe";
import { untimed } from "../src/runtime/reactor.vibe";
import * as From from "../src/runtime/senders.auth.vibe";
import { closeAll, drawn, later, only, open, underAct, until } from "./alpha.tsx";
import { scene, type Scene } from "./fakes/scene.ts";
import { textReview, type TextReviewScene } from "./fakes/text-review.ts";

underAct();
afterEach(closeAll);

const mounts = only(
  "home",
  "assistant",
  "assistant/calendar",
  "view:Browser",
  "view:Inbox",
  "view:Calendar",
  "view:Messages",
  "view:Contacts",
  "view:Telegram",
  "view:Slack",
  "view:Settings",
  "notice",
);

const kept = (proposalId: string) => ({
  action: "PROPOSE_DEVICE_ACTION",
  data: { proposalId, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true },
});

const decide = (reviewId: string, decision: "approve" | "decline" | "choose", choiceIndex?: number) => ({
  action: "DECIDE_PENDING_REVIEW",
  data: { reviewId, decision, ...(choiceIndex === undefined ? {} : { choiceIndex }) },
});

const button = (label: string) =>
  [...document.querySelectorAll("button")].find((one) => one.getAttribute("aria-label") === label || one.textContent === label);

function speak(world: Scene, text: string) {
  world.voice.emitLocal?.("liveCaptureTranscript", {
    captureId: world.voice.activeMicSession,
    final: { turnId: `turn-${world.ask.said.length + 1}`, text, mode: "device" },
  });
}

function pendingReviewsOf(world: Scene): readonly PendingReviewSummary[] | undefined {
  const latest = world.ask.metadata?.at(-1) as { readonly pendingReviews?: readonly PendingReviewSummary[] } | undefined;
  return latest?.pendingReviews;
}

async function bootCompactTalk(world: Scene, askFirst = false) {
  world.ask.metadata = [];
  const { alpha, close } = await open(world, mounts);
  const area = assistant.runtime(alpha);
  await until(alpha, area, Composer, (s) => s.slot === "Open");
  await until(alpha, area, Conversation, (s) => s.ready && s.observing);
  await until(alpha, alpha.runtime, Shell.Machine, (s) => s.image);
  await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded");
  if (askFirst) {
    const current = await alpha.runtime.runPromise(Effect.flatMap(Prefs.Machine, (m) => m.get()));
    if (!current.askFirst) {
      await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Prefs.Machine, (m) => m.send({ type: "setAskFirst", askFirst: true, at: untimed }, From.owner))));
      await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.askFirst);
    }
  }
  await until(alpha, area, Voice.Machine, (s) => s.warmed);
  await drawn(() => area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.send({ type: "permissionChanged", grant: "Granted" }))));
  await drawn(() => area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.send({ type: "startTalking", now: untimed }))));
  await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
  return { alpha, area, close };
}

async function autoConfirmSms(review: TextReviewScene) {
  await vi.waitFor(() => expect(review.confirmations.length).toBeGreaterThanOrEqual(1), { timeout: 10_000 });
  await drawn(() => review.confirmations.at(-1)?.confirm());
}

async function expectAssistantDetent(alpha: Awaited<ReturnType<typeof open>>["alpha"], expected: "Bar" | "Sheet") {
  expect((await alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.get()))).assistant).toBe(expected);
}

async function lowerToBar(alpha: Awaited<ReturnType<typeof open>>["alpha"]) {
  await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.send({ type: "goBack" }))));
  await until(alpha, alpha.runtime, Shell.Machine, (s) => s.assistant === "Bar");
}

async function speakAndAwaitReview(
  world: Scene,
  alpha: Awaited<ReturnType<typeof open>>["alpha"],
  area: ReturnType<typeof assistant.runtime>,
  reply: string,
  actions: () => Array<{ readonly action: string; readonly data?: Record<string, unknown> }>,
  utterance: string,
  expectedSent: number,
) {
  world.ask.nextReplyChunks = [reply];
  world.ask.nextActions = actions;
  await drawn(() => speak(world, utterance));
  await until(alpha, alpha.runtime, Shell.Machine, (s) => s.assistant === "Sheet");
  await until(alpha, area, Voice.Machine, (s) => s.sent === expectedSent && s.reviewPending && s.phase === "Listening");
}

describe("Universal Voice Approvals across all inline embeds (Q5)", () => {
  it("from Home in compact Talk, raises Bar -> Sheet for sms_send, passes pendingReviews, and approves via DECIDE_PENDING_REVIEW", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const operation = { type: "sms_send", recipients: ["+14155550100"], body: "Meet upstairs.", subscriptionId: 1 } as const;
    const review = textReview(world.notes.owner, "home-sms-1", operation);
    world.telephony.textReview = review;
    const { alpha, area } = await bootCompactTalk(world);

    await expectAssistantDetent(alpha, "Bar");
    await speakAndAwaitReview(world, alpha, area, "Review the text to Maya.", () => [kept("home-sms-1")], "Text Maya to meet upstairs.", 1);
    expect(button("Send this text")).toBeDefined();
    expect(document.body.textContent).toContain("Meet upstairs.");

    world.ask.nextReplyChunks = ["Sending your text."];
    world.ask.nextActions = () => [decide("media:home-sms-1", "approve")];
    const spokenBefore = world.voice.spoken.length;
    const confirmPromise = autoConfirmSms(review);
    await drawn(() => speak(world, "Yes, send it."));
    await confirmPromise;
    await until(alpha, area, Voice.Machine, (s) => s.sent === 2 && !s.reviewPending && s.phase === "Listening" && s.mic === "On");

    expect(pendingReviewsOf(world)).toEqual([
      expect.objectContaining({ id: "media:home-sms-1", kind: "sms", status: "awaiting_decision" }),
    ]);
    expect(review.decisions).toEqual(["home-sms-1"]);
    expect(world.telephony.sent).toEqual([{ operationId: "home-sms-1", recipients: ["+14155550100"], body: "Meet upstairs." }]);
    expect(world.voice.spoken.slice(spokenBefore).some((s) => s.text.includes("Android accepted the text request."))).toBe(true);
  });

  it("declines an off-Messages sms_send via DECIDE_PENDING_REVIEW without sending anything", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const operation = { type: "sms_send", recipients: ["+14155550100"], body: "Cancel dinner.", subscriptionId: 1 } as const;
    const review = textReview(world.notes.owner, "home-sms-decline", operation);
    world.telephony.textReview = review;
    const { alpha, area } = await bootCompactTalk(world);

    world.ask.nextReplyChunks = ["Review the text."];
    world.ask.nextActions = () => [kept("home-sms-decline")];
    await drawn(() => speak(world, "Text Maya to cancel dinner."));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.reviewPending && s.phase === "Listening");

    world.ask.nextReplyChunks = ["Okay, cancelled."];
    world.ask.nextActions = () => [decide("media:home-sms-decline", "decline")];
    const spokenBefore = world.voice.spoken.length;
    await drawn(() => speak(world, "Actually never mind, cancel it."));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 2 && !s.reviewPending && s.phase === "Listening");

    expect(review.rejections).toEqual(["home-sms-decline"]);
    expect(world.telephony.sent).toEqual([]);
    expect(button("Send this text")).toBeUndefined();
    expect(world.voice.spoken.slice(spokenBefore).some((s) => s.text.includes("Declined"))).toBe(true);
  });

  it("blocks same-turn LLM self-approval: DECIDE_PENDING_REVIEW for a proposal created in the same turn is strictly ignored", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const operation = { type: "sms_send", recipients: ["+14155550100"], body: "Self approved?", subscriptionId: 1 } as const;
    const review = textReview(world.notes.owner, "sneaky-same-turn", operation);
    world.telephony.textReview = review;
    const { alpha, area } = await bootCompactTalk(world);

    world.ask.nextReplyChunks = ["Sent!"];
    world.ask.nextActions = () => [kept("sneaky-same-turn"), decide("media:sneaky-same-turn", "approve")];
    await drawn(() => speak(world, "Text Maya right now."));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.reviewPending && s.phase === "Listening");
    await later(alpha, 300);

    expect(pendingReviewsOf(world)).toBeUndefined();
    expect([review.decisions, review.claims, world.telephony.sent]).toEqual([[], [], []]);
    expect(button("Send this text")).toBeDefined();
  });

  it("raises Bar -> Sheet for a pending EmailDraftReview and declines it via DECIDE_PENDING_REVIEW", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const { alpha, area } = await bootCompactTalk(world);

    await expectAssistantDetent(alpha, "Bar");

    await speakAndAwaitReview(
      world,
      alpha,
      area,
      "I drafted an email to alex@example.com.",
      () => [{
        action: "INBOX_COMPOSE_EMAIL",
        data: {
          actionName: "INBOX_COMPOSE_EMAIL",
          values: {
            mode: "local-compose",
            targetId: "inbox",
            emailDraft: {
              version: 1,
              requestMessageId: `m${world.ask.said.length}u`,
              to: ["alex@example.com"],
              subject: "Tomorrow",
              body: "See you at 10am.",
            },
          },
        },
      }],
      "Email Alex about tomorrow at 10.",
      1,
    );

    const board = await area.runPromise(Effect.map(Talk, (t) => t.board));
    const draft = board.snapshot().emailDrafts.find((one) => one.status === "pending");
    expect(draft).toBeDefined();

    world.ask.nextReplyChunks = ["Cancelled the email."];
    world.ask.nextActions = () => [decide(`email:${draft!.id}`, "decline")];
    const spokenBefore = world.voice.spoken.length;
    await drawn(() => speak(world, "No, scrap that email."));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 2 && !s.reviewPending && s.phase === "Listening");

    expect(pendingReviewsOf(world)).toEqual([
      expect.objectContaining({ id: `email:${draft!.id}`, kind: "email", status: "awaiting_decision" }),
    ]);
    expect(board.snapshot().emailDrafts.find((one) => one.id === draft!.id)?.status).toBe("dismissed");
    expect(world.voice.spoken.slice(spokenBefore).some((s) => s.text.includes("Email draft declined."))).toBe(true);
  });

  it("raises Bar -> Sheet for Browser approval under Ask First and approves it via DECIDE_PENDING_REVIEW", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const url = "https://www.alphacompute.ai/";
    const review = textReview(world.notes.owner, "spoken-browser-1", { type: "browser_navigate", url });
    world.telephony.textReview = review;
    const { alpha, area } = await bootCompactTalk(world, true);

    expect((await alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.get()))).assistant).toBe("Bar");

    world.ask.nextReplyChunks = ["Ready to open alphacompute.ai."];
    world.ask.nextActions = () => [kept("spoken-browser-1")];
    await drawn(() => speak(world, "Open alphacompute.ai."));
    await vi.waitFor(async () => expect((await alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.get()))).assistant).toBe("Sheet"), { timeout: 3000 });
    await vi.waitFor(async () => {
      const s = await area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()));
      expect({ sent: s.sent, reviewPending: s.reviewPending, phase: s.phase }).toEqual({ sent: 1, reviewPending: true, phase: "Listening" });
    }, { timeout: 3000 });
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined(), { timeout: 3000 }));

    world.ask.nextReplyChunks = ["Opening now."];
    world.ask.nextActions = () => [decide("media:spoken-browser-1", "approve")];
    await drawn(() => speak(world, "Go ahead and open it."));
    await vi.waitFor(() => expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "spoken-browser-1" })]), { timeout: 10_000 });
    await vi.waitFor(() => expect([...world.browser.tabs.values()].some((tab) => tab.history[tab.at] === url)).toBe(true), { timeout: 10_000 });
    await vi.waitFor(async () => {
      const s = await area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()));
      expect({ sent: s.sent, reviewPending: s.reviewPending }).toEqual({ sent: 2, reviewPending: false });
    }, { timeout: 5000 });

    expect(pendingReviewsOf(world)).toEqual([
      expect.objectContaining({ id: "media:spoken-browser-1", kind: "browser", status: "awaiting_decision" }),
    ]);
  });

  it("supports voice contact number choice then approval on multi-number sms_compose", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    world.telephony.people[0].phoneNumbers.push({ number: "+14155550199", type: "work" });
    const review = textReview(world.notes.owner, "multi-sms", { type: "sms_compose", query: "Maya", body: "See you soon." });
    world.telephony.textReview = review;
    const { alpha, area } = await bootCompactTalk(world);

    world.ask.nextReplyChunks = ["Pick a number for Maya."];
    world.ask.nextActions = () => [kept("multi-sms")];
    await drawn(() => speak(world, "Text Maya see you soon."));
    await until(alpha, alpha.runtime, Shell.Machine, (s) => s.assistant === "Sheet");
    await until(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.reviewPending && s.phase === "Listening");

    world.ask.nextReplyChunks = ["Picked her second number."];
    world.ask.nextActions = () => [decide("media:multi-sms", "choose", 1)];
    await drawn(() => speak(world, "Use the 0199 number."));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 2 && s.reviewPending && s.phase === "Listening");

    const shownChoices = pendingReviewsOf(world);
    expect(shownChoices).toHaveLength(1);
    expect(shownChoices?.[0]).toMatchObject({ id: "media:multi-sms", kind: "sms", status: "awaiting_choice" });
    expect(shownChoices?.[0]?.choices?.map((choice) => choice.index)).toEqual([0, 1]);

    world.ask.nextReplyChunks = ["Sending."];
    world.ask.nextActions = () => [decide("media:multi-sms", "approve")];
    const confirmPromise = autoConfirmSms(review);
    await drawn(() => speak(world, "Send it."));
    await confirmPromise;
    await until(alpha, area, Voice.Machine, (s) => s.sent === 3 && !s.reviewPending && s.phase === "Listening");

    expect(pendingReviewsOf(world)).toEqual([
      expect.objectContaining({ id: "media:multi-sms", kind: "sms", status: "awaiting_decision" }),
    ]);
    expect(world.telephony.sent).toEqual([{ operationId: "multi-sms", recipients: ["+14155550199"], body: "See you soon." }]);
  });

  it("raises Bar -> Sheet for Calendar, Telegram, and Slack proposals and strictly excludes Wallet transfers", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const { alpha, area } = await bootCompactTalk(world);

    const calendarAsks = (await alpha.runtime.runPromise(CalendarReviews)).asked;
    calendarAsks.show("ChangeUnderWay", "cal-req-1");
    await speakAndAwaitReview(
      world,
      alpha,
      area,
      "Ready to add Dentist to your calendar.",
      () => [{ action: "CALENDAR", data: { subaction: "create_event", approvalRequestId: "cal-req-1" } }],
      "Add Dentist tomorrow at 2pm.",
      1,
    );
    calendarAsks.show("NothingToShow", "");
    await until(alpha, area, Voice.Machine, (s) => !s.reviewPending);

    await lowerToBar(alpha);

    const telegramDesk = await alpha.runtime.runPromise(TelegramDesk);
    const approveTg = vi.spyOn(telegramDesk, "approve").mockImplementation(() => Effect.sync(() => {
      telegramDesk.shown.set({ ...telegramDesk.shown.get(), proposal: undefined, decided: "Delivered" });
    }));
    vi.spyOn(telegramDesk, "look").mockImplementation(() => Effect.sync(() => {
      telegramDesk.shown.set({
        ...telegramDesk.shown.get(),
        proposal: { id: 77, chat: "user:100", title: "Alex", text: "On my way", revision: 1 },
      });
    }));

    await speakAndAwaitReview(
      world,
      alpha,
      area,
      "Prepared Telegram message to Alex.",
      () => [{
        action: "TELEGRAM_SEND_MESSAGE",
        data: { proposal: { id: 77, chat: "user:100", title: "Alex", text: "On my way", revision: 1 } },
      }],
      "Telegram Alex that I am on my way.",
      2,
    );

    world.ask.nextReplyChunks = ["Sent on Telegram."];
    world.ask.nextActions = () => [decide("telegram:77", "approve")];
    await drawn(() => speak(world, "Yes, send it."));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 3 && !s.reviewPending && s.phase === "Listening");
    expect(approveTg).toHaveBeenCalledTimes(1);
    expect(pendingReviewsOf(world)).toEqual([
      expect.objectContaining({ id: "telegram:77", kind: "telegram", status: "awaiting_decision" }),
    ]);

    await lowerToBar(alpha);

    const slackDesk = await alpha.runtime.runPromise(SlackDesk);
    const approveSlack = vi.spyOn(slackDesk, "approve").mockImplementation((draftId) => Effect.sync(() => {
      slackDesk.shown.set({
        ...slackDesk.shown.get(),
        drafts: slackDesk.shown.get().drafts.map((d) => d.id === draftId ? { ...d, phase: "sent" as const } : d),
      });
    }));
    vi.spyOn(slackDesk, "reload").mockImplementation(() => Effect.sync(() => {
      slackDesk.shown.set({
        ...slackDesk.shown.get(),
        drafts: [{
          id: "slack-draft-9",
          accountId: "acc-1",
          teamName: "Alpha",
          channel: "C123",
          destination: "#general",
          text: "Ship it!",
          revision: 1,
          phase: "open",
        }],
      });
    }));

    world.ask.nextReplyChunks = ["Drafted Slack message to #general."];
    world.ask.nextActions = () => [{
      action: "SLACK_SEND_MESSAGE",
      data: { actionName: "SLACK_SEND_MESSAGE", draftId: "slack-draft-9", revision: 1 },
    }];
    await drawn(() => speak(world, "Post Ship it in general on Slack."));
    await until(alpha, alpha.runtime, Shell.Machine, (s) => s.assistant === "Sheet");
    await until(alpha, area, Voice.Machine, (s) => s.sent === 4 && s.reviewPending && s.phase === "Listening");

    world.ask.nextReplyChunks = ["Posted to Slack."];
    world.ask.nextActions = () => [decide("slack:slack-draft-9", "approve")];
    await drawn(() => speak(world, "Send it."));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 5 && !s.reviewPending && s.phase === "Listening");
    expect(approveSlack).toHaveBeenCalledWith("slack-draft-9", 1, "Ship it!");

    const board = await area.runPromise(Effect.map(Talk, (t) => t.board));
    const snapshot = await area.runPromise(capturePendingReviews({
      board, conversation: 1, conversationId: "room-1", revision: 0, sensitive: false,
    }));
    expect(snapshot.summaries.some((s) => s.id.startsWith("wallet:"))).toBe(false);
    const walletDecisions = parsePendingReviewDecisions([decide("wallet:transfer-1", "approve")]);
    const walletOutcome = await area.runPromise(applyPendingReviewDecisions(walletDecisions, snapshot, board, "Voice"));
    expect(walletOutcome.handled).toBe(false);
    expect(walletOutcome.note).toBeUndefined();
  });
});
