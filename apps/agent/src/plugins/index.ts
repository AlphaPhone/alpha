// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { type AgentPlugin, type DeviceTurn, deviceTurnFor, type ModuleContext, type ModuleFactory, readTurnContext, turnNotes } from "@elizaos/agent-host";
import { canActionRun, readActionAllowlist, type IAgentRuntime, type Memory } from "@elizaos/core";
import { Effect } from "effect";
import {
  ALPHA_APP_GUIDE_SECTIONS, ALPHA_DIRECT_DEVICE_OPS, ALPHA_FAST_CORE_TOOLS,
  ALPHA_LAYER0_CORE_TOOLS, ALPHA_LAYER0_DOMAIN_TOOLS, ALPHA_LAYER0_META_TOOLS,
  ALPHA_MACOS_LAYER0_DOMAIN_TOOLS, type AlphaAppGuideSection, type AlphaPlannerProfile,
  registerAlphaHybridConfig, searchAlphaAppGuide, selectAlphaCoreTools,
} from "./app-guide.ts";
import { DestructiveActionGate } from "./ask-first.ts";
import { guardCalendarAvailabilitySurface } from "./calendar-availability.ts";
import { clockActions, clockProvider, clockRoutes } from "./clock.ts";
import { type ContactsBackend, contactsActions, selectContactsBackend } from "./contacts.ts";
import { AlphaControlCoordinator, controlActions, controlProvider, controlRoutes } from "./control.ts";
import { createDecisionModelFromEnv, type DecisionModelClient, pickDecisionModelEnv, registerAlphaDecisionModels } from "./decision-models.ts";
import { driveReviewRoute } from "./drive-review.vibe";
import { type CloudAccount, importLegacyStoreForRuntime, type LegacyStoreOpener, parseEarlierOwner } from "./legacy-import.ts";
import { AlphaLocalLlmController, localLlmRoutes, registerLocalLlmModels } from "./local-llm.ts";
import {
  ALPHA_PASSWORDS_BRIDGE_TOKEN_ENV,
  ALPHA_PASSWORDS_BRIDGE_URL_ENV,
  createAlphaKnownSecretRedactorService,
  createLoopbackPasswordsRedactorBackend,
  type KnownSecretRedactorBackend,
} from "./local-pii-engine.ts";
import { AlphaLocalPiiController, localPiiRoutes } from "./local-pii.ts";
import { AlphaMemoryGraphCoordinator, memoryGraphActions, memoryGraphProvider, memoryGraphRoutes } from "./memory-graph.ts";
import { decidePendingReviewAction, formatPendingReviewsNote, pendingReviewsProvider, readPendingReviews } from "./pending-reviews.ts";
import { guardPhoneDialFallback } from "./phone-dial.ts";
import { formatRecentVoiceTurnsNote, recentVoiceTurnsProvider } from "./recent-voice-turns.ts";
import { remindersAction, remindersProvider, remindersRoutes } from "./reminders.ts";
import { guardFilesPlaces, guardSettingsViews } from "./screen-premodel.ts";
import { guardSlackHistory } from "./slack.vibe";
import { AlphaAppsStore } from "./store.ts";
import { buildRetrievedToolsTurnNote, type FastRetrieverScreenState } from "./tool-retriever.ts";
import { type AgentRuntimeLike, asRecord } from "./types.ts";
import { selectWeatherBackend, type WeatherBackend, weatherActions } from "./weather.ts";

interface FastRetrieverOwnerScope {
  readonly ownerEntityId?: string;
  readonly conversationWorldId?: string;
}

const GROUP_CHANNEL_TYPES = new Set(["GROUP", "WORLD", "VOICE_GROUP"]);
const IGNORED_RECENT_ACTIONS = new Set(["REPLY", "IGNORE", "NONE"]);
const MAX_RECENT_ACTION_ROOMS = 128;
const MAX_RECENT_ACTIONS_PER_ROOM = 3;

const recentRoomActionsByRuntime = new WeakMap<object, Map<string, readonly string[]>>();
const wrappedRecentActionHandlers = new WeakSet<object>();
const trackedActionCountByRuntime = new WeakMap<object, number>();

function recordRecentRoomAction(runtime: object, roomId: string, actionName: string): void {
  let rooms = recentRoomActionsByRuntime.get(runtime);
  if (rooms === undefined) {
    rooms = new Map<string, readonly string[]>();
    recentRoomActionsByRuntime.set(runtime, rooms);
  }
  const previous = rooms.get(roomId) ?? [];
  const next = [...previous.filter((name) => name !== actionName), actionName].slice(-MAX_RECENT_ACTIONS_PER_ROOM);
  rooms.delete(roomId);
  rooms.set(roomId, next);
  if (rooms.size > MAX_RECENT_ACTION_ROOMS) {
    const oldest = rooms.keys().next().value;
    if (oldest !== undefined) rooms.delete(oldest);
  }
}

function readRecentRoomActions(runtime: object, roomId: unknown): readonly string[] | undefined {
  if (typeof roomId !== "string") return undefined;
  const trimmed = roomId.trim();
  if (trimmed === "") return undefined;
  return recentRoomActionsByRuntime.get(runtime)?.get(trimmed);
}

function ensureRecentActionTracking(runtime: IAgentRuntime): void {
  const registered = runtime.actions ?? [];
  if (trackedActionCountByRuntime.get(runtime) === registered.length) return;
  for (const action of registered) {
    if (IGNORED_RECENT_ACTIONS.has(action.name)) continue;
    if (wrappedRecentActionHandlers.has(action)) continue;
    if (typeof action.handler !== "function") continue;
    const desc = Object.getOwnPropertyDescriptor(action, "handler");
    if (desc !== undefined && desc.writable === false && desc.set === undefined) continue;
    const original = action.handler;
    const actionName = action.name;
    wrappedRecentActionHandlers.add(action);
    action.handler = async (agent, message, state, options, callback, responses) => {
      const result = await original(agent, message, state, options, callback, responses);
      const failed = typeof result === "object" && result !== null && (result as { readonly success?: unknown }).success === false;
      if (!failed) {
        const roomId = typeof message?.roomId === "string" ? message.roomId.trim() : "";
        if (roomId !== "") recordRecentRoomAction(agent, roomId, actionName);
      }
      return result;
    };
  }
  trackedActionCountByRuntime.set(runtime, registered.length);
}

/** Compute the closed set of device operations admitted by a live device turn's negotiated capabilities. */
function allowedDeviceOpsForTurn(turn: DeviceTurn | undefined): ReadonlySet<string> {
  if (turn === undefined || turn.negotiation.tag === "Refused" || turn.capabilities.length === 0) {
    return new Set<string>();
  }
  const caps = new Set(turn.capabilities);
  const has = (name: string): boolean => caps.has(name);
  const hasAnyNonClock = turn.capabilities.some((name) => name !== "clock.handoff.v1" && name !== "clock.handoff.v2");
  const allowed = new Set<string>();
  const allowIf = (ok: boolean, ops: readonly string[]): void => {
    if (!ok) return;
    for (const op of ops) allowed.add(op);
  };
  allowIf(has("system.controls.v1"), ["system_volume", "system_appearance", "system_text_size"]);
  allowIf(has("screen.control.v1"), ["screen_press", "screen_fill"]);
  allowIf(has("sms.send.v1"), ["sms_send"]);
  allowIf(has("mms.send.v1"), ["mms_send"]);
  allowIf(has("sms.compose.v1") || has("sms.compose.v2"), ["sms_compose"]);
  allowIf(has("sms.compose.v1"), ["sms_reply_selected"]);
  allowIf(has("sms.latest-sender.v1") || has("sms.latest-sender.v2"), ["sms_latest_sender"]);
  allowIf(has("phone.dial.v1"), ["phone_dial"]);
  allowIf(has("phone.call.v1"), ["phone_call"]);
  allowIf(has("phone.keypad.v1"), ["phone_keypad"]);
  allowIf(has("contacts.draft.v1"), ["contact_create"]);
  allowIf(has("contacts.show.v1"), ["contact_show"]);
  allowIf(has("contacts.read.v1"), ["contact_read_selected"]);
  allowIf(has("contacts.write.v1"), ["contact_update", "contact_delete"]);
  allowIf(has("messages.read.v1"), ["messages_read_selected"]);
  allowIf(has("messages.recent-read.v1"), ["messages_read_recent"]);
  allowIf(has("calls.recent-read.v1"), ["calls_read_recent"]);
  allowIf(has("voicemail.read.v1"), ["voicemail_read_selected"]);
  allowIf(has("voicemail.delete.v1"), ["voicemail_delete_selected"]);
  allowIf(has("camera.capture-photo.v1"), ["camera_capture_photo"]);
  allowIf(has("photos.library.v1"), ["photo_library_search", "photo_library_inspect", "photo_library_select", "photo_library_review"]);
  allowIf(has("photos.library.v1") && has("photos.view.v1"), ["photos_filter", "photos_open", "photos_album_create", "photos_share"]);
  allowIf(has("files.browser.v1"), ["files_filter", "files_open", "files_share", "files_move", "files_trash", "files_folder_create"]);
  allowIf(hasAnyNonClock || has("browser.open-new-tab.v1"), ["browser_navigate"]);
  allowIf(has("browser.search.v1"), ["browser_search"]);
  allowIf(has("browser.tabs.v1"), ["browser_tab_new", "browser_tab_switch", "browser_tab_close"]);
  allowIf(has("browser.tabs.show.v1"), ["browser_tabs_show"]);
  allowIf(has("browser.find.v1"), ["browser_find"]);
  allowIf(has("browser.history.v1"), ["browser_history"]);
  allowIf(has("calendar.draft.v1"), ["calendar_create_local"]);
  allowIf(has("calendar.edit-draft.v1"), ["calendar_edit_local"]);
  allowIf(has("calendar.day-read.v1"), ["calendar_read_day"]);
  allowIf(has("calendar.next-read.v1"), ["calendar_read_next"]);
  allowIf(has("calendar.availability-read.v1"), ["calendar_availability"]);
  allowIf(has("calendar.local-event.v1"), ["calendar_create", "calendar_read_selected", "calendar_update", "calendar_delete"]);
  allowIf(has("calendar.local-event.v1") && (has("calendar.named-read.v1") || has("device.named-target.v1")), ["calendar_named"]);
  allowIf(has("reminders.create.v1"), ["reminder_create"]);
  const hasReminderRecord = has("reminders.local-record.v1") || has("reminders.local-record.v2");
  allowIf(hasReminderRecord, ["reminder_read_selected", "reminder_update", "reminder_complete", "reminder_snooze", "reminder_cancel"]);
  allowIf(has("device.named-target.v1") && hasReminderRecord, ["reminder_named"]);
  allowIf(has("notes.local-record.v1"), ["notes_read_selected", "notes_update", "notes_delete"]);
  allowIf(has("notes.search.v1") && has("notes.local-record.v1"), ["notes_search"]);
  allowIf(has("device.named-target.v1") && has("notes.local-record.v1"), ["notes_named"]);
  allowIf(has("notes.list-filter.v1"), ["notes_list_filter"]);
  allowIf(has("notes.organize.v1"), ["notes_folder_create"]);
  allowIf(has("notes.organize.v1") && has("notes.local-record.v1"), ["notes_filter", "notes_move", "notes_restore"]);
  allowIf(has("notes.record.v1") || (has("notes.organize.v1") && has("notes.local-record.v1")), ["notes_record"]);
  allowIf(has("notes.query.v1") && has("notes.local-record.v1"), ["notes_query"]);
  allowIf(has("maps.selected-read.v1"), ["maps_read_selected"]);
  allowIf(has("clock.handoff.v1") || has("clock.handoff.v2"), ["clock_handoff"]);
  allowIf(hasAnyNonClock, [
    "read_selected_notes",
    "read_calendar_range",
    "read_selected_reminders",
    "post_notification",
    "speak_text",
    "create_note",
    "create_reminder",
    "open_view",
  ]);
  return allowed;
}

/** Build the pre-turn `[retrieved_tools]` planner note from owner words and trusted structured screen state only. */
function buildFastRetrieverTurnNote(
  runtime: IAgentRuntime,
  message: Memory,
  ownerScope: FastRetrieverOwnerScope,
): string | undefined {
  const registered = runtime.actions ?? [];
  if (registered.length === 0) return undefined;
  ensureRecentActionTracking(runtime);
  const content = asRecord(message.content);
  if (typeof content.channelType === "string" && GROUP_CHANNEL_TYPES.has(content.channelType)) return undefined;
  const turn = deviceTurnFor(runtime, message);
  const rawOwnerText = turn?.ownerText ?? (typeof content.text === "string" ? content.text : "");
  const ownerText = rawOwnerText.trim();
  if (ownerText === "") return undefined;
  const metadata = asRecord(content.metadata);
  const { observation, screen } = readTurnContext(turn?.message ?? message);
  const sensitive = metadata.sensitive === true || observation?.sensitive === true;
  const screenState: FastRetrieverScreenState = sensitive
    ? { sensitive: true }
    : {
        ...(observation?.view === undefined ? {} : { view: observation.view }),
        ...(screen?.layer === undefined ? {} : { layer: screen.layer }),
        sensitive: false,
        ...(observation?.selectedObject?.kind === undefined ? {} : { selectedObjectKind: observation.selectedObject.kind }),
        ...(screen === undefined ? {} : { controls: screen.controls.map((control) => control.label).slice(0, 24) }),
      };
  const hasCodingAccess = content.source === "device"
    && turn !== undefined
    && (ownerScope.ownerEntityId === undefined || message.entityId === ownerScope.ownerEntityId)
    && (ownerScope.conversationWorldId === undefined || message.worldId === ownerScope.conversationWorldId)
    && message.entityId !== runtime.agentId;
  const activeContexts = hasCodingAccess ? (["general", "code"] as const) : (["general"] as const);
  const allowlist = readActionAllowlist();
  const allowedActionNames = new Set<string>();
  for (const candidate of registered) {
    if (allowlist !== null && !allowlist.has(candidate.name)) continue;
    if (canActionRun(candidate, { message, userRoles: ["OWNER"], activeContexts })) {
      allowedActionNames.add(candidate.name);
    }
  }
  if (allowedActionNames.size === 0) return undefined;
  const allowedDeviceOps = allowedActionNames.has("PROPOSE_DEVICE_ACTION")
    ? allowedDeviceOpsForTurn(turn)
    : new Set<string>();
  const recentExecutedActions = sensitive ? undefined : readRecentRoomActions(runtime, message.roomId);
  return buildRetrievedToolsTurnNote({
    runtime,
    message,
    ownerText,
    screenState,
    allowedActionNames,
    allowedDeviceOps,
    ...(recentExecutedActions === undefined ? {} : { recentExecutedActions }),
  });
}

/** Product plugin name registered with eliza's resident agent. */
export const alphaAppsPluginName = "alpha-apps";

/** Build the Alpha product plugin backed by `store` (or a new store in `stateDirectory`). */
export function createAlphaAppsPlugin(options: {
  readonly stateDirectory?: string;
  readonly timeZone?: string;
  readonly runtime?: AgentRuntimeLike;
  readonly store?: AlphaAppsStore;
  readonly control?: AlphaControlCoordinator;
  readonly localLlm?: AlphaLocalLlmController;
  readonly localPii?: AlphaLocalPiiController;
  readonly knownSecretRedactor?: KnownSecretRedactorBackend;
  readonly memoryGraph?: AlphaMemoryGraphCoordinator;
  readonly decisionClient?: DecisionModelClient;
  readonly enableMemoryGraph?: boolean;
  readonly contacts?: ContactsBackend;
  readonly weather?: WeatherBackend;
  readonly launchBackend?: string;
  readonly environment?: Readonly<Record<string, string>>;
  readonly controlWaitTimeoutMs?: number;
  readonly configurePlannerProfile?: (runtime: AgentRuntimeLike, profile: AlphaPlannerProfile) => void;
  readonly ownerEntityId?: string;
  readonly earlierImport?: {
    readonly legacyStoreDir?: string;
    readonly owner?: CloudAccount;
    readonly account?: CloudAccount;
    readonly conversationWorldId?: string;
    readonly openLegacyStore?: LegacyStoreOpener;
  };
} = {}): {
  readonly plugin: AgentPlugin;
  readonly store: AlphaAppsStore;
  readonly control: AlphaControlCoordinator;
  readonly localLlm: AlphaLocalLlmController;
  readonly localPii: AlphaLocalPiiController;
  readonly memoryGraph: AlphaMemoryGraphCoordinator;
} {
  const store = options.store ?? new AlphaAppsStore({ stateDirectory: options.stateDirectory });
  const control = options.control ?? new AlphaControlCoordinator();
  const memoryGraphEnabled = options.enableMemoryGraph ?? (options.memoryGraph !== undefined || process.platform !== "android");
  const memoryGraph = options.memoryGraph ?? new AlphaMemoryGraphCoordinator();
  const localLlm = options.localLlm ?? new AlphaLocalLlmController({
    stateDirectory: options.stateDirectory,
    launchBackend: options.launchBackend,
    environment: options.environment,
  });
  const pendingPii = options.environment?.ALPHA_PENDING_LOCAL_PII;
  const localPii = options.localPii ?? new AlphaLocalPiiController({
    pendingChoice: pendingPii === "true" ? true : pendingPii === "false" ? false : undefined,
    stateDirectory: options.stateDirectory,
    runtime: options.runtime,
  });
  const knownSecretBackend = options.knownSecretRedactor ?? createLoopbackPasswordsRedactorBackend(
    options.environment?.[ALPHA_PASSWORDS_BRIDGE_URL_ENV],
    options.environment?.[ALPHA_PASSWORDS_BRIDGE_TOKEN_ENV],
  );
  const contacts = selectContactsBackend({
    backend: options.contacts,
    environment: options.environment,
  });
  const weather = selectWeatherBackend({ backend: options.weather, environment: options.environment });
  const timeZone = options.timeZone ?? "UTC";
  const askFirst = new DestructiveActionGate();
  const clock = clockActions(store, timeZone, askFirst);
  const retrieverOwnerScope: FastRetrieverOwnerScope = {
    ownerEntityId: options.ownerEntityId,
    conversationWorldId: options.earlierImport?.conversationWorldId,
  };
  const clockWorld = clock.find((action) => action.name === "CLOCK_WORLD");
  if (clockWorld !== undefined) {
    const priorClockWorldNote = turnNotes.get(clockWorld);
    turnNotes.set(clockWorld, (runtime, message) => {
      const prior = priorClockWorldNote?.(runtime, message);
      const retrieved = buildFastRetrieverTurnNote(runtime, message, retrieverOwnerScope);
      if (prior === undefined) return retrieved;
      if (retrieved === undefined) return prior;
      return `${prior}\n${retrieved}`;
    });
  }
  const reminders = remindersAction(store, timeZone, askFirst);
  turnNotes.set(reminders, (_runtime, message) => formatRecentVoiceTurnsNote(message));
  const decidePendingReview = decidePendingReviewAction();
  turnNotes.set(decidePendingReview, (_runtime, message) => formatPendingReviewsNote(message));
  const plugin: AgentPlugin = {
    name: alphaAppsPluginName,
    description: "Alpha first-party Clock, Reminders, Contacts, Weather, Local LLM, Memory Graph, Safari Co-Pilot, and bounded Device Control actions, providers, and HTTP routes.",
    ...(knownSecretBackend === undefined ? {} : { services: [createAlphaKnownSecretRedactorService(knownSecretBackend)] }),
    init: async (_config, runtime) => {
      guardSlackHistory(runtime);
      guardFilesPlaces(runtime);
      guardSettingsViews(runtime);
      guardPhoneDialFallback(runtime);
      guardCalendarAvailabilitySurface(runtime);
      ensureRecentActionTracking(runtime);
      void localPii.attachRuntime(runtime);
      registerLocalLlmModels(runtime, localLlm);
      registerAlphaDecisionModels(runtime, {
        environment: options.environment,
        client: options.decisionClient,
      });
      registerAlphaHybridConfig(runtime, {
        hostApi: options.configurePlannerProfile === undefined ? undefined : { configurePlannerProfile: options.configurePlannerProfile },
        liveContextScopes: [
          {
            name: "pending_reviews",
            description: "Currently pending inline review cards awaiting owner approval or choice (never Wallet transfers).",
            minRole: "OWNER",
            ownerExclusive: true,
            read: (_rt, message) => ({ pendingReviews: readPendingReviews(message) }),
          },
          {
            name: "external_app",
            description: "Foreground external app control lease and visible UI state.",
            minRole: "OWNER",
            ownerExclusive: true,
            read: (rt, message) => controlProvider(control).get(rt, message as never, {} as never),
          },
          {
            name: "clock",
            description: "Current local clock, alarms, active timers, stopwatch, and world cities.",
            minRole: "OWNER",
            ownerExclusive: true,
            read: (rt, message) => clockProvider(store, timeZone).get(rt, message as never, {} as never),
          },
          {
            name: "reminders",
            description: "Current reminder lists and items.",
            minRole: "OWNER",
            ownerExclusive: true,
            read: (rt, message) => remindersProvider(store, timeZone).get(rt, message as never, {} as never),
          },
        ],
      });
      const contexts = (runtime as { contexts?: { tryRegister?: (ctx: unknown) => void } } | undefined)?.contexts;
      contexts?.tryRegister?.({
        id: "clock",
        label: "Clock",
        description: "Alarms, countdown timers, the stopwatch, and world clock.",
        descriptionCompressed: "Alarms, timers, stopwatch, and world clock.",
        sensitivity: "personal",
        cacheScope: "agent",
      });
      contexts?.tryRegister?.({
        id: "contacts",
        label: "Contacts",
        description: "Read-only search over the owner's phone address book.",
        descriptionCompressed: "Phone contacts search.",
        sensitivity: "personal",
        cacheScope: "agent",
      });
      if (options.earlierImport?.openLegacyStore !== undefined) {
        await importLegacyStoreForRuntime({
          legacyStoreDir: options.earlierImport.legacyStoreDir,
          owner: options.earlierImport.owner,
          account: options.earlierImport.account,
          stateDirectory: options.stateDirectory,
          runtime,
          conversationWorldId: options.earlierImport.conversationWorldId,
          openLegacyStore: options.earlierImport.openLegacyStore,
        });
      }
    },
    actions: [
      ...clock,
      reminders,
      ...controlActions(control, () => Date.now(), options.controlWaitTimeoutMs),
      ...(memoryGraphEnabled ? memoryGraphActions(memoryGraph) : []),
      decidePendingReview,
      ...contactsActions(contacts),
      ...weatherActions(weather),
    ],
    providers: [
      clockProvider(store, timeZone),
      remindersProvider(store, timeZone),
      controlProvider(control),
      ...(memoryGraphEnabled ? [memoryGraphProvider(memoryGraph)] : []),
      pendingReviewsProvider(),
      recentVoiceTurnsProvider(),
    ],
    routes: [
      ...(options.runtime ? [driveReviewRoute(options.runtime)] : []),
      ...clockRoutes(store, timeZone),
      ...remindersRoutes(store, options.runtime, timeZone),
      ...controlRoutes(control),
      ...localLlmRoutes(localLlm),
      ...localPiiRoutes(localPii),
      ...(memoryGraphEnabled ? memoryGraphRoutes(memoryGraph) : []),
    ],
  };
  return { plugin, store, control, localLlm, localPii, memoryGraph };
}

/**
 * Hosted module factory builder for `runAgentCli`'s `hostModules`, binding the Alpha product plugin
 * to the agent's state directory and timezone, and the earlier store the phone passes to the account
 * the launch names, so it is brought in only for its owner.
 * @public
 */
export function alphaAppsModuleWith(options: {
  readonly openLegacyStore?: LegacyStoreOpener;
  readonly configurePlannerProfile?: (runtime: AgentRuntimeLike, profile: AlphaPlannerProfile) => void;
} = {}): ModuleFactory<never> {
  return (context: ModuleContext) => {
    const environment = context.launch.environment;
    const decisionClient = Object.keys(pickDecisionModelEnv(environment ?? {})).length === 0
      ? createDecisionModelFromEnv()
      : undefined;
    const launch = context.launch as { readonly model?: { readonly backend?: string } } | undefined;
    const { plugin } = createAlphaAppsPlugin({
      stateDirectory: context.stateDirectory,
      timeZone: context.timeZone,
      runtime: context.runtime,
      launchBackend: launch?.model?.backend,
      environment,
      decisionClient,
      configurePlannerProfile: options.configurePlannerProfile,
      ownerEntityId: context.ownerEntityId,
      earlierImport: {
        legacyStoreDir: environment?.ALPHA_LEGACY_STORE_DIR,
        owner: parseEarlierOwner(environment?.ALPHA_LEGACY_OWNER),
        account: context.launch.account,
        conversationWorldId: context.conversationOwner?.world,
        openLegacyStore: options.openLegacyStore,
      },
    });
    return Effect.succeed({ name: alphaAppsPluginName, plugin });
  };
}

/**
 * Hosted module factory for `runAgentCli`'s `hostModules`, binding the Alpha product plugin to the agent's state directory and timezone.
 * @public
 */
export const alphaAppsModule: ModuleFactory<never> = alphaAppsModuleWith();

export { AlphaAppsStore } from "./store.ts";
export {
  AlphaControlCoordinator, CONTROL_ACTION_NAME, MAX_LEASE_OPS, isBlockedTarget, parseControlOp,
} from "./control.ts";
export { AlphaLocalLlmController } from "./local-llm.ts";
export {
  createAlphaKnownSecretRedactorService,
  createLoopbackPasswordsRedactorBackend,
  KNOWN_SECRET_REDACTOR_SERVICE_NAME,
  type KnownSecretRedactorBackend,
  localInferenceEngineFor,
} from "./local-pii-engine.ts";
export { AlphaLocalPiiController, LOCAL_PII_ENABLED_SETTING, LOCAL_PII_ROUTE_PATH, PII_ENTITY_RECOGNIZER_SERVICE_NAME } from "./local-pii.ts";
export {
  AlphaMemoryGraphCoordinator,
  MEMORY_GRAPH_ACTION_NAME,
  SAFARI_COPILOT_ACTION_NAME,
  isSensitiveSafariDomain,
} from "./memory-graph.ts";
/** GUI view declaration for returning to the previous screen, registered before `@elizaos/agent/views`. */
export const ALPHA_BACK_NAVIGATION_VIEW: NonNullable<AgentPlugin["views"]>[number] = {
  id: "back",
  label: "Previous screen",
  path: "/back",
  modalities: ["gui"],
  navigationAliases: ["go back", "previous", "previous screen"],
};

/** GUI view declaration for Telegram Saved Messages, registered before `@elizaos/agent/views`. */
export const ALPHA_TELEGRAM_SAVED_MESSAGES_VIEW: NonNullable<AgentPlugin["views"]>[number] = {
  id: "telegram-saved-messages",
  label: "Telegram Saved Messages",
  path: "/telegram/saved-messages",
  modalities: ["gui"],
  navigationAliases: ["saved messages", "saved-messages", "telegram saved messages", "saved messages chat"],
};

/**
 * Attach Alpha's GUI `"back"` and `"telegram-saved-messages"` views to a bundled plugin loaded
 * before `@elizaos/agent/views` so Eliza's `ViewHost` declares them alongside launch views without
 * modifying `spec/`.
 * @public main.vibe imports it by name in the generated host entry.
 */
export function withBackNavigationView(plugin: AgentPlugin): AgentPlugin {
  const existing = plugin.views ?? [];
  const additions = [ALPHA_BACK_NAVIGATION_VIEW, ALPHA_TELEGRAM_SAVED_MESSAGES_VIEW].filter(
    (candidate) => !existing.some((view) => view.id === candidate.id),
  );
  if (additions.length === 0) {
    return plugin;
  }
  return {
    ...plugin,
    views: [...existing, ...additions],
  };
}

/** @public main.vibe imports it by name in the generated host entry. */
export { makeNativeNotesCleanup } from "./notes-cleanup.vibe";

/** @public The generated host entry binds the workflow notice identity to the signed-in launch. */
export { workflowNoticeIdentityRoute } from "./workflow-notice.vibe";

/** @public Used by the generated host entry with the local inference engine. */
export { notesTranscriptionRoutes } from "./notes-transcription.ts";

/** @public Wraps the bundled Calendar plugin with Alpha's phone review gates. */
export { withCalendarReviews } from "./calendar-review.vibe";

/** @public Wraps the bundled Drive plugin with Alpha's phone review gates. */
export { withDriveReviews } from "./drive-review.vibe";

/** @public Configures the bundled Inbox read for Alpha's phone. */
export { withInboxReads } from "./inbox.vibe";

/** @public Used by the generated host entry with the resident Slack module. */
export { withSlackActions } from "./slack.vibe";

/** @public Used by the generated host entry with the resident Telegram module. */
export { isSavedMessagesQuery, withTelegramSavedMessages } from "./telegram.ts";

/** @public Downgrades `phone_call` to reviewed `phone_dial` when a phone lacks `phone.call.v1`. */
export { guardPhoneDialFallback } from "./phone-dial.ts";

/** @public Refuses `calendar_availability` proposals when the foreground surface is unverified. */
export { guardCalendarAvailabilitySurface, isCalendarAvailabilitySurfaceUnverified } from "./calendar-availability.ts";

/** @public Used by the generated host entry to gate NOTES_DELETE when Ask before Alpha acts is on. */
export { DestructiveActionGate, askBeforeActingOf, withNotesAskFirst } from "./ask-first.ts";

/** @public Wraps the bundled workflow plugin so `occurrencesOn()` works when Node disables Temporal. */
export { withWorkflowScheduleCompat } from "./workflow-schedule.ts";

/** @public Path E Layer-0 core tool manifest, direct device ops, and searchable Alpha App Guide. */
export {
  ALPHA_APP_GUIDE_SECTIONS,
  ALPHA_DIRECT_DEVICE_OPS,
  ALPHA_FAST_CORE_TOOLS,
  ALPHA_LAYER0_CORE_TOOLS,
  ALPHA_LAYER0_DOMAIN_TOOLS,
  ALPHA_LAYER0_META_TOOLS,
  ALPHA_MACOS_LAYER0_DOMAIN_TOOLS,
  registerAlphaHybridConfig,
  searchAlphaAppGuide,
  selectAlphaCoreTools,
  type AlphaAppGuideSection,
};
