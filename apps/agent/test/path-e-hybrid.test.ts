// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
// spec/agent/index.md, "The agent is Alpha, made by Alpha Compute, with a system prompt"
import { readFileSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { characterAdmitted, bundledPlugins, productPluginName } from "../gen/agent.ts";
import { entrySource } from "../src/main.vibe";
import {
  ALPHA_APP_GUIDE_SECTIONS,
  ALPHA_BACK_NAVIGATION_VIEW,
  ALPHA_DIRECT_DEVICE_OPS,
  ALPHA_LAYER0_CORE_TOOLS,
  ALPHA_LAYER0_DOMAIN_TOOLS,
  ALPHA_MACOS_LAYER0_DOMAIN_TOOLS,
  ALPHA_TELEGRAM_SAVED_MESSAGES_VIEW,
  createAlphaAppsPlugin,
  registerAlphaHybridConfig,
  searchAlphaAppGuide,
  selectAlphaCoreTools,
  withBackNavigationView,
  withNotesAskFirst,
} from "../src/plugins/index.ts";
import {
  compactLocalPromptText,
  compactLocalUdsMessages,
  DEFAULT_LOCAL_MAX_TOKENS,
  LOCAL_PROMPT_HEAD_CHARS,
  MAX_LOCAL_PROMPT_CHARS,
  MAX_LOCAL_TOOLS_CHARS,
} from "../src/plugins/local-llm.ts";
import { SCREEN_READ_MAX_TOKENS, SCREEN_READ_SYSTEM_PROMPT } from "../src/plugins/screen-premodel.ts";
import type { AgentAction, AgentRuntimeLike } from "../src/plugins/types.ts";

const hostDir = path.resolve(import.meta.dirname, "../host");

const requireAction = (actions: readonly AgentAction[] | undefined, target: string): AgentAction => {
  const match = actions?.find(({ name }) => name === target);
  if (match === undefined) throw new Error(`Expected action ${target}`);
  return match;
};

describe("Path E Eliza-Pi Hybrid configuration in Alpha", () => {
  it("keeps character.json compact, immutable, deduplicated, and admitted with all Alpha safety, clock, and mode rules", () => {
    const character = JSON.parse(readFileSync(path.join(hostDir, "character.json"), "utf8")) as {
      name: string;
      system: string;
      bio: string[];
    };
    expect(characterAdmitted(character.name, character.system.trim())).toBe(true);
    expect(character.system.length).toBeLessThan(4800);
    expect(character.system).toContain("when the page has little text, say it has little on it");
    expect(character.system).toContain("you cannot clear browsing history yourself");
    expect(character.system).not.toContain("Setup Paths");
    expect(character.system).not.toContain("alpha-updates");
    expect(character.system).not.toContain("# Cue & Tag Protocol");
    expect(character.system).not.toMatch(/\b(?:password|passwd|secret|token|api[_-]?key)\s*[:=]/iu);
    expect(character.system).toContain("You are Alpha, made by Alpha Compute.");
    expect(character.system).toContain("mode=voice");
    expect(character.system).toContain("mode=typed");
    expect(character.system).toContain("tool_search");
    expect(character.system).toContain("run_action");
    expect(character.system).toContain("Slack/Slackbot history: `SLACK_READ_MESSAGES`, never phone texts.");
    expect(character.system).toContain("get_live_context");
    expect(character.system).toContain("`PROPOSE_DEVICE_ACTION` `browser_tab_switch`");
    expect(character.system).toContain("`browser_tab_new` (`private: true` for private)");
    expect(character.system).toContain("Read or search mail with `INBOX_READ`");
    expect(character.system).toContain("`missedOnly: true` for missed calls");
    expect(character.system).toContain("only connected calls of positive duration");
    expect(character.system).toContain("CLOCK_ALARM");
    expect(character.system).toContain("CLOCK_TIMER");
    expect(character.system).toContain("CLOCK_STOPWATCH");
    expect(character.system).toContain("CLOCK_WORLD");
    expect(character.system).toContain("MAPS_COVERAGE");
    expect(character.system).toContain("camera_capture_photo");
    expect(character.system).toContain("photos_filter");
    expect(character.system).toContain("photos_open");
    expect(character.system).toContain("macOS/desktop/coding/computer-use");
    expect(character.system).toContain("DECIDE_PENDING_REVIEW");
    expect(character.system).toContain("Wallet transfers are NEVER voice-approvable");
    expect(character.system).toContain("cannot block a number yet");
    expect(character.system).toContain("tap Add to Home to add");
    expect(character.system).toContain("NEVER claim you cannot read or access an app without calling `tool_search` first");
    expect(character.system).toContain("`back` for go back/previous screen");
    expect(character.system).toContain("Being in Browser never blocks opening other apps with `VIEWS`");
    expect(character.system).toContain("Open Contacts with `VIEWS` (`contacts`)");
    expect(character.system).toContain("run `MAPS_PLACE` first and then call `VIEWS` `maps`");
    expect(character.system).toContain("Searches stay in chat.");
    expect(character.system).toContain("Show a prior place: `MAPS_SELECT`");
    expect(character.system).toContain("`MAPS_NAVIGATION_START` (`tool_search`)");
    expect(character.system).toContain("`MAPS_NAVIGATION_STOP`");
    expect(character.system).toContain("`SLACK_SEARCH_MESSAGES`");
    expect(character.system).toContain("Current city/area: `MAPS_WHERE_AM_I`");
    expect(character.system).toContain('run_action(action="files_filter",args={kind:"pdf"})');
    expect(character.system).toContain("`files_open` with `shown`");
    expect(character.system).toContain('run_action(action="files_open",args={shown:1})');
    expect(character.system).toContain("`NOTES_LIST`");
    expect(character.system).toContain("`NOTES_GET`");
    expect(character.system).toContain("`new-reminder`");
    expect(character.system).toContain("open `google` with `VIEWS`");
    expect(character.system).toContain("DRIVE_STORAGE_QUOTA");
    expect(character.system).toContain("WEATHER_LOOKUP");
  });

  it("declares the GUI back and Telegram Saved Messages views via withBackNavigationView on a plugin loaded before @elizaos/agent/views", () => {
    const { plugin } = createAlphaAppsPlugin({ timeZone: "America/Los_Angeles" });
    expect(plugin.views).toBeUndefined();

    const wrapped = withBackNavigationView({ name: "@elizaos/plugin-files", description: "files" });
    expect(wrapped.views).toEqual([ALPHA_BACK_NAVIGATION_VIEW, ALPHA_TELEGRAM_SAVED_MESSAGES_VIEW]);
    expect(withBackNavigationView(wrapped)).toBe(wrapped);
    expect(ALPHA_BACK_NAVIGATION_VIEW.id).toBe("back");
    expect(ALPHA_BACK_NAVIGATION_VIEW.label).toBe("Previous screen");
    expect(ALPHA_BACK_NAVIGATION_VIEW.path).toBe("/back");
    expect(ALPHA_BACK_NAVIGATION_VIEW.modalities).toEqual(["gui"]);
    expect(ALPHA_BACK_NAVIGATION_VIEW.navigationAliases).toContain("go back");
    expect(ALPHA_BACK_NAVIGATION_VIEW.navigationAliases).toContain("previous screen");
    expect(ALPHA_TELEGRAM_SAVED_MESSAGES_VIEW.id).toBe("telegram-saved-messages");
    expect(ALPHA_TELEGRAM_SAVED_MESSAGES_VIEW.modalities).toEqual(["gui"]);
    expect(ALPHA_TELEGRAM_SAVED_MESSAGES_VIEW.navigationAliases).toContain("saved messages");

    const source = entrySource(bundledPlugins, [], { name: productPluginName, module: "alphaAppsModuleWith" });
    expect(source).toContain("withBackNavigationView");
    const filesIndex = bundledPlugins.indexOf("@elizaos/plugin-files");
    expect(filesIndex).toBeGreaterThanOrEqual(0);
    expect(source).toContain(`withBackNavigationView(plugin${filesIndex}.default ?? plugin${filesIndex}.plugin)`);
  });

  it("freezes the ASCII-sorted Layer-0 core tool set, 36 direct device ops, and macOS core parity", () => {
    expect(ALPHA_LAYER0_CORE_TOOLS).toHaveLength(36);
    const sorted = [...ALPHA_LAYER0_CORE_TOOLS].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
    expect(ALPHA_LAYER0_CORE_TOOLS).toEqual(sorted);
    expect(ALPHA_LAYER0_DOMAIN_TOOLS).toContain("CLOCK_WORLD");
    expect(ALPHA_LAYER0_DOMAIN_TOOLS).toContain("MAPS_PLACE");
    expect(ALPHA_LAYER0_DOMAIN_TOOLS).toContain("WEATHER_LOOKUP");
    expect(ALPHA_LAYER0_DOMAIN_TOOLS).toContain("NOTES_DELETE");
    expect(ALPHA_LAYER0_DOMAIN_TOOLS).toContain("NOTES_MOVE");
    expect(ALPHA_LAYER0_DOMAIN_TOOLS).toContain("NOTES_RESTORE");
    expect(ALPHA_LAYER0_DOMAIN_TOOLS).toContain("NOTES_UPDATE");
    expect(ALPHA_LAYER0_DOMAIN_TOOLS).toEqual(expect.arrayContaining([
      "OWNER_GOALS",
      "OWNER_ROUTINES",
      "SIGNAL_GET_SAFETY_NUMBER",
      "SIGNAL_LIST_CHATS",
      "SIGNAL_LIST_DEVICES",
      "SIGNAL_READ_MESSAGES",
      "SIGNAL_SEARCH_MESSAGES",
      "SIGNAL_STATUS",
      "SIGNAL_SUMMARIZE_THREAD",
    ]));
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("CLOCK_WORLD");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("DEVICE_CONTROL");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("INBOX_COMPOSE_EMAIL");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("INBOX_READ");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("NOTES_DELETE");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("NOTES_GET");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("NOTES_LIST");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("NOTES_MOVE");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("NOTES_RESTORE");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("NOTES_UPDATE");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("OWNER_GOALS");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("OWNER_ROUTINES");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("MAPS_PLACE");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("MAPS_SELECT");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("MAPS_WHERE_AM_I");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("PROPOSE_DEVICE_ACTION");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("SIGNAL_LIST_CHATS");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("SIGNAL_READ_MESSAGES");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("SIGNAL_STATUS");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("VIEWS");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("WEATHER_LOOKUP");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("WEB_SEARCH");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("WORKFLOW");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("tool_search");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("run_action");
    expect(ALPHA_LAYER0_CORE_TOOLS).toContain("get_live_context");
    expect(ALPHA_DIRECT_DEVICE_OPS).toHaveLength(36);
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("camera_capture_photo");
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("photos_filter");
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("photos_open");
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("browser_tab_switch");
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("browser_tab_new");
    expect(ALPHA_DIRECT_DEVICE_OPS).toEqual(expect.arrayContaining(["browser_tabs_show", "browser_history", "browser_find"]));
    expect(ALPHA_DIRECT_DEVICE_OPS).toEqual(expect.arrayContaining(["files_filter", "files_open", "files_folder_create"]));
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("screen_press");
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("system_volume");
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("phone_call");
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("phone_dial");
    expect(ALPHA_DIRECT_DEVICE_OPS).toEqual(expect.arrayContaining(["contact_create", "contact_show", "contact_update", "contact_delete"]));
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("calendar_availability");
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("calendar_create_local");
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("calendar_named");
    expect(ALPHA_DIRECT_DEVICE_OPS).toContain("notes_folder_create");

    const phoneTools = selectAlphaCoreTools({ actions: [{ name: "CLOCK_ALARM" }] } as unknown as AgentRuntimeLike);
    expect(phoneTools).toEqual([...ALPHA_LAYER0_DOMAIN_TOOLS]);
    expect(phoneTools).toContain("MAPS_PLACE");
    expect(phoneTools).toContain("VIEWS");
    expect(phoneTools).toContain("WEATHER_LOOKUP");

    const macTools = selectAlphaCoreTools({ actions: [{ name: "CLOCK_ALARM" }, { name: "COMPUTER_USE" }, { name: "SHELL" }] } as unknown as AgentRuntimeLike);
    expect(macTools).toHaveLength(ALPHA_LAYER0_DOMAIN_TOOLS.length + ALPHA_MACOS_LAYER0_DOMAIN_TOOLS.length);
    expect(macTools).toContain("COMPUTER_USE");
    expect(macTools).toContain("SHELL");
    expect(macTools).toContain("READ");
    const macSorted = [...macTools].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
    expect(macTools).toEqual(macSorted);
  });

  it("extracts all 23 verbatim Alpha App Guide sections with accurate on-demand search", () => {
    expect(ALPHA_APP_GUIDE_SECTIONS).toHaveLength(23);
    const blockHits = searchAlphaAppGuide("How do I block a number?", 2);
    expect(blockHits[0]?.title).toBe("Phone");
    expect(blockHits[0]?.content).toContain("cannot block a number yet");

    const darkHits = searchAlphaAppGuide("turn on dark mode theme", 2);
    expect(darkHits[0]?.title).toBe("Settings > General");
    expect(darkHits[0]?.content).toContain("Theme");

    const historyHits = searchAlphaAppGuide("clear browsing history", 2);
    expect(historyHits[0]?.title).toBe("Browser");
    expect(historyHits[0]?.content).toContain("Clear history");

    const homeHits = searchAlphaAppGuide("edit move remove home screen tiles", 2);
    expect(homeHits[0]?.id).toBe("guide.home_tiles");
    expect(homeHits[0]?.content).toContain("long press");
    expect(homeHits[0]?.content).toMatch(/Launcher3.*Apps list.*drag it to Remove/u);
    expect(homeHits[0]?.content).toMatch(/Classic Alpha Home.*Add to Home.*Done/u);

    const gmailHits = searchAlphaAppGuide("connect gmail email google account", 2);
    expect(gmailHits.some((section) => section.id === "guide.connect_accounts")).toBe(true);

    const [billing] = searchAlphaAppGuide("Alpha Cloud subscription", 1);
    expect(billing?.id).toBe("guide.settings_account");
    expect(billing?.content).toContain("Active subscriptions include unlimited cloud usage");
    expect(billing?.content).toContain("automatically receives free lifetime Pro");

    const [credits] = searchAlphaAppGuide("How do I add Alpha Cloud credits?", 1);
    expect(credits?.id).toBe("guide.settings_account");
    expect(credits?.content).toContain("doesn’t offer one-time credit purchases");
    expect(credits?.content).toContain("Manage billing");
    expect(credits?.content).not.toContain("Add credits");

    const scanHits = searchAlphaAppGuide("scan document", 2);
    expect(scanHits[0]?.title).toBe("Files");
    expect(scanHits[0]?.content).toContain("Scan document");

    const driveHits = searchAlphaAppGuide("google drive shared drives empty trash", 2);
    expect(driveHits[0]?.id).toBe("guide.drive");
    expect(driveHits[0]?.content).toMatch(/separate Android app.*Search Drive.*New folder.*Move to trash.*Restore/u);
    expect(driveHits[0]?.content).toMatch(/Classic Alpha.*Files tab.*Offline.*Upload.*Manage access.*Empty trash/u);
    for (const id of ["guide.drive", "guide.connect_accounts"]) {
      const help = ALPHA_APP_GUIDE_SECTIONS.find((entry) => entry.id === id)?.content;
      expect(help).toMatch(/separate Android Drive app.*Connect Google or Allow Drive access.*Read only or Read and manage/u);
      expect(help).toMatch(/Classic Alpha.*Open Settings under Connect Google Drive.*Connect Drive for reading and writing/u);
      expect(help).toContain("grant write access and turn on Drive changes");
      expect(help).toContain("Each agent read or change needs your approval on the phone");
    }
  });

  it("registers Path E hybrid settings and owner-exclusive liveContextScopes during plugin init", async () => {
    const settings = new Map<string, string>();
    let capturedProfile: {
      readonly coreTools?: readonly string[];
      readonly directDeviceOps?: readonly string[];
      readonly appGuideSections?: readonly unknown[];
      readonly liveContextScopes?: readonly { readonly name: string; readonly minRole?: string; readonly ownerExclusive?: boolean }[];
    } | undefined;
    const fakeRuntime = {
      setSetting: (key: string, value: string) => {
        settings.set(key, value);
      },
      registerModel: () => undefined,
      actions: [],
    } as unknown as AgentRuntimeLike;

    registerAlphaHybridConfig(fakeRuntime, {
      hostApi: {
        configurePlannerProfile: (_rt, profile) => {
          capturedProfile = profile;
        },
      },
    });
    expect(settings.size).toBe(0);
    expect(capturedProfile?.coreTools).toEqual(ALPHA_LAYER0_DOMAIN_TOOLS);
    expect(capturedProfile?.directDeviceOps).toEqual(ALPHA_DIRECT_DEVICE_OPS);
    expect(capturedProfile?.appGuideSections).toHaveLength(23);
    expect("deferredProviders" in (capturedProfile ?? {})).toBe(false);

    const gated = createAlphaAppsPlugin({ timeZone: "America/Los_Angeles", enableMemoryGraph: false });
    expect((gated.plugin.actions ?? []).some((action) => action.name === "MEMORY_GRAPH" || action.name === "SAFARI_COPILOT")).toBe(false);
    expect((gated.plugin.providers ?? []).some((provider) => provider.name === "MEMORY_GRAPH_CONTEXT")).toBe(false);
    expect((gated.plugin.routes ?? []).some((route) => route.path.startsWith("/api/alpha/memory") || route.path.startsWith("/api/alpha/safari"))).toBe(false);

    let initProfile: typeof capturedProfile;
    const { plugin } = createAlphaAppsPlugin({
      timeZone: "America/Los_Angeles",
      configurePlannerProfile: (_rt, profile) => {
        initProfile = profile;
      },
    });
    await plugin.init?.({}, fakeRuntime);
    expect(initProfile?.liveContextScopes).toHaveLength(4);
    for (const scope of initProfile?.liveContextScopes ?? []) {
      expect(scope.minRole).toBe("OWNER");
      expect(scope.ownerExclusive).toBe(true);
    }
  });

  it("adds the macOS Layer-0 tools when their actions are registered after Alpha's init", async () => {
    const actions: { name: string }[] = [{ name: "CLOCK_ALARM" }];
    let started: () => void = () => undefined;
    const initPromise = new Promise<void>((resolve) => {
      started = resolve;
    });
    const runtime = { setSetting: () => undefined, registerModel: () => undefined, actions, initPromise } as unknown as AgentRuntimeLike;
    let coreTools: readonly string[] | undefined;
    const { plugin } = createAlphaAppsPlugin({
      timeZone: "America/Los_Angeles",
      configurePlannerProfile: (_rt, profile) => {
        if (profile.coreTools !== undefined) coreTools = profile.coreTools;
      },
    });
    await plugin.init?.({}, runtime);
    expect(coreTools).toEqual([...ALPHA_LAYER0_DOMAIN_TOOLS]);

    actions.push({ name: "COMPUTER_USE" }, { name: "SHELL" });
    started();
    await initPromise;
    expect(coreTools).toEqual(selectAlphaCoreTools(runtime));
    expect(coreTools).toContain("COMPUTER_USE");
    expect(coreTools).toContain("READ");
  });

  it("marks NOTES_CREATE terminal on success without marking NOTES_DELETE askFirst blocks terminal", async () => {
    const noteActions: AgentAction[] = [
      {
        name: "NOTES_CREATE",
        description: "create",
        validate: () => Promise.resolve(true),
        handler: () => Promise.resolve({ success: true, text: 'Created note "groceries".' }),
      },
      {
        name: "NOTES_DELETE",
        description: "delete",
        validate: () => Promise.resolve(true),
        handler: () => Promise.resolve({ success: true, text: "Deleted." }),
      },
    ];
    const notesModule = withNotesAskFirst({
      plugin: {
        name: "notes",
        description: "notes",
        actions: noteActions,
      },
    });
    const stubRuntime = {} as unknown as AgentRuntimeLike;
    const ownerMsg = { id: "m1", roomId: "r1", content: { text: "delete it", metadata: { askBeforeActing: true } } } as unknown as Parameters<AgentAction["handler"]>[1];
    const createAct = notesModule.plugin.actions?.find((entry) => entry.name === "NOTES_CREATE");
    const deleteAct = notesModule.plugin.actions?.find((entry) => entry.name === "NOTES_DELETE");
    if (createAct === undefined || deleteAct === undefined) throw new Error("Missing notes actions");
    const created = await createAct.handler(stubRuntime, ownerMsg, undefined, { parameters: { content: "groceries" } });
    expect(created?.success).toBe(true);
    expect(created?.turnComplete).toBe(true);
    const blockedDelete = await deleteAct.handler(stubRuntime, ownerMsg, undefined, { parameters: { content: "groceries" } });
    expect(blockedDelete?.success).toBe(false);
    expect(blockedDelete?.turnComplete).toBeUndefined();
  });

  it("marks safe terminal Clock and Reminders mutations with turnComplete while preserving reads and askFirst gates", async () => {
    const { plugin } = createAlphaAppsPlugin({ timeZone: "America/Los_Angeles" });
    const stubRuntime = { getService: () => null } as unknown as AgentRuntimeLike;
    const ownerMsg = { content: { text: "do it", metadata: { askBeforeActing: true } } } as unknown as Parameters<AgentAction["handler"]>[1];

    const stopwatch = requireAction(plugin.actions, "CLOCK_STOPWATCH");
    expect(stopwatch.description).toContain("stops and resets to zero in one call");
    const started = await stopwatch.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "start" } });
    expect(started?.success).toBe(true);
    expect(started?.turnComplete).toBe(true);

    const status = await stopwatch.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "status" } });
    expect(status?.success).toBe(true);
    expect(status?.turnComplete).toBeUndefined();

    const timer = requireAction(plugin.actions, "CLOCK_TIMER");
    const alarmAction = requireAction(plugin.actions, "CLOCK_ALARM");
    for (const terminal of [stopwatch, timer, alarmAction]) expect(terminal.description).not.toContain("VIEWS");
    const timerStarted = await timer.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "start", durationSeconds: 300 } });
    expect(timerStarted?.success).toBe(true);
    expect(timerStarted?.turnComplete).toBe(true);

    const timerList = await timer.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "list" } });
    expect(timerList?.success).toBe(true);
    expect(timerList?.turnComplete).toBeUndefined();

    const timerBlocked = await timer.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "cancel_all" } });
    expect(timerBlocked?.turnComplete).toBeUndefined();

    const alarm = requireAction(plugin.actions, "CLOCK_ALARM");
    const alarmSet = await alarm.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "set", hour: 7, minute: 0 } });
    expect(alarmSet?.success).toBe(true);
    expect(alarmSet?.turnComplete).toBe(true);

    const alarmList = await alarm.handler(stubRuntime, ownerMsg, undefined, { parameters: { action: "list" } });
    expect(alarmList?.success).toBe(true);
    expect(alarmList?.turnComplete).toBeUndefined();

    const reminders = requireAction(plugin.actions, "REMINDERS_MANAGE");
    const remCreated = await reminders.handler(stubRuntime, ownerMsg, undefined, { parameters: { op: "create", title: "Buy milk" } });
    expect(remCreated?.success).toBe(true);
    expect(remCreated?.turnComplete).toBe(true);

    const remList = await reminders.handler(stubRuntime, ownerMsg, undefined, { parameters: { op: "list" } });
    expect(remList?.success).toBe(true);
    expect(remList?.turnComplete).toBeUndefined();
  });

  it("preserves local-llm compactor exports and exposes compact read-only screen prompt constants", () => {
    expect(MAX_LOCAL_PROMPT_CHARS).toBe(2400);
    expect(LOCAL_PROMPT_HEAD_CHARS).toBe(600);
    expect(DEFAULT_LOCAL_MAX_TOKENS).toBe(192);
    expect(MAX_LOCAL_TOOLS_CHARS).toBe(1600);
    expect(compactLocalPromptText("hello", 100)).toBe("hello");
    const compacted = compactLocalUdsMessages([{ role: "user", content: "x".repeat(3000) }], 500);
    expect(String(compacted[0]?.content).length).toBeLessThanOrEqual(500);
    expect(SCREEN_READ_SYSTEM_PROMPT.length).toBeLessThan(200);
    expect(SCREEN_READ_SYSTEM_PROMPT).toContain("[answer]");
    expect(SCREEN_READ_MAX_TOKENS).toBe(256);
  });
});
