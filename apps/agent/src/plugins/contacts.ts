// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { OWNER_EXCLUSIVE_DISCLOSURE_GATE } from "@elizaos/core";
import { type AgentAction, asRecord, readBoolean, readNumber, readString } from "./types.ts";

/** Eliza action name for searching the owner's phone contacts. */
export const CONTACTS_SEARCH_ACTION = "CONTACTS_SEARCH";

/** Default and maximum contact results returned by `CONTACTS_SEARCH`. */
export const CONTACTS_DEFAULT_LIMIT = 10;
export const CONTACTS_MAX_LIMIT = 20;

const BRIDGE_FETCH_CAP = 50;
const DEFAULT_TIMEOUT_MS = 10_000;
const MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
const CONTACTS_CONTEXTS = ["general", "contacts"];
const WORD_TOKEN_PATTERN = /[\p{L}\p{N}]+/gu;

/** Single phone number attached to a contact. */
export interface ContactPhone {
  readonly number: string;
  readonly label: string;
}

/** Single email address attached to a contact. */
export interface ContactEmail {
  readonly address: string;
  readonly label: string;
}

/** Normalized read-only phone contact record. */
export interface ContactEntry {
  readonly id: string;
  readonly displayName: string;
  readonly phones: readonly ContactPhone[];
  readonly emails: readonly ContactEmail[];
  readonly company: string;
  readonly jobTitle: string;
  readonly isFavorite: boolean;
}

/** Contacts backend readiness snapshot. */
export interface ContactsStatus {
  readonly available: boolean;
  readonly permissionGranted: boolean;
}

/** Outcome of 3-tier contact search disambiguation. */
export type ContactResolution =
  | { readonly kind: "exact"; readonly contact: ContactEntry }
  | { readonly kind: "ambiguous"; readonly contacts: readonly ContactEntry[]; readonly truncated: boolean }
  | { readonly kind: "none" };

/** Typed failure raised by a contacts backend. */
export class ContactsError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.name = "ContactsError";
    this.status = status;
    this.code = code;
  }
}

/** Read-only contacts search backend contract. */
export interface ContactsBackend {
  readonly kind: "android-loopback" | "custom" | "unavailable";
  getStatus(signal?: AbortSignal): Promise<ContactsStatus>;
  search(query: string, limit: number, signal?: AbortSignal): Promise<readonly ContactEntry[]>;
}

/** Configuration for the Android Headless Core loopback Contacts bridge client. */
export interface AndroidLoopbackContactsConfig {
  readonly baseUrl: string;
  readonly token: string;
  readonly timeoutMs?: number;
}

/** Options for selecting the contacts backend. */
export interface ContactsBackendOptions {
  readonly backend?: ContactsBackend;
  readonly environment?: Readonly<Record<string, string | undefined>>;
}

/** Normalize a phone string to canonical digits, collapsing 11-digit NANP `1` prefixes to 10 digits. */
export function canonicalPhoneDigits(raw: string): string {
  const digits = raw.replace(/\D/g, "");
  return digits.length === 11 && digits.startsWith("1") ? digits.slice(1) : digits;
}

function normalizeName(raw: string): string {
  return raw.normalize("NFKC").trim().replace(/\s+/g, " ").toLowerCase();
}

function wordTokens(raw: string): readonly string[] {
  return normalizeName(raw).match(WORD_TOKEN_PATTERN) ?? [];
}

function deduplicatePhones(phones: readonly ContactPhone[]): readonly ContactPhone[] {
  const seen = new Set<string>();
  const out: ContactPhone[] = [];
  for (const phone of phones) {
    const number = phone.number.trim();
    if (number === "") continue;
    const canonical = canonicalPhoneDigits(number);
    const key = canonical === "" ? number.toLowerCase() : canonical;
    if (seen.has(key)) continue;
    seen.add(key);
    out.push({ number, label: phone.label.trim() || "Mobile" });
  }
  return out;
}

function deduplicateEmails(emails: readonly ContactEmail[]): readonly ContactEmail[] {
  const seen = new Set<string>();
  const out: ContactEmail[] = [];
  for (const email of emails) {
    const address = email.address.trim();
    if (address === "") continue;
    const key = address.toLowerCase();
    if (seen.has(key)) continue;
    seen.add(key);
    out.push({ address, label: email.label.trim() || "Personal" });
  }
  return out;
}

function normalizeContact(entry: ContactEntry): ContactEntry {
  return {
    id: entry.id.trim(),
    displayName: entry.displayName.trim(),
    phones: deduplicatePhones(entry.phones),
    emails: deduplicateEmails(entry.emails),
    company: entry.company.trim(),
    jobTitle: entry.jobTitle.trim(),
    isFavorite: entry.isFavorite,
  };
}

/**
 * Resolve contacts against `query` using the 3-tier disambiguation hierarchy:
 * 1. Exact ID, normalized display name, email, or canonical phone digits.
 * 2. Unicode whole-word token match on display name (so "Shaw" resolves "Shaw Walters" over "Bradshaw").
 * 3. Substring or multi-token match across display name, company, title, email, or phone digits.
 */
export function resolveContacts(
  contacts: readonly ContactEntry[],
  query: string,
  limit = CONTACTS_DEFAULT_LIMIT,
): ContactResolution {
  const trimmed = query.trim();
  if (trimmed === "" || contacts.length === 0) return { kind: "none" };
  const normalizedQuery = normalizeName(trimmed);
  const queryTokens = wordTokens(trimmed);
  const queryDigits = /[\p{L}@]/u.test(trimmed) ? "" : canonicalPhoneDigits(trimmed);
  const pool = contacts.map(normalizeContact).filter((c) => c.displayName !== "");
  if (pool.length === 0) return { kind: "none" };

  const exactMatches = pool.filter((contact) =>
    contact.id === trimmed
    || contact.id === `sys-${trimmed}`
    || normalizeName(contact.displayName) === normalizedQuery
    || contact.emails.some((email) => email.address.toLowerCase() === normalizedQuery)
    || (queryDigits.length >= 4 && contact.phones.some((phone) => canonicalPhoneDigits(phone.number) === queryDigits)),
  );

  const wordMatches = exactMatches.length > 0 || queryTokens.length === 0
    ? []
    : pool.filter((contact) => {
        const nameTokens = wordTokens(contact.displayName);
        return queryTokens.every((qt) => nameTokens.some((nt) => nt === qt));
      });

  const partialMatches = exactMatches.length > 0 || wordMatches.length > 0
    ? []
    : pool.filter((contact) => {
        const normName = normalizeName(contact.displayName);
        const normCompany = normalizeName(contact.company);
        const normTitle = normalizeName(contact.jobTitle);
        if (
          normName.includes(normalizedQuery)
          || normCompany.includes(normalizedQuery)
          || normTitle.includes(normalizedQuery)
          || contact.emails.some((email) => email.address.toLowerCase().includes(normalizedQuery))
          || (queryDigits !== "" && contact.phones.some((phone) => canonicalPhoneDigits(phone.number).includes(queryDigits)))
        ) {
          return true;
        }
        if (queryTokens.length > 1) {
          const combined = [normName, normCompany, normTitle, ...contact.emails.map((e) => e.address.toLowerCase())].join(" ");
          return queryTokens.every((qt) => combined.includes(qt));
        }
        return false;
      });

  const winners = (exactMatches.length > 0 ? exactMatches : wordMatches.length > 0 ? wordMatches : partialMatches)
    .slice()
    .sort((a, b) => a.displayName.toLowerCase().localeCompare(b.displayName.toLowerCase()));

  if (winners.length === 0) return { kind: "none" };

  const deduped: ContactEntry[] = [];
  const seenKeys = new Set<string>();
  for (const contact of winners) {
    const primaryDigits = contact.phones[0] !== undefined ? canonicalPhoneDigits(contact.phones[0].number) : "";
    const dedupKey = primaryDigits !== "" ? `${normalizeName(contact.displayName)}|${primaryDigits}` : contact.id;
    if (seenKeys.has(dedupKey)) continue;
    seenKeys.add(dedupKey);
    deduped.push(contact);
  }

  const capped = deduped.slice(0, Math.max(1, Math.min(limit, CONTACTS_MAX_LIMIT)));
  if (deduped.length === 1) return { kind: "exact", contact: deduped[0] };
  return { kind: "ambiguous", contacts: capped, truncated: capped.length < deduped.length };
}

function parseLoopbackUrl(raw: string): URL {
  let parsed: URL;
  try {
    parsed = new URL(raw.trim());
  } catch {
    throw new ContactsError(500, "CONTACTS_INVALID_BRIDGE_URL", "ALPHA_CONTACTS_BRIDGE_URL is not a valid URL.");
  }
  if (parsed.protocol !== "http:" || parsed.hostname !== "127.0.0.1" || parsed.username !== "" || parsed.password !== "") {
    throw new ContactsError(
      500,
      "CONTACTS_INVALID_BRIDGE_URL",
      "ALPHA_CONTACTS_BRIDGE_URL must target http://127.0.0.1:<port> with no credentials.",
    );
  }
  const port = Number(parsed.port);
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    throw new ContactsError(500, "CONTACTS_INVALID_BRIDGE_URL", "ALPHA_CONTACTS_BRIDGE_URL must include an explicit loopback port.");
  }
  return parsed;
}

function decodeContact(raw: unknown): ContactEntry | undefined {
  const record = asRecord(raw);
  const id = readString(record, "id");
  const displayName = readString(record, "displayName");
  if (id === undefined || displayName === undefined) return undefined;
  const rawPhones = Array.isArray(record.phones) ? record.phones : [];
  const phones: ContactPhone[] = [];
  for (const entry of rawPhones) {
    const p = asRecord(entry);
    const number = readString(p, "number");
    if (number !== undefined) {
      phones.push({ number, label: readString(p, "label") ?? "Mobile" });
    }
  }
  const rawEmails = Array.isArray(record.emails) ? record.emails : [];
  const emails: ContactEmail[] = [];
  for (const entry of rawEmails) {
    const e = asRecord(entry);
    const address = readString(e, "address");
    if (address !== undefined) {
      emails.push({ address, label: readString(e, "label") ?? "Personal" });
    }
  }
  return {
    id,
    displayName,
    phones: deduplicatePhones(phones),
    emails: deduplicateEmails(emails),
    company: readString(record, "company") ?? "",
    jobTitle: readString(record, "jobTitle") ?? "",
    isFavorite: readBoolean(record, "isFavorite") === true,
  };
}

/** Authenticated `127.0.0.1` loopback HTTP client for Android Headless Core's `AlphaContactsBridge`. */
export class AndroidLoopbackContactsBackend implements ContactsBackend {
  readonly kind = "android-loopback" as const;
  private readonly endpointOrigin: string;
  private readonly pathPrefix: string;
  private readonly authHeader: string;
  private readonly requestTimeoutMs: number;

  constructor(config: AndroidLoopbackContactsConfig) {
    const parsed = parseLoopbackUrl(config.baseUrl);
    const cleanedToken = config.token.trim();
    if (cleanedToken.length < 16) {
      throw new ContactsError(500, "CONTACTS_INVALID_BRIDGE_TOKEN", "ALPHA_CONTACTS_BRIDGE_TOKEN must be a non-empty bearer token.");
    }
    this.endpointOrigin = `http://127.0.0.1:${Number(parsed.port)}`;
    this.pathPrefix = parsed.pathname.replace(/\/+$/, "");
    this.authHeader = `Bearer ${cleanedToken}`;
    this.requestTimeoutMs = config.timeoutMs ?? DEFAULT_TIMEOUT_MS;
  }

  private static classifyFetchError(caught: unknown, signal: AbortSignal | undefined, label: string): ContactsError {
    if (signal?.aborted) {
      return new ContactsError(499, "ABORTED", "Contacts request was aborted.");
    }
    if (caught instanceof Error && (caught.name === "TimeoutError" || caught.name === "AbortError")) {
      return new ContactsError(504, "CONTACTS_TIMEOUT", "Contacts bridge request timed out.");
    }
    const detail = caught instanceof Error ? caught.message : "unknown transport error";
    return new ContactsError(502, "CONTACTS_UNREACHABLE", `${label}: ${detail}`);
  }

  private async requestGetJson(endpoint: string, signal?: AbortSignal): Promise<Record<string, unknown>> {
    if (signal?.aborted) {
      throw new ContactsError(499, "ABORTED", "Contacts request was aborted.");
    }
    const deadline = AbortSignal.timeout(this.requestTimeoutMs);
    const requestSignal = signal === undefined ? deadline : AbortSignal.any([signal, deadline]);
    let reply: Response;
    try {
      reply = await fetch(`${this.endpointOrigin}${this.pathPrefix}${endpoint}`, {
        method: "GET",
        signal: requestSignal,
        headers: {
          Authorization: this.authHeader,
          Accept: "application/json",
        },
      });
    } catch (caught) {
      throw AndroidLoopbackContactsBackend.classifyFetchError(caught, signal, "Contacts bridge unreachable");
    }

    let rawBytes: ArrayBuffer;
    try {
      rawBytes = await reply.arrayBuffer();
    } catch (caught) {
      throw AndroidLoopbackContactsBackend.classifyFetchError(caught, signal, "Contacts bridge response stream error");
    }
    if (rawBytes.byteLength > MAX_RESPONSE_BYTES) {
      throw new ContactsError(502, "CONTACTS_RESPONSE_TOO_LARGE", "Contacts bridge response exceeded size limit.");
    }
    const bodyText = new TextDecoder("utf-8").decode(rawBytes);
    let decoded: Record<string, unknown>;
    try {
      decoded = asRecord(bodyText.trim() === "" ? {} : JSON.parse(bodyText));
    } catch {
      throw new ContactsError(502, "CONTACTS_MALFORMED_JSON", "Contacts bridge returned invalid JSON.");
    }
    if (!reply.ok || decoded.ok === false) {
      const errCode = readString(decoded, "code") ?? "CONTACTS_UPSTREAM_ERROR";
      const errMessage = readString(decoded, "error") ?? `Contacts bridge returned HTTP ${reply.status}.`;
      throw new ContactsError(reply.status >= 400 ? reply.status : 502, errCode, errMessage);
    }
    return decoded;
  }

  async getStatus(signal?: AbortSignal): Promise<ContactsStatus> {
    const body = await this.requestGetJson("/status", signal);
    return {
      available: readBoolean(body, "available") === true,
      permissionGranted: readBoolean(body, "permissionGranted") === true,
    };
  }

  async search(query: string, limit: number, signal?: AbortSignal): Promise<readonly ContactEntry[]> {
    const bounded = Math.max(1, Math.min(Math.trunc(limit), 50));
    const params = new URLSearchParams({ q: query.trim(), limit: String(bounded) });
    const body = await this.requestGetJson(`/search?${params.toString()}`, signal);
    const rawList = Array.isArray(body.contacts) ? body.contacts : [];
    const contacts: ContactEntry[] = [];
    for (const item of rawList) {
      const decoded = decodeContact(item);
      if (decoded !== undefined) contacts.push(decoded);
    }
    return contacts;
  }
}

class UnavailableContactsBackend implements ContactsBackend {
  readonly kind = "unavailable" as const;
  private readonly reason: string;

  constructor(reason: string) {
    this.reason = reason;
  }

  getStatus(): Promise<ContactsStatus> {
    return Promise.resolve({ available: false, permissionGranted: false });
  }

  search(): Promise<readonly ContactEntry[]> {
    return Promise.reject(new ContactsError(503, "CONTACTS_UNAVAILABLE", this.reason));
  }
}

/** Select the contacts backend for the current runtime environment. */
export function selectContactsBackend(options: ContactsBackendOptions = {}): ContactsBackend {
  if (options.backend !== undefined) return options.backend;
  const env = options.environment ?? process.env;
  const bridgeUrl = env.ALPHA_CONTACTS_BRIDGE_URL?.trim() ?? "";
  const bridgeToken = env.ALPHA_CONTACTS_BRIDGE_TOKEN?.trim() ?? "";
  if (bridgeUrl === "" || bridgeToken === "") {
    return new UnavailableContactsBackend("Contacts bridge is not configured on this device.");
  }
  try {
    return new AndroidLoopbackContactsBackend({ baseUrl: bridgeUrl, token: bridgeToken });
  } catch (error) {
    if (error instanceof ContactsError) return new UnavailableContactsBackend("Contacts bridge is misconfigured on this device.");
    throw error;
  }
}

function refusal(text: string, code: string) {
  return {
    success: false as const,
    text,
    userFacingText: text,
    verifiedUserFacing: true,
    data: { refusal: code },
  };
}

function formatContactSummary(contact: ContactEntry): string {
  const parts: string[] = [contact.displayName];
  for (const phone of contact.phones) {
    parts.push(`${phone.label}: ${phone.number}`);
  }
  for (const email of contact.emails) {
    parts.push(`${email.label}: ${email.address}`);
  }
  if (contact.jobTitle !== "" && contact.company !== "") {
    parts.push(`${contact.jobTitle}, ${contact.company}`);
  } else if (contact.company !== "") {
    parts.push(contact.company);
  } else if (contact.jobTitle !== "") {
    parts.push(contact.jobTitle);
  }
  return parts.join(" | ");
}

function validateLimit(raw: number | undefined): number | undefined {
  if (raw === undefined) return CONTACTS_DEFAULT_LIMIT;
  if (!Number.isInteger(raw) || raw < 1 || raw > CONTACTS_MAX_LIMIT) return undefined;
  return raw;
}

/** Create the read-only `CONTACTS_SEARCH` action backed by `backend`. */
export function contactsActions(backend: ContactsBackend): readonly AgentAction[] {
  const searchContacts: AgentAction = {
    name: CONTACTS_SEARCH_ACTION,
    similes: ["FIND_CONTACT", "SEARCH_CONTACTS", "LOOKUP_CONTACT", "GET_CONTACT"],
    contexts: CONTACTS_CONTEXTS,
    disclosureGate: OWNER_EXCLUSIVE_DISCLOSURE_GATE,
    description: "Search the owner's phone contacts by name, phone number, email address, or company; read-only. Returns matching contact details with exact and whole-word disambiguation.",
    parameters: [
      {
        name: "query",
        description: "Person's name, phone number, email address, or company to look up in Contacts.",
        required: true,
        schema: { type: "string" },
      },
      {
        name: "limit",
        description: `Maximum number of matching contacts to return (1-${CONTACTS_MAX_LIMIT}, default ${CONTACTS_DEFAULT_LIMIT}).`,
        required: false,
        schema: { type: "number" },
      },
    ],
    validate: () => Promise.resolve(true),
    handler: async (_runtime, _message, _state, options) => {
      const params = asRecord(options?.parameters);
      const query = readString(params, "query");
      if (query === undefined) {
        return refusal("Say which name, phone number, email, or company to look up in Contacts.", "INVALID_ARGUMENT");
      }
      const limit = validateLimit(readNumber(params, "limit"));
      if (limit === undefined) {
        return refusal(`Contacts limit must be an integer between 1 and ${CONTACTS_MAX_LIMIT}.`, "INVALID_ARGUMENT");
      }
      try {
        const fetchLimit = Math.min(BRIDGE_FETCH_CAP, Math.max(limit * 2, 25));
        const candidates = await backend.search(query, fetchLimit);
        const resolved = resolveContacts(candidates, query, limit);
        if (resolved.kind === "none") {
          const text = `No contacts matched ${JSON.stringify(query)}.`;
          return {
            success: true as const,
            text,
            data: { resolution: "none", query, matches: [] },
          };
        }
        if (resolved.kind === "exact") {
          const contact = resolved.contact;
          const text = `Found 1 contact matching ${JSON.stringify(query)}: ${formatContactSummary(contact)}`;
          return {
            success: true as const,
            text,
            data: { resolution: "exact", query, match: contact, matches: [contact] },
          };
        }
        const lines = resolved.contacts.map((contact) => `- ${formatContactSummary(contact)}`);
        const count = `${resolved.truncated ? "more than " : ""}${resolved.contacts.length}`;
        const text = `Found ${count} contacts matching ${JSON.stringify(query)}:\n${lines.join("\n")}`;
        return {
          success: true as const,
          text,
          data: { resolution: "ambiguous", query, matches: resolved.contacts },
        };
      } catch (error) {
        if (error instanceof ContactsError) {
          if (error.code === "PERMISSION_DENIED" || error.status === 403) {
            return refusal(
              "Contacts access is not granted on this phone. Open Contacts to allow access, then ask again.",
              "PERMISSION_DENIED",
            );
          }
          if (error.code === "CONTACTS_UNAVAILABLE") {
            return refusal("Contacts search is not available on this device right now.", "CONTACTS_UNAVAILABLE");
          }
          return refusal(error.message, error.code);
        }
        return refusal("Contacts could not be reached right now. Try again shortly.", "CONTACTS_UNREACHABLE");
      }
    },
  };

  return [searchContacts];
}
