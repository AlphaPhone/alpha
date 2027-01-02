// @vitest-environment happy-dom
import { ConversationRecord } from "@elizaos/agent";
import { Effect, Schema } from "effect";
import * as HttpClientRequest from "effect/http/HttpClientRequest";
import { expect, it } from "vitest";
import { Machine as Session } from "../gen/app__account__session.effect.vibe";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Chats } from "../gen/app__assistant__chats.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Ask } from "../gen/app__ask.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { Machine as Voice } from "../gen/app__voice.effect.vibe";
import * as Pages from "../gen/app__settings.effect.vibe";
import ask from "../src/ask/index.tsx";
import assistant from "../src/assistant/index.tsx";
import { Agent } from "../src/platform/agent.vibe";
import { untimed } from "../src/runtime/reactor.vibe";
import { Cloud } from "../src/platform/cloud.vibe";
import { askExample, askExampleLines, button, drawn, fill, only, openOver, press, until } from "./alpha.tsx";
import { elizaOwner, enrolledPhone, onScreen, raiseConversation, sendAndHear } from "./eliza/conversation.ts";
import { type Exchange, forward } from "./eliza/forward.ts";
import { elizaWorld } from "./eliza/world.vibe";
import { scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

const owner = elizaOwner("ask");

// spec/app/ask/index.md, "Story: Talk to my agent"
it("Talk to my agent, through eliza's agent and cloud (spec/app/ask/index.md, \"Story: Talk to my agent\")", async () => {
  const mine = owner();
  // spec/app/ask/index.md, "Story: Talk to my agent": the owner signs in by the code the cloud mails, and the device is given its key.
  expect([mine.key.mailed, mine.key.accountId === "", mine.agent.token === ""]).toEqual([expect.stringMatching(/^\d{6}$/), false, false]);
  const { alpha } = await openOver(elizaWorld(mine), askExample);
  const asking = ask.runtime(alpha);
  const balance = async () => (await alpha.runtime.runPromise(Effect.flatMap(Cloud, (cloud) => Effect.promise(() => cloud.client.snapshot())))).balance.usdMicros;
  expect(await balance()).toBe(mine.granted);

  // spec/app/ask/index.md, "The conversation is the one the agent names in answer to that opening, or none when it does not"
  await until(alpha, asking, Ask, (s) => s.conversation !== "");

  // spec/app/ask/index.md, "The owner says something only in a conversation, one turn at a time, and it is sent once"
  await mine.script({ kind: "text", parts: ["[answer] Hello ", "from ", "the cloud."] }, "Say hello.");
  await fill("Ask Alpha", "Say hello.");
  await press("Send");
  // spec/app/ask/index.md, "Only the turn under way is heard: its reply so far, then the whole reply, or that it did not finish"
  await until(alpha, asking, Ask, (s) => s.turn.outcome === "Confirmed");
  expect(askExampleLines()).toEqual(["Say hello.", "Hello from the cloud."]);
  const textOf = (value: unknown) => (typeof value === "string" ? value : "");
  const last = (await mine.asked()).findLast((messages) => /^Say hello\.(\n|$)/.test(textOf(messages[1]?.content)));
  expect([last?.length, last?.[0]?.role, textOf(last?.[0]?.content).includes(mine.system), last?.[1]?.role, /^Say hello\.(\n|$)/.test(textOf(last?.[1]?.content))])
    .toEqual([2, "system", true, "user", true]);
  expect(await balance()).toBeLessThan(mine.granted);

  // spec/app/ask/index.md, "The owner stops the reply under way once, and the agent is asked to stop that conversation's turn"
  await mine.script({ kind: "stall", first: "[answer] Thinking" }, "Take your time.");
  await fill("Ask Alpha", "Take your time.");
  await press("Send");
  await until(alpha, asking, Ask, (s) => s.reply === "Thinking");
  expect(Boolean(button("Send"))).toBe(false);
  await press("Stop");
  await until(alpha, asking, Ask, (s) => s.turn.outcome === "Refused");
  expect([askExampleLines(), document.querySelector("section[aria-label='Ask Alpha'] [role=alert]")?.textContent]).toEqual([["Say hello.", "Hello from the cloud.", "Take your time.", "Thinking"], "The reply stopped"]);
}, 300_000);

// spec/kit/read.md, "Story: Read from outside"
it("Read what my agent keeps, from eliza's agent with its modules loaded (spec/kit/read.md, \"Story: Read from outside\")", async () => {
  const mine = owner();
  const { alpha } = await openOver(elizaWorld(mine), []);
  const read = (route: string) => alpha.runtime.runPromise(Effect.flatMap(Agent, (agent) => agent.call(HttpClientRequest.get(route))));
  // spec/kit/read.md, "Only the newest ticket's answer is taken, once": each route an area reads answers at the pinned commit, through Alpha's own Agent service.
  expect(await read("/api/approvals")).toMatchObject({ approvals: [] });
  const noticePage = Schema.decodeUnknownSync(Schema.Struct({ nativeEpoch: Schema.NonEmptyString }));
  expect(noticePage(await read("/api/notifications?nativeTransport=true")).nativeEpoch).not.toBe("");
  expect(await read("/api/scheduled-tasks?ownerVisibleOnly=1")).toEqual({ tasks: [expect.objectContaining({ kind: "personal-assistant.checkin", state: { status: "scheduled" } })] });
  expect(await read("/api/triggers")).toEqual({ triggers: [] });
  expect(await read("/api/tasks/current")).toEqual({ task: null });
  expect(await read("/api/client-devices/capabilities")).toMatchObject({ protocol: 1 });
  const found = await read("/api/conversations/messages/search?q=hello") as { results: { text: string }[] };
  expect(found.results.map((one) => one.text)).toContain("Say hello.");
  expect((await alpha.runtime.runPromise(Effect.flatMap(Cloud, (cloud) => Effect.promise(() => cloud.client.account())))).email).toBe("ask@alpha.test");
  const { conversations } = await read("/api/conversations") as { conversations: { id: string }[] };
  const { messages } = await read(`/api/conversations/${conversations[0]?.id}/messages`) as { messages: { role: string; text: string }[] };
  expect(messages.slice(0, 2)).toEqual([expect.objectContaining({ role: "user", text: "Say hello." }), expect.objectContaining({ role: "assistant", text: "Hello from the cloud." })]);
}, 300_000);

it('Ask and stop a reply from Home through the real resident and cloud (spec/app/assistant/index.md, "Story: Ask Alpha something"); (spec/app/assistant/index.md, "Story: Stop a reply")', async () => {
  const mine = owner();
  const { alpha } = await openOver(elizaWorld(mine), only("home", "assistant", "view:Settings", "settings/activity"));
  const runtime = assistant.runtime(alpha);
  const roomList = Schema.decodeUnknownSync(Schema.Struct({ conversations: Schema.Array(ConversationRecord) }));
  const rooms = async () => roomList(await mine.agentSays<unknown>("/api/conversations")).conversations;
  const balance = async () => (await alpha.runtime.runPromise(Effect.flatMap(Cloud, (cloud) => Effect.promise(() => cloud.client.snapshot())))).balance.usdMicros;
  const rendered = () => Array.from(document.querySelectorAll("[role=log] [data-alpha-message-text]"), (row) => row.textContent);
  const waitForScreen = (check: () => void | Promise<void>) => onScreen(check, 20_000);
  const send = async (text: string) => {
    await until(alpha, runtime, Composer, (state) => state.slot === "Open" && state.away === "Free" && !state.marked && !state.unsettled);
    await fill("Message Alpha", text);
    await waitForScreen(() => expect(button("Send")?.disabled).toBe(false));
    await press("Send");
  };
  const before = await rooms();
  const beforeBalance = await balance();

  await raiseConversation(alpha, runtime);
  await until(alpha, runtime, Composer, (state) => state.binding.owner > 0 && state.slot === "Open");

  // spec/app/assistant/chats.md, "The list of conversations is read whenever it is shown"
  await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Settings" })));
  await alpha.runtime.runPromise(Effect.flatMap(Pages.Machine, (pages) => pages.send({ type: "openSection", page: "About" })));
  await alpha.runtime.runPromise(Effect.flatMap(Pages.Machine, (pages) => pages.send({ type: "open", page: "Activity" })));
  await waitForScreen(() => expect(button("New conversation")?.disabled).toBe(false));
  await press("New conversation");
  await until(alpha, runtime, Chats, (state) => state.chosen > 0 && state.make.outcome === "Confirmed" && state.page.status === "Loaded");
  await until(alpha, runtime, Composer, (state) => state.binding.conversation > 0 && state.slot === "Open");
  const opened = await rooms();
  const added = opened.filter((room) => before.every((previous) => previous.id !== room.id));
  expect(added).toHaveLength(1);
  const [record] = added;
  if (!record) throw new Error("The agent did not return the new conversation");
  const messagePage = Schema.decodeUnknownSync(Schema.Struct({
    messages: Schema.Array(Schema.Struct({ role: Schema.Literals(["user", "assistant"]), text: Schema.String })),
  }));
  const transcript = async () => messagePage(await mine.agentSays<unknown>(`/api/conversations/${encodeURIComponent(record.id)}/messages`)).messages;

  const prompt = "What time did we set for the review?";
  const answer = "The review is at nine.";
  await mine.script({ kind: "text", parts: ["[answer] The review ", "is at nine."] }, prompt);
  await send(prompt);
  await until(alpha, runtime, Conversation, (state) => state.turn.reply === "Complete");
  await waitForScreen(() => expect(rendered()).toEqual([prompt, answer]));
  expect(await transcript()).toEqual([{ role: "user", text: prompt }, { role: "assistant", text: answer }]);
  expect(await balance()).toBeLessThan(beforeBalance);

  const next = "Read the schedule before you answer.";
  const partial = "I am reading the schedule.";
  await mine.script({ kind: "stall", first: partial }, next);
  await send(next);
  await until(alpha, runtime, Conversation, (state) => state.turn.reply === "Streaming");
  await waitForScreen(() => {
    // spec/app/assistant/reply.md, "The planning label shows until the first settled text, and provisional text is neither shown nor spoken"
    expect(document.querySelector('[data-alpha-message-id="reply"] [data-alpha-message-text]')).toBeNull();
    expect(button("Stop reply")?.disabled).toBe(false);
  });
  expect(button("Send")).toBeUndefined();
  await press("Stop reply");
  await until(alpha, runtime, Conversation, (state) => state.turn.reply === "Stopped" && state.check !== "Aborting" && state.recheck.status !== "Loading");
  await waitForScreen(() => {
    expect(button("Stop reply")).toBeUndefined();
    expect(rendered()).toEqual(expect.arrayContaining([prompt, answer, next]));
  });
  const saved = await transcript();
  expect(saved.filter(({ role }) => role === "user").map(({ text }) => text)).toEqual([prompt, next]);
  expect(saved.filter(({ role, text }) => role === "assistant" && text === answer)).toHaveLength(1);
  expect((await rooms()).map(({ id }) => id).sort()).toEqual(opened.map(({ id }) => id).sort());
  const sent = (await mine.asked()).map((request) => request.findLast((message) => message.role === "user")?.content);
  const matching = sent.filter((text): text is string => typeof text === "string" && [prompt, next].some((one) => text === one || text.startsWith(`${one}\n\nNote from the agent host, not the person:\n`)));
  expect(matching.map((text) => text.split("\n", 1)[0])).toEqual([prompt, next]);
}, 300_000);

it(`Ask Alpha which account is signed in, how much battery is left, which version is installed and what notifications it collects (spec/app/assistant/context.md, "A turn carries what the phone reads of itself as it is sent: the battery, the volumes, the appearance, the text size, the account signed in, Alpha's version and update, and the notifications Alpha collects"; spec/app/update/index.md, "Each turn tells the agent the installed build and what the last check found: an update that installs here, nothing newer, a newer build signed with another key, a check that failed, or an install under way")`, async () => {
  const mine = owner();
  const { world } = enrolledPhone();
  world.voice.userId = mine.key.accountId;
  world.voice.organizationId = mine.key.organizationId;
  world.settings.facts = { ...world.settings.facts, batteryPercent: 43, charging: false, plugged: true };
  const heard: Exchange[] = [];
  const { alpha } = await openOver(fakeWorld(world, {
    agent: forward(mine.agent.origin, mine.agent.token, heard),
    cloud: forward(mine.cloud.local, mine.key.token),
  }), only("home", "assistant", "notice"));
  const chat = assistant.runtime(alpha);
  await until(alpha, alpha.runtime, Session, (state) => state.known && state.account > 0 && state.work === "Resting");
  await raiseConversation(alpha, chat);
  const carried = async (prompt: string, reply: string) => {
    await until(alpha, chat, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free");
    await mine.script({ kind: "text", parts: [`[answer] ${reply}`] }, prompt);
    await fill("Message Alpha", prompt);
    await sendAndHear(alpha, chat, reply);
    return (await mine.asked()).flatMap((request) => {
      const last = request.findLast((message) => message.role === "user")?.content;
      return typeof last === "string" && last.startsWith(`${prompt}\n`) ? [last] : [];
    }).at(-1);
  };
  // spec/agent/index.md, "The agent swaps the owner's secrets and personal details out of what it sends the cloud"
  const account = await carried("What account am I signed in with to alpha?", "You're signed in as ask@alpha.test.");
  const sent = heard.find(({ method, path }) => method === "POST" && /\/messages(\/stream)?$/u.test(path));
  expect(JSON.parse(sent?.asked ?? "null")).toHaveProperty("metadata.phoneStatus.account.contact", "ask@alpha.test");
  expect(account).toMatch(/Alpha account signed in as "__ELIZA_CONTACT_[\da-f]+_\d+__"/u);
  expect(JSON.stringify(await mine.asked())).not.toContain("ask@alpha.test");
  for (const [prompt, reply, fact] of [
    ["How much battery do I have left?", "Your battery is at 43% and plugged in.", /battery 43%, plugged in but not charging/u],
    ["What version of Alpha am I on?", "You're on build 120.", /Alpha installed as (?:version "[^"]+" \(build 120\)|build 120)/u],
    ["What notifications do I have?", "Collecting notifications is off; turn it on in Settings, General, Notifications.", /collecting other apps' notifications is off, so none are collected[^;]*Settings → General → Notifications/u],
  ] as const) expect(await carried(prompt, reply)).toMatch(fact);

  // spec/app/assistant/context.md, "A turn carries what the phone reads of itself as it is sent: the battery, the volumes, the appearance, the text size, the account signed in, Alpha's version and update, and the notifications Alpha collects": while the phone collects, a turn says how many notifications each app has out, never their titles or text.
  const row = (id: string, appLabel: string, title: string, source: "own" | "external") =>
    ({ id, revision: "1", source, appLabel, title, text: `Body of ${title}`, at: 1, clearable: true, canOpen: true });
  world.settings.mirror = { ...world.settings.mirror, enabled: true, accessGranted: true, connected: true, apps: [{ packageName: "example.chat", label: "Chat", preview: false, available: true }] };
  world.settings.mirrorRows.push(row("1", "Chat", "Lunch at noon?", "external"), row("2", "Chat", "Running late", "external"), row("3", "Mail", "Your invoice", "external"), row("4", "Alpha", "Approval waiting", "own"));
  const counted = await carried("What notifications do I have now?", "Two from Chat and one from Mail.");
  expect([/other apps' notifications out now: 2 from "Chat", 1 from "Mail" \([^)]*\); 1 of Alpha's own notices out/u.test(counted ?? ""), /Lunch at noon|Running late|Your invoice|Approval waiting|Body of/u.test(counted ?? "")])
    .toEqual([true, false]);
}, 300_000);

it('Switch my AI voice from typed and spoken Ask Alpha (spec/app/assistant/index.md, "An explicit voice mode command can answer on this phone"; spec/app/voice/index.md, "Talk keeps what it sends in the selected Ask Alpha conversation"; spec/app/account/provider.md, "Story: See where my requests go")', async () => {
  const mine = owner();
  const world = { ...scene(), phone: true, image: true, now: Date.now() };
  const forwardAgent = forward(mine.agent.origin, mine.agent.token);
  let posted = 0;
  const { alpha } = await openOver(fakeWorld(world, {
    agent: (request) => {
      if (request.method === "POST" && /^\/api\/conversations\/[^/]+\/messages(?:\/stream)?$/u.test(new URL(request.url).pathname)) posted++;
      return forwardAgent(request);
    },
    cloud: forward(mine.cloud.local, mine.key.token),
  }), only("home", "assistant", "notice"));
  const chat = assistant.runtime(alpha);
  await raiseConversation(alpha, chat);
  await until(alpha, chat, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free");
  const before = localStorage.getItem("alpha.voiceMode");
  const quoted = 'Tell me what "Change the AI voice to use local voice" means.';
  const explained = "That command selects on-device voice.";
  await mine.script({ kind: "text", parts: [`[answer] ${explained}`] }, quoted);
  await fill("Message Alpha", quoted);
  await sendAndHear(alpha, chat, explained);
  expect([localStorage.getItem("alpha.voiceMode"), posted]).toEqual([before, 1]);
  await until(alpha, chat, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free");

  await fill("Message Alpha", "Change the AI voice to use local voice");
  await onScreen(() => expect(button("Send")?.disabled).toBe(false));
  await press("Send");
  await onScreen(() => expect(localStorage.getItem("alpha.voiceMode")).toBe("local"));
  await onScreen(() => expect([...document.querySelectorAll('[role="log"] article[aria-label="Alpha"]')].at(-1)?.textContent).toMatch(/local/i));
  expect(posted).toBe(1);

  await until(alpha, chat, Voice, (state) => state.route.account === "SignedOut" && state.warmed);
  await drawn(async () => {
    await chat.runPromise(Effect.flatMap(Voice, (voice) => voice.send({ type: "permissionChanged", grant: "Granted" })));
    await chat.runPromise(Effect.flatMap(Voice, (voice) => voice.send({ type: "startTalking", now: untimed })));
  });
  await until(alpha, chat, Voice, (state) => state.phase === "Listening" && state.mic === "On");
  await drawn(() => world.voice.emitLocal?.("liveCaptureTranscript", {
    captureId: world.voice.activeMicSession,
    final: { turnId: "settings-voice", text: "Change the AI voice to use cloud voice", mode: "device" },
  }));
  await onScreen(() => expect(localStorage.getItem("alpha.voiceMode")).toBe("cloud"));
  await onScreen(() => expect([...document.querySelectorAll('[role="log"] article[aria-label="Alpha"]')].at(-1)?.textContent).toMatch(/cloud voice is selected/i));
  await onScreen(() => expect([world.voice.activeMicSession, world.voice.played.map(({ text }) => text)])
    .toEqual([undefined, [expect.stringMatching(/cloud voice is selected/i)]]));
  expect(posted).toBe(1);
}, 300_000);
