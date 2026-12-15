// @vitest-environment happy-dom
// spec/app/account/index.md, "Story: Have the agent running"; spec/app/account/index.md, "Story: Come back after a failure"; spec/app/account/records.md, "Story: Restart after a failure that kept records"; spec/app/account/provider.md, "Story: See where my requests go"; spec/app/settings/index.md, "Story: Find a setting and come back"
import { SettingsGeneralPage } from "@repo/ui";
import { type Context, Effect, Layer, type ManagedRuntime, Stream } from "effect";
import { TestClock } from "effect/testing";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import * as Resident from "../gen/app__account.effect.vibe";
import * as Records from "../gen/app__account__records.effect.vibe";
import * as Session from "../gen/app__account__session.effect.vibe";
import * as Pages from "../gen/app__settings.effect.vibe";
import * as Shell from "../gen/app__shell.effect.vibe";
import * as Layers from "../gen/app__shell__layers.effect.vibe";
import * as UpdatePage from "../gen/app__update__page.effect.vibe";
import { AccountPanel } from "../src/account/AccountPanel.tsx";
import { formatLocalModelName } from "../src/account/ProviderView.tsx";
import { accountRuntime } from "../src/account/index.tsx";
import { accountProfile } from "../src/account/profile.vibe";
import { shownSection } from "../src/account/sections.vibe";
import { LLM_MODE_CHOSEN_KEY, LLM_MODE_KEY, LOCAL_MODEL_KEY } from "../src/platform/index.vibe";
import type { Resident as RootResident } from "../src/runtime/area.tsx";
import { rooted, together, whole } from "../src/runtime/index.vibe";
import { button, closeAll, drawn, press, pressOnTop, underAct } from "./alpha.tsx";
import { type AccountScene, accountPlatform, accountScene } from "./fakes/account.ts";

underAct();

const cleanups: Array<() => Promise<void>> = [];

afterEach(async () => {
  shownSection.set(undefined);
  for (const cleanup of cleanups.splice(0)) await cleanup();
  await closeAll();
});

async function awaitState<I, S>(
  runtime: ManagedRuntime.ManagedRuntime<I, unknown>,
  key: Context.Key<I, { readonly changes: Stream.Stream<S> }>,
  matches: (state: S) => boolean,
) {
  await drawn(() => runtime.runPromise(Effect.flatMap(key, (machine) => Stream.runHead(Stream.filter(machine.changes, matches)))));
}

async function mountAccountPanel(overrides: Partial<AccountScene> = {}) {
  const scene = accountScene(overrides);
  const root = rooted(Layer.provideMerge(
    whole(together(Shell.machine(), Layers.machine(), Pages.machine(), UpdatePage.machine(), accountProfile)),
    accountPlatform(scene),
  ));
  await root.runtime.runPromise(Effect.void);
  const runtime = accountRuntime({
    dispose: root.dispose,
    requiresSignIn: false,
    taking: () => undefined,
    back: () => Promise.resolve(undefined),
    slot: () => null,
    over: (layer) => root.over(layer as never),
    runtime: root.runtime as unknown as ManagedRuntime.ManagedRuntime<RootResident, unknown>,
  });
  const host = document.body.appendChild(document.createElement("div"));
  const reactRoot = createRoot(host);
  await drawn(async () => {
    reactRoot.render(<AccountPanel runtime={runtime} profile={{ tag: "SignInRequired" }} />);
    await root.runtime.runPromise(Effect.void);
  });
  cleanups.push(async () => {
    await drawn(() => reactRoot.unmount());
    host.remove();
    await root.dispose();
  });
  const stepClock = async (ms: number) => {
    scene.now += ms;
    await drawn(() => root.runtime.runPromise(TestClock.adjust(ms)));
  };
  return { scene, runtime, host, stepClock };
}

describe("Account Overview polish", () => {
  it("formats local model labels cleanly and hides the healthy resident card (spec/app/account/provider.md, \"Story: See where my requests go\"; spec/app/account/index.md, \"Story: Have the agent running\"; spec/app/account/session.md, \"Signed in to an account whose plan allows AI, a language model or voice the owner never chose runs on Alpha Cloud, and one the owner chose stays where they put it\")", async () => {
    expect(formatLocalModelName("gemma-4-e2b-it-q4")).toBe("Gemma 4 E2B");
    expect(formatLocalModelName("qwen3.5-4b-q4")).toBe("Qwen 3.5 4B");
    expect(formatLocalModelName("gemma-4-e4b-it-q2xl")).toBe("Gemma 4 E4B");
    expect(formatLocalModelName("bge-small-en-v1.5")).toBe("BGE Small v1.5");
    expect(formatLocalModelName("custom-7b-q4", [{ id: "custom-7b-q4", name: "Custom 7B (Q4_K_M)" }])).toBe("Custom 7B");
    expect(formatLocalModelName("")).toBe("");

    const kept = [[LLM_MODE_KEY, "local"], [LOCAL_MODEL_KEY, "gemma-4-e2b-it-q4"]] as const;
    for (const [key, value] of kept) localStorage.setItem(key, value);
    onTestFinished(() => { for (const [key] of kept) localStorage.removeItem(key); });

    const { runtime, host } = await mountAccountPanel({ signedIn: true });
    await awaitState(runtime, Session.Machine, (s) => s.known && s.account > 0);
    await awaitState(runtime, Resident.Machine, (r) => r.phase === "Up");

    await vi.waitFor(() => {
      expect(host.textContent).toContain("Language model");
      expect(host.textContent).toContain("Gemma 4 E2B");
      expect(host.textContent).toContain("This phone");
    });
    // spec/app/account/session.md, "Signed in to an account whose plan allows AI, a language model or voice the owner never chose runs on Alpha Cloud, and one the owner chose stays where they put it": an On-Device pick an earlier build stored without a marker is kept as the owner's choice.
    expect([localStorage.getItem(LLM_MODE_CHOSEN_KEY), localStorage.getItem(LLM_MODE_KEY)]).toEqual(["true", "local"]);
    expect(host.textContent).not.toContain("gemma-4-e2b-it-q4");
    expect(host.textContent).not.toContain("Resident agent");
    expect(host.textContent).not.toContain("Alpha assistant");

    await press(/^Language model/);
    await vi.waitFor(() => {
      expect(document.querySelector('[data-tab="provider"]')?.getAttribute("aria-selected")).toBe("true");
      expect(host.textContent).toContain("Gemma 4 E2B");
    });
    expect(host.textContent).not.toContain("gemma-4-e2b-it-q4");
  });

  it('offers a fresh read instead of archive after a failed review (spec/app/account/records.md, "Story: Restart after a failure that kept records")', async () => {
    const { scene, runtime } = await mountAccountPanel({
      signedIn: true, agentState: "failed", agentFailure: "storage", retainedRecords: 0,
    });
    await awaitState(runtime, Records.Machine, (r) => r.showing && r.review.status === "Failed");
    await vi.waitFor(() => expect(document.body.textContent).toContain("Couldn’t confirm the recovery"));
    expect(button("Archive and restart")).toBeUndefined();
    await pressOnTop("Close review");
    scene.retainedRecords = 2;
    await vi.waitFor(() => expect(button("Review kept records")).toBeTruthy());
    await press("Review kept records");
    await vi.waitFor(() => expect(document.body.textContent).toContain("2 records kept. Archive and restart."));
    expect(scene.recoveryArchives).toEqual([]);
  });

  it("shows the Alpha assistant card only when recovery or archive action is needed (spec/app/account/index.md, \"Story: Come back after a failure\"; spec/app/account/records.md, \"Story: Restart after a failure that kept records\")", async () => {
    const { scene, runtime, host, stepClock } = await mountAccountPanel({
      signedIn: true,
      agentState: "failed",
      agentFailure: "storage",
      retainedRecords: 2,
      archivedRecords: 2,
    });
    await awaitState(runtime, Resident.Machine, (r) => r.phase === "Review");
    await awaitState(runtime, Records.Machine, (r) => r.showing && r.review.status === "Loaded" && r.kept === 2);

    await vi.waitFor(() => {
      expect(host.textContent).toContain("Alpha assistant");
      expect(document.body.textContent).toContain("Archive kept records?");
    });
    expect(host.textContent).not.toContain("Resident agent");

    await pressOnTop("Close review");
    await vi.waitFor(() => expect(button("Review kept records")).toBeTruthy());
    expect(host.textContent).toContain("Alpha assistant");
    expect(host.textContent).not.toContain("Resident agent");

    await press("Review kept records");
    await vi.waitFor(() => expect(document.body.textContent).toContain("2 records kept. Archive and restart."));
    expect(button("Archive and restart")?.dataset.story)
      .toBe('spec/app/account/records.md, "Story: Restart after a failure that kept records"');
    await pressOnTop("Archive and restart", "archive");
    await awaitState(runtime, Resident.Machine, (r) => r.phase === "Up");
    expect(scene.recoveryReviews).toBe(2);
    expect(scene.recoveryArchives).toEqual(["1.check-2"]);

    await vi.waitFor(() => {
      expect(host.textContent).not.toContain("Alpha assistant");
      expect(host.textContent).not.toContain("Resident agent");
    });

    scene.agentStartFailuresLeft = Resident.maxTries;
    scene.agentState = "failed";
    scene.emitAgentStatus?.({ available: true, epoch: 1, requestBodyLimit: 1_048_576, state: "failed", failure: "runtime" });
    await awaitState(runtime, Resident.Machine, (r) => r.phase === "Down" && r.why === "FoundDead");
    for (let tries = 0; tries < Resident.maxTries; tries += 1) {
      await stepClock(Resident.wait(tries));
      await awaitState(runtime, Resident.Machine, (r) => r.phase === "Down" && r.why === "StartFailed" && r.tries === tries + 1);
    }

    await vi.waitFor(() => {
      expect(host.textContent).toContain("Alpha assistant");
      expect(button("Start agent")).toBeTruthy();
    });
    expect(host.textContent).not.toContain("Resident agent");

    await press("Start agent");
    await awaitState(runtime, Resident.Machine, (r) => r.phase === "Up" && r.tries === 0);
    await vi.waitFor(() => {
      expect(host.textContent).not.toContain("Alpha assistant");
      expect(host.textContent).not.toContain("Resident agent");
    });
  });

  it("renders a SIM icon instead of blank left padding on Carrier & SIM setup in General settings (spec/app/settings/index.md, \"Story: Find a setting and come back\")", async () => {
    const host = document.body.appendChild(document.createElement("div"));
    const reactRoot = createRoot(host);
    cleanups.push(async () => {
      await drawn(() => reactRoot.unmount());
      host.remove();
    });
    await drawn(() => {
      reactRoot.render(
        <SettingsGeneralPage
          wifi={{ word: "reported", value: "Off", status: "off" }}
          bluetooth={{ word: "reported", value: "Off", status: "off" }}
          mobileData={{ word: "reported", value: "Off", status: "off" }}
          onPhone
          showCarrier
          onOpen={() => undefined}
        />,
      );
    });
    const row = Array.from(host.querySelectorAll("button")).find((el) => el.textContent?.includes("Carrier & SIM setup"));
    expect(row).toBeDefined();
    expect(row?.className).not.toContain("pl-13.5");
    expect(row?.querySelectorAll("svg").length).toBeGreaterThanOrEqual(2);
  });
});
