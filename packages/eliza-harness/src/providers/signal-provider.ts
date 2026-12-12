import { createHash, createHmac, randomUUID, timingSafeEqual } from "node:crypto";
import http, { type IncomingMessage, type ServerResponse } from "node:http";
import type { Duplex } from "node:stream";
import { Effect } from "effect";
import {
  type EmulatorContext,
  type EmulatorWebSocket,
  type FaultRule,
  type ParsedRequest,
  acceptWebSocket,
  asBoolean,
  asNumber,
  asRecord,
  asString,
  asStringArray,
  bearerToken,
  createEmulatorServer,
  ownGet,
  randomToken,
  sendBytes,
  sendJson,
} from "vibestack/emulate";

/** Default deterministic 6-digit SMS/Voice verification code issued by the Signal emulator. */
export const DEFAULT_SIGNAL_VERIFY_CODE = "123456";

/** Default maximum SVR2 PIN attempts before lockout. */
export const DEFAULT_SIGNAL_MAX_PIN_TRIES = 10;

/** Default resend cooldown enforced between SMS/Voice verification code requests. */
export const DEFAULT_SIGNAL_RESEND_COOLDOWN_MS = 30_000;

/** Default attachment size cap in bytes enforced by `POST /v1/attachments` (4 MiB). */
export const DEFAULT_SIGNAL_MAX_ATTACHMENT_BYTES = 4 * 1024 * 1024;

/** Allowed Signal disappearing-message timer values in seconds. */
export const SIGNAL_VALID_EXPIRE_TIMERS: readonly number[] = [0, 30, 300, 3600, 86_400, 604_800, 2_419_200];

const E164_RE = /^\+[1-9]\d{6,14}$/;
const USERNAME_RE = /^[a-zA-Z0-9_.-]{3,64}$/;
const MAX_MESSAGE_CHARS = 4096;
const MAX_DISPLAY_NAME_CHARS = 128;
const MAX_ABOUT_CHARS = 256;
const MAX_ABOUT_EMOJI_CHARS = 32;
const MIN_PIN_CHARS = 4;
const MAX_RESENDS_PER_SESSION = 3;
const CODE_TTL_MS = 300_000;
const TRANSFER_TTL_MS = 300_000;
const SAFETY_NUMBER_VERSION = Buffer.from([0x00, 0x02]);
const SAFETY_NUMBER_ITERATIONS = 5200;
const VALID_TIMER_SET = new Set<number>(SIGNAL_VALID_EXPIRE_TIMERS);
const VALID_PHONE_SHARING_SET = new Set<string>(["everybody", "everyone", "contacts", "nobody"]);

/** Verification session tracked during Signal primary phone registration. */
export interface SignalVerificationSession {
  readonly id: string;
  readonly number: string;
  captchaRequired: boolean;
  captchaSolved: boolean;
  verified: boolean;
  transport?: "sms" | "voice";
  code: string;
  codeIssuedAt?: number;
  codeExpiresAt?: number;
  nextResendAt: number;
  resendCount: number;
  failedAttempts: number;
  readonly createdAt: number;
}

/** Linked or primary device entry belonging to a Signal account. */
export interface SignalDeviceRecord {
  readonly id: number;
  readonly name: string;
  readonly isPrimary: boolean;
  readonly created: number;
  lastSeen: number;
  readonly registrationId: number;
  readonly password: string;
}

/** Published Signal prekey bundle stored per account and device. */
export interface SignalPreKeyBundle {
  readonly deviceId: number;
  readonly registrationId: number;
  readonly identityKey: string;
  readonly signedPreKey: Record<string, unknown>;
  readonly pqPreKey?: Record<string, unknown>;
  readonly preKeys: Record<string, unknown>[];
}

/** Registered Signal account held inside emulator state. */
export interface SignalAccountRecord {
  readonly aci: string;
  readonly pni: string;
  readonly number: string;
  password: string;
  profileName: string;
  about: string;
  aboutEmoji: string;
  avatar?: string;
  username?: string;
  identityKey: string;
  pin?: string;
  registrationLock: boolean;
  recoveryPassword: string;
  privacy: {
    readReceipts: boolean;
    typingIndicators: boolean;
    linkPreviews: boolean;
    sealedSender: boolean;
    defaultDisappearingSeconds: number;
    phoneNumberSharing: string;
  };
  readonly blocklist: string[];
  readonly devices: SignalDeviceRecord[];
  readonly preKeys: Record<string, SignalPreKeyBundle>;
  readonly safetyMismatches: Record<string, { readonly peerAci: string; readonly identityKey: string; readonly safetyNumber: string }>;
}

/** Group V2 member record. */
export interface SignalGroupMember {
  readonly aci: string;
  role: "admin" | "member";
  readonly joinedAt: number;
}

/** Group V2 state record. */
export interface SignalGroupRecord {
  readonly id: string;
  title: string;
  description: string;
  revision: number;
  disappearingTimer: number;
  announceOnly: boolean;
  inviteLink?: string;
  inviteToken?: string;
  inviteLinkRequiresApproval?: boolean;
  readonly members: SignalGroupMember[];
  readonly createdAt: number;
}

/** Stored attachment metadata and raw bytes encoded in base64. */
export interface SignalAttachmentRecord {
  readonly id: string;
  readonly contentType: string;
  readonly filename?: string;
  readonly size: number;
  readonly digest: string;
  readonly dataBase64: string;
  readonly uploadedBy: string;
  readonly createdAt: number;
}

/** Envelope or message record delivered over HTTP or WebSocket. */
export interface SignalMessageRecord {
  readonly id: string;
  readonly seq: number;
  readonly type: "data" | "receipt" | "typing" | "group_update";
  readonly sourceAci: string;
  readonly sourceDeviceId: number;
  readonly destination: string;
  readonly groupId?: string;
  readonly timestamp: number;
  readonly body?: string;
  readonly quote?: Record<string, unknown>;
  readonly reaction?: Record<string, unknown>;
  readonly edit?: Record<string, unknown>;
  readonly deleteForEveryone?: Record<string, unknown>;
  readonly expireTimer?: number;
  readonly attachments?: readonly Record<string, unknown>[];
  readonly receiptType?: "delivery" | "read" | "viewed";
  readonly receiptTimestamps?: readonly number[];
  readonly typingAction?: "started" | "stopped";
  readonly isMessageRequest?: boolean;
}

/** SVR2 PIN recovery record with bounded 10-attempt lockout counter. */
export interface SignalSvr2Record {
  readonly aci: string;
  readonly number: string;
  readonly pin: string;
  triesRemaining: number;
  readonly recoveryPassword: string;
  readonly backup: Record<string, unknown>;
}

/** Direct device-to-device transfer session gated by a 6-digit SAS code. */
export interface SignalTransferSession {
  readonly id: string;
  readonly sourceAci: string;
  readonly sasCode: string;
  confirmed: boolean;
  aborted: boolean;
  delivered: boolean;
  readonly payload: Record<string, unknown>;
  readonly createdAt: number;
  readonly expiresAt: number;
}

/** Seeded encrypted backup fixture verified by passphrase + HMAC. */
export interface SignalBackupRecord {
  readonly id: string;
  readonly passphrase: string;
  readonly payload: string;
  readonly mac: string;
  readonly restored: Record<string, unknown>;
}

/** Seed input for pre-populating an account or peer in emulator tests. */
export interface SignalSeedAccount {
  readonly aci?: string;
  readonly pni?: string;
  readonly number: string;
  readonly password?: string;
  readonly profileName?: string;
  readonly identityKey?: string;
  readonly pin?: string;
  readonly registrationLock?: boolean;
}

/** Seed input for pre-populating a conversation thread or message request. */
export interface SignalSeedThread {
  readonly accountAci: string;
  readonly peerAci: string;
  readonly isMessageRequest?: boolean;
  readonly messages?: readonly { readonly from: "account" | "peer"; readonly body: string; readonly timestamp?: number }[];
}

/** Startup configuration for {@link startSignalProvider}. */
export interface SignalProviderOptions {
  readonly port?: number;
  readonly stateFile?: string;
  readonly maxBodyBytes?: number;
  readonly maxAttachmentBytes?: number;
  readonly defaultVerifyCode?: string;
  readonly resendCooldownMs?: number;
  readonly requireCaptcha?: boolean;
  readonly seedAccounts?: readonly SignalSeedAccount[];
  readonly seedThreads?: readonly SignalSeedThread[];
}

/** Running loopback Signal Service HTTP + WebSocket emulator handle. */
export interface RunningSignalProvider {
  readonly origin: string;
  readonly wsOrigin: string;
  readonly port: number;
  stop(): Promise<void>;
}

interface ProvisioningTicket {
  readonly code: string;
  readonly primaryAci: string;
  readonly uuid: string;
  used: boolean;
  readonly createdAt: number;
}

interface SignalState {
  seq: number;
  requireCaptcha: boolean;
  defaultVerifyCode: string;
  resendCooldownMs: number;
  maxAttachmentBytes: number;
  readonly floodUntilByNumber: Record<string, number>;
  readonly sessions: Record<string, SignalVerificationSession>;
  readonly accounts: Record<string, SignalAccountRecord>;
  readonly numberToAci: Record<string, string>;
  readonly provisioningTickets: Record<string, ProvisioningTicket>;
  readonly groups: Record<string, SignalGroupRecord>;
  readonly attachments: Record<string, SignalAttachmentRecord>;
  readonly messages: SignalMessageRecord[];
  readonly pendingEnvelopes: Record<string, Record<string, unknown>[]>;
  readonly svr2: Record<string, SignalSvr2Record>;
  readonly transfers: Record<string, SignalTransferSession>;
  readonly backups: Record<string, SignalBackupRecord>;
}

interface AuthenticatedCaller {
  readonly account: SignalAccountRecord;
  readonly device: SignalDeviceRecord;
}

interface TrackedChatSocket {
  readonly ws: EmulatorWebSocket;
  readonly namespace: string;
  readonly aci: string;
  readonly deviceId: number;
}

interface TrackedProvisioningSocket {
  readonly ws: EmulatorWebSocket;
  readonly namespace: string;
  readonly uuid: string;
  pubKey?: string;
  delivered: boolean;
}

interface SocketRegistry {
  readonly chat: Set<TrackedChatSocket>;
  readonly provisioning: Map<string, TrackedProvisioningSocket>;
}

function safeEqual(a: string, b: string): boolean {
  const bufA = Buffer.from(a, "utf8");
  const bufB = Buffer.from(b, "utf8");
  if (bufA.byteLength !== bufB.byteLength) return false;
  return timingSafeEqual(bufA, bufB);
}

function hashSafetyParty(id: string, key: string): string {
  const keyBytes = Buffer.from(key, "utf8");
  const idBytes = Buffer.from(id, "utf8");
  let digest = createHash("sha512").update(SAFETY_NUMBER_VERSION).update(keyBytes).update(idBytes).digest();
  for (let i = 1; i < SAFETY_NUMBER_ITERATIONS; i += 1) {
    digest = createHash("sha512").update(digest).update(keyBytes).digest();
  }
  const chunks: string[] = [];
  for (let i = 0; i < 6; i += 1) {
    const o = i * 5;
    const val = (
      ((digest[o] ?? 0) * 4_294_967_296)
      + ((digest[o + 1] ?? 0) * 16_777_216)
      + ((digest[o + 2] ?? 0) * 65_536)
      + ((digest[o + 3] ?? 0) * 256)
      + (digest[o + 4] ?? 0)
    ) % 100_000;
    chunks.push(String(val).padStart(5, "0"));
  }
  return chunks.join(" ");
}

function computeSafetyNumber(aciA: string, keyA: string, aciB: string, keyB: string): string {
  const partA = hashSafetyParty(aciA, keyA);
  const partB = hashSafetyParty(aciB, keyB);
  return partA <= partB ? `${partA} ${partB}` : `${partB} ${partA}`;
}

function computeBackupMac(passphrase: string, payload: string): string {
  return createHmac("sha256", passphrase).update(payload, "utf8").digest("hex");
}

function defaultSignalFaultBody(fault: FaultRule): unknown {
  if (fault.status === 429) {
    return { error: "rate_limited", code: "rate_limited", retryAfter: fault.retryAfter ?? 60 };
  }
  if (fault.status === 409) {
    return { error: "mismatched_identity", code: "mismatched_identity", mismatchedDevices: [], staleDevices: [] };
  }
  if (fault.status === 402) {
    return { error: "captcha_required", code: "captcha_required", requestedInformation: ["captcha"] };
  }
  return { error: `http_${String(fault.status ?? 500)}`, code: `http_${String(fault.status ?? 500)}` };
}

function collectLowercaseHeaders(raw: IncomingMessage["headers"]): Record<string, string> {
  return Object.fromEntries(
    Object.entries(raw).flatMap(([name, val]) => {
      if (val === undefined) return [];
      return [[name.toLowerCase(), Array.isArray(val) ? val.join(", ") : val]];
    }),
  );
}

function rejectSignalUpgrade(
  socket: Duplex,
  statusCode: number,
  payloadBody?: unknown,
  headers?: Readonly<Record<string, string>>,
): void {
  if (socket.destroyed) return;
  const statusText = http.STATUS_CODES[statusCode] ?? "Error";
  const encoded = payloadBody === undefined ? undefined : Buffer.from(JSON.stringify(payloadBody), "utf8");
  const headerBlock = [
    `HTTP/1.1 ${String(statusCode)} ${statusText}`,
    "Connection: close",
    ...(encoded && encoded.byteLength > 0
      ? ["Content-Type: application/json; charset=utf-8", `Content-Length: ${String(encoded.byteLength)}`]
      : []),
    ...Object.entries(headers ?? {}).map(([name, val]) => `${name}: ${val}`),
  ].join("\r\n");
  const headBytes = Buffer.from(`${headerBlock}\r\n\r\n`, "utf8");
  socket.end(encoded && encoded.byteLength > 0 ? Buffer.concat([headBytes, encoded]) : headBytes);
}

function parseWsPayload(text: string): Record<string, unknown> | undefined {
  try {
    return asRecord(JSON.parse(text));
  } catch {
    return undefined;
  }
}

function sendWsJson(ws: EmulatorWebSocket, payload: unknown): void {
  if (!ws.isOpen) return;
  ws.sendText(JSON.stringify(payload));
}

function pendingKey(aci: string, deviceId: number): string {
  return `${aci}:${String(deviceId)}`;
}

function syncSvr2Record(state: SignalState, account: SignalAccountRecord, resetTries: boolean): void {
  if (account.pin === undefined) return;
  const existing = ownGet(state.svr2, account.number);
  const existingBackup = existing?.backup ?? {
    profile: { name: account.profileName, number: account.number },
    contacts: [],
    groups: [],
    settings: { registrationLock: account.registrationLock },
  };
  const existingProfile = asRecord(existingBackup.profile) ?? {};
  const existingSettings = asRecord(existingBackup.settings) ?? {};
  state.svr2[account.number] = {
    aci: account.aci,
    number: account.number,
    pin: account.pin,
    triesRemaining: resetTries || !existing ? DEFAULT_SIGNAL_MAX_PIN_TRIES : existing.triesRemaining,
    recoveryPassword: existing?.recoveryPassword ?? account.recoveryPassword,
    backup: {
      ...existingBackup,
      profile: { ...existingProfile, name: account.profileName, number: account.number },
      settings: { ...existingSettings, registrationLock: account.registrationLock },
    },
  };
}

function addAccountToState(state: SignalState, seed: SignalSeedAccount): SignalAccountRecord {
  const aci = seed.aci ?? `aci:${randomUUID()}`;
  const pni = seed.pni ?? `pni-${randomUUID()}`;
  const password = seed.password ?? randomToken("sigpw_", 12);
  const identityKey = seed.identityKey ?? randomToken("idkey_", 24);
  const recoveryPassword = randomToken("recpw_", 16);
  const now = Date.now();
  const primaryDevice: SignalDeviceRecord = {
    id: 1,
    name: "Primary Device",
    isPrimary: true,
    created: now,
    lastSeen: now,
    registrationId: 1001,
    password,
  };
  const account: SignalAccountRecord = {
    aci,
    pni,
    number: seed.number,
    password,
    profileName: seed.profileName ?? seed.number,
    about: "",
    aboutEmoji: "",
    identityKey,
    ...(seed.pin !== undefined ? { pin: seed.pin } : {}),
    registrationLock: seed.registrationLock === true,
    recoveryPassword,
    privacy: {
      readReceipts: true,
      typingIndicators: true,
      linkPreviews: true,
      sealedSender: true,
      defaultDisappearingSeconds: 0,
      phoneNumberSharing: "contacts",
    },
    blocklist: [],
    devices: [primaryDevice],
    preKeys: {
      "1": {
        deviceId: 1,
        registrationId: 1001,
        identityKey,
        signedPreKey: { keyId: 1, publicKey: randomToken("spk_", 24), signature: randomToken("sig_", 32) },
        pqPreKey: { keyId: 1, publicKey: randomToken("pqk_", 32), signature: randomToken("pqsig_", 32) },
        preKeys: [{ keyId: 10, publicKey: randomToken("otpk_", 24) }],
      },
    },
    safetyMismatches: {},
  };
  state.accounts[aci] = account;
  state.numberToAci[seed.number] = aci;
  syncSvr2Record(state, account, true);
  return account;
}

function createInitialState(options: SignalProviderOptions): SignalState {
  const state: SignalState = {
    seq: 0,
    requireCaptcha: options.requireCaptcha === true,
    defaultVerifyCode: options.defaultVerifyCode ?? DEFAULT_SIGNAL_VERIFY_CODE,
    resendCooldownMs: options.resendCooldownMs ?? DEFAULT_SIGNAL_RESEND_COOLDOWN_MS,
    maxAttachmentBytes: options.maxAttachmentBytes ?? DEFAULT_SIGNAL_MAX_ATTACHMENT_BYTES,
    floodUntilByNumber: {},
    sessions: {},
    accounts: {},
    numberToAci: {},
    provisioningTickets: {},
    groups: {},
    attachments: {},
    messages: [],
    pendingEnvelopes: {},
    svr2: {},
    transfers: {},
    backups: {},
  };
  for (const seed of options.seedAccounts ?? []) {
    addAccountToState(state, seed);
  }
  for (const thread of options.seedThreads ?? []) {
    for (const item of thread.messages ?? []) {
      const sourceAci = item.from === "account" ? thread.accountAci : thread.peerAci;
      const destination = item.from === "account" ? thread.peerAci : thread.accountAci;
      state.messages.push({
        id: `msg-${String(++state.seq)}`,
        seq: state.seq,
        type: "data",
        sourceAci,
        sourceDeviceId: 1,
        destination,
        timestamp: item.timestamp ?? Date.now(),
        body: item.body,
        ...(thread.isMessageRequest ? { isMessageRequest: true } : {}),
      });
    }
  }
  return state;
}

function resolveAccountByIdentifier(state: SignalState, identifier: string): SignalAccountRecord | undefined {
  const direct = ownGet(state.accounts, identifier);
  if (direct) return direct;
  const byNumber = ownGet(state.numberToAci, identifier);
  return byNumber ? ownGet(state.accounts, byNumber) : undefined;
}

function authenticateCredentials(
  state: SignalState,
  login: string,
  secret: string,
  explicitDeviceId?: number,
): AuthenticatedCaller | undefined {
  let identifier = login;
  let requestedDeviceId = explicitDeviceId;
  const dotIdx = login.lastIndexOf(".");
  if (dotIdx > 0 && /^\d+$/.test(login.slice(dotIdx + 1))) {
    identifier = login.slice(0, dotIdx);
    requestedDeviceId = Number(login.slice(dotIdx + 1));
  }
  const account = resolveAccountByIdentifier(state, identifier);
  if (!account) return undefined;
  const device = requestedDeviceId !== undefined
    ? account.devices.find((item) => item.id === requestedDeviceId)
    : account.devices.find((item) => safeEqual(item.password, secret)) ?? account.devices[0];
  if (!device) return undefined;
  if (!safeEqual(device.password, secret) && !safeEqual(account.password, secret)) return undefined;
  device.lastSeen = Date.now();
  return { account, device };
}

function parseColonAuth(state: SignalState, raw: string): AuthenticatedCaller | undefined {
  const lastSep = raw.lastIndexOf(":");
  if (lastSep > 0) {
    const matched = authenticateCredentials(state, raw.slice(0, lastSep), raw.slice(lastSep + 1));
    if (matched) return matched;
  }
  const firstSep = raw.indexOf(":");
  if (firstSep > 0 && firstSep !== lastSep) {
    const matched = authenticateCredentials(state, raw.slice(0, firstSep), raw.slice(firstSep + 1));
    if (matched) return matched;
    if (raw.startsWith("aci:")) {
      const aciSep = raw.indexOf(":", 4);
      if (aciSep > 4 && aciSep !== lastSep) {
        return authenticateCredentials(state, raw.slice(0, aciSep), raw.slice(aciSep + 1));
      }
    }
  }
  return undefined;
}

function authenticateRequest(
  state: SignalState,
  headers: Readonly<Record<string, string>>,
  url?: URL,
): AuthenticatedCaller | undefined {
  const auth = ownGet(headers, "authorization");
  if (auth && /^Basic\s+/i.test(auth.trim())) {
    const encoded = auth.trim().slice(6).trim();
    const decoded = Buffer.from(encoded, "base64").toString("utf8");
    const matched = parseColonAuth(state, decoded);
    if (matched) return matched;
  }
  const token = bearerToken(headers);
  if (token) {
    const matched = parseColonAuth(state, token);
    if (matched) return matched;
    for (const account of Object.values(state.accounts)) {
      const dev = account.devices.find((item) => safeEqual(item.password, token));
      if (dev) {
        dev.lastSeen = Date.now();
        return { account, device: dev };
      }
    }
  }
  if (url) {
    const login = url.searchParams.get("login");
    const password = url.searchParams.get("password");
    const rawDev = url.searchParams.get("deviceId");
    const parsedDev = rawDev && /^\d+$/.test(rawDev) ? Number(rawDev) : undefined;
    if (login && password) {
      return authenticateCredentials(state, login, password, parsedDev);
    }
  }
  return undefined;
}

function requireAuthenticatedCaller(
  state: SignalState,
  parsed: ParsedRequest,
  res: ServerResponse,
): AuthenticatedCaller | undefined {
  const caller = authenticateRequest(state, parsed.headers, parsed.url);
  if (!caller) {
    sendJson(res, 401, { error: "unauthorized" });
    return undefined;
  }
  return caller;
}

function rejectIfRateLimited(until: number, now: number, res: ServerResponse): boolean {
  if (until <= now) return false;
  const retryAfter = Math.max(1, Math.ceil((until - now) / 1000));
  sendJson(res, 429, { error: "rate_limited", code: "rate_limited", retryAfter }, { "retry-after": String(retryAfter) });
  return true;
}

function requireVerificationSession(
  state: SignalState,
  rawId: string,
  res: ServerResponse,
): SignalVerificationSession | undefined {
  const session = ownGet(state.sessions, decodeURIComponent(rawId));
  if (!session) {
    sendJson(res, 404, { error: "session_not_found" });
    return undefined;
  }
  return session;
}

function requireActiveTransfer(
  state: SignalState,
  rawId: string,
  res: ServerResponse,
): SignalTransferSession | undefined {
  const session = ownGet(state.transfers, decodeURIComponent(rawId));
  if (!session) {
    sendJson(res, 404, { error: "transfer_not_found" });
    return undefined;
  }
  if (session.aborted) {
    sendJson(res, 409, { error: "transfer_aborted", aborted: true });
    return undefined;
  }
  return session;
}

function storedAttachmentMeta(stored: SignalAttachmentRecord): Record<string, unknown> {
  return {
    id: stored.id,
    contentType: stored.contentType,
    mime: stored.contentType,
    size: stored.size,
    digest: stored.digest,
    ...(stored.filename ? { filename: stored.filename, fileName: stored.filename } : {}),
  };
}

function resolveMessageAttachments(
  state: SignalState,
  raw: unknown,
): readonly Record<string, unknown>[] | undefined {
  if (!Array.isArray(raw)) return undefined;
  const resolved: Record<string, unknown>[] = [];
  for (const item of raw) {
    if (typeof item === "string") {
      const trimmed = item.trim();
      if (!trimmed) continue;
      const stored = ownGet(state.attachments, trimmed);
      resolved.push(stored ? storedAttachmentMeta(stored) : { id: trimmed });
      continue;
    }
    const rec = asRecord(item);
    if (!rec) continue;
    const attId = asString(rec.id);
    const stored = attId ? ownGet(state.attachments, attId) : undefined;
    resolved.push(stored ? { ...storedAttachmentMeta(stored), ...rec } : rec);
  }
  return resolved.length > 0 ? resolved : undefined;
}

function parseReceiptAndTyping(body: Record<string, unknown>): {
  readonly receiptType?: SignalMessageRecord["receiptType"];
  readonly receiptTimestamps?: readonly number[];
  readonly typingAction?: SignalMessageRecord["typingAction"];
} {
  const rawTimestamps = Array.isArray(body.timestamps)
    ? body.timestamps
    : Array.isArray(body.receiptTimestamps)
      ? body.receiptTimestamps
      : undefined;
  const receiptTimestamps = rawTimestamps
    ? rawTimestamps.map((item) => asNumber(item)).filter((item): item is number => item !== undefined)
    : undefined;
  const receiptTypeRaw = asString(body.receiptType);
  const receiptType = receiptTypeRaw === "delivery" || receiptTypeRaw === "read" || receiptTypeRaw === "viewed"
    ? receiptTypeRaw
    : undefined;
  const typingRaw = asString(body.action) ?? asString(body.typingAction);
  const typingFlag = asBoolean(body.typing);
  const typingAction = typingRaw === "started" || typingRaw === "stopped"
    ? typingRaw
    : typingFlag !== undefined
      ? (typingFlag ? "started" : "stopped")
      : undefined;
  return {
    ...(receiptType ? { receiptType } : {}),
    ...(receiptTimestamps ? { receiptTimestamps } : {}),
    ...(typingAction ? { typingAction } : {}),
  };
}

function buildDeliveryFrame(
  record: SignalMessageRecord,
  extra?: { readonly id?: string; readonly sync?: boolean },
): Record<string, unknown> {
  const envelope: Record<string, unknown> = {
    ...record,
    ...(record.typingAction !== undefined
      ? { action: record.typingAction, typing: record.typingAction === "started" }
      : {}),
    ...(record.receiptTimestamps !== undefined ? { timestamps: record.receiptTimestamps } : {}),
  };
  return {
    type: record.type === "data" ? "envelope" : record.type,
    id: extra?.id ?? record.id,
    ...(extra?.sync ? { sync: true } : {}),
    envelope,
  };
}

function buildSignalMessageRecord(input: {
  readonly seq: number;
  readonly type: SignalMessageRecord["type"];
  readonly sourceAci: string;
  readonly sourceDeviceId: number;
  readonly destination: string;
  readonly groupId?: string;
  readonly timestamp: number;
  readonly body: Record<string, unknown>;
  readonly textBody?: string;
  readonly expireTimer?: number;
  readonly attachments?: readonly Record<string, unknown>[];
  readonly receiptType?: SignalMessageRecord["receiptType"];
  readonly receiptTimestamps?: readonly number[];
  readonly typingAction?: SignalMessageRecord["typingAction"];
  readonly isMessageRequest?: boolean;
}): SignalMessageRecord {
  const quote = asRecord(input.body.quote);
  const reaction = asRecord(input.body.reaction);
  const edit = asRecord(input.body.edit);
  const rawDelete = input.body.deleteForEveryone;
  const rawDeleteNum = asNumber(rawDelete);
  const deleteForEveryone = asRecord(rawDelete)
    ?? (rawDeleteNum !== undefined ? { targetTimestamp: rawDeleteNum, targetSentTimestamp: rawDeleteNum } : undefined);
  return {
    id: `msg-${String(input.seq)}`,
    seq: input.seq,
    type: input.type,
    sourceAci: input.sourceAci,
    sourceDeviceId: input.sourceDeviceId,
    destination: input.destination,
    ...(input.groupId ? { groupId: input.groupId } : {}),
    timestamp: input.timestamp,
    ...(input.textBody !== undefined ? { body: input.textBody } : {}),
    ...(quote ? { quote } : {}),
    ...(reaction ? { reaction } : {}),
    ...(edit ? { edit } : {}),
    ...(deleteForEveryone ? { deleteForEveryone } : {}),
    ...(input.expireTimer !== undefined ? { expireTimer: input.expireTimer } : {}),
    ...(input.attachments ? { attachments: input.attachments } : {}),
    ...(input.receiptType ? { receiptType: input.receiptType } : {}),
    ...(input.receiptTimestamps ? { receiptTimestamps: input.receiptTimestamps } : {}),
    ...(input.typingAction ? { typingAction: input.typingAction } : {}),
    ...(input.isMessageRequest ? { isMessageRequest: true } : {}),
  };
}

function deliverToDevice(
  state: SignalState,
  sockets: SocketRegistry,
  namespace: string,
  aci: string,
  deviceId: number,
  frame: Record<string, unknown>,
): boolean {
  let delivered = false;
  for (const entry of sockets.chat) {
    if (entry.namespace === namespace && entry.aci === aci && entry.deviceId === deviceId && entry.ws.isOpen) {
      sendWsJson(entry.ws, frame);
      delivered = true;
    }
  }
  if (!delivered) {
    const key = pendingKey(aci, deviceId);
    const list = ownGet(state.pendingEnvelopes, key) ?? [];
    list.push(frame);
    state.pendingEnvelopes[key] = list;
  }
  return delivered;
}

function deliverToAccount(
  state: SignalState,
  sockets: SocketRegistry,
  namespace: string,
  account: SignalAccountRecord,
  frame: Record<string, unknown>,
  excludeDeviceId?: number,
): void {
  for (const device of account.devices) {
    if (excludeDeviceId !== undefined && device.id === excludeDeviceId) continue;
    deliverToDevice(state, sockets, namespace, account.aci, device.id, frame);
  }
}

function handleVerificationSession(
  parsed: ParsedRequest,
  res: ServerResponse,
  ctx: EmulatorContext<SignalState>,
): boolean {
  const state = ctx.getState();
  const now = Date.now();

  if (parsed.method === "POST" && parsed.pathname === "/v1/verification/session") {
    const body = asRecord(parsed.body) ?? {};
    const number = asString(body.number)?.trim() ?? "";
    if (!E164_RE.test(number)) {
      sendJson(res, 400, { error: "invalid_phone_number" });
      return true;
    }
    const floodUntil = ownGet(state.floodUntilByNumber, number) ?? 0;
    if (rejectIfRateLimited(floodUntil, now, res)) return true;
    const captchaToken = asString(body.captcha)?.trim();
    const captchaRequired = state.requireCaptcha;
    const captchaSolved = !captchaRequired || (captchaToken !== undefined && captchaToken.length > 0 && captchaToken !== "invalid");
    const id = `vs_${String(++state.seq)}_${randomToken("", 8)}`;
    const session: SignalVerificationSession = {
      id,
      number,
      captchaRequired,
      captchaSolved,
      verified: false,
      code: state.defaultVerifyCode,
      nextResendAt: 0,
      resendCount: 0,
      failedAttempts: 0,
      createdAt: now,
    };
    state.sessions[id] = session;
    ctx.save();
    if (!captchaSolved) {
      sendJson(res, 402, {
        id,
        number,
        error: "captcha_required",
        code: "captcha_required",
        allowedToRequestCode: false,
        requestedInformation: ["captcha"],
        verified: false,
      });
      return true;
    }
    sendJson(res, 200, {
      id,
      number,
      allowedToRequestCode: true,
      requestedInformation: [],
      verified: false,
      nextSms: 0,
      nextCall: 0,
    });
    return true;
  }

  const codeMatch = /^\/v1\/verification\/session\/([^/]+)\/code$/.exec(parsed.pathname);
  if (parsed.method === "PUT" && codeMatch?.[1]) {
    const session = requireVerificationSession(state, codeMatch[1], res);
    if (!session) return true;
    const body = asRecord(parsed.body) ?? {};
    const code = asString(body.code)?.trim() ?? "";
    if (!session.codeIssuedAt || !session.codeExpiresAt) {
      sendJson(res, 400, { error: "code_not_requested" });
      return true;
    }
    if (now > session.codeExpiresAt) {
      sendJson(res, 410, { error: "code_expired" });
      return true;
    }
    if (!/^\d{6}$/.test(code) || !safeEqual(code, session.code)) {
      session.failedAttempts += 1;
      ctx.save();
      sendJson(res, 403, { error: "invalid_code", failedAttempts: session.failedAttempts });
      return true;
    }
    session.verified = true;
    ctx.save();
    sendJson(res, 200, { id: session.id, number: session.number, verified: true });
    return true;
  }

  const patchMatch = /^\/v1\/verification\/session\/([^/]+)$/.exec(parsed.pathname);
  if (parsed.method === "PATCH" && patchMatch?.[1]) {
    const session = requireVerificationSession(state, patchMatch[1], res);
    if (!session) return true;
    const body = asRecord(parsed.body) ?? {};
    const captcha = asString(body.captcha);
    if (captcha !== undefined) {
      const trimmed = captcha.trim();
      if (trimmed.length === 0 || trimmed === "invalid") {
        sendJson(res, 400, { error: "invalid_captcha" });
        return true;
      }
      session.captchaSolved = true;
    }
    const rawTransport = asString(body.transport);
    if (rawTransport !== undefined) {
      if (rawTransport !== "sms" && rawTransport !== "voice") {
        sendJson(res, 400, { error: "invalid_transport" });
        return true;
      }
      if (!session.captchaSolved) {
        sendJson(res, 402, {
          id: session.id,
          error: "captcha_required",
          allowedToRequestCode: false,
          requestedInformation: ["captcha"],
        });
        return true;
      }
      if (rejectIfRateLimited(ownGet(state.floodUntilByNumber, session.number) ?? 0, now, res)) return true;
      if (rejectIfRateLimited(session.nextResendAt, now, res)) return true;
      if (session.resendCount >= MAX_RESENDS_PER_SESSION) {
        const retryAfter = 120;
        state.floodUntilByNumber[session.number] = now + retryAfter * 1000;
        ctx.save();
        sendJson(res, 429, { error: "rate_limited", retryAfter }, { "retry-after": String(retryAfter) });
        return true;
      }
      session.transport = rawTransport;
      session.code = state.defaultVerifyCode;
      session.codeIssuedAt = now;
      session.codeExpiresAt = now + CODE_TTL_MS;
      session.nextResendAt = now + state.resendCooldownMs;
      session.resendCount += 1;
    }
    ctx.save();
    sendJson(res, 200, {
      id: session.id,
      number: session.number,
      allowedToRequestCode: session.captchaSolved,
      requestedInformation: session.captchaSolved ? [] : ["captcha"],
      verified: session.verified,
      transport: session.transport ?? null,
      nextSms: session.nextResendAt,
      nextCall: session.nextResendAt,
    });
    return true;
  }

  return false;
}

function handleRegistrationAndKeys(
  parsed: ParsedRequest,
  res: ServerResponse,
  ctx: EmulatorContext<SignalState>,
): boolean {
  const state = ctx.getState();

  if (parsed.method === "POST" && parsed.pathname === "/v1/registration") {
    const body = asRecord(parsed.body) ?? {};
    const sessionId = asString(body.sessionId);
    const recoveryPassword = asString(body.recoveryPassword);
    let number: string | undefined;
    let existingAci: string | undefined;

    if (sessionId) {
      const session = ownGet(state.sessions, sessionId);
      if (!session || !session.verified) {
        sendJson(res, 401, { error: "session_not_verified" });
        return true;
      }
      number = session.number;
      existingAci = ownGet(state.numberToAci, number);
    } else if (recoveryPassword) {
      const matchedSvr = Object.values(state.svr2).find((rec) => safeEqual(rec.recoveryPassword, recoveryPassword));
      if (!matchedSvr) {
        sendJson(res, 401, { error: "invalid_recovery_password" });
        return true;
      }
      number = matchedSvr.number;
      existingAci = matchedSvr.aci;
    } else {
      sendJson(res, 400, { error: "session_or_recovery_required" });
      return true;
    }

    const existingAccount = existingAci ? ownGet(state.accounts, existingAci) : undefined;
    const explicitPassword = asString(body.password);
    const explicitIdentityKey = asString(body.aciIdentityKey);
    const explicitPin = asString(body.pin);
    const explicitRegLock = asBoolean(body.registrationLock) ?? asBoolean(body.regLock);
    const explicitProfileName = asString(body.profileName) ?? asString(body.displayName);
    const explicitRegistrationId = asNumber(body.registrationId);

    let account: SignalAccountRecord;
    let registrationId: number;
    if (existingAccount) {
      if (explicitPassword !== undefined) {
        existingAccount.password = explicitPassword;
        const primaryIdx = existingAccount.devices.findIndex((d) => d.isPrimary);
        const primary = primaryIdx >= 0 ? existingAccount.devices[primaryIdx] : undefined;
        if (primary) existingAccount.devices[primaryIdx] = { ...primary, password: explicitPassword };
      }
      if (explicitIdentityKey !== undefined) existingAccount.identityKey = explicitIdentityKey;
      if (explicitProfileName !== undefined) existingAccount.profileName = explicitProfileName;
      if (explicitPin !== undefined) existingAccount.pin = explicitPin;
      if (explicitRegLock !== undefined) existingAccount.registrationLock = explicitRegLock;
      if (explicitRegistrationId !== undefined) {
        const primaryIdx = existingAccount.devices.findIndex((d) => d.isPrimary);
        const primary = primaryIdx >= 0 ? existingAccount.devices[primaryIdx] : undefined;
        if (primary) existingAccount.devices[primaryIdx] = { ...primary, registrationId: explicitRegistrationId };
      }
      registrationId = explicitRegistrationId ?? existingAccount.devices[0]?.registrationId ?? 1001;
      syncSvr2Record(state, existingAccount, explicitPin !== undefined);
      account = existingAccount;
    } else {
      const identityKey = explicitIdentityKey ?? randomToken("idkey_", 24);
      const password = explicitPassword ?? randomToken("sigpw_", 12);
      registrationId = explicitRegistrationId ?? 1001;
      account = addAccountToState(state, {
        aci: existingAci,
        number,
        password,
        profileName: explicitProfileName ?? number,
        identityKey,
        ...(explicitPin !== undefined ? { pin: explicitPin } : {}),
        registrationLock: explicitRegLock ?? false,
      });
      const primaryDevice = account.devices[0];
      if (primaryDevice) {
        account.devices[0] = { ...primaryDevice, registrationId };
      }
    }
    const signedPreKey = asRecord(body.aciSignedPreKey);
    const pqPreKey = asRecord(body.aciPqLastResortPreKey);
    if (signedPreKey) {
      account.preKeys["1"] = {
        deviceId: 1,
        registrationId,
        identityKey: account.identityKey,
        signedPreKey,
        ...(pqPreKey ? { pqPreKey } : {}),
        preKeys: [],
      };
    }
    ctx.save();
    sendJson(res, 200, {
      uuid: account.aci,
      aci: account.aci,
      pni: account.pni,
      number: account.number,
      deviceId: 1,
      password: account.password,
      storageCapable: true,
      registrationLock: account.registrationLock,
    });
    return true;
  }

  if (parsed.method === "PUT" && parsed.pathname === "/v2/keys") {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    const body = asRecord(parsed.body) ?? {};
    const identityKey = asString(body.aciIdentityKey) ?? asString(body.identityKey) ?? caller.account.identityKey;
    const signedPreKey = asRecord(body.aciSignedPreKey) ?? asRecord(body.signedPreKey) ?? { keyId: 1, publicKey: randomToken("spk_", 24) };
    const pqPreKey = asRecord(body.aciPqLastResortPreKey) ?? asRecord(body.pqPreKey);
    const rawPreKeys = Array.isArray(body.aciPreKeys)
      ? body.aciPreKeys
      : Array.isArray(body.preKeys)
        ? body.preKeys
        : [];
    const preKeys = rawPreKeys.map((item) => asRecord(item)).filter((item): item is Record<string, unknown> => item !== undefined);
    caller.account.identityKey = identityKey;
    caller.account.preKeys[String(caller.device.id)] = {
      deviceId: caller.device.id,
      registrationId: caller.device.registrationId,
      identityKey,
      signedPreKey,
      ...(pqPreKey ? { pqPreKey } : {}),
      preKeys,
    };
    ctx.save();
    sendJson(res, 200, { ok: true, aci: caller.account.aci, deviceId: caller.device.id, preKeyCount: preKeys.length });
    return true;
  }

  const keyGetMatch = /^\/v2\/keys\/([^/]+)(?:\/(\d+|\*))?$/.exec(parsed.pathname);
  if (parsed.method === "GET" && keyGetMatch?.[1]) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    const target = resolveAccountByIdentifier(state, decodeURIComponent(keyGetMatch[1]));
    if (!target) {
      sendJson(res, 404, { error: "account_not_found" });
      return true;
    }
    const rawDevice = keyGetMatch[2];
    const bundles = rawDevice && rawDevice !== "*"
      ? [ownGet(target.preKeys, rawDevice)].filter((item): item is SignalPreKeyBundle => item !== undefined)
      : Object.values(target.preKeys);
    const devices = bundles.map((bundle) => {
      const preKey = bundle.preKeys.shift();
      return {
        deviceId: bundle.deviceId,
        registrationId: bundle.registrationId,
        signedPreKey: bundle.signedPreKey,
        ...(bundle.pqPreKey ? { pqPreKey: bundle.pqPreKey } : {}),
        ...(preKey ? { preKey } : {}),
      };
    });
    ctx.save();
    sendJson(res, 200, { aci: target.aci, identityKey: target.identityKey, devices });
    return true;
  }

  return false;
}

function buildProfileResponse(account: SignalAccountRecord): Record<string, unknown> {
  return {
    ok: true,
    aci: account.aci,
    number: account.number,
    displayName: account.profileName,
    profileName: account.profileName,
    about: account.about,
    aboutEmoji: account.aboutEmoji,
    ...(account.avatar !== undefined ? { avatar: account.avatar } : {}),
    ...(account.username !== undefined ? { username: account.username } : {}),
  };
}

function pinStatusResponse(account: SignalAccountRecord): Record<string, unknown> {
  return {
    ok: true,
    aci: account.aci,
    pinSet: account.pin !== undefined,
    hasPin: account.pin !== undefined,
    registrationLock: account.registrationLock,
    regLock: account.registrationLock,
  };
}

function respondBlocklistUpdate(
  state: SignalState,
  sockets: SocketRegistry,
  ctx: EmulatorContext<SignalState>,
  caller: AuthenticatedCaller,
  res: ServerResponse,
  extra: Record<string, unknown>,
): void {
  const blocklist = [...caller.account.blocklist];
  deliverToAccount(state, sockets, ctx.namespace, caller.account, {
    type: "blocklist_updated",
    blocked: blocklist,
  }, caller.device.id);
  ctx.save();
  sendJson(res, 200, { ok: true, ...extra, blocklist });
}

function handleProfileAndPin(
  parsed: ParsedRequest,
  res: ServerResponse,
  ctx: EmulatorContext<SignalState>,
  sockets: SocketRegistry,
): boolean {
  const state = ctx.getState();

  if (parsed.pathname === "/v1/profile" && (parsed.method === "GET" || parsed.method === "PUT" || parsed.method === "PATCH")) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    if (parsed.method === "GET") {
      sendJson(res, 200, buildProfileResponse(caller.account));
      return true;
    }
    const body = asRecord(parsed.body) ?? {};
    const rawName = asString(body.displayName) ?? asString(body.profileName) ?? asString(body.name);
    if (rawName !== undefined) {
      const trimmed = rawName.trim();
      if (trimmed.length === 0) {
        sendJson(res, 400, { error: "invalid_display_name" });
        return true;
      }
      if (trimmed.length > MAX_DISPLAY_NAME_CHARS) {
        sendJson(res, 400, { error: "display_name_too_long", maxChars: MAX_DISPLAY_NAME_CHARS });
        return true;
      }
      caller.account.profileName = trimmed;
    }
    const rawAbout = asString(body.about);
    if (rawAbout !== undefined) {
      if (rawAbout.length > MAX_ABOUT_CHARS) {
        sendJson(res, 400, { error: "about_too_long", maxChars: MAX_ABOUT_CHARS });
        return true;
      }
      caller.account.about = rawAbout;
    }
    const rawEmoji = asString(body.aboutEmoji);
    if (rawEmoji !== undefined) {
      if (rawEmoji.length > MAX_ABOUT_EMOJI_CHARS) {
        sendJson(res, 400, { error: "about_emoji_too_long", maxChars: MAX_ABOUT_EMOJI_CHARS });
        return true;
      }
      caller.account.aboutEmoji = rawEmoji;
    }
    if ("avatar" in body) {
      const rawAvatar = asString(body.avatar);
      if (body.avatar === null || rawAvatar === "") {
        delete caller.account.avatar;
      } else if (rawAvatar !== undefined) {
        caller.account.avatar = rawAvatar;
      }
    }
    if ("username" in body) {
      const rawUsername = asString(body.username);
      if (body.username === null || rawUsername === "") {
        delete caller.account.username;
      } else if (rawUsername !== undefined) {
        const trimmed = rawUsername.trim();
        if (!USERNAME_RE.test(trimmed)) {
          sendJson(res, 400, { error: "invalid_username" });
          return true;
        }
        const lower = trimmed.toLowerCase();
        const taken = Object.values(state.accounts).some(
          (acc) => acc.aci !== caller.account.aci && acc.username?.toLowerCase() === lower,
        );
        if (taken) {
          sendJson(res, 409, { error: "username_taken" });
          return true;
        }
        caller.account.username = trimmed;
      }
    }
    syncSvr2Record(state, caller.account, false);
    const payload = buildProfileResponse(caller.account);
    deliverToAccount(state, sockets, ctx.namespace, caller.account, {
      type: "profile_updated",
      ...payload,
    }, caller.device.id);
    ctx.save();
    sendJson(res, 200, payload);
    return true;
  }

  if (parsed.pathname === "/v2/pin" && (parsed.method === "GET" || parsed.method === "PUT" || parsed.method === "DELETE")) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    if (parsed.method === "GET") {
      sendJson(res, 200, pinStatusResponse(caller.account));
      return true;
    }
    if (parsed.method === "DELETE") {
      const delBody = asRecord(parsed.body) ?? {};
      const delCurrentPin = asString(delBody.currentPin);
      if (delCurrentPin !== undefined && caller.account.pin !== undefined && !safeEqual(delCurrentPin, caller.account.pin)) {
        sendJson(res, 403, { error: "pin_mismatch" });
        return true;
      }
      delete caller.account.pin;
      caller.account.registrationLock = false;
      delete state.svr2[caller.account.number];
      ctx.save();
      sendJson(res, 200, pinStatusResponse(caller.account));
      return true;
    }
    const body = asRecord(parsed.body) ?? {};
    const nextPin = asString(body.pin);
    const currentPin = asString(body.currentPin);
    const nextRegLock = asBoolean(body.registrationLock) ?? asBoolean(body.regLock);
    if (nextPin === undefined && nextRegLock === undefined) {
      sendJson(res, 400, { error: "missing_pin_or_registration_lock" });
      return true;
    }
    if (currentPin !== undefined && caller.account.pin !== undefined && !safeEqual(currentPin, caller.account.pin)) {
      sendJson(res, 403, { error: "pin_mismatch" });
      return true;
    }
    if (nextPin !== undefined && nextPin.trim().length < MIN_PIN_CHARS) {
      sendJson(res, 400, { error: "invalid_pin", minChars: MIN_PIN_CHARS });
      return true;
    }
    const effectivePin = nextPin ?? caller.account.pin;
    if (nextRegLock === true && effectivePin === undefined) {
      sendJson(res, 400, { error: "pin_required_for_registration_lock" });
      return true;
    }
    if (nextPin !== undefined) caller.account.pin = nextPin;
    if (nextRegLock !== undefined) caller.account.registrationLock = nextRegLock;
    syncSvr2Record(state, caller.account, nextPin !== undefined);
    ctx.save();
    sendJson(res, 200, pinStatusResponse(caller.account));
    return true;
  }

  return false;
}

function handlePrivacyAndBlocklist(
  parsed: ParsedRequest,
  res: ServerResponse,
  ctx: EmulatorContext<SignalState>,
  sockets: SocketRegistry,
): boolean {
  const state = ctx.getState();

  if (parsed.pathname === "/v1/privacy" && (parsed.method === "GET" || parsed.method === "PUT" || parsed.method === "PATCH")) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    if (parsed.method === "GET") {
      sendJson(res, 200, { ok: true, ...caller.account.privacy });
      return true;
    }
    const body = asRecord(parsed.body) ?? {};
    const readReceipts = asBoolean(body.readReceipts);
    const typingIndicators = asBoolean(body.typingIndicators);
    const linkPreviews = asBoolean(body.linkPreviews);
    const sealedSender = asBoolean(body.sealedSender);
    const defaultDisappearingSeconds = asNumber(body.defaultDisappearingSeconds);
    const phoneNumberSharing = asString(body.phoneNumberSharing);
    if (defaultDisappearingSeconds !== undefined && !VALID_TIMER_SET.has(defaultDisappearingSeconds)) {
      sendJson(res, 400, { error: "invalid_expire_timer", allowed: SIGNAL_VALID_EXPIRE_TIMERS });
      return true;
    }
    if (phoneNumberSharing !== undefined && !VALID_PHONE_SHARING_SET.has(phoneNumberSharing.toLowerCase())) {
      sendJson(res, 400, { error: "invalid_phone_number_sharing" });
      return true;
    }
    if (readReceipts !== undefined) caller.account.privacy.readReceipts = readReceipts;
    if (typingIndicators !== undefined) caller.account.privacy.typingIndicators = typingIndicators;
    if (linkPreviews !== undefined) caller.account.privacy.linkPreviews = linkPreviews;
    if (sealedSender !== undefined) caller.account.privacy.sealedSender = sealedSender;
    if (defaultDisappearingSeconds !== undefined) caller.account.privacy.defaultDisappearingSeconds = defaultDisappearingSeconds;
    if (phoneNumberSharing !== undefined) caller.account.privacy.phoneNumberSharing = phoneNumberSharing;
    deliverToAccount(state, sockets, ctx.namespace, caller.account, {
      type: "privacy_updated",
      privacy: caller.account.privacy,
    }, caller.device.id);
    ctx.save();
    sendJson(res, 200, { ok: true, ...caller.account.privacy });
    return true;
  }

  if (parsed.pathname === "/v1/blocklist" && (parsed.method === "GET" || parsed.method === "POST")) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    if (parsed.method === "GET") {
      sendJson(res, 200, { ok: true, blocked: [...caller.account.blocklist] });
      return true;
    }
    const body = asRecord(parsed.body) ?? {};
    const target = (asString(body.aci) ?? asString(body.target) ?? asString(body.chat) ?? asString(body.identifier) ?? "").trim();
    if (!target) {
      sendJson(res, 400, { error: "missing_aci" });
      return true;
    }
    if (target === caller.account.aci) {
      sendJson(res, 400, { error: "cannot_block_self" });
      return true;
    }
    if (!caller.account.blocklist.includes(target)) {
      caller.account.blocklist.push(target);
    }
    respondBlocklistUpdate(state, sockets, ctx, caller, res, { aci: target, blocked: true });
    return true;
  }

  const unblockMatch = /^\/v1\/blocklist\/([^/]+)$/.exec(parsed.pathname);
  if (parsed.method === "DELETE" && unblockMatch?.[1]) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    const target = decodeURIComponent(unblockMatch[1]);
    const idx = caller.account.blocklist.indexOf(target);
    const removed = idx >= 0;
    if (removed) caller.account.blocklist.splice(idx, 1);
    respondBlocklistUpdate(state, sockets, ctx, caller, res, { aci: target, blocked: false, removed });
    return true;
  }

  return false;
}

function deliverProvisioningEnvelope(
  state: SignalState,
  sockets: SocketRegistry,
  namespace: string,
  uuid: string,
  primaryAccount: SignalAccountRecord,
  envelopeBody: string,
  explicitCode?: string,
): { readonly ok: boolean; readonly verificationCode?: string } {
  const socketKey = `${namespace}:${uuid}`;
  const waiting = sockets.provisioning.get(socketKey);
  if (!waiting || !waiting.ws.isOpen) return { ok: false };
  const verificationCode = explicitCode ?? randomToken("devcode_", 10);
  state.provisioningTickets[verificationCode] = {
    code: verificationCode,
    primaryAci: primaryAccount.aci,
    uuid,
    used: false,
    createdAt: Date.now(),
  };
  waiting.delivered = true;
  sendWsJson(waiting.ws, {
    type: "provisioning_envelope",
    uuid,
    body: envelopeBody,
    verificationCode,
    provisioningCode: verificationCode,
    aci: primaryAccount.aci,
    primaryAci: primaryAccount.aci,
    number: primaryAccount.number,
  });
  return { ok: true, verificationCode };
}

function handleProvisioningAndDevices(
  parsed: ParsedRequest,
  res: ServerResponse,
  ctx: EmulatorContext<SignalState>,
  sockets: SocketRegistry,
): boolean {
  const state = ctx.getState();

  const provMatch = /^\/v1\/provisioning\/([^/]+)$/.exec(parsed.pathname);
  if (parsed.method === "GET" && provMatch?.[1]) {
    const uuid = decodeURIComponent(provMatch[1]);
    const ticket = Object.values(state.provisioningTickets).find((item) => item.uuid === uuid && !item.used);
    if (!ticket) {
      sendJson(res, 404, { error: "provisioning_pending" });
      return true;
    }
    const primary = ownGet(state.accounts, ticket.primaryAci);
    sendJson(res, 200, {
      ok: true,
      uuid,
      verificationCode: ticket.code,
      provisioningCode: ticket.code,
      aci: ticket.primaryAci,
      primaryAci: ticket.primaryAci,
      ...(primary ? { number: primary.number } : {}),
    });
    return true;
  }
  if (parsed.method === "PUT" && provMatch?.[1]) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    if (!caller.device.isPrimary) {
      sendJson(res, 403, { error: "primary_device_required" });
      return true;
    }
    const uuid = decodeURIComponent(provMatch[1]);
    const body = asRecord(parsed.body) ?? {};
    const envelopeBody = asString(body.body) ?? "";
    if (!envelopeBody) {
      sendJson(res, 400, { error: "missing_provision_envelope" });
      return true;
    }
    const explicitCode = asString(body.verificationCode);
    const result = deliverProvisioningEnvelope(state, sockets, ctx.namespace, uuid, caller.account, envelopeBody, explicitCode);
    if (!result.ok) {
      sendJson(res, 404, { error: "provisioning_address_not_found" });
      return true;
    }
    ctx.save();
    sendJson(res, 200, { ok: true, uuid, delivered: true, verificationCode: result.verificationCode });
    return true;
  }

  if (parsed.method === "GET" && parsed.pathname === "/v1/devices") {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    sendJson(res, 200, {
      devices: caller.account.devices.map((device) => ({
        id: device.id,
        name: device.name,
        isPrimary: device.isPrimary,
        created: device.created,
        lastSeen: device.lastSeen,
      })),
    });
    return true;
  }

  const deviceLinkMatch = /^\/v1\/devices\/([^/]+)$/.exec(parsed.pathname);
  if (parsed.method === "PUT" && deviceLinkMatch?.[1]) {
    const code = decodeURIComponent(deviceLinkMatch[1]);
    const ticket = ownGet(state.provisioningTickets, code);
    if (!ticket || ticket.used) {
      sendJson(res, 403, { error: "invalid_device_link_code" });
      return true;
    }
    const primary = ownGet(state.accounts, ticket.primaryAci);
    if (!primary) {
      sendJson(res, 404, { error: "account_not_found" });
      return true;
    }
    const body = asRecord(parsed.body) ?? {};
    const name = asString(body.name)?.trim() || "Linked Device";
    const password = asString(body.password) ?? primary.password;
    const registrationId = asNumber(body.registrationId) ?? (1000 + primary.devices.length + 1);
    const nextId = Math.max(...primary.devices.map((item) => item.id), 1) + 1;
    const now = Date.now();
    const device: SignalDeviceRecord = {
      id: nextId,
      name,
      isPrimary: false,
      created: now,
      lastSeen: now,
      registrationId,
      password,
    };
    primary.devices.push(device);
    ticket.used = true;
    deliverToAccount(state, sockets, ctx.namespace, primary, {
      type: "device_linked",
      device: { id: device.id, name: device.name, isPrimary: false, created: device.created },
    }, device.id);
    ctx.save();
    sendJson(res, 200, {
      deviceId: device.id,
      aci: primary.aci,
      pni: primary.pni,
      number: primary.number,
      name: device.name,
      password: device.password,
    });
    return true;
  }

  if (parsed.method === "DELETE" && deviceLinkMatch?.[1]) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    const rawId = decodeURIComponent(deviceLinkMatch[1]);
    const targetId = /^\d+$/.test(rawId) ? Number(rawId) : Number.NaN;
    if (!Number.isInteger(targetId) || targetId < 1) {
      sendJson(res, 400, { error: "invalid_device_id" });
      return true;
    }
    if (targetId === 1) {
      sendJson(res, 403, { error: "cannot_unlink_primary" });
      return true;
    }
    if (!caller.device.isPrimary && caller.device.id !== targetId) {
      sendJson(res, 403, { error: "primary_device_required" });
      return true;
    }
    const idx = caller.account.devices.findIndex((item) => item.id === targetId);
    if (idx < 0) {
      sendJson(res, 404, { error: "device_not_found" });
      return true;
    }
    caller.account.devices.splice(idx, 1);
    delete caller.account.preKeys[String(targetId)];
    for (const entry of [...sockets.chat]) {
      if (entry.namespace === ctx.namespace && entry.aci === caller.account.aci && entry.deviceId === targetId) {
        entry.ws.close(4401, "device_unlinked");
        sockets.chat.delete(entry);
      }
    }
    deliverToAccount(state, sockets, ctx.namespace, caller.account, {
      type: "device_unlinked",
      deviceId: targetId,
    });
    ctx.save();
    sendJson(res, 200, { ok: true, unlinkedDeviceId: targetId });
    return true;
  }

  return false;
}

function handleMigrationAndBackup(
  parsed: ParsedRequest,
  res: ServerResponse,
  ctx: EmulatorContext<SignalState>,
): boolean {
  const state = ctx.getState();

  if (parsed.method === "POST" && parsed.pathname === "/v1/svr2/restore") {
    const body = asRecord(parsed.body) ?? {};
    const number = asString(body.number);
    const aci = asString(body.aci);
    const pin = asString(body.pin);
    if ((!number && !aci) || pin === undefined) {
      sendJson(res, 400, { error: "missing_identifier_or_pin" });
      return true;
    }
    const record = number
      ? ownGet(state.svr2, number)
      : Object.values(state.svr2).find((item) => item.aci === aci);
    if (!record) {
      sendJson(res, 404, { error: "svr2_not_found" });
      return true;
    }
    if (record.triesRemaining <= 0) {
      sendJson(res, 423, { error: "pin_locked", triesRemaining: 0 });
      return true;
    }
    if (!safeEqual(pin, record.pin)) {
      record.triesRemaining = Math.max(0, record.triesRemaining - 1);
      ctx.save();
      const locked = record.triesRemaining === 0;
      sendJson(res, locked ? 423 : 403, {
        error: locked ? "pin_locked" : "pin_mismatch",
        triesRemaining: record.triesRemaining,
      });
      return true;
    }
    record.triesRemaining = DEFAULT_SIGNAL_MAX_PIN_TRIES;
    ctx.save();
    const account = ownGet(state.accounts, record.aci);
    sendJson(res, 200, {
      ok: true,
      aci: record.aci,
      number: record.number,
      triesRemaining: record.triesRemaining,
      recoveryPassword: record.recoveryPassword,
      ...(account ? { password: account.password, profile: { name: account.profileName, displayName: account.profileName, number: account.number } } : {}),
      backup: record.backup,
    });
    return true;
  }

  if (parsed.method === "POST" && parsed.pathname === "/v1/transfer/session") {
    const body = asRecord(parsed.body) ?? {};
    const caller = authenticateRequest(state, parsed.headers, parsed.url);
    const sourceAci = caller?.account.aci ?? asString(body.sourceAci) ?? "aci:source";
    const id = `xfer_${String(++state.seq)}_${randomToken("", 6)}`;
    const sasCode = asString(body.sasCode) ?? String(100_000 + ((state.seq * 7919) % 900_000));
    const payload = asRecord(body.payload) ?? {
      profile: { aci: sourceAci, name: caller?.account.profileName ?? "Transferred User" },
      contacts: [],
      groups: Object.values(state.groups),
      messages: state.messages.filter((m) => m.sourceAci === sourceAci || m.destination === sourceAci),
    };
    const createdAt = Date.now();
    const session: SignalTransferSession = {
      id,
      sourceAci,
      sasCode,
      confirmed: false,
      aborted: false,
      delivered: false,
      payload,
      createdAt,
      expiresAt: createdAt + TRANSFER_TTL_MS,
    };
    state.transfers[id] = session;
    ctx.save();
    sendJson(res, 200, { id, sasCode, status: "pending", expiresAt: session.expiresAt });
    return true;
  }

  const confirmMatch = /^\/v1\/transfer\/([^/]+)\/confirm$/.exec(parsed.pathname);
  if (parsed.method === "POST" && confirmMatch?.[1]) {
    const session = requireActiveTransfer(state, confirmMatch[1], res);
    if (!session) return true;
    if (Date.now() > session.expiresAt) {
      sendJson(res, 410, { error: "transfer_expired" });
      return true;
    }
    const body = asRecord(parsed.body) ?? {};
    const matched = asBoolean(body.matched);
    const sasCode = asString(body.sasCode);
    const sasMismatch = sasCode !== undefined && !safeEqual(sasCode, session.sasCode);
    const missingBoth = sasCode === undefined && matched !== true;
    if (matched === false || sasMismatch || missingBoth) {
      session.aborted = true;
      ctx.save();
      sendJson(res, 409, { error: "sas_mismatch", code: "sas_mismatch", aborted: true });
      return true;
    }
    session.confirmed = true;
    ctx.save();
    sendJson(res, 200, { id: session.id, status: "confirmed" });
    return true;
  }

  const payloadMatch = /^\/v1\/transfer\/([^/]+)\/payload$/.exec(parsed.pathname);
  if (parsed.method === "GET" && payloadMatch?.[1]) {
    const session = requireActiveTransfer(state, payloadMatch[1], res);
    if (!session) return true;
    if (!session.confirmed) {
      sendJson(res, 403, { error: "transfer_not_confirmed" });
      return true;
    }
    session.delivered = true;
    ctx.save();
    const sourceAccount = ownGet(state.accounts, session.sourceAci);
    sendJson(res, 200, {
      id: session.id,
      aci: session.sourceAci,
      sourceAci: session.sourceAci,
      ...(sourceAccount ? { password: sourceAccount.password, profile: { name: sourceAccount.profileName, displayName: sourceAccount.profileName, phone: sourceAccount.number } } : {}),
      payload: session.payload,
    });
    return true;
  }

  if (parsed.method === "POST" && parsed.pathname === "/v1/backup/verify") {
    const body = asRecord(parsed.body) ?? {};
    const passphrase = asString(body.passphrase);
    if (!passphrase) {
      sendJson(res, 400, { error: "missing_passphrase" });
      return true;
    }
    const ensureBackupAccount = (restoredObj: Record<string, unknown>): { readonly aci: string; readonly password: string } => {
      const profileRec = asRecord(restoredObj.profile);
      const rawAci = asString(restoredObj.aci) ?? asString(profileRec?.aci);
      const existing = rawAci ? resolveAccountByIdentifier(state, rawAci) : undefined;
      if (existing) return { aci: existing.aci, password: existing.password };
      const created = addAccountToState(state, {
        ...(rawAci ? { aci: rawAci } : {}),
        number: asString(profileRec?.phone) ?? `+1555${String(1000000 + (++state.seq)).slice(-7)}`,
        profileName: asString(profileRec?.name) ?? asString(profileRec?.displayName) ?? "Restored Backup",
      });
      ctx.save();
      return { aci: created.aci, password: created.password };
    };
    const backupId = asString(body.backupId);
    if (backupId) {
      const stored = ownGet(state.backups, backupId);
      if (!stored) {
        sendJson(res, 404, { error: "backup_not_found" });
        return true;
      }
      const providedMac = asString(body.mac) ?? stored.mac;
      const expectedMac = computeBackupMac(passphrase, stored.payload);
      if (!safeEqual(passphrase, stored.passphrase) || !safeEqual(providedMac, expectedMac)) {
        sendJson(res, 403, { error: "backup_corrupt" });
        return true;
      }
      const identity = ensureBackupAccount(stored.restored);
      sendJson(res, 200, { ok: true, verified: true, backupId: stored.id, ...identity, restored: stored.restored });
      return true;
    }
    const payload = asString(body.payload);
    const mac = asString(body.mac);
    if (!payload || !mac) {
      sendJson(res, 400, { error: "missing_backup_payload_or_mac" });
      return true;
    }
    const expectedMac = computeBackupMac(passphrase, payload);
    if (!safeEqual(mac, expectedMac)) {
      sendJson(res, 403, { error: "backup_corrupt" });
      return true;
    }
    let restored: unknown;
    try {
      restored = JSON.parse(payload);
    } catch {
      sendJson(res, 403, { error: "backup_corrupt" });
      return true;
    }
    const restoredRec = asRecord(restored);
    const identity = restoredRec ? ensureBackupAccount(restoredRec) : undefined;
    sendJson(res, 200, { ok: true, verified: true, ...(identity ?? {}), restored });
    return true;
  }

  return false;
}

function handleMessagingAndSafety(
  parsed: ParsedRequest,
  res: ServerResponse,
  ctx: EmulatorContext<SignalState>,
  sockets: SocketRegistry,
): boolean {
  const state = ctx.getState();

  const safetyGetMatch = /^\/v1\/safety-number\/([^/]+)$/.exec(parsed.pathname);
  if (parsed.method === "GET" && safetyGetMatch?.[1]) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    const peerAci = decodeURIComponent(safetyGetMatch[1]);
    const peer = resolveAccountByIdentifier(state, peerAci);
    const resolvedPeerAci = peer?.aci ?? peerAci;
    const mismatch = ownGet(caller.account.safetyMismatches, resolvedPeerAci) ?? ownGet(caller.account.safetyMismatches, peerAci);
    const peerKey = mismatch?.identityKey ?? peer?.identityKey ?? resolvedPeerAci;
    const safetyNumber = mismatch?.safetyNumber
      ?? computeSafetyNumber(caller.account.aci, caller.account.identityKey, resolvedPeerAci, peerKey);
    const fingerprint = createHash("sha256").update(safetyNumber, "utf8").digest("hex").slice(0, 32);
    sendJson(res, 200, {
      ok: true,
      peerAci: resolvedPeerAci,
      remoteIdentityKey: peerKey,
      digits60: safetyNumber,
      safetyNumber,
      fingerprint,
      state: mismatch ? "changed" : "verified",
    });
    return true;
  }

  const ackMatch = /^\/v1\/safety-number\/([^/]+)\/acknowledge$/.exec(parsed.pathname);
  if (parsed.method === "POST" && ackMatch?.[1]) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    const peerAci = decodeURIComponent(ackMatch[1]);
    delete caller.account.safetyMismatches[peerAci];
    ctx.save();
    sendJson(res, 200, { ok: true, peerAci, safetyState: "verified" });
    return true;
  }

  const msgMatch = /^\/v1\/messages\/([^/]+)$/.exec(parsed.pathname);
  if (parsed.method === "PUT" && msgMatch?.[1]) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    const destination = decodeURIComponent(msgMatch[1]);
    const body = asRecord(parsed.body) ?? {};
    const rawType = asString(body.type) ?? "data";
    if (rawType !== "data" && rawType !== "receipt" && rawType !== "typing") {
      sendJson(res, 400, { error: "invalid_message_type" });
      return true;
    }
    const textBody = asString(body.body) ?? asString(body.text);
    if (textBody !== undefined && textBody.length > MAX_MESSAGE_CHARS) {
      sendJson(res, 400, { error: "message_too_long", maxChars: MAX_MESSAGE_CHARS });
      return true;
    }
    const expireTimer = asNumber(body.expireTimer);
    if (expireTimer !== undefined && !VALID_TIMER_SET.has(expireTimer)) {
      sendJson(res, 400, { error: "invalid_expire_timer", allowed: SIGNAL_VALID_EXPIRE_TIMERS });
      return true;
    }

    const groupId = asString(body.groupId) ?? (ownGet(state.groups, destination) ? destination : undefined);
    let recipientAccounts: SignalAccountRecord[] = [];
    if (groupId) {
      const group = ownGet(state.groups, groupId);
      if (!group) {
        sendJson(res, 404, { error: "group_not_found" });
        return true;
      }
      if (!group.members.some((member) => member.aci === caller.account.aci)) {
        sendJson(res, 403, { error: "not_group_member" });
        return true;
      }
      recipientAccounts = group.members
        .filter((member) => member.aci !== caller.account.aci)
        .map((member) => ownGet(state.accounts, member.aci))
        .filter((acc): acc is SignalAccountRecord => acc !== undefined);
    } else {
      const peer = resolveAccountByIdentifier(state, destination);
      if (caller.account.blocklist.includes(destination) || (peer && caller.account.blocklist.includes(peer.aci))) {
        sendJson(res, 403, { error: "recipient_blocked", code: "recipient_blocked" });
        return true;
      }
      if (peer) recipientAccounts = [peer];
    }

    const changedPeers: { readonly aci: string; readonly identityKey: string; readonly safetyNumber: string }[] = [];
    const expectedIdentityKey = asString(body.expectedIdentityKey);
    const targetsToCheck = recipientAccounts.length > 0 ? recipientAccounts.map((acc) => acc.aci) : [destination];
    for (const targetAci of targetsToCheck) {
      const mismatch = ownGet(caller.account.safetyMismatches, targetAci);
      if (mismatch) {
        changedPeers.push({
          aci: mismatch.peerAci,
          identityKey: mismatch.identityKey,
          safetyNumber: mismatch.safetyNumber,
        });
        continue;
      }
      const peerAccount = ownGet(state.accounts, targetAci);
      if (expectedIdentityKey && peerAccount && !safeEqual(expectedIdentityKey, peerAccount.identityKey)) {
        changedPeers.push({
          aci: peerAccount.aci,
          identityKey: peerAccount.identityKey,
          safetyNumber: computeSafetyNumber(caller.account.aci, caller.account.identityKey, peerAccount.aci, peerAccount.identityKey),
        });
      }
    }
    if (changedPeers.length > 0) {
      sendJson(res, 409, {
        error: "mismatched_identity",
        code: "mismatched_identity",
        mismatchedDevices: [],
        staleDevices: [],
        changedPeers,
      });
      return true;
    }

    const timestamp = asNumber(body.timestamp) ?? Date.now();
    const seq = ++state.seq;
    const rawAttachments = resolveMessageAttachments(state, body.attachments);
    const meta = parseReceiptAndTyping(body);

    const record = buildSignalMessageRecord({
      seq,
      type: rawType,
      sourceAci: caller.account.aci,
      sourceDeviceId: caller.device.id,
      destination,
      ...(groupId ? { groupId } : {}),
      timestamp,
      body,
      ...(textBody !== undefined ? { textBody } : {}),
      ...(expireTimer !== undefined ? { expireTimer } : {}),
      ...(rawAttachments ? { attachments: rawAttachments } : {}),
      ...meta,
    });
    state.messages.push(record);

    const envelopeFrame = buildDeliveryFrame(record);
    const deliverableRecipients = groupId
      ? recipientAccounts
      : recipientAccounts.filter((recipient) => !recipient.blocklist.includes(caller.account.aci));
    for (const recipient of deliverableRecipients) {
      deliverToAccount(state, sockets, ctx.namespace, recipient, envelopeFrame);
    }
    const needsSync = caller.account.devices.length > 1;
    if (needsSync) {
      deliverToAccount(state, sockets, ctx.namespace, caller.account, buildDeliveryFrame(record, {
        id: `${record.id}-sync`,
        sync: true,
      }), caller.device.id);
    }
    ctx.save();
    sendJson(res, 200, {
      id: record.id,
      timestamp: record.timestamp,
      destination,
      needsSync,
      recipients: recipientAccounts.map((acc) => acc.aci),
      ...(rawAttachments ? { attachments: rawAttachments } : {}),
    });
    return true;
  }

  return false;
}

function notifyGroupMembers(
  state: SignalState,
  sockets: SocketRegistry,
  namespace: string,
  acis: Iterable<string>,
  group: SignalGroupRecord,
  action: "created" | "updated" | "left",
): void {
  for (const aci of acis) {
    const acc = ownGet(state.accounts, aci);
    if (acc) {
      deliverToAccount(state, sockets, namespace, acc, {
        type: "group_update",
        groupId: group.id,
        revision: group.revision,
        action,
        group,
      });
    }
  }
}

function requireGroupMember(
  state: SignalState,
  rawGroupId: string,
  caller: AuthenticatedCaller,
  res: ServerResponse,
): { readonly group: SignalGroupRecord; readonly callerMember: SignalGroupMember } | undefined {
  const group = ownGet(state.groups, decodeURIComponent(rawGroupId));
  if (!group) {
    sendJson(res, 404, { error: "group_not_found" });
    return undefined;
  }
  const callerMember = group.members.find((member) => member.aci === caller.account.aci);
  if (!callerMember) {
    sendJson(res, 403, { error: "not_group_member" });
    return undefined;
  }
  return { group, callerMember };
}

function handleGroupInviteRoutes(
  parsed: ParsedRequest,
  res: ServerResponse,
  ctx: EmulatorContext<SignalState>,
  sockets: SocketRegistry,
): boolean {
  const state = ctx.getState();

  const inviteLinkMatch = /^\/v2\/groups\/([^/]+)\/invite-link$/.exec(parsed.pathname);
  if (parsed.method === "POST" && inviteLinkMatch?.[1]) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    const found = requireGroupMember(state, inviteLinkMatch[1], caller, res);
    if (!found) return true;
    const { group, callerMember } = found;
    if (group.announceOnly && callerMember.role !== "admin") {
      sendJson(res, 403, { error: "admin_required" });
      return true;
    }
    const body = asRecord(parsed.body) ?? {};
    const enabled = asBoolean(body.enabled) ?? true;
    const reset = asBoolean(body.reset) === true;
    const requiresApproval = asBoolean(body.requiresApproval);
    if (!enabled) {
      delete group.inviteLink;
      delete group.inviteToken;
      group.inviteLinkRequiresApproval = false;
    } else {
      if (reset || !group.inviteToken || !group.inviteLink) {
        const token = randomToken("grp_", 16);
        group.inviteToken = token;
        group.inviteLink = `https://signal.group/#${token}`;
      }
      if (requiresApproval !== undefined) group.inviteLinkRequiresApproval = requiresApproval;
    }
    group.revision += 1;
    notifyGroupMembers(state, sockets, ctx.namespace, group.members.map((m) => m.aci), group, "updated");
    ctx.save();
    sendJson(res, 200, {
      ok: true,
      groupId: group.id,
      revision: group.revision,
      enabled: group.inviteLink !== undefined,
      requiresApproval: group.inviteLinkRequiresApproval === true,
      inviteLink: group.inviteLink ?? null,
      group,
    });
    return true;
  }

  if (parsed.method === "POST" && parsed.pathname === "/v2/groups/join") {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    const body = asRecord(parsed.body) ?? {};
    const rawLink = (asString(body.inviteLink) ?? asString(body.link) ?? asString(body.url) ?? asString(body.token) ?? "").trim();
    if (!rawLink) {
      sendJson(res, 400, { error: "missing_invite_link" });
      return true;
    }
    const hashIdx = rawLink.indexOf("#");
    const candidateToken = hashIdx >= 0 ? rawLink.slice(hashIdx + 1).trim() : rawLink;
    const group = Object.values(state.groups).find(
      (item) => (item.inviteToken !== undefined && safeEqual(item.inviteToken, candidateToken))
        || (item.inviteLink !== undefined && safeEqual(item.inviteLink, rawLink)),
    );
    if (!group) {
      sendJson(res, 404, { error: "invalid_invite_link" });
      return true;
    }
    if (!group.members.some((m) => m.aci === caller.account.aci)) {
      group.members.push({ aci: caller.account.aci, role: "member", joinedAt: Date.now() });
      group.revision += 1;
      notifyGroupMembers(state, sockets, ctx.namespace, group.members.map((m) => m.aci), group, "updated");
      ctx.save();
    }
    sendJson(res, 200, { ...group, ok: true, joined: true, group });
    return true;
  }

  return false;
}

function handleGroupsAndAttachments(
  parsed: ParsedRequest,
  res: ServerResponse,
  ctx: EmulatorContext<SignalState>,
  sockets: SocketRegistry,
): boolean {
  if (handleGroupInviteRoutes(parsed, res, ctx, sockets)) return true;
  const state = ctx.getState();

  if (parsed.method === "POST" && parsed.pathname === "/v2/groups") {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    const body = asRecord(parsed.body) ?? {};
    const title = asString(body.title)?.trim() ?? "";
    if (!title) {
      sendJson(res, 400, { error: "missing_group_title" });
      return true;
    }
    const disappearingTimer = asNumber(body.disappearingTimer) ?? asNumber(body.disappearingSeconds) ?? 0;
    if (!VALID_TIMER_SET.has(disappearingTimer)) {
      sendJson(res, 400, { error: "invalid_expire_timer", allowed: SIGNAL_VALID_EXPIRE_TIMERS });
      return true;
    }
    const now = Date.now();
    const requestedMembers = asStringArray(body.members) ?? [];
    const memberSet = new Set<string>([caller.account.aci, ...requestedMembers]);
    const members: SignalGroupMember[] = [...memberSet].map((aci) => ({
      aci,
      role: aci === caller.account.aci ? "admin" : "member",
      joinedAt: now,
    }));
    const id = `group:${String(++state.seq)}_${randomToken("", 6)}`;
    const group: SignalGroupRecord = {
      id,
      title,
      description: asString(body.description) ?? "",
      revision: 1,
      disappearingTimer,
      announceOnly: asBoolean(body.announceOnly) === true || asBoolean(body.adminOnly) === true,
      members,
      createdAt: now,
    };
    state.groups[id] = group;
    notifyGroupMembers(state, sockets, ctx.namespace, members.map((m) => m.aci), group, "created");
    ctx.save();
    sendJson(res, 200, group);
    return true;
  }

  const groupMatch = /^\/v2\/groups\/([^/]+)$/.exec(parsed.pathname);
  if (groupMatch?.[1] && (parsed.method === "GET" || parsed.method === "PATCH")) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    const found = requireGroupMember(state, groupMatch[1], caller, res);
    if (!found) return true;
    const { group, callerMember } = found;
    if (parsed.method === "GET") {
      sendJson(res, 200, group);
      return true;
    }
    const body = asRecord(parsed.body) ?? {};
    const leave = asBoolean(body.leave) === true;
    const addMembers = asStringArray(body.addMembers) ?? [];
    const removeMembers = asStringArray(body.removeMembers) ?? [];
    const singlePromote = asString(body.promoteAdmin);
    const singleDemote = asString(body.demoteAdmin);
    const promoteAdmins = [...(asStringArray(body.promoteAdmins) ?? []), ...(singlePromote ? [singlePromote] : [])];
    const demoteAdmins = [...(asStringArray(body.demoteAdmins) ?? []), ...(singleDemote ? [singleDemote] : [])];
    const title = asString(body.title);
    const description = asString(body.description);
    const disappearingTimer = asNumber(body.disappearingTimer) ?? asNumber(body.disappearingSeconds);
    const announceOnly = asBoolean(body.announceOnly) ?? asBoolean(body.adminOnly);

    const requiresAdmin = removeMembers.length > 0
      || promoteAdmins.length > 0
      || demoteAdmins.length > 0
      || announceOnly !== undefined
      || (group.announceOnly && (title !== undefined || description !== undefined || disappearingTimer !== undefined || addMembers.length > 0));
    if (requiresAdmin && callerMember.role !== "admin") {
      sendJson(res, 403, { error: "admin_required" });
      return true;
    }
    if (disappearingTimer !== undefined && !VALID_TIMER_SET.has(disappearingTimer)) {
      sendJson(res, 400, { error: "invalid_expire_timer", allowed: SIGNAL_VALID_EXPIRE_TIMERS });
      return true;
    }

    const notifyAcis = new Set<string>(group.members.map((m) => m.aci));
    if (title !== undefined) group.title = title;
    if (description !== undefined) group.description = description;
    if (disappearingTimer !== undefined) group.disappearingTimer = disappearingTimer;
    if (announceOnly !== undefined) group.announceOnly = announceOnly;
    const now = Date.now();
    for (const aci of addMembers) {
      if (!group.members.some((m) => m.aci === aci)) {
        group.members.push({ aci, role: "member", joinedAt: now });
        notifyAcis.add(aci);
      }
    }
    for (const aci of promoteAdmins) {
      const m = group.members.find((item) => item.aci === aci);
      if (m) m.role = "admin";
    }
    for (const aci of demoteAdmins) {
      const m = group.members.find((item) => item.aci === aci);
      if (m) m.role = "member";
    }
    for (const aci of removeMembers) {
      const idx = group.members.findIndex((item) => item.aci === aci);
      if (idx >= 0) group.members.splice(idx, 1);
    }
    if (leave) {
      const idx = group.members.findIndex((item) => item.aci === caller.account.aci);
      if (idx >= 0) group.members.splice(idx, 1);
    }
    group.revision += 1;
    notifyGroupMembers(state, sockets, ctx.namespace, notifyAcis, group, leave ? "left" : "updated");
    ctx.save();
    sendJson(res, 200, group);
    return true;
  }

  if (parsed.method === "POST" && parsed.pathname === "/v1/attachments") {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    const contentTypeHeader = ownGet(parsed.headers, "content-type") ?? "application/octet-stream";
    let bytes: Buffer;
    let contentType = contentTypeHeader.split(";")[0]?.trim() || "application/octet-stream";
    let filename: string | undefined;

    if (contentType === "application/json") {
      const body = asRecord(parsed.body) ?? {};
      const dataBase64 = asString(body.data) ?? asString(body.base64);
      if (dataBase64 === undefined) {
        sendJson(res, 400, { error: "missing_attachment_data" });
        return true;
      }
      bytes = Buffer.from(dataBase64, "base64");
      contentType = asString(body.contentType) ?? asString(body.mime) ?? "application/octet-stream";
      filename = asString(body.filename) ?? asString(body.fileName);
    } else {
      bytes = parsed.rawBytes;
      filename = parsed.query.filename;
    }

    if (bytes.byteLength > state.maxAttachmentBytes) {
      sendJson(res, 413, { error: "attachment_too_large", maxBytes: state.maxAttachmentBytes });
      return true;
    }
    const id = `att_${String(++state.seq)}_${randomToken("", 6)}`;
    const digest = createHash("sha256").update(bytes).digest("hex");
    const record: SignalAttachmentRecord = {
      id,
      contentType,
      ...(filename ? { filename } : {}),
      size: bytes.byteLength,
      digest,
      dataBase64: bytes.toString("base64"),
      uploadedBy: caller.account.aci,
      createdAt: Date.now(),
    };
    state.attachments[id] = record;
    ctx.save();
    sendJson(res, 200, {
      id: record.id,
      size: record.size,
      contentType: record.contentType,
      ...(record.filename ? { filename: record.filename } : {}),
      digest: record.digest,
    });
    return true;
  }

  const attGetMatch = /^\/v1\/attachments\/([^/]+)$/.exec(parsed.pathname);
  if (parsed.method === "GET" && attGetMatch?.[1]) {
    const caller = requireAuthenticatedCaller(state, parsed, res);
    if (!caller) return true;
    const id = decodeURIComponent(attGetMatch[1]);
    const attachment = ownGet(state.attachments, id);
    if (!attachment) {
      sendJson(res, 404, { error: "attachment_not_found" });
      return true;
    }
    const formatParam = parsed.query.format?.toLowerCase();
    const acceptHeader = (ownGet(parsed.headers, "accept") ?? "").toLowerCase();
    const wantsJson = formatParam === "json"
      || (formatParam !== "binary" && acceptHeader.includes("application/json"));
    if (wantsJson) {
      sendJson(res, 200, {
        id: attachment.id,
        mime: attachment.contentType,
        contentType: attachment.contentType,
        ...(attachment.filename ? { fileName: attachment.filename, filename: attachment.filename } : {}),
        size: attachment.size,
        digest: attachment.digest,
        base64: attachment.dataBase64,
      });
      return true;
    }
    const bytes = Buffer.from(attachment.dataBase64, "base64");
    sendBytes(res, 200, bytes, attachment.contentType);
    return true;
  }

  return false;
}

function handleSignalControlConfigAndSeed(
  parsed: ParsedRequest,
  res: ServerResponse,
  ctx: EmulatorContext<SignalState>,
): boolean {
  const state = ctx.getState();

  if (parsed.method === "POST" && parsed.pathname === "/__control/config") {
    const reqCaptcha = asBoolean(parsed.params.requireCaptcha);
    if (reqCaptcha !== undefined) state.requireCaptcha = reqCaptcha;
    const code = asString(parsed.params.defaultVerifyCode);
    if (code !== undefined) state.defaultVerifyCode = code;
    const cooldown = asNumber(parsed.params.resendCooldownMs);
    if (cooldown !== undefined) state.resendCooldownMs = cooldown;
    const maxAtt = asNumber(parsed.params.maxAttachmentBytes);
    if (maxAtt !== undefined) state.maxAttachmentBytes = maxAtt;
    const floodNumber = asString(parsed.params.floodNumber);
    const floodUntil = asNumber(parsed.params.floodUntil);
    if (floodNumber && floodUntil !== undefined) {
      state.floodUntilByNumber[floodNumber] = floodUntil;
    }
    const expireSessionId = asString(parsed.params.expireSessionId);
    if (expireSessionId) {
      const sess = ownGet(state.sessions, expireSessionId);
      if (sess) sess.codeExpiresAt = Date.now() - 1_000;
    }
    ctx.save();
    sendJson(res, 200, {
      ok: true,
      requireCaptcha: state.requireCaptcha,
      defaultVerifyCode: state.defaultVerifyCode,
      resendCooldownMs: state.resendCooldownMs,
      maxAttachmentBytes: state.maxAttachmentBytes,
    });
    return true;
  }

  const verifyInspect = /^\/__control\/verification\/([^/]+)$/.exec(parsed.pathname);
  if (parsed.method === "GET" && verifyInspect?.[1]) {
    const id = decodeURIComponent(verifyInspect[1]);
    const session = ownGet(state.sessions, id);
    if (!session) {
      sendJson(res, 404, { ok: false, error: "session_not_found" });
      return true;
    }
    sendJson(res, 200, { ok: true, session });
    return true;
  }

  if (parsed.method === "POST" && parsed.pathname === "/__control/seed") {
    const body = asRecord(parsed.body) ?? {};
    const seededAccounts: SignalAccountRecord[] = [];
    const rawAccounts = Array.isArray(body.accounts) ? body.accounts : Array.isArray(body.peers) ? body.peers : [];
    for (const item of rawAccounts) {
      const rec = asRecord(item);
      const number = asString(rec?.number);
      if (!rec || !number) continue;
      seededAccounts.push(addAccountToState(state, {
        aci: asString(rec.aci),
        pni: asString(rec.pni),
        number,
        password: asString(rec.password),
        profileName: asString(rec.profileName),
        identityKey: asString(rec.identityKey),
        pin: asString(rec.pin),
        registrationLock: asBoolean(rec.registrationLock),
      }));
    }
    const rawBackups = Array.isArray(body.backups) ? body.backups : [];
    for (const item of rawBackups) {
      const rec = asRecord(item);
      const id = asString(rec?.id);
      const passphrase = asString(rec?.passphrase);
      const restored = asRecord(rec?.restored);
      if (!id || !passphrase || !restored) continue;
      const payload = JSON.stringify(restored);
      state.backups[id] = {
        id,
        passphrase,
        payload,
        mac: computeBackupMac(passphrase, payload),
        restored,
      };
    }
    const rawSvr = Array.isArray(body.svr2) ? body.svr2 : [];
    for (const item of rawSvr) {
      const rec = asRecord(item);
      const number = asString(rec?.number);
      const aci = asString(rec?.aci);
      const pin = asString(rec?.pin);
      if (!number || !aci || !pin) continue;
      state.svr2[number] = {
        aci,
        number,
        pin,
        triesRemaining: asNumber(rec?.triesRemaining) ?? DEFAULT_SIGNAL_MAX_PIN_TRIES,
        recoveryPassword: asString(rec?.recoveryPassword) ?? randomToken("recpw_", 16),
        backup: asRecord(rec?.backup) ?? { profile: { name: number }, contacts: [], groups: [] },
      };
    }
    ctx.save();
    sendJson(res, 200, {
      ok: true,
      accounts: seededAccounts.map((acc) => ({ aci: acc.aci, number: acc.number, password: acc.password })),
    });
    return true;
  }

  return false;
}

function handleSignalControl(
  parsed: ParsedRequest,
  res: ServerResponse,
  ctx: EmulatorContext<SignalState>,
  sockets: SocketRegistry,
): boolean {
  if (handleSignalControlConfigAndSeed(parsed, res, ctx)) return true;
  const state = ctx.getState();

  if (parsed.method === "POST" && parsed.pathname === "/__control/inbound") {
    const body = asRecord(parsed.body) ?? {};
    const toAci = asString(body.toAci) ?? asString(body.destination);
    const fromAci = asString(body.fromAci) ?? asString(body.sourceAci) ?? "aci:remote-peer";
    if (!toAci) {
      sendJson(res, 400, { ok: false, error: "missing_to_aci" });
      return true;
    }
    const recipient = resolveAccountByIdentifier(state, toAci);
    if (!recipient) {
      sendJson(res, 404, { ok: false, error: "recipient_not_found" });
      return true;
    }
    const seq = ++state.seq;
    const rawType = asString(body.type);
    const msgType = rawType === "receipt" || rawType === "typing" || rawType === "group_update" ? rawType : "data";
    const inboundGroupId = asString(body.groupId);
    const inboundText = asString(body.body) ?? asString(body.text);
    const inboundExpire = asNumber(body.expireTimer);
    const inboundAttachments = resolveMessageAttachments(state, body.attachments);
    const inboundMeta = parseReceiptAndTyping(body);
    const record = buildSignalMessageRecord({
      seq,
      type: msgType,
      sourceAci: fromAci,
      sourceDeviceId: asNumber(body.sourceDeviceId) ?? 1,
      destination: recipient.aci,
      ...(inboundGroupId ? { groupId: inboundGroupId } : {}),
      timestamp: asNumber(body.timestamp) ?? Date.now(),
      body,
      ...(inboundText !== undefined ? { textBody: inboundText } : {}),
      ...(inboundExpire !== undefined ? { expireTimer: inboundExpire } : {}),
      ...(inboundAttachments ? { attachments: inboundAttachments } : {}),
      ...inboundMeta,
      ...(asBoolean(body.isMessageRequest) ? { isMessageRequest: true } : {}),
    });
    state.messages.push(record);
    deliverToAccount(state, sockets, ctx.namespace, recipient, buildDeliveryFrame(record));
    ctx.save();
    sendJson(res, 200, { ok: true, id: record.id, envelope: record });
    return true;
  }

  if (parsed.method === "POST" && parsed.pathname === "/__control/provisioning/scan") {
    const body = asRecord(parsed.body) ?? {};
    const uuid = asString(body.uuid);
    if (!uuid) {
      sendJson(res, 400, { ok: false, error: "missing_uuid" });
      return true;
    }
    const primaryAci = asString(body.primaryAci);
    const primary = primaryAci
      ? resolveAccountByIdentifier(state, primaryAci)
      : Object.values(state.accounts)[0];
    if (!primary) {
      sendJson(res, 404, { ok: false, error: "primary_account_not_found" });
      return true;
    }
    const envelopeBody = asString(body.body) ?? Buffer.from(JSON.stringify({
      aci: primary.aci,
      number: primary.number,
      identityKey: primary.identityKey,
    }), "utf8").toString("base64");
    const result = deliverProvisioningEnvelope(
      state,
      sockets,
      ctx.namespace,
      uuid,
      primary,
      envelopeBody,
      asString(body.verificationCode),
    );
    if (!result.ok) {
      sendJson(res, 404, { ok: false, error: "provisioning_socket_not_found" });
      return true;
    }
    ctx.save();
    sendJson(res, 200, { ok: true, uuid, delivered: true, verificationCode: result.verificationCode, primaryAci: primary.aci });
    return true;
  }

  if (parsed.method === "POST" && parsed.pathname === "/__control/safety-number/rotate") {
    const body = asRecord(parsed.body) ?? {};
    const peerAci = asString(body.peerAci);
    if (!peerAci) {
      sendJson(res, 400, { ok: false, error: "missing_peer_aci" });
      return true;
    }
    const peer = resolveAccountByIdentifier(state, peerAci);
    const newIdentityKey = asString(body.newIdentityKey) ?? randomToken("idkey_rot_", 24);
    if (peer) peer.identityKey = newIdentityKey;
    const forAci = asString(body.forAci);
    const targets = forAci
      ? [resolveAccountByIdentifier(state, forAci)].filter((acc): acc is SignalAccountRecord => acc !== undefined)
      : Object.values(state.accounts).filter((acc) => acc.aci !== (peer?.aci ?? peerAci));
    const resolvedPeerAci = peer?.aci ?? peerAci;
    const affected: string[] = [];
    for (const target of targets) {
      const safetyNumber = computeSafetyNumber(target.aci, target.identityKey, resolvedPeerAci, newIdentityKey);
      target.safetyMismatches[resolvedPeerAci] = {
        peerAci: resolvedPeerAci,
        identityKey: newIdentityKey,
        safetyNumber,
      };
      affected.push(target.aci);
      deliverToAccount(state, sockets, ctx.namespace, target, {
        type: "safety_number_changed",
        peerAci: resolvedPeerAci,
        newIdentityKey,
        safetyNumber,
      });
    }
    ctx.save();
    sendJson(res, 200, { ok: true, peerAci: resolvedPeerAci, newIdentityKey, affected });
    return true;
  }

  if (parsed.method === "POST" && parsed.pathname === "/__control/safety-number/acknowledge") {
    const body = asRecord(parsed.body) ?? {};
    const peerAci = asString(body.peerAci);
    const forAci = asString(body.forAci);
    if (!peerAci) {
      sendJson(res, 400, { ok: false, error: "missing_peer_aci" });
      return true;
    }
    const targets = forAci
      ? [resolveAccountByIdentifier(state, forAci)].filter((acc): acc is SignalAccountRecord => acc !== undefined)
      : Object.values(state.accounts);
    for (const target of targets) {
      delete target.safetyMismatches[peerAci];
    }
    ctx.save();
    sendJson(res, 200, { ok: true, peerAci });
    return true;
  }

  if (parsed.method === "POST" && parsed.pathname === "/__control/ws/disconnect") {
    const body = asRecord(parsed.body) ?? {};
    const kind = asString(body.kind) ?? "all";
    const aci = asString(body.aci);
    const deviceId = asNumber(body.deviceId);
    const code = asNumber(body.code) ?? 1012;
    const reason = asString(body.reason) ?? "injected_disconnect";
    let closed = 0;
    if (kind === "all" || kind === "chat") {
      for (const entry of [...sockets.chat]) {
        if (entry.namespace !== ctx.namespace) continue;
        if (aci && entry.aci !== aci) continue;
        if (deviceId !== undefined && entry.deviceId !== deviceId) continue;
        entry.ws.close(code, reason);
        sockets.chat.delete(entry);
        closed += 1;
      }
    }
    if (kind === "all" || kind === "provisioning") {
      for (const [key, entry] of [...sockets.provisioning.entries()]) {
        if (entry.namespace !== ctx.namespace) continue;
        entry.ws.close(code, reason);
        sockets.provisioning.delete(key);
        closed += 1;
      }
    }
    sendJson(res, 200, { ok: true, closed });
    return true;
  }

  return false;
}

function recordUpgradeRequest(
  req: IncomingMessage,
  ctx: EmulatorContext<SignalState>,
): { readonly url: URL; readonly headers: Record<string, string> } {
  const url = new URL(req.url ?? "/", "http://127.0.0.1");
  const headers = collectLowercaseHeaders(req.headers);
  const query = Object.fromEntries(url.searchParams.entries());
  ctx.requests.record({
    namespace: ctx.namespace,
    method: "GET",
    pathname: url.pathname,
    url,
    headers,
    query,
    params: query,
    cookies: {},
    rawBody: "",
    rawBytes: Buffer.alloc(0),
    body: undefined,
  });
  return { url, headers };
}

async function applyUpgradeFault(
  socket: Duplex,
  ctx: EmulatorContext<SignalState>,
  pathname: string,
): Promise<boolean> {
  const rule = ctx.faults.consume("GET", pathname, ctx.namespace);
  if (!rule) return false;
  if (rule.delayMs !== undefined && rule.delayMs > 0) {
    await Effect.runPromise(Effect.sleep(rule.delayMs));
    if (socket.destroyed) return true;
  }
  if (rule.dropConnection) {
    socket.destroy();
    return true;
  }
  if (rule.stall) return true;
  if (rule.status === undefined) return false;
  const extra: Record<string, string> = {
    ...(rule.headers ?? {}),
    ...(rule.retryAfter !== undefined ? { "Retry-After": String(rule.retryAfter) } : {}),
  };
  rejectSignalUpgrade(socket, rule.status, rule.body ?? defaultSignalFaultBody(rule), extra);
  return true;
}

async function handleSignalUpgrade(
  req: IncomingMessage,
  socket: Duplex,
  head: Buffer,
  ctx: EmulatorContext<SignalState>,
  sockets: SocketRegistry,
): Promise<void> {
  const { url, headers } = recordUpgradeRequest(req, ctx);
  if (await applyUpgradeFault(socket, ctx, url.pathname)) return;

  if (!headers["sec-websocket-key"]) {
    rejectSignalUpgrade(socket, 400, { error: "missing_websocket_key" });
    return;
  }

  if (url.pathname === "/v1/websocket/provisioning/" || url.pathname === "/v1/websocket/provisioning") {
    const state = ctx.getState();
    const uuid = `prov-${String(++state.seq)}-${randomToken("", 8)}`;
    const socketKey = `${ctx.namespace}:${uuid}`;
    const pubKey = url.searchParams.get("pub_key") ?? undefined;
    const ws = acceptWebSocket(req, socket, {
      head,
      onText: (text, handle) => {
        const msg = parseWsPayload(text);
        const msgType = asString(msg?.type);
        if (msgType === "ping") {
          sendWsJson(handle, { type: "pong" });
        } else if (msgType === "set_pub_key") {
          const nextPubKey = asString(msg?.pubKey);
          const tracked = sockets.provisioning.get(socketKey);
          if (nextPubKey && tracked) {
            tracked.pubKey = nextPubKey;
            sendWsJson(handle, {
              type: "provisioning_link_ready",
              uuid,
              linkUri: `sgnl://linkdevice?uuid=${encodeURIComponent(uuid)}&pub_key=${encodeURIComponent(nextPubKey)}`,
            });
          }
        }
      },
      onClose: () => {
        sockets.provisioning.delete(socketKey);
      },
    });
    sockets.provisioning.set(socketKey, { ws, namespace: ctx.namespace, uuid, pubKey, delivered: false });
    ctx.save();
    sendWsJson(ws, {
      type: "provisioning_address",
      uuid,
      ...(pubKey
        ? { linkUri: `sgnl://linkdevice?uuid=${encodeURIComponent(uuid)}&pub_key=${encodeURIComponent(pubKey)}` }
        : {}),
    });
    return;
  }

  if (url.pathname === "/v1/websocket/" || url.pathname === "/v1/websocket") {
    const state = ctx.getState();
    const caller = authenticateRequest(state, headers, url);
    if (!caller) {
      rejectSignalUpgrade(socket, 401, { error: "unauthorized" });
      return;
    }
    const trackedRef: { entry?: TrackedChatSocket } = {};
    const ws = acceptWebSocket(req, socket, {
      head,
      onText: (text, handle) => {
        const msg = parseWsPayload(text);
        if (asString(msg?.type) === "ping") {
          sendWsJson(handle, { type: "pong" });
        }
      },
      onClose: () => {
        if (trackedRef.entry) sockets.chat.delete(trackedRef.entry);
      },
    });
    trackedRef.entry = { ws, namespace: ctx.namespace, aci: caller.account.aci, deviceId: caller.device.id };
    sockets.chat.add(trackedRef.entry);

    const key = pendingKey(caller.account.aci, caller.device.id);
    const queued = ownGet(state.pendingEnvelopes, key);
    if (queued && queued.length > 0) {
      for (const frame of queued) {
        sendWsJson(ws, frame);
      }
      delete state.pendingEnvelopes[key];
      ctx.save();
    }
    sendWsJson(ws, { type: "queue_empty" });
    return;
  }

  rejectSignalUpgrade(socket, 404, { error: "not_found" });
}

/**
 * Start a deterministic stateful Signal Service HTTP + WebSocket emulator at the network boundary:
 * registration & verification (CAPTCHA + flood-wait), prekey bundles, provisioning WebSocket & companion devices,
 * SVR2 PIN recovery (10-attempt lockout), direct SAS device transfer, encrypted backup verification,
 * authenticated chat WebSocket, 1:1 & Group V2 messaging, attachments, safety-number 409 gating, and FaultArmory.
 */
export async function startSignalProvider(
  options: SignalProviderOptions = {},
): Promise<RunningSignalProvider> {
  const sockets: SocketRegistry = {
    chat: new Set<TrackedChatSocket>(),
    provisioning: new Map<string, TrackedProvisioningSocket>(),
  };
  const maxBodyBytes = options.maxBodyBytes ?? Math.max(1024 * 1024, (options.maxAttachmentBytes ?? DEFAULT_SIGNAL_MAX_ATTACHMENT_BYTES) * 2);

  const running = await createEmulatorServer<SignalState>({
    options: { port: options.port, stateFile: options.stateFile, maxBodyBytes },
    createInitial: () => createInitialState(options),
    defaultFaultBody: defaultSignalFaultBody,
    preflightHeaders: () => "authorization, content-type, x-vibestack-namespace",
    onReset: (params, ctx) => {
      const resetAll = asBoolean(params.all) === true;
      for (const entry of [...sockets.chat]) {
        if (resetAll || entry.namespace === ctx.namespace) {
          entry.ws.close(1000, "reset");
          sockets.chat.delete(entry);
        }
      }
      for (const [key, entry] of [...sockets.provisioning.entries()]) {
        if (resetAll || entry.namespace === ctx.namespace) {
          entry.ws.close(1000, "reset");
          sockets.provisioning.delete(key);
        }
      }
    },
    onControl: (parsed, res, ctx) => handleSignalControl(parsed, res, ctx, sockets),
    onRequest: (parsed, res, ctx) => {
      if (handleVerificationSession(parsed, res, ctx)) return;
      if (handleRegistrationAndKeys(parsed, res, ctx)) return;
      if (handleProfileAndPin(parsed, res, ctx, sockets)) return;
      if (handlePrivacyAndBlocklist(parsed, res, ctx, sockets)) return;
      if (handleProvisioningAndDevices(parsed, res, ctx, sockets)) return;
      if (handleMigrationAndBackup(parsed, res, ctx)) return;
      if (handleMessagingAndSafety(parsed, res, ctx, sockets)) return;
      if (handleGroupsAndAttachments(parsed, res, ctx, sockets)) return;
      sendJson(res, 404, { error: "not_found", path: parsed.pathname });
    },
    onUpgrade: (req, socket, head, ctx) => handleSignalUpgrade(req, socket, head, ctx, sockets),
  });

  return {
    origin: running.origin,
    wsOrigin: `ws://127.0.0.1:${running.port}`,
    port: running.port,
    stop: async () => {
      for (const entry of [...sockets.chat]) {
        entry.ws.close(1001, "shutdown");
      }
      sockets.chat.clear();
      for (const entry of sockets.provisioning.values()) {
        entry.ws.close(1001, "shutdown");
      }
      sockets.provisioning.clear();
      await running.stop();
    },
  };
}
