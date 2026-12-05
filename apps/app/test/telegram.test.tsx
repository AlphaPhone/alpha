// @vitest-environment happy-dom
import { telegramMediaMaxBytes, type TelegramChat, type TelegramMediaData, type TelegramMessage } from "@elizaos/plugin-telegram-client";
import { Effect } from "effect";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { screenShown } from "../src/assistant/screen-control.vibe";
import { waiting } from "../src/home/waiting.vibe";
import { MessagingBridge } from "../src/messaging/bridge.vibe";
import { type TimelineRuntime, useChatScroll } from "../src/messaging/timeline.tsx";
import { TelegramDesk } from "../src/telegram/desk.vibe";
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
    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    expect(screenShown("telegram", 1, false, true)).toBeUndefined();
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
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
    await vi.waitFor(() => expect(shownText()).toContain("Top dialog"));
    await later(alpha, 50);
    expect(shownText()).not.toContain("Nub Catch Bot");

    await press("Load more");
    await vi.waitFor(() => expect(shownText()).toContain("Nub Catch Bot"));
    await press(/^Nub Catch Bot/);
    await vi.waitFor(() => expect(shownText()).toContain("Daily catch"));
    expect(document.querySelector("h1")?.textContent).toBe("Nub Catch Bot");
    expect(shownText()).toContain("@nubcatchbot");

    await desk((one) => one.look());
    await vi.waitFor(() => {
      const current = alpha.runtime.runSync(Effect.map(TelegramDesk, (d) => d.shown.get()));
      expect(current.list.chats.map((one) => one.chat)).toEqual(["user:2"]);
    });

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
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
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
  });
});
