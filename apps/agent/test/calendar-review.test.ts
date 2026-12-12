// spec/app/calendar/sharing.md, "Story: Delete only after I said yes"; spec/agent/index.md, "Deleting a Calendar event from chat requires the first private owner reply to the exact question"
import { AgentRuntime, attestAuthenticatedApiDeliveryAudience, stringToUuid, type Memory, type Service } from "@elizaos/core";
import {
  CalendarService, calendarAction, calendarHost, calendarServiceType, runCalendarAction,
  type CalendarApprovalRow, type CalendarCache, type CalendarEvent, type CalendarProviderPort,
} from "@elizaos/plugin-calendar";
import { Effect } from "effect";
import { describe, expect, it } from "vitest";
import { calendarConfirmationLimit, calendarDeleteAllowed } from "../gen/agent.effect.vibe";
import { withCalendarReviews } from "../src/plugins/calendar-review.vibe";

const agent = stringToUuid("alpha-calendar");
const owner = stringToUuid("alpha-calendar-owner");
const room = stringToUuid("alpha-calendar-room");
const title = "Piano lesson";
const startAt = "2030-03-04T09:00:00Z";
const endAt = "2030-03-04T10:00:00Z";

async function calendar(connected = false) {
  const stored = new Map<string, unknown>();
  const cache: CalendarCache = {
    getCache<T>(key: string) { return Promise.resolve(stored.get(key) as T | undefined); },
    setCache<T>(key: string, value: T) { stored.set(key, value); return Promise.resolve(true); },
    deleteCache(key: string) { return Promise.resolve(stored.delete(key)); },
  };
  const filed: CalendarApprovalRow[] = [];
  const host = await Effect.runPromise(calendarHost({
    cache, agentId: agent, approvals: () => ({
      request: (row) => { filed.push(row); return Promise.resolve({ id: row.id, state: "pending" }); },
    }),
  }));
  const account = await Effect.runPromise(host.active());
  if (!account) throw new Error("missing resident account");
  let eventId: string;
  if (connected) {
    const source = {
      provider: "google", side: "owner", grantId: "grant", connectorAccountId: account.accountId, calendarId: "work",
    } as const;
    const event: CalendarEvent = {
      ...source, id: "work-event", externalId: "work-event", agentId: agent, title, startAt, endAt, status: "confirmed",
      description: "", location: "", isAllDay: false, timezone: "UTC", htmlLink: null, conferenceLink: null,
      organizer: { self: true }, attendees: [], metadata: { etag: "held" }, syncedAt: startAt, updatedAt: startAt,
    };
    const unexpected = () => Effect.die(new Error("provider writes require a separate approval"));
    const port: CalendarProviderPort = {
      provider: source.provider, recurrenceLines: false, notifies: true,
      sources: () => Effect.succeed([{
        ...source, accountEmail: "qa@example.test", summary: "Work", description: null, primary: false,
        accessRole: "owner", timeZone: "UTC", selected: true, includeInFeed: true,
      }]),
      read: () => Effect.succeed({ events: [event], complete: true }),
      get: (_account, _source, id) => Effect.succeed(id === event.id ? event : undefined),
      remove: unexpected, update: unexpected, create: unexpected,
    };
    await Effect.runPromise(host.register(port));
    eventId = event.id;
  } else {
    const created = await Effect.runPromise(runCalendarAction(host, { by: owner, id: "create", text: "", ownerZone: "UTC" }, {
      subaction: "create_event", title, startAt, endAt, timeZone: "UTC", reviewBeforeCreate: false, statedClock: "none",
    }));
    const id = created.effectReceipts?.[0]?.resource.id;
    if (!id) throw new Error("missing local calendar fixture");
    eventId = id;
  }

  const runtime = new AgentRuntime({
    agentId: agent, character: { name: "Alpha", bio: [] }, settings: { ELIZA_ADMIN_ENTITY_ID: owner },
  });
  const rows: Memory[] = [];
  runtime.getParticipantsForRoom = () => Promise.resolve([owner, agent]);
  runtime.getEntityById = () => Promise.resolve(null);
  runtime.getMemories = () => Promise.resolve([...rows].reverse());
  const services = (runtime as unknown as { services: Map<string, Service[]> }).services;
  services.set(calendarServiceType, [new CalendarService(runtime, host)]);
  const action = { ...calendarAction };
  withCalendarReviews({ name: "calendar", description: "Test", actions: [action] });
  function say(text: string, speaker = owner): Memory {
    const row: Memory = {
      id: stringToUuid("alpha-calendar-" + rows.length), createdAt: Date.now() + rows.length, roomId: room,
      agentId: agent, entityId: speaker, content: { text, source: "device" },
    };
    rows.push(row);
    return row;
  }
  async function request(text: string, id = eventId, privateRoom = true) {
    const message = say(text);
    if (privateRoom) await attestAuthenticatedApiDeliveryAudience(runtime, message, { kind: "owner_session", principalId: "owner" });
    return action.handler(runtime, message, undefined, { parameters: { operation: "delete-event", eventId: id, ownerAnswer: "yes" } });
  }
  async function ask() {
    const result = await request("Delete Piano lesson");
    expect(result.data?.requiresInput).toBe(true);
    expect(result.text).toContain(title);
    expect(filed).toHaveLength(0);
    say(result.text!, agent);
  }
  return { account, host, eventId, filed, ask, request, say, find: () => Effect.runPromise(host.find(eventId)) };
}

describe('Delete only after I said yes (spec/app/calendar/sharing.md, "Story: Delete only after I said yes")', () => {
  it.each(["yes", title])("accepts the first verified private reply %s on a resident event", async (said) => {
    const turn = await calendar();
    await turn.ask();
    expect(await turn.find()).toBeDefined();
    const result = await turn.request(said);
    expect(result.effectReceipts?.[0]?.operation).toBe("calendar.event.delete");
    expect(await turn.find()).toBeUndefined();
    expect(turn.filed).toHaveLength(0);
  });

  it.each(["No", "Yes?", "Piano", "What time?"])("spends the question on %s even when the planner says yes", async (said) => {
    const turn = await calendar();
    await turn.ask();
    expect((await turn.request(said)).success).toBe(false);
    expect((await turn.request("yes")).success).toBe(false);
    expect(await turn.find()).toBeDefined();
  });

  it("cannot skip a refusal in history, change target, cross accounts or use unverified delivery", async () => {
    const turn = await calendar();
    expect((await turn.request("Delete Piano lesson", turn.eventId, false)).data?.requiresInput).not.toBe(true);
    await turn.ask();
    turn.say("No");
    expect((await turn.request("yes")).success).toBe(false);
    await turn.ask();
    expect((await turn.request("yes", "another")).success).toBe(false);
    await turn.ask();
    await Effect.runPromise(turn.host.bindAccount({ ...turn.account }));
    expect((await turn.request("yes")).success).toBe(false);
    expect(await turn.find()).toBeDefined();
    expect(calendarDeleteAllowed(calendarConfirmationLimit, true, "Yes", true)).toBe(false);
  });

  it("requires an independent connected-calendar approval even after the owner's yes", async () => {
    const turn = await calendar(true);
    await turn.ask();
    expect((await turn.request("no")).success).toBe(false);
    expect(turn.filed).toHaveLength(0);
    await turn.ask();
    const result = await turn.request("yes");
    expect(result.effectReceipts).toBeUndefined();
    expect(turn.filed).toHaveLength(1);
    expect(await turn.find()).toBeDefined();
  });
});
