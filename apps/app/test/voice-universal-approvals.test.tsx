// @vitest-environment happy-dom
// spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"
// spec/app/contacts/agent.md, "Only the owner approves, only what is shown as it is now, and only when the phone has ruled out an emergency call"
import { afterEach, describe, expect, it, vi } from "vitest";
import { Effect } from "effect";
import * as Shell from "../gen/app__shell.effect.vibe";
import * as Voice from "../gen/app__voice.effect.vibe";
import type assistant from "../src/assistant/index.tsx";
import {
  applyPendingReviewDecisions,
  capturePendingReviews,
  parsePendingReviewDecisions,
  type PendingReviewSummary,
} from "../src/assistant/pending-reviews.vibe";
import { Talk } from "../src/assistant/talk.vibe";
import { SlackDesk } from "../src/slack/desk.vibe";
import { TelegramDesk } from "../src/telegram/desk.vibe";
import { closeAll, drawn, later, only, type open, press, underAct, until } from "./alpha.tsx";
import { agentRequest } from "./fakes/calendar.ts";
import { prepared } from "./fakes/notes.ts";
import { scene, type Scene } from "./fakes/scene.ts";
import { alsoPending, textReview, type TextReviewScene } from "./fakes/text-review.ts";
import { agentAsks } from "./fakes/wallet.ts";
import { directProposal, lastOwnerTurn, openAssistant, reviewProposal, speak, startVoice } from "./review-support.tsx";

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

const decide = (reviewId: string, decision: "approve" | "decline" | "choose", choiceIndex?: number) => ({
  action: "DECIDE_PENDING_REVIEW",
  data: { reviewId, decision, ...(choiceIndex === undefined ? {} : { choiceIndex }) },
});

const button = (label: string) =>
  [...document.querySelectorAll("button")].find((one) => one.getAttribute("aria-label") === label || one.textContent === label);

function pendingReviewsOf(world: Scene): readonly PendingReviewSummary[] | undefined {
  const latest = world.ask.metadata?.at(-1) as { readonly pendingReviews?: readonly PendingReviewSummary[] } | undefined;
  return latest?.pendingReviews;
}

async function bootCompactTalk(world: Scene, askFirst = false) {
  world.ask.metadata = [];
  const opened = await openAssistant(world, mounts, { askFirst, sheet: false });
  await startVoice(opened.alpha, opened.area);
  return opened;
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
    await speakAndAwaitReview(world, alpha, area, "Review the text to Maya.", () => [reviewProposal("home-sms-1")], "Text Maya to meet upstairs.", 1);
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
    expect(world.voice.spoken.slice(spokenBefore).some((s) => s.text.includes("Text sent."))).toBe(true);
  });

  it("declines an off-Messages sms_send via DECIDE_PENDING_REVIEW without sending anything", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const operation = { type: "sms_send", recipients: ["+14155550100"], body: "Cancel dinner.", subscriptionId: 1 } as const;
    const review = textReview(world.notes.owner, "home-sms-decline", operation);
    world.telephony.textReview = review;
    const { alpha, area } = await bootCompactTalk(world);

    world.ask.nextReplyChunks = ["Review the text."];
    world.ask.nextActions = () => [reviewProposal("home-sms-decline")];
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

  it('never says a text decision was carried out once its review was lowered or its answer could not be read (spec/app/voice/index.md, "A reply that needs the owner\'s review in chat keeps voice listening with the microphone open")', async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const operation = { type: "sms_send", recipients: ["+14155550100"], body: "Meet upstairs.", subscriptionId: 1 } as const;
    const review = textReview(world.notes.owner, "home-sms-lowered", operation);
    world.telephony.textReview = review;
    const { alpha, area } = await bootCompactTalk(world);
    await speakAndAwaitReview(world, alpha, area, "Review the text to Maya.", () => [reviewProposal("home-sms-lowered")], "Text Maya to meet upstairs.", 1);

    const answered = Promise.withResolvers<void>();
    world.ask.holdDoneAfterReady = answered.promise;
    world.ask.nextReplyChunks = ["Sending your text."];
    world.ask.nextActions = () => [decide("media:home-sms-lowered", "approve")];
    const beforeApproval = world.voice.spoken.length;
    await drawn(() => speak(world, "Yes, send it."));
    await vi.waitFor(() => expect(world.ask.said).toHaveLength(2));
    await lowerToBar(alpha);
    delete world.ask.holdDoneAfterReady;
    await drawn(() => answered.resolve());
    await until(alpha, area, Voice.Machine, (s) => s.sent === 2 && s.phase === "Listening" && s.mic === "On");
    expect([review.decisions, world.telephony.sent, new Set(world.voice.spoken.slice(beforeApproval).map(({ text }) => /\bDone\b/.test(text)))]).toEqual([[], [], new Set([false])]);

    alsoPending(review, "home-sms-unread", { ...operation, body: "Cancel dinner." });
    await speakAndAwaitReview(world, alpha, area, "Review the text to Maya.", () => [reviewProposal("home-sms-unread")], "Text Maya to cancel dinner.", 3);
    const unread = Promise.withResolvers<void>();
    unread.promise.catch(() => undefined);
    unread.reject(new Error("the agent went away"));
    Object.defineProperty(review, "proposalsGate", { get: () => review.rejections.length > 0 ? unread.promise : undefined });
    world.ask.nextReplyChunks = ["Okay, cancelled."];
    world.ask.nextActions = () => [decide("media:home-sms-unread", "decline")];
    const beforeDecline = world.voice.spoken.length;
    await drawn(() => speak(world, "Never mind, cancel it."));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 4 && s.phase === "Listening" && s.mic === "On");
    expect([review.rejections, world.telephony.sent, new Set(world.voice.spoken.slice(beforeDecline).map(({ text }) => text.includes("Declined")))]).toEqual([["home-sms-unread"], [], new Set([false])]);
  });

  it("blocks same-turn LLM self-approval: DECIDE_PENDING_REVIEW for a proposal created in the same turn is strictly ignored", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const operation = { type: "sms_send", recipients: ["+14155550100"], body: "Self approved?", subscriptionId: 1 } as const;
    const review = textReview(world.notes.owner, "sneaky-same-turn", operation);
    world.telephony.textReview = review;
    const { alpha, area } = await bootCompactTalk(world);

    world.ask.nextReplyChunks = ["Sent!"];
    world.ask.nextActions = () => [reviewProposal("sneaky-same-turn"), decide("media:sneaky-same-turn", "approve")];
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
    review.extraCapabilities.push("calendar.draft.v1");
    world.telephony.textReview = review;
    const { alpha, area } = await bootCompactTalk(world, true);

    expect((await alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.get()))).assistant).toBe("Bar");

    world.ask.nextReplyChunks = ["Ready to open alphacompute.ai."];
    world.ask.nextActions = () => [reviewProposal("spoken-browser-1")];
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

    const start = new Date();
    start.setHours(17, 0, 0, 0);
    alsoPending(review, "spoken-event-1", { type: "calendar_create_local", fields: {
      title: "Dinner", start: start.toISOString(), end: new Date(start.getTime() + 3_600_000).toISOString(), timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone,
    } });
    await speakAndAwaitReview(world, alpha, area, "Ready to open a new event.", () => {
      const { conversationId, messageId, requestId } = lastOwnerTurn(world);
      if (requestId === undefined) throw new Error("Alpha sent the owner turn without its request id");
      review.readOrigin = { version: 1, requestId, conversationId, inReplyTo: messageId };
      return [reviewProposal("spoken-event-1")];
    }, "Add dinner at 5 pm.", 3);
    world.ask.nextReplyChunks = ["Opening it."];
    world.ask.nextActions = () => [decide("media:spoken-event-1", "approve")];
    await drawn(() => speak(world, "Yes, go ahead."));
    await until(alpha, alpha.runtime, Shell.Machine, (s) => s.trail.at(-1) === "Calendar");
    await until(alpha, area, Voice.Machine, (s) => s.sent === 4 && !s.reviewPending && s.phase === "Listening");
    expect(review.receipts.at(-1)).toMatchObject({ outcome: "applied", operationId: "spoken-event-1", result: { status: "opened" } });
    const said = world.voice.spoken.map(({ text }) => text).join(" ");
    expect([said.includes("could not be confirmed"), said.includes("Check the new event in Calendar")], said).toEqual([false, true]);
  });

  it("supports voice contact number choice then approval on multi-number sms_compose", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    world.telephony.people[0].phoneNumbers.push({ number: "+14155550199", type: "work" });
    const review = textReview(world.notes.owner, "multi-sms", { type: "sms_compose", query: "Maya", body: "See you soon." });
    world.telephony.textReview = review;
    const { alpha, area } = await bootCompactTalk(world);

    world.ask.nextReplyChunks = ["Pick a number for Maya."];
    world.ask.nextActions = () => [reviewProposal("multi-sms")];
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

  it('raises Bar -> Sheet for Calendar, Telegram, and Slack proposals and strictly excludes Wallet transfers (spec/app/calendar/agent.md, "The card shows in Ask Alpha too, under the reply that filed its request, typed or spoken"; spec/app/voice/index.md, "A reply that needs the owner\'s review in chat keeps voice listening with the microphone open")', async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    world.wallet.custody = "ready";
    agentAsks(world.wallet, {
      family: "evm", asset: "native", symbol: "ETH", recipient: "0x8617E340B3D01FA5F11F306F4090FD50E238070D", amount: "1",
    });
    const { alpha, area } = await bootCompactTalk(world);

    await speakAndAwaitReview(
      world,
      alpha,
      area,
      "Ready to add Dentist to your calendar.",
      () => {
        world.calendar.approvals.push(agentRequest("cal-req-1", {
          action: "schedule_event", account: "owner", source: { calendarId: "eliza-calendar/primary" }, recurrence: null,
          fields: {
            title: "Dentist", description: "", location: "", isAllDay: false, timeZone: "UTC",
            startAt: "1970-01-02T14:00:00Z", endAt: "1970-01-02T14:30:00Z",
          },
        }));
        return [{ action: "CALENDAR", data: { subaction: "create_event", approvalRequestId: "cal-req-1" } }];
      },
      "Add Dentist tomorrow at 2pm.",
      1,
    );
    await vi.waitFor(() => expect(document.querySelector("section[aria-label='Calendar change']")?.textContent).toContain("Dentist"));
    await press("Decline");
    await until(alpha, area, Voice.Machine, (s) => !s.reviewPending);
    await vi.waitFor(() => expect(world.calendar.writes).toEqual(["reject cal-req-1"]));

    await lowerToBar(alpha);

    const telegram = await alpha.runtime.runPromise(TelegramDesk);
    await drawn(() => alpha.runtime.runPromise(telegram.step({ kind: "phone", phone: "+14155550100" })));
    await drawn(() => alpha.runtime.runPromise(telegram.step({ kind: "code", code: world.telegram.code })));
    const proposal = { id: 77, chat: "user:100", title: "Alex", text: "On my way", revision: 1 };
    await speakAndAwaitReview(
      world,
      alpha,
      area,
      "Prepared Telegram message to Alex.",
      () => {
        world.telegram.proposal = proposal;
        return [{ action: "TELEGRAM_SEND_MESSAGE", data: { proposal } }];
      },
      "Telegram Alex that I am on my way.",
      2,
    );

    expect(world.telegram.sent).toEqual([]);
    world.ask.nextReplyChunks = ["Sent on Telegram."];
    world.ask.nextActions = () => [decide("telegram:77", "approve")];
    await drawn(() => speak(world, "Yes, send it."));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 3 && !s.reviewPending && s.phase === "Listening");
    expect(world.telegram.sent).toEqual([{ chat: "user:100", text: "On my way", key: "proposal:77:1" }]);
    expect(pendingReviewsOf(world)).toEqual([
      expect.objectContaining({ id: "telegram:77", kind: "telegram", status: "awaiting_decision" }),
    ]);

    await lowerToBar(alpha);

    const workspace = world.slack.joins;
    world.slack.accounts = [workspace];
    world.ask.nextReplyChunks = ["Drafted Slack message to #general."];
    world.ask.nextActions = () => {
      world.slack.drafts.push({
        id: "slack-draft-9", accountId: workspace.accountId, teamName: workspace.teamName, channel: "C123",
        destination: "#general", text: "Ship it!", revision: 1, phase: "open",
      });
      return [{
        action: "SLACK_SEND_MESSAGE",
        data: { actionName: "SLACK_SEND_MESSAGE", draftId: "slack-draft-9", revision: 1 },
      }];
    };
    await drawn(() => speak(world, "Post Ship it in general on Slack."));
    await until(alpha, alpha.runtime, Shell.Machine, (s) => s.assistant === "Sheet");
    await until(alpha, area, Voice.Machine, (s) => s.sent === 4 && s.reviewPending && s.phase === "Listening");

    expect(world.slack.posted).toEqual([]);
    world.ask.nextReplyChunks = ["Posted to Slack."];
    world.ask.nextActions = () => [decide("slack:slack-draft-9", "approve")];
    await drawn(() => speak(world, "Send it."));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 5 && !s.reviewPending && s.phase === "Listening");
    expect(world.slack.drafts).toMatchObject([{ id: "slack-draft-9", revision: 1, phase: "sent" }]);
    expect(world.slack.posted).toEqual([{ channel: "C123", text: "Ship it!" }]);

    const board = await area.runPromise(Effect.map(Talk, (t) => t.board));
    const snapshot = await area.runPromise(capturePendingReviews({
      seen: board.snapshot(), lastSentId: board.lastSentId, conversation: 1, conversationId: "room-1", revision: 0, sensitive: false,
    }));
    expect(snapshot.summaries.some((s) => s.id.startsWith("wallet:"))).toBe(false);
    const walletDecisions = parsePendingReviewDecisions([decide("wallet:transfer-1", "approve")]);
    const walletOutcome = await area.runPromise(applyPendingReviewDecisions(walletDecisions, snapshot, board, "Voice"));
    expect(walletOutcome.handled).toBe(false);
    expect(walletOutcome.note).toBeUndefined();
    expect(world.wallet.requests).toMatchObject([{ id: 1, asker: "agent", amount: "1" }]);
    expect([world.wallet.decisions, world.wallet.operations]).toEqual([[], []]);

    // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open": a decision the agent lost is never said to have been carried out
    const slack = await alpha.runtime.runPromise(SlackDesk);
    for (const [decision, lost] of [["approve", true], ["decline", true], ["decline", false]] as const) {
      world.telegram.proposal = { ...proposal, id: 78 };
      world.slack.drafts = [{
        id: "slack-draft-10", accountId: workspace.accountId, teamName: workspace.teamName, channel: "C123",
        destination: "#general", text: "Ship it again!", revision: 1, phase: "open",
      }];
      await drawn(() => alpha.runtime.runPromise(Effect.andThen(telegram.look(), slack.reload())));
      const waiting = await area.runPromise(capturePendingReviews({
        seen: board.snapshot(), lastSentId: board.lastSentId, conversation: 1, conversationId: "room-1", revision: 0, sensitive: false,
      }));
      expect([...waiting.targets.keys()]).toEqual(["telegram:78", "slack:slack-draft-10"]);
      if (lost) {
        delete world.telegram.proposal;
        world.slack.drafts = [];
      }
      const decided = parsePendingReviewDecisions([decide("telegram:78", decision), decide("slack:slack-draft-10", decision)]);
      const outcome = await area.runPromise(applyPendingReviewDecisions(decided, waiting, board, "Voice"));
      expect(outcome.handled).toBe(true);
      expect(outcome.note?.match(/Sent on Telegram|Posted to Slack|declined/g) ?? []).toHaveLength(lost ? 0 : 2);
    }
    expect([world.telegram.sent.length, world.slack.posted.length]).toEqual([1, 1]);
  });

  it("stacks a direct dark-mode action with two sms_send review cards in one Talk turn", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const sms1 = { type: "sms_send", recipients: ["+14155550101"], body: "On my way.", subscriptionId: 1 } as const;
    const sms2 = { type: "sms_send", recipients: ["+14155550102"], body: "Running five minutes late.", subscriptionId: 1 } as const;
    const review = textReview(world.notes.owner, "stack-dark", { type: "system_appearance", theme: "dark" });
    review.extraCapabilities.push("system.controls.v1", "sms.send.v1");
    alsoPending(review, "stack-sms-1", sms1);
    alsoPending(review, "stack-sms-2", sms2);
    world.telephony.textReview = review;
    const { alpha, area } = await bootCompactTalk(world);

    await speakAndAwaitReview(
      world,
      alpha,
      area,
      "Turned on dark mode and prepared both texts for review.",
      () => {
        review.proposal.payload.requestMessageId = lastOwnerTurn(world).messageId;
        return [directProposal("stack-dark"), reviewProposal("stack-sms-1"), reviewProposal("stack-sms-2")];
      },
      "Turn on dark mode and text both Maya and Sam.",
      1,
    );

    await drawn(() => vi.waitFor(() => expect(review.receipts).toContainEqual(expect.objectContaining({ outcome: "applied", operationId: "stack-dark" })), { timeout: 10_000 }));
    expect(document.documentElement.classList.contains("dark")).toBe(true);
    await vi.waitFor(() => {
      expect(document.body.textContent).toContain("On my way.");
      expect(document.body.textContent).toContain("Running five minutes late.");
    });

    world.ask.nextReplyChunks = ["Sent the first text and cancelled the second."];
    world.ask.nextActions = () => [decide("media:stack-sms-1", "approve"), decide("media:stack-sms-2", "decline")];
    await drawn(() => speak(world, "Send the first one and skip the second."));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 2 && !s.reviewPending && s.phase === "Listening");
    expect(world.telephony.sent).toEqual([{ operationId: "stack-sms-1", recipients: ["+14155550101"], body: "On my way." }]);
    expect(review.others.find((p) => p.id === "stack-sms-2")?.state).toBe("rejected");
  });

  it("preserves a stacked review card when VIEWS navigation opens an app in the same Talk turn", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const review = textReview(world.notes.owner, "nav-vol", { type: "system_volume", stream: "media", percent: 25 });
    review.extraCapabilities.push("system.controls.v1");
    world.telephony.textReview = review;
    const { alpha, area } = await bootCompactTalk(world);

    world.ask.nextReplyChunks = ["Opening Settings and preparing volume review."];
    world.ask.nextActions = (metadata) => {
      const rawClientId = (metadata as { viewClientId?: unknown } | undefined)?.viewClientId;
      const clientId = typeof rawClientId === "string" ? rawClientId : "";
      return [prepared(clientId, "settings", false), reviewProposal("nav-vol")];
    };
    await drawn(() => speak(world, "Open Settings and set volume to 25 percent."));
    await until(alpha, alpha.runtime, Shell.Machine, (s) => Shell.showing(s, "Settings"));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.reviewPending && s.phase === "Listening");
    await drawn(() => vi.waitFor(() => expect(button("Approve")).toBeDefined(), { timeout: 10_000 }));
    await drawn(() => button("Approve")?.click());
    await drawn(() => vi.waitFor(() => expect(review.receipts).toContainEqual(expect.objectContaining({ outcome: "applied", operationId: "nav-vol" })), { timeout: 10_000 }));
  });
});
