// spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
import { deviceTurnFor, turnNotes } from "@elizaos/agent-host";
import { listSubactionsFromParameters, readSubaction, type IAgentRuntime } from "@elizaos/core";
import { calendarActionName } from "@elizaos/plugin-calendar";
import { parseJsonRecord, PROPOSE_DEVICE_ACTION } from "./local-compactor.ts";
import { type AgentAction, asRecord } from "./types.ts";

const CALENDAR_AVAILABILITY_CAPABILITY = "calendar.availability-read.v1";
const PROMOTED_AVAILABILITY_ACTION = `${calendarActionName}_CHECK_AVAILABILITY`;

const UNVERIFIED_SURFACE_USER_TEXT =
  "I can't check your calendar availability from here right now. Open Calendar and ask me again.";

const UNVERIFIED_SURFACE_MODEL_TEXT =
  "Phone Calendar availability cannot be verified on this screen right now. No device proposal was created. Do not call CALENDAR check_availability or guess whether the owner is free or busy; ask the owner to open Calendar and ask again.";

const UNVERIFIED_SURFACE_NOTE =
  "Phone Calendar availability checks cannot verify this screen right now. If the owner asks whether they are free or busy, do not propose calendar_availability or call CALENDAR check_availability; ask them to open Calendar and ask again.";

const guardedRuntimes = new WeakSet<IAgentRuntime>();
const wrappedActions = new WeakSet<AgentAction>();

/** Whether the phone reported that the foreground surface cannot be verified as Home or Calendar for availability checks. */
export function isCalendarAvailabilitySurfaceUnverified(message: unknown): boolean {
  const content = asRecord(asRecord(message).content);
  const metadata = asRecord(content.metadata);
  return metadata.calendarAvailabilityUnverified === true;
}

function unverifiedAvailabilityResult() {
  return {
    success: false as const,
    text: UNVERIFIED_SURFACE_MODEL_TEXT,
    userFacingText: UNVERIFIED_SURFACE_USER_TEXT,
    verifiedUserFacing: true as const,
    data: {
      code: "CALENDAR_AVAILABILITY_SURFACE_UNVERIFIED",
      proposalCreated: false,
      executed: false,
      retryable: false,
    },
  };
}

function hasPhoneAvailabilityCapability(runtime: IAgentRuntime, message: unknown): boolean {
  const turn = deviceTurnFor(runtime, message as Parameters<typeof deviceTurnFor>[1]);
  return turn !== undefined && turn.capabilities.includes(CALENDAR_AVAILABILITY_CAPABILITY);
}

/**
 * Refuses `calendar_availability` device proposals (and cloud `CALENDAR:check_availability` fallback)
 * when the phone could not verify that Home or Calendar is in front and non-sensitive.
 * Prevents creating orphaned pending proposals that the phone must drop (`availability() == false`)
 * and that would otherwise block subsequent Calendar turns via `sameOperationOpen` until expiry.
 */
export function guardCalendarAvailabilitySurface(runtime: IAgentRuntime): void {
  guardedRuntimes.add(runtime);
  const actions = runtime.actions ?? [];

  const proposeAction = actions.find((candidate) => candidate.name === PROPOSE_DEVICE_ACTION);
  if (proposeAction !== undefined && !wrappedActions.has(proposeAction)) {
    wrappedActions.add(proposeAction);
    const priorNote = turnNotes.get(proposeAction);
    turnNotes.set(proposeAction, (agent, message) => {
      const note = priorNote?.(agent, message);
      if (!guardedRuntimes.has(agent) || !isCalendarAvailabilitySurfaceUnverified(message)
        || !hasPhoneAvailabilityCapability(agent, message)) {
        return note;
      }
      return note ? `${note}\n${UNVERIFIED_SURFACE_NOTE}` : UNVERIFIED_SURFACE_NOTE;
    });
    const propose = proposeAction.handler;
    proposeAction.handler = async (agent, message, state, options, callback, responses) => {
      if (guardedRuntimes.has(agent) && isCalendarAvailabilitySurfaceUnverified(message)) {
        const rawOptions = asRecord(options);
        const params = asRecord(rawOptions.parameters);
        const rawOp = params.operation;
        const parsedOp = typeof rawOp === "string" ? parseJsonRecord(rawOp) : asRecord(rawOp);
        if (parsedOp?.type === "calendar_availability") {
          return unverifiedAvailabilityResult();
        }
      }
      return propose(agent, message, state, options, callback, responses);
    };
  }

  for (const candidate of actions) {
    if ((candidate.name !== calendarActionName && candidate.name !== PROMOTED_AVAILABILITY_ACTION)
      || wrappedActions.has(candidate)) {
      continue;
    }
    wrappedActions.add(candidate);
    const allowed = listSubactionsFromParameters(candidate.parameters);
    const original = candidate.handler;
    candidate.handler = async (agent, message, state, options, callback, responses) => {
      if (guardedRuntimes.has(agent) && isCalendarAvailabilitySurfaceUnverified(message)
        && hasPhoneAvailabilityCapability(agent, message)) {
        const isPromoted = candidate.name === PROMOTED_AVAILABILITY_ACTION;
        let isAvailability = isPromoted;
        if (!isAvailability) {
          const rawOptions = asRecord(options);
          const nested = rawOptions.parameters;
          const input = typeof nested === "object" && nested !== null && !Array.isArray(nested)
            ? asRecord(nested) : rawOptions;
          isAvailability = readSubaction(input, { allowed }) === "check_availability";
        }
        if (isAvailability) {
          return unverifiedAvailabilityResult();
        }
      }
      return original(agent, message, state, options, callback, responses);
    };
  }
}
