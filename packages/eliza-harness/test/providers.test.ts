import { createHash } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "@effect/vitest";
import {
  type CapturedExchange,
  assertNoSecrets,
  createVoiceTranscriptMap,
  verifyEmulatorParity,
} from "vibestack/emulate";
import {
  DEFAULT_CARTESIA_VOICE_ID,
  type GmailSeed,
  type RunningCartesiaVoiceProvider,
  type RunningProvider,
  type SlackFile,
  type SlackMessage,
  scratch,
  startCartesiaVoiceProvider,
  startGoogleProvider,
  startSlackProvider,
} from "../src/index.ts";
import { googleGmailFake, qaGmail } from "../src/providers/google-gmail.ts";
import { googleMapsFake, qaHere, qaMaps } from "../src/providers/google-maps.ts";
import { paymentKey, startProvider } from "../src/providers/provider-routes.ts";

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

it("matches the owner's scripted prompt across standalone agent-host notes", async () => {
  const key = "scripted-provider-key";
  const provider = await startProvider(key, undefined, undefined, undefined);
  try {
    const system = "You are Alpha.";
    const prompt = "Who sent me a message today?";
    const answer = "[answer] Maya sent you a message.";
    const headers = { authorization: `Bearer ${key}` };
    const user = (content: unknown) => ({ role: "user", content });
    const progressNote = user("Note from the agent host, not the person: I’ll check Slack was already sent to the person as progress.");
    const repairNote = user("Note from the agent host: Give one answer.");
    const chat = (...messages: ReturnType<typeof user>[]) => postJson(`${provider.origin}/v1/chat/completions`, {
      messages: [{ role: "system", content: system }, ...messages],
    }, headers);

    const fallback = { status: 200, json: { choices: [{ message: { content: "[answer] You said: " } }] } };
    await postJson(`${provider.origin}/operator/model`, { system, prompt, reply: { kind: "text", parts: [answer] } });
    expect(await chat(progressNote, repairNote)).toMatchObject(fallback);
    expect(await chat(user(prompt), user("Note from the agent host, not the person:\nThe owner spoke without text."), repairNote)).toMatchObject(fallback);
    expect(await chat(user(prompt), user([
      { type: "text", text: "Note from the agent host, not the person:\nAn image is attached." },
      { type: "image_url", image_url: { url: "data:image/png;base64,AAAA" } },
    ]), repairNote)).toMatchObject(fallback);
    expect(await chat(user("An earlier question"), user([{ type: "text", text: prompt }]), progressNote, repairNote))
      .toMatchObject({ status: 200, json: { choices: [{ message: { content: answer } }] } });
  } finally {
    await provider.stop();
  }
});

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

  it("supports external file uploads into channels, threads, history, SSE, and binary downloads", async () => {
    const alphaAuth = { authorization: "Bearer xoxp-alpha-team-owner-initial" };
    const designAuth = { authorization: "Bearer xoxp-design-guild-owner-initial" };
    const sse = await openSse(`${slack.origin}/alpha/slack/events`, alphaAuth);

    try {
      const badArgs = await postJson<{ ok: boolean; error?: string }>(
        `${slack.origin}/api/files.getUploadURLExternal`,
        { filename: "", length: 0 },
        alphaAuth,
      );
      expect(badArgs.json).toEqual({ ok: false, error: "invalid_arguments" });

      const noteBytes = Buffer.from("quarterly launch report bytes");
      const getUrlRes = await fetch(`${slack.origin}/api/files.getUploadURLExternal`, {
        method: "POST",
        headers: { ...alphaAuth, "content-type": "application/x-www-form-urlencoded" },
        body: new URLSearchParams({ filename: "launch-report.txt", length: String(noteBytes.byteLength) }).toString(),
      });
      const uploadMeta = (await getUrlRes.json()) as { ok: boolean; upload_url: string; file_id: string };
      expect(uploadMeta.ok).toBe(true);
      expect(uploadMeta.file_id).toMatch(/^F01/);
      expect(uploadMeta.upload_url).toBe(`${slack.origin}/__upload/${uploadMeta.file_id}`);

      const premature = await postJson<{ ok: boolean; error?: string }>(
        `${slack.origin}/api/files.completeUploadExternal`,
        { files: [{ id: uploadMeta.file_id }], channel_id: "C01GENERAL" },
        alphaAuth,
      );
      expect(premature.json).toEqual({ ok: false, error: "file_not_uploaded" });

      const emptyUpload = await fetch(uploadMeta.upload_url, {
        method: "POST",
        headers: { "content-type": "application/octet-stream" },
        body: Buffer.alloc(0),
      });
      expect(emptyUpload.status).toBe(400);

      const uploadRes = await fetch(uploadMeta.upload_url, {
        method: "POST",
        headers: { "content-type": "text/plain" },
        body: noteBytes,
      });
      expect(uploadRes.status).toBe(200);
      expect(await uploadRes.text()).toBe(`OK - ${noteBytes.byteLength}`);

      const crossWorkspaceComplete = await postJson<{ ok: boolean; error?: string }>(
        `${slack.origin}/api/files.completeUploadExternal`,
        { files: [{ id: uploadMeta.file_id }], channel_id: "C11CRITIQUE" },
        designAuth,
      );
      expect(crossWorkspaceComplete.json).toEqual({ ok: false, error: "file_not_found" });

      const completeFormRes = await fetch(`${slack.origin}/api/files.completeUploadExternal`, {
        method: "POST",
        headers: { ...alphaAuth, "content-type": "application/x-www-form-urlencoded" },
        body: new URLSearchParams({
          files: JSON.stringify([{ id: uploadMeta.file_id, title: "Launch Report" }]),
          channel_id: "C01GENERAL",
          initial_comment: "Attached the report.",
        }).toString(),
      });
      const completed = (await completeFormRes.json()) as { ok: boolean; files: SlackFile[] };
      expect(completed.ok).toBe(true);
      expect(completed.files).toHaveLength(1);
      expect(completed.files[0]).toMatchObject({
        id: uploadMeta.file_id,
        name: "launch-report.txt",
        title: "Launch Report",
        mimetype: "text/plain",
        filetype: "txt",
        size: noteBytes.byteLength,
        channels: ["C01GENERAL"],
      });

      const dupComplete = await postJson<{ ok: boolean; error?: string }>(
        `${slack.origin}/api/files.completeUploadExternal`,
        { files: [{ id: uploadMeta.file_id }], channel_id: "C01GENERAL" },
        alphaAuth,
      );
      expect(dupComplete.json).toEqual({ ok: false, error: "file_already_completed" });

      const event = await sse.nextEvent();
      const envelope = event.data as { event: { type: string; text: string; files?: SlackFile[] } };
      expect(envelope.event.type).toBe("message");
      expect(envelope.event.text).toBe("Attached the report.");
      expect(envelope.event.files?.[0]?.id).toBe(uploadMeta.file_id);

      const history = await postJson<{ ok: boolean; messages: SlackMessage[] }>(
        `${slack.origin}/api/conversations.history`,
        { channel: "C01GENERAL", limit: 5 },
        alphaAuth,
      );
      expect(history.json.ok).toBe(true);
      expect(history.json.messages[0]?.files?.[0]?.id).toBe(uploadMeta.file_id);

      const downloadOk = await fetch(completed.files[0].url_private, { headers: alphaAuth });
      expect(downloadOk.status).toBe(200);
      expect(downloadOk.headers.get("content-type")).toBe("text/plain");
      expect(Buffer.from(await downloadOk.arrayBuffer()).equals(noteBytes)).toBe(true);

      const downloadDenied = await fetch(completed.files[0].url_private, { headers: designAuth });
      expect(downloadDenied.status).toBe(404);

      const pngBytes = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x01]);
      const threadMeta = await postJson<{ ok: boolean; upload_url: string; file_id: string }>(
        `${slack.origin}/api/files.getUploadURLExternal`,
        { filename: "diagram.png", length: pngBytes.byteLength },
        alphaAuth,
      );
      expect(threadMeta.json.ok).toBe(true);

      const boundary = "alphaBoundary42";
      const multipartBody = Buffer.concat([
        Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="diagram.png"\r\nContent-Type: image/png\r\n\r\n`, "utf8"),
        pngBytes,
        Buffer.from(`\r\n--${boundary}--\r\n`, "utf8"),
      ]);
      const threadUpload = await fetch(threadMeta.json.upload_url, {
        method: "POST",
        headers: { "content-type": `multipart/form-data; boundary=${boundary}` },
        body: multipartBody,
      });
      expect(threadUpload.status).toBe(200);

      const threadComplete = await postJson<{ ok: boolean; files: SlackFile[] }>(
        `${slack.origin}/api/files.completeUploadExternal`,
        {
          files: [{ id: threadMeta.json.file_id, title: "Latency Diagram" }],
          channel_id: "C01GENERAL",
          thread_ts: "1730000100.000100",
          initial_comment: "Added diagram in thread.",
        },
        alphaAuth,
      );
      expect(threadComplete.json.ok).toBe(true);
      expect(threadComplete.json.files[0]).toMatchObject({ mimetype: "image/png", filetype: "png", size: pngBytes.byteLength });

      const replies = await postJson<{ ok: boolean; messages: SlackMessage[] }>(
        `${slack.origin}/api/conversations.replies`,
        { channel: "C01GENERAL", ts: "1730000100.000100" },
        alphaAuth,
      );
      expect(replies.json.ok).toBe(true);
      const lastReply = replies.json.messages[replies.json.messages.length - 1];
      expect(lastReply?.text).toBe("Added diagram in thread.");
      expect(lastReply?.files?.[0]?.id).toBe(threadMeta.json.file_id);

      const pngDownload = await fetch(threadComplete.json.files[0].url_private, { headers: alphaAuth });
      expect(pngDownload.status).toBe(200);
      expect(Buffer.from(await pngDownload.arrayBuffer()).equals(pngBytes)).toBe(true);
    } finally {
      sse.close();
    }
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
    const unranked = fake("POST", url, { "x-goog-api-key": "qa-maps-key" }, JSON.stringify({ textQuery: "starbucks", locationBias: { circle: { center: qaHere, radius: 2000 } } }));
    const unrankedIds = (JSON.parse(Buffer.from(unranked!.body).toString("utf8")) as { places: { id: string }[] }).places.map((one) => one.id);
    expect(unrankedIds).toEqual(["qa-starbucks-metro-center", "qa-starbucks-dupont", "qa-starbucks-16th-k"]);

    const partial = fake("POST", url, { "x-goog-api-key": "qa-maps-key" }, JSON.stringify({ textQuery: "Farragut" }));
    expect(partial?.status).toBe(200);
    const partialParsed = JSON.parse(Buffer.from(partial!.body).toString("utf8")) as { places: { id: string }[] };
    expect(partialParsed.places.map((one) => one.id)).toContain("qa-farragut-coffee");

    const tile = fake("GET", new URL("https://local.test/tile.googleapis.com/v1/2dtiles/14/4685/6266?session=qa-tile-session&key=qa-maps-key"), {}, "");
    expect(tile?.status).toBe(200);
    expect(tile?.type).toBe("image/png");
    const pngBytes = Buffer.from(tile!.body);
    expect(pngBytes.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]))).toBe(true);
    expect(pngBytes.readUInt32BE(16)).toBe(256);
    expect(pngBytes.readUInt32BE(20)).toBe(256);

    const street = fake("POST", url, { "x-goog-api-key": "qa-maps-key" }, JSON.stringify({ textQuery: "1 Market Street, San Francisco" }));
    expect((JSON.parse(Buffer.from(street!.body).toString("utf8")) as { places: { id: string }[] }).places.map((one) => one.id)).toEqual(["qa-1-market-st-sf"]);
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

    const midnight = new Date();
    midnight.setHours(0, 0, 0, 0);
    const listed = (query: string) => (JSON.parse(Buffer.from(fake("GET", new URL(`https://local.test/gmail/v1/users/me/messages?q=${query}`), auth, "")!.body).toString("utf8")) as { messages: { id: string }[] }).messages.map((m) => m.id);
    expect({ today: listed(`in:inbox+after:${Math.floor(midnight.getTime() / 1000) - 1}`), lastDay: listed("in:inbox+newer_than:1d") }).toEqual({
      today: ["qa-msg-contract", "qa-msg-invoice", "qa-msg-tacos"], lastDay: ["qa-msg-contract", "qa-msg-invoice", "qa-msg-tacos", "qa-msg-dinner"],
    });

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

  it("isolates multi-account Gmail mailboxes, drafts, and sends over HTTP", async () => {
    await withMultiGoogle(async ({ origin, personalAuth, workAuth }) => {
      const personalInfo = (await (await fetch(`${origin}/oauth2/v2/userinfo`, { headers: personalAuth })).json()) as { id: string; email: string };
      const workInfo = (await (await fetch(`${origin}/oauth2/v2/userinfo`, { headers: workAuth })).json()) as { id: string; email: string };
      expect(personalInfo).toMatchObject({ id: "sub-personal", email: "personal@alpha.test" });
      expect(workInfo).toMatchObject({ id: "sub-work", email: "work@alpha.test" });

      const workMsgs = (await (await fetch(`${origin}/gmail/v1/users/me/messages`, { headers: workAuth })).json()) as { messages: { id: string }[] };
      expect(workMsgs.messages.map((m) => m.id)).toEqual(["work-msg-1"]);
      expect((await fetch(`${origin}/gmail/v1/users/me/messages/qa-msg-contract`, { headers: workAuth })).status).toBe(404);
      expect((await fetch(`${origin}/gmail/v1/users/me/messages/work-msg-1`, { headers: personalAuth })).status).toBe(404);

      const rawDraft = Buffer.from(
        "To: lena@ruiz.example\r\nSubject: Signed contract\r\nMessage-ID: <draft-1@alpha.test>\r\n\r\nAttached is the signed PDF.",
        "utf8",
      ).toString("base64url");
      const createdDraft = await postJson<{ id: string; message: { id: string } }>(
        `${origin}/gmail/v1/users/me/drafts`,
        { message: { raw: rawDraft } },
        personalAuth,
      );
      expect(createdDraft.status).toBe(200);

      const personalDrafts = (await (await fetch(`${origin}/gmail/v1/users/me/drafts`, { headers: personalAuth })).json()) as { drafts: { id: string }[] };
      const workDrafts = (await (await fetch(`${origin}/gmail/v1/users/me/drafts`, { headers: workAuth })).json()) as { drafts: { id: string }[] };
      expect(personalDrafts.drafts.map((d) => d.id)).toEqual([createdDraft.json.id]);
      expect(workDrafts.drafts).toEqual([]);

      const rawDraftRead = (await (await fetch(`${origin}/gmail/v1/users/me/drafts/${createdDraft.json.id}?format=raw`, { headers: personalAuth })).json()) as {
        id: string;
        message: { raw: string };
      };
      expect(rawDraftRead.message.raw).toBe(rawDraft);

      const sentDraft = await postJson<{ id: string; labelIds: string[] }>(
        `${origin}/gmail/v1/users/me/drafts/send`,
        { id: createdDraft.json.id },
        personalAuth,
      );
      expect(sentDraft.status).toBe(200);
      expect(sentDraft.json.labelIds).toEqual(["SENT"]);
      expect((await fetch(`${origin}/gmail/v1/users/me/drafts/${createdDraft.json.id}`, { headers: personalAuth })).status).toBe(404);

      const directMime = Buffer.from("To: team@work.example\r\nSubject: Ship note\r\n\r\nRelease is live.", "utf8").toString("base64url");
      const directSent = await postJson<{ id: string; labelIds: string[] }>(
        `${origin}/gmail/v1/users/me/messages/send`,
        { raw: directMime },
        workAuth,
      );
      expect(directSent.status).toBe(200);
      const workSentList = (await (await fetch(`${origin}/gmail/v1/users/me/messages?q=in:sent`, { headers: workAuth })).json()) as { messages: { id: string }[] };
      expect(workSentList.messages.map((m) => m.id)).toEqual([directSent.json.id]);
      const personalSentList = (await (await fetch(`${origin}/gmail/v1/users/me/messages?q=in:sent`, { headers: personalAuth })).json()) as { messages: { id: string }[] };
      expect(personalSentList.messages.map((m) => m.id)).toEqual([sentDraft.json.id]);

      const base64 = (text: string) => Buffer.from(text, "utf8").toString("base64");
      const plain = ["Content-Type: text/plain; charset=UTF-8", "Content-Transfer-Encoding: base64", "", base64("See you at noon, José.")];
      const composed = (content: readonly string[]) => Buffer.from([
        "From: work@alpha.test",
        "To: a@x.example,\r\n b@y.example",
        `Subject: =?UTF-8?B?${base64("Lunch ")}?=\r\n =?UTF-8?B?${base64("Friday ☕")}?=`,
        "MIME-Version: 1.0",
        ...content,
      ].join("\r\n"), "utf8").toString("base64url");
      const attached = composed([
        'Content-Type: multipart/mixed;\r\n boundary="eliza-1"', "",
        "--eliza-1", ...plain,
        "--eliza-1", "Content-Type: text/plain", "Content-Disposition: attachment; filename*=UTF-8''menu.txt", "Content-Transfer-Encoding: base64", "", base64("Tacos"),
        "--eliza-1--",
      ]);
      const cloudSent = await postJson<{ id: string }>(`${origin}/gmail/v1/users/me/messages/send`, { raw: composed(plain) }, workAuth);
      const cloudDraft = await postJson<{ id: string }>(`${origin}/gmail/v1/users/me/drafts`, { message: { raw: attached } }, workAuth);
      type Shown = { snippet: string; payload: { headers: { name: string; value: string }[]; parts: { parts: { mimeType: string; body: { data: string } }[] }[] } };
      const readBack = async (route: string) => (await (await fetch(`${origin}/gmail/v1/users/me/${route}`, { headers: workAuth })).json()) as unknown;
      const shown = [
        (await readBack(`messages/${cloudSent.json.id}`)) as Shown,
        ((await readBack(`drafts/${cloudDraft.json.id}`)) as { message: Shown }).message,
      ].map(({ snippet, payload }) => ({
        snippet,
        to: payload.headers.find(({ name }) => name === "To")?.value,
        subject: payload.headers.find(({ name }) => name === "Subject")?.value,
        bodies: payload.parts[0]?.parts.map(({ mimeType, body }) => [mimeType, Buffer.from(body.data, "base64url").toString("utf8")]),
      }));
      const written = { snippet: "See you at noon, José.", to: "a@x.example, b@y.example", subject: "Lunch Friday ☕", bodies: [["text/plain", "See you at noon, José."]] };
      expect(shown).toEqual([written, written]);
      for (const query of ["subject:lunch", "noon", "to:b@y.example"]) {
        const { messages } = (await readBack(`messages?q=${encodeURIComponent(query)}`)) as { messages: { id: string }[] };
        expect(messages.map(({ id }) => id)).toEqual([cloudSent.json.id]);
      }
    });
  });

  it("supports stateful Google Calendar v3 CRUD, freeBusy, ETag checks, and FaultArmory 401/429 injection", async () => {
    await withMultiGoogle(async ({ origin, secret, workTokens, personalAuth, workAuth }) => {
      const workCalList = (await (await fetch(`${origin}/calendar/v3/users/me/calendarList`, { headers: workAuth })).json()) as { items: { id: string }[] };
      expect(workCalList.items.map((c) => c.id)).toEqual(["work@alpha.test", "team-oncall@work.example"]);

      const insertedEvent = await postJson<{ id: string; etag: string; summary: string }>(
        `${origin}/calendar/v3/calendars/primary/events`,
        {
          id: "work-evt-deploy",
          summary: "Deploy Window",
          location: "War Room",
          start: { dateTime: "2026-12-04T20:00:00.000Z" },
          end: { dateTime: "2026-12-04T21:00:00.000Z" },
        },
        workAuth,
      );
      expect(insertedEvent.status).toBe(200);
      expect(insertedEvent.json.id).toBe("work-evt-deploy");
      expect(insertedEvent.json.etag).toBe('"1"');

      const dupEvent = await postJson(
        `${origin}/calendar/v3/calendars/primary/events`,
        {
          id: "work-evt-deploy",
          summary: "Duplicate",
          start: { dateTime: "2026-12-04T20:00:00.000Z" },
          end: { dateTime: "2026-12-04T21:00:00.000Z" },
        },
        workAuth,
      );
      expect(dupEvent.status).toBe(409);

      const personalEvents = (await (await fetch(`${origin}/calendar/v3/calendars/primary/events`, { headers: personalAuth })).json()) as { items: { id: string }[] };
      expect(personalEvents.items.some((ev) => ev.id === "work-evt-deploy")).toBe(false);

      const stalePatch = await fetch(`${origin}/calendar/v3/calendars/primary/events/work-evt-deploy`, {
        method: "PATCH",
        headers: { ...workAuth, "content-type": "application/json", "if-match": '"999"' },
        body: JSON.stringify({ summary: "Stale Update" }),
      });
      expect(stalePatch.status).toBe(412);

      const patchedRes = await fetch(`${origin}/calendar/v3/calendars/primary/events/work-evt-deploy`, {
        method: "PATCH",
        headers: { ...workAuth, "content-type": "application/json", "if-match": insertedEvent.json.etag },
        body: JSON.stringify({ summary: "Deploy Window Updated" }),
      });
      expect(patchedRes.status).toBe(200);
      const patched = (await patchedRes.json()) as { summary: string; etag: string };
      expect(patched.summary).toBe("Deploy Window Updated");
      expect(patched.etag).toBe('"2"');

      const freeBusy = await postJson<{
        calendars: Record<string, { busy: { start: string; end: string }[]; errors?: { reason: string }[] }>;
      }>(
        `${origin}/calendar/v3/freeBusy`,
        {
          timeMin: "2026-12-04T17:00:00.000Z",
          timeMax: "2026-12-04T22:00:00.000Z",
          items: [{ id: "primary" }, { id: "missing@work.example" }],
        },
        workAuth,
      );
      expect(freeBusy.status).toBe(200);
      expect(freeBusy.json.calendars["primary"]?.busy).toEqual([
        { start: "2026-12-04T18:00:00.000Z", end: "2026-12-04T19:00:00.000Z" },
        { start: "2026-12-04T20:00:00.000Z", end: "2026-12-04T21:00:00.000Z" },
      ]);
      expect(freeBusy.json.calendars["missing@work.example"]?.errors?.[0]?.reason).toBe("notFound");

      await postJson(`${origin}/calendar/v3/calendars/primary/events`, { summary: "Holiday", start: { date: "2027-01-05" }, end: { date: "2027-01-06" } }, workAuth);
      const days = await Promise.all([["2027-01-05T00:00:00.000Z", "2027-01-06T00:00:00.000Z"], ["2027-01-06T00:00:00.000Z", "2027-01-07T00:00:00.000Z"]].map(async ([timeMin = "", timeMax = ""]) => {
        const listed = (await (await fetch(`${origin}/calendar/v3/calendars/primary/events?${new URLSearchParams({ timeMin, timeMax })}`, { headers: workAuth })).json()) as { items: { summary: string }[] };
        const free = await postJson<{ calendars: Record<string, { busy: unknown[] }> }>(`${origin}/calendar/v3/freeBusy`, { timeMin, timeMax, items: [{ id: "primary" }] }, workAuth);
        return { listed: listed.items.map(({ summary }) => summary), busy: free.json.calendars["primary"]?.busy.length };
      }));
      expect(days).toEqual([{ listed: ["Holiday"], busy: 1 }, { listed: [], busy: 0 }]);

      const deleted = await fetch(`${origin}/calendar/v3/calendars/primary/events/work-evt-deploy`, {
        method: "DELETE",
        headers: { ...workAuth, "if-match": patched.etag },
      });
      expect(deleted.status).toBe(204);
      expect((await fetch(`${origin}/calendar/v3/calendars/primary/events/work-evt-deploy`, { headers: workAuth })).status).toBe(404);
      const withDeleted = (await (await fetch(`${origin}/calendar/v3/calendars/primary/events?showDeleted=true`, { headers: workAuth })).json()) as {
        items: { id: string; status: string }[];
      };
      expect(withDeleted.items.find((ev) => ev.id === "work-evt-deploy")?.status).toBe("cancelled");

      await postJson(`${origin}/__control/fault`, {
        method: "GET",
        path: "/calendar/v3/calendars/primary/events",
        status: 429,
        retryAfter: 3,
        remaining: 1,
      });
      const rateLimited = await fetch(`${origin}/calendar/v3/calendars/primary/events`, { headers: workAuth });
      expect(rateLimited.status).toBe(429);
      expect(rateLimited.headers.get("retry-after")).toBe("3");
      const recovered = await fetch(`${origin}/calendar/v3/calendars/primary/events`, { headers: workAuth });
      expect(recovered.status).toBe(200);

      await postJson(`${origin}/__control/fault`, {
        method: "POST",
        path: "/token",
        status: 401,
        remaining: 1,
      });
      const expiredRefresh = await fetch(`${origin}/token`, {
        method: "POST",
        headers: { "content-type": "application/x-www-form-urlencoded" },
        body: new URLSearchParams({
          grant_type: "refresh_token",
          refresh_token: workTokens.refresh_token,
          client_id: "qa-google-client",
          client_secret: secret,
        }).toString(),
      });
      expect(expiredRefresh.status).toBe(401);
      expect((await expiredRefresh.json()) as { error: string }).toMatchObject({ error: "invalid_grant" });

      const revoked = await postJson<{ ok: boolean; revoked: number }>(
        `${origin}/__control/revoke`,
        { email: "work@alpha.test" },
      );
      expect(revoked.json.ok).toBe(true);
      expect(revoked.json.revoked).toBeGreaterThanOrEqual(2);
      expect((await fetch(`${origin}/gmail/v1/users/me/profile`, { headers: workAuth })).status).toBe(401);
      expect((await fetch(`${origin}/gmail/v1/users/me/profile`, { headers: personalAuth })).status).toBe(200);
    });
  });
});

interface MultiGoogleFixture {
  readonly origin: string;
  readonly secret: string;
  readonly personalTokens: { readonly access_token: string; readonly refresh_token: string };
  readonly workTokens: { readonly access_token: string; readonly refresh_token: string };
  readonly personalAuth: Readonly<Record<string, string>>;
  readonly workAuth: Readonly<Record<string, string>>;
}

async function withMultiGoogle(run: (fixture: MultiGoogleFixture) => Promise<void>): Promise<void> {
  const now = Date.parse("2026-12-04T15:00:00.000Z");
  const secret = "qa-multi-google-secret";
  const google = await startGoogleProvider({ seed: buildMultiGoogleSeed(now), clientSecret: secret });
  try {
    const personalTokens = await completeGoogleOAuth(google.origin, secret, "personal@alpha.test", false);
    const workTokens = await completeGoogleOAuth(google.origin, secret, "work@alpha.test", true);
    await run({
      origin: google.origin,
      secret,
      personalTokens,
      workTokens,
      personalAuth: { authorization: `Bearer ${personalTokens.access_token}` },
      workAuth: { authorization: `Bearer ${workTokens.access_token}` },
    });
  } finally {
    await google.stop();
  }
}

function buildMultiGoogleSeed(now: number): GmailSeed {
  return {
    ...qaGmail(now, "personal@alpha.test"),
    subject: "sub-personal",
    name: "Personal Owner",
    accounts: {
      "work@alpha.test": {
        email: "work@alpha.test",
        subject: "sub-work",
        name: "Work Owner",
        messages: [
          {
            id: "work-msg-1",
            threadId: "work-thread-1",
            from: "VP Eng <vp@work.example>",
            to: ["work@alpha.test"],
            subject: "Q4 Architecture Review",
            snippet: "Please review the Q4 roadmap before Thursday.",
            bodyText: "Please review the Q4 roadmap before Thursday.",
            labels: ["INBOX", "UNREAD"],
            receivedAt: now - 60_000,
          },
        ],
        calendars: [
          {
            id: "work@alpha.test",
            summary: "Work Primary",
            timeZone: "America/Los_Angeles",
            primary: true,
            accessRole: "owner",
          },
          {
            id: "team-oncall@work.example",
            summary: "Team Oncall",
            timeZone: "UTC",
            accessRole: "reader",
          },
        ],
        events: [
          {
            id: "work-evt-1",
            calendarId: "work@alpha.test",
            summary: "Q4 Planning",
            start: { dateTime: "2026-12-04T18:00:00.000Z" },
            end: { dateTime: "2026-12-04T19:00:00.000Z" },
          },
        ],
      },
    },
  };
}

async function completeGoogleOAuth(origin: string, secret: string, email: string, viaLoginHint: boolean) {
  const verifier = `pkce-verifier-${email.replace(/[^a-z0-9]/gi, "")}-0123456789`;
  const challenge = createHash("sha256").update(verifier, "ascii").digest("base64url");
  const params = new URLSearchParams({
    client_id: "qa-google-client",
    redirect_uri: "http://127.0.0.1/oauth/google/callback",
    response_type: "code",
    state: `st-${email}`,
    code_challenge: challenge,
    code_challenge_method: "S256",
    scope: "https://www.googleapis.com/auth/gmail.modify https://www.googleapis.com/auth/calendar",
    access_type: "offline",
    ...(viaLoginHint ? { login_hint: email } : {}),
  });
  const authz = await fetch(`${origin}/accounts?${params}`, {
    redirect: "manual",
    headers: viaLoginHint ? {} : { "x-qa-google-email": email },
  });
  expect(authz.status).toBe(302);
  const code = new URL(authz.headers.get("location")!).searchParams.get("code")!;
  const tokenRes = await fetch(`${origin}/token`, {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "authorization_code",
      code,
      client_id: "qa-google-client",
      client_secret: secret,
      redirect_uri: "http://127.0.0.1/oauth/google/callback",
      code_verifier: verifier,
    }).toString(),
  });
  expect(tokenRes.status).toBe(200);
  return (await tokenRes.json()) as { access_token: string; refresh_token: string };
}

describe("Cartesia stateful HTTP+WebSocket voice emulator", () => {
  let cartesia: RunningCartesiaVoiceProvider;

  beforeAll(async () => {
    cartesia = await startCartesiaVoiceProvider({
      defaultTranscripts: ["Check my calendar for tomorrow."],
    });
  });

  afterAll(async () => {
    await cartesia.stop();
  });

  beforeEach(async () => {
    const reset = await postJson<{ ok: boolean }>(`${cartesia.origin}/__control/reset`);
    expect(reset.json.ok).toBe(true);
  });

  it("serves voices, deterministic RIFF/WAVE TTS bytes, NDJSON timestamps, STT, auth rejection, and fault injection", async () => {
    const auth = { "x-api-key": cartesia.apiKey, "cartesia-version": "2025-04-16" };

    const denied = await fetch(`${cartesia.origin}/voices`);
    expect(denied.status).toBe(401);

    const voicesRes = await fetch(`${cartesia.origin}/voices`, { headers: auth });
    expect(voicesRes.status).toBe(200);
    const voices = (await voicesRes.json()) as { data: { id: string; name: string }[]; has_more: boolean; next_page: string };
    expect(voices.has_more).toBe(false);
    expect(voices.data.some((voice) => voice.id === DEFAULT_CARTESIA_VOICE_ID)).toBe(true);

    const ttsRes = await fetch(`${cartesia.origin}/tts/bytes`, {
      method: "POST",
      headers: { ...auth, "content-type": "application/json" },
      body: JSON.stringify({
        model_id: "sonic-3.5",
        transcript: "Hello Alpha",
        voice: { mode: "id", id: DEFAULT_CARTESIA_VOICE_ID },
        output_format: { container: "wav", encoding: "pcm_s16le", sample_rate: 44100 },
      }),
    });
    expect(ttsRes.status).toBe(200);
    expect(ttsRes.headers.get("content-type")).toBe("audio/wav");
    const wav = Buffer.from(await ttsRes.arrayBuffer());
    expect(wav.subarray(0, 4).toString("ascii")).toBe("RIFF");
    expect(wav.subarray(8, 12).toString("ascii")).toBe("WAVE");
    expect(wav.byteLength).toBeGreaterThan(44);

    const timedRes = await fetch(`${cartesia.origin}/tts/timestamps`, {
      method: "POST",
      headers: { ...auth, "content-type": "application/json" },
      body: JSON.stringify({
        model_id: "sonic-3.5",
        transcript: "Hi",
        voice: { mode: "id", id: DEFAULT_CARTESIA_VOICE_ID },
      }),
    });
    expect(timedRes.status).toBe(200);
    const lines = (await timedRes.text()).trim().split("\n");
    expect(lines.length).toBe(1);
    const frame = JSON.parse(lines[0]) as {
      audio_base64: string;
      alignment: { characters: string[]; character_start_times_seconds: number[]; character_end_times_seconds: number[] };
    };
    expect(Buffer.from(frame.audio_base64, "base64").subarray(0, 4).toString("ascii")).toBe("RIFF");
    expect(frame.alignment.characters).toEqual(["H", "i"]);

    await postJson(`${cartesia.origin}/__control/transcript`, { transcript: "Set an alarm for seven AM." });
    const sttRes = await fetch(`${cartesia.origin}/stt`, {
      method: "POST",
      headers: { ...auth, "content-type": "audio/wav" },
      body: wav,
    });
    expect(sttRes.status).toBe(200);
    const stt = (await sttRes.json()) as { text: string; duration: number; words: { word: string }[] };
    expect(stt.text).toBe("Set an alarm for seven AM.");
    expect(stt.duration).toBeGreaterThan(0);
    expect(stt.words.length).toBeGreaterThanOrEqual(5);

    await postJson(`${cartesia.origin}/__control/fault`, {
      method: "POST",
      path: "/tts/bytes",
      status: 429,
      retryAfter: 2,
      remaining: 1,
    });
    const throttled = await fetch(`${cartesia.origin}/tts/bytes`, {
      method: "POST",
      headers: { ...auth, "content-type": "application/json" },
      body: JSON.stringify({ transcript: "retry me" }),
    });
    expect(throttled.status).toBe(429);
    expect(throttled.headers.get("retry-after")).toBe("2");

    const stateRes = await fetch(`${cartesia.origin}/__control/state`);
    const snapshot = (await stateRes.json()) as { ok: boolean; state: { syntheses: unknown[]; transcriptions: unknown[] } };
    expect(snapshot.ok).toBe(true);
    expect(snapshot.state.syntheses.length).toBe(2);
    expect(snapshot.state.transcriptions.length).toBe(1);
  });

  it("streams deterministic PCM chunks over /tts/websocket and turn events over /stt/turns/websocket", async () => {
    const ttsEvents: Record<string, unknown>[] = [];
    await new Promise<void>((resolve, reject) => {
      const ws = new WebSocket(`${cartesia.wsOrigin}/tts/websocket?api_key=${encodeURIComponent(cartesia.apiKey)}`);
      ws.addEventListener("error", () => reject(new Error("tts websocket error")));
      ws.addEventListener("open", () => {
        ws.send(JSON.stringify({
          model_id: "sonic-3.5",
          transcript: "Good morning",
          voice: { mode: "id", id: DEFAULT_CARTESIA_VOICE_ID },
          context_id: "ctx-1",
          continue: true,
          flush: true,
        }));
        ws.send(JSON.stringify({
          model_id: "sonic-3.5",
          transcript: "",
          voice: { mode: "id", id: DEFAULT_CARTESIA_VOICE_ID },
          context_id: "ctx-1",
          continue: false,
          flush: false,
        }));
      });
      ws.addEventListener("message", (event) => {
        const parsed = JSON.parse(String(event.data)) as Record<string, unknown>;
        ttsEvents.push(parsed);
        if (parsed.type === "done") {
          ws.close(1000);
          resolve();
        }
      });
    });

    expect(ttsEvents.map((event) => event.type)).toEqual(["chunk", "flush_done", "done"]);
    const pcm = Buffer.from(String(ttsEvents[0].data), "base64");
    expect(pcm.byteLength).toBeGreaterThan(0);
    expect(pcm.byteLength % 2).toBe(0);

    await postJson(`${cartesia.origin}/__control/transcript`, { transcript: "Turn off the lights." });
    const sttEvents: Record<string, unknown>[] = [];
    await new Promise<void>((resolve, reject) => {
      const ws = new WebSocket(`${cartesia.wsOrigin}/stt/turns/websocket?api_key=${encodeURIComponent(cartesia.apiKey)}`);
      ws.addEventListener("error", () => reject(new Error("stt websocket error")));
      ws.addEventListener("message", (event) => {
        const parsed = JSON.parse(String(event.data)) as Record<string, unknown>;
        sttEvents.push(parsed);
        if (parsed.type === "connected") {
          ws.send(new Uint8Array(640).fill(7));
          ws.send(new Uint8Array(640).fill(9));
          ws.send(JSON.stringify({ type: "finalize" }));
        } else if (parsed.type === "turn.end") {
          ws.send(JSON.stringify({ type: "close" }));
        }
      });
      ws.addEventListener("close", (event) => {
        expect(event.code).toBe(1000);
        resolve();
      });
    });

    expect(sttEvents.map((event) => event.type)).toEqual(["connected", "turn.start", "turn.update", "turn.end"]);
    expect(sttEvents[3].transcript).toBe("Turn off the lights.");
    const stateAfterStt = (await (await fetch(`${cartesia.origin}/__control/state`)).json()) as {
      state: { transcriptions: { bytes: number; transcript: string }[] };
    };
    expect(stateAfterStt.state.transcriptions).toHaveLength(1);
    expect(stateAfterStt.state.transcriptions[0]).toMatchObject({ bytes: 1280, transcript: "Turn off the lights." });
  });

  it("preserves binary POST /stt hashes, honors TTS sample_rate and raw format, ignores cancelled contexts, and enforces WS faults and reset teardown", async () => {
    const auth = { "x-api-key": cartesia.apiKey, "cartesia-version": "2025-04-16" };
    const voiceMap = createVoiceTranscriptMap(["Check my calendar for tomorrow."]);
    const registeredWav = voiceMap.synthesize("Check my calendar for tomorrow.");
    const sttRes = await fetch(`${cartesia.origin}/stt`, {
      method: "POST",
      headers: { ...auth, "content-type": "audio/wav" },
      body: new Uint8Array(registeredWav),
    });
    expect(sttRes.status).toBe(200);
    const sttBody = (await sttRes.json()) as { text: string; bytes?: number };
    expect(sttBody.text).toBe("Check my calendar for tomorrow.");

    const wav24Res = await fetch(`${cartesia.origin}/tts/bytes`, {
      method: "POST",
      headers: { ...auth, "content-type": "application/json" },
      body: JSON.stringify({
        model_id: "sonic-3.5",
        transcript: "Sample rate check",
        voice: { mode: "id", id: DEFAULT_CARTESIA_VOICE_ID },
        output_format: { container: "wav", encoding: "pcm_s16le", sample_rate: 24_000 },
      }),
    });
    expect(wav24Res.status).toBe(200);
    const wav24 = Buffer.from(await wav24Res.arrayBuffer());
    expect(wav24.subarray(0, 4).toString("ascii")).toBe("RIFF");
    expect(wav24.readUInt32LE(24)).toBe(24_000);

    const rawRes = await fetch(`${cartesia.origin}/tts/bytes`, {
      method: "POST",
      headers: { ...auth, "content-type": "application/json" },
      body: JSON.stringify({
        model_id: "sonic-3.5",
        transcript: "Raw PCM check",
        voice: { mode: "id", id: DEFAULT_CARTESIA_VOICE_ID },
        output_format: { container: "raw", encoding: "pcm_s16le", sample_rate: 16_000 },
      }),
    });
    expect(rawRes.status).toBe(200);
    expect(rawRes.headers.get("content-type")).toBe("application/octet-stream");
    const rawPcm = Buffer.from(await rawRes.arrayBuffer());
    expect(rawPcm.subarray(0, 4).toString("ascii")).not.toBe("RIFF");
    expect(rawPcm.byteLength).toBeGreaterThan(0);
    expect(rawPcm.byteLength % 2).toBe(0);

    const cancelEvents: Record<string, unknown>[] = [];
    await new Promise<void>((resolve, reject) => {
      const ws = new WebSocket(`${cartesia.wsOrigin}/tts/websocket?api_key=${encodeURIComponent(cartesia.apiKey)}`);
      ws.addEventListener("error", () => reject(new Error("tts cancel websocket error")));
      ws.addEventListener("open", () => {
        ws.send(JSON.stringify({ context_id: "ctx-cancel", cancel: true }));
        ws.send(JSON.stringify({
          context_id: "ctx-cancel",
          transcript: "Must not synthesize",
          output_format: { container: "raw", sample_rate: 24_000 },
          flush: true,
          continue: false,
        }));
        ws.send(JSON.stringify({
          context_id: "ctx-live",
          transcript: "Keep going",
          output_format: { container: "raw", sample_rate: 24_000 },
          continue: false,
        }));
      });
      ws.addEventListener("message", (event) => {
        const parsed = JSON.parse(String(event.data)) as Record<string, unknown>;
        cancelEvents.push(parsed);
        if (parsed.context_id === "ctx-live" && parsed.type === "done") {
          ws.close(1000);
          resolve();
        }
      });
    });
    expect(cancelEvents.filter((event) => event.context_id === "ctx-cancel")).toEqual([
      { type: "done", context_id: "ctx-cancel" },
    ]);
    const liveChunk = cancelEvents.find((event) => event.context_id === "ctx-live" && event.type === "chunk");
    expect(Buffer.from(String(liveChunk?.data), "base64").byteLength).toBe(Math.round((24_000 * 120) / 1000) * 2);

    await postJson(`${cartesia.origin}/__control/fault`, {
      method: "GET",
      path: "/tts/websocket",
      status: 503,
      remaining: 1,
    });
    const armedList = (await (await fetch(`${cartesia.origin}/__control/fault`)).json()) as { armed: unknown[] };
    expect(armedList.armed).toHaveLength(1);
    const upgradeFailed = await new Promise<boolean>((resolve) => {
      const ws = new WebSocket(`${cartesia.wsOrigin}/tts/websocket?api_key=${encodeURIComponent(cartesia.apiKey)}`);
      ws.addEventListener("open", () => {
        ws.close();
        resolve(false);
      });
      ws.addEventListener("error", () => resolve(true));
    });
    expect(upgradeFailed).toBe(true);
    const wsReqLog = (await (await fetch(`${cartesia.origin}/__control/requests?path=/tts/websocket`)).json()) as {
      requests: { method: string; path: string }[];
    };
    expect(wsReqLog.requests.some((entry) => entry.method === "GET" && entry.path === "/tts/websocket")).toBe(true);
    const clearedFaults = (await (await fetch(`${cartesia.origin}/__control/fault`, { method: "DELETE" })).json()) as {
      ok: boolean;
      cleared: boolean;
    };
    expect(clearedFaults).toMatchObject({ ok: true, cleared: true });

    const resetClosedCode = await new Promise<number>((resolve, reject) => {
      const ws = new WebSocket(`${cartesia.wsOrigin}/stt/turns/websocket?api_key=${encodeURIComponent(cartesia.apiKey)}`);
      ws.addEventListener("error", () => reject(new Error("stt reset websocket error")));
      ws.addEventListener("message", (event) => {
        const parsed = JSON.parse(String(event.data)) as Record<string, unknown>;
        if (parsed.type === "connected") {
          void postJson(`${cartesia.origin}/__control/reset`);
        }
      });
      ws.addEventListener("close", (event) => resolve(event.code));
    });
    expect(resetClosedCode).toBe(1000);
  });

  it("matches all 8 committed redacted captures via verifyEmulatorParity and enforces zero secrets across emulators/captures", async () => {
    const repoRoot = path.resolve(import.meta.dirname, "../../..");
    const loadCapture = (rel: string): CapturedExchange =>
      JSON.parse(fs.readFileSync(path.join(repoRoot, "emulators/captures", rel), "utf8")) as CapturedExchange;

    const providerKey = "cerebras-capture-key";
    const mapsKey = "maps-capture-key";
    const provider = await startProvider(providerKey, undefined, googleMapsFake(qaMaps, mapsKey), undefined);
    try {
      const checks: readonly {
        readonly name: string;
        readonly result: Awaited<ReturnType<typeof verifyEmulatorParity>>;
      }[] = [
        {
          name: "cartesia/voices.json",
          result: await verifyEmulatorParity({
            realCapture: loadCapture("cartesia/voices.json"),
            emulatorOrigin: cartesia.origin,
            path: "/voices?limit=1",
            headers: { "x-api-key": cartesia.apiKey, "cartesia-version": "2025-04-16" },
          }),
        },
        {
          name: "cartesia/tts-bytes.json",
          result: await verifyEmulatorParity({
            realCapture: loadCapture("cartesia/tts-bytes.json"),
            emulatorOrigin: cartesia.origin,
            path: "/tts/bytes",
            headers: { "x-api-key": cartesia.apiKey, "cartesia-version": "2025-04-16" },
          }),
        },
        {
          name: "cerebras/models.json",
          result: await verifyEmulatorParity({
            realCapture: loadCapture("cerebras/models.json"),
            emulatorOrigin: provider.origin,
            path: "/v1/models",
            headers: { authorization: `Bearer ${providerKey}` },
          }),
        },
        {
          name: "cerebras/chat-completions.json",
          result: await verifyEmulatorParity({
            realCapture: loadCapture("cerebras/chat-completions.json"),
            emulatorOrigin: provider.origin,
            path: "/v1/chat/completions",
            headers: { authorization: `Bearer ${providerKey}` },
            diffOptions: {
              ignoreKeys: [
                "reasoning",
                "system_fingerprint",
                "time_info",
                "completion_tokens_details",
                "prompt_tokens_details",
              ],
            },
          }),
        },
        {
          name: "google-maps/geocode.json",
          result: await verifyEmulatorParity({
            realCapture: loadCapture("google-maps/geocode.json"),
            emulatorOrigin: provider.origin,
            path: `/maps/maps.googleapis.com/maps/api/geocode/json?latlng=38.9072,-77.0369&key=${mapsKey}`,
          }),
        },
        {
          name: "google-maps/places-search-text.json",
          result: await verifyEmulatorParity({
            realCapture: loadCapture("google-maps/places-search-text.json"),
            emulatorOrigin: provider.origin,
            path: "/maps/places.googleapis.com/v1/places:searchText",
            headers: {
              "x-goog-api-key": mapsKey,
              "x-goog-fieldmask": "places.id,places.displayName,places.formattedAddress,places.location",
            },
          }),
        },
        {
          name: "stripe/products-list.json",
          result: await verifyEmulatorParity({
            realCapture: loadCapture("stripe/products-list.json"),
            emulatorOrigin: provider.origin,
            path: "/stripe/v1/products?limit=1",
            headers: { authorization: `Bearer ${paymentKey}` },
          }),
        },
        {
          name: "stripe/prices-list.json",
          result: await verifyEmulatorParity({
            realCapture: loadCapture("stripe/prices-list.json"),
            emulatorOrigin: provider.origin,
            path: "/stripe/v1/prices?limit=1",
            headers: { authorization: `Bearer ${paymentKey}` },
          }),
        },
      ];

      for (const check of checks) {
        expect(check.result.issues, check.name).toEqual([]);
        expect(check.result.ok, check.name).toBe(true);
      }

      expect((await fetch(`${provider.origin}/operator/model`)).status).toBe(405);
      expect((await fetch(`${provider.origin}/operator/asked`, { method: "POST" })).status).toBe(405);
      expect((await fetch(`${provider.origin}/stripe/v1/products`, { method: "POST" })).status).toBe(405);
      expect((await fetch(`${provider.origin}/v1/models`, { method: "POST" })).status).toBe(405);
      expect((await fetch(`${provider.origin}/v1/chat/completions`)).status).toBe(405);
    } finally {
      await provider.stop();
    }

    const boundedProvider = await startProvider(providerKey, undefined, undefined, undefined, 64);
    try {
      const tooLarge = await fetch(`${boundedProvider.origin}/v1/chat/completions`, {
        method: "POST",
        headers: { authorization: `Bearer ${providerKey}`, "content-type": "application/json" },
        body: JSON.stringify({ model: "alpha-chat", messages: [{ role: "user", content: "x".repeat(200) }] }),
      });
      expect(tooLarge.status).toBe(413);
      const badJson = await fetch(`${boundedProvider.origin}/v1/chat/completions`, {
        method: "POST",
        headers: { authorization: `Bearer ${providerKey}`, "content-type": "application/json" },
        body: "{not-json",
      });
      expect(badJson.status).toBe(400);
    } finally {
      await boundedProvider.stop();
    }

    const capturesRoot = path.join(repoRoot, "emulators/captures");
    const captureFiles = fs
      .readdirSync(capturesRoot, { recursive: true, withFileTypes: true })
      .filter((entry) => entry.isFile() && entry.name.endsWith(".json"))
      .map((entry) => path.join(entry.parentPath, entry.name));
    expect(captureFiles.length).toBeGreaterThanOrEqual(8);
    for (const file of captureFiles) {
      assertNoSecrets(JSON.parse(fs.readFileSync(file, "utf8")) as unknown, file);
    }
  });
});
