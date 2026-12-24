import { createHash } from "node:crypto";
import type { IncomingHttpHeaders, ServerResponse } from "node:http";
import {
  type DriveAccountState,
  GOOGLE_DRIVE_READONLY_SCOPE,
  GOOGLE_DRIVE_SCOPE,
  type GoogleDriveSeed,
  buildDriveAccountState,
  handleGoogleDriveWorkspaceRequest,
  isCapabilityUrlDriveRequest,
  isGoogleWorkspaceDrivePath,
  ownsCapabilityDriveRequest,
} from "./google-drive.ts";
import {
  FaultArmory,
  type FaultRule,
  type ParsedRequest,
  type ProviderOptions,
  type RunningProvider,
  asBoolean,
  asNumber,
  asRecord,
  asString,
  createProviderServer,
  randomToken,
  sendBytes,
  sendJson,
  sendRedirect,
  verifyPkceS256,
} from "./shared.ts";

/** One seeded Gmail message the fake returns over Google's Gmail REST API. */
export interface SeededMail {
  readonly id: string;
  readonly threadId: string;
  readonly from: string;
  readonly to: readonly string[];
  readonly cc?: readonly string[];
  readonly subject: string;
  readonly snippet?: string;
  readonly bodyText?: string;
  readonly bodyHtml?: string;
  readonly labels: readonly string[];
  readonly receivedAt: number;
  readonly raw?: string;
  readonly rfc822MessageId?: string;
}

/** One seeded Gmail draft belonging to an account mailbox. */
export interface SeededDraft {
  readonly id: string;
  readonly message: SeededMail;
}

/** One seeded Google Calendar list entry. */
export interface SeededCalendar {
  readonly id: string;
  readonly summary: string;
  readonly description?: string;
  readonly timeZone?: string;
  readonly primary?: boolean;
  readonly accessRole?: "owner" | "writer" | "reader" | "freeBusyReader";
  readonly selected?: boolean;
  readonly hidden?: boolean;
}

/** Start or end boundary for a Google Calendar v3 event. */
export interface SeededCalendarEventTime {
  readonly date?: string;
  readonly dateTime?: string;
  readonly timeZone?: string;
}

/** Attendee record on a Google Calendar v3 event. */
export interface SeededCalendarAttendee {
  readonly email: string;
  readonly displayName?: string;
  readonly responseStatus?: "needsAction" | "declined" | "tentative" | "accepted";
  readonly self?: boolean;
  readonly organizer?: boolean;
  readonly optional?: boolean;
}

/** One seeded Google Calendar v3 event. */
export interface SeededCalendarEvent {
  readonly id: string;
  readonly calendarId?: string;
  readonly summary: string;
  readonly description?: string;
  readonly location?: string;
  readonly status?: "confirmed" | "tentative" | "cancelled";
  readonly start: SeededCalendarEventTime;
  readonly end: SeededCalendarEventTime;
  readonly attendees?: readonly SeededCalendarAttendee[];
  readonly recurrence?: readonly string[];
  readonly visibility?: string;
  readonly reminders?: { readonly useDefault: boolean };
  readonly etag?: string;
  readonly created?: string;
  readonly updated?: string;
}

/** Per-account mailbox, drafts, calendars, events, and Drive corpus for multi-account Google emulation. */
export interface GoogleAccountSeed {
  readonly email: string;
  readonly subject: string;
  readonly name?: string;
  readonly messages: readonly SeededMail[];
  readonly drafts?: readonly SeededDraft[];
  readonly calendars?: readonly SeededCalendar[];
  readonly events?: readonly SeededCalendarEvent[];
  readonly drive?: GoogleDriveSeed;
}

/** What the fake Google OAuth + Gmail + Calendar provider holds for one local QA cloud run. */
export interface GmailSeed extends GoogleAccountSeed {
  readonly accounts?: Readonly<Record<string, GoogleAccountSeed>>;
}

/** One answer of the fake, as the cloud's Google provider reads it off the wire. */
export interface GmailAnswer {
  readonly status: number;
  readonly type: string;
  readonly body: Uint8Array;
  readonly location?: string;
  readonly headers?: Readonly<Record<string, string>>;
}

/** The largest request body the Google fake takes: Drive's 5 MiB multipart uploads and 8 MiB resumable chunks fit under it. */
export const GOOGLE_MAX_BODY_BYTES = 16 * 1024 * 1024;

/** Startup configuration for the standalone loopback Google OAuth + Gmail + Calendar v3 provider. */
export interface GoogleProviderOptions extends ProviderOptions {
  readonly seed?: GmailSeed;
  readonly clientSecret?: string;
}

const minuteMs = 60_000;
const hourMs = 3_600_000;
const dayMs = 86_400_000;

/**
 * The seeded mailbox and primary calendar a QA run's connected Google account holds: today's mail from Lena Ruiz
 * (one unread important contract message and one plain-text Friday tacos message) and Acme Billing (one formatted
 * HTML December invoice), read mail from Noah Park late yesterday, less than a day old but before midnight, older read
 * mail from Sam Lee and a newsletter, plus default primary calendar events.
 */
export function qaGmail(now = Date.now(), email = "gmail@alpha.test"): GmailSeed {
  const startOfDay = new Date(now);
  startOfDay.setHours(0, 0, 0, 0);
  const floor = startOfDay.getTime() + minuteMs;
  const today = (minutesAgo: number) => Math.max(floor, now - minutesAgo * minuteMs);
  const standupStart = new Date(now + 2 * hourMs).toISOString();
  const standupEnd = new Date(now + 2 * hourMs + 30 * minuteMs).toISOString();
  const reviewStart = new Date(now + dayMs).toISOString();
  const reviewEnd = new Date(now + dayMs + hourMs).toISOString();
  const lateYesterday = Math.max(startOfDay.getTime() - 2 * hourMs, Math.floor((startOfDay.getTime() + now - dayMs) / 2));
  return {
    email,
    subject: "qa-google-owner",
    messages: [
      {
        id: "qa-msg-contract",
        threadId: "qa-thread-contract",
        from: "Lena Ruiz <lena@ruiz.example>",
        to: [email],
        subject: "Contract needs your signature by Friday",
        snippet: "Hi, the updated contract is ready and needs your signature by Friday.",
        bodyText: "Hi, the updated contract is ready and needs your signature by Friday.",
        labels: ["INBOX", "UNREAD", "IMPORTANT"],
        receivedAt: today(10),
      },
      {
        id: "qa-msg-invoice",
        threadId: "qa-thread-invoice",
        from: "Acme Billing <billing@acme.example>",
        to: [email],
        subject: "Your December invoice",
        snippet: "Your invoice total is $42.10 and is due December 15.",
        bodyHtml: "<div><h2>Your December invoice</h2><p>Your invoice total is <strong>$42.10</strong> and is due <strong>December 15</strong>.</p></div>",
        labels: ["INBOX"],
        receivedAt: today(20),
      },
      {
        id: "qa-msg-tacos",
        threadId: "qa-thread-tacos",
        from: "Lena Ruiz <lena@ruiz.example>",
        to: [email],
        subject: "Friday tacos",
        snippet: "Tacos are at 7 pm Friday at Casa Verde. Can you bring limes?",
        bodyText: "Tacos are at 7 pm Friday at Casa Verde. Can you bring limes?",
        labels: ["INBOX"],
        receivedAt: today(30),
      },
      {
        id: "qa-msg-dinner",
        threadId: "qa-thread-dinner",
        from: "Noah Park <noah@park.example>",
        to: [email],
        subject: "Thanks for dinner",
        snippet: "Thanks for having us over tonight.",
        bodyText: "Thanks for having us over tonight.",
        labels: ["INBOX"],
        receivedAt: lateYesterday,
      },
      {
        id: "qa-msg-sam",
        threadId: "qa-thread-sam",
        from: "Sam Lee <sam@lee.example>",
        to: [email],
        subject: "Last week's notes",
        snippet: "Sharing notes from last week's sync.",
        bodyText: "Sharing notes from last week's sync.",
        labels: ["INBOX"],
        receivedAt: now - 3 * dayMs,
      },
      {
        id: "qa-msg-newsletter",
        threadId: "qa-thread-newsletter",
        from: "Daily Digest <digest@news.example>",
        to: [email],
        subject: "Weekly newsletter",
        snippet: "Top stories from this week's digest.",
        bodyText: "Top stories from this week's digest.",
        labels: ["INBOX", "CATEGORY_PROMOTIONS"],
        receivedAt: now - 3 * dayMs - hourMs,
      },
    ],
    calendars: [
      {
        id: email,
        summary: email,
        timeZone: "UTC",
        primary: true,
        accessRole: "owner",
        selected: true,
        hidden: false,
      },
    ],
    events: [
      {
        id: "qa-evt-standup",
        calendarId: email,
        summary: "Morning Standup",
        description: "Daily engineering sync",
        location: "Room 2A",
        status: "confirmed",
        start: { dateTime: standupStart, timeZone: "UTC" },
        end: { dateTime: standupEnd, timeZone: "UTC" },
      },
      {
        id: "qa-evt-review",
        calendarId: email,
        summary: "Contract Review with Lena",
        description: "Walk through updated contract clauses",
        location: "Video call",
        status: "confirmed",
        start: { dateTime: reviewStart, timeZone: "UTC" },
        end: { dateTime: reviewEnd, timeZone: "UTC" },
        attendees: [{ email: "lena@ruiz.example", displayName: "Lena Ruiz", responseStatus: "accepted" }],
      },
    ],
  };
}

interface Consent {
  readonly email: string;
  readonly subject: string;
  readonly scopes: readonly string[];
  readonly clientId: string;
  readonly redirectUri: string;
  readonly challenge: string;
}

interface Grant {
  readonly email: string;
  readonly subject: string;
  readonly scopes: readonly string[];
  readonly clientId: string;
}

interface StoredMail {
  id: string;
  threadId: string;
  from: string;
  to: string[];
  cc?: string[];
  subject: string;
  snippet?: string;
  bodyText?: string;
  bodyHtml?: string;
  labels: string[];
  receivedAt: number;
  raw?: string;
  rfc822MessageId?: string;
}

interface StoredDraft {
  readonly id: string;
  message: StoredMail;
}

interface StoredCalendar {
  readonly id: string;
  readonly summary: string;
  readonly description?: string;
  readonly timeZone: string;
  readonly primary: boolean;
  readonly accessRole: "owner" | "writer" | "reader" | "freeBusyReader";
  readonly selected: boolean;
  readonly hidden: boolean;
}

interface StoredEvent {
  readonly id: string;
  readonly calendarId: string;
  summary: string;
  description?: string;
  location?: string;
  status: "confirmed" | "tentative" | "cancelled";
  start: SeededCalendarEventTime;
  end: SeededCalendarEventTime;
  attendees?: SeededCalendarAttendee[];
  recurrence?: string[];
  visibility?: string;
  reminders?: { readonly useDefault: boolean };
  etagVersion: number;
  etag: string;
  readonly created: string;
  updated: string;
}

interface AccountState {
  readonly email: string;
  readonly subject: string;
  readonly name: string;
  historyId: number;
  msgSeq: number;
  draftSeq: number;
  eventSeq: number;
  readonly primaryCalendarId: string;
  readonly messages: Map<string, StoredMail>;
  readonly drafts: Map<string, StoredDraft>;
  readonly calendars: Map<string, StoredCalendar>;
  readonly events: Map<string, Map<string, StoredEvent>>;
  readonly deletedEvents: Map<string, Map<string, StoredEvent>>;
  readonly drive: DriveAccountState;
  readonly grantedScopes: Set<string>;
}

interface FakeRuntime {
  readonly consents: Map<string, Consent>;
  readonly accessTokens: Map<string, Grant>;
  readonly refreshTokens: Map<string, Grant>;
  readonly accounts: Map<string, AccountState>;
  readonly faults: FaultArmory;
}

const ACCESS_ROLE_RANK: Readonly<Record<StoredCalendar["accessRole"], number>> = {
  freeBusyReader: 1,
  reader: 2,
  writer: 3,
  owner: 4,
};

const encodePart = (text: string) => Buffer.from(text, "utf8").toString("base64url");

function json(status: number, body: unknown, headers?: Readonly<Record<string, string>>): GmailAnswer {
  return {
    status,
    type: "application/json",
    body: Buffer.from(JSON.stringify(body)),
    ...(headers !== undefined ? { headers } : {}),
  };
}

function googleError(status: number, statusText: string, message: string, headers?: Readonly<Record<string, string>>): GmailAnswer {
  return json(status, { error: { code: status, message, status: statusText } }, headers);
}

function parseJsonBody(body: string): Record<string, unknown> | undefined {
  if (body.trim() === "") return undefined;
  try {
    return asRecord(JSON.parse(body) as unknown);
  } catch {
    return undefined;
  }
}

function defaultGoogleFaultBody(pathname: string, fault: FaultRule): unknown {
  const status = fault.status ?? 503;
  if (pathname === "/token" && (status === 400 || status === 401)) {
    return { error: "invalid_grant", error_description: "Token has been expired or revoked." };
  }
  if (status === 401) {
    return { error: { code: 401, message: "Request had invalid authentication credentials.", status: "UNAUTHENTICATED" } };
  }
  if (status === 403) {
    return {
      error: {
        code: 403,
        message: "Forbidden",
        status: "PERMISSION_DENIED",
        errors: [{ domain: "global", reason: "forbidden", message: "Forbidden" }],
      },
    };
  }
  if (status === 412) {
    return {
      error: {
        code: 412,
        message: "Precondition Failed",
        status: "FAILED_PRECONDITION",
        errors: [{ domain: "global", reason: "conditionNotMet", message: "Precondition Failed" }],
      },
    };
  }
  if (status === 429) {
    return {
      error: {
        code: 429,
        message: "Rate Limit Exceeded",
        status: "RESOURCE_EXHAUSTED",
        errors: [{ domain: "usageLimits", reason: "rateLimitExceeded", message: "Rate Limit Exceeded" }],
      },
    };
  }
  if (status === 500) {
    return {
      error: {
        code: 500,
        message: "Internal Error",
        status: "INTERNAL",
        errors: [{ domain: "global", reason: "backendError", message: "Internal Error" }],
      },
    };
  }
  return { error: { code: status, message: `Injected HTTP ${status} fault`, status: "UNAVAILABLE" } };
}

function buildFaultAnswer(pathname: string, fault: FaultRule): GmailAnswer {
  const status = fault.status ?? 503;
  const headers: Record<string, string> = { ...(fault.headers ?? {}) };
  if (fault.retryAfter !== undefined) {
    headers["retry-after"] = String(Math.max(0, Math.ceil(fault.retryAfter)));
  }
  const payload = fault.body !== undefined ? fault.body : defaultGoogleFaultBody(pathname, fault);
  return json(status, payload, Object.keys(headers).length > 0 ? headers : undefined);
}

function cloneMail(message: SeededMail): StoredMail {
  return {
    id: message.id,
    threadId: message.threadId,
    from: message.from,
    to: [...message.to],
    ...(message.cc !== undefined ? { cc: [...message.cc] } : {}),
    subject: message.subject,
    ...(message.snippet !== undefined ? { snippet: message.snippet } : {}),
    ...(message.bodyText !== undefined ? { bodyText: message.bodyText } : {}),
    ...(message.bodyHtml !== undefined ? { bodyHtml: message.bodyHtml } : {}),
    labels: [...message.labels],
    receivedAt: message.receivedAt,
    ...(message.raw !== undefined ? { raw: message.raw } : {}),
    ...(message.rfc822MessageId !== undefined ? { rfc822MessageId: message.rfc822MessageId } : {}),
  };
}

function createStoredEvent(calendarId: string, event: SeededCalendarEvent, fallbackIso: string): StoredEvent {
  const etag = event.etag ?? '"1"';
  return {
    id: event.id,
    calendarId,
    summary: event.summary,
    ...(event.description !== undefined ? { description: event.description } : {}),
    ...(event.location !== undefined ? { location: event.location } : {}),
    status: event.status ?? "confirmed",
    start: { ...event.start },
    end: { ...event.end },
    ...(event.attendees !== undefined ? { attendees: event.attendees.map((item) => ({ ...item })) } : {}),
    ...(event.recurrence !== undefined ? { recurrence: [...event.recurrence] } : {}),
    ...(event.visibility !== undefined ? { visibility: event.visibility } : {}),
    ...(event.reminders !== undefined ? { reminders: { ...event.reminders } } : {}),
    etagVersion: 1,
    etag,
    created: event.created ?? fallbackIso,
    updated: event.updated ?? fallbackIso,
  };
}

function buildAccountState(accountSeed: GoogleAccountSeed): AccountState {
  const messages = new Map<string, StoredMail>();
  for (const message of accountSeed.messages) {
    messages.set(message.id, cloneMail(message));
  }
  const drafts = new Map<string, StoredDraft>();
  for (const draft of accountSeed.drafts ?? []) {
    drafts.set(draft.id, { id: draft.id, message: cloneMail(draft.message) });
  }
  const calendars = new Map<string, StoredCalendar>();
  let primaryCalendarId: string | undefined;
  for (const cal of accountSeed.calendars ?? []) {
    const isPrimary = cal.primary === true || cal.id === "primary" || cal.id.toLowerCase() === accountSeed.email.toLowerCase();
    const resolvedId = cal.id === "primary" ? accountSeed.email : cal.id;
    const stored: StoredCalendar = {
      id: resolvedId,
      summary: cal.summary,
      ...(cal.description !== undefined ? { description: cal.description } : {}),
      timeZone: cal.timeZone ?? "UTC",
      primary: isPrimary,
      accessRole: cal.accessRole ?? "owner",
      selected: cal.selected ?? true,
      hidden: cal.hidden ?? false,
    };
    calendars.set(resolvedId, stored);
    if (isPrimary && primaryCalendarId === undefined) primaryCalendarId = resolvedId;
  }
  if (primaryCalendarId === undefined) {
    primaryCalendarId = accountSeed.email;
    calendars.set(primaryCalendarId, {
      id: primaryCalendarId,
      summary: accountSeed.email,
      timeZone: "UTC",
      primary: true,
      accessRole: "owner",
      selected: true,
      hidden: false,
    });
  }
  const events = new Map<string, Map<string, StoredEvent>>();
  const deletedEvents = new Map<string, Map<string, StoredEvent>>();
  for (const calId of calendars.keys()) {
    events.set(calId, new Map());
    deletedEvents.set(calId, new Map());
  }
  const fallbackIso = new Date().toISOString();
  for (const event of accountSeed.events ?? []) {
    const rawCalId = event.calendarId ?? primaryCalendarId;
    const resolvedCalId = rawCalId === "primary" ? primaryCalendarId : rawCalId;
    if (!events.has(resolvedCalId)) {
      events.set(resolvedCalId, new Map());
      deletedEvents.set(resolvedCalId, new Map());
    }
    const stored = createStoredEvent(resolvedCalId, event, fallbackIso);
    if (stored.status === "cancelled") {
      deletedEvents.get(resolvedCalId)?.set(stored.id, stored);
    } else {
      events.get(resolvedCalId)?.set(stored.id, stored);
    }
  }
  const ownerName = accountSeed.name ?? "Alpha Owner";
  return {
    email: accountSeed.email,
    subject: accountSeed.subject,
    name: ownerName,
    historyId: 1001,
    msgSeq: 0,
    draftSeq: 0,
    eventSeq: 0,
    primaryCalendarId,
    messages,
    drafts,
    calendars,
    events,
    deletedEvents,
    drive: buildDriveAccountState(accountSeed.email, accountSeed.subject, ownerName, accountSeed.drive),
    grantedScopes: new Set(),
  };
}

function createRuntime(seed: GmailSeed): FakeRuntime {
  const accounts = new Map<string, AccountState>();
  const primary = buildAccountState({
    email: seed.email,
    subject: seed.subject,
    name: seed.name,
    messages: seed.messages,
    drafts: seed.drafts,
    calendars: seed.calendars,
    events: seed.events,
    ...(seed.drive !== undefined ? { drive: seed.drive } : {}),
  });
  accounts.set(primary.email.toLowerCase(), primary);
  if (seed.accounts !== undefined) {
    for (const extra of Object.values(seed.accounts)) {
      accounts.set(extra.email.toLowerCase(), buildAccountState(extra));
    }
  }
  return {
    consents: new Map(),
    accessTokens: new Map(),
    refreshTokens: new Map(),
    accounts,
    faults: new FaultArmory(),
  };
}

function getOrCreateAccount(runtime: FakeRuntime, email: string): AccountState {
  const key = email.toLowerCase();
  const existing = runtime.accounts.get(key);
  if (existing !== undefined) return existing;
  const subject = `qa-google-${createHash("sha256").update(email).digest("hex").slice(0, 12)}`;
  const created = buildAccountState({ email, subject, messages: [] });
  runtime.accounts.set(key, created);
  return created;
}

function headersOf(message: StoredMail): readonly { readonly name: string; readonly value: string }[] {
  const messageId = message.rfc822MessageId ?? `<${message.id}@qa.alpha.test>`;
  return [
    { name: "From", value: message.from },
    { name: "To", value: message.to.join(", ") },
    ...(message.cc !== undefined && message.cc.length > 0 ? [{ name: "Cc", value: message.cc.join(", ") }] : []),
    { name: "Subject", value: message.subject },
    { name: "Date", value: new Date(message.receivedAt).toUTCString() },
    { name: "Message-ID", value: messageId },
  ];
}

function synthesizeRawMime(message: StoredMail): string {
  if (message.raw !== undefined) return message.raw;
  const lines = [
    ...headersOf(message).map((entry) => `${entry.name}: ${entry.value}`),
    `Content-Type: ${message.bodyHtml !== undefined && message.bodyText === undefined ? "text/html" : "text/plain"}; charset=utf-8`,
    "",
    message.bodyText ?? message.bodyHtml ?? message.snippet ?? "",
  ];
  return encodePart(lines.join("\r\n"));
}

function payloadOf(message: StoredMail, format: string, metadataHeaders: readonly string[]) {
  const allHeaders = headersOf(message);
  if (format === "metadata") {
    const headers = metadataHeaders.length === 0
      ? allHeaders
      : allHeaders.filter(({ name }) => metadataHeaders.some((wanted) => wanted.toLowerCase() === name.toLowerCase()));
    return { mimeType: "multipart/alternative", headers };
  }
  const bodies = [
    ...(message.bodyText === undefined ? [] : [{
      partId: "0.0",
      mimeType: "text/plain",
      filename: "",
      headers: [{ name: "Content-Type", value: "text/plain; charset=utf-8" }],
      body: { size: Buffer.byteLength(message.bodyText, "utf8"), data: encodePart(message.bodyText) },
    }]),
    ...(message.bodyHtml === undefined ? [] : [{
      partId: "0.1",
      mimeType: "text/html",
      filename: "",
      headers: [{ name: "Content-Type", value: "text/html; charset=utf-8" }],
      body: { size: Buffer.byteLength(message.bodyHtml, "utf8"), data: encodePart(message.bodyHtml) },
    }]),
  ];
  return {
    mimeType: "multipart/mixed",
    headers: allHeaders,
    body: { size: 0 },
    parts: [{ partId: "0", mimeType: "multipart/alternative", filename: "", body: { size: 0 }, parts: bodies }],
  };
}

function shown(message: StoredMail, historyId: string, format: string, metadataHeaders: readonly string[]) {
  const snippet = message.snippet ?? message.bodyText ?? "";
  if (format === "raw") {
    return {
      id: message.id,
      threadId: message.threadId,
      labelIds: [...message.labels],
      historyId,
      snippet,
      internalDate: String(message.receivedAt),
      raw: synthesizeRawMime(message),
    };
  }
  return {
    id: message.id,
    threadId: message.threadId,
    labelIds: [...message.labels],
    historyId,
    snippet,
    internalDate: String(message.receivedAt),
    ...(format === "minimal" ? {} : { payload: payloadOf(message, format, metadataHeaders) }),
  };
}

function parseAddressList(raw: unknown): string[] {
  if (typeof raw === "string") {
    return raw.split(",").map((item) => item.trim()).filter(Boolean);
  }
  if (Array.isArray(raw)) {
    return raw.filter((item): item is string => typeof item === "string" && item.trim() !== "").map((item) => item.trim());
  }
  return [];
}

function transferDecoded(text: string, encoding: string): Buffer {
  if (encoding === "base64") return Buffer.from(text, "base64");
  if (encoding !== "quoted-printable") return Buffer.from(text, "latin1");
  const bytes = text.replace(/=\r?\n/g, "").replace(/=([0-9a-f]{2})/gi, (_, hex: string) => String.fromCharCode(Number.parseInt(hex, 16)));
  return Buffer.from(bytes, "latin1");
}

function headerText(value: string): string {
  return value
    .replace(/\?=\s+(?==\?)/g, "?=")
    .replace(/=\?[^?\s]+\?([bq])\?([^?\s]*)\?=/gi, (_, kind: string, text: string) =>
      (kind.toLowerCase() === "b" ? transferDecoded(text, "base64") : transferDecoded(text.replaceAll("_", " "), "quoted-printable")).toString("utf8"));
}

interface MimeEntity {
  readonly headers: ReadonlyMap<string, string>;
  readonly body: string;
}

/** One MIME entity of `source`, a string of one character per byte: its decoded headers by lower-case name, and its body still in its transfer encoding. */
function mimeEntity(source: string): MimeEntity {
  const gap = /(?:^|\r?\n)\r?\n/.exec(source);
  const block = Buffer.from(gap === null ? source : source.slice(0, gap.index), "latin1").toString("utf8");
  const headers = new Map<string, string>();
  for (const line of block.replace(/\r?\n[ \t]+/g, " ").split(/\r?\n/)) {
    const colon = line.indexOf(":");
    if (colon <= 0) continue;
    headers.set(line.slice(0, colon).trim().toLowerCase(), headerText(line.slice(colon + 1).trim()));
  }
  return { headers, body: gap === null ? "" : source.slice(gap.index + gap[0].length) };
}

/** The first plain and the first HTML text of a message, its attachments left out. */
function mimeBodies({ headers, body }: MimeEntity): Pick<SeededMail, "bodyText" | "bodyHtml"> {
  if (/^attachment\b/i.test(headers.get("content-disposition") ?? "")) return {};
  const contentType = headers.get("content-type") ?? "text/plain";
  const boundary = /^multipart\/.*?;\s*boundary=(?:"([^"]+)"|([^;\s]+))/i.exec(contentType);
  if (boundary !== null) {
    return `\n${body}`
      .split(`\n--${boundary[1] ?? boundary[2]}`)
      .slice(1)
      .filter((section) => !section.startsWith("--"))
      .map((section) => mimeBodies(mimeEntity(section.slice(section.indexOf("\n") + 1).replace(/\r$/, ""))))
      .reduce((found, part) => ({ ...part, ...found }), {});
  }
  if (!/^text\//i.test(contentType)) return {};
  const text = transferDecoded(body, (headers.get("content-transfer-encoding") ?? "").toLowerCase()).toString("utf8");
  return /^text\/html\b/i.test(contentType) ? { bodyHtml: text } : { bodyText: text };
}

function decodeMimeToMail(
  payload: Record<string, unknown>,
  senderEmail: string,
  id: string,
  fallbackThreadId: string,
  labels: readonly string[],
  now: number,
): StoredMail | undefined {
  const rawField = asString(payload.raw);
  const threadId = asString(payload.threadId) ?? fallbackThreadId;
  if (rawField !== undefined && rawField.trim() !== "") {
    const entity = mimeEntity(Buffer.from(rawField, "base64url").toString("latin1"));
    const parsedHeaders = entity.headers;
    const bodies = mimeBodies(entity);
    const to = parseAddressList(parsedHeaders.get("to") ?? payload.to);
    const cc = parseAddressList(parsedHeaders.get("cc") ?? payload.cc);
    const subject = parsedHeaders.get("subject") ?? asString(payload.subject) ?? "(no subject)";
    const from = parsedHeaders.get("from") ?? senderEmail;
    const rfc822MessageId = parsedHeaders.get("message-id");
    return {
      id,
      threadId,
      from,
      to,
      ...(cc.length > 0 ? { cc } : {}),
      subject,
      snippet: (bodies.bodyText ?? bodies.bodyHtml ?? "").trim().slice(0, 140),
      ...bodies,
      labels: [...labels],
      receivedAt: now,
      raw: rawField,
      ...(rfc822MessageId !== undefined ? { rfc822MessageId } : {}),
    };
  }
  const to = parseAddressList(payload.to);
  const cc = parseAddressList(payload.cc);
  const subject = asString(payload.subject);
  const bodyText = asString(payload.bodyText) ?? asString(payload.body);
  const bodyHtml = asString(payload.bodyHtml);
  if (to.length === 0 && subject === undefined && bodyText === undefined && bodyHtml === undefined) {
    return undefined;
  }
  return {
    id,
    threadId,
    from: asString(payload.from) ?? senderEmail,
    to,
    ...(cc.length > 0 ? { cc } : {}),
    subject: subject ?? "(no subject)",
    snippet: (bodyText ?? bodyHtml ?? "").trim().slice(0, 140),
    ...(bodyText !== undefined ? { bodyText } : {}),
    ...(bodyHtml !== undefined ? { bodyHtml } : {}),
    labels: [...labels],
    receivedAt: now,
  };
}

function parseDurationMs(raw: string): number | undefined {
  const matched = /^(\d+)([hdmy])$/i.exec(raw);
  if (matched === null) return undefined;
  const count = Number(matched[1]);
  const unit = (matched[2] ?? "").toLowerCase();
  if (unit === "h") return count * hourMs;
  if (unit === "d") return count * dayMs;
  if (unit === "m") return count * 30 * dayMs;
  if (unit === "y") return count * 365 * dayMs;
  return undefined;
}

function parseDateMs(raw: string): number | undefined {
  if (/^\d{9,13}$/.test(raw)) {
    const parsed = Number(raw);
    return raw.length >= 13 ? parsed : parsed * 1000;
  }
  const matched = /^(\d{4})[/-](\d{1,2})[/-](\d{1,2})$/.exec(raw);
  if (matched === null) return undefined;
  return new Date(Number(matched[1]), Number(matched[2]) - 1, Number(matched[3]), 0, 0, 0, 0).getTime();
}

function tokenizeQuery(query: string): string[] {
  const tokens: string[] = [];
  const pattern = /-?[a-z0-9_]+:"[^"]*"|"[^"]*"|\S+/gi;
  for (const match of query.matchAll(pattern)) {
    const token = match[0].replace(/^[({]+|[)}]+$/g, "");
    if (token !== "") tokens.push(token);
  }
  return tokens;
}

function matchesTerm(message: StoredMail, rawTerm: string, now: number): boolean {
  const negated = rawTerm.startsWith("-");
  const term = negated ? rawTerm.slice(1) : rawTerm;
  const labels = new Set(message.labels.map((label) => label.toUpperCase()));
  const unquote = (value: string) => value.replace(/^"|"$/g, "");
  const colon = term.indexOf(":");
  let matched: boolean;
  if (colon > 0) {
    const key = term.slice(0, colon).toLowerCase();
    const value = unquote(term.slice(colon + 1)).toLowerCase();
    if (key === "in") {
      if (value === "inbox") matched = labels.has("INBOX");
      else if (value === "sent") matched = labels.has("SENT");
      else if (value === "drafts" || value === "draft") matched = labels.has("DRAFT");
      else if (value === "trash") matched = labels.has("TRASH");
      else if (value === "spam") matched = labels.has("SPAM");
      else if (value === "all" || value === "anywhere") matched = true;
      else matched = labels.has(value.toUpperCase());
    } else if (key === "is") {
      if (value === "unread") matched = labels.has("UNREAD");
      else if (value === "read") matched = !labels.has("UNREAD");
      else if (value === "important") matched = labels.has("IMPORTANT");
      else if (value === "starred") matched = labels.has("STARRED");
      else matched = labels.has(value.toUpperCase());
    } else if (key === "label") {
      matched = labels.has(value.toUpperCase());
    } else if (key === "from") {
      matched = message.from.toLowerCase().includes(value);
    } else if (key === "to") {
      matched = message.to.some((recipient) => recipient.toLowerCase().includes(value));
    } else if (key === "subject") {
      matched = message.subject.toLowerCase().includes(value);
    } else if (key === "rfc822msgid") {
      const normalized = (message.rfc822MessageId ?? `<${message.id}@qa.alpha.test>`).replace(/^<|>$/g, "").toLowerCase();
      matched = normalized === value.replace(/^<|>$/g, "");
    } else if (key === "newer_than") {
      const span = parseDurationMs(value);
      matched = span === undefined ? true : now - message.receivedAt <= span;
    } else if (key === "older_than") {
      const span = parseDurationMs(value);
      matched = span === undefined ? true : now - message.receivedAt >= span;
    } else if (key === "after") {
      const since = parseDateMs(value);
      matched = since === undefined ? true : message.receivedAt >= since;
    } else if (key === "before") {
      const until = parseDateMs(value);
      matched = until === undefined ? true : message.receivedAt < until;
    } else if (key === "has") {
      matched = value !== "attachment";
    } else {
      matched = true;
    }
  } else {
    const word = unquote(term).toLowerCase();
    const haystack = `${message.from} ${message.to.join(" ")} ${message.subject} ${message.snippet ?? ""} ${message.bodyText ?? ""} ${message.bodyHtml ?? ""}`.toLowerCase();
    matched = haystack.includes(word);
  }
  return negated ? !matched : matched;
}

function matchesQuery(message: StoredMail, query: URLSearchParams, now: number): boolean {
  const requiredLabels = query.getAll("labelIds");
  if (!requiredLabels.every((label) => message.labels.includes(label))) return false;
  const includeSpamTrash = query.get("includeSpamTrash") === "true";
  if (!includeSpamTrash && (message.labels.includes("TRASH") || message.labels.includes("SPAM"))) return false;
  const q = (query.get("q") ?? "").trim();
  if (q === "") return true;
  const tokens = tokenizeQuery(q);
  const groups: string[][] = [[]];
  for (const token of tokens) {
    if (token === "OR") {
      groups.push([]);
      continue;
    }
    groups.at(-1)?.push(token);
  }
  return groups.some((group) => group.length > 0 && group.every((term) => matchesTerm(message, term, now)));
}

function resolveCalendar(account: AccountState, rawCalendarId: string): StoredCalendar | undefined {
  const decoded = decodeURIComponent(rawCalendarId);
  if (decoded === "primary") return account.calendars.get(account.primaryCalendarId);
  const exact = account.calendars.get(decoded);
  if (exact !== undefined) return exact;
  if (decoded.toLowerCase() === account.email.toLowerCase()) {
    return account.calendars.get(account.primaryCalendarId);
  }
  return undefined;
}

function calendarEntryResponse(calendar: StoredCalendar) {
  return {
    kind: "calendar#calendarListEntry",
    etag: `"cal-${calendar.id}"`,
    id: calendar.id,
    summary: calendar.summary,
    ...(calendar.description !== undefined ? { description: calendar.description } : {}),
    timeZone: calendar.timeZone,
    ...(calendar.primary ? { primary: true } : {}),
    accessRole: calendar.accessRole,
    selected: calendar.selected,
    hidden: calendar.hidden,
  };
}

function eventStartMs(event: StoredEvent): number {
  const raw = event.start.dateTime ?? event.start.date;
  return raw !== undefined ? Date.parse(raw) : Number.NaN;
}

function eventEndMs(event: StoredEvent): number {
  const raw = event.end.dateTime ?? event.end.date;
  return raw !== undefined ? Date.parse(raw) : Number.NaN;
}

function eventIsoBounds(event: StoredEvent): { readonly start: string; readonly end: string } | undefined {
  const startRaw = event.start.dateTime ?? (event.start.date !== undefined ? `${event.start.date}T00:00:00.000Z` : undefined);
  const endRaw = event.end.dateTime ?? (event.end.date !== undefined ? `${event.end.date}T00:00:00.000Z` : undefined);
  if (startRaw === undefined || endRaw === undefined) return undefined;
  const startMs = Date.parse(startRaw);
  const endMs = Date.parse(endRaw);
  if (!Number.isFinite(startMs) || !Number.isFinite(endMs)) return undefined;
  return { start: new Date(startMs).toISOString(), end: new Date(endMs).toISOString() };
}

function eventResponse(account: AccountState, event: StoredEvent) {
  return {
    kind: "calendar#event",
    etag: event.etag,
    id: event.id,
    status: event.status,
    htmlLink: `https://calendar.google.com/calendar/event?eid=${encodePart(`${event.calendarId}:${event.id}`)}`,
    created: event.created,
    updated: event.updated,
    summary: event.summary,
    ...(event.description !== undefined ? { description: event.description } : {}),
    ...(event.location !== undefined ? { location: event.location } : {}),
    organizer: { email: account.email, displayName: account.name, self: true },
    start: event.start,
    end: event.end,
    ...(event.attendees !== undefined ? { attendees: event.attendees } : {}),
    ...(event.recurrence !== undefined ? { recurrence: event.recurrence } : {}),
    ...(event.visibility !== undefined ? { visibility: event.visibility } : {}),
    ...(event.reminders !== undefined ? { reminders: event.reminders } : {}),
    iCalUID: `${event.id}@qa.alpha.test`,
  };
}

function parseEventTime(raw: unknown): SeededCalendarEventTime | undefined {
  const rec = asRecord(raw);
  if (rec === undefined) return undefined;
  const date = asString(rec.date);
  const dateTime = asString(rec.dateTime);
  const timeZone = asString(rec.timeZone);
  if (date === undefined && dateTime === undefined) return undefined;
  return {
    ...(date !== undefined ? { date } : {}),
    ...(dateTime !== undefined ? { dateTime } : {}),
    ...(timeZone !== undefined ? { timeZone } : {}),
  };
}

function validEventBounds(start: SeededCalendarEventTime, end: SeededCalendarEventTime): boolean {
  const allDay = start.date !== undefined || end.date !== undefined;
  const startRaw = allDay ? start.date : start.dateTime;
  const endRaw = allDay ? end.date : end.dateTime;
  if (startRaw === undefined || endRaw === undefined) return false;
  const s = Date.parse(startRaw);
  const e = Date.parse(endRaw);
  return Number.isFinite(s) && Number.isFinite(e) && s <= e;
}

function parseAttendees(raw: unknown): SeededCalendarAttendee[] | undefined {
  if (!Array.isArray(raw)) return undefined;
  const items: SeededCalendarAttendee[] = [];
  for (const entry of raw) {
    const rec = asRecord(entry);
    const email = asString(rec?.email);
    if (rec === undefined || email === undefined) continue;
    const responseStatus = asString(rec.responseStatus);
    items.push({
      email,
      ...(asString(rec.displayName) !== undefined ? { displayName: asString(rec.displayName) } : {}),
      ...(responseStatus === "needsAction" || responseStatus === "declined" || responseStatus === "tentative" || responseStatus === "accepted"
        ? { responseStatus }
        : {}),
      ...(asBoolean(rec.self) !== undefined ? { self: asBoolean(rec.self) } : {}),
      ...(asBoolean(rec.organizer) !== undefined ? { organizer: asBoolean(rec.organizer) } : {}),
      ...(asBoolean(rec.optional) !== undefined ? { optional: asBoolean(rec.optional) } : {}),
    });
  }
  return items;
}

function parseRecurrence(raw: unknown): string[] | undefined {
  if (!Array.isArray(raw)) return undefined;
  return raw.filter((line): line is string => typeof line === "string");
}

function checkIfMatch(headers: IncomingHttpHeaders, currentEtag: string): GmailAnswer | undefined {
  const raw = typeof headers["if-match"] === "string" ? headers["if-match"].trim() : undefined;
  if (raw === undefined || raw === "" || raw === "*") return undefined;
  if (raw !== currentEtag) {
    return googleError(412, "FAILED_PRECONDITION", "Precondition Failed");
  }
  return undefined;
}

function sliceOffsetPage<T>(
  rows: readonly T[],
  query: URLSearchParams,
  defaultLimit: number,
): { readonly page: readonly T[]; readonly nextPageToken?: string } {
  const maxResults = Math.max(1, Math.min(defaultLimit, Number(query.get("maxResults") ?? String(defaultLimit)) || defaultLimit));
  const offset = Math.max(0, Number(query.get("pageToken") ?? "0") || 0);
  const page = rows.slice(offset, offset + maxResults);
  const nextPageToken = offset + maxResults < rows.length ? String(offset + maxResults) : undefined;
  return { page, ...(nextPageToken === undefined ? {} : { nextPageToken }) };
}

function handleGmailRoutes(
  account: AccountState,
  method: string,
  rest: string,
  url: URL,
  body: string,
): GmailAnswer | undefined {
  const historyId = String(account.historyId);
  if (method === "GET" && rest === "/profile") {
    const threadIds = new Set([...account.messages.values()].map((msg) => msg.threadId));
    return json(200, {
      emailAddress: account.email,
      messagesTotal: account.messages.size,
      threadsTotal: threadIds.size,
      historyId,
    });
  }
  if (method === "GET" && rest === "/history") {
    return json(200, { historyId });
  }
  if (method === "GET" && rest === "/messages") {
    const now = Date.now();
    const rows = [...account.messages.values()]
      .filter((message) => !message.labels.includes("DRAFT") && matchesQuery(message, url.searchParams, now))
      .toSorted((left, right) => right.receivedAt - left.receivedAt);
    const { page, nextPageToken } = sliceOffsetPage(rows, url.searchParams, 100);
    return json(200, {
      messages: page.map((message) => ({ id: message.id, threadId: message.threadId })),
      resultSizeEstimate: rows.length,
      ...(nextPageToken === undefined ? {} : { nextPageToken }),
    });
  }
  if (method === "POST" && rest === "/messages/send") {
    const parsed = parseJsonBody(body);
    if (parsed === undefined) return googleError(400, "INVALID_ARGUMENT", "Invalid JSON message payload");
    account.msgSeq += 1;
    const id = `qa-sent-${account.msgSeq}`;
    const built = decodeMimeToMail(parsed, account.email, id, `qa-thread-sent-${account.msgSeq}`, ["SENT"], Date.now());
    if (built === undefined) return googleError(400, "INVALID_ARGUMENT", "Missing message content");
    account.messages.set(built.id, built);
    account.historyId += 1;
    return json(200, { id: built.id, threadId: built.threadId, labelIds: [...built.labels] });
  }
  const messageMatch = /^\/messages\/([A-Za-z0-9_-]+)$/.exec(rest);
  if (method === "GET" && messageMatch !== null) {
    const message = account.messages.get(messageMatch[1] ?? "");
    if (message === undefined) return googleError(404, "NOT_FOUND", "Message not found");
    const format = url.searchParams.get("format") ?? "full";
    return json(200, shown(message, historyId, format, url.searchParams.getAll("metadataHeaders")));
  }
  const threadMatch = /^\/threads\/([A-Za-z0-9_-]+)$/.exec(rest);
  if (method === "GET" && threadMatch !== null) {
    const threadMessages = [...account.messages.values()]
      .filter((message) => message.threadId === threadMatch[1])
      .toSorted((left, right) => left.receivedAt - right.receivedAt);
    if (threadMessages.length === 0) return googleError(404, "NOT_FOUND", "Thread not found");
    const format = url.searchParams.get("format") ?? "full";
    return json(200, {
      id: threadMatch[1],
      historyId,
      messages: threadMessages.map((message) => shown(message, historyId, format, url.searchParams.getAll("metadataHeaders"))),
    });
  }
  if (method === "GET" && rest === "/drafts") {
    const now = Date.now();
    const rows = [...account.drafts.values()]
      .filter((draft) => matchesQuery(draft.message, url.searchParams, now))
      .toSorted((left, right) => right.message.receivedAt - left.message.receivedAt);
    const { page, nextPageToken } = sliceOffsetPage(rows, url.searchParams, 100);
    return json(200, {
      drafts: page.map((draft) => ({ id: draft.id, message: { id: draft.message.id, threadId: draft.message.threadId } })),
      resultSizeEstimate: rows.length,
      ...(nextPageToken === undefined ? {} : { nextPageToken }),
    });
  }
  if (method === "POST" && rest === "/drafts") {
    const parsed = parseJsonBody(body);
    const messagePayload = asRecord(parsed?.message) ?? parsed;
    if (messagePayload === undefined) return googleError(400, "INVALID_ARGUMENT", "Invalid draft payload");
    account.draftSeq += 1;
    account.msgSeq += 1;
    const draftId = `qa-draft-${account.draftSeq}`;
    const msgId = `qa-draft-msg-${account.msgSeq}`;
    const built = decodeMimeToMail(messagePayload, account.email, msgId, `qa-thread-draft-${account.draftSeq}`, ["DRAFT"], Date.now());
    if (built === undefined) return googleError(400, "INVALID_ARGUMENT", "Missing draft message content");
    const draft: StoredDraft = { id: draftId, message: built };
    account.drafts.set(draft.id, draft);
    account.historyId += 1;
    return json(200, { id: draft.id, message: shown(draft.message, String(account.historyId), "full", []) });
  }
  if (method === "POST" && rest === "/drafts/send") {
    const parsed = parseJsonBody(body);
    const draftId = asString(parsed?.id);
    if (draftId === undefined) return googleError(400, "INVALID_ARGUMENT", "Draft id is required");
    const existing = account.drafts.get(draftId);
    if (existing === undefined) return googleError(404, "NOT_FOUND", "Draft not found");
    const updatedPayload = asRecord(parsed?.message);
    const now = Date.now();
    const sentBase = updatedPayload !== undefined
      ? decodeMimeToMail(updatedPayload, account.email, existing.message.id, existing.message.threadId, ["SENT"], now) ?? existing.message
      : existing.message;
    const sent: StoredMail = { ...sentBase, labels: ["SENT"], receivedAt: now };
    account.drafts.delete(draftId);
    account.messages.set(sent.id, sent);
    account.historyId += 1;
    return json(200, { id: sent.id, threadId: sent.threadId, labelIds: [...sent.labels] });
  }
  const draftMatch = /^\/drafts\/([A-Za-z0-9_-]+)$/.exec(rest);
  if (draftMatch !== null) {
    const draftId = draftMatch[1] ?? "";
    const existing = account.drafts.get(draftId);
    if (existing === undefined) return googleError(404, "NOT_FOUND", "Draft not found");
    if (method === "GET") {
      const format = url.searchParams.get("format") ?? "full";
      return json(200, {
        id: existing.id,
        message: shown(existing.message, historyId, format, url.searchParams.getAll("metadataHeaders")),
      });
    }
    if (method === "PUT") {
      const parsed = parseJsonBody(body);
      const messagePayload = asRecord(parsed?.message) ?? parsed;
      if (messagePayload === undefined) return googleError(400, "INVALID_ARGUMENT", "Invalid draft payload");
      const built = decodeMimeToMail(messagePayload, account.email, existing.message.id, existing.message.threadId, ["DRAFT"], Date.now());
      if (built === undefined) return googleError(400, "INVALID_ARGUMENT", "Missing draft message content");
      existing.message = built;
      account.historyId += 1;
      return json(200, { id: existing.id, message: shown(existing.message, String(account.historyId), "full", []) });
    }
    if (method === "DELETE") {
      account.drafts.delete(draftId);
      account.historyId += 1;
      return { status: 204, type: "text/plain", body: Buffer.from("") };
    }
  }
  return undefined;
}

function calendarEventMaps(account: AccountState, calendarId: string) {
  return {
    activeMap: account.events.get(calendarId) ?? new Map<string, StoredEvent>(),
    deletedMap: account.deletedEvents.get(calendarId) ?? new Map<string, StoredEvent>(),
  };
}

function handleCalendarListRoutes(
  account: AccountState,
  method: string,
  rest: string,
  url: URL,
): GmailAnswer | undefined {
  if (method === "GET" && rest === "/users/me/calendarList") {
    const minRoleRaw = url.searchParams.get("minAccessRole");
    const minRank = minRoleRaw !== null && minRoleRaw in ACCESS_ROLE_RANK
      ? ACCESS_ROLE_RANK[minRoleRaw as StoredCalendar["accessRole"]]
      : 0;
    const showHidden = url.searchParams.get("showHidden") === "true";
    const items = [...account.calendars.values()]
      .filter((cal) => (showHidden || !cal.hidden) && ACCESS_ROLE_RANK[cal.accessRole] >= minRank)
      .map(calendarEntryResponse);
    const { page, nextPageToken } = sliceOffsetPage(items, url.searchParams, 250);
    return json(200, {
      kind: "calendar#calendarList",
      etag: `"list-${account.historyId}"`,
      items: page,
      ...(nextPageToken === undefined ? {} : { nextPageToken }),
    });
  }
  const singleCalMatch = /^\/users\/me\/calendarList\/([^/]+)$/.exec(rest);
  if (method === "GET" && singleCalMatch !== null) {
    const calendar = resolveCalendar(account, singleCalMatch[1] ?? "");
    if (calendar === undefined) return googleError(404, "NOT_FOUND", "Calendar not found");
    return json(200, calendarEntryResponse(calendar));
  }
  return undefined;
}

function handleCalendarFreeBusy(account: AccountState, body: string): GmailAnswer {
  const parsed = parseJsonBody(body);
  const timeMin = asString(parsed?.timeMin);
  const timeMax = asString(parsed?.timeMax);
  const items = Array.isArray(parsed?.items) ? parsed.items : undefined;
  const minMs = timeMin !== undefined ? Date.parse(timeMin) : Number.NaN;
  const maxMs = timeMax !== undefined ? Date.parse(timeMax) : Number.NaN;
  if (!Number.isFinite(minMs) || !Number.isFinite(maxMs) || minMs > maxMs || items === undefined) {
    return googleError(400, "INVALID_ARGUMENT", "timeMin, timeMax, and items are required");
  }
  const calendars: Record<string, { readonly busy: readonly { readonly start: string; readonly end: string }[]; readonly errors?: readonly { readonly domain: string; readonly reason: string }[] }> = {};
  for (const item of items) {
    const id = asString(asRecord(item)?.id);
    if (id === undefined) continue;
    const resolved = resolveCalendar(account, id);
    if (resolved === undefined) {
      calendars[id] = { errors: [{ domain: "global", reason: "notFound" }], busy: [] };
      continue;
    }
    const calEvents = account.events.get(resolved.id);
    const busy = [...(calEvents?.values() ?? [])]
      .filter((event) => event.status !== "cancelled")
      .map((event) => eventIsoBounds(event))
      .filter((bounds): bounds is { readonly start: string; readonly end: string } => {
        if (bounds === undefined) return false;
        const startMs = Date.parse(bounds.start);
        const endMs = Date.parse(bounds.end);
        return endMs > minMs && startMs < maxMs;
      })
      .toSorted((left, right) => Date.parse(left.start) - Date.parse(right.start));
    calendars[id] = { busy };
  }
  return json(200, { kind: "calendar#freeBusy", timeMin, timeMax, calendars });
}

function handleCalendarEventsCollection(
  account: AccountState,
  calendar: StoredCalendar,
  method: string,
  url: URL,
  body: string,
): GmailAnswer | undefined {
  const { activeMap, deletedMap } = calendarEventMaps(account, calendar.id);
  if (method === "GET") {
    const showDeleted = url.searchParams.get("showDeleted") === "true";
    const timeMinRaw = url.searchParams.get("timeMin");
    const timeMaxRaw = url.searchParams.get("timeMax");
    const updatedMinRaw = url.searchParams.get("updatedMin");
    const q = (url.searchParams.get("q") ?? "").trim().toLowerCase();
    const minMs = timeMinRaw !== null ? Date.parse(timeMinRaw) : undefined;
    const maxMs = timeMaxRaw !== null ? Date.parse(timeMaxRaw) : undefined;
    const updatedMinMs = updatedMinRaw !== null ? Date.parse(updatedMinRaw) : undefined;
    const pool = showDeleted ? [...activeMap.values(), ...deletedMap.values()] : [...activeMap.values()];
    const filtered = pool
      .filter((event) => {
        if (minMs !== undefined && Number.isFinite(minMs) && eventEndMs(event) <= minMs) return false;
        if (maxMs !== undefined && Number.isFinite(maxMs) && eventStartMs(event) >= maxMs) return false;
        if (updatedMinMs !== undefined && Number.isFinite(updatedMinMs) && Date.parse(event.updated) < updatedMinMs) return false;
        if (q !== "") {
          const hay = `${event.summary} ${event.description ?? ""} ${event.location ?? ""} ${(event.attendees ?? []).map((a) => a.email).join(" ")}`.toLowerCase();
          if (!hay.includes(q)) return false;
        }
        return true;
      })
      .toSorted((left, right) => {
        if (url.searchParams.get("orderBy") === "updated") {
          return Date.parse(left.updated) - Date.parse(right.updated);
        }
        return eventStartMs(left) - eventStartMs(right);
      });
    const { page, nextPageToken } = sliceOffsetPage(filtered, url.searchParams, 250);
    return json(200, {
      kind: "calendar#events",
      etag: `"events-${calendar.id}-${account.historyId}"`,
      summary: calendar.summary,
      timeZone: calendar.timeZone,
      items: page.map((event) => eventResponse(account, event)),
      ...(nextPageToken === undefined ? {} : { nextPageToken }),
    });
  }
  if (method === "POST") {
    const parsed = parseJsonBody(body);
    const start = parseEventTime(parsed?.start);
    const end = parseEventTime(parsed?.end);
    if (parsed === undefined || start === undefined || end === undefined || !validEventBounds(start, end)) {
      return googleError(400, "INVALID_ARGUMENT", "Valid start and end times are required");
    }
    const requestedId = asString(parsed.id);
    if (requestedId !== undefined && (activeMap.has(requestedId) || deletedMap.has(requestedId))) {
      return googleError(409, "ALREADY_EXISTS", "The requested identifier already exists.");
    }
    account.eventSeq += 1;
    const id = requestedId ?? `qa_evt_${account.eventSeq}`;
    const nowIso = new Date().toISOString();
    const attendees = parseAttendees(parsed.attendees);
    const recurrence = parseRecurrence(parsed.recurrence);
    const remindersRec = asRecord(parsed.reminders);
    const created: StoredEvent = {
      id,
      calendarId: calendar.id,
      summary: asString(parsed.summary) ?? "",
      ...(asString(parsed.description) !== undefined ? { description: asString(parsed.description) } : {}),
      ...(asString(parsed.location) !== undefined ? { location: asString(parsed.location) } : {}),
      status: "confirmed",
      start,
      end,
      ...(attendees !== undefined ? { attendees } : {}),
      ...(recurrence !== undefined ? { recurrence } : {}),
      ...(asString(parsed.visibility) !== undefined ? { visibility: asString(parsed.visibility) } : {}),
      ...(remindersRec !== undefined ? { reminders: { useDefault: asBoolean(remindersRec.useDefault) ?? true } } : {}),
      etagVersion: 1,
      etag: '"1"',
      created: nowIso,
      updated: nowIso,
    };
    activeMap.set(created.id, created);
    account.events.set(calendar.id, activeMap);
    account.historyId += 1;
    return json(200, eventResponse(account, created));
  }
  return undefined;
}

function handleCalendarEventItem(
  account: AccountState,
  calendar: StoredCalendar,
  eventId: string,
  method: string,
  headers: IncomingHttpHeaders,
  body: string,
): GmailAnswer | undefined {
  const { activeMap, deletedMap } = calendarEventMaps(account, calendar.id);
  const existing = activeMap.get(eventId);
  if (existing === undefined) return googleError(404, "NOT_FOUND", "Event not found");
  if (method === "GET") {
    return json(200, eventResponse(account, existing));
  }
  const mismatch = checkIfMatch(headers, existing.etag);
  if (mismatch !== undefined) return mismatch;
  if (method === "DELETE") {
    activeMap.delete(eventId);
    existing.status = "cancelled";
    existing.etagVersion += 1;
    existing.etag = `"${existing.etagVersion}"`;
    existing.updated = new Date().toISOString();
    deletedMap.set(eventId, existing);
    account.deletedEvents.set(calendar.id, deletedMap);
    account.historyId += 1;
    return { status: 204, type: "text/plain", body: Buffer.from("") };
  }
  if (method === "PATCH" || method === "PUT") {
    const parsed = parseJsonBody(body);
    if (parsed === undefined) return googleError(400, "INVALID_ARGUMENT", "Invalid event JSON body");
    const nextStart = parsed.start !== undefined ? parseEventTime(parsed.start) : existing.start;
    const nextEnd = parsed.end !== undefined ? parseEventTime(parsed.end) : existing.end;
    if (nextStart === undefined || nextEnd === undefined || !validEventBounds(nextStart, nextEnd)) {
      return googleError(400, "INVALID_ARGUMENT", "Invalid event start/end time");
    }
    const replace = method === "PUT";
    existing.summary = asString(parsed.summary) ?? (replace ? "" : existing.summary);
    if (parsed.description !== undefined) existing.description = asString(parsed.description);
    else if (replace) delete existing.description;
    if (parsed.location !== undefined) existing.location = asString(parsed.location);
    else if (replace) delete existing.location;
    existing.start = nextStart;
    existing.end = nextEnd;
    if (parsed.attendees !== undefined) existing.attendees = parseAttendees(parsed.attendees);
    else if (replace) delete existing.attendees;
    if (parsed.recurrence !== undefined) existing.recurrence = parseRecurrence(parsed.recurrence);
    else if (replace) delete existing.recurrence;
    if (parsed.visibility !== undefined) existing.visibility = asString(parsed.visibility);
    else if (replace) delete existing.visibility;
    if (parsed.reminders !== undefined) {
      const rem = asRecord(parsed.reminders);
      existing.reminders = { useDefault: asBoolean(rem?.useDefault) ?? true };
    } else if (replace) {
      delete existing.reminders;
    }
    const statusRaw = asString(parsed.status);
    if (statusRaw === "confirmed" || statusRaw === "tentative" || statusRaw === "cancelled") {
      existing.status = statusRaw;
    }
    existing.etagVersion += 1;
    existing.etag = `"${existing.etagVersion}"`;
    existing.updated = new Date().toISOString();
    account.historyId += 1;
    return json(200, eventResponse(account, existing));
  }
  return undefined;
}

function handleCalendarRoutes(
  account: AccountState,
  method: string,
  rest: string,
  url: URL,
  headers: IncomingHttpHeaders,
  body: string,
): GmailAnswer | undefined {
  const listAnswer = handleCalendarListRoutes(account, method, rest, url);
  if (listAnswer !== undefined) return listAnswer;
  if (method === "POST" && rest === "/freeBusy") {
    return handleCalendarFreeBusy(account, body);
  }
  const eventsCollectionMatch = /^\/calendars\/([^/]+)\/events$/.exec(rest);
  if (eventsCollectionMatch !== null) {
    const calendar = resolveCalendar(account, eventsCollectionMatch[1] ?? "");
    if (calendar === undefined) return googleError(404, "NOT_FOUND", "Calendar not found");
    return handleCalendarEventsCollection(account, calendar, method, url, body);
  }
  const eventItemMatch = /^\/calendars\/([^/]+)\/events\/([^/]+)$/.exec(rest);
  if (eventItemMatch !== null) {
    const calendar = resolveCalendar(account, eventItemMatch[1] ?? "");
    if (calendar === undefined) return googleError(404, "NOT_FOUND", "Calendar not found");
    const eventId = decodeURIComponent(eventItemMatch[2] ?? "");
    return handleCalendarEventItem(account, calendar, eventId, method, headers, body);
  }
  return undefined;
}

function armFaultsInto(armory: FaultArmory, payload: Record<string, unknown>): void {
  if (asBoolean(payload.clear) === true) {
    armory.clear();
    return;
  }
  const rawRules = Array.isArray(payload.rules) ? payload.rules : [payload];
  for (const rawRule of rawRules) {
    const rec = asRecord(rawRule);
    if (rec === undefined) continue;
    armory.arm({
      method: asString(rec.method),
      path: asString(rec.path) ?? "*",
      status: asNumber(rec.status) ?? 503,
      retryAfter: asNumber(rec.retryAfter ?? rec.retry_after),
      body: rec.body,
      remaining: asNumber(rec.remaining ?? rec.count) ?? 1,
    });
  }
}

function snapshotAccounts(runtime: FakeRuntime) {
  return [...runtime.accounts.values()].map((account) => ({
    email: account.email,
    subject: account.subject,
    messageCount: account.messages.size,
    draftCount: account.drafts.size,
    calendarCount: account.calendars.size,
    eventCount: [...account.events.values()].reduce((sum, map) => sum + map.size, 0),
    driveFileCount: account.drive.files.size,
    sharedDriveCount: account.drive.drives.size,
  }));
}

function handleControlRoutes(
  runtime: FakeRuntime,
  resetRuntime: () => FakeRuntime,
  method: string,
  pathname: string,
  body: string,
): GmailAnswer | undefined {
  if (pathname === "/__control/fault" && method === "POST") {
    const parsed = parseJsonBody(body) ?? {};
    armFaultsInto(runtime.faults, parsed);
    return json(200, { ok: true, armed: runtime.faults.list() });
  }
  if (pathname === "/__control/fault" && method === "GET") {
    return json(200, { ok: true, armed: runtime.faults.list() });
  }
  if (pathname === "/__control/fault" && method === "DELETE") {
    runtime.faults.clear();
    return json(200, { ok: true, armed: [] });
  }
  if (pathname === "/__control/reset" && method === "POST") {
    const next = resetRuntime();
    return json(200, { ok: true, reset: true, accounts: snapshotAccounts(next) });
  }
  if (pathname === "/__control/state" && method === "GET") {
    return json(200, { ok: true, accounts: snapshotAccounts(runtime) });
  }
  if (pathname === "/__control/revoke" && method === "POST") {
    const parsed = parseJsonBody(body) ?? {};
    const email = asString(parsed.email)?.toLowerCase();
    const token = asString(parsed.token);
    let revoked = 0;
    for (const [key, grant] of [...runtime.accessTokens.entries()]) {
      if (token !== undefined && key !== token) continue;
      if (email !== undefined && grant.email.toLowerCase() !== email) continue;
      runtime.accessTokens.delete(key);
      revoked += 1;
    }
    for (const [key, grant] of [...runtime.refreshTokens.entries()]) {
      if (token !== undefined && key !== token) continue;
      if (email !== undefined && grant.email.toLowerCase() !== email) continue;
      runtime.refreshTokens.delete(key);
      revoked += 1;
    }
    return json(200, { ok: true, revoked });
  }
  return undefined;
}

function handleTokenEndpoint(runtime: FakeRuntime, clientSecret: string, body: string): GmailAnswer {
  const form = new URLSearchParams(body);
  if (form.get("client_secret") !== clientSecret) return json(401, { error: "invalid_client" });
  const grantType = form.get("grant_type");
  if (grantType === "authorization_code") {
    const code = form.get("code") ?? "";
    const consent = runtime.consents.get(code);
    if (consent === undefined) return json(400, { error: "invalid_grant" });
    runtime.consents.delete(code);
    if (form.get("client_id") !== consent.clientId) return json(401, { error: "invalid_client" });
    if (form.get("redirect_uri") !== consent.redirectUri || !verifyPkceS256(form.get("code_verifier") ?? "", consent.challenge)) {
      return json(400, { error: "invalid_grant" });
    }
    const grant: Grant = { email: consent.email, subject: consent.subject, scopes: consent.scopes, clientId: consent.clientId };
    const account = getOrCreateAccount(runtime, consent.email);
    for (const s of consent.scopes) account.grantedScopes.add(s);
    const accessToken = randomToken("qa_goog_at_", 18);
    const refreshToken = randomToken("qa_goog_rt_", 18);
    runtime.accessTokens.set(accessToken, grant);
    runtime.refreshTokens.set(refreshToken, grant);
    return json(200, {
      access_token: accessToken,
      token_type: "Bearer",
      expires_in: 3600,
      scope: consent.scopes.join(" "),
      refresh_token: refreshToken,
    });
  }
  if (grantType === "refresh_token") {
    const refreshToken = form.get("refresh_token") ?? "";
    const grant = runtime.refreshTokens.get(refreshToken);
    if (grant === undefined || form.get("client_id") !== grant.clientId) {
      return json(400, { error: "invalid_grant", error_description: "Token has been expired or revoked." });
    }
    const accessToken = randomToken("qa_goog_at_", 18);
    runtime.accessTokens.set(accessToken, grant);
    return json(200, {
      access_token: accessToken,
      token_type: "Bearer",
      expires_in: 3600,
      scope: grant.scopes.join(" "),
    });
  }
  return json(400, { error: "unsupported_grant_type" });
}

const KNOWN_GOOGLE_SCOPES = new Set([
  "openid",
  "email",
  "profile",
  "https://www.googleapis.com/auth/userinfo.email",
  "https://www.googleapis.com/auth/userinfo.profile",
  "https://www.googleapis.com/auth/gmail.readonly",
  "https://www.googleapis.com/auth/gmail.compose",
  "https://www.googleapis.com/auth/gmail.send",
  "https://www.googleapis.com/auth/gmail.modify",
  "https://www.googleapis.com/auth/calendar.readonly",
  "https://www.googleapis.com/auth/calendar.events",
  "https://www.googleapis.com/auth/calendar",
  GOOGLE_DRIVE_READONLY_SCOPE,
  GOOGLE_DRIVE_SCOPE,
  "https://www.googleapis.com/auth/drive.file",
]);

/**
 * Multi-account Google OAuth2 + Gmail + Calendar v3 + Drive v3 + Docs v1 + Sheets v4 + Slides v1
 * API emulator at the HTTP wire boundary.
 */
export function googleGmailFake(seed: GmailSeed, clientSecret: string) {
  let runtime = createRuntime(seed);
  const resetRuntime = (): FakeRuntime => {
    runtime = createRuntime(seed);
    return runtime;
  };

  const bearerGrant = (headers: IncomingHttpHeaders): Grant | undefined => {
    const auth = typeof headers.authorization === "string" ? headers.authorization : "";
    const matched = /^Bearer (\S+)$/.exec(auth);
    return matched === null ? undefined : runtime.accessTokens.get(matched[1] ?? "");
  };

  return (method: string, url: URL, headers: IncomingHttpHeaders, body: string, rawBytes?: Buffer): GmailAnswer | undefined => {
    if (url.pathname.startsWith("/__control/")) {
      return handleControlRoutes(runtime, resetRuntime, method, url.pathname, body);
    }

    const injected = runtime.faults.consume(method, url.pathname);
    if (injected !== undefined) {
      return buildFaultAnswer(url.pathname, injected);
    }

    if (method === "GET" && url.pathname === "/accounts" && url.searchParams.get("access_type") === "offline") {
      const redirectUri = url.searchParams.get("redirect_uri") ?? "";
      const state = url.searchParams.get("state") ?? "";
      const code = randomToken("", 16);
      const requestedScopes = (url.searchParams.get("scope") ?? "").split(/\s+/).filter(Boolean);
      const emailHeader = typeof headers["x-qa-google-email"] === "string" ? headers["x-qa-google-email"].trim() : "";
      const loginHint = (url.searchParams.get("login_hint") ?? "").trim();
      const email = emailHeader !== "" ? emailHeader : loginHint !== "" ? loginHint : seed.email;
      const account = getOrCreateAccount(runtime, email);
      const includeGranted = url.searchParams.get("include_granted_scopes") === "true";
      const mergedScopes = includeGranted
        ? [...new Set([...account.grantedScopes, ...requestedScopes])]
        : [...new Set(requestedScopes)];
      const normalizedScopes = mergedScopes.filter((s) => KNOWN_GOOGLE_SCOPES.has(s) || s.startsWith("https://www.googleapis.com/auth/"));
      runtime.consents.set(code, {
        email: account.email,
        subject: account.subject,
        scopes: normalizedScopes,
        clientId: url.searchParams.get("client_id") ?? "",
        redirectUri,
        challenge: url.searchParams.get("code_challenge") ?? "",
      });
      const location = `${redirectUri}?${new URLSearchParams({ code, state })}`;
      return { status: 302, type: "text/plain", body: Buffer.from(""), location };
    }

    if (method === "POST" && url.pathname === "/token") {
      return handleTokenEndpoint(runtime, clientSecret, body);
    }

    if (method === "POST" && url.pathname === "/revoke") {
      const form = new URLSearchParams(body);
      const token = form.get("token") ?? "";
      runtime.accessTokens.delete(token);
      runtime.refreshTokens.delete(token);
      return json(200, {});
    }

    if (method === "GET" && url.pathname === "/jwks") {
      return json(200, { keys: [] });
    }

    if (method === "GET" && url.pathname === "/oauth2/v2/userinfo") {
      const grant = bearerGrant(headers);
      if (grant === undefined) return googleError(401, "UNAUTHENTICATED", "Request had invalid authentication credentials.");
      const account = getOrCreateAccount(runtime, grant.email);
      return json(200, { id: account.subject, email: account.email, verified_email: true, name: account.name });
    }

    const gmailPrefix = "/gmail/v1/users/me";
    if (url.pathname.startsWith(`${gmailPrefix}/`)) {
      const grant = bearerGrant(headers);
      if (grant === undefined) return googleError(401, "UNAUTHENTICATED", "Request had invalid authentication credentials.");
      const account = getOrCreateAccount(runtime, grant.email);
      return handleGmailRoutes(account, method, url.pathname.slice(gmailPrefix.length), url, body);
    }

    const calendarPrefix = "/calendar/v3";
    if (url.pathname.startsWith(`${calendarPrefix}/`)) {
      const grant = bearerGrant(headers);
      if (grant === undefined) return googleError(401, "UNAUTHENTICATED", "Request had invalid authentication credentials.");
      const account = getOrCreateAccount(runtime, grant.email);
      return handleCalendarRoutes(account, method, url.pathname.slice(calendarPrefix.length), url, headers, body);
    }

    if (isGoogleWorkspaceDrivePath(url.pathname)) {
      const bytes = rawBytes ?? Buffer.from(body, "utf8");
      const grant = bearerGrant(headers);
      if (grant !== undefined) {
        const account = getOrCreateAccount(runtime, grant.email);
        return handleGoogleDriveWorkspaceRequest(account.drive, grant.scopes, method, url, headers, body, bytes, false);
      }
      if (isCapabilityUrlDriveRequest(method, url)) {
        for (const account of runtime.accounts.values()) {
          if (ownsCapabilityDriveRequest(account.drive, method, url)) {
            return handleGoogleDriveWorkspaceRequest(account.drive, [], method, url, headers, body, bytes, true);
          }
        }
        return googleError(404, "NOT_FOUND", "Resource not found");
      }
      return googleError(401, "UNAUTHENTICATED", "Request had invalid authentication credentials.");
    }

    return undefined;
  };
}

function writeAnswer(res: ServerResponse, answer: GmailAnswer | undefined): void {
  if (answer === undefined) {
    sendJson(res, 404, { error: { code: 404, message: "Not Found", status: "NOT_FOUND" } });
    return;
  }
  if (answer.location !== undefined) {
    sendRedirect(res, answer.location, answer.headers, answer.status);
    return;
  }
  sendBytes(res, answer.status, answer.body, answer.type, answer.headers);
}

interface GoogleServerState {
  handler: ReturnType<typeof googleGmailFake>;
}

/** Start a standalone loopback HTTP server for multi-account Google OAuth2 + Gmail + Calendar + Drive/Docs/Sheets/Slides with fault injection. */
export async function startGoogleProvider(options?: GoogleProviderOptions): Promise<RunningProvider> {
  const seed = options?.seed ?? qaGmail();
  const clientSecret = options?.clientSecret ?? "qa-google-secret";
  const serverOptions: ProviderOptions = {
    ...options,
    maxBodyBytes: options?.maxBodyBytes ?? GOOGLE_MAX_BODY_BYTES,
  };
  return createProviderServer<GoogleServerState>({
    options: serverOptions,
    createInitial: () => ({ handler: googleGmailFake(seed, clientSecret) }),
    serializeState: (state) => {
      const answer = state.handler("GET", new URL("http://127.0.0.1/__control/state"), {}, "");
      return answer === undefined ? {} : (JSON.parse(Buffer.from(answer.body).toString("utf8")) as unknown);
    },
    defaultFaultBody: (fault) => defaultGoogleFaultBody(fault.path, fault),
    onControl: (req: ParsedRequest, res: ServerResponse, ctx) => {
      if (req.pathname === "/__control/revoke" && req.method === "POST") {
        const answer = ctx.getState().handler(req.method, req.url, req.headers, req.rawBody, req.rawBytes);
        writeAnswer(res, answer);
        return true;
      }
      return false;
    },
    onRequest: (req: ParsedRequest, res: ServerResponse, ctx) => {
      const answer = ctx.getState().handler(req.method, req.url, req.headers, req.rawBody, req.rawBytes);
      writeAnswer(res, answer);
    },
  });
}
