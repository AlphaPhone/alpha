// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { AlphaNotificationSummaryCoordinator, createAlphaAppsPlugin } from "../src/plugins/index.ts";
import { AlphaLocalLlmController } from "../src/plugins/local-llm.ts";
import {
  DEFAULT_SUMMARY_TIMEOUT_MS,
  MAX_DIGEST_ENTRIES,
  MAX_NOTIFICATION_SUMMARY_CHARS,
  MIN_LOCAL_NOTIFICATION_RAM_MB,
  NOTIFICATIONS_DIGEST_ACTION_NAME,
  buildDeterministicNotificationSummary,
  classifyNotificationBundle,
  classifyNotificationSensitivity,
  notificationSummaryRoutes,
  notificationsDigestAction,
  notificationsDigestProvider,
  sanitizeNotificationSummary,
  type NotificationBundle,
  type NotificationDigestEntry,
  type NotificationIntelligenceStatus,
  type NotificationLlmRunner,
  type NotificationPolicySnapshot,
  type NotificationRouterMode,
  type NotificationSensitivity,
  type NotificationSummarizeInput,
  type NotificationSummaryDecision,
  type NotificationSummarySource,
} from "../src/plugins/notifications-summary.ts";
import type { AgentAction, AgentRoute, AgentRuntimeLike } from "../src/plugins/types.ts";

const emptyMessage = (text: string) =>
  ({ content: { text } }) as unknown as Parameters<AgentAction["handler"]>[1];

const emptyState = {} as unknown as NonNullable<Parameters<AgentAction["handler"]>[2]>;

async function callRoute(
  routes: readonly AgentRoute[],
  method: string,
  routePath: string,
  body?: unknown,
): Promise<{ readonly status: number; readonly body: Record<string, unknown> }> {
  const route = routes.find((r) => r.method === method && r.path === routePath);
  if (route === undefined) throw new Error(`Missing route ${method} ${routePath}`);
  const result = await route.handler({
    parameters: new Map(),
    query: new Map(),
    headers: new Map(),
    body,
    signal: new AbortController().signal,
  });
  return result as { status: number; body: Record<string, unknown> };
}

async function withLoopbackLlmServer(
  replyText: string,
  run: (url: string) => Promise<void>,
): Promise<void> {
  const server = http.createServer((req, res) => {
    req.resume();
    req.on("end", () => {
      res.writeHead(200, { "content-type": "application/json" });
      res.end(JSON.stringify({
        choices: [{ message: { content: replyText }, finish_reason: "stop" }],
      }));
    });
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const address = server.address();
  if (address === null || typeof address === "string") {
    server.close();
    throw new Error("Failed to bind loopback LLM server");
  }
  try {
    await run(`http://127.0.0.1:${address.port}`);
  } finally {
    await new Promise<void>((resolve) => server.close(() => resolve()));
  }
}

describe("Notification intelligence: fail-closed privacy and bundle classification", () => {
  // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
  it("redacts OTP codes, password managers, banking alerts, lockscreen-private alerts, and opted-out packages", () => {
    const cases: readonly { readonly input: NotificationSummarizeInput; readonly expected: NotificationSensitivity }[] = [
      {
        input: { packageName: "com.example.sms", title: "Auth", text: "Your 2FA verification code is 849201" },
        expected: "otp_code",
      },
      {
        input: { packageName: "com.x8bit.bitwarden", title: "Bitwarden", text: "Vault unlocked" },
        expected: "credential",
      },
      {
        input: { packageName: "com.example.mail", title: "Account", text: "Click this magic link to reset your password" },
        expected: "credential",
      },
      {
        input: { packageName: "com.chase.sig.android", title: "Chase", text: "Monthly statement ready" },
        expected: "financial",
      },
      {
        input: { packageName: "com.example.sms", title: "Bank", text: "Suspicious charge of $195 on credit card ending in 4242" },
        expected: "financial",
      },
      {
        input: {
          packageName: "org.thoughtcrime.securesms",
          title: "Alex",
          text: "Meet at 6pm",
          visibility: "private",
          deviceLocked: true,
        },
        expected: "lockscreen_private",
      },
      {
        input: {
          packageName: "org.thoughtcrime.securesms",
          title: "Alex",
          text: "Meet at 6pm",
          visibility: "secret",
          deviceLocked: false,
        },
        expected: "lockscreen_private",
      },
      {
        input: {
          packageName: "org.thoughtcrime.securesms",
          title: "Alex",
          text: "Meet at 6pm",
          userUnlocked: false,
        },
        expected: "lockscreen_private",
      },
      {
        input: { packageName: "com.example.chat", title: "Sam", text: "Lunch?" },
        expected: "clear",
      },
    ];
    for (const item of cases) {
      expect(classifyNotificationSensitivity(item.input)).toBe(item.expected);
    }
    expect(classifyNotificationSensitivity(
      { packageName: "com.example.chat", title: "Sam", text: "Lunch?" },
      new Set(["com.example.chat"]),
      true,
    )).toBe("opted_out");
    expect(classifyNotificationSensitivity(
      { packageName: "com.example.chat", title: "Sam", text: "Lunch?" },
      new Set(),
      false,
    )).toBe("disabled");
  });

  // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
  it("classifies promotions, news, social, recommendations, and keeps conversations in other", () => {
    const samples: readonly { readonly input: NotificationSummarizeInput; readonly bundle: NotificationBundle }[] = [
      { input: { packageName: "com.store.app", title: "Sale", text: "Flash sale 30% off today" }, bundle: "promotions" },
      { input: { packageName: "com.nytimes.android", title: "Morning Briefing", text: "Top stories" }, bundle: "news" },
      { input: { packageName: "com.instagram.android", title: "Maya", text: "Maya liked your photo" }, bundle: "social" },
      { input: { packageName: "com.google.android.youtube", title: "New video", text: "Recommended for you" }, bundle: "recs" },
      { input: { packageName: "org.thoughtcrime.securesms", title: "Sam", text: "Flash sale link", isConversation: true }, bundle: "other" },
    ];
    for (const sample of samples) {
      expect(classifyNotificationBundle(sample.input)).toBe(sample.bundle);
    }
    expect(sanitizeNotificationSummary("AI Summary:\n  Standup moved to 10:30am\t")).toBe("Standup moved to 10:30am");
    expect(sanitizeNotificationSummary("word ".repeat(60)).length).toBeLessThanOrEqual(MAX_NOTIFICATION_SUMMARY_CHARS);
    expect(buildDeterministicNotificationSummary({
      packageName: "org.thoughtcrime.securesms",
      title: "Sam",
      messages: ["Sam: On my way", "Sam: Bringing coffee"],
    })).toBe("Sam (2): Bringing coffee");
  });
});

describe("Notification intelligence: hybrid smart router, RAM guardrail, fallback, routes, and digest", () => {
  // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
  it("routes local-first with Gemma 4 E2B over AlphaLocalLlmController when RAM allows, falls back to cloud under low RAM, and falls back deterministically offline", async () => {
    let freeRam = 1400;
    let cloudCalls = 0;
    const cloudRunner: NotificationLlmRunner = () => {
      cloudCalls += 1;
      return Promise.resolve(JSON.stringify({ summary: "Cloud digest of team update", bundle: "other" }));
    };

    await withLoopbackLlmServer(
      JSON.stringify({ summary: "Local Gemma summary: Sam bringing coffee", bundle: "other" }),
      async (url) => {
        const localLlm = new AlphaLocalLlmController({
          environment: { ALPHA_LOCAL_LLM_URL: url, ALPHA_LLM_MODE: "local" },
        });
        const coordinator = new AlphaNotificationSummaryCoordinator({
          localLlm,
          freeRamMb: () => freeRam,
          cloudRunner,
          now: () => 1_700_000_000_000,
        });

        const localDecision: NotificationSummaryDecision = await coordinator.summarize({
          packageName: "org.thoughtcrime.securesms",
          title: "Sam",
          messages: ["Sam: On my way", "Sam: Grabbed coffee"],
          isConversation: true,
        });
        const expectedSource: NotificationSummarySource = "local";
        expect(localDecision.source).toBe(expectedSource);
        expect(localDecision.redacted).toBe(false);
        expect(localDecision.summary).toBe("Local Gemma summary: Sam bringing coffee");
        expect(cloudCalls).toBe(0);
        expect((await coordinator.status()).localReady).toBe(true);

        localLlm.setMode("cloud");
        expect((await coordinator.status()).localReady).toBe(false);
        localLlm.setMode("local");

        freeRam = MIN_LOCAL_NOTIFICATION_RAM_MB - 256;
        const cloudDecision = await coordinator.summarize({
          packageName: "com.example.news",
          title: "Daily Digest",
          text: "Markets opened higher after central bank guidance on inflation",
        });
        expect(cloudDecision.source).toBe("cloud");
        expect(cloudDecision.summary).toBe("Cloud digest of team update");
        expect(cloudCalls).toBe(1);

        const localOnlyMode: NotificationRouterMode = "local-only";
        expect(coordinator.updatePolicy({ routerMode: localOnlyMode }).ok).toBe(true);
        const detUnderLowRam = await coordinator.summarize({
          packageName: "com.example.news",
          title: "Daily Digest",
          text: "Evening market close recap for major tech indices",
        });
        expect(detUnderLowRam.source).toBe("deterministic");
        expect(cloudCalls).toBe(1);
      },
    );
  });

  // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
  it("never sends sensitive notifications to local or cloud inference and never stores them in the digest", async () => {
    let localCalls = 0;
    let cloudCalls = 0;
    const coordinator = new AlphaNotificationSummaryCoordinator({
      freeRamMb: () => 2048,
      localRunner: () => {
        localCalls += 1;
        return Promise.resolve('{"summary":"should never run","bundle":"other"}');
      },
      cloudRunner: () => {
        cloudCalls += 1;
        return Promise.resolve('{"summary":"should never run","bundle":"other"}');
      },
    });

    const otpDecision = await coordinator.summarize({
      packageName: "com.example.sms",
      title: "Login",
      text: "Your one-time verification code is 731904",
    });
    expect(otpDecision.redacted).toBe(true);
    expect(otpDecision.sensitivity).toBe("otp_code");
    expect(otpDecision.summary).toBe("");
    expect(otpDecision.source).toBe("redacted");
    expect(localCalls).toBe(0);
    expect(cloudCalls).toBe(0);
    expect(coordinator.listDigest()).toEqual([]);

    const status: NotificationIntelligenceStatus = await coordinator.status();
    expect(status.redactedCount).toBe(1);
    expect(status.digestCount).toBe(0);
    expect(status.minLocalRamMb).toBe(MIN_LOCAL_NOTIFICATION_RAM_MB);
  });

  // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
  it("drops leaky model output and falls back deterministically on model timeout or error", async () => {
    const leakyCoordinator = new AlphaNotificationSummaryCoordinator({
      freeRamMb: () => 2048,
      localRunner: () => Promise.resolve('{"summary":"Your verification code is 998877","bundle":"other"}'),
    });
    const guarded = await leakyCoordinator.summarize({
      packageName: "org.thoughtcrime.securesms",
      title: "Alex",
      text: "Are we meeting at the coffee shop on Main Street?",
      isConversation: true,
    });
    expect(guarded.source).toBe("deterministic");
    expect(guarded.summary).not.toContain("998877");

    const slowCoordinator = new AlphaNotificationSummaryCoordinator({
      freeRamMb: () => 2048,
      localRunner: ({ signal }) => new Promise<string>((_resolve, reject) => {
        signal.addEventListener("abort", () => reject(new Error("aborted")), { once: true });
      }),
    });
    const timedOut = await slowCoordinator.summarize({
      packageName: "com.example.app",
      title: "Calendar",
      text: "Design review starts in 15 minutes in Conference Room B",
      timeoutMs: Math.min(80, DEFAULT_SUMMARY_TIMEOUT_MS),
    });
    expect(timedOut.source).toBe("deterministic");
    expect(timedOut.summary).toContain("Design review");
  });

  // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
  it("persists policy via HTTP routes, bounds digest storage to MAX_DIGEST_ENTRIES, and serves compact digest action/provider", async () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-notif-policy-"));
    try {
      let nowMs = 1_700_000_000_000;
      const runtime = {
        useModel: () => Promise.resolve('{"summary":"Runtime cloud summary","bundle":"news"}'),
      } as unknown as AgentRuntimeLike;
      const coordinator = new AlphaNotificationSummaryCoordinator({
        stateDirectory: dir,
        runtime,
        freeRamMb: () => 512,
        now: () => nowMs,
      });
      const routes = notificationSummaryRoutes(coordinator);

      const badPayload = await callRoute(routes, "POST", "/api/alpha/notifications/summarize", { packageName: "bad" });
      expect(badPayload.status).toBe(400);

      const badPolicy = await callRoute(routes, "POST", "/api/alpha/notifications/policy", { routerMode: "bogus" });
      expect(badPolicy.status).toBe(400);

      const policyUpdate = await callRoute(routes, "POST", "/api/alpha/notifications/policy", {
        optOutPackage: "com.noisy.app",
        cloudFallbackEnabled: true,
      });
      expect(policyUpdate.status).toBe(200);
      const savedPolicy = policyUpdate.body.policy as NotificationPolicySnapshot;
      expect(savedPolicy.optedOutPackages).toEqual(["com.noisy.app"]);

      const reloaded = new AlphaNotificationSummaryCoordinator({ stateDirectory: dir });
      expect(reloaded.getPolicy().optedOutPackages).toEqual(["com.noisy.app"]);

      const skipped = await callRoute(routes, "POST", "/api/alpha/notifications/summarize", {
        packageName: "com.noisy.app",
        title: "Noisy",
        text: "Hello from excluded app",
      });
      expect(skipped.status).toBe(200);
      expect(skipped.body.redacted).toBe(true);
      expect(skipped.body.sensitivity).toBe("opted_out");

      for (let i = 0; i < MAX_DIGEST_ENTRIES + 5; i += 1) {
        nowMs += 1_000;
        const ok = await callRoute(routes, "POST", "/api/alpha/notifications/summarize", {
          packageName: "com.nytimes.android",
          title: `Headline ${i}`,
          text: `Breaking news update number ${i} from the newsroom desk`,
        });
        expect(ok.status).toBe(200);
        expect(ok.body.source).toBe("cloud");
      }

      const statusRes = await callRoute(routes, "GET", "/api/alpha/notifications/status");
      expect(statusRes.status).toBe(200);
      expect(statusRes.body.digestCount).toBe(MAX_DIGEST_ENTRIES);

      const policyGet = await callRoute(routes, "GET", "/api/alpha/notifications/policy");
      expect(policyGet.status).toBe(200);

      const provider = notificationsDigestProvider(coordinator, () => nowMs);
      const ctx = await provider.get(runtime, emptyMessage(""), emptyState);
      expect(ctx.text).toContain("Notifications digest (5 recent):");
      expect((ctx.text ?? "").length).toBeLessThanOrEqual(900);

      const action = notificationsDigestAction(coordinator, () => nowMs);
      expect(action.name).toBe(NOTIFICATIONS_DIGEST_ACTION_NAME);
      const actionRes = await action.handler(runtime, emptyMessage("what notifications did I get?"), emptyState, {
        parameters: { bundle: "news", limit: 3 },
      });
      expect(actionRes?.success).toBe(true);
      const entries = (actionRes?.data as { readonly entries: readonly NotificationDigestEntry[] }).entries;
      expect(entries.length).toBe(3);
      expect(entries.every((e) => e.bundle === "news")).toBe(true);
    } finally {
      fs.rmSync(dir, { recursive: true, force: true });
    }
  });

  // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
  it("mounts live /api/alpha/notifications/* routes and digest provider on alpha-apps plugin with runtime init wiring", async () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-notif-plugin-"));
    try {
      const { plugin } = createAlphaAppsPlugin({ stateDirectory: dir });
      const runtime = {
        useModel: () => Promise.resolve('{"summary":"Team standup moved to 10:30am","bundle":"other"}'),
      } as unknown as AgentRuntimeLike;
      await plugin.init?.({}, runtime);

      const routes = plugin.routes ?? [];
      const beforeStatus = await callRoute(routes, "GET", "/api/alpha/notifications/status");
      expect(beforeStatus.status).toBe(200);
      expect(beforeStatus.body.cloudAvailable).toBe(true);
      expect(beforeStatus.body.digestCount).toBe(0);

      const summarized = await callRoute(routes, "POST", "/api/alpha/notifications/summarize", {
        packageName: "org.thoughtcrime.securesms",
        title: "Engineering",
        messages: ["Sam: Morning everyone", "Sam: Moving standup to 10:30am today"],
        isConversation: true,
      });
      expect(summarized.status).toBe(200);
      expect(summarized.body.redacted).toBe(false);
      expect(summarized.body.summary).toBe("Team standup moved to 10:30am");
      expect(summarized.body.source).toBe("cloud");

      const afterStatus = await callRoute(routes, "GET", "/api/alpha/notifications/status");
      expect(afterStatus.status).toBe(200);
      expect(afterStatus.body.digestCount).toBe(1);

      const provider = plugin.providers?.find((p) => p.name === "NOTIFICATIONS_DIGEST_CONTEXT");
      expect(provider).toBeDefined();
      const context = await provider!.get(runtime, emptyMessage(""), emptyState);
      expect(context.text).toContain("Team standup moved to 10:30am");
    } finally {
      fs.rmSync(dir, { recursive: true, force: true });
    }
  });
});
