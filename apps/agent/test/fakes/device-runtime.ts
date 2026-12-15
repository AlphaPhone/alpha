// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { AgentRuntime, ChannelType, type Memory, stringToUuid, type UUID } from "@elizaos/core";

/** One device conversation with its own owner, cache and in-memory message history. */
export function createDeviceRuntime(seed: string) {
  const agentId = stringToUuid(`${seed}-agent`);
  const ownerId = stringToUuid(`${seed}-owner`);
  const roomId = stringToUuid(`${seed}-room`);
  const worldId = stringToUuid(`${seed}-world`);

  const cache = new Map<string, unknown>();
  const storedMemories: Memory[] = [];

  const runtime = new AgentRuntime({
    agentId,
    character: { name: "Alpha", bio: [], system: "You are Alpha." },
    settings: { ELIZA_ADMIN_ENTITY_ID: ownerId },
  });

  runtime.getCache = <T>(key: string) => Promise.resolve(cache.get(key) as T | undefined);
  runtime.setCache = (key: string, value: unknown) => {
    cache.set(key, value);
    return Promise.resolve(true);
  };
  runtime.getRoom = () => Promise.resolve({ id: roomId, source: "device", type: ChannelType.DM, worldId });
  runtime.getWorld = () => Promise.resolve({
    id: worldId,
    agentId,
    metadata: { ownership: { ownerId }, roles: { [ownerId]: "OWNER" } },
  });
  runtime.getParticipantsForRoom = () => Promise.resolve([ownerId, agentId]);
  runtime.getEntityById = () => Promise.resolve(null);
  runtime.getMemories = () => Promise.resolve([...storedMemories].reverse());
  runtime.countMemories = () => Promise.resolve(storedMemories.length);
  runtime.composeState = () => Promise.resolve({ values: {}, data: {}, text: "" });
  runtime.adapter = {
    createLogs: () => Promise.resolve(),
    updateMemories: () => Promise.resolve([]),
    getMemoriesByIds: (ids: UUID[]) => Promise.resolve(storedMemories.filter((m) => m.id !== undefined && ids.includes(m.id))),
  } as unknown as AgentRuntime["adapter"];

  return { runtime, agentId, ownerId, roomId, worldId, storedMemories };
}
