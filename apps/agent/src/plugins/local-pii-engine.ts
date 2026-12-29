// spec/agent/index.md, "The agent swaps the owner's secrets and personal details out of what it sends the cloud"; spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
import { randomUUID } from "node:crypto";
import net from "node:net";
import path from "node:path";
import {
  Service,
  type IAgentRuntime,
  type KnownSecretRedactionResult,
  type KnownSecretRedactorService,
  type KnownSecretSpan,
  type ServiceClass,
} from "@elizaos/core";
import { Effect, Option, Schema } from "effect";
import { asRecord, readNumber, readString } from "./types.ts";

export const ALPHA_PASSWORDS_BRIDGE_URL_ENV = "ALPHA_PASSWORDS_BRIDGE_URL";
export const ALPHA_PASSWORDS_BRIDGE_TOKEN_ENV = "ALPHA_PASSWORDS_BRIDGE_TOKEN";
export const KNOWN_SECRET_REDACTOR_SERVICE_NAME = "known_secret_redactor";

const MAX_FRAME_BYTES = 4 * 1024 * 1024;
const PII_REQUEST_TIMEOUT_MS = 30_000;
const BRIDGE_TIMEOUT_MS = 2_000;
const BRIDGE_MAX_TEXTS = 256;
const BRIDGE_MAX_BYTES = 262_144;

interface InstalledModelLike {
  readonly model: { readonly name: string };
  readonly directory: string;
  readonly files: readonly string[];
}

interface PiiModelsLike {
  readonly router?: InstalledModelLike;
  readonly detector: InstalledModelLike;
}

interface PiiScanOptions extends PiiModelsLike {
  readonly routeThreshold?: number;
  readonly nerThreshold?: number;
  readonly mode?: "recall_first" | "argmax";
}

interface PiiScanRequestLike extends PiiScanOptions {
  readonly text: string;
}

interface PiiBatchScanRequestLike extends PiiScanOptions {
  readonly texts: readonly string[];
}

export interface PiiDetectedSpanLike {
  readonly kind: string;
  readonly value: string;
  readonly start: number;
  readonly end: number;
  readonly score: number;
}

export interface PiiScanResultLike {
  readonly routed: boolean;
  readonly routeScores?: readonly number[];
  readonly spans: readonly PiiDetectedSpanLike[];
}

export interface PiiBatchScanResultLike {
  readonly results: readonly PiiScanResultLike[];
}

export interface LocalInferenceEngineLike {
  load(model: InstalledModelLike): Effect.Effect<void, unknown>;
  unload(): Effect.Effect<void, never>;
  warmEmbedding(model: InstalledModelLike): Effect.Effect<void, unknown>;
  embed(model: InstalledModelLike, text: string): Effect.Effect<unknown, unknown>;
  warmPii(models: PiiModelsLike): Effect.Effect<void, unknown>;
  unloadPii(): Effect.Effect<void, never>;
  scanPii(request: PiiScanRequestLike): Effect.Effect<PiiScanResultLike, unknown>;
  scanPiiBatch?(request: PiiBatchScanRequestLike): Effect.Effect<PiiBatchScanResultLike, unknown>;
  speechReady(): Effect.Effect<{ readonly synthesis: boolean; readonly transcription: boolean }, never>;
  synthesize(text: string): Effect.Effect<unknown, unknown>;
  transcribe(audio: unknown): Effect.Effect<string, unknown>;
  scoreEndOfTurn(transcript: string): Effect.Effect<unknown, never>;
}

function engineUnavailable(capability: string, reason: string) {
  return { _tag: "EngineUnavailable" as const, capability, reason };
}

function engineFailed(capability: string, reason: string) {
  return { _tag: "EngineFailed" as const, capability, reason };
}

function resolveGgufPath(model: InstalledModelLike): string | undefined {
  const file = model.files.find((entry) => entry.endsWith(".gguf"));
  if (file === undefined) return undefined;
  return path.isAbsolute(file) ? file : path.join(model.directory, file);
}

function utf8ByteOffsetsToUtf16(text: string): Map<number, number> {
  const offsets = new Map<number, number>();
  let bytePos = 0;
  let utf16Pos = 0;
  offsets.set(0, 0);
  while (utf16Pos < text.length) {
    const code = text.codePointAt(utf16Pos) ?? 0;
    const utf16Width = code > 0xffff ? 2 : 1;
    const utf8Width = code <= 0x7f ? 1 : code <= 0x7ff ? 2 : code <= 0xffff ? 3 : 4;
    bytePos += utf8Width;
    utf16Pos += utf16Width;
    offsets.set(bytePos, utf16Pos);
  }
  return offsets;
}

function decodePiiResult(text: string, raw: Record<string, unknown>): PiiScanResultLike | undefined {
  if (raw.ok !== true || typeof raw.routed !== "boolean" || !Array.isArray(raw.spans)) return undefined;
  const routeScores = Array.isArray(raw.routeScores) && raw.routeScores.every((n) => typeof n === "number" && Number.isFinite(n))
    ? (raw.routeScores as readonly number[])
    : undefined;
  const spans: PiiDetectedSpanLike[] = [];
  if (raw.spans.length > 0) {
    const offsets = utf8ByteOffsetsToUtf16(text);
    for (const item of raw.spans) {
      const span = asRecord(item);
      const kind = readString(span, "kind");
      const value = typeof span.value === "string" ? span.value : undefined;
      const startByte = readNumber(span, "startByte");
      const endByte = readNumber(span, "endByte");
      const score = readNumber(span, "score");
      if (kind === undefined || value === undefined || startByte === undefined || endByte === undefined || score === undefined) continue;
      if (!Number.isSafeInteger(startByte) || !Number.isSafeInteger(endByte) || endByte <= startByte || !Number.isFinite(score)) continue;
      const start = offsets.get(startByte);
      const end = offsets.get(endByte);
      if (start === undefined || end === undefined || end <= start) continue;
      const slice = text.slice(start, end);
      if (slice !== value) continue;
      spans.push({ kind, value: slice, start, end, score });
    }
  }
  return {
    routed: raw.routed,
    ...(routeScores === undefined ? {} : { routeScores }),
    spans,
  };
}

class PersistentNdjsonUdsClient {
  private readonly socketPath: string;
  private socket: net.Socket | undefined;
  private buffer = "";
  private queue: Promise<void> = Promise.resolve();
  private waiter: {
    readonly id: string;
    readonly resolve: (frame: Record<string, unknown>) => void;
    readonly reject: (err: Error) => void;
  } | undefined;

  constructor(socketPath: string) {
    this.socketPath = socketPath;
  }

  private reset(err?: Error): void {
    const active = this.waiter;
    this.waiter = undefined;
    this.buffer = "";
    const conn = this.socket;
    this.socket = undefined;
    if (conn !== undefined) {
      conn.removeAllListeners();
      conn.destroy();
    }
    if (active !== undefined) {
      active.reject(err ?? new Error("Local PII socket closed"));
    }
  }

  private ensureSocket(): Promise<net.Socket> {
    if (this.socket !== undefined && !this.socket.destroyed && this.socket.writable) {
      return Promise.resolve(this.socket);
    }
    this.reset();
    return new Promise<net.Socket>((resolve, reject) => {
      const conn = net.createConnection(this.socketPath);
      let connected = false;
      conn.setEncoding("utf8");
      conn.on("connect", () => {
        connected = true;
        conn.unref();
        this.socket = conn;
        resolve(conn);
      });
      conn.on("data", (chunk: string) => {
        this.buffer += chunk;
        if (this.buffer.length > MAX_FRAME_BYTES) {
          this.reset(new Error("Local PII reply exceeded frame limit"));
          return;
        }
        const newline = this.buffer.indexOf("\n");
        if (newline < 0) return;
        const line = this.buffer.slice(0, newline).trim();
        this.buffer = this.buffer.slice(newline + 1);
        const current = this.waiter;
        this.waiter = undefined;
        if (current === undefined) return;
        try {
          const parsed = asRecord(JSON.parse(line) as unknown);
          if (parsed.id !== current.id) {
            this.reset(new Error("Unexpected local PII frame id"));
            current.reject(new Error("Unexpected local PII frame id"));
            return;
          }
          current.resolve(parsed);
        } catch (parseErr) {
          const failure = parseErr instanceof Error ? parseErr : new Error(String(parseErr));
          this.reset(failure);
          current.reject(failure);
        }
      });
      conn.on("error", (err) => {
        if (!connected) {
          conn.destroy();
          reject(err);
          return;
        }
        this.reset(err);
      });
      conn.on("close", () => {
        if (!connected) {
          reject(new Error("Local PII socket closed before connecting"));
          return;
        }
        this.reset(new Error("Local PII socket closed"));
      });
    });
  }

  exchange(frame: Record<string, unknown>, signal?: AbortSignal): Promise<Record<string, unknown>> {
    const run = async (): Promise<Record<string, unknown>> => {
      if (signal?.aborted) throw new Error("Local PII request aborted");
      const id = randomUUID();
      const payload = `${JSON.stringify({ ...frame, id })}\n`;
      const conn = await this.ensureSocket();
      return await new Promise<Record<string, unknown>>((resolve, reject) => {
        let done = false;
        const deadline = AbortSignal.timeout(PII_REQUEST_TIMEOUT_MS);
        const combined = signal === undefined ? deadline : AbortSignal.any([signal, deadline]);
        const finish = (cb: () => void) => {
          if (done) return;
          done = true;
          combined.removeEventListener("abort", onAbort);
          cb();
        };
        const onAbort = () => {
          finish(() => {
            this.reset(new Error(signal?.aborted ? "Local PII request aborted" : "Local PII request timed out"));
            reject(new Error(signal?.aborted ? "Local PII request aborted" : "Local PII request timed out"));
          });
        };
        combined.addEventListener("abort", onAbort, { once: true });
        this.waiter = {
          id,
          resolve: (reply) => finish(() => resolve(reply)),
          reject: (err) => finish(() => reject(err)),
        };
        conn.write(payload, (writeErr) => {
          if (writeErr != null) {
            finish(() => {
              this.reset(writeErr);
              reject(writeErr);
            });
          }
        });
      });
    };
    const next = this.queue.then(run, run);
    this.queue = next.then(() => undefined, () => undefined);
    return next;
  }

  close(): void {
    this.reset();
  }
}

export function localInferenceEngineFor(
  speechEngine: LocalInferenceEngineLike | undefined,
  localLlmSocket: string | undefined,
): LocalInferenceEngineLike | undefined {
  const socket = localLlmSocket?.trim();
  if (socket === undefined || socket === "") return speechEngine;
  const client = new PersistentNdjsonUdsClient(socket);

  const piiPaths = (models: PiiModelsLike) => {
    const detectorPath = resolveGgufPath(models.detector);
    if (detectorPath === undefined) return undefined;
    const routerPath = models.router === undefined ? undefined : resolveGgufPath(models.router);
    return { detectorPath, file: detectorPath, ...(routerPath === undefined ? {} : { routerPath, routerFile: routerPath }) };
  };

  const askPii = (frame: Record<string, unknown>) =>
    Effect.tryPromise({
      try: (signal) => client.exchange(frame, signal),
      catch: (cause) => engineUnavailable("pii", cause instanceof Error ? cause.message : "Local PII host unreachable"),
    }).pipe(
      Effect.flatMap((reply) => {
        if (reply.ok === true) return Effect.succeed(reply);
        const code = readString(reply, "code") ?? "PII_FAILED";
        const error = readString(reply, "error") ?? "Local PII operation failed";
        return Effect.fail(code === "UNAVAILABLE" ? engineUnavailable("pii", error) : engineFailed("pii", `${code}: ${error}`));
      }),
    );

  const scan = (
    request: PiiScanOptions,
    payload: { op: "scanPii"; text: string } | { op: "scanPiiBatch"; texts: readonly string[] },
  ) => {
    const paths = piiPaths(request);
    if (paths === undefined) return Effect.fail(engineUnavailable("pii", `${request.detector.model.name} has no GGUF file`));
    const recallFirst = request.mode !== "argmax";
    return askPii({
      ...payload,
      ...paths,
      ...(request.routeThreshold === undefined ? {} : { routeThreshold: request.routeThreshold }),
      ...(request.nerThreshold === undefined ? {} : { nerThreshold: request.nerThreshold }),
      mode: recallFirst ? "recall_first" : "argmax",
      recallFirst,
    });
  };

  return {
    load: (model) => speechEngine?.load(model) ?? Effect.fail(engineFailed("text", "Speech host unavailable")),
    unload: () => speechEngine?.unload() ?? Effect.void,
    warmEmbedding: (model) => speechEngine?.warmEmbedding(model) ?? Effect.fail(engineUnavailable("embedding", "Speech host unavailable")),
    embed: (model, text) => speechEngine?.embed(model, text) ?? Effect.fail(engineUnavailable("embedding", "Speech host unavailable")),
    warmPii: (models) => {
      const paths = piiPaths(models);
      if (paths === undefined) return Effect.fail(engineUnavailable("pii", `${models.detector.model.name} has no GGUF file`));
      return askPii({ op: "warmPii", ...paths }).pipe(Effect.asVoid);
    },
    unloadPii: () =>
      Effect.tryPromise({
        try: (signal) => client.exchange({ op: "unloadPii" }, signal),
        catch: () => undefined,
      }).pipe(
        Effect.catch(() => Effect.void),
        Effect.ensuring(Effect.sync(() => client.close())),
        Effect.asVoid,
      ),
    scanPii: (request) => {
      return scan(request, { op: "scanPii", text: request.text }).pipe(
        Effect.flatMap((reply) => {
          const decoded = decodePiiResult(request.text, reply);
          return decoded === undefined
            ? Effect.fail(engineFailed("pii", "Local PII host answered out of shape"))
            : Effect.succeed(decoded);
        }),
      );
    },
    scanPiiBatch: (request) => {
      if (request.texts.length === 0) return Effect.succeed({ results: [] });
      return scan(request, { op: "scanPiiBatch", texts: request.texts }).pipe(
        Effect.flatMap((reply) => {
          if (!Array.isArray(reply.results) || reply.results.length !== request.texts.length) {
            return Effect.fail(engineFailed("pii", "Local PII batch reply length mismatch"));
          }
          const decoded: PiiScanResultLike[] = [];
          for (let i = 0; i < request.texts.length; i++) {
            const one = decodePiiResult(request.texts[i] ?? "", asRecord(reply.results[i]));
            if (one === undefined) return Effect.fail(engineFailed("pii", "Local PII batch item out of shape"));
            decoded.push(one);
          }
          return Effect.succeed({ results: decoded });
        }),
      );
    },
    speechReady: () => speechEngine?.speechReady() ?? Effect.succeed({ synthesis: false, transcription: false }),
    synthesize: (text) => speechEngine?.synthesize(text) ?? Effect.fail(engineUnavailable("synthesis", "Speech host unavailable")),
    transcribe: (audio) => speechEngine?.transcribe(audio) ?? Effect.fail(engineUnavailable("transcription", "Speech host unavailable")),
    scoreEndOfTurn: (transcript) => speechEngine?.scoreEndOfTurn(transcript) ?? Effect.succeed({ available: false, reason: "Speech host unavailable" }),
  };
}

const secretMatch = Schema.Struct({
  start: Schema.Int.check(Schema.isGreaterThanOrEqualTo(0)),
  end: Schema.Int,
  kind: Schema.Trimmed.check(Schema.isNonEmpty()),
  key: Schema.Trimmed.check(Schema.isNonEmpty()),
});
export type KnownSecretMatch = typeof secretMatch.Type;

const decodeSecretBatch = Schema.decodeUnknownOption(Schema.Struct({
  ok: Schema.Literal(true),
  results: Schema.Array(Schema.Struct({
    ok: Schema.Literal(true),
    redacted: Schema.String,
    replacementCount: Schema.Int.check(Schema.isGreaterThanOrEqualTo(0)),
    matches: Schema.optionalKey(Schema.Array(secretMatch)),
  })),
}));

export interface KnownSecretRedactionOutcome {
  readonly redacted: string;
  readonly replacementCount: number;
}

type SecretReply = KnownSecretRedactionOutcome & { readonly matches?: readonly KnownSecretMatch[] };

export interface KnownSecretRedactorBackend {
  redact(text: string): Promise<Partial<SecretReply> | undefined>;
  redactBatch?(texts: readonly string[]): Promise<readonly SecretReply[]>;
}

function secretBatches(texts: readonly string[]): string[][] {
  const envelopeBytes = Buffer.byteLength(JSON.stringify({ texts: [] }));
  const batches: string[][] = [];
  let batch: string[] = [];
  let bytes = envelopeBytes;
  for (const text of texts) {
    const size = Buffer.byteLength(JSON.stringify(text));
    if (size + envelopeBytes > BRIDGE_MAX_BYTES) throw new Error("Vault redaction input too large");
    if (batch.length === BRIDGE_MAX_TEXTS || (batch.length > 0 && bytes + size + 1 > BRIDGE_MAX_BYTES)) {
      batches.push(batch);
      batch = [];
      bytes = envelopeBytes;
    }
    bytes += size + (batch.length === 0 ? 0 : 1);
    batch.push(text);
  }
  if (batch.length > 0) batches.push(batch);
  return batches;
}

function validRedaction(text: string, reply: SecretReply): boolean {
  const { matches, replacementCount, redacted } = reply;
  if ((replacementCount === 0) !== (redacted === text) || replacementCount > text.length) return false;
  if (!matches?.length) return true;
  if (matches.length !== replacementCount) return false;
  let end = 0;
  for (const match of matches.toSorted((a, b) => a.start - b.start)) {
    if (match.start < end || match.end <= match.start || match.end > text.length) return false;
    end = match.end;
  }
  return true;
}

function isLoopbackBridgeUrl(raw: string): boolean {
  try {
    const parsed = new URL(raw);
    return parsed.protocol === "http:" && (parsed.hostname === "127.0.0.1" || parsed.hostname === "localhost");
  } catch {
    return false;
  }
}

export function createLoopbackPasswordsRedactorBackend(
  baseUrl: string | undefined,
  bearerToken: string | undefined,
): KnownSecretRedactorBackend | undefined {
  const url = baseUrl?.trim().replace(/\/+$/, "");
  const token = bearerToken?.trim();
  if (!url || !token || !isLoopbackBridgeUrl(url)) return undefined;
  const post = async (body: { text: string } | { texts: readonly string[] }): Promise<unknown> => {
    const request = {
      method: "POST",
      headers: {
        "content-type": "application/json",
        authorization: `Bearer ${token}`,
        connection: "keep-alive",
      },
      body: JSON.stringify(body),
      redirect: "error",
      signal: AbortSignal.timeout(BRIDGE_TIMEOUT_MS),
    } satisfies RequestInit;
    const send = () => fetch(`${url}/redact`, request);
    const res = await send().catch((error: unknown) => {
      if (request.signal.aborted || !(error instanceof TypeError)) throw error;
      const code = readString(asRecord(error.cause), "code");
      if (code !== "UND_ERR_SOCKET" && code !== "ECONNRESET" && code !== "EPIPE") throw error;
      return send();
    });
    if (!res.ok) throw new Error("Vault redaction unavailable");
    return res.json();
  };
  return {
    async redactBatch(texts) {
      const results = new Map<string, SecretReply>();
      for (const batch of secretBatches([...new Set(texts)])) {
        const reply = decodeSecretBatch(await post({ texts: batch }));
        if (Option.isNone(reply) || reply.value.results.length !== batch.length ||
          !reply.value.results.every((item, i) => validRedaction(batch[i], item))) {
          throw new Error("Invalid vault redaction batch");
        }
        for (const [i, result] of reply.value.results.entries()) results.set(batch[i], result);
      }
      return texts.map((text) => {
        const result = results.get(text);
        if (!result) throw new Error("Incomplete vault redaction batch");
        return result;
      });
    },
    async redact(text: string) {
      try {
        const parsed = asRecord(await post({ text }));
        if (parsed.ok !== true) return undefined;
        const matches: KnownSecretMatch[] = [];
        if (Array.isArray(parsed.matches)) {
          for (const entry of parsed.matches) {
            const rec = asRecord(entry);
            const start = readNumber(rec, "start");
            const end = readNumber(rec, "end");
            const kind = readString(rec, "kind");
            const key = readString(rec, "key");
            if (start !== undefined && end !== undefined && kind !== undefined && key !== undefined
              && Number.isSafeInteger(start) && Number.isSafeInteger(end) && start >= 0 && end > start && end <= text.length) {
              matches.push({ start, end, kind, key });
            }
          }
        }
        return {
          redacted: typeof parsed.redacted === "string" ? parsed.redacted : undefined,
          replacementCount: readNumber(parsed, "replacementCount"),
          matches,
        };
      } catch {
        return undefined;
      }
    },
  };
}

function applySecretMatches(
  text: string,
  matches: readonly KnownSecretMatch[],
  replace: (span: KnownSecretSpan, key: string) => string,
): KnownSecretRedactionResult {
  if (matches.length === 0) return { redacted: text, spans: [], replacementCount: 0 };
  const sorted = [...matches].sort((a, b) => a.start - b.start || b.end - a.end);
  const nonOverlapping: KnownSecretMatch[] = [];
  let cursor = 0;
  for (const item of sorted) {
    if (item.start < cursor || item.end <= item.start || item.end > text.length) continue;
    nonOverlapping.push(item);
    cursor = item.end;
  }
  if (nonOverlapping.length === 0) return { redacted: text, spans: [], replacementCount: 0 };
  let out = "";
  let pos = 0;
  const spans: KnownSecretSpan[] = [];
  for (const item of nonOverlapping) {
    out += text.slice(pos, item.start);
    const rawMatch = text.slice(item.start, item.end);
    const span: KnownSecretSpan = { start: item.start, end: item.end, kind: item.kind, rawMatch };
    const placeholder = replace(span, item.key);
    spans.push({ ...span, placeholder });
    out += placeholder;
    pos = item.end;
  }
  out += text.slice(pos);
  return { redacted: out, spans, replacementCount: spans.length };
}

function applySecretReply(
  text: string,
  reply: Partial<SecretReply> | undefined,
  replace?: (span: KnownSecretSpan) => string,
): KnownSecretRedactionResult {
  if (reply?.matches?.length && replace) return applySecretMatches(text, reply.matches, replace);
  if (reply?.redacted !== undefined) {
    return {
      redacted: reply.redacted,
      spans: [],
      replacementCount: reply.replacementCount ?? reply.matches?.length ?? 0,
    };
  }
  if (!reply?.matches?.length) return { redacted: text, spans: [], replacementCount: 0 };
  const assigned = new Map<string, string>();
  return applySecretMatches(text, reply.matches, (span, key) => {
    const id = `${span.kind}:${key}`;
    let token = assigned.get(id);
    if (token === undefined) {
      token = `__ELIZA_SECRET_${assigned.size + 1}__`;
      assigned.set(id, token);
    }
    return token;
  });
}

function makeRedactor(backend: KnownSecretRedactorBackend) {
  const redactBatch = backend.redactBatch?.bind(backend);
  return {
    name: "alpha-native-vault-redactor",
    redactKnownSecrets: (text: string) => ({ redacted: text, spans: [], replacementCount: 0 }),
    redactKnownSecretsAsync: async (text: string, replace?: (span: KnownSecretSpan) => string) =>
      applySecretReply(text, text === "" ? undefined : await backend.redact(text), replace),
    ...(redactBatch && {
      async redactKnownSecretsBatchAsync(texts: readonly string[], replace?: (span: KnownSecretSpan) => string) {
        const replies = await redactBatch(texts);
        if (replies.length !== texts.length) throw new Error("Incomplete vault redaction batch");
        return replies.map((reply, i) => applySecretReply(texts[i], reply, replace));
      },
    }),
  };
}

interface AlphaRedactor extends Service, KnownSecretRedactorService {
  getRedactor(): ReturnType<typeof makeRedactor>;
  redactKnownSecrets(text: string, mintPlaceholder?: (value: string, kind?: string) => string): Promise<KnownSecretRedactionOutcome>;
}

interface AlphaRedactorClass extends ServiceClass {
  new(runtime?: IAgentRuntime): AlphaRedactor;
  start(runtime: IAgentRuntime): Promise<AlphaRedactor>;
}

export function createAlphaKnownSecretRedactorService(backend: KnownSecretRedactorBackend): AlphaRedactorClass {
  const redactor = makeRedactor(backend);
  return class AlphaKnownSecretRedactorService extends Service implements KnownSecretRedactorService {
    static serviceType = KNOWN_SECRET_REDACTOR_SERVICE_NAME;
    capabilityDescription = "Redacts known Alpha vault passwords and payment cards via native Android bridge";

    static start(runtime: IAgentRuntime): Promise<AlphaKnownSecretRedactorService> {
      return Promise.resolve(new AlphaKnownSecretRedactorService(runtime));
    }

    getRedactor() {
      return redactor;
    }

    async redactKnownSecrets(
      text: string,
      mintPlaceholder?: (value: string, kind?: string) => string,
    ): Promise<KnownSecretRedactionOutcome> {
      const result = await redactor.redactKnownSecretsAsync(
        text,
        mintPlaceholder === undefined ? undefined : (span) => mintPlaceholder(span.rawMatch, span.kind),
      );
      return { redacted: result.redacted, replacementCount: result.replacementCount };
    }

    async stop(): Promise<void> {
      return Promise.resolve();
    }
  };
}
