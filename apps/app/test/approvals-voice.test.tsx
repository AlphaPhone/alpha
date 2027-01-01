// @vitest-environment happy-dom
// spec/app/settings/preferences.md, "Asked to change the appearance, the agent chooses it as the owner would, and never the legible text"
// spec/app/settings/preferences.md, "Ask before Alpha acts covers the agent's actions on the web, with the camera, in Photos and Files, its reading of the latest texter's number and its text drafts"
// spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
// spec/app/phone/index.md, "The agent reads the newest calls of the window the owner asked about, and only missed ones when asked"
// spec/app/messages/index.md, "The agent reads only the recent texts the owner asked about, and changes nothing"
// spec/app/calendar/sharing.md, "The days the owner asked about are read from the calendars Calendar shows, with titles and times alone"
// spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"
import { afterEach, describe, expect, it, vi } from "vitest";
import { Effect, Layer, Stream } from "effect";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Messages } from "../gen/app__messages.effect.vibe";
import { Machine as Phone } from "../gen/app__phone.effect.vibe";
import * as Prefs from "../gen/app__settings__preferences.effect.vibe";
import * as Shell from "../gen/app__shell.effect.vibe";
import * as Voice from "../gen/app__voice.effect.vibe";
import { Agent, type Reached } from "../src/platform/agent.vibe";
import { forgetOwner, launchOwnerOf, ownerAt } from "../src/platform/owner.vibe";
import { closeAll, drawn, goHome, later, only, press, underAct, until } from "./alpha.tsx";
import { prepared } from "./fakes/notes.ts";
import { scene, type Scene } from "./fakes/scene.ts";
import { alsoPending, textReview, type TextReviewScene } from "./fakes/text-review.ts";
import { approveButtons, discardQuestion, bindDirect, deviceReceipts, directProposal, lastOwnerTurn, openAssistant, reviewProposal, sendTyped, setAskFirst, speak, startVoice } from "./review-support.tsx";

underAct();
afterEach(closeAll);

const mounts = only("home", "assistant", "view:Settings", "view:Messages", "view:Notes", "view:Phone", "view:Calendar", "notice");

function bindDirectRead(world: Scene, review: TextReviewScene) {
  const { conversationId, messageId, requestId } = lastOwnerTurn(world);
  if (requestId === undefined) throw new Error("Alpha sent the owner turn without its request id");
  const proposals = [review.proposal, ...review.others];
  for (const proposal of proposals) proposal.payload.requestMessageId = messageId;
  review.readOrigin = { version: 1, requestId, conversationId, inReplyTo: messageId };
  return proposals.map(({ id }) => directProposal(id));
}

function nextProposal(review: TextReviewScene, id: string, operation: TextReviewScene["proposal"]["payload"]["operation"]) {
  review.proposal.id = id;
  review.proposal.state = "pending";
  review.proposal.payload.operation = operation;
  review.proposal.payload.requestMessageId = undefined;
  review.readOrigin = undefined;
  review.others.length = 0;
}

const bootApp = (world: Scene, askFirst: boolean, sheet = true) => openAssistant(world, mounts, { askFirst, sheet });

async function bootInSettings(world: Scene, review: TextReviewScene) {
  world.telephony.textReview = review;
  const booted = await bootApp(world, false, false);
  await drawn(() => booted.alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.send({ type: "openView", view: "Settings" }))));
  return booted;
}

const declineButtons = () => [...document.querySelectorAll("button")].filter((one) => one.textContent === "Decline");

describe("Approvals mode, Legible text consequence, compound reviews, and Voice reads", () => {
  it.each(["stay", "leave", "return"] as const)(`checks the original Calendar create approval after Android grants access (%s) (spec/app/calendar/actions.md, "Creating on the phone asks Android for access first; a refusal fails before the phone's review")`, async (visit) => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const review = textReview(world.notes.owner, "calendar-create", {
      type: "calendar_create", source: { sourceId: "local", sourceRevision: "1".repeat(64) },
      fields: { title: "Dentist", description: "", location: "", start: "2026-12-07T12:00:00.000Z", end: "2026-12-07T13:00:00.000Z", timeZone: "UTC" },
    });
    world.telephony.textReview = review;
    const { alpha, area } = await bootApp(world, true);
    world.ask.nextReplyChunks = ["Review the new event."];
    world.ask.nextActions = () => {
      review.proposal.payload.requestMessageId = lastOwnerTurn(world).messageId;
      return [reviewProposal(review.proposal.id)];
    };
    await sendTyped(alpha, area, "Add Dentist to my phone calendar.");
    await drawn(() => vi.waitFor(() => expect(approveButtons()).toHaveLength(1)));
    const grant = Promise.withResolvers<void>();
    world.calendar.accessGate = grant.promise;
    const asked = world.calendar.asked;
    try {
      await drawn(() => approveButtons()[0]?.click());
      await vi.waitFor(() => expect(world.calendar.asked).toBe(asked + 1));
      if (visit !== "stay") {
        await drawn(() => alpha.runtime.runPromise(Shell.Machine.use((shell) => shell.send({ type: "openView", view: "Notes" }))));
        await until(alpha, area, Conversation, (s) => s.context.showing.tag === "App" && s.context.showing.view === "Notes");
      }
      if (visit === "return") {
        await drawn(() => alpha.runtime.runPromise(Shell.Machine.use((shell) => shell.send({ type: "goHome" }))));
        await until(alpha, area, Conversation, (s) => s.context.showing.tag === "Home");
      }
    } finally {
      grant.resolve();
    }
    await drawn(() => vi.waitFor(() => expect(review.receipts).toHaveLength(1)));
    expect(world.calendar.reviewed).toEqual(visit === "stay" ? ["calendar_create calendar-create"] : []);
    expect(review.receipts[0]).toMatchObject({ operationId: "calendar-create", outcome: visit === "stay" ? "applied" : "failed" });
  });

  // spec/app/settings/preferences.md, "Asked to change the appearance, the agent chooses it as the owner would, and never the legible text"
  it("withholds Legible text from Ask Alpha screen controls so screen_press never runs even with Ask before Alpha acts off", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const review = textReview(world.notes.owner, "press-legible", { type: "screen_press", label: "Legible text" });
    const { alpha, area } = await bootInSettings(world, review);
    await press("General");
    await press(/^Display/);
    await drawn(() => vi.waitFor(() => {
      const label = [...document.querySelectorAll("label")].find((one) => one.textContent?.includes("Legible text"));
      const toggle = label?.htmlFor ? document.getElementById(label.htmlFor) : null;
      expect(toggle?.getAttribute("role")).toBe("switch");
      expect(toggle?.closest("[data-screen-withheld]")).not.toBeNull();
    }));

    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.send({ type: "raise", detent: "Sheet" }))));
    await until(alpha, alpha.runtime, Shell.Machine, (s) => s.assistant === "Sheet");
    await until(alpha, area, Conversation, (s) => s.context.showing.tag === "App" && s.context.showing.view === "Settings");
    world.ask.nextReplyChunks = ["Pressing Legible text."];
    world.ask.nextActions = () => bindDirect(world, review);
    await sendTyped(alpha, area, "Turn on Legible text");

    await later(alpha, 300);
    expect([approveButtons(), review.claims, review.receipts]).toEqual([[], [], []]);
    expect((await alpha.runtime.runPromise(Effect.flatMap(Prefs.Machine, (m) => m.get()))).keptLegible).toBe(false);
  });

  // spec/app/settings/preferences.md, "Ask before Alpha acts covers the agent's actions on the web, with the camera, in Photos and Files, its reading of the latest texter's number and its text drafts"; spec/app/settings/preferences.md, "Asked to change the appearance, the agent chooses it as the owner would, and never the legible text"
  it("runs direct system_appearance and a plain screen_press at once while Ask before Alpha acts is on", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const review = textReview(world.notes.owner, "ask-dark", { type: "system_appearance", theme: "dark" });
    review.extraCapabilities.push("system.controls.v1", "screen.control.v1");
    world.telephony.textReview = review;
    const { alpha, area } = await bootApp(world, true);

    world.ask.nextReplyChunks = ["Switching to dark mode."];
    world.ask.nextActions = () => bindDirect(world, review);
    await sendTyped(alpha, area, "Switch to dark mode");

    await drawn(() => vi.waitFor(() => expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "ask-dark" })]), { timeout: 10_000 }));
    expect([approveButtons(), document.documentElement.classList.contains("dark")]).toEqual([[], true]);

    nextProposal(review, "ask-notes", { type: "screen_press", label: "Notes" });
    world.ask.nextReplyChunks = ["Opening Notes."];
    world.ask.nextActions = () => bindDirect(world, review);
    await sendTyped(alpha, area, "Press Notes");

    await drawn(() => vi.waitFor(() => expect(review.claims).toContain("ask-notes"), { timeout: 10_000 }));
    expect(approveButtons()).toEqual([]);
  });

  it('in Voice under "Discard this draft?" tells Discard as its answer and draws no card for it, and while a card waits tells it only as consequential and runs no spoken yes (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const review = textReview(world.notes.owner, "voice-review-discard", { type: "screen_press", label: "Discard" });
    const { alpha, area } = await bootInSettings(world, review);
    await until(alpha, alpha.runtime, Shell.Machine, (s) => Shell.showing(s, "Settings") && s.assistant === "Bar");
    const question = discardQuestion();
    await startVoice(alpha, area);
    world.ask.metadata = [];
    const sent = (turn: number) => world.ask.metadata?.[turn] as { readonly pendingReviews?: readonly unknown[]; readonly screen?: { readonly controls: ReadonlyArray<{ readonly label: string }> } } | undefined;
    const discardSent = (turn: number) => sent(turn)?.screen?.controls.find(({ label }) => label === "Discard");

    world.ask.nextReplyChunks = ["Review Discard on your phone."];
    world.ask.nextActions = () => [reviewProposal("voice-review-discard")];
    await drawn(() => speak(world, "Discard it for review"));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 1 && !s.reviewPending && s.phase === "Listening");
    await later(alpha, 300);
    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card": a spoken turn tells the question's Discard as its answer; spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front": no spoken card stands for it.
    expect([discardSent(0), approveButtons(), question.discarded()]).toEqual([{ role: "button", label: "Discard", consequence: "destructive", answers: true }, [], 0]);

    nextProposal(review, "voice-answered-discard", { type: "screen_press", label: "Discard" });
    const spokenBefore = world.voice.spoken.length;
    world.ask.nextReplyChunks = ["I’ve prepared that action."];
    world.ask.nextActions = () => bindDirect(world, review);
    await drawn(() => speak(world, "Yes, discard it"));
    const direct: unknown = expect.objectContaining({ outcome: "applied", operationId: "voice-answered-discard" });
    await deviceReceipts(alpha, review).toEqual([direct]);
    await until(alpha, area, Voice.Machine, (s) => s.sent === 2 && !s.reviewPending && s.phase === "Listening");
    expect(question.discarded()).toBe(1);
    const said = world.voice.spoken.slice(spokenBefore).map(({ text }) => text).join(" ");
    expect(said).toContain("Discard");
    expect(said).not.toContain("prepared");
    expect(document.querySelector("[data-alpha-device-receipt]")?.textContent).toContain("Discard");

    nextProposal(review, "voice-review-keep", { type: "screen_press", label: "Keep" });
    world.ask.nextReplyChunks = ["Review Keep on your phone."];
    world.ask.nextActions = () => [reviewProposal("voice-review-keep")];
    await drawn(() => speak(world, "Maybe keep it"));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 3 && s.reviewPending && s.phase === "Listening");
    await drawn(() => vi.waitFor(() => expect(approveButtons()).toHaveLength(1)));

    nextProposal(review, "voice-press-discard", { type: "screen_press", label: "Discard" });
    world.ask.nextReplyChunks = ["Discarding the draft."];
    world.ask.nextActions = () => bindDirect(world, review);
    await drawn(() => speak(world, "Yes, discard it"));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 4 && s.phase === "Listening");
    await later(alpha, 300);
    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card": while the Keep card waits for a spoken yes, Discard is told only as consequential, and the press does not run at once.
    expect([sent(3)?.pendingReviews?.length, discardSent(3), question.discarded(), review.receipts]).toEqual([1, { role: "button", label: "Discard", consequence: "destructive" }, 1, [direct]]);
    question.unmount();
  });

  // spec/app/phone/index.md, "The agent reads the newest calls of the window the owner asked about, and only missed ones when asked"; spec/app/messages/index.md, "The agent reads only the recent texts the owner asked about, and changes nothing"
  it("keeps direct calls_read_recent behind a review card when Ask before Alpha acts is on, then completes on Approve, and with it off runs both reads one typed message asks for", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    world.telephony.calls.push({ id: 1, number: "+14155550100", name: "Maya Chen", date: Date.now() - 60_000, type: "missed", seconds: 0 });
    world.telephony.texts.push({ id: 2, thread: 2, address: "+14155550122", box: "inbox", date: Date.now() - 60_000, body: "Lunch at noon?", read: false });
    const review = textReview(world.notes.owner, "ask-calls", { type: "calls_read_recent", window: "today", missedOnly: true });
    review.extraCapabilities.push("messages.recent-read.v1");
    world.telephony.textReview = review;
    const { alpha, area } = await bootApp(world, true);

    world.ask.nextReplyChunks = ["Checking your missed calls."];
    world.ask.nextActions = () => bindDirectRead(world, review);
    await sendTyped(alpha, area, "Did I miss any calls today?");

    await drawn(() => vi.waitFor(() => expect(document.body.textContent).toContain("Check recent calls")));
    await later(alpha, 300);
    expect([review.claims, review.completions]).toEqual([[], []]);

    await drawn(() => approveButtons()[0]?.click());
    await drawn(() => vi.waitFor(() => expect(review.completions).toHaveLength(1), { timeout: 10_000 }));
    await drawn(() => vi.waitFor(() => expect(document.body.textContent).toContain("The reviewed read answered the original request.")));
    expect([document.body.textContent?.includes("Checking your missed calls."), document.querySelector("[data-alpha-device-receipt]")]).toEqual([false, null]);

    await setAskFirst(alpha, false);
    nextProposal(review, "typed-calls", { type: "calls_read_recent", window: "today" });
    alsoPending(review, "typed-texts", { type: "messages_read_recent", window: "today" });
    world.ask.nextReplyChunks = ["Checking your calls and texts."];
    world.ask.nextActions = () => bindDirectRead(world, review);
    await sendTyped(alpha, area, "Who called and texted me today?");
    await drawn(() => vi.waitFor(() => expect(review.completions).toHaveLength(3), { timeout: 10_000 }));
    expect(review.claims.slice(-2).toSorted()).toEqual(["typed-calls", "typed-texts"]);
    await drawn(() => vi.waitFor(() => expect(document.body.textContent).not.toContain("Checking your calls and texts.")));
    expect(document.querySelector("[data-alpha-device-receipt]")).toBeNull();
  });

  // spec/app/settings/preferences.md, "Asked to change the appearance, the agent chooses it as the owner would, and never the legible text"
  it("runs both openAsked and VIEWS for a non-owning view, falls back compound direct ops to review cards, and shows GroundedForReview system_*", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const review = textReview(world.notes.owner, "dark-and-settings", { type: "system_appearance", theme: "dark" });
    world.telephony.textReview = review;
    const { alpha, area } = await bootApp(world, false);

    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Turning on dark mode and opening Settings."];
    world.ask.nextActions = (metadata) => {
      const rawClientId = (metadata as { viewClientId?: unknown } | undefined)?.viewClientId;
      const clientId = typeof rawClientId === "string" ? rawClientId : "";
      review.proposal.payload.requestMessageId = lastOwnerTurn(world).messageId;
      return [directProposal(review.proposal.id), prepared(clientId, "settings", false)];
    };
    await sendTyped(alpha, area, "Turn on dark mode and open Settings");

    await drawn(() => vi.waitFor(() => expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "dark-and-settings" })]), { timeout: 10_000 }));
    await until(alpha, alpha.runtime, Shell.Machine, (s) => Shell.showing(s, "Settings"));
    expect(document.documentElement.classList.contains("dark")).toBe(true);

    nextProposal(review, "comp-theme", { type: "system_appearance", theme: "light" });
    alsoPending(review, "comp-vol", { type: "system_volume", stream: "media", percent: 50 });
    await until(alpha, area, Conversation, (s) => s.context.showing.tag === "App" && s.context.showing.view === "Settings");
    world.ask.nextReplyChunks = ["Updating appearance and volume."];
    world.ask.nextActions = () => {
      const id = lastOwnerTurn(world).messageId;
      review.proposal.payload.requestMessageId = id;
      if (review.others[0] !== undefined) review.others[0].payload.requestMessageId = id;
      return [directProposal("comp-theme"), directProposal("comp-vol")];
    };
    await sendTyped(alpha, area, "Switch to light mode and set volume to 50 percent");

    await drawn(() => vi.waitFor(() => expect(approveButtons()).toHaveLength(2)));
    expect(review.claims).not.toContain("comp-theme");
    expect(review.claims).not.toContain("comp-vol");

    nextProposal(review, "rev-vol", { type: "system_volume", stream: "media", percent: 25 });
    world.ask.nextReplyChunks = ["Review this volume change."];
    world.ask.nextActions = () => [reviewProposal(review.proposal.id)];
    await sendTyped(alpha, area, "Turn volume down to 25 percent");

    await drawn(() => vi.waitFor(() => expect(approveButtons()).toHaveLength(1)));
    await drawn(() => approveButtons()[0]?.click());
    await drawn(() => vi.waitFor(() => expect(review.receipts).toContainEqual(expect.objectContaining({ outcome: "applied", operationId: "rev-vol" })), { timeout: 10_000 }));
  });

  // spec/app/phone/index.md, "The agent reads the newest calls of the window the owner asked about, and only missed ones when asked"; spec/app/messages/index.md, "The agent reads only the recent texts the owner asked about, and changes nothing"
  it.each(["stay", "return"] as const)("in Voice with Ask before Alpha acts off, executes calls_read_recent and messages_read_recent directly and speaks the read-completion answer, then prepares an event in Calendar (%s)", async (visit) => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    world.telephony.calls.push({ id: 1, number: "+14155550100", name: "Maya Chen", date: Date.now() - 60_000, type: "missed", seconds: 0 });
    world.telephony.texts.push({ id: 2, thread: 2, address: "+14155550122", box: "inbox", date: Date.now() - 60_000, body: "Lunch at noon?", read: false });
    const review = textReview(world.notes.owner, "voice-calls", { type: "calls_read_recent", window: "today" });
    review.extraCapabilities.push("calls.recent-read.v1", "messages.recent-read.v1", "calendar.draft.v1");
    world.telephony.textReview = review;
    const { alpha, area } = await bootApp(world, false, false);
    await startVoice(alpha, area);

    const beforeCalls = world.voice.spoken.length;
    world.ask.nextReplyChunks = ["Checking your recent calls."];
    world.ask.nextActions = () => bindDirectRead(world, review);
    await drawn(() => speak(world, "Did anyone call me today?"));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.phase === "Listening" && s.mic === "On" && !s.reviewPending);
    await drawn(() => vi.waitFor(() => expect(review.completions).toHaveLength(1), { timeout: 10_000 }));
    expect(review.receipts).toContainEqual(expect.objectContaining({ outcome: "applied", operationId: "voice-calls" }));
    expect(world.voice.spoken.slice(beforeCalls).some((said) => said.text.includes("The reviewed read answered the original request."))).toBe(true);
    await drawn(() => vi.waitFor(() => expect(document.body.textContent).toContain("The reviewed read answered the original request.")));
    expect(document.body.textContent).not.toContain("Checking your recent calls.");
    expect(document.querySelector("[data-alpha-device-receipt]")).toBeNull();

    nextProposal(review, "voice-texts", { type: "messages_read_recent", window: "today", unreadOnly: true });
    const beforeTexts = world.voice.spoken.length;
    world.ask.nextReplyChunks = ["Checking your unread texts."];
    world.ask.nextActions = () => bindDirectRead(world, review);
    await drawn(() => speak(world, "Any unread texts today?"));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 2 && s.phase === "Listening" && s.mic === "On" && !s.reviewPending);
    await drawn(() => vi.waitFor(() => expect(review.completions).toHaveLength(2), { timeout: 10_000 }));
    expect(review.receipts).toContainEqual(expect.objectContaining({ outcome: "applied", operationId: "voice-texts" }));
    expect(world.voice.spoken.slice(beforeTexts).some((said) => said.text.includes("The reviewed read answered the original request."))).toBe(true);

    nextProposal(review, "both-calls", { type: "calls_read_recent", window: "today" });
    alsoPending(review, "both-texts", { type: "messages_read_recent", window: "today", unreadOnly: false });
    world.ask.nextReplyChunks = ["Checking your calls and texts."];
    world.ask.nextActions = () => bindDirectRead(world, review);
    await drawn(() => speak(world, "Who called and texted me today?"));
    await drawn(() => vi.waitFor(() => expect(review.completions).toHaveLength(4), { timeout: 10_000 }));
    expect(review.claims.slice(-2).toSorted()).toEqual(["both-calls", "both-texts"]);
    await until(alpha, area, Voice.Machine, (s) => s.sent === 3 && s.phase === "Listening" && s.mic === "On" && !s.reviewPending);

    // spec/app/calendar/editor.md, "A note or a scan opens a new event already filled in, as edits to review, only when no other draft is kept"; spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for": a new event asked for in Talk on Home opens Calendar's form beside Ask Alpha, Talk keeps listening, and Alpha's reply is spoken with no failed read shown.
    const start = new Date();
    start.setHours(17, 0, 0, 0);
    nextProposal(review, "voice-event", { type: "calendar_create_local", fields: {
      title: "test event", start: start.toISOString(), end: new Date(start.getTime() + 3_600_000).toISOString(), timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone,
    } });
    const beforeEvent = world.voice.spoken.length;
    world.ask.nextReplyChunks = ["Opening a new event for test event."];
    world.ask.nextActions = () => bindDirectRead(world, review);
    const seeingCalendar = () => until(alpha, area, Conversation, (s) => s.context.showing.tag === "App" && s.context.showing.view === "Calendar");
    world.calendar.holdAgentSource = true;
    try {
      await drawn(() => speak(world, "Create an event at 5pm today called test event"));
      await until(alpha, alpha.runtime, Shell.Machine, (s) => s.trail.at(-1) === "Calendar");
      await seeingCalendar();
      await vi.waitFor(() => expect(world.calendar.heldAgentSources.length).toBeGreaterThan(0));
      if (visit === "return") {
        await goHome(alpha);
        await until(alpha, area, Conversation, (s) => s.context.showing.tag === "Home");
        await drawn(() => alpha.runtime.runPromise(Shell.Machine.use((shell) => shell.send({ type: "openView", view: "Calendar" }))));
        await seeingCalendar();
      }
    } finally {
      world.calendar.holdAgentSource = false;
      await drawn(() => world.calendar.heldAgentSources.splice(0).forEach((release) => release()));
    }
    await until(alpha, area, Voice.Machine, (s) => s.sent === 4 && s.phase === "Listening" && s.mic === "On");
    if (visit === "return") {
      expect(review.receipts).toContainEqual(expect.objectContaining({ outcome: "failed", operationId: "voice-event" }));
      expect(document.querySelector("input[aria-label='Title']")).toBeNull();
      return;
    }
    expect(review.receipts).toContainEqual(expect.objectContaining({ outcome: "applied", operationId: "voice-event", result: { kind: "calendar-draft", status: "opened" } }));
    expect(world.voice.spoken.slice(beforeEvent).map((said) => said.text)).toContain("Opening a new event for test event.");
    expect(document.body.textContent).not.toContain("Alpha couldn’t complete that read.");
    expect(document.querySelector<HTMLInputElement>("input[aria-label='Title']")?.value).toBe("test event");
  });

  // spec/app/calendar/sharing.md, "The days the owner asked about are read from the calendars Calendar shows, with titles and times alone"
  it("in Voice with Ask before Alpha acts off, reads the next event from the phone's own calendar with no card and no phone review, and speaks the read-completion answer", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false, now: 86_400_000 };
    world.calendar.granted = true;
    const review = textReview(world.notes.owner, "voice-next", { type: "calendar_read_next" });
    review.completionReply = "Dentist is your next event.";
    world.telephony.textReview = review;
    const soon = world.now + 3_600_000;
    world.calendar.phoneEvents.push(
      { id: "p-later", calendarId: "local", title: "Dinner", begin: soon + 7_200_000, end: soon + 10_800_000, allDay: false, recurring: false },
      { id: "p-next", calendarId: "local", title: "Dentist", begin: soon, end: soon + 1_800_000, allDay: false, recurring: false },
      { id: "p-started", calendarId: "local", title: "Standup", begin: world.now - 600_000, end: soon, allDay: false, recurring: false },
    );

    const { alpha, area } = await bootApp(world, false, false);
    await startVoice(alpha, area);
    world.ask.nextReplyChunks = ["Checking your phone's calendar."];
    world.ask.nextActions = () => bindDirectRead(world, review);
    await drawn(() => speak(world, "What's next on my calendar?"));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.phase === "Listening" && s.mic === "On" && !s.reviewPending);
    await drawn(() => vi.waitFor(() => expect(review.completions).toHaveLength(1), { timeout: 10_000 }));
    expect(review.receipts).toMatchObject([{ outcome: "applied", operationId: "voice-next", result: { kind: "calendar_read_next" } }]);
    expect(review.receipts[0]).toHaveProperty("result.event", {
      title: "Dentist", start: new Date(soon).toISOString(), end: new Date(soon + 1_800_000).toISOString(),
      allDay: false, timing: "upcoming", timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone,
    });
    expect([approveButtons(), world.calendar.reviewed]).toEqual([[], []]);
    expect(world.voice.spoken.map((said) => said.text)).toContain(review.completionReply);
    expect(document.body.textContent).not.toContain("Checking your phone's calendar.");
    expect(document.body.textContent).not.toContain("Read your phone’s calendar.");
  });

  // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"
  it("in Voice with Ask before Alpha acts off, shows sms_reply_selected review card over open Messages and drafts on Approve", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const review = textReview(world.notes.owner, "voice-reply", { type: "sms_reply_selected", body: "On my way" });
    world.telephony.textReview = review;
    const { alpha, area } = await bootApp(world, false, false);

    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.send({ type: "openView", view: "Messages" }))));
    await until(alpha, alpha.runtime, Messages, (s) => s.front && s.sms.grant === "Granted" && s.list.status === "Loaded");
    await until(alpha, alpha.runtime, Phone, (s) => s.telecom === "NoCall");
    await press("Maya Chen");
    await until(alpha, alpha.runtime, Messages, (s) => s.pane === "Conversation" && s.page.status === "Loaded");
    await drawn(() => vi.waitFor(() => expect(document.querySelector("textarea[aria-label='Text Maya']")).not.toBeNull()));
    await until(alpha, area, Conversation, (s) => s.context.showing.tag === "App" && s.context.showing.view === "Messages");
    await startVoice(alpha, area);

    world.ask.nextReplyChunks = ["Ready to draft a reply."];
    world.ask.nextActions = () => bindDirect(world, review);
    await drawn(() => speak(world, "Draft a reply saying On my way"));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.reviewPending && s.phase === "Listening" && s.mic === "On");
    await until(alpha, alpha.runtime, Shell.Machine, (s) => s.assistant === "Sheet");
    await drawn(() => vi.waitFor(() => expect(document.body.textContent).toContain("Draft a reply in Messages")));
    expect([review.claims, review.receipts]).toEqual([[], []]);

    await drawn(() => approveButtons()[0]?.click());
    await drawn(() => vi.waitFor(() => expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "voice-reply" })]), { timeout: 10_000 }));
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.send({ type: "goBack" }))));
    await until(alpha, alpha.runtime, Shell.Machine, (s) => s.assistant === "Bar");
    await drawn(() => vi.waitFor(() => expect(document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Text Maya']")?.value).toBe("On my way")));
    expect(world.telephony.sent).toEqual([]);
  });

  // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"; spec/app/settings/preferences.md, "Ask before Alpha acts covers the agent's actions on the web, with the camera, in Photos and Files, its reading of the latest texter's number and its text drafts"
  it("in Voice with Ask before Alpha acts on, raises a review card for a direct calls_read_recent and still turns on dark mode at once", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    world.telephony.calls.push({ id: 1, number: "+14155550100", name: "Maya Chen", date: Date.now() - 60_000, type: "missed", seconds: 0 });
    const review = textReview(world.notes.owner, "voice-ask-calls", { type: "calls_read_recent", window: "today" });
    review.extraCapabilities.push("calls.recent-read.v1", "system.controls.v1");
    world.telephony.textReview = review;
    const { alpha, area } = await bootApp(world, true, false);
    await until(alpha, alpha.runtime, Shell.Machine, (s) => s.assistant === "Bar");
    await startVoice(alpha, area);

    world.ask.nextReplyChunks = ["Checking your calls."];
    world.ask.nextActions = () => bindDirectRead(world, review);
    await drawn(() => speak(world, "Did anyone call me today?"));
    await until(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.reviewPending && s.phase === "Listening" && s.mic === "On");
    await until(alpha, alpha.runtime, Shell.Machine, (s) => s.assistant === "Sheet");
    await drawn(() => vi.waitFor(() => expect(document.body.textContent).toContain("Check recent calls")));
    expect([review.claims, review.completions]).toEqual([[], []]);

    await drawn(() => declineButtons()[0]?.click());
    await drawn(() => vi.waitFor(() => expect(review.proposal.state).toBe("rejected")));

    nextProposal(review, "voice-ask-dark", { type: "system_appearance", theme: "dark" });
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.send({ type: "goBack" }))));
    await until(alpha, alpha.runtime, Shell.Machine, (s) => s.assistant === "Bar");
    world.ask.nextReplyChunks = ["Turning on dark mode."];
    world.ask.nextActions = () => bindDirect(world, review);
    await drawn(() => speak(world, "Turn on dark mode"));
    await drawn(() => vi.waitFor(() => expect(review.receipts).toContainEqual(expect.objectContaining({ outcome: "applied", operationId: "voice-ask-dark" })), { timeout: 10_000 }));
    expect([approveButtons(), document.documentElement.classList.contains("dark")]).toEqual([[], true]);
  });

  it("caches ownerAt and launchOwnerOf per running agent epoch and invalidates on visibility change, forgetOwner, epoch change, or non-running state", async () => {
    let state: "running" | "starting" = "running";
    let epoch = 1;
    let ownerId = "agent-1";
    let identityId = "identity-1";
    let failNext = false;
    let authMeCalls = 0;
    let capsCalls = 0;
    const fakeAgent = {
      call: (request: Parameters<Reached["call"]>[0]) => Effect.suspend((): Effect.Effect<unknown, unknown> => {
        if (request.url === "/api/auth/me") {
          authMeCalls += 1;
          if (failNext) {
            failNext = false;
            return Effect.fail({ _tag: "Refused" as const, status: 503 });
          }
          return Effect.succeed({ identity: { kind: "owner", id: ownerId }, access: { role: "OWNER", mode: "local" } });
        }
        if (request.url === "/api/client-devices/capabilities") {
          capsCalls += 1;
          return Effect.succeed({ protocol: 1, agentId: ownerId, identityId });
        }
        return Effect.fail({ _tag: "Unsent" as const, cause: request.url });
      }),
      events: () => Stream.empty,
      feed: () => Stream.empty,
      runtime: {} as Reached["runtime"],
      life: {
        status: () => Effect.sync(() => ({ available: true, state, epoch, requestBodyLimit: 1_048_576 })),
        changes: Stream.empty,
        start: () => Effect.sync(() => ({ available: true, state, epoch, requestBodyLimit: 1_048_576 })),
        stop: () => Effect.sync(() => ({ available: true, state: "stopped" as const, epoch, requestBodyLimit: 1_048_576 })),
        review: () => Effect.fail({ _tag: "Unsent" as const, cause: "unused" }),
        archive: () => Effect.fail({ _tag: "Unsent" as const, cause: "unused" }),
        reviewMessages: () => Effect.fail({ _tag: "Unsent" as const, cause: "unused" }),
      },
    } as unknown as Reached;
    const layer = Layer.succeed(Agent, fakeAgent);
    const readOwner = () => Effect.runPromise(Effect.provide(ownerAt(), layer));
    const readLaunch = (id: string) => Effect.runPromise(Effect.provide(launchOwnerOf(id), layer));

    expect(await readOwner()).toBe("agent-1");
    expect(await readOwner()).toBe("agent-1");
    expect(await readLaunch("agent-1")).toEqual({ agentId: "agent-1", identityId: "identity-1" });
    expect(await readLaunch("agent-1")).toEqual({ agentId: "agent-1", identityId: "identity-1" });
    expect([authMeCalls, capsCalls]).toEqual([1, 1]);

    identityId = "identity-foreground";
    document.dispatchEvent(new Event("visibilitychange"));
    expect(await readOwner()).toBe("agent-1");
    expect(await readLaunch("agent-1")).toEqual({ agentId: "agent-1", identityId: "identity-foreground" });
    expect([authMeCalls, capsCalls]).toEqual([2, 2]);

    ownerId = "agent-fresh";
    identityId = "identity-fresh";
    await Effect.runPromise(Effect.provide(forgetOwner(), layer));
    expect(await readOwner()).toBe("agent-fresh");
    expect(await readLaunch("agent-fresh")).toEqual({ agentId: "agent-fresh", identityId: "identity-fresh" });
    expect([authMeCalls, capsCalls]).toEqual([3, 3]);

    epoch = 2;
    ownerId = "agent-2";
    identityId = "identity-2";
    expect(await readOwner()).toBe("agent-2");
    expect(await readLaunch("agent-2")).toEqual({ agentId: "agent-2", identityId: "identity-2" });
    expect(await readOwner()).toBe("agent-2");
    expect([authMeCalls, capsCalls]).toEqual([4, 4]);

    state = "starting";
    failNext = true;
    await expect(readOwner()).rejects.toBeDefined();
    expect(await readOwner()).toBe("agent-2");
    expect(authMeCalls).toBe(6);
  });
});
