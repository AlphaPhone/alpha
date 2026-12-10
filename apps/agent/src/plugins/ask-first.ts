// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type { AgentPlugin } from "@elizaos/agent-host";
import type { Memory } from "@elizaos/core";
import { type AgentAction, asRecord, readBoolean, readString } from "./types.ts";

const CONFIRMATION_TTL_MS = 5 * 60_000;
const MAX_PENDING_CONFIRMATIONS = 200;

interface PendingConfirmation {
  readonly issuedByMessageId: string;
  readonly expiresAt: number;
}

export type ConfirmationTargets = readonly string[] | Readonly<Record<string, string>>;

export interface DestructiveConfirmationInput {
  readonly message: Memory | undefined;
  readonly params: Record<string, unknown>;
  readonly action: string;
  readonly op: string;
  readonly targetKey: string;
  readonly summary: string;
  readonly nowMs: number;
  readonly targets?: ConfirmationTargets;
}

export interface DestructiveConfirmationBlocked {
  readonly success: false;
  readonly text: string;
  readonly data: {
    readonly op: string;
    readonly approvalRequired: true;
    readonly awaitingUserInput: true;
    readonly targets?: ConfirmationTargets;
  };
}

/** Whether the phone's Ask before Alpha acts preference is on for this turn. */
export function askBeforeActingOf(message: Memory | undefined): boolean {
  const metadata = asRecord(asRecord(message?.content).metadata);
  return metadata.askBeforeActing === true;
}

/** Optional boolean parameter allowing a destructive local action to proceed only on a confirmed follow-up turn. */
export function askFirstConfirmedParam(): NonNullable<AgentAction["parameters"]>[number] {
  return {
    name: "confirmed",
    description: "Set true only after the owner confirmed this destructive action on a prior turn when Ask before Alpha acts is on.",
    required: false,
    schema: { type: "boolean" },
  };
}

/**
 * Room- and target-scoped one-shot confirmation gate for destructive local actions when Ask before Alpha acts is on.
 * Turn 1 always blocks and records a pending confirmation (even if the model eagerly passes confirmed: true);
 * a later turn in the same room matching the exact target with confirmed: true consumes the pending confirmation once.
 */
export class DestructiveActionGate {
  private readonly pending = new Map<string, PendingConfirmation>();

  requireConfirmation(input: DestructiveConfirmationInput): DestructiveConfirmationBlocked | undefined {
    if (!askBeforeActingOf(input.message)) return undefined;
    for (const [key, entry] of this.pending) {
      if (entry.expiresAt <= input.nowMs) this.pending.delete(key);
    }
    const rawMessage = asRecord(input.message);
    const roomId = readString(rawMessage, "roomId") ?? "default";
    const messageId = readString(rawMessage, "id") ?? "";
    const key = `${roomId}|${input.action}|${input.targetKey}`;
    const existing = this.pending.get(key);
    const confirmed = readBoolean(input.params, "confirmed") === true;
    const sameTurn = existing !== undefined && messageId !== "" && existing.issuedByMessageId === messageId;
    if (confirmed && existing !== undefined && existing.expiresAt > input.nowMs && !sameTurn) {
      this.pending.delete(key);
      return undefined;
    }
    if (this.pending.size >= MAX_PENDING_CONFIRMATIONS && !this.pending.has(key)) {
      const oldest = this.pending.keys().next().value;
      if (oldest !== undefined) this.pending.delete(oldest);
    }
    this.pending.set(key, {
      issuedByMessageId: messageId,
      expiresAt: input.nowMs + CONFIRMATION_TTL_MS,
    });
    return {
      success: false,
      text: `Ask before Alpha acts is on. Ask the owner to confirm before ${input.summary}. Nothing was changed yet; retry with confirmed: true only after the owner confirms.`,
      data: {
        op: input.op,
        approvalRequired: true,
        awaitingUserInput: true,
        ...(input.targets === undefined ? {} : { targets: input.targets }),
      },
    };
  }
}

const wrappedNotesDelete = new WeakSet<AgentAction>();
const wrappedNotesCreate = new WeakSet<AgentAction>();

/**
 * Wrap `@elizaos/plugin-notes`'s `NOTES_DELETE` action so destructive note deletion requires a confirmed follow-up turn
 * whenever the phone reports Ask before Alpha acts is on. Zero overhead when Ask before Alpha acts is off.
 * @public main.vibe imports it by name in the generated host entry.
 */
export function withNotesAskFirst<M extends { readonly plugin: AgentPlugin }>(
  module: M,
  now: () => number = () => Date.now(),
): M {
  const createAction = module.plugin.actions?.find((entry) => entry.name === "NOTES_CREATE");
  if (createAction !== undefined && !wrappedNotesCreate.has(createAction)) {
    wrappedNotesCreate.add(createAction);
    const originalCreate = createAction.handler;
    createAction.handler = async (runtime, message, state, options, callback, responses) => {
      const result = await originalCreate(runtime, message, state, options, callback, responses);
      if (result?.success === true && Boolean((result.userFacingText ?? result.text)?.trim())) {
        const data = asRecord(result.data);
        if (data.approvalRequired !== true && data.awaitingUserInput !== true) {
          return { ...result, turnComplete: true };
        }
      }
      return result;
    };
  }
  const action = module.plugin.actions?.find((entry) => entry.name === "NOTES_DELETE");
  if (action === undefined || wrappedNotesDelete.has(action)) return module;
  wrappedNotesDelete.add(action);
  const gate = new DestructiveActionGate();
  const originalHandler = action.handler;
  const params = action.parameters ?? [];
  if (!params.some((param) => param.name === "confirmed")) {
    action.parameters = [...params, askFirstConfirmedParam()];
  }
  action.handler = async (runtime, message, state, options, callback, responses) => {
    if (askBeforeActingOf(message)) {
      const rawParams = asRecord(asRecord(options).parameters ?? asRecord(options));
      const noteId = readString(rawParams, "noteId");
      const content = readString(rawParams, "content");
      const hasSingleTarget = (noteId !== undefined) !== (content !== undefined);
      if (hasSingleTarget) {
        const targetKey = noteId !== undefined ? `id:${noteId}` : `content:${(content ?? "").trim().toLowerCase()}`;
        const summary = noteId !== undefined
          ? `deleting note "${noteId}"`
          : `deleting the note "${(content ?? "").trim().slice(0, 80)}"`;
        const blocked = gate.requireConfirmation({
          message,
          params: rawParams,
          action: "NOTES_DELETE",
          op: "delete",
          targetKey,
          summary,
          nowMs: now(),
          targets: noteId !== undefined ? { noteId } : { content: content ?? "" },
        });
        if (blocked !== undefined) return blocked;
      }
    }
    return originalHandler(runtime, message, state, options, callback, responses);
  };
  return module;
}
