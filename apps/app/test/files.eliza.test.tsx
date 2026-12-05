// @vitest-environment happy-dom
import type { DeviceOperation } from "@elizaos/agent";
import { Effect } from "effect";
import { expect, it } from "vitest";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Preferences } from "../gen/app__settings__preferences.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { button, fill, hardware, only, openOver, press, until } from "./alpha.tsx";
import { fakeWorld } from "./fakes/world.vibe";
import { forward } from "./eliza/forward.ts";
import { elizaOwner, enrolledPhone, finishTurn, onScreen, raiseConversation, turnId } from "./eliza/conversation.ts";

const owner = elizaOwner("files");

it('Show Files destinations, filter from Home and open the named file with the resident agent (spec/app/files/index.md, "The owner opens a volume, a category, a listed folder, a step of the path, or goes back to the top; a category lists exactly the files of its kind"); (spec/app/files/index.md, "An exact Files request from another screen may open Files once after the typed reply finishes"); (spec/app/files/index.md, "An explicit request to open or filter Files may act directly on the same idle Files view"); (spec/app/files/index.md, "A position names a result on screen, counting from one; a request naming a position that is not shown names nothing and leaves no card, and a card keeps the files it showed")', async () => {
  const mine = owner();
  const { world } = enrolledPhone();
  const path = "Documents/notes.txt";
  const contents = "This exact file is open on the phone.";
  world.files.texts[path] = contents;
  world.files.trash.push({ id: "9", deletedAt: world.now - 1000, was: {
    volume: "primary", path: "Documents/discarded.txt", directory: false, mimeType: "text/plain", size: 100, modified: 1,
  } });
  const before = structuredClone({ stored: world.files.stored, trash: world.files.trash });
  const navigated: { readonly viewId: string; readonly success: boolean }[] = [];
  const posted: string[] = [];
  const resident = forward(mine.agent.origin, mine.agent.token);
  const { alpha } = await openOver(fakeWorld(world, {
    agent: async (request) => {
      const payload: unknown = new URL(request.url).pathname === "/api/views/interact-result" ? await request.clone().json() : undefined;
      const view = typeof payload === "object" && payload !== null && "viewId" in payload && typeof payload.viewId === "string" ? payload.viewId : undefined;
      if (view !== undefined) posted.push(view);
      const response = await resident(request);
      if (response?.ok && view !== undefined && typeof payload === "object" && payload !== null && "success" in payload
        && typeof payload.success === "boolean") navigated.push({ viewId: view, success: payload.success });
      return response;
    },
    cloud: forward(mine.cloud.local, mine.key.token),
  }), only("home", "assistant", "view:Files", "notice"));
  const runtime = assistant.runtime(alpha);
  const waitForScreen = onScreen;
  const receipts = () => [...(world.telephony.enrollment?.journal.values() ?? [])].filter((entry) => entry.acknowledged);
  const send = async (prompt: string, operation: DeviceOperation) => {
    await until(alpha, runtime, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free" && !state.unsettled);
    const prior = await turnId(runtime);
    await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation } }, prompt);
    await mine.script({ kind: "text", parts: ["[answer] I'll look in Files."] }, prompt);
    await fill("Message Alpha", prompt);
    await waitForScreen(() => expect(button("Send")?.disabled).toBe(false));
    await press("Send");
    return prior;
  };

  await until(alpha, alpha.runtime, Preferences, (state) => state.document.read.status === "Loaded" && !state.askFirst);
  await raiseConversation(alpha, runtime, (state) => state.trail.length === 0 && state.assistant === "Sheet");

  const destinations = [
    { prompt: "Show me downloads", view: "downloads", rows: ["beach.jpg", "lease.pdf"], absent: "notes.txt" },
    { prompt: "Show me all files", view: "all-files", rows: ["Download", "Documents"], absent: "beach.jpg" },
    { prompt: "Show me documents", view: "documents", rows: ["notes.txt", "lease.pdf"], absent: "beach.jpg" },
    { prompt: "Show me trash", view: "files-trash", rows: ["discarded.txt"], absent: "notes.txt" },
  ];
  for (const { prompt, view, rows, absent } of destinations) {
    const shell = await alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
    if (shell.assistant === "Bar") await raiseConversation(alpha, runtime);
    await until(alpha, runtime, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free" && !state.unsettled);
    const prior = await turnId(runtime);
    await mine.script({ kind: "tool", name: "VIEWS", input: { view } }, prompt);
    await mine.script({ kind: "text", parts: ["[answer] I'll show that in Files."] }, prompt);
    await fill("Message Alpha", prompt);
    await waitForScreen(() => expect(button("Send")?.disabled).toBe(false));
    const listing = view === "all-files" ? Promise.withResolvers<void>() : undefined;
    const calls = world.files.calls.length;
    if (listing !== undefined) world.files.gate = listing.promise;
    try {
      await press("Send");
      if (listing !== undefined) {
        await waitForScreen(() => expect(world.files.calls.slice(calls)).toContain("storageList"));
        expect(posted).not.toContain(view);
      }
    } finally {
      listing?.resolve();
    }
    await waitForScreen(() => {
      expect(navigated.at(-1)).toEqual({ viewId: view, success: true });
      expect(rows.map((name) => Boolean(button(name)))).toEqual(rows.map(() => true));
      expect(button(absent)).toBeUndefined();
    });
    await finishTurn(alpha, runtime, prior);
  }
  expect({ stored: world.files.stored, trash: world.files.trash }).toEqual(before);

  await hardware("home");
  await until(alpha, alpha.runtime, Shell, (state) => state.trail.length === 0 && state.assistant === "Bar");
  await raiseConversation(alpha, runtime, (state) => state.trail.length === 0 && state.assistant === "Sheet");

  const filter = { type: "files_filter", kind: "pdf", folder: "Download" } as const;
  const filterTurn = await send("Show PDFs in Download", filter);
  await waitForScreen(() => {
    const found = document.querySelector('[role="group"][aria-label="Found"]');
    expect(Array.from(found?.querySelectorAll("button") ?? [], (row) => row.getAttribute("aria-label"))).toEqual(["lease.pdf"]);
    expect(document.body.textContent).toContain("Showing 1 item in Files.");
    expect(button("Approve")).toBeUndefined();
    expect(receipts().map(({ operation }): unknown => JSON.parse(operation))).toEqual([filter]);
  });
  await finishTurn(alpha, runtime, filterTurn);

  const open = { type: "files_open", path } as const;
  const openTurn = await send("Open Documents/notes.txt", open);
  await waitForScreen(() => expect(receipts().map(({ operation }): unknown => JSON.parse(operation))).toEqual([filter, open]));
  await finishTurn(alpha, runtime, openTurn);
  // spec/app/files/index.md, "An exact Files request from another screen may open Files once after the typed reply finishes": Files draws its preview only while Ask Alpha is not raised over it.
  await hardware("back");
  await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
  await waitForScreen(() => expect(
    [...document.querySelectorAll('[role="dialog"][aria-label="Preview"] ol li')]
      .map((line) => line.lastElementChild?.textContent)
      .join("\n"),
  ).toBe(contents));
  expect(receipts().map(({ evidence }) => evidence.result)).toEqual([undefined, undefined]);

  // spec/app/files/index.md, "A position names a result on screen, counting from one; a request naming a position that is not shown names nothing and leaves no card, and a card keeps the files it showed": a file named without its folder is found first, then the owner's next message offers the one found on one card to move to the Trash, and a declined card leaves it in place.
  await hardware("back");
  await raiseConversation(alpha, runtime, (state) => state.trail.join("/") === "Files" && state.assistant === "Sheet");
  const found = { type: "files_filter", text: "beach.jpg" } as const;
  const findTurn = await send("Delete beach.jpg", found);
  await waitForScreen(() => {
    const listed = document.querySelector('[role="group"][aria-label="Found"]');
    expect(Array.from(listed?.querySelectorAll("button") ?? [], (one) => one.getAttribute("aria-label"))).toEqual(["beach.jpg"]);
    expect(button("Approve")).toBeUndefined();
  });
  await finishTurn(alpha, runtime, findTurn);
  const trashTurn = await send("Yes, delete it", { type: "files_trash", shown: [1] });
  await waitForScreen(() => {
    const cards = [...document.querySelectorAll("button")].filter((one) => one.textContent === "Approve");
    expect([cards.length, document.body.textContent?.includes("Move to Trash"), document.body.textContent?.includes("Download/beach.jpg")]).toEqual([1, true, true]);
  });
  await press("Decline");
  await finishTurn(alpha, runtime, trashTurn);
  await waitForScreen(() => expect(Array.from(document.querySelectorAll("[data-alpha-device-receipt]"), (receipt) => receipt.textContent)).toContain("Declined"));
  expect([receipts().map(({ operation }): unknown => JSON.parse(operation)), { stored: world.files.stored, trash: world.files.trash }])
    .toEqual([[filter, open, found], before]);
}, 300_000);
