import { type Adb, pressKey, tap } from "./device-adb.ts";
import type { PageState } from "./device-page.ts";
import { steady, until } from "./device-run.ts";

/** One phone and a way to read Alpha's page on it. */
export interface Talker {
  readonly adb: Adb;
  readonly look: () => Promise<PageState>;
}

const SETTLE_MS = 8000;

/** Presses Home and waits until Alpha's page draws Home. */
export async function home(run: Talker): Promise<PageState> {
  await pressKey(run.adb, "HOME");
  return until(run.look, (state) => state.drawn === "Home", SETTLE_MS);
}

/** Starts Talk with Ask Alpha's Talk button at Home; the page once Talk listens, or as it is when it did not. */
export async function startTalk(run: Talker): Promise<PageState> {
  await home(run);
  const talk = (await steady(run.look, (state) => state.talk?.at)).talk;
  if (talk === undefined) throw new Error("Ask Alpha shows no Talk button at Home.");
  await tap(run.adb, talk.at);
  return until(run.look, (state) => state.voice === "Listening", SETTLE_MS);
}

/** Ends Talk with its Stop voice conversation control, going Home for it when the page in front shows none; says what it did. */
export async function endTalk(run: Talker): Promise<string> {
  const stop = (state: PageState) => state.endTalk?.at;
  const control = (await run.look()).endTalk ?? (await home(run).then(() => steady(run.look, stop))).endTalk;
  if (control === undefined) return "the lever found no Stop voice conversation control, so Talk may still be on";
  await tap(run.adb, control.at);
  const after = await until(run.look, (one) => one.voice === "", SETTLE_MS);
  return after.voice === "" ? `the lever ended Talk with ${control.label}` : `the lever pressed ${control.label} and Talk still shows ${after.voice}`;
}
