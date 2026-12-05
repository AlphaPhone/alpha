// @vitest-environment happy-dom
import { ConversationRecord, readTurnContext } from "@elizaos/agent";
import { owned } from "@repo/eliza-harness";
import { Effect, Schema } from "effect";
import { afterEach, beforeAll, expect, it, vi } from "vitest";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Chats } from "../gen/app__assistant__chats.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Reply } from "../gen/app__assistant__reply.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import type { View } from "../gen/app__shell.ts";
import { type Mount, allMounts } from "../src/areas.ts";
import assistant from "../src/assistant/index.tsx";
import { attachCoreScreen } from "../src/assistant/core-screen.vibe";
import { fresh } from "../src/platform/preferenceDocuments.vibe";
import { SURFACE_VIEWS } from "../src/surface.ts";
import { button, closeAll, drawn, fill, goHome, heard, layOutNativePage, openOver, press, typeInto, underAct, until } from "./alpha.tsx";
import { enrolledPhone, finishTurn, onScreen, turnId } from "./eliza/conversation.ts";
import { type Exchange, forward } from "./eliza/forward.ts";
import { seededWorld } from "./eliza/qa/fixture.ts";
import { elizaWorld, phoneWorld } from "./eliza/world.vibe";
import { plugIn } from "./fakes/phone.ts";
import { plugins } from "./fakes/plugins.ts";

let elizaHandle: Awaited<ReturnType<typeof owned>>;

underAct();
beforeAll(async () => {
  // spec/app/assistant/index.md, "Story: Ask Alpha something": sign in against the real eliza harness for production Assistant.
  elizaHandle = await owned("assistant");
}, 600_000);
afterEach(closeAll);

function transcriptLines() {
  return Array.from(
    document.querySelectorAll("section[aria-label='Ask Alpha'] [role=log] article"),
    (article) => article.querySelector("span:not([aria-hidden])")?.textContent,
  );
}

// spec/app/assistant/index.md, "Story: Ask Alpha something"; spec/app/assistant/index.md, "Story: Stop a reply"
it("Ask Alpha production assistant talks to eliza's agent and stops a stalled turn (spec/app/assistant/index.md, \"Story: Ask Alpha something\")", async () => {
  const productionMount: Mount[] = [{ at: "assistant", load: () => import("../src/assistant/index.tsx") }];
  const { alpha } = await openOver(elizaWorld(elizaHandle), productionMount);
  const runtime = assistant.runtime(alpha);
  await until(alpha, runtime, Conversation, (s) => s.ready);
  await until(alpha, runtime, Composer, (s) => s.binding.owner > 0 && s.slot === "Open");

  await elizaHandle.script({ kind: "text", parts: ["[answer] Hello ", "from ", "Ask Alpha."] }, "Say hello.");
  await fill("Message Alpha", "Say hello.");
  await vi.waitFor(() => expect(button("Send")?.disabled).toBe(false));
  await press("Send");
  await until(alpha, runtime, Chats, (s) => s.chosen > 0 && s.page.status === "Loaded");
  await until(alpha, runtime, Conversation, (s) => s.turn.reply === "Complete");
  await until(alpha, runtime, Reply, (s) => s.status === "Settled");
  expect(transcriptLines()).toEqual(["Say hello.", "Hello from Ask Alpha."]);
  expect([button("Earlier"), button("Later")]).toEqual([undefined, undefined]);

  await elizaHandle.script({ kind: "stall", first: "[answer] Thinking" }, "Take your time.");
  await fill("Message Alpha", "Take your time.");
  await vi.waitFor(() => expect(button("Send")?.disabled).toBe(false));
  await press("Send");
  await until(alpha, runtime, Conversation, (s) => s.turn.reply === "Streaming");
  expect(button("Send")).toBeUndefined();
  await press("Stop reply");
  await until(alpha, runtime, Conversation, (s) => s.turn.reply === "Stopped" && s.check !== "Aborting" && s.recheck.status !== "Loading");
  await until(alpha, runtime, Chats, (s) => s.page.status === "Loaded");
  expect(transcriptLines()).toContain("Take your time.");
}, 300_000);

it('Sends Core screen proposals to current Android controls (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = elizaHandle;
  const { world, enrollment } = enrolledPhone();
  const exchanges: Exchange[] = [];
  const agent = forward(mine.agent.origin, mine.agent.token, exchanges);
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
  let notesEditor = false;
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
        } : notesEditor ? {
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
        else if (notesEditor && asked.role === "field" && asked.label === "Title" && asked.value !== undefined) noteTitle = asked.value;
        else if (asked.role === "button" && asked.label === layout) layout = "Single column view";
        else if (asked.role === "field" && asked.label === "Search your notes" && asked.value !== undefined) search = asked.value;
        else return { applied: false };
        return { applied: true };
      },
    }),
  });
  try {
    await attachCoreScreen();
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
    await onScreen(() => expect(replies.find(({ id, kind }) => id === "observed" && kind === "finished")?.text).toBe("I can do that."), 60_000);
    expect(actions).toHaveLength(3);
    const receipts = () => exchanges.filter(({ path, status }) => path.endsWith("/receipt") && status === 200);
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
    notesEditor = true;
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
    await onScreen(() => expect(replies.find(({ id, kind }) => id === "workflow-description" && kind === "finished")?.text)
      .toBe("Done."), 60_000);
    expect(actions.at(-1)).toEqual(exactDescription);
    expect(workflowPrompt).toBe(description);
    const workflowTurn = exchanges.find(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(descriptionRequest));
    expect(workflowTurn?.asked).toContain("workflows-describe-draft");
    expect(workflowTurn?.asked).not.toContain(privatePrompt);
  } finally {
    unplug();
  }
}, 300_000);

const initialObservation = {
  Home: { role: "button", label: "Notes" },
  Phone: { role: "tab", label: "Keypad" },
  Messages: { role: "button", label: "Search messages" },
  Inbox: { role: "button", label: "Search email" },
  Telegram: "sensitive",
  Slack: "sensitive",
  Calendar: { role: "button", label: "New event" },
  Clock: { role: "tab", label: "Alarms" },
  Reminders: { role: "button", label: "New list" },
  Browser: { role: "button", label: "Menu" },
  Camera: { role: "button", label: "Take photo" },
  Photos: { role: "tab", label: "Albums" },
  Maps: { role: "field", label: "Search Maps" },
  Notes: { role: "button", label: "Notes options" },
  Contacts: { role: "button", label: "New contact" },
  Files: { role: "button", label: "All files" },
  Workflows: { role: "button", label: "Filter workflows" },
  Wallet: "withheld",
  Settings: { role: "button", label: "Privacy" },
} as const satisfies Record<View | "Home", { readonly role: "button" | "field" | "tab"; readonly label: string } | "sensitive" | "withheld">;

it('Sends the initial launcher screens as observations (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  layOutNativePage(new DOMRect(0, 64, 412, 700));
  const mine = elizaHandle;
  const world = seededWorld();
  world.settings.roles = world.settings.roles.map((role) => role.role === "home" ? { ...role, held: true, holders: ["ai.alphacompute.alphaphone"] } : role);
  const exchanges: Exchange[] = [];
  const { alpha } = await openOver(phoneWorld(world, {
    agent: forward(mine.agent.origin, mine.agent.token, exchanges), cloud: forward(mine.cloud.local, mine.key.token),
  }), allMounts);
  const chat = assistant.runtime(alpha);
  await onScreen(() => {
    expect(document.querySelector("main[data-alpha-launcher] [data-alpha-home-layer]")).not.toBeNull();
    expect(document.querySelector('[role="status"][aria-label="Loading Alpha"]')).toBeNull();
  }, 60_000);
  const composer = () => [...document.querySelectorAll<HTMLTextAreaElement>("textarea[data-alpha-composer]:not(:disabled)")]
    .find((field) => field.closest("[inert], [hidden]") === null);
  for (const view of ["Home", ...SURFACE_VIEWS] as const) {
    const expected = initialObservation[view];
    if (view !== "Home") {
      await goHome(alpha);
      await drawn(() => alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view }))));
      await onScreen(() => {
        const page = document.querySelector(`[data-alpha-view="${view}"]`);
        expect(page, view).not.toBeNull();
        if (typeof expected === "object") {
          const controls = [...page?.querySelectorAll("button,input,[role=tab]") ?? []];
          expect(controls.some((control) => heard(control) === expected.label), view).toBe(true);
        }
      });
    }
    await onScreen(async () => {
      const { ready, observing, context } = await chat.runPromise(Effect.flatMap(Conversation, (machine) => machine.get()));
      expect([ready, observing, context.showing.tag === "App" ? context.showing.view : "Home", context.sensitive], view)
        .toEqual([true, true, view, expected === "sensitive"]);
    });
    const stage = await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.get()));
    if (stage.assistant === "Bar") {
      await onScreen(() => expect(button("Open Alpha") ?? button("Open conversation"), view).toBeDefined());
      await press(button("Open Alpha") === undefined ? "Open conversation" : "Open Alpha");
    }
    await onScreen(async () => {
      const { binding, slot, away, unsettled } = await chat.runPromise(Effect.flatMap(Composer, (machine) => machine.get()));
      expect([binding.owner > 0, slot, away, unsettled], view).toEqual([true, "Open", "Free", false]);
      expect(composer() ?? button("Type"), view).toBeDefined();
    });
    const prompt = `What is visible in ${view}?`;
    const since = exchanges.length;
    const before = await turnId(chat);
    if (composer() === undefined) await press("Type");
    await onScreen(() => expect(composer(), view).toBeDefined());
    await drawn(() => {
      const field = composer();
      if (field === undefined) throw new Error(`Ask Alpha closed before typing in ${view}`);
      typeInto(field, prompt);
    });
    const posted = () => exchanges.slice(since).find(({ method, path }) => method === "POST" && path.endsWith("/messages/stream"));
    const privateScreen = expected === "sensitive";
    const send = () => document.querySelector<HTMLButtonElement>("[data-alpha-assistant-host] button[aria-label='Send']");
    await onScreen(() => expect(send()?.disabled, view).toBe(privateScreen));
    if (!privateScreen) await mine.script({ kind: "text", parts: ["[answer] Ready."] }, prompt);
    await drawn(() => {
      const submitted = send();
      if (submitted === null) throw new Error(`Ask Alpha closed before sending in ${view}`);
      submitted.click();
    });
    if (privateScreen) {
      expect([await turnId(chat), posted()], view).toEqual([before, undefined]);
      await drawn(() => {
        const field = composer();
        if (field !== undefined) typeInto(field, "");
      });
      continue;
    }
    await onScreen(() => expect(posted(), view).toBeDefined());
    const request: unknown = JSON.parse(posted()?.asked ?? "null");
    const metadata = request !== null && typeof request === "object" && "metadata" in request ? request.metadata : undefined;
    const { observation, screen } = readTurnContext({ content: { metadata } });
    expect.soft(request, view).toMatchObject({ text: prompt });
    expect.soft(observation, view).toMatchObject({ view: view.toLowerCase(), sensitive: false });
    expect.soft(observation?.revision, view).toBeTypeOf("number");
    if (expected === "withheld") {
      expect.soft(metadata, view).not.toHaveProperty("screen");
    } else {
      expect.soft(screen, view).toMatchObject({ view: view.toLowerCase(), revision: observation?.revision });
      expect.soft(screen?.controls.map(({ role, label }) => ({ role, label })), view).toContainEqual(expected);
      expect.soft(screen?.controls.map(({ label }) => label), view).not.toContain("Message Alpha");
    }
    await finishTurn(alpha, chat, before);
  }
}, 300_000);
