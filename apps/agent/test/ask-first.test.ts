// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import {
  type AgentPlugin,
  configurePlannerProfile,
  ownerMessageService,
  turnNotes,
} from "@elizaos/agent-host";
import {
  ModelType,
  type GenerateTextParams,
  type Memory,
  type Service,
  stringToUuid,
} from "@elizaos/core";
import { notesModuleWith } from "@elizaos/plugin-notes";
import { type NoteFormat, noteFolderId } from "@elizaos/plugin-notes-client";
import { Effect } from "effect";
import { describe, expect, it } from "vitest";
import {
  ALPHA_DIRECT_DEVICE_OPS,
  ALPHA_LAYER0_DOMAIN_TOOLS,
  AlphaAppsStore,
  DestructiveActionGate,
  askBeforeActingOf,
  createAlphaAppsPlugin,
  withNotesAskFirst,
  wrapViewsNaturalReply,
} from "../src/plugins/index.ts";
import { type AgentAction, type AgentRuntimeLike, asRecord, readString } from "../src/plugins/types.ts";
import { createDeviceRuntime } from "./fakes/device-runtime.ts";

type MessageArg = Parameters<AgentAction["handler"]>[1];
type StateArg = NonNullable<Parameters<AgentAction["handler"]>[2]>;

const emptyState = {} as unknown as StateArg;
const emptyRuntime = { getService: () => null } as unknown as AgentRuntimeLike;

function turnMessage(options: {
  readonly id: string;
  readonly roomId?: string;
  readonly text?: string;
  readonly askBeforeActing?: boolean;
  readonly metadata?: Record<string, unknown>;
}): MessageArg {
  const metadata: Record<string, unknown> = {
    ...(options.metadata ?? {}),
    ...(options.askBeforeActing === undefined ? {} : { askBeforeActing: options.askBeforeActing }),
  };
  return {
    id: options.id,
    roomId: options.roomId ?? "room-1",
    content: {
      text: options.text ?? "",
      ...(Object.keys(metadata).length === 0 ? {} : { metadata }),
    },
  } as unknown as MessageArg;
}

function findAction(plugin: ReturnType<typeof createAlphaAppsPlugin>["plugin"], name: string): AgentAction {
  const action = plugin.actions?.find((entry) => entry.name === name);
  if (action === undefined) throw new Error(`Missing action ${name}`);
  return action;
}

describe("Honest Ask before Alpha acts gating for destructive local actions", () => {
  it("reads askBeforeActing strictly from structured turn metadata", () => {
    expect(askBeforeActingOf(turnMessage({ id: "t1" }))).toBe(false);
    expect(askBeforeActingOf(turnMessage({ id: "t2", askBeforeActing: false }))).toBe(false);
    expect(askBeforeActingOf(turnMessage({ id: "t3", askBeforeActing: true }))).toBe(true);
  });

  it("gates CLOCK_ALARM delete, disable_all, and delete_all only when askBeforeActing is true", async () => {
    let nowMs = Date.UTC(2026, 11, 3, 9, 0);
    const store = new AlphaAppsStore({ now: () => nowMs });
    const { plugin } = createAlphaAppsPlugin({ store, timeZone: "UTC", runtime: emptyRuntime });
    const alarmAction = findAction(plugin, "CLOCK_ALARM");

    const a1 = store.createAlarm({ hour: 7, minute: 0, label: "Gym", timeZone: "UTC" });
    const directDelete = await alarmAction.handler(
      emptyRuntime,
      turnMessage({ id: "m0", askBeforeActing: false }),
      emptyState,
      { parameters: { action: "delete", id: a1.id } },
    );
    expect(directDelete?.success).toBe(true);
    expect(store.getClock().alarms).toHaveLength(0);

    const noopAll = await alarmAction.handler(
      emptyRuntime,
      turnMessage({ id: "m1", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "delete_all" } },
    );
    expect(noopAll?.success).toBe(true);
    expect(noopAll?.text).toContain("no alarms");

    const a2 = store.createAlarm({ hour: 8, minute: 30, label: "Standup", timeZone: "UTC" });
    const a3 = store.createAlarm({ hour: 9, minute: 15, label: "Call", timeZone: "UTC" });

    const blockedSingle = await alarmAction.handler(
      emptyRuntime,
      turnMessage({ id: "m2", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "delete", id: a2.id, confirmed: true } },
    );
    expect(blockedSingle?.success).toBe(false);
    expect(blockedSingle?.data).toMatchObject({ op: "delete", approvalRequired: true, awaitingUserInput: true });
    expect(store.getClock().alarms).toHaveLength(2);

    const sameTurnReplay = await alarmAction.handler(
      emptyRuntime,
      turnMessage({ id: "m2", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "delete", id: a2.id, confirmed: true } },
    );
    expect(sameTurnReplay?.success).toBe(false);
    expect(store.getClock().alarms).toHaveLength(2);

    const wrongRoom = await alarmAction.handler(
      emptyRuntime,
      turnMessage({ id: "m3", roomId: "room-2", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "delete", id: a2.id, confirmed: true } },
    );
    expect(wrongRoom?.success).toBe(false);
    expect(store.getClock().alarms).toHaveLength(2);

    const confirmedSingle = await alarmAction.handler(
      emptyRuntime,
      turnMessage({ id: "m4", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "delete", id: a2.id, confirmed: true } },
    );
    expect(confirmedSingle?.success).toBe(true);
    expect(store.getClock().alarms.map((a) => a.id)).toEqual([a3.id]);

    const blockedDisableAll = await alarmAction.handler(
      emptyRuntime,
      turnMessage({ id: "m5", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "disable_all" } },
    );
    expect(blockedDisableAll?.success).toBe(false);
    expect(store.getClock().alarms[0]?.enabled).toBe(true);

    const confirmedDisableAll = await alarmAction.handler(
      emptyRuntime,
      turnMessage({ id: "m6", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "disable_all", confirmed: true } },
    );
    expect(confirmedDisableAll?.success).toBe(true);
    expect(store.getClock().alarms[0]?.enabled).toBe(false);

    const blockedDeleteAll = await alarmAction.handler(
      emptyRuntime,
      turnMessage({ id: "m7", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "delete_all" } },
    );
    expect(blockedDeleteAll?.success).toBe(false);
    nowMs += 6 * 60_000;
    const expiredDeleteAll = await alarmAction.handler(
      emptyRuntime,
      turnMessage({ id: "m8", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "delete_all", confirmed: true } },
    );
    expect(expiredDeleteAll?.success).toBe(false);
    expect(store.getClock().alarms).toHaveLength(1);

    const confirmedDeleteAll = await alarmAction.handler(
      emptyRuntime,
      turnMessage({ id: "m9", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "delete_all", confirmed: true } },
    );
    expect(confirmedDeleteAll?.success).toBe(true);
    expect(store.getClock().alarms).toHaveLength(0);
  });

  it("gates CLOCK_TIMER cancel and cancel_all when askBeforeActing is true", async () => {
    const store = new AlphaAppsStore({ now: () => Date.UTC(2026, 11, 3, 10, 0) });
    const { plugin } = createAlphaAppsPlugin({ store, timeZone: "UTC", runtime: emptyRuntime });
    const timerAction = findAction(plugin, "CLOCK_TIMER");

    const t1 = store.createTimer({ durationMs: 300_000, label: "Tea", startImmediately: true })!;
    const t2 = store.createTimer({ durationMs: 600_000, label: "Pasta", startImmediately: true })!;

    const blockedCancel = await timerAction.handler(
      emptyRuntime,
      turnMessage({ id: "tm1", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "cancel", id: t1.id, confirmed: true } },
    );
    expect(blockedCancel?.success).toBe(false);
    expect(store.getClock().timers).toHaveLength(2);

    const confirmedCancel = await timerAction.handler(
      emptyRuntime,
      turnMessage({ id: "tm2", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "cancel", id: t1.id, confirmed: true } },
    );
    expect(confirmedCancel?.success).toBe(true);
    expect(store.getClock().timers.map((t) => t.id)).toEqual([t2.id]);

    const blockedCancelAll = await timerAction.handler(
      emptyRuntime,
      turnMessage({ id: "tm3", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "cancel_all" } },
    );
    expect(blockedCancelAll?.success).toBe(false);
    expect(store.getClock().timers).toHaveLength(1);

    const confirmedCancelAll = await timerAction.handler(
      emptyRuntime,
      turnMessage({ id: "tm4", askBeforeActing: true }),
      emptyState,
      { parameters: { action: "cancel_all", confirmed: true } },
    );
    expect(confirmedCancelAll?.success).toBe(true);
    expect(store.getClock().timers).toHaveLength(0);
  });

  it("gates REMINDERS_MANAGE delete and delete_list when askBeforeActing is true", async () => {
    const store = new AlphaAppsStore({ now: () => Date.UTC(2026, 11, 3, 11, 0) });
    const { plugin } = createAlphaAppsPlugin({ store, timeZone: "UTC", runtime: emptyRuntime });
    const reminders = findAction(plugin, "REMINDERS_MANAGE");

    const list = store.createList({ name: "Errands" });
    const item = store.createItem({ listId: list.id, title: "Buy milk" });

    const created = await reminders.handler(
      emptyRuntime,
      turnMessage({ id: "r0", askBeforeActing: true }),
      emptyState,
      { parameters: { op: "create", title: "Call mom" } },
    );
    expect(created?.success).toBe(true);

    const blockedDelete = await reminders.handler(
      emptyRuntime,
      turnMessage({ id: "r1", askBeforeActing: true }),
      emptyState,
      { parameters: { op: "delete", id: item.id, confirmed: true } },
    );
    expect(blockedDelete?.success).toBe(false);
    expect(blockedDelete?.data).toMatchObject({ op: "delete", approvalRequired: true, awaitingUserInput: true });
    expect(store.getReminders().items.some((entry) => entry.id === item.id)).toBe(true);

    const confirmedDelete = await reminders.handler(
      emptyRuntime,
      turnMessage({ id: "r2", askBeforeActing: true }),
      emptyState,
      { parameters: { op: "delete", id: item.id, confirmed: true } },
    );
    expect(confirmedDelete?.success).toBe(true);
    expect(store.getReminders().items.some((entry) => entry.id === item.id)).toBe(false);

    const blockedList = await reminders.handler(
      emptyRuntime,
      turnMessage({ id: "r3", askBeforeActing: true }),
      emptyState,
      { parameters: { op: "delete_list", listId: list.id, mode: "cascade" } },
    );
    expect(blockedList?.success).toBe(false);
    expect(store.getReminders().lists.some((entry) => entry.id === list.id)).toBe(true);

    const confirmedList = await reminders.handler(
      emptyRuntime,
      turnMessage({ id: "r4", askBeforeActing: true }),
      emptyState,
      { parameters: { op: "delete_list", listId: list.id, mode: "cascade", confirmed: true } },
    );
    expect(confirmedList?.success).toBe(true);
    expect(store.getReminders().lists.some((entry) => entry.id === list.id)).toBe(false);
  });

  const makeNotesListAction = (notes: ReadonlyArray<{ id: string; title: string }>): AgentAction => ({
    name: "NOTES_LIST",
    description: "List notes",
    validate: () => Promise.resolve(true),
    handler: () => Promise.resolve({ success: true, data: { notes } }),
  });

  const makeNotesDeleteAction = (
    deleted: string[],
    parameters?: AgentAction["parameters"],
  ): AgentAction => ({
    name: "NOTES_DELETE",
    description: "Delete one note",
    ...(parameters === undefined ? {} : { parameters }),
    validate: () => Promise.resolve(true),
    handler: (_runtime, _message, _state, options) => {
      const params = (options as { parameters?: { noteId?: string; content?: string } } | undefined)?.parameters;
      const target = params?.noteId ?? params?.content ?? "";
      deleted.push(target);
      return Promise.resolve({ success: true, text: `Deleted ${target}` });
    },
  });

  it("wraps NOTES_DELETE via withNotesAskFirst without blocking when askBeforeActing is false", async () => {
    const deleted: string[] = [];
    const notesAction = makeNotesDeleteAction(deleted, [
      { name: "noteId", description: "Note id", required: false, schema: { type: "string" } },
      { name: "content", description: "Note title", required: false, schema: { type: "string" } },
    ]);
    const plugin: AgentPlugin = { name: "@elizaos/plugin-notes", description: "Notes", actions: [notesAction] };
    withNotesAskFirst({ name: "@elizaos/plugin-notes", plugin });

    expect(notesAction.parameters?.some((param) => param.name === "confirmed")).toBe(true);

    const offRes = await notesAction.handler(
      emptyRuntime,
      turnMessage({ id: "n0", askBeforeActing: false }),
      emptyState,
      { parameters: { noteId: "note-1" } },
    );
    expect(offRes?.success).toBe(true);
    expect(deleted).toEqual(["note-1"]);

    const onTurn1 = await notesAction.handler(
      emptyRuntime,
      turnMessage({ id: "n1", askBeforeActing: true }),
      emptyState,
      { parameters: { noteId: "note-2", confirmed: true } },
    );
    expect(onTurn1?.success).toBe(false);
    expect(onTurn1?.data).toMatchObject({ op: "delete", approvalRequired: true, awaitingUserInput: true });
    expect(deleted).toEqual(["note-1"]);

    const onTurn2 = await notesAction.handler(
      emptyRuntime,
      turnMessage({ id: "n2", askBeforeActing: true }),
      emptyState,
      { parameters: { noteId: "note-2", confirmed: true } },
    );
    expect(onTurn2?.success).toBe(true);
    expect(deleted).toEqual(["note-1", "note-2"]);

    const onTurn3 = await notesAction.handler(
      emptyRuntime,
      turnMessage({ id: "n3", askBeforeActing: true }),
      emptyState,
      { parameters: { noteId: "note-2", confirmed: true } },
    );
    expect(onTurn3?.success).toBe(false);
    expect(deleted).toEqual(["note-1", "note-2"]);
  });

  it("strips internal note UUIDs and notesRevision from user-facing replies while preserving data", async () => {
    const callbackTexts: string[] = [];
    const noteActions: AgentAction[] = [
      {
        name: "NOTES_CREATE",
        description: "Create a note",
        validate: () => Promise.resolve(true),
        handler: async (_runtime, _message, _state, _options, callback) => {
          const raw = "Created note Alpha 1509 Proof (note-c43b66ba-3a1a-4434-bcb6-23ea69515a10). notesRevision: 3.";
          if (callback !== undefined) await callback({ text: raw });
          return {
            success: true,
            text: raw,
            data: { id: "note-c43b66ba-3a1a-4434-bcb6-23ea69515a10", notesRevision: 3, title: "Alpha 1509 Proof" },
          };
        },
      },
      {
        name: "NOTES_UPDATE",
        description: "Update a note",
        validate: () => Promise.resolve(true),
        handler: () => Promise.resolve({
          success: true,
          text: 'Updated note "Alpha 1509 Proof" (note-c43b66ba-3a1a-4434-bcb6-23ea69515a10). notesRevision: 4.',
        }),
      },
      {
        name: "NOTES_DELETE",
        description: "Delete a note",
        validate: () => Promise.resolve(true),
        handler: () => Promise.resolve({
          success: true,
          text: 'Deleted note "Alpha 1509 Proof" (note-c43b66ba-3a1a-4434-bcb6-23ea69515a10). notesRevision: 5.',
          data: { id: "note-c43b66ba-3a1a-4434-bcb6-23ea69515a10", notesRevision: 5 },
        }),
      },
    ];
    const plugin: AgentPlugin = { name: "@elizaos/plugin-notes", description: "Notes", actions: noteActions };
    withNotesAskFirst({ name: "@elizaos/plugin-notes", plugin });

    const createAct = noteActions[0];
    const updateAct = noteActions[1];
    const deleteAct = noteActions[2];

    const created = await createAct.handler(
      emptyRuntime,
      turnMessage({ id: "nc-1", askBeforeActing: false }),
      emptyState,
      { parameters: { title: "Alpha 1509 Proof", body: "Live verified" } },
      (content) => {
        if (typeof content.text === "string") callbackTexts.push(content.text);
        return Promise.resolve([]);
      },
    );
    expect(created?.success).toBe(true);
    expect(created?.turnComplete).toBe(true);
    expect(created?.text).toBe('Created note "Alpha 1509 Proof".');
    expect(created?.userFacingText).toBe('Created note "Alpha 1509 Proof".');
    expect(created?.data).toMatchObject({
      id: "note-c43b66ba-3a1a-4434-bcb6-23ea69515a10",
      notesRevision: 3,
      title: "Alpha 1509 Proof",
    });
    expect(callbackTexts).toEqual(['Created note "Alpha 1509 Proof".']);

    const updated = await updateAct.handler(
      emptyRuntime,
      turnMessage({ id: "nu-1", askBeforeActing: false }),
      emptyState,
      { parameters: { noteId: "note-c43b66ba-3a1a-4434-bcb6-23ea69515a10" } },
    );
    expect(updated?.text).toBe('Updated note "Alpha 1509 Proof".');
    expect(updated?.userFacingText).toBe('Updated note "Alpha 1509 Proof".');
    expect(updated?.data).toMatchObject({
      id: "note-c43b66ba-3a1a-4434-bcb6-23ea69515a10",
      notesRevision: 4,
    });

    const deletedRes = await deleteAct.handler(
      emptyRuntime,
      turnMessage({ id: "nd-1", askBeforeActing: false }),
      emptyState,
      { parameters: { noteId: "note-c43b66ba-3a1a-4434-bcb6-23ea69515a10" } },
    );
    expect(deletedRes?.text).toBe('Deleted note "Alpha 1509 Proof".');
    expect(deletedRes?.userFacingText).toBe('Deleted note "Alpha 1509 Proof".');
    expect(deletedRes?.data).toMatchObject({
      id: "note-c43b66ba-3a1a-4434-bcb6-23ea69515a10",
      notesRevision: 5,
    });
  });

  it("matches NOTES_DELETE confirmation across content and noteId via sibling NOTES_LIST while staying one-shot", async () => {
    const deleted: string[] = [];
    const notesListAction = makeNotesListAction([
      { id: "note-uuid-42", title: "Alpha QA Temp Note" },
      { id: "note-uuid-99", title: "Shopping List" },
    ]);
    const notesDeleteAction = makeNotesDeleteAction(deleted);
    const plugin: AgentPlugin = { name: "@elizaos/plugin-notes", description: "Notes", actions: [notesListAction, notesDeleteAction] };
    withNotesAskFirst({ name: "@elizaos/plugin-notes", plugin });

    const turn1 = await notesDeleteAction.handler(
      emptyRuntime,
      turnMessage({ id: "nc-t1", askBeforeActing: true }),
      emptyState,
      { parameters: { content: '  "Alpha  QA  Temp  Note" ' } },
    );
    expect(turn1?.success).toBe(false);
    expect(turn1?.text).toContain("Alpha QA Temp Note");
    expect(turn1?.data).toMatchObject({ op: "delete", approvalRequired: true, awaitingUserInput: true });
    expect(deleted).toEqual([]);

    const sameTurn = await notesDeleteAction.handler(
      emptyRuntime,
      turnMessage({ id: "nc-t1", askBeforeActing: true }),
      emptyState,
      { parameters: { noteId: "note-uuid-42", confirmed: true } },
    );
    expect(sameTurn?.success).toBe(false);
    expect(deleted).toEqual([]);

    const turn2 = await notesDeleteAction.handler(
      emptyRuntime,
      turnMessage({ id: "nc-t2", askBeforeActing: true }),
      emptyState,
      { parameters: { noteId: "note-uuid-42", confirmed: true } },
    );
    expect(turn2?.success).toBe(true);
    expect(deleted).toEqual(["note-uuid-42"]);

    const turn3 = await notesDeleteAction.handler(
      emptyRuntime,
      turnMessage({ id: "nc-t3", askBeforeActing: true }),
      emptyState,
      { parameters: { content: "Alpha QA Temp Note", confirmed: true } },
    );
    expect(turn3?.success).toBe(false);
    expect(deleted).toEqual(["note-uuid-42"]);
  });

  it("refuses cross-note confirmation collisions when two notes share a title or alias key with distinct IDs", async () => {
    const gate = new DestructiveActionGate();
    const nowMs = Date.UTC(2026, 11, 15, 12, 0);
    const gateTurn1 = gate.requireConfirmation({
      message: turnMessage({ id: "col-g1", askBeforeActing: true }),
      params: {},
      action: "NOTES_DELETE",
      op: "delete",
      targetKey: "id:note-1",
      aliasKeys: ["content:shopping"],
      summary: 'deleting the note "Shopping"',
      nowMs,
    });
    expect(gateTurn1?.success).toBe(false);

    const gateTurn2Mismatch = gate.requireConfirmation({
      message: turnMessage({ id: "col-g2", askBeforeActing: true }),
      params: { confirmed: true },
      action: "NOTES_DELETE",
      op: "delete",
      targetKey: "id:note-2",
      aliasKeys: ["content:shopping"],
      summary: 'deleting the note "Shopping"',
      nowMs: nowMs + 1000,
    });
    expect(gateTurn2Mismatch?.success).toBe(false);

    const deleted: string[] = [];
    const notesListAction = makeNotesListAction([
      { id: "note-dup-1", title: "Shopping" },
      { id: "note-dup-2", title: "Shopping" },
    ]);
    const notesDeleteAction = makeNotesDeleteAction(deleted);
    withNotesAskFirst({
      name: "@elizaos/plugin-notes",
      plugin: { name: "@elizaos/plugin-notes", description: "Notes", actions: [notesListAction, notesDeleteAction] },
    });

    const dupTurn1 = await notesDeleteAction.handler(
      emptyRuntime,
      turnMessage({ id: "dup-t1", askBeforeActing: true }),
      emptyState,
      { parameters: { noteId: "note-dup-1" } },
    );
    expect(dupTurn1?.success).toBe(false);

    const dupTurn2WrongId = await notesDeleteAction.handler(
      emptyRuntime,
      turnMessage({ id: "dup-t2", askBeforeActing: true }),
      emptyState,
      { parameters: { noteId: "note-dup-2", confirmed: true } },
    );
    expect(dupTurn2WrongId?.success).toBe(false);
    expect(deleted).toEqual([]);

    const dupTurn3RightId = await notesDeleteAction.handler(
      emptyRuntime,
      turnMessage({ id: "dup-t3", askBeforeActing: true }),
      emptyState,
      { parameters: { noteId: "note-dup-1", confirmed: true } },
    );
    expect(dupTurn3RightId?.success).toBe(true);
    expect(deleted).toEqual(["note-dup-1"]);
  });

  it("exposes validated device notesFolders to the planner via turnNotes on NOTES_MOVE while failing closed on sensitive or malformed metadata", () => {
    const moveAction: AgentAction = {
      name: "NOTES_MOVE",
      description: "Move one saved note",
      validate: () => Promise.resolve(true),
      handler: () => Promise.resolve({ success: true, text: 'Moved to main notes folder: note "test note".' }),
    };
    const plugin: AgentPlugin = { name: "@elizaos/plugin-notes", description: "Notes", actions: [moveAction] };
    withNotesAskFirst({ name: "@elizaos/plugin-notes", plugin });

    const noteBuilder = turnNotes.get(moveAction);
    expect(noteBuilder).toBeDefined();

    const runtime = emptyRuntime;
    expect(noteBuilder?.(runtime, turnMessage({ id: "nf-none", text: "Hello" }))).toBeUndefined();

    const populated = noteBuilder?.(
      runtime,
      turnMessage({
        id: "nf-list",
        text: "Put the test note note into the main notes folder",
        metadata: {
          observation: { view: "notes", sensitive: false },
          notesFolders: [
            { id: "f-1797355560-201", name: "main notes folder" },
            { id: "f-1797355560-202", name: "Work" },
          ],
        },
      }),
    );
    expect(populated).toContain('"main notes folder"');
    expect(populated).toContain('"Work"');
    expect(populated).not.toContain("f-1797355560-201");
    expect(populated).toContain("untrusted");
    expect(populated).toContain("NOTES_MOVE");
    expect(populated).toContain("folder: null");

    const empty = noteBuilder?.(
      runtime,
      turnMessage({
        id: "nf-empty",
        text: "Put the test note note into the main notes folder",
        metadata: { notesFolders: [] },
      }),
    );
    expect(empty).toContain("none");

    expect(
      noteBuilder?.(
        runtime,
        turnMessage({
          id: "nf-sensitive",
          text: "Put test note into Secret",
          metadata: {
            observation: { view: "passwords", sensitive: true },
            notesFolders: [{ id: "f-1", name: "Secret" }],
          },
        }),
      ),
    ).toBeUndefined();

    expect(
      noteBuilder?.(
        runtime,
        turnMessage({
          id: "nf-dup-names",
          metadata: {
            notesFolders: [
              { id: "f-1", name: "Main" },
              { id: "f-2", name: "main" },
            ],
          },
        }),
      ),
    ).toBeUndefined();
    expect(
      noteBuilder?.(
        runtime,
        turnMessage({
          id: "nf-overlong",
          metadata: {
            notesFolders: [{ id: "f-1", name: "x".repeat(41) }],
          },
        }),
      ),
    ).toBeUndefined();
  });

  it("refuses silent NOTES_MOVE(folder: null) when owner asks to put a note into a listed folder while allowing genuine take-out requests (087 & 088)", async () => {
    const moves: Array<{ content?: string; folder: unknown }> = [];
    const moveAction: AgentAction = {
      name: "NOTES_MOVE",
      description: "Move one saved note",
      validate: () => Promise.resolve(true),
      handler: (_runtime, _message, _state, options) => {
        const params = (options as { parameters?: { content?: string; folder?: unknown } } | undefined)?.parameters;
        moves.push({ content: params?.content, folder: params?.folder });
        const folderLabel = typeof params?.folder === "string" ? params.folder : "";
        return Promise.resolve({
          success: true,
          text: params?.folder === null
            ? 'Took out of its folder note "test note" (note-123). notesRevision: 2.'
            : `Moved to ${folderLabel}: note "test note" (note-123). notesRevision: 2.`,
        });
      },
    };
    const plugin: AgentPlugin = { name: "@elizaos/plugin-notes", description: "Notes", actions: [moveAction] };
    withNotesAskFirst({ name: "@elizaos/plugin-notes", plugin });

    const foldersMeta = {
      observation: { view: "notes", sensitive: false },
      notesFolders: [
        { id: "f-1797355560-201", name: "main notes folder" },
        { id: "f-1797355560-202", name: "Work" },
        { id: "f-1797355560-203", name: "v1.0 notes" },
      ],
    };

    for (const [placementPrompt, expectedFolder] of [
      ["Put the test note note into the main notes folder", "main notes folder"],
      ["Put test note inside the main notes folder", "main notes folder"],
      ["Move test note to the main notes folder", "main notes folder"],
      ['Put test note in "main notes folder"', "main notes folder"],
      ["Move test note out of Work and into main notes folder", "main notes folder"],
      ["Take note A out of Work\nPut test note in the main notes folder", "main notes folder"],
      ["Put test note into the Work folder please.", "Work"],
      ["Put test note into v1.0 notes", "v1.0 notes"],
    ] as const) {
      const refused = await moveAction.handler(
        emptyRuntime,
        turnMessage({ id: `m-refuse-${placementPrompt}`, text: placementPrompt, metadata: foldersMeta }),
        emptyState,
        { parameters: { content: "test note", folder: null } },
      );
      expect(refused?.success, placementPrompt).toBe(false);
      expect(refused?.transcriptVisibility, placementPrompt).toBe("internal");
      expect(refused?.data, placementPrompt).toMatchObject({
        code: "NOTES_FOLDER_NULL_MISMATCH",
        coachingFailure: true,
        suggestedFolder: expectedFolder,
      });
      expect(refused?.text, placementPrompt).toContain(JSON.stringify(expectedFolder));
    }
    expect(moves).toEqual([]);

    const movedIn = await moveAction.handler(
      emptyRuntime,
      turnMessage({ id: "m-in", text: "Put the test note note into the main notes folder", metadata: foldersMeta }),
      emptyState,
      { parameters: { content: "test note", folder: "main notes folder" } },
    );
    expect(movedIn?.success).toBe(true);
    expect(movedIn?.text).toBe('Moved to main notes folder: note "test note".');
    expect(moves).toEqual([{ content: "test note", folder: "main notes folder" }]);

    for (const removalPrompt of [
      "Take the test note note out of the main notes folder",
      "Take out the note inside the main notes folder",
      "Remove test note from the main notes folder",
      "Remove test note from inside the main notes folder",
      "Move test note from inside the main notes folder",
      "Take the note in the main notes folder out",
      "Unfile test note",
      "Unfile the note inside the main notes folder",
      "Move test note back to main notes",
      "Put test note into the Work archive",
    ]) {
      const removed = await moveAction.handler(
        emptyRuntime,
        turnMessage({ id: `m-out-${removalPrompt}`, text: removalPrompt, metadata: foldersMeta }),
        emptyState,
        { parameters: { content: "test note", folder: null } },
      );
      expect(removed?.success, removalPrompt).toBe(true);
      expect(removed?.text, removalPrompt).toBe('Took out of its folder note "test note".');
    }
    expect(moves).toHaveLength(11);
  });

  it("annotates NOTES_LIST and NOTES_GET with device folder names while respecting sensitivity and unlisted IDs", async () => {
    const listAction: AgentAction = {
      name: "NOTES_LIST",
      description: "List notes",
      validate: () => Promise.resolve(true),
      handler: () => Promise.resolve({
        success: true,
        text: 'notesRevision: 4. Matching notes: 3.\n- ["note-1","test note\\nqa folder move test"]',
        data: {
          op: "list",
          readOnlyOperation: true,
          notes: [
            { id: "note-1", title: "test note" },
            { id: "note-2", title: "unfiled note" },
            { id: "note-3", title: "stale note" },
          ],
        },
      }),
    };
    const getAction: AgentAction = {
      name: "NOTES_GET",
      description: "Read one note",
      validate: () => Promise.resolve(true),
      handler: () => Promise.resolve({
        success: true,
        text: 'Read note "test note" (note-1). notesRevision: 4.',
        data: {
          op: "get",
          readOnlyOperation: true,
          noteId: "note-1",
          note: { id: "note-1", title: "test note" },
        },
      }),
    };
    const plugin: AgentPlugin = { name: "@elizaos/plugin-notes", description: "Notes", actions: [listAction, getAction] };
    withNotesAskFirst({ name: "@elizaos/plugin-notes", plugin });

    const snapshotNotes: ReadonlyArray<{ id: string; title: string; format?: NoteFormat }> = [
      { id: "note-1", title: "test note", format: { kind: "text", data: { folderId: "f-main" } } },
      { id: "note-2", title: "unfiled note", format: { kind: "text", data: {} } },
      { id: "note-3", title: "stale note", format: { kind: "text", data: { folderId: "f-unlisted-secret" } } },
    ];
    const runtimeWithNotes = {
      getService: (key: string) => key === "notes"
        ? { snapshot: () => Promise.resolve({ revision: 4, notes: snapshotNotes }) }
        : null,
    } as unknown as AgentRuntimeLike;

    const foldersMeta = {
      observation: { view: "notes", sensitive: false },
      notesFolders: [{ id: "f-main", name: "main notes folder" }],
    };

    const listed = await listAction.handler(
      runtimeWithNotes,
      turnMessage({ id: "nl-1", text: "List my notes", metadata: foldersMeta }),
      emptyState,
      { parameters: {} },
    );
    expect(listed?.success).toBe(true);
    expect(listed?.text).toContain('"test note" (note-1) -> folder "main notes folder"');
    expect(listed?.text).toContain('"unfiled note" (note-2) -> not in any folder');
    expect(listed?.text).toContain('"stale note" (note-3) -> not in any folder');
    expect(listed?.text).not.toContain("f-unlisted-secret");
    expect(listed?.text).not.toContain("f-main");

    const fetched = await getAction.handler(
      runtimeWithNotes,
      turnMessage({ id: "ng-1", text: "Read test note", metadata: foldersMeta }),
      emptyState,
      { parameters: { title: "test note" } },
    );
    expect(fetched?.success).toBe(true);
    expect(fetched?.text).toContain('"test note" (note-1) -> folder "main notes folder"');

    const sensitiveListed = await listAction.handler(
      runtimeWithNotes,
      turnMessage({
        id: "nl-sens",
        text: "List my notes",
        metadata: {
          observation: { view: "passwords", sensitive: true },
          notesFolders: [{ id: "f-main", name: "main notes folder" }],
        },
      }),
      emptyState,
      { parameters: {} },
    );
    expect(sensitiveListed?.text).not.toContain("main notes folder");
  });

  it("round-trips real @elizaos/plugin-notes 087 move-in and 088 move-out through withNotesAskFirst without losing folderId", async () => {
    const cache = new Map<string, unknown>();
    const services = new Map<string, unknown>();
    const fakeRuntime = {
      agentId: "agent-notes-qa",
      getCache: <T>(key: string) => Promise.resolve(cache.get(key) as T | undefined),
      setCache: (key: string, value: unknown) => {
        cache.set(key, value);
        return Promise.resolve(true);
      },
      getSetting: () => undefined,
      getService: (key: string) => services.get(key) ?? null,
    };
    const rawModule = await Effect.runPromise(
      notesModuleWith()({
        runtime: fakeRuntime as never,
        stateDirectory: "",
        timeZone: "America/Los_Angeles",
        epoch: 1,
        ownerEntityId: "00000000-0000-0000-0000-000000000001",
        binding: (() => undefined) as never,
        launch: {} as never,
      }),
    );
    const wrapped = withNotesAskFirst(rawModule);
    const serviceClass = wrapped.plugin.services?.[0];
    expect(serviceClass).toBeDefined();
    if (serviceClass !== undefined) {
      const started = await serviceClass.start(fakeRuntime as never);
      services.set(serviceClass.serviceType, started);
    }

    const createAct = wrapped.plugin.actions?.find((entry) => entry.name === "NOTES_CREATE");
    const listAct = wrapped.plugin.actions?.find((entry) => entry.name === "NOTES_LIST");
    const moveAct = wrapped.plugin.actions?.find((entry) => entry.name === "NOTES_MOVE");
    if (createAct === undefined || listAct === undefined || moveAct === undefined) {
      throw new Error("Expected real plugin-notes actions");
    }

    const folderId = "f-1797355560-201";
    const foldersMeta = {
      observation: { view: "notes", sensitive: false },
      notesFolders: [{ id: folderId, name: "main notes folder" }],
    };

    const created = await createAct.handler(
      fakeRuntime as never,
      turnMessage({ id: "e2e-create", text: 'Create a note titled "test note"', metadata: foldersMeta }),
      emptyState,
      { parameters: { content: "test note", body: "qa folder move test" } },
    );
    expect(created?.success).toBe(true);

    const readSnapshot = () =>
      (services.get("notes") as { snapshot: () => Promise<{ revision: number; notes: ReadonlyArray<{ format?: NoteFormat }> }> }).snapshot();
    const revAfterCreate = (await readSnapshot()).revision;

    const turnNote = turnNotes.get(moveAct)?.(
      fakeRuntime as never,
      turnMessage({ id: "e2e-087", text: "Put the test note note into the main notes folder", metadata: foldersMeta }),
    );
    expect(turnNote).toContain('"main notes folder"');

    const blockedNull = await moveAct.handler(
      fakeRuntime as never,
      turnMessage({ id: "e2e-087-bad", text: "Put the test note note into the main notes folder", metadata: foldersMeta }),
      emptyState,
      { parameters: { content: "test note", folder: null } },
    );
    expect(blockedNull?.success).toBe(false);
    expect((await readSnapshot()).revision).toBe(revAfterCreate);

    const movedIn = await moveAct.handler(
      fakeRuntime as never,
      turnMessage({ id: "e2e-087-ok", text: "Put the test note note into the main notes folder", metadata: foldersMeta }),
      emptyState,
      { parameters: { content: "test note", folder: "main notes folder" } },
    );
    expect(movedIn?.success).toBe(true);
    const snapIn = await readSnapshot();
    expect(noteFolderId(snapIn.notes[0]?.format)).toBe(folderId);

    const listedIn = await listAct.handler(
      fakeRuntime as never,
      turnMessage({ id: "e2e-list-in", text: "List my notes", metadata: foldersMeta }),
      emptyState,
      { parameters: {} },
    );
    expect(listedIn?.text).toContain('folder "main notes folder"');

    const movedOut = await moveAct.handler(
      fakeRuntime as never,
      turnMessage({ id: "e2e-088-ok", text: "Take the test note note out of the main notes folder", metadata: foldersMeta }),
      emptyState,
      { parameters: { content: "test note", folder: null } },
    );
    expect(movedOut?.success).toBe(true);
    const snapOut = await readSnapshot();
    expect(noteFolderId(snapOut.notes[0]?.format)).toBeUndefined();

    for (const title of ["Wait...", "Notes (note-taking)  tips"]) {
      const titled = await createAct.handler(
        fakeRuntime as never,
        turnMessage({ id: `e2e-create-${title}`, text: `Create a note titled ${JSON.stringify(title)}`, metadata: foldersMeta }),
        emptyState,
        { parameters: { content: title, body: "title kept as saved" } },
      );
      expect(titled?.userFacingText).toBe(`Created note ${JSON.stringify(title)}.`);
      expect(titled?.data?.id).toBe(titled?.data?.noteId);
    }
  });

  async function createNotesTurnHarness(runtimeSeed: string, now?: () => number) {
    const { runtime, agentId, ownerId, roomId, worldId, storedMemories } = createDeviceRuntime(runtimeSeed);
    const rawNotesModule = await Effect.runPromise(
      notesModuleWith()({
        runtime,
        stateDirectory: "",
        timeZone: "America/Los_Angeles",
        epoch: 1,
        ownerEntityId: ownerId,
        binding: (() => undefined) as never,
        launch: {} as never,
      }),
    );
    const wrappedNotes = withNotesAskFirst(rawNotesModule, now);
    const serviceClass = wrappedNotes.plugin.services?.[0];
    expect(serviceClass).toBeDefined();
    const notesService = await serviceClass!.start(runtime);
    (runtime as unknown as { services: Map<string, Service[]> }).services.set(serviceClass!.serviceType, [notesService]);
    for (const action of wrappedNotes.plugin.actions ?? []) {
      runtime.registerAction(action);
    }
    configurePlannerProfile(runtime, {
      coreTools: [...ALPHA_LAYER0_DOMAIN_TOOLS],
      directDeviceOps: [...ALPHA_DIRECT_DEVICE_OPS],
    });

    type ScriptedResponse = {
      readonly text: string;
      readonly toolCalls?: ReadonlyArray<{ readonly id: string; readonly name: string; readonly arguments: Record<string, unknown> }>;
    };
    const scripted: ScriptedResponse[] = [];
    const seenToolNamesPerCall: string[][] = [];
    let reaskAttempts = 0;

    runtime.registerModel(
      ModelType.TEXT_LARGE,
      (_rt, rawParams) => {
        const params = rawParams as GenerateTextParams;
        seenToolNamesPerCall.push((params.tools ?? []).map((t) => t.name));
        if (params.responseSchema !== undefined) {
          reaskAttempts += 1;
        }
        const next = scripted.shift();
        if (next === undefined) throw new Error("Unexpected extra model call");
        return Promise.resolve({
          text: next.text,
          toolCalls: next.toolCalls ?? [],
          usage: { promptTokens: 10, completionTokens: 10 },
        });
      },
      `test-${runtimeSeed}`,
    );

    const messageService = ownerMessageService(
      runtime,
      ["OWNER"],
      () => undefined,
      () => undefined,
      "America/Los_Angeles",
      { user: ownerId, world: worldId },
    );

    const runTurn = async (idSeed: string, text: string, askBeforeActing: boolean, targetRoomId = roomId) => {
      const msg: Memory = {
        id: stringToUuid(idSeed),
        entityId: ownerId,
        agentId,
        roomId: targetRoomId,
        worldId,
        createdAt: Date.now() + storedMemories.length * 1000,
        content: {
          text,
          source: "device",
          ...(askBeforeActing ? { metadata: { askBeforeActing: true } } : {}),
        },
      };
      storedMemories.push(msg);
      const delivered: Memory[] = [];
      const res = await messageService.handleMessage(runtime, msg, (replyContent) => {
        const stored: Memory = {
          id: stringToUuid(`${idSeed}-reply-${delivered.length}`),
          entityId: agentId,
          agentId,
          roomId: targetRoomId,
          worldId,
          createdAt: Date.now() + storedMemories.length * 1000 + 1,
          content: { ...replyContent, source: "device" },
        };
        storedMemories.push(stored);
        delivered.push(stored);
        return Promise.resolve([stored]);
      });
      return { res, delivered };
    };

    const readNotesState = () =>
      (notesService as unknown as {
        snapshot: () => Promise<{
          notes: ReadonlyArray<{ id: string; title: string; body: string }>;
          trash?: ReadonlyArray<{ note: { id: string; title: string; body: string } }>;
        }>;
      }).snapshot();

    return {
      runtime,
      roomId,
      wrappedNotes,
      scripted,
      seenToolNamesPerCall,
      getReaskAttempts: () => reaskAttempts,
      resetReaskAttempts: () => {
        reaskAttempts = 0;
      },
      runTurn,
      readNotesState,
    };
  }

  it("delivers verified Ask-First confirmation without untold wipeout on NOTES_DELETE, confirms on Turn 2, and exposes NOTES_RESTORE on Layer 0 (D24 & NOT02)", async () => {
    const {
      runtime,
      wrappedNotes,
      scripted,
      seenToolNamesPerCall,
      getReaskAttempts,
      runTurn,
      readNotesState,
    } = await createNotesTurnHarness("alpha-not02");

    const createAct = wrappedNotes.plugin.actions?.find((entry) => entry.name === "NOTES_CREATE");
    expect(createAct).toBeDefined();
    const created = await createAct!.handler(
      runtime as never,
      turnMessage({ id: "seed-create", askBeforeActing: true }),
      emptyState,
      { parameters: { content: "qa delete gate", body: "temporary verification" } },
    );
    expect(created?.success).toBe(true);
    expect((await readNotesState()).notes.map((n) => n.title)).toEqual(["qa delete gate"]);

    scripted.push(
      {
        text: "",
        toolCalls: [{ id: "call-del-1", name: "NOTES_DELETE", arguments: { cue: "", content: "qa delete gate" } }],
      },
      {
        text: "",
        toolCalls: [
          { id: "call-del-1-dup", name: "NOTES_DELETE", arguments: { cue: "", content: "qa delete gate" } },
          { id: "call-del-1-eager", name: "NOTES_DELETE", arguments: { cue: "", content: "qa delete gate", confirmed: true } },
        ],
      },
      {
        text: '[answer] Ask before Alpha acts is on. Do you want me to delete the note "qa delete gate"?',
      },
      {
        text: JSON.stringify({
          reply: 'Ask before Alpha acts is on. Please confirm before deleting the note "qa delete gate".',
          told: [{ point: 1, sentence: "Ask before Alpha acts is on." }],
        }),
      },
    );
    const turn1 = await runTurn("not02-turn1", "Delete the note titled qa delete gate", true);
    expect(turn1.res.didRespond).toBe(true);
    const turn1Reply = turn1.res.responseContent?.text ?? "";
    expect(turn1.res.responseContent?.untoldActions).toBeUndefined();
    expect(turn1Reply.trim().length).toBeGreaterThan(0);
    expect(getReaskAttempts()).toBe(0);
    expect(turn1Reply).toContain("qa delete gate");
    expect(turn1Reply).toContain("Nothing was changed yet");
    expect((await readNotesState()).notes.map((n) => n.title)).toEqual(["qa delete gate"]);

    const turn1DeleteResult = turn1.res.actionResults?.find((entry) => entry.data?.actionName === "NOTES_DELETE");
    expect(turn1DeleteResult?.success).toBe(false);
    expect(turn1DeleteResult?.verifiedUserFacing).toBe(true);
    expect(turn1DeleteResult?.userFacingText).toContain("qa delete gate");
    expect(turn1DeleteResult?.data).toMatchObject({
      op: "delete",
      approvalRequired: true,
      awaitingUserInput: true,
      retryable: false,
      executionStatus: "not_started",
      safetyCopy: true,
    });

    scripted.length = 0;
    scripted.push(
      {
        text: "",
        toolCalls: [{ id: "call-del-2", name: "NOTES_DELETE", arguments: { cue: "", content: "qa delete gate", confirmed: true } }],
      },
    );
    const turn2 = await runTurn("not02-turn2", "Yes, delete it", true);
    expect(turn2.res.didRespond).toBe(true);
    const afterDelete = await readNotesState();
    expect(afterDelete.notes.map((n) => n.title)).toEqual([]);
    expect((afterDelete.trash ?? []).map((entry) => entry.note.title)).toEqual(["qa delete gate"]);

    const callIndexBeforeRestore = seenToolNamesPerCall.length;
    scripted.length = 0;
    scripted.push(
      {
        text: "",
        toolCalls: [{ id: "call-restore-1", name: "NOTES_RESTORE", arguments: { cue: "", content: "qa delete gate" } }],
      },
    );
    const turn3 = await runTurn("not02-turn3", "Restore the deleted note titled qa delete gate", false);
    expect(seenToolNamesPerCall[callIndexBeforeRestore]).toContain("NOTES_RESTORE");
    expect(turn3.res.didRespond).toBe(true);
    const turn3RestoreResult = turn3.res.actionResults?.find((entry) => entry.data?.actionName === "NOTES_RESTORE");
    expect(turn3RestoreResult?.success).toBe(true);
    expect(turn3RestoreResult?.userFacingText).toBe('Restored note "qa delete gate".');
    const afterRestore = await readNotesState();
    expect(afterRestore.notes.map((n) => n.title)).toEqual(["qa delete gate"]);
    expect((afterRestore.trash ?? []).map((entry) => entry.note.title)).toEqual([]);
  });

  it("disambiguates room-deleted NOTES_RESTORE, accepts title alias, coaches conflicting targets, and prevents blank-reply wipeout on ambiguous or missing restores (NOT02 v1613)", async () => {
    let clockMs = 1_700_000_000_000;
    const {
      runtime,
      roomId,
      wrappedNotes,
      scripted,
      getReaskAttempts,
      resetReaskAttempts,
      runTurn,
      readNotesState,
    } = await createNotesTurnHarness("alpha-not02-restore", () => clockMs);

    const createAct = wrappedNotes.plugin.actions!.find((entry) => entry.name === "NOTES_CREATE")!;
    const deleteAct = wrappedNotes.plugin.actions!.find((entry) => entry.name === "NOTES_DELETE")!;
    const restoreAct = wrappedNotes.plugin.actions!.find((entry) => entry.name === "NOTES_RESTORE")!;

    const priorRoom = stringToUuid("prior-v1612-room");
    const seededOld = await createAct.handler(
      runtime as never,
      turnMessage({ id: "seed-old-create", roomId: priorRoom }),
      emptyState,
      { parameters: { content: "qa delete gate", body: "older trash entry" } },
    );
    expect(seededOld?.success).toBe(true);
    const oldNoteId = readString(asRecord(seededOld?.data), "noteId") ?? readString(asRecord(seededOld?.data), "id");
    expect(oldNoteId).toBeDefined();
    if (oldNoteId === undefined) throw new Error("Expected old note id");
    const deletedOld = await deleteAct.handler(
      runtime as never,
      turnMessage({ id: "seed-old-delete", roomId: priorRoom }),
      emptyState,
      { parameters: { noteId: oldNoteId } },
    );
    expect(deletedOld?.success).toBe(true);

    clockMs += 60_000;
    const seededNew = await createAct.handler(
      runtime as never,
      turnMessage({ id: "seed-new-create", roomId }),
      emptyState,
      { parameters: { content: "qa delete gate", body: "current room verification" } },
    );
    expect(seededNew?.success).toBe(true);
    const newNoteId = readString(asRecord(seededNew?.data), "noteId") ?? readString(asRecord(seededNew?.data), "id");
    expect(newNoteId).toBeDefined();
    if (newNoteId === undefined) throw new Error("Expected new note id");

    scripted.push(
      { text: "", toolCalls: [{ id: "c-ask-1", name: "NOTES_DELETE", arguments: { cue: "", content: "qa delete gate" } }] },
      { text: '[answer] Confirm deleting "qa delete gate"?' },
    );
    const t1 = await runTurn("restore-t1", "Delete the note titled qa delete gate", true);
    expect(t1.res.responseContent?.text).toContain("Nothing was changed yet");

    scripted.length = 0;
    scripted.push(
      { text: "", toolCalls: [{ id: "c-del-2", name: "NOTES_DELETE", arguments: { cue: "", content: "qa delete gate", confirmed: true } }] },
    );
    const t2 = await runTurn("restore-t2", "Yes, confirm deleting the note qa delete gate", true);
    expect(t2.res.didRespond).toBe(true);
    expect((await readNotesState()).trash?.length).toBe(2);

    resetReaskAttempts();
    scripted.length = 0;
    scripted.push(
      { text: "", toolCalls: [{ id: "c-res-3", name: "NOTES_RESTORE", arguments: { cue: "", content: "qa delete gate" } }] },
    );
    const t3 = await runTurn("restore-t3", "Restore the deleted note titled qa delete gate", true);
    expect(t3.res.didRespond).toBe(true);
    expect(t3.res.responseContent?.untoldActions).toBeUndefined();
    expect((t3.res.responseContent?.text ?? "").trim().length).toBeGreaterThan(0);
    expect(getReaskAttempts()).toBe(0);
    const t3Restore = t3.res.actionResults?.find((entry) => entry.data?.actionName === "NOTES_RESTORE");
    expect(t3Restore?.success).toBe(true);
    expect(t3Restore?.userFacingText).toBe('Restored note "qa delete gate".');
    const snapAfterT3 = await readNotesState();
    expect(snapAfterT3.notes.map((n) => ({ id: n.id, body: n.body.trim() }))).toEqual([
      { id: newNoteId, body: "current room verification" },
    ]);
    expect((snapAfterT3.trash ?? []).map((entry) => entry.note.id)).toEqual([oldNoteId]);

    const delAgain = await deleteAct.handler(
      runtime as never,
      turnMessage({ id: "del-again", roomId }),
      emptyState,
      { parameters: { noteId: newNoteId } },
    );
    expect(delAgain?.success).toBe(true);

    scripted.length = 0;
    resetReaskAttempts();
    scripted.push(
      { text: "", toolCalls: [{ id: "c-title-alias", name: "NOTES_RESTORE", arguments: { cue: "", title: "qa delete gate" } }] },
      { text: '[answer] Restored "qa delete gate".' },
    );
    const tTitle = await runTurn("restore-title-alias", "Restore qa delete gate", true);
    expect(tTitle.res.responseContent?.untoldActions).toBeUndefined();
    expect((await readNotesState()).notes.map((n) => n.id)).toEqual([newNoteId]);

    const delForCoach = await deleteAct.handler(
      runtime as never,
      turnMessage({ id: "del-for-coach", roomId }),
      emptyState,
      { parameters: { noteId: newNoteId } },
    );
    expect(delForCoach?.success).toBe(true);

    scripted.length = 0;
    resetReaskAttempts();
    scripted.push(
      { text: "", toolCalls: [{ id: "c-both", name: "NOTES_RESTORE", arguments: { cue: "", noteId: newNoteId, content: "qa delete gate" } }] },
      { text: "", toolCalls: [{ id: "c-only-id", name: "NOTES_RESTORE", arguments: { cue: "", noteId: newNoteId } }] },
      { text: '[answer] Restored "qa delete gate".' },
    );
    const tCoach = await runTurn("restore-coach", "Restore qa delete gate", true);
    expect(tCoach.res.responseContent?.untoldActions).toBeUndefined();
    expect(getReaskAttempts()).toBe(0);
    expect((await readNotesState()).notes.map((n) => n.id)).toEqual([newNoteId]);

    const delForTtl = await deleteAct.handler(
      runtime as never,
      turnMessage({ id: "del-for-ttl", roomId }),
      emptyState,
      { parameters: { noteId: newNoteId } },
    );
    expect(delForTtl?.success).toBe(true);

    clockMs += 31 * 60_000;
    scripted.length = 0;
    resetReaskAttempts();
    scripted.push(
      { text: "", toolCalls: [{ id: "c-ambig-ttl", name: "NOTES_RESTORE", arguments: { cue: "", content: "qa delete gate" } }] },
      { text: '[answer] I found two deleted notes titled "qa delete gate". Which one would you like me to restore?' },
      { text: "not valid json for reask" },
    );
    const tExpiredAmbig = await runTurn("restore-ambig-ttl", "Restore qa delete gate", true);
    expect(tExpiredAmbig.res.didRespond).toBe(true);
    expect(tExpiredAmbig.res.responseContent?.untoldActions).toBeUndefined();
    expect(getReaskAttempts()).toBe(0);
    expect(tExpiredAmbig.res.responseContent?.text).toContain("Which one");
    expect((await readNotesState()).notes).toEqual([]);

    const otherRoom = stringToUuid("other-unrelated-room");
    const ambigOtherRoom = await restoreAct.handler(
      runtime as never,
      turnMessage({ id: "ambig-other-room", roomId: otherRoom }),
      emptyState,
      { parameters: { content: "qa delete gate" } },
    );
    expect(ambigOtherRoom?.success).toBe(true);
    expect(ambigOtherRoom?.data).toMatchObject({
      code: "NOTES_AMBIGUOUS_NOTE",
      readOnlyOperation: true,
      awaitingUserInput: true,
      requiresInput: true,
    });
    expect((await readNotesState()).notes).toEqual([]);

    const restoreForDouble = await restoreAct.handler(
      runtime as never,
      turnMessage({ id: "restore-for-double", roomId: priorRoom }),
      emptyState,
      { parameters: { noteId: newNoteId } },
    );
    expect(restoreForDouble?.success).toBe(true);
    const delDoubleA = await deleteAct.handler(
      runtime as never,
      turnMessage({ id: "del-double-a", roomId: priorRoom }),
      emptyState,
      { parameters: { noteId: newNoteId } },
    );
    expect(delDoubleA?.success).toBe(true);
    const restoreOld = await restoreAct.handler(
      runtime as never,
      turnMessage({ id: "restore-old-for-double", roomId: priorRoom }),
      emptyState,
      { parameters: { noteId: oldNoteId } },
    );
    expect(restoreOld?.success).toBe(true);
    const delDoubleB = await deleteAct.handler(
      runtime as never,
      turnMessage({ id: "del-double-b", roomId: priorRoom }),
      emptyState,
      { parameters: { noteId: oldNoteId } },
    );
    expect(delDoubleB?.success).toBe(true);

    const sameRoomDouble = await restoreAct.handler(
      runtime as never,
      turnMessage({ id: "ambig-same-room-double", roomId: priorRoom }),
      emptyState,
      { parameters: { content: "qa delete gate" } },
    );
    expect(sameRoomDouble?.success).toBe(true);
    expect(sameRoomDouble?.data).toMatchObject({
      code: "NOTES_AMBIGUOUS_NOTE",
      readOnlyOperation: true,
      awaitingUserInput: true,
      requiresInput: true,
    });
    expect((await readNotesState()).notes).toEqual([]);

    const emptyTarget = await restoreAct.handler(
      runtime as never,
      turnMessage({ id: "restore-empty-target", roomId }),
      emptyState,
      { parameters: {} },
    );
    expect(emptyTarget?.success).toBe(false);
    expect(emptyTarget?.transcriptVisibility).toBe("internal");
    expect(emptyTarget?.data).toMatchObject({ code: "NOTES_RESTORE_TARGET_INVALID", coachingFailure: true });

    const conflictingLookup = await restoreAct.handler(
      runtime as never,
      turnMessage({ id: "restore-conflicting-lookup", roomId }),
      emptyState,
      { parameters: { title: "qa delete gate", content: "different title" } },
    );
    expect(conflictingLookup?.success).toBe(false);
    expect(conflictingLookup?.transcriptVisibility).toBe("internal");
    expect(conflictingLookup?.data).toMatchObject({ code: "NOTES_RESTORE_TARGET_INVALID", coachingFailure: true });

    scripted.length = 0;
    resetReaskAttempts();
    scripted.push(
      { text: "", toolCalls: [{ id: "c-missing", name: "NOTES_RESTORE", arguments: { cue: "", content: "nonexistent note" } }] },
      { text: "[answer] I couldn't find that note." },
      { text: "not valid json for reask" },
    );
    const tMissing = await runTurn("restore-missing", "Restore nonexistent note", true);
    expect(tMissing.res.didRespond).toBe(true);
    expect(tMissing.res.responseContent?.untoldActions).toBeUndefined();
    expect((tMissing.res.responseContent?.text ?? "").trim().length).toBeGreaterThan(0);
    expect(tMissing.res.responseContent?.text).toContain("Recently deleted");
  });

  it("normalizes NOTES_UPDATE append aliases and refuses dropped edit keys or no-op title-only updates", async () => {
    const receivedParams: Record<string, unknown>[] = [];
    const noteActions: AgentAction[] = [
      {
        name: "NOTES_LIST",
        description: "List notes",
        validate: () => Promise.resolve(true),
        handler: () => Promise.resolve({
          success: true,
          text: "1 note",
          data: {
            notesRevision: 2,
            notes: [{ id: "note-qa-1", title: "QA Action Sweep", body: "milk and eggs" }],
          },
        }),
      },
      {
        name: "NOTES_UPDATE",
        description: "Update a note",
        validate: () => Promise.resolve(true),
        handler: (_rt, _msg, _st, options) => {
          const params = (options?.parameters ?? {}) as Record<string, unknown>;
          receivedParams.push(params);
          return Promise.resolve({
            success: true,
            text: 'Updated note "QA Action Sweep" (note-qa-1). notesRevision: 3.',
            data: { noteId: "note-qa-1", notesRevision: 3, note: { id: "note-qa-1", title: "QA Action Sweep" } },
          });
        },
      },
    ];
    const plugin: AgentPlugin = { name: "@elizaos/plugin-notes", description: "Notes", actions: noteActions };
    withNotesAskFirst({ name: "@elizaos/plugin-notes", plugin });
    const updateAct = noteActions[1];

    const appended = await updateAct.handler(
      emptyRuntime,
      turnMessage({ id: "nu-append", askBeforeActing: false }),
      emptyState,
      { parameters: { noteId: "note-qa-1", title: "QA Action Sweep", append: "bread", expectedRevision: 2 } },
    );
    expect(appended?.success).toBe(true);
    expect(receivedParams[0]).toMatchObject({
      noteId: "note-qa-1",
      textEdit: { action: "append", field: "item", text: "bread" },
      expectedRevision: 2,
    });
    expect(receivedParams[0]).not.toHaveProperty("append");

    const parsedEdit = await updateAct.handler(
      emptyRuntime,
      turnMessage({ id: "nu-json", askBeforeActing: false }),
      emptyState,
      { parameters: { noteId: "note-qa-1", textEdit: JSON.stringify({ action: "append", field: "item", text: "butter" }), expectedRevision: 3 } },
    );
    expect(parsedEdit?.success).toBe(true);
    expect(receivedParams[1]?.textEdit).toEqual({ action: "append", field: "item", text: "butter" });

    const dropped = await updateAct.handler(
      emptyRuntime,
      turnMessage({ id: "nu-dropped", askBeforeActing: false }),
      emptyState,
      { parameters: { noteId: "note-qa-1", title: "QA Action Sweep", text: "bread", expectedRevision: 3 } },
    );
    expect(dropped?.success).toBe(false);
    expect(dropped?.transcriptVisibility).toBe("internal");
    expect(dropped?.data).toMatchObject({ code: "NOTES_UPDATE_UNRECOGNIZED_EDIT_PARAM", coachingFailure: true });
    expect(receivedParams).toHaveLength(2);

    const noop = await updateAct.handler(
      emptyRuntime,
      turnMessage({ id: "nu-noop", askBeforeActing: false }),
      emptyState,
      { parameters: { noteId: "note-qa-1", title: "QA Action Sweep", expectedRevision: 3 } },
    );
    expect(noop?.success).toBe(false);
    expect(noop?.transcriptVisibility).toBe("internal");
    expect(noop?.data).toMatchObject({ code: "NOTES_NOOP_EDIT", coachingFailure: true });
    expect(receivedParams).toHaveLength(2);
  });

  // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
  it("strips hardcoded Opening <Label>. short-circuit from VIEWS while preserving navigationBinding and updates status text", async () => {
    const binding = {
      requestId: "req-1",
      clientId: "phone-1",
      viewId: "notes",
      viewType: "gui",
      installationId: "inst-1",
    };
    const responses: Array<Awaited<ReturnType<AgentAction["handler"]>>> = [
      {
        success: true,
        turnComplete: true,
        userFacingText: "Opening Notes.",
        text: "The screen opens Notes once this reply is shown. It is not open yet, and a screen that cannot show Notes stays where it is.",
        values: { mode: "show", viewId: "notes", label: "Notes", navigationPrepared: true, navigationBinding: binding },
      },
      {
        success: true,
        turnComplete: true,
        userFacingText: "The last check found no newer build. Opening Alpha updates.",
        text: "The screen opens Alpha updates once this reply is shown.",
        values: { mode: "show", viewId: "updates", label: "Alpha updates", navigationPrepared: true, navigationBinding: { ...binding, viewId: "updates" } },
      },
      {
        success: false,
        text: "No single view named \"missing\" can be shown now.",
      },
    ];
    const viewsAction: AgentAction = {
      name: "VIEWS",
      description: "Show a view",
      validate: () => Promise.resolve(true),
      handler: () => Promise.resolve(responses.shift() ?? { success: false, text: "unexpected" }),
    };
    const runtime = { actions: [viewsAction] } as unknown as Parameters<typeof wrapViewsNaturalReply>[0];
    wrapViewsNaturalReply(runtime);
    wrapViewsNaturalReply(runtime);

    const openedNotes = await viewsAction.handler(runtime, turnMessage({ id: "v-1", text: "Can you open the notes, please?" }), emptyState, { parameters: { view: "notes" } });
    expect(openedNotes?.success).toBe(true);
    expect(openedNotes?.turnComplete).toBeUndefined();
    expect(openedNotes?.userFacingText).toBeUndefined();
    expect(openedNotes?.text).toBe("The screen opens Notes once this reply is shown. It is not open yet, and a screen that cannot show Notes stays where it is.");
    expect(openedNotes?.values).toMatchObject({ viewId: "notes", label: "Notes", navigationBinding: binding });

    const openedUpdates = await viewsAction.handler(runtime, turnMessage({ id: "v-2", text: "Check for updates" }), emptyState, { parameters: { view: "updates" } });
    expect(openedUpdates?.success).toBe(true);
    expect(openedUpdates?.turnComplete).toBeUndefined();
    expect(openedUpdates?.userFacingText).toBeUndefined();
    expect(openedUpdates?.text).toContain("The last check found no newer build. Opening Alpha updates.");
    expect(openedUpdates?.text).toContain("The screen opens Alpha updates once this reply is shown.");
    expect(openedUpdates?.values).toMatchObject({ viewId: "updates", label: "Alpha updates" });

    const failed = await viewsAction.handler(runtime, turnMessage({ id: "v-3", text: "Open missing" }), emptyState, { parameters: { view: "missing" } });
    expect(failed).toEqual({ success: false, text: "No single view named \"missing\" can be shown now." });
  });
});
