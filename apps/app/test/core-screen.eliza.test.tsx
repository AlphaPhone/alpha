// @vitest-environment happy-dom
import { expect, it } from "vitest";
import { attachCoreScreen } from "../src/assistant/core-screen.vibe";
import { fresh } from "../src/platform/preferenceDocuments.vibe";
import { createResidentConversation, elizaOwner, expectCoreReview, onScreen } from "./eliza/conversation.ts";
import { forward } from "./eliza/forward.ts";
import { plugIn } from "./fakes/phone.ts";
import { plugins } from "./fakes/plugins.ts";

const resident = elizaOwner("core-screen");

it('Sends Core screen proposals to current Android controls (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = resident();
  for (const status of [503, 201]) {
    await expect(createResidentConversation(mine, () => () => Promise.resolve(Response.json({ error: "private reply" }, { status }))))
      .rejects.toThrow(new Error(`POST /api/conversations failed (HTTP ${status})`));
  }
  const { world, enrollment, exchanges, agent: connected, conversation } = await createResidentConversation(mine);
  let statusAvailable = true;
  let contextAvailable = true;
  const workerRegistrations: string[] = [];
  let scriptedFrames: readonly unknown[] | undefined;
  const scriptedPosts: string[] = [];
  const agent = (request: Request) => {
    const path = new URL(request.url).pathname;
    if (path === "/api/client-devices/register" || path === "/api/client-devices/revoke") workerRegistrations.push(path);
    if (!contextAvailable && path === "/api/client-devices/context") return Promise.resolve(new Response("{}", { status: 401 }));
    if (!statusAvailable && path === "/api/status") return Promise.resolve(new Response("{}", { status: 503 }));
    if (scriptedFrames !== undefined && request.method === "POST" && (path.endsWith("/messages/stream") || path.endsWith("/messages"))) {
      scriptedPosts.push(path);
      const body = scriptedFrames.map((frame) => `data: ${JSON.stringify(frame)}\n\n`).join("");
      return Promise.resolve(new Response(body, { headers: { "content-type": "text/event-stream" } }));
    }
    return connected(request);
  };
  let sendEvent: ((name: string, value: unknown) => void) | undefined;
  let approve: ((value: { approved: boolean }) => void) | undefined;
  let lease = "";
  let layout = "Grid view";
  let search = "";
  let notesPanel: "list" | "editor" = "list";
  let detail: { view: string; layer: string; label: string; selectedObject?: unknown; lease?: string } | undefined;
  let askFirst = true;
  let noteTitle = "Existing draft kept on the phone";
  const draftThrough = [
    { view: "notes", label: "Folder name", layer: "notes-folder-draft", noun: "folder name" },
    { view: "slack", label: "Message", layer: "slack-composer", noun: "message" },
    { view: "telegram", label: "Message", layer: "telegram-composer", noun: "message" },
    { view: "maps", label: "Place name", layer: "maps-place-name", noun: "place name" },
    { view: "workflows", label: "Date (YYYY-MM-DD)", layer: "workflows-editor", noun: "workflow" },
    { view: "workflows", label: "Time", layer: "workflows-automation-draft", noun: "workflow" },
    { view: "workflows", label: "Workflow name", layer: "workflows-rename-edited", noun: "workflow" },
    { view: "messages", label: "Message (optional)", layer: "messages-new-conversation", noun: "message" },
    { view: "files", label: "Folder name", layer: "files-folder-draft", noun: "folder name" },
    { view: "files", label: "Name", layer: "files-rename-draft", noun: "rename" },
    { view: "calendar", label: "Title", layer: "calendar-new-event", noun: "event" },
    { view: "contacts", label: "Name", layer: "contacts-new", noun: "contact" },
    { view: "reminders", label: "Title", layer: "reminders-editor", noun: "reminder" },
    { view: "reminders", label: "List name", layer: "reminders-new-list", noun: "list" },
    { view: "clock", label: "Alarm label", layer: "clock-new-alarm", noun: "alarm" },
    { view: "clock", label: "Alarm label", layer: "clock-edit-alarm", noun: "alarm" },
    { view: "clock", label: "Alarm label", layer: "clock-alarm-edit", noun: "alarm" },
    { view: "clock", label: "Timer label", layer: "clock-new-timer", noun: "timer" },
    { view: "wallet", label: "Pass title", layer: "wallet-add-pass", noun: "pass" },
  ] as const;
  let view: (typeof draftThrough)[number]["view"] = "notes";
  let activeDraft: (typeof draftThrough)[number] | undefined;
  let draft: string;
  let prompts = false;
  const clockTabs = {
    tab: "Timers", actionable: [1],
    controls: [{ role: "tab", label: "Timers", value: "selected" }, { role: "tab", label: "Alarms" }],
  };
  let clockScreen = clockTabs;
  const draftName = "Reviewed Core folder";
  const prepared: string[] = [];
  const createdFolders: string[] = [];
  let card: { id: string; title: string; detail: string } | undefined;
  const actions: unknown[] = [];
  const stopped: string[] = [];
  const replies: { id: string; kind: string; text?: string }[] = [];
  const unplug = plugIn({
    ...plugins(world, { agent, cloud: forward(mine.cloud.local, mine.key.token) }),
    AlphaPreferences: () => ({ get: () => Promise.resolve({ found: true, value: JSON.stringify({ ...fresh, askFirst }) }) }),
    AlphaCoreScreen: (emit) => {
      sendEvent = emit;
      return {
        ready: () => Promise.resolve(undefined),
        stopped: ({ id }: { id: string }) => { stopped.push(id); return Promise.resolve(); },
        current: (asked: { lease: string }) => Promise.resolve({ current: asked.lease === lease }),
        prepare: (asked: { lease: string; label: string }) => {
          if (asked.lease !== lease || asked.label !== "Create") return Promise.resolve({});
          const nonce = crypto.randomUUID();
          prepared.push(nonce);
          return Promise.resolve({ nonce, title: "Create folder", detail: `${draftName} in Documents` });
        },
        commit: (asked: { lease: string; nonce: string }) => {
          if (asked.lease !== lease || asked.nonce !== prepared.at(-1)) return Promise.resolve({ applied: false });
          createdFolders.push(draftName);
          lease = "";
          return Promise.resolve({ applied: true });
        },
        review: (review: { id: string; title: string; detail: string; action?: unknown }) => new Promise((resolve) => {
          card = review;
          approve = resolve;
        }),
        reply: (reply: { id: string; kind: string; text?: string }) => { replies.push(reply); return Promise.resolve(); },
      };
    },
    AlphaOverlayHost: () => ({
      getNativeScreen: () => {
        if (detail !== undefined) {
          const { label, ...offer } = detail;
          return Promise.resolve({ screen: { lease, revision: actions.length + 1, ...offer, controls: [{ role: "button", label }] } });
        }
        return Promise.resolve({ screen: view === "files" && !activeDraft ? {
          view: "files", layer: "files-new-folder", revision: actions.length + 1, lease, actionable: [], reviewable: [0],
          controls: [{ role: "button", label: "Create", consequence: "outward" }],
        } : view === "workflows" && !activeDraft ? {
          view: "workflows", layer: "workflows-filters",
          revision: actions.length + 1, lease, actionable: [0],
          controls: [
            { role: "option", label: "Prompts" },
            { role: "option", label: "All types", value: "selected" },
          ],
        } : view === "reminders" && !activeDraft ? {
          view, layer: "reminders-filters", revision: actions.length + 1, lease, actionable: [2],
          controls: [
            { role: "option", label: "Due date", value: "selected" },
            { role: "option", label: "High priority", value: "selected" },
            { role: "option", label: "All priorities", value: "Kept on this phone" },
          ],
        } : view === "clock" && !activeDraft ? {
          view, layer: "clock-timers", revision: actions.length + 1, lease, ...clockScreen,
        } : activeDraft ? {
          view, layer: activeDraft.layer, revision: actions.length + 1, lease, actionable: [0], requiresOwnerReview: [0],
          controls: [
            { role: "field", label: activeDraft.label, consequence: "destructive", value: draft },
            ...(activeDraft.layer === "workflows-editor" ? [{ role: "option", label: "One-time", value: "selected" }] : []),
          ],
        } : notesPanel === "editor" ? {
          view: "notes", layer: "notes-editor", revision: actions.length + 1, lease, actionable: [0], requiresOwnerReview: [0],
          controls: [{ role: "field", label: "Title", value: noteTitle, consequence: "outward" }],
        } : layout === "Grid view" ? {
          view: "notes", layer: "notes-list-options", revision: actions.length + 1, lease,
          controls: [{ role: "button", label: layout }],
        } : {
          view: "notes", layer: "notes-list", revision: actions.length + 1, lease,
          controls: [{ role: "field", label: "Search your notes" }, { role: "button", label: "Close search" }],
        } });
      },
      performNativeScreenAction: (asked: { lease: string; role: string; label: string; value?: string }) => {
        if (asked.lease !== lease) return Promise.resolve({ applied: false });
        actions.push(asked);
        lease = "";
        if (view === "workflows" && asked.role === "button" && asked.label === "Prompts") prompts = true;
        else if (asked.role === "field" && asked.label === activeDraft?.label && asked.value !== undefined) draft = asked.value;
        else if (notesPanel === "editor" && asked.role === "field" && asked.label === "Title" && asked.value !== undefined) noteTitle = asked.value;
        else if (asked.role === "button" && asked.label === layout) layout = "List view";
        else if (asked.role === "field" && asked.label === "Search your notes" && asked.value !== undefined) search = asked.value;
        else return Promise.resolve({ applied: false });
        return Promise.resolve({ applied: true });
      },
    }),
  });
  try {
    await attachCoreScreen();
    statusAvailable = false;
    lease = crypto.randomUUID();
    sendEvent?.("turn", { id: "resident-unavailable", text: "Press Grid view", conversation });
    await onScreen(() => expect(replies.find(({ id }) => id === "resident-unavailable"))
      .toMatchObject({ kind: "failed", failureKind: "peer_unavailable" }), 60_000);
    expect(actions).toEqual([]);
    expect(exchanges.some(({ path }) => path.endsWith("/messages/stream"))).toBe(false);
    statusAvailable = true;

    contextAvailable = false;
    lease = crypto.randomUUID();
    sendEvent?.("turn", { id: "no-native-enrollment", text: "Press Grid view", conversation });
    await onScreen(() => expect(replies.find(({ id }) => id === "no-native-enrollment")).toMatchObject({ kind: "unavailable" }));
    expect(workerRegistrations).toEqual([]);
    expect(exchanges.some(({ path }) => path.endsWith("/messages/stream"))).toBe(false);
    expect(actions).toEqual([]);
    contextAvailable = true;

    const done = { type: "done", fullText: "", messageId: "a", userMessageId: "u", agentName: "Alpha", actionResults: [] };
    const askWithFrames = async (frames: readonly unknown[]) => {
      scriptedFrames = frames;
      lease = crypto.randomUUID();
      const id = lease;
      sendEvent?.("turn", { id, text: "Reply with the word peach only", conversation });
      await onScreen(() => expect(replies.some((reply) => reply.id === id && reply.kind !== "preview")).toBe(true), 60_000);
      scriptedFrames = undefined;
      expect(scriptedPosts.splice(0)).toEqual([`/api/conversations/${conversation.id}/messages/stream`]);
      return replies.filter((reply) => reply.id === id).map(({ id: _id, ...reply }) => reply);
    };

    // spec/app/assistant/reply.md, "The planning label shows until the first settled text, and provisional text is neither shown nor spoken"
    expect(await askWithFrames([
      { type: "token", fullText: "apricot", provisional: true },
      { type: "token", text: "?" },
      { type: "token", fullText: "peach", provisional: false },
      { ...done, fullText: "peach" },
    ])).toEqual([{ kind: "preview", text: "peach" }, { kind: "finished", text: "peach" }]);

    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"; spec/app/assistant/reply.md, "Story: Know what my agent changed"
    for (const [frame, expected] of [
      [{ ...done, failureKind: "no_provider" }, { failureKind: "no_provider" }],
      [{ ...done, failureKind: "limit_reached", retryAfterMs: 5500 }, { failureKind: "rate_limited", retryAfterMs: 5500 }],
      [{ ...done, failureKind: "provider_issue", cutOffEffect: "applied" }, { failureKind: "applied" }],
      [{ type: "error", code: "private diagnostic", message: "private detail" }, { failureKind: "unknown" }],
    ] as const) {
      expect(await askWithFrames([frame])).toEqual([{ kind: "failed", ...expected }]);
    }
    expect(actions).toEqual([]);

    const prompt = async (id: string, text: string, operation: { type: "screen_press" | "screen_fill"; label: string; value?: string }, reply = "I can do that.") => {
      lease = crypto.randomUUID();
      await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation } }, text);
      await mine.script({ kind: "text", parts: [`[answer] ${reply}`] }, text);
      sendEvent?.("turn", { id, text, conversation });
    };
    await prompt("first", "Press Grid view", { type: "screen_press", label: "Grid view" });
    await onScreen(() => expect(replies.find((reply) => reply.id === "first" && reply.kind === "finished")?.text).toBe("Done."), 60_000);
    expect(layout).toBe("List view");
    await prompt("second", "Fill Search your notes with Tokyo", { type: "screen_fill", label: "Search your notes", value: "Tokyo" }, "I couldn't fill the Notes field.");
    await onScreen(() => expect(approve).toBeDefined(), 60_000);
    expect(search).toBe("");
    approve?.({ approved: true });
    await onScreen(() => expect(replies.find((reply) => reply.id === "second" && reply.kind === "finished")?.text).toBe("Done."), 60_000);
    expect(search).toBe("Tokyo");
    expect([...enrollment.journal.values()].map((entry) => entry.acknowledged)).toEqual([true, true]);
    expect(exchanges.filter(({ path, status }) => path.endsWith("/receipt") && status === 200)).toHaveLength(2);
    expect(exchanges.filter(({ path }) => path.endsWith("/messages/stream"))
      .map(({ headers }) => headers["x-eliza-device-capabilities"])).toEqual(["screen.control.v1", "screen.control.v1"]);
    expect(workerRegistrations).toEqual([]);

    const interrupted = "Read the native Notes toolbar.";
    await mine.script({ kind: "stall", first: "Reading the toolbar" }, interrupted);
    lease = crypto.randomUUID();
    sendEvent?.("turn", { id: "interrupted", text: interrupted, conversation });
    await onScreen(() => expect(exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(interrupted))?.answered)
      .toMatch(/"type"\s*:\s*"token"/u), 60_000);
    expect(replies.filter(({ id }) => id === "interrupted")).toEqual([]);
    lease = "";
    sendEvent?.("stop", { id: "interrupted" });
    const after = "What is still on the toolbar?";
    await mine.script({ kind: "text", parts: ["[answer] The toolbar is ready."] }, after);
    lease = crypto.randomUUID();
    sendEvent?.("turn", { id: "after", text: after, conversation });
    await onScreen(() => expect(replies.find(({ id, kind }) => id === "after" && kind === "finished")?.text).toContain("The toolbar is ready."), 60_000);
    const abort = exchanges.findIndex(({ path, status }) => path === `/api/turns/${conversation.roomId}/abort` && status === 200);
    const next = exchanges.findIndex(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(after));
    expect(stopped).toEqual(["interrupted"]);
    expect(abort).toBeGreaterThan(-1);
    expect(next).toBeGreaterThan(abort);
    expect(actions).toHaveLength(2);

    view = "workflows";
    await prompt("available", "Press Prompts", { type: "screen_press", label: "Prompts" });
    await onScreen(() => expect(replies.find(({ id, kind }) => id === "available" && kind === "finished")?.text).toBe("Done."), 60_000);
    expect(prompts).toBe(true);
    const filters = exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes("Press Prompts"));
    expect(filters?.asked).toContain("workflows-filters");
    expect(filters?.asked).toMatch(/"value"\s*:\s*"selected"/u);
    const beforeSelected = exchanges.filter(({ path }) => path.endsWith("/messages/stream")).length;
    lease = crypto.randomUUID();
    sendEvent?.("turn", { id: "already-selected", text: "Press All types", conversation });
    await onScreen(() => expect(replies.find(({ id }) => id === "already-selected"))
      .toMatchObject({ kind: "finished", text: "That control isn’t available to Ask Alpha on this screen." }));
    expect(exchanges.filter(({ path }) => path.endsWith("/messages/stream"))).toHaveLength(beforeSelected);
    expect(actions).toHaveLength(3);
    await prompt("observed", "Select All types", { type: "screen_press", label: "All types" });
    const observedReply = () => replies.find(({ id, kind }) => id === "observed" && kind !== "preview");
    await onScreen(() => expect(observedReply()).toBeDefined(), 60_000);
    const offered = exchanges.findLast(({ path, status }) => path === "/api/client-devices/proposals" && status === 200);
    expect(offered?.answered).toMatch(/"label"\s*:\s*"All types"/u);
    expect(actions).toHaveLength(3);
    const receipts = () => exchanges.filter(({ path, status }) => path.endsWith("/receipt") && status === 200);
    expect(receipts()).toHaveLength(3);
    expect(observedReply()).toMatchObject({ kind: "finished", text: "That control isn’t available to Ask Alpha on this screen." });

    view = "reminders";
    const selected = "Which options are selected?";
    await mine.script({ kind: "text", parts: ["[answer] Due date and High priority."] }, selected);
    lease = crypto.randomUUID();
    sendEvent?.("turn", { id: "selected", text: selected, conversation });
    await onScreen(() => expect(replies.find(({ id, kind }) => id === "selected" && kind === "finished")).toBeDefined(), 60_000);
    const menu = exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(selected))?.asked;
    const menuRequest: unknown = JSON.parse(menu ?? "{}");
    expect(menuRequest).toMatchObject({ metadata: { screen: { view: "reminders", layer: "reminders-filters", controls: [
      { role: "option", label: "Due date", value: "selected" },
      { role: "option", label: "High priority", value: "selected" },
      { role: "option", label: "All priorities" },
    ] } } });
    expect(menu).not.toContain("Kept on this phone");
    expect(actions).toHaveLength(3);
    expect(receipts()).toHaveLength(3);

    const note = { view: "notes", layer: "notes-editor", label: "More options" };
    const savedNote = { ...note, selectedObject: { kind: "saved-note", id: "note-42", revision: "1700000000" } };
    const event = { view: "calendar", layer: "calendar-event-detail", label: "Close event", selectedObject: {
      kind: "calendar-event", id: "event-7", revision: 'W/"rev7"', accountId: "cal-1", sourceRevision: "r1", occurrenceId: "occ-2",
    } };
    const place = { kind: "map-place", id: "maps_9bb48a58-01de-4920-8a28-c6a5d71eb536", revision: "12" };
    const route = { ...place, kind: "map-route" };
    const map = { view: "maps", layer: "maps-place-detail", label: "Close place detail", selectedObject: place };
    const directions = { ...map, layer: "maps-directions", label: "Close directions" };
    const question = "What am I looking at?";
    for (const screen of [savedNote, note, event, map, directions, { ...directions, selectedObject: route }]) {
      detail = screen;
      lease = crypto.randomUUID();
      const start = exchanges.length;
      await mine.script({ kind: "text", parts: ["[answer] I see the current view."] }, question);
      sendEvent?.("turn", { id: lease, text: question, conversation });
      await onScreen(() => expect(replies.find(({ id, kind }) => id === lease && kind === "finished")).toBeDefined(), 60_000);
      const body = exchanges.slice(start).find(({ path }) => path.endsWith("/messages/stream"))?.asked;
      const request: unknown = JSON.parse(body ?? "{}");
      expect(request).toHaveProperty("metadata.observation", {
        view: screen.view, revision: actions.length + 1, sensitive: false,
        ...("selectedObject" in screen ? { selectedObject: screen.selectedObject } : {}),
      });
      expect(request).toHaveProperty("metadata.screen.layer", screen.layer);
      expect(request).not.toHaveProperty("metadata.screen.selectedObject");
      expect(body).not.toContain(lease);
    }
    const retired = lease;
    detail = undefined;

    view = "clock";
    const tabs = "Which tab is selected?";
    await mine.script({ kind: "text", parts: ["[answer] Timers."] }, tabs);
    lease = crypto.randomUUID();
    sendEvent?.("turn", { id: "clock-tabs", text: tabs, conversation });
    await onScreen(() => expect(replies.find(({ id, kind }) => id === "clock-tabs" && kind === "finished")).toBeDefined(), 60_000);
    const clock = exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(tabs))?.asked;
    const tabRequest: unknown = JSON.parse(clock ?? "{}");
    expect(tabRequest).toMatchObject({ metadata: { screen: { view: "clock", layer: "clock-timers", tab: "Timers", controls: [
      { role: "tab", label: "Timers", value: "selected" },
      { role: "tab", label: "Alarms" },
    ] } } });
    expect(clock).not.toContain(lease);
    const streams = exchanges.filter(({ path }) => path.endsWith("/messages/stream")).length;
    lease = crypto.randomUUID();
    sendEvent?.("turn", { id: "already-active", text: "Press Timers", conversation });
    await onScreen(() => expect(replies.find(({ id }) => id === "already-active"))
      .toMatchObject({ kind: "finished", text: "That control isn’t available to Ask Alpha on this screen." }));
    for (const invalid of [
      { ...clockTabs, tab: "Kept on this phone" },
      { ...clockTabs, actionable: [0, 1] },
      { ...clockTabs, actionable: [], controls: clockTabs.controls.map((control) => ({ ...control, value: "selected" })) },
    ]) {
      clockScreen = invalid;
      lease = crypto.randomUUID();
      sendEvent?.("turn", { id: lease, text: tabs, conversation });
      await onScreen(() => expect(replies.find(({ id }) => id === lease)).toMatchObject({ kind: "unavailable" }));
    }
    for (const invalid of [
      { ...savedNote, layer: "notes-list" },
      { ...savedNote, selectedObject: { kind: "calendar-event", id: "event-7" } },
      { ...savedNote, selectedObject: { ...savedNote.selectedObject, id: "private text" } },
      { ...savedNote, selectedObject: { ...savedNote.selectedObject, title: noteTitle } },
      { ...map, selectedObject: route },
      { ...directions, selectedObject: { ...place, id: "not-a-map-handle" } },
      { ...directions, selectedObject: route, lease: retired },
    ]) {
      detail = invalid;
      lease = crypto.randomUUID();
      sendEvent?.("turn", { id: lease, text: question, conversation });
      await onScreen(() => expect(replies.find(({ id }) => id === lease)).toMatchObject({ kind: "unavailable" }));
    }
    detail = undefined;
    expect(exchanges.filter(({ path }) => path.endsWith("/messages/stream"))).toHaveLength(streams);
    expect(actions).toHaveLength(3);
    expect(receipts()).toHaveLength(3);

    view = "files";
    card = undefined;
    await prompt("declined", "Press Create", { type: "screen_press", label: "Create" });
    await onScreen(() => expect(card).toEqual({ id: "declined", title: "Create folder", detail: `${draftName} in Documents` }), 60_000);
    expect(createdFolders).toEqual([]);
    approve?.({ approved: false });
    await onScreen(() => expect(replies.find(({ id, kind }) => id === "declined" && kind === "finished")?.text).toBe("Declined."), 60_000);
    expect(receipts()).toHaveLength(3);

    card = undefined;
    await prompt("reviewed", "Please press Create", { type: "screen_press", label: "Create" });
    await onScreen(() => expect(card).toEqual({ id: "reviewed", title: "Create folder", detail: `${draftName} in Documents` }), 60_000);
    expect(createdFolders).toEqual([]);
    approve?.({ approved: true });
    await onScreen(() => expect(replies.find(({ id, kind }) => id === "reviewed" && kind === "finished")?.text).toBe("Done."), 60_000);
    expect(createdFolders).toEqual([draftName]);
    expect([...new Set(prepared)]).toHaveLength(2);
    expect(receipts()).toHaveLength(4);
    const reviewTurn = exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes("Please press Create"));
    expect(reviewTurn?.asked).toContain("files-new-folder");
    for (const privateValue of [draftName, ...prepared]) expect(reviewTurn?.asked).not.toContain(privateValue);

    view = "notes";
    notesPanel = "editor";
    askFirst = false;
    const existingTitle = noteTitle;
    const title = "Draft  with Ask Alpha";
    const fill = { type: "screen_fill", label: "Title", value: title } as const;
    card = undefined;
    const request = `Fill the Title with ${title}`;
    await prompt("approve-note", request, fill);
    const exact = { lease, role: "field", label: "Title", value: title };
    const reviewing = { card: () => card, replies, exchanges };
    await expectCoreReview(reviewing, "approve-note");
    expect(card).toMatchObject({ id: "approve-note", title: "Fill “Title”", action: exact });
    expect(noteTitle).toBe(existingTitle);
    expect(actions).toHaveLength(3);
    approve?.({ approved: true });
    await onScreen(() => expect(replies.find(({ id, kind }) => id === "approve-note" && kind === "finished")?.text)
      .toBe("Filled the note draft."), 60_000);
    expect(actions.at(-1)).toEqual(exact);
    expect(noteTitle).toBe(title);
    const noteTurn = exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(request));
    expect(noteTurn?.asked).toContain("notes-editor");
    expect(noteTurn?.asked).not.toContain(existingTitle);

    notesPanel = "list";
    for (const target of draftThrough) {
      activeDraft = target;
      const { view: app, label, layer, noun } = target;
      view = app;
      card = undefined;
      const previous = `Private ${noun} draft`;
      draft = previous;
      const value = app === "messages" ? "Bring a jacket, then meet at the station"
        : layer === "workflows-editor" ? "2032-02-29"
        : layer === "workflows-automation-draft" ? "17:31"
        : layer === "clock-edit-alarm" ? "Reviewed existing alarm"
        : layer === "clock-alarm-edit" ? "Reviewed morning alarm" : `Reviewed ${app} ${noun}`;
      const request = `Fill the ${label} with ${value}`;
      const count = actions.length;
      await prompt(layer, request, { type: "screen_fill", label, value });
      const exact = { lease, role: "field", label, value };
      await expectCoreReview(reviewing, layer);
      expect(card).toMatchObject({ id: layer, title: `Fill “${label}”`, action: exact });
      expect(draft).toBe(previous);
      expect(actions).toHaveLength(count);
      approve?.({ approved: true });
      await onScreen(() => expect(replies.find(({ id, kind }) => id === layer && kind === "finished")?.text)
        .toBe(`Filled the ${noun} draft.`), 60_000);
      expect(actions.at(-1)).toEqual(exact);
      expect(draft).toBe(value);
      const turn = exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(request));
      expect(turn?.asked).toContain(layer);
      expect(turn?.asked).not.toContain(previous);
      if (layer === "workflows-editor") {
        const body: unknown = JSON.parse(turn?.asked ?? "{}");
        expect(body).toMatchObject({ metadata: { screen: { controls: [
          { role: "field", label },
          { role: "option", label: "One-time", value: "selected" },
        ] } } });
      }
    }
  } finally {
    unplug();
  }
}, 300_000);
