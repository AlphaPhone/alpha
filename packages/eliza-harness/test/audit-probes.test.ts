import fs from "node:fs";
import http from "node:http";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";
import { describe, expect, it } from "vitest";
import {
  formatAuditProbeMarkdown,
  parseAuditProbeArgs,
  runAuditProbes,
} from "../src/audit-probes.ts";
import {
  DEV_TRAJECTORY_PLUGIN_ID,
  DevTrajectoryStore,
  isDevTrajectoriesEnabled,
  readTrajectoriesFromJsonl,
  withDevTrajectoryPolicy,
} from "../src/dev-trajectories.ts";
import { startProvider } from "../src/providers/provider-routes.ts";
import { DECISION_CHILD_ENV_KEYS, collectDecisionChildEnv } from "../src/services.ts";

describe('Developer trajectory policy and provider HTTP endpoints (spec/cloud/local.md, "Story: Check Alpha\'s contract on my computer")', () => {
  it("keeps policy unchanged unless explicitly opted in and appends plugin idempotently when requested", () => {
    expect(isDevTrajectoriesEnabled({})).toBe(false);
    expect(isDevTrajectoriesEnabled({ NODE_ENV: "production", ALPHA_DEV_TRAJECTORIES: "1" })).toBe(false);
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

  it("captures raw model calls, supports explicit trajectory ids, and handles malformed URLs safely", async () => {
    using directory = fs.mkdtempDisposableSync(path.join(os.tmpdir(), "alpha-audit-probes-"));
    const dir = directory.path;
    const persistPath = path.join(dir, "trajectories.jsonl");
    fs.writeFileSync(persistPath, '{"id":"incomplete","trajectoryId":"ignored"}\n');
    fs.chmodSync(persistPath, 0o644);
    const store = new DevTrajectoryStore({ persistPath });
    const provider = await startProvider("test-key", undefined, undefined, undefined, undefined, store);
    try {
      const headers = { authorization: "Bearer test-key", "content-type": "application/json" };
      const endpoint = `${provider.origin}/api/trajectories`;
      expect((await fetch(endpoint)).status).toBe(401);
      expect((await fetch(`${endpoint}/start`, { method: "POST", headers: { authorization: "Bearer unrelated" } })).status).toBe(401);
      const startRes = await fetch(`${endpoint}/start`, {
        method: "POST",
        headers,
        body: JSON.stringify({ id: "probe-custom" }),
      });
      expect(startRes.status).toBe(200);
      const started = (await startRes.json()) as { id: string };
      expect(started.id).toBe("probe-custom");

      const chatRes = await fetch(`${provider.origin}/v1/chat/completions`, {
        method: "POST",
        headers,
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

      const listRes = await fetch(endpoint, { headers });
      expect(listRes.status).toBe(200);
      expect(listRes.headers.get("cache-control")).toBe("no-store");
      const listJson = (await listRes.json()) as {
        total: number;
        trajectories: readonly { id: string; calls: readonly { toolNames: readonly string[]; toolsSha256: string }[] }[];
      };
      expect(listJson.total).toBe(1);
      expect(listJson.trajectories[0]?.id).toBe("probe-custom");
      expect(listJson.trajectories[0]?.calls[0]?.toolNames).toEqual(["CLOCK_TIMER"]);
      expect(listJson.trajectories[0]?.calls[0]?.toolsSha256).toHaveLength(64);

      const currentRes = await fetch(`${endpoint}/current`, { headers });
      expect(currentRes.status).toBe(200);
      const currentJson = (await currentRes.json()) as { trajectory: { id: string } | null };
      expect(currentJson.trajectory?.id).toBe("probe-custom");

      const byIdRes = await fetch(`${endpoint}/${encodeURIComponent("probe-custom")}`, { headers });
      expect(byIdRes.status).toBe(200);
      const missingRes = await fetch(`${endpoint}/does-not-exist`, { headers });
      expect(missingRes.status).toBe(404);

      const malformedRes = await fetch(`${endpoint}/%E0%A4%A`, { headers });
      expect(malformedRes.status).toBe(400);
      const malformedJson = (await malformedRes.json()) as { error: string };
      expect(malformedJson.error).toBe("invalid_trajectory_id");

      expect(fs.statSync(persistPath).mode & 0o777).toBe(0o600);
      const rehydrated = readTrajectoriesFromJsonl(persistPath);
      expect(rehydrated).toHaveLength(1);
      expect(rehydrated[0]?.id).toBe("probe-custom");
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

describe('Model input audit harness (spec/agent/index.md, "Story: Run Alpha\'s agent on the phone")', () => {
  it("executes all 6 probes over loopback HTTP and exposes all target metrics", async () => {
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

  it("drives live mode HTTP conversations against agent and provider endpoints and derives non-zero metrics purely from real trajectories", async () => {
    using directory = fs.mkdtempDisposableSync(path.join(os.tmpdir(), "alpha-audit-probes-"));
    const dir = directory.path;
    const persistPath = path.join(dir, "harness", "cloud", "trajectories.jsonl");
    const store = new DevTrajectoryStore({ persistPath });
    const providerKey = "live-test-key";
    const provider = await startProvider(providerKey, undefined, undefined, undefined, undefined, store);

    const baseTools = [
      { type: "function", function: { name: "CLOCK_TIMER", description: "Start a timer." } },
      { type: "function", function: { name: "tool_search", description: "Search deferred tools." } },
    ];
    const screenTools = [
      ...baseTools,
      { type: "function", function: { name: "PROPOSE_DEVICE_ACTION", description: "Screen action." } },
    ];

    const conversations = new Map<string, { title: string; history: { role: string; content: string }[] }>();
    let convSeq = 0;

    const callModel = async (messages: readonly { role: string; content: string }[], tools?: readonly unknown[]) => {
      const res = await fetch(`${provider.origin}/v1/chat/completions`, {
        method: "POST",
        headers: {
          authorization: `Bearer ${providerKey}`,
          "content-type": "application/json",
        },
        body: JSON.stringify({
          model: "alpha-chat",
          stream: false,
          messages,
          ...(tools === undefined ? {} : { tools }),
        }),
      });
      expect(res.status).toBe(200);
    };

    const agentServer = http.createServer((req, res) => {
      void (async () => {
        const chunks: Buffer[] = [];
        for await (const chunk of req) {
          chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk)));
        }
        const bodyText = Buffer.concat(chunks).toString("utf8");
        const parsed = bodyText.length > 0 ? (JSON.parse(bodyText) as Record<string, unknown>) : {};
        const url = new URL(req.url ?? "/", "http://127.0.0.1");

        if (req.method === "POST" && url.pathname === "/api/conversations") {
          convSeq += 1;
          const id = `conv-${convSeq}`;
          conversations.set(id, {
            title: typeof parsed.title === "string" ? parsed.title : "",
            history: [{ role: "system", content: "You are Alpha." }],
          });
          res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify({ id }));
          return;
        }

        const msgMatch = /^\/api\/conversations\/([^/]+)\/messages$/.exec(url.pathname);
        if (req.method === "POST" && msgMatch !== null) {
          const conv = conversations.get(msgMatch[1] ?? "");
          if (conv === undefined) {
            res.writeHead(404).end();
            return;
          }
          const text = typeof parsed.text === "string" ? parsed.text : "";
          const meta = parsed.metadata as { observation?: { view?: string } } | undefined;
          const view = meta?.observation?.view ?? "Home";

          if (conv.title === "audit-probe-A") {
            conv.history.push({
              role: "user",
              content: `${text}\nNote from the agent host: screen [${view}] ${"v".repeat(300)}`,
            });
            await callModel(conv.history, baseTools);
            conv.history.push({ role: "assistant", content: "Ack." });
          } else if (conv.title === "audit-probe-B") {
            const tools = text.includes("what do you see") ? screenTools : baseTools;
            await callModel([{ role: "system", content: "You are Alpha." }, { role: "user", content: text }], tools);
          } else if (conv.title === "audit-probe-C") {
            await callModel([{ role: "system", content: "You are Alpha." }, { role: "user", content: text }], baseTools);
            await callModel([
              { role: "system", content: "Post-turn evaluator PERSONAL_ASSISTANT_OWNER_TRAVEL" },
              { role: "user", content: text },
            ]);
          } else if (conv.title === "audit-probe-D") {
            await callModel([{ role: "system", content: "You are Alpha." }, { role: "user", content: text }], baseTools);
            await callModel([
              { role: "system", content: "You are Alpha." },
              { role: "user", content: text },
              { role: "tool", content: JSON.stringify({ discovered: "SLACK_READ_MESSAGES", payload: "p".repeat(600) }) },
            ], baseTools);
            await callModel([
              { role: "system", content: "You are Alpha." },
              { role: "user", content: text },
              { role: "tool", content: JSON.stringify({ messages: ["hello"] }) },
            ], baseTools);
          } else if (conv.title === "audit-probe-E") {
            await callModel([
              { role: "system", content: "Calendar agenda pre-turn classifier" },
              { role: "user", content: `view=${view}: ${text}` },
            ]);
            await callModel([{ role: "system", content: "You are Alpha." }, { role: "user", content: text }], baseTools);
          } else {
            await callModel([{ role: "system", content: "You are Alpha." }, { role: "user", content: text }], baseTools);
          }

          res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify({ ok: true }));
          return;
        }

        res.writeHead(404).end();
      })();
    });

    await new Promise<void>((done) => agentServer.listen(0, "127.0.0.1", done));
    const agentPort = (agentServer.address() as AddressInfo).port;
    const agentOrigin = `http://127.0.0.1:${agentPort}`;

    try {
      await expect(runAuditProbes({ mode: "live", agentOrigin })).rejects.toThrow("--provider-origin");
      expect(conversations.size).toBe(0);

      const liveReport = await runAuditProbes({
        mode: "live",
        agentOrigin,
        agentToken: "agent-secret",
        providerOrigin: provider.origin,
        providerToken: providerKey,
        model: "cerebras",
        decisionProvider: "clef-flash",
      });

      expect(liveReport.mode).toBe("live");
      expect(liveReport.trajectoryCount).toBe(6);
      expect(liveReport.probeA.turns).toHaveLength(6);
      expect(liveReport.probeA.growthRatio).toBeGreaterThan(2);
      expect(liveReport.probeA.blindspotDetected).toBe(true);
      expect(liveReport.probeB.uniqueToolHashes).toBe(2);
      expect(liveReport.probeB.cacheBustTransitions).toBe(2);
      expect(liveReport.probeC.spuriousTextSmallCalls).toBe(2);
      expect(liveReport.probeC.spuriousEvaluators).toContain("PERSONAL_ASSISTANT_OWNER_TRAVEL");
      expect(liveReport.probeD.largeModelHops).toBe(3);
      expect(liveReport.probeD.persistedToolRecordBytes).toBeGreaterThan(600);
      expect(liveReport.probeE.preTurnTextSmallCalls).toBe(1);
      expect(liveReport.probeE.wastedPromptBytes).toBeGreaterThan(60);
      expect(liveReport.probeF.logRowCount).toBe(10);
      expect(liveReport.probeF.totalLogBytes).toBeGreaterThan(1000);

      expect(fs.statSync(persistPath).mode & 0o777).toBe(0o600);
      const fromDiskReport = await runAuditProbes({
        mode: "live",
        stateDir: dir,
        model: "cerebras",
      });
      expect(fromDiskReport.trajectoryCount).toBe(6);
      expect(fromDiskReport.probeA.turns).toHaveLength(6);
      expect(fromDiskReport.probeB.cacheBustTransitions).toBe(2);
      expect(fromDiskReport.probeC.spuriousTextSmallCalls).toBe(2);
      expect(fromDiskReport.probeD.largeModelHops).toBe(3);
      expect(fromDiskReport.probeE.preTurnTextSmallCalls).toBe(1);
      expect(fromDiskReport.probeF.logRowCount).toBe(10);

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
    } finally {
      await new Promise<void>((done) => agentServer.close(() => done()));
      await provider.stop();
    }
  });

  it("collects only whitelisted decision env vars for child process spawning without leaking unrelated keys", () => {
    expect(collectDecisionChildEnv({})).toEqual({});
    const credentials = { CLOUDFLARE_ACCOUNT_ID: "acct", CLOUDFLARE_API_TOKEN: "cf", TYPESAFE_API_KEY: "jev" };
    expect(collectDecisionChildEnv(credentials)).toEqual({});
    expect(collectDecisionChildEnv(credentials, { decisionProvider: "off" })).toEqual({ ALPHA_DECISION_PROVIDER: "off" });
    expect(collectDecisionChildEnv(credentials, { decisionProvider: "jev" })).toEqual({
      ALPHA_DECISION_PROVIDER: "jev", TYPESAFE_API_KEY: "jev",
    });
    expect(collectDecisionChildEnv({ ...credentials, CLOUDFLARE_CLEF_MODEL: "clef-flash" })).toEqual({
      CLOUDFLARE_ACCOUNT_ID: "acct", CLOUDFLARE_API_TOKEN: "cf", CLOUDFLARE_CLEF_MODEL: "clef-flash",
    });
    const collected = collectDecisionChildEnv(
      {
        CLOUDFLARE_ACCOUNT_ID: "acct-env",
        CLOUDFLARE_API_TOKEN: "tok-env",
        CLOUDFLARE_AI_GATEWAY_URL: "https://gateway.example.test/run",
        DECISION_MODEL_TIMEOUT_MS: "1800",
        UNRELATED_KEY: "ignore-me",
        BLANK_KEY: "   ",
      },
      {
        decisionProvider: "clef-2",
        decisionEnv: {
          ALPHA_DECISION_MODEL: "clef-flash",
          CLOUDFLARE_API_TOKEN: "tok-override",
        },
      },
    );
    expect(collected).toEqual({
      ALPHA_DECISION_PROVIDER: "clef-2",
      ALPHA_DECISION_MODEL: "clef-flash",
      CLOUDFLARE_ACCOUNT_ID: "acct-env",
      CLOUDFLARE_API_TOKEN: "tok-override",
      CLOUDFLARE_AI_GATEWAY_URL: "https://gateway.example.test/run",
      DECISION_MODEL_TIMEOUT_MS: "1800",
    });
    expect("UNRELATED_KEY" in collected).toBe(false);
    expect(DECISION_CHILD_ENV_KEYS).toContain("TYPESAFE_API_KEY");
    expect(DECISION_CHILD_ENV_KEYS).toContain("CLOUDFLARE_API_BASE_URL");
  });
});
