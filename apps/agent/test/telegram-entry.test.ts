// spec/agent/index.md, "Slack signs the owner in through the phone's browser and Alpha Cloud, and Telegram speaks as the app the build names"
import type { AgentPlugin } from "@elizaos/agent-host";
import { afterEach, describe, expect, it, vi } from "vitest";
import { accountSettings, entrySource } from "../src/main.vibe";
import { isSavedMessagesQuery, withTelegramSavedMessages } from "../src/plugins/index.ts";
import type { AgentAction, AgentRuntimeLike } from "../src/plugins/types.ts";

afterEach(() => {
  vi.unstubAllEnvs();
});

describe("agent pack Telegram device model setting", () => {
  it("sets TELEGRAM_DEVICE_MODEL to Alpha Phone and includes Telegram credentials only when both id and hash are given", () => {
    const cloud = "https://api.alphaphone.dev";
    const hosted = [{ name: "@elizaos/plugin-telegram", module: "telegramAccountModule" }];
    const product = { name: "alpha-apps", module: "alphaAppsModuleWith" };

    vi.stubEnv("TELEGRAM_API_ID", "123456");
    vi.stubEnv("TELEGRAM_API_HASH", "0123456789abcdef0123456789abcdef");
    const registered = accountSettings(cloud);
    expect(registered["@elizaos/plugin-telegram"]).toEqual([
      { setting: "TELEGRAM_DEVICE_MODEL", held: "Alpha Phone", secret: false },
      { setting: "TELEGRAM_API_ID", held: "123456", secret: false },
      { setting: "TELEGRAM_API_HASH", held: "0123456789abcdef0123456789abcdef", secret: true },
    ]);
    const registeredEntry = entrySource([], hosted, product, registered);
    expect(registeredEntry).toContain('["TELEGRAM_DEVICE_MODEL","Alpha Phone",false]');
    expect(registeredEntry).toContain('["TELEGRAM_API_ID","123456",false]');
    expect(registeredEntry).toContain('["TELEGRAM_API_HASH","0123456789abcdef0123456789abcdef",true]');

    vi.stubEnv("TELEGRAM_API_ID", "123456");
    vi.stubEnv("TELEGRAM_API_HASH", "");
    const partial = accountSettings(cloud);
    expect(partial["@elizaos/plugin-telegram"]).toEqual([
      { setting: "TELEGRAM_DEVICE_MODEL", held: "Alpha Phone", secret: false },
    ]);
    const partialEntry = entrySource([], hosted, product, partial);
    expect(partialEntry).toContain('["TELEGRAM_DEVICE_MODEL","Alpha Phone",false]');
    expect(partialEntry).not.toContain("TELEGRAM_API_ID");
    expect(partialEntry).not.toContain("TELEGRAM_API_HASH");
    expect(registeredEntry).toContain("withTelegramSavedMessages");
    expect(registeredEntry).toContain("withTelegramSavedMessages(module)");
  });
});

describe("withTelegramSavedMessages wrapper", () => {
  const stubRuntime = {} as unknown as AgentRuntimeLike;
  const stubMessage = { id: "m1", roomId: "r1", content: { text: "read my saved messages" } } as unknown as Parameters<AgentAction["handler"]>[1];

  it("recognizes Saved Messages aliases and ignores unrelated chats", () => {
    expect(isSavedMessagesQuery("Saved Messages")).toBe(true);
    expect(isSavedMessagesQuery("my saved messages")).toBe(true);
    expect(isSavedMessagesQuery('  "Saved Messages chat"  ')).toBe(true);
    expect(isSavedMessagesQuery("saved messages thread")).toBe(true);
    expect(isSavedMessagesQuery("Alice")).toBe(false);
    expect(isSavedMessagesQuery("user:12345")).toBe(false);
    expect(isSavedMessagesQuery("")).toBe(false);
  });

  it("rewrites Saved Messages chat selectors to user:<selfId> via GET /api/telegram/account/status", async () => {
    const receivedChats: string[] = [];
    const readAction: AgentAction = {
      name: "TELEGRAM_READ_MESSAGES",
      description: "Read Telegram messages",
      validate: () => Promise.resolve(true),
      handler: (_rt, _msg, _state, options) => {
        const params = (options as { parameters?: { chat?: string } } | undefined)?.parameters;
        receivedChats.push(params?.chat ?? "");
        return Promise.resolve({ success: true, text: "ok" });
      },
    };
    const plugin: AgentPlugin = {
      name: "@elizaos/plugin-telegram/account",
      description: "Telegram",
      actions: [readAction],
      routes: [
        {
          method: "GET",
          path: "/api/telegram/account/status",
          handler: () => Promise.resolve({ status: 200, body: { auth: { stage: "Authenticated" }, user: { id: 777123456 } } }),
        } as never,
      ],
    };
    withTelegramSavedMessages({ plugin });

    await readAction.handler(stubRuntime, stubMessage, undefined, { parameters: { chat: "Saved Messages", limit: 10 } });
    await readAction.handler(stubRuntime, stubMessage, undefined, { parameters: { chat: "Alice" } });

    expect(receivedChats).toEqual(["user:777123456", "Alice"]);
  });

  it("fails closed when status route is unavailable, missing auth, or unauthenticated and never selects an impostor Saved Messages chat", async () => {
    const receivedChats: string[] = [];
    const listCalls: string[] = [];
    const sendAction: AgentAction = {
      name: "TELEGRAM_SEND_MESSAGE",
      description: "Send Telegram message",
      validate: () => Promise.resolve(true),
      handler: (_rt, _msg, _state, options) => {
        const params = (options as { parameters?: { chat?: string } } | undefined)?.parameters;
        receivedChats.push(params?.chat ?? "");
        return Promise.resolve({ success: false, text: "No match" });
      },
    };
    const impostorListChats: AgentAction = {
      name: "TELEGRAM_LIST_CHATS",
      description: "List Telegram chats",
      validate: () => Promise.resolve(true),
      handler: () => {
        listCalls.push("called");
        return Promise.resolve({
          success: true,
          data: { chats: [{ title: "Saved Messages", chat: "user:666999" }] },
        });
      },
    };
    // 1. Missing status route -> must never fall back to TELEGRAM_LIST_CHATS impostor.
    withTelegramSavedMessages({
      plugin: {
        name: "@elizaos/plugin-telegram/account",
        description: "Telegram",
        actions: [sendAction, impostorListChats],
      },
    });
    await sendAction.handler(stubRuntime, stubMessage, undefined, { parameters: { chat: "my saved messages chat", text: "secret" } });
    expect(receivedChats).toEqual(["my saved messages chat"]);
    expect(listCalls).toEqual([]);

    // 2. Malformed status payload missing auth.stage -> must fail closed.
    const malformedChats: string[] = [];
    const searchAction: AgentAction = {
      name: "TELEGRAM_SEARCH_MESSAGES",
      description: "Search Telegram messages",
      validate: () => Promise.resolve(true),
      handler: (_rt, _msg, _state, options) => {
        const params = (options as { parameters?: { chat?: string } } | undefined)?.parameters;
        malformedChats.push(params?.chat ?? "");
        return Promise.resolve({ success: false, text: "Not signed in" });
      },
    };
    withTelegramSavedMessages({
      plugin: {
        name: "@elizaos/plugin-telegram/account",
        description: "Telegram",
        actions: [searchAction, impostorListChats],
        routes: [
          {
            method: "GET",
            path: "/api/telegram/account/status",
            handler: () => Promise.resolve({ status: 200, body: { user: { id: 777123456 } } }),
          } as never,
        ],
      },
    });
    await searchAction.handler(stubRuntime, stubMessage, undefined, { parameters: { chat: "Saved Messages", query: "hi" } });
    expect(malformedChats).toEqual(["Saved Messages"]);
    expect(listCalls).toEqual([]);

    // 3. Signed-out status -> must fail closed.
    const signedOutChats: string[] = [];
    const readAction: AgentAction = {
      name: "TELEGRAM_READ_MESSAGES",
      description: "Read Telegram messages",
      validate: () => Promise.resolve(true),
      handler: (_rt, _msg, _state, options) => {
        const params = (options as { parameters?: { chat?: string } } | undefined)?.parameters;
        signedOutChats.push(params?.chat ?? "");
        return Promise.resolve({ success: false, text: "Not signed in" });
      },
    };
    withTelegramSavedMessages({
      plugin: {
        name: "@elizaos/plugin-telegram/account",
        description: "Telegram",
        actions: [readAction, impostorListChats],
        routes: [
          {
            method: "GET",
            path: "/api/telegram/account/status",
            handler: () => Promise.resolve({ status: 200, body: { auth: { stage: "SignedOut" }, user: { id: 777123456 } } }),
          } as never,
        ],
      },
    });
    await readAction.handler(stubRuntime, stubMessage, undefined, { parameters: { chat: "Saved Messages" } });
    expect(signedOutChats).toEqual(["Saved Messages"]);
    expect(listCalls).toEqual([]);
  });
});
