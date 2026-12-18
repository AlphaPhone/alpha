// spec/agent/index.md, "Story: Run Alpha's agent on the phone"; spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"
import { turnNotes } from "@elizaos/agent-host";
import { readFileSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { createAlphaAppsPlugin } from "../src/plugins/index.ts";
import {
  DECIDE_PENDING_REVIEW_ACTION_NAME,
  PENDING_REVIEWS_PROVIDER_NAME,
  decidePendingReviewAction,
  formatPendingReviewsNote,
  pendingReviewsProvider,
  readPendingReviews,
} from "../src/plugins/pending-reviews.ts";

function messageWith(pendingReviews: unknown, extraMetadata?: Record<string, unknown>) {
  return {
    content: {
      text: "Decline it",
      metadata: {
        ...(extraMetadata ?? {}),
        pendingReviews,
      },
    },
  } as unknown as Parameters<ReturnType<typeof decidePendingReviewAction>["validate"]>[1];
}

describe("PENDING_REVIEWS provider and DECIDE_PENDING_REVIEW action", () => {
  it("registers in alpha-apps and is allowlisted in both policy files", () => {
    const { plugin } = createAlphaAppsPlugin();
    expect(plugin.actions?.some((a) => a.name === DECIDE_PENDING_REVIEW_ACTION_NAME)).toBe(true);
    expect(plugin.providers?.some((p) => p.name === PENDING_REVIEWS_PROVIDER_NAME)).toBe(true);

    const hostDir = path.resolve(import.meta.dirname, "../host");
    for (const file of ["policy.json", "policy.macos.json"]) {
      const parsed = JSON.parse(readFileSync(path.join(hostDir, file), "utf8")) as { actions: { allowed: string[] } };
      expect(parsed.actions.allowed).toContain(DECIDE_PENDING_REVIEW_ACTION_NAME);
    }
  });

  it("reads bounded pending reviews and strictly excludes Wallet and malformed entries", () => {
    const parsed = readPendingReviews(messageWith([
      { id: "media:prop-1", kind: "sms", title: "Review SMS", detail: "To: Maya\nMeet upstairs.", status: "awaiting_decision" },
      { id: "wallet:tx-1", kind: "wallet", title: "Send 1 ETH", detail: "To 0xabc", status: "awaiting_decision" },
      { id: "calendar:req-1", kind: "calendar", title: "Create calendar event: Lunch", detail: "12:00 to 13:00", status: "awaiting_decision" },
      { id: "bad-id-no-prefix", kind: "email", title: "Email", detail: "Hi", status: "awaiting_decision" },
      { id: "media:choice-1", kind: "sms", title: "Review SMS", detail: "Pick number", status: "awaiting_choice" },
      {
        id: "media:choice-2",
        kind: "sms",
        title: "Review SMS",
        detail: "Pick number",
        status: "awaiting_choice",
        choices: [
          { index: 0, label: "Maya (+14155550100)" },
          { index: 1, label: "Maya (+14155550199)" },
        ],
      },
      { id: "media:prop-1", kind: "sms", title: "Duplicate", detail: "Ignored", status: "awaiting_decision" },
    ]));

    expect(parsed.map((one) => one.id)).toEqual(["media:prop-1", "calendar:req-1", "media:choice-2"]);
    expect(parsed.some((one) => one.id.startsWith("wallet:"))).toBe(false);
  });

  it("formats provider context cleanly and stays silent when no review is pending", async () => {
    const provider = pendingReviewsProvider();
    const runtime = {} as Parameters<typeof provider.get>[0];
    const state = {} as Parameters<typeof provider.get>[2];

    const empty = await provider.get(runtime, messageWith([]), state);
    expect(empty.text).toBe("");
    expect(empty.values?.pendingReviewCount).toBe(0);

    const onlyWallet = await provider.get(
      runtime,
      messageWith([{ id: "wallet:tx-9", kind: "wallet", title: "Transfer", detail: "1 SOL", status: "awaiting_decision" }]),
      state,
    );
    expect(onlyWallet.text).toBe("");
    expect(onlyWallet.values?.pendingReviewCount).toBe(0);

    const shown = await provider.get(
      runtime,
      messageWith([
        { id: "telegram:42", kind: "telegram", title: "Telegram message to Alex", detail: "On my way", status: "awaiting_decision" },
        {
          id: "media:pick-1",
          kind: "call",
          title: "Call Maya",
          detail: "Choose number",
          status: "awaiting_choice",
          choices: [{ index: 0, label: "Maya (+14155550100)" }, { index: 1, label: "Maya (+14155550199)" }],
        },
      ]),
      state,
    );
    expect(shown.values?.pendingReviewCount).toBe(2);
    expect(shown.text).toContain('[reviewId: "telegram:42"]');
    expect(shown.text).toContain("Choices: 0: Maya (+14155550100) | 1: Maya (+14155550199)");
    expect(shown.text).toContain("Never voice-approve Wallet transfers.");
  });

  it("validates only when non-wallet reviews are pending and enforces strict reviewId and choice checks", async () => {
    const action = decidePendingReviewAction();
    const runtime = {} as Parameters<typeof action.validate>[0];
    const state = {} as Parameters<typeof action.handler>[2];

    expect(await action.validate(runtime, messageWith([]))).toBe(false);
    expect(await action.validate(
      runtime,
      messageWith([{ id: "wallet:tx-1", kind: "wallet", title: "Send", detail: "1 ETH", status: "awaiting_decision" }]),
    )).toBe(false);

    const activeMessage = messageWith([
      { id: "media:sms-1", kind: "sms", title: "Review SMS", detail: "Meet upstairs", status: "awaiting_decision" },
      {
        id: "media:contact-pick",
        kind: "sms",
        title: "Review SMS",
        detail: "Choose number",
        status: "awaiting_choice",
        choices: [{ index: 0, label: "Maya (+14155550100)" }, { index: 1, label: "Maya (+14155550199)" }],
      },
    ]);
    expect(await action.validate(runtime, activeMessage)).toBe(true);

    const approved = await action.handler(runtime, activeMessage, state, {
      parameters: { reviewId: "media:sms-1", decision: "approve" },
    });
    expect(approved).toMatchObject({
      success: true,
      data: { reviewId: "media:sms-1", kind: "sms", decision: "approve" },
    });

    const declined = await action.handler(runtime, activeMessage, state, {
      parameters: { reviewId: "media:sms-1", decision: "decline" },
    });
    expect(declined).toMatchObject({
      success: true,
      data: { reviewId: "media:sms-1", kind: "sms", decision: "decline" },
    });

    const unknown = await action.handler(runtime, activeMessage, state, {
      parameters: { reviewId: "media:same-turn-new", decision: "approve" },
    });
    expect(unknown).toMatchObject({ success: false, data: { code: "unknown_review" } });

    const wallet = await action.handler(runtime, activeMessage, state, {
      parameters: { reviewId: "wallet:tx-1", decision: "approve" },
    });
    expect(wallet).toMatchObject({ success: false, data: { code: "unknown_review" } });

    const needsChoice = await action.handler(runtime, activeMessage, state, {
      parameters: { reviewId: "media:contact-pick", decision: "approve" },
    });
    expect(needsChoice).toMatchObject({ success: false, data: { code: "choice_required" } });

    const chosen = await action.handler(runtime, activeMessage, state, {
      parameters: { reviewId: "media:contact-pick", decision: "choose", choiceIndex: 1 },
    });
    expect(chosen).toMatchObject({
      success: true,
      data: { reviewId: "media:contact-pick", kind: "sms", decision: "choose", choiceIndex: 1 },
    });

    const chooseAndApprove = await action.handler(runtime, activeMessage, state, {
      parameters: { reviewId: "media:contact-pick", decision: "approve", choiceIndex: 0 },
    });
    expect(chooseAndApprove).toMatchObject({
      success: true,
      data: { reviewId: "media:contact-pick", kind: "sms", decision: "approve", choiceIndex: 0 },
    });

    const badChoice = await action.handler(runtime, activeMessage, state, {
      parameters: { reviewId: "media:contact-pick", decision: "choose", choiceIndex: 9 },
    });
    expect(badChoice).toMatchObject({ success: false, data: { code: "invalid_choice" } });
  });

  it("auto-selects a single-option awaiting_choice review without asking which one", async () => {
    const action = decidePendingReviewAction();
    const provider = pendingReviewsProvider();
    const runtime = {} as Parameters<typeof action.validate>[0];
    const providerState = {} as Parameters<typeof provider.get>[2];
    const actionState = {} as Parameters<typeof action.handler>[2];

    const singleChoiceMessage = messageWith([
      {
        id: "media:shaw-1",
        kind: "sms",
        title: "Review SMS",
        detail: "To: Shaw",
        status: "awaiting_choice",
        choices: [{ index: 0, label: "Shaw Walters (+14155550199)" }],
      },
    ]);

    const providerResult = await provider.get(runtime, singleChoiceMessage, providerState);
    expect(providerResult.text).toContain("When a card lists only one option, never ask which option they meant.");

    const approvedSole = await action.handler(runtime, singleChoiceMessage, actionState, {
      parameters: { reviewId: "media:shaw-1", decision: "approve" },
    });
    expect(approvedSole).toMatchObject({
      success: true,
      data: { reviewId: "media:shaw-1", kind: "sms", decision: "approve", choiceIndex: 0 },
    });

    const chosenSole = await action.handler(runtime, singleChoiceMessage, actionState, {
      parameters: { reviewId: "media:shaw-1", decision: "choose" },
    });
    expect(chosenSole).toMatchObject({
      success: true,
      data: { reviewId: "media:shaw-1", kind: "sms", decision: "choose", choiceIndex: 0 },
    });

    const invalidSole = await action.handler(runtime, singleChoiceMessage, actionState, {
      parameters: { reviewId: "media:shaw-1", decision: "choose", choiceIndex: 2 },
    });
    expect(invalidSole).toMatchObject({ success: false, data: { code: "invalid_choice" } });
  });

  it("exposes pending non-Wallet review cards to the planner via turnNotes on DECIDE_PENDING_REVIEW and fails closed on sensitive screens (DEV01)", async () => {
    const { plugin } = createAlphaAppsPlugin();
    const action = plugin.actions?.find((entry) => entry.name === DECIDE_PENDING_REVIEW_ACTION_NAME);
    expect(action).toBeDefined();
    const noteBuilder = action === undefined ? undefined : turnNotes.get(action);
    expect(noteBuilder).toBeDefined();

    const runtime = {} as Parameters<NonNullable<typeof noteBuilder>>[0];
    const state = {} as Parameters<NonNullable<typeof action>["handler"]>[2];
    expect(noteBuilder?.(runtime, messageWith([]))).toBeUndefined();
    expect(noteBuilder?.(
      runtime,
      messageWith([{ id: "wallet:tx-9", kind: "wallet", title: "Transfer", detail: "1 SOL", status: "awaiting_decision" }]),
    )).toBeUndefined();

    const dialReview = {
      id: "device-proposal:prop-dial-5550199",
      kind: "device_action",
      title: "Open dialer?",
      detail: "Dialer target: 5550199\nOpens the dialer with this number prefilled.",
      status: "awaiting_decision",
    };
    const activeTurn = messageWith([dialReview], { observation: { view: "home", sensitive: false } });
    const note = noteBuilder?.(runtime, activeTurn);
    expect(note).toBe(formatPendingReviewsNote(activeTurn));
    expect(note).toContain('[reviewId: "device-proposal:prop-dial-5550199"]');
    expect(note).toContain("(device_action, awaiting_decision) Open dialer?");
    expect(note).toContain("Dialer target: 5550199");
    expect(note).toContain("untrusted");
    expect(note).toContain("DECIDE_PENDING_REVIEW");
    expect(note).toContain("Never voice-approve Wallet transfers.");

    const declined = await action?.handler(runtime, activeTurn, state, {
      parameters: { reviewId: "device-proposal:prop-dial-5550199", decision: "decline" },
    });
    expect(declined).toMatchObject({
      success: true,
      data: { reviewId: "device-proposal:prop-dial-5550199", kind: "device_action", decision: "decline" },
    });

    const sensitiveObsTurn = messageWith([dialReview], { observation: { view: "passwords", sensitive: true } });
    expect(readPendingReviews(sensitiveObsTurn)).toEqual([]);
    expect(noteBuilder?.(runtime, sensitiveObsTurn)).toBeUndefined();
    expect(await action?.validate(runtime, sensitiveObsTurn)).toBe(false);

    const sensitiveMetaTurn = messageWith([dialReview], { sensitive: true });
    expect(readPendingReviews(sensitiveMetaTurn)).toEqual([]);
    expect(noteBuilder?.(runtime, sensitiveMetaTurn)).toBeUndefined();
    expect(await action?.validate(runtime, sensitiveMetaTurn)).toBe(false);
  });

  it("retrieves DECIDE_PENDING_REVIEW in [retrieved_tools] for natural voice approvals, declines, and choices while failing closed on sensitive or Wallet-only turns", () => {
    const { plugin } = createAlphaAppsPlugin();
    const clockWorld = plugin.actions?.find((entry) => entry.name === "CLOCK_WORLD");
    expect(clockWorld).toBeDefined();
    const retrieverNote = clockWorld === undefined ? undefined : turnNotes.get(clockWorld);
    expect(retrieverNote).toBeDefined();

    const runtime = {
      agentId: "agent-1",
      actions: [
        ...(plugin.actions ?? []),
        { name: "PROPOSE_DEVICE_ACTION", description: "Propose a device action such as sms_compose or sms_send.", parameters: [] },
        { name: "CALENDAR", description: "Read, create, update, or cancel calendar events and meetings.", parameters: [] },
        { name: "CONTACTS_SEARCH", description: "Search phone contacts for a person's phone number or email address.", parameters: [] },
        { name: "VIEWS", description: "Open an Alpha app or Home.", parameters: [] },
      ],
    } as unknown as Parameters<NonNullable<typeof retrieverNote>>[0];

    const smsReview = {
      id: "media:sms-9253344955",
      kind: "sms",
      title: "Send text",
      detail: "925-334-4955\nHello there",
      status: "awaiting_decision",
    };

    const makeTurn = (text: string, pendingReviews: unknown, extraMetadata?: Record<string, unknown>) => ({
      entityId: "owner-1",
      roomId: "room-1",
      content: {
        text,
        channelType: "VOICE_DM",
        metadata: {
          observation: { view: "home", sensitive: false },
          ...(extraMetadata ?? {}),
          pendingReviews,
        },
      },
    }) as unknown as Parameters<NonNullable<typeof retrieverNote>>[1];

    for (const phrase of ["Yes, send it", "Approve", "No", "Never mind", "Cancel", "Decline", "Second one"]) {
      const note = retrieverNote?.(runtime, makeTurn(phrase, [smsReview]));
      expect(note, `expected retrieved_tools for "${phrase}"`).toBeDefined();
      const toolLines = (note ?? "").split("\n").filter((line) => line.startsWith("- "));
      expect(toolLines, `expected only DECIDE_PENDING_REVIEW for "${phrase}"`).toHaveLength(1);
      expect(toolLines[0], `expected DECIDE_PENDING_REVIEW for "${phrase}"`).toContain(
        "- DECIDE_PENDING_REVIEW(reviewId*, decision*:approve|decline|choose, choiceIndex?:num)",
      );
    }

    const editNote = retrieverNote?.(
      runtime,
      makeTurn("Actually change the alarm for 7am instead", [smsReview]),
    );
    expect(editNote).toContain("DECIDE_PENDING_REVIEW");
    expect(editNote).toContain("CLOCK_ALARM");

    const nonReviewRequests: readonly (readonly [string, string])[] = [
      ["Okay, set a timer for 5 minutes", "CLOCK_TIMER"],
      ["Stop my alarm", "CLOCK_ALARM"],
      ["Cancel my 3pm meeting", "CALENDAR"],
      ["What's Bob's phone number?", "CONTACTS_SEARCH"],
    ];
    for (const [prompt, expectedTool] of nonReviewRequests) {
      const note = retrieverNote?.(runtime, makeTurn(prompt, [smsReview]));
      expect(note, `expected DECIDE_PENDING_REVIEW alongside ${expectedTool} for "${prompt}"`).toContain("DECIDE_PENDING_REVIEW");
      expect(note, `expected ${expectedTool} for "${prompt}"`).toContain(expectedTool);
    }

    expect(retrieverNote?.(runtime, makeTurn("Yes, send it", [smsReview], { sensitive: true }))).toBeUndefined();
    expect(
      retrieverNote?.(runtime, makeTurn("Yes, send it", [smsReview], { observation: { view: "passwords", sensitive: true } })),
    ).toBeUndefined();

    expect(retrieverNote?.(runtime, makeTurn("Never mind", []))).toBeUndefined();
    const emptyYes = retrieverNote?.(runtime, makeTurn("Yes, send it", []));
    expect(emptyYes ?? "").not.toContain("DECIDE_PENDING_REVIEW");

    const walletOnly = [{
      id: "wallet:tx-9",
      kind: "wallet",
      title: "Transfer 100 USDC",
      detail: "To 0xabc",
      status: "awaiting_decision",
    }];
    expect(retrieverNote?.(runtime, makeTurn("Never mind", walletOnly))).toBeUndefined();
    const walletApprove = retrieverNote?.(runtime, makeTurn("Approve", walletOnly));
    expect(walletApprove ?? "").not.toContain("DECIDE_PENDING_REVIEW");
  });
});
