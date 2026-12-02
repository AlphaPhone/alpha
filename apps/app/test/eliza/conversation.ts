import type { owned, Reply } from "@repo/eliza-harness";
import { Effect } from "effect";
import { expect, vi } from "vitest";
import { Machine as Conversation } from "../../gen/app__assistant.effect.vibe";
import { Machine as Composer } from "../../gen/app__assistant__composer.effect.vibe";
import { Machine as Shell } from "../../gen/app__shell.effect.vibe";
import type { Shell as ShellState } from "../../gen/app__shell.ts";
import assistant from "../../src/assistant/index.tsx";
import type { Alpha } from "../../src/runtime/area.tsx";
import { button, drawn, fill, press, until } from "../alpha.tsx";

/** Hold `check` against the drawn screen until it passes, for at most `timeout` ms. */
export const onScreen = (check: () => void | Promise<void>, timeout = 30_000) => vi.waitFor(async () => {
  await drawn(() => undefined);
  await check();
}, { timeout });

type Chat = ReturnType<typeof assistant.runtime>;

/** Raise the conversation from Home once it is ready, until the shell shows it as `sheet` says. */
export async function raiseConversation(alpha: Alpha, chat: Chat, sheet: (state: ShellState) => boolean = (state) => state.assistant === "Sheet") {
  await until(alpha, chat, Conversation, (state) => state.ready);
  await press("Open conversation");
  await until(alpha, alpha.runtime, Shell, sheet);
}

/** Send the draft as written, and wait for the finished turn's `reply` in the transcript, looking with `screen`. */
export async function sendAndHear(alpha: Alpha, chat: Chat, reply: string, screen: typeof onScreen = onScreen) {
  await screen(() => expect(button("Send")?.disabled).toBe(false));
  await press("Send");
  await until(alpha, chat, Conversation, (state) => state.turn.reply === "Complete");
  await screen(() => expect(document.querySelector("[role=log]")?.textContent).toContain(reply));
}

type ScriptedTool = Omit<Extract<Reply, { kind: "tool" }>, "kind">;

/** Send each request through the real resident, with a scripted model at the inference boundary. */
export function askProductivity(alpha: Alpha, mine: Awaited<ReturnType<typeof owned>>) {
  const chat = assistant.runtime(alpha);
  return async (prompt: string, reply: string, ...tools: ScriptedTool[]) => {
    const shell = await alpha.runtime.runPromise(Effect.flatMap(Shell, (machine) => machine.get()));
    if (shell.assistant !== "Sheet") await raiseConversation(alpha, chat);
    await until(alpha, chat, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free" && !state.unsettled);
    const before = await chat.runPromise(Effect.flatMap(Conversation, (machine) => machine.get()));
    for (const tool of tools) await mine.script({ kind: "tool", ...tool }, prompt);
    await mine.script({ kind: "text", parts: [`[answer] ${reply}`] }, prompt);
    await fill("Message Alpha", prompt);
    await onScreen(() => expect(button("Send")?.disabled).toBe(false));
    await press("Send");
    await until(alpha, chat, Conversation, (state) => state.turn.send.id > before.turn.send.id && state.turn.reply === "Complete");
    if (!tools.some((tool) => tool.name === "VIEWS" || tool.name === "PROPOSE_DEVICE_ACTION")) {
      await onScreen(() => expect(document.querySelector("[role=log]")?.textContent).toContain(reply));
    }
  };
}
