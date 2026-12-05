import { spawn } from "node:child_process";
import path from "node:path";
import { defineCommand } from "../runner.ts";

/** The capture's own summary on --json: where it wrote, and every story it has not shown. */
interface CaptureSummary {
  readonly out: string;
  readonly total: number;
  readonly shown: number;
  readonly unshown: number;
  readonly unreachable: number;
  readonly missing: readonly string[];
  readonly byArea: Readonly<Record<string, { readonly stories: number; readonly shown: number; readonly missing: number }>>;
}

export const captureCommand = defineCommand({
  name: "capture",
  summary: "Walk the real page over the fakes through every story's flows: screenshots, videos and a story coverage report",
  usage: "pnpm cli capture [--area a,b] [--flow area/id] [--workers n] [--no-video] [--walkthrough] [--plan] [--local] [--out dir]",
  flags: {
    area: { kind: "string", description: "Only these areas, comma-separated (spec/app/<area>)" },
    flow: { kind: "string", description: "Only this flow, as area/id" },
    workers: { kind: "string", description: "Pages walked at once (default 4)" },
    out: { kind: "string", description: "Where the captures go (default captures/)" },
    "no-video": { kind: "boolean", description: "Screenshots only" },
    walkthrough: { kind: "boolean", description: "Also join every flow's video, each after its title card, into walkthrough.mp4" },
    plan: { kind: "boolean", description: "Walk nothing: report the coverage of what is already captured" },
    local: { kind: "boolean", description: "With no shared walker serving, build the page and walk in this process alone" },
  },
  run: async ({ flags }, ctx) => {
    const argv = [
      "test/capture/run.ts",
      ...(flags.area === undefined ? [] : ["--area", flags.area]),
      ...(flags.flow === undefined ? [] : ["--flow", flags.flow]),
      ...(flags.workers === undefined ? [] : ["--workers", flags.workers]),
      ...(flags.out === undefined ? [] : ["--out", path.resolve(ctx.cwd, flags.out)]),
      ...(flags["no-video"] ? ["--no-video"] : []),
      ...(flags.walkthrough ? ["--walkthrough"] : []),
      ...(flags.plan ? ["--plan"] : []),
      ...(flags.local ? ["--local"] : []),
      ...(ctx.json ? ["--json"] : []),
    ];
    const child = spawn(process.execPath, argv, { cwd: path.join(ctx.rootDir, "apps/app"), stdio: ["ignore", ctx.json ? "pipe" : "inherit", "inherit"] });
    let written = "";
    child.stdout?.on("data", (chunk: Buffer) => { written += chunk.toString(); });
    const code = await new Promise<number>((resolve) => child.on("close", (exit) => resolve(exit ?? 1)));
    const summary = ctx.json ? (JSON.parse(written.slice(written.indexOf("{"))) as CaptureSummary) : undefined;
    if (code !== 0) return { ok: false, message: "a flow failed: its shot \"where it failed\" and the report say where", exitCode: code, ...(summary === undefined ? {} : { data: summary }) };
    return { ok: true, data: summary ?? {} };
  },
});
