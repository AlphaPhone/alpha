// @vitest-environment happy-dom
import { type DeviceOperation, readTurnContext } from "@elizaos/agent";
import { noteFolderId } from "@elizaos/plugin-notes-client";
import { ConfirmDialog } from "@repo/ui";
import { Effect } from "effect";
import { act } from "react";
import { createRoot } from "react-dom/client";
import { expect, it } from "vitest";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Notes } from "../gen/app__notes.effect.vibe";
import { Machine as Preferences } from "../gen/app__settings__preferences.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { NoteContent } from "../src/notes/content.vibe";
import notes from "../src/notes/index.tsx";
import { NoteStore } from "../src/platform/notes.vibe";
import { button, drawn, fill, hardware, input, layOutNativePage, only, openOver, press, typeInto } from "./alpha.tsx";
import { askProductivity, elizaOwner, enrolledPhone, finishTurn, onScreen, turnId } from "./eliza/conversation.ts";
import { type Exchange, forward } from "./eliza/forward.ts";
import { phoneWorld } from "./eliza/world.vibe";
import { holdHomeRole } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

const owner = elizaOwner("notes");

async function openResidentPhone(
  mine: ReturnType<typeof owner>,
  world: ReturnType<typeof enrolledPhone>["world"],
  mounts: ReturnType<typeof only>,
) {
  const exchanges: Exchange[] = [];
  const { alpha } = await openOver(phoneWorld(world, {
    agent: forward(mine.agent.origin, mine.agent.token, exchanges),
    cloud: forward(mine.cloud.local, mine.key.token),
  }), mounts, world);
  return { alpha, exchanges };
}

it('Press Notes and fill a folder draft through the resident (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const mine = owner();
  const { world, enrollment } = enrolledPhone();
  holdHomeRole(world);
  const { alpha, exchanges } = await openResidentPhone(mine, world, only("home", "assistant", "view:Notes", "notice"));
  const runtime = assistant.runtime(alpha);
  const ask = askProductivity(alpha, mine);
  const settled = async (view: "home" | "notes", prompt: string, operation: Extract<DeviceOperation, { type: "screen_press" | "screen_fill" }>, role: "button" | "field", reply: string) => {
    const at = exchanges.length;
    await ask(prompt, reply, { name: "PROPOSE_DEVICE_ACTION", input: { operation } });
    await onScreen(() => {
      const turn = exchanges.slice(at).find(({ method, path }) => method === "POST" && path.endsWith("/messages/stream"));
      const request: unknown = JSON.parse(turn?.asked || "null");
      expect(request).toMatchObject({ text: prompt });
      const metadata = request !== null && typeof request === "object" && "metadata" in request ? request.metadata : undefined;
      const { observation, screen } = readTurnContext({ content: { metadata } });
      expect(observation?.view).toBe(view);
      expect(observation?.revision).toBeTypeOf("number");
      expect(screen).toMatchObject({ view, revision: observation?.revision });
      expect(screen?.controls).toContainEqual(expect.objectContaining({ role, label: operation.label }));
      expect(turn?.headers["x-eliza-device-capabilities"]?.split(",")).toContain("screen.control.v1");
      expect(turn?.answered).toContain("PROPOSE_DEVICE_ACTION");
      const entries = [...enrollment.journal.values()].filter((entry) => entry.operation === JSON.stringify(operation));
      expect(entries).toEqual([expect.objectContaining({ acknowledged: true })]);
      const receipt = exchanges.slice(at).find(({ method, path, status, ended }) =>
        method === "POST" && path.endsWith(`/${entries[0]?.proposalId}/receipt`) && status === 200 && ended);
      expect(JSON.parse(receipt?.asked || "null")).toMatchObject({
        receipt: { operationId: entries[0]?.operationId, outcome: "applied" },
      });
    }, 60_000);
  };

  await onScreen(async () => {
    const ready = await runtime.runPromise(Effect.flatMap(Conversation, (machine) => machine.get()));
    const preferences = await alpha.runtime.runPromise(Effect.flatMap(Preferences, (machine) => machine.get()));
    expect([ready.ready, ready.observing, preferences.document.read.status, preferences.askFirst]).toEqual([true, true, "Loaded", false]);
    expect(document.querySelector("main[data-alpha-launcher]")).not.toBeNull();
    expect(document.querySelector('[role="status"][aria-label="Loading Alpha"]')).toBeNull();
    expect(button("Notes")).toBeDefined();
  }, 60_000);
  await settled("home", "Press Notes", { type: "screen_press", label: "Notes" }, "button", "Opening Notes.");
  await onScreen(() => expect(button("Notes options")).toBeDefined());
  await drawn(() => button("Notes options")?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true })));
  const newFolder = () => [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].find((item) => item.textContent?.trim() === "New folder");
  await onScreen(() => expect(newFolder()).toBeDefined());
  await drawn(() => newFolder()?.click());
  const notesRuntime = notes.runtime(alpha);
  const content = notesRuntime.runSync(NoteContent);
  const folders = () => notesRuntime.runPromise(Effect.flatMap(content.collection(), ({ owner }) => content.folderList(owner)));
  const before = await folders();
  expect(before).toEqual(expect.any(Array));
  await onScreen(() => expect(input("Folder name")?.value).toBe(""));
  await settled("notes", "Fill Folder name with Planning", { type: "screen_fill", label: "Folder name", value: "Planning" }, "field", "Filling the folder name.");
  await onScreen(() => expect(input("Folder name")?.value).toBe("Planning"));
  await press("Cancel");
  await onScreen(() => expect(input("Folder name")).toBeNull());
  expect(await folders()).toEqual(before);
}, 300_000);

it('Open Notes, write two notes, and organize a named note with the resident agent (spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about"; spec/app/notes/editor.md, "Story: Write a note"; spec/app/notes/index.md, "Story: Organise my notes"; spec/app/notes/index.md, "Story: Let the agent suggest changes to my notes")', async () => {
  const mine = owner();
  const { world, enrollment } = enrolledPhone();
  const resident = forward(mine.agent.origin, mine.agent.token);
  const releaseOpeningReads = Promise.withResolvers<void>();
  let holdOpeningReads = true;
  let heldOpeningRead = false;
  const { alpha } = await openOver(fakeWorld(world, {
    agent: async (request) => {
      if (!holdOpeningReads || request.method !== "GET" || new URL(request.url).pathname !== "/api/notes/state") {
        return resident(request);
      }
      const snapshot = await resident(request);
      heldOpeningRead = true;
      await releaseOpeningReads.promise;
      return snapshot;
    },
    cloud: forward(mine.cloud.local, mine.key.token),
  }), only("home", "assistant", "view:Notes", "notice"));
  const runtime = assistant.runtime(alpha);
  const conversation = () => runtime.runPromise(Effect.flatMap(Conversation, (machine) => machine.get()));
  const shell = () => alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
  const records = () => runtime.runPromise(Effect.flatMap(NoteStore, (store) => store.read()));
  const send = async (prompt: string, name: string, input: Record<string, unknown>, reply: string) => {
    await onScreen(async () => {
      const composer = await runtime.runPromise(Effect.flatMap(Composer, (machine) => machine.get()));
      expect([composer.binding.owner > 0, composer.slot, composer.away], `Composer before ${prompt}`).toEqual([true, "Open", "Free"]);
    }, 60_000);
    const { turn } = await conversation();
    await mine.script({ kind: "tool", name, input }, prompt);
    await mine.script({ kind: "text", parts: [`[answer] ${reply}`] }, prompt);
    await fill("Message Alpha", prompt);
    await onScreen(() => expect(button("Send")?.disabled).toBe(false));
    await press("Send");
    await onScreen(async () => {
      const { turn: answered } = await conversation();
      expect([answered.send.id > turn.send.id, answered.reply], prompt).toEqual([true, "Complete"]);
    }, 60_000);
  };

  const raise = async () => {
    await onScreen(async () => expect((await conversation()).ready, "Notes agent ready").toBe(true), 60_000);
    if ((await shell()).assistant !== "Sheet") await press("Open conversation");
    await onScreen(async () => expect((await shell()).assistant, "Notes conversation open").toBe("Sheet"), 60_000);
  };
  await onScreen(async () => {
    const preferences = await alpha.runtime.runPromise(Effect.flatMap(Preferences, (machine) => machine.get()));
    expect([preferences.document.read.status, preferences.askFirst], "Notes journey ready").toEqual(["Loaded", false]);
  }, 60_000);
  await raise();
  await send("Could you open notes?", "VIEWS", { view: "notes" }, "Opening Notes.");
  await onScreen(async () => expect((await shell()).trail.at(-1), "Open Notes switched to the app").toBe("Notes"), 60_000);
  await raise();

  const title = "test note";
  const findNote = async () => (await records()).notes.find((note) => note.title === title);
  let saved: Awaited<ReturnType<typeof findNote>>;
  try {
    await onScreen(async () => {
      const { read } = await alpha.runtime.runPromise(Effect.flatMap(Notes, (machine) => machine.get()));
      expect([heldOpeningRead, read.status], "The opening Notes snapshot is held at the phone boundary").toEqual([true, "Loading"]);
    });
    holdOpeningReads = false;
    await send('Create a new note titled "test note"', "NOTES_CREATE", { content: title }, "I created test note.");
    saved = await findNote();
    expect(saved).toMatchObject({ title, body: "" });
    // spec/app/notes/index.md, "The store says when it changed, and the list reads it again, once, when it is free": the new row appears even with the previous snapshot held back.
    await onScreen(() => expect(button(`Open ${title}`)).toBeDefined());
  } finally {
    releaseOpeningReads.resolve();
  }

  const tacoTitle = "Ingredients for tacos";
  const ingredients = ["Tortillas", "Ground beef or beans", "Taco seasoning", "Lettuce", "Tomatoes", "Cheese", "Salsa"];
  await send("Create a new note to get ingredients for tacos, and add the basic ingredients for tacos", "NOTES_CREATE", {
    content: tacoTitle, body: ingredients.join("\n"),
  }, "I saved your taco ingredients.");
  expect((await records()).notes.find((note) => note.title === tacoTitle)?.body.trimStart()).toBe(ingredients.join("\n"));

  const folder = "main notes folder";
  const operation = { type: "notes_folder_create", name: folder } satisfies DeviceOperation;
  await send("Create a new notes folder named main notes folder", "PROPOSE_DEVICE_ACTION", { operation }, "Review the new Notes folder.");
  await onScreen(() => expect(button("Approve")?.disabled).toBe(false));
  expect(button(folder)).toBeUndefined();
  expect(enrollment.journal.size).toBe(0);
  await press("Approve");
  await onScreen(() => {
    expect(button(folder)?.disabled).toBe(false);
    const receipts = [...enrollment.journal.values()].map((entry) => {
      const recorded: unknown = JSON.parse(entry.operation);
      return { operation: recorded, acknowledged: entry.acknowledged };
    });
    expect(receipts).toEqual([{ operation, acknowledged: true }]);
  });

  const movePrompt = "Put the test note note into the main notes folder";
  await send(movePrompt, "NOTES_MOVE", { content: title, folder }, "I moved test note into the folder.");
  const moveUserPrompt = (await mine.asked())
    .flatMap((call) => call)
    .findLast((message) => message.role === "user" && typeof message.content === "string" && message.content.startsWith(movePrompt))
    ?.content;
  expect(typeof moveUserPrompt === "string" ? moveUserPrompt : "").toContain(`Notes folders on this device (1): ${JSON.stringify(folder)}.`);
  const moved = await findNote();
  expect(moved?.id).toBe(saved?.id);
  expect(noteFolderId(moved?.format)).toBeDefined();
  await hardware("back");
  await onScreen(async () => expect((await shell()).assistant, "Notes folder visible after closing Ask Alpha").toBe("Bar"), 60_000);
  await press(folder);
  await onScreen(() => expect(button(`Open ${title}`)).toBeDefined());

  await raise();
  await send("Take the test note note out of the main notes folder", "NOTES_MOVE", { content: title, folder: null }, "I took test note out of the folder.");
  const removed = await findNote();
  expect(removed?.id).toBe(saved?.id);
  expect(noteFolderId(removed?.format)).toBeUndefined();
  await onScreen(() => expect(button(`Open ${title}`)).toBeUndefined());

  // spec/app/notes/trash.md, "Story: Delete a note and get it back"
  await hardware("back");
  await onScreen(async () => expect((await shell()).assistant).toBe("Bar"), 60_000);
  await runtime.runPromise(NoteStore.use((store) => Effect.flatMap(store.read(), ({ revision }) => store.discard(saved?.id ?? "", revision))));
  expect(await findNote()).toBeUndefined();
  await drawn(() => button("Notes options")?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true })));
  const recentlyDeleted = () => [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].find((item) => item.textContent?.trim() === "Recently deleted");
  await onScreen(() => expect(recentlyDeleted()).toBeDefined());
  await drawn(() => recentlyDeleted()?.click());
  await onScreen(() => expect(button(title)).toBeDefined());
  await press(title);
  await onScreen(() => expect(button("Recover")?.disabled).toBe(false));
  await press("Recover");
  await onScreen(async () => expect((await findNote())?.id).toBe(saved?.id));
}, 300_000);

// spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"; spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
it('Carries confirmation answers into the resident screen context and preserves review and withholding (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  layOutNativePage(new DOMRect(0, 64, 412, 700));
  const mine = owner();
  const { world } = enrolledPhone();
  const { alpha, exchanges } = await openResidentPhone(mine, world, only("assistant", "view:Inbox"));
  const chat = assistant.runtime(alpha);
  await drawn(() => alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Inbox" }))));
  await onScreen(() => expect(document.querySelector('[data-alpha-view="Inbox"]')).not.toBeNull());
  await onScreen(async () => {
    const { ready, observing, context } = await chat.runPromise(Effect.flatMap(Conversation, (machine) => machine.get()));
    expect([ready, observing, context.showing.tag === "App" ? context.showing.view : "Home", context.sensitive]).toEqual([true, true, "Inbox", false]);
  });
  await drawn(() => alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "raise", detent: "Sheet" }))));
  await onScreen(async () => {
    const { binding, slot, away, unsettled } = await chat.runPromise(Effect.flatMap(Composer, (machine) => machine.get()));
    expect([binding.owner > 0, slot, away, unsettled]).toEqual([true, "Open", "Free", false]);
  });

  const dialogHost = document.createElement("div");
  document.body.appendChild(dialogHost);
  const dialogRoot = createRoot(dialogHost);
  const nothing = () => undefined;
  const renderDialog = (screen: "asks" | "reviewed" | "withheld", onConfirm: () => void) => {
    act(() => {
      dialogRoot.render(
        <ConfirmDialog open screen={screen} title="Discard this draft?" cancelLabel="Keep" confirmLabel="Discard" destructive onConfirm={onConfirm} onCancel={nothing}>
          This removes the local draft.
        </ConfirmDialog>,
      );
    });
  };
  const sendTurn = async (prompt: string, replyText: string, tool?: { readonly name: string; readonly input: unknown }) => {
    const hostLead = `${prompt}\n\nNote from the agent host, not the person:\n`;
    const matchingCalls = async () => (await mine.asked()).filter((call) =>
      call.some((message) => message.role === "user" && typeof message.content === "string"
        && (message.content === prompt || message.content.startsWith(hostLead))),
    );
    const sinceExchanges = exchanges.length;
    const sinceAsked = (await matchingCalls()).length;
    const before = await turnId(chat);
    const composer = () => [...document.querySelectorAll<HTMLTextAreaElement>("textarea[data-alpha-composer]:not(:disabled)")]
      .find((field) => field.closest("[inert], [hidden]") === null);
    if (composer() === undefined) await press("Type");
    await onScreen(() => expect(composer()).toBeDefined());
    await drawn(() => {
      const field = composer();
      if (field === undefined) throw new Error("Ask Alpha closed before typing");
      typeInto(field, prompt);
    });
    const send = () => document.querySelector<HTMLButtonElement>("[data-alpha-assistant-host] button[aria-label='Send']");
    await onScreen(() => expect(send()?.disabled).toBe(false));
    if (tool !== undefined) await mine.script({ kind: "tool", ...tool }, prompt);
    await mine.script({ kind: "text", parts: [replyText] }, prompt);
    await drawn(() => {
      const submitted = send();
      if (submitted === null) throw new Error("Ask Alpha closed before sending");
      submitted.click();
    });
    const posted = () => exchanges.slice(sinceExchanges).find(({ method, path }) => method === "POST" && path.endsWith("/messages/stream"));
    await onScreen(() => expect(posted()).toBeDefined());
    await finishTurn(alpha, chat, before);
    const request: unknown = JSON.parse(posted()?.asked ?? "null");
    const metadata = request !== null && typeof request === "object" && "metadata" in request ? request.metadata : undefined;
    const calls = (await matchingCalls()).slice(sinceAsked);
    expect(calls.length).toBeGreaterThan(0);
    const currentUser = calls.at(-1)?.findLast((message) => message.role === "user")?.content;
    const promptText = typeof currentUser === "string" ? currentUser : "";
    return { screen: readTurnContext({ content: { metadata } }).screen, promptText };
  };
  const approveButton = () => [...document.querySelectorAll<HTMLButtonElement>("[data-alpha-assistant-host] button")]
    .find((one) => one.textContent?.trim() === "Approve");

  try {
    let asksClicks = 0;
    renderDialog("asks", () => { asksClicks += 1; });
    const asksRead = await sendTurn("What does this want?", "[answer] It asks whether to discard this draft: Keep or Discard.");
    expect(asksRead.screen).toMatchObject({
      view: "inbox",
      layer: "Discard this draft?",
      controls: [
        { role: "button", label: "Keep" },
        { role: "button", label: "Discard", consequence: "destructive", answers: true },
      ],
      text: "Discard this draft?\nThis removes the local draft.",
    });
    expect(asksRead.promptText).toContain("in front of the view: Discard this draft?");
    expect(asksRead.promptText).toContain('- button "Discard" (destructive; answers the question)');
    expect(asksRead.promptText).toContain('"Discard this draft?" is a question in front of the owner, answered by "Discard": never say it was answered or done, and press no answer the owner\'s words do not choose.');
    expect(asksRead.promptText).toContain("Their words choose none: press nothing, tell them what it asks and its choices");

    await sendTurn("Yes, discard it", "[answer] Discarding the draft.", { name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "screen_press", label: "Discard" } } });
    await onScreen(() => expect(asksClicks).toBe(1));
    expect(approveButton()).toBeUndefined();

    let reviewedClicks = 0;
    renderDialog("reviewed", () => { reviewedClicks += 1; });
    const reviewedRead = await sendTurn("What does this want?", "[answer] It shows Discard this draft? with Keep and Discard.");
    expect(reviewedRead.screen).toMatchObject({
      view: "inbox",
      layer: "Discard this draft?",
      controls: [
        { role: "button", label: "Keep" },
        { role: "button", label: "Discard", consequence: "destructive" },
      ],
      text: "Discard this draft?\nThis removes the local draft.",
    });
    expect(reviewedRead.promptText).toContain("in front of the view: Discard this draft?");
    expect(reviewedRead.promptText).toContain('- button "Discard" (destructive)');
    expect(reviewedRead.promptText).not.toContain("answers the question");
    expect(reviewedRead.promptText).not.toContain("is a question in front of the owner");

    await sendTurn("Press Discard", "[answer] Review pressing Discard on your phone.", { name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "screen_press", label: "Discard" } } });
    await onScreen(() => expect(approveButton()).toBeDefined());
    expect(document.querySelector("[data-alpha-assistant-host]")?.textContent).toContain("Discard");
    expect(reviewedClicks).toBe(0);
    await drawn(() => { approveButton()?.click(); });
    await onScreen(() => expect(reviewedClicks).toBe(1));

    renderDialog("withheld", nothing);
    const withheldRead = await sendTurn("What does this want?", "[answer] I can't see what's in front.");
    expect(withheldRead.screen).toMatchObject({ view: "inbox", controls: [], text: "" });
    expect(withheldRead.screen?.layer).toBeUndefined();
    expect(withheldRead.promptText).not.toContain("Discard this draft?");
    expect(withheldRead.promptText).not.toContain("This removes the local draft.");
  } finally {
    act(() => { dialogRoot.unmount(); });
    dialogHost.remove();
  }
}, 300_000);
