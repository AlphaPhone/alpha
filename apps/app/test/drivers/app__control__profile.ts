// spec/app/control/profile.md, "Story: Apply and restore reversible OS profiles while preserving manual edits"
import path from "node:path";
import { pathToFileURL } from "node:url";
import type { Driver, Options } from "../../gen/app__control__profile.conformance.ts";
import type { ProfilePhase, ProfileState, SettingVal } from "../../gen/app__control__profile.ts";

interface ProfileStoreLike {
  readCurrent(keys?: readonly ("dnd_mode" | "screen_timeout_seconds")[]): Readonly<Partial<Record<"dnd_mode" | "screen_timeout_seconds", string>>>;
  manualEdit(key: "dnd_mode" | "screen_timeout_seconds", value: string | undefined): void;
  preview(spec: { readonly profileId: string; readonly displayName: string; readonly targetValues: Readonly<Partial<Record<"dnd_mode" | "screen_timeout_seconds", string>>> }): unknown;
  apply(spec: { readonly profileId: string; readonly displayName: string; readonly targetValues: Readonly<Partial<Record<"dnd_mode" | "screen_timeout_seconds", string>>> }, nowMs: number, durationMs?: number): { readonly receiptId: string };
  restore(receiptId: string): { readonly ok: boolean };
}

interface ProfilesModuleLike {
  readonly ReversibleProfileStore: new (initial?: Readonly<Partial<Record<"dnd_mode" | "screen_timeout_seconds", string>>>) => ProfileStoreLike;
}

function isProfilesModule(value: unknown): value is ProfilesModuleLike {
  return typeof value === "object"
    && value !== null
    && "ReversibleProfileStore" in value
    && typeof (value as { readonly ReversibleProfileStore: unknown }).ReversibleProfileStore === "function";
}

const moduleUrl = pathToFileURL(path.resolve(import.meta.dirname, "../../../agent/src/plugins/control/profiles.ts")).href;
const loaded: unknown = await import(moduleUrl);
if (!isProfilesModule(loaded)) {
  throw new Error(`Expected ReversibleProfileStore export at ${moduleUrl}`);
}
const { ReversibleProfileStore } = loaded;

/** Observable projection shared by spec/app/control/profile.md and ReversibleProfileStore. */
export interface ObservedProfileView {
  readonly phase: ProfilePhase;
  readonly live1: SettingVal;
  readonly live2: SettingVal;
  readonly receiptCount: number;
}

interface Entry {
  readonly store: ProfileStoreLike;
  phase: ProfilePhase;
  lastReceiptId: string | null;
  receiptCount: number;
}

const sessions = new Map<string, Entry>();

function sessionOf(key: string): Entry {
  let found = sessions.get(key);
  if (found === undefined) {
    found = {
      store: new ReversibleProfileStore({ dnd_mode: "ValBase", screen_timeout_seconds: "ValBase" }),
      phase: "ProfileIdle",
      lastReceiptId: null,
      receiptCount: 0,
    };
    sessions.set(key, found);
  }
  return found;
}

function toSettingVal(raw: string | undefined): SettingVal {
  if (raw === "ValProfile" || raw === "ValManual") return raw;
  return "ValBase";
}

function projectProfile(state: ProfileState): ObservedProfileView {
  return {
    phase: state.phase,
    live1: state.live1,
    live2: state.live2,
    receiptCount: state.receiptCount,
  };
}

/** Conformance driver verifying `ReversibleProfileStore` against `spec/app/control/profile.md`. */
export const driver: Driver<ObservedProfileView> = {
  reset: () => {
    sessions.clear();
  },
  dispatch: (key, event) => {
    const entry = sessionOf(key);
    const live = entry.store.readCurrent(["dnd_mode", "screen_timeout_seconds"]);
    const live1 = toSettingVal(live.dnd_mode);
    const live2 = toSettingVal(live.screen_timeout_seconds);
    switch (event.type) {
      case "previewProfile": {
        if (entry.phase === "ProfileApplied") return "refused";
        entry.store.preview({
          profileId: "focus",
          displayName: "Focus",
          targetValues: { dnd_mode: "ValProfile", screen_timeout_seconds: "ValProfile" },
        });
        return "accepted";
      }
      case "applyProfile": {
        if (entry.phase === "ProfileApplied" || (event.target1 === live1 && event.target2 === live2)) {
          return "refused";
        }
        const receipt = entry.store.apply({
          profileId: "focus",
          displayName: "Focus",
          targetValues: { dnd_mode: event.target1, screen_timeout_seconds: event.target2 },
        }, 1_000, 0);
        entry.lastReceiptId = receipt.receiptId;
        entry.receiptCount += 1;
        entry.phase = "ProfileApplied";
        return "accepted";
      }
      case "manualEdit": {
        const current = event.slot === "SlotOne" ? live1 : live2;
        if (event.nextVal === current) return "refused";
        entry.store.manualEdit(event.slot === "SlotOne" ? "dnd_mode" : "screen_timeout_seconds", event.nextVal);
        return "accepted";
      }
      case "restoreProfile": {
        if (entry.phase === "ProfileIdle" || entry.lastReceiptId === null) return "refused";
        const restored = entry.store.restore(entry.lastReceiptId);
        if (!restored.ok) return "refused";
        entry.phase = "ProfileRestored";
        return "accepted";
      }
    }
  },
  observe: (key) => {
    const entry = sessionOf(key);
    const live = entry.store.readCurrent(["dnd_mode", "screen_timeout_seconds"]);
    return {
      phase: entry.phase,
      live1: toSettingVal(live.dnd_mode),
      live2: toSettingVal(live.screen_timeout_seconds),
      receiptCount: entry.receiptCount,
    };
  },
};

/** Conformance options checking multi-key isolation across reversible profile walks. */
export const options: Options<ObservedProfileView> = {
  view: projectProfile,
  keys: ["a", "b"],
  walks: 150,
  steps: 20,
};
