// @vitest-environment happy-dom
import { inboxOperationKey } from "@elizaos/plugin-inbox-client";
import { type Context, Effect, type ManagedRuntime, type Stream } from "effect";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import * as Mailbox from "../gen/app__inbox.effect.vibe";
import * as Access from "../gen/app__inbox__access.ts";
import * as Drafts from "../gen/app__inbox__drafts.effect.vibe";
import * as Letter from "../gen/app__inbox__letter.ts";
import * as Marking from "../gen/app__inbox__marking.effect.vibe";
import { mayClaimMailTap } from "../gen/app__inbox__notices.ts";
import * as Sending from "../gen/app__inbox__sending.effect.vibe";
import * as Shelf from "../gen/app__inbox__shelf.ts";
import { waiting } from "../src/home/waiting.vibe";
import { Letters, backFromDraft, begin, keepOpenDraft, nothing } from "../src/inbox/composer.vibe";
import { Mail } from "../src/inbox/gmail.vibe";
import inbox from "../src/inbox/index.tsx";
import { sameTap } from "../src/inbox/notice-reader.vibe";
import { grantOf } from "../src/inbox/notices.vibe";
import { From, untimed } from "../src/runtime/index.vibe";
import { closeAll, drawn, later, only, open, openOver, underAct, until } from "./alpha.tsx";
import { account as fakeAccount } from "./fakes/cloud.ts";
import { type Scene, scene, services } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

underAct();
afterEach(async () => {
  await closeAll();
  waiting.reset();
  localStorage.clear();
  sessionStorage.clear();
});

const FULL_CAPS = [
  "google.basic_identity",
  "google.gmail.triage",
  "google.gmail.manage",
  "google.gmail.send",
] as const;

const READ_ONLY_CAPS = [
  "google.basic_identity",
  "google.gmail.triage",
] as const;

async function openInboxRuntime(world: Scene) {
  const mounted = await open(world, only("view:Inbox", "notice"));
  const runtime = inbox.runtime(mounted.alpha);
  const wait = async <I, S>(
    key: Context.Key<I, { readonly get: () => Effect.Effect<S>; readonly changes: Stream.Stream<S> }>,
    matches: (state: S) => boolean,
  ): Promise<S> => {
    await until(mounted.alpha, runtime as ManagedRuntime.ManagedRuntime<I, unknown>, key, matches);
    return (runtime as ManagedRuntime.ManagedRuntime<I, unknown>).runPromise(Effect.flatMap(key, (machine) => machine.get()));
  };
  return { ...mounted, runtime, wait };
}

/** Let resident zipLatest watchers (such as operations.told) drain prior draft changes before opening a review. */
async function syncDraftWatchers<R>(runtime: ManagedRuntime.ManagedRuntime<R, unknown>) {
  await drawn(() => runtime.runPromise(Effect.repeat(Effect.yieldNow, { times: 20 })));
}

async function openLoadedInbox(customize?: (world: Scene) => void) {
  const world = scene();
  customize?.(world);
  const opened = await openInboxRuntime(world);
  const loaded = await opened.wait(Mailbox.Machine, (s) => s.list.status === "Loaded");
  const accountId = loaded.selected.account;
  return { ...opened, world, loaded, accountId, access: Mailbox.accessOf(loaded, accountId) };
}

type Capability = (typeof FULL_CAPS)[number];

async function openTwoAccounts(
  first: { readonly email: string; readonly connection: string; readonly capabilities: readonly Capability[] },
  second: { readonly email: string; readonly connection: string; readonly capabilities: readonly Capability[] },
) {
  const world = scene();
  world.inbox.googleAccounts = [
    { email: first.email, connection: first.connection, capabilities: [...first.capabilities] },
    { email: second.email, connection: second.connection, capabilities: [...second.capabilities] },
  ];
  const opened = await openInboxRuntime(world);
  const loaded = await opened.wait(Mailbox.Machine, (s) => s.accounts.status === "Loaded" && s.connected.length === 2);
  return { ...opened, world, loaded };
}

async function composeAndKeepFreshDraft(
  runtime: ReturnType<typeof inbox.runtime>,
  accountId: number,
  draftId: number,
  fields: { readonly to: readonly string[]; readonly subject: string; readonly text: string },
) {
  expect(await runtime.runPromise(begin({ kind: "Fresh", account: accountId }))).toBe(true);
  await runtime.runPromise(
    Letters.use((letters) =>
      Effect.sync(() => {
        letters.set(draftId, { ...nothing, to: [...fields.to], subject: fields.subject, text: fields.text });
      }),
    ),
  );
  await runtime.runPromise(
    Drafts.Machine.use((m) => m.send({ type: "addRecipient", now: untimed, draft: draftId, valid: true }, From.owner)),
  );
  const kept = await runtime.runPromise(keepOpenDraft(await runtime.runPromise(Drafts.Machine.use((m) => m.get()))));
  if (!kept) throw new Error("expected fresh draft to be kept on phone");
  await syncDraftWatchers(runtime);
  return kept;
}

describe("Inbox story specifications", () => {
  it('expires a native tap before it can cross a mailbox visit (spec/app/inbox/notices.md, "Story: Open my message from a notice")', () => {
    const tap = {
      token: "one", grantId: "mail", credentialId: "session", userId: "owner",
      generation: "1", messageId: "message", threadId: "thread", question: true,
    };
    const canClaim = (pending: typeof tap | null, age: number, reader = true) =>
      mayClaimMailTap(sameTap(tap, pending), reader, age);
    expect(canClaim({ ...tap }, 0)).toBe(true);
    expect(canClaim({ ...tap }, 29_999)).toBe(true);
    expect(canClaim(tap, 30_000)).toBe(false);
    expect(canClaim(tap, -1)).toBe(false);
    expect(canClaim(tap, 1, false)).toBe(false);
    expect(canClaim(null, 1)).toBe(false);
    for (const changed of [
      { token: "other" }, { generation: "2" }, { credentialId: "new" }, { userId: "other" },
      { grantId: "other" }, { messageId: "new" }, { threadId: "other" }, { question: false },
    ]) expect(canClaim({ ...tap, ...changed }, 1)).toBe(false);
  });

  it('keeps an explicit unread choice before any automatic open (spec/app/inbox/marking.md, "Story: Mark mail read or unread")', async () => {
    const { runtime, wait, loaded, accountId, access, world } = await openLoadedInbox();
    const first = runtime.runSync(Mail).incoming(loaded)[0];
    const message = first.message;
    const mark = { type: "mark", access, account: accountId, message } as const;
    await runtime.runPromise(Marking.Machine.use((m) => m.send({ ...mark, unread: false }, From.owner)));
    const read = await wait(Marking.Machine, (s) => s.attempt.outcome === "Confirmed");
    expect(read.opened).not.toContain(message);
    await runtime.runPromise(Marking.Machine.use((m) => m.send({ ...mark, unread: true }, From.owner)));
    const restored = await wait(Marking.Machine, (s) => s.unread && s.attempt.outcome === "Confirmed");
    expect(Marking.canOpenedUnread(restored, access, accountId, message)).toBe(false);
    expect(Marking.canMark(restored, access, accountId, message, "Owner")).toBe(true);
    expect(world.inbox.changes).toEqual([`mark-read ${first.card.id}`, `mark-unread ${first.card.id}`]);
  });

  it('keeps only the confirmed part of a reviewed unread selection (spec/app/inbox/marking.md, "Story: Mark mail read or unread")', async () => {
    const { runtime, wait, loaded, accountId, access, world } = await openLoadedInbox();
    const [first, second] = runtime.runSync(Mail).incoming(loaded);
    const prepare = () => runtime.runPromise(Sending.Machine.use((m) => m.send({
      type: "prepareChange", kind: "MarkUnread", access, account: accountId,
      messages: [first.message, second.message], revision: loaded.revision, history: 1, fresh: true,
    }, From.owner)));
    await prepare();
    await runtime.runPromise(Sending.Machine.use((m) => m.send({ type: "cancel" }, From.owner)));
    expect(world.inbox.changes).toEqual([]);
    expect((await runtime.runPromise(Marking.Machine.use((m) => m.get()))).opened).toEqual([]);
    world.inbox.loseLabelReplyFor = second.card.id;
    await prepare();
    await runtime.runPromise(Sending.Machine.use((m) => m.send({ type: "confirm", revision: loaded.revision, access, now: untimed }, From.owner)));
    await wait(Sending.Machine, (s) => s.attempt.outcome === "Unknown");
    const marks = await runtime.runPromise(Marking.Machine.use((m) => m.get()));
    expect(marks.opened).toEqual([first.message]);
    expect(world.inbox.changes).toEqual([`mark-unread ${first.card.id}`, `mark-unread ${second.card.id}`]);
  });

  it('keeps uncertain marks separate for identical Gmail IDs in two grants (spec/app/inbox/marking.md, "Story: Mark mail read or unread")', async () => {
    const { runtime, wait, world, loaded } = await openTwoAccounts(
      { email: "first@example.test", connection: "first", capabilities: FULL_CAPS },
      { email: "second@example.test", connection: "second", capabilities: FULL_CAPS },
    );
    const [a, b] = loaded.connected;
    const select = async (account: number) => {
      await runtime.runPromise(Mailbox.Machine.use((m) => m.send({ type: "chooseAccount", account })));
      const list = await wait(Mailbox.Machine, (s) => s.selected.account === account && s.list.status === "Loaded");
      return runtime.runSync(Mail).incoming(list)[0];
    };
    const first = await select(a.account);
    world.inbox.loseLabelReplyFor = first.card.id;
    await runtime.runPromise(Marking.Machine.use((m) => m.send({
      type: "mark", account: a.account, access: Mailbox.accessOf(loaded, a.account), message: first.message, unread: true,
    }, From.owner)));
    await wait(Marking.Machine, (s) => s.doubtful.includes(first.message));
    const other = await select(b.account);
    await syncDraftWatchers(runtime);
    expect(other.card.id).toBe(first.card.id);
    expect(other.message).not.toBe(first.message);
    const state = await runtime.runPromise(Marking.Machine.use((m) => m.get()));
    expect(state.doubtful).toEqual([first.message]);
    expect(Marking.canMark(state, Mailbox.accessOf(loaded, b.account), b.account, other.message, "Owner")).toBe(true);
    await select(a.account);
    await wait(Marking.Machine, (s) => s.doubtful.length === 0);
    expect(world.inbox.changes).toHaveLength(1);
  });

  it('requires a fresh list started after an uncertain mark (spec/app/inbox/marking.md, "Story: Mark mail read or unread")', async () => {
    const { runtime, wait, loaded, accountId, access, world } = await openLoadedInbox();
    const first = runtime.runSync(Mail).incoming(loaded)[0];
    const reply = Promise.withResolvers<void>();
    const reads = world.inbox.pageReads.length;
    world.inbox.pageReply = reply.promise;
    try {
      await runtime.runPromise(Mailbox.Machine.use((m) => m.send({ type: "refresh" })));
      await vi.waitFor(() => expect(world.inbox.pageReads.length).toBeGreaterThan(reads));
      world.inbox.loseLabelReplyFor = first.card.id;
      await runtime.runPromise(Marking.Machine.use((m) => m.send({
        type: "mark", account: accountId, message: first.message, unread: true, access,
      }, From.owner)));
      await wait(Marking.Machine, (s) => s.doubtful.includes(first.message));
    } finally {
      delete world.inbox.pageReply;
      reply.resolve();
    }
    await wait(Mailbox.Machine, (s) => s.list.status === "Loaded" && s.list.ticket > loaded.list.ticket);
    await syncDraftWatchers(runtime);
    const pending = await runtime.runPromise(Marking.Machine.use((m) => m.get()));
    expect(Marking.canMark(pending, access, accountId, first.message, "Owner")).toBe(false);
    await runtime.runPromise(Mailbox.Machine.use((m) => m.send({ type: "refresh" })));
    const ready = await wait(Marking.Machine, (s) => s.doubtful.length === 0);
    expect(Marking.canMark(ready, access, accountId, first.message, "Owner")).toBe(true);
    expect(world.inbox.changes).toHaveLength(1);
  });

  it('enforces read prerequisite, separate send and change consents, and account scoping (spec/app/inbox/access.md, "Story: Do only what the grant allows")', async () => {
    const { runtime, wait, loaded } = await openTwoAccounts(
      { email: "reader@example.test", connection: "conn-ro", capabilities: READ_ONLY_CAPS },
      { email: "sender@example.test", connection: "conn-full", capabilities: FULL_CAPS },
    );

    const roLink = loaded.connected[0];
    const fullLink = loaded.connected[1];
    const roAccess = Mailbox.accessOf(loaded, roLink.account);
    const fullAccess = Mailbox.accessOf(loaded, fullLink.account);

    expect(Access.allowsFor(roAccess, roLink.account, "Reading")).toBe(true);
    expect(Access.allowsFor(roAccess, roLink.account, "Sending")).toBe(false);
    expect(Access.allowsFor(roAccess, roLink.account, "Changing")).toBe(false);
    expect(Access.allowsFor(fullAccess, roLink.account, "Reading")).toBe(false);
    expect(Access.allowsFor(fullAccess, fullLink.account, "Sending")).toBe(true);
    expect(Access.allows({ read: false, send: true, modify: true }, "Sending")).toBe(false);

    const ledger = runtime.runSync(Mail);
    expect(ledger.canOperate(roLink.account, "send")).toBe(false);
    expect(ledger.canOperate(fullLink.account, "send")).toBe(true);

    await runtime.runPromise(Mailbox.Machine.use((m) => m.send({ type: "chooseAccount", account: roLink.account })));
    const selectedRo = await wait(Mailbox.Machine, (s) => s.selected.account === roLink.account);
    expect(grantOf(selectedRo, ledger)).toBe("conn-ro");

    const started = await runtime.runPromise(begin({ kind: "Fresh", account: roLink.account }));
    expect(started).toBe(true);
    await runtime.runPromise(
      Drafts.Machine.use((m) => m.send({ type: "addRecipient", now: untimed, draft: 1, valid: true }, From.owner)),
    );
    const draftState = await runtime.runPromise(Drafts.Machine.use((m) => m.get()));
    const sendingState = await runtime.runPromise(Sending.Machine.use((m) => m.get()));
    expect(Sending.canPrepare(sendingState, "Send", roAccess, draftState.letter, true, false, "Owner")).toBe(false);
    expect(Sending.canPrepare(sendingState, "Send", fullAccess, draftState.letter, true, false, "Owner")).toBe(false);
  });

  it('distinguishes Owner, Agent, and World actors on inbox operation guards (spec/app/inbox/access.md, "Story: Tell who acts")', async () => {
    const { runtime, wait, accountId, access } = await openLoadedInbox((world) => {
      world.inbox.loseSendReply = true;
    });
    const ready = await composeAndKeepFreshDraft(runtime, accountId, 1, {
      to: ["sam@example.test"],
      subject: "Actor check",
      text: "Hello",
    });
    const initialSending = await runtime.runPromise(Sending.Machine.use((m) => m.get()));
    expect(Sending.canPrepare(initialSending, "Send", access, ready.letter, true, false, "Agent")).toBe(false);
    expect(Sending.canPrepare(initialSending, "Send", access, ready.letter, true, false, "World")).toBe(false);
    expect(Sending.canPrepare(initialSending, "Send", access, ready.letter, true, false, "Owner")).toBe(true);

    const prepared = await runtime.runPromise(
      Sending.Machine.use((m) => m.send({ type: "prepare", kind: "Send", access, letter: ready.letter, kept: true, again: false }, From.owner)),
    );
    expect(Sending.canConfirm(prepared.state, ready.letter.revision, access, 1_000, "Agent")).toBe(false);
    expect(Sending.canConfirm(prepared.state, ready.letter.revision, access, 1_000, "World")).toBe(false);
    expect(Sending.canConfirm(prepared.state, ready.letter.revision, access, 1_000, "Owner")).toBe(true);

    await runtime.runPromise(
      Sending.Machine.use((m) => m.send({ type: "confirm", revision: ready.letter.revision, access, now: untimed }, From.owner)),
    );
    const unknownOutcome = await wait(Sending.Machine, (s) => s.attempt.outcome === "Unknown");
    expect(Sending.canReconciledDraft(unknownOutcome, "Send", ready.letter.id, unknownOutcome.attempt.id, "Owner")).toBe(false);
    expect(Sending.canReconciledDraft(unknownOutcome, "Send", ready.letter.id, unknownOutcome.attempt.id, "Agent")).toBe(false);
    expect(Sending.canReconciledDraft(unknownOutcome, "Send", ready.letter.id, unknownOutcome.attempt.id, "World")).toBe(true);
  });

  it('checks an unknown send receipt once and updates or clears the draft based on receipt outcome (spec/app/inbox/drafts.md, "Story: Find out whether a send went")', async () => {
    const { world, runtime, wait, accountId, access } = await openLoadedInbox((w) => {
      w.inbox.loseSendReply = "rejected";
    });
    const beforeSend = await composeAndKeepFreshDraft(runtime, accountId, 1, {
      to: ["alex@example.test"],
      subject: "Check rejected",
      text: "Body",
    });
    await runtime.runPromise(
      Sending.Machine.use((m) => m.send({ type: "prepare", kind: "Send", access, letter: beforeSend.letter, kept: true, again: false }, From.owner)),
    );
    await runtime.runPromise(
      Sending.Machine.use((m) => m.send({ type: "confirm", revision: beforeSend.letter.revision, access, now: untimed }, From.owner)),
    );
    const doubted = await wait(Drafts.Machine, (s) => s.letter.doubt.attempt > 0 && s.write.status !== "Loading");
    expect(Drafts.canCheckSent(doubted, doubted.letter.id, { account: accountId + 1, grant: access.grant })).toBe(false);

    const readOnlyAccess: Access.Access = { account: accountId, grant: { read: true, send: false, modify: false } };
    expect(Drafts.canCheckSent(doubted, doubted.letter.id, readOnlyAccess)).toBe(true);
    await runtime.runPromise(
      Drafts.Machine.use((m) => m.send({ type: "checkSent", draft: doubted.letter.id, access: readOnlyAccess }, From.owner)),
    );
    const clearedDoubt = await wait(Drafts.Machine, (s) => s.check.status === "Loaded" && s.letter.doubt.attempt === 0);
    expect(clearedDoubt.open).toBe(true);
    expect(Drafts.canCheckSent(clearedDoubt, clearedDoubt.letter.id, access)).toBe(false);

    world.inbox.loseSendReply = true;
    const flushedAgain = await runtime.runPromise(keepOpenDraft(clearedDoubt));
    expect(flushedAgain).toBeDefined();
    await syncDraftWatchers(runtime);
    await runtime.runPromise(
      Sending.Machine.use((m) => m.send({ type: "prepare", kind: "Send", access, letter: flushedAgain!.letter, kept: true, again: false }, From.owner)),
    );
    await runtime.runPromise(
      Sending.Machine.use((m) => m.send({ type: "confirm", revision: flushedAgain!.letter.revision, access, now: untimed }, From.owner)),
    );
    const doubtedSucceeded = await wait(Drafts.Machine, (s) => s.letter.doubt.attempt > 0 && s.write.status !== "Loading");
    await runtime.runPromise(
      Drafts.Machine.use((m) => m.send({ type: "checkSent", draft: doubtedSucceeded.letter.id, access: readOnlyAccess }, From.owner)),
    );
    const forgotten = await wait(Drafts.Machine, (s) => !s.open);
    expect(forgotten.open).toBe(false);
    expect(world.inbox.receiptReads.length).toBeGreaterThanOrEqual(2);
  });

  it('adopts earlier Alpha drafts onto the shelf and preserves send-status safety for unsettled records (spec/app/inbox/drafts.md, "Story: Keep the drafts the earlier Alpha kept")', async () => {
    const world = { ...scene(), phone: true };
    const grantId = world.inbox.google!.connection;
    const owner = JSON.stringify(["production", fakeAccount.id, fakeAccount.organization_id]);
    const draftOwner = JSON.stringify(["production", fakeAccount.id, fakeAccount.organization_id, grantId]);
    const opKey = await Effect.runPromise(inboxOperationKey(owner, grantId));

    world.platform.earlier.set(opKey, JSON.stringify({
      version: 1,
      owner,
      grantId,
      requestId: "req-earlier-1",
      proposal: {
        kind: "send",
        to: ["pat@example.test"],
        subject: "Earlier draft",
        bodyText: "Sent before update",
      },
      phase: "dispatching",
      receipt: { state: "outcome-unknown" },
      source: { draftId: "legacy-draft-1" },
    }));
    world.platform.earlier.set(`inbox-drafts:v1:${draftOwner}`, JSON.stringify({
      version: 1,
      id: "legacy-draft-1",
      owner: draftOwner,
      to: ["pat@example.test"],
      subject: "Earlier draft",
      body: "Sent before update",
      mode: "compose",
    }));

    const { runtime, wait } = await openInboxRuntime(world);
    const adopted = await wait(Drafts.Machine, (s) => s.shelf.shelved.length === 1);
    const draftId = adopted.shelf.shelved[0];
    const keptLetter = Shelf.held(adopted.shelf, draftId);
    expect(Letter.mayHaveGone(keptLetter)).toBe(true);
    expect(world.platform.earlier.has(`inbox-drafts:v1:${draftOwner}`)).toBe(false);

    const words = runtime.runSync(Letters).words(draftId);
    expect(words.subject).toBe("Earlier draft");
    expect(words.to).toEqual(["pat@example.test"]);
  });

  it('advances selection revisions on choose, unchoose, and select-all only against a fresh list (spec/app/inbox/index.md, "Story: Choose messages")', async () => {
    const { runtime, wait } = await openInboxRuntime(scene());
    const listed = await wait(Mailbox.Machine, (s) => s.list.status === "Loaded" && s.total >= 2);
    const ids = runtime.runSync(Mail).incoming(listed).map((entry) => entry.message);
    expect(ids.length).toBeGreaterThanOrEqual(2);
    const [first, second] = [ids[0], ids[1]];

    expect(Mailbox.canChoose(listed, first)).toBe(true);
    const oneChosen = await runtime.runPromise(Mailbox.Machine.use((m) => m.send({ type: "choose", message: first })));
    expect(oneChosen.state.chosen).toContain(first);
    expect(oneChosen.state.revision).toBe(listed.revision + 1);

    expect(Mailbox.canChooseAll(oneChosen.state, [first])).toBe(false);
    expect(Mailbox.canChooseAll(oneChosen.state, [first, second])).toBe(true);
    const allChosen = await runtime.runPromise(
      Mailbox.Machine.use((m) => m.send({ type: "chooseAll", shown: [first, second] })),
    );
    expect(allChosen.state.chosen).toEqual([first, second]);
    expect(allChosen.state.revision).toBe(oneChosen.state.revision + 1);

    const unchecked = await runtime.runPromise(Mailbox.Machine.use((m) => m.send({ type: "unchoose", message: first })));
    expect(unchecked.state.chosen).toEqual([second]);
    expect(unchecked.state.revision).toBe(allChosen.state.revision + 1);
  });

  it('reports accurate Home attention across signed-out, unconnected, fresh, stale, and unavailable states (spec/app/inbox/index.md, "Story: Tell Home what needs attention")', async () => {
    const signedOutRun = await openInboxRuntime({ ...scene(), signedIn: false });
    const signedOutState = await signedOutRun.runtime.runPromise(Mailbox.Machine.use((m) => m.get()));
    expect(Mailbox.attention(signedOutState).standing).toBe("SignedOut");
    expect(waiting.snapshot().get("Inbox")).toBeUndefined();
    await closeAll();
    localStorage.clear();

    const unconnectedWorld = scene();
    unconnectedWorld.inbox.google = undefined;
    const unconnectedRun = await openInboxRuntime(unconnectedWorld);
    const unconnected = await unconnectedRun.wait(Mailbox.Machine, (s) => s.accounts.status === "Loaded");
    expect(Mailbox.attention(unconnected).standing).toBe("NotConnected");
    expect(waiting.snapshot().get("Inbox")).toBeUndefined();
    await closeAll();
    localStorage.clear();

    const unavailableWorld = scene();
    unavailableWorld.inbox.revoked = true;
    const unavailableRun = await openInboxRuntime(unavailableWorld);
    const unavailable = await unavailableRun.wait(Mailbox.Machine, (s) => s.list.status === "Failed");
    expect(Mailbox.attention(unavailable).standing).toBe("Unavailable");
    await closeAll();
    localStorage.clear();
    sessionStorage.clear();

    const liveWorld = scene();
    const liveRun = await openInboxRuntime(liveWorld);
    const freshList = await liveRun.wait(Mailbox.Machine, (s) => s.list.status === "Loaded" && s.count.unread > 0);
    const freshAttention = Mailbox.attention(freshList);
    expect(freshAttention.standing).toBe("Ready");
    expect(freshAttention.unread).toBe(freshList.count.unread);
    await vi.waitFor(() => {
      expect(waiting.snapshot().get("Inbox")).toContain(`${freshList.count.unread}`);
    });

    liveWorld.inbox.offline = true;
    await liveRun.runtime.runPromise(Mailbox.Machine.use((m) => m.send({ type: "refresh" })));
    const staleList = await liveRun.wait(Mailbox.Machine, (s) => s.list.status === "Failed");
    expect(Mailbox.attention(staleList)).toEqual({
      standing: "Stale",
      unread: freshAttention.unread,
      more: freshAttention.more,
      at: freshAttention.at,
    });
  });

  it('increments revision on every draft edit without altering attachments and restricts From-account moves to fresh unsynced drafts (spec/app/inbox/letter.md, "Story: Change a draft")', async () => {
    const { runtime, wait, loaded } = await openTwoAccounts(
      { email: "first@example.test", connection: "conn-1", capabilities: FULL_CAPS },
      { email: "second@example.test", connection: "conn-2", capabilities: FULL_CAPS },
    );
    const firstAccount = loaded.connected[0].account;
    const secondAccount = loaded.connected[1].account;
    const secondAccess = Mailbox.accessOf(loaded, secondAccount);

    expect(await runtime.runPromise(begin({ kind: "Fresh", account: firstAccount }))).toBe(true);
    const fresh = await runtime.runPromise(Drafts.Machine.use((m) => m.get()));
    expect(Letter.canMove(fresh.letter)).toBe(true);

    const moved = await runtime.runPromise(
      Drafts.Machine.use((m) => m.send({ type: "changeFrom", access: secondAccess, account: secondAccount, typing: false }, From.owner)),
    );
    expect(moved.state.letter.account).toBe(secondAccount);
    expect(moved.state.letter.revision).toBe(fresh.letter.revision + 1);

    const edited = await runtime.runPromise(
      Drafts.Machine.use((m) => m.send({ type: "write", now: untimed }, From.owner)),
    );
    expect(edited.state.letter.revision).toBe(moved.state.letter.revision + 1);
    expect(edited.state.letter.attachments).toBe(moved.state.letter.attachments);

    await wait(Drafts.Machine, (s) => s.write.status !== "Loading");
    const review = await runtime.runPromise(Drafts.Machine.use((m) => m.send({ type: "askDiscard" }, From.owner)));
    const { id: draft, revision } = review.state.letter;
    await runtime.runPromise(Drafts.Machine.use((m) => m.send({ type: "discard", draft, revision }, From.owner)));
    expect(await runtime.runPromise(begin({
      kind: "Reply",
      account: firstAccount,
      message: { id: "g1", from: "sender@example.test", others: [], subject: "Hello", body: "Hi", historyId: "1", files: [] },
    }))).toBe(true);
    const replyState = await runtime.runPromise(Drafts.Machine.use((m) => m.get()));
    expect(Letter.canMove(replyState.letter)).toBe(false);
  });

  it('keeps edited sent drafts marked rather than forgetting them and resolves send doubts cleanly (spec/app/inbox/letter.md, "Story: Know what was sent")', async () => {
    const { runtime, wait, accountId, access } = await openLoadedInbox();
    const unedited = await composeAndKeepFreshDraft(runtime, accountId, 1, {
      to: ["clean@example.test"],
      subject: "Unedited send",
      text: "Done",
    });
    await runtime.runPromise(
      Sending.Machine.use((m) => m.send({ type: "prepare", kind: "Send", access, letter: unedited.letter, kept: true, again: false }, From.owner)),
    );
    await runtime.runPromise(
      Sending.Machine.use((m) => m.send({ type: "confirm", revision: unedited.letter.revision, access, now: untimed }, From.owner)),
    );
    const forgotten = await wait(Drafts.Machine, (s) => !s.open);
    expect(forgotten.open).toBe(false);

    expect(await runtime.runPromise(begin({ kind: "Fresh", account: accountId }))).toBe(true);
    const second = await runtime.runPromise(Drafts.Machine.use((m) => m.get()));
    const secondId = second.letter.id;
    await runtime.runPromise(
      Drafts.Machine.use((m) => m.send({ type: "addRecipient", now: untimed, draft: secondId, valid: true }, From.owner)),
    );
    const handed = await runtime.runPromise(
      Drafts.Machine.use((m) => m.send({ type: "handedOver", draft: secondId, attempt: 9, use: "ToSend" }, From.world)),
    );
    const sentRevision = handed.state.letter.revision;
    const editedAfter = await runtime.runPromise(
      Drafts.Machine.use((m) => m.send({ type: "write", now: untimed }, From.owner)),
    );
    expect(Letter.forgettable(editedAfter.state.letter, sentRevision)).toBe(false);

    const marked = await runtime.runPromise(
      Drafts.Machine.use((m) => m.send({ type: "sentAway", draft: secondId, attempt: 9, revision: sentRevision }, From.world)),
    );
    expect(marked.state.open).toBe(true);
    expect(marked.state.letter.sent).toBe(sentRevision);
    expect(Letter.mayHaveGone(marked.state.letter)).toBe(true);
  });

  it('forgets reviews and marks in-flight sends unknown on restart while withdrawing recorded sends on session change (spec/app/inbox/sending.md, "Story: Start over")', async () => {
    const { runtime, wait, loaded, accountId, access } = await openLoadedInbox();
    const msgId = runtime.runSync(Mail).incoming(loaded)[0].message;

    const prepared = await runtime.runPromise(
      Sending.Machine.use((m) => m.send({
        type: "prepareChange",
        kind: "Archive",
        access,
        account: accountId,
        messages: [msgId],
        revision: loaded.revision,
        history: 1,
        fresh: true,
      }, From.owner)),
    );
    const confirmed = await runtime.runPromise(
      Sending.Machine.use((m) => m.send({ type: "confirm", revision: loaded.revision, access, now: untimed }, From.owner)),
    );
    expect(confirmed.state.attempt.outcome).toBe("Recorded");
    const sessionBefore = confirmed.state.session;

    await runtime.runPromise(Mailbox.Machine.use((m) => m.send({ type: "sessionChanged", signedIn: false })));
    const switched = await wait(Sending.Machine, (s) => s.session === sessionBefore + 1);
    expect(switched.withdrawn).toBe(true);
    expect(switched.review.showing).toBe(false);
    expect(prepared.state.review.showing).toBe(true);

    const secondWorld = scene();
    await closeAll();
    localStorage.clear();
    sessionStorage.clear();
    let releaseDispatch!: () => void;
    const holdDispatch = new Promise<void>((resolve) => {
      releaseDispatch = resolve;
    });
    onTestFinished(() => releaseDispatch());
    const baseServices = services(secondWorld);
    const secondMounted = await openOver(
      fakeWorld(secondWorld, {
        cloud: async (request) => {
          if (request.method === "POST" && new URL(request.url).pathname.endsWith("/dispatch")) {
            await Promise.race([
              holdDispatch,
              new Promise<void>((resolve) => request.signal.addEventListener("abort", () => resolve(), { once: true })),
            ]);
          }
          return baseServices.cloud(request);
        },
      }),
      only("view:Inbox", "notice"),
      secondWorld,
    );
    const secondRuntime = inbox.runtime(secondMounted.alpha);
    try {
      await until(secondMounted.alpha, secondRuntime, Mailbox.Machine, (s) => s.list.status === "Loaded");
      const ready = await secondRuntime.runPromise(Mailbox.Machine.use((m) => m.get()));
      const readyAccess = Mailbox.accessOf(ready, ready.selected.account);
      const readyMsgId = secondRuntime.runSync(Mail).incoming(ready)[0].message;
      await secondRuntime.runPromise(
        Sending.Machine.use((m) => m.send({
          type: "prepareChange",
          kind: "Archive",
          access: readyAccess,
          account: ready.selected.account,
          messages: [readyMsgId],
          revision: ready.revision,
          history: 1,
          fresh: true,
        }, From.owner)),
      );
      const confirmedAgain = await secondRuntime.runPromise(
        Sending.Machine.use((m) => m.send({ type: "confirm", revision: ready.revision, access: readyAccess, now: untimed }, From.owner)),
      );
      expect(confirmedAgain.state.attempt.outcome).toBe("Recorded");
      await later(secondMounted.alpha, Sending.window);
      await until(secondMounted.alpha, secondRuntime, Sending.Machine, (s) => s.attempt.outcome === "Sent");
      const dispatched = await secondRuntime.runPromise(Sending.Machine.use((m) => m.get()));
      expect(dispatched.attempt.outcome).toBe("Sent");
      const restarted = await secondRuntime.runPromise(
        Sending.Machine.use((m) => m.send({ type: "restart" }, From.world)),
      );
      expect(restarted.state.review.showing).toBe(false);
      expect(restarted.state.attempt.outcome).toBe("Unknown");
    } finally {
      releaseDispatch();
    }
  });

  it('preserves whole shelved drafts by id up to the shelf capacity and clears them on session change (spec/app/inbox/shelf.md, "Story: Keep drafts set aside")', async () => {
    const { runtime, wait, accountId } = await openLoadedInbox();

    await composeAndKeepFreshDraft(runtime, accountId, 1, { to: ["one@example.test"], subject: "First aside", text: "One" });
    expect(await runtime.runPromise(backFromDraft)).toBe(true);

    await composeAndKeepFreshDraft(runtime, accountId, 2, { to: ["two@example.test"], subject: "Second aside", text: "Two" });
    expect(await runtime.runPromise(backFromDraft)).toBe(true);

    const shelved = await wait(Drafts.Machine, (s) => s.shelf.shelved.length === 2);
    expect(shelved.shelf.shelved).toEqual([1, 2]);
    expect(Shelf.whole(Shelf.held(shelved.shelf, 1))).toBe(true);
    expect(Shelf.room).toBe(50);

    await runtime.runPromise(Drafts.Machine.use((m) => m.send({ type: "resume", draft: 1 }, From.owner)));
    const resumed = await wait(Drafts.Machine, (s) => s.open && s.letter.id === 1);
    expect(resumed.shelf.shelved).toEqual([2]);
    expect(runtime.runSync(Letters).words(1).subject).toBe("First aside");

    await runtime.runPromise(Mailbox.Machine.use((m) => m.send({ type: "sessionChanged", signedIn: false })));
    const cleared = await wait(Drafts.Machine, (s) => !s.open && s.shelf.shelved.length === 0);
    expect(cleared.shelf.letters).toEqual({});
    expect(runtime.runSync(Letters).words(2)).toEqual(nothing);
  });
});
