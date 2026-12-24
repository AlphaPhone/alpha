// @vitest-environment happy-dom
// spec/app/shell/index.md, "Story: Move between Home and the apps"; spec/app/settings/preferences.md, "Story: Keep my preferences through a restart"; spec/app/platform/index.md, "Story: Reach the phone's native capabilities"; spec/app/control/overlay.md, "Story: Approve and stop Alpha in another app"
import { execFileSync } from "node:child_process";
import { resolve } from "node:path";
import { build } from "vite";
import { Effect, Layer, ManagedRuntime, Stream } from "effect";
import * as HttpClient from "effect/http/HttpClient";
import * as HttpClientResponse from "effect/http/HttpClientResponse";
import * as KeyValueStore from "effect/persistence/KeyValueStore";
import { TestClock } from "effect/testing";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as Pages from "../gen/app__settings.effect.vibe";
import { Machine as Shell, type View } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { Views } from "../src/assistant/views.vibe";
import { mounts } from "../src/areas.ts";
import { Machine, type Overlay } from "../gen/app__control__overlay.effect.vibe";
import { ControlBanner } from "../src/control/ControlBanner.tsx";
import { externalControl } from "../src/control/control.vibe";
import { agentAt } from "../src/platform/agent.vibe";
import {
  type AlphaIntentDetail,
  MAX_CONTEXT_SNAPSHOT_BYTES,
  launchSiblingApp,
  publishForegroundContext,
  watchAppSurface,
  watchOverlaySurface,
} from "../src/platform/contextBridge.vibe";
import {
  SHARED_PREFERENCE_KEYS,
  type SharedPreferenceChange,
  isSharedPreferenceReadKey,
  isSharedPreferenceWriteKey,
  sharedStore,
  subscribeSharedPreferences,
} from "../src/platform/sharedStore.vibe";
import { Device, phoneDevice } from "../src/platform/device.vibe";
import { Install, install, timeOver, whole } from "../src/runtime/index.vibe";
import {
  SURFACE_VIEWS,
  canWriteSharedAccountPreferences,
  isStandaloneAppSurface,
  lockNameFor,
  mountsFor,
  needsLocalOcr,
  parseSurface,
  parseView,
} from "../src/surface.ts";
import { button, closeAll, drawn, only, openOver, seen, underAct } from "./alpha.tsx";
import { cloudRoute, harbour } from "./fakes/maps.ts";
import { plugIn } from "./fakes/phone.ts";
import { scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

underAct();
afterEach(closeAll);

function recordingContextPlugin(replies: Array<Record<string, unknown>>) {
  return {
    AlphaContext: () => ({
      publish: () => Promise.resolve({ published: true }),
      clear: () => Promise.resolve({ cleared: true }),
      replyAction: (reply: Record<string, unknown>) => {
        replies.push(reply);
        return Promise.resolve({ delivered: true });
      },
    }),
  };
}

async function mountStandaloneView(view: View, nativePlugins?: NonNullable<Parameters<typeof fakeWorld>[1]>["nativePlugins"]) {
  const surface = { mode: "app", view } as const;
  const world = { ...scene(), phone: true };
  const opened = await openOver(fakeWorld(world, nativePlugins === undefined ? undefined : { nativePlugins }), mountsFor(surface, mounts), { surface, world });
  await expect.poll(async () => {
    await drawn(() => undefined);
    return document.querySelector(`[data-alpha-surface="app"][data-alpha-view="${view}"]`);
  }, { timeout: 20_000 }).not.toBeNull();
  return { ...opened, world };
}

describe("Multi-surface parser, mount filtering, OCR gating, and lock scoping", () => {
  it('opens the assigned view from a compiled standalone web bundle (spec/app/shell/index.md, "Story: Move between Home and the apps")', async () => {
    const artifact = await build({
      configFile: false,
      logLevel: "silent",
      define: {
        "import.meta.env.VITE_ALPHA_SURFACE": JSON.stringify("app"),
        "import.meta.env.VITE_ALPHA_VIEW": JSON.stringify("Clock"),
      },
      build: {
        write: false,
        lib: { entry: resolve("src/surface.ts"), formats: ["es"], fileName: "surface" },
      },
    });
    const result = Array.isArray(artifact) ? artifact[0] : artifact;
    if (!result || !("output" in result)) throw new Error("The surface build produced no output");
    const script = result.output.find((chunk) => chunk.type === "chunk" && chunk.isEntry);
    if (script?.type !== "chunk") throw new Error("The surface build produced no entry module");
    const module = "data:text/javascript;base64," + Buffer.from(script.code).toString("base64");
    const value = execFileSync(process.execPath, ["--input-type=module", "-e",
      "const {currentSurface} = await import(process.argv[1]); process.stdout.write(JSON.stringify(currentSurface()))", module], { encoding: "utf8" });
    expect(JSON.parse(value)).toEqual({ mode: "app", view: "Clock" });
  });
  // spec/app/shell/index.md, "Story: Move between Home and the apps"
  it('resolves integrated, overlay, and app surfaces with scoped locks and lean mount filtering (spec/app/shell/index.md, "Story: Move between Home and the apps")', () => {
    const integrated = parseSurface({});
    expect(integrated).toEqual({ mode: "integrated" });
    expect(lockNameFor(integrated)).toBe("alpha.page");
    expect(needsLocalOcr(integrated)).toBe(true);
    expect(mountsFor(integrated, mounts)).toBe(mounts);

    const overlay = parseSurface({ envSurface: "overlay" });
    expect(overlay).toEqual({ mode: "overlay" });
    expect(lockNameFor(overlay)).toBe("alpha.page:overlay");
    expect(needsLocalOcr(overlay)).toBe(false);
    const overlayPlaces = mountsFor(overlay, mounts).map((entry) => entry.at);
    expect(overlayPlaces.every((place) => place === "assistant" || place.startsWith("assistant/") || place === "overlay" || place === "notice")).toBe(true);
    expect(overlayPlaces).toContain("assistant");
    expect(overlayPlaces).toContain("notice");
    expect(overlayPlaces).not.toContain("home");

    const notes = parseSurface({ envSurface: "app", envView: "notes" });
    expect(notes).toEqual({ mode: "app", view: "Notes" });
    expect(lockNameFor(notes)).toBe("alpha.page:app:Notes");
    expect(needsLocalOcr(notes)).toBe(false);
    const notesPlaces = mountsFor(notes, mounts).map((entry) => entry.at);
    expect(notesPlaces.every((place) => place === "view:Notes" || place === "overlay" || place === "notice")).toBe(true);
    expect(notesPlaces).toContain("view:Notes");
    expect(notesPlaces).toContain("overlay");
    expect(notesPlaces).toContain("notice");
    expect(notesPlaces).not.toContain("home");

    const phone = parseSurface({ search: "?surface=app&view=Phone" });
    expect(phone).toEqual({ mode: "app", view: "Phone" });
    expect(mountsFor(phone, mounts).map((entry) => entry.at)).toContain("phone/stage");
    expect(mountsFor(phone, mounts).map((entry) => entry.at)).toContain("view:Phone");
    expect(mountsFor(phone, mounts).map((entry) => entry.at)).not.toContain("view:Messages");

    const settings = parseSurface({ search: "?surface=app&view=Settings" });
    const settingsPlaces = mountsFor(settings, mounts).map((entry) => entry.at);
    expect(settingsPlaces).toContain("view:Settings");
    expect(settingsPlaces.some((place) => place.startsWith("settings/"))).toBe(true);

    const launcher = parseSurface({ envSurface: "launcher" });
    expect([launcher, lockNameFor(launcher), needsLocalOcr(launcher)]).toEqual([{ mode: "launcher" }, "alpha.page", true]);
    expect(mountsFor(launcher, mounts)).toBe(mounts);
    expect(parseSurface({ envSurface: "launcher", search: "?surface=task&view=Notes" })).toEqual({ mode: "launcher" });

    expect(parseSurface({ search: "?surface=overlay" })).toEqual({ mode: "overlay" });
    expect(parseSurface({ envSurface: "overlay", search: "?surface=app&view=Notes" })).toEqual({ mode: "overlay" });
    expect(parseSurface({ search: "?surface=app&view=NotARealView" })).toEqual({ mode: "integrated" });
    expect(parseView("  calendar ")).toBe("Calendar");
    expect(parseView("unknown")).toBeUndefined();

    for (const view of SURFACE_VIEWS) {
      const expectedOcr = view === "Camera" || view === "Files" || view === "Photos";
      expect(needsLocalOcr({ mode: "app", view })).toBe(expectedOcr);
    }
  });
});

describe("Shared preference store split routing", () => {
  // spec/app/settings/preferences.md, "Story: Keep my preferences through a restart"
  it('routes allowlisted shared keys to AlphaPreferences while isolating app-private keys locally (spec/app/settings/preferences.md, "Story: Keep my preferences through a restart")', async () => {
    expect(SHARED_PREFERENCE_KEYS.every((key) => isSharedPreferenceReadKey(key) && isSharedPreferenceWriteKey(key))).toBe(true);
    expect(SHARED_PREFERENCE_KEYS).toContain("alpha.aiMode");
    expect(SHARED_PREFERENCE_KEYS).toContain("alpha.localModel");
    expect(isSharedPreferenceReadKey("alpha.appearance.v1")).toBe(true);
    expect(isSharedPreferenceWriteKey("alpha.appearance.v1")).toBe(false);
    expect(isSharedPreferenceReadKey("notes.draft.1")).toBe(false);

    const localOnly = await Effect.runPromise(
      Effect.gen(function* () {
        const store = yield* KeyValueStore.KeyValueStore;
        yield* store.set("alpha.appearance", "dark");
        yield* store.set("notes.draft", "hello");
        return {
          appearance: yield* store.get("alpha.appearance"),
          draft: yield* store.get("notes.draft"),
        };
      }).pipe(Effect.provide(sharedStore(KeyValueStore.layerMemory))),
    );
    expect(localOnly).toEqual({ appearance: "dark", draft: "hello" });

    const remoteData = new Map<string, string>([["alpha.appearance.v1", "light"]]);
    const remoteCalls: string[] = [];
    let reachable = true;
    let emitPrefChange: ((event: string, data: unknown) => void) | undefined;
    const unplug = plugIn({
      AlphaPreferences: (emit) => {
        emitPrefChange = emit;
        return {
          get: (options: { readonly key: string }) => {
            remoteCalls.push(`get:${options.key}`);
            if (!reachable) return Promise.reject(new Error("AlphaPreferences unavailable"));
            const value = remoteData.get(options.key);
            return Promise.resolve({ found: value !== undefined, value: value ?? null });
          },
          set: (options: { readonly key: string; readonly value: string }) => {
            remoteCalls.push(`set:${options.key}`);
            if (reachable) remoteData.set(options.key, options.value);
            return Promise.resolve({ ok: reachable });
          },
          remove: (options: { readonly key: string }) => {
            remoteCalls.push(`remove:${options.key}`);
            if (reachable) remoteData.delete(options.key);
            return Promise.resolve({ ok: reachable });
          },
          snapshot: () => {
            remoteCalls.push("snapshot");
            return Promise.resolve({ values: Object.fromEntries(remoteData.entries()) });
          },
        };
      },
    });

    try {
      const result = await Effect.runPromise(
        Effect.gen(function* () {
          const store = yield* KeyValueStore.KeyValueStore;
          yield* store.set("alpha.appearance", "dark");
          yield* store.set("alpha.textScale", "115");
          yield* store.set("alpha.aiMode", "local");
          yield* store.set("alpha.localModel", "gemma-4-e2b-it-q4");
          yield* store.set("app.private.draft", "secret-note");
          const migration = yield* store.get("alpha.appearance.v1");
          const scaleBytes = yield* store.getUint8Array("alpha.textScale");
          const aiMode = yield* store.get("alpha.aiMode");
          const localModel = yield* store.get("alpha.localModel");
          const keysBeforeClear = yield* store.keys;
          yield* store.clear;
          const afterClearPrivate = yield* store.get("app.private.draft");
          const afterClearShared = yield* store.get("alpha.appearance");
          yield* store.remove("alpha.textScale");
          const afterRemoveScale = yield* store.get("alpha.textScale");
          return {
            migration,
            scaleText: scaleBytes === undefined ? undefined : new TextDecoder().decode(scaleBytes),
            aiMode,
            localModel,
            keysBeforeClear: [...keysBeforeClear].sort(),
            afterClearPrivate,
            afterClearShared,
            afterRemoveScale,
          };
        }).pipe(Effect.provide(sharedStore(KeyValueStore.layerMemory))),
      );

      expect(result.migration).toBe("light");
      expect(result.scaleText).toBe("115");
      expect(result.aiMode).toBe("local");
      expect(result.localModel).toBe("gemma-4-e2b-it-q4");
      expect(result.keysBeforeClear).toEqual([
        "alpha.aiMode",
        "alpha.appearance",
        "alpha.appearance.v1",
        "alpha.localModel",
        "alpha.textScale",
        "app.private.draft",
      ]);
      expect(result.afterClearPrivate).toBeUndefined();
      expect(result.afterClearShared).toBe("dark");
      expect(result.afterRemoveScale).toBeUndefined();
      expect(remoteData.has("app.private.draft")).toBe(false);
      expect(remoteData.get("alpha.aiMode")).toBe("local");
      expect(remoteData.get("alpha.localModel")).toBe("gemma-4-e2b-it-q4");
      expect(remoteCalls).toContain("set:alpha.appearance");
      expect(remoteCalls).toContain("set:alpha.aiMode");
      expect(remoteCalls).toContain("set:alpha.localModel");
      expect(remoteCalls).toContain("remove:alpha.textScale");
      expect(remoteCalls.some((call) => call.includes("app.private.draft"))).toBe(false);

      const heard: SharedPreferenceChange[] = [];
      const stopSub = subscribeSharedPreferences((change) => { heard.push(change); });
      await Promise.resolve();
      emitPrefChange?.("changed", { key: "alpha.appearance", value: "light" });
      expect(heard).toEqual([{ key: "alpha.appearance", value: "light" }]);
      stopSub();

      // spec/app/settings/preferences.md, "The size shown is the one the phone says it applied; when it cannot say, Alpha says so and reads the size again"; spec/kit/attempt.md, "A retry keeps the number of the attempt it retries": an unreachable phone keeps no size and its install name is never written over.
      remoteData.set("alpha.install", "kept-install");
      reachable = false;
      remoteCalls.length = 0;
      const unreachable = await Effect.runPromise(
        Effect.gen(function* () {
          const store = yield* KeyValueStore.KeyValueStore;
          const device = yield* Device;
          return {
            kept: yield* device.setTextScale(120),
            read: yield* Effect.exit(store.get("alpha.appearance")),
            install: yield* Install,
          };
        }).pipe(Effect.provide(Layer.mergeAll(phoneDevice, install).pipe(Layer.provideMerge(sharedStore(KeyValueStore.layerMemory))))),
      );
      expect([unreachable.kept, unreachable.read._tag, unreachable.install.id === "kept-install"]).toEqual([false, "Failure", false]);
      expect(remoteData.get("alpha.install")).toBe("kept-install");
      expect(remoteCalls).not.toContain("set:alpha.install");
    } finally {
      unplug();
    }
  });

  it('skips Core-owned shared preference boot writes and hides dead root back controls in standalone app surfaces (spec/app/settings/preferences.md, "Story: Keep my preferences through a restart"; spec/app/shell/index.md, "Story: Move between Home and the apps")', async () => {
    expect(isStandaloneAppSurface({ mode: "integrated" })).toBe(false);
    expect(isStandaloneAppSurface({ mode: "launcher" })).toBe(false);
    expect(isStandaloneAppSurface({ mode: "overlay" })).toBe(false);
    expect(isStandaloneAppSurface({ mode: "app", view: "Calendar" })).toBe(true);
    expect(canWriteSharedAccountPreferences({ mode: "integrated" })).toBe(true);
    expect(canWriteSharedAccountPreferences({ mode: "launcher" })).toBe(true);
    expect(canWriteSharedAccountPreferences({ mode: "overlay" })).toBe(true);
    expect(canWriteSharedAccountPreferences({ mode: "app", view: "Settings" })).toBe(true);
    expect(canWriteSharedAccountPreferences({ mode: "app", view: "Calendar" })).toBe(false);

    vi.stubEnv("VITE_ALPHA_SURFACE", "app");
    vi.stubEnv("VITE_ALPHA_VIEW", "Calendar");
    const prefWrites: string[] = [];
    const prefReads: string[] = [];
    const stored = new Map<string, string>();
    const nativePlugins = {
      AlphaPreferences: () => ({
        get: (options: { readonly key: string }) => {
          prefReads.push(options.key);
          const value = stored.get(options.key);
          return Promise.resolve({ found: value !== undefined, value: value ?? null });
        },
        set: (options: { readonly key: string }) => {
          prefWrites.push(options.key);
          return Promise.reject(new Error(`Package ai.alphacompute.calendar may not write shared key ${options.key}`));
        },
        remove: (options: { readonly key: string }) => {
          prefWrites.push(`remove:${options.key}`);
          return Promise.reject(new Error(`Package ai.alphacompute.calendar may not remove shared key ${options.key}`));
        },
        snapshot: () => Promise.resolve({ values: Object.fromEntries(stored.entries()) }),
      }),
    };
    try {
      expect(isStandaloneAppSurface()).toBe(true);
      const opened = await mountStandaloneView("Calendar", nativePlugins);
      try {
        expect(prefReads).toContain("alpha.install");
        expect(opened.world.settings.told).toBe(0);
        expect(prefWrites).toEqual([]);
        expect(button(/^Back/)).toBeUndefined();

        stored.set("alpha.install", "core-owned-install-id");
        const keptId = await Effect.runPromise(
          Effect.map(Install, (info) => info.id).pipe(
            Effect.provide(install.pipe(Layer.provide(sharedStore(KeyValueStore.layerMemory)))),
          ),
        );
        expect(keptId).toBe("core-owned-install-id");
        expect(prefWrites).toEqual([]);
      } finally {
        await opened.close();
      }

      vi.stubEnv("VITE_ALPHA_SURFACE", "app");
      vi.stubEnv("VITE_ALPHA_VIEW", "Settings");
      const settingsWrites: string[] = [];
      const settingsReads: string[] = [];
      const settingsStored = new Map<string, string>();
      const settingsPlugins = {
        AlphaPreferences: () => ({
          get: (options: { readonly key: string }) => {
            settingsReads.push(options.key);
            const value = settingsStored.get(options.key);
            return Promise.resolve({ found: value !== undefined, value: value ?? null });
          },
          set: (options: { readonly key: string; readonly value: string }) => {
            settingsWrites.push(options.key);
            if (options.key === "alpha.install") {
              return Promise.reject(new Error("Package ai.alphacompute.settings may not write shared key alpha.install"));
            }
            settingsStored.set(options.key, options.value);
            return Promise.resolve({ ok: true });
          },
          remove: (options: { readonly key: string }) => {
            settingsStored.delete(options.key);
            return Promise.resolve({ ok: true });
          },
          snapshot: () => Promise.resolve({ values: Object.fromEntries(settingsStored.entries()) }),
        }),
      };
      const settingsSurface = { mode: "app", view: "Settings" } as const;
      const settingsWorld = { ...scene(), phone: true };
      const settingsOpened = await openOver(
        fakeWorld(settingsWorld, { nativePlugins: settingsPlugins }),
        mountsFor(settingsSurface, mounts),
        { surface: settingsSurface, world: settingsWorld },
      );
      try {
        await expect.poll(async () => {
          await drawn(() => undefined);
          return document.querySelector('[data-alpha-surface="app"][data-alpha-view="Settings"]');
        }, { timeout: 20_000 }).not.toBeNull();
        expect(settingsWrites).not.toContain("alpha.install");
        expect(settingsWrites).toContain("alpha.llmModeChosen");
        expect(settingsWrites).toContain("alpha.voiceModeChosen");
        expect(settingsReads.filter((key) => key === "alpha.llmModeChosen").length).toBeLessThanOrEqual(1);
        expect(settingsReads.filter((key) => key === "alpha.voiceModeChosen").length).toBeLessThanOrEqual(1);
      } finally {
        await settingsOpened.close();
      }

      vi.stubEnv("VITE_ALPHA_SURFACE", "app");
      vi.stubEnv("VITE_ALPHA_VIEW", "Calendar");

      const standaloneViews = ["Browser", "Inbox", "Camera", "Maps", "Reminders", "Workflows", "Files", "Contacts", "Photos"] as const;
      for (const view of standaloneViews) {
        const viewSurface = { mode: "app", view } as const;
        const viewWorld = { ...scene(), phone: true };
        const mounted = await openOver(fakeWorld(viewWorld), mountsFor(viewSurface, mounts), { surface: viewSurface, world: viewWorld });
        try {
          await expect.poll(async () => {
            await drawn(() => undefined);
            return document.querySelector(`[data-alpha-surface="app"][data-alpha-view="${view}"]`);
          }, { timeout: 20_000 }).not.toBeNull();
          expect(button(/^Back/), `${view} should hide dead root back chevron in standalone surface=app mode`).toBeUndefined();
        } finally {
          await mounted.close();
        }
      }

      vi.stubEnv("VITE_ALPHA_SURFACE", "integrated");
      vi.stubEnv("VITE_ALPHA_VIEW", "");
      const integratedWorld = { ...scene(), phone: true };
      const integrated = await openOver(fakeWorld(integratedWorld), mounts, { surface: { mode: "integrated" }, world: integratedWorld });
      try {
        await drawn(() => integrated.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Calendar" }))));
        await expect.poll(async () => {
          await drawn(() => undefined);
          return button(/^Back/);
        }, { timeout: 20_000 }).toBeDefined();
      } finally {
        await integrated.close();
      }
    } finally {
      vi.unstubAllEnvs();
    }
  });
});

describe("Context bridge and system overlay touch passthrough", () => {
  it.each(["granted", "denied"] as const)('opens the exact pending directions in standalone Maps with location %s (spec/app/maps/index.md, "Story: Let the agent help with Maps"; spec/app/platform/index.md, "Story: Reach the phone\'s native capabilities")', async (permission) => {
    const replies: Record<string, unknown>[] = [];
    const nativePlugins = recordingContextPlugin(replies);
    const world = { ...scene(), phone: true };
    const origin = { latitude: 43.73, longitude: 7.42 };
    world.maps.allowed = permission;
    world.maps.routes = [cloudRoute("cold-maps", origin, harbour.coordinate, 1_900, 4)];
    const surface = { mode: "app", view: "Maps" } as const;
    const intent = { uri: "alpha://maps/", claimId: "maps-cold", nonce: "map-1", ticket: 1, payload: JSON.stringify({
      view: "Maps",
      mapsDirections: { kind: "start", request: { travelMode: "drive", destination: {
        provider: "eliza-cloud", providerPlaceId: harbour.id, name: harbour.name, coordinates: harbour.coordinate,
      } } },
    }) };
    Reflect.set(window, "__alphaPendingAppIntent", intent);
    try {
      await openOver(fakeWorld(world, { nativePlugins }), mountsFor(surface, mounts), { surface, world });
      await expect.poll(() => replies.filter(({ claimId }) => claimId === intent.claimId), { timeout: 30_000 }).toMatchObject([
        { switched: true, result: JSON.stringify({ mapsDirections: permission === "granted" ? "awaiting-confirmation" : "awaiting-location" }) },
      ]);
      await expect.poll(async () => {
        await drawn(() => undefined);
        return permission === "granted" ? button("Start")?.disabled === false
          : Boolean(button("Directions") && document.body.textContent?.includes(harbour.name));
      }, { timeout: 30_000 }).toBe(true);
      const requests = () => world.maps.asked.filter(({ path }) => path === "/api/v1/maps/routes").map(({ body }) => body);
      expect([requests(), world.maps.guidance.session, world.maps.allowed]).toEqual([
        permission === "granted" ? [{ from: origin, to: harbour.coordinate, mode: "drive" }] : [], undefined, permission,
      ]);
      await drawn(() => window.dispatchEvent(new CustomEvent("alpha-intent", { detail: {
        ...intent, claimId: "maps-malformed", nonce: "map-2", payload: '{"view":"Maps","mapsDirections":{"kind":"stop"}}',
      } })));
      await expect.poll(() => replies.find(({ claimId }) => claimId === "maps-malformed"), { timeout: 10_000 }).toMatchObject({ switched: false, errorCode: "IntentFailed" });
      expect(requests()).toHaveLength(permission === "granted" ? 1 : 0);
    } finally {
      await closeAll();
      Reflect.deleteProperty(window, "__alphaPendingAppIntent");
    }
  });

  // spec/app/platform/index.md, "Story: Reach the phone's native capabilities"
  it('publishes bounded app context, handles alpha-intent deep links, and reports overlay touch regions (spec/app/platform/index.md, "Story: Reach the phone\'s native capabilities")', async () => {
    const published: Array<Record<string, unknown>> = [];
    const cleared: Array<Record<string, unknown>> = [];
    const replies: Array<Record<string, unknown>> = [];
    const unplug = plugIn({
      AlphaContext: () => ({
        publish: (opts: Record<string, unknown>) => {
          published.push(opts);
          return Promise.resolve({ published: true });
        },
        clear: (opts: Record<string, unknown>) => {
          cleared.push(opts);
          return Promise.resolve({ cleared: true });
        },
        getActive: () => Promise.resolve({ active: null }),
        replyAction: (opts: Record<string, unknown>) => {
          replies.push(opts);
          return Promise.resolve({ delivered: true });
        },
      }),
    });

    try {
      const small = JSON.stringify({ view: "Notes", count: 2 });
      const smallOk = await Effect.runPromise(publishForegroundContext({
        view: "Notes",
        route: "/notes",
        snapshotJson: small,
        sensitive: false,
        leaseMs: 10_000,
      }));
      expect(smallOk).toBe(true);
      expect(published[0]?.snapshot).toBe(small);

      const oversized = JSON.stringify({ payload: "x".repeat(MAX_CONTEXT_SNAPSHOT_BYTES + 2_048) });
      const largeOk = await Effect.runPromise(publishForegroundContext({
        view: "Notes",
        route: "/notes",
        snapshotJson: oversized,
        sensitive: false,
        leaseMs: 10_000,
      }));
      expect(largeOk).toBe(true);
      const bounded = typeof published[1]?.snapshot === "string" ? published[1].snapshot : "";
      expect(new TextEncoder().encode(bounded).length).toBeLessThanOrEqual(MAX_CONTEXT_SNAPSHOT_BYTES);
      expect(JSON.parse(bounded)).toMatchObject({ truncated: true });

      const flushMicrotasks = async () => {
        for (let step = 0; step < 6; step += 1) await Promise.resolve();
      };
      const cold = { uri: "alpha://files/", claimId: "claim-cold", ticket: 0, nonce: "n-0", payload: '{"filesPlace":"Downloads"}' };
      Reflect.set(window, "__alphaPendingAppIntent", cold);
      window.dispatchEvent(new CustomEvent("alpha-intent", { detail: cold }));
      const stopCold = watchAppSurface("Files", (detail) => ({
        switched: detail.payloadJson === cold.payload,
        result: { filesPlace: "Downloads" },
      }));
      await flushMicrotasks();
      stopCold();

      const received: AlphaIntentDetail[] = [];
      const stopApp = watchAppSurface("Notes", (detail) => { received.push(detail); });
      await flushMicrotasks();
      expect(published.length).toBeGreaterThanOrEqual(3);
      expect(published.at(-1)).toMatchObject({ view: "Notes", sensitive: false });

      window.dispatchEvent(new CustomEvent("alpha-intent", {
        detail: { uri: "alpha://notes/open?id=7", claimId: "claim-42", ticket: 9, nonce: "n-1", payloadJson: '{"id":"7"}' },
      }));
      window.dispatchEvent(new CustomEvent("alpha-intent", { detail: { uri: "" } }));
      await flushMicrotasks();

      expect(received).toEqual([
        { uri: "alpha://notes/open?id=7", claimId: "claim-42", ticket: 9, nonce: "n-1", payloadJson: '{"id":"7"}' },
      ]);
      expect(replies).toEqual([
        { claimId: "claim-cold", switched: true, result: '{"filesPlace":"Downloads"}', errorCode: "" },
        { claimId: "claim-42", switched: true, result: JSON.stringify({ view: "Notes", uri: "alpha://notes/open?id=7" }), errorCode: "" },
      ]);

      stopApp();
      await flushMicrotasks();
      expect(cleared).toContainEqual({ view: "Notes" });

      const world = scene();
      const surface = { mode: "app", view: "Settings" } as const;
      const { close } = await openOver(fakeWorld(world), mountsFor(surface, mounts), { surface, world });
      try {
        await expect.poll(async () => {
          await drawn(() => undefined);
          return document.querySelector('[data-alpha-surface="app"][data-alpha-view="Settings"] [data-settings-row="account"]');
        }, { timeout: 20_000 }).not.toBeNull();
        // spec/app/settings/index.md, "A notice or Ask Alpha may open a section directly, at its top, and Back from it goes to its parent"
        const sections = [["billing", /^Billing$/], ["ai", /^AI$/], ["google", /^Google$/], ["account", /^(?:Account|Overview)$/]] as const;
        for (const [index, [accountView, selectedTab]] of sections.entries()) {
          const uri = "alpha://settings/";
          const claimId = `${accountView}-claim`;
          const ticket = 10 + index;
          await drawn(() => window.dispatchEvent(new CustomEvent("alpha-intent", {
            detail: { uri, claimId, ticket, nonce: `n-${ticket}`, payloadJson: JSON.stringify({ accountView }) },
          })));
          await expect.poll(async () => {
            await drawn(() => undefined);
            return replies.find((reply) => reply.claimId === claimId);
          }, { timeout: 20_000 }).toMatchObject({
            switched: true,
            result: JSON.stringify({ view: "Settings", uri, opened: true, accountView }),
          });
          await expect.poll(async () => {
            await drawn(() => undefined);
            return document.querySelector('[data-settings-page="Account"] [role="tab"][aria-selected="true"]')?.textContent;
          }, { timeout: 20_000 }).toMatch(selectedTab);
        }

        await drawn(() => window.dispatchEvent(new CustomEvent("alpha-intent", {
          detail: { uri: "alpha://settings/", claimId: "display-claim", ticket: 20, nonce: "n-20", payloadJson: JSON.stringify({ section: "Display" }) },
        })));
        await expect.poll(async () => {
          await drawn(() => undefined);
          return replies.find((reply) => reply.claimId === "display-claim");
        }, { timeout: 20_000 }).toMatchObject({
          switched: true,
          result: JSON.stringify({ view: "Settings", uri: "alpha://settings/", section: "Display" }),
        });
        await expect.poll(async () => {
          await drawn(() => undefined);
          return document.querySelector('[data-settings-page="Display"]');
        }, { timeout: 20_000 }).not.toBeNull();

        await drawn(() => window.dispatchEvent(new CustomEvent("alpha-intent", {
          detail: { uri: "alpha://settings/", claimId: "updates-claim", ticket: 21, nonce: "n-21", payloadJson: JSON.stringify({ updates: true }) },
        })));
        await expect.poll(async () => {
          await drawn(() => undefined);
          return replies.find((reply) => reply.claimId === "updates-claim");
        }, { timeout: 20_000 }).toMatchObject({
          switched: true,
          result: JSON.stringify({ view: "Settings", uri: "alpha://settings/", updates: true }),
        });
        await expect.poll(async () => {
          await drawn(() => undefined);
          return document.querySelector('[data-settings-page="General"]');
        }, { timeout: 20_000 }).not.toBeNull();

        await drawn(() => window.dispatchEvent(new CustomEvent("alpha-intent", {
          detail: { uri: "alpha://settings/", claimId: "bad-section-claim", ticket: 22, nonce: "n-22", payloadJson: JSON.stringify({ section: "NotASection" }) },
        })));
        await expect.poll(async () => {
          await drawn(() => undefined);
          return replies.find((reply) => reply.claimId === "bad-section-claim");
        }, { timeout: 20_000 }).toMatchObject({
          switched: false,
          errorCode: "SettingsSectionUnavailable",
        });
      } finally {
        await close();
      }
    } finally {
      Reflect.deleteProperty(window, "__alphaPendingAppIntent");
      unplug();
    }

    const overlay = mountOverlayBar("bar");
    overlay.bar.getBoundingClientRect = () => new DOMRect(0, 700, 412, 88);

    try {
      const stopOverlay = watchOverlaySurface(overlay.root);
      expect(overlay.regionUpdates.length).toBe(1);
      expect(JSON.parse(overlay.regionUpdates[0]?.rectsJson ?? "[]")).toEqual([{ left: 0, top: 700, right: 412, bottom: 788 }]);
      expect(overlay.focusUpdates).toEqual([false]);

      overlay.bar.dataset.alphaTyping = "";
      window.dispatchEvent(new Event("resize"));
      expect(overlay.focusUpdates).toEqual([false, true]);

      delete overlay.bar.dataset.alphaTyping;
      window.dispatchEvent(new Event("resize"));
      expect(overlay.focusUpdates).toEqual([false, true, false]);

      overlay.bar.dataset.alphaDetent = "typing";
      window.dispatchEvent(new Event("resize"));
      expect(overlay.focusUpdates).toEqual([false, true, false, true]);
      stopOverlay();
    } finally {
      overlay.cleanup();
    }
  });

  // spec/app/platform/index.md, "Story: Reach the phone's native capabilities"
  it("coalesces rapid overlay DOM mutations onto one animation frame and ignores inner waveform churn", async () => {
    const overlay = mountOverlayBar("sheet");
    const wave = overlay.bar.appendChild(document.createElement("span"));
    let height = 200;
    let layoutReads = 0;
    overlay.bar.getBoundingClientRect = () => {
      layoutReads += 1;
      return new DOMRect(0, 800 - height, 412, height);
    };

    try {
      const stopOverlay = watchOverlaySurface(overlay.root);
      expect(overlay.regionUpdates.length).toBe(1);
      overlay.regionUpdates.length = 0;
      layoutReads = 0;

      for (let i = 1; i <= 20; i += 1) {
        wave.style.transform = `scaleY(${i / 20})`;
        wave.className = `wave-${i}`;
        await Promise.resolve();
      }
      await Effect.runPromise(Effect.sleep("40 millis"));
      expect([layoutReads, overlay.regionUpdates.length]).toEqual([0, 0]);

      for (let i = 1; i <= 20; i += 1) {
        height = 200 + i;
        overlay.bar.style.height = `${height}px`;
        await Promise.resolve();
      }
      await Effect.runPromise(Effect.sleep("40 millis"));
      expect([layoutReads, overlay.regionUpdates.length]).toEqual([1, 1]);
      expect(JSON.parse(overlay.regionUpdates[0]?.rectsJson ?? "[]")).toEqual([{ left: 0, top: 580, right: 412, bottom: 800 }]);
      stopOverlay();
    } finally {
      overlay.cleanup();
    }
  });
});

function mountOverlayBar(detent: string) {
  const regionUpdates: Array<{ readonly rectsJson: string; readonly density: number }> = [];
  const focusUpdates: boolean[] = [];
  const host = globalThis as {
    AlphaOverlayNative?: {
      setTouchableRegions(rectsJson: string, density: number): void;
      setFocusable(focusable: boolean): void;
      dismiss(): void;
      openAppIntent(uri: string, claimId: string, payloadJson: string): boolean;
    };
  };
  const previousBridge = host.AlphaOverlayNative;
  host.AlphaOverlayNative = {
    setTouchableRegions: (rectsJson, density) => { regionUpdates.push({ rectsJson, density }); },
    setFocusable: (focusable) => { focusUpdates.push(focusable); },
    dismiss: () => undefined,
    openAppIntent: () => true,
  };
  const root = document.body.appendChild(document.createElement("main"));
  const bar = root.appendChild(document.createElement("div"));
  bar.dataset.alphaDetent = detent;
  const cleanup = () => {
    root.remove();
    if (previousBridge === undefined) delete host.AlphaOverlayNative;
    else host.AlphaOverlayNative = previousBridge;
  };
  return { root, bar, regionUpdates, focusUpdates, cleanup };
}

describe('Overlay external control banner (spec/app/control/overlay.md, "Story: Approve and stop Alpha in another app")', () => {
  // spec/app/control/overlay.md, "Stop is offered while a lease is active or an operation is under way, and asks the agent to stop, once at a time"
  it("stays hidden when idle, offers the agent's asking, shows Alpha acting, and stops on the owner's tap", async () => {
    const stopReasons: string[] = [];
    let lease = { leaseId: 0, packageName: "", maxOps: 0, usedOps: 0, expiresAtMs: 0, status: "LeaseInactive" };
    let pending: { readonly opId: number } | null = null;
    let leaseRequest: { readonly packageName: string; readonly requestedOp: string; readonly requestedAt: number } | null = null;
    const statePayload = () => ({ tier: "TierAccessibility", lease, pending, leaseRequest, lastResult: "done", killed: false });
    const http = Layer.succeed(HttpClient.HttpClient, HttpClient.make((request) => Effect.sync(() => {
      const pathname = new URL(request.url, "http://agent.test").pathname;
      const body = request.body._tag === "Uint8Array"
        ? JSON.parse(new TextDecoder().decode(request.body.body)) as Record<string, unknown>
        : {};
      const reply = (payload: unknown, status = 200) => HttpClientResponse.fromWeb(
        request,
        new Response(JSON.stringify(payload), { status, headers: { "content-type": "application/json" } }),
      );
      if (pathname === "/api/health") return reply({ ready: true });
      if (pathname === "/api/alpha/control/state") return reply(statePayload());
      if (pathname === "/api/alpha/control/lease") {
        if (leaseRequest === null || body.packageName !== leaseRequest.packageName || body.requestedAt !== leaseRequest.requestedAt) {
          return reply({ error: "LEASE_REQUEST_CHANGED" }, 409);
        }
        lease = { leaseId: 1, packageName: String(body.packageName), maxOps: Number(body.maxOps), usedOps: 0, expiresAtMs: 61_000, status: "LeaseActive" };
        leaseRequest = null;
        return reply({ lease });
      }
      if (pathname === "/api/alpha/control/stop") {
        stopReasons.push(String(body.reason));
        lease = { ...lease, status: "LeaseRevoked" };
        pending = null;
        return reply(statePayload());
      }
      return reply({ error: "not_found" }, 404);
    })));

    const clock = Layer.provideMerge(Layer.effectDiscard(TestClock.setTime(1_000)), TestClock.layer());
    const base = Layer.mergeAll(
      KeyValueStore.layerMemory,
      Layer.provide(install, KeyValueStore.layerMemory),
      Layer.provide(timeOver(Stream.empty), Layer.merge(KeyValueStore.layerMemory, clock)),
      Layer.provide(agentAt("http://agent.test"), http),
      clock,
    );
    const runtime = ManagedRuntime.make(Layer.provideMerge(whole(externalControl), base));
    const host = document.body.appendChild(document.createElement("div"));
    const root = createRoot(host);
    const settled = (done: (state: Overlay) => boolean) => drawn(() => runtime.runPromise(
      Effect.flatMap(Machine, (machine) => Stream.runHead(Stream.filter(machine.changes, (state) => state.control.status !== "Loading" && done(state)))),
    ));
    const polled = async (done: (state: Overlay) => boolean) => {
      await settled(() => true);
      await drawn(() => runtime.runPromise(TestClock.adjust(1_600)));
      await settled(done);
    };
    const button = (label: string) => Array.from(host.querySelectorAll("button")).find((each) => each.textContent === label);

    try {
      await drawn(() => root.render(<ControlBanner runtime={runtime} />));
      await polled((state) => state.control.status === "Loaded");
      expect(host.querySelector("[data-alpha-control-banner], [data-alpha-control-lease-request]")).toBeNull();

      leaseRequest = { packageName: "com.android.chrome", requestedOp: "ui_click", requestedAt: 1_000 };
      await polled((state) => state.shown.asked === "com.android.chrome");
      const description = document.getElementById(button("Approve")?.getAttribute("aria-describedby") ?? "");
      expect(description?.textContent).toContain("Allow Alpha in com.android.chrome");
      expect(description?.textContent).toContain("Up to 40 steps for 5 minutes");
      expect(description?.closest("[data-screen-withheld]")).toBe(host.querySelector("[data-alpha-control-lease-request]"));
      leaseRequest = { packageName: "org.mozilla.firefox", requestedOp: "ui_click", requestedAt: 2_000 };
      await drawn(() => button("Approve")?.click());
      await settled((state) => state.grant.outcome === "Refused" && state.shown.asked === "org.mozilla.firefox");
      expect(host.querySelector("[data-alpha-control-lease-request]")?.textContent).toContain("Alpha could not start in com.android.chrome");
      expect(host.querySelector("[data-alpha-control-lease-request]")?.textContent).toContain("Allow Alpha in org.mozilla.firefox");

      await drawn(() => button("Approve")?.click());
      await settled((state) => state.grant.outcome === "Confirmed");
      expect(host.querySelector("[data-alpha-control-banner]")?.textContent).toContain("Alpha control active in org.mozilla.firefox");
      expect(host.querySelector("[data-alpha-control-banner]")?.textContent).toContain("0/40");

      lease = { ...lease, usedOps: 1 };
      pending = { opId: 1 };
      await polled((state) => state.shown.acting);
      expect(host.querySelector("[data-alpha-control-banner]")?.textContent).toContain("Alpha acting in org.mozilla.firefox");
      expect(host.querySelector("[data-alpha-control-banner]")?.textContent).toContain("1/40");

      await drawn(() => button("Stop")?.click());
      await settled((state) => state.stopping.outcome === "Confirmed");
      expect(host.querySelector("[data-alpha-control-banner]")).toBeNull();
      expect(stopReasons).toEqual(["kill_switch"]);

      leaseRequest = { packageName: "org.mozilla.firefox", requestedOp: "ui_click", requestedAt: 2_500 };
      await polled((state) => state.shown.askedAt === 2_500);
      await drawn(() => button("Approve")?.click());
      await settled((state) => state.shown.leased && state.grant.outcome === "Confirmed");
      leaseRequest = { packageName: "com.android.chrome", requestedOp: "ui_click", requestedAt: 3_000 };
      await polled((state) => !state.shown.acting && state.shown.asked === "com.android.chrome");
      expect(host.querySelector("[data-alpha-control-banner]")?.textContent).toContain("Alpha control active in org.mozilla.firefox");
      expect(host.querySelector("[data-alpha-control-lease-request]")?.textContent).toContain("Allow Alpha in com.android.chrome");
      expect(host.querySelector("[data-alpha-control-banner]")?.hasAttribute("data-screen-withheld")).toBe(true);
      expect(button("Stop")?.hasAttribute("data-screen-withheld")).toBe(true);
      expect(document.getElementById(button("Approve")?.getAttribute("aria-describedby") ?? "")?.textContent)
        .toContain("Up to 40 steps for 5 minutes");
      expect(button("Dismiss")).toBeDefined();
      expect(button("Approve")).toBeDefined();
      await drawn(() => button("Approve")?.click());
      await settled((state) => state.shown.app === "com.android.chrome" && state.grant.outcome === "Confirmed");
      expect(host.querySelector("[data-alpha-control-lease-request]")).toBeNull();
      expect(host.querySelector("[data-alpha-control-banner]")?.textContent).toContain("Alpha control active in com.android.chrome");
      expect(stopReasons).toEqual(["kill_switch"]);
    } finally {
      await drawn(() => root.unmount());
      host.remove();
      await runtime.dispose();
    }
  });
});

describe("Suite-app sibling launch extras, theme pack polarity, and standalone Reminders/Files handoffs", () => {
  it('forwards parsed extras alongside extrasJson when launching sibling suite apps (spec/app/platform/index.md, "Story: Reach the phone\'s native capabilities")', async () => {
    const calls: Array<Record<string, unknown>> = [];
    const unplug = plugIn({
      AlphaDevice: () => ({
        launchSiblingApp: (options: Record<string, unknown>) => {
          calls.push(options);
          return Promise.resolve({ launched: true });
        },
      }),
    });
    try {
      const payload = JSON.stringify({ view: "Browser", action: "open_link", url: "https://example.com", from: "Inbox" });
      expect(await Effect.runPromise(launchSiblingApp("Browser", "alpha://browser/open", payload))).toBe(true);
      expect(await Effect.runPromise(launchSiblingApp("Files", "alpha://files/downloads", "not-json"))).toBe(true);
      expect(calls).toEqual([
        {
          targetPackage: "Browser",
          uri: "alpha://browser/open",
          extras: { view: "Browser", action: "open_link", url: "https://example.com", from: "Inbox" },
          extrasJson: payload,
        },
        {
          targetPackage: "Files",
          uri: "alpha://files/downloads",
          extrasJson: "not-json",
        },
      ]);
    } finally {
      unplug();
    }
  });

  it('preserves active curated OS theme pack polarity across preferences boot and restores preference polarity when cleared (spec/app/settings/preferences.md, "Story: Choose how Alpha looks")', async () => {
    const root = document.documentElement;
    root.dataset.alphaTheme = "tokyo-night";
    root.style.colorScheme = "dark";
    root.classList.toggle("dark", true);
    root.classList.toggle("light", false);
    const opened = await mountStandaloneView("Calendar");
    try {
      expect(root.classList.contains("dark")).toBe(true);
      expect(root.classList.contains("light")).toBe(false);

      delete root.dataset.alphaTheme;
      root.style.removeProperty("color-scheme");
      await drawn(() => window.dispatchEvent(new CustomEvent("alpha-theme-change", { detail: { themeId: null, isDark: false } })));
      await expect.poll(() => root.classList.contains("light"), { timeout: 5_000 }).toBe(true);
      expect(root.classList.contains("dark")).toBe(false);
    } finally {
      delete root.dataset.alphaTheme;
      root.style.removeProperty("color-scheme");
      await opened.close();
    }
  });

  async function dispatchSiblingIntent(
    replies: Array<Record<string, unknown>>, uri: string, claimId: string, ticket: number, payloadJson: string,
  ) {
    await drawn(() => window.dispatchEvent(new CustomEvent("alpha-intent", {
      detail: { uri, claimId, ticket, nonce: claimId, payloadJson },
    })));
    await expect.poll(() => replies.find((entry) => entry.claimId === claimId), { timeout: 20_000 }).toBeDefined();
    return replies.find((entry) => entry.claimId === claimId);
  }

  it('opens a standalone Messages link once in Browser and rejects unsafe links and mismatched routes (spec/app/messages/index.md, "Story: Act on a message")', async () => {
    const replies: Array<Record<string, unknown>> = [];
    const opened = await mountStandaloneView("Browser", recordingContextPlugin(replies));
    try {
      const open = async (ticket: number, url: string, uri = "alpha://browser/open") => {
        const claimId = `message-link-${ticket}`;
        const payloadJson = JSON.stringify({ view: "Browser", action: "open_link", from: "Messages", url });
        return dispatchSiblingIntent(replies, uri, claimId, ticket, payloadJson);
      };
      const url = "https://lumen.example/flows";
      expect(await open(1, url)).toMatchObject({ switched: true });
      const pages = () => [...opened.world.browser.tabs.values()].flatMap((tab) => tab.history);
      await expect.poll(() => pages().filter((entry) => entry === url)).toEqual([url]);
      const before = pages();
      expect(await open(2, "https://user:secret@lumen.example/private")).toMatchObject({ switched: false });
      expect(await open(3, "https://lumen.example/other", "alpha://browser/history")).toMatchObject({ switched: false });
      expect(pages()).toEqual(before);
    } finally {
      await opened.close();
    }
  });

  it('addresses one standalone text without sending or replacing an open draft (spec/app/messages/index.md, "Story: Start a new message")', async () => {
    const replies: Array<Record<string, unknown>> = [];
    const world = { ...scene(), phone: true, image: true };
    const surface = { mode: "app", view: "Messages" } as const;
    const opened = await openOver(fakeWorld(world, { nativePlugins: recordingContextPlugin(replies) }), mountsFor(surface, mounts), { surface, world });
    try {
      const request = async (ticket: number, fields: Record<string, string>) => {
        const claimId = `compose-${ticket}`;
        const payloadJson = JSON.stringify({ view: "Messages", action: "compose", from: "Phone", to: "+12125550100", ...fields });
        return dispatchSiblingIntent(replies, "alpha://messages/compose", claimId, ticket, payloadJson);
      };
      const recipients = () => Array.from(document.querySelectorAll<HTMLButtonElement>("[aria-label='Recipients'] button[value]"), (tag) => tag.value);
      await expect.poll(() => document.querySelector("[data-alpha-messages-header]"), { timeout: 20_000 }).not.toBeNull();
      expect(await request(1, { body: "Unexpected text" })).toMatchObject({ switched: false });
      expect(await request(2, { to: "+12125550100,+15035550110" })).toMatchObject({ switched: false });
      expect(await request(3, { from: "Browser" })).toMatchObject({ switched: false });
      expect(await request(4, {})).toMatchObject({ switched: true, result: JSON.stringify({ view: "Messages", addressed: true }) });
      await expect.poll(recipients).toEqual(["+12125550100"]);
      expect(await request(5, { from: "Contacts", to: "+15035550110" })).toMatchObject({ switched: false });
      expect(recipients()).toEqual(["+12125550100"]);
      expect(world.telephony.sent).toEqual([]);
    } finally {
      await opened.close();
    }
  });

  it('handles standalone Reminders new/lists intents and sibling Browser-to-Files downloads handoff (spec/app/platform/index.md, "Story: Reach the phone\'s native capabilities")', async () => {
    const replies: Array<Record<string, unknown>> = [];
    const nativePlugins = recordingContextPlugin(replies);
    const remOpened = await mountStandaloneView("Reminders", nativePlugins);
    try {
      await drawn(() => window.dispatchEvent(new CustomEvent("alpha-intent", {
        detail: { uri: "alpha://reminders/", claimId: "rem-new", ticket: 1, nonce: "rn-1", payloadJson: JSON.stringify({ reminderForm: "new" }) },
      })));
      await expect.poll(() => replies.find((entry) => entry.claimId === "rem-new"), { timeout: 20_000 }).toMatchObject({
        switched: true,
        result: JSON.stringify({ view: "Reminders", uri: "alpha://reminders/", reminderForm: "new" }),
      });
      await drawn(() => window.dispatchEvent(new CustomEvent("alpha-intent", {
        detail: { uri: "alpha://reminders/", claimId: "rem-lists", ticket: 2, nonce: "rn-2", payloadJson: JSON.stringify({ reminderForm: "lists" }) },
      })));
      await expect.poll(() => replies.find((entry) => entry.claimId === "rem-lists"), { timeout: 20_000 }).toMatchObject({
        switched: true,
        result: JSON.stringify({ view: "Reminders", uri: "alpha://reminders/", reminderForm: "lists" }),
      });
    } finally {
      await remOpened.close();
    }

    const filesOpened = await mountStandaloneView("Files", nativePlugins);
    try {
      await drawn(() => window.dispatchEvent(new CustomEvent("alpha-intent", {
        detail: { uri: "alpha://files/downloads", claimId: "dl-claim", ticket: 3, nonce: "dl-1", payloadJson: JSON.stringify({ view: "Files", section: "downloads" }) },
      })));
      await expect.poll(() => replies.find((entry) => entry.claimId === "dl-claim"), { timeout: 20_000 }).toMatchObject({
        switched: true,
        result: JSON.stringify({ filesPlace: "Downloads" }),
      });
    } finally {
      await filesOpened.close();
    }
  });

  it('still withholds a sensitive Settings page from Ask Alpha when the owner comes back to it (spec/app/settings/index.md, "The carrier identifiers and Phone are sensitive screens, only on a phone")', async () => {
    const contexts: Array<Record<string, unknown> | undefined> = [];
    const settings = await mountStandaloneView("Settings", {
      AlphaContext: () => ({
        publish: (context: Record<string, unknown>) => {
          contexts.push(context);
          return Promise.resolve({ published: true });
        },
        clear: () => {
          contexts.push(undefined);
          return Promise.resolve({ cleared: true });
        },
        replyAction: () => Promise.resolve({ delivered: true }),
      }),
    });
    const carrierPage = { view: "Settings", route: "/carrierpage", sensitive: true };
    try {
      await expect.poll(async () => {
        await drawn(() => undefined);
        return document.querySelector('[data-settings-row="account"]');
      }, { timeout: 20_000 }).not.toBeNull();
      for (const page of ["General", "CarrierPage"] as const) {
        await drawn(() => settings.alpha.runtime.runPromise(Effect.flatMap(Pages.Machine, (pages) => pages.send({ type: "open", page }))));
      }
      await expect.poll(() => contexts.at(-1), { timeout: 20_000 }).toMatchObject(carrierPage);
      await seen(false);
      await expect.poll(() => contexts.at(-1), { timeout: 20_000 }).toBeUndefined();
      const left = contexts.length;
      await seen(true);
      await expect.poll(() => contexts.at(-1), { timeout: 20_000 }).toMatchObject(carrierPage);
      expect(contexts.slice(left).every((context) => context?.sensitive)).toBe(true);
    } finally {
      await settings.close();
    }
  });

  it('forwards Settings sections, Updates, plain Settings, and Reminders lists from Ask Alpha overlay VIEWS handoffs and requires matching receipts (spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about")', async () => {
    const originalUrl = window.location.href;
    window.history.replaceState(null, "", "?surface=overlay");
    const intents: Array<{ readonly uri: string; readonly claimId: string; readonly payload: Record<string, unknown> }> = [];
    const world = { ...scene(), phone: true };
    const nativePlugins = {
      AlphaOverlayHost: () => ({
        setTouchableRegions: () => Promise.resolve(),
        setFocusable: () => Promise.resolve(),
        dismiss: () => Promise.resolve(),
        openAppIntent: ({ uri, claimId, payloadJson }: { readonly uri: string; readonly claimId?: string; readonly payloadJson?: string }) => {
          const parsed = JSON.parse(payloadJson ?? "{}") as Record<string, unknown>;
          intents.push({ uri, claimId: claimId ?? "", payload: parsed });
          const receipt = parsed.section !== undefined ? { section: parsed.section }
            : parsed.updates === true ? { updates: true }
            : parsed.reminderForm !== undefined ? { reminderForm: parsed.reminderForm }
            : { view: parsed.view };
          void Promise.resolve().then(() => {
            window.dispatchEvent(new CustomEvent("alpha-action-result", {
              detail: { claimId: claimId ?? "", switched: true, resultJson: JSON.stringify(receipt) },
            }));
          });
          return Promise.resolve({ opened: true });
        },
      }),
    };
    const opened = await openOver(fakeWorld(world, { nativePlugins }), only("assistant"), { surface: { mode: "overlay" }, world });
    try {
      const chat = assistant.runtime(opened.alpha);
      const clientId = await chat.runPromise(Effect.map(Views, (views) => views.clientId));
      const cases = [
        { viewId: "display", uri: "alpha://settings/", expected: { view: "Settings", section: "Display" } },
        { viewId: "updates", uri: "alpha://settings/", expected: { view: "Settings", updates: true } },
        { viewId: "settings", uri: "alpha://settings/", expected: { view: "Settings", plainSettings: true } },
        { viewId: "reminders", uri: "alpha://reminders/", expected: { view: "Reminders", reminderForm: "lists" } },
      ] as const;
      for (const [index, entry] of cases.entries()) {
        await chat.runPromise(Effect.flatMap(Views, (views) => Effect.gen(function* () {
          const asked = yield* views.begin();
          yield* views.spoken({
            asked,
            handoff: {
              navigationBinding: {
                requestId: `req-${index}`,
                clientId,
                viewId: entry.viewId,
                viewType: "gui",
                installationId: "install-test",
              },
            },
          }, Effect.succeed(true), () => Effect.succeed(true));
        })));
        expect(intents.at(-1)?.uri).toBe(entry.uri);
        expect(intents.at(-1)?.payload).toEqual(entry.expected);
        expect(world.notes.views.filter((step) => step.path === "result").at(-1)?.body.success).toBe(true);
      }
    } finally {
      window.history.replaceState(null, "", originalUrl);
      await opened.close();
    }
  });
});
