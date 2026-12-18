// spec/app/settings/index.md, "Story: Find a setting and come back"; spec/app/settings/index.md, "Story: Reach what another area owns"; spec/app/settings/facts.md, "Story: See what the phone says"; spec/app/settings/android.md, "Story: Change what only Android can change"; spec/app/shell/index.md, "On the launcher the first page of Settings and of Workflows draws no Back, and Android's Back still leaves it"; spec/app/settings/android.md, "Home and General offer to enable system updates only on a phone with a qualified updater"
import {
  Banner,
  Button,
  ConfirmDialog,
  ListGroup,
  ListRow,
  Spinner,
  type SettingsAccess,
  type SettingsAccessWord,
  SettingsAboutPage,
  SettingsActivityPage,
  type SettingsActivityPageProps,
  SettingsAndroidRow,
  type SettingsAndroidStart,
  type SettingsAndroidTarget,
  type SettingsAndroidTold,
  SettingsAppPage,
  type SettingsAppPageProps,
  SettingsBatteryPage,
  SettingsDeveloperPage,
  type SettingsDeviceRead,
  SettingsDisplayPage,
  SettingsFactRow,
  type SettingsFactReading,
  SettingsGeneralPage,
  type SettingsGeneralPageProps,
  SettingsLayerPage,
  SettingsCarrierPage,
  type SettingsNeighbour,
  SettingsNotificationsPage,
  SettingsPage,
  type SettingsPageName,
  SettingsPermissionsPage,
  SettingsPhonePage,
  type SettingsPreferencesNoticeProps,
  SettingsPrivacyPage,
  type SettingsPrivacyPageProps,
  type SettingsResetNoticeProps,
  type SettingsRoleRowProps,
  type SettingsShare,
  SettingsSoundPage,
  SettingsTopPage,
  type SettingsTextSizePickerProps,
} from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import { ExternalLink, Smartphone } from "lucide-react";
import type { MailBackgroundStatus } from "@elizaos/plugin-inbox-client";
import { type ReactNode, type RefCallback, use, useCallback, useMemo, useState } from "react";
import * as Records from "../../gen/app__account__records.ts";
import { useMachine as useRecords } from "../../gen/app__account__records.react.ts";
import type { Machine as RecordsMachine } from "../../gen/app__account__records.effect.vibe";
import type * as ActivityGen from "../../gen/app__settings__activity.ts";
import { useMachine as useActivity } from "../../gen/app__settings__activity.react.ts";
import type { Machine as ActivityMachine } from "../../gen/app__settings__activity.effect.vibe";
import type * as AndroidGen from "../../gen/app__settings__android.ts";
import { useMachine as useAndroid } from "../../gen/app__settings__android.react.ts";
import type { Machine as AndroidMachine } from "../../gen/app__settings__android.effect.vibe";
import * as FactsGen from "../../gen/app__settings__facts.ts";
import { useMachine as useFacts } from "../../gen/app__settings__facts.react.ts";
import type { Machine as FactsMachine } from "../../gen/app__settings__facts.effect.vibe";
import type * as PrefsGen from "../../gen/app__settings__preferences.ts";
import { useMachine as usePrefs } from "../../gen/app__settings__preferences.react.ts";
import { canSetAskFirst, Machine as PrefsMachine } from "../../gen/app__settings__preferences.effect.vibe";
import type * as ResetGen from "../../gen/app__settings__reset.ts";
import { useMachine as useReset } from "../../gen/app__settings__reset.react.ts";
import type { Machine as ResetMachine } from "../../gen/app__settings__reset.effect.vibe";
import {
  type Neighbour, type Page, type Settings as Pages, enabled as pagesAllow, focus as focusPlace,
  goBack as backState, open as openPage, openPrivacyNotifications, parent, passwordPage, row as placeOn,
} from "../../gen/app__settings.ts";
import { useMachine as usePages, useMachineSelector as usePagesValue } from "../../gen/app__settings.react.ts";
import type { Machine as PagesMachine } from "../../gen/app__settings.effect.vibe";
import { useMachine as useDeveloper } from "../../gen/app__settings__developer.react.ts";
import type { Machine as DeveloperMachine } from "../../gen/app__settings__developer.effect.vibe";
import type { Machine as ShellMachine } from "../../gen/app__shell.effect.vibe";
import { suiteScreenConfirmation, suiteScreenDestination } from "../assistant/suite-web-screen.ts";
import { bindPreferenceReview } from "../assistant/screen-control.vibe";
import { StandaloneView } from "../surface.ts";
import { useMachine as useLayers, useMachineSelector as useLayersValue } from "../../gen/app__shell__layers.react.ts";
import { Machine as LayersMachine } from "../../gen/app__shell__layers.effect.vibe";
import { type Layers as LayersState, listed, pageInert, top } from "../../gen/app__shell__layers.ts";
import type { Alpha } from "../runtime/ui.tsx";
import { isIOS, type Device, type SystemSettings } from "../platform/index.vibe";
import { type Readable, shallow, useStore, useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import type { Time } from "../runtime/index.vibe";
import { useMachine as useListener } from "../../gen/app__voice__listener.react.ts";
import type { Machine as ListenerMachine } from "../../gen/app__voice__listener.effect.vibe";
import type { Machine as SessionMachine } from "../../gen/app__account__session.effect.vibe";
import type { Machine as LocalPiiMachine } from "../../gen/app__settings__localPii.effect.vibe";
import type { Machine as PaymentCardsMachine } from "../../gen/app__settings__paymentCards.effect.vibe";
import { ListenerControls } from "./ListenerControls.tsx";
import { LocalPiiControls } from "./LocalPiiControls.tsx";
import { PaymentCardsSection } from "./PaymentCardsSection.tsx";
import type { AccessSurface } from "../startup/settingsAccess.vibe";
import { AccessReview } from "../startup/SettingsAccess.tsx";
import { AppBack } from "../shell/ui.tsx";
import { closeLayer, openLayer } from "../shell/index.vibe";
import { Layers, Over, Under } from "../shell/ui.tsx";
import { AccountStatus } from "../account/index.tsx";
import { accountLayer } from "../account/profile.vibe";
import { systemUpdaterShelf } from "../update/updates.vibe";
import { CalendarAccount, type CalendarConnection } from "./calendar.vibe";
import type { PasswordProviderShelf } from "./passwords.vibe";
import { displayPreferencePress, type DisplayPreference } from "./preferences.vibe";
import { PasswordEntries } from "./PasswordEntries.tsx";
import { ProtonPass } from "./ProtonPass.tsx";
import { InboxNotices } from "../inbox/notices.vibe";
import type * as BrowserAlerts from "../../gen/app__notices__browserAlerts.effect.vibe";
import { useMachine as useBrowserAlerts } from "../../gen/app__notices__browserAlerts.react.ts";
import { From } from "../runtime/index.vibe";

/** What every Settings page reads: where the owner is, the phone's facts, the hand-overs to Android, the preferences, the reset and the developer tools. */
export type SettingsRuntime = ManagedRuntime.ManagedRuntime<PagesMachine | CalendarAccount | FactsMachine | PasswordProviderShelf | AccessSurface | ActivityMachine | RecordsMachine | AndroidMachine | PrefsMachine | ResetMachine | DeveloperMachine | ListenerMachine | LocalPiiMachine | PaymentCardsMachine | SessionMachine | ShellMachine | LayersMachine | Time | Device | SystemSettings | InboxNotices | BrowserAlerts.Machine, unknown>;

/** What the frame gives each page: the runtime, Alpha's places, and the props every page shares. */
export interface PageProps {
  readonly runtime: SettingsRuntime;
  readonly alpha: Alpha;
  readonly common: Common;
}

/** The props every page of Settings shares: the way back, the rows below, Android's pages and where the owner was. */
export interface Common {
  readonly onBack?: () => void;
  readonly generalBack?: RefCallback<HTMLButtonElement>;
  readonly generalOpen?: SettingsGeneralPageProps["generalOpen"];
  readonly privacyBack?: RefCallback<HTMLButtonElement>;
  readonly privacyOpen?: (row: number) => RefCallback<HTMLButtonElement> | undefined;
  readonly privacyChild?: SettingsPrivacyPageProps["privacyChild"];
  readonly privacyNotifications?: RefCallback<HTMLButtonElement>;
  readonly actions?: ReactNode;
  readonly onOpen: (page: SettingsPageName) => void;
  readonly onHandOver: (neighbour: SettingsNeighbour) => void;
  readonly starting?: SettingsAndroidStart;
  readonly onAndroid: (start: SettingsAndroidStart) => void;
  readonly told?: SettingsAndroidTold;
  readonly place: number;
  readonly onPlace: (row: number) => void;
}

const pageNames: Record<Exclude<Page, "BrowserPasswordsPage" | "CarrierInfoPage" | "PrivacyNotifications">, SettingsPageName> = {
  Top: "top", General: "general", Display: "display", Sound: "sound", Notifications: "notifications", Battery: "battery",
  NetworkPage: "network", CarrierPage: "carrier", PhonePage: "phone", Privacy: "privacy", Permissions: "permissions",
  InboxApp: "inbox", CalendarApp: "calendar", PasswordsPage: "passwords",
  About: "about", Activity: "activity", Licences: "licences", Developer: "developer", Problems: "problems",
};
const pagesNamed = Object.fromEntries(Object.entries(pageNames).map(([page, name]) => [name, page])) as Record<SettingsPageName, Page>;
const thinSettings: Readonly<Partial<Record<Page, string>>> = {
  Top: "settings-top", General: "settings-general", Display: "settings-display", Sound: "settings-sound",
  Battery: "settings-battery", Notifications: "settings-notifications", About: "settings-about",
};
const privacyLayer = "settings-privacy";
const privacyNotificationsLayer = "settings-privacy-notifications";
const navigationPanels: Readonly<Partial<Record<Page, { readonly layer: string; readonly title: string }>>> = {
  Top: { layer: "settings-top", title: "Settings" },
  General: { layer: "settings-general", title: "General" },
  Display: { layer: "settings-display", title: "Display" },
  NetworkPage: { layer: "settings-network", title: "Network" },
  CarrierPage: { layer: "settings-carrier", title: "Carrier & SIM setup" },
  PhonePage: { layer: "settings-phone", title: "Phone" },
  Permissions: { layer: "settings-app-permissions", title: "App permissions" },
  PrivacyNotifications: { layer: privacyNotificationsLayer, title: "Notifications" },
  InboxApp: { layer: "settings-privacy-inbox", title: "Inbox" },
  CalendarApp: { layer: "settings-privacy-calendar", title: "Calendar" },
  Privacy: { layer: privacyLayer, title: "Privacy" },
};

const neighbourNames: Record<Neighbour, SettingsNeighbour> = {
  AccountAndPlan: "account-and-plan", GoogleAndEmail: "google-and-email", CalendarAccount: "calendar-account",
  NotificationCollection: "notification-collection", Listener: "listener", Conversations: "conversations", RestartDetails: "restart-details", CalendarBackups: "calendar-backups",
};
const neighboursNamed = Object.fromEntries(Object.entries(neighbourNames).map(([neighbour, name]) => [name, neighbour])) as Record<SettingsNeighbour, Neighbour>;

const targetNames: Record<Exclude<AndroidGen.Target, "SystemUpdate" | "FieldSystemUpdate">, SettingsAndroidTarget> = {
  AndroidHome: "android-home", AccountsSync: "accounts-sync", WifiNetworks: "wifi-networks", BluetoothDevices: "bluetooth-devices",
  MobileNetworks: "mobile-networks", AirplaneMode: "airplane-mode", ScreenLock: "screen-lock", DefaultApps: "default-apps",
  PasswordAutofill: "password-autofill", DisplaySettings: "display-settings", Brightness: "brightness", SoundSettings: "sound-settings", DoNotDisturb: "do-not-disturb",
  BatterySaver: "battery-saver", AlphaAlerts: "alpha-alerts", AlertChannel: "alert-channel", NotificationAccess: "notification-access",
  AppPermissions: "app-permissions", PhotoPermissions: "photo-permissions", AllFilesAccess: "all-files-access",
  LocationSettings: "location-settings", InternetPanel: "internet-panel", SimCards: "sim-cards", AccessPointNames: "access-point-names",
  AboutPhone: "about-phone", DeveloperOptions: "developer-options",
};
const targetsNamed = Object.fromEntries(Object.entries(targetNames).map(([target, name]) => [name, target])) as Record<SettingsAndroidTarget, AndroidGen.Target>;

const toldWords: Record<AndroidGen.Told, SettingsAndroidTold | undefined> = { Silent: undefined, SaidNearby: "nearby", SaidUnavailable: "unavailable", SaidNoAnswer: "no-answer" };

const accessNames: Record<FactsGen.Access, SettingsAccess> = {
  CameraAccess: "camera", MicrophoneAccess: "microphone", LocationAccess: "location", CalendarAccess: "calendar", PhotosAccess: "photos", FilesAccess: "files", NotificationsAccess: "notifications",
};
const accessWords: Record<FactsGen.AccessWord, SettingsAccessWord> = { AccessWaiting: "waiting", AccessUnavailable: "unavailable", Allowed: "allowed", Approximate: "approximate", Off: "off" };
const roleWords: Record<FactsGen.RoleWord, SettingsRoleRowProps["word"]> = {
  RoleWaiting: "waiting", RoleUnavailable: "unavailable", NotOnThisPhone: "not-on-this-phone", HeldByAlpha: "alpha", HeldByAnother: "another", NotHeldByAlpha: "not-alpha",
};

const themeNames: Record<PrefsGen.Theme, "system" | "light" | "dark"> = { System: "system", Light: "light", Dark: "dark" };
const themesNamed = { system: "System", light: "Light", dark: "Dark" } as const satisfies Record<"system" | "light" | "dark", PrefsGen.Theme>;
const noticeNames: Record<PrefsGen.Notice, SettingsPreferencesNoticeProps["notice"] | undefined> = {
  Quiet: undefined, NotSaved: "not-saved", SizeNotConfirmed: "size-not-confirmed", SizeUnavailable: "size-unavailable", NotRecovered: "not-recovered",
};
const shareNames: Record<PrefsGen.Share, SettingsShare> = {
  AgentLocation: "agent-location",
  BrowserPage: "browser-page",
  GmailChanges: "gmail-changes",
  CalendarEdits: "calendar-edits",
  DriveChanges: "drive-changes",
  TelegramContext: "telegram-context",
  SlackContext: "slack-context",
  SignalContext: "signal-context",
};
const sharesNamed = Object.fromEntries(Object.entries(shareNames).map(([share, name]) => [name, share])) as Record<SettingsShare, PrefsGen.Share>;

const saidNames: Record<ResetGen.Said, SettingsResetNoticeProps["said"] | undefined> = {
  Quiet: undefined, EraseUnavailable: "erase-unavailable",
};

const loading = (timed: { readonly read: { readonly status: string } }) => timed.read.status === "Loading";

const phoneOf = (pages: Pages | undefined) => pages?.phone;
const developmentOf = (pages: Pages | undefined) => pages?.development ?? false;
const imageOf = (pages: Pages | undefined) => pages?.image ?? false;
const pageOf = (pages: Pages | undefined) => pages?.page;
const reviewAll = { type: "reviewAllAccess" } as const;
const openNotifications = { type: "openPrivacyNotifications" } as const;
const mayReviewAll = (pages: Pages | undefined) => pages !== undefined && pagesAllow(pages, reviewAll);
const mayOpenNotifications = (pages: Pages | undefined) => pages !== undefined && pagesAllow(pages, openNotifications);
const heldUnder = (layers: LayersState | undefined) => layers === undefined ? undefined : pageInert(layers);

/** Where the account sheet is: undefined while it is not listed, true on top, false under another layer. */
const accountAt = (layers: LayersState | undefined) => layers === undefined || !listed(layers, accountLayer) ? undefined : top(layers).id === accountLayer;

/** What the frame of Settings draws from the pages: the page, its depth, the row focused there, which a list drawn again gives focus back to, and what the build and phone are. */
const sameFrame = (before: Pages | undefined, after: Pages | undefined) => before === after || (before !== undefined && after !== undefined
  && before.page === after.page && before.places.length === after.places.length && before.places.at(-1) === after.places.at(-1) && before.phone === after.phone && before.development === after.development);
const whole = (pages: Pages | undefined) => pages;

/** What the frame of Settings draws from the facts: whether the microphone may be on and whether the last read failed. */
const frameFacts = (facts: FactsGen.Facts | undefined) => facts && {
  micMayBeOn: facts.grants.some((grant) => grant.access === "MicrophoneAccess" && (grant.grant === "Granted" || grant.grant === "Limited")),
  failed: facts.read.read.status === "Failed",
};

/** What the frame of Settings draws from Android's pages: the start in flight, its ticket, and what Android last said. */
const frameAndroid = (android: AndroidGen.Android | undefined) => android && { starting: loading(android.start), ticket: android.start.read.ticket, target: android.target, channel: android.channel, told: android.told };
const useFrameAndroid = (runtime: SettingsRuntime) => useAndroid(runtime, frameAndroid, shallow);
const useFrameFacts = (runtime: SettingsRuntime) => useFacts(runtime, frameFacts, shallow);

const collectionWords = { paused: "Paused", "no access": "No access", waiting: "Waiting" } as const;

const sounds: Record<string, string> = { all: "Off", priority: "Priority only", alarms: "Alarms only", none: "On" };

/** What the phone said about one fact, in the words and state the row shows. */
function reading(facts: FactsGen.Facts | undefined, fact: FactsGen.Fact): SettingsFactReading {
  if (facts === undefined) return { word: "waiting" };
  const word = FactsGen.word(facts, fact);
  if (word === "Waiting") return { word: "waiting" };
  if (word === "Unavailable") return { word: "unavailable" };
  const value = facts.reported.find((one) => one.fact === fact)?.value ?? "";
  if (value === "on") return { word: "reported", value: "On", status: "ok" };
  if (value === "paused" || value === "no access" || value === "waiting") return { word: "reported", value: collectionWords[value], status: "warn" };
  if (value === "some off") return { word: "reported", value: "Some off", status: "warn" };
  if (value === "off") return { word: "reported", value: "Off", status: "off" };
  if (fact === "Sound") return { word: "reported", value: sounds[value] ?? value };
  if (fact === "Battery") return { word: "reported", value: value.endsWith(" charging") ? `${value.replace(" charging", "")}%, charging` : `${value}%` };
  return { word: "reported", value };
}

/** Each access as the phone last said, never allowed where it did not say. */
function grants(facts: FactsGen.Facts | undefined): Record<SettingsAccess, SettingsAccessWord> {
  const all = Object.keys(accessNames) as FactsGen.Access[];
  return Object.fromEntries(all.map((access) => [accessNames[access], facts === undefined ? "waiting" : accessWords[FactsGen.accessWord(facts, access)]])) as Record<SettingsAccess, SettingsAccessWord>;
}

/** How the phone's read of the device preferences stands. */
function deviceRead(prefs: PrefsGen.Preferences): SettingsDeviceRead {
  const status = prefs.document.read.status;
  return status === "Loaded" ? "loaded" : status === "Failed" ? "failed" : "reading";
}

/** Manage a Settings ConfirmDialog's open state, shell DialogLayer registration, and Back handler. */
export function useConfirmDialogLayer(alpha: Alpha, layerId: string) {
  const asking = useLayersValue(alpha.runtime, useCallback((layers: LayersState | undefined) => layers !== undefined && listed(layers, layerId), [layerId]));
  const closeDialog = useCallback(() => {
    alpha.taking(`layer:${layerId}`, () => Promise.resolve(false));
    void alpha.runtime.runPromiseExit(closeLayer(layerId));
  }, [alpha, layerId]);
  const openDialog = useCallback(() => {
    alpha.taking(`layer:${layerId}`, () => {
      closeDialog();
      return Promise.resolve(true);
    });
    return alpha.runtime.runPromiseExit(openLayer(layerId, "DialogLayer", true));
  }, [alpha, layerId, closeDialog]);
  return { asking, openDialog, closeDialog };
}

/** The device preferences as the Privacy and Inbox pages show and change them, each change offered exactly when the rules allow it. */
function useDevice(runtime: SettingsRuntime, alpha: Alpha) {
  const { state, can, send } = useTimed(runtime, usePrefs);
  const { asking, openDialog, closeDialog } = useConfirmDialogLayer(alpha, "settings-recover-confirm");
  if (!state) return undefined;
  const read = deviceRead(state);
  const offer = <E extends PrefsGen.Event>(event: (value: boolean) => E) => (value: boolean) => {
    if (can(event(value), "Owner")) void send(event(value), From.owner);
  };
  const recover = { type: "recover", at: untimed } as const;
  return {
    preferences: state,
    read,
    askFirst: read !== "loaded" || state.askFirst,
    images: read === "loaded" && state.images,
    shares: Object.fromEntries(state.shares.map((share) => [shareNames[share], true])) as Partial<Record<SettingsShare, boolean>>,
    saving: loading(state.saving),
    recovering: loading(state.recovering),
    onAskFirstChange: offer((askFirst) => ({ type: "setAskFirst", askFirst, at: untimed })),
    onImagesChange: offer((images) => ({ type: "setImages", images, at: untimed })),
    onShareChange: (share: SettingsShare, on: boolean) => offer((value) => ({ type: "setShare", share: sharesNamed[share], on: value, at: untimed }))(on),
    onRecover: can(recover, "Owner") ? () => void openDialog() : undefined,
    recovery: (
      <ConfirmDialog screen="asks"
        open={asking && can(recover, "Owner")}
        title="Recover device settings?"
        confirmLabel="Recover"
        destructive
        onConfirm={() => {
          closeDialog();
          if (can(recover, "Owner")) void send(recover, From.owner);
        }}
        onCancel={closeDialog}
      >
        Resets review, Inbox images, and sharing to defaults.
      </ConfirmDialog>
    ),
  };
}

const themeSummaries: Record<PrefsGen.Theme, string> = { System: "System theme", Light: "Light theme", Dark: "Dark theme" };

/** Settings' first page; on the launcher it has no Back (spec/app/shell/index.md). */
function Top({ runtime, alpha, common }: PageProps) {
  const phone = usePagesValue(runtime, phoneOf) ?? false;
  const development = usePagesValue(runtime, developmentOf);
  const current = usePagesValue(runtime, pageOf);
  const listener = useListener(runtime).state;
  const prefs = usePrefs(runtime).state;
  const facts = useFacts(runtime).state;
  const generalSummary = useMemo(() => {
    if (!prefs) return undefined;
    const parts = [themeSummaries[prefs.theme]];
    if (prefs.size !== 100 && ([75, 115, 130, 150] as readonly number[]).includes(prefs.size)) parts.push(`${prefs.size}% text`);
    if (prefs.legible) parts.push("High legibility");
    return parts.join(" · ");
  }, [prefs]);
  const privacySummary = useMemo(() => {
    if (!prefs || prefs.document.read.status !== "Loaded") return undefined;
    const ask = prefs.askFirst ? "Ask before acting" : "Act without asking";
    const shares = prefs.shares.length === 0 ? "Sharing off" : prefs.shares.length === 1 ? "1 share on" : `${prefs.shares.length} shares on`;
    return `${ask} · ${shares}`;
  }, [prefs]);
  const version = reading(facts, "Versions");
  const aboutSummary = version.word === "reported" && version.value.trim() !== "" ? version.value : undefined;
  return (
    <SettingsTopPage {...common} leading={current === "Top" ? <AppBack alpha={alpha} firstPage /> : undefined} onPhone={phone}
      privacyRef={common.privacyOpen}
      developer={development} accountDetail={<AccountStatus alpha={alpha} />}
      generalSummary={generalSummary} privacySummary={privacySummary} aboutSummary={aboutSummary}
      micMayBeOn={listener?.mayBeOn}
      onHandOver={(neighbour) => neighbour === "listener" ? common.onAndroid({ target: "android-home" }) : common.onHandOver(neighbour)} />
  );
}

function browserAlertReading(state: BrowserAlerts.Alerts | undefined): SettingsFactReading {
  if (!state || state.phase === "Reading") return { word: "waiting" };
  if (state.status === "Unavailable") return { word: "unavailable" };
  return state.status === "Enabled" ? { word: "reported", value: "On", status: "ok" } : { word: "reported", value: "Off", status: "off" };
}

// spec/app/settings/reset.md, "Erase all data, on the phone, asks the phone to show its disclosure and check the device credential, one review at a time"; spec/app/settings/facts.md, "Set as Home is offered when the newest answer reported a Home role that Alpha can take and does not hold, one request at a time"; spec/app/settings/android.md, "Each Android page is offered on the Settings page it belongs to"
function General({ runtime, alpha, common }: PageProps) {
  const onPhone = usePagesValue(runtime, phoneOf) ?? false;
  const image = usePagesValue(runtime, imageOf);
  const { state: facts, can, send } = useTimed(runtime, useFacts);
  const android = useTimed(runtime, useFrameAndroid);
  const reset = useTimed(runtime, useReset);
  const browserAlerts = useBrowserAlerts(runtime).state;
  const prefs = useTimed(runtime, usePrefs).state;
  const updaterShelf = useMemo(() => alpha.runtime.runSync(systemUpdaterShelf), [alpha.runtime]);
  const updateAction = useStore(updaterShelf);
  const request = { type: "requestHome", at: untimed } as const;
  const erase = { type: "erase", at: untimed, onPhone } as const;
  const systemUpdate = { type: "handOff", page: "General", target: updateAction === "EnableSystemUpdates" ? "FieldSystemUpdate" : "SystemUpdate", channel: "", at: untimed } as const;
  const androidBusy = android.state?.starting ?? false;
  const startingSystemUpdate = androidBusy && android.state?.target === systemUpdate.target;
  const updateSlot = alpha.slot("settings/update");
  const updates = onPhone && updateAction !== "NoSystemUpdate" ? (
    <>
      {updateSlot}
      <ListGroup aria-label="System updates">
        <ListRow
          title={updateAction === "EnableSystemUpdates" ? "Enable system updates" : "System update"}
          leading={<Smartphone aria-hidden />}
          trailing={startingSystemUpdate ? <Spinner size="sm" label="Opening" /> : <ExternalLink role="img" aria-label={updateAction === "EnableSystemUpdates" ? "Opens Android's installer" : "Opens in Android settings"} className="size-4" />}
          onClick={() => { if (android.can(systemUpdate)) void android.send(systemUpdate); }}
          disabled={androidBusy || !android.can(systemUpdate)}
        />
      </ListGroup>
    </>
  ) : updateSlot;
  return (
    <SettingsGeneralPage
      {...common}
      wifi={reading(facts, "Wifi")}
      bluetooth={reading(facts, "Bluetooth")}
      mobileData={reading(facts, "MobileData")}
      theme={prefs ? themeNames[prefs.theme] : undefined}
      alerts={onPhone ? reading(facts, "Alerts") : browserAlertReading(browserAlerts)}
      image={image}
      onPhone={onPhone}
      showCarrier={!isIOS()}
      reviewing={reset.state !== undefined && loading(reset.state.review)}
      onErase={reset.can(erase, "Owner") ? () => void reset.send(erase, From.owner) : undefined}
      said={reset.state ? saidNames[reset.state.said] : undefined}
      home={facts ? roleWords[FactsGen.roleWord(facts, facts.home)] : undefined}
      assistant={facts ? roleWords[FactsGen.roleWord(facts, facts.assistant)] : undefined}
      requestingHome={facts !== undefined && loading(facts.request)}
      onRequestHome={can(request) ? () => void send(request) : undefined}
      updates={updates}
    />
  );
}

// spec/app/settings/preferences.md, "Story: Choose how Alpha looks"; spec/app/settings/preferences.md, "Story: Make the text larger or smaller"
function Display({ runtime, common }: PageProps) {
  const onPhone = usePagesValue(runtime, phoneOf) ?? false;
  const { state, can, send } = useTimed(runtime, usePrefs);
  if (!state) return null;
  const sizeRead = state.sizing.read.status;
  const settled = (sizeRead === "Loaded" || sizeRead === "Failed") && !loading(state.keeping);
  const size = ([75, 100, 115, 130, 150] as const).find((percent) => percent === state.size) ?? 0;
  const choose = (event: PrefsGen.Event) => {
    if (can(event, "Owner")) void send(event, From.owner);
  };
  const choiceRef = (choice: DisplayPreference) => (element: HTMLButtonElement | null) => {
    if (!element) return;
    const witness = choice.type === "chooseTheme" ? choice.theme : String(choice.percent);
    return suiteScreenConfirmation(element, witness, (press, current) => runtime.runPromise(displayPreferencePress(choice, press, current)));
  };
  return (
    <SettingsDisplayPage
      {...common}
      backRef={common.generalBack}
      settled={settled}
      onPhone={onPhone}
      theme={themeNames[state.theme]}
      keeping={loading(state.keeping)}
      onChooseTheme={(theme) => choose({ type: "chooseTheme", theme: themesNamed[theme], at: untimed })}
      themeChoiceRef={(theme) => choiceRef({ type: "chooseTheme", theme: themesNamed[theme], at: untimed })}
      legible={state.legible}
      onLegibleChange={(legible) => choose({ type: "setLegible", legible, at: untimed })}
      size={size satisfies SettingsTextSizePickerProps["size"]}
      sizing={loading(state.sizing)}
      onChooseSize={(percent) => choose({ type: "chooseSize", percent, at: untimed })}
      sizeChoiceRef={(percent) => choiceRef({ type: "chooseSize", percent, at: untimed })}
      notice={noticeNames[state.notice]}
    />
  );
}

// spec/app/settings/preferences.md, "The owner changes Ask before Alpha acts, Load images or what Alpha may share only once the phone has read them, one save at a time, with ten seconds to save"
function useAskFirstReview(alpha: Alpha, runtime: SettingsRuntime, prefs: PrefsGen.Preferences | undefined) {
  const enabled = prefs?.askFirst === false;
  const direction = enabled ? "on" : "off";
  const layerId = `settings-ask-first-${direction}`;
  const { asking, openDialog, closeDialog } = useConfirmDialogLayer(alpha, layerId);
  const read = prefs?.document.read.ticket;
  const save = prefs?.saving.read.ticket;
  const current = useCallback((state: PrefsGen.Preferences) =>
    state.document.read.ticket === read && state.saving.read.ticket === save && canSetAskFirst(state, enabled, untimed, "Owner"), [read, save, enabled]);
  const allowed = prefs !== undefined && current(prefs);
  const bind = useCallback((root: HTMLDivElement | null) => {
    if (!root || !allowed) return;
    let attached = true;
    const unbind = bindPreferenceReview(root, async (requested) => {
      if (!attached || requested !== enabled || !root.isConnected || root.closest("[inert]:not([data-screen-lowers]), [hidden]")) return false;
      const layers = alpha.runtime.runSyncExit(Effect.flatMap(LayersMachine, (machine) => machine.get()));
      if (layers._tag === "Failure" || pageInert(layers.value)) return false;
      const opened = await openDialog();
      const now = alpha.runtime.runSyncExit(Effect.flatMap(LayersMachine, (machine) => machine.get()));
      const latest = runtime.runSyncExit(Effect.flatMap(PrefsMachine, (machine) => machine.get()));
      if (attached && opened._tag === "Success" && now._tag === "Success" && top(now.value).id === layerId
        && latest._tag === "Success" && current(latest.value)) return true;
      closeDialog();
      return false;
    });
    return () => {
      attached = false;
      unbind();
      closeDialog();
    };
  }, [alpha, runtime, allowed, enabled, current, layerId, openDialog, closeDialog]);
  const confirm = () => {
    const layers = alpha.runtime.runSyncExit(Effect.flatMap(LayersMachine, (machine) => machine.get()));
    if (!allowed || layers._tag === "Failure" || top(layers.value).id !== layerId) return;
    closeDialog();
    void runtime.runPromiseExit(Effect.flatMap(PrefsMachine, (machine) => machine.send({ type: "setAskFirst", askFirst: enabled, at: untimed }, From.owner, current)));
  };
  return {
    bind,
    dialog: <ConfirmDialog screen="withheld" open={allowed && asking} title={`Turn ${direction} “Ask before Alpha acts”?`}
      confirmLabel={`Turn ${direction}`} onCancel={closeDialog} onConfirm={confirm}>
      <span data-ask-first-review={direction}>{enabled
        ? "Alpha will ask before taking actions such as opening a web page or a file."
        : "Alpha can open web pages and files you request without asking first."}</span>
    </ConfirmDialog>,
  };
}

// spec/app/settings/preferences.md, "Story: Decide whether Alpha asks before it acts"; spec/app/settings/preferences.md, "When the device preferences cannot be read, the owner can recover them: the phone resets them to its defaults, and they are read again"; spec/app/settings/index.md, "Set up Alpha access opens all permissions in review"; spec/app/settings/index.md, "Each page links to what another area owns there"
function Privacy({ runtime, alpha, common }: PageProps) {
  const device = useDevice(runtime, alpha);
  const review = useAskFirstReview(alpha, runtime, common.onBack ? device?.preferences : undefined);
  const phone = usePagesValue(runtime, phoneOf) ?? false;
  const { state: reviewable, send } = usePages(runtime, mayReviewAll);
  if (!device) return null;
  const { recovery, preferences: _preferences, ...shown } = device;
  return (
    <div ref={review.bind} data-ask-first-settings="" className="contents">
      {review.dialog}
      {recovery}
      <SettingsPrivacyPage {...common} {...shown} onPhone={phone} showAccessSetup={!isIOS()} onSetUpAccess={reviewable ? () => void send(reviewAll) : undefined}
        backLayer={common.privacyBack ? "settings-top" : undefined} backRef={common.privacyBack}>
        {alpha.slot("settings/voice")}
        <LocalPiiControls runtime={runtime} />
        <ListenerControls runtime={runtime} common={common} />
      </SettingsPrivacyPage>
    </div>
  );
}

function Permissions({ runtime, common }: PageProps) {
  const facts = useFacts(runtime).state;
  const phone = usePagesValue(runtime, phoneOf);
  const { state: openable, send } = usePages(runtime, mayOpenNotifications);
  const { state: alerts } = useBrowserAlerts(runtime);
  const onNotifications = openable ? () => void send(openNotifications) : undefined;
  if (!phone) {
    const observe = (access: FactsGen.Access): SettingsFactReading => {
      if (!facts) return { word: "waiting" };
      if (FactsGen.grantIs(facts, access, "Unasked")) return { word: "reported", value: "Ask", status: "warn" };
      const word = FactsGen.accessWord(facts, access);
      if (word === "AccessWaiting") return { word: "waiting" };
      if (word === "Allowed") return { word: "reported", value: "Allowed", status: "ok" };
      if (word === "Off") return { word: "reported", value: "Off", status: "off" };
      return { word: "unavailable", compact: true };
    };
    const alertWord = browserAlertReading(alerts);
    const notification = alertWord.word === "reported" && alertWord.value === "On" ? { ...alertWord, value: "Allowed" } : alertWord;
    return <SettingsPermissionsPage {...common} grants={grants(facts)} browser={{
      camera: observe("CameraAccess"), microphone: observe("MicrophoneAccess"), location: observe("LocationAccess"),
      photos: { word: "reported", value: "Selected", status: "warn" }, files: { word: "reported", value: "Chosen files", status: "warn" },
      notifications: notification,
    }} onNotifications={onNotifications} />;
  }
  return <SettingsPermissionsPage {...common} grants={grants(facts)} onNotifications={onNotifications}
    notificationsControl={common.privacyNotifications ? { layer: privacyNotificationsLayer, ref: common.privacyNotifications } : undefined}
    backLayer={common.privacyBack ? privacyLayer : undefined} backRef={common.privacyBack} />;
}

function Phone({ alpha, common }: PageProps) {
  return (
    <SettingsPhonePage told={common.told} onBack={common.onBack} backRef={common.generalBack}>
      {alpha.slot("settings/phone")}
    </SettingsPhonePage>
  );
}

// spec/app/settings/android.md, "Each Android page is offered on the Settings page it belongs to"
function Passwords({ runtime, common, alpha }: PageProps) {
  const service = reading(useFacts(runtime).state, "AutofillService");
  const phone = usePagesValue(runtime, phoneOf);
  const page = usePagesValue(runtime, pageOf);
  const canChoose = service.word === "reported" && (service.value === "None" || service.value === "Other");
  return (
    <SettingsPage title="Password manager" onBack={common.onBack} backLabel={page === "BrowserPasswordsPage" ? "Back to Settings" : "Back to Privacy"} told={common.told} actions={common.actions}>
      {phone ? (
        <>
          <PasswordEntries runtime={runtime} />
          <PaymentCardsSection runtime={runtime} />
          {service.word === "reported" ? <ListGroup heading="Autofill">
            <SettingsFactRow title="Autofill service" reading={service} />
            {canChoose ? <SettingsAndroidRow title="Use for autofill" target="password-autofill" starting={common.starting} onAndroid={common.onAndroid} /> : null}
          </ListGroup> : null}
          <ProtonPass runtime={runtime} alpha={alpha} />
        </>
      ) : (
        <ListGroup heading="Other">
          <SettingsFactRow title="Proton Pass" reading={{ word: "reported", value: "Browser" }} />
        </ListGroup>
      )}
    </SettingsPage>
  );
}

const calendarStatuses: Record<CalendarConnection, NonNullable<SettingsAppPageProps["calendarStatus"]>> = {
  Checking: "checking", NoGrant: "not-connected", ReadOnly: "read-only", Writable: "connected", Unchecked: "unchecked",
};

const inboxWatchPhases: Record<MailBackgroundStatus["status"], NonNullable<SettingsAppPageProps["inboxWatch"]>["phase"]> = {
  "web-unavailable": "off", unavailable: "stopped", disabled: "off", waiting: "waiting",
  "watching-new-mail": "watching", "catching-up": "catchingUp", "history-expired": "expired",
  unsupported: "stopped", retrying: "retrying", "grant-unavailable": "noLongerAllowed", "capacity-reached": "stopped",
};
const inboxCheckedAt = new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" });
const noInboxWatch: Readable<undefined> = { snapshot: () => undefined, subscribe: () => () => undefined };

function App({ runtime, alpha, common, app }: PageProps & { app: SettingsAppPageProps["app"] }) {
  const facts = useFacts(runtime).state;
  const phone = usePagesValue(runtime, phoneOf);
  const device = useDevice(runtime, alpha);
  const calendar = useMemo(() => runtime.runSync(CalendarAccount), [runtime]);
  const status = useStore(calendar);
  const notices = useMemo(() => app === "inbox" ? runtime.runSync(InboxNotices) : undefined, [runtime, app]);
  const watching = useStore(notices ?? noInboxWatch);
  const delivery = watching?.delivery;
  return (
    <>
    {device?.recovery}
    <SettingsAppPage
      {...common}
      app={app}
      backLayer={common.privacyBack ? privacyLayer : undefined}
      backRef={common.privacyBack}
      onPhone={phone}
      showAndroidRows={!isIOS()}
      calendarStatus={app === "calendar" ? calendarStatuses[status] : undefined}
      calendarSync={app === "calendar" ? alpha.slot("settings/calendar-sync") : undefined}
      inboxWatch={notices?.supported && delivery ? {
        phase: delivery.notificationsAllowed === false ? "noLongerAllowed" : inboxWatchPhases[delivery.status],
        account: watching?.account,
        checkedAt: delivery.lastSyncAt ? inboxCheckedAt.format(delivery.lastSyncAt) : undefined,
        onSettings: () => void runtime.runPromise(notices.settings()),
      } : undefined}
      grants={grants(facts)}
      read={device?.read}
      images={device?.images}
      saving={device?.saving}
      recovering={device?.recovering}
      onImagesChange={device?.onImagesChange}
      onRecover={device?.onRecover}
    />
    </>
  );
}

function offersActivityNavigation(activity: ActivityGen.Activity | undefined, records: Records.Records | undefined): boolean {
  return activity?.connection === "Ready" && !activity.recovering && records !== undefined
    && !records.showing && records.attempt.outcome !== "Sent" && !Records.phoneMustRestart(records);
}

function About({ runtime, alpha, common }: PageProps) {
  const facts = useFacts(runtime).state;
  const phone = usePagesValue(runtime, phoneOf) ?? false;
  const activity = useActivity(runtime).state;
  const records = useRecords(runtime).state;
  const standalone = use(StandaloneView) === "Settings";
  return (
    <SettingsAboutPage {...common} onPhone={phone} alphaVersion={reading(facts, "Versions")} androidVersion={reading(facts, "AndroidVersion")}
      thinActivity={standalone && offersActivityNavigation(activity, records)}>
      {alpha.slot("settings/about")}
    </SettingsAboutPage>
  );
}

// spec/app/settings/developer.md, "Export diagnostics shares the log and Alpha's diagnostics, one export at a time, with ten seconds to start"
function Developer({ runtime, common }: PageProps) {
  const { state, can, send } = useTimed(runtime, useDeveloper);
  const facts = useFacts(runtime).state;
  const startExport = { type: "startExport", at: untimed } as const;
  return (
    <SettingsDeveloperPage
      {...common}
      version={reading(facts, "Versions")}
      exporting={state !== undefined && loading(state.exporting)}
      onExport={can(startExport, "Owner") ? () => void send(startExport, From.owner) : undefined}
    />
  );
}

const connections: Record<ActivityGen.Connection, SettingsActivityPageProps["connection"]> = {
  Ready: "ready", Starting: "starting", NeedsRestart: "needs-restart", NeedsRetry: "needs-retry", Offline: "offline", Unpackaged: "unpackaged",
};

/** Agent activity as reported by the resident host, with the conversation controls owned by Ask Alpha. */
function Activity({ runtime, alpha, common }: PageProps) {
  const { state, can: allows, send: sends } = useTimed(runtime, useActivity);
  const can = (event: ActivityGen.Event) => allows(event, "Owner");
  const send = (event: ActivityGen.Event) => sends(event, From.owner);
  const records = useRecords(runtime);
  const held = useLayersValue(runtime, heldUnder);
  const standalone = use(StandaloneView) === "Settings";
  if (!state || !records.state || held === undefined) return null;
  const recovery = { type: "recover", how: state.connection === "NeedsRestart" ? "Restart" : "Retry", connection: state.connection } as const;
  const review = records.state;
  // spec/app/account/records.md, "Story: Restart after a failure that kept records"
  const archive = { type: "archive", review: review.review.ticket, reviewing: state.connection === "NeedsRestart", held } as const;
  const close = { type: "closeReview" } as const;
  const canConfirm = records.can(archive);
  const archiving = review.attempt.outcome === "Sent";
  const needsPhoneRestart = Records.phoneMustRestart(review);
  const canRecover = can(recovery) && Records.canOpened(review);
  const dismiss = () => { if (records.can(close)) void records.send(close); };
  const refresh = { type: "refreshActions", connection: state.connection, at: untimed } as const;
  const decline = (proposal: string) => ({ type: "decline", proposal, connection: state.connection, at: untimed }) as const;
  const settle = (proposal: string, happened: boolean) => ({ type: "reconcileAction", proposal, happened, connection: state.connection, at: untimed }) as const;
  return (
    <SettingsActivityPage
      onBack={common.onBack}
      thinBack={standalone && !held && common.onBack !== undefined && offersActivityNavigation(state, review)}
      connection={connections[state.connection]}
      actions={state.rows.map((row) => ({ ...row, declinable: can(decline(row.proposal)), unsettled: can(settle(row.proposal, true)) }))}
      reading={state.connection === "Ready" && (state.journal.read.status === "Idle" || state.journal.read.status === "Loading")}
      failed={state.journal.read.status === "Failed"}
      unconfirmed={state.wordResult === "WordUnconfirmed"}
      onRefresh={can(refresh) ? () => void send(refresh) : undefined}
      onDecline={(proposal) => { if (can(decline(proposal))) void send(decline(proposal)); }}
      onReconcile={(proposal, happened) => { if (can(settle(proposal, happened))) void send(settle(proposal, happened)); }}
      onRecover={canRecover ? () => void send(recovery) : undefined}
      onHandOver={common.onHandOver}
    >
      {needsPhoneRestart ? <Banner variant="warn">Archive unconfirmed. Restart your phone.</Banner> : null}
      {review.showing && !canConfirm && !archiving ? (
        <Banner variant={review.review.status === "Loading" ? "info" : "warn"}>
          {review.review.status === "Loading" ? "Checking records…" : "Alpha couldn’t confirm the recovery."}
          <Button variant="ghost" size="sm" onClick={dismiss}>Close review</Button>
        </Banner>
      ) : null}
      <ConfirmDialog screen="asks"
        open={review.showing && (canConfirm || archiving)}
        title="Restart Alpha?"
        confirmLabel="Archive and restart"
        data-story='spec/app/account/records.md, "Story: Restart after a failure that kept records"' data-quint="archive"
        destructive
        loading={archiving}
        onConfirm={() => { if (canConfirm) void records.send(archive); }}
        onCancel={dismiss}
      >
        Archive {review.kept} {review.kept === 1 ? "record" : "records"} and restart.
      </ConfirmDialog>
      {alpha.slot("settings/activity")}
    </SettingsActivityPage>
  );
}

/** A page of Settings, given the runtime, Alpha and the props every page shares. */
export type Drawn = (props: PageProps) => ReactNode;

function Notifications({ runtime, alpha, common }: PageProps) {
  const facts = useFacts(runtime).state;
  const phone = usePagesValue(runtime, phoneOf);
  const page = usePagesValue(runtime, pageOf);
  const { state: web, can, send } = useBrowserAlerts(runtime);
  const change = { type: "choose", desired: web?.status !== "Enabled" } as const;
  const browserAlerts = phone ? undefined : {
    enabled: !web || web.status === "Unavailable" ? undefined : web.status === "Enabled",
    reading: !web || web.phase === "Reading",
    saving: web?.phase === "Writing",
    saveFailed: web?.saveFailed,
    onChoose: can(change, "Owner") ? (enabled: boolean) => void send({ type: "choose", desired: enabled }, From.owner) : undefined,
  };
  return <SettingsNotificationsPage {...common} onPhone={phone} browserAlerts={browserAlerts}
    backLabel={page === "PrivacyNotifications" ? "Back to Privacy" : "Back to General"}
    backLayer={page === "Notifications" ? "settings-general" : common.privacyBack ? privacyLayer : undefined} backRef={common.privacyBack}
    alerts={reading(facts, "Alerts")} doNotDisturb={reading(facts, "Sound")} collectionPolicy={phone ? alpha.slot("settings/notification-collection") : undefined} channels={facts?.alerts ?? []} />;
}

const drawn: Partial<Record<Page, Drawn>> = {
  Top,
  General,
  CarrierInfoPage: ({ common }) => <SettingsCarrierPage fields={[]} onPhone={false} onBack={common.onBack} />,
  Display,
  Sound: ({ runtime, common }) => {
    const facts = useFacts(runtime).state;
    return <SettingsSoundPage {...common} sound={reading(facts, "Sound")} media={reading(facts, "MediaVolume")} ring={reading(facts, "RingVolume")} alarm={reading(facts, "AlarmVolume")} />;
  },
  Notifications,
  PrivacyNotifications: Notifications,
  Battery: ({ runtime, common }) => <SettingsBatteryPage {...common} battery={reading(useFacts(runtime).state, "Battery")} />,
  PhonePage: Phone,
  Privacy,
  Permissions,
  PasswordsPage: Passwords,
  BrowserPasswordsPage: Passwords,
  InboxApp: (props) => <App {...props} app="inbox" />,
  CalendarApp: (props) => <App {...props} app="calendar" />,
  About,
  Activity,
  Developer,
};

/**
 * How a page of Settings is drawn in the stack: `mount` changes only when the page is opened or shown again by Back,
 * so the pages under it stay mounted; a page shown again by Back takes focus on the row the owner left
 * (`SettingsPlaceProps`) and does not rise when returning to an underlying page.
 */
interface Layer {
  readonly mount: number;
  readonly rises: boolean;
}

/** The pages from the first page of Settings to `page`. */
function pagesTo(page: Page): Page[] {
  const pages = [page];
  while (pages[0] !== "Top") pages.unshift(parent(pages[0] ?? "Top"));
  return pages;
}

const settingsVisit = ({ page, places }: Pages, mount: number) => [page, mount, ...places].join("/");
const concealedPanel = '[inert],[hidden],[aria-hidden="true"]';

function settingsNavigation(state: Pages, destination: Pages, mount: number, sourceEnds: "covered" | "unmounted"): RefCallback<HTMLButtonElement> | undefined {
  const from = navigationPanels[state.page];
  const to = navigationPanels[destination.page];
  if (!from || !to) return undefined;
  const fromVisit = settingsVisit(state, mount);
  const toVisit = settingsVisit(destination, mount + 1);
  const fromPanel = `[data-settings-page="${from.title}"]`;
  const toPanel = `[data-settings-page="${to.title}"]`;
  return (element) => {
    if (!element) return;
    return suiteScreenDestination(element, () => {
      const source = element.closest(fromPanel);
      const frame = source?.closest<HTMLElement>("[data-settings-visit]");
      if (!source || !frame || frame.dataset.settingsVisit !== fromVisit) return undefined;
      const previous = frame.querySelector(toPanel);
      return (anchor) => {
        const leftSource = sourceEnds === "covered"
          ? source.isConnected && source.closest(concealedPanel) !== null
          : !source.isConnected;
        if (anchor !== frame || frame.dataset.settingsVisit !== toVisit || !leftSource) return false;
        const shown = frame.querySelector(toPanel);
        return shown !== previous && shown?.closest(concealedPanel) === null
          && ((destination.page !== "Display" && destination.page !== "CarrierPage") || shown.hasAttribute("data-settings-settled"));
      };
    }, fromVisit);
  };
}

/**
 * Settings: the page showing, built from its own component, each control offered exactly when its event is, with
 * what Android said about the last page it was asked to open. `further` draws the pages whose machines their own
 * screens read.
 * @model spec/app/settings/index.md
 */
export function Settings({ runtime, alpha, further }: { runtime: SettingsRuntime; alpha: Alpha; further: Partial<Record<Page, Drawn>> }) {
  const { state, cause, can, send } = usePages(runtime, whole, sameFrame);
  const android = useTimed(runtime, useFrameAndroid);
  const facts = useTimed(runtime, useFrameFacts);
  const account = useLayers(runtime, accountAt);
  const held = useLayersValue(runtime, heldUnder);
  const standalone = use(StandaloneView) === "Settings";
  const [entered, setEntered] = useState<{ page?: Page; depth: number; opened: boolean; mounts: number; layers: Partial<Record<Page, Layer>> }>({ depth: 0, opened: false, mounts: 0, layers: {} });
  let currentMount = entered.mounts;
  if (state && entered.page !== state.page) {
    currentMount = entered.mounts + 1;
    const opened = state.places.length > entered.depth;
    const shownAgain = entered.page !== undefined && pagesTo(entered.page).includes(state.page);
    setEntered({ page: state.page, depth: state.places.length, opened, mounts: currentMount, layers: { ...entered.layers, [state.page]: { mount: currentMount, rises: !shownAgain } } });
  }
  const [androidNotice, setAndroidNotice] = useState<{ ticket: number; mount: number } | undefined>(undefined);
  const androidTicket = android.state?.ticket;
  let shownNotice = androidNotice;
  if (androidTicket !== undefined && androidNotice?.ticket !== androidTicket) {
    shownNotice = { ticket: androidTicket, mount: androidNotice === undefined && !android.state?.starting ? -1 : currentMount };
    setAndroidNotice(shownNotice);
  }
  if (cause) return (
    <div className="flex h-full flex-col gap-3 bg-background p-4 pt-[max(--spacing(4),var(--alpha-safe-top))] text-foreground">
      <div className="flex items-center">
        <AppBack alpha={alpha} />
      </div>
      <Banner variant="destructive">Couldn’t open Settings</Banner>
    </div>
  );
  if (!state) return <section aria-label="Settings" aria-busy className="relative flex h-full min-h-0 flex-col"><SettingsPage title="Settings" top leading={<AppBack alpha={alpha} firstPage />} /></section>;
  const page = state.page;
  const goBack = { type: "goBack" } as const;
  const goPrivacy = { type: "open", page: "Privacy" } as const;
  const closeAccount = { type: "closeLayer", id: accountLayer } as const;
  const accountPanel = alpha.slot("settings/account");
  const start = android.state?.starting && android.state.target !== "SystemUpdate" && android.state.target !== "FieldSystemUpdate"
    ? { target: targetNames[android.state.target], channel: android.state.channel || undefined }
    : undefined;
  const refresh = { type: "refresh", at: untimed } as const;
  const micMayBeOn = facts.state?.micMayBeOn ?? false;
  const ordinaryStandalone = standalone && state.phone && held === false && account.state === undefined && android.state?.starting === false;
  const panel = ordinaryStandalone ? navigationPanels[page] : undefined;
  const describesPermissions = panel !== undefined && page === "Permissions";
  const hasPrivacyBack = panel !== undefined && (page === "Privacy" || parent(page) === "Privacy") && can(goBack);
  const common: Common = {
    actions: state.development && state.phone && (page === "Top" || page === "General" || passwordPage(page)) && facts.can(refresh)
      ? <Button variant="ghost" size="sm" className="min-h-11" onClick={() => void facts.send(refresh)}>Refresh</Button>
      : undefined,
    onBack: can(goBack) ? () => void send(goBack) : undefined,
    generalBack: panel !== undefined && parent(page) === "General" && can(goBack)
      ? settingsNavigation(state, backState(state), currentMount, "unmounted")
      : undefined,
    generalOpen: panel !== undefined && page === "General"
      ? (name, row) => can({ type: "open", page: pagesNamed[name] })
        ? settingsNavigation(state, openPage(focusPlace(state, row), pagesNamed[name]), currentMount, "covered")
        : undefined
      : undefined,
    privacyBack: hasPrivacyBack ? settingsNavigation(state, backState(state), currentMount, "unmounted") : undefined,
    privacyOpen: panel !== undefined && page === "Top" && can(goPrivacy)
      ? (row) => settingsNavigation(state, openPage(focusPlace(state, row), goPrivacy.page), currentMount, "covered")
      : undefined,
    privacyChild: panel !== undefined && page === "Privacy"
      ? (name, row) => {
        const target = pagesNamed[name];
        const layer = navigationPanels[target]?.layer;
        if (!layer || !can({ type: "open", page: target })) return undefined;
        const ref = settingsNavigation(state, openPage(focusPlace(state, row), target), currentMount, "covered");
        return ref && { layer, ref };
      }
      : undefined,
    privacyNotifications: describesPermissions && can(openNotifications)
      ? settingsNavigation(state, openPrivacyNotifications(state), currentMount, "unmounted")
      : undefined,
    onOpen: (name) => {
      const target = name === "carrier" && !state.phone ? "CarrierInfoPage" : pagesNamed[name];
      const open = { type: "open", page: target } as const;
      if (can(open)) void send(open);
    },
    onHandOver: (name) => {
      const hand = { type: "handOver", neighbour: neighboursNamed[name], micMayBeOn } as const;
      if (can(hand)) void send(hand);
    },
    starting: start,
    onAndroid: ({ target, channel }) => {
      const handOff = { type: "handOff", page, target: targetsNamed[target], channel: channel ?? "", at: untimed } as const;
      if ((!passwordPage(page) || state.phone) && android.can(handOff)) void android.send(handOff);
    },
    told: android.state && shownNotice?.mount === currentMount ? toldWords[android.state.told] : undefined,
    place: entered.opened && (state.places[state.places.length - 1] ?? 0) === 0 ? -1 : state.places[state.places.length - 1] ?? 0,
    onPlace: (focused) => void send({ type: "focus", focused }),
  };
  const layer = (shown: Page) => {
    const Shown = further[shown] ?? drawn[shown];
    if (!Shown) return null;
    const active = shown === page;
    const drawnPage = <Shown runtime={runtime} alpha={alpha} common={active ? common : { ...common, onBack: undefined, told: undefined, place: placeOn(state, shown) }} />;
    const { mount, rises } = entered.layers[shown] ?? { mount: 0, rises: true };
    const key = `${shown}:${mount}`;
    return shown === "Top" ? <Under key={key} covered={!active} className={active ? undefined : "invisible"}>{drawnPage}</Under>
      : <Over key={key} inert={!active} aria-hidden={!active || undefined} className={[rises ? "" : "motion-safe:animate-none", active ? "" : "invisible"].filter(Boolean).join(" ") || undefined}>{drawnPage}</Over>;
  };
  const escapeBack = page !== "Top" && account.state !== true && can(goBack) ? () => void send(goBack) : undefined;
  const leavingForAndroid = start !== undefined && (page === "Sound" || page === "Battery" || page === "Notifications");
  const visibleSettings = panel?.layer ?? (account.state === true || leavingForAndroid ? undefined : thinSettings[page]);
  const watchEscape = (element: HTMLElement | null) => {
    if (!element || !escapeBack) return;
    const handle = (event: KeyboardEvent) => {
      if (event.key !== "Escape" || event.defaultPrevented) return;
      if (event.target instanceof Element && event.target.closest("[role=dialog],[role=alertdialog],[role=menu]")) return;
      event.preventDefault();
      escapeBack();
    };
    element.ownerDocument.addEventListener("keydown", handle);
    return () => element.ownerDocument.removeEventListener("keydown", handle);
  };
  return (
    <section ref={watchEscape} aria-label="Settings" data-alpha-suite-layer={visibleSettings}
      data-settings-visit={panel ? settingsVisit(state, currentMount) : undefined}
      data-alpha-suite-describe={describesPermissions ? "" : undefined} className="relative flex h-full min-h-0 flex-col">
      {state.phone && facts.state?.failed && (page === "Top" || page === "General") ? <Banner variant="warn" className="mx-4 mt-[max(--spacing(3),var(--alpha-safe-top))]">Phone didn’t respond</Banner> : null}
      <Layers>{pagesTo(page).map(layer)}</Layers>
      <AccessReview runtime={runtime} />
      {accountPanel && account.state !== undefined ? (
        <SettingsLayerPage title="Account" opener="[data-settings-row=account]" open={account.state} onBack={() => { if (account.can(closeAccount)) void account.send(closeAccount); }}>
          {accountPanel}
        </SettingsLayerPage>
      ) : null}
    </section>
  );
}
