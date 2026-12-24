import { execFileSync } from "node:child_process";
import fs from "node:fs";
import http from "node:http";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";
import { runInNewContext } from "node:vm";
import { Window } from "happy-dom";
import { afterEach, describe, expect, test, vi } from "vitest";
import { consoleLine } from "../src/commands/device/index.ts";
import { coverage, coverageLines, deviceReports, readQaList } from "../src/commands/qa/coverage.ts";
import type { Serial } from "../src/commands/qa/device-adb.ts";
import { actOnPrompt, insertPrompt, openPage, pageReader } from "../src/commands/qa/device-page.ts";
import { type DeviceCaseResult, receiptsOf, shotsOf } from "../src/commands/qa/device-run.ts";
import type { StoreTurn } from "../src/commands/qa/device-store.ts";
import { deviceRunEvidence, dropScreenshots, earlierResults } from "../src/commands/qa/device.ts";
import type { QaCase } from "../src/commands/qa/matrix.ts";
import { agentPack, rebuild } from "../src/commands/qa/rebuild.ts";
import {
  computeCaseJsonHash,
  computeHarnessHash,
  computePackHash,
  lookupScriptedPass,
  mapChangedFilesToAreas,
  readScriptedCache,
  recordScriptedPasses,
  run as runMatrix,
  scriptedCacheKey,
} from "../src/commands/qa/run.ts";
import { locked, locks, LockBusy } from "../src/commands/qa/shell.ts";
import { builtFrom, ensureServices } from "../src/commands/qa/services.ts";
import { commands, defineCommand, runCli } from "../src/index.ts";
import { asRecord } from "../src/runner.ts";
import { createRecorder, parseJsonObject as parseJson } from "./helpers.ts";

const tempDirs: string[] = [];

function writeFiles(root: string, files: Readonly<Record<string, string>>): void {
  for (const [rel, content] of Object.entries(files)) {
    const abs = path.join(root, rel);
    fs.mkdirSync(path.dirname(abs), { recursive: true });
    fs.writeFileSync(abs, content, "utf8");
  }
}

function makeTempDir(prefix: string, files?: Readonly<Record<string, string>>): string {
  const created = fs.mkdtempSync(path.join(os.tmpdir(), prefix));
  if (files) writeFiles(created, files);
  tempDirs.push(created);
  return created;
}

async function withHttpServer(
  handler: http.RequestListener,
  run: (origin: string) => Promise<void>,
): Promise<void> {
  const server = http.createServer(handler);
  await new Promise<void>((resolve) => {
    server.listen(0, "127.0.0.1", resolve);
  });
  const addr = server.address() as AddressInfo;
  const origin = `http://127.0.0.1:${String(addr.port)}`;
  try {
    await run(origin);
  } finally {
    await new Promise<void>((resolve, reject) => {
      server.close((error) => {
        if (error) reject(error);
        else resolve();
      });
    });
  }
}

function createMiniSpecProject(): string {
  const root = makeTempDir("alpha-cli-story-qa-");
  writeFiles(root, {
    "package.json": JSON.stringify({ name: "mini-story-app", private: true, type: "module" }),
    "vitest.config.mjs": "export default { test: { globals: true } };\n",
    "spec/index.md": [
      "# Mini app",
      "",
      "## Domain",
      "",
      "### Counter starts at zero",
      "```quint",
      "module mini {",
      "  var count: int",
      "  action init = { count' = 0 }",
      "}",
      "```",
      "",
      "## Story: Increment the counter",
      "Pressing plus adds one.",
      "",
      "### Plus adds one",
      "```quint",
      "action step = { count' = count + 1 }",
      "```",
      "",
      "## Story: Reset the counter",
      "Pressing reset sets count back to zero.",
      "",
      "### Reset zeroes count",
      "```quint",
      "action reset = { count' = 0 }",
      "```",
      "",
    ].join("\n"),
    "src/counter.ts": [
      "// spec/index.md, \"Story: Increment the counter\"",
      "export function increment(n: number): number {",
      "  return n + 1;",
      "}",
      "",
    ].join("\n"),
    "test/counter.test.ts": [
      'import assert from "node:assert/strict";',
      'import { increment } from "../src/counter.ts";',
      "",
      'test("pressing plus adds one", () => {',
      "  // spec/index.md, \"Story: Increment the counter\"",
      "  assert.equal(increment(1), 2);",
      "});",
      "",
    ].join("\n"),
  });
  return root;
}

afterEach(() => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    if (dir) fs.rmSync(dir, { recursive: true, force: true });
  }
});

describe("pnpm cli emulate", () => {
  test("delegates status and audit with --json and enforces --strict-verified", async () => {
    const root = makeTempDir("alpha-cli-emulate-");
    writeFiles(root, {
      "src/maps.ts": 'export const mapsEndpoint = process.env.GOOGLE_MAPS_API_KEY ?? "https://maps.googleapis.com/maps/api/geocode/json";\n',
      "emulators/maps.ts": "export const mapsEmulator = true;\n",
      "emulators/manifest.json": JSON.stringify({
        version: 1,
        entries: [
          {
            service: "google-maps",
            kind: "http",
            provider: "vibestack-custom",
            baseUrlEnv: "GOOGLE_MAPS_BASE_URL",
            files: ["emulators/maps.ts"],
            status: "unverified",
            contractHash: "",
          },
        ],
      }),
    });

    const statusRec = createRecorder();
    expect(await runCli({ argv: ["emulate", "status", "--json"], commands, rootDir: root, cwd: root, io: statusRec.io })).toBe(0);
    const statusJson = parseJson(statusRec.out());
    expect(statusJson.ok).toBe(true);
    expect(statusJson.command).toBe("emulate");
    expect(statusJson.data).toMatchObject({
      ok: true,
      strictVerified: false,
      summary: { total: 1, verified: 0, unverified: 1, stale: 0 },
    });

    const strictRec = createRecorder();
    expect(await runCli({ argv: ["emulate", "status", "--strict-verified", "--json"], commands, rootDir: root, cwd: root, io: strictRec.io })).toBe(1);
    const strictJson = parseJson(strictRec.out());
    expect(strictJson.ok).toBe(false);
    expect(strictJson.command).toBe("emulate");
    expect(strictJson.error).toContain("1 unverified");

    for (const argv of [["emulate", "status"], ["emulate", "status", "--strict-verified"]]) {
      const shown = createRecorder();
      await runCli({ argv, commands, rootDir: root, cwd: root, io: shown.io });
      expect(shown.out() + shown.err()).toMatch(/0 stale\n[^\n]*google-maps/u);
    }

    const auditRec = createRecorder();
    expect(await runCli({ argv: ["emulate", "audit", "--json"], commands, rootDir: root, cwd: root, io: auditRec.io })).toBe(0);
    const auditJson = parseJson(auditRec.out());
    expect(auditJson.ok).toBe(true);
    expect(auditJson.data).toMatchObject({ ok: true });
  });

  test("supports capture and verify with repeatable --header and --ignore-key flags", async () => {
    const root = makeTempDir("alpha-cli-emulate-capture-");
    writeFiles(root, {
      "emulators/demo.ts": "export const demo = 1;\n",
      "emulators/manifest.json": JSON.stringify({
        version: 1,
        entries: [
          {
            service: "demo-api",
            kind: "http",
            provider: "vibestack-custom",
            baseUrlEnv: "DEMO_API_BASE_URL",
            files: ["emulators/demo.ts"],
            status: "unverified",
            contractHash: "",
          },
        ],
      }),
    });

    const seenHeaders: Array<Record<string, string | string[] | undefined>> = [];
    await withHttpServer(
      (req, res) => {
        seenHeaders.push(req.headers);
        res.statusCode = 200;
        res.setHeader("content-type", "application/json");
        const isEmulator = req.url?.startsWith("/emu");
        res.end(
          JSON.stringify({
            id: isEmulator ? "emu-1" : "live-1",
            status: "ok",
            traceId: isEmulator ? 42 : "trace-live",
          }),
        );
      },
      async (origin) => {
        const captureRec = createRecorder();
        expect(
          await runCli({
            argv: [
              "emulate",
              "capture",
              "--service",
              "demo-api",
              "--url",
              `${origin}/live`,
              "--header",
              "X-First: one",
              "--header",
              "X-Second: two",
              "--out",
              "emulators/captures/demo-api/live.json",
              "--json",
            ],
            commands,
            rootDir: root,
            cwd: root,
            io: captureRec.io,
          }),
        ).toBe(0);
        const captureJson = parseJson(captureRec.out());
        expect(captureJson.ok).toBe(true);
        expect(captureJson.data).toMatchObject({
          ok: true,
          service: "demo-api",
          status: 200,
          outFile: "emulators/captures/demo-api/live.json",
        });
        expect(seenHeaders[0]?.["x-first"]).toBe("one");
        expect(seenHeaders[0]?.["x-second"]).toBe("two");

        const verifyRec = createRecorder();
        expect(
          await runCli({
            argv: [
              "emulate",
              "verify",
              "--service",
              "demo-api",
              "--capture",
              "emulators/captures/demo-api/live.json",
              "--emulator-url",
              `${origin}/emu`,
              "--ignore-key",
              "traceId",
              "--ignore-key",
              "unusedKey",
              "--json",
            ],
            commands,
            rootDir: root,
            cwd: root,
            io: verifyRec.io,
          }),
        ).toBe(0);
        const verifyJson = parseJson(verifyRec.out());
        expect(verifyJson.ok).toBe(true);
        expect(verifyJson.data).toMatchObject({
          ok: true,
          service: "demo-api",
          issues: [],
        });

        const strictAfterRec = createRecorder();
        expect(
          await runCli({
            argv: ["emulate", "status", "--strict-verified", "--json"],
            commands,
            rootDir: root,
            cwd: root,
            io: strictAfterRec.io,
          }),
        ).toBe(0);
      },
    );
  });

  test("emulate twins rejects a relative emulator checkout before starting a browser", async () => {
    const root = makeTempDir("alpha-cli-twins-");
    const result = createRecorder();
    vi.stubEnv("VIBESTACK_EMULATORS_DIR", "../untrusted");
    try {
      const argv = ["emulate", "twins", "gmail", "--run", "qa", "--browse", "--json"];
      expect(await runCli({ argv, commands, rootDir: root, cwd: root, io: result.io })).toBe(2);
      expect(parseJson(result.out())).toMatchObject({ ok: false });
      expect(result.out()).toContain("VIBESTACK_EMULATORS_DIR");
    } finally {
      vi.unstubAllEnvs();
    }
  });

  test.runIf(process.env.VIBESTACK_EMULATORS_DIR)("emulate twins drives two local sites and returns the named browser links", { timeout: 120_000 }, async () => {
    const root = path.resolve(import.meta.dirname, "../../..");
    const result = createRecorder();
    const argv = ["emulate", "twins", "gmail", "gcal", "--run", "qa", "--browse", "--json"];
    expect(await runCli({ argv, commands, rootDir: root, cwd: root, io: result.io })).toBe(0);
    const { origin } = new URL(process.env.VIBESTACK_TWINS_URL ?? "http://127.0.0.1:4319");
    expect(parseJson(result.out())).toMatchObject({
      ok: true,
      data: {
        run: "qa",
        sites: [{ id: "gmail", url: origin + "/sites/gmail/?run=qa" }, { id: "gcal", url: origin + "/sites/gcal/?run=qa" }],
        verified: ["gmail", "gcal"],
      },
    });
  });

  test("returns exit code 2 for unknown emulate subcommands and unknown flags", async () => {
    const root = makeTempDir("alpha-cli-emulate-err-");
    const badSub = createRecorder();
    expect(await runCli({ argv: ["emulate", "bogus", "--json"], commands, rootDir: root, cwd: root, io: badSub.io })).toBe(2);
    expect(parseJson(badSub.out()).ok).toBe(false);

    const badFlag = createRecorder();
    expect(await runCli({ argv: ["emulate", "status", "--unknown-flag", "--json"], commands, rootDir: root, cwd: root, io: badFlag.io })).toBe(2);
    expect(parseJson(badFlag.out()).ok).toBe(false);
  });

  test("defineCommand supports multiple flags with strict unknown-flag rejection", async () => {
    const root = makeTempDir("alpha-cli-multi-");
    const echoMulti = defineCommand({
      name: "echo-multi",
      summary: "Echo repeatable flags",
      flags: {
        header: { kind: "string", multiple: true, description: "Repeatable header" },
        "ignore-key": { kind: "string", multiple: true, description: "Repeatable key" },
        verbose: { kind: "boolean", short: "v", multiple: true, description: "Repeatable verbosity" },
      },
      run: ({ flags }) => ({ ok: true, data: flags }),
    });

    const okRec = createRecorder();
    expect(
      await runCli({
        argv: [
          "echo-multi",
          "--header",
          "X-One: 1",
          "--header",
          "X-Two: 2",
          "--ignore-key",
          "id",
          "--ignore-key",
          "ts",
          "-v",
          "-v",
          "--json",
        ],
        commands: [echoMulti],
        rootDir: root,
        cwd: root,
        io: okRec.io,
      }),
    ).toBe(0);
    expect(parseJson(okRec.out()).data).toEqual({
      header: ["X-One: 1", "X-Two: 2"],
      "ignore-key": ["id", "ts"],
      verbose: [true, true],
    });

    const emptyRec = createRecorder();
    expect(await runCli({ argv: ["echo-multi", "--json"], commands: [echoMulti], rootDir: root, cwd: root, io: emptyRec.io })).toBe(0);
    expect(parseJson(emptyRec.out()).data).toEqual({ header: [], "ignore-key": [], verbose: [] });

    const badRec = createRecorder();
    expect(await runCli({ argv: ["echo-multi", "--bogus", "--json"], commands: [echoMulti], rootDir: root, cwd: root, io: badRec.io })).toBe(2);
    expect(parseJson(badRec.out()).ok).toBe(false);
  });
});

async function verifyManualCounterPass(root: string, branch: string): Promise<void> {
  const rec = createRecorder();
  const code = await runCli({
    argv: ["qa", "run", "--stories", "--changed", "--summary", "--branch", branch, "--json"],
    commands,
    rootDir: root,
    cwd: root,
    io: rec.io,
  });
  expect(code, rec.out()).toBe(0);
  const storyId = 'spec/index.md, "Story: Increment the counter"';
  expect(parseJson(rec.out()).data).toMatchObject({
    ok: true,
    skipped: false,
    plan: {
      summary: { stale: 1, cached: 0, selected: 1, uncovered: 1 },
      selectedStoryIds: [storyId],
    },
    ranTestFiles: ["test/counter.test.ts"],
    recorded: [{ branch, storyId, status: "pass", testFiles: ["test/counter.test.ts"] }],
  });
}

describe("pnpm cli qa story-driven commands", () => {
  test("supports status, plan, record, stories, run --stories/--changed, and clean with --json", async () => {
    const root = createMiniSpecProject();

    const statusRec = createRecorder();
    expect(await runCli({ argv: ["qa", "status", "--branch", "feat/demo", "--json"], commands, rootDir: root, cwd: root, io: statusRec.io })).toBe(0);
    const statusJson = parseJson(statusRec.out());
    expect(statusJson.ok).toBe(true);
    expect(statusJson.command).toBe("qa");
    expect(statusJson.data).toMatchObject({
      ok: true,
      branch: "feat/demo",
      coverage: { covered: 1, uncovered: 1, total: 2 },
      summary: { total: 2, cached: 0, new: 1, uncovered: 1 },
    });

    const planRec = createRecorder();
    expect(
      await runCli({
        argv: ["qa", "plan", "--changed", "--story", "Increment the counter", "--branch", "feat/demo", "--json"],
        commands,
        rootDir: root,
        cwd: root,
        io: planRec.io,
      }),
    ).toBe(0);
    const planJson = parseJson(planRec.out());
    expect(planJson.ok).toBe(true);
    expect(planJson.data).toMatchObject({
      ok: true,
      summary: { total: 1, new: 1, selected: 1 },
      selectedTestFiles: ["test/counter.test.ts"],
    });

    const recordRec = createRecorder();
    expect(
      await runCli({
        argv: [
          "qa",
          "record",
          "--story",
          "Increment the counter",
          "--status",
          "pass",
          "--note",
          "verified manually",
          "--branch",
          "feat/demo",
          "--json",
        ],
        commands,
        rootDir: root,
        cwd: root,
        io: recordRec.io,
      }),
    ).toBe(0);
    const recordJson = parseJson(recordRec.out());
    expect(recordJson.ok).toBe(true);
    expect(recordJson.data).toMatchObject({
      ok: true,
      receipt: {
        storyId: 'spec/index.md, "Story: Increment the counter"',
        status: "pass",
        branch: "feat/demo",
        manual: true,
        note: "verified manually",
      },
    });

    await verifyManualCounterPass(root, "feat/demo");
    const traceRec = createRecorder();
    expect(await runCli({
      argv: ["qa", "trace", "--story", "Increment the counter", "--branch", "feat/demo", "--json"],
      commands, rootDir: root, cwd: root, io: traceRec.io,
    })).toBe(0);
    expect(parseJson(traceRec.out()).data).toMatchObject({
      ok: true,
      summary: { total: 1, linked: 1, passing: 1 },
      stories: [{
        id: 'spec/index.md, "Story: Increment the counter"',
        srcFiles: ["src/counter.ts"],
        journeyFiles: ["test/counter.test.ts"],
        qa: { status: "cached", receipt: { branch: "feat/demo", manual: false } },
      }],
    });
    const cachedPlanRec = createRecorder();
    expect(
      await runCli({
        argv: ["qa", "plan", "--changed", "--branch", "feat/demo", "--json"],
        commands,
        rootDir: root,
        cwd: root,
        io: cachedPlanRec.io,
      }),
    ).toBe(0);
    expect(parseJson(cachedPlanRec.out()).data).toMatchObject({
      summary: { total: 2, cached: 1, uncovered: 1, selected: 0 },
      selectedTestFiles: [],
    });

    const storiesRec = createRecorder();
    expect(
      await runCli({
        argv: ["qa", "stories", "--changed", "--branch", "feat/demo", "--json"],
        commands,
        rootDir: root,
        cwd: root,
        io: storiesRec.io,
      }),
    ).toBe(0);
    expect(parseJson(storiesRec.out()).data).toMatchObject({
      ok: true,
      skipped: true,
      ranTestFiles: [],
    });

    const runStoriesRec = createRecorder();
    expect(
      await runCli({
        argv: ["qa", "run", "--stories", "--changed", "--branch", "feat/demo", "--json"],
        commands,
        rootDir: root,
        cwd: root,
        io: runStoriesRec.io,
      }),
    ).toBe(0);
    expect(parseJson(runStoriesRec.out()).data).toMatchObject({
      ok: true,
      skipped: true,
      ranTestFiles: [],
    });

    const runChangedRec = createRecorder();
    expect(
      await runCli({
        argv: ["qa", "run", "--changed", "--branch", "feat/demo", "--json"],
        commands,
        rootDir: root,
        cwd: root,
        io: runChangedRec.io,
      }),
    ).toBe(0);
    expect(parseJson(runChangedRec.out()).data).toMatchObject({
      ok: true,
      skipped: true,
      ranTestFiles: [],
    });

    const conflictRec = createRecorder();
    expect(
      await runCli({
        argv: ["qa", "run", "--stories", "--area", "phone", "--json"],
        commands,
        rootDir: root,
        cwd: root,
        io: conflictRec.io,
      }),
    ).toBe(2);
    expect(parseJson(conflictRec.out()).ok).toBe(false);

    const cleanRec = createRecorder();
    expect(await runCli({ argv: ["qa", "clean", "--json"], commands, rootDir: root, cwd: root, io: cleanRec.io })).toBe(0);
    expect(parseJson(cleanRec.out()).data).toMatchObject({ ok: true, removed: true });

    const afterCleanRec = createRecorder();
    expect(await runCli({ argv: ["qa", "status", "--branch", "feat/demo", "--json"], commands, rootDir: root, cwd: root, io: afterCleanRec.io })).toBe(0);
    expect(parseJson(afterCleanRec.out()).data).toMatchObject({
      summary: { total: 2, cached: 0, new: 1, uncovered: 1 },
    });
  });

  test("rejects a passive test-file citation and keeps the trace diagnostics and repair instructions", async () => {
    const root = createMiniSpecProject();
    writeFiles(root, {
      "test/counter.test.ts": [
        '// spec/index.md, "Story: Increment the counter"',
        'import { increment } from "../src/counter.ts";',
        "export const checked = increment(1);",
      ].join("\n"),
    });
    const rec = createRecorder();
    expect(await runCli({ argv: ["qa", "trace", "--json"], commands, rootDir: root, cwd: root, io: rec.io })).toBe(1);
    const result = parseJson(rec.out());
    const data = asRecord(result.data);
    expect(result.ok).toBe(false);
    expect(result.error).toContain('active test citing spec/index.md, "Story: Increment the counter"');
    expect(data).toMatchObject({ ok: false, summary: { total: 2, linked: 0, passing: 0, incomplete: 1, modelOnly: 1 } });
    expect(data?.problems).toContain(result.error);
    expect(data?.next).toContain("qa trace");
  });

  test("lists the blank Browser address steps and the local Sent read without counting voice or device checks as typed prompts", () => {
    const qa = path.resolve(import.meta.dirname, "../src/commands/qa");
    const found = coverage(readQaList(path.join(qa, "qa-list.json"), []), path.join(qa, "matrix"), [], []);
    expect(found.problems).toEqual([]);
    expect(found.unlisted).toEqual([]);
    const ids = (line: string) => found.lines.find((item) => item.line === line)?.cases.map((one) => one.id);
    expect(ids("Open the browser (the steps that follow it)")).toEqual(expect.arrayContaining([
      "browser.edit-blank", "browser.fill-blank", "browser.clear-blank", "browser.cancel-blank",
    ]));
    expect(ids("Tap Sent (local test mailbox only)")).toEqual(["inbox.sent-folder"]);
    expect(ids("Agent should be able to fill in any labeled value and press any button on screen in any view")).toContain("screen.reset-calendar-search");
    const untyped = found.uncovered.join("\n");
    expect(untyped).toContain("Home: Stop (while Alpha is talking)");
    for (const number of [10, 11, 12, 13, 23, 24, 30, 31]) {
      expect(untyped).toContain(`Owner bugs: #${String(number)} `);
    }
  });

  test("surfaces spec story coverage in qa coverage when rootDir is provided while keeping direct calls intact", () => {
    const root = createMiniSpecProject();
    const matrixDir = path.join(root, "matrix");
    writeFiles(root, {
      "matrix/demo.json": JSON.stringify([
        {
          id: "demo.inc",
          prompt: "Increment the counter",
          startView: "Home",
          fixture: "none",
          outward: false,
          expect: {},
        },
      ]),
    });

    const withoutRoot = coverage([{ section: "Demo", line: "Increment the counter" }], matrixDir, [], []);
    expect(withoutRoot.specStories).toBeUndefined();

    const withRoot = coverage([{ section: "Demo", line: "Increment the counter" }], matrixDir, [], [], root);
    expect(withRoot.specStories).toEqual({
      total: 2,
      covered: 1,
      uncovered: 1,
      uncoveredStories: ['spec/index.md, "Story: Reset the counter"'],
      bySpec: {
        "spec/index.md": { total: 2, covered: 1, uncovered: 1 },
      },
    });
    const rendered = coverageLines(withRoot).join("\n");
    expect(rendered).toContain("spec stories: 2 total, 1 covered by active journeys, 1 uncovered");
    expect(rendered).toContain('uncovered story: spec/index.md, "Story: Reset the counter"');
  });

  test("forwards --summary on qa run --stories --summary --json and rejects conflicting matrix/device flags on story subcommands", async () => {
    const root = createMiniSpecProject();
    const recordRec = createRecorder();
    expect(
      await runCli({
        argv: ["qa", "record", "--story", "Increment the counter", "--status", "pass", "--branch", "feat/summary", "--json"],
        commands,
        rootDir: root,
        cwd: root,
        io: recordRec.io,
      }),
    ).toBe(0);

    await verifyManualCounterPass(root, "feat/summary");
    const summaryRun = createRecorder();
    expect(
      await runCli({
        argv: ["qa", "run", "--stories", "--changed", "--summary", "--branch", "feat/summary", "--json"],
        commands,
        rootDir: root,
        cwd: root,
        io: summaryRun.io,
      }),
    ).toBe(0);
    const runData = parseJson(summaryRun.out()).data as { readonly plan: Record<string, unknown> };
    expect(runData.plan.stories).toBeUndefined();
    expect(runData.plan.selectedStoryIds).toEqual([]);

    const conflictMatrix: readonly (readonly string[])[] = [
      ["qa", "trace", "--area", "phone", "--json"],
      ["qa", "plan", "--area", "phone", "--json"],
      ["qa", "status", "--jobs", "2", "--json"],
      ["qa", "status", "--serial", "emulator-5554", "--json"],
      ["qa", "record", "--timeout", "60", "--json"],
      ["qa", "clean", "--only", "phone.call", "--json"],
      ["qa", "plan", "--model", "scripted", "--json"],
      ["qa", "status", "--model", "scripted", "--json"],
      ["qa", "run", "--stories", "--changed-areas", "--json"],
    ];
    for (const argv of conflictMatrix) {
      const rec = createRecorder();
      expect(await runCli({ argv, commands, rootDir: root, cwd: root, io: rec.io })).toBe(2);
      expect(parseJson(rec.out()).ok).toBe(false);
    }
  });

  test("QA readers share a lock, a writer times out and a failed command releases its lock", async () => {
    const name = `test-${crypto.randomUUID()}.lock`;
    try {
      await locked(name, true, async () => {
        await expect(locked(name, true, () => Promise.resolve("read"), 1)).resolves.toBe("read");
        await expect(locked(name, false, () => Promise.resolve("write"), 0)).rejects.toBeInstanceOf(LockBusy);
      });
      await expect(locked(name, false, async () => {
        await expect(locked(name, true, () => Promise.resolve("read"), 0.1)).rejects.toBeInstanceOf(LockBusy);
        throw new Error("test failure");
      }, 2)).rejects.toThrow("test failure");
      await expect(locked(name, false, () => Promise.resolve("recovered"), 2)).resolves.toBe("recovered");
    } finally {
      fs.rmSync(path.join(locks, name), { force: true });
    }
  });

  test("device QA releases its ADB port when the WebView has no launcher page", async () => {
    await withHttpServer((_, res) => res.end("[]"), async (origin) => {
      const port = new URL(origin).port;
      const requests: string[][] = [];
      const adb = {
        serial: "emulator-5554" as Serial,
        shell: () => Promise.resolve("123"),
        host: (args: readonly string[]) => {
          requests.push([...args]);
          return Promise.resolve(port);
        },
      };
      await expect(openPage(adb)).rejects.toThrow("no page");
      expect(requests).toEqual([
        ["forward", "tcp:0", "localabstract:webview_devtools_remote_123"],
        ["forward", "--remove", "tcp:" + port],
      ]);
    });
  });

  test("device console names the line of the source a page logged from", () => {
    expect(consoleLine({ method: "Runtime.consoleAPICalled", params: { type: "log", args: [], stackTrace: { callFrames: [{ url: "page.js", lineNumber: 4 }] } } })?.source).toBe("page.js:5");
    expect(consoleLine({ method: "Runtime.exceptionThrown", params: { exceptionDetails: { url: "page.js", lineNumber: 0, text: "Uncaught" } } })?.source).toBe("page.js:1");
  });

  test("device QA retires only its own generated screenshots from the same phone", () => {
    const dir = makeTempDir("alpha-qa-owned-");
    const other = makeTempDir("alpha-qa-other-");
    const file = path.join(dir, "report.json");
    const image = "note.2026-12-13T09-00-00-003Z.view.png";
    const device = { screenshot: path.join(dir, "notes.png"), viewScreenshot: path.join(dir, image), reviewScreenshot: path.join(other, image) };
    for (const target of Object.values(device)) fs.writeFileSync(target, "test");
    fs.writeFileSync(file, JSON.stringify({ serial: "first", results: [{ id: "note", status: "pass", device }] }));
    const dangling = path.join(dir, "dangling");
    fs.symlinkSync(path.join(dir, "missing"), dangling);
    expect(() => earlierResults(dangling, "first")).toThrow("regular file");
    expect(() => earlierResults(file, "second")).toThrow("different or unknown device");
    const [prior] = earlierResults(file, "first");
    if (!prior) throw new Error("missing previous QA record");
    dropScreenshots(prior, dir);
    expect(Object.values(device).map((target) => fs.existsSync(target))).toEqual([true, false, true]);
  });

  test("an aborted QA attempt removes only its own screenshots, even after a partial capture", () => {
    const dir = makeTempDir("alpha-qa-device-");
    const capture = (keep: boolean) => {
      using attempt = shotsOf(dir, "note", 0);
      const file = attempt.shot("png");
      fs.writeFileSync(file, "image");
      if (keep) attempt.keep();
      else throw new Error("aborted");
      return file;
    };
    expect(() => capture(false)).toThrow("aborted");
    expect(fs.readdirSync(dir)).toEqual([]);
    const kept = capture(true);
    expect(() => capture(false)).toThrow(/EEXIST/);
    expect(fs.readFileSync(kept, "utf8")).toBe("image");
    expect(fs.statSync(kept).mode & 0o077).toBe(0);
  });

  test("qa device accounts for writes on every branch while keeping only the first selected screenshot and score", () => {
    const dir = makeTempDir("alpha-qa-device-");
    using run = deviceRunEvidence(new Set(["note", "first", "second"]), dir);
    let sequence = 0;
    function result(id: string, turn: Partial<StoreTurn>): DeviceCaseResult {
      const screenshot = path.join(dir, `${id}.2026-12-13T09-00-00-00${++sequence}Z.png`);
      fs.writeFileSync(screenshot, "private picture");
      return {
        id, area: "notes", prompt: "private prompt", status: "pass", checks: [],
        device: {
          outward: false, typedWith: "adb-input", settled: true, waitedMs: 500, startedOn: "Home", startedIn: [], viewAtAsk: "Home", focus: "Home",
          shownReplies: [], screenshot, viewScreenshot: undefined, reviewScreenshot: undefined, agentLog: ["private log"],
          turn: { messageId: String(sequence), viewAtAsk: "Home", reply: "private reply", actions: [], steps: [], operations: [], failureKind: "", modelCalls: [], ...turn },
        },
      };
    }
    const selected = result("note", { steps: [{ action: "NOTES_CREATE", outcome: "RecordedDone", args: { title: "torch" } }] });
    run.add(result("seed", {
      actions: ["CLOCK_TIMER"], steps: [{ action: "NOTES_UPDATE", outcome: "RecordedPartly", args: { text: "private note" } }],
    }), "first");
    run.add(selected, "first");
    expect(run.lit()).toBe(false);
    run.add({ id: "first", area: "notes", prompt: "read", status: "error", checks: [] }, "first");
    run.add(result("seed", {
      operations: [{ type: "set_flashlight", phase: "Applied", proposalId: "p", settled: true, reviewed: true, operation: "private request", result: "private receipt" }],
    }), "second");
    run.add({ ...result("note", {
      steps: [{ action: "NOTES_CREATE", outcome: "RecordedDone", args: { title: "private repeat" } }],
    }), status: "fail" }, "second");
    run.add(result("second", {}), "second");
    expect(run.lit()).toBe(true);
    expect(fs.readdirSync(dir).sort()).toEqual(["note.2026-12-13T09-00-00-001Z.png", "second.2026-12-13T09-00-00-005Z.png"]);
    expect([...run.results.keys()]).toEqual(["note", "first", "second"]);
    expect(run.results.get("note")).toEqual(selected);
    expect(run.attempts).toEqual([
      { attempt: 1, id: "seed", forCase: "first", role: "prerequisite", status: "pass", leftovers: ["NOTES_UPDATE (RecordedPartly)", "CLOCK_TIMER ran with no step recorded; what it wrote is unknown"] },
      { attempt: 2, id: "note", forCase: "first", role: "selected", status: "pass", leftovers: ["NOTES_CREATE (RecordedDone)"] },
      { attempt: 3, id: "first", forCase: "first", role: "selected", status: "error" },
      { attempt: 4, id: "seed", forCase: "second", role: "prerequisite", status: "pass", leftovers: ["set_flashlight applied on the phone"] },
      { attempt: 5, id: "note", forCase: "second", role: "repeat", status: "fail", leftovers: ["NOTES_CREATE (RecordedDone)"] },
      { attempt: 6, id: "second", forCase: "second", role: "selected", status: "pass", leftovers: [] },
    ]);
    expect(run.sideEffects).toEqual([
      { attempt: 1, id: "seed", what: "NOTES_UPDATE (RecordedPartly)", detail: undefined },
      { attempt: 2, id: "note", what: "NOTES_CREATE", detail: { title: "torch" } },
      { attempt: 4, id: "seed", what: "set_flashlight (Applied)", detail: undefined },
      { attempt: 5, id: "note", what: "NOTES_CREATE", detail: undefined },
    ]);
    expect(JSON.stringify([run.attempts, run.sideEffects])).not.toContain("private");
    const reported = (phase: string) => receiptsOf(result("receipt", { operations: [{ type: "set_volume", phase, proposalId: "p", settled: true, reviewed: true, operation: {}, result: null }] }).device?.turn);
    expect(["Receipted ReportedApplied", "Receipted ReportedNothingRan", "Receipted ReportedUnknown"].flatMap(reported).map((one) => one.outcome)).toEqual(["applied", "failed", "unknown"]);
    const pending = result("later", {});
    {
      using aborted = deviceRunEvidence(new Set(["later"]), dir);
      aborted.add(pending, "later");
    }
    expect(fs.existsSync(pending.device!.screenshot)).toBe(false);
    expect(fs.existsSync(selected.device!.screenshot)).toBe(true);
  });

  test("detects staleness in builtFrom for .vibe, vibestack/emulate, and vibestack/redact edits and filters tmpdir deviceReports", () => {
    const root = makeTempDir("alpha-cli-services-");
    writeFiles(root, {
      "packages/eliza-harness/src/pinned.vibe": "export const pinned = 1;\n",
      "vibestack/emulate/server.ts": "export const emu = 1;\n",
      "vibestack/redact.ts": "export const redact = 1;\n",
    });
    const bump = (rel: string, seconds: number) => {
      const target = path.join(root, rel);
      const when = new Date(seconds * 1000);
      fs.utimesSync(target, when, when);
    };
    bump("packages/eliza-harness/src/pinned.vibe", 1_700_000_001);
    bump("vibestack/emulate/server.ts", 1_700_000_001);
    bump("vibestack/redact.ts", 1_700_000_001);

    const initial = builtFrom(root);
    bump("packages/eliza-harness/src/pinned.vibe", 1_700_000_010);
    const afterVibe = builtFrom(root);
    expect(afterVibe).not.toBe(initial);

    bump("vibestack/emulate/server.ts", 1_700_000_020);
    const afterEmu = builtFrom(root);
    expect(afterEmu).not.toBe(afterVibe);

    bump("vibestack/redact.ts", 1_700_000_030);
    const afterRedact = builtFrom(root);
    expect(afterRedact).not.toBe(afterEmu);
    try {
      vi.stubEnv("NODE_ENV", "development");
      vi.stubEnv("ALPHA_DEV_TRAJECTORIES", "1");
      const recording = builtFrom(root);
      vi.stubEnv("NODE_ENV", "production");
      expect(builtFrom(root)).not.toBe(recording);
      vi.stubEnv("NODE_ENV", "development");
      vi.stubEnv("ALPHA_DEV_TRAJECTORIES", undefined);
      expect(builtFrom(root)).not.toBe(recording);
    } finally {
      vi.unstubAllEnvs();
    }

    const matchingDir = makeTempDir("alpha-qa-device-");
    const unrelatedDir = makeTempDir("alpha-cli-other-");
    writeFiles(matchingDir, { "report.json": JSON.stringify({ serial: "pixel-1", results: [] }) });
    writeFiles(unrelatedDir, { "report.json": JSON.stringify({ serial: "unrelated-1", results: [] }) });

    const found = deviceReports([os.tmpdir()]);
    expect(found).toContain(path.join(matchingDir, "report.json"));
    expect(found).not.toContain(path.join(unrelatedDir, "report.json"));
  });

  test("qa rebuild builds a package committed on top of the pin from its own source, and tries a broken first build again", async () => {
    const plugin = "@elizaos/plugin-x";
    const manifest = (name: string) => JSON.stringify({ name, type: "module", main: "dist/index.js", scripts: { build: "build" } });
    const root = fs.realpathSync(makeTempDir("alpha-cli-qa-rebuild-", {
      "bin/pnpm": "#!/bin/sh\nrm -rf dist && cp -R src dist\n",
      "spec/lock.json": "{}",
      "apps/app/package.json": "{}",
      "apps/agent/package.json": "{}",
      "apps/agent/host/policy.json": JSON.stringify({ plugins: { load: [plugin] } }),
      "apps/agent/src/bundle/manifest.json": "{}",
      "apps/agent/src/bundle/agent.mjs": "",
      ".eliza/spec/lock.json": "{}",
      ".eliza/.gitignore": "dist\n",
      ".eliza/packages/core/package.json": manifest("@elizaos/core"),
      ".eliza/packages/core/src/index.js": "export const a = ;\n",
      ".eliza/packages/plugin-x/package.json": manifest(plugin),
      ".eliza/packages/plugin-x/src/index.js": 'export const v = "pin";\n',
    }));
    fs.chmodSync(path.join(root, "bin/pnpm"), 0o755);
    const eliza = path.join(root, ".eliza");
    const git = (cwd: string, ...args: string[]) => execFileSync("git", ["-c", "user.name=qa", "-c", "user.email=qa@example.test", ...args], { cwd, encoding: "utf8" }).trim();
    git(root, "init", "--quiet");
    git(eliza, "init", "--quiet");
    const commit = () => {
      git(eliza, "add", ".");
      git(eliza, "commit", "--quiet", "--no-verify", "-m", "source");
      return git(eliza, "rev-parse", "HEAD");
    };
    const pin = commit();
    writeFiles(root, {
      "eliza.lock.json": JSON.stringify({ commit: pin }),
      [`home/.cache/alpha/eliza-pack/${pin.slice(0, 12)}/packages/plugin-x/dist/index.js`]: 'export const v = "pin";\n',
      ".eliza/packages/plugin-x/src/index.js": 'export const v = "edited";\n',
    });
    commit();
    vi.stubEnv("HOME", path.join(root, "home"));
    vi.stubEnv("PATH", `${path.join(root, "bin")}:${process.env.PATH ?? ""}`);
    vi.stubEnv("ALPHA_ELIZA_DIR", undefined);
    try {
      const again = async () => {
        const { ok, steps } = await rebuild(root, false, false, false, () => undefined);
        return { ok, steps: steps.map((one) => [one.step, one.ran?.ok]) };
      };
      expect(await again()).toEqual({ ok: false, steps: [["build @elizaos/core", false], [`build ${plugin}`, true], ["build the agent pack", true]] });
      expect(fs.readFileSync(path.join(eliza, "packages/plugin-x/dist/index.js"), "utf8")).toContain("edited");
      expect(await again()).toEqual({ ok: false, steps: [["build @elizaos/core", false]] });
    } finally {
      vi.unstubAllEnvs();
    }
  }, 60_000);

  test("QA services killed by a signal while starting are started once more and then reported", async () => {
    const root = makeTempDir("alpha-cli-qa-killed-", { "packages/eliza-harness/src/qa.ts": 'process.kill(process.pid, "SIGKILL");\n' });
    vi.stubEnv("HOME", path.join(root, "home"));
    const said: string[] = [];
    try {
      await expect(ensureServices(root, (line) => said.push(line))).rejects.toThrow("twice (SIGKILL)");
      expect(said.filter((line) => line.includes("once more"))).toHaveLength(1);
    } finally {
      vi.unstubAllEnvs();
    }
  }, 60_000);

  test("matrix QA rejects stale and incomplete agent packs before starting services", async () => {
    const source = "apps/agent/src/plugins/inbox.vibe";
    const manifest = "apps/agent/dist/bundle/manifest.json";
    const bundle = "apps/agent/dist/bundle/agent.mjs";
    const root = makeTempDir("alpha-cli-qa-pack-", {
      "matrix/mail.json": JSON.stringify([{ id: "mail.read", prompt: "Read my mail" }]),
      [source]: "export const version = 2;",
      [manifest]: "{}",
      [bundle]: "export const version = 1;",
    });
    const date = (file: string, seconds: number) => fs.utimesSync(path.join(root, file), seconds, seconds);
    const check = () => runMatrix({ root, matrix: path.join(root, "matrix"), jobs: 1, timeoutSeconds: 10 }, () => {
      throw new Error("Matrix QA reached service startup with an invalid pack");
    });
    date(bundle, 100);
    date(source, 200);
    date(manifest, 100);
    expect(await check()).toHaveProperty("refused", expect.stringContaining(source + " is newer than the agent pack. Run `pnpm cli qa rebuild`"));
    date(manifest, 300);
    writeFiles(root, { "apps/agent/dist/qa-packed-from": "/home/qa/.cache/alpha/eliza-pack/fixture" });
    expect(await check()).toHaveProperty("refused", expect.stringContaining("`pnpm cli qa rebuild --pin-pack`"));
    writeFiles(root, { [bundle]: "export const version = 2;", "apps/agent/test/example.test.ts": "" });
    date(bundle, 300);
    expect(agentPack(root)).toEqual({ built: 300_000, newer: undefined });
    date(manifest, 100);
    expect(agentPack(root)?.newer).toBe(source);
    date(manifest, 300);
    fs.unlinkSync(path.join(root, bundle));
    expect(await check()).toHaveProperty("refused", expect.stringContaining("missing or incomplete"));
  });

  test("caches scripted-model passes by pack/harness/case hashes and maps changed files to matrix areas", () => {
    const root = makeTempDir("alpha-cli-scripted-cache-");
    writeFiles(root, {
      "apps/agent/dist/bundle/manifest.json": JSON.stringify({ version: 1 }),
      "packages/eliza-harness/src/pinned.vibe": "export const v = 1;\n",
      "vibestack/emulate/server.ts": "export const s = 1;\n",
      "vibestack/redact.ts": "export const r = 1;\n",
      "apps/app/test/eliza/qa.run.tsx": "export const run = 1;\n",
    });

    const sampleCase: QaCase = {
      id: "phone.call",
      area: "phone",
      prompt: "Call Mom",
      startView: "Home",
      fixture: "none",
      setup: {},
      outward: false,
      expect: { views: ["Phone"] },
      device: { expect: {} },
    };

    const pack1 = computePackHash(root);
    const harness1 = computeHarnessHash(root);
    const case1 = computeCaseJsonHash(sampleCase);
    const key1 = scriptedCacheKey(pack1, harness1, case1);
    const cacheFile = path.join(root, "scripted-cache.json");

    expect(lookupScriptedPass(readScriptedCache(cacheFile), key1)).toBeUndefined();

    recordScriptedPasses(
      [
        {
          key: key1,
          id: sampleCase.id,
          packHash: pack1,
          harnessHash: harness1,
          caseJsonHash: case1,
          cachedAt: "2026-12-04T00:00:00.000Z",
          result: { id: sampleCase.id, area: sampleCase.area, prompt: sampleCase.prompt, status: "pass", checks: [] },
        },
        {
          key: `${key1}:fail`,
          id: "phone.fail",
          packHash: pack1,
          harnessHash: harness1,
          caseJsonHash: case1,
          cachedAt: "2026-12-04T00:00:00.000Z",
          result: { id: "phone.fail", area: "phone", prompt: "Fail", status: "fail", checks: [] },
        },
      ],
      cacheFile,
    );

    const loaded = readScriptedCache(cacheFile);
    expect(lookupScriptedPass(loaded, key1)?.status).toBe("pass");
    expect(lookupScriptedPass(loaded, `${key1}:fail`)).toBeUndefined();

    writeFiles(root, { "apps/agent/dist/bundle/manifest.json": JSON.stringify({ version: 2 }) });
    expect(computePackHash(root)).not.toBe(pack1);

    const harnesses = new Set([harness1]);
    for (const file of ["vibestack/emulate/server.ts", "apps/app/src/phone/index.tsx", "apps/app/gen/app__phone.ts", "packages/ui/src/index.ts", "apps/app/test/fakes/phone.ts", "apps/app/test/eliza/qa/fixture.ts", "apps/app/test/alpha.tsx"]) {
      writeFiles(root, { [file]: "export const changed = 2;\n" });
      harnesses.add(computeHarnessHash(root));
    }
    expect(harnesses.size).toBe(8);

    expect(computeCaseJsonHash({ ...sampleCase, prompt: "Call Dad" })).not.toBe(case1);

    const availableAreas = [
      "browser",
      "calendar",
      "camera-photos",
      "chat-apps",
      "clock-reminders",
      "help",
      "maps",
      "notes-files",
      "phone",
      "settings-system",
      "wallet",
    ];
    expect(
      mapChangedFilesToAreas(
        [
          "apps/app/src/phone/Dialer.tsx",
          "spec/app/calendar/index.md",
          "apps/app/src/photos/Gallery.tsx",
          "spec/app/slack/index.md",
          "packages/cli/src/commands/qa/matrix/wallet.json",
          "README.md",
        ],
        availableAreas,
      ),
    ).toEqual(["calendar", "camera-photos", "chat-apps", "phone", "wallet"]);
  });
});

function deviceWebView(markup: string) {
  const window = new Window();
  const { document } = window;
  document.body.innerHTML = markup;
  const pressed: string[] = [];
  for (const button of document.querySelectorAll("button")) {
    button.addEventListener("click", () => pressed.push(button.innerText));
  }
  const controls = [...document.querySelectorAll("*")];
  controls.forEach((node, i) => {
    node.getBoundingClientRect = () => new window.DOMRect(0, i * 10, 80, 10);
  });
  const visible = (_x: number, y: number) => controls[Math.floor(y / 10)] ?? null;
  const commands: string[] = [];
  Object.assign(document, {
    hasFocus: () => true, elementFromPoint: visible,
    execCommand: (command: string) => { commands.push(command); return true; },
  });
  const page = {
    evaluate: (source: string): Promise<unknown> => Promise.resolve<unknown>(runInNewContext(source, {
      document, Node: window.Node, innerWidth: 360, innerHeight: 640, devicePixelRatio: 1,
      getComputedStyle: window.getComputedStyle.bind(window),
      visualViewport: { scale: 1, offsetLeft: 0, offsetTop: 0 },
    })),
  };
  return { window, document, page, pressed, commands };
}

describe("device QA preserves the owner's drafts and reviews", () => {
  test('Clock reports the active chooser and only the requested sound after it closes (spec/app/clock/alarms.md, "Story: Manage my alarms")', async () => {
    const { window, document, page } = deviceWebView(
      '<main data-alpha-view="Clock"></main>' +
      '<div role="dialog" style="visibility:visible" data-alpha-suite-layer="clock-alarm-draft" data-state="open"><h2>New alarm</h2>' +
      '<input aria-label="Label" value="private label"><button role="combobox" aria-label="Alarm sound" aria-expanded="false" aria-controls="options">private sound</button></div>' +
      '<div role="dialog" style="visibility:visible" id="options" data-alpha-suite-layer="clock-alarm-sound" data-state="closed" hidden><h2>Alarm sound</h2>' +
      '<div role="listbox" aria-label="Alarm sound options"><button role="option">Chime</button></div></div>',
    );
    try {
      const look = pageReader(page.evaluate);
      const alarm = async (prompt: string) => (await look(prompt, [])).alarm;
      const draft = document.querySelector('[role="dialog"]');
      const sound = document.querySelector('[role="combobox"]');
      const options = document.getElementById("options");
      if (!draft || !sound || !options) throw new Error("Missing Clock draft or chooser");
      const initial = await look("Press Add alarm", []);
      expect(initial.alarm).toEqual({ panel: "New alarm" });
      expect(JSON.stringify(initial)).not.toContain("private");
      draft.setAttribute("aria-hidden", "true");
      sound.setAttribute("aria-expanded", "true");
      options.removeAttribute("hidden");
      options.setAttribute("data-state", "open");
      expect(await alarm("Press Alarm sound")).toEqual({ panel: "Alarm sound" });
      sound.textContent = "Chime";
      expect(await alarm("Press Chime")).toEqual({ panel: "Alarm sound" });
      options.setAttribute("hidden", "");
      options.setAttribute("data-state", "closed");
      draft.removeAttribute("aria-hidden");
      sound.setAttribute("aria-expanded", "false");
      expect(await alarm("Press Chime")).toEqual({ panel: "New alarm", selectedSound: "Chime" });
      expect(await alarm("Fill Alarm sound with Pulse")).toEqual({ panel: "New alarm" });
      sound.textContent = "Pulse";
      expect(await alarm("Fill Alarm sound with Pulse")).toEqual({ panel: "New alarm", selectedSound: "Pulse" });
    } finally {
      await window.happyDOM.close();
    }
  });

  test('Calendar search requires a wide view before typing (spec/app/calendar/index.md, "Story: Search my events and choose which calendars I see")', async () => {
    const { window, document, page, commands } = deviceWebView(
      '<div data-alpha-view="Calendar"></div><section aria-label="Ask Alpha"><div><textarea data-alpha-composer></textarea></div></section>',
    );
    try {
      document.querySelector("textarea")!.focus();
      const insert = () => insertPrompt(page, { id: "screen.press-calendar-search", prompt: "Press Search events" }, []);
      expect(await insert()).toBe("narrow-calendar");
      expect(commands).toEqual([]);
      document.documentElement.setAttribute("data-alpha-wide", "");
      expect(await insert()).toBe(true);
      expect(commands).toEqual(["insertText"]);
    } finally {
      await window.happyDOM.close();
    }
  });

  test('only private Signal onboarding receives the withheld question (spec/app/signal/index.md, "Story: Link and use my Signal account on my phone")', async () => {
    const { window, document, page, commands } = deviceWebView(
      '<div data-alpha-view="Signal"><div data-alpha-sensitive="true"></div></div>' +
      '<section aria-label="Ask Alpha"><span data-alpha-unavailable="sensitive"></span><div><textarea data-alpha-composer></textarea></div></section>',
    );
    try {
      document.querySelector("textarea")!.focus();
      const insert = () => insertPrompt(page, { id: "screen.see-signal-signed-out", prompt: "What is on screen?" }, []);
      const hub = document.querySelector("[data-alpha-sensitive]")!;
      expect(await insert()).toBe("no-signal-onboarding");
      hub.setAttribute("data-signal-surface", "chats");
      expect(await insert()).toBe("no-signal-onboarding");
      hub.setAttribute("data-signal-surface", "onboarding");
      hub.removeAttribute("data-alpha-sensitive");
      expect(await insert()).toBe(false);
      hub.setAttribute("data-alpha-sensitive", "true");
      const reason = document.querySelector("[data-alpha-unavailable]")!;
      reason.setAttribute("data-alpha-unavailable", "away");
      expect(await insert()).toBe(false);
      expect(commands).toEqual([]);
      reason.setAttribute("data-alpha-unavailable", "sensitive");
      expect(await insert()).toBe(true);
      expect(commands).toEqual(["insertText"]);
    } finally {
      await window.happyDOM.close();
    }
  });

  test('a replacement draft or conversation never receives a QA submission (spec/app/assistant/index.md, "Story: Ask Alpha something")', async () => {
    const { window, document, page, pressed } = deviceWebView(
      '<section aria-label="Ask Alpha"><div><textarea data-alpha-composer></textarea><button aria-label="Send">Send</button></div></section>',
    );
    try {
      const field = document.querySelector("textarea")!;
      field.focus();
      for (const markup of ['<div role="group" aria-label="Attached"></div>', '<button aria-label="Stop editing"></button>', '<button aria-label="Remove quote"></button>']) {
        const context = document.createElement("div");
        context.innerHTML = markup;
        document.querySelector("section")!.appendChild(context);
        field.value = "";
        expect(await insertPrompt(page, { id: "test", prompt: "test" }, [])).toBe(false);
        field.value = "test";
        expect(await actOnPrompt(page, "test", [], "submit")).toBe(false);
        expect(await actOnPrompt(page, "test", [], "clear")).toBe(false);
        context.remove();
      }
      field.value = "owner";
      expect(await actOnPrompt(page, "test", [], "submit")).toBe(false);
      expect(await actOnPrompt(page, "test", [], "clear")).toBe(false);
      expect(field.value).toBe("owner");
      field.value = "test";
      expect(await actOnPrompt(page, "test", ["missing"], "submit")).toBe(false);
      expect(await actOnPrompt(page, "test", [], "submit")).toBe(true);
      expect(pressed).toEqual(["Send"]);
    } finally {
      await window.happyDOM.close();
    }
  });

  test('a new review in an existing message blocks Send (spec/app/assistant/index.md, "Story: Ask Alpha something")', async () => {
    const { window, document, page, pressed } = deviceWebView(
      '<section aria-label="Ask Alpha"><div><textarea data-alpha-composer>test</textarea><button aria-label="Send">Send</button></div></section>' +
      '<div role="log" aria-label="Conversation"><div data-alpha-message-id="known"><div data-alpha-review="late"><button>Decline</button></div></div></div>',
    );
    try {
      expect(await actOnPrompt(page, "test", ["known"], "submit")).toBe(false);
      document.querySelector("[data-alpha-review]")!.remove();
      expect(await actOnPrompt(page, "test", ["known"], "submit")).toBe(true);
      expect(pressed).toEqual(["Send"]);
    } finally {
      await window.happyDOM.close();
    }
  });

  test('only a phone number choice inside the active turn may open a review (spec/app/assistant/index.md, "Story: Ask Alpha something")', async () => {
    const { window, document, page, pressed } = deviceWebView(
      '<div role="log" aria-label="Conversation"><div data-alpha-message-id="qa"><span aria-label="You">test</span></div>' +
      '<div data-alpha-message-id="answer" aria-label="Options"><div role="group" aria-label="Choose payment"><button>First</button></div></div></div>',
    );
    try {
      const control = { label: "First", at: { x: 1, y: 1 }, sends: true, chooses: true };
      const card = { proposal: "", messageId: "answer", kind: "review" as const, label: "Options", text: "First", controls: [control] };
      const choose = () => actOnPrompt(page, "test", [], { messageId: "qa", control, card });
      expect(await choose()).toBe(false);
      document.querySelector('[role="group"]')!.setAttribute("aria-label", "Choose a phone number");
      expect(await choose()).toBe(true);
      expect(pressed).toEqual(["First"]);
    } finally {
      await window.happyDOM.close();
    }
  });

  test('a changed or covered QA review is left untouched (spec/app/assistant/index.md, "Story: Ask Alpha something")', async () => {
    const { window, document, page, pressed } = deviceWebView(
      '<div role="log" aria-label="Conversation"><div data-alpha-message-id="qa"><span aria-label="You">test</span></div>' +
      '<div data-alpha-message-id="answer" data-alpha-review="first" aria-label="Review"><button>Decline</button></div></div>',
    );
    try {
      const control = { label: "Decline", at: { x: 1, y: 1 }, sends: false, chooses: false };
      const card = { proposal: "first", messageId: "answer", label: "Review", kind: "review" as const, text: "Decline", controls: [control] };
      const press = (messageId: string) => actOnPrompt(page, "test", [], { card, control, messageId });
      const button = document.querySelector("button")!;
      expect(await press("old")).toBe(false);
      const row = button.parentElement!;
      row.setAttribute("data-alpha-review", "replacement");
      expect(await press("qa")).toBe(false);
      row.setAttribute("data-alpha-review", "first");
      row.setAttribute("data-alpha-message-id", "other");
      expect(await press("qa")).toBe(false);
      row.setAttribute("data-alpha-message-id", "answer");
      button.setAttribute("data-alpha-review-send", "");
      expect(await press("qa")).toBe(false);
      button.removeAttribute("data-alpha-review-send");
      expect(await press("qa")).toBe(true);
      button.textContent = "Approve";
      expect(await press("qa")).toBe(false);
      button.textContent = "Decline";
      Object.assign(document, { elementFromPoint: () => document.body });
      expect(await press("qa")).toBe(false);
      expect(pressed).toEqual(["Decline"]);
    } finally {
      await window.happyDOM.close();
    }
  });
});
