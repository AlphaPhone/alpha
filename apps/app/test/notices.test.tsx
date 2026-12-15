// @vitest-environment happy-dom
import { dismissShadeRow, openShadeRow } from "../src/notices/collection.vibe";
import { ConfirmDialog } from "@repo/ui";
import { Deferred, Effect, Fiber } from "effect";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it } from "vitest";
import { Machine as Notices } from "../gen/app__notices.effect.vibe";
import * as CollectionGen from "../gen/app__notices__collection.ts";
import { Machine as Collection } from "../gen/app__notices__collection.effect.vibe";
import * as DeletionsGen from "../gen/app__notices__deletions.ts";
import { Machine as Deletions } from "../gen/app__notices__deletions.effect.vibe";
import * as PostingGen from "../gen/app__notices__posting.ts";
import { Machine as Posting } from "../gen/app__notices__posting.effect.vibe";
import * as NoticeRemindersGen from "../gen/app__notices__reminders.ts";
import { Machine as NoticeReminders } from "../gen/app__notices__reminders.effect.vibe";
import { Machine as Toasts } from "../gen/app__notices__toasts.effect.vibe";
import { Machine as Layers } from "../gen/app__shell__layers.effect.vibe";
import { at } from "../src/areas.ts";
import noticesArea, {
  ALPHA_CHANNEL_GROUPS,
  DeletionDesk,
  NoticeDesk,
  NoticeRemindersDesk,
  PostingDesk,
  ShadeShelf,
  acknowledgeNotice,
  askAboutShadeRow,
  askAboutWaitingTap,
  canPostToChannel,
  chooseCollectionApp,
  clearAllShadeRows,
  closeNoticeQuestion,
  concealNoticesForOwner,
  confirmNoticeQuestion,
  createNoticeReminder,
  decideNoticeReminder,
  deliverNotice,
  dismissOwnRow,
  keep,
  markDeletionItemChanged,
  markNoticeSpent,
  markReviewedNoticeChanged,
  observeListenerAccess,
  offer,
  openShade,
  openWaitingTap,
  queueDeletion,
  queueNotice,
  readNoticeReminders,
  recoverDeletions,
  restartAndCheckPosting,
  restartAndRecoverNoticeReminders,
  restartDeletions,
  restartNotices,
  retryNoticeDelivery,
  ringNoticeReminder,
  say,
  setCollectionConsent,
  setPhoneLocked,
  showOwnNotices,
  switchCollectionOwner,
  switchDeletionsOwner,
  switchNoticeOwner,
  tapNotice,
  undoDeletion,
  withdraw,
} from "../src/notices/index.tsx";
import { Said } from "../src/notices/toasts.vibe";
import { button, closeAll, drawn, later, only, open, press, underAct, until } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";
import * as From from "../src/runtime/senders.auth.vibe";
import { isScreenTargetProtected, seeScreen } from "../src/assistant/screen-dom.ts";

underAct();
afterEach(closeAll);

const toastRegion = () => document.querySelector("[data-alpha-toast-region]");
const toast = () => toastRegion()?.textContent;
const live = () => toastRegion()?.getAttribute("aria-live");

const noticesMounts = () => [
  ...only("home", "notice"),
  at("overlay", () => Promise.resolve({ default: noticesArea })),
];

describe("the toasts", () => {
  // spec/app/notices/toasts.md, "Story: Read a toast before it goes"; spec/app/notices/toasts.md, "Story: Keep an Undo in reach"; spec/app/notices/toasts.md, "Story: Keep what I must not miss"
  it("Read a toast before it goes, keep an Undo in reach and keep what I must not miss (spec/app/notices/toasts.md, \"Story: Read a toast before it goes\"; spec/app/notices/toasts.md, \"Story: Keep an Undo in reach\"; spec/app/notices/toasts.md, \"Story: Keep what I must not miss\")", async () => {
    const { alpha } = await open(scene());
    let undone = 0;

    // spec/app/notices/toasts.md, "A toast stays 1.9 seconds, a long one 50 milliseconds a character and half a second more up to 12 seconds, and a change is offered for Undo at least 10 seconds; all are stretched by Android's scale"
    await drawn(() => alpha.runtime.runPromise(say("Saved")));
    await until(alpha, alpha.runtime, Toasts, (t) => t.showing);
    expect([toast(), live()]).toEqual(["Saved", "polite"]);
    await later(alpha, 1_900);
    await until(alpha, alpha.runtime, Toasts, (t) => !t.showing);

    // spec/app/notices/toasts.md, "A toast is shown at once unless an Undo shows; behind an Undo, an Undo waits its turn and a plain toast waits, giving way to a newer plain one; nothing shows during startup, and what was raised then waits"
    await drawn(async () => {
      await alpha.runtime.runPromise(offer("Deleted Lunch", "notes", 1, Effect.sync(() => { undone += 1; })));
      await alpha.runtime.runPromise(say("Couldn't share", true));
    });
    await later(alpha, 30_000);
    expect(toast()).toContain("Deleted Lunch");
    const undo = button("Undo");
    expect(undo && isScreenTargetProtected(undo)).toBe(true);

    // spec/app/notices/toasts.md, "Tapping Undo passes the tap on once, naming the change of the toast showing, and the next toast waiting is shown"
    await press("Undo");
    await until(alpha, alpha.runtime, Toasts, (t) => t.showing && !t.current.undo);
    expect([undone, toast(), live()]).toEqual([1, "Couldn't share", "assertive"]);

    // spec/app/notices/toasts.md, "The area that raised an Undo toast withdraws it, showing or waiting, once its change can no longer be undone"
    await drawn(() => alpha.runtime.runPromise(offer("Archived a message", "inbox", 2, Effect.sync(() => { undone += 1; }))));
    await until(alpha, alpha.runtime, Toasts, (t) => t.current.undo);
    await drawn(() => alpha.runtime.runPromise(withdraw("inbox", 2)));
    await until(alpha, alpha.runtime, Toasts, (t) => !t.current.undo);
    expect(undone).toBe(1);

    // spec/app/notices/toasts.md, "An area keeps a notice under its own name and number, once; at most three are listed, and a fourth pushes out the oldest"
    await drawn(() => alpha.runtime.runPromise(keep("Your recording was not saved", "camera", 1)));
    await until(alpha, alpha.runtime, Toasts, (t) => t.kept.length === 1);
    await later(alpha, 12_000);
    await until(alpha, alpha.runtime, Toasts, (t) => !t.showing);

    // spec/app/notices/toasts.md, "A kept notice stays listed until the owner dismisses it"
    expect(Boolean(button("Dismiss Your recording was not saved"))).toBe(true);
    await press("Dismiss Your recording was not saved");
    await until(alpha, alpha.runtime, Toasts, (t) => t.kept.length === 0);

    // spec/app/notices/toasts.md, "Story: See a toast over a dialog"
    const asking = createRoot(document.body.appendChild(document.createElement("div")));
    await drawn(() => asking.render(<ConfirmDialog open title="Discard the draft?" confirmLabel="Discard" onConfirm={() => undefined} onCancel={() => undefined} />));
    const dialog = document.querySelector("[role=alertdialog]");
    await drawn(() => alpha.runtime.runPromise(Layers.use((layers) => layers.send({ type: "openLayer", id: "confirm", kind: "DialogLayer", covers: true }))));
    await until(alpha, alpha.runtime, Toasts, (t) => t.dialog === 1);
    await drawn(() => alpha.runtime.runPromise(say("Copied inside dialog")));
    await until(alpha, alpha.runtime, Toasts, (t) => t.showing && t.shownIn === 1);
    expect(dialog?.querySelector("[data-alpha-toast-region]")?.textContent).toBe("Copied inside dialog");
    await drawn(() => alpha.runtime.runPromise(offer("Deleted Dinner", "notes", 3, Effect.sync(() => { undone += 1; }))));
    await drawn(() => alpha.runtime.runPromise(keep("Recording interrupted", "camera", 2)));
    await until(alpha, alpha.runtime, Toasts, (t) => t.current.undo && t.shownIn === 1 && t.kept.length === 1);
    expect(dialog?.textContent).toContain("Deleted Dinner");
    expect(dialog?.textContent).toContain("Recording interrupted");
    const front = seeScreen(document);
    expect(front?.controls.map(({ control }) => control.label)).toEqual(["Cancel", "Discard"]);
    expect(front?.text).toBe("Discard the draft?");
    await press("Undo");
    await until(alpha, alpha.runtime, Toasts, (t) => !t.current.undo);
    expect(undone).toBe(2);
    await press("Dismiss Recording interrupted");
    await until(alpha, alpha.runtime, Toasts, (t) => t.kept.length === 0);
    await drawn(() => alpha.runtime.runPromise(Layers.use((layers) => layers.send({ type: "closeLayer", id: "confirm" }))));
    await drawn(() => asking.unmount());
  });

  it('Concurrent raises keep every toast message and focus holds a toast after pointer leave (spec/app/notices/toasts.md, "Every toast raised is shown at once, or waits"; spec/app/notices/toasts.md, "A plain toast the owner is reading is held, and its whole time starts again when they let go")', async () => {
    const { alpha } = await open(scene(), only("home", "notice"));
    await drawn(() => alpha.runtime.runPromise(Effect.all([
      offer("Deleted note", "notes", 1, Effect.void),
      say("Second notice"),
    ], { concurrency: "unbounded" })));
    await until(alpha, alpha.runtime, Toasts, (t) => t.showing && t.current.undo);
    expect(toast()).toContain("Deleted note");
    await press("Undo");
    await until(alpha, alpha.runtime, Toasts, (t) => t.showing && !t.current.undo);
    expect(toast()).toBe("Second notice");

    const card = document.querySelector<HTMLElement>("[data-alpha-toast-region] > div");
    if (!card) throw new Error("no toast card");
    card.tabIndex = 0;
    await drawn(() => {
      card.focus();
      card.dispatchEvent(new PointerEvent("pointerover", { bubbles: true }));
    });
    await until(alpha, alpha.runtime, Toasts, (t) => t.held);
    await drawn(() => { card.dispatchEvent(new PointerEvent("pointerout", { bubbles: true })); });
    await later(alpha, 5_000);
    expect((await alpha.runtime.runPromise(Toasts.use((m) => m.get()))).showing).toBe(true);
    expect(toast()).toBe("Second notice");
  });

  it('Withdraw drains duplicate Undo toasts for the same area and id without removing other areas or ids (spec/app/notices/toasts.md, "The area that raised an Undo toast withdraws it, showing or waiting, once its change can no longer be undone")', async () => {
    const { alpha } = await open(scene(), only("home", "notice"));
    await drawn(async () => {
      await alpha.runtime.runPromise(offer("Event deleted", "Calendar", 42, Effect.void));
      await alpha.runtime.runPromise(offer("Event deleted", "Calendar", 42, Effect.void));
      await alpha.runtime.runPromise(offer("Note deleted", "notes", 7, Effect.void));
      await alpha.runtime.runPromise(offer("Other deleted", "Calendar", 99, Effect.void));
    });
    await until(alpha, alpha.runtime, Toasts, (t) => t.showing && t.undos.length === 3);

    await drawn(() => alpha.runtime.runPromise(withdraw("Calendar", 42)));
    await until(alpha, alpha.runtime, Toasts, (t) => t.showing && t.current.area === "notes" && t.current.about === 7);
    const after = await alpha.runtime.runPromise(Toasts.use((m) => m.get()));
    expect([
      after.showing,
      after.current.area,
      after.current.about,
      after.undos.map((u) => [u.area, u.about]),
    ]).toEqual([true, "notes", 7, [["Calendar", 99]]]);
  });

  it('Serializes offer Undo registration with withdraw so a raced withdraw never leaves a dead Undo toast (spec/app/notices/toasts.md, "The area that raised an Undo toast withdraws it, showing or waiting, once its change can no longer be undone"; spec/app/notices/toasts.md, "Tapping Undo passes the tap on once, naming the change of the toast showing, and the next toast waiting is shown")', async () => {
    const { alpha } = await open(scene(), only("home", "notice"));
    let undone = 0;

    await drawn(() => alpha.runtime.runPromise(Effect.gen(function* () {
      const said = yield* Said;
      const gate = yield* Deferred.make<void>();
      const locked = yield* Deferred.make<void>();
      const holder = yield* Effect.forkChild(said.turn.withPermits(1)(Effect.gen(function* () {
        yield* Deferred.succeed(locked, undefined);
        yield* Deferred.await(gate);
      })));
      yield* Deferred.await(locked);

      const withdrawFiber = yield* Effect.forkChild(withdraw("notes", 77));
      const offerFiber = yield* Effect.forkChild(offer("Deleted draft", "notes", 77, Effect.sync(() => { undone += 1; })));
      yield* Effect.yieldNow;
      yield* Deferred.succeed(gate, undefined);
      yield* Effect.all([Fiber.await(holder), Fiber.await(withdrawFiber), Fiber.await(offerFiber)]);
    })));

    const state = await alpha.runtime.runPromise(Toasts.use((m) => m.get()));
    if (state.showing && state.current.undo) {
      await press("Undo");
      await until(alpha, alpha.runtime, Toasts, (t) => !t.showing);
      expect(undone).toBe(1);
    } else {
      expect([state.showing, state.undos.length]).toEqual([false, 0]);
    }
  });
});

describe("notices shade, taps, deletions, posting, and reminders", () => {
  // spec/app/notices/collection.md, "Story: Let Alpha see my notifications"; spec/app/notices/collection.md, "Story: See and dismiss Alpha's own notices"; spec/app/notices/collection.md, "Story: Change owner or restart while collecting"
  it("Enforces shade consent, secret preview hiding, 20-item history cap, own rows, and owner scoping (spec/app/notices/collection.md, \"Story: Let Alpha see my notifications\"; spec/app/notices/collection.md, \"Story: See and dismiss Alpha's own notices\"; spec/app/notices/collection.md, \"Story: Change owner or restart while collecting\")", async () => {
    const { alpha } = await open(scene(), noticesMounts());
    const runtime = noticesArea.runtime(alpha);

    await drawn(() => runtime.runPromise(switchCollectionOwner(1)));
    // spec/app/notices/collection.md, "Alpha's own rows need no listener consent, and show only while the phone is unlocked"
    await drawn(() => runtime.runPromise(showOwnNotices([{ id: 7, title: "Approval waiting", text: "Send email", at: 10 }], true, 1)));
    await until(alpha, runtime, Collection, (c) => c.own === 1);
    await drawn(() => runtime.runPromise(openShade));
    expect(document.body.textContent).toContain("Approval waiting");

    // spec/app/notices/collection.md, "Only the newest listing is shown, while collection is active and the phone unlocked; its text only with consent to previews and never for a secret notification; a listing can fail"
    const batch = Array.from({ length: 25 }, (_, i) => ({
      id: `n-${i + 1}`,
      appLabel: "Chat",
      title: `Message ${i + 1}`,
      text: `Secret body ${i + 1}`,
      at: 100 + i,
      owned: true,
      secret: i === 0,
      clearable: true,
    }));
    await runtime.runPromise(Effect.flatMap(ShadeShelf, (shelf) => Effect.sync(() => shelf.setSourceRows(batch))));
    await drawn(() => runtime.runPromise(setCollectionConsent(true, true, true, 1, From.owner)));
    await drawn(() => runtime.runPromise(chooseCollectionApp(From.owner)));
    await drawn(() => runtime.runPromise(observeListenerAccess("Granted", true)));
    await until(alpha, runtime, Collection, (c) => c.rows === 25 && c.kept === CollectionGen.maxKept);

    const colState = await runtime.runPromise(Effect.flatMap(Collection, (m) => m.get()));
    expect([colState.previews, colState.kept]).toEqual([false, 20]);

    // spec/app/notices/collection.md, "Story: Act on another app's notification"
    const shown = colState.listing.ticket;
    const row: CollectionGen.Event = { type: "open", owned: true, secret: false };
    expect(CollectionGen.step(colState, row, "Owner").out).toEqual([{ act: "Open", ticket: shown }]);
    expect(CollectionGen.step(colState, { ...row, owned: false }, "Owner").out).toEqual([]);
    expect(CollectionGen.step(colState, { ...row, secret: true }, "Owner").out).toEqual([]);
    expect(CollectionGen.step(colState, row, "Agent").out).toEqual([]);
    expect(CollectionGen.step(colState, { type: "dismiss", clearable: false }, "Owner").state).toEqual(colState);
    const dismissed = CollectionGen.step(colState, { type: "dismiss", clearable: true }, "Owner");
    expect(dismissed.out).toEqual([{ act: "Dismiss", ticket: shown }]);
    expect(dismissed.state.rows).toBe(colState.rows - 1);
    expect(button("Open Message 1")).toBeUndefined();
    await press("Open Message 2");
    const shelf = runtime.runSync(ShadeShelf);
    expect(shelf.snapshot().openedIds).toEqual(["n-2"]);
    const [secret, old] = shelf.snapshot().rows;
    expect(button("Ask Alpha about Message 1")).toBeUndefined();
    expect(await runtime.runPromise(askAboutShadeRow(secret, 1))).toBe(0);
    expect(await runtime.runPromise(askAboutShadeRow(old, 2))).toBe(0);

    // spec/app/notices/collection.md, "The phone says when it locks, and a locked phone shows no rows"
    expect(document.body.textContent).toContain("History (20)");
    await drawn(() => runtime.runPromise(setPhoneLocked(true)));
    await until(alpha, runtime, Collection, (c) => c.locked && c.rows === 0 && c.own === 0);
    const locked = await runtime.runPromise(Effect.flatMap(Collection, (m) => m.get()));
    expect(locked.kept).toBe(20);
    expect(document.body.textContent).not.toContain("Message 25");
    expect(button("Clear history")).toBeUndefined();
    expect(CollectionGen.step(locked, row, "Owner").out).toEqual([]);
    expect(CollectionGen.step(locked, { type: "clearAll" }, "Owner").out).toEqual([]);
    // spec/app/notices/collection.md, "History older than its limit is forgotten"
    await later(alpha, CollectionGen.historyAge);
    await until(alpha, runtime, Collection, (c) => c.kept === 0);
    await drawn(() => runtime.runPromise(setPhoneLocked(false)));
    await until(alpha, runtime, Collection, (c) => !c.locked && c.rows === 25);

    // spec/app/notices/collection.md, "A row is opened only through its own app, never when it is secret, and only while the phone is unlocked"
    const current = shelf.snapshot().rows[1];
    expect(current.id).toBe(old.id);
    expect(await runtime.runPromise(openShadeRow(old))).toBe(false);
    expect(await runtime.runPromise(dismissShadeRow(old))).toBe(false);
    expect(await runtime.runPromise(askAboutShadeRow(old, 1))).toBe(0);
    expect(await runtime.runPromise(clearAllShadeRows(shown, From.owner))).toBe(false);
    await drawn(() => runtime.runPromise(dismissShadeRow(current)));
    await until(alpha, runtime, Collection, (c) => c.rows === 24);
    expect(await runtime.runPromise(dismissShadeRow(current))).toBe(false);
    expect(await runtime.runPromise(openShadeRow(current))).toBe(false);
    expect(shelf.snapshot().dismissedIds).toEqual(["n-2"]);
    expect(shelf.snapshot().openedIds).toEqual(["n-2"]);
    expect(shelf.snapshot().rows).toHaveLength(24);
    expect(shelf.snapshot().rows[0]?.id).toBe("n-1");

    await press("Clear all");
    await until(alpha, runtime, Collection, (c) => c.rows === 0);
    expect(shelf.snapshot().dismissedIds).toEqual(["n-2", ...batch.filter((item) => item.id !== "n-2").map((item) => item.id)]);

    await drawn(() => runtime.runPromise(showOwnNotices([{ id: 8, title: "Reminder", text: "Call dentist", at: 20 }], true, 1)));
    await drawn(() => runtime.runPromise(dismissOwnRow(shelf.snapshot().ownRows[0], From.owner)));
    await until(alpha, runtime, Collection, (c) => c.own === 0);

    // spec/app/notices/collection.md, "Changing owner forgets everything collected, the consent, which is the new owner's to give, and the own rows of the owner before"
    await drawn(() => runtime.runPromise(switchCollectionOwner(2)));
    await until(alpha, runtime, Collection, (c) => c.owner === 2 && !c.on && c.kept === 0 && c.rows === 0);
    expect(await runtime.runPromise(showOwnNotices([{ id: 8, title: "Old reminder", text: "Private", at: 20 }], true, 1))).toBe(false);
    expect(shelf.snapshot().ownRows).toEqual([]);
  });

  // spec/app/notices/collection.md, "Story: Act on another app's notification"; spec/app/notices/index.md, "Story: Ask Alpha about a notice"
  it('Retires older listings and reviews on lock, consent changes and owner switches (spec/app/notices/collection.md, "Story: Let Alpha see my notifications"; spec/app/notices/index.md, "Story: Ask Alpha about a notice")', async () => {
    const { alpha } = await open(scene(), noticesMounts());
    const runtime = noticesArea.runtime(alpha);
    const shelf = runtime.runSync(ShadeShelf);
    const desk = runtime.runSync(NoticeDesk);
    const first = { id: "a", appLabel: "Mail", title: "First notice", text: "Private first", at: 1, secret: false, owned: true, clearable: true };
    const second = { ...first, id: "b", title: "Second notice", text: "Private second" };
    const excerpt = () => document.querySelector("[data-alpha-notice-excerpt]")?.textContent;
    const listingStarted = runtime.runSync(Deferred.make<void>());
    const listingReleased = runtime.runSync(Deferred.make<void>());
    await drawn(() => runtime.runPromise(switchCollectionOwner(1)));
    shelf.setHooks({
      list: () => Effect.gen(function* () {
        yield* Deferred.succeed(listingStarted, undefined);
        yield* Deferred.await(listingReleased);
        return { ok: true, rows: [first] };
      }),
    });
    await drawn(() => runtime.runPromise(openShade));
    await drawn(() => runtime.runPromise(setCollectionConsent(true, true, true, 1)));
    await drawn(() => runtime.runPromise(chooseCollectionApp()));
    await drawn(() => runtime.runPromise(observeListenerAccess("Granted", true)));
    await runtime.runPromise(Deferred.await(listingStarted));
    await drawn(() => runtime.runPromise(setCollectionConsent(false, false, false, 1)));
    await drawn(() => runtime.runPromise(Deferred.succeed(listingReleased, undefined)));
    expect(shelf.snapshot()).toMatchObject({ rows: [], history: [] });
    expect(document.body.textContent).not.toContain("First notice");

    shelf.setHooks({ list: () => Effect.succeed({ ok: true, rows: [first, first] }) });
    await drawn(() => runtime.runPromise(setCollectionConsent(true, true, true, 1)));
    await until(alpha, runtime, Collection, (c) => c.listing.status === "Failed");
    expect(shelf.snapshot()).toMatchObject({ rows: [], history: [] });
    shelf.setHooks({ list: () => Effect.succeed({ ok: true, rows: [first, second] }) });
    await drawn(() => runtime.runPromise(observeListenerAccess("Granted", true)));
    await until(alpha, runtime, Collection, (c) => c.rows === 2);

    // spec/app/notices/index.md, "A question is put up for review only from the newest excerpt"
    const reading = runtime.runSync(Deferred.make<void>());
    const answer = runtime.runSync(Deferred.make<void>());
    desk.setHooks({
      readExcerpt: (detail) => Effect.gen(function* () {
        if (detail.title === first.title) {
          yield* Deferred.succeed(reading, undefined);
          yield* Deferred.await(answer);
        }
        return { excerpt: "Found" as const, text: detail.title === first.title ? first.text : second.text };
      }),
    });
    await press("Ask Alpha about First notice");
    await runtime.runPromise(Deferred.await(reading));
    await press("Ask Alpha about Second notice");
    await until(alpha, runtime, Notices, (s) => s.review.showing);
    expect(excerpt()).toContain(second.text);
    const reviewed = desk.snapshot().currentExcerpt!;
    await drawn(() => runtime.runPromise(Deferred.succeed(answer, undefined)));
    expect(excerpt()).toContain(second.text);
    expect(excerpt()).not.toContain(first.text);

    await drawn(() => runtime.runPromise(setCollectionConsent(true, false, true, 1)));
    await until(alpha, runtime, Collection, (c) => !c.previews && c.rows === 2);
    await until(alpha, runtime, Notices, (s) => !s.review.showing);
    expect(new Set(shelf.snapshot().history.filter((item) => item.id === first.id).map((item) => item.ticket)).size).toBe(2);
    expect(excerpt()).toBeUndefined();
    expect(desk.detailOf(reviewed.token)).toBeUndefined();
    expect(await runtime.runPromise(confirmNoticeQuestion(From.owner, reviewed))).toBe(false);
    await press("Ask Alpha about Second notice");
    await until(alpha, runtime, Notices, (s) => s.review.showing);
    expect(excerpt()).toContain(second.title);
    expect(excerpt()).not.toContain(second.text);
    await drawn(() => runtime.runPromise(setPhoneLocked(true)));
    await until(alpha, runtime, Notices, (s) => !s.review.showing);
    expect(document.body.textContent).not.toContain(second.title);
    expect(await runtime.runPromise(confirmNoticeQuestion())).toBe(false);
    expect(desk.snapshot()).toMatchObject({ drafts: [], spentTokens: [] });

    // spec/app/notices/index.md, "Changing owner drops the tap waiting for someone else, puts down the tap in hand and closes the question"
    await drawn(() => runtime.runPromise(setPhoneLocked(false)));
    await until(alpha, runtime, Collection, (c) => c.rows === 2);
    await press("Ask Alpha about Second notice");
    await until(alpha, runtime, Notices, (s) => s.review.showing);
    const spending = runtime.runSync(Deferred.make<void>());
    const spent = runtime.runSync(Deferred.make<boolean>());
    desk.setHooks({ spend: () => Effect.andThen(Deferred.succeed(spending, undefined), Deferred.await(spent)) });
    await drawn(() => runtime.runPromise(confirmNoticeQuestion()));
    await runtime.runPromise(Deferred.await(spending));
    await drawn(() => runtime.runPromise(switchCollectionOwner(2)));
    await drawn(() => runtime.runPromise(Deferred.succeed(spent, true)));
    await until(alpha, runtime, Notices, (s) => s.waiting.token === 0 && s.spending.token === 0);
    expect(desk.snapshot()).toMatchObject({ signedIn: 2, drafts: [], currentExcerpt: undefined });
    expect(document.body.textContent).not.toContain(second.title);
  });

  // spec/app/notices/collection.md, "Story: See and dismiss Alpha's own notices"
  // spec/app/notices/posting.md, "When the owner's tap on it is spent, nothing is posted after that"
  it("dismisses only the chosen Alpha notice and keeps the other available after a repeated dismissal", async () => {
    const { alpha } = await open(scene(), noticesMounts());
    const runtime = noticesArea.runtime(alpha);
    const rows = [
      { id: 51, title: "Monday brief", text: "Ready", at: 10 },
      { id: 52, title: "Tuesday brief", text: "Ready", at: 20 },
    ];
    const gate = { notifications: true, channelBlocked: false, groupBlocked: false };
    await drawn(() => runtime.runPromise(switchCollectionOwner(1)));
    for (const row of rows) {
      await drawn(() => runtime.runPromise(queueNotice({ id: row.id, title: row.title, body: row.text, channel: "MailOrBriefChannel", owner: 1 })));
      await drawn(() => runtime.runPromise(deliverNotice(row.id, gate, 1)));
      await until(alpha, runtime, Posting, (p) => PostingGen.held(p, row.id).attempt.outcome === "Confirmed");
    }
    await drawn(() => runtime.runPromise(showOwnNotices(rows, true, 1)));
    await until(alpha, runtime, Collection, (c) => c.own === rows.length && !c.on);
    await drawn(() => runtime.runPromise(openShade));
    const shelf = runtime.runSync(ShadeShelf);
    const old = shelf.snapshot().ownRows[1];
    expect(await runtime.runPromise(showOwnNotices([old, old], true, 1))).toBe(false);
    expect(shelf.snapshot().ownRows).toEqual(rows);
    await drawn(() => runtime.runPromise(showOwnNotices(rows, true, 1)));
    const selected = shelf.snapshot().ownRows[1];
    expect(await runtime.runPromise(dismissOwnRow(old, From.owner))).toBe(false);
    expect(PostingGen.held(await runtime.runPromise(Posting.use((m) => m.get())), 52).closed).toBe(false);
    await press("Dismiss Tuesday brief");
    await until(alpha, runtime, Posting, (p) => PostingGen.held(p, 52).closed && !PostingGen.held(p, 51).closed);
    expect(button("Dismiss Tuesday brief")).toBeUndefined();
    expect(await runtime.runPromise(dismissOwnRow(selected, From.owner))).toBe(false);
    expect(await runtime.runPromise(deliverNotice(52, gate, 1))).toBe(false);
    expect(runtime.runSync(ShadeShelf).snapshot().ownRows.map((row) => row.id)).toEqual([51]);
    await press("Dismiss Monday brief");
    await until(alpha, runtime, Posting, (p) => PostingGen.held(p, 51).closed);
    expect(runtime.runSync(PostingDesk).snapshot().posted).toEqual([51, 52]);
    expect(button("Dismiss Monday brief")).toBeUndefined();
  });

  // spec/app/notices/index.md, "Story: Open what I tapped"; spec/app/notices/index.md, "Story: Ask Alpha about a notice"; spec/app/notices/index.md, "Story: Change owner or restart with a tap in hand"
  it("Routes taps with single-use token spending and Ask Alpha excerpt review (spec/app/notices/index.md, \"Story: Open what I tapped\"; spec/app/notices/index.md, \"Story: Ask Alpha about a notice\"; spec/app/notices/index.md, \"Story: Change owner or restart with a tap in hand\")", async () => {
    const { alpha } = await open(scene(), noticesMounts());
    const runtime = noticesArea.runtime(alpha);

    // spec/app/notices/index.md, "A new tap for the owner signed in replaces the one waiting, and closes a question still under review"
    let second = 0;
    await drawn(async () => {
      await runtime.runPromise(queueNotice({ id: 101, title: "Flight gate", body: "Gate B12", channel: "AssistantChannel", owner: 1 }));
      const first = await runtime.runPromise(tapNotice({ source: "Workflow", title: "Old run", appLabel: "Workflows", text: "", asks: false, reviewable: false, owner: 1 }));
      second = await runtime.runPromise(tapNotice({ source: "Own", noticeId: 101, title: "Flight gate", appLabel: "Alpha", text: "Gate B12", asks: false, reviewable: true, owner: 1 }));
      expect(second).toBeGreaterThan(first);
      await runtime.runPromise(openWaitingTap());
    });
    await until(alpha, runtime, Notices, (s) => s.waiting.token === 0 && s.opening === 0);
    const postingAfterSpend = await runtime.runPromise(Effect.flatMap(Posting, (m) => m.get()));
    expect(PostingGen.held(postingAfterSpend, 101).closed).toBe(true);
    const deskSnap1 = await runtime.runPromise(Effect.flatMap(NoticeDesk, (d) => Effect.sync(() => d.snapshot())));
    expect(deskSnap1.spentTokens).toEqual([second]);

    // spec/app/notices/index.md, "The owner closing the review gives the tap back: nothing is drafted, the notice can be tapped again, and the publisher is told once"
    await drawn(() => runtime.runPromise(switchCollectionOwner(1)));
    const shelf = runtime.runSync(ShadeShelf);
    shelf.setSourceRows([{
      id: "shade-1",
      appLabel: "Mail",
      title: "Contract draft",
      text: "Please sign by 5pm",
      at: 50,
      owned: true,
      secret: false,
      clearable: true,
    }]);
    await drawn(() => runtime.runPromise(setCollectionConsent(true, true, true, 1, From.owner)));
    await drawn(() => runtime.runPromise(chooseCollectionApp(From.owner)));
    await drawn(() => runtime.runPromise(observeListenerAccess("Granted", true)));
    await until(alpha, runtime, Collection, (c) => c.rows === 1);
    await drawn(() => runtime.runPromise(askAboutShadeRow(shelf.snapshot().rows[0], 1)));
    await until(alpha, runtime, Notices, (s) => s.review.showing);
    expect(document.body.textContent).toContain("Ask Alpha about this notice");
    expect(document.body.textContent).toContain("Contract draft");
    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card": the notice shared with Alpha is withheld from the agent.
    expect(seeScreen(document)).toMatchObject({ controls: [], text: "" });

    await drawn(() => runtime.runPromise(closeNoticeQuestion(From.owner)));
    await until(alpha, runtime, Notices, (s) => !s.review.showing && s.waiting.token === 0);

    // spec/app/notices/index.md, "The notice can change while its question is under review, and the review then no longer counts until it is read again"
    shelf.setSourceRows([{
      id: "shade-2",
      title: "Delivery update",
      appLabel: "Packages",
      text: "Arriving today",
      at: 51,
      owned: true,
      secret: false,
      clearable: true,
    }]);
    const previousTicket = shelf.snapshot().ticket;
    await drawn(() => runtime.runPromise(observeListenerAccess("Granted", true)));
    await until(alpha, runtime, Collection, (s) => s.rows === 1 && s.listing.ticket !== previousTicket);
    await drawn(() => runtime.runPromise(askAboutShadeRow(shelf.snapshot().rows[0], 1)));
    await until(alpha, runtime, Notices, (s) => s.review.showing);
    const oldReview = runtime.runSync(NoticeDesk).snapshot().currentExcerpt!;
    const askToken = oldReview.token;
    await drawn(() => runtime.runPromise(markReviewedNoticeChanged()));
    expect(await runtime.runPromise(confirmNoticeQuestion(From.owner))).toBe(false);
    await drawn(() => runtime.runPromise(askAboutWaitingTap()));
    await until(alpha, runtime, Notices, (s) => s.review.showing && s.review.shown === s.review.revision);
    expect(await runtime.runPromise(confirmNoticeQuestion(From.owner, oldReview))).toBe(false);
    expect(await runtime.runPromise(closeNoticeQuestion(From.owner, oldReview))).toBe(false);

    // spec/app/notices/index.md, "The question is drafted only once its tap is spent, from the notice that was confirmed, for its owner still signed in; a spent tap that drafts nothing is reported, and one Android would not spend keeps its tap"
    await drawn(() => runtime.runPromise(confirmNoticeQuestion(From.owner)));
    await until(alpha, runtime, Notices, (s) => s.spending.token === 0 && s.waiting.token === 0);
    const deskSnap2 = await runtime.runPromise(Effect.flatMap(NoticeDesk, (d) => Effect.sync(() => d.snapshot())));
    expect(deskSnap2.spentTokens).toEqual([second, askToken]);
    expect(deskSnap2.drafts).toHaveLength(1);
    expect(deskSnap2.drafts[0]?.prompt).toContain("Delivery update");

    // spec/app/notices/index.md, "Changing owner drops the tap waiting for someone else, puts down the tap in hand and closes the question"
    await drawn(async () => {
      await runtime.runPromise(tapNotice({ source: "Workflow", title: "Owner 1 only", appLabel: "Workflows", text: "", asks: false, reviewable: false, owner: 1 }));
      await runtime.runPromise(switchNoticeOwner(2));
    });
    await until(alpha, runtime, Notices, (s) => s.waiting.token === 0);
    await drawn(() => runtime.runPromise(restartNotices()));
  });

  // spec/app/notices/deletions.md, "Story: Delete several things, each with its own Undo"; spec/app/notices/deletion.md, "Undo is offered at least ten seconds, and longer still when Android asks toasts to stay longer"; spec/app/notices/deletions.md, "Story: Change owner or restart with deletions pending"
  it("Handles concurrent deferred deletions with scale-adjusted Undo timing and restart recovery (spec/app/notices/deletions.md, \"Story: Delete several things, each with its own Undo\"; spec/app/notices/deletion.md, \"Undo is offered at least ten seconds, and longer still when Android asks toasts to stay longer\"; spec/app/notices/deletions.md, \"Story: Change owner or restart with deletions pending\")", async () => {
    const { alpha } = await open(scene(), noticesMounts());
    const runtime = noticesArea.runtime(alpha);

    await drawn(async () => {
      await runtime.runPromise(switchDeletionsOwner(1));
      await runtime.runPromise(Effect.flatMap(Toasts, (t) => t.send({ type: "askScale" })));
      const toastState = await runtime.runPromise(Effect.flatMap(Toasts, (t) => t.get()));
      await runtime.runPromise(Effect.flatMap(Toasts, (t) => t.send({ type: "scaled", ticket: toastState.scaling.ticket, scale: 150, ok: true })));
    });
    await until(alpha, runtime, Toasts, (t) => t.scale === 150);

    let n1 = 0;
    let n2 = 0;
    await drawn(async () => {
      n1 = await runtime.runPromise(queueDeletion({ itemId: 11, area: "calendar", title: "Standup" }));
      n2 = await runtime.runPromise(queueDeletion({ itemId: 12, area: "reminders", title: "Buy milk" }));
    });
    await until(alpha, runtime, Deletions, (d) =>
      DeletionsGen.held(d, n1).window.holding === "Held" && DeletionsGen.held(d, n2).window.holding === "Held",
    );

    // spec/app/notices/deletions.md, "An item is in hand in at most one deletion, and one that was deleted or cannot be told is never queued again"
    expect(await runtime.runPromise(queueDeletion({ itemId: 11, area: "calendar", title: "Standup duplicate" }))).toBe(0);

    expect(document.querySelector("[data-alpha-deletions-bar]")?.textContent).toContain("Standup");
    expect(document.querySelector("[data-alpha-deletions-bar]")?.textContent).toContain("Buy milk");

    // spec/app/notices/deletion.md, "Undo is offered at least ten seconds, and longer still when Android asks toasts to stay longer"
    await later(alpha, 10_000);
    const mid = await runtime.runPromise(Effect.flatMap(Deletions, (m) => m.get()));
    expect(DeletionsGen.held(mid, n2).window.holding).toBe("Held");

    await drawn(() => runtime.runPromise(undoDeletion(n1)));
    await until(alpha, runtime, Deletions, (d) => DeletionsGen.held(d, n1).window.holding === "Undone");

    await later(alpha, 6_000);
    await until(alpha, runtime, Deletions, (d) => DeletionsGen.held(d, n2).attempt.outcome === "Confirmed");
    const deskSnap = await runtime.runPromise(Effect.flatMap(DeletionDesk, (d) => Effect.sync(() => d.snapshot())));
    expect(deskSnap.restored).toEqual([n1]);
    expect(deskSnap.committed).toEqual([n2]);

    // spec/app/notices/deletion.md, "Story: See how a deletion ended"
    // spec/app/notices/deletions.md, "Story: See how my deletions ended"
    expect(document.querySelector("[data-alpha-deletions-bar]")?.textContent).toContain("Deleted Buy milk");
    await press("Dismiss Buy milk");
    await until(alpha, runtime, Deletions, (d) => DeletionsGen.held(d, n2).dismissed);
    expect(button("Dismiss Buy milk")).toBeUndefined();
    expect(runtime.runSync(DeletionDesk).snapshot().dismissed).toEqual([n2]);

    // spec/app/notices/deletions.md, "A restart marks every deletion it left unsettled to be picked up, and each is then picked up once: written again, paused, or read back"
    let n3 = 0;
    await drawn(async () => {
      n3 = await runtime.runPromise(queueDeletion({ itemId: 13, area: "notes", title: "Scratchpad" }));
    });
    await until(alpha, runtime, Deletions, (d) => DeletionsGen.held(d, n3).window.holding === "Held");
    await drawn(() => runtime.runPromise(markDeletionItemChanged(n3)));
    // spec/app/notices/deletion.md, "Story: Change owner or restart with a deletion pending"
    await drawn(() => runtime.runPromise(restartDeletions()));
    await until(alpha, runtime, Deletions, (d) => d.interrupted.includes(n3));
    await drawn(() => runtime.runPromise(recoverDeletions()));
    await until(alpha, runtime, Deletions, (d) => d.interrupted.length === 0 && DeletionsGen.held(d, n3).paused);
  });

  // spec/app/notices/posting.md, "A channel in a group the owner blocked is off, and reminder, call and text channels are in no group"; spec/app/notices/posting.md, "A refused post is tried again once, under the same identity; refused again, it is not tried any more"; spec/app/notices/reminders.md, "Story: Have the agent set reminders"; spec/app/notices/reminders.md, "Story: Pick up reminders after a restart"
  it("Refuses blocked channel groups while keeping reminders ungrouped, enforces single retry, and coordinates notice reminders (spec/app/notices/posting.md, \"A channel in a group the owner blocked is off, and reminder, call and text channels are in no group\"; spec/app/notices/posting.md, \"A refused post is tried again once, under the same identity; refused again, it is not tried any more\"; spec/app/notices/reminders.md, \"Story: Have the agent set reminders\"; spec/app/notices/reminders.md, \"Story: Pick up reminders after a restart\")", async () => {
    const { alpha } = await open(scene(), noticesMounts());
    const runtime = noticesArea.runtime(alpha);

    expect(ALPHA_CHANNEL_GROUPS).toHaveLength(4);
    expect([
      canPostToChannel("AssistantChannel", { notifications: true, channelBlocked: false, groupBlocked: true }),
      canPostToChannel("WorkflowChannel", { notifications: true, channelBlocked: false, groupBlocked: true }),
      canPostToChannel("ReminderChannel", { notifications: true, channelBlocked: false, groupBlocked: true }),
      canPostToChannel("CallOrTextChannel", { notifications: true, channelBlocked: false, groupBlocked: true }),
      canPostToChannel("ReminderChannel", { notifications: true, channelBlocked: true, groupBlocked: false }),
    ]).toEqual([false, false, true, true, false]);

    await runtime.runPromise(queueNotice({ id: 201, title: "Digest ready", body: "Morning brief", channel: "MailOrBriefChannel", owner: 1 }));
    expect(await runtime.runPromise(deliverNotice(201, { notifications: true, channelBlocked: false, groupBlocked: true }, 1))).toBe(false);
    await until(alpha, runtime, Posting, (p) => PostingGen.held(p, 201).blocked);

    // spec/app/notices/posting.md, "A refused post is tried again once, under the same identity; refused again, it is not tried any more"
    await runtime.runPromise(Effect.flatMap(PostingDesk, (desk) => Effect.sync(() => {
      desk.setHooks({ post: () => Effect.succeed({ shown: false, known: true }) });
    })));
    await runtime.runPromise(deliverNotice(201, { notifications: true, channelBlocked: false, groupBlocked: false }, 1));
    await until(alpha, runtime, Posting, (p) => PostingGen.held(p, 201).attempt.outcome === "Refused" && !PostingGen.held(p, 201).retried);
    expect(await runtime.runPromise(retryNoticeDelivery(201))).toBe(true);
    await runtime.runPromise(deliverNotice(201, { notifications: true, channelBlocked: false, groupBlocked: false }, 1));
    await until(alpha, runtime, Posting, (p) => PostingGen.held(p, 201).attempt.outcome === "Refused" && PostingGen.held(p, 201).retried);
    expect(await runtime.runPromise(retryNoticeDelivery(201))).toBe(false);
    expect(await runtime.runPromise(acknowledgeNotice(201))).toBe(true);

    await runtime.runPromise(Effect.flatMap(PostingDesk, (desk) => Effect.sync(() => {
      desk.setHooks({ post: () => Effect.succeed({ shown: true, known: true }) });
    })));
    await runtime.runPromise(queueNotice({ id: 202, title: "Approval", body: "Ready", channel: "AssistantChannel", owner: 1 }));
    await runtime.runPromise(markNoticeSpent(202));
    expect(await runtime.runPromise(deliverNotice(202, { notifications: true, channelBlocked: false, groupBlocked: false }, 1))).toBe(false);
    // spec/app/notices/posting.md, "Story: Change owner or restart with a notice out"
    await runtime.runPromise(queueNotice({ id: 203, title: "New reply", body: "Read reply", channel: "AssistantChannel", owner: 1 }));
    expect(await runtime.runPromise(deliverNotice(203, { notifications: true, channelBlocked: false, groupBlocked: false }, 1))).toBe(true);
    await until(alpha, runtime, Posting, (p) => PostingGen.held(p, 203).attempt.outcome === "Confirmed");
    await runtime.runPromise(concealNoticesForOwner(2));
    await runtime.runPromise(restartAndCheckPosting());
    await until(alpha, runtime, Posting, (p) => PostingGen.held(p, 203).closed && p.interrupted.length === 0);
    const posting = runtime.runSync(PostingDesk).snapshot();
    expect(posting.withdrawn).toEqual([203]);
    expect(posting.posted.filter((id) => id === 203)).toEqual([203]);

    // spec/app/notices/reminders.md, "The agent creates a reminder under a new number; while one is unconfirmed or not saved, another needs the owner's explicit choice, and past a few the agent is refused and the owner told until one is saved or discarded"
    // spec/app/notices/reminders.md, "Story: See my reminders as they are"
    await runtime.runPromise(readNoticeReminders());
    await until(alpha, runtime, NoticeReminders, (r) => !r.stale);

    expect(await runtime.runPromise(createNoticeReminder({ number: 1, title: "Take meds", at: 500, daily: true, approval: 1, signedIn: 1 }))).toBe(true);
    await until(alpha, runtime, NoticeReminders, (r) => NoticeRemindersGen.held(r, 1).status === "Scheduled");

    // spec/app/notices/reminder.md, "Story: Be reminded on time"
    expect(await runtime.runPromise(ringNoticeReminder(1, 1, true))).toBe(false);
    await later(alpha, 500);
    expect(await runtime.runPromise(ringNoticeReminder(1, 1, false))).toBe(false);
    expect(await runtime.runPromise(ringNoticeReminder(1, 1, true))).toBe(true);
    await until(alpha, runtime, NoticeReminders, (r) => NoticeRemindersGen.held(r, 1).status === "Posted");

    // spec/app/notices/reminder.md, "Android's answer settles the change: done, saved without its alert, refused with a reason, or lost; a lost answer, and a reopening, are read back once before they settle"
    // spec/app/notices/reminder.md, "Story: Complete, snooze, reopen or remove"
    // spec/app/notices/reminders.md, "Story: Act on my reminders"
    expect(await runtime.runPromise(decideNoticeReminder({ number: 1, change: "Complete", seen: 0, fresh: 2, target: 0, signedIn: 1 }))).toBe(false);
    expect(await runtime.runPromise(decideNoticeReminder({ number: 1, change: "Complete", seen: 1, fresh: 2, target: 0, signedIn: 1 }))).toBe(true);
    await until(alpha, runtime, NoticeReminders, (r) => NoticeRemindersGen.held(r, 1).status === "Scheduled" && NoticeRemindersGen.held(r, 1).at === 600);

    // spec/app/notices/reminders.md, "A restart marks every reminder to be picked up and the list out of date, and each reminder is then picked up once: read back if a change was sent, armed again if it has a time"
    // spec/app/notices/reminder.md, "Story: Pick up a reminder after a restart"
    await runtime.runPromise(restartAndRecoverNoticeReminders());
    await until(alpha, runtime, NoticeReminders, (r) => r.interrupted.length === 0);
    const remSnap = await runtime.runPromise(Effect.flatMap(NoticeRemindersDesk, (d) => Effect.sync(() => d.snapshot())));
    expect(await runtime.runPromise(ringNoticeReminder(1, 1, true))).toBe(false);
    expect(remSnap.withdrawn).toEqual([1]);
    expect(remSnap.armed.some((a) => a.number === 1 && a.at === 600)).toBe(true);
  });

  it('Withdraws a deferred deletion Undo toast when owner switches immediately after recording (spec/app/notices/deletions.md, "The phone says who is signed in; another owner then sees none of the notice, and each Undo offered to the owner before is withdrawn")', async () => {
    const mounted = await open(scene(), noticesMounts());
    const runtime = noticesArea.runtime(mounted.alpha);

    await drawn(() => runtime.runPromise(Effect.gen(function* () {
      yield* switchDeletionsOwner(1);
      const desk = yield* DeletionDesk;
      desk.setHooks({
        record: () => Effect.never,
      });
    })));
    let number = 0;
    await drawn(async () => {
      number = await runtime.runPromise(queueDeletion({ itemId: 909, area: "notes", title: "Private note", message: "Deleted Private note" }));
    });
    expect(number).toBeGreaterThan(0);

    await drawn(() => runtime.runPromise(Effect.gen(function* () {
      const deletions = yield* Deletions;
      yield* deletions.send({ type: "recorded", number, ok: true, start: 0, chars: 20, scale: 100 });
      yield* switchDeletionsOwner(2);
    })));
    await later(mounted.alpha, 100);

    const toastState = await runtime.runPromise(Toasts.use((t) => t.get()));
    const hasLeakedUndo = (toastState.showing && toastState.current.area === "deletions" && toastState.current.about === number)
      || toastState.undos.some((u) => u.area === "deletions" && u.about === number);
    expect(hasLeakedUndo).toBe(false);
  });
});
