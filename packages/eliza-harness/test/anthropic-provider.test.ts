import { afterAll, beforeAll, beforeEach, describe, expect, it } from "@effect/vitest";
import { assertNoSecrets } from "vibestack/emulate";
import {
  DEFAULT_ANTHROPIC_MODELS,
  DEFAULT_ANTHROPIC_VERSION,
  type RunningAnthropicProvider,
  startAnthropicProvider,
} from "../src/index.ts";

interface SseFrame {
  readonly event: string;
  readonly data: Record<string, unknown>;
}

async function readAnthropicSse(response: Response): Promise<SseFrame[]> {
  expect(response.status).toBe(200);
  expect(response.headers.get("content-type")).toContain("text/event-stream");
  const raw = await response.text();
  const frames: SseFrame[] = [];
  for (const chunk of raw.split("\n\n")) {
    const lines = chunk.split("\n").filter((line) => line.trim() !== "");
    if (lines.length === 0) continue;
    let event = "";
    const dataLines: string[] = [];
    for (const line of lines) {
      if (line.startsWith("event:")) event = line.slice(6).trim();
      else if (line.startsWith("data:")) dataLines.push(line.slice(5).trim());
    }
    if (event && dataLines.length > 0) {
      frames.push({ event, data: JSON.parse(dataLines.join("\n")) as Record<string, unknown> });
    }
  }
  return frames;
}

describe("Anthropic Messages API emulator", () => {
  let anthropic: RunningAnthropicProvider;

  beforeAll(async () => {
    anthropic = await startAnthropicProvider();
  });

  afterAll(async () => {
    await anthropic.stop();
  });

  beforeEach(async () => {
    const res = await fetch(`${anthropic.origin}/__control/reset`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ all: true }),
    });
    expect(res.status).toBe(200);
  });

  const authHeaders = (extra: Record<string, string> = {}) => ({
    "x-api-key": anthropic.apiKey,
    "anthropic-version": DEFAULT_ANTHROPIC_VERSION,
    "content-type": "application/json",
    ...extra,
  });

  it("enforces x-api-key and anthropic-version headers and serves /v1/models and count_tokens", async () => {
    const missingKey = await fetch(`${anthropic.origin}/v1/models`, {
      headers: { "anthropic-version": DEFAULT_ANTHROPIC_VERSION },
    });
    expect(missingKey.status).toBe(401);
    expect(await missingKey.json()).toMatchObject({ type: "error", error: { type: "authentication_error" } });

    const missingVersion = await fetch(`${anthropic.origin}/v1/models`, {
      headers: { "x-api-key": anthropic.apiKey },
    });
    expect(missingVersion.status).toBe(400);
    expect(await missingVersion.json()).toMatchObject({ type: "error", error: { type: "invalid_request_error" } });

    const listed = await fetch(`${anthropic.origin}/v1/models`, { headers: authHeaders() });
    expect(listed.status).toBe(200);
    const catalog = (await listed.json()) as { data: { id: string }[]; has_more: boolean; first_id: string };
    expect(catalog.has_more).toBe(false);
    expect(catalog.data.map((m) => m.id)).toEqual(DEFAULT_ANTHROPIC_MODELS.map((m) => m.id));

    const detail = await fetch(`${anthropic.origin}/v1/models/claude-sonnet-4-6`, { headers: authHeaders() });
    expect(detail.status).toBe(200);
    expect(await detail.json()).toMatchObject({ id: "claude-sonnet-4-6", type: "model" });

    const missingModel = await fetch(`${anthropic.origin}/v1/models/claude-unknown`, { headers: authHeaders() });
    expect(missingModel.status).toBe(404);
    expect(await missingModel.json()).toMatchObject({ type: "error", error: { type: "not_found_error" } });

    const counted = await fetch(`${anthropic.origin}/v1/messages/count_tokens`, {
      method: "POST",
      headers: authHeaders(),
      body: JSON.stringify({
        model: "claude-sonnet-4-6",
        system: "Be concise.",
        messages: [{ role: "user", content: "Summarize my calendar for today." }],
      }),
    });
    expect(counted.status).toBe(200);
    const tokenBody = (await counted.json()) as { input_tokens: number };
    expect(tokenBody.input_tokens).toBeGreaterThan(0);
  });

  it("handles non-streaming and SSE streaming /v1/messages plus multi-turn tool_use and tool_result", async () => {
    const badMethod = await fetch(`${anthropic.origin}/v1/messages`, { method: "GET", headers: authHeaders() });
    expect(badMethod.status).toBe(405);

    const missingMax = await fetch(`${anthropic.origin}/v1/messages`, {
      method: "POST",
      headers: authHeaders(),
      body: JSON.stringify({ model: "claude-sonnet-4-6", messages: [{ role: "user", content: "hi" }] }),
    });
    expect(missingMax.status).toBe(400);

    const scriptRes = await fetch(`${anthropic.origin}/__control/script`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({
        replies: [
          {
            kind: "tool_use",
            id: "toolu_cal_01",
            name: "list_events",
            text: "Checking your calendar.",
            input: { day: "2026-12-04" },
          },
          {
            kind: "text",
            text: "You have Design sync at 2 PM.",
          },
        ],
      }),
    });
    expect(scriptRes.status).toBe(200);

    const turn1 = await fetch(`${anthropic.origin}/v1/messages`, {
      method: "POST",
      headers: authHeaders(),
      body: JSON.stringify({
        model: "claude-sonnet-4-6",
        max_tokens: 512,
        tools: [{ name: "list_events", input_schema: { type: "object" } }],
        messages: [{ role: "user", content: "What is on my calendar today?" }],
      }),
    });
    expect(turn1.status).toBe(200);
    const turn1Body = (await turn1.json()) as {
      id: string;
      stop_reason: string;
      content: { type: string; id?: string; name?: string; input?: Record<string, unknown>; text?: string }[];
    };
    expect(turn1Body.stop_reason).toBe("tool_use");
    expect(turn1Body.content).toEqual([
      { type: "text", text: "Checking your calendar." },
      { type: "tool_use", id: "toolu_cal_01", name: "list_events", input: { day: "2026-12-04" } },
    ]);

    const turn2 = await fetch(`${anthropic.origin}/v1/messages`, {
      method: "POST",
      headers: authHeaders(),
      body: JSON.stringify({
        model: "claude-sonnet-4-6",
        max_tokens: 512,
        stream: true,
        messages: [
          { role: "user", content: "What is on my calendar today?" },
          { role: "assistant", content: turn1Body.content },
          {
            role: "user",
            content: [{ type: "tool_result", tool_use_id: "toolu_cal_01", content: "Design sync at 2 PM" }],
          },
        ],
      }),
    });
    const frames = await readAnthropicSse(turn2);
    expect(frames.map((frame) => frame.event)).toContain("message_start");
    expect(frames.map((frame) => frame.event)).toContain("content_block_start");
    expect(frames.map((frame) => frame.event)).toContain("content_block_delta");
    expect(frames.map((frame) => frame.event)).toContain("content_block_stop");
    expect(frames.map((frame) => frame.event)).toContain("message_delta");
    expect(frames.at(-1)?.event).toBe("message_stop");

    const streamedText = frames
      .filter((frame) => frame.event === "content_block_delta")
      .map((frame) => (frame.data.delta as { text?: string }).text ?? "")
      .join("");
    expect(streamedText).toBe("You have Design sync at 2 PM.");

    const recorded = (await (await fetch(`${anthropic.origin}/__control/messages`)).json()) as {
      ok: boolean;
      messages: { model: string; stopReason: string; stream: boolean }[];
    };
    expect(recorded.ok).toBe(true);
    expect(recorded.messages).toHaveLength(2);
    expect(recorded.messages[0]).toMatchObject({ model: "claude-sonnet-4-6", stopReason: "tool_use", stream: false });
    expect(recorded.messages[1]).toMatchObject({ model: "claude-sonnet-4-6", stopReason: "end_turn", stream: true });
  });

  it("streams input_json_delta for tool_use, injects 429 and 529 faults, and isolates namespaces", async () => {
    const streamToolScript = await fetch(`${anthropic.origin}/__control/script`, {
      method: "POST",
      headers: { "content-type": "application/json", "x-vibestack-namespace": "ns-a" },
      body: JSON.stringify({
        reply: { kind: "tool_use", id: "toolu_stream_1", name: "send_email", input: { to: "maya@example.com" } },
      }),
    });
    expect(streamToolScript.status).toBe(200);

    const streamRes = await fetch(`${anthropic.origin}/v1/messages`, {
      method: "POST",
      headers: authHeaders({ "x-vibestack-namespace": "ns-a" }),
      body: JSON.stringify({
        model: "claude-opus-4-6",
        max_tokens: 256,
        stream: true,
        messages: [{ role: "user", content: "Email Maya" }],
      }),
    });
    const frames = await readAnthropicSse(streamRes);
    const partialJson = frames
      .filter((frame) => frame.event === "content_block_delta")
      .map((frame) => (frame.data.delta as { partial_json?: string }).partial_json ?? "")
      .join("");
    expect(JSON.parse(partialJson)).toEqual({ to: "maya@example.com" });

    const nsBRes = await fetch(`${anthropic.origin}/v1/messages`, {
      method: "POST",
      headers: authHeaders({ "x-vibestack-namespace": "ns-b" }),
      body: JSON.stringify({
        model: "claude-haiku-4-5-20251001",
        max_tokens: 128,
        messages: [{ role: "user", content: "Isolated namespace prompt" }],
      }),
    });
    expect(nsBRes.status).toBe(200);
    const nsBBody = (await nsBRes.json()) as { content: { type: string; text: string }[] };
    expect(nsBBody.content[0]?.text).toBe("Echo: Isolated namespace prompt");

    const arm429 = await fetch(`${anthropic.origin}/__control/fault`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ method: "POST", path: "/v1/messages", status: 429, retryAfter: 3, remaining: 1 }),
    });
    expect(arm429.status).toBe(200);

    const hit429 = await fetch(`${anthropic.origin}/v1/messages`, {
      method: "POST",
      headers: authHeaders(),
      body: JSON.stringify({ model: "claude-sonnet-4-6", max_tokens: 64, messages: [{ role: "user", content: "rate test" }] }),
    });
    expect(hit429.status).toBe(429);
    expect(hit429.headers.get("retry-after")).toBe("3");
    expect(await hit429.json()).toMatchObject({ type: "error", error: { type: "rate_limit_error" } });

    const arm529 = await fetch(`${anthropic.origin}/__control/fault`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ method: "POST", path: "/v1/messages", status: 529, remaining: 1 }),
    });
    expect(arm529.status).toBe(200);

    const hit529 = await fetch(`${anthropic.origin}/v1/messages`, {
      method: "POST",
      headers: authHeaders(),
      body: JSON.stringify({ model: "claude-sonnet-4-6", max_tokens: 64, messages: [{ role: "user", content: "overload test" }] }),
    });
    expect(hit529.status).toBe(529);
    expect(await hit529.json()).toMatchObject({ type: "error", error: { type: "overloaded_error" } });

    const recovered = await fetch(`${anthropic.origin}/v1/messages`, {
      method: "POST",
      headers: authHeaders(),
      body: JSON.stringify({ model: "claude-sonnet-4-6", max_tokens: 64, messages: [{ role: "user", content: "recovered" }] }),
    });
    expect(recovered.status).toBe(200);
    const recoveredBody = (await recovered.json()) as { content: { text: string }[] };
    expect(recoveredBody.content[0]?.text).toBe("Echo: recovered");
    expect(() => assertNoSecrets(recoveredBody)).not.toThrow();
  });
});
