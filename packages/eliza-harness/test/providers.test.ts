import { createHash } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "@effect/vitest";
import { type RunningProvider, scratch, startSlackProvider } from "../src/index.ts";
import { googleGmailFake, qaGmail } from "../src/providers/google-gmail.ts";
import { googleMapsFake, qaHere, qaMaps } from "../src/providers/google-maps.ts";

interface SseEvent {
  readonly id?: string;
  readonly event?: string;
  readonly data: unknown;
}

async function openSse(url: string, headers: Record<string, string> = {}) {
  const controller = new AbortController();
  const response = await fetch(url, { headers, signal: controller.signal });
  expect(response.status).toBe(200);
  expect(response.headers.get("content-type")).toContain("text/event-stream");
  const reader = response.body!.getReader();
  const decoder = new TextDecoder();
  let buffer = "";
  const queue: SseEvent[] = [];

  async function nextEvent(): Promise<SseEvent> {
    while (queue.length === 0) {
      const { value, done } = await reader.read();
      if (done) throw new Error("SSE stream closed before event arrived");
      buffer += decoder.decode(value, { stream: true });
      let split = buffer.indexOf("\n\n");
      while (split >= 0) {
        const chunk = buffer.slice(0, split);
        buffer = buffer.slice(split + 2);
        split = buffer.indexOf("\n\n");
        const lines = chunk.split("\n").filter((line) => line.length > 0 && !line.startsWith(":"));
        if (lines.length === 0) continue;
        let id: string | undefined;
        let event: string | undefined;
        const dataLines: string[] = [];
        for (const line of lines) {
          if (line.startsWith("id:")) id = line.slice(3).trim();
          else if (line.startsWith("event:")) event = line.slice(6).trim();
          else if (line.startsWith("data:")) dataLines.push(line.slice(5).trim());
        }
        if (dataLines.length > 0) {
          queue.push({ id, event, data: JSON.parse(dataLines.join("\n")) as unknown });
        }
      }
    }
    return queue.shift()!;
  }

  return {
    nextEvent,
    close: () => {
      controller.abort();
      void reader.cancel().catch(() => undefined);
    },
  };
}

async function postJson<T>(url: string, body?: unknown, headers: Record<string, string> = {}): Promise<{ status: number; headers: Headers; json: T }> {
  const response = await fetch(url, {
    method: "POST",
    headers: { "content-type": "application/json", ...headers },
    ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
  });
  return { status: response.status, headers: response.headers, json: (await response.json()) as T };
}

describe("Slack user-account HTTP+SSE provider", () => {
  let slack: RunningProvider;

  beforeAll(async () => {
    slack = await startSlackProvider();
  });

  afterAll(async () => {
    await slack.stop();
  });

  beforeEach(async () => {
    const reset = await postJson<{ ok: boolean }>(`${slack.origin}/__control/reset`);
    expect(reset.json.ok).toBe(true);
  });

  it("handles CORS preflight, OAuth2 PKCE user tokens, refresh, bot-token rejection, and multi-workspace isolation", async () => {
    const headers = { "access-control-request-headers": "authorization, content-type, idempotency-key" };
    const preflight = await fetch(`${slack.origin}/api/users.conversations`, { method: "OPTIONS", headers });
    expect(preflight.status).toBe(204);
    expect(preflight.headers.get("access-control-allow-origin")).toBe("*");
    expect(preflight.headers.get("access-control-allow-headers")).toBe("x-slack-version-ts");
    const mailbox = await fetch(`${slack.origin}/api/slack/events/read`, { method: "OPTIONS", headers });
    expect(mailbox.headers.get("access-control-allow-headers")).toContain("authorization");

    const botAuthz = await fetch(`${slack.origin}/oauth/v2/authorize?client_id=alpha&scope=chat:write`);
    expect(botAuthz.status).toBe(400);
    expect(await botAuthz.json()).toEqual({ ok: false, error: "bot_tokens_not_supported" });

    const consentHtml = await (await fetch(`${slack.origin}/oauth/v2/authorize?client_id=alpha&user_scope=channels:read,chat:write&redirect_uri=http://127.0.0.1/cb&state=s1`)).text();
    expect(consentHtml).toContain("Alpha Team");
    expect(consentHtml).toContain("Design Guild");
    expect(consentHtml).toContain("xoxp-");

    const verifier = "pkce-verifier-slack-user-flow-1234567890";
    const challenge = createHash("sha256").update(verifier, "ascii").digest("base64url");
    const redirectRes = await fetch(
      `${slack.origin}/oauth/v2/authorize?client_id=alpha&user_scope=channels:read,chat:write&redirect_uri=http://127.0.0.1/cb&state=st42&code_challenge=${challenge}&code_challenge_method=S256&team=T01ALPHA&auto_approve=1`,
      { redirect: "manual" },
    );
    expect(redirectRes.status).toBe(302);
    const location = new URL(redirectRes.headers.get("location")!);
    const code = location.searchParams.get("code")!;
    expect(location.searchParams.get("state")).toBe("st42");

    const badPkce = await postJson<{ ok: boolean; error?: string }>(`${slack.origin}/api/oauth.v2.access`, {
      code,
      client_id: "alpha",
      redirect_uri: "http://127.0.0.1/cb",
      code_verifier: "wrong-verifier",
    });
    expect(badPkce.json).toEqual({ ok: false, error: "invalid_code_verifier" });

    // spec/app/messages/index.md, "Story: Give Alpha my messages and contacts"
    expect((await postJson<{ ok: boolean; error?: string }>(`${slack.origin}/api/oauth.v2.access`, { code, client_id: "alpha", code_verifier: verifier })).json).toEqual({
      ok: false,
      error: "bad_redirect_uri",
    });

    const formBody = new URLSearchParams({
      code,
      client_id: "alpha",
      redirect_uri: "http://127.0.0.1/cb",
      code_verifier: verifier,
    });
    const accessRes = await fetch(`${slack.origin}/api/oauth.v2.access`, {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: formBody.toString(),
    });
    const access = (await accessRes.json()) as {
      ok: boolean;
      team: { id: string; name: string };
      authed_user: { id: string; access_token: string; token_type: string; refresh_token: string };
    };
    expect(access.ok).toBe(true);
    expect(access.team).toEqual({ id: "T01ALPHA", name: "Alpha Team" });
    expect(access.authed_user.token_type).toBe("user");
    expect(access.authed_user.access_token.startsWith("xoxe.xoxp-")).toBe(true);

    const replay = await postJson<{ ok: boolean; error?: string }>(`${slack.origin}/api/oauth.v2.access`, {
      code,
      code_verifier: verifier,
    });
    expect(replay.json).toEqual({ ok: false, error: "code_already_used" });

    const refreshed = await postJson<{ ok: boolean; access_token: string }>(
      `${slack.origin}/api/oauth.v2.access`,
      { grant_type: "refresh_token", refresh_token: access.authed_user.refresh_token },
    );
    expect(refreshed.json.ok).toBe(true);
    expect(refreshed.json.access_token.startsWith("xoxe.xoxp-")).toBe(true);

    const botCall = await postJson<{ ok: boolean; error?: string }>(
      `${slack.origin}/api/auth.test`,
      {},
      { authorization: "Bearer xoxb-123456-bot-token" },
    );
    expect(botCall.json).toEqual({ ok: false, error: "bot_token_not_allowed" });

    const designAuthz = await fetch(
      `${slack.origin}/oauth/v2/authorize?client_id=alpha&user_scope=channels:read&team=T02DESIGN&auto_approve=1`,
    );
    const { code: designCode } = (await designAuthz.json()) as { code: string };
    const designAccess = await postJson<{ ok: boolean; authed_user: { access_token: string } }>(
      `${slack.origin}/api/oauth.v2.access`,
      { code: designCode, client_id: "alpha" },
    );
    const designToken = designAccess.json.authed_user.access_token;

    const crossWs = await postJson<{ ok: boolean; error?: string }>(
      `${slack.origin}/api/conversations.info`,
      { channel: "C01GENERAL" },
      { authorization: `Bearer ${designToken}` },
    );
    expect(crossWs.json).toEqual({ ok: false, error: "channel_not_found" });

    const designList = await postJson<{ ok: boolean; channels: { id: string }[] }>(
      `${slack.origin}/api/users.conversations`,
      {},
      { authorization: `Bearer ${designToken}` },
    );
    expect(designList.json.channels.map((c) => c.id)).toEqual(["C11CRITIQUE", "D11SORA"]);
  });

  it("supports conversations, history, threads, idempotent posting, edit/delete checks, reactions, search, SSE injection, faults, and revocation", async () => {
    const authHeader = { authorization: "Bearer xoxp-alpha-team-owner-initial" };

    const authTest = await postJson<{ ok: boolean; team_id: string; user_id: string }>(
      `${slack.origin}/api/auth.test`,
      {},
      authHeader,
    );
    expect(authTest.json).toMatchObject({ ok: true, team_id: "T01ALPHA", user_id: "U01OWNER" });

    const page1 = await (await fetch(`${slack.origin}/api/users.conversations?limit=2`, { headers: authHeader })).json() as {
      ok: boolean;
      channels: { id: string; unread_count: number }[];
      response_metadata: { next_cursor: string };
    };
    expect(page1.ok).toBe(true);
    expect(page1.channels).toHaveLength(2);
    expect(page1.response_metadata.next_cursor).not.toBe("");

    const openedDm = await postJson<{ ok: boolean; already_open: boolean; channel: { id: string } }>(
      `${slack.origin}/api/conversations.open`,
      { users: "U02MAYA" },
      authHeader,
    );
    expect(openedDm.json.already_open).toBe(true);
    expect(openedDm.json.channel.id).toBe("D01MAYA");

    const newDm = await postJson<{ ok: boolean; already_open: boolean; channel: { id: string; is_im: boolean } }>(
      `${slack.origin}/api/conversations.open`,
      { users: "U04PRIYA" },
      authHeader,
    );
    expect(newDm.json.already_open).toBe(false);
    expect(newDm.json.channel.is_im).toBe(true);

    const sse = await openSse(`${slack.origin}/alpha/slack/events`, authHeader);
    try {
      const posted1 = await postJson<{ ok: boolean; ts: string; message: { text: string } }>(
        `${slack.origin}/api/chat.postMessage`,
        { channel: "C02ENG", text: "Deploying build 42" },
        { ...authHeader, "idempotency-key": "idem-slack-1" },
      );
      const posted2 = await postJson<{ ok: boolean; ts: string }>(
        `${slack.origin}/api/chat.postMessage`,
        { channel: "C02ENG", text: "Deploying build 42" },
        { ...authHeader, "idempotency-key": "idem-slack-1" },
      );
      expect(posted1.json.ok).toBe(true);
      expect(posted2.json.ts).toBe(posted1.json.ts);

      const postEvent = await sse.nextEvent();
      expect(postEvent.event).toBe("event_callback");
      expect(postEvent.data).toMatchObject({ team_id: "T01ALPHA", event: { type: "message", ts: posted1.json.ts } });

      const threadReply = await postJson<{ ok: boolean; ts: string }>(
        `${slack.origin}/api/chat.postMessage`,
        { channel: "C02ENG", text: "Broadcasted thread note", thread_ts: posted1.json.ts, reply_broadcast: true },
        authHeader,
      );
      expect(threadReply.json.ok).toBe(true);
      await sse.nextEvent();

      const replies = await postJson<{ ok: boolean; messages: { ts: string; reply_count?: number }[] }>(
        `${slack.origin}/api/conversations.replies`,
        { channel: "C02ENG", ts: posted1.json.ts },
        authHeader,
      );
      expect(replies.json.messages).toHaveLength(2);
      expect(replies.json.messages[0]?.reply_count).toBe(1);

      const peerEditDenied = await postJson<{ ok: boolean; error?: string }>(
        `${slack.origin}/api/chat.update`,
        { channel: "C02ENG", ts: "1730000250.000200", text: "hijack" },
        authHeader,
      );
      expect(peerEditDenied.json).toEqual({ ok: false, error: "cant_update_message" });

      const ownEdit = await postJson<{ ok: boolean; message: { text: string; edited?: unknown } }>(
        `${slack.origin}/api/chat.update`,
        { channel: "C02ENG", ts: posted1.json.ts, text: "Deploying build 43" },
        authHeader,
      );
      expect(ownEdit.json.message.text).toBe("Deploying build 43");
      expect(ownEdit.json.message.edited).toBeDefined();
      await sse.nextEvent();

      const reactAdd = await postJson<{ ok: boolean }>(
        `${slack.origin}/api/reactions.add`,
        { channel: "C02ENG", timestamp: posted1.json.ts, name: "tada" },
        authHeader,
      );
      expect(reactAdd.json.ok).toBe(true);
      await sse.nextEvent();

      const reactDup = await postJson<{ ok: boolean; error?: string }>(
        `${slack.origin}/api/reactions.add`,
        { channel: "C02ENG", timestamp: posted1.json.ts, name: "tada" },
        authHeader,
      );
      expect(reactDup.json).toEqual({ ok: false, error: "already_reacted" });

      const reactRemove = await postJson<{ ok: boolean }>(
        `${slack.origin}/api/reactions.remove`,
        { channel: "C02ENG", timestamp: posted1.json.ts, name: "tada" },
        authHeader,
      );
      expect(reactRemove.json.ok).toBe(true);
      await sse.nextEvent();

      const search = await postJson<{ ok: boolean; messages: { total: number; matches: { text: string }[] } }>(
        `${slack.origin}/api/search.messages`,
        { query: "in:#engineering from:@devon backoff" },
        authHeader,
      );
      expect(search.json.messages.total).toBe(1);
      expect(search.json.messages.matches[0]?.text).toContain("retry backoff PR");

      const injected = await postJson<{ ok: boolean; ts: string }>(`${slack.origin}/__control/inject`, {
        team_id: "T01ALPHA",
        channel: "C02ENG",
        user: "U02MAYA",
        text: "<@U01OWNER> hotfix merged!",
      });
      const injectedEvent = await sse.nextEvent();
      expect(injectedEvent.data).toMatchObject({
        event: { type: "message", channel: "C02ENG", ts: injected.json.ts },
      });

      const beforeMark = await postJson<{ ok: boolean; channel: { unread_count: number } }>(
        `${slack.origin}/api/conversations.info`,
        { channel: "C02ENG" },
        authHeader,
      );
      expect(beforeMark.json.channel.unread_count).toBeGreaterThan(0);

      await postJson(`${slack.origin}/api/conversations.mark`, { channel: "C02ENG", ts: injected.json.ts }, authHeader);
      await sse.nextEvent();

      const afterMark = await postJson<{ ok: boolean; channel: { unread_count: number } }>(
        `${slack.origin}/api/conversations.info`,
        { channel: "C02ENG" },
        authHeader,
      );
      expect(afterMark.json.channel.unread_count).toBe(0);

      const delOwn = await postJson<{ ok: boolean }>(
        `${slack.origin}/api/chat.delete`,
        { channel: "C02ENG", ts: threadReply.json.ts },
        authHeader,
      );
      expect(delOwn.json.ok).toBe(true);
      await sse.nextEvent();
    } finally {
      sse.close();
    }

    await postJson(`${slack.origin}/__control/fault`, {
      path: "/api/chat.postMessage",
      status: 429,
      retryAfter: 7,
      remaining: 1,
    });
    const rateLimited = await postJson<{ ok: boolean; error: string }>(
      `${slack.origin}/api/chat.postMessage`,
      { channel: "C01GENERAL", text: "Should hit 429" },
      authHeader,
    );
    expect(rateLimited.status).toBe(429);
    expect(rateLimited.headers.get("retry-after")).toBe("7");
    expect(rateLimited.json).toEqual({ ok: false, error: "ratelimited" });

    const reqLog = await (await fetch(`${slack.origin}/__control/requests?path=/api/chat.postMessage`)).json() as {
      ok: boolean;
      requests: unknown[];
    };
    expect(reqLog.ok).toBe(true);
    expect(reqLog.requests.length).toBeGreaterThan(0);

    await postJson(`${slack.origin}/__control/revoke`, { team_id: "T01ALPHA" });
    const afterRevoke = await postJson<{ ok: boolean; error?: string }>(
      `${slack.origin}/api/auth.test`,
      {},
      authHeader,
    );
    expect(afterRevoke.json).toEqual({ ok: false, error: "token_revoked" });
  });

  it("blocks prototype-key auth bypass, OAuth open redirects and redirect_uri/client_id omissions, and disconnects revoked SSE streams", async () => {
    for (const protoKey of ["toString", "constructor", "valueOf", "hasOwnProperty"]) {
      const res = await postJson<{ ok: boolean; error?: string }>(
        `${slack.origin}/api/auth.test`,
        {},
        { authorization: `Bearer ${protoKey}` },
      );
      expect(res.json).toEqual({ ok: false, error: "invalid_auth" });
    }

    for (const badRedirect of ["javascript:alert(1)", "http://evil.example/cb", "not-a-valid-url"]) {
      const badAuthz = await fetch(
        `${slack.origin}/oauth/v2/authorize?client_id=alpha&user_scope=channels:read&redirect_uri=${encodeURIComponent(badRedirect)}&auto_approve=1`,
        { redirect: "manual" },
      );
      expect(badAuthz.status).toBe(400);
      expect(await badAuthz.json()).toEqual({ ok: false, error: "bad_redirect_uri" });
    }

    const plainPkce = await fetch(
      `${slack.origin}/oauth/v2/authorize?client_id=alpha&user_scope=channels:read&redirect_uri=http://127.0.0.1/cb&code_challenge=abc&code_challenge_method=plain&auto_approve=1`,
      { redirect: "manual" },
    );
    expect(plainPkce.status).toBe(400);
    expect(await plainPkce.json()).toEqual({ ok: false, error: "invalid_code_challenge_method" });

    const verifier = "pkce-verifier-regression-check-9876543210";
    const challenge = createHash("sha256").update(verifier, "ascii").digest("base64url");
    const redirectRes = await fetch(
      `${slack.origin}/oauth/v2/authorize?client_id=alpha&user_scope=channels:read&redirect_uri=http://127.0.0.1/cb&code_challenge=${challenge}&code_challenge_method=S256&team=T01ALPHA&auto_approve=1`,
      { redirect: "manual" },
    );
    const code = new URL(redirectRes.headers.get("location")!).searchParams.get("code")!;

    const missingRedirect = await postJson<{ ok: boolean; error?: string }>(`${slack.origin}/api/oauth.v2.access`, {
      code,
      client_id: "alpha",
      code_verifier: verifier,
    });
    expect(missingRedirect.json).toEqual({ ok: false, error: "bad_redirect_uri" });

    const wrongClient = await postJson<{ ok: boolean; error?: string }>(`${slack.origin}/api/oauth.v2.access`, {
      code,
      client_id: "other-client",
      redirect_uri: "http://127.0.0.1/cb",
      code_verifier: verifier,
    });
    expect(wrongClient.json).toEqual({ ok: false, error: "invalid_client_id" });

    const authHeader = { authorization: "Bearer xoxp-alpha-team-owner-initial" };
    const sse = await openSse(`${slack.origin}/alpha/slack/events`, authHeader);
    try {
      await postJson(`${slack.origin}/api/auth.revoke`, {}, authHeader);
      const revokedEvent = await sse.nextEvent();
      expect(revokedEvent.data).toMatchObject({ event: { type: "tokens_revoked" } });
      await expect(sse.nextEvent()).rejects.toThrow("SSE stream closed before event arrived");
    } finally {
      sse.close();
    }

    await postJson(`${slack.origin}/__control/reset`);
    await postJson(`${slack.origin}/__control/fault`, { path: "/api/auth.test", status: 503, remaining: 0 });
    const unaffected = await postJson<{ ok: boolean }>(`${slack.origin}/api/auth.test`, {}, authHeader);
    expect(unaffected.status).toBe(200);
    expect(unaffected.json.ok).toBe(true);
  });

  it("supports relative on:today, on:yesterday, and after:yesterday date filters in search.messages", async () => {
    const authHeader = { authorization: "Bearer xoxp-alpha-team-owner-initial" };
    const injected = await postJson<{ ok: boolean; ts: string }>(
      `${slack.origin}/__control/inject`,
      { channel: "D01MAYA", user: "U02MAYA", text: "Today direct ping from Maya" },
    );
    expect(injected.json.ok).toBe(true);

    const todaySearch = await postJson<{ ok: boolean; messages: { matches: { ts: string; text: string }[] } }>(
      `${slack.origin}/api/search.messages`,
      { query: "to:me on:today" },
      authHeader,
    );
    expect(todaySearch.json.ok).toBe(true);
    expect(todaySearch.json.messages.matches.map((item) => item.text)).toContain("Today direct ping from Maya");
    expect(todaySearch.json.messages.matches.map((item) => item.text)).not.toContain("Grabbing coffee and joining in 5.");

    const afterYesterday = await postJson<{ ok: boolean; messages: { matches: { ts: string; text: string }[] } }>(
      `${slack.origin}/api/search.messages`,
      { query: "to:me after:yesterday" },
      authHeader,
    );
    expect(afterYesterday.json.messages.matches.map((item) => item.text)).toContain("Today direct ping from Maya");

    const yesterdaySearch = await postJson<{ ok: boolean; messages: { matches: { ts: string; text: string }[] } }>(
      `${slack.origin}/api/search.messages`,
      { query: "to:me on:yesterday" },
      authHeader,
    );
    expect(yesterdaySearch.json.messages.matches.map((item) => item.text)).not.toContain("Today direct ping from Maya");
  });
});

describe("Provider persistence", () => {
  it("persists state across provider restarts when stateFile is configured", async () => {
    const dir = scratch();
    const slackFile = path.join(dir, "slack.json");
    try {
      const s1 = await startSlackProvider({ stateFile: slackFile });
      const posted = await postJson<{ ok: boolean; ts: string }>(
        `${s1.origin}/api/chat.postMessage`,
        { channel: "C01GENERAL", text: "Persisted across restart" },
        { authorization: "Bearer xoxp-alpha-team-owner-initial" },
      );
      await s1.stop();

      const s2 = await startSlackProvider({ stateFile: slackFile });
      try {
        const hist = await postJson<{ ok: boolean; messages: { ts: string; text: string }[] }>(
          `${s2.origin}/api/conversations.history`,
          { channel: "C01GENERAL" },
          { authorization: "Bearer xoxp-alpha-team-owner-initial" },
        );
        expect(hist.json.messages.some((m) => m.ts === posted.json.ts && m.text === "Persisted across restart")).toBe(true);
      } finally {
        await s2.stop();
      }
    } finally {
      fs.rmSync(dir, { recursive: true, force: true });
    }
  });
});

describe("Google Maps QA fake", () => {
  it("ranks seeded places around qaHere by distance and rejects requests without the key", () => {
    const fake = googleMapsFake(qaMaps, "qa-maps-key");
    const url = new URL("https://local.test/places.googleapis.com/v1/places:searchText");
    const body = JSON.stringify({ textQuery: "starbucks", rankPreference: "DISTANCE", locationBias: { circle: { center: qaHere, radius: 2000 } } });
    expect(fake("POST", url, {}, body)?.status).toBe(403);
    const ok = fake("POST", url, { "x-goog-api-key": "qa-maps-key" }, body);
    expect(ok?.status).toBe(200);
    const parsed = JSON.parse(Buffer.from(ok!.body).toString("utf8")) as { places: { id: string }[] };
    expect(parsed.places[0]?.id).toBe("qa-starbucks-16th-k");

    const partial = fake("POST", url, { "x-goog-api-key": "qa-maps-key" }, JSON.stringify({ textQuery: "Farragut" }));
    expect(partial?.status).toBe(200);
    const partialParsed = JSON.parse(Buffer.from(partial!.body).toString("utf8")) as { places: { id: string }[] };
    expect(partialParsed.places.map((one) => one.id)).toContain("qa-farragut-coffee");
  });
});

describe("Google OAuth + Gmail QA fake", () => {
  it("completes PKCE OAuth, enforces bearer auth, filters Gmail queries, and serves plain and formatted bodies", () => {
    const seed = qaGmail(Date.now(), "gmail@alpha.test");
    const secret = "qa-google-secret";
    const fake = googleGmailFake(seed, secret);

    const verifier = "pkce-verifier-google-gmail-qa-0123456789abcdef";
    const challenge = createHash("sha256").update(verifier, "ascii").digest("base64url");
    const authorizeUrl = new URL(`https://local.test/accounts?${new URLSearchParams({
      client_id: "qa-google-client",
      redirect_uri: "https://api.staging.example.com/api/v1/oauth/google/callback",
      response_type: "code",
      state: "st-gmail",
      code_challenge: challenge,
      code_challenge_method: "S256",
      scope: "https://www.googleapis.com/auth/gmail.readonly",
      access_type: "offline",
    })}`);
    const authz = fake("GET", authorizeUrl, { "x-qa-google-email": "gmail@alpha.test" }, "");
    expect(authz?.status).toBe(302);
    const redirect = new URL(authz!.location!);
    const code = redirect.searchParams.get("code")!;
    expect(redirect.searchParams.get("state")).toBe("st-gmail");

    const badSecret = fake("POST", new URL("https://local.test/token"), {}, new URLSearchParams({
      grant_type: "authorization_code",
      code,
      client_id: "qa-google-client",
      client_secret: "wrong",
      redirect_uri: "https://api.staging.example.com/api/v1/oauth/google/callback",
      code_verifier: verifier,
    }).toString());
    expect(badSecret?.status).toBe(401);

    const tokenRes = fake("POST", new URL("https://local.test/token"), {}, new URLSearchParams({
      grant_type: "authorization_code",
      code,
      client_id: "qa-google-client",
      client_secret: secret,
      redirect_uri: "https://api.staging.example.com/api/v1/oauth/google/callback",
      code_verifier: verifier,
    }).toString());
    expect(tokenRes?.status).toBe(200);
    const tokens = JSON.parse(Buffer.from(tokenRes!.body).toString("utf8")) as { access_token: string; refresh_token: string };
    expect(tokens.access_token).toMatch(/^qa_goog_at_/);
    expect(tokens.refresh_token).toMatch(/^qa_goog_rt_/);

    expect(fake("GET", new URL("https://local.test/oauth2/v2/userinfo"), {}, "")?.status).toBe(401);
    const auth = { authorization: `Bearer ${tokens.access_token}` };
    const info = fake("GET", new URL("https://local.test/oauth2/v2/userinfo"), auth, "");
    expect(JSON.parse(Buffer.from(info!.body).toString("utf8"))).toMatchObject({ id: "qa-google-owner", email: "gmail@alpha.test", verified_email: true });

    const todayList = fake("GET", new URL("https://local.test/gmail/v1/users/me/messages?q=in:inbox+newer_than:1d"), auth, "");
    const todayIds = (JSON.parse(Buffer.from(todayList!.body).toString("utf8")) as { messages: { id: string }[] }).messages.map((m) => m.id);
    expect(todayIds).toEqual(["qa-msg-contract", "qa-msg-invoice", "qa-msg-tacos"]);

    const importantList = fake("GET", new URL("https://local.test/gmail/v1/users/me/messages?q=in:inbox+is:important+is:unread"), auth, "");
    const importantIds = (JSON.parse(Buffer.from(importantList!.body).toString("utf8")) as { messages: { id: string }[] }).messages.map((m) => m.id);
    expect(importantIds).toEqual(["qa-msg-contract"]);

    const invoiceRes = fake("GET", new URL("https://local.test/gmail/v1/users/me/messages/qa-msg-invoice?format=full"), auth, "");
    const invoice = JSON.parse(Buffer.from(invoiceRes!.body).toString("utf8")) as { payload: { parts: { parts: { mimeType: string; body: { data: string } }[] }[] } };
    const htmlPart = invoice.payload.parts[0]?.parts.find((part) => part.mimeType === "text/html");
    expect(Buffer.from(htmlPart!.body.data, "base64url").toString("utf8")).toContain("$42.10");

    const refreshedRes = fake("POST", new URL("https://local.test/token"), {}, new URLSearchParams({
      grant_type: "refresh_token",
      refresh_token: tokens.refresh_token,
      client_id: "qa-google-client",
      client_secret: secret,
    }).toString());
    expect(refreshedRes?.status).toBe(200);
  });
});
