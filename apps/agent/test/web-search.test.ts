import type { Action, Plugin } from "@elizaos/core";
import * as webSearchModule from "@elizaos/plugin-web-search";
import { afterEach, describe, expect, it, vi } from "vitest";
import { bundledPlugins, productPluginName } from "../gen/agent.ts";
import { entrySource } from "../src/main.vibe";
import { startParallelSearch, type FakeParallelSearch, type ParallelSearchHit } from "./fakes/parallel-search.ts";

const WEB_SEARCH_PLUGIN = "@elizaos/plugin-web-search";

/** The plugin the pack's entry bundles for `@elizaos/plugin-web-search`, read off the export the generated entry names. */
function bundledWebSearchAction(): Action {
  const index = bundledPlugins.indexOf(WEB_SEARCH_PLUGIN);
  const source = entrySource(bundledPlugins, [], { name: productPluginName, module: "alphaAppsModuleWith" });
  const named = new RegExp(`packageName: "${RegExp.escape(WEB_SEARCH_PLUGIN)}", plugin: \\{ \\.\\.\\.plugin${index}\\.(\\w+), name: "${RegExp.escape(WEB_SEARCH_PLUGIN)}" \\}`).exec(source);
  expect(named, "the entry spreads one named export of the web search module").not.toBeNull();
  const exported = (webSearchModule as Record<string, unknown>)[named?.[1] ?? ""] as Plugin | undefined;
  const action = exported?.actions?.find((candidate) => candidate.name === "WEB_SEARCH");
  if (action === undefined) throw new Error(`${WEB_SEARCH_PLUGIN} export ${named?.[1]} registers no WEB_SEARCH action`);
  return action;
}

const index: readonly ParallelSearchHit[] = Array.from({ length: 12 }, (_, n) => ({
  url: `https://news.example.org/tide-${n + 1}`,
  title: `Tide tables for the harbour, part ${n + 1}`,
  publish_date: "2026-12-08",
  excerpts: [`High tide at the harbour falls at ${6 + (n % 6)}:15. ${"Long harbour notes. ".repeat(40)}`],
}));

describe(`the resident agent searches the public web through @elizaos/plugin-web-search (spec/agent/index.md, "Story: Run Alpha's agent on the phone"; spec/agent/index.md, "Story: Build the pack only from the pinned eliza")`, () => {
  let fake: FakeParallelSearch | undefined;

  afterEach(async () => {
    vi.unstubAllGlobals();
    await fake?.stop();
    fake = undefined;
  });

  it("answers with bounded public citations and fails closed on outages, malformed bodies and unsafe URLs", async () => {
    const action = bundledWebSearchAction();
    fake = await startParallelSearch(index);
    vi.stubGlobal("fetch", fake.fetch);
    const search = (query: string) =>
      action.handler({} as never, {} as never, undefined, { parameters: { query } });

    const found = await search("harbour tide tables");
    expect(fake.calls[0]).toEqual({ tool: "web_search", arguments: { objective: "harbour tide tables", search_queries: ["harbour tide tables"] } });
    expect(found).toMatchObject({ success: true, data: { actionName: "WEB_SEARCH", provider: "parallel", query: "harbour tide tables" } });
    const cited = found?.promptData as { count: number; totalUrls: number; truncated: boolean; results: { url: string; title?: string; snippet: string }[] };
    expect({ count: cited.count, totalUrls: cited.totalUrls, truncated: cited.truncated }).toEqual({ count: 8, totalUrls: 12, truncated: true });
    for (const result of cited.results) {
      expect(index.map((hit) => hit.url)).toContain(result.url);
      expect(result.snippet.length).toBeLessThanOrEqual(320);
    }

    const unsafeUrls = ["http://127.0.0.1:8080/admin", "https://owner:secret@news.example.org/private", "http://169.254.169.254/latest/meta-data"];
    fake.faults.push({ kind: "unsafe", urls: unsafeUrls });
    const screened = await search("harbour tide tables");
    const screenedData = screened?.data as { sourceUrls: string[]; sources: { url: string }[] };
    const screenedUrls = [...screenedData.sourceUrls, ...screenedData.sources.map((source) => source.url), ...(screened?.promptData as typeof cited).results.map((result) => result.url)];
    expect(screenedUrls.length).toBeGreaterThan(0);
    expect(screenedUrls.filter((url) => !index.some((hit) => hit.url === url))).toEqual([]);

    const outages = [
      { fault: { kind: "status", status: 503 }, data: { reason: "http_error", status: 503 } },
      { fault: { kind: "status", status: 429, retryAfter: "2" }, data: { reason: "rate_limited", status: 429, retryAfterMs: 2000 } },
      { fault: { kind: "body", body: "data: {not json\n\n" }, data: { reason: "malformed_response" } },
      { fault: { kind: "drop" }, data: { reason: "network" } },
    ] as const;
    for (const { fault, data } of outages) {
      fake.faults.push(fault);
      expect(await search("harbour tide tables")).toMatchObject({
        success: false,
        text: "Web search is temporarily unavailable.",
        data: { actionName: "WEB_SEARCH", unavailable: true, provider: "parallel", ...data },
      });
    }

    expect(await search("zzz qqq")).toMatchObject({ success: true, text: "No results.", data: { resultCount: 0, sourceUrls: [] } });
    expect(fake.calls).toHaveLength(7);
  });
});
