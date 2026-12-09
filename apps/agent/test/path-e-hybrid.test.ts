// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
// spec/agent/index.md, "The agent is Alpha, made by Alpha Compute, with a system prompt"
import { readFileSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { characterAdmitted } from "../gen/agent.ts";
import {
  ALPHA_APP_GUIDE_SECTIONS,
  ALPHA_DEFERRED_PROVIDER_NAMES,
  ALPHA_DIRECT_DEVICE_OPS,
  ALPHA_LAYER0_CORE_TOOLS,
  ALPHA_LAYER0_DOMAIN_TOOLS,
  createAlphaAppsPlugin,
  registerAlphaHybridConfig,
  searchAlphaAppGuide,
} from "../src/plugins/index.ts";
import type { AgentAction, AgentRuntimeLike } from "../src/plugins/types.ts";

const hostDir = path.resolve(import.meta.dirname, "../host");

function actionOf(plugin: ReturnType<typeof createAlphaAppsPlugin>["plugin"], name: string): AgentAction {
  const found = plugin.actions?.find((action) => action.name === name);
  if (found === undefined) throw new Error(`Missing action ${name}`);
  return found;
}

describe("Path E Eliza-Pi Hybrid configuration in Alpha", () => {
  it("keeps character.json compact, immutable, and admitted with all Alpha safety and mode rules", () => {
    const character = JSON.parse(readFileSync(path.join(hostDir, "character.json"), "utf8")) as {
      name: string;
      system: string;
      bio: string[];
    };
    expect(characterAdmitted(character.name, character.system.trim())).toBe(true);
    expect(character.system.length).toBeLessThan(8000);
    expect(character.system).toContain("You are Alpha, made by Alpha Compute.");
    expect(character.system).toContain("mode=voice");
    expect(character.system).toContain("mode=typed");
    expect(character.system).toContain("[promise]");
    expect(character.system).toContain("[answer]");
    expect(character.system).toContain("tool_search");
    expect(character.system).toContain("run_action");
    expect(character.system).toContain("get_live_context");
    expect(character.system).toContain("DECIDE_PENDING_REVIEW");
    expect(character.system).toContain("Wallet transfers are NEVER voice-approvable");
    expect(character.system).toContain("cannot block a number yet");
  });

  it("freezes the ASCII-sorted Layer-0 Core-12 tool set and top-18 direct device operations", () => {
    expect(ALPHA_LAYER0_CORE_TOOLS).toHaveLength(12);
    const sorted = [...ALPHA_LAYER0_CORE_TOOLS].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
    expect(ALPHA_LAYER0_CORE_TOOLS).toEqual(sorted);
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("PROPOSE_DEVICE_ACTION");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("VIEWS");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("WORKFLOW");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("tool_search");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("run_action");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("get_live_context");
    expect(ALPHA_DIRECT_DEVICE_OPS).toHaveLength(18);
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("screen_press");
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("system_volume");
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("calendar_create_local");
    expect(ALPHA_DEFERRED_PROVIDER_NAMES.length).toBeGreaterThanOrEqual(10);
  });

  it("extracts all 22 verbatim Alpha App Guide sections with accurate on-demand search", () => {
    expect(ALPHA_APP_GUIDE_SECTIONS).toHaveLength(22);
    const blockHits = searchAlphaAppGuide("How do I block a number?", 2);
    expect(blockHits[0]?.title).toBe("Phone");
    expect(blockHits[0]?.content).toContain("cannot block a number yet");

    const darkHits = searchAlphaAppGuide("turn on dark mode theme", 2);
    expect(darkHits[0]?.title).toBe("Settings > General");
    expect(darkHits[0]?.content).toContain("Theme");

    const historyHits = searchAlphaAppGuide("clear browsing history", 2);
    expect(historyHits[0]?.title).toBe("Browser");
    expect(historyHits[0]?.content).toContain("Clear history");

    const homeHits = searchAlphaAppGuide("edit move remove home screen tiles", 2);
    expect(homeHits[0]?.id).toBe("guide.home_tiles");
    expect(homeHits[0]?.content).toContain("long press");

    const gmailHits = searchAlphaAppGuide("connect gmail email google account", 2);
    expect(gmailHits.some((section) => section.id === "guide.connect_accounts")).toBe(true);

    const scanHits = searchAlphaAppGuide("scan document", 2);
    expect(scanHits[0]?.title).toBe("Files");
    expect(scanHits[0]?.content).toContain("Scan document");
  });

  it("registers Path E hybrid settings and configurePlannerProfile during plugin init", () => {
    const settings = new Map<string, string>();
    let capturedProfile: {
      readonly coreTools?: readonly string[];
      readonly directDeviceOps?: readonly string[];
      readonly appGuideSections?: readonly unknown[];
      readonly deferredProviders?: readonly string[];
    } | undefined;
    const fakeRuntime = {
      setSetting: (key: string, value: string) => {
        settings.set(key, value);
      },
    } as unknown as AgentRuntimeLike;
    registerAlphaHybridConfig(fakeRuntime, {
      hostApi: {
        configurePlannerProfile: (_rt, profile) => {
          capturedProfile = profile;
        },
      },
    });
    expect(settings.get("ELIZA_CORE_TOOLS")).toBe(ALPHA_LAYER0_DOMAIN_TOOLS.join(","));
    expect(settings.get("ELIZA_DIRECT_DEVICE_OPS")).toBe(ALPHA_DIRECT_DEVICE_OPS.join(","));
    expect(settings.get("ELIZA_DEFERRED_PROVIDERS")).toBe(ALPHA_DEFERRED_PROVIDER_NAMES.join(","));
    expect(capturedProfile?.coreTools).toEqual(ALPHA_LAYER0_DOMAIN_TOOLS);
    expect(capturedProfile?.directDeviceOps).toEqual(ALPHA_DIRECT_DEVICE_OPS);
    expect(capturedProfile?.appGuideSections).toHaveLength(22);
    expect(capturedProfile?.deferredProviders).toEqual(ALPHA_DEFERRED_PROVIDER_NAMES);
  });

  it("marks safe terminal Clock and Reminders mutations with turnComplete while preserving reads and askFirst gates", async () => {
    const { plugin } = createAlphaAppsPlugin({ timeZone: "America/Los_Angeles" });
    const stubRuntime = { getService: () => null } as unknown as AgentRuntimeLike;
    const ownerMsg = { content: { text: "do it", metadata: { askBeforeActing: true } } } as unknown as Parameters<AgentAction["handler"]>[1];

    const stopwatch = actionOf(plugin, "CLOCK_STOPWATCH");
    const started = await stopwatch.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "start" } });
    expect(started?.success).toBe(true);
    expect(started?.turnComplete).toBe(true);

    const status = await stopwatch.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "status" } });
    expect(status?.success).toBe(true);
    expect(status?.turnComplete).toBeUndefined();

    const timer = actionOf(plugin, "CLOCK_TIMER");
    const timerStarted = await timer.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "start", durationSeconds: 300 } });
    expect(timerStarted?.success).toBe(true);
    expect(timerStarted?.turnComplete).toBe(true);

    const timerList = await timer.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "list" } });
    expect(timerList?.success).toBe(true);
    expect(timerList?.turnComplete).toBeUndefined();

    const timerBlocked = await timer.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "cancel_all" } });
    expect(timerBlocked?.turnComplete).toBeUndefined();

    const alarm = actionOf(plugin, "CLOCK_ALARM");
    const alarmSet = await alarm.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "set", hour: 7, minute: 0 } });
    expect(alarmSet?.success).toBe(true);
    expect(alarmSet?.turnComplete).toBe(true);

    const alarmList = await alarm.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "list" } });
    expect(alarmList?.success).toBe(true);
    expect(alarmList?.turnComplete).toBeUndefined();

    const reminders = actionOf(plugin, "REMINDERS_MANAGE");
    const remCreated = await reminders.handler(stubRuntime, ownerMsg, undefined, { parameters: { op: "create", title: "Buy milk" } });
    expect(remCreated?.success).toBe(true);
    expect(remCreated?.turnComplete).toBe(true);

    const remList = await reminders.handler(stubRuntime, ownerMsg, undefined, { parameters: { op: "list" } });
    expect(remList?.success).toBe(true);
    expect(remList?.turnComplete).toBeUndefined();
  });
});
