// @vitest-environment happy-dom
import { expect, it } from "vitest";
import { only, openOver } from "./alpha.tsx";
import { askProductivity, elizaOwner, onScreen } from "./eliza/conversation.ts";
import { elizaWorld } from "./eliza/world.vibe";

const owner = elizaOwner("settings");

it.each([
  { prompt: "Go to my account settings", view: "account", tab: "Overview" },
  { prompt: "Go to my billing settings", view: "billing", tab: "Billing" },
  { prompt: "Go to my AI settings", view: "ai", tab: "AI" },
  { prompt: "Go to my google settings", view: "google", tab: "Google" },
])('Open the $tab account tab through Ask Alpha (spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about"; spec/agent/index.md, "The launch names Home and every Alpha app but Notes and Browser as a view the agent may show, by the id the phone opens it by")', async ({ prompt, view, tab }) => {
  const mine = owner();
  const { alpha } = await openOver(elizaWorld(mine), only("home", "assistant", "notice", "view:Settings", "settings/account"));
  await askProductivity(alpha, mine)(prompt, `Opening ${tab}.`, { name: "VIEWS", input: { view } });
  await onScreen(() => expect(document.querySelector('[role="tab"][aria-selected="true"]')?.textContent).toBe(tab));
}, 120_000);
