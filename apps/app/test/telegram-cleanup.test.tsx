// @vitest-environment happy-dom
import { ChatListMachine, ConversationMachine, type Folder, type TelegramChat, type TelegramMessage } from "@elizaos/plugin-telegram-client";
import { Effect, Layer, ManagedRuntime } from "effect";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { createShelf } from "../src/runtime/index.vibe";
import { TelegramDesk, type TelegramMedia, type TelegramPhotos, type TelegramShown } from "../src/telegram/desk.vibe";
import { TelegramScreen } from "../src/telegram/Telegram.tsx";
import { button, choose, closeAll, drawn, fill, later, only, open, press, shownText, underAct } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(closeAll);

const makeChat = (key: string, title: string, patch: Partial<TelegramChat> = {}): TelegramChat => ({
  chat: key, title, kind: "DirectMessage", unread: 0, mentions: 0, pinned: false, archived: false, muteUntil: 0, canPost: true, readInboxMaxId: 0, ...patch,
});

const makeMessage = (id: number, key: string, text: string, patch: Partial<TelegramMessage> = {}): TelegramMessage => ({
  id, chat: key, date: 1_700_000_000 + id, text, out: false, mentioned: false, reactions: [], fromName: "Alex", ...patch,
});

describe('Telegram signed-in UI cleanup (spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "The chats show only while the agent says the account is signed in, and sign-in shows otherwise")', () => {
  it("shows Saved Messages for self-chat, keeps mute inside Chat options, surfaces Archived inline in the single filter strip, uses clean Message placeholder, groups consecutive bubbles, and avoids nested main landmarks", async () => {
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

    expect(button(/^Saved Messages/)).toBeDefined();
    expect(button(/^Nubs/)).toBeUndefined();
    expect(shownText()).toContain("Sam: Ready to ship");

    const tablist = document.querySelector<HTMLElement>('[role="tablist"][aria-label="Chat filters"]');
    expect(tablist).not.toBeNull();
    const tabs = [...(tablist?.querySelectorAll<HTMLElement>('[role="tab"]') ?? [])];
    expect(tabs.map((one) => one.textContent)).toEqual(["All", "Unread", "Personal", "Groups", "Channels", "Archived"]);
    expect(document.querySelector('[role="group"][aria-label="Folders"]')).toBeNull();

    await press("Archived");
    await vi.waitFor(() => expect(shownText()).toContain("Archived Note"));
    await press("All");
    await vi.waitFor(() => expect(shownText()).toContain("Remember milk"));

    // spec/app/telegram/index.md, "A search goes to the agent once typing pauses, and clearing it shows the chats at once"
    await fill("Search Telegram", "milk");
    await later(alpha, 300);
    await vi.waitFor(() => expect(document.querySelector('ul[aria-label="Messages"]')?.textContent).toContain("Saved Messages"));
    await fill("Search Telegram", "");
    await vi.waitFor(() => expect(button(/^Saved Messages/)).toBeDefined());

    await press(/^Saved Messages/);
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-conversation]")).not.toBeNull());
    expect(document.querySelectorAll("main").length).toBe(1);
    expect(document.querySelector('[role="region"][aria-label="Saved Messages"]')).not.toBeNull();
    expect(document.querySelector("h1")?.textContent).toBe("Saved Messages");
    expect(document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message"]')?.placeholder).toBe("Message");
    expect(document.documentElement.hasAttribute("data-alpha-covers-dock")).toBe(true);

    expect(button("Mute chat")).toBeUndefined();
    expect(button("Unmute chat")).toBeUndefined();
    await choose("Chat options", "Mute chat");
    await vi.waitFor(() => expect(world.telegram.chats.find((one) => one.chat === "user:7")?.muteUntil ?? 0).toBeGreaterThan(0));
    await choose("Chat options", "Unmute chat");
    await vi.waitFor(() => expect(world.telegram.chats.find((one) => one.chat === "user:7")?.muteUntil).toBe(0));

    await press("Back to chats");
    await vi.waitFor(() => expect(button(/^Team/)).toBeDefined());
    await press(/^Team/);
    await vi.waitFor(() => expect(shownText()).toContain("First hello"));
    const bubbles = [...document.querySelectorAll<HTMLElement>('[role="log"][aria-label="Telegram messages"] article [data-alpha-bubble]')];
    expect(bubbles).toHaveLength(3);
    expect(bubbles[0]?.textContent).toContain("Alex");
    expect(bubbles[1]?.textContent).not.toContain("Alex");
    expect(bubbles[2]?.textContent).toContain("Sam");
  });

  it("surfaces custom Telegram folders inline in the single-row Chat filters strip and toggles back to All", async () => {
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
        unreachable: false,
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
        chatFound: undefined,
        chatSearching: false,
        destinations: [],
        destinationsReading: false,
        person: undefined,
        missing: false,
        profile: undefined,
        profileLoading: false,
        profileError: undefined,
        meAbout: undefined,
        pinnedByChat: {},
        openedFrom: undefined,
        botCommands: [],
      };
    };
    const shelf = createShelf<TelegramShown>(baseShown("AllChats", 0));
    const desk: TelegramDesk.Shape = {
      shown: shelf,
      photos: createShelf<TelegramPhotos>(new Map()),
      media: createShelf<TelegramMedia>(new Map()),
      readPhotos: () => Effect.void,
      readMedia: () => Effect.void,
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
      search: () => Effect.void,
      searchChat: () => Effect.void,
      clearChatSearch: () => Effect.void,
      retireSearch: () => Effect.void,
      findDestinations: () => Effect.void,
      findPerson: () => Effect.void,
      loadProfile: () => Effect.void,
      clearProfile: () => Effect.void,
      updateMeProfile: () => Effect.succeed({ ok: false as const, message: "stub" }),
      forward: () => Effect.succeed({ outcome: "not-delivered" as const, messages: [] }),
      pin: (input) => Effect.succeed({ outcome: "not-delivered" as const, chat: input.chat, message: input.message, pinned: false }),
      sendMedia: () => Effect.succeed({ outcome: "not-delivered" as const }),
      loadBotCommands: () => Effect.void,
      botCallback: () => Effect.succeed({ ok: false as const, message: "stub" }),
      requestWebApp: () => Effect.succeed({ ok: false as const, message: "stub" }),
      approve: () => Effect.void,
      decline: () => Effect.succeed(true),
      look: () => Effect.void,
    };
    const runtime = ManagedRuntime.make(Layer.succeed(TelegramDesk, desk));
    const host = document.body.appendChild(document.createElement("div"));
    const root = createRoot(host);
    try {
      await drawn(() => root.render(<TelegramScreen runtime={runtime} />));
      expect(document.querySelector('[role="group"][aria-label="Folders"]')).toBeNull();
      const tablist = document.querySelector<HTMLElement>('[role="tablist"][aria-label="Chat filters"]');
      const tabs = [...(tablist?.querySelectorAll<HTMLElement>('[role="tab"]') ?? [])];
      expect(tabs.map((one) => one.textContent)).toEqual(["All", "Unread", "Personal", "Groups", "Channels", "Work", "Friends", "Archived"]);

      await press("Work");
      expect(selectedEvents).toEqual([{ tab: "FolderChats", folderId: 10 }]);
      expect(button("Work")?.getAttribute("aria-selected")).toBe("true");

      await press("Work");
      expect(selectedEvents.at(-1)).toEqual({ tab: "AllChats", folderId: 0 });
      expect(button("All")?.getAttribute("aria-selected")).toBe("true");
    } finally {
      await drawn(() => root.unmount());
      host.remove();
      await runtime.dispose();
    }
  });
});
