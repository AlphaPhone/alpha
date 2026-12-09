// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type { AgentPlugin, ModuleContext, ModuleFactory } from "@elizaos/agent-host";
import { Effect } from "effect";
import { DestructiveActionGate } from "./ask-first.ts";
import { clockActions, clockProvider, clockRoutes } from "./clock.ts";
import { type ContactsBackend, contactsActions, selectContactsBackend } from "./contacts.ts";
import { AlphaControlCoordinator, controlActions, controlProvider, controlRoutes } from "./control.ts";
import { type CloudAccount, importLegacyStoreForRuntime, type LegacyStoreOpener, parseEarlierOwner } from "./legacy-import.ts";
import { AlphaLocalLlmController, localLlmRoutes, registerLocalLlmModels } from "./local-llm.ts";
import { AlphaMemoryGraphCoordinator, memoryGraphActions, memoryGraphProvider, memoryGraphRoutes } from "./memory-graph.ts";
import { decidePendingReviewAction, pendingReviewsProvider } from "./pending-reviews.ts";
import { remindersAction, remindersProvider, remindersRoutes } from "./reminders.ts";
import { SignalCoordinator, signalActions, signalProvider, signalRoutes } from "./signal/index.ts";
import { AlphaAppsStore } from "./store.ts";
import type { AgentRuntimeLike, NotificationServiceLike } from "./types.ts";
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
  readonly memoryGraph?: AlphaMemoryGraphCoordinator;
  readonly signal?: SignalCoordinator;
  readonly contacts?: ContactsBackend;
  readonly weather?: WeatherBackend;
  readonly storageKey?: Buffer;
  readonly notifications?: NotificationServiceLike;
  readonly launchBackend?: string;
  readonly environment?: Readonly<Record<string, string>>;
  readonly controlWaitTimeoutMs?: number;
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
  readonly memoryGraph: AlphaMemoryGraphCoordinator;
  readonly signal: SignalCoordinator;
} {
  const store = options.store ?? new AlphaAppsStore({ stateDirectory: options.stateDirectory });
  const control = options.control ?? new AlphaControlCoordinator();
  const memoryGraph = options.memoryGraph ?? new AlphaMemoryGraphCoordinator();
  const localLlm = options.localLlm ?? new AlphaLocalLlmController({
    stateDirectory: options.stateDirectory,
    launchBackend: options.launchBackend,
    environment: options.environment,
  });
  const signal = options.signal ?? new SignalCoordinator({
    stateDirectory: options.stateDirectory,
    storageKey: options.storageKey,
    environment: options.environment,
    notifications: options.notifications,
  });
  const contacts = selectContactsBackend({
    backend: options.contacts,
    environment: options.environment,
  });
  const weather = selectWeatherBackend({ backend: options.weather, environment: options.environment });
  const timeZone = options.timeZone ?? "UTC";
  const askFirst = new DestructiveActionGate();
  const plugin: AgentPlugin = {
    name: alphaAppsPluginName,
    description: "Alpha first-party Clock, Reminders, Contacts, Weather, Signal, Local LLM, Memory Graph, Safari Co-Pilot, and bounded Device Control actions, providers, and HTTP routes.",
    init: async (_config, runtime) => {
      registerLocalLlmModels(runtime, localLlm);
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
        id: "signal",
        label: "Signal",
        description: "The owner's own linked Signal account: end-to-end encrypted chats, messages, and owner-approved sends.",
        descriptionCompressed: "The owner's Signal.",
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
      remindersAction(store, timeZone, askFirst),
      ...controlActions(control, () => Date.now(), options.controlWaitTimeoutMs),
      ...memoryGraphActions(memoryGraph),
      decidePendingReviewAction(),
      ...signalActions(signal),
      ...contactsActions(contacts),
      ...weatherActions(weather),
    ],
    providers: [
      clockProvider(store, timeZone),
      remindersProvider(store, timeZone),
      controlProvider(control),
      memoryGraphProvider(memoryGraph),
      pendingReviewsProvider(),
      signalProvider(signal),
    ],
    routes: [
      ...clockRoutes(store, timeZone),
      ...remindersRoutes(store, options.runtime, timeZone),
      ...controlRoutes(control),
      ...localLlmRoutes(localLlm),
      ...memoryGraphRoutes(memoryGraph),
      ...signalRoutes(signal),
    ],
  };
  return { plugin, store, control, localLlm, memoryGraph, signal };
}

/**
 * Hosted module factory builder for `runAgentCli`'s `hostModules`, binding the Alpha product plugin
 * to the agent's state directory and timezone, and the earlier store the phone passes to the account
 * the launch names, so it is brought in only for its owner.
 * @public
 */
export function alphaAppsModuleWith(options: { readonly openLegacyStore?: LegacyStoreOpener } = {}): ModuleFactory<never> {
  return (context: ModuleContext) => {
    const environment = context.launch.environment;
    const launch = context.launch as { readonly model?: { readonly backend?: string } } | undefined;
    const rawKey = (context as { readonly storageKey?: Uint8Array } | undefined)?.storageKey;
    const storageKey = rawKey !== undefined && rawKey.length === 32 ? Buffer.from(rawKey) : undefined;
    const { plugin } = createAlphaAppsPlugin({
      stateDirectory: context.stateDirectory,
      timeZone: context.timeZone,
      runtime: context.runtime,
      storageKey,
      launchBackend: launch?.model?.backend,
      environment,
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
  AlphaMemoryGraphCoordinator,
  MEMORY_GRAPH_ACTION_NAME,
  SAFARI_COPILOT_ACTION_NAME,
  isSensitiveSafariDomain,
} from "./memory-graph.ts";
/** @public main.vibe imports it by name in the generated host entry. */
export { makeNativeNotesCleanup } from "./notes-cleanup.vibe";

/** @public Used by the generated host entry with the local inference engine. */
export { notesTranscriptionRoutes } from "./notes-transcription.ts";

/** @public Configures the bundled Inbox read for Alpha's phone. */
export { withInboxReads } from "./inbox.vibe";

/** @public Used by the generated host entry with the resident Slack module. */
export { withSlackActions } from "./slack.vibe";

/** @public Used by the generated host entry to gate NOTES_DELETE when Ask before Alpha acts is on. */
export { DestructiveActionGate, askBeforeActingOf, withNotesAskFirst } from "./ask-first.ts";
