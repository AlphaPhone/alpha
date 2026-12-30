// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { type AgentPlugin, deviceTurnFor, type ModuleContext, type ModuleFactory, offeredDeviceOpTypes, readTurnContext, turnNotes } from "@elizaos/agent-host";
import { canActionRun, readActionAllowlist, type IAgentRuntime, type Memory } from "@elizaos/core";
import { Effect } from "effect";
import {
  ALPHA_APP_GUIDE_SECTIONS, ALPHA_DIRECT_DEVICE_OPS, ALPHA_FAST_CORE_TOOLS,
  ALPHA_LAYER0_CORE_TOOLS, ALPHA_LAYER0_DOMAIN_TOOLS, ALPHA_LAYER0_META_TOOLS,
  ALPHA_MACOS_LAYER0_DOMAIN_TOOLS, type AlphaAppGuideSection, type AlphaPlannerProfile,
  configureAlphaPlanner, searchAlphaAppGuide, selectAlphaCoreTools,
} from "./app-guide.ts";
import { DestructiveActionGate, wrapViewsNaturalReply } from "./ask-first.ts";
import { guardCalendarAvailabilitySurface } from "./calendar-availability.ts";
import { clockActions, clockProvider, clockRoutes } from "./clock.ts";
import { type ContactsBackend, contactsActions, selectContactsBackend } from "./contacts.ts";
import { AlphaControlCoordinator, controlActions, controlProvider, controlRoutes } from "./control.ts";
import { createDecisionModelFromEnv, type DecisionModelClient, pickDecisionModelEnv, registerAlphaDecisionModels } from "./decision-models.ts";
import { driveReviewRoute } from "./drive-review.vibe";
import { withoutOverlayContext } from "./local-compactor.ts";
import { type CloudAccount, importStoredStateForRuntime, parseStoredOwner, type StoredStateOpener } from "./state-import.ts";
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
  const source = turn?.message.content ?? content;
  const words = (turn?.ownerText ?? (typeof source.text === "string" ? source.text : "")).trim();
  const ownerText = source.source === "device" && asRecord(source.metadata).overlayContext
    ? withoutOverlayContext(words).trim() : words;
  if (ownerText === "") return undefined;
  const metadata = asRecord(content.metadata);
  const { observation, screen } = readTurnContext(turn?.message ?? message);
  const sensitive = metadata.sensitive === true || observation?.sensitive === true;
  const hasPendingReviews = !sensitive && readPendingReviews(message).length > 0;
  const screenState: FastRetrieverScreenState = sensitive
    ? { sensitive: true }
    : {
        ...(observation?.view === undefined ? {} : { view: observation.view }),
        ...(screen?.layer === undefined ? {} : { layer: screen.layer }),
        sensitive: false,
        ...(hasPendingReviews ? { hasPendingReviews: true } : {}),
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
    && turn !== undefined
    && turn.negotiation.tag !== "Refused"
    && turn.capabilities.length > 0
    ? new Set(offeredDeviceOpTypes(runtime, turn))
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
  readonly stateImport?: {
    readonly sourceStoreDir?: string;
    readonly owner?: CloudAccount;
    readonly account?: CloudAccount;
    readonly conversationWorldId?: string;
    readonly openStoredStore?: StoredStateOpener;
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
    conversationWorldId: options.stateImport?.conversationWorldId,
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
      wrapViewsNaturalReply(runtime);
      guardPhoneDialFallback(runtime);
      guardCalendarAvailabilitySurface(runtime);
      ensureRecentActionTracking(runtime);
      void localPii.attachRuntime(runtime);
      registerLocalLlmModels(runtime, localLlm);
      registerAlphaDecisionModels(runtime, {
        environment: options.environment,
        client: options.decisionClient,
      });
      configureAlphaPlanner(runtime, {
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
      if (options.stateImport?.openStoredStore !== undefined) {
        await importStoredStateForRuntime({
          sourceStoreDir: options.stateImport.sourceStoreDir,
          owner: options.stateImport.owner,
          account: options.stateImport.account,
          stateDirectory: options.stateDirectory,
          runtime,
          conversationWorldId: options.stateImport.conversationWorldId,
          openStoredStore: options.stateImport.openStoredStore,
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
 * to the agent's state directory and timezone, and the stored state the phone passes to the account
 * the launch names, so it is brought in only for its owner.
 * @public
 */
export function alphaAppsModuleWith(options: {
  readonly openStoredStore?: StoredStateOpener;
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
      stateImport: {
        sourceStoreDir: environment?.ALPHA_IMPORT_STORE_DIR,
        owner: parseStoredOwner(environment?.ALPHA_IMPORT_OWNER),
        account: context.launch.account,
        conversationWorldId: context.conversationOwner?.world,
        openStoredStore: options.openStoredStore,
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

/** GUI view declaration for Messages filtered to unread conversations, registered before `@elizaos/agent/views`. */
export const ALPHA_MESSAGES_UNREAD_VIEW: NonNullable<AgentPlugin["views"]>[number] = {
  id: "messages-unread",
  label: "Unread Messages",
  path: "/messages/unread",
  modalities: ["gui"],
  navigationAliases: [
    "unread messages",
    "messages unread",
    "unread filter",
    "unread filter in messages",
    "messages unread filter",
    "filter messages to unread",
    "unread conversations",
  ],
};

/** GUI view declaration for Messages showing all conversations, registered before `@elizaos/agent/views`. */
export const ALPHA_MESSAGES_ALL_VIEW: NonNullable<AgentPlugin["views"]>[number] = {
  id: "messages-all",
  label: "All Messages",
  path: "/messages/all",
  modalities: ["gui"],
  navigationAliases: [
    "all messages",
    "messages all",
    "all conversations",
    "show all messages",
    "turn off unread filter",
    "clear unread filter",
  ],
};

/**
 * Attach Alpha's extra GUI views (`"back"`, `"telegram-saved-messages"`, `"messages-unread"`,
 * `"messages-all"`) to a bundled plugin loaded before `@elizaos/agent/views` so Eliza's `ViewHost`
 * declares them alongside launch views without modifying `spec/`.
 * @public main.vibe imports it by name in the generated host entry.
 */
export function withBackNavigationView(plugin: AgentPlugin): AgentPlugin {
  const existing = plugin.views ?? [];
  const additions = [
    ALPHA_BACK_NAVIGATION_VIEW,
    ALPHA_TELEGRAM_SAVED_MESSAGES_VIEW,
    ALPHA_MESSAGES_UNREAD_VIEW,
    ALPHA_MESSAGES_ALL_VIEW,
  ].filter(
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
export { DestructiveActionGate, askBeforeActingOf, withNotesAskFirst, wrapViewsNaturalReply } from "./ask-first.ts";

/** @public Wraps the bundled workflow plugin so `occurrencesOn()` works when Node disables Temporal. */
export { withWorkflowSchedulePolyfill } from "./workflow-schedule.ts";

/** @public Layer-0 core tool manifest, direct device ops, and searchable Alpha App Guide. */
export {
  ALPHA_APP_GUIDE_SECTIONS,
  ALPHA_DIRECT_DEVICE_OPS,
  ALPHA_FAST_CORE_TOOLS,
  ALPHA_LAYER0_CORE_TOOLS,
  ALPHA_LAYER0_DOMAIN_TOOLS,
  ALPHA_LAYER0_META_TOOLS,
  ALPHA_MACOS_LAYER0_DOMAIN_TOOLS,
  configureAlphaPlanner,
  searchAlphaAppGuide,
  selectAlphaCoreTools,
  type AlphaAppGuideSection,
};
