import { describe, expect, it } from "vitest";
import { launchViews, nativeRoutes, signalAccountRoutes, signalActions, signalBodyLimits } from "../gen/agent.ts";
import { accountSettings, entrySource } from "../src/main.vibe";

describe("agent Signal spec contract", () => {
  it(`reserves Signal launch view, non-streaming account routes, body limits, and four actions while preserving agent entry wiring (spec/agent/index.md, "Signal's resident account contract reserves its four actions and account routes for Alpha's Signal plugin")`, () => {
    const held = accountSettings("https://api.alphaphone.dev");
    const entry = entrySource([], [], { name: "alpha-apps", module: "alphaAppsModuleWith" }, held);
    expect(entry).toContain("alphaAppsModuleWith");
    expect(launchViews.some((view) => view.id === "signal" && view.path === "/signal")).toBe(true);
    expect(launchViews.length).toBeLessThanOrEqual(48);
    expect(signalActions).toEqual([
      "SIGNAL_LIST_CHATS",
      "SIGNAL_READ_MESSAGES",
      "SIGNAL_SEARCH_MESSAGES",
      "SIGNAL_SEND_MESSAGE",
    ]);
    expect(signalAccountRoutes.every((route) => !route.stream && route.path.startsWith("/api/signal/account/"))).toBe(true);
    const nativePaths = new Set(nativeRoutes.map((route) => route.path));
    expect(signalAccountRoutes.every((route) => !nativePaths.has(route.path))).toBe(true);
    expect(signalBodyLimits.every((entryRow) => entryRow.bytes > 0 && entryRow.path.startsWith("/api/signal/account/"))).toBe(true);
  });
});
