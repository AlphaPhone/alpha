import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { type Observed, judged, spuriousTools } from "../src/commands/qa/evaluate.ts";
import type { QaCase } from "../src/commands/qa/matrix.ts";
import {
  estimateModelCostUsd,
  parseModelUsage,
  summarizeRunTelemetry,
  withModelCalls,
} from "../src/commands/qa/run.ts";

const tempDirs: string[] = [];

function makeTempDir(): string {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-qa-telemetry-"));
  tempDirs.push(dir);
  return dir;
}

function makeObserved(overrides: Partial<Observed> = {}): Observed {
  return {
    views: ["Home"],
    operations: [],
    actions: [],
    card: "none",
    cards: [],
    reply: "Done.",
    shown: "Done.",
    receipts: [],
    unapproved: [],
    state: {},
    unmet: [],
    startedAt: 1000,
    ms: 1200,
    ...overrides,
  };
}

function makeQaCase(
  id = "case-1",
  expectSpec: QaCase["expect"] = {
    actions: ["CLOCK_ALARM"],
    operations: ["ClockAlarmOperation"],
  },
): QaCase {
  return {
    id,
    area: "clock",
    prompt: "Set an alarm for 7am",
    startView: "home",
    fixture: "default",
    setup: {},
    outward: false,
    device: { expect: {} },
    expect: expectSpec,
  };
}

afterEach(() => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    if (dir) fs.rmSync(dir, { recursive: true, force: true });
  }
});

describe("Tier-2 QA telemetry and spurious tool tracking", () => {
  it("tracks unexpected actions and operations without altering existing pass verdicts", () => {
    const qaCase = makeQaCase();
    const seen = makeObserved({
      actions: ["CLOCK_ALARM", "WEB_SEARCH", "NOTES_LIST"],
      operations: ["ClockAlarmOperation", "BrowserOpenOperation"],
    });

    const extra = spuriousTools(qaCase.expect, seen);
    expect(extra.actions).toEqual(["WEB_SEARCH", "NOTES_LIST"]);
    expect(extra.operations).toEqual(["BrowserOpenOperation"]);

    const result = judged(qaCase, seen, "/tmp/detail.json");
    expect(result.status).toBe("pass");
    expect(result.spurious).toEqual({
      actions: ["WEB_SEARCH", "NOTES_LIST"],
      operations: ["BrowserOpenOperation"],
    });
  });

  it("omits spurious metadata when only expected tools ran or when expectations are unconstrained", () => {
    const exactCase = makeQaCase();
    const exactSeen = makeObserved({
      actions: ["CLOCK_ALARM"],
      operations: ["ClockAlarmOperation"],
    });
    const exactResult = judged(exactCase, exactSeen, "/tmp/detail.json");
    expect(exactResult.spurious).toBeUndefined();

    const unconstrained = makeQaCase("case-unconstrained", {});
    const unconstrainedResult = judged(
      unconstrained,
      makeObserved({ actions: ["WEB_SEARCH"] }),
      "/tmp/detail.json",
    );
    expect(unconstrainedResult.spurious).toBeUndefined();
  });

  it("parses OpenAI and Anthropic style usage blocks and computes blended costs", () => {
    const openAiUsage = parseModelUsage({
      prompt_tokens: 4000,
      completion_tokens: 200,
      prompt_tokens_details: { cached_tokens: 2000 },
      total_tokens: 4200,
    });
    expect(openAiUsage).toEqual({
      promptTokens: 4000,
      completionTokens: 200,
      cachedTokens: 2000,
      totalTokens: 4200,
    });

    const anthropicUsage = parseModelUsage({
      input_tokens: 1000,
      output_tokens: 100,
      cache_read_input_tokens: 500,
    });
    expect(anthropicUsage).toEqual({
      promptTokens: 1000,
      completionTokens: 100,
      cachedTokens: 500,
      totalTokens: 1100,
    });

    expect(parseModelUsage(undefined)).toBeUndefined();
    expect(estimateModelCostUsd("scripted", openAiUsage!)).toBe(0);
    expect(estimateModelCostUsd("claude-sonnet-4", openAiUsage!)).toBeGreaterThan(0);
    expect(estimateModelCostUsd("clef-2", { promptTokens: 1_000_000, completionTokens: 0, cachedTokens: 0, totalTokens: 1_000_000 })).toBeCloseTo(0.24, 6);
  });

  it("preserves usage, headersMs, and firstMs in case details and aggregates RunTelemetry", () => {
    const dir = makeTempDir();
    const detailA = path.join(dir, "case-a.json");
    const detailB = path.join(dir, "case-b.json");
    const modelLog = path.join(dir, "model.jsonl");

    const obsA = makeObserved({ startedAt: 1000, ms: 900, actions: ["CLOCK_ALARM"], operations: ["ClockAlarmOperation"] });
    const obsB = makeObserved({ startedAt: 3000, ms: 1800, actions: ["CLOCK_ALARM", "WEB_SEARCH"], operations: ["ClockAlarmOperation"] });

    fs.writeFileSync(detailA, JSON.stringify({ id: "case-a", observed: obsA }));
    fs.writeFileSync(detailB, JSON.stringify({ id: "case-b", observed: obsB }));
    fs.writeFileSync(
      modelLog,
      [
        JSON.stringify({
          kind: "model",
          startedAt: 1100,
          headersMs: 120,
          firstMs: 240,
          ms: 700,
          status: 200,
          complete: true,
          messages: 4,
          tools: 16,
          called: ["CLOCK_ALARM"],
          args: [],
          said: "Alarm set.",
          answered: [],
          usage: {
            prompt_tokens: 2000,
            completion_tokens: 80,
            prompt_tokens_details: { cached_tokens: 1000 },
            total_tokens: 2080,
          },
        }),
        JSON.stringify({
          kind: "model",
          startedAt: 3200,
          headersMs: 180,
          firstMs: 520,
          ms: 1400,
          status: 200,
          complete: true,
          messages: 6,
          tools: 16,
          called: ["CLOCK_ALARM", "WEB_SEARCH"],
          args: [],
          said: "Checked and set.",
          answered: [],
          usage: {
            prompt_tokens: 3000,
            completion_tokens: 120,
            prompt_tokens_details: { cached_tokens: 1500 },
            total_tokens: 3120,
          },
        }),
      ].join("\n") + "\n",
    );

    const caseA = judged(makeQaCase("case-a"), obsA, detailA);
    const caseB = judged(makeQaCase("case-b"), obsB, detailB);
    const enriched = withModelCalls(modelLog, [caseA, caseB], true, "claude-sonnet-4");

    const writtenA = JSON.parse(fs.readFileSync(detailA, "utf8")) as {
      model: {
        calls: readonly { headersMs?: number; firstMs?: number; usage?: { promptTokens: number } }[];
        telemetry: { promptTokens: number; ttftMs?: number };
      };
    };
    expect(writtenA.model.calls[0]?.headersMs).toBe(120);
    expect(writtenA.model.calls[0]?.firstMs).toBe(240);
    expect(writtenA.model.calls[0]?.usage?.promptTokens).toBe(2000);
    expect(writtenA.model.telemetry.ttftMs).toBe(240);

    const summary = summarizeRunTelemetry("claude-sonnet-4", enriched);
    expect(summary.totalCalls).toBe(2);
    expect(summary.avgCallsPerCase).toBe(1);
    expect(summary.promptTokens).toBe(5000);
    expect(summary.completionTokens).toBe(200);
    expect(summary.cachedTokens).toBe(2500);
    expect(summary.totalTokens).toBe(5200);
    expect(summary.estimatedCostUsd).toBeGreaterThan(0);
    expect(summary.ttftP50Ms).toBe(240);
    expect(summary.ttftP95Ms).toBe(520);
    expect(summary.latencyP50Ms).toBe(900);
    expect(summary.latencyP95Ms).toBe(1800);
    expect(summary.spuriousToolCases).toBe(1);
    expect(summary.spuriousActionCount).toBe(1);
    expect(summary.spuriousOperationCount).toBe(0);
  });
});
