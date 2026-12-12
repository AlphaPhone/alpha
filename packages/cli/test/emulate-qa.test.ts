import fs from "node:fs";
import http from "node:http";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, test } from "vitest";
import { coverage, coverageLines, deviceReports } from "../src/commands/qa/coverage.ts";
import type { QaCase } from "../src/commands/qa/matrix.ts";
import {
  computeCaseJsonHash,
  computeHarnessHash,
  computePackHash,
  lookupScriptedPass,
  mapChangedFilesToAreas,
  readScriptedCache,
  recordScriptedPasses,
  scriptedCacheKey,
} from "../src/commands/qa/run.ts";
import { builtFrom } from "../src/commands/qa/services.ts";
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

  test("surfaces spec story coverage in qa coverage when rootDir is provided while keeping legacy calls intact", () => {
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

    const matchingDir = makeTempDir("alpha-qa-device-");
    const unrelatedDir = makeTempDir("alpha-cli-other-");
    writeFiles(matchingDir, { "report.json": JSON.stringify({ serial: "pixel-1", results: [] }) });
    writeFiles(unrelatedDir, { "report.json": JSON.stringify({ serial: "unrelated-1", results: [] }) });

    const found = deviceReports([os.tmpdir()]);
    expect(found).toContain(path.join(matchingDir, "report.json"));
    expect(found).not.toContain(path.join(unrelatedDir, "report.json"));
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

    writeFiles(root, { "vibestack/emulate/server.ts": "export const s = 2;\n" });
    expect(computeHarnessHash(root)).not.toBe(harness1);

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
