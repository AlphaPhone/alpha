import { createHash, randomBytes } from "node:crypto";
import type { IncomingHttpHeaders } from "node:http";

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
}

/** What the fake Google OAuth + Gmail provider holds for one local QA cloud run. */
export interface GmailSeed {
  readonly email: string;
  readonly subject: string;
  readonly messages: readonly SeededMail[];
}

/** One answer of the fake, as the cloud's Google provider reads it off the wire. */
export interface GmailAnswer {
  readonly status: number;
  readonly type: string;
  readonly body: Uint8Array;
  readonly location?: string;
}

const minuteMs = 60_000;
const hourMs = 3_600_000;
const dayMs = 86_400_000;

/**
 * The seeded mailbox a QA run's connected Gmail account holds: today's mail from Lena Ruiz (one unread important
 * contract message and one plain-text Friday tacos message) and Acme Billing (one formatted HTML December invoice),
 * plus older read mail from Sam Lee and a newsletter.
 */
export function qaGmail(now = Date.now(), email = "gmail@alpha.test"): GmailSeed {
  const startOfDay = new Date(now);
  startOfDay.setHours(0, 0, 0, 0);
  const floor = startOfDay.getTime() + minuteMs;
  const today = (minutesAgo: number) => Math.max(floor, now - minutesAgo * minuteMs);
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

const s256 = (verifier: string) => createHash("sha256").update(verifier, "ascii").digest("base64url");
const encodePart = (text: string) => Buffer.from(text, "utf8").toString("base64url");

function json(status: number, body: unknown): GmailAnswer {
  return { status, type: "application/json", body: Buffer.from(JSON.stringify(body)) };
}

function headersOf(message: SeededMail): readonly { readonly name: string; readonly value: string }[] {
  return [
    { name: "From", value: message.from },
    { name: "To", value: message.to.join(", ") },
    ...(message.cc !== undefined && message.cc.length > 0 ? [{ name: "Cc", value: message.cc.join(", ") }] : []),
    { name: "Subject", value: message.subject },
    { name: "Date", value: new Date(message.receivedAt).toUTCString() },
    { name: "Message-ID", value: `<${message.id}@qa.alpha.test>` },
  ];
}

function payloadOf(message: SeededMail, format: string, metadataHeaders: readonly string[]) {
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

function shown(message: SeededMail, historyId: string, format: string, metadataHeaders: readonly string[]) {
  const snippet = message.snippet ?? message.bodyText ?? "";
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
  const pattern = /-?[a-z_]+:"[^"]*"|"[^"]*"|\S+/gi;
  for (const match of query.matchAll(pattern)) {
    const token = match[0].replace(/^[({]+|[)}]+$/g, "");
    if (token !== "") tokens.push(token);
  }
  return tokens;
}

function matchesTerm(message: SeededMail, rawTerm: string, now: number): boolean {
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

function matchesQuery(message: SeededMail, query: URLSearchParams, now: number): boolean {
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

/**
 * Google OAuth2 + Gmail API as the local cloud's `managedGoogle` provider calls it, faked once at that network
 * boundary: `/accounts`, `/token`, `/revoke`, `/oauth2/v2/userinfo`, and `/gmail/v1/users/me/*`, answering from `seed`.
 */
export function googleGmailFake(seed: GmailSeed, clientSecret: string) {
  const consents = new Map<string, Consent>();
  const accessTokens = new Map<string, Grant>();
  const refreshTokens = new Map<string, Grant>();
  const historyId = "1001";
  const byId = new Map(seed.messages.map((message) => [message.id, message]));

  const bearerGrant = (headers: IncomingHttpHeaders): Grant | undefined => {
    const auth = typeof headers.authorization === "string" ? headers.authorization : "";
    const matched = /^Bearer (\S+)$/.exec(auth);
    return matched === null ? undefined : accessTokens.get(matched[1] ?? "");
  };

  return (method: string, url: URL, headers: IncomingHttpHeaders, body: string): GmailAnswer | undefined => {
    if (method === "GET" && url.pathname === "/accounts" && url.searchParams.get("access_type") === "offline") {
      const redirectUri = url.searchParams.get("redirect_uri") ?? "";
      const state = url.searchParams.get("state") ?? "";
      const code = randomBytes(16).toString("base64url");
      const scopes = (url.searchParams.get("scope") ?? "").split(/\s+/).filter(Boolean);
      const emailHeader = typeof headers["x-qa-google-email"] === "string" ? headers["x-qa-google-email"].trim() : "";
      const email = emailHeader === "" ? seed.email : emailHeader;
      const subject = email === seed.email ? seed.subject : `qa-google-${createHash("sha256").update(email).digest("hex").slice(0, 12)}`;
      consents.set(code, {
        email,
        subject,
        scopes,
        clientId: url.searchParams.get("client_id") ?? "",
        redirectUri,
        challenge: url.searchParams.get("code_challenge") ?? "",
      });
      const location = `${redirectUri}?${new URLSearchParams({ code, state })}`;
      return { status: 302, type: "text/plain", body: Buffer.from(""), location };
    }

    if (method === "POST" && url.pathname === "/token") {
      const form = new URLSearchParams(body);
      if (form.get("client_secret") !== clientSecret) return json(401, { error: "invalid_client" });
      const grantType = form.get("grant_type");
      if (grantType === "authorization_code") {
        const code = form.get("code") ?? "";
        const consent = consents.get(code);
        if (consent === undefined) return json(400, { error: "invalid_grant" });
        consents.delete(code);
        if (form.get("client_id") !== consent.clientId) return json(401, { error: "invalid_client" });
        if (form.get("redirect_uri") !== consent.redirectUri || s256(form.get("code_verifier") ?? "") !== consent.challenge) {
          return json(400, { error: "invalid_grant" });
        }
        const grant: Grant = { email: consent.email, subject: consent.subject, scopes: consent.scopes, clientId: consent.clientId };
        const accessToken = `qa_goog_at_${randomBytes(18).toString("base64url")}`;
        const refreshToken = `qa_goog_rt_${randomBytes(18).toString("base64url")}`;
        accessTokens.set(accessToken, grant);
        refreshTokens.set(refreshToken, grant);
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
        const grant = refreshTokens.get(refreshToken);
        if (grant === undefined || form.get("client_id") !== grant.clientId) return json(400, { error: "invalid_grant" });
        const accessToken = `qa_goog_at_${randomBytes(18).toString("base64url")}`;
        accessTokens.set(accessToken, grant);
        return json(200, {
          access_token: accessToken,
          token_type: "Bearer",
          expires_in: 3600,
          scope: grant.scopes.join(" "),
        });
      }
      return json(400, { error: "unsupported_grant_type" });
    }

    if (method === "POST" && url.pathname === "/revoke") {
      const form = new URLSearchParams(body);
      const token = form.get("token") ?? "";
      accessTokens.delete(token);
      refreshTokens.delete(token);
      return json(200, {});
    }

    if (method === "GET" && url.pathname === "/jwks") {
      return json(200, { keys: [] });
    }

    if (method === "GET" && url.pathname === "/oauth2/v2/userinfo") {
      const grant = bearerGrant(headers);
      if (grant === undefined) return json(401, { error: { code: 401, status: "UNAUTHENTICATED" } });
      return json(200, { id: grant.subject, email: grant.email, verified_email: true, name: "Alpha Owner" });
    }

    const prefix = "/gmail/v1/users/me";
    if (!url.pathname.startsWith(`${prefix}/`)) return undefined;
    const grant = bearerGrant(headers);
    if (grant === undefined) return json(401, { error: { code: 401, status: "UNAUTHENTICATED" } });
    const rest = url.pathname.slice(prefix.length);

    if (method === "GET" && rest === "/profile") {
      return json(200, { emailAddress: grant.email, historyId });
    }

    if (method === "GET" && rest === "/history") {
      return json(200, { historyId });
    }

    if (method === "GET" && rest === "/messages") {
      const now = Date.now();
      const rows = seed.messages
        .filter((message) => !message.labels.includes("DRAFT") && matchesQuery(message, url.searchParams, now))
        .toSorted((left, right) => right.receivedAt - left.receivedAt);
      const maxResults = Math.max(1, Math.min(100, Number(url.searchParams.get("maxResults") ?? "100") || 100));
      const offset = Math.max(0, Number(url.searchParams.get("pageToken") ?? "0") || 0);
      const page = rows.slice(offset, offset + maxResults);
      const next = offset + maxResults < rows.length ? String(offset + maxResults) : undefined;
      return json(200, {
        messages: page.map((message) => ({ id: message.id, threadId: message.threadId })),
        resultSizeEstimate: rows.length,
        ...(next === undefined ? {} : { nextPageToken: next }),
      });
    }

    const messageMatch = /^\/messages\/([A-Za-z0-9_-]+)$/.exec(rest);
    if (method === "GET" && messageMatch !== null) {
      const message = byId.get(messageMatch[1] ?? "");
      if (message === undefined) return json(404, { error: { code: 404, status: "NOT_FOUND" } });
      const format = url.searchParams.get("format") ?? "full";
      return json(200, shown(message, historyId, format, url.searchParams.getAll("metadataHeaders")));
    }

    const threadMatch = /^\/threads\/([A-Za-z0-9_-]+)$/.exec(rest);
    if (method === "GET" && threadMatch !== null) {
      const messages = seed.messages.filter((message) => message.threadId === threadMatch[1]);
      if (messages.length === 0) return json(404, { error: { code: 404, status: "NOT_FOUND" } });
      const format = url.searchParams.get("format") ?? "full";
      return json(200, {
        id: threadMatch[1],
        historyId,
        messages: messages.map((message) => shown(message, historyId, format, url.searchParams.getAll("metadataHeaders"))),
      });
    }

    if (method === "GET" && rest === "/drafts") {
      return json(200, { drafts: [] });
    }

    if (method === "GET" && /^\/drafts\/([A-Za-z0-9_-]+)$/.test(rest)) {
      return json(404, { error: { code: 404, status: "NOT_FOUND" } });
    }

    return undefined;
  };
}
