// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import fs from "node:fs";
import path from "node:path";
import { defineRoutes } from "@elizaos/agent";
import {
  createSignalServiceHttpApi,
  signalAccountModuleWith,
  signalAccountProviderName,
  signalInboundTriageEvaluatorName,
  signalThreadContextProviderName,
} from "@elizaos/plugin-signal";
import { Effect } from "effect";
import { describe, expect, it } from "vitest";
import { groupRendererRoutes } from "../src/main.vibe";
import { flattenListed } from "./phone.ts";
import {
  allowedActions,
  bundledPlugins,
  corePlugins,
  hostedPlugins,
  launchViews,
  loadList,
  nativeRoutes,
  packedPlugins,
  pageBodyLimits,
  pageQueries,
  pageRoutes,
  signalAccountRoutes,
  signalActions,
  signalBodyLimits,
} from "../gen/agent.ts";
import { accountSettings, entrySource } from "../src/main.vibe";

describe("agent Signal spec contract", () => {
  it(`wires hosted @elizaos/plugin-signal actions, providers, evaluator, routes, body limits, query rules, and host policies (spec/agent/index.md, "Signal's resident account contract reserves its actions and account routes for Alpha's Signal plugin"; spec/agent/index.md, "The page reaches exactly the routes its platform services call, and nothing else"; spec/agent/index.md, "The page names the query values each gated route can receive")`, async () => {
    const held = accountSettings("https://api.alphaphone.dev");
    const hosted = [{ name: "@elizaos/plugin-signal", module: "signalAccountModule" }];
    const entry = entrySource([], hosted, { name: "alpha-apps", module: "alphaAppsModuleWith" }, held);
    expect(entry).toContain("@elizaos/plugin-signal");
    expect(entry).toContain("signalAccountModule");
    expect(entry).toContain("SIGNAL_SERVICE_URL");
    expect(entry).toContain("ALPHA_SIGNAL_BRIDGE_URL");
    expect(entry).toContain("ALPHA_SIGNAL_BRIDGE_TOKEN");
    expect(entry).toContain("SIGNAL_STORE_KEY");
    expect(held["@elizaos/plugin-signal"]?.filter((s) => s.setting === "SIGNAL_SERVICE_URL")).toHaveLength(1);
    expect(entry).not.toContain("withAlphaSignalAndroidBridge");

    expect(corePlugins).toContain("@elizaos/plugin-signal");
    expect(hostedPlugins).toContain("@elizaos/plugin-signal");
    expect(packedPlugins).toContain("@elizaos/plugin-signal");
    expect(loadList).toContain("@elizaos/plugin-signal");
    expect(bundledPlugins).not.toContain("@elizaos/plugin-signal");
    expect(launchViews.some((view) => view.id === "signal" && view.path === "/signal")).toBe(true);
    expect(launchViews.length).toBeLessThanOrEqual(48);

    expect(signalActions).toEqual([
      "SIGNAL_STATUS",
      "SIGNAL_LIST_CHATS",
      "SIGNAL_READ_MESSAGES",
      "SIGNAL_SEARCH_MESSAGES",
      "SIGNAL_SUMMARIZE_THREAD",
      "SIGNAL_LIST_DEVICES",
      "SIGNAL_GET_SAFETY_NUMBER",
      "SIGNAL_SEND_MESSAGE",
      "SIGNAL_REPLY_MESSAGE",
      "SIGNAL_FORWARD_MESSAGE",
      "SIGNAL_REACT_MESSAGE",
      "SIGNAL_EDIT_MESSAGE",
      "SIGNAL_DELETE_MESSAGE",
      "SIGNAL_MANAGE_CHAT",
      "SIGNAL_MANAGE_GROUP",
      "SIGNAL_VERIFY_SAFETY_NUMBER",
      "SIGNAL_MANAGE_DEVICES",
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

    const fakeRuntime = {
      agentId: "agent-signal-spec",
      getSetting: () => undefined,
      getSecret: () => undefined,
      getService: () => undefined,
      contexts: { tryRegister: () => undefined },
    };
    const moduleBuilt = await Effect.runPromise(
      signalAccountModuleWith({
        api: createSignalServiceHttpApi("http://127.0.0.1:9"),
        stateDirectory: path.join(path.resolve(import.meta.dirname, ".."), ".cache/signal-spec-test"),
      })({
        runtime: fakeRuntime as never,
        stateDirectory: path.join(path.resolve(import.meta.dirname, ".."), ".cache/signal-spec-test"),
        timeZone: "UTC",
        launch: { environment: {} } as never,
      } as never),
    );
    const plugin = moduleBuilt.plugin;
    const pluginActionNames = (plugin.actions ?? []).map((action) => action.name);
    for (const actionName of signalActions) {
      expect(pluginActionNames).toContain(actionName);
    }
    expect(pluginActionNames).toHaveLength(17);
    expect((plugin.providers ?? []).map((p) => p.name)).toContain(signalAccountProviderName);
    expect((plugin.providers ?? []).map((p) => p.name)).toContain(signalThreadContextProviderName);
    expect((plugin.evaluators ?? []).map((e) => e.name)).toContain(signalInboundTriageEvaluatorName);

    const pluginRouteKeys = new Set((plugin.routes ?? []).map((route) => `${route.method} ${route.path}`));
    const wire = { Get: "GET", Post: "POST", Put: "PUT", Patch: "PATCH", Delete: "DELETE" } as const;
    expect(pluginRouteKeys.size).toBe(signalAccountRoutes.length);
    for (const route of signalAccountRoutes) {
      expect(pluginRouteKeys.has(`${wire[route.method]} ${route.path}`), `${wire[route.method]} ${route.path}`).toBe(true);
    }
    const statusRoute = (plugin.routes ?? []).find((route) => route.method === "GET" && route.path === "/api/signal/account/status");
    if (statusRoute === undefined) throw new Error("Missing /api/signal/account/status route");
    const statusReply = await statusRoute.handler({
      parameters: new Map(),
      query: new Map(),
      headers: new Map(),
      body: undefined,
      signal: new AbortController().signal,
    }) as { readonly status: number };
    expect(statusReply.status).toBe(200);

    const hostDir = path.resolve(import.meta.dirname, "../host");
    for (const file of ["policy.json", "policy.macos.json"]) {
      const parsed = JSON.parse(fs.readFileSync(path.join(hostDir, file), "utf8")) as {
        readonly actions: { readonly allowed: readonly string[] };
        readonly plugins: { readonly load: readonly string[] };
      };
      expect(parsed.plugins.load).toContain("@elizaos/plugin-signal");
      for (const actionName of signalActions) {
        expect(parsed.actions.allowed).toContain(actionName);
      }
    }

    const rawRoutes = fs.readFileSync(path.join(hostDir, "routes.jsonl"), "utf8")
      .split("\n")
      .filter((line) => line.trim() !== "")
      .map((line) => JSON.parse(line) as { method: "GET" | "POST" | "PUT" | "PATCH" | "DELETE"; path: string; maxBodyBytes?: number; query?: { key: string; accepts: { kind: "any" } | { kind: "pattern"; pattern: string } | { kind: "pinned"; value: string } }[] });
    const gate = defineRoutes(groupRendererRoutes(rawRoutes));
    const admittedTargets = [
      { method: "GET" as const, target: "/api/signal/account/status" },
      { method: "POST" as const, target: "/api/signal/account/register/start" },
      { method: "POST" as const, target: "/api/signal/account/register/captcha" },
      { method: "POST" as const, target: "/api/signal/account/register/resend" },
      { method: "POST" as const, target: "/api/signal/account/register/verify" },
      { method: "POST" as const, target: "/api/signal/account/register/profile-pin" },
      { method: "POST" as const, target: "/api/signal/account/onboarding/cancel" },
      { method: "POST" as const, target: "/api/signal/account/sign-in/qr" },
      { method: "POST" as const, target: "/api/signal/account/link/start" },
      { method: "POST" as const, target: "/api/signal/account/link/confirm" },
      { method: "POST" as const, target: "/api/signal/account/migrate/start" },
      { method: "POST" as const, target: "/api/signal/account/migrate/verify" },
      { method: "POST" as const, target: "/api/signal/account/sign-out" },
      { method: "PATCH" as const, target: "/api/signal/account/profile" },
      { method: "GET" as const, target: "/api/signal/account/privacy" },
      { method: "PATCH" as const, target: "/api/signal/account/privacy" },
      { method: "POST" as const, target: "/api/signal/account/pin" },
      { method: "GET" as const, target: "/api/signal/account/devices" },
      { method: "POST" as const, target: "/api/signal/account/devices/link-companion" },
      { method: "POST" as const, target: "/api/signal/account/devices/link-companion/confirm" },
      { method: "POST" as const, target: "/api/signal/account/devices/link-companion/dismiss" },
      { method: "POST" as const, target: "/api/signal/account/devices/unlink" },
      { method: "POST" as const, target: "/api/signal/account/devices/unlink/confirm" },
      { method: "POST" as const, target: "/api/signal/account/devices/unlink/dismiss" },
      { method: "GET" as const, target: "/api/signal/account/chats?filter=all&query=Alex&cursor=c1&limit=50" },
      { method: "POST" as const, target: "/api/signal/account/chats/new" },
      { method: "POST" as const, target: "/api/signal/account/chats/aci:alice/pin" },
      { method: "POST" as const, target: "/api/signal/account/chats/aci:alice/mute" },
      { method: "POST" as const, target: "/api/signal/account/chats/aci:alice/archive" },
      { method: "POST" as const, target: "/api/signal/account/chats/group:team_1/archive" },
      { method: "POST" as const, target: "/api/signal/account/chats/note:self/archive" },
      { method: "POST" as const, target: "/api/signal/account/chats/+14155550199/archive" },
      { method: "POST" as const, target: "/api/signal/account/chats/aci:alice/block" },
      { method: "POST" as const, target: "/api/signal/account/chats/aci:alice/clear" },
      { method: "DELETE" as const, target: "/api/signal/account/chats/aci:alice" },
      { method: "POST" as const, target: "/api/signal/account/chats/aci:alice/pin-message" },
      { method: "POST" as const, target: "/api/signal/account/chats/aci:alice/request" },
      { method: "POST" as const, target: "/api/signal/account/chats/aci:alice/disappearing" },
      { method: "GET" as const, target: "/api/signal/account/history?chat=aci%3Aalice&cursor=120&limit=50" },
      { method: "GET" as const, target: "/api/signal/account/search?query=dinner&chat=aci%3Aalice&cursor=120&limit=25" },
      { method: "POST" as const, target: "/api/signal/account/send" },
      { method: "POST" as const, target: "/api/signal/account/reply" },
      { method: "POST" as const, target: "/api/signal/account/forward" },
      { method: "POST" as const, target: "/api/signal/account/react" },
      { method: "POST" as const, target: "/api/signal/account/edit" },
      { method: "POST" as const, target: "/api/signal/account/delete" },
      { method: "POST" as const, target: "/api/signal/account/read" },
      { method: "POST" as const, target: "/api/signal/account/typing" },
      { method: "POST" as const, target: "/api/signal/account/attachments" },
      { method: "GET" as const, target: "/api/signal/account/attachments/att1" },
      { method: "POST" as const, target: "/api/signal/account/groups" },
      { method: "POST" as const, target: "/api/signal/account/groups/join" },
      { method: "PATCH" as const, target: "/api/signal/account/groups/group:g1" },
      { method: "POST" as const, target: "/api/signal/account/groups/group:g1/members" },
      { method: "DELETE" as const, target: "/api/signal/account/groups/group:g1/members/aci:u1" },
      { method: "POST" as const, target: "/api/signal/account/groups/group:g1/leave" },
      { method: "POST" as const, target: "/api/signal/account/groups/group:g1/invite-link" },
      { method: "GET" as const, target: "/api/signal/account/safety-number/aci:alice" },
      { method: "POST" as const, target: "/api/signal/account/safety-number/aci:alice/verify" },
      { method: "GET" as const, target: "/api/signal/account/policy" },
      { method: "PATCH" as const, target: "/api/signal/account/policy" },
      { method: "POST" as const, target: "/api/signal/account/front" },
      { method: "GET" as const, target: "/api/signal/account/proposals" },
      { method: "POST" as const, target: "/api/signal/account/proposals/approve" },
      { method: "POST" as const, target: "/api/signal/account/proposals/decline" },
      { method: "POST" as const, target: "/api/signal/account/proposals/undo" },
    ];
    for (const check of admittedTargets) {
      expect(gate.admit({ method: check.method, target: check.target, streamed: false, body: undefined }).tag, check.target).toBe("Admitted");
    }
    for (const target of [
      "/api/signal/account/chats?limit=1000",
      "/api/signal/account/chats/aci%3Aalice/archive",
      "/api/conversations/aci:alice/messages",
      "/api/signal/account/history?chat=aci%3Aalice&limit=0",
      "/api/signal/account/search?query=dinner&cursor=%3Cscript%3E",
      "/api/signal/account/send-media",
      "/api/signal/account/media?id=att1",
    ]) {
      expect(gate.admit({ method: target.includes("send-media") || target.includes("archive") ? "POST" : "GET", target, streamed: false, body: undefined }).tag, target).not.toBe("Admitted");
    }
    expect(pageQueries.filter((q) => q.path.startsWith("/api/signal/account/")).length).toBe(11);

    const grouped = groupRendererRoutes(rawRoutes);
    const flattened = flattenListed(grouped);
    expect(flattened.length).toBe(rawRoutes.length);
    expect(flattened.some((entry) => entry.method === "PATCH" && entry.path === "/api/signal/account/profile")).toBe(true);
    expect(flattened.some((entry) => entry.path === "/api/conversations")).toBe(true);
    expect(flattenListed(rawRoutes).length).toBe(rawRoutes.length);
  });
});
