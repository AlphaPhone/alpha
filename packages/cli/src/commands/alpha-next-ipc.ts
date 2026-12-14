// spec/app/voice/index.md, "Story: Go where the conversation takes me"
import { readFileSync } from "node:fs";
import path from "node:path";
import { sleepMs } from "../lib/sleep.ts";
import { DEFAULT_SUITE_PATH } from "./alpha-next-validate.ts";

export const IPC_PERMISSION = "ai.alphacompute.permission.AGENT_IPC";

/** Only the active APK's install grant counts, never a hidden system copy or a runtime permission. */
export function agentIpcIssue(pkg: string, dump: string, options?: { requireMicrophone: boolean }): string | undefined {
  let active = false;
  let section = "";
  let requested = false;
  let granted = false;
  let requestsAudio = false;
  let primaryRuntime = false;
  let audioGranted = false;
  for (const line of dump.split(/\r?\n/)) {
    if (active && /^ {0,2}\S/.test(line)) break;
    if (/^\S/.test(line)) {
      section = line;
    } else if (/^  \S/.test(line)) {
      active = section === "Packages:" && line.startsWith(`  Package [${pkg}]`);
    } else if (active && /^    \S/.test(line)) {
      section = line.trim();
      primaryRuntime = false;
    } else if (active && section === "requested permissions:") {
      if (line.trim() === IPC_PERMISSION) requested = true;
      if (line.trim() === "android.permission.RECORD_AUDIO") requestsAudio = true;
    } else if (active && section === "install permissions:") {
      const [name, state] = line.trim().split(/[\s,]+/, 2);
      if (name === `${IPC_PERMISSION}:` && state === "granted=true") granted = true;
    } else if (active && options?.requireMicrophone && /^      \S/.test(line)) {
      primaryRuntime = section.startsWith("User 0: ") && /\sinstalled=true(?:\s|$)/.test(section)
        && !/\shidden=true(?:\s|$)/.test(section) && line.trim() === "runtime permissions:";
    } else if (primaryRuntime && /^        android\.permission\.RECORD_AUDIO: granted=true(?:,|\s|$)/.test(line)) {
      audioGranted = true;
    }
  }
  if (!active || !requested) {
    return `Cannot verify ${IPC_PERMISSION} request for ${pkg}`;
  }
  if (!granted) return `Missing ${IPC_PERMISSION} install grant for ${pkg}`;
  if (options?.requireMicrophone && !(requestsAudio && audioGranted)) return "Microphone permission required for " + pkg;
}

/** Include non-launchable clients such as the overlay. Allow package manager to settle once after install. */
export async function installedAgentIpcProblem(rootDir: string, shell: (args: readonly string[]) => string): Promise<string | undefined> {
  type Entry = { applicationId: string };
  const suite = JSON.parse(readFileSync(path.join(rootDir, DEFAULT_SUITE_PATH), "utf8")) as { apps: Entry[]; native: Entry[] };
  const known = new Set([...suite.apps, ...suite.native].map(app => app.applicationId));
  const inventory = shell(["pm", "list", "packages", "ai.alphacompute."]);
  const packages = [...inventory.matchAll(/^package:(ai\.alphacompute\.[\w.]+)$/gm)].map(match => match[1]).filter(pkg => known.has(pkg));
  if (!packages.length) return "Cannot verify the installed Alpha suite";
  const issue = (pkg: string) => agentIpcIssue(pkg, shell(["dumpsys", "package", pkg]));
  const pending = packages.filter(issue);
  if (!pending.length) return;
  await sleepMs(500);
  const denied = pending.map(issue).filter(Boolean);
  if (denied.length) {
    return `${denied.join(". ")}. Verify Core's signer and reinstall matching APKs after Core.`;
  }
}
