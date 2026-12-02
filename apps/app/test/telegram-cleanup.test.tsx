// @vitest-environment happy-dom
import { ChatListMachine, ConversationMachine, type Folder, type TelegramChat, type TelegramMessage } from "@elizaos/plugin-telegram-client";
import { Effect, Layer, ManagedRuntime } from "effect";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { createShelf } from "../src/runtime/index.vibe";
import { TelegramDesk, type TelegramShown } from "../src/telegram/desk.vibe";
import { TelegramScreen } from "../src/telegram/Telegram.tsx";
import { button, choose, closeAll, drawn, fill, only, open, press, shownText, underAct } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(closeAll);

const makeChat = (key: string, title: string, patch: Partial<TelegramChat> = {}): TelegramChat => ({
  chat: key, title, kind: "DirectMessage", unread: 0, mentions: 0, pinned: false, archived: false, muteUntil: 0, canPost: true, readInboxMaxId: 0, ...patch,
});

const makeMessage = (id: number, key: string, text: string, patch: Partial<TelegramMessage> = {}): TelegramMessage => ({
  id, chat: key, date: 1_700_000_000 + id, text, out: false, mentioned: false, reactions: [], fromName: "Alex", ...patch,
});

const chooseRadio = async (trigger: string, item: string) => {
  await drawn(() => button(trigger)?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true })));
  await drawn(() => {
    const found = [...document.querySelectorAll<HTMLElement>("[role=menuitemradio]")].find((one) => one.textContent?.trim() === item);
    if (!found) throw new Error(`no radio item ${item}`);
    found.click();
  });
};

describe('Telegram signed-in UI cleanup (spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "The chats show only while the agent says the account is signed in, and sign-in shows otherwise")', () => {
  it("shows Saved Messages for self-chat, keeps mute inside 3-dot Chat options, scrolls filters with Archived in More, groups consecutive bubbles, and avoids nested main landmarks", async () => {
    const world = { ...scene(), phone: true, now: 1_700_000_100_000 };
    world.telegram.me = { id: 7, firstName: "Nubs" };
    world.telegram.status = {
      configured: true,
      now: world.now,
      user: world.telegram.me,
      auth: { stage: "Authenticated", work: "Idle", ticket: 0, account: 1, credentialRev: 1, floodUntil: 0, resendAt: 0, qrExpiresAt: 0, clock: 0, trouble: "Fine" },
    };
    world.telegram.chats = [
      makeChat("user:7", "Nubs", { lastMessage: makeMessage(10, "user:7", "Remember milk", { out: true, fromName: undefined }) }),
      makeChat("chat:20", "Team", { kind: "GroupChat", lastMessage: makeMessage(22, "chat:20", "Ready to ship", { from: "user:3", fromName: "Sam" }) }),
      makeChat("user:9", "Archived Note", { archived: true, lastMessage: makeMessage(30, "user:9", "Old thread") }),
    ];
    world.telegram.messages.set("user:7", [
      makeMessage(10, "user:7", "Remember milk", { out: true, fromName: undefined }),
    ]);
    world.telegram.messages.set("chat:20", [
      makeMessage(22, "chat:20", "Ready to ship", { from: "user:3", fromName: "Sam" }),
      makeMessage(21, "chat:20", "Second follow-up", { from: "user:2", fromName: "Alex" }),
      makeMessage(20, "chat:20", "First hello", { from: "user:2", fromName: "Alex" }),
    ]);

    const { alpha } = await open(world, only("home", "view:Telegram"));
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
    await vi.waitFor(() => expect(shownText()).toContain("Remember milk"));

    expect(document.querySelectorAll("main").length).toBe(1);
    const listRoot = document.querySelector<HTMLElement>("[data-alpha-telegram-list]");
    expect(listRoot?.className).toContain("in-data-[alpha-launcher]:pt-[max(--spacing(11),var(--alpha-safe-top))]");
    const listMenuBtn = button("Telegram options");
    expect(listMenuBtn?.querySelector("svg.lucide-ellipsis")).not.toBeNull();
    expect(listMenuBtn?.querySelector("svg.lucide-more-vertical")).toBeNull();

    expect(button(/^Saved Messages/)).toBeDefined();
    expect(button(/^Nubs/)).toBeUndefined();

    const tablist = document.querySelector<HTMLElement>('[role="tablist"][aria-label="Chat filters"]');
    expect(tablist).not.toBeNull();
    expect(tablist?.className).toContain("overflow-x-auto");
    expect(tablist?.className).toContain("flex-nowrap");
    const tabs = [...(tablist?.querySelectorAll<HTMLElement>('[role="tab"]') ?? [])];
    expect(tabs.map((one) => one.textContent)).toEqual(["All", "Unread", "Personal", "Groups", "Channels"]);
    for (const tab of tabs) {
      expect(tab.className).toContain("shrink-0");
      expect(tab.className).toContain("whitespace-nowrap");
    }
    expect(document.querySelector('[role="group"][aria-label="Folders"]')).toBeNull();

    await chooseRadio("More filters", "Archived");
    await vi.waitFor(() => expect(shownText()).toContain("Archived Note"));
    expect(button("Archived, more filters")).toBeDefined();
    await press("All");
    await vi.waitFor(() => expect(shownText()).toContain("Remember milk"));

    await fill("Search Telegram", "milk");
    await vi.waitFor(() => expect(document.querySelector('ul[aria-label="Messages"]')?.textContent).toContain("Saved Messages"));
    await fill("Search Telegram", "");
    await vi.waitFor(() => expect(button(/^Saved Messages/)).toBeDefined());

    await press(/^Saved Messages/);
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-conversation]")).not.toBeNull());
    expect(document.querySelectorAll("main").length).toBe(1);
    const convRoot = document.querySelector<HTMLElement>("[data-alpha-telegram-conversation]");
    expect(convRoot?.className).toContain("in-data-[alpha-launcher]:pt-[max(--spacing(11),var(--alpha-safe-top))]");
    expect(document.querySelector('[role="region"][aria-label="Saved Messages"]')).not.toBeNull();
    expect(document.querySelector("h1")?.textContent).toBe("Saved Messages");
    expect(document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message"]')?.placeholder).toBe("Message Saved Messages");

    expect(button("Mute chat")).toBeUndefined();
    expect(button("Unmute chat")).toBeUndefined();
    const chatMenuBtn = button("Chat options");
    expect(chatMenuBtn?.querySelector("svg.lucide-ellipsis")).not.toBeNull();
    await choose("Chat options", "Mute chat");
    await vi.waitFor(() => expect(world.telegram.chats.find((one) => one.chat === "user:7")?.muteUntil ?? 0).toBeGreaterThan(0));
    await choose("Chat options", "Unmute chat");
    await vi.waitFor(() => expect(world.telegram.chats.find((one) => one.chat === "user:7")?.muteUntil).toBe(0));

    await press("Back to chats");
    await vi.waitFor(() => expect(button(/^Team/)).toBeDefined());
    await press(/^Team/);
    await vi.waitFor(() => expect(shownText()).toContain("First hello"));
    const bubbles = [...document.querySelectorAll<HTMLElement>('[role="log"][aria-label="Telegram messages"] article')];
    expect(bubbles).toHaveLength(3);
    expect(bubbles[0]?.textContent).toContain("Alex");
    expect(bubbles[1]?.textContent).not.toContain("Alex");
    expect(bubbles[2]?.textContent).toContain("Sam");
  });

  it("folds custom Telegram folders into the single-row More filters menu with active radio state and toggles back to All", async () => {
    const folders: readonly Folder[] = [{ id: 10, title: "Work" }, { id: 20, title: "Friends" }];
    const selectedEvents: Array<{ readonly tab: string; readonly folderId: number }> = [];
    const baseShown = (tab: TelegramShown["list"]["state"]["selected"]["tab"], folderId: number): TelegramShown => {
      const listState = {
        ...ChatListMachine.initial,
        credentialRev: 1,
        selected: { tab, folderId, query: "" },
        list: { status: "Loaded" as const, ticket: 1 },
        found: 1,
        now: 1_700_000_100_000,
      };
      return {
        status: {
          configured: true,
          now: 1_700_000_100_000,
          user: { id: 7, firstName: "Nubs" },
          auth: { stage: "Authenticated", work: "Idle", ticket: 0, account: 1, credentialRev: 1, floodUntil: 0, resendAt: 0, qrExpiresAt: 0, clock: 0, trouble: "Fine" },
        },
        absent: false,
        asking: false,
        list: {
          state: listState,
          chats: [makeChat("user:2", "Alex")],
          folders,
          attention: ChatListMachine.attention(listState),
        },
        conversation: {
          state: { ...ConversationMachine.initial, signedIn: true },
          messages: [],
          told: undefined,
        },
        proposal: undefined,
        decided: undefined,
        found: undefined,
        person: undefined,
        missing: false,
      };
    };
    const shelf = createShelf<TelegramShown>(baseShown("AllChats", 0));
    const desk: TelegramDesk.Shape = {
      shown: shelf,
      listCan: () => true,
      list: (event) => Effect.sync(() => {
        if (event.type === "chooseFilter") {
          selectedEvents.push({ tab: event.tab, folderId: event.folderId });
          shelf.set(baseShown(event.tab, event.folderId));
        }
      }),
      chatCan: () => true,
      chat: () => Effect.void,
      step: () => Effect.void,
      signOut: () => Effect.void,
      searchMessages: () => Effect.void,
      findPerson: () => Effect.void,
      approve: () => Effect.void,
      decline: () => Effect.void,
      look: () => Effect.void,
    };
    const runtime = ManagedRuntime.make(Layer.succeed(TelegramDesk, desk));
    const host = document.body.appendChild(document.createElement("div"));
    const root = createRoot(host);
    try {
      await drawn(() => root.render(<TelegramScreen runtime={runtime} />));
      expect(document.querySelector('[role="group"][aria-label="Folders"]')).toBeNull();

      await chooseRadio("More filters", "Work");
      expect(selectedEvents).toEqual([{ tab: "FolderChats", folderId: 10 }]);
      const activeMore = button("Work, more filters");
      expect(activeMore).toBeDefined();
      expect(activeMore?.className).toContain("bg-foreground");

      await drawn(() => activeMore?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true })));
      const workItem = [...document.querySelectorAll<HTMLElement>("[role=menuitemradio]")].find((one) => one.textContent?.trim() === "Work");
      expect(workItem?.getAttribute("aria-checked")).toBe("true");
      await drawn(() => workItem?.click());
      expect(selectedEvents.at(-1)).toEqual({ tab: "AllChats", folderId: 0 });
      expect(button("More filters")).toBeDefined();
    } finally {
      await drawn(() => root.unmount());
      host.remove();
      await runtime.dispose();
    }
  });
});
