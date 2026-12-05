import http from "node:http";
import { inject } from "vitest";
import { type Reply, said } from "./services.ts";
import type { Owned } from "./setup.ts";

/**
 * The owner of the journey file `test/<name>.eliza.test.tsx` on the run's one local cloud: signed in by the code the
 * cloud mailed, given a device key, funded, with an agent of their own started under that key, which keeps nothing
 * between runs and is stopped once the process running the journey file ends, so a run holds only the agents of the
 * files still running. No two journeys share an agent, an account or a ledger. The model is the cloud's scripted provider.
 * `script(reply, prompt)` queues the model's reply to that owner's exact prompt. `asked()` reads the messages of
 * every call their agent has made to the model. `agentSays(route, body)` asks their agent directly, as the phone's
 * plugin would, for what a journey sets up or checks.
 */
export async function owned(name: string) {
  const mine = await said<Owned>(`${inject("eliza")}/?owner=${name}`);
  const held = http.get(`${inject("eliza")}/?owner=${name}&held`);
  held.on("socket", (socket) => socket.unref());
  held.on("error", () => undefined);
  const operator = <A>(route: string, body?: unknown) => said<A>(`${mine.cloud.provider}/operator/${route}`, { body });
  return {
    ...mine,
    script: (reply: Reply, prompt: string) => operator("model", { system: mine.system, prompt, reply }),
    asked: () => operator<{ role: string; content?: unknown }[][]>(`asked?system=${encodeURIComponent(mine.system)}`),
    agentSays: <A>(route: string, body?: unknown) => said<A>(`${mine.agent.origin}${route}`, { body, headers: { authorization: `Bearer ${mine.agent.token}` } }),
  };
}
