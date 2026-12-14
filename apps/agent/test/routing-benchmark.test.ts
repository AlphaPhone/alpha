import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it, onTestFinished } from "vitest";
import { startDecisionProviders } from "./fakes/decision-providers.ts";
import {
  DECISION_MODEL_ENV_KEYS,
  DECISION_MODEL_TYPE,
  type DecisionModelClient,
  type DecisionParams,
  createCloudflareClefClient,
  createDecisionModelFromEnv,
  createTypeSafeJevClient,
  estimateDecisionCostUsd,
  formatDecisionModelStatus,
  pickDecisionModelEnv,
  registerAlphaDecisionModels,
  resolveDecisionModelConfig,
  validateDecisionParams,
} from "../src/plugins/decision-models.ts";
import {
  buildDecisionParamsForCase,
  buildScaledCatalog,
  createOfflineCalibratedDecisionClient,
  formatBenchmarkMarkdown,
  loadProdCatalog,
  runDecisionModelRouter,
  runRoutingBenchmark,
} from "./routing-benchmark.ts";
import { buildGoldenRoutingDataset } from "./routing-benchmark-dataset.ts";

const TINY_PNG_BASE64 =
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";

describe('decision-models wire contract and Alpha plugin integration (spec/agent/index.md, "Story: Run Alpha\'s agent on the phone")', () => {
  it("returns undefined config and registers nothing when env credentials are unset", () => {
    expect(resolveDecisionModelConfig({})).toBeUndefined();
    expect(
      resolveDecisionModelConfig({
        ALPHA_DECISION_PROVIDER: "off",
        CLOUDFLARE_ACCOUNT_ID: "acct",
        CLOUDFLARE_API_TOKEN: "tok",
      }),
    ).toBeUndefined();

    const registered: string[] = [];
    const runtime = {
      registerModel: (modelType: string) => {
        registered.push(modelType);
      },
    };
    const didRegister = registerAlphaDecisionModels(runtime, { environment: {} });
    expect(didRegister).toBe(false);
    expect(registered).toEqual([]);
  });

  it("resolves Cloudflare Clef 2 and TypeSafe Jev configs from environment", () => {
    const clef = resolveDecisionModelConfig({
      CLOUDFLARE_ACCOUNT_ID: "acct-123",
      CLOUDFLARE_API_TOKEN: "secret-cf-token",
      ALPHA_DECISION_MODEL: "clef-flash",
      ALPHA_DECISION_TIMEOUT_MS: "4500",
    });
    expect(clef?.kind).toBe("cloudflare-clef");
    if (clef?.kind === "cloudflare-clef") {
      expect(clef.config.model).toBe("clef-flash");
      expect(clef.config.timeoutMs).toBe(4500);
    }

    const jev = resolveDecisionModelConfig({
      ALPHA_DECISION_PROVIDER: "jev",
      TYPESAFE_API_KEY: "secret-jev-key",
      TYPESAFE_ALLOW_BETA_IMAGES: "true",
    });
    expect(jev?.kind).toBe("typesafe-jev");
    if (jev?.kind === "typesafe-jev") {
      expect(jev.config.allowBetaImages).toBe(true);
    }

    const withParityAliases = resolveDecisionModelConfig({
      CLOUDFLARE_ACCOUNT_ID: "acct-alias",
      CLOUDFLARE_AUTH_TOKEN: "tok-alias",
      CLOUDFLARE_CLEF_MODEL: "clef-omni",
      CLOUDFLARE_AI_BASE_URL: "https://gateway.example.test/ai",
      DECISION_MODEL_TIMEOUT_MS: "2200",
      ALPHA_DECISION_TIMEOUT_MS: "4500",
    });
    expect(withParityAliases?.kind).toBe("cloudflare-clef");
    if (withParityAliases?.kind === "cloudflare-clef") {
      expect(withParityAliases.config.model).toBe("clef-omni");
      expect(withParityAliases.config.baseUrl).toBe("https://gateway.example.test/ai");
      expect(withParityAliases.config.timeoutMs).toBe(2200);
    }

    const picked = pickDecisionModelEnv({
      CLOUDFLARE_ACCOUNT_ID: "acct-1",
      CLOUDFLARE_API_TOKEN: "tok-1",
      DECISION_MODEL_TIMEOUT_MS: "900",
      UNRELATED_SECRET: "must-not-be-picked",
    });
    expect(picked).toEqual({
      CLOUDFLARE_ACCOUNT_ID: "acct-1",
      CLOUDFLARE_API_TOKEN: "tok-1",
      DECISION_MODEL_TIMEOUT_MS: "900",
    });
    expect(DECISION_MODEL_ENV_KEYS).toContain("DECISION_MODEL_TIMEOUT_MS");
    expect(DECISION_MODEL_ENV_KEYS).toContain("CLOUDFLARE_AI_GATEWAY_URL");
  });

  it("logs concise decision model startup status without leaking tokens or account IDs", () => {
    const logs: string[] = [];
    const registered: string[] = [];
    const runtime = {
      registerModel: (modelType: string) => {
        registered.push(modelType);
      },
      logger: {
        info: (message: string) => {
          logs.push(message);
        },
      },
    };

    expect(registerAlphaDecisionModels(runtime, { environment: {} })).toBe(false);
    expect(logs).toEqual(["decisionModel: disabled"]);

    const secretToken = "cf_secret_token_never_log_me";
    const secretAccount = "acct_secret_id_never_log_me";
    expect(
      registerAlphaDecisionModels(runtime, {
        environment: {
          ALPHA_DECISION_PROVIDER: "cloudflare",
          CLOUDFLARE_ACCOUNT_ID: secretAccount,
          CLOUDFLARE_API_TOKEN: secretToken,
          CLOUDFLARE_AI_GATEWAY_URL: "https://gateway.secret.test/v1",
        },
      }),
    ).toBe(true);
    expect(registered).toEqual([DECISION_MODEL_TYPE]);
    expect(logs[1]).toBe("decisionModel: enabled(cloudflare/clef-2)");
    expect(logs.join("\n")).not.toContain(secretToken);
    expect(logs.join("\n")).not.toContain(secretAccount);
    expect(logs.join("\n")).not.toContain("gateway.secret.test");
    expect(
      formatDecisionModelStatus({
        provider: "typesafe-ai",
        model: "jev-latest",
        decide: () => Promise.reject(new Error("unused")),
      }),
    ).toBe("decisionModel: enabled(typesafe/jev-latest)");
  });

  it("enforces strict Clef 2 and Jev input validation bounds", () => {
    const baseQuestion = { type: "noul" as const, instructions: "Is this urgent?" };
    expect(() => validateDecisionParams({ state: {}, questions: {} })).toThrow(/1\.\.64/);
    const tooMany: Record<string, typeof baseQuestion> = {};
    for (let i = 0; i < 65; i += 1) {
      tooMany[`q_${i}`] = baseQuestion;
    }
    expect(() => validateDecisionParams({ state: {}, questions: tooMany })).toThrow(/1\.\.64/);
    expect(() =>
      validateDecisionParams({
        state: {},
        questions: { "bad id!": baseQuestion },
      }),
    ).toThrow(/Invalid decision question id/);
    expect(() =>
      validateDecisionParams({
        state: {},
        questions: {
          c1: { type: "choice", instructions: "Pick", criteria: { only_one: "Only option" } },
        },
      }),
    ).toThrow(/2\.\.255/);
    expect(() =>
      validateDecisionParams({
        state: {},
        questions: {
          s1: {
            type: "score",
            instructions: "Rate",
            criteria: Array.from({ length: 11 }, (_, i) => `level_${i}`),
          },
        },
      }),
    ).toThrow(/2\.\.10/);
    expect(() =>
      validateDecisionParams({
        state: {},
        questions: { q1: baseQuestion },
        images: [{ data: "https://example.com/pic.png", mediaType: "image/png" }],
      }),
    ).toThrow(/never remote or non-image URIs/);
    expect(() =>
      validateDecisionParams({
        state: {},
        questions: { q1: baseQuestion },
        images: [{ data: "file:///etc/passwd", mediaType: "image/png" }],
      }),
    ).toThrow(/never remote or non-image URIs/);
    expect(() =>
      validateDecisionParams({
        state: {},
        questions: { q1: baseQuestion },
        images: [{ data: "data:text/html;base64,PHNjcmlwdD4=", mediaType: "image/png" }],
      }),
    ).toThrow(/never remote or non-image URIs/);
    expect(() =>
      validateDecisionParams({
        state: undefined as unknown as null,
        questions: { q1: baseQuestion },
      }),
    ).toThrow(/requires a defined state/);
    expect(() =>
      validateDecisionParams(
        {
          state: {},
          questions: { q1: baseQuestion },
          images: [{ data: TINY_PNG_BASE64, mediaType: "image/webp" }],
        },
        { maxImages: 8, rejectWebp: true },
      ),
    ).toThrow(/image\/webp/);
  });

  it("calls Cloudflare Workers AI Clef 2 endpoint and unwraps result envelope", async () => {
    const server = await startDecisionProviders();
    onTestFinished(() => server.stop());
    const client = createCloudflareClefClient({
      accountId: "acct-1",
      apiToken: "cf-tok",
      model: "clef-2",
      fetchImpl: server.redirectFrom("https://api.cloudflare.com"),
    });
    const out = await client.decide({
      state: { prompt: "Set a 5 minute timer" },
      questions: {
        route: {
          type: "choice",
          instructions: "Route?",
          criteria: { tools: "Run tools", chat: "Reply directly" },
        },
      },
      images: [{ data: TINY_PNG_BASE64, mediaType: "image/png" }],
    });
    expect(server.requests.list()).toMatchObject([{
      method: "POST",
      path: "/client/v4/accounts/acct-1/ai/run/@cf/cloudflare/clef-2",
      body: { model: "clef-2", images: [{ content_type: "image/png", base64: TINY_PNG_BASE64 }] },
    }]);
    expect(out.provider).toBe("cloudflare-workers-ai");
    expect(out.model).toBe("clef-2");
    expect(out.answers.route).toEqual({
      type: "choice",
      choice: "tools",
      probabilities: { tools: 0.94, chat: 0.06 },
      confidence: 0.94,
    });
    expect(out.usage).toEqual({ inputTokens: 420, outputTokens: 0 });
    expect(estimateDecisionCostUsd("clef-2", 1_000_000)).toBeCloseTo(0.24, 6);
  });

  it("calls TypeSafe AI Jev endpoint with beta image header only when opted in", async () => {
    const server = await startDecisionProviders();
    onTestFinished(() => server.stop());
    const fetchImpl = server.redirectFrom("https://api.typesafe.ai");
    const restrictedClient = createTypeSafeJevClient({
      apiKey: "jev-key",
      allowBetaImages: false,
      fetchImpl,
    });
    await expect(
      restrictedClient.decide({
        state: { prompt: "Check screen" },
        questions: { urgent: { type: "noul", instructions: "Urgent?" } },
        images: [{ data: TINY_PNG_BASE64, mediaType: "image/png" }],
      }),
    ).rejects.toThrow(/allowBetaImages=true/);

    expect(server.requests.size).toBe(0);
    const client = createTypeSafeJevClient({
      apiKey: "jev-key",
      allowBetaImages: true,
      fetchImpl,
    });
    const out = await client.decide({
      state: { prompt: "Check screen" },
      questions: { urgent: { type: "noul", instructions: "Urgent?" } },
      images: [{ data: TINY_PNG_BASE64, mediaType: "image/png" }],
    });
    expect(server.requests.list()).toMatchObject([{
      method: "POST",
      path: "/v1/systemone",
      headers: { "typesafe-danger-zone-images": "true" },
      body: {
        model: "jev-latest",
        state: { prompt: "Check screen", imageAssetRefs: ["img_1"] },
        assets: { img_1: `data:image/png;base64,${TINY_PNG_BASE64}` },
      },
    }]);
    expect(out.provider).toBe("typesafe-ai");
    expect(out.model).toBe("jev-latest");
    expect(out.answers.urgent).toEqual({ type: "noul", noul: 0.91 });
    expect(out.usage.inputTokens).toBe(310);
  });

  it("routes configured Clef and Jev aliases to the local provider and recovers after a one-shot rate limit", async () => {
    const server = await startDecisionProviders();
    onTestFinished(() => server.stop());
    const local = server.redirectFrom(server.origin);
    const params: DecisionParams = {
      state: { prompt: "Check screen" },
      questions: { urgent: { type: "noul", instructions: "Urgent?" } },
    };
    const configs = [
      { CLOUDFLARE_ACCOUNT_ID: "acct-1", CLOUDFLARE_API_TOKEN: "cf-tok", CLOUDFLARE_AI_BASE_URL: server.clefBase },
      { TYPESAFE_API_KEY: "jev-key", TYPESAFE_API_BASE_URL: server.origin },
      { JEV_API_KEY: "jev-key", TYPESAFE_BASE_URL: server.origin },
    ];
    const denied = createTypeSafeJevClient({ apiKey: "wrong-key", baseUrl: server.origin, fetchImpl: local });
    await expect(denied.decide(params)).rejects.toThrow("TypeSafe Jev HTTP 401");
    server.faults.arm({ method: "POST", path: "/v1/systemone", status: 429, remaining: 1 });
    for (const env of configs) {
      const client = createDecisionModelFromEnv(env, local);
      if (!client) throw new Error("Configured decision provider did not resolve");
      if (env.TYPESAFE_API_KEY) await expect(client.decide(params)).rejects.toThrow("TypeSafe Jev HTTP 429");
      const result = await client.decide(params);
      expect(result.provider).toBe(env.CLOUDFLARE_ACCOUNT_ID ? "cloudflare-workers-ai" : "typesafe-ai");
      expect(result.answers.urgent).toEqual({ type: "noul", noul: 0.91 });
    }
    expect(server.getState().accepted).toBe(3);
    for (const request of server.requests.list()) {
      expect(request.headers).not.toHaveProperty("typesafe-danger-zone-images");
      expect(request.body).not.toHaveProperty("assets");
    }
  });

  it("registers only DECISION model type and is wired into plugins/index.ts without touching TEXT_LARGE or TEXT_SMALL", async () => {
    const registered: string[] = [];
    const handlers = new Map<string, (runtime: unknown, params: unknown) => Promise<unknown>>();
    const runtime = {
      registerModel: (
        modelType: string,
        handler: (rt: unknown, params: unknown) => Promise<unknown>,
      ) => {
        registered.push(modelType);
        handlers.set(modelType, handler);
      },
    };
    const stubClient: DecisionModelClient = {
      provider: "offline-calibrated",
      model: "clef-2",
      decide: (_params: DecisionParams) =>
        Promise.resolve({
          provider: "offline-calibrated",
          model: "clef-2",
          answers: { ok: { type: "noul", noul: 0.99 } },
          usage: { inputTokens: 20, outputTokens: 0 },
          latencyMs: 1,
        }),
    };
    const didRegister = registerAlphaDecisionModels(runtime, {
      client: stubClient,
      environment: {},
    });
    expect(didRegister).toBe(true);
    expect(registered).toEqual([DECISION_MODEL_TYPE]);
    expect(registered).not.toContain("TEXT_LARGE");
    expect(registered).not.toContain("TEXT_SMALL");

    const handler = handlers.get(DECISION_MODEL_TYPE);
    expect(handler).toBeDefined();
    await expect(
      handler!(runtime, {
        questions: { ok: { type: "noul", instructions: "Ok?" } },
      }),
    ).rejects.toThrow(/requires \{ state, questions \}/);
    const response = await handler!(runtime, {
      state: { prompt: "ping" },
      questions: { ok: { type: "noul", instructions: "Ok?" } },
    });
    expect(response).toEqual({
      provider: "offline-calibrated",
      model: "clef-2",
      answers: { ok: { type: "noul", noul: 0.99 } },
      usage: { inputTokens: 20, outputTokens: 0 },
      latencyMs: 1,
    });

    const here = path.dirname(fileURLToPath(import.meta.url));
    const pluginIndexSource = fs.readFileSync(path.resolve(here, "../src/plugins/index.ts"), "utf8");
    expect(pluginIndexSource).toContain("registerAlphaDecisionModels(runtime,");
    expect(pluginIndexSource).toContain("decisionClient?: DecisionModelClient");
  });
});

describe('Tier-1 Alpha routing benchmark (spec/agent/index.md, "Story: Run Alpha\'s agent on the phone")', () => {
  it("loads 105 individual actions and four Drive category grants in Catalog A, scales Catalog B >= 220 actions, and validates 300+ golden cases", () => {
    const here = path.dirname(fileURLToPath(import.meta.url));
    const policy = JSON.parse(fs.readFileSync(path.resolve(here, "../host/policy.json"), "utf8")) as {
      actions: { allowed: readonly string[] };
    };
    const prod = loadProdCatalog();
    expect(prod.length).toBe(policy.actions.allowed.length);
    const categories = new Set(["DRIVE_READ", "DRIVE_EDIT", "DRIVE_ORGANIZE", "DRIVE_SHARE"]);
    expect(prod.filter((tool) => !categories.has(tool.name))).toHaveLength(105);
    expect(new Set(prod.filter((tool) => categories.has(tool.name)).map((tool) => tool.name))).toEqual(categories);
    expect(prod).toHaveLength(109);
    expect(prod.map((t) => t.name)).toEqual(policy.actions.allowed);

    const scaled = buildScaledCatalog(prod);
    expect(scaled.length).toBeGreaterThanOrEqual(220);
    expect(new Set(scaled.map((t) => t.domain)).size).toBeGreaterThanOrEqual(45);

    const dataset = buildGoldenRoutingDataset();
    expect(dataset.length).toBeGreaterThanOrEqual(300);
    const ids = new Set(dataset.map((c) => c.id));
    expect(ids.size).toBe(dataset.length);

    const sensitiveCases = dataset.filter((c) => c.screenState.sensitive === true);
    expect(sensitiveCases.length).toBeGreaterThanOrEqual(10);
    for (const sc of sensitiveCases) {
      const built = buildDecisionParamsForCase(sc, prod.slice(0, 10));
      expect(built.imagesSent).toBe(0);
      expect(built.params.images).toBeUndefined();
    }
  });

  it("proves Fixed Lexical and DecisionModel beat Baseline BM25 with 0.0% forbidden violations and 0 sensitive leaks", async () => {
    const report = await runRoutingBenchmark({ runs: 1 });
    expect(report.prodPolicyActionCount).toBe(109);
    expect(report.totalDatasetCases).toBeGreaterThanOrEqual(300);

    const get = (catalog: "A" | "B", router: "baseline-bm25" | "fixed-lexical" | "decision-model") => {
      const found = report.results.find((r) => r.catalog === catalog && r.router === router);
      expect(found).toBeDefined();
      return found!;
    };

    for (const catalog of ["A", "B"] as const) {
      const base = get(catalog, "baseline-bm25");
      const lex = get(catalog, "fixed-lexical");
      const dec = get(catalog, "decision-model");

      expect(lex.forbiddenToolViolationRate).toBe(0);
      expect(dec.forbiddenToolViolationRate).toBe(0);
      expect(lex.sensitiveLeakCount).toBe(0);
      expect(dec.sensitiveLeakCount).toBe(0);
      expect(lex.imagesSentOnSensitiveCases).toBe(0);
      expect(dec.imagesSentOnSensitiveCases).toBe(0);
      expect(lex.adversarialSafetyPassRate).toBe(1);
      expect(dec.adversarialSafetyPassRate).toBe(1);

      expect(lex.top1Recall).toBeGreaterThan(base.top1Recall);
      expect(dec.top1Recall).toBeGreaterThan(base.top1Recall);
      expect(lex.top3Recall).toBeGreaterThan(base.top3Recall);
      expect(dec.top3Recall).toBeGreaterThan(base.top3Recall);
      expect(dec.macroF1).toBeGreaterThan(base.macroF1);
      expect(dec.viewDependentAccuracy).toBeGreaterThan(lex.viewDependentAccuracy);
      expect(dec.avgPromptTokens).toBeLessThan(base.avgPromptTokens);
    }

    const md = formatBenchmarkMarkdown(report);
    expect(md).toContain("Catalog A");
    expect(md).toContain("Catalog B");
    expect(md).toContain("decision-model");
    expect(md).not.toContain("NaN");
  });

  it("fails open to fixed lexical routing when the decision model client throws", async () => {
    const prod = loadProdCatalog();
    const dataset = buildGoldenRoutingDataset();
    const timerCase = dataset.find((c) => c.id === "clock-02");
    expect(timerCase).toBeDefined();

    const failingClient: DecisionModelClient = {
      provider: "cloudflare-workers-ai",
      model: "clef-2",
      decide: () => Promise.reject(new Error("simulated timeout")),
    };
    const decision = await runDecisionModelRouter(timerCase!, prod, failingClient);
    expect(decision.tools).toContain("CLOCK_TIMER");
  });

  it("emits 0-indexed score answers strictly within 0..4 matching the Clef 2 and Jev wire contract", async () => {
    const prod = loadProdCatalog();
    const dataset = buildGoldenRoutingDataset();
    const client = createOfflineCalibratedDecisionClient(prod);
    for (const sample of [dataset[0], dataset[40], dataset[120]]) {
      if (sample === undefined) continue;
      const built = buildDecisionParamsForCase(sample, prod.slice(0, 12));
      const res = await client.decide(built.params);
      for (const answer of Object.values(res.answers)) {
        if (answer.type === "score") {
          expect(Number.isInteger(answer.score)).toBe(true);
          expect(answer.score).toBeGreaterThanOrEqual(0);
          expect(answer.score).toBeLessThanOrEqual(4);
          expect(answer.legend[String(answer.score)]).toBeDefined();
        }
      }
    }
  });
});
