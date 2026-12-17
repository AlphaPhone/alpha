// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type { AgentPlugin } from "@elizaos/agent-host";
import { computeNextCronRunAtMs } from "@elizaos/core";
import { afterEach, describe, expect, it } from "vitest";
import { bundledPlugins, productPluginName } from "../gen/agent.ts";
import { entrySource } from "../src/main.vibe";
import { withWorkflowSchedulePolyfill } from "../src/plugins/index.ts";

interface PlainDateLike {
  add(duration: { readonly days?: number }): PlainDateLike;
  toZonedDateTime(timeZone: string): { readonly epochMilliseconds: number };
}

interface TemporalLike {
  readonly PlainDate: {
    from(value: string): PlainDateLike;
  };
}

interface TemporalGlobal {
  Temporal?: TemporalLike;
}

const temporalHost = globalThis as unknown as TemporalGlobal;
const originalTemporal = temporalHost.Temporal;

function requireAction(plugin: AgentPlugin): NonNullable<AgentPlugin["actions"]>[number] {
  const action = plugin.actions?.[0];
  if (action === undefined) throw new Error("Expected WORKFLOW action");
  return action;
}

/** Mirrors `@elizaos/plugin-workflow`'s `civilDayBounds` + `occurrencesOn` using `globalThis.Temporal`. */
function pluginWorkflowOccurrencesOn(expression: string, day: string, timeZone: string): number[] {
  let start: number;
  let end: number;
  try {
    const temporal = temporalHost.Temporal;
    if (temporal === undefined) {
      throw new ReferenceError("Temporal is not defined");
    }
    const date = temporal.PlainDate.from(day);
    start = date.toZonedDateTime(timeZone).epochMilliseconds;
    end = date.add({ days: 1 }).toZonedDateTime(timeZone).epochMilliseconds;
    if (!(start < end)) return [];
  } catch {
    return [];
  }
  const times: number[] = [];
  let cursor = start - 1;
  while (times.length < 12) {
    const next = computeNextCronRunAtMs(expression, cursor, timeZone, end);
    if (next === null || !Number.isFinite(next) || !(next > cursor && next < end)) break;
    times.push(next);
    cursor = next;
  }
  return times;
}

afterEach(() => {
  if (originalTemporal === undefined) {
    delete temporalHost.Temporal;
  } else {
    temporalHost.Temporal = originalTemporal;
  }
});

describe("withWorkflowSchedulePolyfill (Android Node --v8-disable-temporal-support)", () => {
  it("wraps @elizaos/plugin-workflow in entrySource while preserving startedLater and action identity", () => {
    const source = entrySource(bundledPlugins, [], { name: productPluginName, module: "alphaAppsModuleWith" });
    const workflowIndex = bundledPlugins.indexOf("@elizaos/plugin-workflow");
    expect(workflowIndex).toBeGreaterThanOrEqual(0);
    expect(source).toContain("withWorkflowSchedulePolyfill");
    expect(source).toContain(`withWorkflowSchedulePolyfill(startedLater(plugin${workflowIndex}.default ?? plugin${workflowIndex}.plugin))`);

    const marker = new WeakMap<object, string>();
    const action = {
      name: "WORKFLOW",
      description: "Manage workflows",
      validate: () => Promise.resolve(true),
      handler: () => Promise.resolve({ success: true, text: "ok" }),
    };
    marker.set(action, "workflows");
    const plugin = { name: "@elizaos/plugin-workflow", description: "Workflows", actions: [action] } as unknown as AgentPlugin;
    const wrapped = withWorkflowSchedulePolyfill(plugin);
    withWorkflowSchedulePolyfill(wrapped);
    const wrappedAction = requireAction(wrapped);
    expect(wrappedAction).toBe(action);
    expect(marker.get(wrappedAction)).toBe("workflows");
  });

  it("finds active daily 8:00 AM and 10:00 PM workflows on Tue Dec 15 (America/Los_Angeles) when globalThis.Temporal is undefined", async () => {
    delete temporalHost.Temporal;
    expect(temporalHost.Temporal).toBeUndefined();

    expect(pluginWorkflowOccurrencesOn("0 8 * * *", "2026-12-15", "America/Los_Angeles")).toEqual([]);
    expect(pluginWorkflowOccurrencesOn("0 22 * * *", "2026-12-15", "America/Los_Angeles")).toEqual([]);

    const plugin = {
      name: "@elizaos/plugin-workflow",
      description: "Workflows",
      actions: [
        {
          name: "WORKFLOW",
          description: "Workflows",
          validate: () => Promise.resolve(true),
          handler: () => {
            const morning = pluginWorkflowOccurrencesOn("0 8 * * *", "2026-12-15", "America/Los_Angeles");
            const evening = pluginWorkflowOccurrencesOn("0 22 * * *", "2026-12-15", "America/Los_Angeles");
            return Promise.resolve({ success: true, text: "listed", data: { morning, evening } });
          },
        },
      ],
    } as unknown as AgentPlugin;

    const wrapped = withWorkflowSchedulePolyfill(plugin);
    const result = await requireAction(wrapped).handler(undefined as never, undefined as never);
    expect(result.success).toBe(true);
    expect(result.data).toEqual({
      morning: [Date.parse("2026-12-15T16:00:00.000Z")],
      evening: [Date.parse("2026-12-16T06:00:00.000Z")],
    });
    expect(temporalHost.Temporal).toBeUndefined();
  });

  it("matches native Temporal civil-day bounds across DST transitions, midnight gaps, leap days, and year boundaries", async () => {
    if (originalTemporal === undefined) {
      throw new Error("Expected native Temporal in test runtime");
    }
    const cases: readonly [string, string][] = [
      ["2026-03-08", "America/Los_Angeles"],
      ["2026-11-01", "America/Los_Angeles"],
      ["2026-03-08", "America/Havana"],
      ["2026-11-01", "America/Havana"],
      ["2018-11-04", "America/Sao_Paulo"],
      ["2026-12-31", "Asia/Tokyo"],
      ["2028-02-29", "Asia/Kolkata"],
      ["2026-06-15", "Pacific/Kiritimati"],
      ["2026-06-15", "UTC"],
    ];
    const expected = cases.map(([day, tz]) => {
      const d = originalTemporal.PlainDate.from(day);
      return [d.toZonedDateTime(tz).epochMilliseconds, d.add({ days: 1 }).toZonedDateTime(tz).epochMilliseconds] as const;
    });

    delete temporalHost.Temporal;

    const observed: Array<readonly [number, number]> = [];
    const plugin = {
      name: "@elizaos/plugin-workflow",
      description: "Workflows",
      actions: [
        {
          name: "WORKFLOW",
          description: "Workflows",
          validate: () => Promise.resolve(true),
          handler: () => {
            const temporal = temporalHost.Temporal;
            if (temporal === undefined) throw new Error("Expected polyfill Temporal");
            for (const [day, tz] of cases) {
              const d = temporal.PlainDate.from(day);
              observed.push([d.toZonedDateTime(tz).epochMilliseconds, d.add({ days: 1 }).toZonedDateTime(tz).epochMilliseconds]);
            }
            expect(() => temporal.PlainDate.from("2026-02-29")).toThrow(RangeError);
            expect(() => temporal.PlainDate.from("not-a-date")).toThrow(RangeError);
            expect(() => temporal.PlainDate.from("2026-12-15").toZonedDateTime("Mars/Olympus")).toThrow(RangeError);
            return Promise.resolve({ success: true, text: "checked" });
          },
        },
      ],
    } as unknown as AgentPlugin;

    const wrapped = withWorkflowSchedulePolyfill(plugin);
    await requireAction(wrapped).handler(undefined as never, undefined as never);
    expect(observed).toEqual(expected);
    expect(temporalHost.Temporal).toBeUndefined();
  });

  it("ref-counts concurrent WORKFLOW calls and cleans up after thrown errors without touching native Temporal", async () => {
    delete temporalHost.Temporal;

    let releaseFirst: () => void = () => undefined;
    const firstGate = new Promise<void>((resolve) => {
      releaseFirst = resolve;
    });
    let callCount = 0;

    const plugin = {
      name: "@elizaos/plugin-workflow",
      description: "Workflows",
      actions: [
        {
          name: "WORKFLOW",
          description: "Workflows",
          validate: () => Promise.resolve(true),
          handler: async () => {
            const index = ++callCount;
            if (index === 1) {
              await firstGate;
              return { success: true, text: String(typeof temporalHost.Temporal) };
            }
            throw new Error("boom");
          },
        },
      ],
    } as unknown as AgentPlugin;

    const wrappedAction = requireAction(withWorkflowSchedulePolyfill(plugin));
    const first = wrappedAction.handler(undefined as never, undefined as never);
    await expect(wrappedAction.handler(undefined as never, undefined as never)).rejects.toThrow("boom");
    expect(temporalHost.Temporal).toBeDefined();
    releaseFirst();
    const res = await first;
    expect(res.text).toBe("object");
    expect(temporalHost.Temporal).toBeUndefined();

    temporalHost.Temporal = originalTemporal;
    let seenNative: unknown;
    const nativePlugin = {
      name: "@elizaos/plugin-workflow",
      description: "Workflows",
      actions: [
        {
          name: "WORKFLOW",
          description: "Workflows",
          validate: () => Promise.resolve(true),
          handler: () => {
            seenNative = temporalHost.Temporal;
            return Promise.resolve({ success: true, text: "native" });
          },
        },
      ],
    } as unknown as AgentPlugin;
    await requireAction(withWorkflowSchedulePolyfill(nativePlugin)).handler(undefined as never, undefined as never);
    expect(seenNative).toBe(originalTemporal);
    expect(temporalHost.Temporal).toBe(originalTemporal);
  });
});
