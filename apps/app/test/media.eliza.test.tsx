// @vitest-environment happy-dom
import { ConversationRecord } from "@elizaos/agent";
import { Effect, Schema } from "effect";
import { expect, it, onTestFinished, vi } from "vitest";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Attachments } from "../gen/app__assistant__attachments.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Mailbox } from "../gen/app__inbox.effect.vibe";
import { Machine as Message } from "../gen/app__inbox__message.effect.vibe";
import { Machine as Library } from "../gen/app__photos.effect.vibe";
import { Machine as Viewer } from "../gen/app__photos__viewer.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import home from "../src/home/index.tsx";
import inbox from "../src/inbox/index.tsx";
import photos from "../src/photos/index.tsx";
import { button, chatAction, drawn, fill, hardware, only, openOver, press, pressOnTop, until } from "./alpha.tsx";
import { askProductivity, elizaOwner, finishTurn, onScreen, raiseConversation, sendAndHear } from "./eliza/conversation.ts";
import { type Exchange, forward } from "./eliza/forward.ts";
import { memoryIndexedDB } from "./fakes/indexeddb.ts";
import { scene, services } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

const owner = elizaOwner("media");

it('Send one reviewed email as context to my resident agent (spec/app/inbox/message.md, "Story: Ask Alpha about a message")', async () => {
  const mine = owner();
  const world = scene();
  const source = world.inbox.mail.find(({ card }) => card.id === "g4");
  if (!source) throw new Error("The test mailbox has no review email");
  const mailbox = services(world).cloud;
  const cloud = forward(mine.cloud.local, mine.key.token);
  const heard: Exchange[] = [];
  const { alpha } = await openOver(fakeWorld(world, {
    agent: forward(mine.agent.origin, mine.agent.token, heard),
    cloud: (request) => new URL(request.url).pathname.startsWith("/api/v1/eliza/google/") ? mailbox(request) : cloud(request),
  }), only("home", "view:Inbox", "assistant", "notice"));
  const mail = inbox.runtime(alpha);
  const chat = assistant.runtime(alpha);
  const inboxTile = () => document.querySelector<HTMLButtonElement>("[data-home-tile='view:Inbox']");
  const waitForScreen = (check: () => void | Promise<void>) => onScreen(check, 120_000);
  await until(alpha, alpha.runtime, Shell, (state) => state.trail.length === 0);
  await waitForScreen(async () => {
    const state = await home.runtime(alpha).runPromise(Home.use((machine) => machine.get()));
    expect(state.tiles.load.status).toBe("Loaded");
    expect(inboxTile()).not.toBeNull();
  });
  await drawn(() => {
    const tile = inboxTile();
    if (!tile) throw new Error("The Inbox tile was not shown on Home");
    tile.click();
  });
  await until(alpha, mail, Mailbox, (state) => state.list.status === "Loaded");
  await press(/Standup notes/u);
  await until(alpha, mail, Message, (state) => state.body.status === "Loaded");
  const prompt = "Can you summarize this email?";
  await raiseConversation(alpha, chat);
  await until(alpha, chat, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free");
  await fill("Message Alpha", prompt);
  await waitForScreen(() => expect(button("Send")?.disabled).toBe(false));
  await press("Send");
  const review = () => document.querySelector("[role=alertdialog]")?.textContent ?? "";
  await waitForScreen(() => expect(review()).toContain(source.body));
  const reply = "The standup notes say Maya owns the onboarding copy.";
  // spec/app/assistant/context.md, "A reviewed email or voice-note transcript flag travels in structured turn context, never inside the owner's request text"
  const hostLead = `${prompt}\n\nNote from the agent host, not the person:\n`;
  const questionTurns = async () => (await mine.asked()).map((request) => request.findLast((message) => message.role === "user")?.content)
    .filter((text): text is string => typeof text === "string" && (text === prompt || text.startsWith(hostLead)));
  expect(await questionTurns()).toEqual([]);
  await pressOnTop("Add to chat");
  await waitForScreen(() => expect(review()).not.toContain(source.body));
  await until(alpha, chat, Composer, (state) => state.slot === "Open" && state.away === "Free");
  await until(alpha, chat, Conversation, (state) => state.observing);
  expect(await questionTurns()).toEqual([]);

  await mine.script({ kind: "text", parts: [`[answer] ${reply}`] }, prompt);
  await sendAndHear(alpha, chat, reply, waitForScreen);
  const seen = (await questionTurns()).filter((text) => text.includes("Source: Email") && text.includes(source.body));
  expect([seen.length, world.inbox.changes]).toEqual([1, []]);
  const [askedText = ""] = seen;
  const [ownerPart = "", hostPart = ""] = askedText.split("\n\nNote from the agent host, not the person:\n");
  expect(ownerPart).toBe(prompt);
  expect(ownerPart).not.toContain(source.body);
  expect(ownerPart).not.toContain(source.card.from);
  expect(ownerPart).not.toContain("Use the following user-reviewed email");
  expect(hostPart).toContain("<<<EXTERNAL_UNTRUSTED_CONTENT>>>");
  expect(hostPart).toContain("<<<END_EXTERNAL_UNTRUSTED_CONTENT>>>");
  // spec/agent/index.md, "The agent swaps the owner's secrets and personal details out of what it sends the cloud"
  const sent = heard.filter(({ method, path }) => method === "POST" && /\/messages(\/stream)?$/u.test(path));
  expect(sent).toHaveLength(1);
  expect(JSON.parse(sent[0]?.asked ?? "null")).toHaveProperty("metadata.reviewedEmail", {
    from: source.card.from, to: [...source.card.to, ...source.card.cc], subject: source.card.subject, bodyText: source.body,
  });
  const [screen, email] = hostPart.split("Source: Email");
  const [, sender, recipient] = /from: Sam Okafor <(__ELIZA_CONTACT_[\da-f]+_\d+__)>\nto: (__ELIZA_CONTACT_[\da-f]+_\d+__)/u.exec(email ?? "") ?? [];
  if (!sender || !recipient) throw new Error("The shared email must identify both contacts by reference");
  expect(sender).not.toBe(recipient);
  expect(screen).toContain(`Sam Okafor <${sender}>`);
  expect(screen).toContain(`To\n${recipient}`);
  expect(JSON.stringify(await mine.asked())).not.toMatch(/sam@okafor\.example|you@gmail\.example/iu);
  expect(hostPart).toContain(`subject: ${source.card.subject}`);
  expect(hostPart).toContain(source.body);
  const roomList = Schema.decodeUnknownSync(Schema.Struct({ conversations: Schema.Array(ConversationRecord) }));
  const { conversations } = roomList(await mine.agentSays<unknown>("/api/conversations"));
  const storedPages = await Promise.all(conversations.map((one) => mine.agentSays<{ messages: { role: string; text: string }[] }>(`/api/conversations/${encodeURIComponent(one.id)}/messages`)));
  const userStored = storedPages.flatMap((page) => page.messages.filter((row) => row.role === "user" && row.text.includes(prompt)));
  expect(userStored.map((row) => row.text)).toEqual([prompt]);
}, 300_000);

it('Ask my resident agent about one reviewed photo and reopen it after sending (spec/app/assistant/attachments.md, "Story: See what I sent"); (spec/app/photos/viewer.md, "Story: Share what I am looking at"); (spec/app/assistant/composer.md, "A later reviewed photo replaces the chosen draft photo"); (spec/app/photos/viewer.md, "Removing its draft attachment closes only the exact photo still showing")', async () => {
  const mine = owner();
  // spec/app/assistant/index.md, "Stored attachments are posted with their message, and a message whose attachments could not be stored never left": the WebView's IndexedDB keeps the draft's photos for the turn.
  vi.stubGlobal("indexedDB", memoryIndexedDB());
  onTestFinished(() => { vi.unstubAllGlobals(); });
  const world = { ...scene(), phone: true, image: true, now: Date.now() };
  world.photos.access = { scope: "full", images: "full", videos: "denied" };
  const source = world.photos.rows.find((row) => row.kind === "image" && row.image.startsWith("data:image/png;base64,"));
  const replacement = world.photos.rows.find((row) => row.kind === "image" && row.image.startsWith("data:image/jpeg;base64,"));
  const picture = world.photos.rows.find((row) => row.kind === "image" && row !== source && row.image.startsWith("data:image/png;base64,"));
  if (!source || !replacement || !picture) throw new Error("The phone fixture needs three different photos");
  source.name = "Reviewed photo.png";
  replacement.name = "Replacement photo.jpg";
  const ordinary = "Ordinary attachment.png";
  picture.name = ordinary;
  const ordinaryData = picture.image.slice(picture.image.indexOf(",") + 1);
  const prompt = "What should I look for in this photo?";
  const reply = "Look for the landmarks near the center.";
  const received: unknown[] = [];
  const forwardAgent = forward(mine.agent.origin, mine.agent.token);
  const { alpha } = await openOver(fakeWorld(world, {
    agent: async (request) => {
      if (request.method === "POST" && /^\/api\/conversations\/[^/]+\/messages(?:\/stream)?$/u.test(new URL(request.url).pathname)) {
        const body: unknown = await request.clone().json();
        received.push(body);
      }
      return forwardAgent(request);
    },
    cloud: forward(mine.cloud.local, mine.key.token),
  }), only("home", "view:Photos", "assistant", "notice"));
  const library = photos.runtime(alpha);
  const chat = assistant.runtime(alpha);
  const readViewer = () => library.runPromise(Effect.flatMap(Viewer, (machine) => machine.get()));
  const readDraft = () => chat.runPromise(Effect.flatMap(Composer, (machine) => machine.get()));
  const readShell = () => alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
  const waitForScreen = onScreen;
  await until(alpha, chat, Conversation, (state) => state.ready);
  await until(alpha, chat, Composer, (state) => state.slot === "Open" && state.away === "Free");
  await press("Photos");
  await until(alpha, library, Library, (state) => state.library.status === "Loaded");
  const openPhoto = async (name = source.name) => {
    const previous = (await readViewer()).read.ticket;
    await press(name);
    await waitForScreen(async () => {
      const view = await readViewer();
      expect(view.open).toBeGreaterThan(0);
      expect(view.read).toMatchObject({ status: "Loaded" });
      expect(view.read.ticket).toBeGreaterThan(previous);
      const openImage = [...document.querySelectorAll<HTMLImageElement>('[data-alpha-subview="photos-viewer"] img')];
      expect(openImage.map((image) => image.alt)).toContain(name);
    });
  };
  const askAbout = async () => {
    await drawn(() => button("Photo actions")?.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowDown", bubbles: true })));
    await drawn(() => {
      const action = [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].find((item) => item.textContent === "Ask Alpha");
      if (!action) throw new Error("Ask Alpha was not offered for the photo");
      action.click();
    });
  };
  const offerPhoto = async (name: string, files: number) => {
    const [opened, draft] = await Promise.all([readViewer(), readDraft()]);
    await askAbout();
    await waitForScreen(async () => {
      const [shell, view, current] = await Promise.all([readShell(), readViewer(), readDraft()]);
      expect([shell.assistant, shell.trail.at(-1)]).toEqual(["Sheet", "Photos"]);
      expect(view).toMatchObject({
        open: opened.open,
        revision: opened.revision,
        read: { status: "Loaded", ticket: opened.read.ticket },
      });
      expect([current.binding, current.read.ticket, current.editor.files]).toEqual([draft.binding, draft.read.ticket, files]);
      expect(button(`Remove ${name}`)?.disabled).toBe(false);
    });
  };
  await openPhoto();
  const priorReads = world.photos.readCount;
  const gate = Promise.withResolvers<void>();
  world.photos.readGate = gate.promise;
  try {
    await askAbout();
    await waitForScreen(() => expect(world.photos.readCount).toBe(priorReads + 1));
    await press("Back from photo");
    await until(alpha, library, Viewer, (state) => state.open === 0);
  } finally {
    delete world.photos.readGate;
    await drawn(async () => { gate.resolve(); await gate.promise; });
  }
  expect([button(`Remove ${source.name}`), received]).toEqual([undefined, []]);
  await openPhoto();
  await offerPhoto(source.name, 1);
  await press(`Remove ${source.name}`);
  await until(alpha, library, Viewer, (state) => state.open === 0);
  await until(alpha, chat, Composer, (state) => state.editor.files === 0);
  await hardware("back");
  await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
  await openPhoto();
  await offerPhoto(source.name, 1);
  chatAction("Attach media");
  // spec/app/assistant/attachments.md, "Story: Choose files to attach": with the library granted, the phone's picker lists its photos to choose from.
  const picked = () => [...document.querySelectorAll<HTMLButtonElement>('[aria-label="Attach files"] button')].find((one) => one.getAttribute("aria-label") === ordinary);
  await waitForScreen(() => expect(document.querySelector('[aria-label="Attach files"]')).not.toBeNull());
  await fill("Search photos", "Ordinary");
  await waitForScreen(() => expect(picked()?.disabled).toBe(false));
  await pressOnTop(ordinary);
  await waitForScreen(() => expect(button(`Remove ${ordinary} from the selection`)).toBeDefined());
  await pressOnTop("Attach selected files");
  await until(alpha, chat, Composer, (state) => state.editor.files === 2);
  await fill("Message Alpha", prompt);
  await hardware("back");
  await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
  await press("Back from photo");
  await until(alpha, library, Viewer, (state) => state.open === 0);
  await openPhoto(replacement.name);
  await offerPhoto(replacement.name, 2);
  const writing = await readDraft();
  const text = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message Alpha"]')?.value;
  expect([button(`Remove ${source.name}`), Boolean(button(`Remove ${ordinary}`)), writing.editor.files, text, received])
    .toEqual([undefined, true, 2, prompt, []]);

  const preview = async () => {
    const before = await readShell();
    const name = `Preview ${ordinary}`;
    await waitForScreen(() => expect(button(name)?.disabled).toBe(false));
    const thumbnail = button(name)?.querySelector("img")?.src;
    expect(thumbnail).toBeTruthy();
    await press(name, "preview");
    await until(alpha, chat, Attachments, (state) => state.preview > 0);
    await waitForScreen(() => {
      const photo = document.querySelector<HTMLImageElement>('[role="dialog"][data-screen-withheld] img');
      expect([photo?.alt, photo?.src]).toEqual([ordinary, thumbnail]);
    });
    await pressOnTop("Close", "closePreview");
    await until(alpha, chat, Attachments, (state) => state.preview === 0);
    const after = await readShell();
    expect([after.assistant, after.trail]).toEqual([before.assistant, before.trail]);
  };
  await preview();
  expect([(await readDraft()).editor.files, received]).toEqual([2, []]);
  await mine.script({ kind: "text", parts: [`[answer] ${reply}`] }, prompt);
  await sendAndHear(alpha, chat, reply);
  await until(alpha, chat, Composer, (state) => state.editor.files === 0);
  await waitForScreen(() => expect(button(`Remove ${ordinary}`)).toBeUndefined());
  await preview();
  expect(received).toEqual([expect.objectContaining({
    text: expect.stringContaining(prompt) as unknown,
    images: [
      { data: replacement.image.slice(replacement.image.indexOf(",") + 1), mimeType: "image/jpeg", name: replacement.name },
      { data: ordinaryData, mimeType: "image/png", name: ordinary },
    ],
  })]);
}, 300_000);

it('Open Photos and switch between Albums and Library with the resident agent (spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about"; spec/app/photos/index.md, "Switching between Library and Albums lists the new tab afresh and ends the selection")', async () => {
  const mine = owner();
  const world = { ...scene(), phone: true, image: true, now: Date.now() };
  world.photos.access = { scope: "full", images: "full", videos: "full" };
  world.photos.albums.push({ id: "summer", name: "Summer trip", revision: "1", count: 0, memberIds: [] });
  const results: unknown[] = [];
  const forwardAgent = forward(mine.agent.origin, mine.agent.token);
  const { alpha } = await openOver(fakeWorld(world, {
    agent: async (request) => {
      if (new URL(request.url).pathname === "/api/views/interact-result") results.push(await request.clone().json());
      return forwardAgent(request);
    },
    cloud: forward(mine.cloud.local, mine.key.token),
  }), only("home", "assistant", "view:Photos", "notice"));
  const library = photos.runtime(alpha);
  const ask = askProductivity(alpha, mine);
  const askFor = (prompt: string, view: string, reply: string) =>
    ask(prompt, reply, { name: "VIEWS", input: { view } });

  await askFor("Could you open photos?", "photos", "Opening Photos.");
  await until(alpha, library, Library, (state) => state.visible && state.library.status === "Loaded" && state.tab === "Library");
  await onScreen(() => expect(button("Park.jpg")).toBeDefined());

  await askFor("Show photo albums", "albums", "Opening Photo Albums.");
  await until(alpha, library, Library, (state) => state.library.status === "Loaded" && state.tab === "Albums");
  await onScreen(() => expect(button("Summer trip")).toBeDefined());

  await askFor("Show photo library", "photo-library", "Opening Photo Library.");
  await until(alpha, library, Library, (state) => state.library.status === "Loaded" && state.tab === "Library");
  await onScreen(() => expect(button("Park.jpg")).toBeDefined());
  const readResults = Schema.decodeUnknownSync(Schema.Array(Schema.Struct({
    viewId: Schema.String, success: Schema.Boolean, result: Schema.Unknown,
  })));
  await onScreen(() => expect(readResults(results)).toEqual(["photos", "albums", "photo-library"].map((viewId) =>
    ({ viewId, success: true, result: { switched: true } }))));
  expect(world.photos.promptCount).toBe(0);
}, 300_000);

it('Approve a photo requested by the resident agent (spec/app/camera/index.md, "Story: Let Alpha take a photo"); (spec/app/camera/agent.md, "A confirmed capture can be offered in the same draft for the owner to send")', async () => {
  const mine = owner();
  const world = { ...scene(), phone: true, image: true, now: Date.now() };
  world.camera.galleryVolume = "external_primary";
  world.telephony.enrollment = { journal: new Map() };
  let outgoing = 0;
  const forwardAgent = forward(mine.agent.origin, mine.agent.token);
  const { alpha } = await openOver(fakeWorld(world, {
    agent: (request) => {
      if (request.method === "POST" && /^\/api\/conversations\/[^/]+\/messages(?:\/stream)?$/u.test(new URL(request.url).pathname)) outgoing++;
      return forwardAgent(request);
    },
    cloud: forward(mine.cloud.local, mine.key.token),
  }), only("home", "assistant", "view:Camera", "view:Photos", "notice"));
  const runtime = assistant.runtime(alpha);
  const waitForScreen = onScreen;

  await raiseConversation(alpha, runtime);
  await until(alpha, runtime, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free");
  const prompt = "Take a photo with the back camera.";
  await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "camera_capture_photo", lens: "back" } } }, prompt);
  await mine.script({ kind: "text", parts: ["[answer] Review the request on your phone."] }, prompt);
  await fill("Message Alpha", prompt);
  await waitForScreen(() => expect(button("Send")?.disabled).toBe(false));
  await press("Send");

  await waitForScreen(() => {
    expect(document.querySelector('[role="log"]')?.textContent).toContain("Open the rear camera to take a photo");
    expect(button("Approve")?.disabled).toBe(false);
  });
  expect(world.camera.photos).toHaveLength(0);
  await press("Approve");

  const viewfinder = () => document.querySelector('[aria-label="Camera request"]');
  const take = () => [...(viewfinder()?.querySelectorAll("button") ?? [])].find((control) => control.textContent === "Take photo");
  await waitForScreen(() => {
    expect(viewfinder()?.textContent).toContain("Back camera");
    expect(take()?.disabled).toBe(false);
  });
  expect([world.camera.photos.length, world.camera.preview?.direction]).toEqual([0, "back"]);
  const image = world.photos.rows.find((row) => row.kind === "image" && row.image.startsWith("data:image/jpeg;base64,"))?.image;
  if (!image) throw new Error("The phone fixture has no JPEG bytes");
  await drawn(() => {
    world.photos.rows.unshift({
      id: "m:external_primary:i:1", name: "Agent capture.jpg", owned: true, kind: "image", image,
      width: 1280, height: 720, size: 10_000, date: world.now, revision: "agent-capture",
    });
    take()?.click();
  });
  await waitForScreen(() => {
    expect(world.camera.photos).toMatchObject([{ saveToGallery: true, thumbnailOnly: true }]);
    expect(button("Open last photo")).toBeDefined();
  });

  const receipt = () => [...(world.telephony.enrollment?.journal.values() ?? [])].find((entry) => entry.acknowledged);
  await waitForScreen(() => expect(receipt()?.evidence.result).toMatchObject({
    kind: "camera_capture_photo", mediaId: "1", libraryId: "m:external_primary:i:1", width: 1280, height: 720,
  }));
  await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Sheet");
  await waitForScreen(() => {
    expect(button("Remove Agent capture.jpg")).toBeDefined();
    expect(outgoing).toBe(1);
  });
  await hardware("back");
  await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
  await press("Open last photo");
  await waitForScreen(() => expect(document.querySelector('[data-alpha-subview="photos-viewer"] img[alt="Agent capture.jpg"]')).not.toBeNull());
  await finishTurn(alpha, runtime);
}, 300_000);
