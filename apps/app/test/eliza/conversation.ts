import { owned, type Reply } from "@repo/eliza-harness";
import { ConversationRecord } from "@elizaos/agent";
import { SecretSwapSession } from "@elizaos/core";
import { Effect, Schema } from "effect";
import { afterEach, beforeAll, expect, vi } from "vitest";
import { Machine as Conversation } from "../../gen/app__assistant.effect.vibe";
import { Machine as Composer } from "../../gen/app__assistant__composer.effect.vibe";
import { Machine as Phone } from "../../gen/app__phone.effect.vibe";
import { Machine as Shell } from "../../gen/app__shell.effect.vibe";
import type { Shell as ShellState } from "../../gen/app__shell.ts";
import { at } from "../../src/areas.ts";
import assistant from "../../src/assistant/index.tsx";
import type { ScreenOperation } from "../../src/assistant/screen-control.vibe";
import type { Alpha } from "../../src/runtime/area.tsx";
import { attachCoreScreen } from "../../src/assistant/core-screen.vibe";
import { fresh } from "../../src/platform/preferenceDocuments.vibe";
import { button, closeAll, drawn, fill, hardware, only, openOver, press, underAct, until } from "../alpha.tsx";
import { plugIn } from "../fakes/phone.ts";
import { plugins } from "../fakes/plugins.ts";
import { scene } from "../fakes/scene.ts";
import { enrollCorePhone } from "../fakes/text-review.ts";
import { fakeWorld } from "../fakes/world.vibe";
import { type Exchange, forward } from "./forward.ts";

/** Register the journey's React act/cleanup hooks and open its isolated eliza owner in `beforeAll`. */
export function elizaOwner(name: string) {
  let current: Awaited<ReturnType<typeof owned>> | undefined;
  underAct();
  afterEach(closeAll);
  beforeAll(async () => {
    const mine = await owned(name);
    current = {
      ...mine,
      script: (reply, prompt) => {
        const session = new SecretSwapSession();
        const masked = session.substituteText(prompt);
        return mine.script(masked === prompt ? reply : session.substituteInValue(reply), masked);
      },
    };
  }, 600_000);
  return () => {
    if (current === undefined) throw new Error(`Journey owner ${name} is not ready`);
    return current;
  };
}

/** Hold `check` against the drawn screen until it passes, for at most `timeout` ms. */
export const onScreen = (check: () => void | Promise<void>, timeout = 30_000) => vi.waitFor(async () => {
  await drawn(() => undefined);
  await check();
}, { timeout });

type Chat = ReturnType<typeof assistant.runtime>;

/** Wait for a resident turn newer than `after` to complete and release its conversation room lock. */
export function finishTurn(alpha: Alpha, chat: Chat, after = 0) {
  return until(alpha, chat, Conversation, (state) => state.turn.send.id > after && state.turn.reply === "Complete");
}

/** Read the current resident turn sequence id on `chat`. */
export async function turnId(chat: Chat) {
  return (await chat.runPromise(Effect.flatMap(Conversation, (machine) => machine.get()))).turn.send.id;
}

/** Raise the conversation from Home once it is ready, until the shell shows it as `sheet` says. */
export async function raiseConversation(alpha: Alpha, chat: Chat, sheet: (state: ShellState) => boolean = (state) => state.assistant === "Sheet") {
  await until(alpha, chat, Conversation, (state) => state.ready);
  await press("Open conversation");
  await until(alpha, alpha.runtime, Shell, sheet);
}

// spec/app/shell/index.md, "Home leaves every app and the drawer at once, and keeps Ask Alpha's sheet or typing over Home"
/** Home pressed from an app and again on Home, until bare Home shows with Ask Alpha at rest. */
export async function bareHome(alpha: Alpha) {
  await hardware("home");
  await until(alpha, alpha.runtime, Shell, (state) => state.trail.length === 0);
  await hardware("home");
  await until(alpha, alpha.runtime, Shell, (state) => state.trail.length === 0 && state.assistant === "Bar");
}

/** Send the draft as written, and wait for the finished turn's `reply` in the transcript, looking with `screen`. */
export async function sendAndHear(alpha: Alpha, chat: Chat, reply: string, screen: typeof onScreen = onScreen) {
  const before = await turnId(chat);
  await screen(() => expect(button("Send")?.disabled).toBe(false));
  await press("Send");
  await finishTurn(alpha, chat, before);
  await screen(() => expect(document.querySelector("[role=log]")?.textContent).toContain(reply));
}

/** Send each request through the real resident, with a scripted model at the inference boundary. */
export function askProductivity(alpha: Alpha, mine: Awaited<ReturnType<typeof owned>>) {
  const chat = assistant.runtime(alpha);
  return async (prompt: string, reply: string, ...tools: Omit<Extract<Reply, { kind: "tool" }>, "kind">[]) => {
    const shell = await alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
    if (shell.assistant !== "Sheet") await raiseConversation(alpha, chat);
    await until(alpha, chat, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free" && !state.unsettled);
    const before = await turnId(chat);
    for (const tool of tools) await mine.script({ kind: "tool", ...tool }, prompt);
    await mine.script({ kind: "text", parts: [`[answer] ${reply}`] }, prompt);
    await fill("Message Alpha", prompt);
    await onScreen(() => expect(button("Send")?.disabled).toBe(false));
    await press("Send");
    await finishTurn(alpha, chat, before);
    if (!tools.some((tool) => tool.name === "VIEWS" || tool.name === "PROPOSE_DEVICE_ACTION")) {
      await onScreen(() => expect(document.querySelector("[role=log]")?.textContent).toContain(reply));
    }
  };
}

/** A fresh Alpha phone fixture with an empty device-action enrollment journal ready for resident tests. */
export function enrolledPhone() {
  const world = { ...scene(), phone: true, image: true, now: Date.now() };
  const enrollment: NonNullable<typeof world.telephony.enrollment> = { journal: new Map() };
  world.telephony.enrollment = enrollment;
  return { world, enrollment };
}

/** Open an Alpha phone image wired to `mine`'s resident and cloud with Phone, Contacts and Messages mounted. */
export async function askOnPhone(mine: Awaited<ReturnType<typeof owned>>) {
  const { world, enrollment } = enrolledPhone();
  const { alpha } = await openOver(fakeWorld(world, {
    agent: forward(mine.agent.origin, mine.agent.token),
    cloud: forward(mine.cloud.local, mine.key.token),
  }), [...only("home", "assistant", "assistant/contacts", "view:Phone", "view:Contacts", "view:Messages", "notice"),
    at("overlay", () => import("../../src/contacts/requestCard.tsx"))], world);
  const runtime = assistant.runtime(alpha);
  const send = async (prompt: string) => {
    await until(alpha, runtime, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free" && !state.unsettled);
    const before = await turnId(runtime);
    await fill("Message Alpha", prompt);
    await onScreen(() => expect(button("Send")?.disabled).toBe(false));
    await press("Send");
    return before;
  };
  await until(alpha, alpha.runtime, Shell, (state) => state.image && state.contacts);
  await until(alpha, alpha.runtime, Phone, (state) => state.telecom === "NoCall");
  return { alpha, runtime, world, journal: enrollment.journal, send };
}

/** Open a resident conversation against `mine`'s real agent server on an enrolled phone fixture. */
export async function createResidentConversation(
  mine: Awaited<ReturnType<typeof owned>>,
  wrapAgent?: (route: ReturnType<typeof forward>) => ReturnType<typeof forward>,
) {
  const { world, enrollment } = enrolledPhone();
  const exchanges: Exchange[] = [];
  const route = forward(mine.agent.origin, mine.agent.token, exchanges);
  const agent = wrapAgent ? wrapAgent(route) : route;
  const created = await agent(new Request("http://agent.phone/api/conversations", {
    method: "POST", headers: { "content-type": "application/json" }, body: "{}",
  }));
  const decoded = Schema.decodeUnknownOption(Schema.fromJsonString(Schema.Struct({ conversation: ConversationRecord })))(await created.text());
  if (created.status !== 201 || decoded._tag === "None") throw new Error(`POST /api/conversations failed (HTTP ${created.status})`);
  await enrollCorePhone(route);
  return { world, enrollment, exchanges, agent, conversation: decoded.value.conversation };
}

export interface CoreScreenReply {
  readonly id?: string;
  readonly kind: string;
  readonly text?: string;
}

export interface CoreScreenCard {
  readonly id: string;
  readonly title: string;
  readonly detail: string;
  readonly action?: unknown;
}

/** A turn requiring a review must present its own card before returning any terminal reply. */
export async function expectCoreReview(host: {
  readonly replies: readonly CoreScreenReply[];
  readonly exchanges: readonly Exchange[];
  readonly card: () => CoreScreenCard | undefined;
}, id: string) {
  const terminal = () => host.replies.find((entry) => entry.id === id && entry.kind !== "preview");
  await onScreen(() => expect(host.card()?.id === id || terminal() !== undefined).toBe(true), 60_000);
  const turn = host.exchanges.findLastIndex(({ path }) => path.endsWith("/messages/stream"));
  const stream = host.exchanges[turn];
  const proposals = host.exchanges.slice(turn + 1).find(({ path }) => path === "/api/client-devices/proposals");
  const evidence = {
    id, stream: stream?.status, proposals: proposals?.status,
    markers: [...new Set(stream?.answered.match(/\b(?:PROPOSE_DEVICE_ACTION|SCREEN_[A-Z_]+|DEVICE_[A-Z_]+|awaitingUserInput|awaitingDeviceExecution|proposalId)\b/gu))],
  };
  expect(terminal(), JSON.stringify(evidence)).toBeUndefined();
  expect(host.card()?.id).toBe(id);
}

/** Mount `attachCoreScreen` against a real resident conversation with scripted native screen & review hooks. */
export async function mountCoreScreen(
  mine: Awaited<ReturnType<typeof owned>>,
  options: {
    readonly askFirst?: boolean;
    readonly wrapAgent?: (route: ReturnType<typeof forward>) => ReturnType<typeof forward>;
    readonly isCurrent: (lease: string) => boolean;
    readonly getNativeScreen: () => unknown;
    readonly performNativeScreenAction: (asked: { lease: string; role: string; label: string; value?: string }) => { applied: boolean };
  },
) {
  const { world, exchanges, agent, conversation } = await createResidentConversation(mine, options.wrapAgent);
  let emitEvent: ((name: string, value: unknown) => void) | undefined;
  let reviewCard: CoreScreenCard | undefined;
  let decideReview: ((result: { approved: boolean }) => void) | undefined;
  const replies: CoreScreenReply[] = [];
  const preferences = options.askFirst === undefined ? undefined : JSON.stringify({ ...fresh, askFirst: options.askFirst });
  const unplug = plugIn({
    ...plugins(world, { agent, cloud: forward(mine.cloud.local, mine.key.token) }),
    ...(preferences === undefined ? {} : { AlphaPreferences: () => ({ get: () => Promise.resolve({ found: true, value: preferences }) }) }),
    AlphaCoreScreen: (emit) => {
      emitEvent = emit;
      return {
        ready: () => Promise.resolve(undefined),
        current: ({ lease }: { lease: string }) => Promise.resolve({ current: options.isCurrent(lease) }),
        review: (asked: CoreScreenCard) => new Promise((resolve) => { reviewCard = asked; decideReview = resolve; }),
        reply: (entry: CoreScreenReply) => { replies.push(entry); return Promise.resolve(); },
      };
    },
    AlphaOverlayHost: () => ({
      getNativeScreen: () => Promise.resolve({ screen: options.getNativeScreen() }),
      performNativeScreenAction: (asked: { lease: string; role: string; label: string; value?: string }) =>
        Promise.resolve(options.performNativeScreenAction(asked)),
    }),
  });
  await attachCoreScreen();
  return {
    conversation,
    exchanges,
    replies,
    unplug,
    turn: (id: string, text: string) => emitEvent?.("turn", { id, text, conversation }),
    card: () => reviewCard,
    decide: (approved: boolean) => decideReview?.({ approved }),
  };
}

export interface CoreScreenControlStep {
  readonly view: string;
  readonly layer: string;
  readonly operation: ScreenOperation;
}

/** Verify each exact control through the resident stream, its native dispatch and its settled receipt. */
export async function verifyCoreScreenControlSteps({ mine, host, steps, setLease, dispatched, privateValues }: {
  readonly mine: Awaited<ReturnType<typeof owned>>;
  readonly host: Awaited<ReturnType<typeof mountCoreScreen>>;
  readonly steps: readonly CoreScreenControlStep[];
  readonly setLease: (lease: string) => void;
  readonly dispatched: () => number;
  readonly privateValues: readonly string[];
}) {
  for (const [position, { view, layer, operation }] of steps.entries()) {
    const id = `native-${position}`;
    const text = operation.type === "screen_fill" ? `Fill ${operation.label} with ${operation.value}` : `Press ${operation.label}`;
    const handle = crypto.randomUUID();
    setLease(handle);
    await mine.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation } }, text);
    await mine.script({ kind: "text", parts: ["[answer] I can do that."] }, text);
    host.turn(id, text);
    const terminal = () => host.replies.find((reply) => reply.id === id && reply.kind !== "preview");
    await onScreen(() => expect(terminal() ?? host.card()).toBeDefined(), 60_000);
    expect(host.card()).toBeUndefined();
    const turn = host.exchanges.findLast(({ path, asked }) => path.endsWith("/messages/stream") && asked.includes(text));
    expect(turn).toMatchObject({ status: 200 });
    for (const visible of [view, layer, operation.label]) expect(turn?.asked).toContain(visible);
    for (const privateValue of [handle, ...privateValues]) expect(turn?.asked).not.toContain(privateValue);
    expect(terminal()).toEqual({ id, kind: "finished", text: "Done." });
    expect(dispatched()).toBe(position + 1);
    expect(host.exchanges.filter(({ path, status }) => path.endsWith("/receipt") && status === 200)).toHaveLength(position + 1);
  }
}
