import { spawn } from "node:child_process";
import path from "node:path";
import { defineCommand } from "../runner.ts";

export const captureCommand = defineCommand({
  name: "capture",
  summary: "Walk the real page over the fakes through every story's flows: screenshots, videos and a story coverage report",
  usage: "pnpm cli capture [--area a,b] [--flow area/id] [--workers n] [--no-video] [--walkthrough] [--plan] [--local] [--controls] [--out dir]",
  flags: {
    area: { kind: "string", description: "Only these areas, comma-separated (spec/app/<area>)" },
    flow: { kind: "string", description: "Only these flows, as comma-separated area/id pairs" },
    workers: { kind: "string", description: "Pages walked at once (default 4)" },
    out: { kind: "string", description: "Where the captures go (default captures/)" },
    "no-video": { kind: "boolean", description: "Screenshots only" },
    controls: { kind: "boolean", description: "Compare visible controls with Ask Alpha at each phone step in fresh launcher and standalone walks" },
    walkthrough: { kind: "boolean", description: "Also join every flow's video, each after its title card, into walkthrough.mp4" },
    plan: { kind: "boolean", description: "Walk nothing: report the coverage of what is already captured" },
    local: { kind: "boolean", description: "With no shared walker serving, build the page and walk in this process alone" },
  },
  run: async ({ flags }, ctx) => {
    if (flags.controls && (flags.plan || flags.walkthrough)) return { ok: false, message: "Use --controls on a fresh capture without --plan or --walkthrough." };
    const argv = [
      "test/capture/run.ts",
      ...(flags.area === undefined ? [] : ["--area", flags.area]),
      ...(flags.flow === undefined ? [] : ["--flow", flags.flow]),
      ...(flags.workers === undefined ? [] : ["--workers", flags.workers]),
      ...(flags.out === undefined ? [] : ["--out", path.resolve(ctx.cwd, flags.out)]),
      ...(flags["no-video"] ? ["--no-video"] : []),
      ...(flags.controls ? ["--controls"] : []),
      ...(flags.walkthrough ? ["--walkthrough"] : []),
      ...(flags.plan ? ["--plan"] : []),
      ...(flags.local ? ["--local"] : []),
      ...(ctx.json ? ["--json"] : []),
    ];
    const child = spawn(process.execPath, argv, { cwd: path.join(ctx.rootDir, "apps/app"), stdio: ["ignore", ctx.json ? "pipe" : "inherit", "inherit"] });
    let written = "";
    child.stdout?.on("data", (chunk: Buffer) => { written += chunk.toString(); });
    const code = await new Promise<number>((resolve) => child.on("close", (exit) => resolve(exit ?? 1)));
    const result = flags.controls ? written.trimEnd().split("\n").at(-1) : written.slice(written.indexOf("{"));
    const summary: unknown = ctx.json && result?.startsWith("{") && result.trimEnd().endsWith("}") ? JSON.parse(result) : undefined;
    if (code !== 0) {
      const message = flags.controls ? "Control inventory did not finish every requested walk" : "A flow failed. See the report and its failure screenshot.";
      return { ok: false, message, exitCode: code, ...(summary === undefined ? {} : { data: summary }) };
    }
    if (ctx.json && !summary) return { ok: false, message: "Capture returned no report" };
    return { ok: true, data: summary ?? {} };
  },
});
