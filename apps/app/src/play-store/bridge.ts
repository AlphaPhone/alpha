// spec/app/playStore/index.md, "Story: Install Sandboxed Google Play in strict verified order"
import { Capacitor } from "@capacitor/core";
import type { PlayPackage } from "../../gen/app__playStore.ts";
import { plugin } from "../platform/index.vibe";

/** Structured status returned by the native `AlphaPlayBridge` plugin. */
export interface PlayBridgeStatus {
  readonly gmsCompatReady: boolean;
  readonly gsfInstalled: boolean;
  readonly gmsInstalled: boolean;
  readonly storeInstalled: boolean;
  readonly googlePrivAppGrants: number;
  readonly sandboxedInDataApp: boolean;
}

/** Outcome of verifying the Sandboxed Google Play release manifest. */
interface PlayVerifyOutcome {
  readonly ok: boolean;
  readonly googlePrivAppGrants: number;
}

/** Outcome of staging and auditing one Google Play package. */
interface PlayInstallOutcome {
  readonly ok: boolean;
  readonly sandboxedInDataApp: boolean;
  readonly googlePrivAppGrants: number;
}

/** Outcome of removing sandboxed Google Play user apps. */
interface PlayUninstallOutcome {
  readonly ok: boolean;
}

/** Port bridging the Play Store state machine to native `AlphaPlayBridge` or browser fallback. */
export interface PlayStorePort {
  status(): Promise<PlayBridgeStatus>;
  verifyRelease(): Promise<PlayVerifyOutcome>;
  installPackage(pkg: PlayPackage): Promise<PlayInstallOutcome>;
  uninstallSuite(): Promise<PlayUninstallOutcome>;
}

interface NativePlayPackagePayload {
  readonly installed?: boolean;
}

interface NativePlayResponse {
  readonly ok?: boolean;
  readonly gmsCompatReady?: boolean;
  readonly googlePrivAppGrants?: number;
  readonly sandboxedInDataApp?: boolean;
  readonly packages?: {
    readonly gsf?: NativePlayPackagePayload;
    readonly gms?: NativePlayPackagePayload;
    readonly store?: NativePlayPackagePayload;
  };
}

interface NativePlayPlugin {
  status(): Promise<NativePlayResponse>;
  verifyRelease(options?: Record<string, unknown>): Promise<NativePlayResponse>;
  installPackage(options: { readonly packageName: string }): Promise<NativePlayResponse>;
  uninstallSuite(): Promise<NativePlayResponse>;
}

const PACKAGE_BY_SPEC: Readonly<Record<PlayPackage, string>> = {
  PkgGsf: "com.google.android.gsf",
  PkgGms: "com.google.android.gms",
  PkgStore: "com.android.vending",
};

const UNAVAILABLE_STATUS: PlayBridgeStatus = {
  gmsCompatReady: false,
  gsfInstalled: false,
  gmsInstalled: false,
  storeInstalled: false,
  googlePrivAppGrants: 0,
  sandboxedInDataApp: true,
};

function toStatus(raw: NativePlayResponse | undefined): PlayBridgeStatus {
  if (!raw) return UNAVAILABLE_STATUS;
  return {
    gmsCompatReady: Boolean(raw.gmsCompatReady),
    gsfInstalled: Boolean(raw.packages?.gsf?.installed),
    gmsInstalled: Boolean(raw.packages?.gms?.installed),
    storeInstalled: Boolean(raw.packages?.store?.installed),
    googlePrivAppGrants: typeof raw.googlePrivAppGrants === "number" ? Math.max(0, raw.googlePrivAppGrants) : 0,
    sandboxedInDataApp: raw.sandboxedInDataApp !== false,
  };
}

/** Fail-closed fallback bridge when running in a browser or non-AOSP environment without GmsCompat. */
export function unavailablePlayStorePort(): PlayStorePort {
  return {
    status: () => Promise.resolve(UNAVAILABLE_STATUS),
    verifyRelease: () => Promise.resolve({ ok: false, googlePrivAppGrants: 0 }),
    installPackage: () => Promise.resolve({ ok: false, sandboxedInDataApp: true, googlePrivAppGrants: 0 }),
    uninstallSuite: () => Promise.resolve({ ok: false }),
  };
}

/** Live bridge delegating to Android `AlphaPlayBridge` when present, failing closed otherwise. */
export function createLivePlayStorePort(): PlayStorePort {
  if (!Capacitor.isNativePlatform() || !Capacitor.isPluginAvailable("AlphaPlayBridge")) {
    return unavailablePlayStorePort();
  }
  const bridge = plugin<NativePlayPlugin>("AlphaPlayBridge");
  return {
    async status() {
      return toStatus(await bridge.status());
    },
    async verifyRelease() {
      const response = await bridge.verifyRelease({});
      return {
        ok: Boolean(response.ok),
        googlePrivAppGrants: typeof response.googlePrivAppGrants === "number" ? Math.max(0, response.googlePrivAppGrants) : 0,
      };
    },
    async installPackage(pkg) {
      const response = await bridge.installPackage({ packageName: PACKAGE_BY_SPEC[pkg] });
      return {
        ok: Boolean(response.ok),
        sandboxedInDataApp: response.sandboxedInDataApp !== false,
        googlePrivAppGrants: typeof response.googlePrivAppGrants === "number" ? Math.max(0, response.googlePrivAppGrants) : 0,
      };
    },
    async uninstallSuite() {
      const response = await bridge.uninstallSuite();
      return { ok: Boolean(response.ok) };
    },
  };
}
