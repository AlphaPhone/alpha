import { randomBytes } from "node:crypto";
import type { IncomingHttpHeaders } from "node:http";

/** One message of the fake mailbox: who sent it, its subject and body, how long ago it arrived, and its Gmail labels. */
export interface SeededMail {
  readonly id: string;
  readonly from: string;
  readonly subject: string;
  readonly text?: string;
  readonly html?: string;
  /** Minutes before the moment a read asks; under a day, never before the start of today in the harness's own zone. */
  readonly ago: number;
  readonly labels: readonly string[];
}

/** What the fake Gmail holds: the account's Google subject and name, and its messages. Its address is the owner's. */
export interface MailSeed { readonly subject: string; readonly name: string; readonly messages: readonly SeededMail[] }

/** One answer of the fake, as the cloud reads it off the wire. */
export interface MailAnswer { readonly status: number; readonly type: string; readonly body: Uint8Array }

const day = 24 * 60 * 60_000;

/** The mail of every QA case that reads Gmail (`matrix/inbox.json`): today's from Lena Ruiz and Acme Billing, one unread important message that asks for an answer, an older one from Sam Lee and read newsletters. */
export const qaMail: MailSeed = {
  subject: "104857600000000000001",
  name: "Alpha Owner",
  messages: [
    { id: "qacontract01", from: "Lena Ruiz <lena.ruiz@example.com>", subject: "Contract needs your signature by Friday", text: "Hi, the contract for the spring project needs your signature by Friday. Could you sign it and send it back to me? Thanks, Lena", ago: 35, labels: ["INBOX", "UNREAD", "IMPORTANT", "CATEGORY_PERSONAL"] },
    { id: "qatacos01", from: "Lena Ruiz <lena.ruiz@example.com>", subject: "Friday tacos", text: "Hey! Tacos are at 7 pm this Friday at Casa Verde. Could you bring limes? See you there, Lena", ago: 70, labels: ["INBOX", "CATEGORY_PERSONAL"] },
    { id: "qainvoice01", from: "Acme Billing <billing@acme.example>", subject: "Your December invoice", html: "<html><body><table><tr><td><h1>Acme</h1><p>Your December invoice is ready.</p><p>Invoice total: <b>$42.10</b></p><p>Payment is due <b>December 15</b>.</p><p>Thank you for your business.</p></td></tr></table></body></html>", ago: 140, labels: ["INBOX", "CATEGORY_UPDATES"] },
    { id: "qadigest01", from: "The Weekly Digest <news@digest.example>", subject: "This week in phones", text: "Five stories about phones this week.", ago: 2 * 1440 + 60, labels: ["INBOX", "CATEGORY_PROMOTIONS"] },
    { id: "qahike01", from: "Sam Lee <sam.lee@example.com>", subject: "Photos from the hike", text: "Here are the photos from Saturday's hike.", ago: 3 * 1440, labels: ["INBOX", "CATEGORY_PERSONAL"] },
    { id: "qadigest02", from: "City Events <events@city.example>", subject: "Weekend events near you", text: "Markets, music and more this weekend.", ago: 4 * 1440, labels: ["INBOX", "CATEGORY_PROMOTIONS"] },
  ],
};

const json = (status: number, body: unknown): MailAnswer => ({ status, type: "application/json", body: Buffer.from(JSON.stringify(body)) });
const data = (text: string) => Buffer.from(text, "utf8").toString("base64url");
const notFound = json(404, { error: { code: 404, status: "NOT_FOUND" } });
const unauthenticated = json(401, { error: { code: 401, status: "UNAUTHENTICATED" } });

function receivedAt(mail: SeededMail, now: number, index: number): number {
  if (mail.ago >= 1440) return now - mail.ago * 60_000;
  const today = new Date(now);
  today.setHours(0, 0, 0, 0);
  return Math.max(now - mail.ago * 60_000, today.getTime() + (index + 1) * 60_000);
}

interface Shown { readonly mail: SeededMail; readonly at: number; readonly headers: readonly { readonly name: string; readonly value: string }[] }

function headersOf(mail: SeededMail, at: number, address: string) {
  return [
    { name: "From", value: mail.from }, { name: "To", value: address }, { name: "Subject", value: mail.subject },
    { name: "Date", value: new Date(at).toUTCString() }, { name: "Message-ID", value: `<${mail.id}@mail.example>` },
    { name: "Content-Type", value: mail.html === undefined ? "text/plain; charset=utf-8" : "text/html; charset=utf-8" },
  ];
}

const plainOf = (mail: SeededMail) => mail.text ?? (mail.html ?? "").replace(/<[^>]+>/gu, " ").replace(/\s+/gu, " ").trim();

function payload({ mail, headers }: Shown, format: string, only: readonly string[]) {
  if (format === "metadata") return { mimeType: mail.html === undefined ? "text/plain" : "text/html", headers: only.length === 0 ? headers : headers.filter((one) => only.some((name) => name.toLowerCase() === one.name.toLowerCase())) };
  const body = mail.html ?? mail.text ?? "";
  return { partId: "", mimeType: mail.html === undefined ? "text/plain" : "text/html", filename: "", headers, body: { size: Buffer.byteLength(body), data: data(body) } };
}

function message(shown: Shown, format: string, only: readonly string[], history: number) {
  return {
    id: shown.mail.id, threadId: shown.mail.id, labelIds: [...shown.mail.labels], historyId: String(history), snippet: plainOf(shown.mail).slice(0, 120),
    internalDate: String(shown.at), sizeEstimate: 1024, ...(format === "minimal" ? {} : { payload: payload(shown, format, only) }),
  };
}

const units: Readonly<Record<string, number>> = { m: 30 * day, d: day, h: 60 * 60_000, y: 365 * day };

function instant(value: string): number | undefined {
  if (/^\d{9,}$/u.test(value)) return Number(value) * 1000;
  const dated = /^(\d{4})[/-](\d{1,2})[/-](\d{1,2})$/u.exec(value);
  return dated === null ? undefined : new Date(Number(dated[1]), Number(dated[2]) - 1, Number(dated[3])).getTime();
}

const folders: Readonly<Record<string, string>> = { inbox: "INBOX", sent: "SENT", drafts: "DRAFT", draft: "DRAFT", spam: "SPAM", trash: "TRASH", starred: "STARRED", important: "IMPORTANT", unread: "UNREAD" };

/** Whether the one search term `term` of Gmail's query language holds of `shown`, at `now`; an operator this fake does not know holds. */
function holds(shown: Shown, term: string, now: number): boolean {
  if (term.startsWith("-")) return !holds(shown, term.slice(1), now);
  const labels = shown.mail.labels;
  const [operator = "", ...rest] = term.split(":");
  const value = rest.join(":").replace(/^"|"$/gu, "").toLowerCase();
  const header = (name: string) => (shown.headers.find((one) => one.name === name)?.value ?? "").toLowerCase();
  if (rest.length === 0) return `${shown.headers.map((one) => one.value).join(" ")} ${plainOf(shown.mail)}`.toLowerCase().includes(term.replace(/^"|"$/gu, "").toLowerCase());
  switch (operator.toLowerCase()) {
    case "in": return value === "all" || value === "anywhere" || labels.includes(folders[value] ?? value.toUpperCase());
    case "is": return value === "read" ? !labels.includes("UNREAD") : labels.includes(folders[value] ?? value.toUpperCase());
    case "label": return labels.some((label) => label.toLowerCase() === value);
    case "category": return labels.includes(`CATEGORY_${value.toUpperCase()}`);
    case "from": case "to": case "subject": return header(operator === "from" ? "From" : operator === "to" ? "To" : "Subject").includes(value);
    case "newer_than": case "older_than": {
      const span = /^(\d+)([dmhy])$/u.exec(value);
      if (span === null) return true;
      const since = now - Number(span[1]) * (units[span[2] ?? "d"] ?? day);
      return operator === "newer_than" ? shown.at >= since : shown.at < since;
    }
    case "after": case "before": {
      const at = instant(value);
      return at === undefined || (operator === "after" ? shown.at >= at : shown.at < at);
    }
    default: return true;
  }
}

function matches(shown: Shown, query: URLSearchParams, now: number): boolean {
  if (!query.getAll("labelIds").every((label) => shown.mail.labels.includes(label))) return false;
  const terms = (query.get("q") ?? "").match(/-?\w+:"[^"]*"|-?"[^"]*"|\S+/gu) ?? [];
  const asksHidden = terms.some((term) => /^in:(spam|trash|anywhere)$/iu.test(term)) || query.get("includeSpamTrash") === "true";
  if (!asksHidden && (shown.mail.labels.includes("SPAM") || shown.mail.labels.includes("TRASH"))) return false;
  return terms.filter((term) => !/^(OR|AND|\{|\}|\(|\))$/u.test(term)).every((term) => holds(shown, term, now));
}

/** The fake as the harness drives it: the Google endpoints the cloud calls, and the owner's consent at Google's sheet. */
export interface GmailFake {
  /** Google's OAuth token endpoint, userinfo and Gmail API, under `/token` and `/api`. */
  readonly answer: (method: string, url: URL, headers: IncomingHttpHeaders, body: string) => MailAnswer | undefined;
  /** The owner granting every scope Google's sheet at `authorizeUrl` asks for: the code Google sends back to the cloud's callback. */
  readonly consent: (authorizeUrl: string) => string;
}

/**
 * Gmail as the local cloud's managed Google connection calls it, faked once at that network boundary: the OAuth code and
 * refresh grants, userinfo, and the Gmail API's reads (profile, history, message lists under Gmail's own search terms,
 * messages, threads and drafts), over `seed`'s messages, for the account `address` whose client secret is `secret`.
 */
export function gmailFake(seed: MailSeed, address: string, secret: string): GmailFake {
  const codes = new Map<string, string>();
  const grants = new Map<string, string>();
  const access = new Set<string>();
  const history = 4200;
  const token = () => randomBytes(18).toString("base64url");
  const shownAll = (now: number): Shown[] => seed.messages.map((mail, index) => {
    const at = receivedAt(mail, now, seed.messages.length - index);
    return { mail, at, headers: headersOf(mail, at, address) };
  }).toSorted((left, right) => right.at - left.at);
  const issued = (refresh: string) => {
    const bearer = token();
    access.add(bearer);
    return json(200, { access_token: bearer, refresh_token: refresh, expires_in: 3600, scope: grants.get(refresh), token_type: "Bearer" });
  };
  function granted(form: URLSearchParams): MailAnswer {
    if (form.get("client_secret") !== secret) return json(401, { error: "invalid_client" });
    if (form.get("grant_type") === "authorization_code") {
      const refresh = codes.get(form.get("code") ?? "");
      if (refresh === undefined) return json(400, { error: "invalid_grant" });
      codes.delete(form.get("code") ?? "");
      return issued(refresh);
    }
    const refresh = form.get("refresh_token") ?? "";
    return grants.has(refresh) ? issued(refresh) : json(400, { error: "invalid_grant", error_description: "Token has been expired or revoked." });
  }
  function read(method: string, rest: string, query: URLSearchParams): MailAnswer | undefined {
    if (method !== "GET") return undefined;
    const now = Date.now();
    const all = shownAll(now);
    const format = query.get("format") ?? "full";
    const only = query.getAll("metadataHeaders");
    if (rest === "/profile") return json(200, { emailAddress: address, historyId: String(history), messagesTotal: all.length, threadsTotal: all.length });
    if (rest === "/history") return json(200, { historyId: String(history) });
    if (rest === "/labels") return json(200, { labels: ["INBOX", "UNREAD", "STARRED", "IMPORTANT", "SENT", "DRAFT", "TRASH", "SPAM"].map((id) => ({ id, name: id, type: "system" })) });
    if (rest === "/drafts") return json(200, { resultSizeEstimate: 0 });
    if (rest === "/messages") {
      const found = all.filter((shown) => matches(shown, query, now));
      const start = Number(query.get("pageToken") ?? "0");
      const end = start + Number(query.get("maxResults") ?? "100");
      return json(200, { messages: found.slice(start, end).map(({ mail }) => ({ id: mail.id, threadId: mail.id })), resultSizeEstimate: found.length, ...(end < found.length ? { nextPageToken: String(end) } : {}) });
    }
    const one = /^\/(messages|threads)\/([A-Za-z0-9_-]+)$/u.exec(rest);
    const shown = one === null ? undefined : all.find(({ mail }) => mail.id === one[2]);
    if (one === null) return undefined;
    if (shown === undefined) return notFound;
    return json(200, one[1] === "threads" ? { id: shown.mail.id, historyId: String(history), messages: [message(shown, format, only, history)] } : message(shown, format, only, history));
  }
  return {
    answer(method, url, headers, body) {
      if (method === "POST" && url.pathname === "/token") return granted(new URLSearchParams(body));
      if (!url.pathname.startsWith("/api/")) return undefined;
      const bearer = /^Bearer (\S+)$/u.exec(String(headers.authorization ?? ""))?.[1];
      if (bearer === undefined || !access.has(bearer)) return unauthenticated;
      if (method === "GET" && url.pathname === "/api/oauth2/v2/userinfo") return json(200, { id: seed.subject, email: address, verified_email: true, name: seed.name });
      const gmail = "/api/gmail/v1/users/me";
      return url.pathname.startsWith(`${gmail}/`) ? read(method, url.pathname.slice(gmail.length), url.searchParams) : undefined;
    },
    consent(authorizeUrl) {
      const code = `4/0Aqa-${token()}`;
      const refresh = `1//qa-${token()}`;
      grants.set(refresh, new URL(authorizeUrl).searchParams.get("scope") ?? "");
      codes.set(code, refresh);
      return code;
    },
  };
}
