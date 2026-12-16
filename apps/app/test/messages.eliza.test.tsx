// @vitest-environment happy-dom
import type { DeviceOperation } from "@elizaos/agent";
import { Schema } from "effect";
import { expect, it, vi } from "vitest";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Messages } from "../gen/app__messages.effect.vibe";
import { Machine as Phone } from "../gen/app__phone.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { button, drawn, fill, only, openOver, press, until } from "./alpha.tsx";
import { bareHome, elizaOwner, enrolledPhone, finishTurn, onScreen, raiseConversation, turnId } from "./eliza/conversation.ts";
import { forward } from "./eliza/forward.ts";
import { fakeWorld } from "./fakes/world.vibe";

const owner = elizaOwner("messages");

it('Open Messages and address a conversation by name or number from Ask Alpha (spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about"; spec/app/messages/index.md, "Story: Start a new message"; spec/app/contacts/agent.md, "The owner picks the exact number or the one contact, and that one is shown"; spec/app/messages/composer.md, "The agent\'s draft goes into the open conversation\'s draft only while it is empty, and never sends")', async () => {
  const mine = owner();
  const { world } = enrolledPhone();
  world.telephony.people.push({ id: "20", displayName: "Shaw Walters", givenName: "Shaw", familyName: "Walters",
    phoneNumbers: [{ number: "+14155550177", type: "mobile" }], emailAddresses: [], revision: 1 });
  world.telephony.people.push({ id: "21", displayName: "Sam Lee", givenName: "Sam", familyName: "Lee",
    phoneNumbers: [{ number: "+14155550181", type: "mobile" }, { number: "+14155550182", type: "work" }], emailAddresses: [], revision: 1 });
  world.telephony.texts.push({ id: 20, thread: 20, address: "+14155550177", date: world.now - 60_000, box: "inbox", body: "See you at the library", read: true });
  const { alpha } = await openOver(fakeWorld(world, {
    agent: forward(mine.agent.origin, mine.agent.token),
    cloud: forward(mine.cloud.local, mine.key.token),
  }), only("home", "assistant", "view:Messages", "notice"));
  const runtime = assistant.runtime(alpha);
  const requests = [
    { prompt: "Could you open messages?", tool: "VIEWS", input: { view: "Messages" }, title: undefined },
    ...["Shaw", "Shaw Walters"].map((name) => ({
      prompt: `Open my messages with ${name}`, tool: "PROPOSE_DEVICE_ACTION",
      input: { operation: { type: "sms_compose", draft: true, target: { kind: "contact", query: name } } satisfies DeviceOperation },
      title: "Shaw Walters",
    })),
    { prompt: "Send a new message to 4155550190", tool: "PROPOSE_DEVICE_ACTION",
      input: { operation: { type: "sms_compose", draft: true, target: { kind: "number", number: "4155550190" } } satisfies DeviceOperation },
      title: "(415) 555-0190" },
    ...([["Jordan", []], ["Sam", ["(415) 555-0181", "(415) 555-0182"]]] as const).map(([name, choices]) => ({
      prompt: `Open my messages with ${name}`, tool: "PROPOSE_DEVICE_ACTION",
      input: { operation: { type: "sms_compose", draft: true, target: { kind: "contact", query: name } } satisfies DeviceOperation },
      title: undefined, choices,
    })),
  ];
  await until(alpha, alpha.runtime, Shell, (state) => state.image);
  for (const request of requests) {
    const { prompt, tool, input, title } = request;
    const choices = "choices" in request ? request.choices : undefined;
    await raiseConversation(alpha, runtime);
    await until(alpha, runtime, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free" && !state.unsettled);
    const before = await turnId(runtime);
    await mine.script({ kind: "tool", name: tool, input }, prompt);
    await mine.script({ kind: "text", parts: ["[answer] Opening Messages."] }, prompt);
    await fill("Message Alpha", prompt);
    await onScreen(() => expect(button("Send")?.disabled).toBe(false));
    await press("Send");
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === "Messages");
    await until(alpha, alpha.runtime, Messages, (state) => choices !== undefined ? state.pane === "New" && state.picker.status === "Loaded"
      : title === undefined ? state.pane === "Threads" && state.list.status === "Loaded"
      : state.pane === "Conversation" && state.page.status === "Loaded");
    if (choices !== undefined) await onScreen(() => {
      const rows = [...document.querySelectorAll("[data-alpha-messages-contact-picker] button")].map((row) => row.getAttribute("aria-description"));
      expect({ rows, none: document.body.textContent?.includes("No matching contacts") }).toEqual({ rows: [...choices], none: choices.length === 0 });
    });
    if (title !== undefined) await onScreen(() => expect(document.querySelector("[data-alpha-messages-title]")?.textContent).toContain(title));
    await finishTurn(alpha, runtime, before);
    expect(world.telephony.sent).toEqual([]);
    await bareHome(alpha);
  }
}, 300_000);

it('Approve the resident agent\'s exact text once and read its recorded outcome (spec/app/contacts/agent.md, "Nothing is done but what the owner approved, as it was shown, once"; spec/app/contacts/agent.md, "Only the phone answers the action, and the request ends as that answer says")', async () => {
  const mine = owner();
  const { world, enrollment } = enrolledPhone();
  const agent = forward(mine.agent.origin, mine.agent.token);
  const proposalsPath = "/api/client-devices/proposals";
  let enrolled: Headers | undefined;
  const { alpha } = await openOver(fakeWorld(world, {
    agent: (request) => {
      if (new URL(request.url).pathname === proposalsPath) enrolled = new Headers(request.headers);
      return agent(request);
    },
    cloud: forward(mine.cloud.local, mine.key.token),
  }), only("home", "assistant", "view:Messages", "notice"));
  const runtime = assistant.runtime(alpha);

  await until(alpha, alpha.runtime, Shell, (state) => state.image);
  await until(alpha, alpha.runtime, Phone, (state) => state.telecom === "NoCall");
  const messages = () => document.querySelector<HTMLButtonElement>('[data-home-tile="view:Messages"]');
  await onScreen(() => expect(messages()).not.toBeNull());
  await drawn(() => messages()?.click());
  await until(alpha, alpha.runtime, Messages, (state) => state.pane === "Threads" && state.list.status === "Loaded");
  await until(alpha, runtime, Conversation, (state) => state.ready && state.context.showing.tag === "App" && state.context.showing.view === "Messages");
  await onScreen(() => expect(button("Open Alpha")?.disabled).toBe(false));
  await press("Open Alpha");
  await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Sheet");
  await until(alpha, runtime, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free");

  const operation = { type: "sms_send", recipients: ["+14155550100"], body: "Meet at the front door", subscriptionId: 1 } satisfies DeviceOperation;
  const prompt = "Send an SMS to +14155550100 saying Meet at the front door";
  await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation } }, prompt);
  await mine.script({ kind: "text", parts: ["[answer] Review this send on your phone."] }, prompt);
  await fill("Ask Alpha", prompt);
  await onScreen(() => expect(button("Send")?.disabled).toBe(false));
  await press("Send");

  const proposalList = Schema.decodeUnknownSync(Schema.Struct({ proposals: Schema.Array(Schema.Unknown) }));
  const proposalIdentity = Schema.decodeUnknownSync(Schema.Struct({ id: Schema.NonEmptyString, digest: Schema.NonEmptyString }));
  const readProposals = async () => {
    if (!enrolled) throw new Error("The app has not asked for its enrolled proposals");
    const response = await agent(new Request(new URL(proposalsPath, mine.agent.origin), { headers: enrolled }));
    expect(response.status).toBe(200);
    return proposalList(await response.json()).proposals;
  };
  await onScreen(() => expect(button("Send this text")?.disabled).toBe(false));
  const review = button("Send this text")?.closest("[data-alpha-sms-review]");
  expect(review?.textContent).toContain(operation.body);
  expect(review?.textContent).toContain("(415) 555-0100");
  expect(review?.textContent).not.toContain("SIM 1");
  const proposals = await readProposals();
  const pending = proposals.find((one) => typeof one === "object" && one !== null && "id" in one && one.id === review?.getAttribute("data-alpha-review"));
  expect(pending).toMatchObject({ state: "pending", payload: { operation } });
  const { id, digest } = proposalIdentity(pending);
  expect(world.telephony.sent).toEqual([]);

  const native = Promise.withResolvers<void>();
  world.telephony.hold = native.promise;
  const settled = (state: string): unknown => expect.objectContaining({ id, digest, state });
  try {
    await press("Send this text");
    await vi.waitFor(async () => {
      expect(await readProposals()).toContainEqual(settled("executing"));
    }, { timeout: 30_000 });
    expect(world.telephony.sent).toEqual([]);
  } finally {
    native.resolve();
  }
  await vi.waitFor(async () => {
    expect(await readProposals()).toContainEqual(expect.objectContaining({
      id, digest, state: "done", execution: expect.objectContaining({
        providerIdempotencyKey: id,
        providerReceipt: expect.objectContaining({
          outcome: "applied", operationId: id,
          result: expect.objectContaining({ kind: "sms-send", operationId: id, subscriptionId: 1, status: "sent" }) as unknown,
        }) as unknown,
      }) as unknown,
    }));
  }, { timeout: 30_000 });
  await onScreen(() => expect(enrollment.journal.get(id)?.acknowledged).toBe(true));
  await finishTurn(alpha, runtime);
  expect(world.telephony.sent).toEqual([{ operationId: id, recipients: operation.recipients, body: operation.body }]);
}, 300_000);
