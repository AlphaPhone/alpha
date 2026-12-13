// spec/agent/index.md, "Story: Run Alpha's agent on the phone"

export const DECISION_MODEL_TYPE = "DECISION" as const;

export type DecisionJsonValue =
  | string
  | number
  | boolean
  | null
  | readonly DecisionJsonValue[]
  | { readonly [key: string]: DecisionJsonValue };

export interface DecisionNoulQuestion {
  readonly type: "noul";
  readonly instructions: DecisionJsonValue;
  readonly criteria?: {
    readonly true?: DecisionJsonValue;
    readonly false?: DecisionJsonValue;
  };
}

export interface DecisionChoiceQuestion {
  readonly type: "choice";
  readonly instructions: DecisionJsonValue;
  readonly criteria: Readonly<Record<string, DecisionJsonValue>>;
}

export interface DecisionScoreQuestion {
  readonly type: "score";
  readonly instructions: DecisionJsonValue;
  readonly criteria: readonly DecisionJsonValue[];
}

export type DecisionQuestion =
  | DecisionNoulQuestion
  | DecisionChoiceQuestion
  | DecisionScoreQuestion;

export type DecisionImageMediaType = "image/png" | "image/jpeg" | "image/webp";

export interface DecisionImage {
  readonly mediaType: DecisionImageMediaType;
  readonly data: Uint8Array | string;
  readonly refId?: string;
}

export interface DecisionParams {
  readonly state: DecisionJsonValue;
  readonly questions: Readonly<Record<string, DecisionQuestion>>;
  readonly images?: readonly DecisionImage[];
  readonly model?: string;
  readonly timeoutMs?: number;
  readonly signal?: AbortSignal;
}

export type DecisionAnswer =
  | { readonly type: "noul"; readonly noul: number }
  | {
    readonly type: "choice";
    readonly choice: string;
    readonly probabilities: Readonly<Record<string, number>>;
    readonly confidence: number;
  }
  | {
    readonly type: "score";
    readonly score: number;
    readonly legend: Readonly<Record<string, DecisionJsonValue>>;
    readonly probabilities: Readonly<Record<string, number>>;
    readonly confidence: number;
  };

export type DecisionProviderName = "cloudflare-workers-ai" | "typesafe-ai" | "offline-calibrated";

export interface DecisionResult {
  readonly provider: DecisionProviderName;
  readonly model: string;
  readonly answers: Readonly<Record<string, DecisionAnswer>>;
  readonly usage: {
    readonly inputTokens: number;
    readonly outputTokens: number;
  };
  readonly latencyMs: number;
}

export interface DecisionModelClient {
  readonly provider: DecisionProviderName;
  readonly model: string;
  decide(params: DecisionParams): Promise<DecisionResult>;
}

export type ClefModelSelector = "clef-2" | "clef-flash" | "clef-omni";

export const DECISION_PRICING_USD_PER_1M_INPUT: Readonly<Record<string, number>> = {
  "clef-2": 0.24,
  "clef-flash": 0.038,
  "clef-omni": 0.15,
  jev: 0.042,
  "jev-latest": 0.042,
};

export function estimateDecisionCostUsd(model: string, inputTokens: number): number {
  const rate = DECISION_PRICING_USD_PER_1M_INPUT[model] ?? 0;
  return Math.max(0, inputTokens) * (rate / 1_000_000);
}

const QUESTION_ID_PATTERN = /^[A-Za-z0-9_.-]{1,100}$/;
const CLEF_IMAGE_LIMITS: Readonly<Record<ClefModelSelector, number>> = {
  "clef-2": 32,
  "clef-flash": 4,
  "clef-omni": 4,
};
const DEFAULT_DECISION_TIMEOUT_MS = 1_500;
const MIN_DECISION_TIMEOUT_MS = 100;
const MAX_DECISION_TIMEOUT_MS = 15_000;

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function encodeImageBase64(data: Uint8Array | string): string {
  if (typeof data === "string") {
    const trimmed = data.trim();
    const prefix = /^data:image\/(?:png|jpeg|webp);base64,/i.exec(trimmed);
    if (prefix === null && /^[a-z][a-z0-9+.-]*:/i.test(trimmed)) {
      throw new Error("Decision images must be inline bytes or base64, never remote or non-image URIs.");
    }
    const raw = prefix ? trimmed.slice(prefix[0].length) : trimmed;
    if (raw.length === 0) throw new Error("Decision image payload is empty.");
    return raw;
  }
  if (data.byteLength === 0) throw new Error("Decision image payload is empty.");
  return Buffer.from(data).toString("base64");
}

function clampTimeoutMs(value: number | undefined, fallback: number): number {
  const candidate = value ?? fallback;
  if (!Number.isFinite(candidate)) return fallback;
  return Math.max(MIN_DECISION_TIMEOUT_MS, Math.min(MAX_DECISION_TIMEOUT_MS, Math.round(candidate)));
}

export function validateDecisionParams(
  params: DecisionParams,
  options: { readonly maxImages?: number; readonly rejectWebp?: boolean } = {},
): void {
  if (params.state === undefined) {
    throw new Error("Decision request requires a defined state payload.");
  }
  const entries = Object.entries(params.questions);
  if (entries.length < 1 || entries.length > 64) {
    throw new Error(`Decision questions must contain 1..64 entries, got ${entries.length}.`);
  }
  for (const [id, question] of entries) {
    if (!QUESTION_ID_PATTERN.test(id)) {
      throw new Error(`Invalid decision question id "${id}".`);
    }
    if (question.type === "choice") {
      const optionCount = Object.keys(question.criteria).length;
      if (optionCount < 2 || optionCount > 255) {
        throw new Error(`Choice question "${id}" must define 2..255 criteria options, got ${optionCount}.`);
      }
    } else if (question.type === "score") {
      if (question.criteria.length < 2 || question.criteria.length > 10) {
        throw new Error(`Score question "${id}" must define 2..10 ordered levels, got ${question.criteria.length}.`);
      }
    }
  }
  const images = params.images ?? [];
  const maxImages = options.maxImages ?? 32;
  if (images.length > maxImages) {
    throw new Error(`Decision request supports at most ${maxImages} images, got ${images.length}.`);
  }
  for (const image of images) {
    if (image.mediaType !== "image/png" && image.mediaType !== "image/jpeg" && image.mediaType !== "image/webp") {
      throw new Error(`Unsupported decision image mediaType "${String(image.mediaType)}".`);
    }
    if (options.rejectWebp && image.mediaType === "image/webp") {
      throw new Error("TypeSafe Jev does not accept image/webp payloads.");
    }
    encodeImageBase64(image.data);
  }
}

function normalizeAnswer(raw: unknown): DecisionAnswer | null {
  if (!isRecord(raw) || typeof raw.type !== "string") return null;
  if (raw.type === "noul" && typeof raw.noul === "number" && Number.isFinite(raw.noul)) {
    return { type: "noul", noul: raw.noul };
  }
  if (
    raw.type === "choice" &&
    typeof raw.choice === "string" &&
    isRecord(raw.probabilities) &&
    typeof raw.confidence === "number" &&
    Number.isFinite(raw.confidence)
  ) {
    const probabilities: Record<string, number> = {};
    for (const [key, value] of Object.entries(raw.probabilities)) {
      if (typeof value === "number" && Number.isFinite(value)) probabilities[key] = value;
    }
    return { type: "choice", choice: raw.choice, probabilities, confidence: raw.confidence };
  }
  if (
    raw.type === "score" &&
    typeof raw.score === "number" &&
    Number.isFinite(raw.score) &&
    isRecord(raw.legend) &&
    isRecord(raw.probabilities) &&
    typeof raw.confidence === "number" &&
    Number.isFinite(raw.confidence)
  ) {
    const probabilities: Record<string, number> = {};
    for (const [key, value] of Object.entries(raw.probabilities)) {
      if (typeof value === "number" && Number.isFinite(value)) probabilities[key] = value;
    }
    return {
      type: "score",
      score: raw.score,
      legend: raw.legend as Record<string, DecisionJsonValue>,
      probabilities,
      confidence: raw.confidence,
    };
  }
  return null;
}

function parseAnswersRecord(raw: unknown): Record<string, DecisionAnswer> {
  if (!isRecord(raw)) throw new Error("Decision response missing answers object.");
  const answers: Record<string, DecisionAnswer> = {};
  for (const [id, value] of Object.entries(raw)) {
    const parsed = normalizeAnswer(value);
    if (parsed !== null) answers[id] = parsed;
  }
  return answers;
}

function parseUsage(raw: unknown): { readonly inputTokens: number; readonly outputTokens: number } {
  if (!isRecord(raw)) return { inputTokens: 0, outputTokens: 0 };
  const inputRaw = raw.input_tokens ?? raw.inputTokens ?? raw.prompt_tokens ?? 0;
  const outputRaw = raw.output_tokens ?? raw.outputTokens ?? raw.completion_tokens ?? 0;
  return {
    inputTokens: typeof inputRaw === "number" && Number.isFinite(inputRaw) ? Math.max(0, Math.round(inputRaw)) : 0,
    outputTokens: typeof outputRaw === "number" && Number.isFinite(outputRaw) ? Math.max(0, Math.round(outputRaw)) : 0,
  };
}

function composeAbortSignal(timeoutMs: number, external?: AbortSignal): AbortSignal {
  const timeoutSignal = AbortSignal.timeout(timeoutMs);
  return external === undefined ? timeoutSignal : AbortSignal.any([timeoutSignal, external]);
}

export interface CloudflareClefConfig {
  readonly accountId: string;
  readonly apiToken: string;
  readonly model?: ClefModelSelector;
  readonly baseUrl?: string;
  readonly timeoutMs?: number;
  readonly fetchImpl?: typeof fetch;
}

export function createCloudflareClefClient(config: CloudflareClefConfig): DecisionModelClient {
  const defaultModel: ClefModelSelector = config.model ?? "clef-2";
  const fetchFn = config.fetchImpl ?? fetch;
  const defaultTimeoutMs = clampTimeoutMs(config.timeoutMs, DEFAULT_DECISION_TIMEOUT_MS);

  return {
    provider: "cloudflare-workers-ai",
    model: defaultModel,
    async decide(params: DecisionParams): Promise<DecisionResult> {
      const selected = (params.model === "clef-2" || params.model === "clef-flash" || params.model === "clef-omni")
        ? params.model
        : defaultModel;
      validateDecisionParams(params, { maxImages: CLEF_IMAGE_LIMITS[selected] });

      const base = (config.baseUrl ?? `https://api.cloudflare.com/client/v4/accounts/${encodeURIComponent(config.accountId)}/ai/run`).replace(/\/+$/, "");
      const url = `${base}/@cf/cloudflare/${selected}`;
      const images = (params.images ?? []).map((image) => ({
        content_type: image.mediaType,
        base64: encodeImageBase64(image.data),
      }));
      const payload: Record<string, unknown> = {
        model: selected,
        state: params.state,
        questions: params.questions,
        ...(images.length > 0 ? { images } : {}),
      };

      const started = performance.now();
      const signal = composeAbortSignal(clampTimeoutMs(params.timeoutMs, defaultTimeoutMs), params.signal);
      const response = await fetchFn(url, {
        method: "POST",
        headers: {
          authorization: `Bearer ${config.apiToken}`,
          "content-type": "application/json",
        },
        body: JSON.stringify(payload),
        signal,
      });
      if (!response.ok) {
        throw new Error(`Cloudflare Clef HTTP ${response.status}`);
      }
      const json = await response.json();
      if (!isRecord(json)) throw new Error("Cloudflare Clef returned non-object JSON.");
      if (json.success === false) {
        throw new Error("Cloudflare Clef returned success=false.");
      }
      const envelope = isRecord(json.result) ? json.result : json;
      return {
        provider: "cloudflare-workers-ai",
        model: typeof envelope.model === "string" ? envelope.model : selected,
        answers: parseAnswersRecord(envelope.answers),
        usage: parseUsage(envelope.usage),
        latencyMs: Math.round((performance.now() - started) * 100) / 100,
      };
    },
  };
}

export interface TypeSafeJevConfig {
  readonly apiKey: string;
  readonly model?: string;
  readonly baseUrl?: string;
  readonly allowBetaImages?: boolean;
  readonly timeoutMs?: number;
  readonly fetchImpl?: typeof fetch;
}

export function createTypeSafeJevClient(config: TypeSafeJevConfig): DecisionModelClient {
  const defaultModel = config.model ?? "jev-latest";
  const fetchFn = config.fetchImpl ?? fetch;
  const defaultTimeoutMs = clampTimeoutMs(config.timeoutMs, DEFAULT_DECISION_TIMEOUT_MS);
  const allowBetaImages = config.allowBetaImages === true;

  return {
    provider: "typesafe-ai",
    model: defaultModel,
    async decide(params: DecisionParams): Promise<DecisionResult> {
      const images = params.images ?? [];
      if (images.length > 0 && !allowBetaImages) {
        throw new Error("TypeSafe Jev image inputs require allowBetaImages=true.");
      }
      validateDecisionParams(params, { maxImages: allowBetaImages ? 8 : 0, rejectWebp: true });

      const base = (config.baseUrl ?? "https://api.typesafe.ai").replace(/\/+$/, "");
      const url = `${base}/v1/systemone`;
      const selected = params.model ?? defaultModel;
      const assets: Record<string, string> = {};
      const imageRefs: string[] = [];
      for (let i = 0; i < images.length; i += 1) {
        const image = images[i];
        const refId = image.refId ?? `img_${i + 1}`;
        assets[refId] = `data:${image.mediaType};base64,${encodeImageBase64(image.data)}`;
        imageRefs.push(refId);
      }
      const state: DecisionJsonValue = imageRefs.length === 0
        ? params.state
        : isRecord(params.state)
          ? { ...(params.state as Record<string, DecisionJsonValue>), imageAssetRefs: imageRefs }
          : { state: params.state, imageAssetRefs: imageRefs };

      const payload: Record<string, unknown> = {
        model: selected,
        state,
        questions: params.questions,
        ...(imageRefs.length > 0 ? { assets } : {}),
      };

      const headers: Record<string, string> = {
        authorization: `Bearer ${config.apiKey}`,
        "content-type": "application/json",
        ...(imageRefs.length > 0 ? { "TypeSafe-Danger-Zone-Images": "true" } : {}),
      };

      const started = performance.now();
      const signal = composeAbortSignal(clampTimeoutMs(params.timeoutMs, defaultTimeoutMs), params.signal);
      const response = await fetchFn(url, {
        method: "POST",
        headers,
        body: JSON.stringify(payload),
        signal,
      });
      if (!response.ok) {
        throw new Error(`TypeSafe Jev HTTP ${response.status}`);
      }
      const json = await response.json();
      if (!isRecord(json)) throw new Error("TypeSafe Jev returned non-object JSON.");
      return {
        provider: "typesafe-ai",
        model: typeof json.model === "string" ? json.model : selected,
        answers: parseAnswersRecord(json.answers),
        usage: parseUsage(json.usage),
        latencyMs: Math.round((performance.now() - started) * 100) / 100,
      };
    },
  };
}

export const DECISION_MODEL_SECRET_ENV_KEYS = [
  "CLOUDFLARE_ACCOUNT_ID",
  "CLOUDFLARE_API_TOKEN",
  "CLOUDFLARE_AUTH_TOKEN",
  "TYPESAFE_API_KEY",
  "JEV_API_KEY",
] as const;

export const DECISION_MODEL_CONFIG_ENV_KEYS = [
  "ALPHA_DECISION_PROVIDER",
  "ALPHA_DECISION_MODEL",
  "CLOUDFLARE_CLEF_MODEL",
  "DECISION_MODEL_TIMEOUT_MS",
  "ALPHA_DECISION_TIMEOUT_MS",
  "CLOUDFLARE_AI_GATEWAY_URL",
  "CLOUDFLARE_API_BASE_URL",
  "CLOUDFLARE_AI_BASE_URL",
  "TYPESAFE_API_BASE_URL",
  "TYPESAFE_BASE_URL",
  "TYPESAFE_JEV_MODEL",
  "TYPESAFE_ALLOW_BETA_IMAGES",
] as const;

export const DECISION_MODEL_ENV_KEYS = [
  ...DECISION_MODEL_CONFIG_ENV_KEYS,
  ...DECISION_MODEL_SECRET_ENV_KEYS,
] as const;

export function pickDecisionModelEnv(
  environment: Readonly<Record<string, string | undefined>> = process.env,
): Record<string, string> {
  const picked: Record<string, string> = {};
  for (const key of DECISION_MODEL_ENV_KEYS) {
    const value = environment[key];
    if (typeof value === "string" && value.trim().length > 0) {
      picked[key] = value;
    }
  }
  return picked;
}

export function formatDecisionModelStatus(client: DecisionModelClient | undefined): string {
  if (client === undefined) return "decisionModel: disabled";
  const providerLabel = client.provider === "cloudflare-workers-ai"
    ? "cloudflare"
    : client.provider === "typesafe-ai"
      ? "typesafe"
      : client.provider;
  return `decisionModel: enabled(${providerLabel}/${client.model})`;
}

export type ResolvedDecisionConfig =
  | { readonly kind: "cloudflare-clef"; readonly config: CloudflareClefConfig }
  | { readonly kind: "typesafe-jev"; readonly config: TypeSafeJevConfig };

export function resolveDecisionModelConfig(
  environment: Readonly<Record<string, string | undefined>> = process.env,
): ResolvedDecisionConfig | undefined {
  const requested = (environment.ALPHA_DECISION_PROVIDER ?? "").trim().toLowerCase();
  if (requested === "off" || requested === "disabled" || requested === "none") return undefined;

  const rawTimeout = (environment.DECISION_MODEL_TIMEOUT_MS ?? environment.ALPHA_DECISION_TIMEOUT_MS ?? "").trim();
  const timeoutParsed = rawTimeout.length > 0 ? Number(rawTimeout) : Number.NaN;
  const timeoutMs = Number.isFinite(timeoutParsed) && timeoutParsed > 0 ? timeoutParsed : DEFAULT_DECISION_TIMEOUT_MS;

  const cfAccount = (environment.CLOUDFLARE_ACCOUNT_ID ?? "").trim();
  const cfToken = (environment.CLOUDFLARE_API_TOKEN ?? environment.CLOUDFLARE_AUTH_TOKEN ?? "").trim();
  const cfBaseUrl = (
    environment.CLOUDFLARE_AI_GATEWAY_URL
    ?? environment.CLOUDFLARE_API_BASE_URL
    ?? environment.CLOUDFLARE_AI_BASE_URL
    ?? ""
  ).trim() || undefined;

  const jevKey = (environment.TYPESAFE_API_KEY ?? environment.JEV_API_KEY ?? "").trim();
  const jevBaseUrl = (environment.TYPESAFE_API_BASE_URL ?? environment.TYPESAFE_BASE_URL ?? "").trim() || undefined;
  const jevModel = (environment.TYPESAFE_JEV_MODEL ?? "").trim() || undefined;
  const allowBetaImages = (environment.TYPESAFE_ALLOW_BETA_IMAGES ?? "").trim().toLowerCase() === "true";

  if (requested === "jev" || requested === "typesafe" || requested === "typesafe-ai") {
    if (!jevKey) return undefined;
    return {
      kind: "typesafe-jev",
      config: { apiKey: jevKey, model: jevModel, baseUrl: jevBaseUrl, allowBetaImages, timeoutMs },
    };
  }

  const explicitModel = (environment.ALPHA_DECISION_MODEL ?? environment.CLOUDFLARE_CLEF_MODEL ?? "").trim().toLowerCase();
  const clefModelFromEnv: ClefModelSelector =
    explicitModel === "clef-flash" || explicitModel === "clef-omni" ? explicitModel : "clef-2";

  if (requested === "clef-2" || requested === "clef-flash" || requested === "clef-omni" || requested === "clef" || requested === "cloudflare") {
    if (!cfAccount || !cfToken) return undefined;
    const model: ClefModelSelector = (requested === "clef-flash" || requested === "clef-omni") ? requested : clefModelFromEnv;
    return {
      kind: "cloudflare-clef",
      config: { accountId: cfAccount, apiToken: cfToken, model, baseUrl: cfBaseUrl, timeoutMs },
    };
  }

  if (cfAccount && cfToken) {
    return {
      kind: "cloudflare-clef",
      config: { accountId: cfAccount, apiToken: cfToken, model: clefModelFromEnv, baseUrl: cfBaseUrl, timeoutMs },
    };
  }

  if (jevKey) {
    return {
      kind: "typesafe-jev",
      config: { apiKey: jevKey, model: jevModel, baseUrl: jevBaseUrl, allowBetaImages, timeoutMs },
    };
  }

  return undefined;
}

export function createDecisionModelFromEnv(
  environment: Readonly<Record<string, string | undefined>> = process.env,
  fetchImpl?: typeof fetch,
): DecisionModelClient | undefined {
  const resolved = resolveDecisionModelConfig(environment);
  if (resolved === undefined) return undefined;
  if (resolved.kind === "cloudflare-clef") {
    return createCloudflareClefClient({ ...resolved.config, fetchImpl });
  }
  return createTypeSafeJevClient({ ...resolved.config, fetchImpl });
}

interface RegisterableDecisionRuntime {
  registerModel?: (
    modelType: string,
    handler: (runtime: unknown, params: unknown) => Promise<unknown>,
    provider: string,
    priority?: number,
    metadata?: Record<string, unknown>,
  ) => void;
  logger?: {
    info?: (message: string) => void;
  };
}

/**
 * Register Alpha's advisory Clef 2 / Jev DECISION model handler on `runtime` when configured.
 * Strictly advisory: never registers under TEXT_LARGE/TEXT_SMALL and never bypasses PII/SecretSwap or Ask First.
 */
export function registerAlphaDecisionModels(
  runtime: unknown,
  options: {
    readonly environment?: Readonly<Record<string, string | undefined>>;
    readonly client?: DecisionModelClient;
    readonly priority?: number;
    readonly log?: (message: string) => void;
  } = {},
): boolean {
  const target = runtime as RegisterableDecisionRuntime | undefined;
  const emitStatus = (line: string): void => {
    if (typeof options.log === "function") {
      options.log(line);
      return;
    }
    if (typeof target?.logger?.info === "function") {
      target.logger.info(line);
    }
  };
  if (typeof target?.registerModel !== "function") return false;
  const client = options.client ?? createDecisionModelFromEnv(options.environment ?? {});
  if (client === undefined) {
    emitStatus(formatDecisionModelStatus(undefined));
    return false;
  }

  const priority = options.priority ?? 10;
  target.registerModel(
    DECISION_MODEL_TYPE,
    async (_agent: unknown, rawParams: unknown) => {
      if (
        !isRecord(rawParams) ||
        !("state" in rawParams) ||
        rawParams.state === undefined ||
        !isRecord(rawParams.questions)
      ) {
        throw new Error("DECISION model requires { state, questions } parameters.");
      }
      return await client.decide(rawParams as unknown as DecisionParams);
    },
    client.provider,
    priority,
    {
      decision: true,
      advisory: true,
      displayModel: client.model,
      provider: client.provider,
    },
  );
  emitStatus(formatDecisionModelStatus(client));
  return true;
}
