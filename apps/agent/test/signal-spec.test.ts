import fs from "node:fs";
import path from "node:path";
import { defineRoutes } from "@elizaos/agent";
import { describe, expect, it } from "vitest";
import {
  allowedActions,
  launchViews,
  nativeRoutes,
  pageBodyLimits,
  pageQueries,
  pageRoutes,
  signalAccountRoutes,
  signalActions,
  signalBodyLimits,
} from "../gen/agent.ts";
import { accountSettings, entrySource } from "../src/main.vibe";
import { createAlphaAppsPlugin } from "../src/plugins/index.ts";
import { SIGNAL_PROVIDER_NAME } from "../src/plugins/signal/index.ts";

describe("agent Signal spec contract", () => {
  it(`wires Signal actions, provider, routes, body limits, query rules, and host policies into alpha-apps and route gates (spec/agent/index.md, "Signal's resident account contract reserves its four actions and account routes for Alpha's Signal plugin"; spec/agent/index.md, "The page reaches exactly the routes its platform services call, and nothing else"; spec/agent/index.md, "The page names the query values each gated route can receive")`, async () => {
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
    for (const actionName of signalActions) {
      expect(allowedActions).toContain(actionName);
    }
    expect(signalAccountRoutes.every((route) => !route.stream && route.path.startsWith("/api/signal/account/"))).toBe(true);
    const nativePaths = new Set(nativeRoutes.map((route) => route.path));
    expect(signalAccountRoutes.every((route) => !nativePaths.has(route.path))).toBe(true);
    for (const route of signalAccountRoutes) {
      expect(pageRoutes).toContainEqual(route);
    }
    for (const limit of signalBodyLimits) {
      expect(limit.bytes).toBeGreaterThan(0);
      expect(pageBodyLimits).toContainEqual(limit);
    }

    const { plugin, signal } = createAlphaAppsPlugin({ environment: {} });
    try {
      const pluginActionNames = (plugin.actions ?? []).map((action) => action.name);
      for (const actionName of signalActions) {
        expect(pluginActionNames).toContain(actionName);
      }
      expect((plugin.providers ?? []).some((provider) => provider.name === SIGNAL_PROVIDER_NAME)).toBe(true);
      const pluginRouteKeys = new Set((plugin.routes ?? []).map((route) => `${route.method} ${route.path}`));
      const wire = { Get: "GET", Post: "POST", Put: "PUT", Patch: "PATCH", Delete: "DELETE" } as const;
      for (const route of signalAccountRoutes) {
        expect(pluginRouteKeys.has(`${wire[route.method]} ${route.path}`)).toBe(true);
      }
      const statusRoute = (plugin.routes ?? []).find((route) => route.method === "GET" && route.path === "/api/signal/account/status");
      if (statusRoute === undefined) throw new Error("Missing /api/signal/account/status route on alpha-apps");
      const statusReply = await statusRoute.handler({
        parameters: new Map(),
        query: new Map(),
        headers: new Map(),
        body: undefined,
        signal: new AbortController().signal,
      }) as { readonly status: number };
      expect(statusReply.status).toBe(200);
    } finally {
      await signal.dispose();
    }

    const hostDir = path.resolve(import.meta.dirname, "../host");
    for (const file of ["policy.json", "policy.macos.json"]) {
      const parsed = JSON.parse(fs.readFileSync(path.join(hostDir, file), "utf8")) as {
        readonly actions: { readonly allowed: readonly string[] };
      };
      for (const actionName of signalActions) {
        expect(parsed.actions.allowed).toContain(actionName);
      }
    }

    const rawRoutes = fs.readFileSync(path.join(hostDir, "routes.jsonl"), "utf8")
      .split("\n")
      .filter((line) => line.trim() !== "")
      .map((line) => JSON.parse(line) as { method: "GET" | "POST" | "PUT" | "PATCH" | "DELETE"; path: string; maxBodyBytes?: number; query?: Array<{ key: string; accepts: { kind: "any" } | { kind: "pattern"; pattern: string } | { kind: "pinned"; value: string } }> });
    const gate = defineRoutes(rawRoutes);
    const admittedTargets = [
      { method: "GET" as const, target: "/api/signal/account/status" },
      { method: "POST" as const, target: "/api/signal/account/sign-in/qr" },
      { method: "POST" as const, target: "/api/signal/account/sign-out" },
      { method: "GET" as const, target: "/api/signal/account/chats?query=Alex&unreadOnly=true&limit=50" },
      { method: "GET" as const, target: "/api/signal/account/history?chat=%2B15551234567&before=1795478400000&limit=50" },
      { method: "GET" as const, target: "/api/signal/account/search?query=dinner&chat=%2B15551234567&limit=25" },
      { method: "GET" as const, target: "/api/signal/account/media?id=att_1" },
      { method: "POST" as const, target: "/api/signal/account/send" },
      { method: "POST" as const, target: "/api/signal/account/send-media" },
      { method: "POST" as const, target: "/api/signal/account/front" },
      { method: "GET" as const, target: "/api/signal/account/proposals" },
      { method: "POST" as const, target: "/api/signal/account/proposals/approve" },
      { method: "POST" as const, target: "/api/signal/account/proposals/decline" },
    ];
    for (const check of admittedTargets) {
      expect(gate.admit({ method: check.method, target: check.target, streamed: false, body: undefined }).tag, check.target).toBe("Admitted");
    }
    expect(gate.admit({ method: "GET", target: "/api/signal/account/chats?unreadOnly=maybe", streamed: false, body: undefined }).tag).not.toBe("Admitted");
    expect(gate.admit({ method: "GET", target: "/api/signal/account/history?before=abc", streamed: false, body: undefined }).tag).not.toBe("Admitted");
    expect(gate.admit({ method: "GET", target: "/api/signal/account/search?limit=0", streamed: false, body: undefined }).tag).not.toBe("Admitted");
    expect(gate.admit({ method: "GET", target: "/api/signal/account/media?id=../escape", streamed: false, body: undefined }).tag).not.toBe("Admitted");
    expect(pageQueries.filter((q) => q.path.startsWith("/api/signal/account/")).length).toBe(10);
  });
});
