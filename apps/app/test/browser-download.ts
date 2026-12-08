import type { ElizaFilesPlugin, SelectionId } from "@elizaos/os-bridges";
import { Effect, ManagedRuntime, Option } from "effect";
import { expect } from "vitest";
import { Documents } from "../src/platform/documents.vibe";
import { Files } from "../src/platform/files.vibe";
import { browserLibrary } from "../src/platform/library.vibe";

type BrowserFileRuntime = ManagedRuntime.ManagedRuntime<Documents | Files, never>;

export function chooseFile(input: HTMLInputElement, file: File): void {
  const items = new DataTransfer();
  items.items.add(file);
  input.files = items.files;
  input.dispatchEvent(new Event("change", { bubbles: true }));
}

export async function pickBrowserFile(file: File, runtime: BrowserFileRuntime) {
  const pending = runtime.runPromise(Effect.flatMap(Documents, (documents) => documents.pick()));
  await expect.poll(() => document.querySelector("body > input[type=file]")).toBeInstanceOf(HTMLInputElement);
  const chooser = document.querySelector<HTMLInputElement>("body > input[type=file]");
  if (!chooser) throw new Error("no browser file chooser");
  chooseFile(chooser, file);
  return Option.getOrThrow(await pending);
}

export async function reviewedDownload(storage: ElizaFilesPlugin, name: string) {
  const path = `Download/${name}`;
  const reviewed = await storage.storageReviewedIdentities({ paths: [path] });
  expect(reviewed.reviewed).toHaveLength(1);
  return async () => {
    const trashed = await storage.storageTrash({ paths: [path], reviewed: reviewed.reviewed });
    expect(trashed.outcomes).toEqual([expect.objectContaining({ path, status: "trashed" }) as unknown]);
    const trash = await storage.storageTrashList();
    const item = trash.items?.find((one) => one.unreadable !== true && one.origin === "Download" && one.name === name);
    if (!item) throw new Error("the imported file did not reach Recently deleted");
    await expect(storage.storageEmptyTrash({ ids: [item.id], confirmed: true })).resolves.toMatchObject({ status: "ready", count: 1 });
  };
}

export async function withBrowserDownload(file: File, inspect: (download: { runtime: BrowserFileRuntime; id: SelectionId }) => Promise<void>) {
  const runtime = ManagedRuntime.make(browserLibrary);
  try {
    const id = await pickBrowserFile(file, runtime);
    const storage = Option.getOrThrow(runtime.runSync(Effect.map(Files, (files) => files.plugin)));
    const remove = await reviewedDownload(storage, file.name);
    try {
      await inspect({ runtime, id });
    } finally {
      await remove();
    }
  } finally {
    await runtime.dispose();
  }
}
