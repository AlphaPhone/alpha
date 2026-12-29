// spec/agent/index.md, "The launch names Home and every Alpha app but Notes and Browser as a view the agent may show, by the id the phone opens it by"
import { capabilitiesHeader } from "@elizaos/agent";
import {
  configurePlannerProfile,
  deviceOwner,
  deviceTurnPort,
  ownerMessageService,
  turnNotes,
  viewHostServiceKey,
} from "@elizaos/agent-host";
import {
  type AgentRuntime,
  ChannelType,
  ModelType,
  stringToUuid,
  type GenerateTextParams,
  type Memory,
  type UUID,
} from "@elizaos/core";
import { Effect } from "effect";
import { describe, expect, it } from "vitest";
import { launchViews } from "../gen/agent.ts";
import {
  ALPHA_DIRECT_DEVICE_OPS,
  ALPHA_LAYER0_DOMAIN_TOOLS,
} from "../src/plugins/app-guide.ts";
import { createAlphaAppsPlugin, wrapViewsNaturalReply } from "../src/plugins/index.ts";
import { HOST_NOTE_SEPARATOR } from "../src/plugins/local-compactor.ts";
import { exactScreenTool, planScreenTurn } from "../src/plugins/screen-premodel.ts";
import type { AgentAction } from "../src/plugins/types.ts";
import { createDeviceRuntime } from "./fakes/device-runtime.ts";

const SETTINGS_VIEW_IDS = [
  "home",
  "assistant",
  "browser",
  "settings",
  "account",
  "billing",
  "ai",
  "google",
  "updates",
  "general",
  "display",
  "sound",
  "notifications",
  "battery",
  "privacy",
  "permissions",
  "chats",
] as const;

const DECLARED_NAMES = launchViews.flatMap((view) => [
  view.id.toLowerCase(),
  view.label.toLowerCase(),
  ...view.aliases.map((alias) => alias.toLowerCase()),
]);

async function beginSettingsTurn(
  port: ReturnType<typeof deviceTurnPort>,
  message: Memory & { readonly id: UUID },
  headers = new Map([[capabilitiesHeader, "screen.control.v1"]]),
) {
  const session = await port.begin({
    headers,
    conversationId: message.roomId,
    requestId: message.id,
    message,
    signal: new AbortController().signal,
  });
  if (!session) throw new Error("Expected a live device turn");
  return session;
}

function createFakeViewsAction(
  preparedViews: Array<{ readonly viewId: string; readonly label: string }>,
  response: { readonly clientId?: string; readonly subview?: string; readonly handoffId?: string } = {},
): AgentAction {
  const action: AgentAction = {
    name: "VIEWS",
    description: "Show one of the owner's views (id, label, or alias).",
    parameters: [
      {
        name: "view",
        description: "View id, label, or alias.",
        required: true,
        schema: { type: "string" },
      },
      {
        name: "note",
        description: "Optional note identifier.",
        required: false,
        schema: { type: "string" },
      },
    ],
    validate: () => Promise.resolve(true),
    handler: (_runtime, _message, _state, options) => {
      const rawView = (options as { parameters?: { view?: unknown } } | undefined)?.parameters?.view;
      const folded = typeof rawView === "string" ? rawView.trim().toLocaleLowerCase("en-US") : "";
      const matched = launchViews.find(
        (view) =>
          view.id.toLowerCase() === folded
          || view.label.toLowerCase() === folded
          || view.aliases.some((alias) => alias.toLowerCase() === folded),
      );
      if (matched === undefined) {
        return Promise.resolve({
          success: false,
          text: `No single view named "${folded}" can be shown now.`,
        });
      }
      preparedViews.push({ viewId: matched.id, label: matched.label });
      return Promise.resolve({
        success: true,
        turnComplete: true,
        userFacingText: `Opening ${matched.label}.`,
        text: `The screen opens ${matched.label} once this reply is shown.`,
        values: {
          mode: "show",
          viewId: matched.id,
          viewPath: matched.path,
          viewType: "gui",
          label: matched.label,
          completedActionDelivered: false,
          completedActionHandoffId: response.handoffId ?? `req-${preparedViews.length}`,
          ...(response.subview === undefined ? {} : { subview: response.subview }),
          navigationPrepared: true,
          navigationBinding: {
            requestId: `req-${preparedViews.length}`,
            clientId: response.clientId ?? "alpha-headless-client",
            viewId: matched.id,
            viewType: "gui",
            installationId: "inst-1",
          },
        },
      });
    },
  };
  turnNotes.set(action, () => "The owner's screen showed Assistant as they sent this message; it is the only view showing now, whatever earlier turns showed.");
  return action;
}

describe("Settings view routing guard (SET02)", () => {
  it("guides and guards VIEWS on Open Sound settings so a misrouted display call is coached to sound end-to-end", async () => {
    const { runtime, agentId, ownerId, roomId, worldId, storedMemories } = createDeviceRuntime("set02-e2e");
    const clientId = "alpha-headless-client";
    const preparedViews: Array<{ readonly viewId: string; readonly label: string }> = [];
    const viewsAction = createFakeViewsAction(preparedViews);
    runtime.registerAction(viewsAction);
    (runtime as unknown as { services: Map<string, unknown[]> }).services.set(viewHostServiceKey.key, [
      { views: { ask: () => undefined }, declaredNames: () => DECLARED_NAMES },
    ]);

    const { plugin } = createAlphaAppsPlugin({ timeZone: "America/Los_Angeles", enableMemoryGraph: false });
    await plugin.init?.({}, runtime);
    configurePlannerProfile(runtime, {
      coreTools: [...ALPHA_LAYER0_DOMAIN_TOOLS],
      directDeviceOps: [...ALPHA_DIRECT_DEVICE_OPS],
    });

    const seenMessagesPerCall: Array<readonly unknown[]> = [];
    const scripted = [
      {
        text: "",
        toolCalls: [{ id: "call-wrong-display", name: "VIEWS", arguments: { cue: "", view: "display" } }],
      },
      {
        text: "",
        toolCalls: [{ id: "call-right-sound", name: "VIEWS", arguments: { cue: "", view: "sound" } }],
      },
      {
        text: "[answer] Sure, opening Sound Settings.",
        toolCalls: [],
      },
    ];

    runtime.registerModel(
      ModelType.TEXT_LARGE,
      (_rt, rawParams) => {
        const params = rawParams as GenerateTextParams;
        seenMessagesPerCall.push(params.messages ?? []);
        const next = scripted.shift();
        if (next === undefined) throw new Error("Unexpected extra model call");
        return Promise.resolve({
          text: next.text,
          toolCalls: next.toolCalls,
          usage: { promptTokens: 10, completionTokens: 10 },
        });
      },
      "test-set02",
    );

    const port = deviceTurnPort(runtime, () => Effect.succeed(deviceOwner(agentId, ownerId)), {
      viewsAllowed: true,
      completesReads: false,
    });
    const messageService = ownerMessageService(
      runtime,
      ["OWNER"],
      () => undefined,
      () => undefined,
      "America/Los_Angeles",
      { user: ownerId, world: worldId },
    );

    const msgId = stringToUuid("set02-open-sound-settings");
    const message: Memory & { readonly id: UUID } = {
      id: msgId,
      entityId: ownerId,
      agentId,
      roomId,
      worldId,
      createdAt: Date.now(),
      content: {
        source: "device",
        text: "Open Sound settings",
        metadata: {
          viewDelivery: "completed-action",
          viewClientId: clientId,
          voiceUi: {
            viewDelivery: "completed-action",
            uiClientId: clientId,
            uiViews: [...SETTINGS_VIEW_IDS],
            uiTimeZone: "America/Los_Angeles",
          },
          observation: {
            view: "assistant",
            revision: 1,
            sensitive: false,
            timeZone: "America/Los_Angeles",
          },
        },
      },
    };
    storedMemories.push(message);

    const session = await beginSettingsTurn(port, message);

    const delivered: Memory[] = [];
    try {
      await session.run(() =>
        messageService.handleMessage(runtime, message, (replyContent) => {
          const stored: Memory = {
            id: stringToUuid(`set02-reply-${delivered.length}`),
            entityId: agentId,
            agentId,
            roomId,
            worldId,
            createdAt: Date.now() + 1,
            content: { ...replyContent, source: "device" },
          };
          storedMemories.push(stored);
          delivered.push(stored);
          return Promise.resolve([stored]);
        }),
      );
    } finally {
      await session.end();
    }

    expect(seenMessagesPerCall).toHaveLength(3);
    const firstTurnText = JSON.stringify(seenMessagesPerCall[0]);
    expect(firstTurnText).toContain("The owner's screen showed Assistant as they sent this message");
    expect(firstTurnText).toContain("Open the requested Settings destination with VIEWS using view=sound.");
    const secondTurnText = JSON.stringify(seenMessagesPerCall[1]);
    expect(secondTurnText).toContain("SETTINGS_VIEW_MISMATCH");
    expect(secondTurnText).toContain("Call VIEWS with view=sound.");
    expect(preparedViews).toEqual([{ viewId: "sound", label: "Sound Settings" }]);
    expect(delivered.map((m) => m.content.text)).toEqual(["Sure, opening Sound Settings."]);
  });

  it("enforces every Settings destination and fails closed on non-navigation prompts and unsafe contexts", async () => {
    const agentId = stringToUuid("set02-unit-agent");
    const ownerId = stringToUuid("set02-unit-owner");
    const roomId = stringToUuid("set02-unit-room");
    const clientId = "phone-client";
    const preparedViews: Array<{ readonly viewId: string; readonly label: string }> = [];
    const viewsAction = createFakeViewsAction(preparedViews);
    const declared = [...DECLARED_NAMES];
    const runtime = {
      actions: [viewsAction],
      agentId,
      character: { name: "Alpha" },
      adapter: {},
      getService: (key: string) =>
        key === viewHostServiceKey.key
          ? { views: { ask: () => undefined }, declaredNames: () => declared }
          : null,
    } as unknown as AgentRuntime;

    const { plugin } = createAlphaAppsPlugin({ timeZone: "America/Los_Angeles", enableMemoryGraph: false });
    await plugin.init?.({}, runtime);
    await plugin.init?.({}, runtime);

    const port = deviceTurnPort(runtime, () => Effect.succeed(deviceOwner(agentId, ownerId)), {
      viewsAllowed: true,
      completesReads: false,
    });
    const headers = new Map([[capabilitiesHeader, "screen.control.v1"]]);
    const defaultVoiceUi = {
      viewDelivery: "completed-action",
      uiClientId: clientId,
      uiViews: [...SETTINGS_VIEW_IDS],
    };
    const defaultObservation = { view: "assistant", revision: 1, sensitive: false };

    const ask = async (
      text: string,
      calledView: string,
      overrides: {
        readonly metadata?: Record<string, unknown>;
        readonly content?: Record<string, unknown>;
        readonly createdAt?: number;
      } = {},
    ) => {
      preparedViews.length = 0;
      const id = stringToUuid(text + calledView + JSON.stringify(overrides));
      const metadata = {
        viewDelivery: "completed-action",
        viewClientId: clientId,
        voiceUi: defaultVoiceUi,
        observation: defaultObservation,
        ...overrides.metadata,
      };
      const message = {
        id,
        roomId,
        agentId,
        entityId: ownerId,
        ...(overrides.createdAt === undefined ? {} : { createdAt: overrides.createdAt }),
        content: { source: "device", text, metadata, ...overrides.content },
      } as unknown as Memory & { readonly id: UUID };
      const session = await beginSettingsTurn(port, message, headers);
      try {
        return await session.run(async () => ({
          note: turnNotes.get(viewsAction as never)?.(runtime, message),
          result: await viewsAction.handler(runtime, message, undefined, { parameters: { view: calledView } }),
          prepared: [...preparedViews],
        }));
      } finally {
        await session.end();
      }
    };

    for (const [prompt, expectedId, acceptedAlias, wrongView] of [
      ["Open Sound settings", "sound", "Sound Settings", "display"],
      ["Please open my phone's sound settings.", "sound", "do not disturb", "display"],
      ["Go to Android sound settings!", "sound", "sound", "general"],
      ["Open Do Not Disturb", "sound", "sound", "display"],
      ["Show me Do Not Disturb settings", "sound", "sound", "display"],
      ["Open Display settings", "display", "Display Settings", "sound"],
      ["Open Notifications settings", "notifications", "notifications", "display"],
      ["Open notification settings", "notifications", "alerts", "sound"],
      ["Open Battery settings", "battery", "battery saver", "display"],
      ["Open Battery saver settings", "battery", "battery", "sound"],
      ["Open General settings", "general", "General Settings", "display"],
      ["Open Privacy settings", "privacy", "privacy", "permissions"],
      ["Open App permissions", "permissions", "permission settings", "privacy"],
      ["Open permissions settings", "permissions", "permissions", "privacy"],
      ["Open Account settings", "account", "alpha account", "settings"],
      ["Open Billing settings", "billing", "billing", "account"],
      ["Open AI settings", "ai", "ai voice", "settings"],
      ["Open Google settings", "google", "google account", "account"],
      ["Open Settings", "settings", "settings", "display"],
      ["Open Alpha settings", "settings", "Settings", "general"],
    ] as const) {
      const wrong = await ask(prompt, wrongView);
      expect(wrong.note).toContain("The owner's screen showed Assistant as they sent this message");
      expect(wrong.note).toContain(`Open the requested Settings destination with VIEWS using view=${expectedId}.`);
      expect(wrong.note?.split(`view=${expectedId}.`).length).toBe(2);
      expect(wrong.result).toMatchObject({
        success: false,
        transcriptVisibility: "internal",
        data: { code: "SETTINGS_VIEW_MISMATCH", coachingFailure: true, executionStatus: "not_started", retryable: true },
      });
      expect(wrong.prepared).toEqual([]);

      const right = await ask(prompt, acceptedAlias);
      expect(right.result).toMatchObject({ success: true });
      expect(right.prepared).toHaveLength(1);
      expect(right.prepared[0]?.viewId).toBe(expectedId);
    }

    const fromBrowser = await ask("Open Sound settings", "display", {
      metadata: {
        observation: { view: "browser", revision: 2, sensitive: false },
        browserPage: {
          tabId: "t1",
          revision: "r1",
          url: "https://example.org",
          title: "Example",
          text: "Hello",
          truncated: false,
          capturedAt: 1,
        },
      },
    });
    expect(fromBrowser.note).toContain("view=sound.");
    expect(fromBrowser.result).toMatchObject({
      success: false,
      data: { code: "SETTINGS_VIEW_MISMATCH", coachingFailure: true },
    });

    for (const androidSystemSettings of [
      "Open Android settings",
      "Open Android's settings",
      "Open system settings",
      "Take me to system settings",
    ]) {
      const outcome = await ask(androidSystemSettings, "general");
      expect(outcome.note).not.toContain("Open the requested Settings destination");
      expect(outcome.result).toMatchObject({ success: true });
      expect(outcome.prepared).toEqual([{ viewId: "general", label: "General Settings" }]);
    }

    for (const nonNavigation of [
      "Tap Sound settings",
      "Press Sound settings",
      "Click Sound settings",
      "How do I open Sound settings?",
      "Can you open Sound settings?",
      "What is in Sound settings?",
      "Open Sound settings and mute ringtone",
      "Open Browser settings",
      "Open Chrome settings",
      "Open Gmail settings",
      "Open Alpha updates",
      "Check for updates",
      "Check for Android updates",
      "Turn on Do Not Disturb",
      "Show Do Not Disturb",
      "Show battery",
      "Show notifications",
      "Open Google",
    ]) {
      const outcome = await ask(nonNavigation, "display");
      expect(outcome.note).not.toContain("Open the requested Settings destination");
      expect(outcome.result).toMatchObject({ success: true });
    }

    for (const unsafe of [
      { metadata: { observation: { view: "assistant", revision: 1, sensitive: true } } },
      { metadata: { observation: { sensitive: true } } },
      { metadata: { viewClientId: "other-client" } },
      { metadata: { voiceUi: { ...defaultVoiceUi, uiViews: ["home", "display"] } } },
      { metadata: { pendingReviews: [{}] } },
      { metadata: { quote: "Earlier" } },
      { metadata: { replyToMessageId: "msg-0" } },
      {
        metadata: {
          observation: {
            view: "notes",
            revision: 1,
            sensitive: false,
            selectedObject: { kind: "saved-note", id: "note-1" },
          },
          useSelectedVoiceNoteTranscript: true,
        },
      },
      { content: { inReplyTo: stringToUuid("parent-msg") } },
      { content: { attachments: [{ id: "a1", url: "file:///tmp/x" }] } },
      { content: { channelType: ChannelType.GROUP } },
      { createdAt: 1 },
    ]) {
      const outcome = await ask("Open Sound settings", "display", unsafe);
      expect(outcome.note).not.toContain("Open the requested Settings destination");
      expect(outcome.result).toMatchObject({ success: true });
    }
  });

  it("resolves Open Sound settings to canonical view id sound in local and hosted pre-model routing", async () => {
    const agentId = stringToUuid("set02-premodel-agent");
    const ownerId = stringToUuid("set02-premodel-owner");
    const roomId = stringToUuid("set02-premodel-room");
    const clientId = "alpha-headless-client";
    const msgId = stringToUuid("set02-premodel-msg");

    const message: Memory & { readonly id: UUID } = {
      id: msgId,
      entityId: ownerId,
      agentId,
      roomId,
      createdAt: Date.now(),
      content: {
        source: "device",
        text: "Open Sound settings",
        metadata: {
          viewDelivery: "completed-action",
          viewClientId: clientId,
          voiceUi: {
            viewDelivery: "completed-action",
            uiClientId: clientId,
            uiViews: ["home", "settings", "display", "sound"],
          },
          observation: {
            view: "home",
            revision: 3,
            sensitive: false,
          },
        },
      },
    };

    const viewsAction = createFakeViewsAction([]);
    const runtime = {
      actions: [viewsAction],
      agentId,
      character: { name: "Alpha" },
      adapter: {},
      getMemoryById: (id: UUID) => Promise.resolve(id === msgId ? message : null),
      getService: (key: string) =>
        key === viewHostServiceKey.key
          ? { views: { ask: () => undefined }, declaredNames: () => DECLARED_NAMES }
          : null,
    } as unknown as AgentRuntime;

    wrapViewsNaturalReply(runtime);
    configurePlannerProfile(runtime, { coreTools: ["VIEWS"] });
    const port = deviceTurnPort(runtime, () => Effect.succeed(deviceOwner(agentId, ownerId)), {
      viewsAllowed: true,
      completesReads: false,
    });
    const viewsTool = {
      name: "VIEWS",
      parameters: {
        type: "object",
        required: ["cue", "view"],
        properties: { cue: { type: "string" }, view: { type: "string" }, note: { type: "string" } },
      },
    };

    const session = await beginSettingsTurn(port, message);

    const { runWithTrajectoryContext } = await import("@elizaos/core");
    try {
      await session.run(async () => {
        await runWithTrajectoryContext({ messageId: msgId, roomId }, async () => {
          const localResult = await exactScreenTool(
            {
              toolChoice: "auto",
              messages: [{ role: "user", content: `Open Sound settings${HOST_NOTE_SEPARATOR}Host note` }],
            },
            [{ type: "function", function: viewsTool }],
            runtime,
            new WeakMap(),
          );
          expect(localResult).toMatchObject({
            text: "",
            finishReason: "tool_calls",
            toolCalls: [{ name: "VIEWS", arguments: { cue: "", view: "sound" } }],
          });
          const open = () => viewsAction.handler(runtime, message, undefined, { parameters: { view: "sound" } });
          expect(await open()).toMatchObject({
            success: true, turnComplete: true, userFacingText: "Opening Sound Settings.",
            values: { navigationBinding: { clientId, viewId: "sound" }, completedActionDelivered: false },
          });
          expect((await open()).turnComplete).toBeUndefined();
        });
      });
    } finally {
      await session.end();
    }

    const runLoopbackScreen = async (
      seed: string,
      prompt: string,
      metadataOverrides: Record<string, unknown>,
      storedScreenOverride?: Record<string, unknown>,
      dispatch?: {
        readonly view: string;
        readonly prepared?: Parameters<typeof createFakeViewsAction>[1];
        readonly previous?: boolean;
      },
    ) => {
      const turnId = stringToUuid(`set02-premodel-${seed}`);
      const baseMeta = {
        ...(message.content.metadata as Record<string, unknown>),
        voiceUi: {
          viewDelivery: "completed-action",
          uiClientId: clientId,
          uiViews: ["home", "clock", "settings", "display", "sound", "battery", "permissions", "updates"],
        },
        screen: { view: "home", revision: 3, truncated: false, text: "Home", controls: [] },
        ...metadataOverrides,
      };
      const turnMsg: Memory & { readonly id: UUID } = {
        ...message,
        id: turnId,
        content: { ...message.content, text: prompt, metadata: baseMeta },
      };
      const storedMsg = (storedScreenOverride === undefined
        ? turnMsg
        : {
            ...turnMsg,
            content: {
              ...turnMsg.content,
              metadata: { ...baseMeta, screen: storedScreenOverride },
            },
          }) as Memory & { readonly id: UUID };
      const show = createFakeViewsAction([], dispatch?.prepared);
      const rt = {
        ...runtime,
        actions: [show],
        getMemoryById: (id: UUID) => Promise.resolve(id === turnId ? storedMsg : null),
      } as unknown as AgentRuntime;
      wrapViewsNaturalReply(rt);
      configurePlannerProfile(rt, { coreTools: ["VIEWS"] });
      const rtPort = deviceTurnPort(rt, () => Effect.succeed(deviceOwner(agentId, ownerId)), {
        viewsAllowed: true,
        completesReads: false,
      });
      const rtSession = await beginSettingsTurn(rtPort, turnMsg);
      const params: Record<string, unknown> = {
        toolChoice: "auto",
        tools: [viewsTool],
        messages: [{ role: "user", content: `${prompt}${HOST_NOTE_SEPARATOR}Host note` }],
      };
      try {
        const reply = await rtSession.run(async () => runWithTrajectoryContext({ messageId: turnId, roomId }, async () => {
          await planScreenTurn(rt, params, roomId);
          if (!dispatch) return undefined;
          const first = await show.handler(rt, turnMsg, undefined, {
            parameters: { view: dispatch.view },
            actionContext: { previousResults: dispatch.previous ? [{ success: true }] : [] },
          });
          const retry = await show.handler(rt, turnMsg, undefined, { parameters: { view: "clock" } });
          expect(retry.turnComplete).toBeUndefined();
          return first;
        }));
        return { ...params, reply };
      } finally {
        await rtSession.end();
      }
    };

    expect(await runLoopbackScreen("happy", "Open Sound settings", {})).toMatchObject({
      toolChoice: "required",
      tools: [{ name: "VIEWS", parameters: { properties: { view: { enum: ["sound"] } } } }],
    });
    expect(await runLoopbackScreen("clock", "Open Clock", {}, undefined, { view: "clock" })).toMatchObject({
      toolChoice: "required",
      reply: {
        success: true, turnComplete: true, userFacingText: "Opening Clock.",
        values: { navigationBinding: { clientId, viewId: "clock" }, completedActionDelivered: false },
      },
    });
    for (const [seed, dispatch] of [
      ["wrong-client", { view: "clock", prepared: { clientId: "other-client" } }],
      ["wrong-request", { view: "clock", prepared: { handoffId: "another-request" } }],
      ["wrong-view", { view: "display" }],
      ["subview", { view: "clock", prepared: { subview: "nested" } }],
      ["prior-step", { view: "clock", previous: true }],
      ["failed", { view: "missing" }],
    ] as const) {
      const result = await runLoopbackScreen(seed, "Open Clock", {}, undefined, dispatch);
      expect(result).toMatchObject({ toolChoice: "required", reply: { success: seed !== "failed" } });
      expect(result.reply).not.toHaveProperty("turnComplete");
    }
    const update = await runLoopbackScreen("check", "Check for updates", {}, undefined, { view: "updates" });
    expect(update).toMatchObject({ toolChoice: "required", reply: { success: true } });
    expect(update.reply).not.toHaveProperty("turnComplete");

    for (const [seed, prompt, overrides, storedScreen] of [
      ["pending-reviews", "Open Sound settings", { pendingReviews: [{}] }, undefined],
      ["quote", "Open Sound settings", { quote: "Earlier" }, undefined],
      ["reply-to", "Open Sound settings", { replyToMessageId: "msg-0" }, undefined],
      ["client-mismatch", "Open Sound settings", { viewClientId: "other-client" }, undefined],
      [
        "truncated",
        "Open Sound settings",
        { screen: { view: "home", revision: 3, truncated: true, text: "Home", controls: [] } },
        undefined,
      ],
      [
        "stale-revision",
        "Open Sound settings",
        { screen: { view: "home", revision: 3, truncated: false, text: "Home", controls: [] } },
        { view: "home", revision: 2, truncated: false, text: "Home", controls: [] },
      ],
      [
        "voice-note-transcript",
        "Open Sound settings",
        {
          observation: {
            view: "notes",
            revision: 3,
            sensitive: false,
            selectedObject: { kind: "saved-note", id: "note-1" },
          },
          screen: { view: "notes", revision: 3, truncated: false, text: "Notes", controls: [] },
          useSelectedVoiceNoteTranscript: true,
        },
        undefined,
      ],
      [
        "control-collision-sound-settings",
        "Open Sound settings",
        {
          observation: { view: "settings", revision: 3, sensitive: false },
          screen: {
            view: "settings",
            revision: 3,
            truncated: false,
            text: "Sound",
            controls: [{ role: "button", label: "Sound settings" }],
          },
        },
        undefined,
      ],
      [
        "control-collision-battery-saver",
        "Open Battery settings",
        {
          observation: { view: "settings", revision: 3, sensitive: false },
          screen: {
            view: "settings",
            revision: 3,
            truncated: false,
            text: "Battery",
            controls: [{ role: "button", label: "Battery saver" }],
          },
        },
        undefined,
      ],
      [
        "control-collision-app-permissions",
        "Open permissions settings",
        {
          observation: { view: "settings", revision: 3, sensitive: false },
          screen: {
            view: "settings",
            revision: 3,
            truncated: false,
            text: "Privacy",
            controls: [{ role: "button", label: "App permissions" }],
          },
        },
        undefined,
      ],
    ] as const) {
      expect(await runLoopbackScreen(seed, prompt, overrides, storedScreen)).toMatchObject({
        toolChoice: "auto",
      });
    }
  });
});
