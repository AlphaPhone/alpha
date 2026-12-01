// @vitest-environment happy-dom
import type { TelegramChat, TelegramMessage } from "@elizaos/plugin-telegram-client";
import { Effect } from "effect";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { waiting } from "../src/home/waiting.vibe";
import { MessagingBridge } from "../src/messaging/bridge.vibe";
import { TelegramDesk } from "../src/telegram/desk.vibe";
import { choose, closeAll, drawn, fill, only, open, press, pressOnTop, shownText, underAct } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(closeAll);

const chat = (key: string, title: string, patch: Partial<TelegramChat> = {}): TelegramChat => ({
  chat: key, title, kind: "DirectMessage", unread: 0, mentions: 0, pinned: false, archived: false, muteUntil: 0, canPost: true, readInboxMaxId: 0, ...patch,
});
const message = (id: number, key: string, text: string, patch: Partial<TelegramMessage> = {}): TelegramMessage => ({
  id, chat: key, date: 1_700_000_000 + id, text, out: false, mentioned: false, reactions: [], fromName: "Alex", ...patch,
});

describe('Telegram (spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "Story: Sign in to Telegram again now that my agent holds it")', () => {
  it("erases the phone's own session, signs in through the agent with a code and a password, reads, writes, decides the agent's proposal and signs out", async () => {
    const world = { ...scene(), phone: true, now: 1_700_000_100_000 };
    world.secrets.set("messaging-sessions:telegram:v2", JSON.stringify("an old session"));
    world.telegram.password = "hunter2";
    world.telegram.served = false;
    world.telegram.chats = [chat("user:2", "Alex", { unread: 2, lastMessage: message(2, "user:2", "Dinner at 7?") }), chat("channel:9", "News", { kind: "BroadcastChannel", canPost: false })];
    world.telegram.messages.set("user:2", [message(2, "user:2", "Dinner at 7?"), message(1, "user:2", "Hi!")]);
    world.telegram.people.push({ id: 5, firstName: "Sam", username: "sam" });
    const { alpha } = await open(world, only("home", "view:Telegram"));
    const desk = <A,>(work: (one: TelegramDesk.Shape) => Effect.Effect<A>) => drawn(() => alpha.runtime.runPromise(Effect.flatMap(TelegramDesk, work)));
    // spec/app/telegram/index.md, "The phone erases the Telegram session it kept itself, and Telegram asks the owner to sign in through the agent"
    await vi.waitFor(() => expect(world.secrets.has("messaging-sessions:telegram:v2")).toBe(false));

    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
    // spec/app/telegram/index.md, "Telegram says it is not on the phone while the agent answers that it has no Telegram, instead of waiting for a sign-in"
    await vi.waitFor(() => expect(shownText()).toContain("Telegram isn’t on this phone yet"));
    world.telegram.served = true;
    await desk((one) => one.look());
    await vi.waitFor(() => expect(shownText()).toContain("Sign in to Telegram"));
    // spec/app/telegram/index.md, "The chats show only while the agent says the account is signed in, and sign-in shows otherwise"
    await fill("Phone number", "+15550101234");
    await press("Send code");
    await vi.waitFor(() => expect(shownText()).toContain("Enter the code"));
    await fill("Code", "12345");
    await press("Verify");
    await vi.waitFor(() => expect(shownText()).toContain("Two-step password"));
    await fill("Password", "hunter2");
    await press("Unlock");
    await vi.waitFor(() => expect(shownText()).toContain("Dinner at 7?"));
    // spec/app/home/cards.md, "The Telegram and Slack cards show unread and mention counts with up to two preview rows, marked not up to date when stale, and are not drawn when disconnected or with nothing unread"
    const card = () => alpha.runtime.runSync(Effect.map(MessagingBridge, (bridge) => bridge.snapshot().cards.Telegram));
    await vi.waitFor(() => expect(card()).toEqual({ connected: true, unread: 2, mentions: 0, rows: [{ title: "Alex", detail: "Dinner at 7?" }], current: true }));
    expect(waiting.snapshot().get("Telegram")).toBe("2 unread");

    await press(/^Alex/);
    await vi.waitFor(() => expect(shownText()).toContain("Hi!"));
    expect(world.telegram.read).toEqual(["user:2@2"]);
    await fill("Message", "See you there");
    await press("Send");
    await vi.waitFor(() => expect(world.telegram.sent.map((one) => [one.chat, one.text])).toEqual([["user:2", "See you there"]]));
    await vi.waitFor(() => expect(shownText()).toContain("See you there"));

    // spec/app/telegram/index.md, "The open chat is read again when its row in the list names a newer message than the chat shows"
    const arrived = message(3, "user:2", "Great!");
    world.telegram.messages.set("user:2", [arrived, ...(world.telegram.messages.get("user:2") ?? [])]);
    world.telegram.chats = world.telegram.chats.map((one) => one.chat === "user:2" ? { ...one, lastMessage: { ...arrived, id: 2000 } } : one);
    await desk((one) => one.look());
    await vi.waitFor(() => expect(shownText()).toContain("Great!"));

    await press("Back to chats");
    world.telegram.proposal = { id: 1, chat: "user:2", title: "Alex", text: "Running late", revision: 1 };
    await desk((one) => one.look());
    await vi.waitFor(() => expect(shownText()).toContain("Running late"));
    await press("Send");
    await vi.waitFor(() => expect(world.telegram.sent.at(-1)).toEqual({ chat: "user:2", text: "Running late", key: "proposal:1:1" }));

    await choose("Telegram options", "Sign out");
    await pressOnTop("Sign out");
    await vi.waitFor(() => expect(shownText()).toContain("Sign in to Telegram"));
    expect(world.telegram.status.auth.stage).toBe("SignedOut");
  });

  it('clears the native top safe area and collapses composer dock padding under a keyboard or thin app shell (spec/app/telegram/index.md, "Story: Use my Telegram account on my phone")', async () => {
    const world = { ...scene(), phone: true, now: 1_700_000_100_000 };
    world.telegram.status = {
      configured: true,
      now: world.now,
      user: world.telegram.me,
      auth: { ...world.telegram.status.auth, stage: "Authenticated", account: 1, credentialRev: 1 },
    };
    world.telegram.chats = [chat("user:2", "Alex", { lastMessage: message(1, "user:2", "Hi!") })];
    world.telegram.messages.set("user:2", [message(1, "user:2", "Hi!")]);
    const { alpha } = await open(world, only("home", "view:Telegram"));
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
    await vi.waitFor(() => expect(shownText()).toContain("Hi!"));
    await press(/^Alex/);
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-conversation]")).not.toBeNull());

    const conversation = document.querySelector("[data-alpha-telegram-conversation]");
    expect(conversation?.className).toContain("pt-[var(--alpha-safe-top)]");
    expect(conversation?.className).not.toContain("pt-[env(safe-area-inset-top)]");

    const composerClasses = document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message']")?.parentElement?.parentElement?.className ?? "";
    expect(composerClasses).not.toContain("pb-24");
    expect(composerClasses).toContain("--alpha-safe-bottom");
    expect(composerClasses.split(/\s+/)).toEqual(expect.arrayContaining([
      "in-data-[alpha-covered]:pb-2",
      "in-data-[alpha-native-keyboard=true]:pb-2",
      "in-data-[alpha-surface=app]:pb-2",
    ]));
  });
});
