import path from "node:path";
import { pathToFileURL } from "node:url";
import { runEmulateCommand } from "vibestack/emulate";
import { asRecord, defineCommand, parseJsonPayload, type CommandResult, type FlagSpecs, type FlagValues } from "../runner.ts";

const EMULATE_SUBCOMMANDS = ["audit", "status", "capture", "verify"] as const;
type EmulateSubcommand = (typeof EMULATE_SUBCOMMANDS)[number];

const emulateFlags = {
  manifest: { kind: "string", description: "audit, status, verify: path to emulators/manifest.json" },
  "strict-verified": { kind: "boolean", description: "status: exit non-zero when any emulator is unverified or stale" },
  service: { kind: "string", description: "capture, verify: emulator service name" },
  url: { kind: "string", description: "capture: live endpoint URL to capture, twins: loopback origin" },
  run: { kind: "string", description: "twins: isolated session name for the returned browser and API URLs" },
  browse: { kind: "boolean", description: "twins: verify each site in Chromium with Alpha's pinned Eliza walkthrough engine" },
  method: { kind: "string", description: "capture, verify: HTTP method (default: GET or captured method)" },
  header: { kind: "string", multiple: true, description: "capture, verify: request header as 'Key: Value' (repeatable)" },
  body: { kind: "string", description: "capture, verify: request body JSON or text" },
  out: { kind: "string", description: "capture: output file for the redacted capture JSON" },
  capture: { kind: "string", description: "verify: path to the redacted real-API capture JSON" },
  "emulator-url": { kind: "string", description: "verify: running emulator base or endpoint URL" },
  path: { kind: "string", description: "verify: explicit request path against the emulator" },
  "allow-extra-keys": { kind: "boolean", description: "verify: allow emulator JSON responses with extra keys" },
  "ignore-key": { kind: "string", multiple: true, description: "verify: JSON key to ignore during shape diffing (repeatable)" },
} as const satisfies FlagSpecs;

type EmulateFlagValues = FlagValues<typeof emulateFlags>;

const SINGLE_STRING_FLAGS = [
  "manifest",
  "service",
  "url",
  "method",
  "body",
  "out",
  "capture",
  "emulator-url",
  "path",
] as const;

const MULTI_STRING_FLAGS = ["header", "ignore-key"] as const;
const BOOLEAN_FLAGS = ["strict-verified", "allow-extra-keys"] as const;

function isEmulateSubcommand(value: string | undefined): value is EmulateSubcommand {
  return EMULATE_SUBCOMMANDS.some((known) => known === value);
}

function buildForwardArgs(
  sub: EmulateSubcommand,
  restPositionals: readonly string[],
  flags: EmulateFlagValues,
  json: boolean,
): string[] {
  const forwarded: string[] = [sub, ...restPositionals];
  for (const name of SINGLE_STRING_FLAGS) {
    const raw = flags[name];
    if (raw !== undefined) forwarded.push(`--${name}`, raw);
  }
  for (const name of MULTI_STRING_FLAGS) {
    for (const item of flags[name]) {
      forwarded.push(`--${name}`, item);
    }
  }
  for (const name of BOOLEAN_FLAGS) {
    if (flags[name]) forwarded.push(`--${name}`);
  }
  if (json) forwarded.push("--json");
  return forwarded;
}

function failureMessageFor(
  sub: EmulateSubcommand,
  data: unknown,
  errLines: readonly string[],
  outLines: readonly string[],
): string {
  const obj = asRecord(data);
  if (typeof obj?.error === "string" && obj.error.length > 0) return obj.error;
  if (sub === "audit" && Array.isArray(obj?.uncovered) && obj.uncovered.length > 0) {
    return `${String(obj.uncovered.length)} uncovered external service(s)`;
  }
  if (sub === "status") {
    const summary = asRecord(obj?.summary);
    if (typeof summary?.unverified === "number" && typeof summary?.stale === "number") {
      return `${String(summary.unverified)} unverified, ${String(summary.stale)} stale emulator(s)`;
    }
  }
  if (sub === "verify" && Array.isArray(obj?.issues) && obj.issues.length > 0) {
    return `parity mismatch (${String(obj.issues.length)} issue(s))`;
  }
  const combined = [...errLines, ...outLines].filter((line) => line.length > 0).join("\n");
  return combined.length > 0 ? combined : `emulate ${sub} failed`;
}

export const emulateCommand = defineCommand({
  name: "emulate",
  summary: "Open shared website twins or inspect and verify external-service emulators",
  usage: "pnpm cli emulate <twins [site ...]|audit|status|capture|verify> [options] [--json]",
  flags: emulateFlags,
  run: async ({ flags, positionals }, ctx) => {
    const [sub, ...restPositionals] = positionals;
    if (sub === "twins") {
      const checkout = process.env.VIBESTACK_EMULATORS_DIR;
      if (!checkout || !path.isAbsolute(checkout)) {
        return { ok: false, exitCode: 2, message: "Set VIBESTACK_EMULATORS_DIR to the absolute path of a trusted vibestack-emulators checkout." };
      }
      const driver = async () => {
        return {
          chromium: (await import("playwright")).chromium,
          walkthrough: await import("@elizaos/os/browser/runtime/walkthrough-engine.mjs"),
        };
      };
      function isWebsiteClient(value: unknown): value is {
        websiteAgentCommand(options: {
          sites: readonly string[];
          run: string | undefined;
          baseUrl: string | undefined;
          driver: typeof driver | undefined;
        }): Promise<CommandResult>;
      } {
        return typeof value === "object" && value !== null && "websiteAgentCommand" in value && typeof value.websiteAgentCommand === "function";
      }
      const client: unknown = await import(pathToFileURL(path.join(checkout, "qa/agent.mjs")).href);
      if (!isWebsiteClient(client)) throw new Error("The emulator checkout is missing websiteAgentCommand.");
      return client.websiteAgentCommand({
        sites: restPositionals,
        run: flags.run,
        baseUrl: flags.url,
        driver: flags.browse ? driver : undefined,
      });
    }
    if (!isEmulateSubcommand(sub)) {
      return {
        ok: false,
        exitCode: 2,
        message: `Unknown emulate subcommand "${sub ?? ""}": twins, audit, status, capture or verify`,
      };
    }
    const forwarded = buildForwardArgs(sub, restPositionals, flags, ctx.json);
    const outLines: string[] = [];
    const errLines: string[] = [];
    const exitCode = await runEmulateCommand(forwarded, ctx.rootDir, {
      stdout: (chunk) => {
        outLines.push(chunk.replace(/\n$/u, ""));
      },
      stderr: (chunk) => {
        errLines.push(chunk.replace(/\n$/u, ""));
      },
    });

    if (ctx.json) {
      const data = parseJsonPayload(outLines.join("\n"));
      if (exitCode === 0) {
        return { ok: true, data: data ?? { subcommand: sub, lines: outLines } };
      }
      return {
        ok: false,
        exitCode,
        message: failureMessageFor(sub, data, errLines, outLines),
        ...(data !== undefined ? { data } : {}),
      };
    }

    if (exitCode === 0) {
      return { ok: true, data: { subcommand: sub, lines: outLines }, lines: outLines };
    }
    return {
      ok: false,
      exitCode,
      message: failureMessageFor(sub, undefined, errLines, outLines),
      data: { subcommand: sub, lines: outLines, errors: errLines },
    };
  },
});
