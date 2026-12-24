// spec/app/settings/index.md, "Story: Find a setting and come back"
import type { DataResetPlugin, AndroidRoleStatus, ElizaPasswordsPlugin, ListenerStatus, PasswordEditorInput, PasswordEntrySummary, PasswordsStatus, LaunchTarget, LauncherAppsChange, MirrorChoice, MirrorHistoryRow, MirrorPolicyChange, MirrorStatus, NativeCrashEntry, NoticeRow, SystemFacts, SystemHostPlugin, SystemPlugin, SystemSettingsPage, SystemVolumeStatus, ApprovedJoinResult, ConnectOptions, ConnectivityResult, WiFiNetwork, WiFiPlugin } from "@elizaos/os-bridges";
import type { PasswordProvider, PasswordProviderAction, SavedPaymentCardSummary } from "../../src/platform/systemSettings.vibe";
import type { PermissionState } from "@capacitor/core";
import type { LauncherScene } from "./launcher.ts";
import type { MapsScene } from "./maps.ts";
import { answered, type Faked, plugin, rejection } from "./phone.ts";
import type { Route } from "./routes.ts";

type AppPermission = "camera" | "notifications";
type VolumeReply = SystemVolumeStatus & { muted: boolean; policyAccessRequired?: true };

/** A field as Alpha's `AlphaCarrierSetup` plugin reports one. */
export interface CarrierField { status: "available" | "permission-denied" | "unavailable" | "unsupported" | "not-read"; value?: string }

export interface RecoveryScene {
  retained: number;
  archived: number;
  starts: number;
  readonly tokens: string[];
}

export interface ListenerScene {
  status: ListenerStatus;
  readonly pauseReply: Promise<unknown>;
  /** What the listener answers a turn-off with; unset, it turns off and says so. */
  turnOffReply?: Promise<unknown>;
  openSettings: boolean;
}

/** What the fake phone holds for Settings, and how it behaves; a journey changes it between steps. */
export interface SettingsScene {
  facts: SystemFacts;
  /** The saved level of each of Android's audio streams. */
  volumes: SystemVolumeStatus[];
  alarmMinimum: 0 | 1;
  ringerMode: "normal" | "vibrate" | "silent";
  notificationPolicyAccess: boolean;
  /** The screen's brightness, with each level Alpha set, on a phone whose owner lets Alpha write Android's settings; unset, Alpha may not. */
  screen?: { brightness: number; mode: "manual" | "automatic"; writes: readonly number[] };
  /** Each level Alpha asked Android for, oldest first. */
  readonly volumeAsks: Array<{ stream: string; volume: number }>;
  recovery?: RecoveryScene;
  listener?: ListenerScene;
  readonly localPii: { beforeRead?: () => Promise<void>; readonly toggles: boolean[]; enabled: boolean; available: boolean; loaded: boolean };
  textAsk?: { ticket: number; canReturn: boolean; returned: number[] };
  roles: AndroidRoleStatus[];
  launcher: boolean;
  version: string;
  /** Optional Android build versionCode reported alongside version by getBuildInfo. */
  versionCode?: number;
  /** Whether Android's clock is set to 24 hours. */
  hour24: boolean;
  /** Alpha's own facts of the phone. Android always answers Camera, true or false; unset, it is left out as the journeys read it. */
  hostFacts: { androidRelease: string; systemUpdaterAvailable?: boolean; fieldUpdaterEligible?: boolean; permissions: { Camera?: boolean; Microphone?: boolean; Calendar?: boolean } };
  /** Reads of the phone's facts wait for this before they answer. */
  gate: Promise<unknown>;
  reportGate?: Promise<void>;
  /** Android takes the Home role for Alpha when its dialog closes. */
  grantsHome: boolean;
  readonly opened: string[];
  readonly recoveryAttempts: string[];
  refuseRecovery?: string[];
  readonly copied: string[];
  readonly shared: Array<{ title: string; text: string }>;
  readonly haptics: string[];
  readonly systemBars: boolean[];
  timeoutScalePercent: number;
  refusesCopy: boolean;
  passwordsUnlocked: boolean;
  /** Android's screen-lock prompt is cancelled, so each unlock is refused. */
  refusesUnlock?: boolean;
  /** Android's screen-lock prompt stays up until this settles, and a lock meanwhile refuses its answer. */
  unlockPrompt?: Promise<void>;
  /** Android's password editor gives this instead of saving: the owner backed out of it, or it failed. */
  passwordEditorAnswer?: "cancelled" | "failed";
  readonly passwords: PasswordEntrySummary[];
  readonly passwordEdits: Array<PasswordEditorInput | undefined>;
  readonly passwordRowActions: Array<{ choice: "copy" | "reveal" | "remove"; id: string; revision: number }>;
  readonly paymentCards: SavedPaymentCardSummary[];
  readonly paymentCardEdits: Array<PasswordEditorInput | undefined>;
  readonly matchedLoginOrigins: string[];
  beforeLoginMatch?: (origin: string) => Promise<void>;
  mirror: MirrorStatus;
  readonly mirrorChoices: MirrorChoice[];
  readonly mirrorHistory: MirrorHistoryRow[];
  /** What the phone lists of the notifications out now: Alpha's own, and other apps' while it collects them. */
  readonly mirrorRows: NoticeRow[];
  autofill: PasswordsStatus["autofill"];
  autofillDestination: Awaited<ReturnType<ElizaPasswordsPlugin["openAutofillSettings"]>>["destination"];
  /** What Proton Pass is on this phone. Its `selection` and `autofill` together say which one service Android has (`autofillService`), which is answered for both. */
  passwordProvider?: PasswordProvider;
  readonly permissionRequests: AppPermission[];
  readonly permissionStates: Partial<Record<AppPermission, PermissionState>>;
  readonly permissionReplies: Partial<Record<AppPermission, PermissionState>>;
  crashes: NativeCrashEntry[];
  reset: { status: string; message: string };
  readonly reviews: number[];
  networks: WiFiNetwork[];
  wifiScans: number;
  /** The code Android rejects a scan with, where it refuses one. */
  scanRefusal?: "LOCATION_PERMISSION_REQUIRED" | "LOCATION_DISABLED";
  wifiScanGate?: Promise<unknown>;
  joinAnswer: ApprovedJoinResult["status"];
  readonly joins: ConnectOptions[];
  connectivity: ConnectivityResult;
  /** The notification channels Android holds for Alpha. The journeys' blocked one is no phone's: `alphaChannels` are those Alpha creates. */
  channels: ReadonlyArray<{ id: string; name: string; importance: number; blocked: boolean; groupBlocked: boolean }>;
  carrier: { slots: Array<{ slotIndex: number; imei: CarrierField; simState: CarrierField }>; iccid: CarrierField; eid: CarrierField; refusesSettings?: boolean; beforeRead?: () => Promise<void> };
  /** Each Google consent Alpha's host kept to launch the agent with, oldest first: one told again unchanged is kept once, as `AlphaAgentService.keep` does. */
  readonly consents: Array<{ gmailChanges: boolean; calendarEdits: boolean; driveChanges: boolean }>;
  /** How many times Alpha told the host a consent at all, kept or not. */
  told: number;
  /** Whether the host refuses each consent it is told, keeping what it had, as when Android cannot save it. */
  refusesConsent: boolean;
  /** What the host waits for before it answers a consent, as when a restart of the agent is slow. */
  consentGate: Promise<void>;
  /** What Android answers a Clock handoff with; unset, it refuses the call as a phone without the method does. */
  clockAnswer?: "opened" | "failed" | "unavailable" | "denied" | "unknown";
}

/** The channels a fresh Alpha creates: its agent service's two, the mail notices' one and the Workflow ones of the notifications host. Their ids are opaque to the page. */
export const alphaChannels: SettingsScene["channels"] = [
  { id: "opaque-agent", name: "Alpha assistant", importance: 2, blocked: false, groupBlocked: false },
  { id: "opaque-agent-alerts", name: "Alpha alerts", importance: 2, blocked: false, groupBlocked: false },
  { id: "opaque-mail", name: "New Gmail messages", importance: 3, blocked: false, groupBlocked: false },
  { id: "opaque-workflow-steps", name: "Workflow updates", importance: 3, blocked: false, groupBlocked: false },
  { id: "opaque-workflow-approvals", name: "Workflow approvals", importance: 4, blocked: false, groupBlocked: false },
];

export function settingsScene(): SettingsScene {
  return {
    facts: { wifiEnabled: true, mobileDataEnabled: false, locationEnabled: true, batteryPercent: 80, charging: true, interruptionFilter: "all" },
    volumes: [
      { stream: "music", current: 10, max: 25 }, { stream: "ring", current: 5, max: 7 }, { stream: "alarm", current: 4, max: 7 },
      { stream: "notification", current: 5, max: 7 }, { stream: "system", current: 5, max: 7 }, { stream: "voiceCall", current: 4, max: 7 },
    ],
    alarmMinimum: 0, ringerMode: "normal", notificationPolicyAccess: true, volumeAsks: [],
    localPii: { toggles: [], enabled: true, available: true, loaded: false },
    roles: [
      { role: "home", androidRole: "android.app.role.HOME", held: false, holders: ["com.android.launcher3"], available: true },
      { role: "assistant", androidRole: "android.app.role.ASSISTANT", held: false, holders: [], available: true },
    ],
    launcher: true, version: "1.4.0",
    hostFacts: { androidRelease: "16", permissions: { Microphone: false, Calendar: true } },
    passwordsUnlocked: false, passwords: [], passwordEdits: [], passwordRowActions: [],
    paymentCards: [], paymentCardEdits: [], matchedLoginOrigins: [],
    mirror: { revision: "policy-1", enabled: false, paused: false, accessGranted: true, connected: true, history: false, historyUnavailable: false, apps: [] },
    mirrorChoices: [{ packageName: "example.reader", label: "News reader" }], mirrorHistory: [], mirrorRows: [],
    autofill: { supported: true, selected: "none" }, autofillDestination: "autofill-picker",
    passwordProvider: { installation: "absent", selection: "none", support: "available" },
    channels: [{ id: "opaque-reminders", name: "Reminders", importance: 0, blocked: true, groupBlocked: false }],
    permissionRequests: [], permissionStates: {}, permissionReplies: {},
    gate: Promise.resolve(), hour24: false, grantsHome: true, opened: [], recoveryAttempts: [], copied: [], refusesCopy: false, shared: [], haptics: [], systemBars: [], timeoutScalePercent: 100,
    crashes: [], reset: { status: "cancelled", message: "Nothing was reset." }, reviews: [],
    networks: [{ ssid: "home", bssid: "00:11:22:33:44:55", rssi: -50, frequency: 2412, capabilities: "[WPA2-PSK-CCMP]", secured: true, security: "wpa2" }],
    wifiScans: 0,
    joinAnswer: "connected", joins: [], connectivity: { online: true, validated: true, captivePortal: false, ssid: "home" }, consents: [], told: 0, refusesConsent: false, consentGate: Promise.resolve(),
    carrier: {
      slots: [{ slotIndex: 0, imei: { status: "available", value: "356938035643809" }, simState: { status: "available", value: "Ready" } }, { slotIndex: 1, imei: { status: "permission-denied" }, simState: { status: "available", value: "No SIM" } }],
      iccid: { status: "permission-denied" }, eid: { status: "available", value: "89049032000000000000000000000001" },
    },
  };
}

const page = (scene: SettingsScene, name: string) => {
  scene.opened.push(name);
  return Promise.resolve();
};

/** Fake agent routes serving `/api/alpha/privacy/local-pii` over `scene.localPii`. */
export function localPiiRoutes(scene: SettingsScene): Route[] {
  return [
    (request, url) => {
      if (url.pathname !== "/api/alpha/privacy/local-pii") return undefined;
      if (request.method === "GET") {
        const response = Response.json({
          enabled: scene.localPii.enabled,
          loaded: scene.localPii.loaded,
          available: scene.localPii.available,
        });
        return scene.localPii.beforeRead?.().then(() => response) ?? response;
      }
      if (request.method === "POST") {
        return request.json().then((raw) => {
          const body = raw as { enabled?: unknown };
          if (typeof body.enabled !== "boolean") return Response.json({ error: "INVALID_ENABLED" }, { status: 400 });
          scene.localPii.toggles.push(body.enabled);
          scene.localPii.enabled = body.enabled;
          const loaded = body.enabled && scene.localPii.available;
          scene.localPii.loaded = loaded;
          return Response.json(
            { enabled: body.enabled, loaded, available: scene.localPii.available },
            { status: scene.localPii.available ? 200 : 503 },
          );
        });
      }
      return undefined;
    },
  ];
}

/**
 * `SystemPlugin.java`, the `ElizaSystem` plugin, as far as Home and Settings ask it: Home's apps, opening one or its
 * info page, the shade and how Alpha is presented, from `home`; the phone's facts, roles and pages, from `scene`.
 */
export function elizaSystem(home: LauncherScene, scene: SettingsScene): Faked {
  return plugin<SystemPlugin & SystemHostPlugin & {
    getBatteryStatus(): Promise<unknown>;
    setStreamLevel(options: Parameters<SystemPlugin["setVolume"]>[0]): Promise<VolumeReply>;
    setStreamMuted(options: { stream: SystemVolumeStatus["stream"]; muted: boolean }): Promise<VolumeReply>;
  }, { launcherAppsChanged: LauncherAppsChange }>((emit) => {
    home.changed = () => emit("launcherAppsChanged", { reason: "changed" });
    const known = (target: LaunchTarget) => target.packageName === "ai.alphacompute.alphaphone" || home.apps.some((app) => app.packageName === target.packageName);
    const readVolume = (held: SystemVolumeStatus) => ({
      ...held, current: held.stream === "ring" && scene.ringerMode !== "normal" ? 0 : held.current,
    });
    const setVolume: SystemPlugin["setVolume"] = ({ stream, volume }) => {
      const held = scene.volumes.find((one) => one.stream === stream);
      if (held === undefined) return Promise.reject(rejection("unsupported"));
      scene.volumeAsks.push({ stream, volume });
      held.current = Math.min(held.max, Math.max(stream === "alarm" ? scene.alarmMinimum : 0, volume));
      return Promise.resolve({ ...held });
    };
    const deviceSettings = () => ({
      brightness: scene.screen?.brightness ?? 128 / 255, brightnessMode: scene.screen?.mode ?? "manual" as const, canWriteSettings: scene.screen !== undefined, volumes: scene.volumes.map(readVolume),
    });
    return {
      listLauncherApps: () => (home.unlisted ? Promise.reject(rejection("failed")) : Promise.resolve({ apps: home.apps })),
      launchApp(target) {
        home.opened.push(target.packageName);
        const refused = home.refusing.get(target.packageName) ?? (known(target) ? undefined : "not-installed");
        return refused === undefined ? Promise.resolve() : Promise.reject(rejection(refused));
      },
      resolveDefaultApp: () => Promise.resolve({ role: "dial", available: false }),
      openDefaultApp: () => Promise.resolve(),
      getStatus: async () => {
        await scene.gate;
        return { packageName: "ai.alphacompute.alphaphone", roles: scene.roles.map((role) => ({ ...role })) };
      },
      requestRole: ({ role }) => {
        if (role === "home" && scene.grantsHome) scene.roles = scene.roles.map((one) => (one.role === "home" ? { ...one, held: true, holders: ["ai.alphacompute.alphaphone"] } : one));
        return Promise.resolve({ role, held: scene.grantsHome, resultCode: scene.grantsHome ? -1 : 0 });
      },
      openSettings: () => page(scene, "home"),
      openNetworkSettings: () => page(scene, "network"),
      getDeviceSettings: () => Promise.resolve(deviceSettings()),
      setScreenBrightness: ({ brightness }) => {
        if (scene.screen === undefined) return Promise.reject(rejection("unsupported"));
        scene.screen = { brightness, mode: "manual", writes: [...scene.screen.writes, brightness] };
        return Promise.resolve(deviceSettings());
      },
      setVolume: async (request) => readVolume(await setVolume(request)),
      async setStreamLevel(request) {
        const changed = await setVolume(request);
        if (changed.stream === "ring" && changed.current > 0 && scene.ringerMode === "silent") {
          if (!scene.notificationPolicyAccess) return { ...readVolume(changed), muted: true, policyAccessRequired: true };
          scene.ringerMode = "normal";
        }
        const observed = readVolume(changed);
        return { ...observed, muted: observed.current === 0 };
      },
      setStreamMuted({ stream, muted }) {
        const held = scene.volumes.find((one) => one.stream === stream);
        if (held === undefined) return Promise.reject(rejection("unsupported"));
        if (stream === "alarm" && muted && scene.alarmMinimum > 0) return Promise.resolve({ ...held, muted: false });
        if (stream === "ring") {
          const wanted = muted ? "silent" : "normal";
          if (scene.ringerMode !== wanted && !scene.notificationPolicyAccess) {
            return Promise.resolve({ ...readVolume(held), muted: scene.ringerMode === "silent", policyAccessRequired: true });
          }
          scene.ringerMode = wanted;
        }
        held.current = muted ? 0 : Math.max(1, held.current);
        return Promise.resolve({ ...held, muted });
      },
      setFlashlight: () => Promise.resolve({ available: false, enabled: false }),
      openWriteSettings: () => page(scene, "write-settings"),
      openDisplaySettings: () => page(scene, "display"),
      openSoundSettings: () => page(scene, "sound"),
      getBatteryStatus: async () => {
        await scene.gate;
        const { batteryPercent: percent, charging, plugged, powerSave } = scene.facts;
        return { percent, ...(charging === undefined ? {} : { charging }), ...(plugged === undefined ? {} : { plugged }), ...(powerSave === undefined ? {} : { powerSave }) };
      },
      getSystemFacts: async (options) => {
        if (options?.field === "battery") {
          const { batteryPercent, charging, plugged, powerSave } = scene.facts;
          return {
            ...(batteryPercent === undefined ? {} : { batteryPercent }),
            ...(charging === undefined ? {} : { charging }),
            ...(plugged === undefined ? {} : { plugged }),
            ...(powerSave === undefined ? {} : { powerSave }),
          };
        }
        if (options?.field !== undefined) return { [options.field]: scene.facts[options.field] };
        await (scene.reportGate ?? scene.gate);
        return { ...scene.facts };
      },
      openSettingsPage: ({ page: asked }: { page: SystemSettingsPage }) => {
        scene.opened.push(asked);
        return Promise.resolve({ status: "opened", page: asked, specific: asked !== "mobile" });
      },
      openNotificationShade() {
        home.shades += 1;
        const shade = home.shade;
        return shade === "silent" ? new Promise(() => {}) : Promise.resolve({ status: shade });
      },
      getBuildInfo: () => Promise.resolve({
        launcher: home.launcher && scene.launcher,
        version: scene.version,
        ...(scene.versionCode === undefined ? {} : { versionCode: scene.versionCode }),
      }),
      getLaunchInfo: () => Promise.resolve({ assistant: home.assistant }),
      getLocaleInfo: () => Promise.resolve({ locale: "en-US", hour24: scene.hour24 }),
      openAppInfo(target) {
        home.infos.push(target.packageName);
        scene.opened.push(`app-info ${target.packageName}`);
        return known(target) ? Promise.resolve() : Promise.reject(rejection("not-installed"));
      },
      openClock: ({ action }) => {
        scene.opened.push(`clock ${action}`);
        return scene.clockAnswer === undefined ? Promise.reject(rejection("unsupported")) : Promise.resolve({ action, status: scene.clockAnswer, message: "" });
      },
      crashLog: () => Promise.resolve({ entries: scene.crashes.map((entry) => ({ ...entry })), exitHistory: true }),
      recordRendererFailure: () => Promise.resolve(),
      clearCrashLog: () => {
        scene.crashes = [];
        return Promise.resolve();
      },
    };
  });
}

/** The `ElizaReset` plugin: Android's review answers only that nothing was reset. */
export function elizaReset(scene: SettingsScene): Faked {
  return plugin<DataResetPlugin>(() => ({
    review: () => {
      scene.reviews.push(scene.reviews.length + 1);
      return Promise.resolve({ ...scene.reset });
    },
  }));
}

/** The `ElizaWiFi` plugin: a scan of the scene's networks and Android's approval of a join. */
export function elizaWiFi(scene: SettingsScene): Faked {
  return plugin<WiFiPlugin>(() => ({
    checkPermissions: () => Promise.resolve({ location: "granted" }),
    requestPermissions: () => Promise.resolve({ location: "granted" }),
    getCapabilities: () => Promise.resolve({ sdk: 35, approvedJoin: true, internetPanel: true }),
    openInternetPanel: () => page(scene, "internet"),
    getWifiState: () => Promise.resolve({ enabled: true, connected: scene.connectivity.ssid !== undefined, rssi: -50 }),
    getConnectedNetwork: () => {
      const current = scene.connectivity.ssid === undefined ? undefined : scene.networks.find((n) => n.ssid === scene.connectivity.ssid);
      return Promise.resolve({ network: current ? { ...current } : null });
    },
    listAvailableNetworks: async () => {
      scene.wifiScans += 1;
      await scene.wifiScanGate;
      if (scene.scanRefusal !== undefined) throw Object.assign(new Error("Android refused the Wi-Fi scan"), { code: scene.scanRefusal });
      return { networks: scene.networks.map((network) => ({ ...network })) };
    },
    connectToNetwork: () => Promise.resolve({ success: false }),
    disconnectFromNetwork: () => Promise.resolve({ success: true }),
    getConnectivity: () => Promise.resolve({ ...scene.connectivity }),
    addNetworkWithApproval: (options) => {
      scene.joins.push(options);
      return Promise.resolve({ status: scene.joinAnswer });
    },
  }));
}

/** `AlphaDevicePlugin.setAgentGoogleConsent`, which hands the consent to `AlphaAgentService` for the agent's next launch. */
export function alphaAgentConsent(scene: SettingsScene) {
  return {
    setAgentGoogleConsent: async (consent: { gmailChanges: boolean; calendarEdits: boolean; driveChanges: boolean; expectedCredentialId?: string }) => {
      scene.told += 1;
      await scene.consentGate;
      if (scene.refusesConsent) throw new Error("Agent consent could not be saved");
      const kept = scene.consents.at(-1);
      if (kept?.gmailChanges !== consent.gmailChanges || kept?.calendarEdits !== consent.calendarEdits || kept?.driveChanges !== consent.driveChanges) {
        scene.consents.push({ gmailChanges: consent.gmailChanges, calendarEdits: consent.calendarEdits, driveChanges: consent.driveChanges });
      }
    },
  };
}

/** Alpha's own `AlphaCarrierSetup` plugin, which reads only when asked; `roles` says which of Android's calling roles Alpha holds. */
export function alphaCarrierSetup(scene: SettingsScene, image: boolean, roles: () => { readonly sms: boolean; readonly dialer: boolean }): Faked {
  const field = (value: string): CarrierField => ({ status: "available", value });
  const role = (held: boolean) => field(held ? "held" : "not-held");
  return () => ({
    read: () => (scene.carrier.beforeRead?.() ?? Promise.resolve()).then(() => ({
      status: "ready", aospImage: image, canChooseSms: image && !roles().sms, smsRole: role(roles().sms), dialerRole: role(roles().dialer), eid: { status: "not-read" },
      hardware: {
        manufacturer: field("Google"), model: field("Pixel 9"), device: field("tokay"), android: field(scene.hostFacts.androidRelease), baseband: field("g5400c-250130-250331-B-13302564"),
      },
      slots: scene.carrier.slots,
      subscriptions: { status: "available", items: [{
        subscriptionId: 1, embedded: true, slotIndex: 0, defaultData: true, carrier: field("Carrier"), name: field("Carrier"), iccid: scene.carrier.iccid,
        operator: field("Carrier"), operatorCode: field("310260"), dataState: field(scene.facts.mobileDataEnabled === true ? "Connected" : "Disconnected"),
        networkType: field("5G NR"), dataEnabled: field(scene.facts.mobileDataEnabled === true ? "On" : "Off"), roaming: field("Not roaming"),
      }] },
    })),
    readEid: () => Promise.resolve(scene.carrier.eid),
    openSettings: async ({ page: target }: { page: string }) => {
      if (scene.carrier.refusesSettings) throw new Error("Unsupported carrier settings page.");
      await page(scene, target);
      return { status: "opened", page: target, specific: true };
    },
  });
}


/** The qualified image listener's status, stop receipts and explicit native settings handoff. */
export function elizaSense(scene: SettingsScene, listener: ListenerScene): Faked {
  return () => ({
    status: () => Promise.resolve(listener.status),
    pause: () => listener.pauseReply,
    turnOff: () => {
      if (listener.turnOffReply !== undefined) return listener.turnOffReply;
      listener.status = { available: true, state: "OFF", label: "Off", consented: false, listening: false, microphoneOpen: false };
      return Promise.resolve({ ...listener.status, saved: true });
    },
    openSettings: async () => {
      if (listener.openSettings) await page(scene, "sense-settings");
      return { opened: listener.openSettings };
    },
  });
}

/** Android's autofill status and provider picker through the native Passwords bridge. */
export function elizaPasswords(scene: SettingsScene): Faked {
  let locks = 0;
  const checkEditor = () => {
    if (!scene.passwordsUnlocked) throw rejection("locked");
    if (scene.passwordEditorAnswer === "failed") throw rejection("failed");
    if (scene.passwordEditorAnswer === "cancelled") return { status: "cancelled" as const };
    return undefined;
  };
  const check = (choice: "copy" | "reveal" | "remove", id: string, revision: number | undefined) => {
    if (!scene.passwordsUnlocked) throw rejection("locked");
    const index = scene.passwords.findIndex((entry) => entry.id === id && entry.revision === revision);
    if (revision === undefined || index < 0) throw rejection("conflict");
    scene.passwordRowActions.push({ choice, id, revision });
    return index;
  };
  const selected = () => {
    const service = autofillService(scene);
    return service === "proton" ? "other" : service;
  };
  return () => ({
    status: () => Promise.resolve<PasswordsStatus>({ available: true, locked: !scene.passwordsUnlocked, unlockRemainingMs: scene.passwordsUnlocked ? 60000 : 0, unlockSeconds: 60, biometric: false, autofill: { ...scene.autofill, selected: selected() } }),
    unlock: async (): ReturnType<ElizaPasswordsPlugin["unlock"]> => {
      const before = locks;
      await scene.unlockPrompt;
      if (scene.refusesUnlock || locks !== before) throw rejection("cancelled");
      scene.passwordsUnlocked = true;
      return { unlocked: true, unlockRemainingMs: 60000 };
    },
    lock: (): ReturnType<ElizaPasswordsPlugin["lock"]> => {
      locks += 1;
      scene.passwordsUnlocked = false;
      return Promise.resolve({ locked: true });
    },
    list: (): ReturnType<ElizaPasswordsPlugin["list"]> => answered(() => {
      if (!scene.passwordsUnlocked) throw rejection("locked");
      return { entries: structuredClone(scene.passwords) };
    }),
    reveal: ({ id, expectedRevision }: Parameters<ElizaPasswordsPlugin["reveal"]>[0]): ReturnType<ElizaPasswordsPlugin["reveal"]> => answered(() => {
      check("reveal", id, expectedRevision);
      return { shown: true, hidesAfterMs: 30_000 };
    }),
    copy: ({ id, expectedRevision }: Parameters<ElizaPasswordsPlugin["copy"]>[0]): ReturnType<ElizaPasswordsPlugin["copy"]> => answered(() => {
      check("copy", id, expectedRevision);
      return { copied: true, clearsAfterMs: 30_000 };
    }),
    remove: ({ id, expectedRevision }: Parameters<ElizaPasswordsPlugin["remove"]>[0]): ReturnType<ElizaPasswordsPlugin["remove"]> => answered(() => {
      scene.passwords.splice(check("remove", id, expectedRevision), 1);
      return { removed: true };
    }),
    openEditor: ({ entryId, expectedRevision }: Partial<PasswordEditorInput>): ReturnType<ElizaPasswordsPlugin["openEditor"]> => answered(() => {
      const declined = checkEditor();
      if (declined) return declined;
      if (entryId === undefined && expectedRevision === undefined) {
        scene.passwordEdits.push(undefined);
        scene.passwords.push({ id: "entry-new", label: "New account", username: "owner", updatedAt: 1000, revision: 1,
          bindings: [{ kind: "web", facet: "https://other.test", display: "other.test" }] });
        return { status: "saved", id: "entry-new", revision: 1 };
      }
      if (entryId === undefined || expectedRevision === undefined) throw rejection("invalid");
      scene.passwordEdits.push({ entryId, expectedRevision });
      const found = scene.passwords.find(({ id }) => id === entryId);
      if (!found || found.revision !== expectedRevision) throw rejection("conflict");
      found.label = "Updated account";
      found.revision += 1;
      return { status: "saved", id: found.id, revision: found.revision };
    }),
    openAutofillSettings: async (): ReturnType<ElizaPasswordsPlugin["openAutofillSettings"]> => {
      await page(scene, scene.autofillDestination);
      return { status: "opened", destination: scene.autofillDestination };
    },
    listCards: () => answered(() => {
      if (!scene.passwordsUnlocked) throw rejection("locked");
      return { cards: structuredClone(scene.paymentCards) };
    }),
    openCardEditor: ({ entryId, expectedRevision }: Partial<PasswordEditorInput> = {}) => answered(() => {
      const declined = checkEditor();
      if (declined) return declined;
      if (entryId === undefined && expectedRevision === undefined) {
        scene.paymentCardEdits.push(undefined);
        scene.paymentCards.push({
          id: "card-new", revision: 1, label: "Personal Visa", brand: "Visa", last4: "4242",
          cardholderName: "Alpha Owner", expiryMonth: 12, expiryYear: 2029, billingZip: "94107", updatedAt: 1000,
        });
        return { status: "saved" as const, id: "card-new", revision: 1 };
      }
      if (entryId === undefined || expectedRevision === undefined) throw rejection("invalid");
      scene.paymentCardEdits.push({ entryId, expectedRevision });
      const found = scene.paymentCards.find(({ id }) => id === entryId);
      if (!found || found.revision !== expectedRevision) throw rejection("conflict");
      const updated: SavedPaymentCardSummary = { ...found, label: "Updated Visa", revision: found.revision + 1 };
      scene.paymentCards.splice(scene.paymentCards.indexOf(found), 1, updated);
      return { status: "saved" as const, id: updated.id, revision: updated.revision };
    }),
    removeCard: ({ id, expectedRevision }: { id: string; expectedRevision?: number }) => answered(() => {
      if (!scene.passwordsUnlocked) throw rejection("locked");
      const idx = scene.paymentCards.findIndex((card) => card.id === id && card.revision === expectedRevision);
      if (expectedRevision === undefined || idx < 0) throw rejection("conflict");
      scene.paymentCards.splice(idx, 1);
      return { removed: true };
    }),
    matchingLogin: async ({ origin }: { origin: string }) => {
      const matched = scene.matchedLoginOrigins.includes(origin);
      await scene.beforeLoginMatch?.(origin);
      return { matched };
    },
    redactKnownSecrets: ({ text }: { text: string }) => Promise.resolve({
      redacted: text,
      replacementCount: 0,
    }),
  });
}

/** The one autofill service Android has, which `PasswordsPlugin.status` and `PasswordProviderSupport.status` both read: none without autofill, Alpha where it is chosen, else the one Proton Pass's `selection` names. */
function autofillService({ passwordProvider: proton, autofill }: SettingsScene) {
  if (autofill.supported === false) return "none";
  return autofill.selected === "this-app" || proton === undefined || proton.selection === "none" ? autofill.selected : proton.selection;
}

/** Proton Pass as `PasswordProviderSupport.status` answers it. */
function passwordProvider(scene: SettingsScene): PasswordProvider | undefined {
  const service = autofillService(scene);
  return scene.passwordProvider && {
    ...scene.passwordProvider,
    selection: service === "this-app" ? "other" : service,
    support: scene.autofill.supported === false ? "unavailable" : scene.passwordProvider.support,
  };
}

/** The Android-only Settings and device methods exposed by AlphaDevice. */
export function settingsHost(scene: SettingsScene, location: MapsScene) {
  const permissionState = (permission: AppPermission) => scene.permissionStates[permission] ??
    (permission === "camera" && scene.hostFacts.permissions.Camera ? "granted" : "denied");
  return {
    settingsFacts: () => Promise.resolve({ ...scene.hostFacts, locationAccess: location.allowed === "granted" ? location.precision : "denied" }),
    openHomeRecovery: async ({ route }: { route: string }) => {
      const target = route === "Chooser" ? "home" : route === "DefaultApps" ? "default-apps" : route === "AndroidSettings" ? "system" : undefined;
      if (!target || !scene.roles.some((role) => role.role === "home" && role.available && role.held)) throw rejection("Not Home");
      scene.recoveryAttempts.push(target);
      if (scene.refuseRecovery?.includes(target)) throw rejection("Unavailable");
      await page(scene, target);
      return { status: "opened" };
    },
    diagnosticsFacts: () => Promise.resolve({ androidRelease: scene.hostFacts.androidRelease, version: scene.version, launcher: scene.launcher, ...(scene.versionCode === undefined ? {} : { versionCode: scene.versionCode }) }),
    haptic: ({ kind }: { kind: string }) => {
      scene.haptics.push(kind);
      return Promise.resolve();
    },
    recommendedTimeout: ({ baseMs }: { baseMs: number }) => Promise.resolve({ timeoutMs: Math.round((baseMs * scene.timeoutScalePercent) / 100) }),
    setSystemBarAppearance: ({ dark }: { dark: boolean }) => {
      scene.systemBars.push(dark);
      return Promise.resolve();
    },
    accessPermissionStatus: ({ permission }: { permission: AppPermission }) => Promise.resolve({ state: permissionState(permission) }),
    requestAccessPermission: ({ permission }: { permission: AppPermission }) => {
      const state = permissionState(permission);
      if (state === "prompt" || state === "prompt-with-rationale") {
        scene.permissionRequests.push(permission);
        scene.permissionStates[permission] = scene.permissionReplies[permission] ?? state;
      }
      return Promise.resolve({ state: permissionState(permission) });
    },
    passwordProviderStatus: () => Promise.resolve(passwordProvider(scene)),
    openPasswordProvider: async ({ action }: { action: PasswordProviderAction }) => {
      await page(scene, `password-provider ${action}`);
      return { status: "opened", destination: action === "settings" ? "provider-picker" : "external" };
    },
    textAsk: () => Promise.resolve({ ticket: scene.textAsk?.ticket ?? 0 }),
    closeTextAsk: ({ ticket }: { ticket: number }) => {
      const visit = scene.textAsk;
      const closed = visit?.ticket === ticket && visit.canReturn;
      if (closed) {
        visit.returned.push(ticket);
        visit.ticket = 0;
      }
      return Promise.resolve({ closed });
    },
    copyText: ({ text }: { text: string }) => {
      if (scene.refusesCopy) return Promise.reject(new Error("Clipboard unavailable"));
      scene.copied.push(text);
      return Promise.resolve();
    },
    shareText: ({ title, text }: { title: string; text: string }) => {
      scene.shared.push({ title, text });
      return Promise.resolve({ status: "opened" });
    },
    openSettings: async ({ page: target }: { page: string }) => {
      if (target === "field-system-update" && scene.hostFacts.fieldUpdaterEligible !== true) {
        throw rejection("Field updater unavailable");
      }
      if (target === "system-update" && scene.hostFacts.systemUpdaterAvailable !== true) {
        throw rejection("System update settings unavailable");
      }
      await page(scene, target);
      return { status: "opened", specific: target === "all-files" || target === "system-update" || target === "field-system-update" };
    },
  };
}

/** The phone's notification delivery and the Android page for an exact channel. */
export function elizaNotices(scene: SettingsScene): Faked {
  return () => ({
    status: () => Promise.resolve({
      appEnabled: true, permissionGranted: true, interruption: "all", scope: "alpha-phone",
      channels: scene.channels.map((channel) => ({ ...channel })),
    }),
    mirrorStatus: () => Promise.resolve({ ...scene.mirror }),
    list: () => Promise.resolve({ items: structuredClone(scene.mirrorRows), scope: "alpha-phone" }),
    openChannelSettings: async ({ id }: { id: string }) => {
      if (!scene.channels.some((channel) => channel.id === id)) throw rejection("This notification channel is no longer available");
      await page(scene, `channel ${id}`);
      return { status: "opened" };
    },
    crossAppStatus: () => Promise.resolve(structuredClone(scene.mirror)),
    notificationApps: () => Promise.resolve({ apps: structuredClone(scene.mirrorChoices) }),
    setNotificationPolicy: (requested: MirrorPolicyChange) => answered(() => {
      if (requested.expectedRevision !== scene.mirror.revision) throw rejection("changed");
      const { enabled, history, apps } = requested;
      const pinned = apps?.map(({ packageName, preview }) => {
        const verified = scene.mirrorChoices.find((choice) => choice.packageName === packageName);
        if (!verified) throw rejection("unavailable");
        return { ...verified, preview, available: true };
      });
      scene.mirror = {
        ...scene.mirror, revision: scene.mirror.revision + "-next",
        enabled: enabled ?? scene.mirror.enabled, history: history ?? scene.mirror.history, apps: pinned ?? scene.mirror.apps,
      };
      scene.mirrorHistory.splice(0);
      return structuredClone(scene.mirror);
    }),
    resumeCrossApp: ({ expectedRevision }: { expectedRevision: string }) => answered(() => {
      if (expectedRevision !== scene.mirror.revision) throw rejection("changed");
      scene.mirror.paused = false;
      return structuredClone(scene.mirror);
    }),
    notificationHistory: () => Promise.resolve({ items: structuredClone(scene.mirrorHistory) }),
    clearNotificationHistory: ({ expectedRevision }: { expectedRevision: string }) => answered(() => {
      if (expectedRevision !== scene.mirror.revision) throw rejection("changed");
      scene.mirrorHistory.splice(0);
    }),
    openNotificationAccess: async () => {
      await page(scene, "notification-access");
      return { status: "opened" };
    },
  });
}

/** Licence notices as a test answers the shipped notices file with them. */
export const notices = [
  { name: "effect", version: "4.1.1", license: "MIT", text: "MIT License", flags: [] },
  { name: "react", version: "19.2.0", license: "MIT", text: "MIT License", flags: [] },
  { name: "mediabunny", version: "1.0.0", license: "MPL-2.0", text: "Mozilla Public License", flags: ["copyleft-weak"], obligations: [{ flag: "copyleft-weak", note: "Check this component’s attribution." }] },
];
