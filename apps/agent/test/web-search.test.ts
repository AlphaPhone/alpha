import { readFileSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import {
  allowedActions,
  bundledPlugins,
  corePlugins,
  hostedPlugins,
  loadList,
  packedPlugins,
  productPluginName,
} from "../gen/agent.ts";
import { entrySource } from "../src/main.vibe";
import {
  ALPHA_LAYER0_CORE_TOOLS,
  ALPHA_LAYER0_DOMAIN_TOOLS,
  selectAlphaCoreTools,
} from "../src/plugins/index.ts";
import type { AgentRuntimeLike } from "../src/plugins/types.ts";

const WEB_SEARCH_PLUGIN = "@elizaos/plugin-web-search";
const WEB_SEARCH_ACTION = "WEB_SEARCH";

interface HostPolicyDocument {
  readonly actions: {
    readonly allowed: readonly string[];
    readonly refused: Readonly<Record<string, string>>;
  };
  readonly plugins: {
    readonly load: readonly string[];
    readonly product?: string;
  };
}

describe("resident agent @elizaos/plugin-web-search integration", () => {
  it(`registers @elizaos/plugin-web-search and WEB_SEARCH in spec, host policies, and Layer-0 tools (spec/agent/index.md, "Story: Run Alpha's agent on the phone")`, () => {
    expect(corePlugins).toContain(WEB_SEARCH_PLUGIN);
    expect(packedPlugins).toContain(WEB_SEARCH_PLUGIN);
    expect(bundledPlugins).toContain(WEB_SEARCH_PLUGIN);
    expect(hostedPlugins).not.toContain(WEB_SEARCH_PLUGIN);
    expect(loadList).toContain(WEB_SEARCH_PLUGIN);
    expect(allowedActions).toContain(WEB_SEARCH_ACTION);

    const basePolicy = JSON.parse(
      readFileSync(path.resolve(import.meta.dirname, "../host/policy.json"), "utf8"),
    ) as HostPolicyDocument;
    const macPolicy = JSON.parse(
      readFileSync(path.resolve(import.meta.dirname, "../host/policy.macos.json"), "utf8"),
    ) as HostPolicyDocument;

    for (const policy of [basePolicy, macPolicy]) {
      expect(policy.plugins.load).toContain(WEB_SEARCH_PLUGIN);
      expect(new Set(policy.plugins.load).size).toBe(policy.plugins.load.length);
      expect(policy.actions.allowed).toContain(WEB_SEARCH_ACTION);
      expect(new Set(policy.actions.allowed).size).toBe(policy.actions.allowed.length);
      expect(Object.keys(policy.actions.refused)).not.toContain(WEB_SEARCH_ACTION);
    }

    expect(basePolicy.plugins.load).toEqual(loadList);
    expect(
      macPolicy.actions.allowed.filter((action) => basePolicy.actions.allowed.includes(action)),
    ).toEqual(basePolicy.actions.allowed);

    expect(ALPHA_LAYER0_DOMAIN_TOOLS).toContain(WEB_SEARCH_ACTION);
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain(WEB_SEARCH_ACTION);
    const phoneTools = selectAlphaCoreTools({
      actions: [{ name: "CLOCK_ALARM" }, { name: WEB_SEARCH_ACTION }],
    } as unknown as AgentRuntimeLike);
    expect(phoneTools).toContain(WEB_SEARCH_ACTION);
    expect(phoneTools).toEqual([...phoneTools].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0)));
  });

  it(`loads @elizaos/plugin-web-search via webSearchEdgePlugin while preserving package name identity (spec/agent/index.md, "Story: Build the pack only from the pinned eliza")`, () => {
    const source = entrySource(
      bundledPlugins,
      [],
      { name: productPluginName, module: "alphaAppsModuleWith" },
    );
    const index = bundledPlugins.indexOf(WEB_SEARCH_PLUGIN);
    expect(index).toBeGreaterThanOrEqual(0);
    expect(source).toContain(`import * as plugin${index} from "${WEB_SEARCH_PLUGIN}"`);
    expect(source).toContain(
      `{ packageName: "${WEB_SEARCH_PLUGIN}", plugin: { ...plugin${index}.webSearchEdgePlugin, name: "${WEB_SEARCH_PLUGIN}" } }`,
    );
    expect(source).not.toContain(`plugin${index}.default ?? plugin${index}.plugin`);
  });
});
