import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import {
  type DeviceLogRecord,
  analyzeDeviceLogRecords,
  formatAuditProbeMarkdown,
  parseAuditProbeArgs,
  readDeviceLogRecordsFromJsonl,
  runAuditProbes,
} from "../src/audit-probes.ts";
import {
  DEV_TRAJECTORY_PLUGIN_ID,
  DevTrajectoryStore,
  isDevTrajectoriesEnabled,
  withDevTrajectoryPolicy,
} from "../src/dev-trajectories.ts";
import { startProvider } from "../src/providers/provider-routes.ts";

const tempDirs: string[] = [];

function makeTempDir(): string {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-audit-probes-"));
  tempDirs.push(dir);
  return dir;
}

afterEach(() => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    if (dir) fs.rmSync(dir, { recursive: true, force: true });
  }
});

describe("dev-only trajectory policy and provider HTTP endpoints", () => {
  it("keeps policy unchanged when dev trajectories are disabled and appends plugin idempotently when enabled", () => {
    expect(isDevTrajectoriesEnabled({})).toBe(false);
    expect(isDevTrajectoriesEnabled({ ALPHA_DEV_TRAJECTORIES: "0" })).toBe(false);
    expect(isDevTrajectoriesEnabled({ ALPHA_DEV_TRAJECTORIES: "1" })).toBe(true);
    expect(isDevTrajectoriesEnabled({ ALPHA_DEV_TRAJECTORIES: "true" })).toBe(true);

    const original = {
      schema: 1,
      plugins: { load: ["@elizaos/plugin-calendar"] },
    };
    const disabled = withDevTrajectoryPolicy(original, false);
    expect(disabled).toBe(original);
    expect(disabled.plugins.load).toEqual(["@elizaos/plugin-calendar"]);

    const enabled = withDevTrajectoryPolicy(original, true);
    expect(enabled).not.toBe(original);
    expect(original.plugins.load).toEqual(["@elizaos/plugin-calendar"]);
    expect(enabled.plugins.load).toEqual(["@elizaos/plugin-calendar", DEV_TRAJECTORY_PLUGIN_ID]);

    const idempotent = withDevTrajectoryPolicy(enabled, true);
    expect(idempotent.plugins.load).toEqual(["@elizaos/plugin-calendar", DEV_TRAJECTORY_PLUGIN_ID]);
  });

  it("captures raw model calls and serves GET /api/trajectories, /current, and /:id on startProvider", async () => {
    const dir = makeTempDir();
    const persistPath = path.join(dir, "trajectories.jsonl");
    const store = new DevTrajectoryStore({ persistPath });
    const provider = await startProvider("test-key", undefined, undefined, undefined, undefined, store);
    try {
      const startRes = await fetch(`${provider.origin}/api/trajectories/start`, { method: "POST" });
      expect(startRes.status).toBe(200);
      const started = (await startRes.json()) as { id: string };
      expect(started.id).toContain("traj-");

      const chatRes = await fetch(`${provider.origin}/v1/chat/completions`, {
        method: "POST",
        headers: {
          authorization: "Bearer test-key",
          "content-type": "application/json",
        },
        body: JSON.stringify({
          model: "alpha-chat",
          stream: false,
          messages: [
            { role: "system", content: "You are Alpha." },
            { role: "user", content: "Set a 2 minute timer" },
          ],
          tools: [
            { type: "function", function: { name: "CLOCK_TIMER", description: "Start a timer." } },
          ],
        }),
      });
      expect(chatRes.status).toBe(200);

      const listRes = await fetch(`${provider.origin}/api/trajectories`);
      expect(listRes.status).toBe(200);
      const listJson = (await listRes.json()) as {
        total: number;
        trajectories: readonly { id: string; calls: readonly { toolNames: readonly string[]; toolsSha256: string }[] }[];
      };
      expect(listJson.total).toBe(1);
      expect(listJson.trajectories[0]?.id).toBe(started.id);
      expect(listJson.trajectories[0]?.calls[0]?.toolNames).toEqual(["CLOCK_TIMER"]);
      expect(listJson.trajectories[0]?.calls[0]?.toolsSha256).toHaveLength(64);

      const currentRes = await fetch(`${provider.origin}/api/trajectories/current`);
      expect(currentRes.status).toBe(200);
      const currentJson = (await currentRes.json()) as { trajectory: { id: string } | null };
      expect(currentJson.trajectory?.id).toBe(started.id);

      const byIdRes = await fetch(`${provider.origin}/api/trajectories/${encodeURIComponent(started.id)}`);
      expect(byIdRes.status).toBe(200);
      const missingRes = await fetch(`${provider.origin}/api/trajectories/does-not-exist`);
      expect(missingRes.status).toBe(404);

      const persistedLines = fs.readFileSync(persistPath, "utf8").trim().split("\n");
      expect(persistedLines).toHaveLength(1);
    } finally {
      await provider.stop();
    }
  });

  it("does not expose /api/trajectories routes when trajectory store is omitted", async () => {
    const provider = await startProvider("test-key", undefined, undefined, undefined);
    try {
      const res = await fetch(`${provider.origin}/api/trajectories`);
      expect(res.status).toBe(404);
    } finally {
      await provider.stop();
    }
  });
});

describe("Probes A-F raw-input audit harness", () => {
  it("executes all 6 probes over loopback HTTP and exposes wireText growth, cache thrash, spurious evaluators, 3-hop tax, pre-turn waste, and log growth", async () => {
    const report = await runAuditProbes({ mode: "loopback", decisionProvider: "clef-2" });
    expect(report.mode).toBe("loopback");
    expect(report.decisionProvider).toBe("clef-2");
    expect(report.trajectoryCount).toBe(6);
    expect(report.totalCapturedCalls).toBeGreaterThanOrEqual(20);

    expect(report.probeA.turns).toHaveLength(6);
    expect(report.probeA.growthRatio).toBeGreaterThan(3);
    expect(report.probeA.blindspotDetected).toBe(true);

    expect(report.probeB.toolHashes).toHaveLength(3);
    expect(report.probeB.uniqueToolHashes).toBe(2);
    expect(report.probeB.cacheBustTransitions).toBe(2);

    expect(report.probeC.spuriousTextSmallCalls).toBe(2);
    expect(report.probeC.spuriousEvaluators).toEqual([
      "PERSONAL_ASSISTANT_OWNER_TRAVEL",
      "PERSONAL_ASSISTANT_OWNER_TIMEZONE",
    ]);

    expect(report.probeD.largeModelHops).toBe(3);
    expect(report.probeD.toolSequence).toEqual(["tool_search", "run_action"]);
    expect(report.probeD.persistedToolRecordBytes).toBeGreaterThan(900);

    expect(report.probeE.preTurnTextSmallCalls).toBe(1);
    expect(report.probeE.wastedPromptBytes).toBeGreaterThan(100);

    expect(report.probeF.logRowCount).toBe(10);
    expect(report.probeF.totalLogBytes).toBeGreaterThan(3000);
    expect(report.probeF.projectedMbPer100Turns).toBeGreaterThan(0);

    const md = formatAuditProbeMarkdown(report);
    expect(md).toContain("Probe A");
    expect(md).toContain("Probe F");
    expect(md).toContain("BLINDSPOT_DETECTED");
    expect(md).toContain("CACHE_THRASH");
    expect(md).toContain("SPURIOUS_EVALUATORS");
    expect(md).toContain("THREE_HOP_TAX");
    expect(md).toContain("WASTED_PRE_TURN");
    expect(md).not.toContain("NaN");
  });

  it("reads PGlite device_records JSONL exports and supports live mode inspection plus CLI arg parsing", async () => {
    const dir = makeTempDir();
    const logPath = path.join(dir, "device-logs.jsonl");
    const sampleRows: readonly DeviceLogRecord[] = [
      {
        id: "r1",
        collection: "logs",
        createdAt: 1000,
        body: {
          probeId: "B",
          turnIndex: 1,
          modelType: "useModel:TEXT_LARGE",
          tools: [{ name: "CLOCK_TIMER" }],
          usage: { promptTokens: 500, completionTokens: 40, cacheReadInputTokens: 400 },
        },
      },
      {
        id: "r2",
        collection: "logs",
        createdAt: 2000,
        body: {
          probeId: "B",
          turnIndex: 2,
          modelType: "useModel:TEXT_LARGE",
          tools: [{ name: "CLOCK_TIMER" }],
          usage: { promptTokens: 520, completionTokens: 35, cacheReadInputTokens: 450 },
        },
      },
    ];
    fs.writeFileSync(logPath, `${sampleRows.map((row) => JSON.stringify(row)).join("\n")}\n`);

    const loaded = readDeviceLogRecordsFromJsonl(logPath);
    expect(loaded).toHaveLength(2);

    const analyzed = analyzeDeviceLogRecords(loaded, [], { mode: "live", model: "cerebras" });
    expect(analyzed.probeB.uniqueToolHashes).toBe(1);
    expect(analyzed.probeB.cacheBustTransitions).toBe(0);

    const liveReport = await runAuditProbes({ mode: "live", stateDir: dir, model: "cerebras" });
    expect(liveReport.probeB.cacheBustTransitions).toBe(0);
    expect(liveReport.probeF.logRowCount).toBe(2);

    const parsed = parseAuditProbeArgs([
      "--mode",
      "live",
      "--decision-provider",
      "clef-flash",
      "--model",
      "cerebras",
      "--state",
      dir,
      "--json",
    ]);
    expect(parsed).toEqual({
      mode: "live",
      decisionProvider: "clef-flash",
      model: "cerebras",
      stateDir: dir,
      json: true,
    });
  });
});
