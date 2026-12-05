// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { randomUUID } from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import type { AlphaLocalLlmController, LocalAiMode } from "./local-llm.ts";
import {
  type AgentAction, type AgentProvider, type AgentRoute, type AgentRuntimeLike,
  asRecord, readBoolean, readNumber, readString,
} from "./types.ts";

/** Action name exposed to the model for reading today's non-sensitive notification digest. */
export const NOTIFICATIONS_DIGEST_ACTION_NAME = "NOTIFICATIONS_DIGEST";

/** Maximum character length permitted for any notification summary line. */
export const MAX_NOTIFICATION_SUMMARY_CHARS = 140;

/** Minimum available device RAM in MiB required before running local Gemma 4 E2B summarization (8 GB Pixel guardrail). */
export const MIN_LOCAL_NOTIFICATION_RAM_MB = 1024;

/** Maximum non-sensitive digest entries retained in the resident ring buffer. */
export const MAX_DIGEST_ENTRIES = 50;

/** Default inference timeout budget in milliseconds before deterministic offline fallback. */
export const DEFAULT_SUMMARY_TIMEOUT_MS = 1_200;

/** Routing mode controlling how notification intelligence selects between local Gemma, Eliza Cloud, and offline fallback. */
export type NotificationRouterMode = "hybrid" | "local-only" | "cloud" | "offline";

/** Android 17 notification bundle names aligned with {@code Adjustment.KEY_TYPE}. */
export type NotificationBundle = "other" | "promotions" | "news" | "social" | "recs";

/** Fail-closed privacy sensitivity classification applied before any local or cloud inference runs. */
export type NotificationSensitivity =
  | "clear"
  | "otp_code"
  | "credential"
  | "financial"
  | "lockscreen_private"
  | "opted_out"
  | "disabled";

/** Source that produced a notification summary decision. */
export type NotificationSummarySource = "redacted" | "local" | "cloud" | "deterministic";

/** Owner-configurable notification intelligence policy persisted on-device. */
export interface NotificationPolicySnapshot {
  readonly summarizationEnabled: boolean;
  readonly cloudFallbackEnabled: boolean;
  readonly routerMode: NotificationRouterMode;
  readonly optedOutPackages: readonly string[];
}

/** Incoming notification batch sent from Alpha's native Android NAS bridge. */
export interface NotificationSummarizeInput {
  readonly packageName: string;
  readonly threadKey?: string;
  readonly title?: string;
  readonly text?: string;
  readonly bigText?: string;
  readonly messages?: readonly string[];
  readonly category?: string;
  readonly visibility?: "public" | "private" | "secret";
  readonly deviceLocked?: boolean;
  readonly userUnlocked?: boolean;
  readonly isConversation?: boolean;
  readonly fallbackBundle?: NotificationBundle;
  readonly fallbackBundleType?: number;
  readonly timeoutMs?: number;
}

/** Structured decision returned by {@code POST /api/alpha/notifications/summarize}. */
export interface NotificationSummaryDecision {
  readonly redacted: boolean;
  readonly sensitivity: NotificationSensitivity;
  readonly bundle: NotificationBundle;
  readonly bundleType: number;
  readonly summary: string;
  readonly source: NotificationSummarySource;
  readonly latencyMs: number;
}

/** Non-sensitive digest entry retained in the bounded ring buffer for today's recap. */
export interface NotificationDigestEntry {
  readonly id: string;
  readonly packageName: string;
  readonly title: string;
  readonly bundle: NotificationBundle;
  readonly summary: string;
  readonly source: Exclude<NotificationSummarySource, "redacted">;
  readonly createdAtMs: number;
}

/** Live health and routing snapshot returned by {@code GET /api/alpha/notifications/status}. */
export interface NotificationIntelligenceStatus {
  readonly policy: NotificationPolicySnapshot;
  readonly llmMode: LocalAiMode;
  readonly localInstalled: boolean;
  readonly localReady: boolean;
  readonly freeRamMb: number;
  readonly minLocalRamMb: number;
  readonly cloudAvailable: boolean;
  readonly digestCount: number;
  readonly redactedCount: number;
  readonly sourceCounts: Readonly<Record<NotificationSummarySource, number>>;
}

/** Pluggable text inference adapter used for local Gemma or Eliza Cloud summarization. */
export type NotificationLlmRunner = (prompt: {
  readonly system: string;
  readonly user: string;
  readonly maxTokens: number;
  readonly signal: AbortSignal;
}) => Promise<string>;

const PACKAGE_PATTERN = /^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z][a-zA-Z0-9_]*)+$/;
const VALID_ROUTER_MODES = new Set<NotificationRouterMode>(["hybrid", "local-only", "cloud", "offline"]);
const VALID_BUNDLES = new Set<NotificationBundle>(["other", "promotions", "news", "social", "recs"]);

const BUNDLE_TO_ANDROID_TYPE: Readonly<Record<NotificationBundle, number>> = {
  other: 0,
  promotions: 1,
  news: 2,
  social: 3,
  recs: 4,
};

const ANDROID_TYPE_TO_BUNDLE: Readonly<Record<number, NotificationBundle>> = {
  0: "other",
  1: "promotions",
  2: "news",
  3: "social",
  4: "recs",
};

const CREDENTIAL_PACKAGE_TOKENS = [
  "1password", "onepassword", "bitwarden", "keepass", "proton.android.pass",
  "dashlane", "lastpass", "enpass", "nordpass", "roboform", "keychain",
  "authenticator", "authy", "duomobile", "yubico", "aegis", "2fas",
  "freeotp", "ente.auth", "permissioncontroller", "packageinstaller",
  "com.android.settings",
] as const;

const FINANCIAL_PACKAGE_TOKENS = [
  "wallet", "bank", "chase", "wellsfargo", "bofa", "bankofamerica",
  "citibank", "citi.mobile", "amex", "americanexpress", "capitalone",
  "paypal", "venmo", "cashapp", "squareup.cash", "coinbase", "robinhood",
  "schwab", "fidelity", "vanguard", "stripe", "wise", "transferwise",
  "revolut", "monzo", "chime", "zelle", "metamask", "phantom",
  "ai.alphacompute.wallet",
] as const;

const SOCIAL_PACKAGE_TOKENS = [
  "instagram", "twitter", "x.android", "tiktok", "reddit", "facebook.katana",
  "threads", "bsky", "bluesky", "mastodon", "linkedin", "snapchat", "pinterest",
] as const;

const NEWS_PACKAGE_TOKENS = [
  "nytimes", "wsj", "washingtonpost", "bbc.news", "reuters", "apnews",
  "bloomberg", "theguardian", "economist", "substack", "feedly", "flipboard",
  "apple.news", "news",
] as const;

const RECOMMENDATION_PACKAGE_TOKENS = [
  "youtube", "spotify", "netflix", "twitch", "hulu", "disneyplus",
  "max.android", "audible", "pocketcasts", "overcast", "medium",
] as const;

const OTP_DIGITS_PATTERN = /(?:^|[^0-9A-Za-z])(?:[A-Za-z]-)?\d{4,8}(?:$|[^0-9A-Za-z])|(?:^|[^0-9])\d{3}[-\s]\d{3}(?:$|[^0-9])/;
const OTP_CONTEXT_PATTERN = /\b(otp|2fa|mfa|totp|one[-\s]?time|passcode|verification\s+code|security\s+code|login\s+code|sign[-\s]?in\s+code|auth(?:entication)?\s+code|confirm(?:ation)?\s+code|do\s+not\s+share\s+this\s+code|enter\s+(?:this\s+)?code|verify\s+your\s+(?:account|login|identity))\b/i;
const CREDENTIAL_CONTENT_PATTERN = /\b(password\s+reset|reset\s+your\s+password|temporary\s+password|recovery\s+(?:code|phrase|key)|seed\s+phrase|private\s+key|passkey|magic\s+link|approve\s+(?:this\s+)?sign[-\s]?in|login\s+request|two[-\s]?factor|credential\s+manager)\b/i;
const FINANCIAL_CONTENT_PATTERN = /\b(wire\s+transfer|direct\s+deposit|bank\s+account|routing\s+number|account\s+balance|card\s+ending\s+in|credit\s+card|debit\s+card|cvv|pin\s+number|ssn|social\s+security|fraud\s+alert|suspicious\s+charge|payment\s+(?:sent|received|declined|authorized)|withdrawal|ach\s+transfer|transaction\s+alert|charge\s+of\s+\$?\d)\b/i;
const PROMO_PATTERN = /\b(\d{1,2}%\s*off|promo\s+code|coupon|flash\s+sale|limited[-\s]?time\s+offer|free\s+shipping|clearance|special\s+offer|save\s+\$\d|deal\s+of\s+the\s+day|shop\s+now|subscribe\s+and\s+save|exclusive\s+discount)\b/i;
const NEWS_PATTERN = /\b(breaking\s+news|developing\s+story|top\s+stories|morning\s+briefing|evening\s+briefing|headline|live\s+updates|editorial|newsletter)\b/i;
const SOCIAL_PATTERN = /\b(liked\s+your|commented\s+on|replied\s+to\s+your\s+post|started\s+following|followed\s+you|mentioned\s+you|reposted|retweeted|tagged\s+you|reacted\s+to\s+your)\b/i;
const RECOMMENDATION_PATTERN = /\b(recommended\s+for\s+you|trending\s+now|new\s+episode|watch\s+now|listen\s+now|just\s+uploaded|picked\s+for\s+you|because\s+you\s+watched|top\s+picks)\b/i;
const SLOP_PREFIX_PATTERN = /^(?:(?:ai\s+)?summary|tl;?dr|here(?:'s|\s+is)\s+(?:a\s+)?summary|sure,?\s+here(?:'s|\s+is)[^:]*|certainly[,!]?)\s*[:\-\u2013\u2014]?\s*/i;

const SUMMARY_SYSTEM_PROMPT = [
  "Summarize Android notifications in one factual line of at most 140 characters.",
  "Return strict JSON only: {\"summary\":\"...\",\"bundle\":\"other|promotions|news|social|recs\"}.",
  "Keep conversations as \"other\". No preamble, no markdown, no advice, no follow-up questions.",
].join(" ");

interface RuntimeWithUseModel {
  readonly useModel?: (modelType: string, params: Record<string, unknown>) => Promise<unknown>;
}

function collapseWhitespace(raw: string): string {
  let filtered = "";
  for (let i = 0; i < raw.length; i += 1) {
    const code = raw.charCodeAt(i);
    if (code === 10 || code === 13 || code === 9) {
      filtered += " ";
    } else if (code >= 32 && code !== 127) {
      filtered += raw[i] ?? "";
    }
  }
  return filtered.replace(/\s+/g, " ").trim();
}

function normalizeBundle(raw: unknown, fallback: NotificationBundle = "other"): NotificationBundle {
  if (typeof raw === "number" && Number.isInteger(raw)) {
    return ANDROID_TYPE_TO_BUNDLE[raw] ?? fallback;
  }
  if (typeof raw !== "string") return fallback;
  const lower = raw.trim().toLowerCase();
  if (lower === "promo" || lower === "promotion" || lower === "promotions") return "promotions";
  if (lower === "news") return "news";
  if (lower === "social" || lower === "social_media") return "social";
  if (lower === "recs" || lower === "recommendation" || lower === "recommendations" || lower === "content_recommendation") return "recs";
  if (lower === "other" || lower === "conversations" || lower === "conversation") return "other";
  return fallback;
}

function isRouterMode(value: unknown): value is NotificationRouterMode {
  return typeof value === "string" && VALID_ROUTER_MODES.has(value as NotificationRouterMode);
}

/** Sanitizes a model or deterministic summary into a single concise line bounded to 140 chars. */
export function sanitizeNotificationSummary(raw: string): string {
  let clean = collapseWhitespace(raw).replace(SLOP_PREFIX_PATTERN, "").trim();
  if (clean.length > MAX_NOTIFICATION_SUMMARY_CHARS) {
    let cut = MAX_NOTIFICATION_SUMMARY_CHARS - 1;
    const lastSpace = clean.lastIndexOf(" ", cut);
    if (lastSpace > Math.floor(MAX_NOTIFICATION_SUMMARY_CHARS / 2)) {
      cut = lastSpace;
    }
    clean = `${clean.slice(0, cut).trim()}\u2026`;
  }
  return clean;
}

/** Classifies notification sensitivity fail-closed before any local or cloud inference runs. */
export function classifyNotificationSensitivity(
  input: NotificationSummarizeInput,
  optedOutPackages: ReadonlySet<string> = new Set(),
  summarizationEnabled = true,
): NotificationSensitivity {
  const pkg = input.packageName.trim();
  if (pkg === "" || input.userUnlocked === false) return "lockscreen_private";
  if (input.visibility === "secret") return "lockscreen_private";
  if (input.deviceLocked === true && input.visibility === "private") return "lockscreen_private";
  if (!summarizationEnabled) return "disabled";
  if (optedOutPackages.has(pkg)) return "opted_out";

  const lowerPkg = pkg.toLowerCase();
  if (CREDENTIAL_PACKAGE_TOKENS.some((token) => lowerPkg.includes(token))) return "credential";
  if (FINANCIAL_PACKAGE_TOKENS.some((token) => lowerPkg.includes(token))) return "financial";

  const combined = [
    input.title ?? "",
    input.text ?? "",
    input.bigText ?? "",
    ...(input.messages ?? []),
  ].join(" ").trim();
  if (combined === "") return "clear";
  if (OTP_CONTEXT_PATTERN.test(combined) && OTP_DIGITS_PATTERN.test(combined)) return "otp_code";
  if (CREDENTIAL_CONTENT_PATTERN.test(combined)) return "credential";
  if (FINANCIAL_CONTENT_PATTERN.test(combined)) return "financial";
  return "clear";
}

/** Classifies a non-sensitive notification into its Android 17 {@code Adjustment.KEY_TYPE} bundle. */
export function classifyNotificationBundle(input: NotificationSummarizeInput): NotificationBundle {
  if (input.isConversation === true || input.category === "msg") return "other";
  const lowerPkg = input.packageName.trim().toLowerCase();
  const combined = collapseWhitespace([
    input.title ?? "",
    input.text ?? "",
    input.bigText ?? "",
    ...(input.messages ?? []),
  ].join(" "));
  if (input.category === "promo" || PROMO_PATTERN.test(combined)) return "promotions";
  if (
    input.category === "recommendation"
    || RECOMMENDATION_PACKAGE_TOKENS.some((token) => lowerPkg.includes(token))
    || RECOMMENDATION_PATTERN.test(combined)
  ) {
    return "recs";
  }
  if (NEWS_PACKAGE_TOKENS.some((token) => lowerPkg.includes(token)) || NEWS_PATTERN.test(combined)) {
    return "news";
  }
  if (
    input.category === "social"
    || SOCIAL_PACKAGE_TOKENS.some((token) => lowerPkg.includes(token))
    || SOCIAL_PATTERN.test(combined)
  ) {
    return "social";
  }
  if (input.fallbackBundle !== undefined) return normalizeBundle(input.fallbackBundle, "other");
  if (input.fallbackBundleType !== undefined) return normalizeBundle(input.fallbackBundleType, "other");
  return "other";
}

function cleanMessageLines(messages: readonly string[] | undefined): readonly string[] {
  if (messages === undefined || messages.length === 0) return [];
  const cleaned: string[] = [];
  for (const line of messages) {
    const collapsed = collapseWhitespace(line);
    if (collapsed !== "") cleaned.push(collapsed);
  }
  return cleaned;
}

/** Builds a clean single-line deterministic offline summary with zero LLM dependency. */
export function buildDeterministicNotificationSummary(input: NotificationSummarizeInput): string {
  const title = collapseWhitespace(input.title ?? "");
  const lines = cleanMessageLines(input.messages);
  if (lines.length === 0) {
    const body = collapseWhitespace(input.bigText ?? input.text ?? "");
    if (body === "") return sanitizeNotificationSummary(title);
    if (title === "" || body.startsWith(title)) return sanitizeNotificationSummary(body);
    return sanitizeNotificationSummary(`${title}: ${body}`);
  }
  if (lines.length === 1) {
    return sanitizeNotificationSummary(lines[0] ?? "");
  }
  const latest = lines[lines.length - 1] ?? "";
  const stripped = title !== "" && latest.startsWith(`${title}: `)
    ? latest.slice(title.length + 2)
    : latest;
  const prefix = title === "" ? `${lines.length} updates: ` : `${title} (${lines.length}): `;
  return sanitizeNotificationSummary(`${prefix}${stripped}`);
}

function parseModelJsonReply(rawText: string, fallbackBundle: NotificationBundle): {
  readonly summary: string;
  readonly bundle: NotificationBundle;
} | undefined {
  const trimmed = rawText.trim();
  if (trimmed === "") return undefined;
  const start = trimmed.indexOf("{");
  const end = trimmed.lastIndexOf("}");
  if (start >= 0 && end > start) {
    try {
      const parsed = asRecord(JSON.parse(trimmed.slice(start, end + 1)) as unknown);
      const summary = readString(parsed, "summary");
      if (summary !== undefined) {
        return {
          summary: sanitizeNotificationSummary(summary),
          bundle: normalizeBundle(parsed.bundle ?? parsed.bundleType, fallbackBundle),
        };
      }
    } catch {
      return { summary: sanitizeNotificationSummary(trimmed), bundle: fallbackBundle };
    }
  }
  return { summary: sanitizeNotificationSummary(trimmed), bundle: fallbackBundle };
}

function defaultFreeRamMb(): number {
  return Math.floor(os.freemem() / (1024 * 1024));
}

/**
 * Coordinates fail-closed Android 17 notification summarization, hybrid local-first / cloud-fallback /
 * deterministic routing, persisted policy controls, and a bounded daily digest ring buffer.
 */
export class AlphaNotificationSummaryCoordinator {
  private readonly stateFile: string | undefined;
  private readonly localLlm: AlphaLocalLlmController | undefined;
  private runtime: AgentRuntimeLike | undefined;
  private readonly freeRamMb: () => number;
  private readonly now: () => number;
  private readonly localRunner: NotificationLlmRunner | undefined;
  private readonly cloudRunner: NotificationLlmRunner | undefined;
  private summarizationEnabled = true;
  private cloudFallbackEnabled = true;
  private routerMode: NotificationRouterMode = "hybrid";
  private readonly optedOut = new Set<string>();
  private readonly digest: NotificationDigestEntry[] = [];
  private redactedCount = 0;
  private readonly sourceCounts: Record<NotificationSummarySource, number> = {
    redacted: 0,
    local: 0,
    cloud: 0,
    deterministic: 0,
  };

  constructor(options: {
    readonly stateDirectory?: string;
    readonly localLlm?: AlphaLocalLlmController;
    readonly runtime?: AgentRuntimeLike;
    readonly freeRamMb?: () => number;
    readonly now?: () => number;
    readonly localRunner?: NotificationLlmRunner;
    readonly cloudRunner?: NotificationLlmRunner;
  } = {}) {
    this.stateFile = options.stateDirectory === undefined
      ? undefined
      : path.join(options.stateDirectory, "alpha-notifications-policy.json");
    this.localLlm = options.localLlm;
    this.runtime = options.runtime;
    this.freeRamMb = options.freeRamMb ?? defaultFreeRamMb;
    this.now = options.now ?? (() => Date.now());
    this.localRunner = options.localRunner;
    this.cloudRunner = options.cloudRunner;
    this.loadPolicy();
  }

  /** Attaches the live agent runtime once plugin initialization finishes so cloud fallback can call TEXT_SMALL. */
  attachRuntime(runtime: AgentRuntimeLike | undefined): void {
    if (runtime !== undefined) {
      this.runtime = runtime;
    }
  }

  /** Returns the active owner notification policy snapshot. */
  getPolicy(): NotificationPolicySnapshot {
    return {
      summarizationEnabled: this.summarizationEnabled,
      cloudFallbackEnabled: this.cloudFallbackEnabled,
      routerMode: this.routerMode,
      optedOutPackages: [...this.optedOut].sort(),
    };
  }

  /** Updates policy fields atomically and persists them when a state directory is configured. */
  updatePolicy(patch: {
    readonly summarizationEnabled?: boolean;
    readonly cloudFallbackEnabled?: boolean;
    readonly routerMode?: NotificationRouterMode;
    readonly optedOutPackages?: readonly string[];
    readonly optOutPackage?: string;
    readonly optInPackage?: string;
  }): { readonly ok: true; readonly policy: NotificationPolicySnapshot } | { readonly ok: false; readonly error: string } {
    if (patch.routerMode !== undefined && !isRouterMode(patch.routerMode)) {
      return { ok: false, error: "INVALID_ROUTER_MODE" };
    }
    if (patch.optedOutPackages !== undefined) {
      for (const pkg of patch.optedOutPackages) {
        if (!PACKAGE_PATTERN.test(pkg.trim())) return { ok: false, error: "INVALID_PACKAGE_NAME" };
      }
    }
    if (patch.optOutPackage !== undefined && !PACKAGE_PATTERN.test(patch.optOutPackage.trim())) {
      return { ok: false, error: "INVALID_PACKAGE_NAME" };
    }
    if (patch.optInPackage !== undefined && !PACKAGE_PATTERN.test(patch.optInPackage.trim())) {
      return { ok: false, error: "INVALID_PACKAGE_NAME" };
    }

    if (patch.summarizationEnabled !== undefined) {
      this.summarizationEnabled = patch.summarizationEnabled;
    }
    if (patch.cloudFallbackEnabled !== undefined) {
      this.cloudFallbackEnabled = patch.cloudFallbackEnabled;
    }
    if (patch.routerMode !== undefined) {
      this.routerMode = patch.routerMode;
    }
    if (patch.optedOutPackages !== undefined) {
      this.optedOut.clear();
      for (const pkg of patch.optedOutPackages) this.optedOut.add(pkg.trim());
    }
    if (patch.optOutPackage !== undefined) {
      this.optedOut.add(patch.optOutPackage.trim());
    }
    if (patch.optInPackage !== undefined) {
      this.optedOut.delete(patch.optInPackage.trim());
    }
    this.persistPolicy();
    return { ok: true, policy: this.getPolicy() };
  }

  /** Returns live hybrid router health, RAM guardrail status, and digest counters. */
  async status(): Promise<NotificationIntelligenceStatus> {
    const freeRam = Math.max(0, Math.floor(this.freeRamMb()));
    const llmStatus = this.localLlm === undefined ? undefined : await this.localLlm.status().catch(() => undefined);
    const llmMode: LocalAiMode = llmStatus?.llmMode ?? this.localLlm?.mode() ?? "cloud";
    const localInstalled = this.localRunner !== undefined
      || (this.localLlm !== undefined && this.localLlm.hasLocalTransport() && (llmStatus?.engineReady === true || llmStatus?.activeStatus === "ready"));
    const localReady = localInstalled
      && freeRam >= MIN_LOCAL_NOTIFICATION_RAM_MB
      && (this.localRunner !== undefined || llmMode === "local");
    const cloudAvailable = this.hasCloudRunner();
    return {
      policy: this.getPolicy(),
      llmMode,
      localInstalled,
      localReady,
      freeRamMb: freeRam,
      minLocalRamMb: MIN_LOCAL_NOTIFICATION_RAM_MB,
      cloudAvailable,
      digestCount: this.digest.length,
      redactedCount: this.redactedCount,
      sourceCounts: { ...this.sourceCounts },
    };
  }

  /** Lists non-sensitive digest entries captured within the requested rolling window. */
  listDigest(options: {
    readonly bundle?: NotificationBundle | "all";
    readonly limit?: number;
    readonly sinceHours?: number;
    readonly nowMs?: number;
  } = {}): readonly NotificationDigestEntry[] {
    const nowMs = options.nowMs ?? this.now();
    const hours = Math.max(1, Math.min(24, Math.floor(options.sinceHours ?? 24)));
    const cutoff = nowMs - hours * 3_600_000;
    const limit = Math.max(1, Math.min(MAX_DIGEST_ENTRIES, Math.floor(options.limit ?? 10)));
    return this.digest
      .filter((entry) => entry.createdAtMs >= cutoff
        && (options.bundle === undefined || options.bundle === "all" || entry.bundle === options.bundle))
      .slice(-limit)
      .reverse();
  }

  /**
   * Screens an incoming notification fail-closed and produces a concise single-line summary
   * via local Gemma 4 E2B -> Eliza Cloud fallback -> deterministic offline fallback.
   */
  async summarize(input: NotificationSummarizeInput): Promise<NotificationSummaryDecision> {
    const startedAt = this.now();
    const sensitivity = classifyNotificationSensitivity(input, this.optedOut, this.summarizationEnabled);
    if (sensitivity !== "clear") {
      this.redactedCount += 1;
      this.sourceCounts.redacted += 1;
      return {
        redacted: true,
        sensitivity,
        bundle: "other",
        bundleType: BUNDLE_TO_ANDROID_TYPE.other,
        summary: "",
        source: "redacted",
        latencyMs: Math.max(0, this.now() - startedAt),
      };
    }

    const fallbackBundle = classifyNotificationBundle(input);
    const fallbackSummary = buildDeterministicNotificationSummary(input);
    const timeoutMs = Math.max(50, Math.min(5_000, Math.floor(input.timeoutMs ?? DEFAULT_SUMMARY_TIMEOUT_MS)));
    const prompt = this.buildPrompt(input, fallbackBundle);

    const routeOrder = this.resolveRouteOrder();
    for (const candidate of routeOrder) {
      const generated = await this.runInferenceCandidate(candidate, prompt, timeoutMs, fallbackBundle);
      if (generated === undefined || generated.summary === "") continue;
      const postSensitivity = classifyNotificationSensitivity(
        { packageName: input.packageName, title: input.title, text: generated.summary },
        this.optedOut,
        true,
      );
      if (postSensitivity !== "clear") continue;
      return this.finishSummary(input, generated.bundle, generated.summary, candidate, startedAt);
    }

    return this.finishSummary(input, fallbackBundle, fallbackSummary, "deterministic", startedAt);
  }

  private resolveRouteOrder(): readonly ("local" | "cloud")[] {
    if (this.routerMode === "offline") return [];
    const freeRam = Math.max(0, Math.floor(this.freeRamMb()));
    const canLocal = freeRam >= MIN_LOCAL_NOTIFICATION_RAM_MB && this.hasLocalRunner();
    const llmMode = this.localLlm?.mode();
    const canCloud = this.cloudFallbackEnabled
      && this.routerMode !== "local-only"
      && this.hasCloudRunner();

    if (this.routerMode === "local-only") {
      return canLocal ? ["local"] : [];
    }
    if (this.routerMode === "cloud") {
      const order: ("local" | "cloud")[] = [];
      if (canCloud) order.push("cloud");
      if (canLocal) order.push("local");
      return order;
    }
    const order: ("local" | "cloud")[] = [];
    if (canLocal) order.push("local");
    if (canCloud && !(llmMode === "local" && this.localRunner === undefined && !this.cloudFallbackEnabled)) {
      order.push("cloud");
    }
    return order;
  }

  private hasLocalRunner(): boolean {
    if (this.localRunner !== undefined) return true;
    return this.localLlm !== undefined && this.localLlm.mode() === "local" && this.localLlm.hasLocalTransport();
  }

  private hasCloudRunner(): boolean {
    if (this.cloudRunner !== undefined) return true;
    const target = this.runtime as RuntimeWithUseModel | undefined;
    return typeof target?.useModel === "function" && this.localLlm?.mode() !== "local";
  }

  private buildPrompt(input: NotificationSummarizeInput, fallbackBundle: NotificationBundle): string {
    const title = collapseWhitespace(input.title ?? "");
    const lines = cleanMessageLines(input.messages);
    const body = lines.length > 0
      ? lines.slice(-6).join(" | ")
      : collapseWhitespace(input.bigText ?? input.text ?? "");
    return `App: ${input.packageName}\nTitle: ${title || "(none)"}\nHintBundle: ${fallbackBundle}\nMessages: ${body.slice(0, 1200)}`;
  }

  private async runInferenceCandidate(
    candidate: "local" | "cloud",
    userPrompt: string,
    timeoutMs: number,
    fallbackBundle: NotificationBundle,
  ): Promise<{ readonly summary: string; readonly bundle: NotificationBundle } | undefined> {
    const signal = AbortSignal.timeout(timeoutMs);
    const runner = candidate === "local" ? this.localRunner : this.cloudRunner;
    try {
      let rawText: string;
      if (runner !== undefined) {
        rawText = await runner({ system: SUMMARY_SYSTEM_PROMPT, user: userPrompt, maxTokens: 96, signal });
      } else if (candidate === "local") {
        if (this.localLlm === undefined) return undefined;
        const result = await this.localLlm.generate({
          system: SUMMARY_SYSTEM_PROMPT,
          prompt: userPrompt,
          maxTokens: 96,
          temperature: 0.1,
          signal,
        });
        rawText = typeof result === "string" ? result : result.text;
      } else {
        const target = this.runtime as RuntimeWithUseModel | undefined;
        if (typeof target?.useModel !== "function") return undefined;
        const response = await target.useModel("TEXT_SMALL", {
          system: SUMMARY_SYSTEM_PROMPT,
          prompt: userPrompt,
          maxTokens: 96,
          temperature: 0.1,
          signal,
        });
        rawText = typeof response === "string" ? response : "";
      }
      return parseModelJsonReply(rawText, fallbackBundle);
    } catch {
      return undefined;
    }
  }

  private finishSummary(
    input: NotificationSummarizeInput,
    bundle: NotificationBundle,
    rawSummary: string,
    source: Exclude<NotificationSummarySource, "redacted">,
    startedAt: number,
  ): NotificationSummaryDecision {
    const summary = sanitizeNotificationSummary(rawSummary);
    const resolvedBundle = input.isConversation === true ? "other" : bundle;
    this.sourceCounts[source] += 1;
    if (summary !== "") {
      this.digest.push({
        id: randomUUID(),
        packageName: input.packageName.trim(),
        title: collapseWhitespace(input.title ?? ""),
        bundle: resolvedBundle,
        summary,
        source,
        createdAtMs: this.now(),
      });
      while (this.digest.length > MAX_DIGEST_ENTRIES) {
        this.digest.shift();
      }
    }
    return {
      redacted: false,
      sensitivity: "clear",
      bundle: resolvedBundle,
      bundleType: BUNDLE_TO_ANDROID_TYPE[resolvedBundle],
      summary,
      source,
      latencyMs: Math.max(0, this.now() - startedAt),
    };
  }

  private loadPolicy(): void {
    if (this.stateFile === undefined || !fs.existsSync(this.stateFile)) return;
    try {
      const parsed = asRecord(JSON.parse(fs.readFileSync(this.stateFile, "utf8")) as unknown);
      if (typeof parsed.summarizationEnabled === "boolean") {
        this.summarizationEnabled = parsed.summarizationEnabled;
      }
      if (typeof parsed.cloudFallbackEnabled === "boolean") {
        this.cloudFallbackEnabled = parsed.cloudFallbackEnabled;
      }
      if (isRouterMode(parsed.routerMode)) {
        this.routerMode = parsed.routerMode;
      }
      if (Array.isArray(parsed.optedOutPackages)) {
        this.optedOut.clear();
        for (const item of parsed.optedOutPackages) {
          if (typeof item === "string" && PACKAGE_PATTERN.test(item.trim())) {
            this.optedOut.add(item.trim());
          }
        }
      }
    } catch {
      return;
    }
  }

  private persistPolicy(): void {
    const targetFile = this.stateFile;
    if (targetFile === undefined) return;
    try {
      const encoded = `${JSON.stringify(this.getPolicy(), null, 2)}\n`;
      const stagedPath = `${targetFile}.staged`;
      fs.mkdirSync(path.dirname(targetFile), { recursive: true, mode: 0o700 });
      fs.writeFileSync(stagedPath, encoded, { encoding: "utf8", mode: 0o600 });
      fs.renameSync(stagedPath, targetFile);
    } catch {
      return;
    }
  }
}

function parseSummarizeBody(raw: unknown): NotificationSummarizeInput | undefined {
  const rec = asRecord(raw);
  const packageName = readString(rec, "packageName");
  if (packageName === undefined || !PACKAGE_PATTERN.test(packageName)) return undefined;
  const rawVisibility = readString(rec, "visibility");
  const visibility = rawVisibility === "public" || rawVisibility === "private" || rawVisibility === "secret"
    ? rawVisibility
    : undefined;
  const messages = Array.isArray(rec.messages)
    ? rec.messages.filter((item): item is string => typeof item === "string").slice(0, 12)
    : undefined;
  const fallbackBundleRaw = readString(rec, "fallbackBundle");
  const fallbackBundle = fallbackBundleRaw !== undefined && VALID_BUNDLES.has(fallbackBundleRaw as NotificationBundle)
    ? (fallbackBundleRaw as NotificationBundle)
    : undefined;
  return {
    packageName,
    threadKey: readString(rec, "threadKey"),
    title: readString(rec, "title"),
    text: readString(rec, "text"),
    bigText: readString(rec, "bigText"),
    messages,
    category: readString(rec, "category"),
    visibility,
    deviceLocked: readBoolean(rec, "deviceLocked"),
    userUnlocked: readBoolean(rec, "userUnlocked"),
    isConversation: readBoolean(rec, "isConversation"),
    fallbackBundle,
    fallbackBundleType: readNumber(rec, "fallbackBundleType"),
    timeoutMs: readNumber(rec, "timeoutMs"),
  };
}

/** Compact resident agent provider exposing today's non-sensitive notification digest counts and latest lines. */
export function notificationsDigestProvider(
  coordinator: AlphaNotificationSummaryCoordinator,
  now: () => number = () => Date.now(),
): AgentProvider {
  return {
    name: "NOTIFICATIONS_DIGEST_CONTEXT",
    description: "Compact recap of today's non-sensitive notification summaries.",
    dynamic: true,
    get: () => {
      const items = coordinator.listDigest({ limit: 5, sinceHours: 24, nowMs: now() });
      if (items.length === 0) {
        return Promise.resolve({ text: "Notifications digest: no summarized alerts today." });
      }
      const lines = items.map((item) => `[${item.bundle}] ${item.summary}`);
      const text = `Notifications digest (${items.length} recent):\n${lines.join("\n")}`.slice(0, 900);
      return Promise.resolve({ text, values: { digestCount: items.length } });
    },
  };
}

/** Resident agent action for reading today's non-sensitive notification digest on demand. */
export function notificationsDigestAction(
  coordinator: AlphaNotificationSummaryCoordinator,
  now: () => number = () => Date.now(),
): AgentAction {
  return {
    name: NOTIFICATIONS_DIGEST_ACTION_NAME,
    description: "Read today's non-sensitive notification digest summaries filtered optionally by bundle.",
    similes: ["NOTIFICATION_DIGEST", "READ_NOTIFICATIONS_DIGEST"],
    parameters: [
      {
        name: "bundle",
        description: "Optional bundle filter: all, other, promotions, news, social, or recs.",
        required: false,
        schema: { type: "string", enum: ["all", "other", "promotions", "news", "social", "recs"] },
      },
      {
        name: "limit",
        description: "Maximum digest entries to return (1 to 20).",
        required: false,
        schema: { type: "number" },
      },
      {
        name: "sinceHours",
        description: "Lookback window in hours (1 to 24, default 24).",
        required: false,
        schema: { type: "number" },
      },
    ],
    validate: () => Promise.resolve(true),
    handler: (_runtime, _message, _state, options) => {
      const params = asRecord(asRecord(options).parameters);
      const bundleRaw = readString(params, "bundle");
      const bundle: NotificationBundle | "all" = bundleRaw === "all" || bundleRaw === undefined
        ? "all"
        : normalizeBundle(bundleRaw, "other");
      const limit = Math.max(1, Math.min(20, Math.floor(readNumber(params, "limit") ?? 10)));
      const sinceHours = Math.max(1, Math.min(24, Math.floor(readNumber(params, "sinceHours") ?? 24)));
      const entries = coordinator.listDigest({ bundle, limit, sinceHours, nowMs: now() });
      const text = entries.length === 0
        ? "No summarized notifications in this window."
        : entries.map((entry) => `[${entry.bundle}] ${entry.summary}`).join("\n");
      return Promise.resolve({
        success: true,
        text,
        data: { count: entries.length, bundle, entries },
      });
    },
  };
}

/** Local HTTP routes served by the resident agent for Android 17 notification intelligence. */
export function notificationSummaryRoutes(
  coordinator: AlphaNotificationSummaryCoordinator,
): readonly AgentRoute[] {
  return [
    {
      method: "POST",
      path: "/api/alpha/notifications/summarize",
      maxBodyBytes: 32_768,
      handler: async ({ body }) => {
        const parsed = parseSummarizeBody(body);
        if (parsed === undefined) {
          return { status: 400, body: { error: "INVALID_NOTIFICATION_PAYLOAD" } };
        }
        const decision = await coordinator.summarize(parsed);
        return { status: 200, body: decision };
      },
    },
    {
      method: "GET",
      path: "/api/alpha/notifications/policy",
      handler: () => Promise.resolve({ status: 200, body: coordinator.getPolicy() }),
    },
    {
      method: "POST",
      path: "/api/alpha/notifications/policy",
      maxBodyBytes: 8_192,
      handler: ({ body }) => {
        const rec = asRecord(body);
        const optedOutRaw = rec.optedOutPackages;
        if (optedOutRaw !== undefined && (!Array.isArray(optedOutRaw) || !optedOutRaw.every((v) => typeof v === "string"))) {
          return Promise.resolve({ status: 400, body: { error: "INVALID_OPTED_OUT_PACKAGES" } });
        }
        const routerModeRaw = rec.routerMode;
        if (routerModeRaw !== undefined && !isRouterMode(routerModeRaw)) {
          return Promise.resolve({ status: 400, body: { error: "INVALID_ROUTER_MODE" } });
        }
        const result = coordinator.updatePolicy({
          summarizationEnabled: readBoolean(rec, "summarizationEnabled"),
          cloudFallbackEnabled: readBoolean(rec, "cloudFallbackEnabled"),
          routerMode: routerModeRaw,
          optedOutPackages: optedOutRaw,
          optOutPackage: readString(rec, "optOutPackage"),
          optInPackage: readString(rec, "optInPackage"),
        });
        if (!result.ok) return Promise.resolve({ status: 400, body: { error: result.error } });
        return Promise.resolve({ status: 200, body: { ok: true, policy: result.policy } });
      },
    },
    {
      method: "GET",
      path: "/api/alpha/notifications/status",
      handler: async () => ({ status: 200, body: await coordinator.status() }),
    },
  ];
}
