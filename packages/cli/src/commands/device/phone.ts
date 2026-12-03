import path from "node:path";
import { scheduler } from "node:timers/promises";
import { type Adb, ALPHA_PACKAGE } from "../qa/device-adb.ts";

/** Alpha's private files on the phone, where a debug build looks for what was pushed to it. */
export const ALPHA_FILES = `/data/user/0/${ALPHA_PACKAGE}/files`;

/** What `device` pushes to a debug Alpha, each under the directory `AlphaDevBuild.java` reads it from. */
export const pushedTrees = {
  web: { dir: "alpha-dev-web", source: "apps/app/.cache/android-web" },
  agent: { dir: "alpha-dev-agent", source: "apps/agent/dist/bundle" },
} as const;

/** One kind of tree `device` pushes. */
export type Pushed = keyof typeof pushedTrees;

/** Why `device web` or `device agent` will not push, or undefined when the installed Alpha is a debug build. */
export async function notDebugBuild(adb: Adb, kind: Pushed): Promise<string | undefined> {
  const listed = await adb.shell(`dumpsys package ${ALPHA_PACKAGE} | grep -E 'pkgFlags=|versionCode=' || true`);
  if ((/pkgFlags=\[([^\]]*)\]/.exec(listed)?.[1] ?? "").split(/\s+/).includes("DEBUGGABLE")) return undefined;
  const installed = /versionCode=(\d+)/.exec(listed)?.[1] ?? "";
  return [
    `Alpha ${installed || "(not installed)"} on ${adb.serial} is not a debug build, and only a debug build takes a pushed ${kind === "web" ? "page" : "agent"}.`,
    `Install one: ELIZAOS_VERSION_CODE=<above ${installed || "the installed one"}> pnpm --filter @repo/app android build,`,
    "sign apps/app/artifacts/launcher-debug.apk with the key the phone's Alpha is signed with (apksigner sign --ks <keystore> --ks-key-alias <alias>),",
    `then adb -s ${adb.serial} install -r apps/app/artifacts/launcher-debug.apk.`,
  ].join("\n");
}

/** Pushes the built tree of `kind` under `root` into Alpha's files, owned and labelled as Alpha's own, replacing what was there. */
export async function pushTree(adb: Adb, root: string, kind: Pushed): Promise<void> {
  const tree = pushedTrees[kind];
  const staging = `/data/local/tmp/${tree.dir}`;
  await adb.shell(`rm -rf ${staging}`);
  await adb.host(["push", path.join(root, tree.source), staging]);
  const [owner = "", label = ""] = (await adb.root(`stat -c '%u:%g %C' ${ALPHA_FILES}`)).trim().split(" ");
  if (!/^\d+:\d+$/.test(owner) || !/^u:object_r:[\w:,]+$/.test(label)) throw new Error(`Cannot read the owner and label of ${ALPHA_FILES}: "${owner} ${label}".`);
  const target = `${ALPHA_FILES}/${tree.dir}`;
  await adb.root([
    `rm -rf ${target}.next ${target}.old`, `cp -r ${staging} ${target}.next`, `chown -R ${owner} ${target}.next`, `chmod -R u=rwX,go= ${target}.next`,
    `chcon -R ${label} ${target}.next`, `if [ -e ${target} ]; then mv ${target} ${target}.old; fi`, `mv ${target}.next ${target}`, `rm -rf ${target}.old ${staging}`,
  ].join(" && "));
}

/** Removes the pushed tree of `kind`, so Alpha takes the APK's own again when it next starts it. */
export async function clearTree(adb: Adb, kind: Pushed): Promise<void> {
  await adb.root(`rm -rf ${ALPHA_FILES}/${pushedTrees[kind].dir}`);
}

/** Stops Alpha and opens it again as Home, which starts its page and its agent afresh. */
export async function restartAlpha(adb: Adb): Promise<void> {
  await adb.shell(`am force-stop ${ALPHA_PACKAGE}`);
  await adb.shell(`am start -W -a android.intent.action.MAIN -c android.intent.category.HOME -n ${ALPHA_PACKAGE}/.MainActivity`);
}

/** The resident agent running on the phone: the `agent.mjs` it was started from, and which supervisor started it. */
export interface RunningAgent {
  readonly script: string;
  readonly runner: "local" | "service";
}

/** The running agent, waited for up to `seconds`; undefined when none runs by then. */
export async function runningAgent(adb: Adb, seconds: number): Promise<RunningAgent | undefined> {
  for (let waited = 0; ; waited += 2) {
    const args = await adb.root("ps -A -o ARGS | grep '[a]gent.mjs serve' || true");
    const script = /\s(\/\S+\/agent\.mjs)\s+serve\b/.exec(args)?.[1];
    if (script !== undefined) return { script, runner: /--socket \S+\/local-agent\.sock\b/.test(args) ? "local" : "service" };
    if (waited >= seconds) return undefined;
    await scheduler.wait(2000);
  }
}

/** The workflow worker an agent manifest pins. */
export function pinnedWorker(manifest: string): string | undefined {
  return /"workflowWorkerSha256"\s*:\s*"([0-9a-f]{64})"/.exec(manifest)?.[1];
}

/** The manifest of the agent the installed APK last extracted, which names the only workflow worker the phone has. */
export async function extractedManifest(adb: Adb): Promise<string> {
  return adb.root(`cat "$(ls -td ${ALPHA_FILES}/agent-runtime/releases/*/ | head -1)agent/manifest.json" 2>/dev/null || true`);
}
