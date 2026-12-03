// @vitest-environment happy-dom
// spec/app/playStore/index.md, "Story: Install Sandboxed Google Play in strict verified order"; spec/app/playStore/index.md, "Story: Enforce zero privileged Google grants and strict dependency order"
import { Layer, ManagedRuntime } from "effect";
import * as KeyValueStore from "effect/persistence/KeyValueStore";
import * as Stream from "effect/Stream";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { PlayPackage } from "../gen/app__playStore.ts";
import {
  PlayStoreBridge,
  PlayStorePage,
  createLivePlayStorePort,
  livePlayStoreBridge,
  playStore,
  playStoreBridgeLayer,
  unavailablePlayStorePort,
  type PlayBridgeStatus,
  type PlayStorePort,
} from "../src/play-store/index.tsx";
import { install, timeOver, whole } from "../src/runtime/index.vibe";
import { underAct } from "./alpha.tsx";

underAct();

let activeRoot: Root | undefined;
let activeRuntime: { dispose(): Promise<void> } | undefined;

afterEach(async () => {
  if (activeRoot) {
    const rootToClose = activeRoot;
    activeRoot = undefined;
    await act(async () => {
      rootToClose.unmount();
      await Promise.resolve();
    });
  }
  if (activeRuntime) {
    const rt = activeRuntime;
    activeRuntime = undefined;
    await rt.dispose();
  }
  document.body.innerHTML = "";
});

function buildPlayRuntime(port: PlayStorePort) {
  const storeLayer = KeyValueStore.layerMemory;
  const infra = Layer.mergeAll(
    storeLayer,
    Layer.provide(install, storeLayer),
    Layer.provide(timeOver(Stream.empty), storeLayer),
    playStoreBridgeLayer(port),
  );
  const fullLayer = Layer.provide(whole(playStore), infra);
  const runtime = ManagedRuntime.make(fullLayer);
  activeRuntime = runtime;
  return runtime;
}

async function mountPlayStore(port: PlayStorePort) {
  const runtime = buildPlayRuntime(port);
  const host = document.createElement("div");
  document.body.appendChild(host);
  activeRoot = createRoot(host);
  await act(async () => {
    activeRoot?.render(<PlayStorePage runtime={runtime} />);
    await Promise.resolve();
  });
  return { host, runtime };
}

async function clickSelector(scope: ParentNode, selector: string): Promise<void> {
  const button = scope.querySelector<HTMLButtonElement>(selector);
  if (!button) throw new Error(`missing button ${selector}`);
  await act(async () => {
    button.click();
    await Promise.resolve();
  });
}

describe("Sandboxed Google Play UI and verified install flow", () => {
  it('installs GSF, GMS, and Play Store in strict order with zero privileged grants and removes cleanly on confirm (spec/app/playStore/index.md, "Story: Install Sandboxed Google Play in strict verified order")', async () => {
    const installedOrder: PlayPackage[] = [];
    let current: PlayBridgeStatus = {
      gmsCompatReady: true,
      gsfInstalled: false,
      gmsInstalled: false,
      storeInstalled: false,
      googlePrivAppGrants: 0,
      sandboxedInDataApp: true,
    };

    const port: PlayStorePort = {
      status: () => Promise.resolve({ ...current }),
      verifyRelease: () => Promise.resolve({ ok: true, googlePrivAppGrants: 0 }),
      installPackage: (pkg) => {
        installedOrder.push(pkg);
        if (pkg === "PkgGsf") current = { ...current, gsfInstalled: true };
        if (pkg === "PkgGms") current = { ...current, gmsInstalled: true };
        if (pkg === "PkgStore") current = { ...current, storeInstalled: true };
        return Promise.resolve({ ok: true, sandboxedInDataApp: true, googlePrivAppGrants: 0 });
      },
      uninstallSuite: () => {
        current = { ...current, gsfInstalled: false, gmsInstalled: false, storeInstalled: false };
        return Promise.resolve({ ok: true });
      },
    };

    const { host } = await mountPlayStore(port);

    await vi.waitFor(() => {
      expect(host.querySelector("[data-play-store-install]")).not.toBeNull();
    });
    expect(host.textContent).toContain("0 grants");
    expect(host.textContent).toContain("/data/app");

    await clickSelector(host, "[data-play-store-install]");

    await vi.waitFor(() => {
      expect(host.textContent).toContain("Installed (Sandboxed)");
    });
    expect(installedOrder).toEqual(["PkgGsf", "PkgGms", "PkgStore"]);

    await clickSelector(host, "[data-play-store-remove]");

    await vi.waitFor(() => {
      const buttons = [...document.querySelectorAll<HTMLButtonElement>("button")];
      expect(buttons.some((btn) => btn.textContent === "Remove")).toBe(true);
    });
    const confirmBtn = [...document.querySelectorAll<HTMLButtonElement>("button")].find((btn) => btn.textContent === "Remove");
    if (!confirmBtn) throw new Error("missing confirm button");
    await act(async () => {
      confirmBtn.click();
      await Promise.resolve();
    });

    await vi.waitFor(() => {
      expect(host.textContent).toContain("Not installed");
    });
  });

  it('fails closed on verification failure or privileged Google grants and never attempts Play Store (spec/app/playStore/index.md, "Story: Enforce zero privileged Google grants and strict dependency order")', async () => {
    const installedOrder: PlayPackage[] = [];
    const port: PlayStorePort = {
      status: () => Promise.resolve({
        gmsCompatReady: true,
        gsfInstalled: false,
        gmsInstalled: false,
        storeInstalled: false,
        googlePrivAppGrants: 0,
        sandboxedInDataApp: true,
      }),
      verifyRelease: () => Promise.resolve({ ok: false, googlePrivAppGrants: 0 }),
      installPackage: (pkg) => {
        installedOrder.push(pkg);
        return Promise.resolve({ ok: true, sandboxedInDataApp: true, googlePrivAppGrants: 0 });
      },
      uninstallSuite: () => Promise.resolve({ ok: true }),
    };

    const { host } = await mountPlayStore(port);
    await vi.waitFor(() => expect(host.querySelector("[data-play-store-install]")).not.toBeNull());
    await clickSelector(host, "[data-play-store-install]");

    await vi.waitFor(() => {
      expect(host.querySelector('[data-play-store-failure="VerificationFailed"]')).not.toBeNull();
    });
    expect(installedOrder).toEqual([]);
  });

  it('refuses install and surfaces violation when privileged Google grant is reported (spec/app/playStore/index.md, "Any privileged Google grant or missing GmsCompat always refuses starting installation")', async () => {
    const { host } = await mountPlayStore({
      status: () => Promise.resolve({
        gmsCompatReady: true,
        gsfInstalled: true,
        gmsInstalled: false,
        storeInstalled: false,
        googlePrivAppGrants: 1,
        sandboxedInDataApp: false,
      }),
      verifyRelease: () => Promise.resolve({ ok: true, googlePrivAppGrants: 1 }),
      installPackage: () => Promise.resolve({ ok: false, sandboxedInDataApp: false, googlePrivAppGrants: 1 }),
      uninstallSuite: () => Promise.resolve({ ok: false }),
    });

    await vi.waitFor(() => {
      expect(host.querySelector('[data-play-store-failure="PrivilegedGrantDetected"]')).not.toBeNull();
    });
    expect(host.querySelector("[data-play-store-install]")).toBeNull();
    expect(host.querySelector("[data-play-store-remove]")).toBeNull();
  });

  it('browser fallback port fails closed without faking GmsCompat readiness (spec/app/playStore/index.md, "Checking sandbox status reports whether GmsCompat is present and fails closed if any privileged Google grant or non-user partition is detected")', async () => {
    const fallback = unavailablePlayStorePort();
    const live = createLivePlayStorePort();
    expect(PlayStoreBridge).toBeDefined();
    expect(livePlayStoreBridge).toBeDefined();
    expect((await fallback.status()).gmsCompatReady).toBe(false);
    expect((await live.status()).gmsCompatReady).toBe(false);
    expect((await live.verifyRelease()).ok).toBe(false);
    expect((await live.installPackage("PkgGsf")).ok).toBe(false);
    expect((await live.uninstallSuite()).ok).toBe(false);
  });
});
