// spec/agent/index.md, "A proposed device step goes through eliza's device-action module, and the phone says which steps it takes"
import { deviceTurnFor } from "@elizaos/agent-host";
import type { IAgentRuntime } from "@elizaos/core";
import { parseJsonRecord, PROPOSE_DEVICE_ACTION } from "./local-compactor.ts";
import { type AgentAction, asRecord, readString } from "./types.ts";

const PHONE_CALL_CAPABILITY = "phone.call.v1";
const PHONE_DIAL_CAPABILITY = "phone.dial.v1";
const CONTACTS_LOOKUP_CAPABILITY = "contacts.lookup.v1";

const guardedPhoneDialRuntimes = new WeakSet<IAgentRuntime>();
const wrappedPhoneDialActions = new WeakSet<AgentAction>();

function canFallbackToPhoneDial(
  capabilities: readonly string[],
  op: Readonly<Record<string, unknown>>,
): boolean {
  if (op.type !== "phone_call") return false;
  if (capabilities.includes(PHONE_CALL_CAPABILITY) || !capabilities.includes(PHONE_DIAL_CAPABILITY)) {
    return false;
  }
  const target = asRecord(op.target);
  const kind = readString(target, "kind");
  if (kind === "number") return true;
  if (kind === "contact") return capabilities.includes(CONTACTS_LOOKUP_CAPABILITY);
  return false;
}

/**
 * On devices that negotiate `phone.dial.v1` without `phone.call.v1` (such as Android Headless Core),
 * transparently rewrite `PROPOSE_DEVICE_ACTION` `phone_call` proposals to `phone_dial` so the phone
 * presents its reviewed dialer-prefill card instead of rejecting `phone_call` as unoffered.
 * Devices that negotiate `phone.call.v1` (Alpha AOSP) pass through unchanged.
 */
export function guardPhoneDialFallback(runtime: IAgentRuntime): void {
  const action = runtime.actions?.find((candidate) => candidate.name === PROPOSE_DEVICE_ACTION);
  if (action === undefined) return;
  guardedPhoneDialRuntimes.add(runtime);
  if (wrappedPhoneDialActions.has(action)) return;
  wrappedPhoneDialActions.add(action);
  const propose = action.handler;
  action.handler = async (agent, message, state, options, callback, responses) => {
    if (!guardedPhoneDialRuntimes.has(agent)) {
      return propose(agent, message, state, options, callback, responses);
    }
    const rawOptions = asRecord(options);
    const params = asRecord(rawOptions.parameters);
    const rawOp = params.operation;
    const isJsonString = typeof rawOp === "string";
    const parsedOp = isJsonString ? parseJsonRecord(rawOp) : asRecord(rawOp);
    if (parsedOp !== undefined && parsedOp.type === "phone_call") {
      const turn = deviceTurnFor(agent, message);
      if (turn !== undefined && canFallbackToPhoneDial(turn.capabilities, parsedOp)) {
        const rewrittenOp = { ...parsedOp, type: "phone_dial" };
        const nextOptions = {
          ...options,
          parameters: {
            ...params,
            operation: isJsonString ? JSON.stringify(rewrittenOp) : rewrittenOp,
          },
        };
        return propose(agent, message, state, nextOptions, callback, responses);
      }
    }
    return propose(agent, message, state, options, callback, responses);
  };
}
