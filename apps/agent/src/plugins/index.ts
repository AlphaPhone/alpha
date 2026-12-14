// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { type AgentPlugin, type ModuleContext, type ModuleFactory, turnNotes } from "@elizaos/agent-host";
import { Effect } from "effect";
import {
  ALPHA_APP_GUIDE_SECTIONS, ALPHA_DIRECT_DEVICE_OPS,
  ALPHA_LAYER0_CORE_TOOLS, ALPHA_LAYER0_DOMAIN_TOOLS, ALPHA_LAYER0_META_TOOLS,
  ALPHA_MACOS_LAYER0_DOMAIN_TOOLS, type AlphaAppGuideSection, type AlphaPlannerProfile,
  registerAlphaHybridConfig, searchAlphaAppGuide, selectAlphaCoreTools,
} from "./app-guide.ts";
import { DestructiveActionGate } from "./ask-first.ts";
import { clockActions, clockProvider, clockRoutes } from "./clock.ts";
import { type ContactsBackend, contactsActions, selectContactsBackend } from "./contacts.ts";
import { AlphaControlCoordinator, controlActions, controlProvider, controlRoutes } from "./control.ts";
import {
  type ClefModelSelector, type CloudflareClefConfig, type DecisionAnswer, type DecisionChoiceQuestion,
  type DecisionImage, type DecisionImageMediaType, type DecisionJsonValue, type DecisionModelClient,
  type DecisionNoulQuestion, type DecisionParams, type DecisionProviderName, type DecisionQuestion,
  type DecisionResult, type DecisionScoreQuestion, type ResolvedDecisionConfig, type TypeSafeJevConfig,
  DECISION_MODEL_CONFIG_ENV_KEYS, DECISION_MODEL_ENV_KEYS, DECISION_MODEL_SECRET_ENV_KEYS,
  DECISION_MODEL_TYPE, DECISION_PRICING_USD_PER_1M_INPUT, createCloudflareClefClient,
  createDecisionModelFromEnv, createTypeSafeJevClient, estimateDecisionCostUsd,
  formatDecisionModelStatus, pickDecisionModelEnv, registerAlphaDecisionModels,
  resolveDecisionModelConfig, validateDecisionParams,
} from "./decision-models.ts";
import { driveReviewRoute } from "./drive-review.vibe";
import { type CloudAccount, importLegacyStoreForRuntime, type LegacyStoreOpener, parseEarlierOwner } from "./legacy-import.ts";
import { AlphaLocalLlmController, localLlmRoutes, registerLocalLlmModels } from "./local-llm.ts";
import { AlphaLocalPiiController, localPiiRoutes } from "./local-pii.ts";
import { AlphaMemoryGraphCoordinator, memoryGraphActions, memoryGraphProvider, memoryGraphRoutes } from "./memory-graph.ts";
import { decidePendingReviewAction, pendingReviewsProvider, readPendingReviews } from "./pending-reviews.ts";
import { formatRecentVoiceTurnsNote, recentVoiceTurnsProvider } from "./recent-voice-turns.ts";
import { remindersAction, remindersProvider, remindersRoutes } from "./reminders.ts";
import { AlphaAppsStore } from "./store.ts";
import type { AgentRuntimeLike } from "./types.ts";
import { selectWeatherBackend, type WeatherBackend, weatherActions } from "./weather.ts";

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
  readonly memoryGraph?: AlphaMemoryGraphCoordinator;
  readonly decisionClient?: DecisionModelClient;
  readonly enableMemoryGraph?: boolean;
  readonly contacts?: ContactsBackend;
  readonly weather?: WeatherBackend;
  readonly launchBackend?: string;
  readonly environment?: Readonly<Record<string, string>>;
  readonly controlWaitTimeoutMs?: number;
  readonly configurePlannerProfile?: (runtime: AgentRuntimeLike, profile: AlphaPlannerProfile) => void;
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
  const contacts = selectContactsBackend({
    backend: options.contacts,
    environment: options.environment,
  });
  const weather = selectWeatherBackend({ backend: options.weather, environment: options.environment });
  const timeZone = options.timeZone ?? "UTC";
  const askFirst = new DestructiveActionGate();
  const reminders = remindersAction(store, timeZone, askFirst);
  turnNotes.set(reminders, (_runtime, message) => formatRecentVoiceTurnsNote(message));
  const plugin: AgentPlugin = {
    name: alphaAppsPluginName,
    description: "Alpha first-party Clock, Reminders, Contacts, Weather, Local LLM, Memory Graph, Safari Co-Pilot, and bounded Device Control actions, providers, and HTTP routes.",
    init: async (_config, runtime) => {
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
      ...clockActions(store, timeZone, askFirst),
      reminders,
      ...controlActions(control, () => Date.now(), options.controlWaitTimeoutMs),
      ...(memoryGraphEnabled ? memoryGraphActions(memoryGraph) : []),
      decidePendingReviewAction(),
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
    const processDecisionEnv = pickDecisionModelEnv(process.env);
    const launchEnv = context.launch.environment;
    const environment = Object.keys(processDecisionEnv).length === 0
      ? launchEnv
      : { ...processDecisionEnv, ...launchEnv };
    const launch = context.launch as { readonly model?: { readonly backend?: string } } | undefined;
    const { plugin } = createAlphaAppsPlugin({
      stateDirectory: context.stateDirectory,
      timeZone: context.timeZone,
      runtime: context.runtime,
      launchBackend: launch?.model?.backend,
      environment,
      configurePlannerProfile: options.configurePlannerProfile,
      earlierImport: {
        legacyStoreDir: launchEnv?.ALPHA_LEGACY_STORE_DIR,
        owner: parseEarlierOwner(launchEnv?.ALPHA_LEGACY_OWNER),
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
  type ClefModelSelector, type CloudflareClefConfig, type DecisionAnswer, type DecisionChoiceQuestion,
  type DecisionImage, type DecisionImageMediaType, type DecisionJsonValue, type DecisionModelClient,
  type DecisionNoulQuestion, type DecisionParams, type DecisionProviderName, type DecisionQuestion,
  type DecisionResult, type DecisionScoreQuestion, type ResolvedDecisionConfig, type TypeSafeJevConfig,
  DECISION_MODEL_CONFIG_ENV_KEYS, DECISION_MODEL_ENV_KEYS, DECISION_MODEL_SECRET_ENV_KEYS,
  DECISION_MODEL_TYPE, DECISION_PRICING_USD_PER_1M_INPUT, createCloudflareClefClient,
  createDecisionModelFromEnv, createTypeSafeJevClient, estimateDecisionCostUsd,
  formatDecisionModelStatus, pickDecisionModelEnv, registerAlphaDecisionModels,
  resolveDecisionModelConfig, validateDecisionParams,
};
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

/**
 * Attach Alpha's GUI `"back"` view to a bundled plugin loaded before `@elizaos/agent/views`
 * so Eliza's `ViewHost` declares `"back"` alongside launch views without modifying `spec/`.
 * @public main.vibe imports it by name in the generated host entry.
 */
export function withBackNavigationView(plugin: AgentPlugin): AgentPlugin {
  const existing = plugin.views ?? [];
  if (existing.some((view) => view.id === ALPHA_BACK_NAVIGATION_VIEW.id)) {
    return plugin;
  }
  return {
    ...plugin,
    views: [...existing, ALPHA_BACK_NAVIGATION_VIEW],
  };
}

/** @public main.vibe imports it by name in the generated host entry. */
export { makeNativeNotesCleanup } from "./notes-cleanup.vibe";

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

/** @public Used by the generated host entry to gate NOTES_DELETE when Ask before Alpha acts is on. */
export { DestructiveActionGate, askBeforeActingOf, withNotesAskFirst } from "./ask-first.ts";

/** @public Path E Layer-0 core tool manifest, direct device ops, and searchable Alpha App Guide. */
export {
  ALPHA_APP_GUIDE_SECTIONS,
  ALPHA_DIRECT_DEVICE_OPS,
  ALPHA_LAYER0_CORE_TOOLS,
  ALPHA_LAYER0_DOMAIN_TOOLS,
  ALPHA_LAYER0_META_TOOLS,
  ALPHA_MACOS_LAYER0_DOMAIN_TOOLS,
  registerAlphaHybridConfig,
  searchAlphaAppGuide,
  selectAlphaCoreTools,
  type AlphaAppGuideSection,
};
