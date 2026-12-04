// @vitest-environment happy-dom
import { telegramMediaMaxBytes, type TelegramChat, type TelegramMediaData, type TelegramMessage } from "@elizaos/plugin-telegram-client";
import { Effect } from "effect";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { waiting } from "../src/home/waiting.vibe";
import { MessagingBridge } from "../src/messaging/bridge.vibe";
import { type TimelineRuntime, useChatScroll } from "../src/messaging/timeline.tsx";
import { TelegramDesk } from "../src/telegram/desk.vibe";
import { MiniAppSheet } from "../src/telegram/MiniAppSheet.tsx";
import type { TelegramBotCallbackAnswer, TelegramMessageEntity } from "../src/telegram/stage3.ts";
import { button, choose, closeAll, drawn, fill, goHome, hardware, later, only, open, pick, press, pressOnTop, shownText, underAct, until } from "./alpha.tsx";
import { tapNotice } from "./fakes/messaging.ts";
import { scene } from "./fakes/scene.ts";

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
  world.telegram.status = {
    ...world.telegram.status,
    auth: { ...world.telegram.status.auth, stage: "Authenticated", account: 1, credentialRev: 1 },
    user: world.telegram.me,
  };
  return world;
};
const openTelegramChat = async (world: ReturnType<typeof signedInWorld>, title: string) => {
  const opened = await open(world, only("home", "view:Telegram"));
  await drawn(() => opened.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
  await vi.waitFor(() => expect(shownText()).toContain(title));
  await press(new RegExp(`^${title}`));
  return opened;
};

describe('Telegram (spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "Story: Sign in to Telegram again now that my agent holds it"; spec/app/telegram/index.md, "Story: Open Telegram from its notice")', () => {
  it("erases the phone's own session, signs in through the agent with a code and a password, reads, writes, decides the agent's proposal, opens what a notice is about and signs out", async () => {
    const world = { ...scene(), phone: true, now: 1_700_000_100_000 };
    world.secrets.set("messaging-sessions:telegram:v2", JSON.stringify("an old session"));
    world.telegram.password = "hunter2";
    world.telegram.served = false;
    world.telegram.chats = [chat("user:2", "Alex", { username: "alex_dev", unread: 2, lastMessage: message(2, "user:2", "Dinner at 7?") }), chat("channel:9", "News", { kind: "BroadcastChannel", canPost: false })];
    world.telegram.messages.set("user:2", [message(2, "user:2", "Dinner at 7?", { replyTo: 1 }), message(1, "user:2", "Hi!")]);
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
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "admit", image: true, contacts: false }))));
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
    await pressOnTop("Sign out");
    await vi.waitFor(() => expect(shownText()).toContain("Sign in to Telegram"));
    expect(world.telegram.status.auth.stage).toBe("SignedOut");
  });

  it("uses the right country code and lets the owner retry when a QR code expires", async () => {
    const world = { ...scene(), phone: true, now: 1_700_000_200_000 };
    const { alpha } = await open(world, only("home", "view:Telegram"));
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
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

  it("clears the New chat input when dismissed without submitting", async () => {
    const world = signedInWorld(1_700_000_300_000);
    const { alpha } = await open(world, only("home", "view:Telegram"));
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
    await vi.waitFor(() => expect(shownText()).toContain("No chats"));

    await choose("Telegram options", "New chat");
    await vi.waitFor(() => expect(document.querySelector<HTMLInputElement>("#telegram-person")).not.toBeNull());
    await fill("Username or phone number", "@abandoned");
    expect(document.querySelector<HTMLInputElement>("#telegram-person")?.value).toBe("@abandoned");

    await pressOnTop("Close new chat");
    await vi.waitFor(() => expect(document.querySelector<HTMLInputElement>("#telegram-person")).toBeNull());

    await choose("Telegram options", "New chat");
    await vi.waitFor(() => expect(document.querySelector<HTMLInputElement>("#telegram-person")).not.toBeNull());
    expect(document.querySelector<HTMLInputElement>("#telegram-person")?.value).toBe("");
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("shows waiting proposals inside an open conversation and approves or declines them in place", async () => {
    const world = signedInWorld(1_700_000_400_000);
    world.telegram.chats = [chat("user:2", "Alex", { username: "alex_dev", lastMessage: message(1, "user:2", "Hi!") })];
    world.telegram.messages.set("user:2", [message(1, "user:2", "Hi!")]);
    const { alpha } = await open(world, only("home", "view:Telegram"));
    const desk = <A,>(work: (one: TelegramDesk.Shape) => Effect.Effect<A>) => drawn(() => alpha.runtime.runPromise(Effect.flatMap(TelegramDesk, work)));
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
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
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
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
    await drawn(() => alpha.runtime.runPromise(desk.signOut()));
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
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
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
  it("supports Stage 2 peer profiles with paginated members, own profile editing, forwarding, pinning, and media uploads with real sender metadata", async () => {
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
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
    await vi.waitFor(() => expect(shownText()).toContain("Launch Crew"));

    await press("Edit profile");
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-me-profile]")).not.toBeNull());
    await vi.waitFor(() => expect(document.querySelector<HTMLTextAreaElement>("#telegram-me-about")?.value).toBe("Building Alpha Phone"));
    await fill("First name", "Nubs");
    await fill("Last name", "Alpha");
    await fill("Bio", "Shipping Telegram Stage 2");
    await pressOnTop("Remove photo");
    await pressOnTop("Save profile");
    await vi.waitFor(() => expect(world.telegram.meProfileUpdates.length).toBe(1));
    expect(world.telegram.meProfileUpdates[0]).toEqual({
      lastName: "Alpha",
      about: "Shipping Telegram Stage 2",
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
  it("renders Stage 3 UTF-16 rich text entities, tap-to-reveal spoilers, code blocks, clickable mentions/commands/hashtags, and fallback parsing when entities are absent", async () => {
    const world = signedInWorld(1_700_001_000_000);
    const richBody = [
      "Bold Italic Under Strike Code Secret",
      "Quote line",
      "const ok = true;",
      "Read docs and badlink with @maya_lin /status #release",
    ].join("\n");
    const entity = (needle: string, type: TelegramMessageEntity["type"], extra: Partial<TelegramMessageEntity> = {}): TelegramMessageEntity => ({
      type,
      offset: richBody.indexOf(needle),
      length: needle.length,
      ...extra,
    });

    world.telegram.chats = [
      chat("chat:30", "Release Room", { kind: "GroupChat", lastMessage: message(12, "chat:30", "Plain text message") }),
      chat("user:4", "Maya Lin", { username: "maya_lin", lastMessage: message(1, "user:4", "Hi") }),
    ];
    world.telegram.profiles.set("user:4", {
      chat: "user:4",
      kind: "DirectMessage",
      title: "Maya Lin",
      username: "maya_lin",
      about: "Release engineer",
    });
    world.telegram.messages.set("chat:30", [
      message(12, "chat:30", "Plain text message", { from: "user:4", fromName: "Maya Lin" }),
      message(11, "chat:30", "Check https://alpha.example/docs @maya_lin /ping #beta", { from: "user:4", fromName: "Maya Lin" }),
      message(10, "chat:30", richBody, { from: "user:4", fromName: "Maya Lin" }),
    ]);
    world.telegram.stage3.set("chat:30:10", {
      entities: [
        entity("Bold", "bold"),
        entity("Italic", "italic"),
        entity("Under", "underline"),
        entity("Strike", "strike"),
        entity("Code", "code"),
        entity("Secret", "spoiler"),
        entity("Quote line", "blockquote"),
        entity("const ok = true;", "pre", { language: "ts" }),
        entity("docs", "textUrl", { url: "https://alpha.example/release" }),
        entity("badlink", "textUrl", { url: "javascript:alert(1)" }),
        entity("@maya_lin", "mention"),
        entity("/status", "botCommand"),
        entity("#release", "hashtag"),
      ],
    });

    const { alpha } = await openTelegramChat(world, "Release Room");
    await vi.waitFor(() => expect(document.querySelector('[data-message-id="10"] [data-alpha-telegram-rich-text]')).not.toBeNull());

    const msg10 = document.querySelector<HTMLElement>('[data-message-id="10"]');
    expect(msg10).not.toBeNull();
    expect(msg10!.querySelector("strong")?.textContent).toBe("Bold");
    expect(msg10!.querySelector("em")?.textContent).toBe("Italic");
    expect(msg10!.querySelector("del")?.textContent).toBe("Strike");
    expect(msg10!.querySelector("[data-telegram-blockquote]")?.textContent).toContain("Quote line");
    expect(msg10!.querySelector("[data-telegram-pre]")?.textContent).toContain("ts");
    expect(msg10!.querySelector("[data-telegram-pre]")?.textContent).toContain("const ok = true;");
    expect(msg10!.querySelector<HTMLAnchorElement>('a[href="https://alpha.example/release"]')?.textContent).toBe("docs");
    expect(msg10!.querySelector('a[href^="javascript:"]')).toBeNull();

    const spoiler = msg10!.querySelector<HTMLButtonElement>("[data-telegram-spoiler]");
    expect(spoiler).not.toBeNull();
    expect(spoiler!.getAttribute("data-telegram-spoiler")).toBe("hidden");
    await drawn(() => spoiler!.click());
    expect(spoiler!.getAttribute("data-telegram-spoiler")).toBe("revealed");
    expect(document.querySelector('[role="menu"][aria-label="Message actions"]')).toBeNull();

    const msg11 = document.querySelector<HTMLElement>('[data-message-id="11"]');
    expect(msg11).not.toBeNull();
    expect(msg11!.querySelector<HTMLAnchorElement>('a[href="https://alpha.example/docs"]')).not.toBeNull();
    expect(msg11!.querySelector('[data-telegram-entity="mention"]')?.textContent).toBe("@maya_lin");
    expect(msg11!.querySelector('[data-telegram-entity="botCommand"]')?.textContent).toBe("/ping");
    expect(msg11!.querySelector('[data-telegram-entity="hashtag"]')?.textContent).toBe("#beta");

    const msg12 = document.querySelector<HTMLElement>('[data-message-id="12"]');
    expect(msg12).not.toBeNull();
    expect(msg12!.querySelector("[data-alpha-telegram-rich-text]")).toBeNull();
    expect(msg12!.textContent).toContain("Plain text message");

    const mentionBtn = msg10!.querySelector<HTMLButtonElement>('[data-telegram-entity="mention"]');
    expect(mentionBtn).not.toBeNull();
    await drawn(() => mentionBtn!.click());
    await vi.waitFor(() => expect(shownText()).toContain("Release engineer"));
    await pressOnTop("Close profile");
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-profile-sheet]")).toBeNull());

    const cmdBtn = msg10!.querySelector<HTMLButtonElement>('[data-telegram-entity="botCommand"]');
    expect(cmdBtn).not.toBeNull();
    await drawn(() => cmdBtn!.click());
    await vi.waitFor(() => expect(world.telegram.sent.some((one) => one.chat === "chat:30" && one.text === "/status")).toBe(true));

    const hashBtn = msg10!.querySelector<HTMLButtonElement>('[data-telegram-entity="hashtag"]');
    expect(hashBtn).not.toBeNull();
    await drawn(() => hashBtn!.click());
    await later(alpha, 350);
    await vi.waitFor(() => expect(document.querySelector<HTMLInputElement>('input[aria-label="Search in chat"]')?.value).toBe("#release"));
    expect(world.telegram.searched).toContain("#release");
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("renders Telegram Stage 3 WebPage link preview embeds with cached thumbnails and drops unsafe preview URLs", async () => {
    const thumbJpeg = "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBAUEBAYFBQUGBgYHCQ4JCQgICRINDQoOFRIWFhUSFBQXGiEcFxgfGRQUHScdHyIjJSUlFhwpLCgkKyEkJST/2wBDAQYGBgkICREJCREkGBQYJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCT/wAARCAAQABADASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAb/xAAWEAADAAAAAAAAAAAAAAAAAAAAFWL/xAAVAQEBAAAAAAAAAAAAAAAAAAAFBv/EABURAQEAAAAAAAAAAAAAAAAAAAAT/9oADAMBAAIRAxEAPwClTSE0lymkJpKK4Sb/2Q==";
    const world = signedInWorld(1_700_001_100_000);
    world.telegram.chats = [
      chat("channel:9", "Alpha Releases", { kind: "BroadcastChannel", canPost: false, lastMessage: message(21, "channel:9", "Release notes live") }),
    ];
    world.telegram.messages.set("channel:9", [
      message(21, "channel:9", "Unsafe preview check"),
      message(20, "channel:9", "Read the announcement at https://alpha.example/v1383"),
    ]);
    world.telegram.stage3.set("channel:9:20", {
      webPage: {
        url: "https://alpha.example/v1383",
        siteName: "Alpha Blog",
        title: "Alpha Phone v1383 Release Notes",
        description: "Wireless launcher updates and Telegram Stage 3 rich embeds.",
        photo: { kind: "photo", id: "901", mime: "image/jpeg", size: 298, width: 320, height: 320 },
      },
    });
    world.telegram.stage3.set("channel:9:21", {
      webPage: {
        url: "javascript:alert(1)",
        siteName: "Bad",
        title: "Should Never Render",
      },
    });
    world.telegram.media.set("channel:9:20@901", { mime: "image/jpeg", base64: thumbJpeg });

    await openTelegramChat(world, "Alpha Releases");

    await vi.waitFor(() => expect(document.querySelector('[data-message-id="20"] [data-alpha-telegram-webpage]')).not.toBeNull());
    const embed = document.querySelector<HTMLAnchorElement>('[data-message-id="20"] [data-alpha-telegram-webpage]');
    expect(embed).not.toBeNull();
    expect(embed!.href).toBe("https://alpha.example/v1383");
    expect(embed!.textContent).toContain("Alpha Blog");
    expect(embed!.textContent).toContain("Alpha Phone v1383 Release Notes");
    expect(embed!.textContent).toContain("Wireless launcher updates");
    await vi.waitFor(() => {
      const thumb = embed!.querySelector<HTMLImageElement>("img");
      expect(thumb?.src).toBe(`data:image/jpeg;base64,${thumbJpeg}`);
    });
    expect(world.telegram.mediaReads).toContain("channel:9:20@901");
    expect(document.querySelector('[data-message-id="21"] [data-alpha-telegram-webpage]')).toBeNull();
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("drives interactive Bot Inline Keyboards with loading spinner and toast/alert answers, Reply Keyboard tray, and / Bot Command menu", async () => {
    const world = signedInWorld(1_700_001_200_000);
    const heldCallback = Promise.withResolvers<TelegramBotCallbackAnswer>();
    world.telegram.chats = [
      chat("user:88", "DeployBot", { username: "deploy_bot", lastMessage: message(31, "user:88", "Pick an action") }),
    ];
    world.telegram.botCommands.set("user:88", [
      { command: "start", description: "Open main menu" },
      { command: "balance", description: "Show wallet balance" },
      { command: "deploy", description: "Trigger staging rollout" },
    ]);
    world.telegram.messages.set("user:88", [
      message(31, "user:88", "Pick an action from the keyboard"),
      message(30, "user:88", "Staging build ready for confirmation"),
    ]);
    world.telegram.stage3.set("user:88:30", {
      replyMarkup: {
        kind: "inline",
        rows: [
          [
            { kind: "callback", text: "Approve", data: "YXBwcm92ZQ==" },
            { kind: "callback", text: "Details", data: "ZGV0YWlscw==" },
          ],
          [
            { kind: "url", text: "Build Logs", url: "https://builds.example.com/run/42" },
            { kind: "switchInline", text: "Share", query: "staging-42", samePeer: true },
          ],
        ],
      },
    });
    world.telegram.stage3.set("user:88:31", {
      replyMarkup: {
        kind: "keyboard",
        rows: [["Check status", "Rollback"]],
        singleUse: true,
        placeholder: "Choose bot command",
      },
    });
    world.telegram.botCallbackReply = ({ data }) => (
      data === "YXBwcm92ZQ=="
        ? heldCallback.promise
        : { alert: true, message: "Maintenance window active until 18:00 UTC." }
    );

    await openTelegramChat(world, "DeployBot");

    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-inline-keyboard]")).not.toBeNull());
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-reply-keyboard]")).not.toBeNull());
    expect(document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message"]')?.placeholder).toBe("Choose bot command");

    const approveBtn = [...document.querySelectorAll<HTMLButtonElement>('[data-telegram-inline-btn="callback"]')]
      .find((one) => one.textContent?.includes("Approve"));
    expect(approveBtn).toBeDefined();
    await drawn(() => approveBtn!.click());
    await vi.waitFor(() => expect(approveBtn!.querySelector('[role="status"]')).not.toBeNull());
    await drawn(() => heldCallback.resolve({ alert: false, message: "Rollout approved" }));
    await vi.waitFor(() => expect(shownText()).toContain("Rollout approved"));
    expect(world.telegram.botCallbacks[0]).toEqual({ chat: "user:88", message: 30, data: "YXBwcm92ZQ==" });

    const detailsBtn = [...document.querySelectorAll<HTMLButtonElement>('[data-telegram-inline-btn="callback"]')]
      .find((one) => one.textContent?.includes("Details"));
    expect(detailsBtn).toBeDefined();
    await drawn(() => detailsBtn!.click());
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-bot-alert]")?.textContent).toContain("Maintenance window active"));
    await pressOnTop("OK");
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-bot-alert]")).toBeNull());

    const shareBtn = document.querySelector<HTMLButtonElement>('[data-telegram-inline-btn="switchInline"]');
    expect(shareBtn).not.toBeNull();
    await drawn(() => shareBtn!.click());
    await vi.waitFor(() => expect(document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message"]')?.value).toBe("@deploy_bot staging-42"));

    await press("Check status");
    await vi.waitFor(() => expect(world.telegram.sent.some((one) => one.chat === "user:88" && one.text === "Check status")).toBe(true));
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-reply-keyboard]")).toBeNull());

    await vi.waitFor(() => expect(button("/ Commands")).toBeDefined());
    await fill("Message", "/ba");
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-bot-commands]")?.textContent).toContain("/balance"));
    expect(document.querySelector("[data-alpha-telegram-bot-commands]")?.textContent).not.toContain("/deploy");
    const balanceItem = [...document.querySelectorAll<HTMLButtonElement>('[data-alpha-telegram-bot-commands] [role="menuitem"]')]
      .find((one) => one.textContent?.includes("/balance"));
    expect(balanceItem).toBeDefined();
    await drawn(() => balanceItem!.click());
    await vi.waitFor(() => expect(world.telegram.sent.some((one) => one.chat === "user:88" && one.text === "/balance")).toBe(true));
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("opens verified https:// Mini Apps in a sandboxed MiniAppSheet and strictly blocks javascript:, data:, file:, and http: URLs", async () => {
    const world = signedInWorld(1_700_001_300_000);
    world.telegram.chats = [
      chat("user:90", "WalletBot", { username: "wallet_bot", lastMessage: message(40, "user:90", "Open your dashboard") }),
    ];
    world.telegram.messages.set("user:90", [
      message(40, "user:90", "Open your dashboard"),
    ]);
    world.telegram.stage3.set("user:90:40", {
      replyMarkup: {
        kind: "inline",
        rows: [[{ kind: "webApp", text: "Open Dashboard", url: "https://wallet.example.com/app" }]],
      },
    });
    let nextWebAppUrl = "https://wallet.example.com/session?token=ok";
    world.telegram.webAppReply = () => nextWebAppUrl;

    await openTelegramChat(world, "WalletBot");
    await vi.waitFor(() => expect(document.querySelector('[data-telegram-inline-btn="webApp"]')).not.toBeNull());

    const webAppBtn = document.querySelector<HTMLButtonElement>('[data-telegram-inline-btn="webApp"]');
    expect(webAppBtn).not.toBeNull();
    await drawn(() => webAppBtn!.click());
    await vi.waitFor(() => {
      const frame = document.querySelector<HTMLIFrameElement>("[data-alpha-telegram-miniapp] iframe");
      expect(frame?.getAttribute("src")).toBe("https://wallet.example.com/session?token=ok");
      expect(frame?.getAttribute("sandbox")).toContain("allow-scripts");
      expect(frame?.getAttribute("sandbox")).not.toContain("allow-same-origin");
    });
    expect(world.telegram.webAppRequests[0]).toEqual({ chat: "user:90", url: "https://wallet.example.com/app" });
    await pressOnTop("Close mini app");
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-miniapp]")).toBeNull());

    nextWebAppUrl = "javascript:alert(1)";
    await drawn(() => webAppBtn!.click());
    await vi.waitFor(() => expect(shownText()).toContain("Runtime refused the request"));
    expect(document.querySelector("[data-alpha-telegram-miniapp] iframe")).toBeNull();
    await pressOnTop("Close mini app");
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-miniapp]")).toBeNull());

    const host = document.body.appendChild(document.createElement("div"));
    const root = createRoot(host);
    try {
      for (const unsafeUrl of ["javascript:alert(1)", "data:text/html,<h1>pwn</h1>", "file:///etc/passwd", "http://insecure.example.com/app"]) {
        await drawn(() => root.render(<MiniAppSheet session={{ title: "Untrusted", url: unsafeUrl }} onClose={() => undefined} />));
        await vi.waitFor(() => expect(document.querySelector("[data-alpha-telegram-miniapp-blocked]")).not.toBeNull());
        expect(document.querySelector("[data-alpha-telegram-miniapp] iframe")).toBeNull();
      }
    } finally {
      await drawn(() => root.unmount());
      host.remove();
    }
  });
});
