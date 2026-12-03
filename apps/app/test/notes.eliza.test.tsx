// @vitest-environment happy-dom
import type { DeviceOperation } from "@elizaos/agent";
import { noteFolderId } from "@elizaos/plugin-notes-client";
import { Effect } from "effect";
import { expect, it } from "vitest";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Notes } from "../gen/app__notes.effect.vibe";
import { Machine as Preferences } from "../gen/app__settings__preferences.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { NoteStore } from "../src/platform/notes.vibe";
import { button, fill, hardware, only, openOver, press } from "./alpha.tsx";
import { elizaOwner, enrolledPhone, onScreen } from "./eliza/conversation.ts";
import { forward } from "./eliza/forward.ts";
import { fakeWorld } from "./fakes/world.vibe";

const owner = elizaOwner("notes");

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
  await send("Open notes", "VIEWS", { action: "show", view: "notes" }, "Opening Notes.");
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

  await send("Put the test note note into the main notes folder", "NOTES_MOVE", { content: title, folder }, "I moved test note into the folder.");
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
}, 300_000);
