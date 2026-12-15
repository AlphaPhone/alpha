// spec/agent/index.md, "A proposed device step goes through eliza's device-action module, and the phone says which steps it takes"
import type * as AgentHost from "@elizaos/agent-host";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { AgentAction, AgentRuntimeLike } from "../src/plugins/types.ts";

const mockDeviceTurnFor = vi.fn<(...args: unknown[]) => { readonly capabilities: readonly string[] } | undefined>();

vi.mock("@elizaos/agent-host", async (importOriginal) => {
  const actual = await importOriginal<typeof AgentHost>();
  return {
    ...actual,
    deviceTurnFor: (...args: unknown[]) => mockDeviceTurnFor(...args),
  };
});

import { guardPhoneDialFallback } from "../src/plugins/phone-dial.ts";

describe("guardPhoneDialFallback", () => {
  const stubMessage = { id: "m1", roomId: "r1", content: { text: "Call 555-0199" } } as unknown as Parameters<AgentAction["handler"]>[1];

  beforeEach(() => {
    mockDeviceTurnFor.mockReset();
  });

  function setupRuntime() {
    const receivedOperations: unknown[] = [];
    const proposeAction: AgentAction = {
      name: "PROPOSE_DEVICE_ACTION",
      description: "Propose device action",
      validate: () => Promise.resolve(true),
      handler: (_rt, _msg, _state, options) => {
        const params = (options as { parameters?: { operation?: unknown } } | undefined)?.parameters;
        receivedOperations.push(params?.operation);
        return Promise.resolve({ success: true, text: "proposed" });
      },
    };
    const runtime = { actions: [proposeAction] } as unknown as AgentRuntimeLike;
    guardPhoneDialFallback(runtime);
    return { runtime, proposeAction, receivedOperations };
  }

  it("rewrites phone_call to phone_dial on devices offering phone.dial.v1 without phone.call.v1", async () => {
    const { runtime, proposeAction, receivedOperations } = setupRuntime();
    mockDeviceTurnFor.mockReturnValue({
      capabilities: ["phone.dial.v1", "phone.keypad.v1", "contacts.lookup.v1"],
    });

    await proposeAction.handler(runtime, stubMessage, undefined, {
      parameters: { operation: { type: "phone_call", target: { kind: "number", value: "555-0199" } } },
    });
    await proposeAction.handler(runtime, stubMessage, undefined, {
      parameters: { operation: JSON.stringify({ type: "phone_call", target: { kind: "contact", value: "Test User" } }) },
    });

    expect(receivedOperations).toEqual([
      { type: "phone_dial", target: { kind: "number", value: "555-0199" } },
      JSON.stringify({ type: "phone_dial", target: { kind: "contact", value: "Test User" } }),
    ]);
  });

  it("leaves phone_call untouched when phone.call.v1 is negotiated or contact lookup is missing", async () => {
    const { runtime, proposeAction, receivedOperations } = setupRuntime();

    mockDeviceTurnFor.mockReturnValue({
      capabilities: ["phone.call.v1", "phone.dial.v1", "contacts.lookup.v1"],
    });
    await proposeAction.handler(runtime, stubMessage, undefined, {
      parameters: { operation: { type: "phone_call", target: { kind: "number", value: "555-0199" } } },
    });

    mockDeviceTurnFor.mockReturnValue({
      capabilities: ["phone.dial.v1"],
    });
    await proposeAction.handler(runtime, stubMessage, undefined, {
      parameters: { operation: { type: "phone_call", target: { kind: "contact", value: "Test User" } } },
    });

    mockDeviceTurnFor.mockReturnValue({
      capabilities: ["phone.dial.v1", "contacts.lookup.v1"],
    });
    await proposeAction.handler(runtime, stubMessage, undefined, {
      parameters: { operation: { type: "contact_show", target: { kind: "contact", value: "Test User" } } },
    });

    expect(receivedOperations).toEqual([
      { type: "phone_call", target: { kind: "number", value: "555-0199" } },
      { type: "phone_call", target: { kind: "contact", value: "Test User" } },
      { type: "contact_show", target: { kind: "contact", value: "Test User" } },
    ]);
  });
});
