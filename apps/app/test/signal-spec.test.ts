import { describe, expect, it } from "vitest";
import * as Cards from "../gen/app__home__cards.ts";
import {
  signalAlphaContextAllowed,
  signalAnswerConfirmed,
  signalComposerReady,
  signalMayAnswer,
  signalMayVerifyIdentity,
  signalTransferMayMatch,
  signalBridgeAdmits,
  signalChatBefore,
  signalChatBehind,
  signalMayMarkListed,
  signalNoticeOpens,
  signalOffered,
  signalPrimaryCanLinkCompanion,
  signalProposalDispatches,
  signalSearchGoesOut,
  signalSearchWait,
  signalSensitiveSurface,
  signalShowsChats,
  signalShowsOnboardingHub,
} from "../gen/app__signal.ts";
import { fromAreas, others } from "../src/home/cards.vibe";
import { boundedMessagingContext, createMessagingBridge } from "../src/messaging/bridge.vibe";
import { choicesDocument, fresh } from "../src/platform/preferenceDocuments.vibe";
import { viewOrder } from "../src/shell/order.ts";
import { viewHasHeader, views } from "../src/shell/views.tsx";
import {
  compareSignalChats,
  normalizeSignalRoutePath,
  proposalActionLabel,
  proposalOutcomeMessage,
  signalLinkFingerprint,
  signalReceiptTick,
  safetyQrBytes,
  signalTroubleMessage,
} from "../src/signal/helpers.ts";

describe('Signal (spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "Story: Protect the local Signal bridge and agent send proposals"; spec/app/signal/index.md, "Story: Open Signal from its notice"; spec/app/signal/index.md, "Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone"; spec/app/signal/index.md, "Story: Share bounded Signal context with Ask Alpha only on non-sensitive authenticated views")', () => {
  it('enforces Signal shell registration, bridge context privacy, Home card ordering, loopback auth, approval gating, sensitive-surface shielding, companion-link gating, and notice rules (spec/app/signal/index.md, "The chats show only while the agent says the account is linked, and linking shows otherwise"; spec/app/signal/index.md, "Signal says it is not on the phone while the agent answers that it has no Signal, instead of waiting for a link"; spec/app/signal/index.md, "The open chat is read again when its row in the list names a newer message than the chat shows"; spec/app/signal/index.md, "A search goes to the agent once typing pauses, and clearing it shows the chats at once"; spec/app/signal/index.md, "The Android Signal bridge admits a request only from loopback with the matching per-launch bearer token"; spec/app/signal/index.md, "An agent-proposed Signal send dispatches only after the owner explicitly approves a pending proposal"; spec/app/signal/index.md, "A Signal notice opens its chat while the account is linked and the list holds the chat; any other opens the chats, above which the agent\'s proposal waits"; spec/app/signal/index.md, "Any unauthenticated onboarding, safety-number, companion-linking, or migration surface is marked sensitive and withholds ambient context"; spec/app/signal/index.md, "Only a primary authenticated Signal device offers companion device linking on the phone"; spec/app/signal/index.md, "The onboarding hub offers linking and shows which setup paths the current provider supports"; spec/app/signal/index.md, "Ask Alpha receives Signal context only when authenticated, not on a sensitive surface, and Signal sharing is allowed")', () => {
    for (const open of [false, true]) {
      for (const same of [false, true]) {
        for (const valid of [false, true]) {
          expect(signalMayVerifyIdentity(open, same, valid)).toBe(open && same && valid);
          expect(signalTransferMayMatch(open, valid, same)).toBe(open && same && valid);
        }
      }
    }
    const known = {
      chat: "aci:elena",
      digits60: "272118869461206461925804777114775942157899894487988143090366",
      fingerprint: "CAISIgogdvBHyjr9sTpq6uGmCcW20y7xDJ4gpGvL1qMFTlq+R7IaIgogFKYOs2vlJVXEtpbLzd72ElJGPRDrq6bsn/AeQ0j6wQA=",
      state: "Unverified" as const,
    };
    expect(safetyQrBytes(known)).toEqual(new Uint8Array(Buffer.from(known.fingerprint, "base64")));
    expect(safetyQrBytes({ ...known, digits60: "0".repeat(60) })).toBeUndefined();
    expect(safetyQrBytes({ ...known, fingerprint: "b".repeat(32) })).toBeUndefined();
    expect(safetyQrBytes({ ...known, fingerprint: "0".repeat(32) })).toBeUndefined();
    expect(viewOrder).toContain("Signal");
    expect(views.Signal.label).toBe("Signal");
    expect(viewHasHeader("Signal")).toBe(true);
    expect(fresh.shares).toContain("SignalContext");
    expect(choicesDocument(undefined, JSON.stringify({ askBeforeAgentActions: false }))?.shares).toContain("SignalContext");

    const bridge = createMessagingBridge();
    bridge.publishHomeCard("Signal", {
      connected: true,
      unread: 2,
      mentions: 1,
      rows: [{ title: "Sam", detail: "Ping" }],
      current: true,
    });
    const told = others(fromAreas.snapshot(), false, 0, bridge.snapshot().cards.Telegram, bridge.snapshot().cards.Slack, bridge.snapshot().cards.Signal);
    expect(Cards.row(Cards.initial, 0, told)).toEqual(["SignalCard"]);
    expect(Cards.opens("SignalCard")).toBe("Signal");

    expect(
      boundedMessagingContext({
        platform: "signal",
        authenticated: false,
        sensitive: true,
        pane: "auth",
        accountLabel: "Sam",
        recentMessages: [{ id: "1", sender: "Sam", at: 1, text: "secret", isOwn: false }],
      }),
    ).toBeUndefined();
    expect(
      boundedMessagingContext({
        platform: "signal",
        authenticated: true,
        sensitive: false,
        pane: "conversation",
        accountLabel: "Sam",
        recentMessages: [{ id: "1", sender: "Sam", at: 1, text: "hello", isOwn: false }],
      })?.platform,
    ).toBe("signal");

    expect(signalShowsChats("Authenticated")).toBe(true);
    expect(signalShowsChats("ModeChoice")).toBe(false);
    expect(signalOffered(200)).toBe(true);
    expect(signalOffered(404)).toBe(false);
    expect(signalChatBehind(200, 100)).toBe(true);
    expect(signalChatBehind(100, 100)).toBe(false);
    expect(signalChatBefore(true, false, 100, false, false, 999)).toBe(true);
    expect(signalChatBefore(true, true, 999, true, false, 100)).toBe(false);
    expect(signalChatBefore(false, false, 500, false, false, 200)).toBe(true);
    expect(signalChatBefore(false, false, 200, false, false, 500)).toBe(false);
    expect(signalMayMarkListed(true, 1_760_000_010_000)).toBe(true);
    expect(signalMayMarkListed(false, 1_760_000_010_000)).toBe(false);
    expect(signalMayMarkListed(true, 0)).toBe(false);
    expect(signalSearchWait("")).toBe(0);
    expect(signalSearchWait("alice")).toBeGreaterThan(0);
    expect(signalSearchGoesOut(3, 3)).toBe(true);
    expect(signalSearchGoesOut(2, 3)).toBe(false);
    expect(signalBridgeAdmits(true, true, true, true)).toBe(true);
    expect(signalBridgeAdmits(false, true, true, true)).toBe(false);
    expect(signalBridgeAdmits(true, false, true, true)).toBe(false);
    expect(signalBridgeAdmits(true, true, false, true)).toBe(false);
    expect(signalBridgeAdmits(true, true, true, false)).toBe(false);
    expect(signalComposerReady(false, 1)).toBe(false);
    expect(signalComposerReady(true, 0)).toBe(false);
    expect(signalComposerReady(true, 4096)).toBe(true);
    expect(signalComposerReady(true, 4097)).toBe(false);
    expect(signalMayAnswer(true, false)).toBe(true);
    expect(signalMayAnswer(false, false)).toBe(false);
    expect(signalMayAnswer(true, true)).toBe(false);
    expect(signalAnswerConfirmed(true, true, "Delivered")).toBe(true);
    expect(signalAnswerConfirmed(true, false, "NotDelivered")).toBe(true);
    expect(signalAnswerConfirmed(false, true, "Delivered")).toBe(false);
    for (const receipt of ["NotDelivered", "Stale", "Unsure", "Untold"]) {
      expect(signalAnswerConfirmed(true, true, receipt)).toBe(false);
    }
    expect(signalProposalDispatches(true, true)).toBe(true);
    expect(signalProposalDispatches(true, false)).toBe(false);
    expect(signalProposalDispatches(false, true)).toBe(false);
    expect(signalNoticeOpens(true, true, true)).toBe("SignalOpensChat");
    expect(signalNoticeOpens(true, true, false)).toBe("SignalOpensChats");
    expect(signalNoticeOpens(false, true, true)).toBe("SignalOpensChats");

    expect(signalSensitiveSurface("ModeChoice", false, false, false)).toBe(true);
    expect(signalSensitiveSurface("Authenticated", true, false, false)).toBe(true);
    expect(signalSensitiveSurface("Authenticated", false, true, false)).toBe(true);
    expect(signalSensitiveSurface("Authenticated", false, false, true)).toBe(true);
    expect(signalSensitiveSurface("Authenticated", false, false, false)).toBe(false);

    expect(signalPrimaryCanLinkCompanion("Authenticated", "PrimaryDevice")).toBe(true);
    expect(signalPrimaryCanLinkCompanion("Authenticated", "LinkedDevice")).toBe(false);
    expect(signalPrimaryCanLinkCompanion("ModeChoice", "PrimaryDevice")).toBe(false);

    expect(signalShowsOnboardingHub(200, "ModeChoice")).toBe(true);
    expect(signalShowsOnboardingHub(404, "ModeChoice")).toBe(false);
    expect(signalShowsOnboardingHub(200, "Authenticated")).toBe(false);

    expect(signalAlphaContextAllowed(true, false, true)).toBe(true);
    expect(signalAlphaContextAllowed(true, true, true)).toBe(false);
    expect(signalAlphaContextAllowed(true, false, false)).toBe(false);
    expect(signalAlphaContextAllowed(false, false, true)).toBe(false);
    expect(
      boundedMessagingContext({
        platform: "signal",
        authenticated: true,
        sensitive: signalSensitiveSurface("Authenticated", true, false, false),
        pane: "conversation",
        accountLabel: "Sam",
        recentMessages: [{ id: "2", sender: "Sam", at: 2, text: "safety number", isOwn: false }],
      }),
    ).toBeUndefined();
  });

  it("formats distinct receipt ticks, clean grouped device fingerprints, action-specific proposal labels, and jargon-free errors", () => {
    expect(signalReceiptTick("sent")).toEqual({ kind: "sent", label: "Sent", checks: 1, filled: false });
    expect(signalReceiptTick("delivered")).toEqual({ kind: "delivered", label: "Delivered", checks: 2, filled: false });
    expect(signalReceiptTick("read")).toEqual({ kind: "read", label: "Read", checks: 2, filled: true });

    const fp = signalLinkFingerprint("sgnl://linkdevice?uuid=desk-99&pub_key=pubKeyCompanion99");
    expect(fp).not.toMatch(/uuid:|key:/i);
    expect(fp).toMatch(/^[A-Z0-9]{4}(?: [A-Z0-9]{1,4})+$/);

    expect(proposalActionLabel("SendText")).toBe("Send");
    expect(proposalActionLabel("ReplyText")).toBe("Reply");
    expect(proposalActionLabel("React")).toBe("React");
    expect(proposalActionLabel("EditMsg")).toBe("Edit");
    expect(proposalActionLabel("ManageGroup")).toBe("Apply");

    expect(proposalOutcomeMessage("SetTimer", "NotDelivered")).toContain("disappearing timer");
    expect(proposalOutcomeMessage("SetTimer", "Stale")).not.toContain("send this message");

    for (const trouble of ["InvalidPhone", "CaptchaRequired", "InvalidLinkUri", "TransferSasMismatch"] as const) {
      const msg = signalTroubleMessage(trouble) ?? "";
      expect(msg).not.toMatch(/E\.164|signalcaptcha:\/\/|sgnl:\/\/|SAS/);
    }

    expect(normalizeSignalRoutePath("/api/signal/account/chats/aci%3Aalice/archive")).toBe("/api/signal/account/chats/aci:alice/archive");
    expect(normalizeSignalRoutePath("/api/signal/account/chats/group%3Ateam_1/mute")).toBe("/api/signal/account/chats/group:team_1/mute");
    expect(normalizeSignalRoutePath("/api/signal/account/chats/note%3Aself/pin")).toBe("/api/signal/account/chats/note:self/pin");
    expect(normalizeSignalRoutePath("/api/signal/account/chats/%2B14155550199/archive")).toBe("/api/signal/account/chats/+14155550199/archive");
    expect(normalizeSignalRoutePath("/api/signal/account/history?chat=aci%3Aalice&limit=50")).toBe("/api/signal/account/history?chat=aci%3Aalice&limit=50");
    expect(normalizeSignalRoutePath("/api/signal/account/chats/bad%2Fchat/archive")).toBe("/api/signal/account/chats/bad%2Fchat/archive");

    const baseChat = {
      kind: "DirectChat" as const,
      unread: 0,
      muted: false,
      blocked: false,
      requestState: "Accepted" as const,
      safetyState: "Unverified" as const,
      disappearingSeconds: 0 as const,
      isMember: true,
      isAdmin: false,
      adminOnly: false,
    };
    const ordered = [
      { ...baseChat, chat: "aci:old-unpinned", title: "Old", pinned: false, archived: false, lastMessage: { id: 1, chat: "aci:old-unpinned", senderId: "aci:old-unpinned", timestamp: 100, text: "hi", out: false, reactions: [] } },
      { ...baseChat, chat: "aci:old-pinned", title: "Old Pin", pinned: true, archived: false, lastMessage: { id: 2, chat: "aci:old-pinned", senderId: "aci:old-pinned", timestamp: 200, text: "pin1", out: false, reactions: [] } },
      { ...baseChat, chat: "aci:new-unpinned", title: "New", pinned: false, archived: false, lastMessage: { id: 3, chat: "aci:new-unpinned", senderId: "aci:new-unpinned", timestamp: 500, text: "latest", out: true, reactions: [] } },
      { ...baseChat, chat: "aci:new-pinned", title: "New Pin", pinned: true, archived: false, lastMessage: { id: 4, chat: "aci:new-pinned", senderId: "aci:new-pinned", timestamp: 400, text: "pin2", out: true, reactions: [] } },
    ].sort(compareSignalChats);
    expect(ordered.map((c) => c.chat)).toEqual(["aci:new-pinned", "aci:old-pinned", "aci:new-unpinned", "aci:old-unpinned"]);
  });
});
