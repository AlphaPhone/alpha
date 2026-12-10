import fs from "node:fs";
import path from "node:path";
import { decodeLaunchDocument, defineRoutes } from "@elizaos/agent";
import { Effect } from "effect";
import { describe, expect, it } from "vitest";
import {
  launchViews,
  nativeRoutes,
  pageBodyLimits,
  pageRoutes,
  routeListAdmitted,
  viewsAdmitted,
} from "../gen/agent.ts";

describe("agent maps navigation relay route and assistant launch view contract", () => {
  it(`admits POST /api/client-devices/maps-navigation with an 8192 byte body limit and declares the Assistant launch view (spec/agent/index.md, "The page reaches exactly the routes its platform services call, and nothing else"; spec/agent/index.md, "The launch names Home and every Alpha app but Notes and Browser as a view the agent may show, by the id the phone opens it by")`, () => {
    const rawLines = fs
      .readFileSync(path.join(import.meta.dirname, "../host/routes.jsonl"), "utf8")
      .split("\n")
      .filter((line) => line.trim() !== "");
    const spelled = { GET: "Get", POST: "Post", PUT: "Put", PATCH: "Patch", DELETE: "Delete" } as const;
    const routes = rawLines.map(
      (line) =>
        JSON.parse(line) as {
          method: keyof typeof spelled;
          path: string;
          stream?: boolean;
          maxBodyBytes?: number;
        },
    );

    const mapsRoute = routes.find((route) => route.path === "/api/client-devices/maps-navigation");
    expect(mapsRoute).toEqual({
      method: "POST",
      path: "/api/client-devices/maps-navigation",
      maxBodyBytes: 8192,
    });
    expect(pageRoutes).toContainEqual({
      method: "Post",
      path: "/api/client-devices/maps-navigation",
      stream: false,
    });
    expect(pageBodyLimits).toContainEqual({
      path: "/api/client-devices/maps-navigation",
      bytes: 8192,
    });
    expect(nativeRoutes.some((route) => route.path === "/api/client-devices/maps-navigation")).toBe(false);
    expect(
      routeListAdmitted(
        routes.map((route) => ({
          method: spelled[route.method],
          path: route.path,
          stream: route.stream === true,
        })),
      ),
    ).toBe(true);

    const gate = defineRoutes(routes);
    const encoder = new TextEncoder();
    const emptyBody = encoder.encode(JSON.stringify({ padding: "" })).length;
    const bodyOfSize = (bytes: number) =>
      encoder.encode(JSON.stringify({ padding: "x".repeat(bytes - emptyBody) }));
    expect(
      gate.admit({
        method: "POST",
        target: "/api/client-devices/maps-navigation",
        streamed: false,
        body: bodyOfSize(8192),
      }).tag,
    ).toBe("Admitted");
    expect(
      gate.admit({
        method: "POST",
        target: "/api/client-devices/maps-navigation",
        streamed: false,
        body: bodyOfSize(8193),
      }).tag,
    ).toBe("TooLarge");
    expect(
      gate.admit({
        method: "GET",
        target: "/api/client-devices/maps-navigation",
        streamed: false,
        body: undefined,
      }).tag,
    ).not.toBe("Admitted");

    expect(launchViews.length).toBeLessThanOrEqual(48);
    expect(launchViews.every((view) => view.aliases.length <= 4)).toBe(true);
    expect(launchViews).toContainEqual({
      id: "assistant",
      label: "Assistant",
      path: "/assistant",
      aliases: ["ask alpha"],
    });
    expect(launchViews).toContainEqual({
      id: "chats",
      label: "Ask Alpha chats",
      path: "/settings/chats",
      aliases: ["previous chats", "chat history", "past chats"],
    });
    expect(viewsAdmitted(launchViews)).toBe(true);

    const launchDoc = JSON.stringify({
      schema: 1,
      character: { name: "Alpha", system: "You are Alpha." },
      policy: { actions: { allowed: ["VIEWS"] }, plugins: { load: [] } },
      model: { backend: "none" },
      embeddings: "none",
      callerRole: "owner",
      views: launchViews.map(({ id, label, path: viewPath, aliases }) =>
        aliases.length === 0 ? { id, label, path: viewPath } : { id, label, path: viewPath, aliases: [...aliases] },
      ),
    });
    const decoded = Effect.runSync(decodeLaunchDocument(launchDoc));
    expect(decoded.views?.some((view) => view.id === "assistant" && view.aliases?.includes("ask alpha"))).toBe(true);
  });
});
