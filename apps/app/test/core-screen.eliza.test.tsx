// @vitest-environment happy-dom
import { ConversationRecord } from "@elizaos/agent";
import { Schema } from "effect";
import { expect, it } from "vitest";
import { attachCoreScreen } from "../src/assistant/core-screen.vibe";
import { fresh } from "../src/platform/preferenceDocuments.vibe";
import { elizaOwner, enrolledPhone, onScreen } from "./eliza/conversation.ts";
import { type Exchange, forward } from "./eliza/forward.ts";
import { plugIn } from "./fakes/phone.ts";
import { plugins } from "./fakes/plugins.ts";

const resident = elizaOwner("core-screen");

it('Sends Core screen proposals to current Android controls (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = resident();
  const { world, enrollment } = enrolledPhone();
  const exchanges: Exchange[] = [];
  const connected = forward(mine.agent.origin, mine.agent.token, exchanges);
  let statusAvailable = true;
  const agent = (request: Request) => !statusAvailable && new URL(request.url).pathname === "/api/status"
    ? Promise.resolve(new Response("{}", { status: 503 }))
    : connected(request);
  const created = await agent(new Request("http://agent.phone/api/conversations", {
    method: "POST", headers: { "content-type": "application/json" }, body: "{}",
  }));
  const { conversation } = Schema.decodeUnknownSync(Schema.Struct({ conversation: ConversationRecord }))(await created.json());
  let sendEvent: ((name: string, value: unknown) => void) | undefined;
  let approve: ((value: { approved: boolean }) => void) | undefined;
  let lease = "";
  let layout = "Grid view";
  let search = "";
  let view: "notes" | "workflows" | "files" | "slack" | "telegram" | "maps" = "notes";
  let notesEditor: "Text" | "Checklist" | undefined;
  let askFirst = true;
  let noteTitle = "Existing draft kept on the phone";
  const draftThrough = {
    slack: { label: "Message", layer: "slack-composer", noun: "message" },
    telegram: { label: "Message", layer: "telegram-composer", noun: "message" },
    maps: { label: "Place name", layer: "maps-place-name", noun: "place name" },
  } as const;
  const currentDraft = () => view === "slack" || view === "telegram" || view === "maps" ? draftThrough[view] : undefined;
  let draft = "";
  let prompts = false;
  const workflowPromptLabel = "What should it do?";
  let workflowPrompt: string | undefined;
  const draftName = "Reviewed Core folder";
  const prepared: string[] = [];
  const createdFolders: string[] = [];
  let card: { id: string; title: string; detail: string } | undefined;
  const actions: unknown[] = [];
  const stopped: string[] = [];
  const replies: { id: string; kind: string; text?: string }[] = [];
  const unplug = plugIn({
    ...plugins(world, { agent, cloud: forward(mine.cloud.local, mine.key.token) }),
    AlphaPreferences: () => ({ get: async () => ({ found: true, value: JSON.stringify({ ...fresh, askFirst }) }) }),
    AlphaCoreScreen: (emit) => {
      sendEvent = emit;
      return {
        ready: async () => undefined,
        stopped: async ({ id }: { id: string }) => { stopped.push(id); },
        current: async (asked: { lease: string }) => ({ current: asked.lease === lease }),
        prepare: async (asked: { lease: string; label: string }) => {
          if (asked.lease !== lease || asked.label !== "Create") return {};
          const nonce = crypto.randomUUID();
          prepared.push(nonce);
          return { nonce, title: "Create folder", detail: `${draftName} in Documents` };
        },
        commit: async (asked: { lease: string; nonce: string }) => {
          if (asked.lease !== lease || asked.nonce !== prepared.at(-1)) return { applied: false };
          createdFolders.push(draftName);
          lease = "";
          return { applied: true };
        },
        review: (review: { id: string; title: string; detail: string; action?: unknown }) => new Promise((resolve) => {
          card = review;
          approve = resolve;
        }),
        reply: async (reply: { id: string; kind: string; text?: string }) => { replies.push(reply); },
      };
    },
    AlphaOverlayHost: () => ({
      getNativeScreen: async () => {
        const activeDraft = currentDraft();
        return { screen: view === "files" ? {
          view: "files", layer: "files-new-folder", revision: actions.length + 1, lease, actionable: [], reviewable: [0],
          controls: [{ role: "button", label: "Create", consequence: "outward" }],
        } : view === "workflows" ? {
          view: "workflows", layer: workflowPrompt === undefined ? "workflows-filters" : "workflows-describe-draft",
          revision: actions.length + 1, lease, actionable: [0],
          controls: workflowPrompt === undefined ? [
            { role: "option", label: "Prompts" },
            { role: "option", label: "All types" },
          ] : [{ role: "field", label: workflowPromptLabel }],
        } : activeDraft ? {
          view, layer: activeDraft.layer, revision: actions.length + 1, lease, actionable: [0], requiresOwnerReview: [0],
          controls: [{ role: "field", label: activeDraft.label, consequence: "destructive" }],
        } : notesEditor === "Checklist" ? {
          view: "notes", layer: "notes-checklist-draft", revision: actions.length + 1, lease, actionable: [0], requiresOwnerReview: [0],
          controls: [{ role: "button", label: "Done", consequence: "destructive" }],
        } : notesEditor === "Text" ? {
          view: "notes", layer: "notes-editor", revision: actions.length + 1, lease, actionable: [0], requiresOwnerReview: [0],
          controls: [{ role: "field", label: "Title", value: noteTitle, consequence: "outward" }],
        } : {
          view: "notes", layer: "notes-list", revision: actions.length + 1, lease,
          controls: [{ role: "button", label: layout }, { role: "field", label: "Search your notes" }],
        } };
      },
      performNativeScreenAction: async (asked: { lease: string; role: string; label: string; value?: string }) => {
        if (asked.lease !== lease) return { applied: false };
        actions.push(asked);
        lease = "";
        if (view === "workflows" && asked.role === "button" && asked.label === "Prompts") prompts = true;
        else if (view === "workflows" && asked.role === "field" && asked.label === workflowPromptLabel && asked.value !== undefined) workflowPrompt = asked.value;
        else if (asked.role === "field" && asked.label === currentDraft()?.label && asked.value !== undefined) draft = asked.value;
        else if (notesEditor === "Text" && asked.role === "field" && asked.label === "Title" && asked.value !== undefined) noteTitle = asked.value;
        else if (notesEditor === "Checklist" && asked.role === "button" && asked.label === "Done" && asked.value === undefined) notesEditor = undefined;
        else if (asked.role === "button" && asked.label === layout) layout = "Single column view";
        else if (asked.role === "field" && asked.label === "Search your notes" && asked.value !== undefined) search = asked.value;
        else return { applied: false };
        return { applied: true };
      },
    }),
  });
  try {
    await attachCoreScreen();
    statusAvailable = false;
    lease = crypto.randomUUID();
    sendEvent?.("turn", { id: "resident-unavailable", text: "Press Grid view", conversation });
    await onScreen(() => expect(replies.find(({ id }) => id === "resident-unavailable"))
      .toMatchObject({ kind: "failed" }), 60_000);
    expect(actions).toEqual([]);
    expect(exchanges.some(({ path }) => path.endsWith("/messages/stream"))).toBe(false);
    statusAvailable = true;
    const prompt = async (id: string, text: string, operation: { type: "screen_press" | "screen_fill"; label: string; value?: string }, reply = "I can do that.") => {
      lease = crypto.randomUUID();
      await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation } }, text);
      await mine.script({ kind: "text", parts: [`[answer] ${reply}`] }, text);
      sendEvent?.("turn", { id, text, conversation });
    };
    await prompt("first", "Press Grid view", { type: "screen_press", label: "Grid view" });
    await onScreen(() => expect(replies.find((reply) => reply.id === "first" && reply.kind === "finished")?.text).toBe("Done."), 60_000);
    expect(layout).toBe("Single column view");
    await prompt("second", "Fill Search your notes with Tokyo", { type: "screen_fill", label: "Search your notes", value: "Tokyo" }, "I couldn't fill the Notes field.");
    await onScreen(() => expect(approve).toBeDefined(), 60_000);
    expect(search).toBe("");
    approve?.({ approved: true });
    await onScreen(() => expect(replies.find((reply) => reply.id === "second" && reply.kind === "finished")?.text).toBe("Done."), 60_000);
    expect(search).toBe("Tokyo");
    expect([...enrollment.journal.values()].map((entry) => entry.acknowledged)).toEqual([true, true]);
    expect(exchanges.filter(({ path, status }) => path.endsWith("/receipt") && status === 200)).toHaveLength(2);

    const interrupted = "Read the native Notes toolbar.";
    await mine.script({ kind: "stall", first: "[answer] Reading the toolbar" }, interrupted);
    lease = crypto.randomUUID();
    sendEvent?.("turn", { id: "interrupted", text: interrupted, conversation });
    await onScreen(() => expect(replies.some(({ id, kind }) => id === "interrupted" && kind === "preview")).toBe(true), 60_000);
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
    await prompt("observed", "Press All types", { type: "screen_press", label: "All types" });
    const observedReply = () => replies.find(({ id, kind }) => id === "observed" && kind !== "preview");
    await onScreen(() => expect(observedReply()).toBeDefined(), 60_000);
    const offered = exchanges.findLast(({ path, status }) => path === "/api/client-devices/proposals" && status === 200);
    expect(offered?.answered).toMatch(/"label"\s*:\s*"All types"/u);
    expect(actions).toHaveLength(3);
    const receipts = () => exchanges.filter(({ path, status }) => path.endsWith("/receipt") && status === 200);
    expect(receipts()).toHaveLength(3);
    expect(observedReply()).toMatchObject({ kind: "finished", text: "That control isn’t available to Ask Alpha on this screen." });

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
    notesEditor = "Text";
    askFirst = false;
    const existingTitle = noteTitle;
    const title = "Draft from Ask Alpha";
    const fill = { type: "screen_fill", label: "Title", value: title } as const;
    card = undefined;
    const request = "Fill the Title with Draft from Ask Alpha";
    await prompt("approve-note", request, fill);
    const exact = { lease, role: "field", label: "Title", value: title };
    await onScreen(() => expect(card).toMatchObject({ id: "approve-note", title: "Fill “Title”", action: exact }), 60_000);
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

    notesEditor = "Checklist";
    card = undefined;
    const closeCount = actions.length;
    await prompt("finish-checklist", "Press Done in Notes", { type: "screen_press", label: "Done" });
    const exactDone = { lease, role: "button", label: "Done" };
    await onScreen(() => expect(card).toMatchObject({ id: "finish-checklist", title: "Press “Done”", action: exactDone }), 60_000);
    expect(notesEditor).toBe("Checklist");
    expect(actions).toHaveLength(closeCount);
    approve?.({ approved: true });
    await onScreen(() => expect(replies.find(({ id, kind }) => id === "finish-checklist" && kind === "finished")).toBeDefined(), 60_000);
    expect(actions.slice(closeCount)).toEqual([exactDone]);
    expect(notesEditor).toBeUndefined();

    for (const app of ["slack", "telegram", "maps"] as const) {
      view = app;
      card = undefined;
      const previous = `Private ${app} draft`;
      draft = previous;
      const { label, layer, noun } = draftThrough[app];
      const value = `Reviewed ${app} draft`;
      const request = `Fill the ${label} with ${value}`;
      const count = actions.length;
      await prompt(app, request, { type: "screen_fill", label, value });
      const exact = { lease, role: "field", label, value };
      await onScreen(() => expect(card).toMatchObject({ id: app, title: `Fill “${label}”`, action: exact }), 60_000);
      expect(draft).toBe(previous);
      expect(actions).toHaveLength(count);
      approve?.({ approved: true });
      await onScreen(() => expect(replies.find(({ id, kind }) => id === app && kind === "finished")?.text)
        .toBe(`Filled the ${noun} draft.`), 60_000);
      expect(actions.at(-1)).toEqual(exact);
      expect(draft).toBe(value);
      const turn = exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(request));
      expect(turn?.asked).toContain(layer);
      expect(turn?.asked).not.toContain(previous);
    }

    view = "workflows";
    const privatePrompt = "Only the owner sees this prompt";
    workflowPrompt = privatePrompt;
    const description = "Keep the supplied text in the draft";
    const descriptionRequest = `Fill ${workflowPromptLabel} with ${description}`;
    await prompt("workflow-description", descriptionRequest, { type: "screen_fill", label: workflowPromptLabel, value: description });
    const exactDescription = { lease, role: "field", label: workflowPromptLabel, value: description };
    const descriptionReply = () => replies.find(({ id, kind }) => id === "workflow-description" && kind !== "preview");
    await onScreen(() => expect(descriptionReply()).toBeDefined(), 60_000);
    expect(descriptionReply()).toMatchObject({ kind: "finished", text: "Done." });
    expect(actions.at(-1)).toEqual(exactDescription);
    expect(workflowPrompt).toBe(description);
    const workflowTurn = exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(descriptionRequest));
    expect(workflowTurn?.asked).toContain("workflows-describe-draft");
    expect(workflowTurn?.asked).not.toContain(privatePrompt);
  } finally {
    unplug();
  }
}, 300_000);
