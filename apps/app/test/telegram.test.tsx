// @vitest-environment happy-dom
import { telegramMediaMaxBytes, type TelegramChat, type TelegramMediaData, type TelegramMessage } from "@elizaos/plugin-telegram-client";
import { Effect } from "effect";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { mounts } from "../src/areas.ts";
import assistant from "../src/assistant/index.tsx";
import { screenAction, screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import { waiting } from "../src/home/waiting.vibe";
import { MessagingBridge } from "../src/messaging/bridge.vibe";
import { type TimelineRuntime, useChatScroll } from "../src/messaging/timeline.tsx";
import { mountsFor } from "../src/surface.ts";
import { TelegramDesk, telegramSession } from "../src/telegram/desk.vibe";
import { button, choose, closeAll, drawn, fill, goHome, hardware, later, only, open, openOver, pick, press, pressOnTop, seen, shownText, underAct, until } from "./alpha.tsx";
import { signInTelegram, tapNotice } from "./fakes/messaging.ts";
import { scene, services } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

underAct();
afterEach(closeAll);

const chat = (key: string, title: string, patch: Partial<TelegramChat> = {}): TelegramChat => ({
  chat: key, title, kind: "DirectMessage", unread: 0, mentions: 0, pinned: false, archived: false, muteUntil: 0, canPost: true, readInboxMaxId: 0, ...patch,
});
/** The sign-in step's own Back, not the header's. */
const stepBack = () => drawn(() => {
  const found = document.querySelector<HTMLButtonElement>('section button[aria-label="Back"]');
  if (!found) throw new Error("no Back on the sign-in step");
  found.click();
});
const message = (id: number, key: string, text: string, patch: Partial<TelegramMessage> = {}): TelegramMessage => ({
  id, chat: key, date: 1_700_000_000 + id, text, out: false, mentioned: false, reactions: [], fromName: "Alex", ...patch,
});
const signedInWorld = (now: number) => {
  const world = { ...scene(), phone: true, now };
  signInTelegram(world.telegram);
  return world;
};

async function enterTelegram(alpha: Awaited<ReturnType<typeof open>>["alpha"]) {
  await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
  await until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === "Telegram");
}

const openTelegramView = async (world: ReturnType<typeof signedInWorld>, visible: string) => {
  const opened = await open(world, only("home", "view:Telegram"));
  await enterTelegram(opened.alpha);
  await vi.waitFor(() => expect(shownText()).toContain(visible));
  return opened;
};

describe('Telegram (spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "Story: Sign in to Telegram through my agent"; spec/app/telegram/index.md, "Story: Open Telegram from its notice")', () => {
  it("erases the phone's own session, signs in through the agent with a code and a password, reads, writes, decides the agent's proposal, opens what a notice is about and signs out", async () => {
    const world = { ...scene(), phone: true, now: 1_700_000_100_000 };
    world.secrets.set("messaging-sessions:telegram:v2", JSON.stringify("a stored session"));
    world.telegram.password = "hunter2";
    world.telegram.served = false;
    world.telegram.chats = [chat("user:2", "Alex", { username: "alex_dev", unread: 2, lastMessage: message(2, "user:2", "Dinner at 7?") }), chat("channel:9", "News", { kind: "BroadcastChannel", canPost: false })];
    world.telegram.messages.set("user:2", [message(2, "user:2", "Dinner at 7?", { replyTo: 1 }), message(1, "user:2", "Hi!")]);
    world.telegram.people.push({ id: 5, firstName: "Sam", username: "sam" });
    const { alpha } = await open(world, only("home", "view:Telegram"));
    const desk = <A,>(work: (one: TelegramDesk.Shape) => Effect.Effect<A>) => drawn(() => alpha.runtime.runPromise(Effect.flatMap(TelegramDesk, work)));
    // spec/app/telegram/index.md, "The phone clears device-stored Telegram sign-in slots, and Telegram asks the owner to sign in through the agent"
    await vi.waitFor(() => expect(world.secrets.has("messaging-sessions:telegram:v2")).toBe(false));

    await enterTelegram(alpha);
    // spec/app/telegram/index.md, "Telegram says it is not on the phone while the agent answers that it has no Telegram, instead of waiting for a sign-in"
    await vi.waitFor(() => expect(shownText()).toContain("Telegram isn’t on this phone yet"));
    world.telegram.served = true;
    await desk((one) => one.look());
    await vi.waitFor(() => expect(shownText()).toContain("Sign in to Telegram"));
    // spec/app/telegram/index.md, "The chats show only while the agent says the account is signed in, and sign-in shows otherwise"
    await fill("Phone number", "+15550101234");
    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    expect(screenShown("telegram", 1, false, true, false)).toBeUndefined();
    await press("Send code");
    await vi.waitFor(() => expect(shownText()).toContain("Enter the code"));
    await fill("Code", "12345");
    await press("Verify");
    await vi.waitFor(() => expect(shownText()).toContain("Two-step password"));
    await fill("Password", "hunter2");
    await press("Unlock");
    await vi.waitFor(() => expect(shownText()).toContain("Dinner at 7?"));
    const offered = screenShown("telegram", 2, false, true, false)?.description;
    expect(offered?.controls.map((control) => control.label)).toEqual(expect.arrayContaining(["New chat", "Search Telegram"]));
    expect(JSON.stringify(offered)).not.toMatch(/Dinner at 7|Alex|alex_dev/);
    // spec/app/home/cards.md, "Telegram, Slack and Signal show unread counts and up to two previews only for connected accounts with unread rows, and label stale data"
    const card = () => alpha.runtime.runSync(Effect.map(MessagingBridge, (bridge) => bridge.snapshot().cards.Telegram));
    await vi.waitFor(() => expect(card()).toEqual({ connected: true, unread: 2, mentions: 0, rows: [{ title: "Alex", detail: "Dinner at 7?" }], current: true }));
    expect(waiting.snapshot().get("Telegram")).toBe("2 unread");

    // spec/app/telegram/index.md, "A search goes to the agent once typing pauses, and clearing it shows the chats at once"
    await fill("Search Telegram", "Din");
    await fill("Search Telegram", "Dinner");
    await later(alpha, 200);
    expect(world.telegram.searched).toEqual([]);
    await later(alpha, 300);
    await vi.waitFor(() => expect(document.querySelector('[aria-label="Messages"]')?.textContent).toContain("Dinner at 7?"));
    expect(world.telegram.searched).toEqual(["dinner"]);
    await fill("Search Telegram", "");
    await vi.waitFor(() => expect(document.querySelector('[aria-label="Messages"]')).toBeNull());
    expect(world.telegram.searched).toEqual(["dinner"]);

    await press(/^Alex/);
    await vi.waitFor(() => expect(shownText()).toContain("Hi!"));
    expect(shownText()).toContain("@alex_dev");
    expect(document.querySelectorAll("main").length).toBeLessThanOrEqual(1);
    expect(world.telegram.read).toEqual(["user:2@2"]);

    await press(/Hi!/);
    await vi.waitFor(() => expect(document.querySelector('[data-message-id="1"]')?.getAttribute("data-highlighted")).toBe("true"));
    expect(document.activeElement).toBe(document.querySelector('[data-message-id="1"]'));
    expect(document.querySelector('[data-alpha-telegram-conversation] [role="status"]')?.textContent).toBe("Jumped to message from Alex");
    await later(alpha, 1900);
    expect(document.querySelector('[data-message-id="1"]')?.getAttribute("data-highlighted")).toBeNull();

    const telegramScroller = document.querySelector<HTMLElement>('[role="region"][aria-label="Alex"]');
    expect(telegramScroller).not.toBeNull();
    if (telegramScroller) {
      Object.defineProperty(telegramScroller, "scrollHeight", { configurable: true, value: 1000 });
      Object.defineProperty(telegramScroller, "clientHeight", { configurable: true, value: 400 });
      telegramScroller.scrollTop = 0;
      await drawn(() => telegramScroller.dispatchEvent(new Event("scroll")));
      expect(telegramScroller.getAttribute("data-away-from-bottom")).toBe("true");
      await press("Jump to latest");
      await later(alpha, 150);
      await vi.waitFor(() => expect(telegramScroller.scrollTop).toBe(1000));
      expect(telegramScroller.getAttribute("data-away-from-bottom")).toBeNull();
      expect(document.activeElement).toBe(telegramScroller);
    }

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

    // spec/app/telegram/index.md, "A Telegram notice opens its chat while the account is signed in and the list holds the chat; any other opens the chats, above which the agent's proposal waits"
    await goHome(alpha);
    world.settings.textAsk = { ticket: 1, canReturn: true, returned: [] };
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "admit", image: true, contacts: false, localComms: false }))));
    await drawn(() => window.dispatchEvent(new CustomEvent("alpha-text-ask")));
    await until(alpha, alpha.runtime, Shell, (state) => state.textAsk.tag === "TextAskVisit");
    await drawn(() => tapNotice(world.noticeTaps, "alphaphone://telegram/chats/channel:9"));
    await drawn(() => tapNotice(world.noticeTaps, "alphaphone://telegram/chats/user:2"));
    expect(world.noticeTaps.pending?.link).toBe("alphaphone://telegram/chats/user:2");
    await hardware("back");
    await until(alpha, alpha.runtime, Shell, (state) => state.textAsk.tag === "NoTextAsk" && state.trail.at(-1) === "Telegram");
    await vi.waitFor(() => expect({ chat: shownText().includes("Hi!"), waiting: world.noticeTaps.pending }).toEqual({ chat: true, waiting: undefined }));
    world.telegram.proposal = { id: 2, chat: "user:2", title: "Alex", text: "Leaving now", revision: 1 };
    await goHome(alpha);
    tapNotice(world.noticeTaps, "alphaphone://telegram/proposals/2");
    await vi.waitFor(() => expect({ proposal: shownText().includes("Leaving now"), chat: shownText().includes("Hi!"), waiting: world.noticeTaps.pending }).toEqual({ proposal: true, chat: false, waiting: undefined }));
    await press("Decline");
    await vi.waitFor(() => expect(world.telegram.proposal).toBeUndefined());

    await choose("Telegram options", "Sign out");
    await vi.waitFor(() => expect(button("Sign out")).toBeDefined());
    const account = alpha.runtime.runSync(TelegramDesk);
    const oldSignOut = account.signOut(telegramSession(account.shown.get().status));
    world.telegram.me = { id: 8, firstName: "Second owner" };
    signInTelegram(world.telegram);
    await desk((one) => one.look());
    await vi.waitFor(() => expect(button("Sign out")).toBeUndefined());
    await drawn(() => alpha.runtime.runPromise(oldSignOut));
    expect(world.telegram.status.auth.stage).toBe("Authenticated");

    await choose("Telegram options", "Sign out");
    await pressOnTop("Sign out");
    await vi.waitFor(() => expect(shownText()).toContain("Sign in to Telegram"));
    expect(world.telegram.status.auth.stage).toBe("SignedOut");
  });

  it("uses the right country code and lets the owner retry when a QR code expires", async () => {
    const world = { ...scene(), phone: true, now: 1_700_000_200_000 };
    const { alpha } = await open(world, only("home", "view:Telegram"));
    await enterTelegram(alpha);
    await vi.waitFor(() => expect(shownText()).toContain("Sign in to Telegram"));
    expect(button("Send code")?.disabled).toBe(true);
    for (const typed of ["---", "+"]) {
      await fill("Phone number", typed);
      expect(button("Send code")?.disabled).toBe(true);
    }

    const sent = async (typed: string, phone: string) => {
      await fill("Phone number", typed);
      await press("Send code");
      await vi.waitFor(() => expect(shownText()).toContain(`Sent to ${phone}`));
      await stepBack();
      await vi.waitFor(() => expect(shownText()).toContain("Sign in to Telegram"));
    };
    await sent("(555) 010-1234", "+15550101234");
    await pick(document.querySelector<HTMLElement>("#telegram-country-code"), /United Kingdom/);
    await sent("07911 123456", "+447911123456");
    await fill("Phone number", "+49 30 123456");
    expect(document.querySelector("#telegram-country-code")?.textContent).toContain("DE +49");
    await sent("+49 30 123456", "+4930123456");

    const qrImage = () => document.querySelector('[role="img"][aria-label="Telegram sign-in QR code"]');
    const qrProgress = () => document.querySelector('[role="status"][aria-label="Getting a sign-in code"]');
    const reply = Promise.withResolvers<typeof world.telegram.status>();
    world.telegram.qrReply = reply.promise;
    try {
      await press("Sign in with QR");
      await vi.waitFor(() => expect(world.telegram.status.auth.work).toBe("PollingQr"));
      await drawn(() => alpha.runtime.runPromise(Effect.flatMap(TelegramDesk, (desk) => desk.look())));
      expect(qrProgress()).not.toBeNull();
      expect(button("New code")?.disabled).toBe(true);
    } finally {
      const pending = world.telegram.status;
      delete world.telegram.qrReply;
      await drawn(() => reply.resolve({ ...pending, auth: { ...pending.auth, work: "Idle", trouble: "ExpiredCode" } }));
    }

    await vi.waitFor(() => expect(button("New code")?.disabled).toBe(false));
    expect(qrProgress()).toBeNull();
    await press("New code");
    await vi.waitFor(() => expect(qrImage()).not.toBeNull());
    expect(button("New code")).toBeUndefined();
  });

  it("protects new chat edits and clears the draft on dismissal or account change", async () => {
    const world = signedInWorld(1_700_000_300_000);
    world.telegram.chats = [chat("user:2", "Alex", { archived: true })];
    const { agent } = services(world);
    const lookups: string[] = [];
    const { alpha } = await openOver(fakeWorld(world, { agent: (request) => {
      const url = new URL(request.url);
      if (url.pathname === "/api/telegram/account/resolve") lookups.push(url.searchParams.get("name") ?? "");
      return agent(request);
    } }), only("home", "assistant", "view:Telegram"), world);
    const person = () => document.querySelector<HTMLInputElement>("#telegram-person");
    await enterTelegram(alpha);
    await vi.waitFor(() => expect(shownText()).toContain("No chats"));
    await press("Archived");
    await vi.waitFor(() => expect(shownText()).toContain("Alex"));
    const list = document.querySelector("[data-alpha-telegram-list]");

    await choose("Telegram options", "New chat");
    await vi.waitFor(() => expect(person()).not.toBeNull());
    await fill("Username or phone number", "@abandoned");
    expect(person()?.value).toBe("@abandoned");
    const offered = screenShown("telegram", 3, false, true, false);
    const sheet = offered?.description;
    expect(sheet?.controls.map((control) => control.label)).toEqual(expect.arrayContaining(["Close new chat", "Username or phone number"]));
    expect(JSON.stringify(sheet)).not.toMatch(/@abandoned|"Open"/);
    const finderActions = (shown: typeof offered) => [
      screenRunNow({ type: "screen_fill", label: "Username or phone number", value: "@sample" }, false, screenVisit(shown, "Fill Username or phone number with @sample")),
      screenRunNow({ type: "screen_press", label: "Close new chat" }, false, screenVisit(shown, "Press Close new chat")),
    ];
    expect(finderActions(offered)).toEqual(["ControlRunsNow", "ControlRunsNow"]);
    await fill("Username or phone number", "@newer");
    expect(finderActions(offered)).toEqual(["ControlNotRun", "ControlNotRun"]);
    expect(finderActions(screenShown("telegram", 3, false, true, false))).toEqual(["ControlRunsNow", "ControlRunsNow"]);

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    const asking = assistant.runtime(alpha);
    await until(alpha, asking, Conversation, ({ context, observing }) => observing && context.showing.tag === "App" && context.showing.view === "Telegram");
    const readConversation = Conversation.use((machine) => machine.get());
    const fillPerson = async (value: string, interrupt?: () => Promise<void>) => {
      const { context, observing } = await asking.runPromise(readConversation);
      const label = "Username or phone number";
      const words = `Fill ${label} with ${value}`;
      const visit = screenVisit(screenShown("telegram", context.revision, context.sensitive, observing, false, words), words);
      const perform = () => asking.runPromise(screenAction({ type: "screen_fill", label, value }, () => Promise.resolve(true), false, visit));
      let receipt: ReturnType<typeof perform> | undefined;
      await drawn(() => { receipt = perform(); });
      await vi.waitFor(() => expect(person()?.value).toBe(value));
      await interrupt?.();
      await later(alpha, 150);
      return receipt;
    };
    expect(await fillPerson("@sample")).toEqual({ kind: "applied" });
    expect(await fillPerson("@corrected", async () => {
      await fill("Username or phone number", "@owner");
      await fill("Username or phone number", "@corrected");
    })).toBeUndefined();
    expect(person()?.value).toBe("@corrected");
    expect(JSON.stringify(screenShown("telegram", 3, false, true, false)?.description)).not.toMatch(/@sample|@owner|@corrected|"Open"/);
    expect(lookups).toEqual([]);

    await pressOnTop("Close new chat");
    await vi.waitFor(() => {
      expect(person()).toBeNull();
      expect(screenShown("telegram", 4, false, true, false)?.description.tab).toBe("Archived");
    });
    expect(list?.isConnected).toBe(true);
    expect(shownText()).toContain("Alex");

    await choose("Telegram options", "New chat");
    await vi.waitFor(() => expect(person()?.value).toBe(""));
    await fill("Username or phone number", "@first_contact");
    const desk = alpha.runtime.runSync(TelegramDesk);
    const refresh = () => drawn(() => alpha.runtime.runPromise(desk.look()));
    await refresh();
    expect(person()?.value).toBe("@first_contact");
    const oldOpen = desk.findPerson("@first_contact", telegramSession(desk.shown.get().status));
    world.telegram.me = { id: 8, firstName: "Second owner" };
    signInTelegram(world.telegram);
    await refresh();
    await vi.waitFor(() => expect(person()).toBeNull());
    await drawn(() => alpha.runtime.runPromise(oldOpen));
    expect(lookups).toEqual([]);

    world.telegram.people.push({ id: 9, firstName: "Rae", username: "second_contact" });
    await press("New chat");
    await vi.waitFor(() => expect(person()?.value).toBe(""));
    await fill("Username or phone number", "second_contact");
    await pressOnTop("Open");
    await vi.waitFor(() => expect(desk.shown.get().conversation.state.chat).toBe("user:9"));
    expect(lookups).toEqual(["second_contact"]);
    expect(world.telegram.sent).toEqual([]);
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("shows waiting proposals inside an open conversation and approves or declines them in place", async () => {
    const world = signedInWorld(1_700_000_400_000);
    world.telegram.chats = [chat("user:2", "Alex", { username: "alex_dev", lastMessage: message(1, "user:2", "Hi!") })];
    world.telegram.messages.set("user:2", [message(1, "user:2", "Hi!")]);
    const { alpha } = await open(world, only("home", "view:Telegram"));
    const desk = <A,>(work: (one: TelegramDesk.Shape) => Effect.Effect<A>) => drawn(() => alpha.runtime.runPromise(Effect.flatMap(TelegramDesk, work)));
    await enterTelegram(alpha);
    await vi.waitFor(() => expect(shownText()).toContain("Alex"));

    await press(/Alex/);
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-conversation]")).not.toBeNull());
    await vi.waitFor(() => expect(shownText()).toContain("Hi!"));

    world.telegram.proposal = { id: 10, chat: "user:2", title: "shawmakesmagic", text: "hello", revision: 1 };
    await desk((one) => one.look());
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-telegram-conversation] [data-alpha-review="telegram-proposal-10"]')).not.toBeNull());
    expect(shownText()).toContain("shawmakesmagic");
    expect(shownText()).toContain("hello");
    await drawn(() => document.querySelector<HTMLButtonElement>('[data-alpha-review="telegram-proposal-10"] [data-alpha-review-send]')?.click());
    await vi.waitFor(() => expect(world.telegram.sent.at(-1)).toEqual({ chat: "user:2", text: "hello", key: "proposal:10:1" }));
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-review="telegram-proposal-10"]')).toBeNull());
    expect(shownText()).toContain("Hi!");

    world.telegram.proposal = { id: 11, chat: "user:2", title: "shawmakesmagic", text: "hold off", revision: 1 };
    await desk((one) => one.look());
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-telegram-conversation] [data-alpha-review="telegram-proposal-11"]')).not.toBeNull());
    await press("Decline");
    await vi.waitFor(() => expect(world.telegram.proposal).toBeUndefined());
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-review="telegram-proposal-11"]')).toBeNull());
    expect(shownText()).toContain("Hi!");
    expect(shownText()).not.toContain("Not sent");
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("snaps chat scroll to the bottom when the log mounts asynchronously and resets when switching chats", async () => {
    const observed: Element[] = [];
    const OriginalResizeObserver = globalThis.ResizeObserver;
    let triggerResize: (() => void) | undefined;
    class FakeResizeObserver {
      readonly #callback: ResizeObserverCallback;
      constructor(callback: ResizeObserverCallback) {
        this.#callback = callback;
        triggerResize = () => this.#callback([], this);
      }
      observe(target: Element) { observed.push(target); }
      unobserve(target: Element) {
        const index = observed.indexOf(target);
        if (index >= 0) observed.splice(index, 1);
      }
      disconnect() { observed.length = 0; }
    }
    vi.stubGlobal("ResizeObserver", FakeResizeObserver);
    const runtime: TimelineRuntime = {
      runFork: (effect) => Effect.runFork(effect),
    };
    const host = document.createElement("div");
    document.body.appendChild(host);
    const root = createRoot(host);
    let scrollHeight = 0;
    function Harness({ chatKey, loaded }: { readonly chatKey: string; readonly loaded: boolean }) {
      const { bindScroll } = useChatScroll(runtime, chatKey);
      return (
        <div ref={bindScroll} data-test-scroller="">
          {loaded ? (
            <>
              <div role="log">Loaded messages</div>
              <div data-alpha-scroll-sentinel="" />
            </>
          ) : (
            <div>Loading...</div>
          )}
        </div>
      );
    }
    try {
      await drawn(() => root.render(<Harness chatKey="chat-1" loaded={false} />));
      const scroller = host.querySelector<HTMLElement>("[data-test-scroller]");
      expect(scroller).not.toBeNull();
      if (!scroller) return;
      Object.defineProperty(scroller, "scrollHeight", { configurable: true, get: () => scrollHeight });
      Object.defineProperty(scroller, "clientHeight", { configurable: true, value: 400 });
      expect(scroller.scrollTop).toBe(0);

      scrollHeight = 1200;
      await drawn(() => root.render(<Harness chatKey="chat-1" loaded={true} />));
      const log = host.querySelector('[role="log"]');
      await vi.waitFor(() => {
        expect(log).not.toBeNull();
        expect(observed).toContain(log);
        expect(scroller.scrollTop).toBe(1200);
      });

      scrollHeight = 1600;
      triggerResize?.();
      expect(scroller.scrollTop).toBe(1600);

      scroller.scrollTop = 100;
      await drawn(() => scroller.dispatchEvent(new Event("scroll")));
      scrollHeight = 900;
      await drawn(() => root.render(<Harness chatKey="chat-2" loaded={true} />));
      await vi.waitFor(() => expect(scroller.scrollTop).toBe(900));
    } finally {
      await drawn(() => root.unmount());
      host.remove();
      vi.stubGlobal("ResizeObserver", OriginalResizeObserver);
    }
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "A Telegram photo belongs to the current sign-in and photo version"
  it("renders inline message photos and document sheets, skips unsupported or oversized media, and drops stale media across sign-out", async () => {
    const sampleJpeg = "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBAUEBAYFBQUGBgYHCQ4JCQgICRINDQoOFRIWFhUSFBQXGiEcFxgfGRQUHScdHyIjJSUlFhwpLCgkKyEkJST/2wBDAQYGBgkICREJCREkGBQYJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCT/wAARCAAQABADASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAb/xAAWEAADAAAAAAAAAAAAAAAAAAAAFWL/xAAVAQEBAAAAAAAAAAAAAAAAAAAFBv/EABURAQEAAAAAAAAAAAAAAAAAAAAT/9oADAMBAAIRAxEAPwClTSE0lymkJpKK4Sb/2Q==";
    const notesBase64 = btoa("Agenda: ship Telegram media");
    const pdfBase64 = btoa("%PDF-1.7\n%%EOF\n");
    const heldPhoto = Promise.withResolvers<TelegramMediaData | undefined>();
    const world = signedInWorld(1_700_000_500_000);
    world.telegram.chats = [
      chat("user:2", "Alex", {
        unread: 1,
        lastMessage: message(10, "user:2", "", { media: { kind: "photo", id: "501", mime: "image/jpeg", size: 298, width: 800, height: 600 } }),
      }),
    ];
    world.telegram.messages.set("user:2", [
      message(14, "user:2", "", { media: { kind: "photo", id: "505", mime: "image/jpeg", size: 298, width: 400, height: 300 } }),
      message(13, "user:2", "", { media: { kind: "document", id: "504", mime: "application/pdf", size: telegramMediaMaxBytes + 1, name: "huge.pdf" } }),
      message(12, "user:2", "", { media: { kind: "document", id: "503", mime: "application/x-msdownload", size: 2048, name: "setup.exe" } }),
      message(11, "user:2", "", { media: { kind: "document", id: "502", mime: "text/plain", size: 27, name: "notes.txt" } }),
      message(10, "user:2", "Sunset", { media: { kind: "photo", id: "501", mime: "image/jpeg", size: 298, width: 800, height: 600 } }),
      message(9, "user:2", "", { media: { kind: "document", id: "500", mime: "application/pdf", size: 15, name: "report.pdf" } }),
    ]);
    world.telegram.media.set("user:2:10@501", { mime: "image/jpeg", base64: sampleJpeg });
    world.telegram.media.set("user:2:11@502", { mime: "text/plain", base64: notesBase64, name: "notes.txt" });
    world.telegram.media.set("user:2:9@500", { mime: "application/pdf", base64: pdfBase64, name: "report.pdf" });
    world.telegram.media.set("user:2:14@505", heldPhoto.promise);

    const { alpha } = await open(world, only("home", "view:Telegram"));
    await enterTelegram(alpha);
    await vi.waitFor(() => expect(shownText()).toContain("Photo"));
    const card = alpha.runtime.runSync(Effect.map(MessagingBridge, (bridge) => bridge.snapshot().cards.Telegram));
    expect(card?.rows).toEqual([{ title: "Alex", detail: "Photo" }]);

    await press(/^Alex/);
    await vi.waitFor(() => {
      const img = document.querySelector<HTMLImageElement>('img[alt="Photo"]');
      expect(img?.src).toBe(`data:image/jpeg;base64,${sampleJpeg}`);
    });
    expect(shownText()).toContain("Sunset");
    expect(shownText()).toContain("setup.exe");
    expect(shownText()).toContain("Unsupported type");
    expect(shownText()).toContain("huge.pdf");
    expect(shownText()).toContain("Over 4 MB");
    expect(world.telegram.mediaReads).not.toContain("user:2:12@503");
    expect(world.telegram.mediaReads).not.toContain("user:2:13@504");

    await press("Open Photo");
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"] img[alt="Photo"]')).not.toBeNull());
    await pressOnTop("Close");
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')).toBeNull());

    await press(/notes\.txt/);
    await vi.waitFor(() => expect(shownText()).toContain("Agenda: ship Telegram media"));
    expect(world.telegram.mediaReads).toContain("user:2:11@502");
    await pressOnTop("Close file");
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')).toBeNull());

    await press(/report\.pdf/);
    await vi.waitFor(() => expect(shownText()).toContain("Ready to save or open with your device viewer."));
    expect(button("Save copy")).toBeDefined();
    await pressOnTop("Close file");

    const desk = alpha.runtime.runSync(TelegramDesk);
    expect(desk.media.get().get("user:2:14")?.status).toBe("loading");
    await drawn(() => alpha.runtime.runPromise(desk.signOut(telegramSession(desk.shown.get().status))));
    expect(desk.media.get().size).toBe(0);
    await drawn(() => heldPhoto.resolve({ mime: "image/jpeg", base64: sampleJpeg }));
    await later(alpha, 50);
    expect(desk.media.get().size).toBe(0);
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "A Telegram photo belongs to the current sign-in and photo version"
  it("opens clickable Telegram chat and group sender profiles, loads group sender PFPs, shows a quiet channel mute footer, and provides 1-tap New chat", async () => {
    const samplePhoto = {
      mime: "image/jpeg" as const,
      base64: "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBAUEBAYFBQUGBgYHCQ4JCQgICRINDQoOFRIWFhUSFBQXGiEcFxgfGRQUHScdHyIjJSUlFhwpLCgkKyEkJST/2wBDAQYGBgkICREJCREkGBQYJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCT/wAARCAAQABADASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAb/xAAWEAADAAAAAAAAAAAAAAAAAAAAFWL/xAAVAQEBAAAAAAAAAAAAAAAAAAAFBv/EABURAQEAAAAAAAAAAAAAAAAAAAAT/9oADAMBAAIRAxEAPwClTSE0lymkJpKK4Sb/2Q==",
    };
    const world = signedInWorld(1_700_000_600_000);
    world.telegram.chats = [
      chat("user:2", "Alex", { username: "alex_dev", photoVersion: "201", lastMessage: message(1, "user:2", "Ping", { out: true }) }),
      chat("chat:20", "Launch Group", { kind: "GroupChat", lastMessage: message(10, "chat:20", "Ready!", { from: "user:2", fromName: "Alex" }) }),
      chat("channel:9", "Alpha News", { kind: "BroadcastChannel", canPost: false, lastMessage: message(30, "channel:9", "Release live") }),
    ];
    world.telegram.messages.set("user:2", [message(1, "user:2", "Ping", { out: true })]);
    world.telegram.messages.set("chat:20", [
      message(10, "chat:20", "Ready!", { from: "user:2", fromName: "Alex" }),
    ]);
    world.telegram.messages.set("channel:9", [message(30, "channel:9", "Release live", { fromName: "Alpha News" })]);
    world.telegram.photos.set("user:2@201", samplePhoto);

    const { alpha } = await open(world, only("home", "view:Telegram"));
    await enterTelegram(alpha);
    await vi.waitFor(() => expect(shownText()).toContain("Launch Group"));

    expect(shownText()).toContain("You: Ping");
    expect(shownText()).toContain("Alex: Ready!");

    await press("New chat");
    await vi.waitFor(() => expect(document.querySelector<HTMLInputElement>("#telegram-person")).not.toBeNull());
    await pressOnTop("Close new chat");

    await press(/^Alpha News/);
    await vi.waitFor(() => expect(shownText()).toContain("Release live"));
    expect(shownText()).not.toContain("Read-only channel");
    expect(document.querySelector("[data-alpha-channel-footer]")).not.toBeNull();
    await press("Mute");
    await vi.waitFor(() => expect(world.telegram.chats.find((one) => one.chat === "channel:9")?.muteUntil ?? 0).toBeGreaterThan(0));
    await press("Unmute");
    await vi.waitFor(() => expect(world.telegram.chats.find((one) => one.chat === "channel:9")?.muteUntil).toBe(0));
    await press("Back to chats");

    await press(/^Launch Group/);
    await vi.waitFor(() => expect(shownText()).toContain("Ready!"));
    await vi.waitFor(() => expect(world.telegram.photoReads).toContain("user:2@201"));

    await press("Open Launch Group profile");
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')).not.toBeNull());
    expect(shownText()).toContain("Group");
    await pressOnTop("Close profile");

    await drawn(() => document.querySelector<HTMLElement>('[data-message-id="10"] [data-alpha-bubble="incoming"]')?.click());
    await vi.waitFor(() => expect([...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].some((one) => one.textContent === "Copy")).toBe(true));
    await drawn(() => [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((one) => one.textContent === "Reply")?.click());
    await vi.waitFor(() => expect(shownText()).toContain("Replying to Alex"));
    await press("Cancel reply");

    await choose("Chat options", "Search in chat");
    await vi.waitFor(() => expect(document.querySelector<HTMLInputElement>('input[aria-label="Search in chat"]')).not.toBeNull());
    await fill("Search in chat", "Ready");
    await later(alpha, 350);
    await vi.waitFor(() => expect(world.telegram.searched).toContain("ready"));
    await vi.waitFor(() => expect(document.querySelector('[aria-label="Chat search results"]')?.textContent).toContain("Ready!"));
    await press("Close chat search");

    await press("Open Alex profile");
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"]')).not.toBeNull());
    expect(shownText()).toContain("@alex_dev");
    expect(button("Copy @alex_dev")).toBeDefined();
    await pressOnTop("Message");
    await vi.waitFor(() => expect(shownText()).toContain("Ping"));
    expect(document.querySelector("h1")?.textContent).toBe("Alex");
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "A Telegram photo belongs to the current sign-in and photo version"
  it("supports peer profiles with paginated members, own profile editing, forwarding, pinning, and media uploads with real sender metadata", async () => {
    const sampleJpeg = "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBAUEBAYFBQUGBgYHCQ4JCQgICRINDQoOFRIWFhUSFBQXGiEcFxgfGRQUHScdHyIjJSUlFhwpLCgkKyEkJST/2wBDAQYGBgkICREJCREkGBQYJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCT/wAARCAAQABADASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAb/xAAWEAADAAAAAAAAAAAAAAAAAAAAFWL/xAAVAQEBAAAAAAAAAAAAAAAAAAAFBv/EABURAQEAAAAAAAAAAAAAAAAAAAAT/9oADAMBAAIRAxEAPwClTSE0lymkJpKK4Sb/2Q==";
    const jpegBytes = Uint8Array.from(atob(sampleJpeg), (char) => char.charCodeAt(0));
    const oggBytes = new Uint8Array([0x4f, 0x67, 0x67, 0x53, 0x00, 0x02, 0x00, 0x00]);
    const samplePhoto = { mime: "image/jpeg" as const, base64: sampleJpeg };

    const world = signedInWorld(1_700_000_700_000);
    world.telegram.me = { id: 7, firstName: "Nubs", lastName: "Carson", username: "nubs", photoVersion: "700" };
    world.telegram.meAbout = "Building Alpha Phone";
    world.telegram.status = { ...world.telegram.status, user: world.telegram.me };
    world.telegram.chats = [
      chat("user:7", "Nubs Carson", { pinned: true, lastMessage: message(1, "user:7", "Saved note", { out: true }) }),
      chat("user:2", "Alex Rivera", { username: "alex_dev", photoVersion: "201", lastMessage: message(2, "user:2", "Hey there") }),
      chat("chat:20", "Launch Crew", { kind: "GroupChat", lastMessage: message(10, "chat:20", "Deploy window at 4pm", { from: "user:4", fromName: "Maya Lin", fromUsername: "maya_lin", fromPhotoVersion: "401" }) }),
      chat("chat:21", "Quiet Room", { kind: "Supergroup", lastMessage: message(20, "chat:21", "Updates only") }),
    ];
    world.telegram.messages.set("user:2", [message(2, "user:2", "Hey there")]);
    world.telegram.messages.set("user:5", [message(50, "user:5", "DM with Priya")]);
    world.telegram.messages.set("chat:20", [
      message(11, "chat:20", "Confirmed on Pixel 10a", { out: true }),
      message(10, "chat:20", "Deploy window at 4pm", { from: "user:4", fromName: "Maya Lin", fromUsername: "maya_lin", fromPhotoVersion: "401" }),
    ]);
    world.telegram.messages.set("chat:21", [message(20, "chat:21", "Updates only")]);
    world.telegram.photos.set("user:7@700", samplePhoto);
    world.telegram.photos.set("user:4@401", samplePhoto);
    world.telegram.photos.set("user:5@501", samplePhoto);

    const groupMembers: Array<{ id: string; name: string; username: string; photoVersion?: string; role: "creator" | "admin" | "member" }> = Array.from({ length: 52 }, (_, index) => ({
      id: `user:${100 + index}`,
      name: index === 0 ? "Priya Shah" : `Member ${index + 1}`,
      username: index === 0 ? "priya_s" : `member_${index + 1}`,
      ...(index === 0 ? { photoVersion: "501" } : {}),
      role: index === 0 ? "creator" : index === 1 ? "admin" : "member",
    }));
    groupMembers[0] = { id: "user:5", name: "Priya Shah", username: "priya_s", photoVersion: "501", role: "creator" };
    world.telegram.profiles.set("chat:20", {
      chat: "chat:20",
      kind: "GroupChat",
      title: "Launch Crew",
      about: "Core release coordination for Alpha OS",
      memberCount: 52,
      canViewMembers: true,
      members: groupMembers,
    });
    world.telegram.profiles.set("chat:21", {
      chat: "chat:21",
      kind: "Supergroup",
      title: "Quiet Room",
      about: "Announcements only",
      memberCount: 120,
      canViewMembers: false,
    });
    world.telegram.profiles.set("user:4", {
      chat: "user:4",
      kind: "DirectMessage",
      title: "Maya Lin",
      username: "maya_lin",
      phone: "+1 555 019 2000",
      about: "Hardware QA lead",
      photoVersion: "401",
      commonChatsCount: 3,
    });

    const { alpha } = await open(world, only("home", "view:Telegram"));
    await enterTelegram(alpha);
    await vi.waitFor(() => expect(shownText()).toContain("Launch Crew"));

    await press("Edit profile");
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-me-profile]")).not.toBeNull());
    await vi.waitFor(() => expect(document.querySelector<HTMLTextAreaElement>("#telegram-me-about")?.value).toBe("Building Alpha Phone"));
    await fill("First name", "Nubs");
    await fill("Last name", "Alpha");
    await fill("Bio", "Shipping Telegram profiles");
    await pressOnTop("Remove photo");
    await pressOnTop("Save profile");
    await vi.waitFor(() => expect(world.telegram.meProfileUpdates.length).toBe(1));
    expect(world.telegram.meProfileUpdates[0]).toEqual({
      lastName: "Alpha",
      about: "Shipping Telegram profiles",
      clearPhoto: true,
    });
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-me-profile]")).toBeNull());

    await press(/^Launch Crew/);
    await vi.waitFor(() => expect(shownText()).toContain("Deploy window at 4pm"));
    await vi.waitFor(() => expect(world.telegram.photoReads).toContain("user:4@401"));

    await press("Open Maya Lin profile");
    await vi.waitFor(() => expect(shownText()).toContain("Hardware QA lead"));
    expect(shownText()).toContain("@maya_lin");
    expect(shownText()).toContain("+1 555 019 2000");
    expect(shownText()).toContain("3 groups in common");
    await pressOnTop("Close profile");

    await press("Open Launch Crew profile");
    await vi.waitFor(() => expect(shownText()).toContain("Core release coordination for Alpha OS"));
    expect(shownText()).toContain("Priya Shah");
    expect(shownText()).toContain("Owner");
    expect(shownText()).toContain("Load more members");
    await pressOnTop("Load more members");
    await vi.waitFor(() => expect(shownText()).toContain("Member 52"));

    await drawn(() => [...document.querySelectorAll<HTMLButtonElement>('[role="dialog"] button')].find((one) => /Priya Shah/.test(one.textContent ?? ""))?.click());
    await vi.waitFor(() => expect(shownText()).toContain("DM with Priya"));
    await press("Back to chats");

    await press(/^Quiet Room/);
    await vi.waitFor(() => expect(shownText()).toContain("Updates only"));
    await press("Open Quiet Room profile");
    await vi.waitFor(() => expect(shownText()).toContain("Member list isn't visible for this chat."));
    await pressOnTop("Close profile");
    await press("Back to chats");

    await press(/^Launch Crew/);
    await vi.waitFor(() => expect(shownText()).toContain("Deploy window at 4pm"));
    await drawn(() => document.querySelector<HTMLElement>('[data-message-id="10"] [data-alpha-bubble="incoming"]')?.click());
    await vi.waitFor(() => expect([...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].some((one) => one.textContent === "Pin")).toBe(true));
    await drawn(() => [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((one) => one.textContent === "Pin")?.click());
    await vi.waitFor(() => expect(world.telegram.pins).toEqual([{ chat: "chat:20", message: 10, unpin: false }]));
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-pinned-banner]")).not.toBeNull());
    await drawn(() => document.querySelector<HTMLButtonElement>("[data-alpha-telegram-pinned-banner] button")?.click());
    await vi.waitFor(() => expect(document.querySelector('[data-message-id="10"]')?.getAttribute("data-highlighted")).toBe("true"));
    await press("Unpin message");
    await vi.waitFor(() => expect(world.telegram.pins.at(-1)).toEqual({ chat: "chat:20", message: 10, unpin: true }));
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-pinned-banner]")).toBeNull());

    await drawn(() => document.querySelector<HTMLElement>('[data-message-id="10"] [data-alpha-bubble="incoming"]')?.click());
    await vi.waitFor(() => expect([...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].some((one) => one.textContent === "Forward")).toBe(true));
    await drawn(() => [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((one) => one.textContent === "Forward")?.click());
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-forward-sheet]")).not.toBeNull());
    await fill("Search chats to forward to", "Alex");
    await drawn(() => document.querySelector<HTMLButtonElement>('[data-alpha-telegram-forward-sheet] [role="checkbox"]')?.click());
    await drawn(() => [...document.querySelectorAll<HTMLButtonElement>('[role="dialog"] button')].find((one) => /Alex Rivera/.test(one.textContent ?? ""))?.click());
    await vi.waitFor(() => expect(world.telegram.forwarded).toEqual([
      { fromChat: "chat:20", toChat: "user:2", messages: [10], dropAuthor: true },
    ]));
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-forward-sheet]")).toBeNull());

    await drawn(() => document.querySelector<HTMLElement>('[data-message-id="10"] [data-alpha-bubble="incoming"]')?.click());
    await drawn(() => [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((one) => one.textContent === "Reply")?.click());
    await vi.waitFor(() => expect(shownText()).toContain("Replying to Maya Lin"));

    await press("Attach media");
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-attach-sheet="telegram"]')).not.toBeNull());
    expect(shownText()).toContain("Replying to Maya Lin");

    const photoInput = document.querySelector<HTMLInputElement>('input[aria-label="Choose photo"]')!;
    const oversized = new File([new Uint8Array(telegramMediaMaxBytes + 1)], "huge.jpg", { type: "image/jpeg" });
    Object.defineProperty(photoInput, "files", { configurable: true, value: [oversized] });
    await drawn(() => photoInput.dispatchEvent(new Event("change", { bubbles: true })));
    await vi.waitFor(() => expect(shownText()).toContain("Attachments must be 4 MB or smaller."));

    const validPhoto = new File([jpegBytes], "board.jpg", { type: "image/jpeg" });
    Object.defineProperty(photoInput, "files", { configurable: true, value: [validPhoto] });
    await drawn(() => photoInput.dispatchEvent(new Event("change", { bubbles: true })));
    await vi.waitFor(() => expect(shownText()).toContain("board.jpg"));
    await fill("Caption", "Updated layout shot");
    await pressOnTop("Send photo");
    await vi.waitFor(() => expect(world.telegram.sentMedia.length).toBe(1));
    expect(world.telegram.sentMedia[0]).toMatchObject({
      chat: "chat:20",
      kind: "photo",
      mime: "image/jpeg",
      fileName: "board.jpg",
      caption: "Updated layout shot",
      replyTo: 10,
    });
    await vi.waitFor(() => expect(shownText()).toContain("Updated layout shot"));

    const grant = Promise.withResolvers<{ getTracks: () => { stop: () => void }[] }>();
    const microphone = Object.getOwnPropertyDescriptor(navigator, "mediaDevices");
    const tracks = [{ stop: vi.fn() }, { stop: vi.fn() }];
    const activeTrack = { stop: vi.fn() };
    const start = vi.fn();
    const getUserMedia = vi.fn().mockReturnValueOnce(grant.promise).mockResolvedValue({ getTracks: () => [activeTrack] });
    Object.defineProperty(navigator, "mediaDevices", { configurable: true, value: { getUserMedia } });
    vi.stubGlobal("MediaRecorder", class extends EventTarget {
      static isTypeSupported = () => true;
      start = start;
      stop() { this.dispatchEvent(new Event("stop")); }
    });
    try {
      await press("Attach media");
      await pressOnTop("Voice note");
      await pressOnTop("Close attachments");
      await press("Attach media");
      await drawn(() => grant.resolve({ getTracks: () => [...tracks] }));
      for (const track of tracks) expect(track.stop).toHaveBeenCalledTimes(1);
      expect(start).not.toHaveBeenCalled();
      await pressOnTop("Voice note");
      await vi.waitFor(() => expect(start).toHaveBeenCalledTimes(1));
      expect(activeTrack.stop).not.toHaveBeenCalled();
      await pressOnTop("Close attachments");
      expect(activeTrack.stop).toHaveBeenCalledTimes(1);
      expect(world.telegram.sentMedia).toHaveLength(1);
    } finally {
      vi.unstubAllGlobals();
      if (microphone) Object.defineProperty(navigator, "mediaDevices", microphone);
      else Reflect.deleteProperty(navigator, "mediaDevices");
    }

    await press("Attach media");
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-attach-sheet="telegram"]')).not.toBeNull());
    await pressOnTop("Voice note");
    await vi.waitFor(() => expect(shownText()).toContain("Choose an audio file instead."));
    const voiceInput = document.querySelector<HTMLInputElement>('input[aria-label="Choose voice note file"]')!;
    const voiceFile = new File([oggBytes], "status.ogg", { type: "audio/ogg" });
    Object.defineProperty(voiceInput, "files", { configurable: true, value: [voiceFile] });
    await drawn(() => voiceInput.dispatchEvent(new Event("change", { bubbles: true })));
    await vi.waitFor(() => expect(shownText()).toContain("status.ogg"));
    await pressOnTop("Send voice note");
    await vi.waitFor(() => expect(world.telegram.sentMedia.length).toBe(2));
    expect(world.telegram.sentMedia[1]).toMatchObject({
      chat: "chat:20",
      kind: "voice",
      mime: "audio/ogg",
      fileName: "status.ogg",
    });
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("keeps the open channel's title and handle when a chat-list refresh drops the page it was opened from", async () => {
    const world = signedInWorld(1_700_000_800_000);
    world.telegram.chatsPageSize = 1;
    world.telegram.chats = [
      chat("user:2", "Alex", { lastMessage: message(1, "user:2", "Top dialog") }),
      chat("channel:2143108337", "Nub Catch Bot", {
        kind: "BroadcastChannel",
        username: "nubcatchbot",
        canPost: false,
        photoVersion: "901",
        lastMessage: message(10, "channel:2143108337", "Daily catch"),
      }),
    ];
    world.telegram.messages.set("user:2", [message(1, "user:2", "Top dialog")]);
    world.telegram.messages.set("channel:2143108337", [
      message(10, "channel:2143108337", "Daily catch", { from: "channel:2143108337", fromName: "Nub Catch Bot" }),
    ]);

    const { alpha } = await open(world, only("home", "view:Telegram"));
    const desk = <A,>(work: (one: TelegramDesk.Shape) => Effect.Effect<A>) =>
      drawn(() => alpha.runtime.runPromise(Effect.flatMap(TelegramDesk, work)));
    await enterTelegram(alpha);
    await vi.waitFor(() => expect(shownText()).toContain("Top dialog"));
    await later(alpha, 50);
    expect(shownText()).not.toContain("Nub Catch Bot");

    await press("Load more");
    await vi.waitFor(() => expect(shownText()).toContain("Nub Catch Bot"));
    await press(/^Nub Catch Bot/);
    await vi.waitFor(() => expect(shownText()).toContain("Daily catch"));
    expect(document.querySelector("h1")?.textContent).toBe("Nub Catch Bot");
    expect(shownText()).toContain("@nubcatchbot");

    const listed = () => alpha.runtime.runSync(Effect.map(TelegramDesk, (d) => d.shown.get().list.chats.map((one) => one.chat)));
    await desk((one) => one.look());
    expect(listed()).toEqual(["user:2", "channel:2143108337"]);
    world.telegram.chats = world.telegram.chats.slice(0, 1);
    await desk((one) => one.look());
    await vi.waitFor(() => expect(listed()).toEqual(["user:2"]));

    expect(document.querySelector("h1")?.textContent).toBe("Nub Catch Bot");
    expect(document.querySelector("h1")?.textContent).not.toContain("channel:2143108337");
    expect(shownText()).toContain("@nubcatchbot");
    const bridgeContext = alpha.runtime.runSync(Effect.map(MessagingBridge, (bridge) => bridge.snapshot().contexts.Telegram));
    expect(bridgeContext?.conversation?.title).toBe("Nub Catch Bot");
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "A Telegram photo belongs to the current sign-in and photo version"
  it("retries transient 429 Telegram media loads, keeps in-flight photos alive when new messages arrive, clears interrupted loads, and supports manual retry", async () => {
    const tinyPng = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aU6sAAAAASUVORK5CYII=";
    const heldPhoto = Promise.withResolvers<Response | undefined>();
    const interruptedPhoto = Promise.withResolvers<Response | undefined>();
    let permanentRecovered = false;
    const world = signedInWorld(1_700_000_900_000);
    world.telegram.chats = [
      chat("channel:2143108337", "Nub Catch Bot", {
        kind: "BroadcastChannel",
        username: "nubcatchbot",
        canPost: false,
        lastMessage: message(103, "channel:2143108337", "Unavailable photo"),
      }),
    ];
    const channelPhoto = (msgId: number, text: string, mediaId: string) => message(msgId, "channel:2143108337", text, {
      from: "channel:2143108337",
      fromName: "Nub Catch Bot",
      media: { kind: "photo", id: mediaId, mime: "image/png", size: 68, width: 1, height: 1 },
    });
    const deliverChannelPhoto = (msgId: number, text: string, mediaId: string, lastId: number) => {
      const next = channelPhoto(msgId, text, mediaId);
      world.telegram.messages.set("channel:2143108337", [next, ...(world.telegram.messages.get("channel:2143108337") ?? [])]);
      world.telegram.chats = world.telegram.chats.map((one) =>
        one.chat === "channel:2143108337" ? { ...one, lastMessage: { ...next, id: lastId } } : one,
      );
    };
    world.telegram.messages.set("channel:2143108337", [
      channelPhoto(103, "Unavailable photo", "704"),
      channelPhoto(101, "Slow photo", "702"),
      channelPhoto(100, "Busy photo", "701"),
    ]);
    world.telegram.mediaResponder = (key, attempt) => {
      if (key === "channel:2143108337:100@701") {
        if (attempt === 1) {
          return Response.json(
            { error: { code: "TELEGRAM_MEDIA_BUSY", message: "Other Telegram media is loading." } },
            { status: 429 },
          );
        }
        return Response.json({ media: { mime: "image/png", base64: tinyPng } });
      }
      if (key === "channel:2143108337:101@702") return heldPhoto.promise;
      if (key === "channel:2143108337:102@703") {
        return Response.json({ media: { mime: "image/png", base64: tinyPng } });
      }
      if (key === "channel:2143108337:103@704") {
        return permanentRecovered
          ? Response.json({ media: { mime: "image/png", base64: tinyPng } })
          : Response.json({});
      }
      if (key === "channel:2143108337:104@705") {
        return attempt === 1
          ? interruptedPhoto.promise
          : Response.json({ media: { mime: "image/png", base64: tinyPng } });
      }
      return undefined;
    };

    const { alpha } = await open(world, only("home", "view:Telegram"));
    const desk = <A,>(work: (one: TelegramDesk.Shape) => Effect.Effect<A>) =>
      drawn(() => alpha.runtime.runPromise(Effect.flatMap(TelegramDesk, work)));
    const mediaStatus = (msgId: number) =>
      alpha.runtime.runSync(Effect.map(TelegramDesk, (d) => d.media.get().get(`channel:2143108337:${msgId}`)?.status));
    await enterTelegram(alpha);
    await vi.waitFor(() => expect(shownText()).toContain("Nub Catch Bot"));

    await press(/^Nub Catch Bot/);
    await vi.waitFor(() => expect(world.telegram.mediaReads).toContain("channel:2143108337:100@701"));
    await vi.waitFor(() => expect(shownText()).toContain("Photo unavailable - Tap to retry"));
    expect(world.telegram.mediaReads.filter((one) => one === "channel:2143108337:103@704").length).toBe(1);

    await later(alpha, 350);
    await vi.waitFor(() => {
      expect(mediaStatus(100)).toBe("ready");
      expect(mediaStatus(101)).toBe("loading");
    });

    deliverChannelPhoto(102, "Fresh photo", "703", 2001);
    await desk((one) => one.look());
    await vi.waitFor(() => {
      expect(mediaStatus(102)).toBe("ready");
      expect(mediaStatus(101)).toBe("loading");
    });

    await drawn(() => heldPhoto.resolve(Response.json({ media: { mime: "image/png", base64: tinyPng } })));
    await vi.waitFor(() => expect(mediaStatus(101)).toBe("ready"));

    permanentRecovered = true;
    await press("Photo unavailable - Tap to retry");
    await vi.waitFor(() => expect(mediaStatus(103)).toBe("ready"));
    expect(shownText()).not.toContain("Photo unavailable - Tap to retry");

    deliverChannelPhoto(104, "Interrupted photo", "705", 2002);
    await desk((one) => one.look());
    await vi.waitFor(() => expect(mediaStatus(104)).toBe("loading"));

    await press("Back to chats");
    await vi.waitFor(() => expect(mediaStatus(104)).toBeUndefined());

    await press(/^Nub Catch Bot/);
    await vi.waitFor(() => expect(mediaStatus(104)).toBe("ready"));

    const more = Array.from({ length: 48 }, (_, index) => 105 + index);
    for (const id of [...more, 153]) world.telegram.media.set(`channel:2143108337:${id}@${id + 700}`, { mime: "image/png", base64: tinyPng });
    for (const id of more) deliverChannelPhoto(id, `Photo ${id}`, String(id + 700), 2000 + id);
    await desk((one) => one.look());
    await vi.waitFor(() => expect(mediaStatus(152)).toBe("ready"));
    for (const id of more) await desk((one) => one.readMedia("channel:2143108337", id, String(id + 700)));
    await vi.waitFor(() => expect(mediaStatus(105)).toBe("ready"));
    deliverChannelPhoto(153, "Newest photo", "853", 2200);
    await desk((one) => one.look());
    await vi.waitFor(() => expect(mediaStatus(153)).toBe("ready"));
    expect([152, 151, 150].map(mediaStatus)).toEqual(["ready", "ready", "ready"]);
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("renders rich entities, link previews, inline bot callbacks, HTTPS-only Mini Apps, slash commands, reply keyboards, and withholds rich metadata on user:777000", async () => {
    const tinyPng = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aU6sAAAAASUVORK5CYII=";
    const world = signedInWorld(1_700_001_000_000);
    const richText = "\uD83D\uDE80 BoldItalic Under Strike code block secret Docs #tag BadLink example.org team@alpha.test +1-555-0100 555-0101 ext. 23 5550102/5550103 @sam Bob #ship $ALP /status Quoted note";
    const spanOf = (needle: string) => {
      const offset = richText.indexOf(needle);
      expect(offset).toBeGreaterThanOrEqual(0);
      return { offset, length: needle.length };
    };
    const callbackToastData = btoa("cb:toast");
    const callbackAlertData = btoa("cb:alert");

    world.telegram.people.push({ id: 5, firstName: "Sam", username: "sam" });
    world.telegram.chats = [
      chat("user:2001", "Alpha Bot", {
        username: "alphabot",
        lastMessage: message(302, "user:2001", "Choose an option"),
      }),
      chat("user:777000", "Telegram Service", {
        lastMessage: message(401, "user:777000", "Login code: 54321 https://evil.example.test"),
      }),
    ];
    world.telegram.botCommands.set("user:2001", [
      { command: "start", description: "Start the bot" },
      { command: "help", description: "Show available commands" },
    ]);
    world.telegram.botCommands.set("user:777000", [
      { command: "secret", description: "Must never load" },
    ]);
    world.telegram.botCallbackResponder = (input) => {
      if (input.data === callbackAlertData) {
        return { message: "Action confirmed by bot", alert: true, url: "https://docs.alpha.test/done" };
      }
      return { message: "Saved preference", alert: false };
    };
    world.telegram.webAppResponder = () => ({ url: "https://mini.alpha.test/launch#tgWebAppData=ok" });
    world.telegram.media.set("user:2001:301@801", { mime: "image/png", base64: tinyPng });
    world.telegram.media.set("user:777000:401@901", { mime: "image/png", base64: tinyPng });

    world.telegram.messages.set("user:2001", [
      message(302, "user:2001", "Choose an option", {
        from: "user:2001",
        fromName: "Alpha Bot",
        replyMarkup: {
          kind: "keyboard",
          rows: [["Confirm deploy", "Cancel"]],
          singleUse: true,
          placeholder: "Pick a bot option",
        },
      }),
      message(301, "user:2001", richText, {
        from: "user:2001",
        fromName: "Alpha Bot",
        entities: [
          { type: "customEmoji", offset: 0, length: 2, documentId: "5551234" },
          { type: "bold", ...spanOf("BoldItalic") },
          { type: "italic", ...spanOf("Italic") },
          { type: "underline", ...spanOf("Under") },
          { type: "strike", ...spanOf("Strike") },
          { type: "code", ...spanOf("code") },
          { type: "pre", ...spanOf("block"), language: "ts" },
          { type: "spoiler", ...spanOf("secret") },
          { type: "textUrl", ...spanOf("secret"), url: "https://secret.alpha.test/hidden" },
          { type: "textUrl", ...spanOf("Docs #tag"), url: "https://docs.alpha.test/guide" },
          { type: "hashtag", ...spanOf("#tag") },
          { type: "textUrl", ...spanOf("BadLink"), url: "javascript:alert(1)" },
          { type: "url", ...spanOf("example.org") },
          { type: "email", ...spanOf("team@alpha.test") },
          { type: "phone", ...spanOf("+1-555-0100") },
          { type: "phone", ...spanOf("555-0101 ext. 23") },
          { type: "phone", ...spanOf("5550102/5550103") },
          { type: "mention", ...spanOf("@sam") },
          { type: "mentionName", ...spanOf("Bob"), userId: 42 },
          { type: "hashtag", ...spanOf("#ship") },
          { type: "cashtag", ...spanOf("$ALP") },
          { type: "botCommand", ...spanOf("/status") },
          { type: "blockquote", ...spanOf("Quoted note"), collapsed: true },
        ],
        webPage: {
          url: "https://docs.alpha.test/release",
          siteName: "Alpha Docs",
          title: "Release Guide",
          description: "Rich Telegram entities, previews, and Mini Apps.",
          photo: { kind: "photo", id: "801", mime: "image/png", size: 68, width: 1, height: 1 },
        },
        replyMarkup: {
          kind: "inline",
          rows: [
            [
              { kind: "callback", text: "Save pref", data: callbackToastData },
              { kind: "callback", text: "Show alert", data: callbackAlertData },
            ],
            [
              { kind: "url", text: "Open Docs", url: "https://docs.alpha.test" },
              { kind: "url", text: "Bad URL", url: "javascript:alert(1)" },
            ],
            [
              { kind: "webApp", text: "Launch App", url: "https://mini.alpha.test/app" },
              { kind: "webApp", text: "Insecure App", url: "http://insecure.alpha.test/app" },
              { kind: "switchInline", text: "Share query", query: "release" },
            ],
          ],
        },
      }),
    ]);

    world.telegram.messages.set("user:777000", [
      message(401, "user:777000", "Login code: 54321 https://evil.example.test", {
        from: "user:777000",
        fromName: "Telegram",
        entities: [
          { type: "bold", offset: 0, length: 10 },
          { type: "textUrl", offset: 18, length: 25, url: "https://evil.example.test" },
          { type: "spoiler", offset: 12, length: 5 },
        ],
        webPage: {
          url: "https://evil.example.test",
          siteName: "Untrusted",
          title: "Should never render",
          photo: { kind: "photo", id: "901", mime: "image/png", size: 68, width: 1, height: 1 },
        },
        replyMarkup: {
          kind: "inline",
          rows: [[
            { kind: "callback", text: "Evil Callback", data: callbackToastData },
            { kind: "webApp", text: "Evil Mini App", url: "https://evil.example.test/app" },
          ]],
        },
      }),
    ]);

    const { alpha } = await openTelegramView(world, "Alpha Bot");

    await press(/^Alpha Bot/);
    await vi.waitFor(() => expect(shownText()).toContain("Release Guide"));
    await vi.waitFor(() => expect(world.telegram.botCommandReads).toEqual(["user:2001"]));

    const richArticle = document.querySelector<HTMLElement>('[data-message-id="301"]')!;
    expect(richArticle.querySelector("strong")?.textContent).toBe("BoldItalic");
    expect(richArticle.querySelector("strong em")?.textContent).toBe("Italic");
    expect(richArticle.querySelector("u")?.textContent).toBe("Under");
    expect(richArticle.querySelector("del")?.textContent).toBe("Strike");
    expect(richArticle.querySelector("code")?.textContent).toBe("code");
    expect(richArticle.querySelector('[data-telegram-pre="ts"]')?.textContent).toContain("block");
    expect(richArticle.querySelector('[data-telegram-custom-emoji="5551234"]')?.textContent).toBe("\uD83D\uDE80");

    const docsLink = [...richArticle.querySelectorAll("a")].find((one) => one.textContent === "Docs #tag")!;
    expect(docsLink.getAttribute("href")).toBe("https://docs.alpha.test/guide");
    expect(docsLink.querySelectorAll("button, a").length).toBe(0);
    expect([...richArticle.querySelectorAll("a")].some((one) => one.textContent === "BadLink")).toBe(false);
    expect(richArticle.textContent).toContain("BadLink");

    const autoUrl = [...richArticle.querySelectorAll("a")].find((one) => one.textContent === "example.org");
    expect(autoUrl?.getAttribute("href")).toBe("https://example.org");
    const emailLink = [...richArticle.querySelectorAll("a")].find((one) => one.textContent === "team@alpha.test");
    expect(emailLink?.getAttribute("href")).toBe("mailto:team@alpha.test");
    const phoneLink = [...richArticle.querySelectorAll("a")].find((one) => one.textContent === "+1-555-0100");
    expect(phoneLink?.getAttribute("href")).toBe("tel:+15550100");
    expect(richArticle.textContent).toContain("555-0101 ext. 23 5550102/5550103");
    expect(richArticle.querySelectorAll('a[href^="tel:"]').length).toBe(1);

    const spoilerBtn = richArticle.querySelector<HTMLButtonElement>('[data-telegram-spoiler="hidden"]')!;
    expect(spoilerBtn.querySelectorAll("a, button").length).toBe(0);
    expect([...richArticle.querySelectorAll("a")].some((one) => one.getAttribute("href") === "https://secret.alpha.test/hidden")).toBe(false);
    await drawn(() => spoilerBtn.click());
    const revealedSpoiler = richArticle.querySelector<HTMLElement>('[data-telegram-spoiler="revealed"]')!;
    expect(revealedSpoiler.tagName).toBe("SPAN");
    expect(revealedSpoiler.textContent).toBe("secret");
    const revealedSpoilerLink = revealedSpoiler.querySelector<HTMLAnchorElement>("a")!;
    expect(revealedSpoilerLink.getAttribute("href")).toBe("https://secret.alpha.test/hidden");
    expect(revealedSpoilerLink.closest("button")).toBeNull();

    expect(richArticle.querySelector('[data-telegram-blockquote="collapsed"]')).not.toBeNull();
    await press("Show more");
    expect(richArticle.querySelector('[data-telegram-blockquote="expanded"]')).not.toBeNull();
    await press("Show less");
    expect(richArticle.querySelector('[data-telegram-blockquote="collapsed"]')).not.toBeNull();

    const previewCard = richArticle.querySelector<HTMLAnchorElement>("[data-telegram-webpage-card]")!;
    expect(previewCard.getAttribute("href")).toBe("https://docs.alpha.test/release");
    expect(previewCard.textContent).toContain("Alpha Docs");
    await vi.waitFor(() => {
      const previewImg = previewCard.querySelector<HTMLImageElement>("img");
      expect(previewImg?.src).toBe(`data:image/png;base64,${tinyPng}`);
    });

    const inlineKeyboard = document.querySelector<HTMLElement>('[data-telegram-inline-keyboard="301"]')!;
    const badUrlBtn = [...inlineKeyboard.querySelectorAll("button")].find((one) => one.textContent === "Bad URL")!;
    expect(badUrlBtn.disabled).toBe(true);
    const insecureWebAppBtn = [...inlineKeyboard.querySelectorAll("button")].find((one) => one.textContent === "Insecure App")!;
    expect(insecureWebAppBtn.disabled).toBe(true);
    const safeInlineUrl = [...inlineKeyboard.querySelectorAll("a")].find((one) => one.textContent?.includes("Open Docs"));
    expect(safeInlineUrl?.getAttribute("href")).toBe("https://docs.alpha.test");

    await press("Save pref");
    await vi.waitFor(() => expect(world.telegram.botCallbacks).toEqual([{ chat: "user:2001", message: 301, data: callbackToastData }]));
    await vi.waitFor(() => expect(shownText()).toContain("Saved preference"));

    await press("Show alert");
    await vi.waitFor(() => expect(document.querySelector("[data-telegram-callback-alert]")).not.toBeNull());
    expect(shownText()).toContain("Action confirmed by bot");
    const alertLink = document.querySelector<HTMLAnchorElement>('[data-telegram-callback-alert] a');
    expect(alertLink?.getAttribute("href")).toBe("https://docs.alpha.test/done");
    await pressOnTop("OK");
    await vi.waitFor(() => expect(document.querySelector("[data-telegram-callback-alert]")).toBeNull());

    await press("Launch App");
    await vi.waitFor(() => expect(document.querySelector("[data-telegram-webapp-sheet]")).not.toBeNull());
    expect(world.telegram.webAppRequests).toEqual([{ chat: "user:2001", url: "https://mini.alpha.test/app" }]);
    expect(shownText()).toContain("mini.alpha.test");
    const launchAnchor = document.querySelector<HTMLAnchorElement>('[data-telegram-webapp-sheet] a')!;
    expect(launchAnchor.getAttribute("href")).toBe("https://mini.alpha.test/launch#tgWebAppData=ok");
    await pressOnTop("Close mini app");
    await vi.waitFor(() => expect(document.querySelector("[data-telegram-webapp-sheet]")).toBeNull());

    const composer = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message"]')!;
    expect(composer.placeholder).toBe("Pick a bot option");
    await press("Share query");
    expect(composer.value).toBe("@alphabot release ");

    await fill("Message", "/he");
    await vi.waitFor(() => expect(document.querySelector("[data-telegram-bot-commands]")).not.toBeNull());
    expect(document.querySelector("[data-telegram-bot-commands]")?.textContent).toContain("/help");
    expect(document.querySelector("[data-telegram-bot-commands]")?.textContent).not.toContain("/start");
    await drawn(() => [...document.querySelectorAll<HTMLButtonElement>("[data-telegram-bot-commands] button")].find((one) => one.textContent?.includes("/help"))?.click());
    await vi.waitFor(() => expect(world.telegram.sent.at(-1)?.text).toBe("/help"));

    await press("Confirm deploy");
    await vi.waitFor(() => expect(world.telegram.sent.at(-1)?.text).toBe("Confirm deploy"));
    expect(document.querySelector("[data-telegram-reply-keyboard]")).toBeNull();

    await drawn(() => [...richArticle.querySelectorAll<HTMLButtonElement>("button")].find((one) => one.textContent === "/status")?.click());
    await vi.waitFor(() => expect(world.telegram.sent.at(-1)?.text).toBe("/status"));

    await drawn(() => [...richArticle.querySelectorAll<HTMLButtonElement>("button")].find((one) => one.textContent === "#ship")?.click());
    await vi.waitFor(() => expect(document.querySelector<HTMLInputElement>('input[aria-label="Search in chat"]')?.value).toBe("#ship"));
    await later(alpha, 350);
    await vi.waitFor(() => expect(world.telegram.searched).toContain("#ship"));
    await press("Close chat search");

    await press("Back to chats");
    await vi.waitFor(() => expect(shownText()).toContain("Telegram Service"));
    await press(/^Telegram Service/);
    await vi.waitFor(() => expect(document.querySelector('[data-message-id="401"]')).not.toBeNull());
    expect(shownText()).toContain("Login code: 54321 https://evil.example.test");

    const serviceArticle = document.querySelector<HTMLElement>('[data-message-id="401"]')!;
    expect(serviceArticle.querySelectorAll("a").length).toBe(0);
    expect(serviceArticle.querySelector("[data-telegram-spoiler]")).toBeNull();
    expect(serviceArticle.querySelector("[data-telegram-webpage-card]")).toBeNull();
    expect(document.querySelector('[data-telegram-inline-keyboard="401"]')).toBeNull();
    expect(world.telegram.botCommandReads).not.toContain("user:777000");
    expect(world.telegram.mediaReads.some((key) => key.startsWith("user:777000:"))).toBe(false);
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "A search goes to the agent once typing pauses, and clearing it shows the chats at once"
  it("opens a search result, reaches older messages and photos, forwards to any chat, takes back a reaction, keeps a refused message and returns to the same search", async () => {
    const tinyPng = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aU6sAAAAASUVORK5CYII=";
    const world = signedInWorld(1_700_001_100_000);
    const photo = (id: string) => ({ media: { kind: "photo" as const, id, mime: "image/png" as const, size: 68, width: 1, height: 1 } });
    const patches: Record<number, Partial<TelegramMessage>> = {
      60: { reactions: [{ emoji: "👍", count: 1, chosen: true }] },
      59: { text: "Ask @durov", entities: [{ type: "mention", offset: 4, length: 6 }] },
      36: photo("936"),
      3: { text: "The invoice" },
      1: photo("901"),
    };
    world.telegram.historyPageSize = 25;
    world.telegram.chats = [chat("user:2", "Alex"), chat("user:3", "Bea")];
    world.telegram.messages.set("user:2", Array.from({ length: 60 }, (_, index) => message(60 - index, "user:2", `Line ${60 - index}`, patches[60 - index])));
    for (const key of ["user:2:36@936", "user:2:1@901"]) world.telegram.media.set(key, { mime: "image/png", base64: tinyPng });
    const { agent } = services(world);
    let refusing = false;
    const { alpha } = await openOver(fakeWorld(world, { agent: (request) => refusing && new URL(request.url).pathname === "/api/telegram/account/send"
      ? Promise.resolve(Response.json({ outcome: "not-delivered", reason: "USER_BANNED_IN_CHANNEL" }))
      : agent(request) }), only("home", "view:Telegram"), world);
    const mediaStatus = (id: number) => alpha.runtime.runSync(TelegramDesk).media.get().get(`user:2:${id}`)?.status;
    const searchField = () => document.querySelector<HTMLInputElement>('input[aria-label="Search Telegram"]')?.value;
    const composer = () => document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message"]')?.value;
    const messageAction = async (id: number, item: string) => {
      await drawn(() => document.querySelector<HTMLElement>(`[data-message-id="${id}"] [data-alpha-bubble="incoming"]`)?.click());
      await drawn(() => [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((one) => one.textContent === item)?.click());
    };
    await enterTelegram(alpha);
    await vi.waitFor(() => expect(shownText()).toContain("Bea"));

    await fill("Search Telegram", "invoice");
    await later(alpha, 300);
    await vi.waitFor(() => expect(document.querySelector('ul[aria-label="Messages"] button')).not.toBeNull());
    await drawn(() => document.querySelector<HTMLButtonElement>('ul[aria-label="Messages"] button')?.click());
    await vi.waitFor(() => expect(mediaStatus(36)).toBe("ready"));

    await choose("Chat options", "Search in chat");
    await fill("Search in chat", "invoice");
    await seen(false);
    await vi.waitFor(() => expect(world.telegram.fronts.at(-1)).toBe(""));
    await seen(true);
    await later(alpha, 300);
    await vi.waitFor(() => expect(document.querySelector('[aria-label="Chat search results"] button')).not.toBeNull());
    expect(document.querySelector('[data-message-id="3"]')).toBeNull();
    await drawn(() => document.querySelector<HTMLButtonElement>('[aria-label="Chat search results"] button')?.click());
    await vi.waitFor(() => expect(document.querySelector('[data-message-id="3"]')?.getAttribute("data-highlighted")).toBe("true"));
    expect(document.querySelector('input[aria-label="Search in chat"]')).toBeNull();
    await vi.waitFor(() => expect(mediaStatus(1)).toBe("ready"));

    await messageAction(3, "Forward");
    await vi.waitFor(() => expect(document.querySelector('[aria-label="Forward destinations"]')?.textContent).toContain("Bea"));
    await pressOnTop("Close forward picker");

    await press("👍, 1");
    await vi.waitFor(() => expect(world.telegram.messages.get("user:2")?.[0]?.reactions).toEqual([]));
    await vi.waitFor(() => expect(button("👍, 1")).toBeUndefined());
    for (const [offered, emoji] of [["👍", "👍"], ["❤️", "\u2764"], ["🤣", "🤣"], ["🔥", "🔥"], ["👀", "👀"], ["🎉", "🎉"]] as const) {
      await messageAction(60, offered);
      await vi.waitFor(() => expect(world.telegram.messages.get("user:2")?.[0]?.reactions).toEqual([{ emoji, count: 1, chosen: true }]));
      await vi.waitFor(() => expect(button(`${emoji}, 1`)).toBeDefined());
    }

    await messageAction(60, "Reply");
    await vi.waitFor(() => expect(button("Cancel reply")).toBeDefined());
    refusing = true;
    await fill("Message", "Paid today");
    await press("Send");
    await vi.waitFor(() => expect({ composer: composer(), replying: button("Cancel reply") !== undefined }).toEqual({ composer: "Paid today", replying: true }));
    expect(world.telegram.sent).toEqual([]);

    await press("@durov");
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-conversation]")?.textContent).toContain("Couldn’t open @durov"));

    await press("Back to chats");
    await vi.waitFor(() => expect(searchField()).toBe("invoice"));
    expect(shownText()).not.toContain("No one by that name on Telegram.");
    await hardware("back");
    await vi.waitFor(() => expect({ field: searchField(), listed: button(/^Bea/) !== undefined }).toEqual({ field: "", listed: true }));
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "The open chat is read again when its row in the list names a newer message than the chat shows"; spec/app/home/cards.md, "Telegram, Slack and Signal show unread counts and up to two previews only for connected accounts with unread rows, and label stale data"
  it("keeps the reply while messages arrive, sends one message after another, reports the chat in front and counts every chat behind a filter", async () => {
    const world = signedInWorld(1_700_001_200_000);
    world.telegram.historyPageSize = 3;
    world.telegram.chats = [chat("user:2", "Alex"), chat("user:3", "Bea")];
    world.telegram.messages.set("user:2", [5, 4, 3, 2, 1].map((id) => message(id, "user:2", `Line ${id}`)));
    const { agent } = services(world);
    let held: PromiseWithResolvers<void> | undefined;
    const failing = new Set<string>();
    const { alpha } = await openOver(fakeWorld(world, { agent: async (request) => {
      const { pathname, searchParams } = new URL(request.url);
      if (pathname === "/api/telegram/account/send") await held?.promise;
      if (searchParams.get("cursor") && failing.delete(pathname)) return new Response(null, { status: 503 });
      return agent(request);
    } }), only("home", "view:Telegram"), world);
    const release = () => drawn(() => held?.resolve());
    const composer = () => document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message"]')?.value;
    world.telegram.chatsPageSize = 1;
    await enterTelegram(alpha);
    await press("Load more");
    await vi.waitFor(() => expect(button(/^Bea/)).toBeDefined());
    failing.add("/api/telegram/account/chats");
    await later(alpha, 5000);
    await vi.waitFor(() => expect(failing.size).toBe(0));
    await later(alpha, 5000);
    await vi.waitFor(() => expect([button(/^Alex/), button(/^Bea/)]).not.toContain(undefined));
    delete world.telegram.chatsPageSize;
    await press(/^Alex/);
    await press("Load older messages");
    await vi.waitFor(() => expect(shownText()).toContain("Line 1"));
    await drawn(() => document.querySelector<HTMLElement>('[data-message-id="1"] [data-alpha-bubble="incoming"]')?.click());
    await drawn(() => [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((one) => one.textContent === "Reply")?.click());
    await vi.waitFor(() => expect(button("Cancel reply")).toBeDefined());

    const arrived = message(6, "user:2", "Line 6");
    world.telegram.messages.set("user:2", [arrived, ...(world.telegram.messages.get("user:2") ?? [])]);
    world.telegram.chats = world.telegram.chats.map((one) => one.chat === "user:2" ? { ...one, lastMessage: arrived } : one);
    failing.add("/api/telegram/account/history");
    await later(alpha, 5000);
    await vi.waitFor(() => expect(shownText()).toContain("Line 6"));
    expect(failing.size).toBe(0);
    await later(alpha, 5000);
    await vi.waitFor(() => expect({ replying: button("Cancel reply") !== undefined, older: shownText().includes("Line 1") }).toEqual({ replying: true, older: true }));

    held = Promise.withResolvers();
    await fill("Message", "one");
    await press("Send");
    await fill("Message", "two");
    expect({ draft: composer(), disabled: button("Send")?.disabled }).toEqual({ draft: "two", disabled: true });
    await release();
    await vi.waitFor(() => expect(button("Send")?.disabled).toBe(false));
    held = Promise.withResolvers();
    await press("Send");
    await press("Back to chats");
    expect(document.querySelector("[data-alpha-telegram-conversation]")).not.toBeNull();
    await hardware("back");
    await hardware("home");
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.length === 0);
    await release();
    await enterTelegram(alpha);
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-conversation]")).toBeNull());
    expect(world.telegram.messages.get("user:2")?.slice(0, 2).map((one) => [one.text, one.replyTo])).toEqual([["two", undefined], ["one", 1]]);

    await press(/^Alex/);
    await vi.waitFor(() => expect(world.telegram.fronts.at(-1)).toBe("user:2"));
    const reported = world.telegram.fronts.length;
    await later(alpha, 5000);
    await vi.waitFor(() => expect(world.telegram.fronts.slice(reported)).toContain("user:2"));
    await seen(false);
    await vi.waitFor(() => expect(world.telegram.fronts.at(-1)).toBe(""));
    await seen(true);
    await vi.waitFor(() => expect(world.telegram.fronts.at(-1)).toBe("user:2"));
    await press("Back to chats");

    await press("Archived");
    await vi.waitFor(() => expect(shownText()).toContain("No chats"));
    world.telegram.chats = world.telegram.chats.map((one) => one.chat === "user:3" ? { ...one, unread: 3, lastMessage: message(9, "user:3", "Lunch?") } : one);
    await goHome(alpha);
    await vi.waitFor(() => expect(alpha.runtime.runSync(Effect.map(MessagingBridge, (bridge) => bridge.snapshot().cards.Telegram)))
      .toEqual({ connected: true, unread: 3, mentions: 0, rows: [{ title: "Bea", detail: "Lunch?" }], current: true }));
  });

  it("exits the loading spinner with a retry state when the agent is unreachable and hides the dead root back button in standalone mode", async () => {
    const world = { ...scene(), phone: true };
    world.telegram.unreachable = true;
    const surface = { mode: "app", view: "Telegram" } as const;
    await openOver(fakeWorld(world), mountsFor(surface, mounts), { surface, world });
    await vi.waitFor(() => expect(shownText()).toContain("Telegram unreachable"));
    expect(document.querySelector('[aria-label="Loading Telegram"]')).toBeNull();
    expect(button("Try again")).toBeDefined();
    expect(button(/^Back/)).toBeUndefined();

    world.telegram.unreachable = false;
    await press("Try again");
    await vi.waitFor(() => expect(shownText()).toContain("Sign in to Telegram"));
    expect(shownText()).not.toContain("Telegram unreachable");
    expect(button(/^Back/)).toBeUndefined();
  });
});
