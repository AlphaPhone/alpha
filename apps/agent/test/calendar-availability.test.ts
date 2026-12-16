// spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
import * as AgentHost from "@elizaos/agent-host";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { createAlphaAppsPlugin } from "../src/plugins/index.ts";
import type { AgentAction, AgentRuntimeLike } from "../src/plugins/types.ts";

const activeTurn = vi.hoisted(() => ({
  current: undefined as { readonly capabilities: readonly string[] } | undefined,
}));

vi.mock("@elizaos/agent-host", async (importOriginal) => {
  const actual = await importOriginal<typeof AgentHost>();
  return { ...actual, deviceTurnFor: () => activeTurn.current };
});

type ActionMessage = Parameters<AgentAction["handler"]>[1];

function availabilityMessage(metadata?: Record<string, unknown>): ActionMessage {
  return {
    id: "m-cal-avail-1",
    roomId: "r-cal-avail-1",
    content: {
      text: "Am I free tomorrow between 2pm and 4pm?",
      source: "device",
      ...(metadata === undefined ? {} : { metadata }),
    },
  } as unknown as ActionMessage;
}

function recordingAction(
  name: string,
  recorded: unknown[],
  extra: Partial<AgentAction> = {},
): AgentAction {
  return {
    name,
    description: `${name} test stub`,
    validate: () => Promise.resolve(true),
    handler: (_rt, _msg, _state, options) => {
      recorded.push(options);
      return Promise.resolve({ success: true, text: `${name}:ok` });
    },
    ...extra,
  };
}

describe("calendar availability unverified surface guard", () => {
  const windowOp = {
    type: "calendar_availability",
    start: "2026-12-16T22:00:00.000Z",
    end: "2026-12-17T00:00:00.000Z",
    timeZone: "America/Los_Angeles",
  };
  const phoneCaps = { capabilities: ["calendar.availability-read.v1", "calendar.day-read.v1"] } as const;
  const unverifiedHome = availabilityMessage({
    observation: { view: "home", revision: 1, sensitive: false },
    calendarAvailabilityUnverified: true,
  });

  beforeEach(() => {
    activeTurn.current = undefined;
  });

  async function initPluginRuntime() {
    const proposeCalls: unknown[] = [];
    const calendarCalls: unknown[] = [];
    const promotedCalls: unknown[] = [];
    const proposeAction = recordingAction("PROPOSE_DEVICE_ACTION", proposeCalls);
    const calendarAction = recordingAction("CALENDAR", calendarCalls, {
      parameters: [{
        name: "subaction",
        description: "Calendar subaction",
        schema: { type: "string", enum: ["search_events", "check_availability", "delete_event"] },
      }],
    });
    const promotedAvailability = recordingAction("CALENDAR_CHECK_AVAILABILITY", promotedCalls);
    const runtime = {
      actions: [proposeAction, calendarAction, promotedAvailability],
    } as unknown as AgentRuntimeLike;
    const { plugin } = createAlphaAppsPlugin({ enableMemoryGraph: false });
    await plugin.init?.({}, runtime);
    return { runtime, proposeAction, calendarAction, promotedAvailability, proposeCalls, calendarCalls, promotedCalls };
  }

  it("refuses calendar_availability proposals and cloud check_availability fallback when surface is unverified", async () => {
    const { runtime, proposeAction, calendarAction, promotedAvailability, proposeCalls, calendarCalls, promotedCalls } =
      await initPluginRuntime();
    activeTurn.current = phoneCaps;

    const results = [
      await proposeAction.handler(runtime, unverifiedHome, undefined, { parameters: { operation: windowOp } }),
      await proposeAction.handler(runtime, unverifiedHome, undefined, { parameters: { operation: JSON.stringify(windowOp) } }),
      await calendarAction.handler(runtime, unverifiedHome, undefined, {
        parameters: { subaction: "check_availability", timeMin: windowOp.start, timeMax: windowOp.end },
      }),
      await promotedAvailability.handler(runtime, unverifiedHome, undefined, {
        parameters: { timeMin: windowOp.start, timeMax: windowOp.end },
      }),
    ];

    expect(proposeCalls).toEqual([]);
    expect(calendarCalls).toEqual([]);
    expect(promotedCalls).toEqual([]);
    for (const res of results) {
      expect(res?.success).toBe(false);
      expect(res?.verifiedUserFacing).toBe(true);
      expect(res?.userFacingText).toContain("Open Calendar");
      expect(res?.data?.code).toBe("CALENDAR_AVAILABILITY_SURFACE_UNVERIFIED");
      expect(res?.data?.proposalCreated).toBe(false);
    }

    const note = AgentHost.turnNotes.get(proposeAction)?.(runtime, unverifiedHome);
    expect(note).toContain("calendar_availability");
    expect(note).toContain("open Calendar");
  });

  it("passes through calendar_availability when surface is verified and leaves non-availability ops untouched", async () => {
    const { runtime, proposeAction, calendarAction, proposeCalls, calendarCalls } = await initPluginRuntime();
    activeTurn.current = phoneCaps;
    const verifiedCalendar = availabilityMessage({
      observation: { view: "calendar", revision: 1, sensitive: false },
    });
    const dayReadOp = { type: "calendar_read_day", date: "2026-12-16", days: 1 };

    const okAvail = await proposeAction.handler(runtime, verifiedCalendar, undefined, {
      parameters: { operation: windowOp },
    });
    const okDayRead = await proposeAction.handler(runtime, unverifiedHome, undefined, {
      parameters: { operation: dayReadOp },
    });
    const okSearch = await calendarAction.handler(runtime, unverifiedHome, undefined, {
      parameters: { subaction: "search_events", date: "2026-12-16" },
    });

    expect(okAvail?.success).toBe(true);
    expect(okDayRead?.success).toBe(true);
    expect(okSearch?.success).toBe(true);
    expect(proposeCalls).toHaveLength(2);
    expect(calendarCalls).toHaveLength(1);
    expect(AgentHost.turnNotes.get(proposeAction)?.(runtime, verifiedCalendar)).toBeUndefined();
  });
});
