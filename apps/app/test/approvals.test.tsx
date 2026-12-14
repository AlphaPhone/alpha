// @vitest-environment happy-dom
import { Effect } from "effect";
import { afterEach, describe, expect, it } from "vitest";
import { Machine as Approvals, entry, leaseOf } from "../gen/app__approvals.effect.vibe";
import {
  ApprovalDesk,
  fetchPendingApprovals,
  hearMessage,
  recoverPending,
  resetApprovalJournal,
  setApprovalContext,
  submitDirect,
  submitProposal,
} from "../src/approvals/approvals.vibe";
import { classifyOperation, preferenceFromSetting } from "../src/approvals/operation.ts";
import { closeAll, later, only, open, pressOnTop, underAct, until } from "./alpha.tsx";
import { approvalsHarness, deferredExecution } from "./fakes/approvals.ts";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(async () => {
  resetApprovalJournal();
  await closeAll();
});

const approvalMounts = () => only("home", "overlay", "notice");

async function openApprovals(world = scene(), setup?: (harness: ReturnType<typeof approvalsHarness>) => void) {
  const running = await open(world, approvalMounts());
  const harness = approvalsHarness();
  setup?.(harness);
  await running.alpha.runtime.runPromise(Effect.flatMap(ApprovalDesk, (d) => Effect.sync(() => d.setHooks(harness.hooks))));
  return { ...running, world, harness };
}

describe("approvals", () => {
  it('runs one approved action at a time and queues the next (spec/app/approvals/index.md, "Story: One action at a time"; spec/app/approvals/proposal.md, "Story: Decide"; spec/app/approvals/proposal.md, "Story: Have it done once")', async () => {
    const { alpha, world, harness } = await openApprovals();

    const firstExec = deferredExecution();
    const secondExec = deferredExecution();
    const expires = world.now + 60_000;

    await alpha.runtime.runPromise(submitProposal({
      id: 1, proposalId: "prop-1", title: "Send SMS", detail: "Text Alex hi", operation: "Change", available: true, execute: firstExec.execute,
    }, expires, { presentNow: true }));
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, 1).review.showing);

    await pressOnTop("Approve", "approve");
    await until(alpha, alpha.runtime, Approvals, (s) => s.running === 1 && entry(s, 1).stage === "Sent");
    expect(firstExec.started()).toBe(true);

    await alpha.runtime.runPromise(submitProposal({
      id: 2, proposalId: "prop-2", title: "Archive email", detail: "Archive thread 2", operation: "Change", available: true, execute: secondExec.execute,
    }, expires, { presentNow: true }));
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, 2).review.showing);
    await pressOnTop("Approve", "approve");
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, 2).stage === "Claimed");
    expect([firstExec.started(), secondExec.started()]).toEqual([true, false]);

    firstExec.finish("Done");
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, 1).attempt.outcome === "Confirmed" && s.running === 2);
    expect(secondExec.started()).toBe(true);

    secondExec.finish("Done");
    await until(alpha, alpha.runtime, Approvals, (s) => s.running === 0 && entry(s, 2).attempt.outcome === "Confirmed" && entry(s, 2).told);
    expect(harness.journalCalls).toEqual(["prop-1", "prop-2"]);
    expect(harness.claimCalls).toEqual(["prop-1", "prop-2"]);
  });

  it('expires a pending proposal before the owner taps Approve (spec/app/approvals/proposal.md, "Story: Decide"; spec/app/approvals/index.md, "Story: One action at a time")', async () => {
    const { alpha, world, harness } = await openApprovals();

    await alpha.runtime.runPromise(submitProposal({
      id: 10, proposalId: "prop-expire", title: "Delete file", detail: "Remove old report", operation: "Change", available: true,
    }, world.now + 5_000, { presentNow: true }));
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, 10).stage === "Pending" && entry(s, 10).review.showing);

    await later(alpha, 5_000);
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, 10).stage === "Lapsed" && !entry(s, 10).review.showing && entry(s, 10).told);
    expect(harness.claimCalls).toHaveLength(0);
  });

  it('caps direct allow-listed runs at four per message and requires review for the fifth or non-allow-listed (spec/app/approvals/direct.md, "Story: Let Alpha show me things without asking each time"; spec/app/approvals/operation.md, "Story: Know what the agent is asking for")', async () => {
    const { alpha, world } = await openApprovals();

    expect(classifyOperation("phone.emergency")).toBe("EmergencyCall");
    expect(classifyOperation("calendar.glance")).toBe("Glance");
    expect(preferenceFromSetting(undefined)).toBe("Unreadable");

    await alpha.runtime.runPromise(hearMessage(1));
    const expires = world.now + 60_000;
    for (let id = 1; id <= 4; id += 1) {
      const outcome = await alpha.runtime.runPromise(submitDirect({
        id, proposalId: `direct-${id}`, title: `Open ${id}`, detail: "Show app", operation: "Show", available: true,
      }, { message: 1, typed: true, automated: false, expires }));
      expect(outcome).toBe("direct");
      await until(alpha, alpha.runtime, Approvals, (s) => entry(s, id).attempt.outcome === "Confirmed" && s.running === 0);
    }

    const fifth = await alpha.runtime.runPromise(submitDirect({
      id: 5, proposalId: "direct-5", title: "Open 5", detail: "Fifth direct request", operation: "Show", available: true,
    }, { message: 1, typed: true, automated: false, expires }));
    expect(fifth).toBe("proposed");
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, 5).stage === "Pending" && entry(s, 5).review.showing);
  });

  it('forbids emergency calls immediately without creating a claim or execution (spec/app/approvals/proposal.md, "Story: Be asked before Alpha acts"; spec/app/approvals/operation.md, "Story: Know what the agent is asking for")', async () => {
    const { alpha, world, harness } = await openApprovals();

    let executed = false;
    await alpha.runtime.runPromise(submitProposal({
      id: 20,
      proposalId: "emergency-1",
      title: "Call 911",
      detail: "Dial emergency services yourself.",
      operation: "EmergencyCall",
      available: true,
      execute: () => { executed = true; return Promise.resolve("Done"); },
    }, world.now + 60_000));

    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, 20).stage === "Forbidden" && entry(s, 20).told);
    expect(executed).toBe(false);
    expect(harness.claimCalls).toHaveLength(0);
    expect(document.body.textContent).toContain("Dial emergency services yourself");
  });

  it('completes a read lease when approved and cancels leases and cards on owner switch (spec/app/approvals/lease.md, "Story: Get the answer a read was for"; spec/app/approvals/index.md, "Story: Change owner with an approval in hand"; spec/app/approvals/index.md, "Story: Get the answer a read was for")', async () => {
    const { alpha, world } = await openApprovals(scene(), (harness) => harness.setAnswer({ ok: true, answer: "You have 2 meetings today." }));

    const expires = world.now + 60_000;
    await alpha.runtime.runPromise(submitProposal({
      id: 30, proposalId: "read-1", title: "Read notes", detail: "Check meeting notes", operation: "Look", available: true,
    }, expires, { holdLease: true, presentNow: true }));
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, 30).review.showing && leaseOf(s, 30).status === "Held");

    await pressOnTop("Allow read");
    await until(alpha, alpha.runtime, Approvals, (s) => leaseOf(s, 30).status === "Answered");
    const snap = await alpha.runtime.runPromise(Effect.flatMap(ApprovalDesk, (d) => Effect.sync(() => d.snapshot())));
    expect(snap.answers.get(30)).toBe("You have 2 meetings today.");

    await alpha.runtime.runPromise(submitProposal({
      id: 31, proposalId: "read-2", title: "Read inbox", detail: "Check unread mail", operation: "Look", available: true,
    }, expires, { holdLease: true, presentNow: true }));
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, 31).review.showing && leaseOf(s, 31).status === "Held");

    await alpha.runtime.runPromise(setApprovalContext({ signedIn: 2 }));
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, 31).stage === "Lapsed" && leaseOf(s, 31).status === "Dropped");
  });

  it('reads back an in-flight change after a restart before reporting completion, and asks again for what the agent never answered (spec/app/approvals/index.md, "Story: Pick up the cards after a restart"; spec/app/approvals/proposal.md, "Story: Pick up after a restart"; spec/app/approvals/proposal.md, "Story: Have it done once"; spec/app/approvals/lease.md, "A restart leaves an answer that was being completed unconfirmed")', async () => {
    const world = scene();
    const first = await openApprovals(world);

    const heldAnswer = Promise.withResolvers<{ readonly ok: boolean }>();
    await first.alpha.runtime.runPromise(Effect.flatMap(ApprovalDesk, (d) => Effect.sync(() => {
      d.setHooks({ ...first.harness.hooks, continueAnswer: () => heldAnswer.promise });
    })));
    await first.alpha.runtime.runPromise(submitProposal({
      id: 43, proposalId: "read-43", title: "Read meeting notes", detail: "Check the notes", operation: "Look", available: true,
    }, world.now + 60_000, { holdLease: true, presentNow: true }));
    await until(first.alpha, first.alpha.runtime, Approvals, (s) => entry(s, 43).review.showing);
    await pressOnTop("Allow read");
    await until(first.alpha, first.alpha.runtime, Approvals, (s) => entry(s, 43).told && leaseOf(s, 43).status === "Completing");

    const stuckExec = deferredExecution();
    await first.alpha.runtime.runPromise(submitProposal({
      id: 40, proposalId: "change-40", title: "Update event", detail: "Move dinner to 7pm", operation: "Change", available: true, execute: stuckExec.execute,
    }, world.now + 60_000, { presentNow: true }));
    await until(first.alpha, first.alpha.runtime, Approvals, (s) => entry(s, 40).review.showing);
    await pressOnTop("Approve");
    await until(first.alpha, first.alpha.runtime, Approvals, (s) => s.running === 40 && entry(s, 40).stage === "Sent");

    first.harness.setReachable(false);
    let unheardRuns = 0;
    const unheard = { id: 41, proposalId: "change-41", title: "Rename album", detail: "Call it Summer", operation: "Change", available: true } as const;
    const ignored = { id: 42, proposalId: "change-42", title: "Delete draft", detail: "Remove the old draft", operation: "Change", available: true } as const;
    const runUnheard = () => { unheardRuns += 1; return Promise.resolve("Done" as const); };
    await first.alpha.runtime.runPromise(submitProposal({ ...unheard, execute: runUnheard }, world.now + 60_000, { presentNow: true }));
    await until(first.alpha, first.alpha.runtime, Approvals, (s) => entry(s, 41).review.showing);
    await pressOnTop("Approve");
    await until(first.alpha, first.alpha.runtime, Approvals, (s) => entry(s, 41).stage === "Approved");
    await first.alpha.runtime.runPromise(submitProposal(ignored, world.now + 60_000, { presentNow: true }));
    await until(first.alpha, first.alpha.runtime, Approvals, (s) => entry(s, 42).review.showing);
    // spec/app/approvals/proposal.md, "Story: Decide"
    await pressOnTop("Decline", "decline");
    await until(first.alpha, first.alpha.runtime, Approvals, (s) => entry(s, 42).stage === "Declined");
    const unanswered = await first.alpha.runtime.runPromise(Effect.flatMap(Approvals, (m) => m.get()));
    expect([entry(unanswered, 41).stage, entry(unanswered, 42).told, unheardRuns, first.harness.claimCalls]).toEqual(["Approved", false, 0, ["read-43", "change-40", "change-41"]]);

    await first.close();
    heldAnswer.resolve({ ok: false });

    const second = await open(world, approvalMounts());
    await until(second.alpha, second.alpha.runtime, Approvals, (s) => leaseOf(s, 43).status === "Unconfirmed");
    const harness2 = approvalsHarness();
    harness2.setWaiting([]);
    let readBackCount = 0;
    await second.alpha.runtime.runPromise(Effect.flatMap(ApprovalDesk, (d) => Effect.sync(() => {
      d.setHooks(harness2.hooks);
      d.register({
        id: 40,
        proposalId: "change-40",
        title: "Update event",
        detail: "Move dinner to 7pm",
        operation: "Change",
        available: true,
        readBack: () => { readBackCount += 1; return Promise.resolve("Done"); },
      });
      d.register({ ...unheard, execute: runUnheard });
      d.register(ignored);
    })));
    await second.alpha.runtime.runPromise(recoverPending());
    await second.alpha.runtime.runPromise(fetchPendingApprovals(false));
    await until(second.alpha, second.alpha.runtime, Approvals, (s) => entry(s, 40).stage === "Reconciling" && entry(s, 40).attempt.outcome === "Confirmed" && entry(s, 40).told);
    expect(readBackCount).toBe(1);
    await until(second.alpha, second.alpha.runtime, Approvals, (s) => entry(s, 41).attempt.outcome === "Confirmed" && entry(s, 41).told && entry(s, 42).told);
    expect([unheardRuns, harness2.claimCalls, harness2.toldCalls.filter((told) => told === "change-42")]).toEqual([1, ["change-41"], ["change-42"]]);
  });

  it('refuses a duplicate proposal before it can replace what I reviewed (spec/app/approvals/index.md, "Story: One action at a time")', async () => {
    const { alpha, world, harness } = await openApprovals();
    const first = { id: 81, proposalId: "first", title: "Rename", detail: "Rename a file", operation: "Change", available: true } as const;
    const expires = world.now + 60_000;
    let invoked = "";
    const request = (label: string) => ({ ...first, execute: () => { invoked = label; return Promise.resolve("Done" as const); } });
    expect(await alpha.runtime.runPromise(submitProposal(request("original"), expires, { presentNow: true }))).toBe(true);
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, first.id).review.showing);
    const other = { ...request("replacement"), proposalId: "other" };
    expect(await alpha.runtime.runPromise(submitProposal(other, expires))).toBe(false);
    expect(await alpha.runtime.runPromise(submitDirect(other, { message: 1, typed: true, automated: false, expires }))).toBe("rejected");
    expect(await alpha.runtime.runPromise(submitProposal({ ...first, id: 82 }, expires))).toBe(false);
    await pressOnTop("Approve");
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, first.id).told);
    expect([invoked, harness.claimCalls]).toEqual(["original", ["first"]]);
  });

  it('withholds an interrupted review until the bound proposal is listed again (spec/app/approvals/index.md, "Story: Pick up the cards after a restart")', async () => {
    const first = await openApprovals();
    const item = { id: 83, proposalId: "real-key", title: "Archive thread", detail: "Thread 2", operation: "Change", available: true } as const;
    const expires = first.world.now + 60_000;
    await first.alpha.runtime.runPromise(submitProposal(item, expires, { presentNow: true }));
    await until(first.alpha, first.alpha.runtime, Approvals, (s) => entry(s, item.id).review.showing);
    await first.close();

    const { alpha, harness } = await openApprovals(first.world);
    await until(alpha, alpha.runtime, Approvals, (s) => s.interrupted.includes(item.id));
    expect(document.querySelector('button[aria-label="Close approval"]')).toBeNull();
    expect(await alpha.runtime.runPromise(submitProposal({ ...item, proposalId: "different" }, expires))).toBe(false);
    const desk = await alpha.runtime.runPromise(ApprovalDesk);
    expect(desk.detail(item.id)).toBeUndefined();
    expect(desk.register(item)).toBe(true);
    expect(await alpha.runtime.runPromise(fetchPendingApprovals(true))).toBe(false);
    expect(document.querySelector('button[aria-label="Close approval"]')).toBeNull();
    harness.setWaiting([item.proposalId]);
    expect(await alpha.runtime.runPromise(fetchPendingApprovals())).toBe(true);
    await until(alpha, alpha.runtime, Approvals, (s) => !s.interrupted.includes(item.id));
    expect(await alpha.runtime.runPromise(fetchPendingApprovals())).toBe(false);
    await pressOnTop("Decline");
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, item.id).told);
    expect([harness.toldCalls, harness.claimCalls]).toEqual([["real-key"], []]);
  });

  it('drops a waiting list that returned after protection changed (spec/app/approvals/index.md, "Story: Pick up the cards after a restart")', async () => {
    const { alpha, world, harness } = await openApprovals();
    const asked = Promise.withResolvers<void>();
    const reply = Promise.withResolvers<readonly string[]>();
    const desk = await alpha.runtime.runPromise(ApprovalDesk);
    desk.setHooks({ ...harness.hooks, listWaiting: () => { asked.resolve(); return reply.promise; } });
    const item = { id: 84, proposalId: "pending", title: "Archive", detail: "Thread 4", operation: "Change", available: true } as const;
    await alpha.runtime.runPromise(submitProposal(item, world.now + 60_000, { presentNow: true }));
    expect(await alpha.runtime.runPromise(fetchPendingApprovals())).toBe(true);
    await asked.promise;
    await alpha.runtime.runPromise(setApprovalContext({ protectedScreen: true }));
    await alpha.runtime.runPromise(setApprovalContext({ protectedScreen: false }));
    reply.resolve([]);
    await until(alpha, alpha.runtime, Approvals, (s) => s.waiting.status === "Failed");
    const state = await alpha.runtime.runPromise(Approvals.use((m) => m.get()));
    expect([entry(state, 84).stage, entry(state, 84).review.showing, harness.claimCalls]).toEqual(["Pending", false, []]);
    expect(await alpha.runtime.runPromise(fetchPendingApprovals())).toBe(false);
  });

  it('declines the proposal from the single header Close button (spec/app/approvals/proposal.md, "Story: Decide"; spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone")', async () => {
    const { alpha, world } = await openApprovals();

    await alpha.runtime.runPromise(submitProposal({
      id: 51,
      proposalId: "prop-header-close",
      title: "Send an unusually long confirmation title that should never collide with the close button",
      detail: "Confirm this action",
      operation: "Change",
      available: true,
    }, world.now + 60_000, { presentNow: true }));
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, 51).review.showing);

    const dialog = document.querySelector<HTMLElement>('[role="dialog"]');
    expect(dialog).not.toBeNull();
    const closeButtons = dialog?.querySelectorAll<HTMLButtonElement>('button[aria-label="Close approval"]');
    expect(closeButtons?.length).toBe(1);
    expect(dialog?.firstElementChild?.contains(closeButtons?.[0] ?? null)).toBe(true);

    await pressOnTop("Close approval");
    await until(alpha, alpha.runtime, Approvals, (s) => entry(s, 51).stage === "Declined" && !entry(s, 51).review.showing);
  });
});
