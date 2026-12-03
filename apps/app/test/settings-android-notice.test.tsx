// @vitest-environment happy-dom
// spec/app/settings/android.md, "Story: Change what only Android can change"
import { afterEach, describe, expect, it, vi } from "vitest";
import * as Android from "../gen/app__settings__android.effect.vibe";
import * as Pages from "../gen/app__settings.effect.vibe";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import home from "../src/home/index.tsx";
import settings from "../src/settings/index.tsx";
import { button, closeAll, drawn, hardware, only, open as openAlpha, press, underAct, until } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(closeAll);

function activeSettingsPage(): HTMLElement | undefined {
  return [...document.querySelectorAll<HTMLElement>("[data-settings-page]")].find((el) => !el.closest("[inert]"));
}

async function openPhoneGeneral() {
  const running = await openAlpha({ ...scene(), phone: true }, only("home", "view:Settings", "settings/phone", "settings/notification-collection"));
  await until(running.alpha, home.runtime(running.alpha), Home, (state) => state.tiles.load.status === "Loaded");
  await vi.waitFor(() => expect(button("Settings")).toBeDefined(), { timeout: 15_000 });
  await press("Settings");
  await until(running.alpha, running.alpha.runtime, Shell, (state) => state.trail.at(-1) === "Settings");
  const machines = settings.runtime(running.alpha);
  await press("General");
  await until(running.alpha, machines, Pages.Machine, (state) => state.page === "General");
  return { alpha: running.alpha, machines };
}

async function tapSettingsRow(label: string) {
  await drawn(() => {
    const row = [...document.querySelectorAll<HTMLElement>("button")].find(
      (candidate) => !candidate.closest("[inert]") && candidate.querySelector("span:not([aria-hidden]) > span")?.textContent === label,
    );
    if (!row) throw new Error(`missing row ${label}`);
    row.click();
    return Promise.resolve();
  });
}

async function triggerNearbyMobileNotice(
  alpha: Awaited<ReturnType<typeof openPhoneGeneral>>["alpha"],
  machines: Awaited<ReturnType<typeof openPhoneGeneral>>["machines"],
) {
  await tapSettingsRow("Mobile data");
  await until(alpha, machines, Android.Machine, (state) => state.told === "SaidNearby");
  await vi.waitFor(() => expect(activeSettingsPage()?.textContent).toContain("Android opened a nearby page"));
}

describe("Settings Android notice navigation scope", () => {
  it('clears an Android notice when navigating to another Settings page and keeps it cleared on return (spec/app/settings/android.md, "Android says whether it opened that page, a nearby one, or none")', async () => {
    const { alpha, machines } = await openPhoneGeneral();
    await triggerNearbyMobileNotice(alpha, machines);

    const coveredTop = document.querySelector('[data-settings-page="Settings"]');
    expect(coveredTop?.textContent).not.toContain("Android opened a nearby page");

    await tapSettingsRow("Notifications");
    await until(alpha, machines, Pages.Machine, (state) => state.page === "Notifications");
    await vi.waitFor(() => expect(activeSettingsPage()?.getAttribute("data-settings-page")).toBe("Notifications"));
    expect(activeSettingsPage()?.textContent).not.toContain("Android opened a nearby page");

    await press("Back to General");
    await until(alpha, machines, Pages.Machine, (state) => state.page === "General");
    await vi.waitFor(() => expect(activeSettingsPage()?.getAttribute("data-settings-page")).toBe("General"));
    expect(activeSettingsPage()?.textContent).not.toContain("Android opened a nearby page");
  });

  it('shows an unavailable Android notice on the originating page, clears it across subpages, and shows a fresh failure again (spec/app/settings/android.md, "Story: Change what only Android can change")', async () => {
    const { alpha, machines } = await openPhoneGeneral();

    await drawn(() =>
      machines.runPromise(
        Android.Machine.use((machine) => machine.send({ type: "handOff", page: "General", target: "SystemUpdate", channel: "", at: 100 })),
      ),
    );
    await until(alpha, machines, Android.Machine, (state) => state.told === "SaidUnavailable");
    await vi.waitFor(() => expect(activeSettingsPage()?.textContent).toContain("Android could not open that page"));

    await tapSettingsRow("Display");
    await until(alpha, machines, Pages.Machine, (state) => state.page === "Display");
    expect(activeSettingsPage()?.textContent).not.toContain("Android could not open that page");

    await hardware("back");
    await until(alpha, machines, Pages.Machine, (state) => state.page === "General");
    expect(activeSettingsPage()?.textContent).not.toContain("Android could not open that page");

    await triggerNearbyMobileNotice(alpha, machines);
  });
});
